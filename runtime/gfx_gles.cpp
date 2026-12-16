// EGL/GLES3 backend (Android only).
#ifdef __ANDROID__
#include "gfx.h"

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/native_window.h>
#include <unistd.h>
#include <sys/syscall.h>
#ifndef gettid
#define gettid() ((int)syscall(SYS_gettid))
#endif

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <chrono>
#include <condition_variable>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "pacelevel.h"
#include "rt.h"
#include "vkb.h"

namespace gfx
{
namespace
{
std::mutex mu;                       // protects the fields below (not GL itself)
std::condition_variable cv;
EGLDisplay dpy = EGL_NO_DISPLAY;
EGLConfig cfg = nullptr;
EGLContext ctx = EGL_NO_CONTEXT;
EGLSurface surf = EGL_NO_SURFACE;
ANativeWindow* win = nullptr;
int surfW = 0, surfH = 0;
std::atomic<uint32_t> surfGen{0};    // bumped whenever the surface changes
std::thread::id owner;               // thread the context is current on
bool ownerIsGame = false;
bool wantGame = false;
bool curValid = false;
uint32_t curGen = 0;

std::vector<uint32_t> overlay;       // posted console picture
int ovW = 0, ovH = 0;
bool ovDirty = false;

GLuint ovProg = 0, ovTex = 0;

// Vulkan (experimental, docs/VULKAN_PLAN.md): chosen once, at the first window; then no EGL surface is made at all
bool vkMode = false, vkDecided = false;

void egl(const char* what)
{
	EGLint e = eglGetError();
	if (e != EGL_SUCCESS) rt::log("EGL: %s failed (0x%x)", what, e);
}

bool makeCurrentHere()
{
	if (surf == EGL_NO_SURFACE) { eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, ctx); return false; }
	if (!eglMakeCurrent(dpy, surf, surf, ctx)) { egl("eglMakeCurrent"); return false; }
	curGen = surfGen;
	eglQuerySurface(dpy, surf, EGL_WIDTH, &surfW);
	eglQuerySurface(dpy, surf, EGL_HEIGHT, &surfH);
	return true;
}

GLuint compile(GLenum type, const char* src)
{
	GLuint s = glCreateShader(type);
	glShaderSource(s, 1, &src, nullptr);
	glCompileShader(s);
	GLint ok = 0;
	glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
	if (!ok) { char buf[512]; glGetShaderInfoLog(s, sizeof buf, nullptr, buf); rt::log("GL shader error: %s", buf); }
	return s;
}

void initOverlayGL()
{
	if (ovProg) return;
	const char* vs = "#version 300 es\nout vec2 uv;\nvoid main(){ vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2); uv = vec2(p.x, 1.0 - p.y); gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0); }\n";
	const char* fs = "#version 300 es\nprecision mediump float;\nin vec2 uv;\nuniform sampler2D t;\nout vec4 o;\nvoid main(){ o = texture(t, uv); }\n";
	GLuint v = compile(GL_VERTEX_SHADER, vs), f = compile(GL_FRAGMENT_SHADER, fs);
	ovProg = glCreateProgram();
	glAttachShader(ovProg, v);
	glAttachShader(ovProg, f);
	glLinkProgram(ovProg);
	glGenTextures(1, &ovTex);
	glBindTexture(GL_TEXTURE_2D, ovTex);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
}

void drawOverlayImpl()   // caller owns the context
{
	std::lock_guard<std::mutex> l(mu);
	if (overlay.empty()) return;
	initOverlayGL();
	glDisable(GL_DEPTH_TEST); glDisable(GL_BLEND); glDisable(GL_CULL_FACE); glDisable(GL_SCISSOR_TEST);
	glColorMask(1, 1, 1, 1);
	glViewport(0, 0, surfW, surfH);
	glUseProgram(ovProg);
	glActiveTexture(GL_TEXTURE0);
	glBindTexture(GL_TEXTURE_2D, ovTex);
	glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
	if (ovDirty) { glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, ovW, ovH, 0, GL_RGBA, GL_UNSIGNED_BYTE, overlay.data()); ovDirty = false; }
	glUniform1i(glGetUniformLocation(ovProg, "t"), 0);
	glBindVertexArray(0);
	glDrawArrays(GL_TRIANGLES, 0, 3);
}
}   // namespace

