# Vulkan renderer — plan

Goal: a second renderer on Vulkan next to the OpenGL ES one, chosen in the launcher
(**RENDERER: OPENGL / VULKAN (EXPERIMENTAL)**), with OpenGL as the fallback when Vulkan cannot start.

Expected gain (measured baseline, Snapdragon 8 Gen 2, 1080p Ultra, battle): render thread ~12 ms → 5–6 ms a frame
(far less driver work per call), GPU 10–20% less (explicit load/store of render targets on a tiled GPU). The game
stays at its 30 fps; the gain is heat, battery and headroom for weaker phones.

## How the renderer is built today

- `d3d9.cpp`, `d3d9_dev.cpp`, `d3d9_fx.cpp`: the Direct3D 9 / D3DX emulation. Device state lives in `dev`; textures
  and buffers are `Obj`s whose contents are versioned (`ver`) and pulled into the GPU lazily at draw time.
- The renderer's API (`d3d9.h`, namespace `glr`) is small: `init`, `ready`, `clear`, `draw`, `present`,
  `resizeBackBuffer`, `stretchRect`, `destroy`, `rtSize`, `frameNo`, `targetIsBack`.
- `d3d9_gl.cpp` implements it on OpenGL ES 3, and mixes two kinds of code:
  - Direct3D-level logic that any renderer needs: HUD scaling (`uiScaleFor`, `uiUnmapImpl`), DXT decoding and the
    ETC2 path, draw merging decisions, the wide-screen side bars, health reports, frame traces, resource reclaim;
  - OpenGL calls.
- `d3d9_sh.h` translates shader bytecode to GLSL; `glrec.*` records GL calls on the game threads and replays them
  on the render thread.

## Stages

### 0. Separation (no Vulkan yet)
- Renderer choice: `rt::config.renderer` (launcher option), a dispatcher in front of the `glr` API.
- Move the Direct3D-level logic out of `d3d9_gl.cpp` into shared files, so the Vulkan renderer reuses it instead of
  copying it: HUD scaling, texture decoding, draw merging signatures, side bars, health/trace helpers.
- The game must look and run exactly as before (checked with the usual profile runs).

### 1. Vulkan starts
- Instance, device, swapchain on the Android window; clear, present with the letterbox / side bars, the on-screen
  buttons. Falls back to OpenGL when initialisation fails (logged).

### 2. Shaders
- The translator gets a Vulkan dialect (`layout(set, binding)`, y flipped by a negative viewport height instead of
  `u_flip`); GLSL → SPIR-V with glslang built into the app.
- Shader constants in a ring of uniform buffers (dynamic offsets), textures through descriptor sets (push
  descriptors where available). SPIR-V and `VkPipelineCache` cached on disk.

### 3. Resources
- Textures: DXT as BC where supported (Adreno), the existing ETC2 / RGBA8 paths elsewhere (Mali); uploads through a
  staging ring.
- Vertex / index buffers: static buffers, persistently mapped rings for dynamic ones.
- Render targets and depth buffers in the formats the game asks for.

### 4. Pipelines
- Direct3D 9 state (blend, depth, stencil, cull, vertex layout, target formats) → pipeline key → cached pipeline;
  viewport, scissor, depth bias, stencil reference and blend constant as dynamic state, extended dynamic state where
  the driver has it.
- Milestone: menus, the Flash interface and videos render through Vulkan.

### 5. Render passes
- Dynamic rendering with explicit `loadOp` / `storeOp` from what the game clears and what is not needed after a
  frame; StretchRect, mip generation, the bloom half-size copy, queries.
- Milestone: battles render through Vulkan.

### 6. Parity with OpenGL
- Pre-rotation: render in the display's natural orientation (`preTransform` = the surface's current transform) so
  the compositor does not have to turn every frame (stage 1 presents unrotated; the driver reports SUBOPTIMAL).
- HUD scaling, blurred menu side bars, tooltips, screenshots / dumps, GPU timing (timestamp queries).
- Compare the same scenes with OpenGL: bloom, water, shadows, fog of war.

### 7. Speed and testing
- Same battles with `ra3_prof` on both renderers; Mali devices when testers are found; released as an experimental
  option. Vulkan becomes the default only after a few releases without problems.

