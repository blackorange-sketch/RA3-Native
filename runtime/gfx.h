// OpenGL ES / EGL layer shared by the Android shell (console overlay) and the Direct3D 9 translation.
// One EGL context exists; the thread that owns it (initially the platform thread, later the game's render thread)
// is the only one allowed to issue GL calls. On non-Android builds everything is a stub.
#pragma once
#include <cstdint>

namespace gfx
{
#ifdef __ANDROID__
void setWindow(void* aNativeWindow);        // platform thread: window created (non-null) or destroyed (null)
bool ready();                               // a window surface exists
int width();
int height();
bool acquire();                             // make the calling thread the GL owner (waits for the platform thread to let go)
void servicePlatform();                     // platform thread: call regularly; releases the context when the game wants it
void postOverlay(const uint32_t* rgba, int w, int h);   // console picture (shown while the game draws nothing)
void drawOverlayAndPresent();               // platform thread, when it owns the context
bool ownedByGame();
bool vulkan();                // the Vulkan renderer runs (vkb.h); no EGL context exists then
bool isOwner();               // the calling thread currently has the context current
void release();               // the owning game thread gives the context up (end of frame) so another game thread can take it
// per-frame hooks for the D3D layer (game thread)
void beginFrame();
void swap(int64_t done);      // present the window surface (game thread, after it drew the frame); done: frameDone() of this frame
void drawOverlay();           // paint the console picture over the current frame
// frame pacing (launcher: FRAME PACING): framePace() at the game's Present notes when the frame was done; the swap
// asks the screen to show it some time later (takePresentTime), on a steady cadence, so frames reach the screen
// evenly. That time adapts: notePresented() reports when a frame could have been shown at the earliest, and the
// delay grows to cover the slow frames and shrinks back when the GPU has room. noteSwap() measures how even (logged).
void framePace();
int64_t frameDone();                    // when framePace() was last called (game thread); 0: pacing off
void noteSwap();
int64_t takePresentTime(uint64_t id, int64_t done);   // the swap side: when to show frame `id` (CLOCK_MONOTONIC ns), 0: as soon as ready
void notePresented(uint64_t id, int64_t actual, int64_t earliest);   // the screen showed frame `id`; earliest 0: unknown
void noteAcquire(int64_t ns);           // how long the frame waited for a free screen image (logged)
void noteRefresh(int64_t ns);           // one refresh of the screen (ns)
#else
inline void setWindow(void*) {}
inline bool ready() { return false; }
inline int width() { return 0; }
inline int height() { return 0; }
inline bool acquire() { return false; }
inline void servicePlatform() {}
inline void postOverlay(const uint32_t*, int, int) {}
inline void drawOverlayAndPresent() {}
inline bool ownedByGame() { return false; }
inline bool vulkan() { return false; }
inline bool isOwner() { return false; }
inline void release() {}
inline void beginFrame() {}
inline int64_t frameDone() { return 0; }
inline void swap(int64_t) {}
inline void drawOverlay() {}
inline void framePace() {}
inline void noteSwap() {}
inline int64_t takePresentTime(uint64_t) { return 0; }
inline void notePresented(uint64_t, int64_t, int64_t) {}
inline void noteRefresh(int64_t) {}
#endif
}