void setWindow(void* w)
{
	std::lock_guard<std::mutex> l(mu);
	if (!vkDecided && w)
	{
		vkDecided = true;
		if (vkb::wanted())
		{
			if (vkb::setWindow(w)) { vkMode = true; win = (ANativeWindow*)w; surfGen++; rt::log("renderer: Vulkan (experimental)"); return; }
			rt::log("renderer: Vulkan cannot start (%s), using OpenGL ES", vkb::failure());
			vkb::setWindow(nullptr);
		}
		else rt::log("renderer: OpenGL ES");
	}
	if (vkMode)
	{
		win = (ANativeWindow*)w;
		surfGen++;
		if (!vkb::setWindow(w) && w) rt::log("vulkan: no swapchain for the new window (%s)", vkb::failure());
		return;
	}
	if (!w)
	{
		if (surf != EGL_NO_SURFACE)
		{
			if (!ownerIsGame) { eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT); curValid = false; }
			eglDestroySurface(dpy, surf);
			surf = EGL_NO_SURFACE;
			surfGen++;
		}
		win = nullptr;
		return;
	}
	win = (ANativeWindow*)w;
	if (dpy == EGL_NO_DISPLAY)
	{
		dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
		eglInitialize(dpy, nullptr, nullptr);
		const EGLint ca[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
			EGL_ALPHA_SIZE, 8, EGL_DEPTH_SIZE, 24, EGL_STENCIL_SIZE, 8, EGL_NONE};
		EGLint n = 0;
		if (!eglChooseConfig(dpy, ca, &cfg, 1, &n) || n < 1)
		{
			const EGLint cb[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_NONE};
			eglChooseConfig(dpy, cb, &cfg, 1, &n);
		}
		const EGLint xa[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
		ctx = eglCreateContext(dpy, cfg, EGL_NO_CONTEXT, xa);
		egl("eglCreateContext");
	}
	surf = eglCreateWindowSurface(dpy, cfg, win, nullptr);
	egl("eglCreateWindowSurface");
	surfGen++;
	if (surf == EGL_NO_SURFACE) return;
	if (ownerIsGame)
	{
		eglQuerySurface(dpy, surf, EGL_WIDTH, &surfW);
		eglQuerySurface(dpy, surf, EGL_HEIGHT, &surfH);
		rt::log("EGL: new surface %dx%d (the game thread picks it up at the next present)", surfW, surfH);
		return;
	}
	owner = std::this_thread::get_id();
	curValid = makeCurrentHere();
	#if __has_include("build_id.h")
	#include "build_id.h"
	#ifndef RA3_VERSION
	#define RA3_VERSION ""
	#endif
	rt::log("build %.8s %s", RA3_BUILD_ID, RA3_VERSION);
	#endif
	rt::log("EGL: surface %dx%d, GL %s / %s", surfW, surfH, (const char*)glGetString(GL_VERSION), (const char*)glGetString(GL_RENDERER));
}

bool ready() { if (vkMode) return vkb::ready(); std::lock_guard<std::mutex> l(mu); return surf != EGL_NO_SURFACE; }
int width() { return vkMode ? vkb::width() : surfW; }
int height() { return vkMode ? vkb::height() : surfH; }
bool vulkan() { return vkMode; }
bool ownedByGame() { return ownerIsGame; }
static std::atomic<int> ownerTid{0};
bool isOwner() { if (vkMode) return ownerIsGame; static thread_local int t = (int)gettid(); return ownerIsGame && ownerTid.load() == t; }
void release()
{
	std::unique_lock<std::mutex> l(mu);
	if (vkMode || !ownerIsGame || owner != std::this_thread::get_id()) return;
	eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
	curValid = false;
	owner = std::thread::id();
	ownerTid = 0;
	cv.notify_all();
}

