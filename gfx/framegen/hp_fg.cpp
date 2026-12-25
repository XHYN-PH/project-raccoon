// Frame generation for the DXVK backends: a small in-process Vulkan "layer". DXVK gets our
// vkGetInstanceProcAddr, so the few calls that matter (instance / device creation, swapchain creation,
// present) pass through here and both DXVK versions work unmodified. The interpolation itself is the LSFG
// engine in libhp_lsfg.so (gfx/framegen/lsfg, GPL-3.0), which reads its shaders from the user's own
// Lossless.dll.
//
// Settings arrive as environment variables set by Re2Activity:
//   HP_FG_MULT 2|3, HP_FG_DLL path, HP_FG_FLOW 25..100, HP_FG_PERF 0|1, HP_FG_HZ, HP_FG_STATUS file
#ifndef VK_NO_PROTOTYPES
#define VK_NO_PROTOTYPES 1
#endif
#include <vulkan/vulkan.h>
#ifndef VK_API_VERSION_1_3 // the headers of DXVK 1.9.2 predate Vulkan 1.3
#define VK_API_VERSION_1_3 VK_MAKE_VERSION(1, 3, 0)
#endif

#include <dlfcn.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "hp_fg.h"

extern "C" void hp_dxvk_log(int level, const char* line);

namespace {

constexpr uint32_t kMaxGen = 2;       // x3 at most
constexpr uint32_t kExtraImages = 3;  // swapchain headroom for the generated frames
constexpr uint64_t kAcquireTimeoutNs = 100'000'000;

// --- configuration ----------------------------------------------------------------------------------------
struct Config {
    uint32_t mult = 0;
    std::string dll, statusPath;
    float flow = 0.5f, hz = 60.0f;
    bool performance = true;
} g_cfg;

const char* envOr(const char* name, const char* fallback) {
    const char* v = std::getenv(name);
    return v && *v ? v : fallback;
}

bool readConfig() {
    g_cfg.mult = static_cast<uint32_t>(std::atoi(envOr("HP_FG_MULT", "0")));
    g_cfg.dll = envOr("HP_FG_DLL", "");
    g_cfg.statusPath = envOr("HP_FG_STATUS", "");
    g_cfg.flow = std::min(100, std::max(25, std::atoi(envOr("HP_FG_FLOW", "50")))) / 100.0f;
    g_cfg.performance = std::atoi(envOr("HP_FG_PERF", "1")) != 0;
    const float hz = static_cast<float>(std::atof(envOr("HP_FG_HZ", "60")));
    g_cfg.hz = hz >= 24.0f && hz <= 480.0f ? hz : 60.0f;
    return (g_cfg.mult == 2 || g_cfg.mult == 3) && !g_cfg.dll.empty();
}

/* One line the launcher shows on its frame generation page, so problems can be read on the phone. */
void report(const std::string& text) {
    static std::string last;
    if (text == last) return;
    last = text;
    hp_dxvk_log(3, ("[framegen] " + text).c_str());  // warn level: reaches runtime.log
    if (g_cfg.statusPath.empty()) return;
    if (FILE* f = std::fopen(g_cfg.statusPath.c_str(), "w")) {
        std::fputs(text.c_str(), f);
        std::fclose(f);
    }
}

// --- the engine library -----------------------------------------------------------------------------------
enum : int { kIdle = 0, kBuilding = 1, kCached = 2, kReady = 3 };  // lsfg_bridge.h
struct Engine {
    void (*start)(const char*, const char*) = nullptr;
    int (*status)() = nullptr;
    const char* (*reason)() = nullptr;
    int (*init)(PFN_vkGetInstanceProcAddr, VkInstance, VkPhysicalDevice, VkDevice) = nullptr;
    int (*prepare)(uint32_t, uint32_t, VkFormat, uint32_t, float, float, int) = nullptr;
    uint32_t (*plan)(uint32_t, uint64_t) = nullptr;
    void (*process)(VkCommandBuffer, VkImage, uint32_t, uint32_t, uint32_t) = nullptr;
    void (*generate)(VkCommandBuffer, uint32_t, uint32_t, VkImage, VkImageView, uint32_t, uint32_t) = nullptr;
    void (*reset)() = nullptr;
    void (*destroy)() = nullptr;
    bool ok = false;
} g_engine;

bool loadEngine() {
    if (g_engine.ok) return true;
    void* lib = dlopen("libhp_lsfg.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        report(std::string("engine library missing: ") + dlerror());
        return false;
    }
    bool ok = true;
#define SYM(field, name)                                                            \
    g_engine.field = reinterpret_cast<decltype(g_engine.field)>(dlsym(lib, name)); \
    ok = ok && g_engine.field
    SYM(start, "lsfgb_start");
    SYM(status, "lsfgb_status");
    SYM(reason, "lsfgb_reason");
    SYM(init, "lsfgb_init");
    SYM(prepare, "lsfgb_prepare");
    SYM(plan, "lsfgb_plan");
    SYM(process, "lsfgb_process");
    SYM(generate, "lsfgb_generate");
    SYM(reset, "lsfgb_reset");
    SYM(destroy, "lsfgb_destroy");
#undef SYM
    g_engine.ok = ok;
    if (!ok) report("engine library is incomplete");
    return ok;
}

// --- Vulkan state -----------------------------------------------------------------------------------------
struct Image {
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkImageView view = VK_NULL_HANDLE;
};

// DXVK 1.9.2 comes with older headers that know neither of these, and calls neither.
#ifdef VK_VERSION_1_3
#define DEV_FNS_SUBMIT2(X) X(QueueSubmit2) X(QueueSubmit2KHR)
#else
#define DEV_FNS_SUBMIT2(X)
#endif
#ifdef VK_EXT_swapchain_maintenance1
#define DEV_FNS_MAINT1(X) X(ReleaseSwapchainImagesEXT)
#else
#define DEV_FNS_MAINT1(X)
#endif

#define DEV_FNS(X)                                                                                                   \
    X(DestroyDevice) X(GetDeviceQueue) X(GetDeviceQueue2) X(CreateSwapchainKHR) X(DestroySwapchainKHR)               \
    X(GetSwapchainImagesKHR) X(AcquireNextImageKHR) X(QueuePresentKHR) X(QueueSubmit) X(DeviceWaitIdle)              \
    X(CreateImage) X(DestroyImage) X(CreateImageView) X(DestroyImageView) X(GetImageMemoryRequirements)              \
    X(AllocateMemory) X(FreeMemory) X(BindImageMemory) X(CreateCommandPool) X(DestroyCommandPool)                    \
    X(AllocateCommandBuffers) X(BeginCommandBuffer) X(EndCommandBuffer) X(ResetCommandBuffer) X(CreateFence)         \
    X(DestroyFence) X(WaitForFences) X(ResetFences) X(CreateSemaphore) X(DestroySemaphore) X(CmdPipelineBarrier)     \
    X(CmdCopyImage) X(CmdBlitImage) X(QueueWaitIdle) X(QueueBindSparse)          \
    X(AcquireNextImage2KHR) DEV_FNS_SUBMIT2(X) DEV_FNS_MAINT1(X)

struct Device {
    VkDevice handle = VK_NULL_HANDLE;
    VkPhysicalDevice physical = VK_NULL_HANDLE;
    PFN_vkGetDeviceProcAddr gdpa = nullptr;
    bool capable = false;  // the features the engine needs were enabled
#define X(n) PFN_vk##n n = nullptr;
    DEV_FNS(X)
#undef X
};

struct Chain {
    VkDevice device = VK_NULL_HANDLE;
    VkFormat format = VK_FORMAT_UNDEFINED;
    VkExtent2D size{};
    std::vector<VkImage> images;
    std::vector<VkSemaphore> presentReady;  // one per swapchain image
    // created on the first present, when the queue family is known
    VkCommandPool pool = VK_NULL_HANDLE;
    VkCommandBuffer mainCb = VK_NULL_HANDLE, copyCb[kMaxGen] = {};
    VkSemaphore acquired[kMaxGen] = {};
    VkFence fence = VK_NULL_HANDLE;
    Image input, target[kMaxGen];
    bool built = false, broken = false, layoutsDone = false;
    uint64_t frames = 0;
};

struct QueueInfo {
    VkDevice device;
    uint32_t family;
};

std::recursive_mutex g_mu;
PFN_vkGetInstanceProcAddr g_gipa = nullptr;
VkInstance g_instance = VK_NULL_HANDLE;
std::map<VkDevice, Device> g_devices;
std::map<VkQueue, QueueInfo> g_queues;
std::map<VkSwapchainKHR, Chain> g_chains;
VkDevice g_engineDevice = VK_NULL_HANDLE;
uint64_t g_preparedKey = 0;
uint64_t g_lastPresentNs = 0, g_intervalNs = 0;
uint64_t g_gaps[9] = {};  // recent game frame times; their median ignores single hitches
uint32_t g_gapAt = 0;
uint32_t g_statFrames = 0, g_statShown = 0;
uint64_t g_statStartNs = 0;

template <typename T>
T inst(const char* name) {
    return reinterpret_cast<T>(g_gipa(g_instance, name));
}

uint64_t nowNs() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return uint64_t(t.tv_sec) * 1000000000ull + uint64_t(t.tv_nsec);
}

