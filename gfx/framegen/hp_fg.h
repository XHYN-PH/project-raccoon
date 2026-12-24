#pragma once

#ifdef __cplusplus
extern "C" {
#endif

/* Returns the vkGetInstanceProcAddr DXVK should use. With frame generation switched off (no HP_FG_MULT /
 * HP_FG_DLL in the environment) this is `gipa` itself, unchanged and possibly NULL. */
void* hp_fg_wrap_gipa(void* gipa);

#ifdef __cplusplus
}
#endif
