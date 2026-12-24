# Third-Party Notices

This repository contains clean-room runtime, launcher, build tooling, and JIT glue code licensed under the MIT License (see `LICENSE`). It contains **no** copyrighted game binaries or game assets from *RE Engine (2019)* (all rights belong to their respective owners).

Building the Android APK fetches and links the following open-source third-party projects:

## Cranelift (`cranelift-codegen`, `cranelift-frontend`)
- **Project**: Bytecode Alliance / Wasmtime — <https://github.com/bytecodealliance/wasmtime>
- **License**: Apache License 2.0 with LLVM Exception
- **Usage**: On-device x86-64 → ARM64 / x86-64 code generation in the clean-room Lazy JIT (`jit/`).

## `iced-x86`
- **Project**: <https://github.com/icedland/iced>
- **License**: MIT License
- **Usage**: x86-64 instruction decoding in `jit/`.

## DXVK Native 1.9.2b
- **Project**: <https://github.com/Joshua-Ashton/dxvk-native> (upstream <https://github.com/doitsujin/dxvk>)
- **License**: zlib/libpng License
- **Usage**: Direct3D 11 & DXGI translation layer over Vulkan (with Android WSI in `gfx/dxvk/`).

## SDL3 (3.2.12)
- **Project**: <https://github.com/libsdl-org/SDL>
- **License**: zlib License
- **Usage**: Android Activity/window lifecycle, touch/mouse/gamepad input, and audio playback (`android/`).

## `libadrenotools`
- **Project**: <https://github.com/bylaws/libadrenotools>
- **License**: BSD-2-Clause License
- **Usage**: Custom Vulkan driver loading on Android (Auto-Turnip on Adreno 6xx and user-imported `.zip`/`.so` drivers).

## Mesa Turnip (Freedreno Vulkan Driver)
- **Project**: Mesa 3D (<https://gitlab.freedesktop.org/mesa/mesa>) / AdrenoToolsDrivers packaging
- **License**: MIT License
- **Usage**: Optional bundled open-source Vulkan driver for Qualcomm Adreno 6xx GPUs (`libvulkan_turnip.so`).

## `stb_vorbis` / `stb`
- **Project**: <https://github.com/nothings/stb>
- **License**: MIT / Public Domain (Unlicense)
- **Usage**: Optional runtime utility headers.

## Game Trademarks & Copyright
All third-party engine and title trademarks belong to their respective owners. This is an independent, unofficial open-source compatibility project and is not affiliated with or endorsed by the original rights holders You must own a legal PC copy of the game (Steam DX11 non-RT branch) to supply the game files.

## LSFG frame-generation engine (GPL-3.0)
- **Where**: `gfx/framegen/lsfg/`, built into the separate library `libhp_lsfg.so` and opened with `dlopen` only when frame generation is switched on.
- **Origin**: copied from Machlator (<https://github.com/K1rAQu/Machlator>, `runtime/third_party/lsfg`), which took it from Bannerlator (<https://github.com/The412Banner/bannerlator>), ported from WinNative; the port is credited to Camille LaVey / the Eden Emulator Project and follows lsfg-vk.
- **License**: GNU General Public License, version 3 (`gfx/framegen/lsfg/LICENSE`). An APK that contains this library is distributed under the GPL-3.0 as a whole.
- The Lossless Scaling shaders are **not** included; they are read from the user's own `Lossless.dll`.

## DXVK DXBC to SPIR-V translator
- **Where**: `gfx/framegen/dxbc/` (part of `libhp_lsfg.so`), from DXVK, via Machlator.
- **License**: zlib License (`gfx/framegen/dxbc/LICENSE.md`).