// --- presenter thread -------------------------------------------------------------------------------------
// Presents are timed on a thread of our own, so waiting between two frames never holds back the thread DXVK
// submits the game's GPU work from. Vulkan wants queue and swapchain calls serialised: every one of them that
// DXVK makes is hooked and takes g_vk, as does the presenter. Lock order: g_mu, then g_vk. The presenter
// takes neither g_mu nor any other lock while it holds g_vk.
std::mutex g_vk;
std::atomic<int32_t> g_presentResult{VK_SUCCESS};  // the worst result since DXVK was last told

struct PresentJob {
    PFN_vkQueuePresentKHR present;
    VkQueue queue;
    VkSwapchainKHR swapchain;
    uint32_t index;
    VkSemaphore wait;
    VkFence fence;  // DXVK's present fence (swapchain_maintenance1), or null
    uint64_t due;
};

struct Presenter {
    std::mutex mu;
    std::condition_variable wake, idle;
    std::deque<PresentJob> jobs;
    bool busy = false, started = false;

    static void send(const PresentJob& j) {
        VkPresentInfoKHR p{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
        p.waitSemaphoreCount = 1;
        p.pWaitSemaphores = &j.wait;
        p.swapchainCount = 1;
        p.pSwapchains = &j.swapchain;
        p.pImageIndices = &j.index;
#ifdef VK_EXT_swapchain_maintenance1
        VkSwapchainPresentFenceInfoEXT f{VK_STRUCTURE_TYPE_SWAPCHAIN_PRESENT_FENCE_INFO_EXT};
        f.swapchainCount = 1;
        f.pFences = &j.fence;
        if (j.fence) p.pNext = &f;
#endif
        VkResult r;
        {
            std::lock_guard<std::mutex> l(g_vk);
            r = j.present(j.queue, &p);
        }
        if (r != VK_SUCCESS && (r < 0 || g_presentResult.load() == VK_SUCCESS)) g_presentResult.store(r);
    }

    void run() {
        std::unique_lock<std::mutex> l(mu);
        for (;;) {
            if (jobs.empty()) {
                idle.notify_all();
                wake.wait(l);
                continue;
            }
            const uint64_t now = nowNs();
            if (jobs.front().due > now) {
                wake.wait_for(l, std::chrono::nanoseconds(jobs.front().due - now));
                continue;
            }
            const PresentJob j = jobs.front();
            jobs.pop_front();
            busy = true;
            l.unlock();
            send(j);
            l.lock();
            busy = false;
        }
    }

    /* A new game frame has arrived: whatever is still waiting goes out now, then the new frames in order. */
    void push(const std::vector<PresentJob>& more) {
        std::lock_guard<std::mutex> l(mu);
        if (!started) {
            std::thread([this] { run(); }).detach();
            started = true;
        }
        for (auto& j : jobs) j.due = 0;
        jobs.insert(jobs.end(), more.begin(), more.end());
        wake.notify_one();
    }

    /* Returns once nothing is left to present. Must not be called while holding g_vk. */
    void drain() {
        std::unique_lock<std::mutex> l(mu);
        for (auto& j : jobs) j.due = 0;
        wake.notify_one();
        idle.wait(l, [this] { return jobs.empty() && !busy; });
    }
};
Presenter& g_presenter = *new Presenter;  // never destroyed: its thread outlives static teardown

/* vkAcquireNextImageKHR that never sleeps while holding g_vk: the presenter needs it to free an image. */
template <typename F>
VkResult pollAcquire(uint64_t timeoutNs, F acquire) {
    const uint64_t start = nowNs();
    for (;;) {
        VkResult r;
        {
            std::lock_guard<std::mutex> l(g_vk);
            r = acquire();
        }
        if (r != VK_NOT_READY && r != VK_TIMEOUT) return r;
        if (!timeoutNs) return VK_NOT_READY;
        if (nowNs() - start >= timeoutNs) return VK_TIMEOUT;
        usleep(500);
    }
}

// --- instance and device creation -------------------------------------------------------------------------
VKAPI_ATTR VkResult VKAPI_CALL hookCreateInstance(const VkInstanceCreateInfo* ci, const VkAllocationCallbacks* a,
                                                  VkInstance* out) {
    auto create = reinterpret_cast<PFN_vkCreateInstance>(g_gipa(VK_NULL_HANDLE, "vkCreateInstance"));
    auto version = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
        g_gipa(VK_NULL_HANDLE, "vkEnumerateInstanceVersion"));
    uint32_t have = VK_API_VERSION_1_0;
    if (version) version(&have);
    VkInstanceCreateInfo copy = *ci;
    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    if (ci->pApplicationInfo) app = *ci->pApplicationInfo;
    VkResult r = VK_ERROR_INCOMPATIBLE_DRIVER;
    if (have >= VK_API_VERSION_1_3) {  // the engine's shaders are SPIR-V 1.6
        app.apiVersion = std::max(app.apiVersion, uint32_t(VK_API_VERSION_1_3));
        copy.pApplicationInfo = &app;
        r = create(&copy, a, out);
    }
    if (r != VK_SUCCESS) r = create(ci, a, out);
    if (r == VK_SUCCESS) {
        std::lock_guard<std::recursive_mutex> l(g_mu);
        g_instance = *out;
    }
    return r;
}

