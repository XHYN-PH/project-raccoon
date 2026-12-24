# LSFG frame generation (GPL-3.0, lsfg/LICENSE) and DXVK's DXBC -> SPIR-V translator (zlib, dxbc/LICENSE.md):
# libhp_lsfg.so, opened with dlopen by hp_fg.cpp only when the player switched frame generation on.
cmake_minimum_required(VERSION 3.18)
project(hp_lsfg CXX)
file(GLOB SOURCES lsfg/*.cpp dxbc/src/dxbc/*.cpp dxbc/src/spirv/*.cpp dxbc/src/util/*.cpp)
add_library(hp_lsfg SHARED ${SOURCES})
set_target_properties(hp_lsfg PROPERTIES CXX_STANDARD 17)
target_include_directories(hp_lsfg PRIVATE lsfg dxbc/include/dxbc dxbc/include/spirv dxbc/include/util dxbc/include/dxvk)
target_compile_options(hp_lsfg PRIVATE -O3 -fexceptions -frtti -fvisibility=hidden -w -DNDEBUG -DVK_NO_PROTOTYPES=1
  -DVK_USE_PLATFORM_ANDROID_KHR -include ${CMAKE_CURRENT_SOURCE_DIR}/lsfg/lsfg_log_redirect.h)
target_link_options(hp_lsfg PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(hp_lsfg PRIVATE log)
