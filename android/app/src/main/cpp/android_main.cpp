#include <dlfcn.h>
namespace rt { extern bool gFps60; }
#include "game_build.h"
#include <chrono>
// Android shell: NativeActivity glue, storage permission, game discovery, on-screen log console.
#include "input.h"
#include "vkb.h"
#include <android/log.h>
#include <android/native_activity.h>
#include <android/native_window.h>
#include <vector>
#include "gfx.h"
#include <android/hardware_buffer.h>
#include <android_native_app_glue.h>
#include <android/window.h>
#include <dirent.h>
#include <jni.h>
#include <sys/stat.h>
#include <unistd.h>
#include <strings.h>

#include <atomic>
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include <functional>
#include <algorithm>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "font8x16.h"
#include "launch.h"
#include "hud.h"

namespace
{
std::mutex lineMu;
std::deque<std::string> lines;
std::atomic<bool> dirty{true}, started{false};
std::string status = "starting";

void pushLine(const std::string& s)
{
	std::lock_guard<std::mutex> l(lineMu);
	lines.push_back(s);
	while (lines.size() > 400) lines.pop_front();
	dirty = true;
}

void logSink(const char* s)
{
	__android_log_print(ANDROID_LOG_INFO, "RA3", "%s", s);
	pushLine(s);
}

bool exists(const std::string& p) { struct stat st; return stat(p.c_str(), &st) == 0; }

std::string lower(std::string s) { for (auto& c : s) c = (char)tolower((unsigned char)c); return s; }

// Looks for the game file of this build (game_build.h, case-insensitive) up to three directory levels below the storage roots.
std::string findGame()
{
	std::vector<std::pair<std::string, int>> q = {{"/sdcard", 0}};
	size_t visited = 0;
	for (size_t i = 0; i < q.size() && visited < 30000; i++, visited++)
	{
		DIR* d = opendir(q[i].first.c_str());
		if (!d) continue;
		while (auto* e = readdir(d))
		{
			std::string n = e->d_name;
			if (n == "." || n == "..") continue;
			std::string full = q[i].first + "/" + n;
			if (lower(n) == gb::kExe) { closedir(d); return full; }
			if (e->d_type == DT_DIR && q[i].second < 3 && lower(n) != "android" && n[0] != '.') q.push_back({full, q[i].second + 1});
		}
		closedir(d);
	}
	return "";
}


// ---- in-app folder picker (NativeActivity has no Java side, so the system picker cannot return a result)
struct PickEntry { std::string label, path; int kind; };   // kind: 0 dir, 1 up, 2 use
bool picking = false;
std::string pickDir = "/sdcard", savedFile;
std::vector<PickEntry> pickEntries;
int pickScroll = 0, pickCh = 32;

// ra3_1.12.game directly inside dir, or inside dir/Data (case-insensitive); empty if none
std::string gameIn(const std::string& dir)
{
	for (const std::string& base : {dir, dir + "/Data", dir + "/data", dir + "/DATA"})
		if (DIR* d = opendir(base.c_str()))
		{
			while (auto* e = readdir(d))
				if (lower(e->d_name) == gb::kExe) { std::string r = base + "/" + e->d_name; closedir(d); return r; }
			closedir(d);
		}
	return "";
}

void rebuildPick()
{
	pickEntries.clear();
	pickScroll = 0;
	if (!gameIn(pickDir).empty()) pickEntries.push_back({"[ USE THIS FOLDER ]", pickDir, 2});
	if (pickDir != "/" && pickDir != "/sdcard") pickEntries.push_back({"[ .. up ]", pickDir.substr(0, pickDir.rfind('/')), 1});
	std::vector<std::string> names;
	if (DIR* d = opendir(pickDir.c_str()))
	{
		while (auto* e = readdir(d))
		{
			std::string n = e->d_name;
			if (n[0] == '.') continue;
			struct stat st;
			if (stat((pickDir + "/" + n).c_str(), &st) == 0 && S_ISDIR(st.st_mode)) names.push_back(n);
		}
		closedir(d);
	}
	std::sort(names.begin(), names.end(), [](const std::string& a, const std::string& b) { return lower(a) < lower(b); });
	for (auto& n : names) pickEntries.push_back({n + "/", pickDir + "/" + n, 0});
	dirty = true;
}

void startPicking()
{
	picking = true;
	if (!exists(pickDir)) pickDir = "/sdcard";
	rebuildPick();
}


// Soft keyboard: MainActivity (Java) owns an invisible EditText and forwards typed characters through these natives.
void jniChar(JNIEnv*, jclass, jint cu) { input::onChar((unsigned)cu); }
void jniKey(JNIEnv*, jclass, jint k, jboolean down) { input::onKey(down, k, 0); }
void jniViewSize(JNIEnv*, jclass, jint w, jint h) { input::setEventSpace(w, h); }

void registerNatives(android_app* app)
{
	JNIEnv* env = nullptr;
	app->activity->vm->AttachCurrentThread(&env, nullptr);
	jclass cls = env->GetObjectClass(app->activity->clazz);
	static const JNINativeMethod m[] = {{"nativeChar", "(I)V", (void*)jniChar}, {"nativeKey", "(IZ)V", (void*)jniKey}, {"nativeViewSize", "(II)V", (void*)jniViewSize}};
	if (env->RegisterNatives(cls, m, 3) != 0) { env->ExceptionClear(); rt::log("keyboard: RegisterNatives failed"); }
	app->activity->vm->DetachCurrentThread();
}

void toggleKeyboard(android_app* app)
{
	JNIEnv* env = nullptr;
	app->activity->vm->AttachCurrentThread(&env, nullptr);
	jclass cls = env->GetObjectClass(app->activity->clazz);
	jmethodID mid = env->GetMethodID(cls, "toggleKeyboard", "()V");
	if (mid) env->CallVoidMethod(app->activity->clazz, mid);
	if (env->ExceptionCheck()) { env->ExceptionDescribe(); env->ExceptionClear(); rt::log("keyboard: toggle failed"); }
	app->activity->vm->DetachCurrentThread();
}

// a short vibration (an on-screen button pressed): the activity's view does it (no vibrate permission needed)
void haptic(android_app* app)
{
	static jmethodID mid = nullptr;
	JNIEnv* env = nullptr;
	app->activity->vm->AttachCurrentThread(&env, nullptr);
	if (!mid) { jclass cls = env->GetObjectClass(app->activity->clazz); mid = env->GetMethodID(cls, "haptic", "()V"); if (!mid) env->ExceptionClear(); }
	if (mid) env->CallVoidMethod(app->activity->clazz, mid);
	if (env->ExceptionCheck()) env->ExceptionClear();
	app->activity->vm->DetachCurrentThread();
}

bool hasAllFilesAccess(android_app* app)
{
	if (android_get_device_api_level() < 30) return true;
	JNIEnv* env = nullptr;
	app->activity->vm->AttachCurrentThread(&env, nullptr);
	jclass cls = env->FindClass("android/os/Environment");
	jmethodID m = env->GetStaticMethodID(cls, "isExternalStorageManager", "()Z");
	bool ok = env->CallStaticBooleanMethod(cls, m);
	app->activity->vm->DetachCurrentThread();
	return ok;
}

void requestAllFilesAccess(android_app* app)
{
	JNIEnv* env = nullptr;
	app->activity->vm->AttachCurrentThread(&env, nullptr);
	jclass uriCls = env->FindClass("android/net/Uri");
	jmethodID parse = env->GetStaticMethodID(uriCls, "parse", "(Ljava/lang/String;)Landroid/net/Uri;");
	jclass ctxCls = env->GetObjectClass(app->activity->clazz);
	jstring pkg = (jstring)env->CallObjectMethod(app->activity->clazz, env->GetMethodID(ctxCls, "getPackageName", "()Ljava/lang/String;"));
	const char* pc = env->GetStringUTFChars(pkg, nullptr);
	std::string pkgUri = std::string("package:") + pc;
	env->ReleaseStringUTFChars(pkg, pc);
	jobject uri = env->CallStaticObjectMethod(uriCls, parse, env->NewStringUTF(pkgUri.c_str()));
	jclass intentCls = env->FindClass("android/content/Intent");
	jmethodID ctor = env->GetMethodID(intentCls, "<init>", "(Ljava/lang/String;Landroid/net/Uri;)V");
	jobject intent = env->NewObject(intentCls, ctor, env->NewStringUTF("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION"), uri);
	jclass actCls = env->GetObjectClass(app->activity->clazz);
	jmethodID start = env->GetMethodID(actCls, "startActivity", "(Landroid/content/Intent;)V");
	env->CallVoidMethod(app->activity->clazz, start, intent);
	if (env->ExceptionCheck()) env->ExceptionClear();
	app->activity->vm->DetachCurrentThread();
}

bool quietStart = false;   // launched from the launcher: loading screen instead of the log console

// The loading screen the launcher painted (<data>/loading.bin, LauncherActivity.writeLoadingScreen): the background
// with the titles in the launcher's fonts, glyphs for the percentage and a few tips. Here only the moving parts:
// the percentage, a tip changing every few seconds, embers rising and the hazard stripes (the progress bar)
// scrolling. false: no such file (the plain screen below is drawn instead).
struct LoadPic
{
	bool tried = false, ok = false;
	int w = 0, h = 0, pctX = 0, pctY = 0, tipCX = 0, tipY = 0;
	uint32_t pctCol = 0, tipCol = 0;   // memory order R, G, B, A
	std::vector<uint32_t> bg;          // at the screen's size
	int gh = 0, gw[11] = {};
	std::vector<uint8_t> glyph[11];    // 0-9, %
	struct Tip { int w, h; std::vector<uint8_t> a; };
	std::vector<Tip> tips;
} gLoad;
static inline void blendPx(uint32_t& d, uint32_t col, int a)
{
	if (a <= 0) return;
	if (a >= 255) { d = col | 0xff000000u; return; }
	uint32_t r = ((d & 255) * (255 - a) + (col & 255) * a) / 255, g = (((d >> 8) & 255) * (255 - a) + ((col >> 8) & 255) * a) / 255, bl = (((d >> 16) & 255) * (255 - a) + ((col >> 16) & 255) * a) / 255;
	d = 0xff000000u | (bl << 16) | (g << 8) | r;
}
static bool loadingScreen(uint32_t* px, int stride, int W, int H, float progress, uint64_t nowMs)
{
	LoadPic& L = gLoad;
	if (!L.tried)
	{
		L.tried = true;
		FILE* f = fopen((rt::config.dataRoot + "/loading.bin").c_str(), "rb");
		if (!f) return false;
		auto rd = [&](void* p, size_t n) { return fread(p, 1, n, f) == n; };
		auto rdi = [&](int& v) { int32_t x = 0; bool k = rd(&x, 4); v = x; return k; };
		char magic[4]; int ver = 0, sw = 0, sh = 0, pc = 0, tc = 0;
		bool good = rd(magic, 4) && !memcmp(magic, "RA3L", 4) && rdi(ver) && ver == 1 && rdi(sw) && rdi(sh) && sw > 0 && sh > 0 && sw <= 8192 && sh <= 8192
			&& rdi(L.pctX) && rdi(L.pctY) && rdi(pc) && rdi(L.tipCX) && rdi(L.tipY) && rdi(tc);
		std::vector<uint32_t> pic;
		if (good) { pic.resize((size_t)sw * sh); good = rd(pic.data(), pic.size() * 4); }
		if (good) good = rdi(L.gh) && L.gh > 0 && L.gh < 512;
		for (int i = 0; good && i < 11; i++) good = rdi(L.gw[i]) && L.gw[i] >= 0 && L.gw[i] < 512;
		for (int i = 0; good && i < 11; i++) { L.glyph[i].resize((size_t)L.gw[i] * L.gh); good = rd(L.glyph[i].data(), L.glyph[i].size()); }
		int nt = 0;
		if (good) good = rdi(nt) && nt >= 0 && nt < 64;
		for (int i = 0; good && i < nt; i++)
		{
			LoadPic::Tip t;
			good = rdi(t.w) && rdi(t.h) && t.w > 0 && t.h > 0 && t.w <= 8192 && t.h < 512;
			if (good) { t.a.resize((size_t)t.w * t.h); good = rd(t.a.data(), t.a.size()); }
			if (good) L.tips.push_back(std::move(t));
		}
		fclose(f);
		if (!good) { L.tips.clear(); return false; }
		auto argbToMem = [](int c) { uint32_t u = (uint32_t)c; return 0xff000000u | ((u & 255) << 16) | (u & 0xff00) | ((u >> 16) & 255); };
		L.pctCol = argbToMem(pc); L.tipCol = argbToMem(tc);
		// the screen may differ a little from what the launcher measured: the picture stretched to it
		L.w = W; L.h = H;
		L.bg.resize((size_t)W * H);
		for (int y = 0; y < H; y++)
		{
			const uint32_t* row = pic.data() + (size_t)(y * sh / H) * sw;
			for (int x = 0; x < W; x++) L.bg[(size_t)y * W + x] = row[x * sw / W] | 0xff000000u;
		}
		L.pctX = L.pctX * W / sw; L.pctY = L.pctY * H / sh; L.tipCX = L.tipCX * W / sw; L.tipY = L.tipY * H / sh;
		L.ok = true;
	}
	if (!L.ok || L.w != W || L.h != H) return false;
	for (int y = 0; y < H; y++) memcpy(px + (size_t)y * stride, L.bg.data() + (size_t)y * W, (size_t)W * 4);
	const int dp = std::max(1, H / 400);
	auto mask = [&](int x0, int y0, int w, int h, const uint8_t* a, uint32_t col, float fade) {
		for (int y = 0; y < h; y++)
		{
			int Y = y0 + y;
			if (Y < 0 || Y >= H) continue;
			for (int x = 0; x < w; x++)
			{
				int X = x0 + x;
				if (X < 0 || X >= W) continue;
				blendPx(px[(size_t)Y * stride + X], col, (int)(a[(size_t)y * w + x] * fade));
			}
		}
	};
	// embers rising and swaying
	struct Ember { float x, y, vx, vy, life, max, sz; };
	static Ember em[40];
	static uint64_t lastMs = 0;
	static uint32_t seed = 12345;
	auto rnd = [&] { seed = seed * 1664525u + 1013904223u; return (seed >> 8) / 16777216.f; };
	float dt = lastMs ? std::min(0.1f, (nowMs - lastMs) / 1000.f) : 0.f;
	if (!lastMs) for (auto& e : em) { e.x = rnd() * W; e.y = rnd() * H; e.vx = (rnd() - 0.5f) * 14 * dp; e.vy = -(16 + rnd() * 36) * dp; e.max = 3 + rnd() * 5; e.life = rnd() * e.max; e.sz = 1 + rnd() * 1.8f; }
	lastMs = nowMs;
	for (int i = 0; i < 40; i++)
	{
		Ember& e = em[i];
		e.life += dt;
		if (e.life >= e.max || e.y < -10) { e.x = rnd() * W; e.y = H + 4.f; e.vx = (rnd() - 0.5f) * 14 * dp; e.vy = -(16 + rnd() * 36) * dp; e.max = 3 + rnd() * 5; e.life = 0; e.sz = 1 + rnd() * 1.8f; continue; }
		e.x += (e.vx + std::sin(nowMs * 0.002f + i) * 6 * dp) * dt;
		e.y += e.vy * dt;
		float k = e.life / e.max, fade = k < 0.15f ? k / 0.15f : 1.f - (k - 0.15f) / 0.85f;
		int a = (int)(220 * std::max(0.f, fade)), r = std::max(1, (int)(e.sz * dp + 0.5f));
		uint32_t col = i % 3 == 0 ? 0xff7ad2ffu : 0xff2a8affu;   // memory order: (255, 210, 122) / (255, 138, 42)
		for (int y = -r + 1; y < r; y++)
			for (int x = -r + 1; x < r; x++)
			{
				int X = (int)e.x + x, Y = (int)e.y + y;
				if (X >= 0 && X < W && Y >= 0 && Y < H) blendPx(px[(size_t)Y * stride + X], col, a);
			}
	}
	// the percentage after LOADING
	char num[8];
	snprintf(num, sizeof num, "%d%%", (int)(progress * 100.f + 0.5f));
	int x = L.pctX;
	for (const char* c = num; *c; c++)
	{
		int g = *c == '%' ? 10 : *c - '0';
		if (g < 0 || g > 10) continue;
		mask(x, L.pctY, L.gw[g], L.gh, L.glyph[g].data(), L.pctCol, 1.f);
		x += L.gw[g];
	}
	// a tip every 6 seconds, fading in and out
	if (!L.tips.empty())
	{
		uint64_t per = 6000, k = nowMs / per, ph = nowMs % per;
		const LoadPic::Tip& t = L.tips[k % L.tips.size()];
		float fade = ph < 400 ? ph / 400.f : ph > per - 400 ? (per - ph) / 400.f : 1.f;
		mask(L.tipCX - t.w / 2, L.tipY, t.w, t.h, t.a.data(), L.tipCol, fade);
	}
	// red rule + hazard stripes scrolling, lit as far as the progress
	int bh = 8 * dp, off = (int)((nowMs / 25) % (uint64_t)(bh * 2));
	for (int y = H - bh - 3 * dp; y < H - bh; y++)
		for (int xx = 0; xx < W; xx++) px[(size_t)y * stride + xx] = 0xff0c0a6e;   // RED_DARK
	int fill = (int)(W * progress);
	for (int y = H - bh; y < H; y++)
		for (int xx = 0; xx < W; xx++)
		{
			int d = (xx + (H - y) + bh * 2 - off) % (bh * 2);
			uint32_t c = 0xff111111;
			if (d < bh) c = xx <= fill ? 0xff1ac2ffu : 0xff163c4au;   // YELLOW lit / dim
			px[(size_t)y * stride + xx] = c;
		}
	// a glow at the head of the progress
	for (int y = H - bh - 3 * dp - 6 * dp; y < H - bh - 3 * dp; y++)
		for (int xx = std::max(0, fill - 40 * dp); xx < std::min(W, fill + 2 * dp); xx++)
		{
			float k = 1.f - (float)(fill - xx) / (40.f * dp), v = 1.f - (float)(H - bh - 3 * dp - y) / (6.f * dp);
			blendPx(px[(size_t)y * stride + xx], 0xff1ac2ffu, (int)(110 * std::max(0.f, std::min(1.f, k)) * v));
		}
	return true;
}

static uint64_t rtNowMs() { return (uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count(); }
void draw(ANativeWindow* w)
{
	if (!gfx::ready()) return;
	struct { int width, height, stride; uint32_t* bits; } b;
	b.width = gfx::width(); b.height = gfx::height(); b.stride = b.width;
	if (b.width <= 0 || b.height <= 0) return;
	static std::vector<uint32_t> cpuBuf;
	cpuBuf.assign((size_t)b.width * b.height, 0);
	b.bits = cpuBuf.data();
	auto unlockAndPost = [&] { gfx::postOverlay(cpuBuf.data(), b.width, b.height); if (!gfx::ownedByGame()) gfx::drawOverlayAndPresent(); };
	uint32_t* px = (uint32_t*)b.bits;
	if (!quietStart || picking)   // (the loading screen paints every pixel itself)
		for (int y = 0; y < b.height; y++)
			for (int x = 0; x < b.width; x++) px[y * b.stride + x] = 0xff101418;
	const int scale = picking ? 3 : (b.width >= 1600 ? 2 : 1), cw = 8 * scale, ch = 16 * scale;
	pickCh = ch;
	int cols = b.width / cw - 1, rows = b.height / ch - 2;
	auto text = [&](int row, const std::string& s, uint32_t color) {
		for (int i = 0; i < (int)s.size() && i < cols; i++)
		{
			unsigned char c = s[i];
			if (c < 32 || c > 126) c = '?';
			for (int gy = 0; gy < 16; gy++)
				for (int gx = 0; gx < 8; gx++)
					if (kFont8x16[c - 32][gy] >> (7 - gx) & 1)
						for (int sy = 0; sy < scale; sy++)
							for (int sx = 0; sx < scale; sx++)
							{
								int X = (i + 1) * cw + gx * scale + sx, Y = (row + 1) * ch + gy * scale + sy;
								if (X < b.width && Y < b.height) px[Y * b.stride + X] = color;
							}
		}
	};
	if (picking)
	{
		text(0, "Game folder: " + pickDir, 0xff7fd4ff);
		for (int r = 0; r < rows - 1; r++)
		{
			int i = pickScroll + r;
			if (i >= (int)pickEntries.size()) break;
			text(r + 1, pickEntries[i].label, pickEntries[i].kind == 0 ? 0xffd8d8d8 : 0xff80ff80);
		}
		unlockAndPost();
		return;
	}
	bool fatalShown = false;
	{
		std::lock_guard<std::mutex> l(lineMu);
		for (auto& s : lines) if (s.rfind("FATAL", 0) == 0) fatalShown = true;
	}
	if (quietStart && !fatalShown && !picking)
	{
		// started from the launcher: the launcher's backdrop with a progress bar (the console returns on errors)
		const int W = b.width, H = b.height, dp = std::max(1, H / 400);
		uint64_t nowMs = rtNowMs();
		// progress: bytes the game has read so far against what the last start needed before its first frame
		uint64_t rb0 = 0, ru0 = 0, rc0 = 0;
		rt::ioStats(rb0, ru0, rc0);
		static uint64_t expect0 = 0;
		if (!expect0)
		{
			expect0 = 400ull << 20;   // first start: a guess
			if (FILE* f = fopen((rt::config.dataRoot + "/loadbytes").c_str(), "r")) { unsigned long long v = 0; if (fscanf(f, "%llu", &v) == 1 && v > (16ull << 20)) expect0 = v; fclose(f); }
		}
		static float shown0 = 0.f;
		{
			float prog = started ? std::min(0.97f, (float)rb0 / (float)expect0) : 0.f;
			shown0 += (prog - shown0) * 0.2f;
		}
		if (loadingScreen(px, b.stride, W, H, shown0, nowMs)) { unlockAndPost(); return; }
		static std::vector<uint32_t> bg;
		static int bgW = 0, bgH = 0;
		if (bgW != W || bgH != H)
		{
			// vertical dark gradient, a red glow at the upper left third, faint scan lines (as LauncherActivity.Backdrop)
			bg.assign((size_t)W * H, 0);
			float gx = W * 0.28f, gy = H * 0.35f, gr = std::max(W, H) * 0.6f;
			for (int y = 0; y < H; y++)
			{
				float t = (float)y / std::max(1, H - 1);
				float br = 0x0c + (0x05 - 0x0c) * t, bgc = 0x0d + (0x05 - 0x0d) * t, bb = 0x0f + (0x05 - 0x0f) * t;
				bool scan = (y % (3 * dp)) == 0;
				for (int x = 0; x < W; x++)
				{
					float d = std::sqrt((x - gx) * (x - gx) + (y - gy) * (y - gy)) / gr;
					float a = d < 1.f ? 0.4f * (1.f - d) : 0.f;   // 0x66 alpha fading out
					float r = br + (0xa0 - br) * a, g = bgc + (0x0d - bgc) * a, bl = bb + (0x10 - bb) * a;
					if (scan) { r += (255 - r) * 0.047f; g += (255 - g) * 0.047f; bl += (255 - bl) * 0.047f; }
					bg[(size_t)y * W + x] = 0xff000000u | ((uint32_t)bl << 16) | ((uint32_t)g << 8) | (uint32_t)r;   // memory order R, G, B, A (0xAABBGGRR)
				}
			}
			bgW = W; bgH = H;
		}
		memcpy(px, bg.data(), bg.size() * 4);
		auto big = [&](int x0, int y0, int sc, const std::string& str, uint32_t col) {
			for (size_t i = 0; i < str.size(); i++)
			{
				unsigned char c = str[i];
				if (c < 32 || c > 126) c = '?';
				for (int gy = 0; gy < 16; gy++)
					for (int gx = 0; gx < 8; gx++)
						if (kFont8x16[c - 32][gy] >> (7 - gx) & 1)
							for (int sy = 0; sy < sc; sy++)
								for (int sx = 0; sx < sc; sx++)
								{
									int X = x0 + ((int)i * 8 + gx) * sc + sx, Y = y0 + gy * sc + sy;
									if (X >= 0 && X < W && Y >= 0 && Y < H) px[Y * b.stride + X] = col;
								}
			}
		};
		// progress: bytes the game has read so far against what the last start needed before its first frame
		uint64_t rb = 0, ru = 0, rc = 0;
		rt::ioStats(rb, ru, rc);
		static uint64_t expect = 0;
		if (!expect)
		{
			expect = 400ull << 20;   // first start: a guess
			if (FILE* f = fopen((rt::config.dataRoot + "/loadbytes").c_str(), "r")) { unsigned long long v = 0; if (fscanf(f, "%llu", &v) == 1 && v > (16ull << 20)) expect = v; fclose(f); }
		}
		float prog = started ? std::min(0.97f, (float)rb / (float)expect) : 0.f;
		static float shown = 0.f;
		shown += (prog - shown) * 0.25f;
		// title and status
		int sc = std::max(2, H / 180);
		std::string title = "RED ALERT 3";
		big((W - (int)title.size() * 8 * sc) / 2, H / 2 - 16 * sc, sc, title, 0xffffffff);
		int sc2 = std::max(1, sc / 2);
		char st[64];
		snprintf(st, sizeof st, "LOADING  %d%%", (int)(shown * 100.f + 0.5f));
		big((W - (int)strlen(st) * 8 * sc2) / 2, H / 2 + 4 * sc, sc2, st, 0xff1ac2ff);
		// red rule + hazard stripes as the progress bar (lit part = progress), like the launcher
		int bh = 8 * dp;
		for (int y = H - bh - 3 * dp; y < H - bh; y++)
			for (int x = 0; x < W; x++) px[y * b.stride + x] = 0xff0c0a6e;   // RED_DARK
		int fill = (int)(W * shown);
		for (int y = H - bh; y < H; y++)
			for (int x = 0; x < W; x++)
			{
				int d = (x + (H - y)) % (bh * 2);
				bool stripe = d < bh;
				uint32_t c = 0xff111111;
				if (stripe) c = x <= fill ? 0xff1ac2ffu : 0xff163c4au;   // YELLOW lit / dim
				px[y * b.stride + x] = c;
			}
		for (int y = 6 * dp; y < 7 * dp; y++)
			for (int x = 0; x < W; x++) px[y * b.stride + x] = 0xff1a1680;   // thin top rule
		unlockAndPost();
		return;
	}
	text(0, "RA3 Native - " + status + "  (tap here to choose game folder)", 0xff7fd4ff);
	std::lock_guard<std::mutex> l(lineMu);
	int start = (int)lines.size() > rows ? (int)lines.size() - rows : 0;
	for (int r = 0; start + r < (int)lines.size(); r++)
	{
		const std::string& s = lines[start + r];
		text(r + 1, s, s.rfind("FATAL", 0) == 0 ? 0xffff6060 : 0xffd8d8d8);
	}
	unlockAndPost();
}

ANativeWindow* window = nullptr;


// Wide screen (launcher option): RA3 widens its view (Hor+) for any resolution set in a profile's Options.ini, but its
// menu only offers standard aspect ratios. Each start, the Resolution of every profile is set to the screen's aspect
// ratio minus the button columns (same height); with the option off a wide value goes back to 16:9.
static void patchProfileResolutions()
{
	int sw = gfx::width(), sh = gfx::height();
	if (sw <= 0 || sh <= 0) { if (window) { sw = ANativeWindow_getWidth(window); sh = ANativeWindow_getHeight(window); } }
	if (sw <= 0 || sh <= 0) return;
	if (sh > sw) std::swap(sw, sh);
	int rl = 0, rr = 0;
	hud::reserves(sw, sh, rl, rr);
	double wide = (double)(sw - rl - rr) / sh;
	// render resolution (launcher): that share of the screen height, the screen's aspect (wide screen) or 16:9
	uint32_t tw = 0, th = 0;
	// with Vulkan the game keeps the screen's resolution (its interface sharp) and the renderer draws only the 3D scaled
	int scale = rt::config.renderScale;
	if (scale == -1)
	{
		// AUTO: the GPU clock the phone allows this time (kgsl max_pwrlevel into the frequency table; some phones hold an app
		// at 295 of 719 MHz with no heat at all) picks the share: 30 fps in battle at 2690x1260 needs about 550 MHz
		std::vector<long> table;
		if (FILE* f = fopen("/sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies", "r")) { long v; while (fscanf(f, "%ld", &v) == 1) table.push_back(v); fclose(f); }
		std::sort(table.begin(), table.end(), std::greater<long>());
		long lvl = -1;
		if (FILE* f = fopen("/sys/class/kgsl/kgsl-3d0/max_pwrlevel", "r")) { if (fscanf(f, "%ld", &lvl) != 1) lvl = -1; fclose(f); }
		long cap = lvl >= 0 && lvl < (long)table.size() ? table[lvl] / 1000000 : -1;
		long pixels = (long)sw * sh;   // (the share scales with the screen: 2690x1260 is the reference)
		double need = cap > 0 ? 550.0 * pixels / (2690.0 * 1260.0) / cap : 1.0;   // the GPU work that fits, as a share of the pixels
		int pick = need <= 1.0 ? 100 : need <= 1.0 / 0.72 ? 85 : need <= 1.0 / 0.56 ? 75 : need <= 1.0 / 0.45 ? 67 : 50;
		if (cap <= 0) pick = 85;
		rt::log("render resolution AUTO: the GPU may run up to %ld MHz now (max_pwrlevel %ld): %d%%", cap, lvl, pick);
		scale = pick;
		rt::config.renderScale = pick;
	}
	if (scale > 0 && scale < 100 && vkb::wanted())
	{
		rt::config.sceneScale = scale / 100.f;
		rt::log("render resolution: the 3D at %d%%, the interface at the screen's resolution", scale);
		scale = 100;
	}
	if (scale > 0)
	{
		th = ((uint32_t)((int64_t)sh * scale / 100)) & ~1u;
		tw = ((uint32_t)(th * (rt::config.wideScreen ? wide : 16.0 / 9.0) + 0.5)) & ~1u;
		if (th >= 360 && tw >= 640) { rt::config.renderW = tw; rt::config.renderH = th; rt::log("render resolution: %d%% of the screen height: %ux%u", scale, tw, th); }
		else tw = th = 0;
	}
	std::string root = rt::config.dataRoot + "/users/player/documents/red alert 3/profiles";
	DIR* d = opendir(root.c_str());
	if (!d) return;
	while (dirent* e = readdir(d))
	{
		if (e->d_name[0] == '.') continue;
		std::string dir = root + "/" + e->d_name;
		DIR* pd = opendir(dir.c_str());
		if (!pd) continue;
		std::string file;
		while (dirent* f = readdir(pd)) if (strcasecmp(f->d_name, "options.ini") == 0) file = dir + "/" + f->d_name;
		closedir(pd);
		if (file.empty()) continue;
		FILE* in = fopen(file.c_str(), "rb");
		if (!in) continue;
		std::string text, out;
		char buf[4096];
		size_t n;
		while ((n = fread(buf, 1, sizeof buf, in)) > 0) text.append(buf, n);
		fclose(in);
		bool changed = false;
		// the player's own resolution, kept while the launcher's render resolution replaces it, and put back when the
		// launcher is set to GAME SETTING again
		std::string keep = dir + "/ra3native_resolution.txt";
		int keptW = 0, keptH = 0;
		if (FILE* k = fopen(keep.c_str(), "rb")) { if (fscanf(k, "%d %d", &keptW, &keptH) != 2) keptW = keptH = 0; fclose(k); }
		size_t pos = 0;
		while (pos < text.size())
		{
			size_t eol = text.find('\n', pos);
			std::string line = text.substr(pos, eol == std::string::npos ? std::string::npos : eol - pos);
			pos = eol == std::string::npos ? text.size() : eol + 1;
			int w = 0, h = 0;
			char key[16] = {};
			if (!tw && keptW > 0 && keptH > 0 && sscanf(line.c_str(), " %15[A-Za-z] = %d %d", key, &w, &h) == 3 && strcasecmp(key, "Resolution") == 0)
			{
				// GAME SETTING again: the resolution from before (then the wide-screen check below as usual)
				if (w != keptW || h != keptH)
				{
					rt::log("render resolution: %s: back to the game's own Resolution %d %d (was %d %d)", e->d_name, keptW, keptH, w, h);
					std::string cr = !line.empty() && line.back() == '\r' ? "\r" : "";
					line = "Resolution = " + std::to_string(keptW) + " " + std::to_string(keptH) + cr;
					changed = true;
				}
				remove(keep.c_str());
				sscanf(line.c_str(), " %15[A-Za-z] = %d %d", key, &w, &h);
				keptW = keptH = 0;
			}
			if (sscanf(line.c_str(), " %15[A-Za-z] = %d %d", key, &w, &h) == 3 && strcasecmp(key, "Resolution") == 0 && w > 0 && h > 0 && tw && ((uint32_t)w != tw || (uint32_t)h != th))
			{
				if (keptW <= 0) { if (FILE* k = fopen(keep.c_str(), "wb")) { fprintf(k, "%d %d\n", w, h); fclose(k); keptW = w; keptH = h; } }
				rt::log("render resolution: %s: Resolution %d %d -> %u %u", e->d_name, w, h, tw, th);
				std::string cr = !line.empty() && line.back() == '\r' ? "\r" : "";
				line = "Resolution = " + std::to_string(tw) + " " + std::to_string(th) + cr;
				changed = true;
			}
			else if (!tw && sscanf(line.c_str(), " %15[A-Za-z] = %d %d", key, &w, &h) == 3 && strcasecmp(key, "Resolution") == 0 && w > 0 && h > 0)
			{
				double a = rt::config.wideScreen ? wide : 16.0 / 9.0;
				int nw = ((int)(h * a + 0.5)) & ~1;
				bool wider = (double)w / h > 16.0 / 9.0 + 0.01;
				if ((rt::config.wideScreen && nw != w && nw > w * 1.0) || (!rt::config.wideScreen && wider))
				{
					rt::log("wide screen: %s: Resolution %d %d -> %d %d", e->d_name, w, h, nw, h);
					std::string cr = !line.empty() && line.back() == '\r' ? "\r" : "";
					line = "Resolution = " + std::to_string(nw) + " " + std::to_string(h) + cr;
					changed = true;
				}
			}
			out += line;
			if (eol != std::string::npos) out += '\n';
		}
		if (changed) if (FILE* o = fopen(file.c_str(), "wb")) { fwrite(out.data(), 1, out.size(), o); fclose(o); }
	}
	closedir(d);
}

void startGame(const std::string& game)
{
	std::string dir = game.substr(0, game.rfind('/'));
	std::string leaf = lower(dir.substr(dir.rfind('/') + 1));
	rt::config.gameRoot = leaf == "data" ? dir.substr(0, dir.rfind('/')) : dir;
	pushLine("game: " + game);
	pushLine("game root: " + rt::config.gameRoot);
	if (!rt::config.mod.empty()) rt::log("launcher: mod %s", rt::config.mod.c_str());
	rt::log("launcher: language %s, cutscenes %d, log %d, fast shaders %d, wide screen %d, buttons %d%% / opacity %d%%, drag the map %d, camera rotation %d%%, render resolution %d%%, upscaler %d", rt::config.language.c_str(), (int)rt::config.playMovies, (int)!rt::config.logFile.empty(), (int)rt::config.fastShaders, (int)rt::config.wideScreen, rt::config.buttonSize, rt::config.buttonOpacity, (int)rt::config.panInvert, rt::config.rotateSpeed, rt::config.renderScale, rt::config.upscaler);
	input::logOptions();
	patchProfileResolutions();
	status = "running";
	started = true;
	rt::spawnHostThread([game] {
		int code = rt::launch(game);
		rt::log("game exited with code %d", code);
		status = "exited";
	}, 256u << 20);
}

android_app* gApp = nullptr;
float downY = 0, lastY = 0;
bool dragged = false;

int32_t onInput(android_app*, AInputEvent* ev)
{
	if (started && !picking)
	{
		// the game is running: touches and keys become Win32 mouse / keyboard messages
		int32_t src = AInputEvent_getSource(ev);
		bool pad = (src & AINPUT_SOURCE_GAMEPAD) == AINPUT_SOURCE_GAMEPAD || (src & AINPUT_SOURCE_JOYSTICK) == AINPUT_SOURCE_JOYSTICK;
		if (AInputEvent_getType(ev) == AINPUT_EVENT_TYPE_KEY)
		{
			int k = AKeyEvent_getKeyCode(ev), a = AKeyEvent_getAction(ev);
			if (k == AKEYCODE_VOLUME_UP || k == AKEYCODE_VOLUME_DOWN || k == AKEYCODE_VOLUME_MUTE) return 0;   // let the system change the volume
			// gamepad buttons (and its d-pad / B / START sent as ordinary keys); a mouse's right button can arrive as BACK too
			bool padKey = (k >= AKEYCODE_BUTTON_A && k <= AKEYCODE_BUTTON_MODE) || (k >= AKEYCODE_BUTTON_1 && k <= AKEYCODE_BUTTON_16) || (pad && (k == AKEYCODE_BACK || k == AKEYCODE_MENU || (k >= AKEYCODE_DPAD_UP && k <= AKEYCODE_DPAD_CENTER)));
			if (padKey) { if (AKeyEvent_getRepeatCount(ev) == 0 && (a == AKEY_EVENT_ACTION_DOWN || a == AKEY_EVENT_ACTION_UP)) input::onPadKey(a == AKEY_EVENT_ACTION_DOWN, k); return 1; }
			if (k == AKEYCODE_BACK && (src & AINPUT_SOURCE_MOUSE) == AINPUT_SOURCE_MOUSE) return 1;
			if (a == AKEY_EVENT_ACTION_DOWN || a == AKEY_EVENT_ACTION_UP) input::onKey(a == AKEY_EVENT_ACTION_DOWN, k, AKeyEvent_getMetaState(ev));
			return 1;
		}
		if (AInputEvent_getType(ev) == AINPUT_EVENT_TYPE_MOTION)
		{
			int32_t raw = AMotionEvent_getAction(ev);
			int act = raw & AMOTION_EVENT_ACTION_MASK, idx = (raw & AMOTION_EVENT_ACTION_POINTER_INDEX_MASK) >> AMOTION_EVENT_ACTION_POINTER_INDEX_SHIFT;
			if (pad && !(src & AINPUT_SOURCE_CLASS_POINTER))
			{
				// gamepad sticks (the right one is Z / RZ on most pads, RX / RY on some), triggers, d-pad as a hat
				auto ax = [&](int a) { return AMotionEvent_getAxisValue(ev, a, 0); };
				float rx = ax(AMOTION_EVENT_AXIS_Z), ry = ax(AMOTION_EVENT_AXIS_RZ);
				if (rx == 0 && ry == 0) { rx = ax(AMOTION_EVENT_AXIS_RX); ry = ax(AMOTION_EVENT_AXIS_RY); }
				float lt = std::max(ax(AMOTION_EVENT_AXIS_LTRIGGER), ax(AMOTION_EVENT_AXIS_BRAKE)), rt_ = std::max(ax(AMOTION_EVENT_AXIS_RTRIGGER), ax(AMOTION_EVENT_AXIS_GAS));
				input::onPadAxes(ax(AMOTION_EVENT_AXIS_X), ax(AMOTION_EVENT_AXIS_Y), rx, ry, lt, rt_, ax(AMOTION_EVENT_AXIS_HAT_X), ax(AMOTION_EVENT_AXIS_HAT_Y));
				return 1;
			}
			if (src == AINPUT_SOURCE_MOUSE_RELATIVE)
			{
				// a captured mouse: x/y are the motion since the last sample; the samples batched into this event
				// (a fast mouse has several per frame) are in its history and count too
				float dx = AMotionEvent_getX(ev, 0), dy = AMotionEvent_getY(ev, 0);
				for (size_t i = 0, n = AMotionEvent_getHistorySize(ev); i < n; i++) { dx += AMotionEvent_getHistoricalX(ev, 0, i); dy += AMotionEvent_getHistoricalY(ev, 0, i); }
				input::onMouseRel(act, dx, dy, AMotionEvent_getButtonState(ev), AMotionEvent_getAxisValue(ev, AMOTION_EVENT_AXIS_VSCROLL, 0));
				if (input::takeKeyboardToggle()) { rt::log("keyboard: button clicked"); toggleKeyboard(gApp); }
				return 1;
			}
			if ((src & AINPUT_SOURCE_MOUSE) == AINPUT_SOURCE_MOUSE || AMotionEvent_getToolType(ev, 0) == AMOTION_EVENT_TOOL_TYPE_MOUSE)
			{
				{ static bool once = false; if (!once) { once = true; rt::log("input: mouse events: source %x, tool %d, window %dx%d", src, AMotionEvent_getToolType(ev, 0), window ? ANativeWindow_getWidth(window) : 0, window ? ANativeWindow_getHeight(window) : 0); } }
				input::onMouse(act, AMotionEvent_getX(ev, 0), AMotionEvent_getY(ev, 0), AMotionEvent_getButtonState(ev), AMotionEvent_getAxisValue(ev, AMOTION_EVENT_AXIS_VSCROLL, 0));
				if (input::takeKeyboardToggle()) { rt::log("keyboard: button clicked"); toggleKeyboard(gApp); }
				return 1;
			}
			if (act == AMOTION_EVENT_ACTION_HOVER_MOVE || act == AMOTION_EVENT_ACTION_HOVER_ENTER || act == AMOTION_EVENT_ACTION_HOVER_EXIT || act == AMOTION_EVENT_ACTION_SCROLL) return 1;   // (a stylus hovering)
			int n = (int)std::min<size_t>(AMotionEvent_getPointerCount(ev), 5);
			float xs[5], ys[5];
			for (int i = 0; i < n; i++) { xs[i] = AMotionEvent_getX(ev, i); ys[i] = AMotionEvent_getY(ev, i); }
			input::onTouch(act, idx, n, xs, ys);
			if (input::takeKeyboardToggle()) { rt::log("keyboard: button tapped"); toggleKeyboard(gApp); }
			if (input::takeHaptic()) haptic(gApp);
			return 1;
		}
		return 0;
	}
	if (AInputEvent_getType(ev) != AINPUT_EVENT_TYPE_MOTION) return 0;
	int act = AMotionEvent_getAction(ev) & AMOTION_EVENT_ACTION_MASK;
	float y = AMotionEvent_getY(ev, 0);
	if (act == AMOTION_EVENT_ACTION_DOWN) { downY = lastY = y; dragged = false; }
	else if (act == AMOTION_EVENT_ACTION_MOVE && picking)
	{
		if (fabsf(y - downY) > pickCh / 2) dragged = true;
		int rowsMoved = (int)((lastY - y) / pickCh);
		if (rowsMoved != 0)
		{
			pickScroll = std::max(0, std::min(pickScroll + rowsMoved, std::max(0, (int)pickEntries.size() - 1)));
			lastY = y;
			dirty = true;
		}
	}
	else if (act == AMOTION_EVENT_ACTION_UP && !dragged)
	{
		int line = (int)(y / pickCh) - 1;   // line 0 is the header
		if (!picking)
		{
			if (line < 0) startPicking();
		}
		else if (line >= 0)
		{
			int i = pickScroll + line;
			if (i < (int)pickEntries.size())
			{
				PickEntry e = pickEntries[i];
				if (e.kind == 2)
				{
					std::string game = gameIn(e.path);
					if (FILE* f = fopen(savedFile.c_str(), "w")) { fputs(game.c_str(), f); fclose(f); }
					picking = false;
					dirty = true;
					if (started) pushLine("Folder saved: " + game + " - restart the app to use it.");
					else startGame(game);
				}
				else { pickDir = e.path; rebuildPick(); }
			}
		}
		else rebuildPick();
	}
	return 1;
}

void onCmd(android_app* app, int32_t cmd)
{
	if (cmd == APP_CMD_INIT_WINDOW)
	{
		window = app->window;
		// Android 11+: the picture changes 30 (or 60) times a second, so the display runs at a multiple of it (no
		// 144 Hz, where 30 fps frames would stay 4 and 5 refreshes in turn)
		typedef int32_t (*SetFrameRate)(ANativeWindow*, float, int8_t);
		static SetFrameRate sfr = (SetFrameRate)dlsym(RTLD_DEFAULT, "ANativeWindow_setFrameRate");
		if (sfr && window && rt::config.framePacing) { int32_t r = sfr(window, rt::gFps60 ? 60.f : 30.f, 1); rt::log("pacing: window frame rate %d fps (%d)", rt::gFps60 ? 60 : 30, r); }
		gfx::setWindow(window); dirty = true;
	}
	if (cmd == APP_CMD_TERM_WINDOW) { gfx::setWindow(nullptr); window = nullptr; }
	// another app in front / home / screen off: pause the game until it is visible again
	if (cmd == APP_CMD_PAUSE && started) rt::setBackground(true);
	if (cmd == APP_CMD_RESUME) rt::setBackground(false);
}
}

void android_main(android_app* app)
{
	gApp = app;
	registerNatives(app);
	app->onAppCmd = onCmd;
	app->onInputEvent = onInput;
	ANativeActivity_setWindowFlags(app->activity, AWINDOW_FLAG_KEEP_SCREEN_ON, 0);   // no screen timeout while playing
	savedFile = std::string(app->activity->internalDataPath ? app->activity->internalDataPath : "/data/local/tmp") + "/gamepath.txt";
	rt::logHook = logSink;
	rt::config.dataRoot = app->activity->internalDataPath ? app->activity->internalDataPath : "/data/local/tmp";
#ifdef RA3_GAME_113
	rt::config.logFile = "/sdcard/ra3_native_steam.log";   // RA3 Native Steam
#else
	rt::config.logFile = "/sdcard/ra3_native.log";
#endif
	// settings chosen in the launcher (LauncherActivity writes <app data>/launcher.cfg as key=value lines)
	if (FILE* f = fopen((rt::config.dataRoot + "/launcher.cfg").c_str(), "r"))
	{
		quietStart = true;
		char ln[512];
		while (fgets(ln, sizeof ln, f))
		{
			std::string l = ln;
			while (!l.empty() && (l.back() == '\n' || l.back() == '\r' || l.back() == ' ')) l.pop_back();
			size_t eq = l.find('=');
			if (eq == std::string::npos) continue;
			std::string k = l.substr(0, eq), v = l.substr(eq + 1);
			if (k == "language" && !v.empty() && v.find_first_of("/\\ \"") == std::string::npos) rt::config.language = v;
			else if (k == "cutscenes") rt::config.playMovies = v == "1";
			else if (k == "renderer") { if (v == "opengl" || v == "vulkan") { rt::config.renderer = v; rt::config.rendererSet = true; } }
			else if (k == "mod") { if (v.find('"') == std::string::npos && v.find("..") == std::string::npos) rt::config.mod = v; }
			else if (k == "log") { if (v != "1") rt::config.logFile.clear(); }
			else if (k == "fps60") rt::config.fps60 = v == "1";
			else if (k == "perf_overlay") rt::config.perfOverlay = v == "1";
			else if (k == "device") rt::log("launcher: phone state at start: %s", v.c_str());
			else if (k == "fast_shaders") rt::config.fastShaders = v == "1";
			else if (k == "render_scale") { int s = atoi(v.c_str()); rt::config.renderScale = s == -1 ? -1 : s >= 25 && s <= 100 ? s : 0; }
			else if (k == "frame_pacing") rt::config.framePacing = atoi(v.c_str()) != 0;
			else if (k == "fxaa") rt::config.fxaa = atoi(v.c_str()) != 0;
			else if (k == "upscaler") { int u = atoi(v.c_str()); rt::config.upscaler = u >= 0 && u <= 2 ? u : 1; }
			else if (k == "wide_screen") rt::config.wideScreen = v == "1";
			else if (k == "button_size") { int pc = atoi(v.c_str()); if (pc >= 50 && pc <= 300) rt::config.buttonSize = pc; }
			else if (k == "button_opacity") { int pc = atoi(v.c_str()); if (pc >= 10 && pc <= 100) rt::config.buttonOpacity = pc; }
			else if (k == "pan_invert") rt::config.panInvert = v == "1";
			else if (k == "rotate_speed") { int pc = atoi(v.c_str()); if (pc >= 50 && pc <= 2000) rt::config.rotateSpeed = pc; }
			else if (input::setOption(k, v)) {}
			else if (k == "ui_scale") { int pc = atoi(v.c_str()); if (pc >= 100 && pc <= 200) rt::config.uiScale = pc / 100.f; }
			else if (k == "gamepath" && !v.empty())
			{
				// the launcher found or was given the game: remember it like the in-app picker does
				if (FILE* g = fopen(savedFile.c_str(), "w")) { fputs(v.c_str(), g); fclose(g); }
			}
		}
		fclose(f);
	}
	bool asked = false;
	int tick = 0;

	while (!app->destroyRequested)
	{
		int ev;
		android_poll_source* src;
		// (about 20 frames a second while the loading screen moves)
		while (ALooper_pollOnce(quietStart && started && !gfx::ownedByGame() ? 50 : 100, nullptr, &ev, (void**)&src) >= 0)
			if (src) src->process(app, src);

		if (!started && window)
		{
			if (!hasAllFilesAccess(app))
			{
				status = "waiting for 'All files access' permission";
				if (!asked) { asked = true; pushLine("Grant 'All files access' to RA3 Native in the Settings screen, then return here."); requestAllFilesAccess(app); }
			}
			else if (!picking && tick % 10 == 0)
			{
				std::string game;
				if (FILE* f = fopen(savedFile.c_str(), "r")) { char buf[1024] = {}; if (fgets(buf, sizeof buf, f)) game = buf; fclose(f); }
				if (game.empty() || !exists(game)) game = findGame();
				if (game.empty())
				{
					status = "choose the game folder";
					pushLine(std::string(gb::kExe) + " not found automatically - pick the game folder.");
					startPicking();
				}
				else startGame(game);
			}
		}
		tick++;
		gfx::servicePlatform();
		if (window && (dirty.exchange(false) || (quietStart && !gfx::ownedByGame()))) draw(window);
		{
			// remember how much the game read before its first frame: the next loading screen's 100%
			static bool saved = false;
			if (!saved && started && gfx::ownedByGame())
			{
				saved = true;
				uint64_t rb = 0, ru = 0, rc = 0;
				rt::ioStats(rb, ru, rc);
				if (rb > (16ull << 20)) if (FILE* f = fopen((rt::config.dataRoot + "/loadbytes").c_str(), "w")) { fprintf(f, "%llu\n", (unsigned long long)rb); fclose(f); }
			}
		}
	}
	// The activity is gone (closed from the recent apps list, or finished by the system). The game's threads would
	// otherwise keep running in a process without a window, using CPU and battery for hours: end the process.
	if (started)
	{
		rt::log("activity destroyed: exiting");
		_exit(0);
	}
}