VkBaseOutStructure* findStruct(const void* chain, VkStructureType type) {
    for (auto* s = reinterpret_cast<VkBaseOutStructure*>(const_cast<void*>(chain)); s; s = s->pNext)
        if (s->sType == type) return s;
    return nullptr;
}

VKAPI_ATTR VkResult VKAPI_CALL hookCreateDevice(VkPhysicalDevice pd, const VkDeviceCreateInfo* ci,
                                                const VkAllocationCallbacks* a, VkDevice* out) {
    auto create = inst<PFN_vkCreateDevice>("vkCreateDevice");
    auto getProps = inst<PFN_vkGetPhysicalDeviceProperties>("vkGetPhysicalDeviceProperties");
    auto getFeatures = inst<PFN_vkGetPhysicalDeviceFeatures2>("vkGetPhysicalDeviceFeatures2");

    VkPhysicalDeviceProperties props{};
    getProps(pd, &props);
    VkPhysicalDeviceVulkanMemoryModelFeatures have{
        VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_MEMORY_MODEL_FEATURES};
    VkPhysicalDeviceFeatures2 have2{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2, &have};
    bool capable = props.apiVersion >= VK_API_VERSION_1_3 && getFeatures;
    if (capable) {
        getFeatures(pd, &have2);
        capable = have.vulkanMemoryModel && have2.features.shaderStorageImageWriteWithoutFormat &&
                  have2.features.shaderStorageImageExtendedFormats;
    }

    VkResult r = VK_ERROR_FEATURE_NOT_PRESENT;
    if (capable) {
        VkDeviceCreateInfo copy = *ci;
        VkPhysicalDeviceFeatures core{};
        VkPhysicalDeviceVulkanMemoryModelFeatures model{
            VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_MEMORY_MODEL_FEATURES};

        auto* v12 = reinterpret_cast<VkPhysicalDeviceVulkan12Features*>(
            findStruct(ci->pNext, VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES));
        auto* mm = reinterpret_cast<VkPhysicalDeviceVulkanMemoryModelFeatures*>(
            findStruct(ci->pNext, VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_MEMORY_MODEL_FEATURES));
        auto* f2 = reinterpret_cast<VkPhysicalDeviceFeatures2*>(
            findStruct(ci->pNext, VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2));
        // The caller's structures are edited in place and put back afterwards.
        VkPhysicalDeviceVulkan12Features save12{};
        VkPhysicalDeviceVulkanMemoryModelFeatures saveMm{};
        VkPhysicalDeviceFeatures2 save2{};
        if (v12) {
            save12 = *v12;
            v12->vulkanMemoryModel = VK_TRUE;
            v12->vulkanMemoryModelDeviceScope = have.vulkanMemoryModelDeviceScope;
        } else if (mm) {
            saveMm = *mm;
            mm->vulkanMemoryModel = VK_TRUE;
            mm->vulkanMemoryModelDeviceScope = have.vulkanMemoryModelDeviceScope;
        } else {
            model.vulkanMemoryModel = VK_TRUE;
            model.vulkanMemoryModelDeviceScope = have.vulkanMemoryModelDeviceScope;
            model.pNext = const_cast<void*>(copy.pNext);
            copy.pNext = &model;
        }
        if (f2) {
            save2 = *f2;
            f2->features.shaderStorageImageWriteWithoutFormat = VK_TRUE;
            f2->features.shaderStorageImageExtendedFormats = VK_TRUE;
        } else {
            if (ci->pEnabledFeatures) core = *ci->pEnabledFeatures;
            core.shaderStorageImageWriteWithoutFormat = VK_TRUE;
            core.shaderStorageImageExtendedFormats = VK_TRUE;
            copy.pEnabledFeatures = &core;
        }
        r = create(pd, &copy, a, out);
        if (v12) *v12 = save12;
        if (mm && !v12) *mm = saveMm;
        if (f2) *f2 = save2;
    }
    if (r != VK_SUCCESS) {
        capable = false;
        r = create(pd, ci, a, out);
    }
    if (r != VK_SUCCESS) return r;

    std::lock_guard<std::recursive_mutex> l(g_mu);
    Device d;
    d.handle = *out;
    d.physical = pd;
    d.capable = capable;
    d.gdpa = inst<PFN_vkGetDeviceProcAddr>("vkGetDeviceProcAddr");
#define X(n) d.n = reinterpret_cast<PFN_vk##n>(d.gdpa(*out, "vk" #n));
    DEV_FNS(X)
#undef X
    g_devices[*out] = d;
    if (!capable) report("unsupported: this GPU driver lacks a feature the engine needs");
    return r;
}

