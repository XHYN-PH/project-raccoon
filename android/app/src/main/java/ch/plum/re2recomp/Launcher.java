package ch.plum.re2recomp;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.view.Gravity;
import android.text.TextWatcher;
import android.text.Editable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.GradientDrawable;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Start screen for Project Raccoon (RE Engine 2019): locates or imports PC game data
 * (including removable SD cards via getExternalFilesDirs), manages Vulkan drivers
 * (Auto / Bundled Turnip / System / Custom .zip/.so), saves, presets, and launches the game.
 */
public class Launcher extends Activity {
    private static final int PICK_FOLDER = 1, PICK_PACK = 2, PICK_DRIVER = 3, EXPORT_LOG = 4, PICK_LOSSLESS = 5;
    static final String PREFS = "re2recomp";
    static final String PREF_RES = "res_mode";     // 540 | 720 | 900 | 1080 | native
    static final String PREF_PRESET = "gfx_preset"; // low | balanced | high
    static final String PREF_FPS = "fps_cap";      // 30 | 48 | 60
    static final String PREF_TOUCH = "touch_mode"; // auto | on | off
    static final String PREF_FPS_HUD = "fps_hud";
    static final String PREF_ADRENO_TURBO = "adreno_turbo";
    static final String PREF_PERF_LOG = "perf_log";
    static final String PREF_TSO = "tso_mode";          // 3 accurate (default), 2 balanced, 1 fast
    static final String PREF_PAUSE = "pause_stall";
    static final String PREF_CPU_CORES = "cpu_cores";         // auto | 6 | 4 | 8
    static final String PREF_SHADER_THREADS = "shader_threads"; // 2 | 4
    static final String PREF_ASPECT = "aspect_mode";          // full | 16_9 | 16_10 | 4_3
    static final String PREF_INTERLACED = "interlaced_mode";  // auto | on | off
    static final String PREF_GPU_PROF = "gpu_prof";
    static final String PREF_FRAME_QUEUE = "frame_queue";     // 1 | 2 | 3
    static final String PREF_TBDR_SAFE = "tbdr_safe";         // true | false
    static final String PREF_DXVK_VER = "dxvk_ver";           // 1.9.2 | 2.6.9
    static final String PREF_DXVK_ASYNC = "dxvk_async";       // gpl_async | async | off
    static final String PREF_VRAM_MB = "vram_mb";             // auto | 2048 | 3072 | 4096 | 6144
    static final String PREF_RUMBLE = "rumble_mode";          // 3=both | 1=gamepad | 2=phone | 0=off
    static final String PREF_MOUSE_SENS = "mouse_sens";       // float 0.5..2.0
    static final String PREF_TOUCH_OPACITY = "touch_opacity"; // float 0.3..1.0
    static final String PREF_TOUCH_SCALE = "touch_scale";     // float 0.8..1.3
    static final String PREF_TOUCH_LAYOUT = "touch_layout_v2";
    static final String PREF_PAD_STYLE = "pad_style";         // ps | xbox
    static final String PREF_HUD_SIZE = "hud_size";           // s | m | l
    static final String PREF_HUD_BG = "hud_bg";
    /** Items of the performance monitor, in display order. */
    static final String[] HUD_ITEMS = {"hud_fps", "hud_cpu", "hud_ram", "hud_batt", "hud_temp"};
    private static final int[] HUD_ITEM_NAMES = {R.string.hud_fps, R.string.hud_cpu, R.string.hud_ram,
            R.string.hud_batt, R.string.hud_temp};
    private static final int[] ACCENT_NAMES = {R.string.color_violet, R.string.color_blue,
            R.string.color_teal, R.string.color_red, R.string.color_orange};
    private static final String STATE_TAB = "tab", STATE_SECTION = "section";

    private Button padStyleBtn, padOpacityBtn, padScaleBtn, padResetBtn, hudSizeBtn, hudBgBtn, langBtn, gfxRow;
    private final Button[] hudItemBtns = new Button[HUD_ITEMS.length];
    private final Button[] accentBtns = new Button[5];
    private Button fgDllBtn, fgModeBtn, fgPerfBtn, fgFlowBtn, fgStatusBtn, fgRow;
    private TextView pageTitle, subTitle;
    private LinearLayout subHeader;