bool acquire()
{
	std::unique_lock<std::mutex> l(mu);
	if (vkMode) { ownerIsGame = true; return vkb::ready(); }   // no context to hand over: the game takes the screen from the console
	if (surf == EGL_NO_SURFACE) return false;
	if (ownerIsGame && owner == std::this_thread::get_id()) return true;
	wantGame = true;
	// the platform thread releases the context in servicePlatform()
	if (!cv.wait_for(l, std::chrono::seconds(3), [] { return !curValid || owner == std::thread::id(); }))
		rt::log("EGL: platform thread did not release the context");
	wantGame = false;
	owner = std::this_thread::get_id();
	ownerIsGame = true;
	ownerTid = (int)gettid();
	bool ok = makeCurrentHere();
	curValid = ok;
	{ static int n = 0; if (n++ < 6) rt::log("EGL: game thread owns the context (%s) tid %d", ok ? "ok" : "FAILED", (int)gettid()); }
	return ok;
}

void servicePlatform()
{
	std::unique_lock<std::mutex> l(mu);
	if (vkMode) return;
	if (wantGame && !ownerIsGame && owner == std::this_thread::get_id())
	{
		eglMakeCurrent(dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
		curValid = false;
		owner = std::thread::id();
		cv.notify_all();
	}
}

void postOverlay(const uint32_t* rgba, int w, int h)
{
	if (vkMode) { vkb::postPicture(rgba, w, h); return; }
	std::lock_guard<std::mutex> l(mu);
	overlay.assign(rgba, rgba + (size_t)w * h);
	ovW = w; ovH = h; ovDirty = true;
}

void drawOverlayAndPresent()
{
	if (vkMode) { if (!ownerIsGame) vkb::present(nullptr, 0, true); return; }
	{
		std::lock_guard<std::mutex> l(mu);
		if (surf == EGL_NO_SURFACE || ownerIsGame || owner != std::this_thread::get_id()) return;
	}
	glClearColor(0.06f, 0.08f, 0.1f, 1.f);
	glClear(GL_COLOR_BUFFER_BIT);
	drawOverlayImpl();
	eglSwapBuffers(dpy, surf);
}

// ---- game thread
void beginFrame()
{
	if (vkMode) return;
	if (surfGen != curGen)
	{
		std::lock_guard<std::mutex> l(mu);
		if (surf != EGL_NO_SURFACE) { makeCurrentHere(); curValid = true; }
	}
}

void swap(int64_t done)
{
	if (vkMode) return;
	if (!ownerIsGame || surf == EGL_NO_SURFACE) return;
	// frame pacing: ask for the screen time of this frame; EGL_ANDROID_get_frame_timestamps tells when the past
	// frames reached the screen, when their GPU work finished, and the refresh of the screen
	typedef EGLBoolean (*PresTime)(EGLDisplay, EGLSurface, int64_t);
	typedef EGLBoolean (*NextId)(EGLDisplay, EGLSurface, uint64_t*);
	typedef EGLBoolean (*FrameTs)(EGLDisplay, EGLSurface, uint64_t, EGLint, const EGLint*, int64_t*);
	typedef EGLBoolean (*CompTiming)(EGLDisplay, EGLSurface, EGLint, const EGLint*, int64_t*);
	const EGLint kTimestamps = 0x3430, kCompositeInterval = 0x3432, kRenderingComplete = 0x3435, kDisplayPresent = 0x343A;
	static PresTime pt = (PresTime)eglGetProcAddress("eglPresentationTimeANDROID");
	static NextId nextId = nullptr;
	static FrameTs frameTs = nullptr;
	static CompTiming compTiming = nullptr;
	static bool init = false;
	if (!init)
	{
		init = true;
		const char* ex = eglQueryString(dpy, EGL_EXTENSIONS);
		if (ex && strstr(ex, "EGL_ANDROID_get_frame_timestamps"))
		{
			nextId = (NextId)eglGetProcAddress("eglGetNextFrameIdANDROID");
			frameTs = (FrameTs)eglGetProcAddress("eglGetFrameTimestampsANDROID");
			compTiming = (CompTiming)eglGetProcAddress("eglGetCompositorTimingANDROID");
		}
		::rt::log("pacing: EGL presentation time %s, frame timestamps %s", pt ? "available" : "not available",
			nextId && frameTs ? "available" : "not available");
	}
	static EGLSurface tsSurf = EGL_NO_SURFACE;
	static bool tsOn = false;
	if (surf != tsSurf)
	{
		tsSurf = surf;
		tsOn = nextId && frameTs && eglSurfaceAttrib(dpy, surf, kTimestamps, EGL_TRUE);
	}
	uint64_t id = 0;
	if (tsOn && !nextId(dpy, surf, &id)) id = 0;
	// past frames: up to 16 back, the ones the screen has shown by now
	static uint64_t pendIds[16];
	static int pendN = 0;
	static uint64_t swaps = 0;
	if (tsOn)
	{
		int keep = 0;
		for (int i = 0; i < pendN; i++)
		{
			const EGLint names[2] = {kDisplayPresent, kRenderingComplete};
			int64_t v[2] = {-2, -2};
			bool ok = frameTs(dpy, surf, pendIds[i], 2, names, v);
			if (ok && v[0] == -2) { pendIds[keep++] = pendIds[i]; continue; }   // not shown yet
			if (ok && v[0] > 0)
			{
				// GPU finished + about one refresh to compose: the earliest the frame could have been shown
				int64_t earliest = v[1] > 0 ? v[1] + 4000000 : 0;
				notePresented(pendIds[i], v[0], earliest);
			}
		}
		pendN = keep;
		if (compTiming && swaps++ % 300 == 0)
		{
			const EGLint n = kCompositeInterval;
			int64_t r = 0;
			if (compTiming(dpy, surf, 1, &n, &r) && r > 0) noteRefresh(r);
		}
	}
	int64_t t = takePresentTime(id, done);
	if (pt && t) pt(dpy, surf, t);
	eglSwapBuffers(dpy, surf);
	if (id)
	{
		if (pendN == 16) { std::move(pendIds + 1, pendIds + 16, pendIds); pendN--; }
		pendIds[pendN++] = id;
	}
	noteSwap();
}

void drawOverlay()
{
	if (vkMode) return;
	if (!ownerIsGame || surf == EGL_NO_SURFACE) return;
	drawOverlayImpl();
}
}   // namespace gfx
#endif