// --- per swapchain resources ------------------------------------------------------------------------------
bool createImage(const Device& d, Image& img, VkFormat fmt, VkExtent2D size, VkImageUsageFlags usage) {
    VkImageCreateInfo ci{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    ci.imageType = VK_IMAGE_TYPE_2D;
    ci.format = fmt;
    ci.extent = {size.width, size.height, 1};
    ci.mipLevels = 1;
    ci.arrayLayers = 1;
    ci.samples = VK_SAMPLE_COUNT_1_BIT;
    ci.tiling = VK_IMAGE_TILING_OPTIMAL;
    ci.usage = usage;
    if (d.CreateImage(d.handle, &ci, nullptr, &img.image) != VK_SUCCESS) return false;
    VkMemoryRequirements req{};
    d.GetImageMemoryRequirements(d.handle, img.image, &req);
    VkPhysicalDeviceMemoryProperties mem{};
    inst<PFN_vkGetPhysicalDeviceMemoryProperties>("vkGetPhysicalDeviceMemoryProperties")(d.physical, &mem);
    uint32_t type = UINT32_MAX;
    for (uint32_t i = 0; i < mem.memoryTypeCount && type == UINT32_MAX; i++)
        if ((req.memoryTypeBits & (1u << i)) && (mem.memoryTypes[i].propertyFlags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT))
            type = i;
    if (type == UINT32_MAX) return false;
    VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, nullptr, req.size, type};
    if (d.AllocateMemory(d.handle, &ai, nullptr, &img.memory) != VK_SUCCESS) return false;
    if (d.BindImageMemory(d.handle, img.image, img.memory, 0) != VK_SUCCESS) return false;
    VkImageViewCreateInfo vi{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
    vi.image = img.image;
    vi.viewType = VK_IMAGE_VIEW_TYPE_2D;
    vi.format = fmt;
    vi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    return d.CreateImageView(d.handle, &vi, nullptr, &img.view) == VK_SUCCESS;
}

void destroyImage(const Device& d, Image& img) {
    if (img.view) d.DestroyImageView(d.handle, img.view, nullptr);
    if (img.image) d.DestroyImage(d.handle, img.image, nullptr);
    if (img.memory) d.FreeMemory(d.handle, img.memory, nullptr);
    img = Image{};
}

VkSemaphore newSemaphore(const Device& d) {
    VkSemaphoreCreateInfo ci{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    VkSemaphore s = VK_NULL_HANDLE;
    d.CreateSemaphore(d.handle, &ci, nullptr, &s);
    return s;
}

bool build(const Device& d, Chain& c, uint32_t family) {
    VkCommandPoolCreateInfo pi{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    pi.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    pi.queueFamilyIndex = family;
    if (d.CreateCommandPool(d.handle, &pi, nullptr, &c.pool) != VK_SUCCESS) return false;
    VkCommandBuffer cbs[1 + kMaxGen] = {};
    VkCommandBufferAllocateInfo ai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, nullptr, c.pool,
                                   VK_COMMAND_BUFFER_LEVEL_PRIMARY, 1 + kMaxGen};
    if (d.AllocateCommandBuffers(d.handle, &ai, cbs) != VK_SUCCESS) return false;
    // Command buffers are dispatchable objects: the loader's dispatch pointer is filled in by the loader.
    c.mainCb = cbs[0];
    for (uint32_t i = 0; i < kMaxGen; i++) {
        c.copyCb[i] = cbs[1 + i];
        c.acquired[i] = newSemaphore(d);
    }
    for (size_t i = 0; i < c.images.size(); i++) c.presentReady.push_back(newSemaphore(d));
    VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO, nullptr, VK_FENCE_CREATE_SIGNALED_BIT};
    if (d.CreateFence(d.handle, &fi, nullptr, &c.fence) != VK_SUCCESS) return false;
    if (!createImage(d, c.input, c.format, c.size,
                     VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT))
        return false;
    for (uint32_t i = 0; i < kMaxGen; i++)
        if (!createImage(d, c.target[i], VK_FORMAT_R8G8B8A8_UNORM, c.size,
                         VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_SAMPLED_BIT))
            return false;
    c.built = true;
    return true;
}

void release(const Device& d, Chain& c) {
    {
        std::lock_guard<std::mutex> l(g_vk);
        d.DeviceWaitIdle(d.handle);
    }
    destroyImage(d, c.input);
    for (auto& t : c.target) destroyImage(d, t);
    for (auto s : c.presentReady) d.DestroySemaphore(d.handle, s, nullptr);
    for (auto s : c.acquired)
        if (s) d.DestroySemaphore(d.handle, s, nullptr);
    if (c.fence) d.DestroyFence(d.handle, c.fence, nullptr);
    if (c.pool) d.DestroyCommandPool(d.handle, c.pool, nullptr);
}

void barrier(const Device& d, VkCommandBuffer cb, VkImage img, VkImageLayout from, VkImageLayout to) {
    VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    b.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT;
    b.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
    b.oldLayout = from;
    b.newLayout = to;
    b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.image = img;
    b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    d.CmdPipelineBarrier(cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, nullptr,
                         0, nullptr, 1, &b);
}

bool begin(const Device& d, VkCommandBuffer cb) {
    VkCommandBufferBeginInfo bi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, nullptr,
                                VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
    d.ResetCommandBuffer(cb, 0);
    return d.BeginCommandBuffer(cb, &bi) == VK_SUCCESS;
}

VkResult submit(const Device& d, VkQueue q, VkCommandBuffer cb, uint32_t waits, const VkSemaphore* wait,
                VkSemaphore signal) {
    std::vector<VkPipelineStageFlags> stages(waits, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
    VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    si.waitSemaphoreCount = waits;
    si.pWaitSemaphores = wait;
    si.pWaitDstStageMask = stages.data();
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cb;
    si.signalSemaphoreCount = 1;
    si.pSignalSemaphores = &signal;
    std::lock_guard<std::mutex> l(g_vk);
    return d.QueueSubmit(q, 1, &si, VK_NULL_HANDLE);
}

void signalFence(const Device& d, VkQueue q, VkFence fence) {
    std::lock_guard<std::mutex> l(g_vk);
    d.QueueSubmit(q, 0, nullptr, fence);
}

/* Brings the engine up as far as it can; true when it is ready for this frame size. */
bool engineReady(const Device& d, const Chain& c) {
    int st = g_engine.status();
    if (st == kBuilding) {
        report("preparing the shaders from Lossless.dll (first run only)");
        return false;
    }
    if (st == kCached) {
        if (g_engine.init(g_gipa, g_instance, d.physical, d.handle)) g_engineDevice = d.handle;
        st = g_engine.status();
    }
    if (st != kReady || g_engineDevice != d.handle) {
        if (st < 0) report(g_engine.reason());
        return false;
    }
    const uint64_t key = uint64_t(c.size.width) | (uint64_t(c.size.height) << 20) | (uint64_t(c.format) << 40);
    if (key != g_preparedKey) {
        g_presenter.drain();  // the engine waits for the device to be idle
        std::lock_guard<std::mutex> l(g_vk);
        if (!g_engine.prepare(c.size.width, c.size.height, c.format, g_cfg.mult, g_cfg.hz, g_cfg.flow,
                              g_cfg.performance ? 1 : 0)) {
            report(g_engine.reason());
            return false;
        }
        g_preparedKey = key;
        g_engine.reset();
    }
    return true;
}

/* Records and submits everything for one game frame and hands its presents to the presenter thread. Returns
 * false when nothing was submitted (the caller then presents exactly as DXVK asked). */
bool generate(const Device& d, Chain& c, VkQueue queue, VkSwapchainKHR swapchain,
                     const VkPresentInfoKHR* info, uint64_t intervalNs) {
    const uint32_t real = info->pImageIndices[0];
    if (real >= c.images.size() || !engineReady(d, c)) return false;
    if (d.WaitForFences(d.handle, 1, &c.fence, VK_TRUE, 1'000'000'000) != VK_SUCCESS) return false;

    const uint32_t want = std::min(g_cfg.mult - 1, kMaxGen);
    const uint32_t gens = std::min(g_engine.plan(want, ++c.frames), want);

    if (!begin(d, c.mainCb)) return false;
    VkCommandBuffer cb = c.mainCb;
    if (!c.layoutsDone) {
        barrier(d, cb, c.input.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
        for (auto& t : c.target) barrier(d, cb, t.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
    }
    barrier(d, cb, c.images[real], VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
    VkImageCopy region{};
    region.srcSubresource = region.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    region.extent = {c.size.width, c.size.height, 1};
    d.CmdCopyImage(cb, c.images[real], VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, c.input.image, VK_IMAGE_LAYOUT_GENERAL,
                   1, &region);
    barrier(d, cb, c.images[real], VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
    barrier(d, cb, c.input.image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL);
    g_engine.process(cb, c.input.image, c.size.width, c.size.height, gens);
    for (uint32_t g = 0; g < gens; g++) {
        g_engine.generate(cb, g, g, c.target[g].image, c.target[g].view, c.size.width, c.size.height);
        barrier(d, cb, c.target[g].image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL);
    }
    if (d.EndCommandBuffer(cb) != VK_SUCCESS) return false;
    d.ResetFences(d.handle, 1, &c.fence);
    const VkSemaphore ready = c.presentReady[real];
    if (submit(d, queue, cb, info->waitSemaphoreCount, info->pWaitSemaphores, ready) != VK_SUCCESS) {
        signalFence(d, queue, c.fence);
        return false;
    }
    c.layoutsDone = true;

    // The generated frames lie between the previous real frame and this one, so they go out first, each with
    // its share of the game's frame time. On a display no faster than the output rate FIFO already spaces them.
    uint64_t step = intervalNs / (gens + 1);
    if (step <= uint64_t(1.1e9 / g_cfg.hz)) step = 0;
    step = std::min<uint64_t>(step, 33'400'000);
    const uint64_t start = nowNs();
    std::vector<PresentJob> jobs;
    uint32_t shown = 0;
    for (uint32_t g = 0; g < gens; g++) {
        uint32_t index = 0;
        const VkResult got = pollAcquire(kAcquireTimeoutNs, [&] {
            return d.AcquireNextImageKHR(d.handle, swapchain, 0, c.acquired[g], VK_NULL_HANDLE, &index);
        });
        if (got != VK_SUCCESS && got != VK_SUBOPTIMAL_KHR) break;
        VkCommandBuffer copy = c.copyCb[g];
        begin(d, copy);
        barrier(d, copy, c.images[index], VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        VkImageBlit blit{};
        blit.srcSubresource = blit.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        blit.srcOffsets[1] = blit.dstOffsets[1] = {int32_t(c.size.width), int32_t(c.size.height), 1};
        d.CmdBlitImage(copy, c.target[g].image, VK_IMAGE_LAYOUT_GENERAL, c.images[index],
                       VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &blit, VK_FILTER_NEAREST);
        barrier(d, copy, c.images[index], VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
        d.EndCommandBuffer(copy);
        if (submit(d, queue, copy, 1, &c.acquired[g], c.presentReady[index]) != VK_SUCCESS) break;
        jobs.push_back({d.QueuePresentKHR, queue, swapchain, index, c.presentReady[index], VK_NULL_HANDLE,
                        start + shown * step});
        shown++;
    }
    signalFence(d, queue, c.fence);

    // The real frame last. Of what DXVK chained to its present only the fence has to survive the wait.
    VkFence fence = VK_NULL_HANDLE;
#ifdef VK_EXT_swapchain_maintenance1
    if (auto* f = reinterpret_cast<VkSwapchainPresentFenceInfoEXT*>(
            findStruct(info->pNext, VK_STRUCTURE_TYPE_SWAPCHAIN_PRESENT_FENCE_INFO_EXT)))
        fence = f->pFences[0];
#endif
    jobs.push_back({d.QueuePresentKHR, queue, swapchain, real, ready, fence, start + shown * step});
    g_presenter.push(jobs);

    // Every 150 game frames: what really happened, for the launcher page and the log.
    if (!g_statStartNs) g_statStartNs = nowNs();
    g_statShown += shown;
    if (++g_statFrames == 150) {
        const double seconds = double(nowNs() - g_statStartNs) / 1e9;
        char line[200];
        std::snprintf(line, sizeof line, "%s x%u at %ux%u | game %.0f fps | +%.0f generated per second | asked for %.0f Hz | own present thread",
                      g_statShown ? "running" : "waiting for steady frames", g_cfg.mult, c.size.width, c.size.height,
                      150.0 / seconds, g_statShown / seconds, double(g_cfg.hz));
        report(line);
        g_statFrames = g_statShown = 0;
        g_statStartNs = nowNs();
    }
    return true;
}

// --- hooks ------------------------------------------------------------------------------------------------
Device* deviceOf(VkDevice h) {
    auto it = g_devices.find(h);
    return it == g_devices.end() ? nullptr : &it->second;
}

Device* deviceOfQueue(VkQueue q) {
    auto it = g_queues.find(q);
    return it == g_queues.end() ? nullptr : deviceOf(it->second.device);
}

VKAPI_ATTR void VKAPI_CALL hookGetDeviceQueue(VkDevice h, uint32_t family, uint32_t index, VkQueue* out) {
    std::lock_guard<std::recursive_mutex> l(g_mu);
    deviceOf(h)->GetDeviceQueue(h, family, index, out);
    g_queues[*out] = {h, family};
}

VKAPI_ATTR void VKAPI_CALL hookGetDeviceQueue2(VkDevice h, const VkDeviceQueueInfo2* qi, VkQueue* out) {
    std::lock_guard<std::recursive_mutex> l(g_mu);
    deviceOf(h)->GetDeviceQueue2(h, qi, out);
    g_queues[*out] = {h, qi->queueFamilyIndex};
}

VKAPI_ATTR VkResult VKAPI_CALL hookCreateSwapchain(VkDevice h, const VkSwapchainCreateInfoKHR* ci,
                                                   const VkAllocationCallbacks* a, VkSwapchainKHR* out) {
    std::lock_guard<std::recursive_mutex> l(g_mu);
    Device& d = *deviceOf(h);
    const bool format = ci->imageFormat == VK_FORMAT_R8G8B8A8_UNORM || ci->imageFormat == VK_FORMAT_B8G8R8A8_UNORM;
    VkSurfaceCapabilitiesKHR caps{};
    auto getCaps = inst<PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR>("vkGetPhysicalDeviceSurfaceCapabilitiesKHR");
    const VkImageUsageFlags need = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    bool usable = d.capable && format && getCaps &&
                  getCaps(d.physical, ci->surface, &caps) == VK_SUCCESS && (caps.supportedUsageFlags & need) == need;
    if (d.capable && !usable) report("unsupported: the screen surface cannot be copied");

    g_presenter.drain();  // an old swapchain named in ci must not be in use
    g_presentResult.store(VK_SUCCESS);
    std::unique_lock<std::mutex> vk(g_vk);
    VkResult r = VK_ERROR_INITIALIZATION_FAILED;
    if (usable) {
        VkSwapchainCreateInfoKHR copy = *ci;
        copy.imageUsage |= need;
        copy.minImageCount += kExtraImages;
        if (caps.maxImageCount) copy.minImageCount = std::min(copy.minImageCount, caps.maxImageCount);
        copy.presentMode = VK_PRESENT_MODE_FIFO_KHR;  // every generated frame must reach the screen
        r = d.CreateSwapchainKHR(h, &copy, a, out);
    }
    if (r != VK_SUCCESS) {
        usable = false;
        r = d.CreateSwapchainKHR(h, ci, a, out);
    }
    if (r == VK_SUCCESS && usable) {
        Chain c;
        c.device = h;
        c.format = ci->imageFormat;
        c.size = ci->imageExtent;
        uint32_t n = 0;
        d.GetSwapchainImagesKHR(h, *out, &n, nullptr);
        c.images.resize(n);
        d.GetSwapchainImagesKHR(h, *out, &n, c.images.data());
        g_chains[*out] = c;
    }
    return r;
}

VKAPI_ATTR void VKAPI_CALL hookDestroySwapchain(VkDevice h, VkSwapchainKHR sc, const VkAllocationCallbacks* a) {
    std::lock_guard<std::recursive_mutex> l(g_mu);
    Device& d = *deviceOf(h);
    g_presenter.drain();
    auto it = g_chains.find(sc);
    if (it != g_chains.end()) {
        release(d, it->second);
        g_chains.erase(it);
        if (g_engineDevice == h) g_engine.reset();
    }
    std::lock_guard<std::mutex> vk(g_vk);
    d.DestroySwapchainKHR(h, sc, a);
}

VKAPI_ATTR void VKAPI_CALL hookDestroyDevice(VkDevice h, const VkAllocationCallbacks* a) {
    std::lock_guard<std::recursive_mutex> l(g_mu);
    Device* d = deviceOf(h);
    if (!d) return;
    g_presenter.drain();
    if (g_engineDevice == h) {
        d->DeviceWaitIdle(h);
        g_engine.destroy();
        g_engineDevice = VK_NULL_HANDLE;
        g_preparedKey = 0;
    }
    PFN_vkDestroyDevice destroy = d->DestroyDevice;
    for (auto it = g_queues.begin(); it != g_queues.end();)
        it = it->second.device == h ? g_queues.erase(it) : ++it;
    g_devices.erase(h);
    destroy(h, a);
}

/* Presents on the caller's thread, after everything the presenter still holds. */
VkResult presentNow(const Device& d, VkQueue queue, const VkPresentInfoKHR* info) {
    g_presenter.drain();
    std::lock_guard<std::mutex> l(g_vk);
    return d.QueuePresentKHR(queue, info);
}

VKAPI_ATTR VkResult VKAPI_CALL hookQueuePresent(VkQueue queue, const VkPresentInfoKHR* info) {
    std::lock_guard<std::recursive_mutex> l(g_mu);
    Device* d = deviceOfQueue(queue);
    if (!d) {  // a queue we never saw: fall back to the only device there is
        d = &g_devices.begin()->second;
        return presentNow(*d, queue, info);
    }
    const uint64_t now = nowNs();
    if (g_lastPresentNs && now - g_lastPresentNs < 200'000'000) {
        g_gaps[g_gapAt++ % 9] = now - g_lastPresentNs;
        uint64_t sorted[9];
        std::copy(g_gaps, g_gaps + 9, sorted);
        std::sort(sorted, sorted + 9);
        g_intervalNs = sorted[4];
    }
    g_lastPresentNs = now;

    auto it = info->swapchainCount == 1 ? g_chains.find(info->pSwapchains[0]) : g_chains.end();
    if (it == g_chains.end() || it->second.broken || !g_engine.ok) return presentNow(*d, queue, info);
    Chain& c = it->second;
    if (!c.built && !build(*d, c, g_queues[queue].family)) {
        c.broken = true;
        report("could not allocate the frame generation images");
        return presentNow(*d, queue, info);
    }
    if (!generate(*d, c, queue, it->first, info, g_intervalNs)) return presentNow(*d, queue, info);
    // What happened to earlier presents, for DXVK to act on (an out of date surface, say).
    const VkResult r = VkResult(g_presentResult.exchange(VK_SUCCESS));
    if (info->pResults) info->pResults[0] = r;
    return r;
}

/* The device behind a queue, copied out so that g_mu is not held across the call. */
Device queueDevice(VkQueue q) {
    std::lock_guard<std::recursive_mutex> l(g_mu);
    Device* d = deviceOfQueue(q);
    return d ? *d : g_devices.begin()->second;
}

Device device(VkDevice h) {
    std::lock_guard<std::recursive_mutex> l(g_mu);
    return *deviceOf(h);
}

VKAPI_ATTR VkResult VKAPI_CALL hookQueueSubmit(VkQueue q, uint32_t n, const VkSubmitInfo* si, VkFence f) {
    const auto fn = queueDevice(q).QueueSubmit;
    std::lock_guard<std::mutex> l(g_vk);
    return fn(q, n, si, f);
}

#ifdef VK_VERSION_1_3
VKAPI_ATTR VkResult VKAPI_CALL hookQueueSubmit2(VkQueue q, uint32_t n, const VkSubmitInfo2* si, VkFence f) {
    const auto fn = queueDevice(q).QueueSubmit2;
    std::lock_guard<std::mutex> l(g_vk);
    return fn(q, n, si, f);
}

VKAPI_ATTR VkResult VKAPI_CALL hookQueueSubmit2KHR(VkQueue q, uint32_t n, const VkSubmitInfo2* si, VkFence f) {
    const auto fn = queueDevice(q).QueueSubmit2KHR;
    std::lock_guard<std::mutex> l(g_vk);
    return fn(q, n, si, f);
}
#endif

VKAPI_ATTR VkResult VKAPI_CALL hookQueueBindSparse(VkQueue q, uint32_t n, const VkBindSparseInfo* bi, VkFence f) {
    const auto fn = queueDevice(q).QueueBindSparse;
    std::lock_guard<std::mutex> l(g_vk);
    return fn(q, n, bi, f);
}

VKAPI_ATTR VkResult VKAPI_CALL hookQueueWaitIdle(VkQueue q) {
    const auto fn = queueDevice(q).QueueWaitIdle;
    g_presenter.drain();
    std::lock_guard<std::mutex> l(g_vk);
    return fn(q);
}

VKAPI_ATTR VkResult VKAPI_CALL hookDeviceWaitIdle(VkDevice h) {
    const auto fn = device(h).DeviceWaitIdle;
    g_presenter.drain();
    std::lock_guard<std::mutex> l(g_vk);
    return fn(h);
}

VKAPI_ATTR VkResult VKAPI_CALL hookAcquireNextImage(VkDevice h, VkSwapchainKHR sc, uint64_t timeout,
                                                    VkSemaphore semaphore, VkFence fence, uint32_t* index) {
    const auto fn = device(h).AcquireNextImageKHR;
    return pollAcquire(timeout, [&] { return fn(h, sc, 0, semaphore, fence, index); });
}

VKAPI_ATTR VkResult VKAPI_CALL hookAcquireNextImage2(VkDevice h, const VkAcquireNextImageInfoKHR* info,
                                                     uint32_t* index) {
    const auto fn = device(h).AcquireNextImage2KHR;
    VkAcquireNextImageInfoKHR now = *info;
    now.timeout = 0;
    return pollAcquire(info->timeout, [&] { return fn(h, &now, index); });
}

#ifdef VK_EXT_swapchain_maintenance1
VKAPI_ATTR VkResult VKAPI_CALL hookReleaseSwapchainImages(VkDevice h, const VkReleaseSwapchainImagesInfoEXT* info) {
    const auto fn = device(h).ReleaseSwapchainImagesEXT;
    g_presenter.drain();
    std::lock_guard<std::mutex> l(g_vk);
    return fn(h, info);
}
#endif

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL hookGetDeviceProcAddr(VkDevice h, const char* name);

/* Our replacement for a device function, or null when we leave it alone. */
PFN_vkVoidFunction deviceHook(const char* name) {
#define HOOK(vk, fn) \
    if (!std::strcmp(name, vk)) return reinterpret_cast<PFN_vkVoidFunction>(fn)
    HOOK("vkGetDeviceProcAddr", hookGetDeviceProcAddr);
    HOOK("vkDestroyDevice", hookDestroyDevice);
    HOOK("vkGetDeviceQueue", hookGetDeviceQueue);
    HOOK("vkGetDeviceQueue2", hookGetDeviceQueue2);
    HOOK("vkCreateSwapchainKHR", hookCreateSwapchain);
    HOOK("vkDestroySwapchainKHR", hookDestroySwapchain);
    HOOK("vkQueuePresentKHR", hookQueuePresent);
    HOOK("vkQueueSubmit", hookQueueSubmit);
#ifdef VK_VERSION_1_3
    HOOK("vkQueueSubmit2", hookQueueSubmit2);
    HOOK("vkQueueSubmit2KHR", hookQueueSubmit2KHR);
#endif
    HOOK("vkQueueBindSparse", hookQueueBindSparse);
    HOOK("vkQueueWaitIdle", hookQueueWaitIdle);
    HOOK("vkDeviceWaitIdle", hookDeviceWaitIdle);
    HOOK("vkAcquireNextImageKHR", hookAcquireNextImage);
    HOOK("vkAcquireNextImage2KHR", hookAcquireNextImage2);
#ifdef VK_EXT_swapchain_maintenance1
    HOOK("vkReleaseSwapchainImagesEXT", hookReleaseSwapchainImages);
#endif
    return nullptr;
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL hookGetDeviceProcAddr(VkDevice h, const char* name) {
    PFN_vkGetDeviceProcAddr next;
    {
        std::lock_guard<std::recursive_mutex> l(g_mu);
        Device* d = deviceOf(h);
        next = d ? d->gdpa : inst<PFN_vkGetDeviceProcAddr>("vkGetDeviceProcAddr");
    }
    PFN_vkVoidFunction real = next(h, name);
    if (!real) return real;
    PFN_vkVoidFunction hook = deviceHook(name);
    return hook ? hook : real;
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL hookGetInstanceProcAddr(VkInstance i, const char* name) {
    PFN_vkVoidFunction real = g_gipa(i, name);
    if (!real) return real;
    HOOK("vkGetInstanceProcAddr", hookGetInstanceProcAddr);
    HOOK("vkCreateInstance", hookCreateInstance);
    HOOK("vkCreateDevice", hookCreateDevice);
#undef HOOK
    PFN_vkVoidFunction hook = deviceHook(name);
    return hook ? hook : real;
}

}  // namespace

extern "C" void* hp_fg_wrap_gipa(void* gipa) {
    if (!readConfig()) return gipa;
    void* next = gipa;
    if (!next) {
        if (void* lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL)) next = dlsym(lib, "vkGetInstanceProcAddr");
    }
    if (!next || !loadEngine()) return gipa;
    g_gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(next);
    // Translated shaders are cached next to the DLL; the engine rebuilds them when the DLL changes.
    const std::string cache = g_cfg.dll.substr(0, g_cfg.dll.find_last_of('/') + 1) + "shaders.cache";
    g_engine.start(g_cfg.dll.c_str(), cache.c_str());
    report("starting");
    return reinterpret_cast<void*>(&hookGetInstanceProcAddr);
}