## Risks
- Vulkan driver bugs on older phones → OpenGL stays available and is the fallback.
- First-run pauses while pipelines are built → disk caches.
- APK a few MB larger (glslang).

## Progress
- [x] Plan
- [x] 0. Separation — HUD scaling, side bars, on-screen buttons (`d3d9_ui.cpp`), DXT decoding and cache files
  (`d3d9_tex.cpp`), renderer choice (`renderer=` in launcher.cfg or `/sdcard/ra3_vulkan`, decided at the first window
  in `gfx_gles.cpp`)
- [ ] 1. Vulkan starts — written (`vkb.cpp`: device, swapchain, black frame, console picture, buttons as clears,
  fallback to OpenGL ES); waiting for the test on a phone. The launcher option comes once the game draws something.
- [ ] 2. Shaders — written: Vulkan dialect (`shdr::composeVk`; all 710 shader passes of the game's effects compile
  with glslang on the host), glslang 15.0.0 built into the app, SPIR-V cache (`vksh.cpp`); in Vulkan mode every
  shader the game creates is compiled in the background and counted in the log. Pipeline/descriptor layout: stage 4
- [ ] 3-5. Resources, pipelines, render passes — first version written (`d3d9_vk.cpp`, VMA in `third_party/vma`):
  textures (BC on Adreno), buffers with a per-frame ring, pipelines on dynamic state, dynamic rendering, StretchRect,
  auto mip maps, present with letterbox and buttons; not yet: blurred side bars, bloom half-size copy, draw merging,
  GPU timing, load/store optimisation. Found on Adreno: no USCALED/SSCALED vertex formats (such streams are
  rewritten as floats on the CPU for now; integer inputs converted in the shader would be cheaper), the dynamic
  front face is ignored (static in the pipeline). Diagnostics: /sdcard/ra3_vkdump (every pass of one frame as BMP)
- [ ] 3. Resources
- [ ] 4. Pipelines
- [ ] 5. Render passes
- [ ] 6. Parity
- [ ] 7. Speed and testing
  - Battle on Adreno 740: GPU 32-33 ms per frame vs 16-17 ms with OpenGL; the gap is spread over all passes
    (shadow map 2.4 vs 0.5 ms, depth prepass 2-3 vs 0.7 ms), so it looks like per-draw cost. Done: copies as draws
    instead of vkCmdBlitImage, World matrix in push constants (fewer UBO bytes per draw).
  - The GPU sat at 295 of 719 MHz in Vulkan mode: the Android performance hint session (ADPF) and the fast-core
    pinning were only done by the OpenGL present. With both, the GPU load matches OpenGL (about 78% busy at the same
    clock at 30 fps); OpenGL's timer queries simply miss part of the tiled work (17 vs 26 ms measured).
  - Pre-rotation of the swapchain (the compositor no longer turns every frame), recording thread, draw merging,
    copies avoided by swapping images, store ops decided after the pass (PassStore: attachments overwritten before
    being read are not written back; depth images cleared at the start of every frame not stored at its end).
  - Performance overlay (launcher PERFORMANCE OVERLAY or /sdcard/ra3_overlay): frame time average / worst, GPU
    time per frame, renderer CPU (Vulkan) under the FPS counter. Works with OpenGL too (timer queries).

## The 3D scaled, the interface sharp (render resolution with Vulkan)

With RENDER RESOLUTION below 100% and the Vulkan renderer the game keeps the screen's resolution (Options.ini gets the
native size) and only the renderer scales: every render target of the screen's size is created at the chosen share
(VTex::ss), viewports, scissors, clear rectangles and StretchRect rectangles follow, and pixel shaders that read their
position (vPos) get it in the game's pixels. The back buffer has a scaled twin: the frame's first interface draw (Apt or
video vertex shader) upscales it into the full-size back buffer with the launcher's upscaler, and the interface draws at
full size. Draws after that which test depth use the scaled depth resized to full size (upDepth, a depth-writing blit).
The OpenGL renderer keeps the old way (the whole game at the lower resolution).

Also: a full-screen effect that redraws its whole target from the copy of that target skips the copy back (1.2 ms at
2690x1260, /sdcard/ra3_noskipback), and the bloom bright-pass reads a quarter-size copy when its target is small enough
(/sdcard/ra3_noquarter).