// ---- frame pacing
namespace rt { extern bool gFps60; }
namespace gfx
{
static int64_t nowNs() { return std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count(); }
static int64_t periodNs() { return ::rt::framePeriodNs(); }
// The game thread's Present: the frame is done. The swap (render thread / Vulkan submit, one frame later at most)
// asks the screen to show it a fixed time after this moment, so frames reach the screen as evenly as the game made
// them, whatever the GPU's time per frame (within that time). Earlier versions waited here: that added to the
// game's own frame limiter and cost frames.
static std::mutex paceMu;
// Each frame carries its own time to the swap. (A queue here, filled by every Present and emptied by the swaps, kept
// the entries of the first black frames, shown another way: every later frame took the time of one several frames
// older, asked for a time in the past, and was shown as soon as it was ready. No delay ever had an effect.)
// the game's own frame times (framePace to framePace): if they are not one period, no pacing can make them even
static int64_t lastDone = 0;
static uint64_t doneN = 0, doneEven = 0, doneSlow = 0;
static int64_t doneSum = 0;
void framePace()
{
	static const bool off = access("/sdcard/ra3_nopacing", F_OK) == 0;
	if (off || !::rt::config.framePacing) return;
	::rt::limiterFrameDone();
	std::lock_guard<std::mutex> l(paceMu);
	int64_t now = nowNs(), P = periodNs();
	if (lastDone && now - lastDone < 3 * P)
	{
		int64_t d = now - lastDone;
		doneN++; doneSum += d;
		if (std::llabs(d - P) < 1000000) doneEven++;
		else if (d > P) doneSlow++;
	}
	lastDone = now;
}
int64_t frameDone() { std::lock_guard<std::mutex> l(paceMu); return lastDone; }
// Adaptive delay: offs is the time from "the game finished the frame" to "show it" (pacelevel.h picks it). Each
// frame asks for the previous one's time + one period while that stays near done + offs, so frames keep a steady
// cadence across small changes of the game's timing; with the screen's refresh known, the time is half a refresh
// before a refresh. Only the real screen times relative to each other are trusted: a frame that reaches the screen
// more than half a refresh after the cadence (the gap to the previous one) was late. The screen's own delay between
// the asked time and the shown time (a compositor shows a frame a refresh after it latches it) cancels out.
struct Pending { uint64_t id; int64_t done, want; };
static Pending pend[16];
static int64_t offs = 0, lastWant = 0, refresh = 0, phase = 0;
static uint64_t shown = 0, missed = 0, gotEarliest = 0;
static int64_t lastActual = 0, lastActualWant = 0, sumGap = 0, worstGap = 0;
static PaceLevel paceLevel;
static int64_t sumDelay = 0, sumHeld = 0, sumAcquire = 0, worstAcquire = 0;   // logged
static uint64_t delayN = 0, acquireN = 0, askedN = 0;
static int64_t sumShown = 0; static uint64_t shownN = 0;   // done to really on the screen
static uint64_t gaps = 0, evenGaps = 0, stalls = 0;
static bool displayStats = false;
static int64_t measSpan = 0, measN = 0;   // refreshes counted between shown frames: the screen's real rate

int64_t takePresentTime(uint64_t id, int64_t t)
{
	std::lock_guard<std::mutex> l(paceMu);
	if (!t) return 0;
	int64_t P = periodNs();
	offs = P * paceLevel.level / 4;
	int64_t want = t + offs;
	if (lastWant)
	{
		int64_t nom = lastWant + P;   // keep the cadence while it stays near done + offs
		if (want > nom - P / 2 && want < nom + P / 4) want = nom;
	}
	if (refresh > 0 && phase)
	{
		int64_t k = (want - phase) / refresh + ((want - phase) % refresh > 0 ? 1 : 0);   // the first refresh at or after want
		want = phase + k * refresh - refresh / 2;
	}
	lastWant = want;
	sumDelay += want - t; delayN++;
	if (id) pend[id % 16] = {id, t, want};
	if (want > nowNs() + 1000000) { askedN++; return want; }
	return 0;
}

void notePresented(uint64_t id, int64_t actual, int64_t earliest)
{
	std::lock_guard<std::mutex> l(paceMu);
	if (actual <= 0) return;
	phase = actual;   // refreshes happen at actual + k * refresh
	Pending p = pend[id % 16];
	if (p.id != id) return;
	int64_t P = periodNs(), R = refresh > 0 ? refresh : 8333333;
	shown++;
	bool late = false;
	if (p.done) { sumShown += actual - p.done; shownN++; }
	displayStats = true;
	if (lastActual)
	{
		int64_t g = actual - lastActual;
		// a gap of more than 3 periods is the game stalling (loading, a hitch): no delay can hide it, and it would
		// spoil the evenness of the play around it
		if (g > 3 * P) stalls++;
		else
		{
			gaps++; sumGap += g; worstGap = std::max(worstGap, g);
			if (refresh > 0 && g > 0)
			{
				measSpan += g; measN += (g + refresh / 2) / refresh;
				if (measN >= 1200)
				{
					int64_t m = measSpan / measN, before = P;
					if (std::llabs(m - refresh) < 100000)   // (noteRefresh keeps it within the same bound)
					{
						::rt::framePeriodFromRefresh(refresh = m);
						if (std::llabs(periodNs() - before) > 20000)
							::rt::log("pacing: screen measured at %.2f Hz, frames held to %.3f ms", 1e9 / m, periodNs() / 1e6);
					}
					measSpan = measN = 0;
				}
			}
			if (std::llabs(g - P) < 2000000) evenGaps++;
		}
		// late against the cadence: the asked times were one period apart, the screen times up to two refreshes more.
		// A longer gap is the game itself, not a near miss.
		int64_t asked = p.want - lastActualWant;
		if (std::llabs(asked - P) < R / 2 && g > P + R / 2 && g <= P + 2 * R)
		{
			missed++;
			late = true;
		}
	}
	lastActual = actual;
	lastActualWant = p.want;
	if (earliest > 0) { gotEarliest++; sumHeld += std::max<int64_t>(0, actual - earliest); }
	// another delay: start a new cadence, the old one would keep the delay it has
	if (paceLevel.frame(late)) lastWant = 0;
	if (shown % 900 == 0)
	{
		::rt::log("pacing: screen %.0f Hz%s, frames asked for %.1f ms after the game finished them (%llu in time to ask), on the screen after %.1f ms, %llu of 900 late, %llu stalls of the game",
			refresh > 0 ? 1e9 / refresh : 0.0,
			refresh > 0 && (std::llabs((P + refresh / 2) / refresh * refresh - P) > 500000) ? " (not a multiple of the game's rate: uneven)" : "",
			delayN ? sumDelay / 1e6 / delayN : 0.0, (unsigned long long)askedN, shownN ? sumShown / 1e6 / shownN : 0.0, (unsigned long long)missed, (unsigned long long)stalls);
		std::string lv;
		for (int i = PaceLevel::kMin; i <= PaceLevel::kMax; i++)
			if (paceLevel.seen[i]) { char b[40]; snprintf(b, sizeof b, " %.0f ms %.1f%%", P * i / 4e6, 100.0 * paceLevel.rate[i]); lv += b; }
		::rt::log("pacing: delay now %.0f ms; late frames by delay:%s; ready %.1f ms before shown; waiting for a screen image %.2f ms on average, longest %.1f ms",
			P * paceLevel.level / 4e6, lv.c_str(), gotEarliest ? sumHeld / 1e6 / gotEarliest : 0.0, acquireN ? sumAcquire / 1e6 / acquireN : 0.0, worstAcquire / 1e6);
		::rt::log("pacing: without the stalls, frames reach the screen every %.2f ms on average, %.0f%% within 2 ms of %.1f ms, longest %.1f ms%s",
			gaps ? sumGap / 1e6 / gaps : 0.0, gaps ? 100.0 * evenGaps / gaps : 0.0, P / 1e6, worstGap / 1e6,
			gotEarliest ? "" : " (no earliest times)");
		::rt::log("pacing: the game finishes a frame every %.2f ms on average, %.0f%% within 1 ms of %.1f ms, %.0f%% slower",
			doneN ? doneSum / 1e6 / doneN : 0.0, doneN ? 100.0 * doneEven / doneN : 0.0, P / 1e6, doneN ? 100.0 * doneSlow / doneN : 0.0);
		missed = gaps = evenGaps = stalls = 0; sumGap = worstGap = 0; gotEarliest = 0;
		doneN = doneEven = doneSlow = 0; doneSum = 0;
		sumDelay = sumHeld = sumAcquire = worstAcquire = sumShown = 0; delayN = acquireN = askedN = shownN = 0;
	}
}

void noteAcquire(int64_t ns)
{
	std::lock_guard<std::mutex> l(paceMu);
	sumAcquire += ns; acquireN++; worstAcquire = std::max(worstAcquire, ns);
}

void noteRefresh(int64_t ns)
{
	std::lock_guard<std::mutex> l(paceMu);
	if (ns > 0 && std::llabs(ns - refresh) > 100000)
	{
		refresh = ns;
		measSpan = measN = 0;
		::rt::framePeriodFromRefresh(ns);
		::rt::log("pacing: screen refresh %.1f Hz", 1e9 / ns);
	}
}

void noteSwap()
{
	if (displayStats) return;   // the real screen times are logged instead
	static int64_t last = 0;
	static uint64_t n = 0, even = 0, sum = 0, worst = 0;
	int64_t now = nowNs();
	if (last)
	{
		int64_t d = now - last, P = periodNs();
		n++; sum += (uint64_t)d;
		if (std::abs(d - P) < 2000000) even++;
		worst = std::max<uint64_t>(worst, (uint64_t)d);
		if (n == 900)
		{
			::rt::log("pacing: without the stalls, frames reach the screen every %.2f ms on average, %.0f%% within 2 ms of %.1f ms, longest %.1f ms",
				sum / 1e6 / n, 100.0 * even / n, P / 1e6, worst / 1e6);
			n = even = sum = worst = 0;
		}
	}
	last = now;
}
}