    @Override protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Ui.localize(base));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt(STATE_TAB, tab);
        out.putInt(STATE_SECTION, sections.indexOf(openSection));
    }

    /** Colors and language only apply to freshly built screens. */
    private void restyle(SharedPreferences.Editor change) {
        if (importer != null) { status.setText(R.string.status_wait_import); return; }
        change.commit();
        recreate();
    }

    private TextView status, helpView;
    private ProgressBar bar;
    private Button play, importBtn, packBtn, cancelBtn;
    private Button presetBtn, resBtn, fpsBtn, touchBtn, drvBtn, importDrvBtn, removeDrvBtn, clearJitBtn, copyLogBtn, exportLogBtn;
    private Button tsoBtn, pauseBtn, hudBtn, turboBtn, perfLogBtn, cpuBtn, shaderBtn, aspectBtn, interlacedBtn, gpuProfBtn, frameQueueBtn, tbdrSafeBtn;
    private Button dxvkBtn, asyncBtn, vramBtn, rumbleBtn;
    private android.os.ParcelFileDescriptor packFd;
    private GameImporter importer;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** All mounted app-specific game directories (internal + removable SD cards). */
    static List<File> allImportDirs(Activity a) {
        List<File> out = new ArrayList<>();
        File[] ext = a.getExternalFilesDirs(null);
        if (ext != null) {
            for (File f : ext) {
                if (f != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(f))) {
                    out.add(new File(f, "game"));
                }
            }
        }
        if (out.isEmpty()) {
            File def = a.getExternalFilesDir(null);
            if (def != null) out.add(new File(def, "game"));
        }
        return out;
    }

    /** All mounted OBB directories (internal + removable SD cards). */
    static List<File> allObbDirs(Activity a) {
        List<File> out = new ArrayList<>();
        File[] obbs = a.getObbDirs();
        if (obbs != null) {
            for (File f : obbs) {
                if (f != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(f))) {
                    out.add(f);
                }
            }
        }
        return out;
    }

    /** Preferred import destination: mounted volume with the most free space (prefers SD card for 23.5 GB PAK). */
    static File bestImportDir(Activity a) {
        List<File> dirs = allImportDirs(a);
        File best = dirs.get(0);
        long bestFree = GameImporter.freeBytes(best);
        for (int i = 1; i < dirs.size(); i++) {
            File cand = dirs.get(i);
            long free = GameImporter.freeBytes(cand);
            if (free > bestFree) { best = cand; bestFree = free; }
        }
        return best;
    }

    static boolean isSdCard(Activity a, File dir) {
        File[] ext = a.getExternalFilesDirs(null);
        if (ext != null && ext.length > 1) {
            String p = dir.getAbsolutePath();
            for (int i = 1; i < ext.length; i++) {
                if (ext[i] != null && p.startsWith(ext[i].getAbsolutePath())) return true;
            }
        }
        return false;
    }

    /** Locates installed game data across internal storage, removable SD card, and OBB dirs. */
    static File gameDir(Activity a) {
        for (File d : allImportDirs(a)) {
            if (GameImporter.installed(d)) return d;
        }
        for (File o : allObbDirs(a)) {
            if (GameImporter.installed(o)) return o;
        }
        File[] media = a.getExternalMediaDirs();
        if (media != null) {
            for (File m : media) {
                if (m != null) {
                    File mg = new File(m, "game");
                    if (GameImporter.installed(mg)) return mg;
                }
            }
        }
        return bestImportDir(a);
    }

    /** Accessible save directory in Android/media/<pkg>/saves with .nomedia (falls back to userDir/steam_saves). */
    @SuppressWarnings("deprecation")
    static File saveDir(Activity a) {
        File[] media = a.getExternalMediaDirs();
        if (media != null && media.length > 0 && media[0] != null
                && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(media[0]))) {
            File s = new File(media[0], "saves");
            s.mkdirs();
            try { new File(media[0], ".nomedia").createNewFile(); } catch (Exception ignored) { }
            return s;
        }
        File fallback = new File(userDir(a), "steam_saves");
        fallback.mkdirs();
        return fallback;
    }

    static File userDir(Activity a) { return new File(a.getExternalFilesDir(null), "user"); }
    static File jitCacheDir(Activity a) { return new File(userDir(a), "jit_cache"); }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        File[] list = f.listFiles();
        if (list == null) return 0L;
        long s = 0L;
        for (File c : list) s += dirSize(c);
        return s;
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] list = f.listFiles();
        if (list != null) for (File c : list) deleteRecursive(c);
        f.delete();
    }

    private String driverLabel(SharedPreferences p) {
        String mode = p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto");
        if ("turnip".equals(mode)) return getString(R.string.drv_turnip);
        if ("system".equals(mode)) return getString(R.string.drv_system);
        VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, p);
        if (cd != null) return getString(R.string.drv_custom, cd.name);
        return getString(R.string.drv_auto);
    }

    private boolean isLowRamDevice() {
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return false;
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.totalMem > 0L && mi.totalMem <= (9L << 30);
    }

    private String defaultPreset() { return "balanced"; }
    private int defaultFps() { return isLowRamDevice() ? 30 : 60; }
    private String defaultRes() {
        if (!isLowRamDevice()) return "720";
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int maxDim = Math.max(dm.widthPixels, dm.heightPixels);
        if (maxDim >= 2400) return "1080";
        if (maxDim >= 1600) return "900";
        return "720";
    }

    private void updateSettingButtons() {
        SharedPreferences p = Ui.prefs(this);

        String preset = p.getString(PREF_PRESET, defaultPreset());
        int pStr = R.string.preset_low;
        if ("balanced".equals(preset)) pStr = R.string.preset_balanced;
        else if ("high".equals(preset)) pStr = R.string.preset_high;
        presetBtn.setText(getString(R.string.setting_preset, getString(pStr)));

        String res = p.getString(PREF_RES, defaultRes());
        int resStr = R.string.res_720p;
        if ("540".equals(res)) resStr = R.string.res_540p;
        else if ("900".equals(res)) resStr = R.string.res_900p;
        else if ("1080".equals(res)) resStr = R.string.res_1080p;
        else if ("native".equals(res)) resStr = R.string.res_native;
        resBtn.setText(getString(R.string.setting_res, getString(resStr)));

        int fps = p.getInt(PREF_FPS, defaultFps());
        int fpsStr = (fps == 30) ? R.string.fps_30 : (fps == 48) ? R.string.fps_48 : R.string.fps_60;
        fpsBtn.setText(getString(R.string.setting_fps, getString(fpsStr)));

        String touch = p.getString(PREF_TOUCH, "auto");
        int tStr = R.string.touch_auto;
        if ("on".equals(touch)) tStr = R.string.touch_on;
        else if ("off".equals(touch)) tStr = R.string.touch_off;
        touchBtn.setText(getString(R.string.setting_touch, getString(tStr)));

        drvBtn.setText(getString(R.string.setting_driver, driverLabel(p)));
        VulkanDriverManager.CustomDriver selCustom = VulkanDriverManager.findSelected(this, p);
        removeDrvBtn.setVisibility(selCustom != null ? View.VISIBLE : View.GONE);

        boolean hud = p.getBoolean(PREF_FPS_HUD, false);
        hudBtn.setText(getString(R.string.setting_fps_hud, getString(hud ? R.string.opt_on : R.string.opt_off)));
        boolean turbo = p.getBoolean(PREF_ADRENO_TURBO, false);
        turboBtn.setText(getString(R.string.setting_turbo, getString(turbo ? R.string.opt_on : R.string.opt_off)));
        int tso = p.getInt(PREF_TSO, 3);
        tsoBtn.setText(getString(R.string.setting_tso, getString(tso == 1 ? R.string.tso_fast
                : tso == 2 ? R.string.tso_balanced : R.string.tso_accurate)));
        pauseBtn.setText(getString(R.string.setting_pause,
                getString(p.getBoolean(PREF_PAUSE, false) ? R.string.opt_on : R.string.opt_off)));
        boolean perf = p.getBoolean(PREF_PERF_LOG, true);
        perfLogBtn.setText(getString(R.string.setting_perf_log, getString(perf ? R.string.opt_on : R.string.opt_off)));

        String cpus = p.getString(PREF_CPU_CORES, "auto");
        cpuBtn.setText(getString(R.string.setting_cpu_cores, "auto".equals(cpus) ? getString(R.string.opt_auto) : cpus));
        String sh = p.getString(PREF_SHADER_THREADS, "2");
        shaderBtn.setText(getString(R.string.setting_shader_threads, sh));
        String asp = p.getString(PREF_ASPECT, "full");
        int aspStr = R.string.aspect_full;
        if ("16_9".equals(asp)) aspStr = R.string.aspect_16_9;
        else if ("16_10".equals(asp)) aspStr = R.string.aspect_16_10;
        else if ("4_3".equals(asp)) aspStr = R.string.aspect_4_3;
        aspectBtn.setText(getString(R.string.setting_aspect, getString(aspStr)));

        String il = p.getString(PREF_INTERLACED, "auto");
        int ilStr = R.string.opt_auto;
        if ("on".equals(il)) ilStr = R.string.opt_on;
        else if ("off".equals(il)) ilStr = R.string.opt_off;
        interlacedBtn.setText(getString(R.string.setting_interlaced, getString(ilStr)));

        boolean gprof = p.getBoolean(PREF_GPU_PROF, false);
        gpuProfBtn.setText(getString(R.string.setting_gpu_prof, getString(gprof ? R.string.opt_on : R.string.opt_off)));

        int fq = p.getInt(PREF_FRAME_QUEUE, 1);
        int fqStr = (fq == 2) ? R.string.fq_2 : (fq == 3) ? R.string.fq_3 : R.string.fq_1;
        frameQueueBtn.setText(getString(R.string.setting_frame_queue, getString(fqStr)));

        boolean tbdrSafe = p.getBoolean(PREF_TBDR_SAFE, false);
        tbdrSafeBtn.setText(getString(R.string.setting_tbdr_safe, getString(tbdrSafe ? R.string.opt_on : R.string.opt_off)));

        String dxvkVer = p.getString(PREF_DXVK_VER, "1.9.2");
        dxvkBtn.setText(getString(R.string.setting_dxvk, getString("2.6.9".equals(dxvkVer) ? R.string.dxvk_269 : R.string.dxvk_192)));

        String asyncMode = p.getString(PREF_DXVK_ASYNC, "gpl_async");
        int aStr = R.string.async_gpl;
        if ("async".equals(asyncMode)) aStr = R.string.async_only;
        else if ("off".equals(asyncMode)) aStr = R.string.async_off;
        asyncBtn.setText(getString(R.string.setting_async, getString(aStr)));

        String vram = p.getString(PREF_VRAM_MB, "auto");
        int vStr = R.string.vram_auto;
        if ("2048".equals(vram)) vStr = R.string.vram_2g;
        else if ("3072".equals(vram)) vStr = R.string.vram_3g;
        else if ("4096".equals(vram)) vStr = R.string.vram_4g;
        else if ("6144".equals(vram)) vStr = R.string.vram_6g;
        vramBtn.setText(getString(R.string.setting_vram, getString(vStr)));

        int rumble = p.getInt(PREF_RUMBLE, 3);
        int rStr = R.string.rumble_both;
        if (rumble == 1) rStr = R.string.rumble_pad;
        else if (rumble == 2) rStr = R.string.rumble_phone;
        else if (rumble == 0) rStr = R.string.rumble_off;
        rumbleBtn.setText(getString(R.string.setting_rumble, getString(rStr)));

        String style = p.getString(PREF_PAD_STYLE, "ps");
        padStyleBtn.setText(getString(R.string.setting_pad_style, "xbox".equals(style) ? "Xbox" : "PlayStation"));
        padOpacityBtn.setText(getString(R.string.pad_opacity,
                Math.round(p.getFloat(PREF_TOUCH_OPACITY, 0.75f) * 100f)));
        padScaleBtn.setText(getString(R.string.pad_scale,
                String.format(Locale.US, "%.2f\u00d7", p.getFloat(PREF_TOUCH_SCALE, 1.0f))));
        for (int i = 0; i < HUD_ITEMS.length; i++) {
            boolean on = p.getBoolean(HUD_ITEMS[i], true);
            hudItemBtns[i].setText(getString(HUD_ITEM_NAMES[i]) + "\n" + getString(on ? R.string.opt_shown : R.string.opt_hidden));
        }
        String size = p.getString(PREF_HUD_SIZE, "m");
        hudSizeBtn.setText(getString(R.string.setting_hud_size,
                getString("s".equals(size) ? R.string.size_small : "l".equals(size) ? R.string.size_large : R.string.size_medium)));
        hudBgBtn.setText(getString(R.string.setting_hud_bg,
                getString(p.getBoolean(PREF_HUD_BG, true) ? R.string.opt_on : R.string.opt_off)));
        String lang = p.getString(Ui.PREF_LANG, "system");
        String langName = "ar".equals(lang) ? "\u0627\u0644\u0639\u0631\u0628\u064a\u0629"
                : "en".equals(lang) ? "English" : "de".equals(lang) ? "Deutsch" : getString(R.string.lang_system);
        langBtn.setText(getString(R.string.setting_language, langName));
        int accent = Ui.accentIndex(this);
        for (int i = 0; i < accentBtns.length; i++) {
            int[] c = Ui.ACCENTS[i];
            GradientDrawable dot = Ui.round(this, Color.rgb(c[0], c[1], c[2]), 14);
            dot.setSize(dp(28), dp(28));
            accentBtns[i].setText((i == accent ? "\u2713  " : "") + getString(ACCENT_NAMES[i]));
            accentBtns[i].setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
        }
        if (gfxRow != null) {
            gfxRow.setText(getString(R.string.cat_display) + "\n" + getString(pStr) + " \u00b7 "
                    + getString(resStr) + " \u00b7 " + getString(fpsStr));
            Ui.twoLines(gfxRow);
        }

        boolean haveDll = FrameGen.dll(this).isFile();
        int mult = haveDll ? p.getInt(FrameGen.PREF_MULT, 0) : 0;
        String multName = mult == 0 ? getString(R.string.opt_off) : "\u00d7" + mult;
        fgDllBtn.setText("Lossless.dll\n" + getString(haveDll ? R.string.fg_dll_ready : R.string.fg_dll_pick));
        fgModeBtn.setText(getString(R.string.setting_fg_mode, multName));
        fgPerfBtn.setText(getString(R.string.setting_fg_perf,
                getString(p.getBoolean(FrameGen.PREF_PERF, true) ? R.string.opt_on : R.string.opt_off)));
        fgFlowBtn.setText(getString(R.string.setting_fg_flow, p.getInt(FrameGen.PREF_FLOW, 50)));
        String last = FrameGen.lastStatus(this);
        fgStatusBtn.setText(getString(R.string.fg_status) + "\n" + (last.isEmpty() ? getString(R.string.fg_status_none) : last));
        if (fgRow != null) {
            fgRow.setText(getString(R.string.cat_fg) + "\n" + multName);
            Ui.twoLines(fgRow);
        }

        for (Button b : new Button[] { fgDllBtn, fgModeBtn, fgPerfBtn, fgFlowBtn, fgStatusBtn, padStyleBtn, padOpacityBtn, padScaleBtn, hudSizeBtn, hudBgBtn, langBtn,
                hudItemBtns[0], hudItemBtns[1], hudItemBtns[2], hudItemBtns[3], hudItemBtns[4],
                presetBtn, resBtn, fpsBtn, touchBtn, drvBtn, tsoBtn, pauseBtn, hudBtn, turboBtn, perfLogBtn,
                cpuBtn, shaderBtn, aspectBtn, interlacedBtn, gpuProfBtn, frameQueueBtn, tbdrSafeBtn,
                dxvkBtn, asyncBtn, vramBtn, rumbleBtn }) {
            Ui.twoLines(b);
        }
    }

    private void cycleDriver() {
        SharedPreferences p = Ui.prefs(this);
        List<String> modes = new ArrayList<>();
        modes.add("auto");
        modes.add("turnip");
        modes.add("system");
        for (VulkanDriverManager.CustomDriver d : VulkanDriverManager.list(this)) {
            modes.add("custom:" + d.id);
        }
        String cur = p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto");
        int idx = modes.indexOf(cur);
        String next = modes.get((idx + 1) % modes.size());
        p.edit().putString(VulkanDriverManager.PREF_DRIVER_MODE, next).apply();
        updateSettingButtons();
    }

    private void updateJitCacheButton() {
        if (clearJitBtn == null) return;
        File u = userDir(this);
        long bytes = dirSize(jitCacheDir(this))
                + dirSize(new File(u, "dxvk_cache"))
                + dirSize(new File(u, "dxvk269_cache"))
                + dirSize(new File(u, "mesa_cache"))
                + dirSize(new File(getCacheDir(), "mesa_cache"))
                + dirSize(new File(u, "app_process64.dxvk-cache"))
                + dirSize(new File(u, "vk_pipeline.cache"));
        String sz = bytes <= 0L
                ? getString(R.string.status_jit_cache_empty)
                : String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
        clearJitBtn.setText(getString(R.string.btn_clear_jit_cache, sz));
        clearJitBtn.setEnabled(bytes > 0L);
    }

    private String readSmallFile(File f) {
        if (!f.isFile()) return "";
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 4096)];
            int n = fis.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8).trim() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private void appendDiagnosticHeader(StringBuilder sb) {
        SharedPreferences p = Ui.prefs(this);
        sb.append("=== Resident Evil 2 (Project Raccoon) Diagnostic Header ===\n");
        boolean hasAot = Re2Activity.hasBundledAot(this);
        sb.append("App: v").append(BuildConfig.VERSION_NAME)
          .append(" (code ").append(BuildConfig.VERSION_CODE)
          .append(hasAot ? ", ARM64 AOT + Lazy JIT re2jit-v4" : (BuildConfig.LAZY_JIT ? ", Lazy JIT re2jit-v4" : ", AOT")).append(")\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
          .append(" (Android ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT);
        if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != null && !Build.SOC_MODEL.isEmpty()) {
            sb.append(" / SoC ").append(Build.SOC_MODEL);
        }
        sb.append(")\n");
        sb.append("Launcher Settings: res=").append(p.getString(PREF_RES, defaultRes()))
          .append(" aspect=").append(p.getString(PREF_ASPECT, "full"))
          .append(" interlaced=").append(p.getString(PREF_INTERLACED, "auto"))
          .append(" gpuprof=").append(p.getBoolean(PREF_GPU_PROF, false))
          .append(" fq=").append(p.getInt(PREF_FRAME_QUEUE, 1))
          .append(" tbdrSafe=").append(p.getBoolean(PREF_TBDR_SAFE, false))
          .append(" dxvk=").append(p.getString(PREF_DXVK_VER, "1.9.2"))
          .append(" async=").append(p.getString(PREF_DXVK_ASYNC, "gpl_async"))
          .append(" vram=").append(p.getString(PREF_VRAM_MB, "auto"))
          .append(" rumble=").append(p.getInt(PREF_RUMBLE, 3))
          .append(" preset=").append(p.getString(PREF_PRESET, defaultPreset()))
          .append(" fps=").append(p.getInt(PREF_FPS, defaultFps()))
          .append(" driver=").append(p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto"))
          .append(" touch=").append(p.getString(PREF_TOUCH, "auto"))
          .append(" hud=").append(p.getBoolean(PREF_FPS_HUD, false))
          .append(" turbo=").append(p.getBoolean(PREF_ADRENO_TURBO, false))
          .append(" perf=").append(p.getBoolean(PREF_PERF_LOG, true))
          .append(" tso=").append(p.getInt(PREF_TSO, 3))
          .append(" pause=").append(p.getBoolean(PREF_PAUSE, false))
          .append(" cpu=").append(p.getString(PREF_CPU_CORES, "auto"))
          .append(" shaders=").append(p.getString(PREF_SHADER_THREADS, "2")).append('\n');
        VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, p);
        if (cd != null) {
            sb.append("Custom Vulkan Driver: ").append(cd.name).append(" (").append(cd.dirPath).append('/').append(cd.libName).append(")\n");
        }
        String lastDiag = readSmallFile(new File(userDir(this), "last_diag.txt"));
        if (!lastDiag.isEmpty()) {
            sb.append(lastDiag).append('\n');
        } else {
            String gpuModel = readSmallFile(new File("/sys/class/kgsl/kgsl-3d0/gpu_model"));
            if (!gpuModel.isEmpty()) sb.append("GPU: ").append(gpuModel).append('\n');
        }
        sb.append("GameDir: ").append(gameDir(this).getAbsolutePath()).append('\n');
        File jitDir = new File(userDir(this), "jit_cache");
        File[] jfs = jitDir.listFiles();
        if (jfs != null && jfs.length > 0) {
            long aotBytes = 0, ovlBytes = 0;
            for (File jf : jfs) {
                if (jf == null || !jf.isFile()) continue;
                if (jf.getName().contains("-aot-")) aotBytes += jf.length();
                else if (jf.getName().endsWith(".bin")) ovlBytes += jf.length();
            }
            sb.append("JIT Cache: AOT=").append(aotBytes / (1024 * 1024)).append(" MiB, Overlay=")
              .append(ovlBytes >= 1024 * 1024 ? (ovlBytes / (1024 * 1024)) + " MiB" : (ovlBytes / 1024) + " KiB").append('\n');
        }
        sb.append("=================================================\n");
    }

    private void appendTailFiltered(StringBuilder sb, File f, long maxBytes, String tag) {
        if (!f.isFile()) { sb.append("(not present)\n"); return; }
        long len = f.length();
        if (len <= 0L) { sb.append("(empty)\n"); return; }
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            int cap = (int) Math.min(len, maxBytes);
            if (len > cap) {
                raf.seek(len - cap);
                sb.append("[").append(tag).append("] truncated first ").append((len - cap) / 1024L).append(" KB of ").append(f.getName()).append('\n');
            }
            byte[] buf = new byte[cap];
            raf.readFully(buf);
            String text = new String(buf, StandardCharsets.UTF_8);
            String[] lines = text.split("\n");
            int start = len > cap && lines.length > 1 ? 1 : 0;
            int suppressed = 0;
            for (int i = start; i < lines.length; i++) {
                String line = lines[i];
                /* Collapse repetitive teardown/DXGI query spam so real errors stay visible */
                if (line.contains("Unknown interface query") || line.contains("DeleteCriticalSection")
                        || line.contains("VirtualFree") || line.startsWith("warn:  hp: fence sync")) {
                    suppressed++;
                    continue;
                }
                sb.append(line).append('\n');
            }
            if (suppressed > 0) sb.append("[").append(tag).append("] filtered ").append(suppressed).append(" noisy lines\n");
        } catch (Exception e) {
            sb.append("[").append(tag).append("] read error (").append(f.getName()).append("): ").append(e.getMessage()).append('\n');
        }
    }

    private void copyRuntimeLog() {
        StringBuilder sb = new StringBuilder();
        appendDiagnosticHeader(sb);
        File logFile = new File(userDir(this), "runtime.log");
        boolean hasLog = logFile.isFile() && logFile.length() > 0L;
        if (hasLog) {
            appendTailFiltered(sb, logFile, 256L * 1024L, "copy-log");
        }
        File errFile = new File(userDir(this), "stderr.log");
        if (errFile.isFile() && errFile.length() > 0L) {
            String errTail = readSmallFile(errFile);
            if (!errTail.isEmpty()) {
                sb.append("\n--- stderr / JIT ---\n").append(errTail).append('\n');
            }
        }
        String out = sb.toString();
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("re2-runtime.log", out));
            if (hasLog) status.setText(getString(R.string.status_log_copied, Math.max(1, out.length() / 1024)));
            else status.setText(R.string.status_log_empty);
        }
    }

    private String buildExportLog() {
        StringBuilder sb = new StringBuilder(65536);
        appendDiagnosticHeader(sb);
        File u = userDir(this);
        sb.append("\n=== runtime.log ===\n");
        appendTailFiltered(sb, new File(u, "runtime.log"), 2L * 1024L * 1024L, "export-log");

        File errFile = new File(u, "stderr.log");
        if (errFile.isFile() && errFile.length() > 0L) {
            sb.append("\n=== stderr.log ===\n");
            appendTailFiltered(sb, errFile, 512L * 1024L, "export-log");
        }

        File[] extras = u.listFiles((dir, name) -> {
            String lo = name.toLowerCase(Locale.US);
            return lo.startsWith("crash") || lo.startsWith("stopdump") || lo.startsWith("port-last-trap")
                    || lo.endsWith("_d3d11.log") || lo.endsWith(".dmp.txt");
        });
        if (extras != null && extras.length > 0) {
            java.util.Arrays.sort(extras, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            int count = Math.min(extras.length, 4);
            for (int i = 0; i < count; i++) {
                if (!extras[i].isFile() || extras[i].length() <= 0L) continue;
                sb.append("\n=== ").append(extras[i].getName()).append(" ===\n");
                appendTailFiltered(sb, extras[i], 256L * 1024L, "export-log");
            }
        }

        sb.append("\n=== logcat (recent process lines) ===\n");
        try {
            Process proc = new ProcessBuilder("logcat", "-d", "-t", "200", "--pid=" + android.os.Process.myPid())
                    .redirectErrorStream(true).start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int totalChars = 0;
                while ((line = br.readLine()) != null && totalChars < 65536) {
                    sb.append(line).append('\n');
                    totalChars += line.length() + 1;
                }
            }
            proc.destroy();
        } catch (Exception e) {
            sb.append("(logcat unavailable: ").append(e.getMessage()).append(")\n");
        }
        return sb.toString();
    }

    private void exportRuntimeLog() {
        String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date());
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TITLE, "re2-log-" + ts + ".txt");
        try {
            startActivityForResult(i, EXPORT_LOG);
        } catch (Exception e) {
            status.setText(getString(R.string.status_log_export_failed, String.valueOf(e.getMessage())));
        }
    }

    /* ---- Screen layout ------------------------------------------------- */

    private static final int TAB_GAMES = 0, TAB_FILES = 1, TAB_SETTINGS = 2;

    private static final class Section {
        LinearLayout box, card;
        TextView header;
        Button entry;
        int name;
    }

    private final List<Section> sections = new ArrayList<>();
    private final View[] pages = new View[3];
    private final Button[] navs = new Button[3];
    private Button modsNav;
    private LinearLayout categoryCard;
    private EditText search;
    private TextView heroState;
    private Section openSection;
    private int tab = TAB_GAMES;

    private LinearLayout vbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout card() {
        LinearLayout l = vbox();
        l.setBackground(Ui.round(this, Ui.CARD, 24));
        GradientDrawable line = Ui.round(this, Ui.LINE, 0);
        line.setSize(1, Math.max(1, dp(1)));
        l.setDividerDrawable(new InsetDrawable(line, dp(16), 0, dp(16), 0));
        l.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        return l;
    }

    private LinearLayout.LayoutParams full(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private ScrollView page(LinearLayout col, int heading) {
        col.setPadding(dp(18), dp(20), dp(18), dp(16));
        TextView t = Ui.text(this, 30, Ui.TEXT);
        t.setText(heading);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(t, 0, full(0));
        if (heading == R.string.nav_settings) pageTitle = t;
        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        return sv;
    }

    private Section section(int name, int summary, int icon, Button... rows) {
        Section s = new Section();
        s.name = name;
        s.box = vbox();
        s.header = Ui.text(this, 14, Ui.ACCENT);
        s.header.setText(name);
        s.header.setPadding(dp(8), 0, dp(8), dp(8));
        s.card = card();
        for (Button b : rows) {
            if (b != null) s.card.addView(Ui.row(b, icon), full(0));
        }
        s.box.addView(s.header);
        s.box.addView(s.card, full(0));
        s.entry = new Button(this);
        s.entry.setText(getString(name) + "\n" + getString(summary));
        Ui.row(s.entry, icon);
        Ui.twoLines(s.entry);
        s.entry.setOnClickListener(v -> { openSection = s; showSettings(); });
        categoryCard.addView(s.entry, full(0));
        sections.add(s);
        return s;
    }

    private ScrollView buildGames() {
        LinearLayout col = vbox();
        ScrollView sv = page(col, R.string.nav_games);

        LinearLayout hero = vbox();
        hero.setGravity(Gravity.BOTTOM);
        GradientDrawable art = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] { Ui.ACCENT, Ui.TILE, Color.rgb(8, 8, 12) });
        art.setCornerRadius(dp(30));
        hero.setBackground(art);
        hero.setPadding(dp(22), dp(22), dp(22), dp(20));
        hero.setMinimumHeight(dp(230));
        heroState = Ui.text(this, 14, Ui.MUTED);
        TextView name = Ui.text(this, 26, Ui.TEXT);
        name.setText(R.string.app_name);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        hero.addView(heroState);
        name.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        heroState.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        hero.addView(name);
        Ui.pill(play, Ui.ACCENT, Ui.BG);
        play.setText("\u25B6  " + getString(R.string.btn_play));
        play.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(60));
        lp.gravity = Gravity.END;
        lp.topMargin = dp(12);
        hero.addView(play, lp);
        col.addView(hero, full(16));

        LinearLayout quick = card();
        gfxRow = new Button(this);
        gfxRow.setOnClickListener(v -> openCategory(R.string.cat_display));
        quick.addView(Ui.row(gfxRow, R.drawable.ic_display), full(0));
        fgRow = new Button(this);
        fgRow.setOnClickListener(v -> openCategory(R.string.cat_fg));
        quick.addView(Ui.row(fgRow, R.drawable.ic_frames), full(0));
        Button mods = new Button(this);
        mods.setText(getString(R.string.btn_mods) + "\n" + getString(R.string.games_mods_sum));
        mods.setOnClickListener(v -> startActivity(new Intent(this, ModsActivity.class)));
        quick.addView(Ui.row(mods, R.drawable.ic_mods), full(0));
        Ui.twoLines(mods);
        col.addView(quick, full(14));
        return sv;
    }

    private ScrollView buildFiles() {
        LinearLayout col = vbox();
        ScrollView sv = page(col, R.string.nav_files);
        LinearLayout card = card();
        card.addView(Ui.row(importBtn, R.drawable.ic_folder), full(0));
        card.addView(Ui.row(packBtn, R.drawable.ic_download), full(0));
        col.addView(card, full(16));
        helpView.setPadding(dp(8), dp(16), dp(8), 0);
        col.addView(helpView);
        return sv;
    }

    private ScrollView buildSettings() {
        LinearLayout col = vbox();
        ScrollView sv = page(col, R.string.nav_settings);

        search = new EditText(this);
        search.setHint(R.string.search_settings);
        search.setSingleLine(true);
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.MUTED);
        search.setBackground(Ui.round(this, Ui.CARD, 28));
        search.setPadding(dp(18), 0, dp(18), 0);
        search.setCompoundDrawablePadding(dp(12));
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void afterTextChanged(Editable e) { showSettings(); }
        });
        LinearLayout.LayoutParams sp = full(16);
        sp.height = dp(56);
        col.addView(search, sp);

        subTitle = new TextView(this);
        subHeader = Ui.backHeader(this, subTitle, v -> { openSection = null; showSettings(); });
        col.addView(subHeader, 0, full(0));

        categoryCard = card();
        col.addView(categoryCard, full(14));

        section(R.string.cat_display, R.string.cat_display_sum, R.drawable.ic_display,
                presetBtn, resBtn, fpsBtn, aspectBtn, interlacedBtn);
        section(R.string.cat_hud, R.string.cat_hud_sum, R.drawable.ic_speed,
                hudBtn, hudItemBtns[0], hudItemBtns[1], hudItemBtns[2], hudItemBtns[3], hudItemBtns[4],
                hudSizeBtn, hudBgBtn);
        section(R.string.cat_controls, R.string.cat_controls_sum, R.drawable.ic_gamepad,
                touchBtn, padStyleBtn, padOpacityBtn, padScaleBtn, rumbleBtn, padResetBtn);
        section(R.string.cat_fg, R.string.cat_fg_sum, R.drawable.ic_frames,
                fgDllBtn, fgModeBtn, fgPerfBtn, fgFlowBtn, fgStatusBtn);
        section(R.string.cat_drivers, R.string.cat_drivers_sum, R.drawable.ic_chip,
                drvBtn, importDrvBtn, removeDrvBtn, dxvkBtn, asyncBtn);
        section(R.string.cat_perf, R.string.cat_perf_sum, R.drawable.ic_speed,
                tsoBtn, pauseBtn, turboBtn, cpuBtn, shaderBtn, vramBtn, frameQueueBtn, tbdrSafeBtn);
        Button[] look = new Button[accentBtns.length + 1];
        look[0] = langBtn;
        System.arraycopy(accentBtns, 0, look, 1, accentBtns.length);
        section(R.string.cat_look, R.string.cat_look_sum, R.drawable.ic_palette, look);
        section(R.string.cat_logs, R.string.cat_logs_sum, R.drawable.ic_logs,
                perfLogBtn, gpuProfBtn, clearJitBtn, copyLogBtn, exportLogBtn);

        Button about = new Button(this);
        about.setText("Modified and Enhanced by XHYN_PH\n" + getString(
                (!BuildConfig.LAZY_JIT || Re2Activity.hasBundledAot(this)) ? R.string.subtitle_aot : R.string.subtitle_lazy,
                BuildConfig.VERSION_NAME));
        about.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://youtube.com/@xhyn_ph"))); }
            catch (Throwable ignored) { }
        });
        section(R.string.cat_about, R.string.cat_about_sum, R.drawable.ic_info, about);
        Ui.twoLines(about);

        for (Section s : sections) col.addView(s.box, full(14));
        return sv;
    }

    private void buildScreens() {
        LinearLayout root = vbox();
        root.setBackgroundColor(Ui.BG);
        root.setFitsSystemWindows(true);

        pages[TAB_GAMES] = buildGames();
        pages[TAB_FILES] = buildFiles();
        pages[TAB_SETTINGS] = buildSettings();
        FrameLayout content = new FrameLayout(this);
        for (View v : pages) content.addView(v);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout strip = vbox();
        strip.setPadding(dp(22), dp(2), dp(22), dp(2));
        strip.addView(status);
        strip.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));
        Ui.pill(cancelBtn, Ui.TILE, Ui.TEXT);
        strip.addView(cancelBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        root.addView(strip);

        LinearLayout nav = new LinearLayout(this);
        nav.setBackground(Ui.round(this, Ui.CARD, 34));
        nav.setPadding(dp(6), dp(6), dp(6), dp(6));
        navs[TAB_GAMES] = new Button(this);
        navs[TAB_FILES] = new Button(this);
        navs[TAB_SETTINGS] = new Button(this);
        navItem(nav, navs[TAB_GAMES], R.string.nav_games, R.drawable.ic_games);
        navItem(nav, modsNav, R.string.btn_mods, R.drawable.ic_mods);
        navItem(nav, navs[TAB_FILES], R.string.nav_files, R.drawable.ic_download);
        navItem(nav, navs[TAB_SETTINGS], R.string.nav_settings, R.drawable.ic_settings);
        for (int i = 0; i < navs.length; i++) {
            final int target = i;
            navs[i].setOnClickListener(v -> {
                if (target == TAB_SETTINGS && tab == TAB_SETTINGS) openSection = null;
                showTab(target);
            });
        }
        LinearLayout.LayoutParams np = full(4);
        np.setMargins(dp(14), dp(4), dp(14), dp(10));
        root.addView(nav, np);

        setContentView(root);
        showSettings();
        showTab(tab);
    }

    private void navItem(LinearLayout nav, Button b, int label, int icon) {
        Ui.flat(b);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTextColor(Ui.MUTED);
        b.setPadding(0, dp(8), 0, dp(4));
        b.setBackground(Ui.pressable(this, Color.TRANSPARENT, 28));
        b.setCompoundDrawablesRelativeWithIntrinsicBounds(null, Ui.icon(this, icon), null, null);
        nav.addView(b, new LinearLayout.LayoutParams(0, dp(62), 1f));
    }

    private void showTab(int target) {
        tab = target;
        for (int i = 0; i < pages.length; i++) {
            boolean on = i == tab;
            pages[i].setVisibility(on ? View.VISIBLE : View.GONE);
            navs[i].setTextColor(on ? Ui.TEXT : Ui.MUTED);
            navs[i].setBackground(Ui.pressable(this, on ? Ui.TILE : Color.TRANSPARENT, 28));
        }
        if (tab == TAB_SETTINGS) showSettings();
    }

    /** Category list, one open category, or search results across all categories. */
    private void showSettings() {
        if (categoryCard == null) return;
        String q = search.getText().toString().trim().toLowerCase(Locale.getDefault());
        boolean searching = !q.isEmpty();
        categoryCard.setVisibility(!searching && openSection == null ? View.VISIBLE : View.GONE);
        boolean inside = !searching && openSection != null;
        subHeader.setVisibility(inside ? View.VISIBLE : View.GONE);
        if (inside) subTitle.setText(openSection.name);
        pageTitle.setVisibility(inside ? View.GONE : View.VISIBLE);
        search.setVisibility(inside ? View.GONE : View.VISIBLE);
        updateSettingButtons(); /* restores conditional rows before filtering */
        for (Section s : sections) s.header.setVisibility(searching ? View.VISIBLE : View.GONE);
        for (Section s : sections) {
            boolean header = searching && s.header.getText().toString().toLowerCase(Locale.getDefault()).contains(q);
            boolean any = false;
            for (int i = 0; i < s.card.getChildCount(); i++) {
                Button b = (Button) s.card.getChildAt(i);
                boolean available = b != removeDrvBtn
                        || VulkanDriverManager.findSelected(this, Ui.prefs(this)) != null;
                boolean match = !searching || header
                        || b.getText().toString().toLowerCase(Locale.getDefault()).contains(q);
                b.setVisibility(available && match ? View.VISIBLE : View.GONE);
                any |= available && match;
            }
            s.box.setVisibility(searching ? (any ? View.VISIBLE : View.GONE)
                    : (s == openSection ? View.VISIBLE : View.GONE));
        }
    }

    /** Jumps from another tab straight into one settings category. */
    private void openCategory(int name) {
        for (Section s : sections) if (s.name == name) openSection = s;
        search.setText("");
        showTab(TAB_SETTINGS);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (tab == TAB_SETTINGS && search.getText().length() > 0) { search.setText(""); return; }
        if (tab == TAB_SETTINGS && openSection != null) { openSection = null; showSettings(); return; }
        if (tab != TAB_GAMES) { showTab(TAB_GAMES); return; }
        super.onBackPressed();
    }

    static final String EXTRA_OPEN_MODS = "open_mods";

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(EXTRA_OPEN_MODS, false))
            startActivity(new Intent(this, ModsActivity.class));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!isTaskRoot() && Intent.ACTION_MAIN.equals(getIntent().getAction())
                && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish();
            return;
        }
        /* The game asked for the mod manager but this launcher had been destroyed meanwhile. */
        if (b == null && getIntent().getBooleanExtra(EXTRA_OPEN_MODS, false))
            startActivity(new Intent(this, ModsActivity.class));
        Ui.loadAccent(this);
        for (File d : allImportDirs(this)) d.mkdirs();
        userDir(this).mkdirs();
        saveDir(this);

        status = Ui.text(this, 13, Ui.MUTED);
        status.setMaxLines(3);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setVisibility(View.GONE);

        play = new Button(this);
        play.setText(R.string.btn_play);
        play.setOnClickListener(v -> startGame());
        importBtn = new Button(this);
        importBtn.setText(R.string.btn_import_folder);
        importBtn.setOnClickListener(v -> pickFolder());
        packBtn = new Button(this);
        packBtn.setText(R.string.btn_import_pack);
        packBtn.setOnClickListener(v -> pickPack());
        cancelBtn = new Button(this);
        cancelBtn.setText(R.string.btn_cancel);
        cancelBtn.setVisibility(View.GONE);
        cancelBtn.setOnClickListener(v -> { if (importer != null) importer.cancel(); });

        presetBtn = new Button(this);
        presetBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_PRESET, defaultPreset());
            String next = "low".equals(cur) ? "balanced" : "balanced".equals(cur) ? "high" : "low";
            p.edit().putString(PREF_PRESET, next).apply();
            updateSettingButtons();
        });
        resBtn = new Button(this);
        resBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_RES, defaultRes());
            String next = "720".equals(cur) ? "900" : "900".equals(cur) ? "1080" : "1080".equals(cur) ? "native" : "native".equals(cur) ? "540" : "720";
            p.edit().putString(PREF_RES, next).apply();
            updateSettingButtons();
        });
        fpsBtn = new Button(this);
        fpsBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            int cur = p.getInt(PREF_FPS, defaultFps());
            int next = (cur == 60) ? 48 : (cur == 48) ? 30 : 60;
            p.edit().putInt(PREF_FPS, next).apply();
            updateSettingButtons();
        });

        drvBtn = new Button(this);
        drvBtn.setOnClickListener(v -> cycleDriver());
        importDrvBtn = new Button(this);
        importDrvBtn.setText(R.string.btn_import_driver);
        importDrvBtn.setOnClickListener(v -> pickDriver());
        removeDrvBtn = new Button(this);
        removeDrvBtn.setText(R.string.btn_remove_driver);
        removeDrvBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, p);
            if (cd != null) {
                VulkanDriverManager.remove(this, cd.id);
                p.edit().putString(VulkanDriverManager.PREF_DRIVER_MODE, "auto").apply();
                updateSettingButtons();
                status.setText(R.string.drv_removed);
            }
        });
        touchBtn = new Button(this);
        touchBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_TOUCH, "auto");
            String next = "auto".equals(cur) ? "on" : "on".equals(cur) ? "off" : "auto";
            p.edit().putString(PREF_TOUCH, next).apply();
            updateSettingButtons();
        });

        hudBtn = new Button(this);
        hudBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            p.edit().putBoolean(PREF_FPS_HUD, !p.getBoolean(PREF_FPS_HUD, false)).apply();
            updateSettingButtons();
        });
        turboBtn = new Button(this);
        turboBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            p.edit().putBoolean(PREF_ADRENO_TURBO, !p.getBoolean(PREF_ADRENO_TURBO, false)).apply();
            updateSettingButtons();
        });
        tsoBtn = new Button(this);
        tsoBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            int tso = p.getInt(PREF_TSO, 3);
            p.edit().putInt(PREF_TSO, tso <= 1 ? 3 : tso - 1).apply();
            updateSettingButtons();
        });
        pauseBtn = new Button(this);
        pauseBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            p.edit().putBoolean(PREF_PAUSE, !p.getBoolean(PREF_PAUSE, false)).apply();
            updateSettingButtons();
        });
        perfLogBtn = new Button(this);
        perfLogBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            p.edit().putBoolean(PREF_PERF_LOG, !p.getBoolean(PREF_PERF_LOG, true)).apply();
            updateSettingButtons();
        });

        cpuBtn = new Button(this);
        cpuBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_CPU_CORES, "auto");
            String next = "auto".equals(cur) ? "6" : "6".equals(cur) ? "4" : "4".equals(cur) ? "8" : "auto";
            p.edit().putString(PREF_CPU_CORES, next).apply();
            updateSettingButtons();
        });
        shaderBtn = new Button(this);
        shaderBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_SHADER_THREADS, "2");
            String next = "2".equals(cur) ? "4" : "2";
            p.edit().putString(PREF_SHADER_THREADS, next).apply();
            updateSettingButtons();
        });
        aspectBtn = new Button(this);
        aspectBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_ASPECT, "full");
            String next = "full".equals(cur) ? "16_9" : "16_9".equals(cur) ? "16_10" : "16_10".equals(cur) ? "4_3" : "full";
            p.edit().putString(PREF_ASPECT, next).apply();
            updateSettingButtons();
        });

        interlacedBtn = new Button(this);
        interlacedBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_INTERLACED, "auto");
            String next = "auto".equals(cur) ? "on" : "on".equals(cur) ? "off" : "auto";
            p.edit().putString(PREF_INTERLACED, next).apply();
            updateSettingButtons();
        });
        gpuProfBtn = new Button(this);
        gpuProfBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            p.edit().putBoolean(PREF_GPU_PROF, !p.getBoolean(PREF_GPU_PROF, false)).apply();
            updateSettingButtons();
        });

        frameQueueBtn = new Button(this);
        frameQueueBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            int cur = p.getInt(PREF_FRAME_QUEUE, 1);
            int next = (cur == 1) ? 2 : (cur == 2) ? 3 : 1;
            p.edit().putInt(PREF_FRAME_QUEUE, next).apply();
            updateSettingButtons();
        });
        tbdrSafeBtn = new Button(this);
        tbdrSafeBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            p.edit().putBoolean(PREF_TBDR_SAFE, !p.getBoolean(PREF_TBDR_SAFE, false)).apply();
            updateSettingButtons();
        });

        dxvkBtn = new Button(this);
        dxvkBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_DXVK_VER, "1.9.2");
            String next = "2.6.9".equals(cur) ? "1.9.2" : "2.6.9";
            p.edit().putString(PREF_DXVK_VER, next).apply();
            updateSettingButtons();
        });
        asyncBtn = new Button(this);
        asyncBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_DXVK_ASYNC, "gpl_async");
            String next = "gpl_async".equals(cur) ? "async" : "async".equals(cur) ? "off" : "gpl_async";
            p.edit().putString(PREF_DXVK_ASYNC, next).apply();
            updateSettingButtons();
        });
        vramBtn = new Button(this);
        vramBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_VRAM_MB, "auto");
            String next = "auto".equals(cur) ? "2048" : "2048".equals(cur) ? "3072"
                    : "3072".equals(cur) ? "4096" : "4096".equals(cur) ? "6144" : "auto";
            p.edit().putString(PREF_VRAM_MB, next).apply();
            updateSettingButtons();
        });
        rumbleBtn = new Button(this);
        rumbleBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            int cur = p.getInt(PREF_RUMBLE, 3);
            int next = (cur == 3) ? 1 : (cur == 1) ? 2 : (cur == 2) ? 0 : 3;
            p.edit().putInt(PREF_RUMBLE, next).apply();
            updateSettingButtons();
        });
        padStyleBtn = new Button(this);
        padStyleBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            p.edit().putString(PREF_PAD_STYLE, "ps".equals(p.getString(PREF_PAD_STYLE, "ps")) ? "xbox" : "ps").apply();
            updateSettingButtons();
        });
        padOpacityBtn = new Button(this);
        padOpacityBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            float o = p.getFloat(PREF_TOUCH_OPACITY, 0.75f);
            p.edit().putFloat(PREF_TOUCH_OPACITY, o >= 0.99f ? 0.3f : Math.min(1f, o + 0.15f)).apply();
            updateSettingButtons();
        });
        padScaleBtn = new Button(this);
        padScaleBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            float z = p.getFloat(PREF_TOUCH_SCALE, 1.0f);
            p.edit().putFloat(PREF_TOUCH_SCALE, z >= 1.29f ? 0.8f : Math.min(1.3f, z + 0.1f)).apply();
            updateSettingButtons();
        });
        padResetBtn = new Button(this);
        padResetBtn.setText(R.string.pad_reset_layout);
        padResetBtn.setOnClickListener(v -> {
            Ui.prefs(this).edit().remove(PREF_TOUCH_LAYOUT).remove(PREF_TOUCH_SCALE)
                    .remove(PREF_TOUCH_OPACITY).apply();
            updateSettingButtons();
            status.setText(R.string.pad_reset_done);
        });
        for (int i = 0; i < HUD_ITEMS.length; i++) {
            final String key = HUD_ITEMS[i];
            hudItemBtns[i] = new Button(this);
            hudItemBtns[i].setOnClickListener(v -> {
                SharedPreferences p = Ui.prefs(this);
                p.edit().putBoolean(key, !p.getBoolean(key, true)).apply();
                updateSettingButtons();
            });
        }
        hudSizeBtn = new Button(this);
        hudSizeBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(PREF_HUD_SIZE, "m");
            p.edit().putString(PREF_HUD_SIZE, "s".equals(cur) ? "m" : "m".equals(cur) ? "l" : "s").apply();
            updateSettingButtons();
        });
        hudBgBtn = new Button(this);
        hudBgBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            p.edit().putBoolean(PREF_HUD_BG, !p.getBoolean(PREF_HUD_BG, true)).apply();
            updateSettingButtons();
        });
        langBtn = new Button(this);
        langBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            String cur = p.getString(Ui.PREF_LANG, "system");
            String next = "system".equals(cur) ? "ar" : "ar".equals(cur) ? "en" : "en".equals(cur) ? "de" : "system";
            restyle(p.edit().putString(Ui.PREF_LANG, next));
        });
        for (int i = 0; i < accentBtns.length; i++) {
            final int color = i;
            accentBtns[i] = new Button(this);
            accentBtns[i].setOnClickListener(v -> {
                if (color != Ui.accentIndex(this))
                    restyle(Ui.prefs(this).edit().putInt(Ui.PREF_ACCENT, color));
            });
        }
        fgDllBtn = new Button(this);
        fgDllBtn.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, PICK_LOSSLESS);
        });
        fgModeBtn = new Button(this);
        fgModeBtn.setOnClickListener(v -> {
            if (!FrameGen.dll(this).isFile()) { status.setText(R.string.fg_need_dll); return; }
            SharedPreferences p = Ui.prefs(this);
            int cur = p.getInt(FrameGen.PREF_MULT, 0);
            p.edit().putInt(FrameGen.PREF_MULT, cur == 0 ? 2 : cur == 2 ? 3 : 0).apply();
            updateSettingButtons();
        });
        fgPerfBtn = new Button(this);
        fgPerfBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            p.edit().putBoolean(FrameGen.PREF_PERF, !p.getBoolean(FrameGen.PREF_PERF, true)).apply();
            updateSettingButtons();
        });
        fgFlowBtn = new Button(this);
        fgFlowBtn.setOnClickListener(v -> {
            SharedPreferences p = Ui.prefs(this);
            int cur = p.getInt(FrameGen.PREF_FLOW, 50);
            p.edit().putInt(FrameGen.PREF_FLOW, cur >= 100 ? 25 : cur + 25).apply();
            updateSettingButtons();
        });
        fgStatusBtn = new Button(this);
        fgStatusBtn.setOnClickListener(v -> updateSettingButtons());
        if (BuildConfig.LAZY_JIT) {
            clearJitBtn = new Button(this);
            clearJitBtn.setOnClickListener(v -> {
                File u = userDir(this);
                deleteRecursive(jitCacheDir(this));
                deleteRecursive(new File(u, "dxvk_cache"));
                deleteRecursive(new File(u, "dxvk269_cache"));
                deleteRecursive(new File(u, "mesa_cache"));
                deleteRecursive(new File(getCacheDir(), "mesa_cache"));
                new File(u, "app_process64.dxvk-cache").delete();
                new File(u, "vk_pipeline.cache").delete();
                updateJitCacheButton();
                status.setText(R.string.status_jit_cache_cleared);
            });
            updateJitCacheButton();
        }
        copyLogBtn = new Button(this);
        copyLogBtn.setText(R.string.btn_copy_log);
        copyLogBtn.setOnClickListener(v -> copyRuntimeLog());
        exportLogBtn = new Button(this);
        exportLogBtn.setText(R.string.btn_export_log);
        exportLogBtn.setOnClickListener(v -> exportRuntimeLog());
        modsNav = new Button(this);
        modsNav.setText(R.string.btn_mods);
        modsNav.setOnClickListener(v -> {
            if (importer != null) return;
            if (!GameImporter.installed(gameDir(this))) { status.setText(R.string.status_no_data); return; }
            startActivity(new Intent(this, ModsActivity.class));
        });

        helpView = Ui.text(this, 13, Ui.MUTED);
        if (b != null) tab = b.getInt(STATE_TAB, TAB_GAMES);
        buildScreens();
        int open = b == null ? -1 : b.getInt(STATE_SECTION, -1);
        if (open >= 0 && open < sections.size()) { openSection = sections.get(open); showSettings(); }
        updateJitCacheButton();
        updateSettingButtons();
        refresh();
        if (getIntent().getBooleanExtra("autostart", false) && GameImporter.installed(gameDir(this))) {
            startGame();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        updateJitCacheButton();
        updateSettingButtons();
        if (play != null && importer == null) refresh();
    }

    private void refresh() {
        File target = bestImportDir(this);
        String targetKind = getString(isSdCard(this, target) ? R.string.status_source_sdcard : R.string.status_source_internal);
        File obb = getObbDir();
        helpView.setText(getString(R.string.help_text,
                targetKind,
                GameImporter.freeBytes(target) / 1e9,
                target.getAbsolutePath(),
                obb != null ? obb.getAbsolutePath() : "Android/obb/ch.plum.re2recomp",
                saveDir(this).getAbsolutePath(),
                userDir(this).getAbsolutePath()));

        File found = gameDir(this);
        boolean ok = GameImporter.installed(found);
        List<File> packSearch = new ArrayList<>(allObbDirs(this));
        packSearch.add(GameImporter.HUB_FALLBACK);
        File pack = ok ? null : GameImporter.findPack(packSearch);
        if (pack != null && importer == null) { unpack(pack, pack::delete); return; }
        play.setEnabled(ok);
        play.setAlpha(ok ? 1f : 0.45f);
        heroState.setText(ok ? R.string.hero_ready : R.string.hero_missing);
        if (ok) {
            String src;
            if (isSdCard(this, found)) src = getString(R.string.status_source_sdcard);
            else if (obb != null && found.getAbsolutePath().startsWith(obb.getAbsolutePath())) src = getString(R.string.status_source_hub);
            else src = getString(R.string.status_source_internal);
            /* Isolate the Latin path so it does not scramble right-to-left sentences. */
            status.setText(getString(R.string.status_data_found, src, "\u2066" + found.getAbsolutePath() + "\u2069"));
        } else {
            status.setText(R.string.status_no_data);
        }
    }

    private void setBusy(boolean busy) {
        play.setEnabled(!busy && GameImporter.installed(gameDir(this)));
        importBtn.setEnabled(!busy);
        packBtn.setEnabled(!busy);
        cancelBtn.setVisibility(busy ? View.VISIBLE : View.GONE);
        bar.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void unpack(File pack, Runnable afterwards) {
        setBusy(true);
        File dest = bestImportDir(this);
        importer = new GameImporter(this, dest, (file, done, total, bps) -> ui.post(() -> {
            bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            String rate = bps > 0 ? String.format(Locale.ROOT, " (%.0f MB/s)", bps / 1e6) : "";
            status.setText(getString(R.string.progress_extracting, file, done / 1e9, total / 1e9, rate));
        }));
        final GameImporter imp = importer;
        final android.os.ParcelFileDescriptor pfd = packFd;
        new Thread(() -> {
            GameImporter.Result r;
            if (pfd != null) {
                try (java.io.FileInputStream fis = new java.io.FileInputStream(pfd.getFileDescriptor())) {
                    r = imp.extractPack(fis.getChannel(), afterwards);
                } catch (Exception e) {
                    r = new GameImporter.Result(false, getString(R.string.imp_extract_failed, String.valueOf(e.getMessage())));
                }
            } else {
                r = imp.extractPack(pack, afterwards);
            }
            final GameImporter.Result res = r;
            ui.post(() -> {
                importer = null;
                if (packFd != null) { try { packFd.close(); } catch (Exception ignored) { } packFd = null; }
                setBusy(false);
                refresh();
                boolean ok = GameImporter.installed(gameDir(this));
                play.setEnabled(ok);
                status.setText(ok ? getString(R.string.status_ready_to_play, res.message) : res.message);
            });
        }, "unpack").start();
    }

    private void startGame() {
        SharedPreferences p = Ui.prefs(this);
        Intent i = new Intent(this, Re2Activity.class);
        i.putExtra("game_dir", gameDir(this).getAbsolutePath());
        i.putExtra("user_dir", userDir(this).getAbsolutePath());
        i.putExtra("save_dir", saveDir(this).getAbsolutePath());
        i.putExtra("res_mode", p.getString(PREF_RES, defaultRes()));
        i.putExtra("gfx_preset", p.getString(PREF_PRESET, defaultPreset()));
        i.putExtra("fps_cap", p.getInt(PREF_FPS, defaultFps()));
        i.putExtra("touch_mode", p.getString(PREF_TOUCH, "auto"));
        i.putExtra("fps_hud", p.getBoolean(PREF_FPS_HUD, false));
        i.putExtra("adreno_turbo", p.getBoolean(PREF_ADRENO_TURBO, false));
        i.putExtra("perf_log", p.getBoolean(PREF_PERF_LOG, true));
        i.putExtra("tso_mode", p.getInt(PREF_TSO, 3));
        i.putExtra("pause_stall", p.getBoolean(PREF_PAUSE, false));
        i.putExtra("cpu_cores", p.getString(PREF_CPU_CORES, "auto"));
        i.putExtra("shader_threads", p.getString(PREF_SHADER_THREADS, "2"));
        i.putExtra("aspect_mode", p.getString(PREF_ASPECT, "full"));
        i.putExtra("interlaced_mode", p.getString(PREF_INTERLACED, "auto"));
        i.putExtra("gpu_prof", p.getBoolean(PREF_GPU_PROF, false));
        i.putExtra("frame_queue", p.getInt(PREF_FRAME_QUEUE, 1));
        i.putExtra("tbdr_safe", p.getBoolean(PREF_TBDR_SAFE, false));
        String overrideDxvk = getIntent() != null ? getIntent().getStringExtra("dxvk_ver") : null;
        i.putExtra("dxvk_ver", overrideDxvk != null ? overrideDxvk : p.getString(PREF_DXVK_VER, "1.9.2"));
        i.putExtra("dxvk_async", p.getString(PREF_DXVK_ASYNC, "gpl_async"));
        i.putExtra("vram_mb", p.getString(PREF_VRAM_MB, "auto"));
        i.putExtra("rumble_mode", p.getInt(PREF_RUMBLE, 3));
        i.putExtra("mouse_sens", p.getFloat(PREF_MOUSE_SENS, 1.0f));
        VulkanDriverManager.CustomDriver cd = VulkanDriverManager.findSelected(this, p);
        if (cd != null) {
            i.putExtra("vk_driver", "custom");
            i.putExtra("vk_dir", cd.dirPath);
            i.putExtra("vk_lib", cd.libName);
            i.putExtra("vk_name", cd.name);
        } else {
            i.putExtra("vk_driver", p.getString(VulkanDriverManager.PREF_DRIVER_MODE, "auto"));
        }
        startActivity(i);
    }

    private void pickPack() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/zip", "application/x-zip-compressed", "application/octet-stream" });
        startActivityForResult(i, PICK_PACK);
    }

    private void pickDriver() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, PICK_DRIVER);
    }

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(i, PICK_FOLDER);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == EXPORT_LOG && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            new Thread(() -> {
                try {
                    byte[] payload = buildExportLog().getBytes(StandardCharsets.UTF_8);
                    try (java.io.OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                        if (os == null) throw new java.io.IOException("openOutputStream returned null");
                        os.write(payload);
                        os.flush();
                    }
                    int kb = Math.max(1, (payload.length + 1023) / 1024);
                    ui.post(() -> status.setText(getString(R.string.status_log_exported, kb)));
                } catch (Exception e) {
                    ui.post(() -> status.setText(getString(R.string.status_log_export_failed, String.valueOf(e.getMessage()))));
                }
            }, "log-export").start();
            return;
        }
        if (req == PICK_LOSSLESS && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            new Thread(() -> {
                String msg;
                try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                    msg = getString(FrameGen.importDll(this, in) ? R.string.fg_dll_ready : R.string.fg_dll_bad);
                } catch (Exception e) {
                    msg = getString(R.string.mods_failed, String.valueOf(e.getMessage()));
                }
                final String shown = msg;
                ui.post(() -> { status.setText(shown); updateSettingButtons(); });
            }).start();
        }
        if (req == PICK_DRIVER && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            new Thread(() -> {
                try {
                    VulkanDriverManager.CustomDriver drv = VulkanDriverManager.importUri(this, uri);
                    Ui.prefs(this).edit()
                            .putString(VulkanDriverManager.PREF_DRIVER_MODE, "custom:" + drv.id).apply();
                    ui.post(() -> {
                        updateSettingButtons();
                        status.setText(getString(R.string.drv_imported, drv.name));
                    });
                } catch (Exception e) {
                    ui.post(() -> status.setText(getString(R.string.drv_import_failed, String.valueOf(e.getMessage()))));
                }
            }, "drv-import").start();
            return;
        }
        if (req == PICK_PACK && res == RESULT_OK && data != null && data.getData() != null) {
            Uri doc = data.getData();
            try {
                packFd = getContentResolver().openFileDescriptor(doc, "r");
                if (packFd == null) { status.setText(R.string.status_pack_unreadable); return; }
                unpack(null, () -> {
                    try { android.provider.DocumentsContract.deleteDocument(getContentResolver(), doc); } catch (Exception ignored) { }
                });
            } catch (Exception e) {
                status.setText(getString(R.string.status_pack_unreadable_err, String.valueOf(e.getMessage())));
            }
            return;
        }
        if (req != PICK_FOLDER || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        setBusy(true);
        File dest = bestImportDir(this);
        importer = new GameImporter(this, dest, (file, done, total, bps) -> ui.post(() -> {
            bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            String rate = bps > 0 ? String.format(Locale.ROOT, " (%.0f MB/s)", bps / 1e6) : "";
            status.setText(getString(R.string.progress_copying, file, done / 1e9, total / 1e9, rate));
        }));
        new Thread(() -> {
            GameImporter.Result r = importer.importTree(tree);
            ui.post(() -> {
                importer = null;
                setBusy(false);
                refresh();
                if (!r.ok || !GameImporter.installed(gameDir(this))) status.setText(r.message);
                else status.setText(getString(R.string.status_ready_to_play, r.message));
            });
        }, "import").start();
    }
}
