package org.ra3native;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.BufferedReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

// Start screen: settings in the style of the game's menus, then launches the game (MainActivity).
// Settings go to <app data>/launcher.cfg, which the native side reads at start.
public class LauncherActivity extends Activity {
    // palette
    static final int RED = 0xffd0161a, RED_DARK = 0xff6e0a0c, RED_GLOW = 0xffff3b30;
    static final int STEEL = 0xff2a2d31, STEEL_LIGHT = 0xff4a4f55, STEEL_EDGE = 0xff7b828a;
    static final int TEXT = 0xffeceae4, TEXT_DIM = 0xff9da3a8, YELLOW = 0xffffc21a;

    SharedPreferences prefs;
    Typeface condensed, condensedBold;
    TextView langValue, modValue, gameText, playButton, warnText, statusText;
    // mods: "<folder>/<file>.skudef" under the Mods folder of the game folder; "" = the game without a mod
    List<String> mods = new ArrayList<>();
    Backdrop backdrop;
    volatile boolean busy;
    List<String> languages = new ArrayList<>();
    String gamePath = "";
    FrameLayout rootView;
    GamepadEditor padEditor;   // the gamepad set-up while it is open

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (MainActivity.running) {   // the game is already running in this process: go back to it
            startActivity(new Intent(this, MainActivity.running113 ? MainActivity113.class : MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
            finish();
            return;
        }
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        condensed = Typeface.create("sans-serif-condensed", Typeface.NORMAL);
        condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD);
        gamePath = prefs.getString("gamepath", "");
        if (gamePath.isEmpty()) gamePath = readText(new File(getFilesDir(), "gamepath.txt")).trim();
        buildUi();
        checkUpdate();
    }

    // At the start: is there a newer stable release on GitHub? (SYSTEM > CHECK FOR UPDATES; test builds do not ask.)
    // Silent when offline or GitHub does not answer; at most every 6 hours, and a skipped version is not offered again.
    void checkUpdate() {
        final String cur = BuildConfig.VERSION_NAME;
        if (!prefs.getBoolean("update_check", true) || !cur.matches("\\d+(\\.\\d+){1,2}")) return;
        if (System.currentTimeMillis() - prefs.getLong("update_checked_at", 0) < 6 * 3600 * 1000L) return;
        new Thread(() -> {
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("https://api.github.com/repos/blackorange-sketch/RA3-Native/releases/latest").openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                if (c.getResponseCode() != 200) return;
                StringBuilder sb = new StringBuilder();
                try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line).append('\n');
                }
                org.json.JSONObject o = new org.json.JSONObject(sb.toString());
                String tag = o.optString("tag_name", "");
                String v = tag.startsWith("v") ? tag.substring(1) : tag;
                String url = o.optString("html_url", "https://github.com/blackorange-sketch/RA3-Native/releases/latest");
                String notes = o.optString("body", "");
                prefs.edit().putLong("update_checked_at", System.currentTimeMillis()).apply();
                if (!newerVersion(v, cur) || v.equals(prefs.getString("update_skip", ""))) return;
                runOnUiThread(() -> showUpdate(v, cur, url, notes));
            } catch (Exception ignored) {}
        }, "update-check").start();
    }

    static boolean newerVersion(String a, String b) {
        String[] x = a.split("[.-]"), y = b.split("[.-]");
        for (int i = 0; i < 3; i++) {
            int p = 0, q = 0;
            try { if (i < x.length) p = Integer.parseInt(x[i]); } catch (NumberFormatException e) { return false; }
            try { if (i < y.length) q = Integer.parseInt(y[i]); } catch (NumberFormatException e) { return false; }
            if (p != q) return p > q;
        }
        return false;
    }

    void showUpdate(String v, String cur, String url, String notes) {
        if (isFinishing() || isDestroyed()) return;
        // the first lines of the release notes, without the Markdown marks
        StringBuilder brief = new StringBuilder();
        int lines = 0;
        for (String l : notes.split("\n")) {
            String t = l.replaceAll("[#*`_>|]", "").replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1").trim();
            if (t.isEmpty() || t.startsWith("---")) continue;
            if (t.startsWith("- ")) t = "•  " + t.substring(2);
            brief.append(t).append('\n');
            if (++lines >= 8) break;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Update available: v" + v)
                .setMessage("You have v" + cur + ".\n\n" + brief.toString().trim())
                .setPositiveButton("DOWNLOAD", (d, w) -> { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {} })
                .setNeutralButton("SKIP THIS VERSION", (d, w) -> prefs.edit().putString("update_skip", v).apply())
                .setNegativeButton("LATER", null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (prefs == null) return;
        refreshGame();
        // first start: settings suggested for the GPU (once; again from GRAPHICS > RECOMMENDED SETTINGS)
        if (!prefs.getBoolean("auto_setup_done", false)) new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> autoSetup(false), 900);
        hideSystemUi();
        if (backdrop != null) backdrop.setRunning(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (backdrop != null) backdrop.setRunning(false);   // no animation behind the game or another app
    }

    void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    boolean hasStorage() {
        return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
    }

    // ---------------------------------------------------------------- UI
    // options in tabs; toggles switch with a tap anywhere on their row, percent values are sliders
    static final String[] TABS = {"GAME", "CONTROLS", "GRAPHICS", "SYSTEM"};
    final LinearLayout[] tabPages = new LinearLayout[TABS.length];
    final TextView[] tabLabels = new TextView[TABS.length];
    final List<List<Runnable>> resetters = new ArrayList<>();
    List<Runnable> curReset;   // the tab being built: how to put its options back to their defaults
    View tabIndicator;
    LinearLayout tabRow;
    ScrollView optScroll;
    int curTab = -1;

    void buildUi() {
        FrameLayout root = new FrameLayout(this);
        rootView = root;
        backdrop = new Backdrop(this);
        root.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(28), dp(14), dp(28), dp(22));
        root.addView(row, new FrameLayout.LayoutParams(-1, -1));

        // left: title and main buttons
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        row.addView(left, new LinearLayout.LayoutParams(0, -1, 1f));

        left.addView(label("COMMAND & CONQUER", 11, TEXT_DIM, true, 0.3f));
        TextView title = label("RED ALERT 3", 34, RED, true, 0.04f);
        title.setSingleLine(true);
        title.setShadowLayer(dp(10), 0, dp(2), 0xcc000000);
        left.addView(title);
        TextView sub = label(BuildConfig.STEAM ? "NATIVE  •  ANDROID  •  STEAM" : "NATIVE  •  ANDROID", 10, YELLOW, true, 0.35f);
        sub.setPadding(dp(2), dp(2), 0, dp(12));
        left.addView(sub);

        playButton = menuButton("PLAY", true);
        playButton.setOnClickListener(v -> play());
        left.addView(playButton, buttonLp());
        setPlayEnabled(false);
        TextView folder = menuButton("GAME FOLDER", false);
        folder.setOnClickListener(v -> chooseFolder());
        left.addView(folder, buttonLp());
        TextView exit = menuButton("EXIT", false);
        exit.setOnClickListener(v -> finishAndRemoveTask());
        left.addView(exit, buttonLp());

        View spacer = new View(this);
        left.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));
        gameText = label("", 10, TEXT_DIM, false, 0f);
        left.addView(gameText);
        TextView ver = label(versionLabel(), 9, 0xff6b7176, false, 0.2f);
        left.addView(ver);

        // right: settings panel
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(new PanelDrawable());
        panel.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(350), -1);
        plp.leftMargin = dp(24);
        row.addView(panel, plp);

        // tabs, with a red bar sliding under the chosen one
        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TABS.length; i++) {
            final int k = i;
            TextView tl = label(TABS[i], 12, TEXT_DIM, true, 0.15f);
            tl.setGravity(Gravity.CENTER);
            tl.setPadding(0, dp(7), 0, dp(7));
            tl.setBackground(rowBg());
            tl.setOnClickListener(v -> selectTab(k, true));
            tabLabels[i] = tl;
            tabRow.addView(tl, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        panel.addView(tabRow, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout bar = new FrameLayout(this);
        View rule = new View(this);
        rule.setBackgroundColor(0x66d0161a);
        bar.addView(rule, new FrameLayout.LayoutParams(-1, dp(1), Gravity.BOTTOM));
        tabIndicator = new View(this);
        tabIndicator.setBackgroundColor(RED);
        bar.addView(tabIndicator, new FrameLayout.LayoutParams(0, dp(3), Gravity.BOTTOM));
        panel.addView(bar, new LinearLayout.LayoutParams(-1, dp(3)));
        // the bar follows the tab once the row knows its size (and after a size change)
        tabRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol) placeIndicator(false); });

        optScroll = new ScrollView(this);
        optScroll.setVerticalScrollBarEnabled(false);
        optScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        FrameLayout pages = new FrameLayout(this);
        optScroll.addView(pages);
        panel.addView(optScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        for (int i = 0; i < TABS.length; i++) {
            LinearLayout pg = new LinearLayout(this);
            pg.setOrientation(LinearLayout.VERTICAL);
            pg.setPadding(0, dp(6), 0, dp(6));
            pg.setVisibility(View.GONE);
            pages.addView(pg, new FrameLayout.LayoutParams(-1, -2));
            tabPages[i] = pg;
            resetters.add(new ArrayList<>());
        }

        // GAME
        LinearLayout pg = tabPages[0]; curReset = resetters.get(0);
        langValue = chooserRow(pg, "INTERFACE LANGUAGE", "Language files found in the game folder (tap the name for the list)", this::stepLanguage, this::pickLanguage);
        modValue = chooserRow(pg, "MOD", "Mods in the Mods folder of the game folder (copy them there from Documents/Red Alert 3/Mods)", this::stepMod, this::pickMod);
        showMod();
        toggleRow(pg, "CUTSCENES", "Intro, briefings and campaign videos", "cutscenes", true);
        warnText = label("", 10, YELLOW, false, 0f);
        warnText.setPadding(0, dp(8), 0, 0);
        pg.addView(warnText);

        // CONTROLS
        pg = tabPages[1]; curReset = resetters.get(1);
        sliderRow(pg, "HUD SIZE", "Enlarges the minimap, build menu and other corner panels", "ui_scale", UI_SCALES, 110);
        sliderRow(pg, "BUTTON SIZE", "Size of the on-screen hotkey buttons", "button_size", new int[]{80, 90, 100, 110, 120, 130, 140, 150, 160, 180, 200}, 100);
        sliderRow(pg, "BUTTON OPACITY", "How solid the on-screen buttons are (lower: more of the map shows through)", "button_opacity", new int[]{30, 40, 50, 60, 70, 80, 90, 100}, 100);
        sliderRow(pg, "CAMERA ROTATION", "How fast a two-finger drag turns the camera", "rotate_speed", new int[]{100, 200, 300, 400, 500, 600, 700, 800, 900, 1000}, 300);
        toggleRow(pg, "DRAG THE MAP", "Swipe moves the map under your finger (off: swipe moves the camera, like the mouse)", "pan_invert", false);
        listRow(pg, "TOUCH CONTROLS", "GESTURES: tap clicks where you touch, swipe scrolls  •  TOUCHPAD: the finger moves a cursor like on a laptop (tap clicks, hold or tap-and-drag selects, two fingers scroll and zoom, three turn the camera)",
                "touch_mode", new String[]{"GESTURES", "TOUCHPAD"}, new int[]{0, 1}, 0);
        listRow(pg, "MOUSE CAPTURE", "The game takes the mouse: no system cursor, the game's cursor follows the mouse. AUTO: in Samsung DeX or on an external screen. Switch apps with Alt+Tab or the taskbar while it is on",
                "mouse_capture", new String[]{"AUTO", "ON", "OFF"}, new int[]{0, 1, 2}, 0);
        sliderRow(pg, "MOUSE SPEED", "How fast a captured mouse moves the cursor (without the capture the system sets it)", "mouse_speed", new int[]{25, 50, 75, 100, 125, 150, 175, 200, 250, 300, 400}, 100);
        toggleRow(pg, "BUTTON VIBRATION", "A short buzz when an on-screen button is pressed", "button_haptics", true);
        toggleRow(pg, "HIDE BUTTONS WITH MOUSE / GAMEPAD", "The on-screen buttons hide while a mouse or gamepad is used, and come back with the next touch", "hide_buttons", true);
        sliderRow(pg, "CURSOR SPEED", "How fast the gamepad stick and the touchpad move the cursor", "cursor_speed", new int[]{25, 50, 75, 100, 125, 150, 175, 200, 250, 300}, 100);
        listRow(pg, "STICK RESPONSE", "How the gamepad stick moves the cursor. NORMAL: precise near the centre, builds up speed, fastest when held at the edge  •  SOFT: slower and gentler  •  SHARP: full speed at once",
                "stick_response", new String[]{"SOFT", "NORMAL", "SHARP"}, new int[]{0, 1, 2}, 1);
        sliderRow(pg, "GAMEPAD MAP SCROLL", "How fast the gamepad stick scrolls the map", "pad_pan_speed", new int[]{50, 75, 100, 125, 150, 175, 200}, 100);
        LinearLayout padRow = optionRow(pg, "GAMEPAD", "Buttons and sticks of a connected gamepad: what each one does (a mouse and a keyboard work as on a PC)");
        TextView setUp = arrow("SET UP  ▶");
        setUp.setOnClickListener(v -> openGamepad());
        padRow.addView(setUp);

        // GRAPHICS
        pg = tabPages[2]; curReset = resetters.get(2);
        listRow(pg, "RENDER RESOLUTION", "The game renders at this share of the screen height, the upscaler enlarges it (lower: faster and cooler). With the Vulkan renderer only the 3D is scaled: menus and the sidebar stay sharp. AUTO: picked at each start from the GPU clock the phone allows. GAME SETTING: the resolution in the game's options",
                "render_scale", new String[]{"GAME SETTING", "AUTO", "100%", "85%", "75%", "67%", "50%"}, new int[]{0, -1, 100, 85, 75, 67, 50}, 0);
        listRow(pg, "UPSCALER", "How the picture is enlarged to the screen: SGSR (made for Snapdragon, sharp, cheap), FSR 1 (AMD, two passes), BILINEAR (soft)",
                "upscaler", new String[]{"BILINEAR", "SGSR", "FSR 1"}, new int[]{0, 1, 2}, 1);
        toggleRow(pg, "FRAME PACING", "Every frame stays on the screen for the same time, as with V-sync on a PC: steadier motion at 30 FPS. Off: each frame shows as soon as it is ready", "frame_pacing", true);
        toggleRow(pg, "ANTI-ALIASING (FXAA)", "Smooths the jagged edges of units, buildings and terrain. Only the 3D: the interface and text stay sharp. One light pass on the GPU", "fxaa", false);
        toggleRow(pg, "WIDE SCREEN", "The game fills the whole screen instead of 16:9 (more of the map, buttons on top)", "wide_screen", false);
        toggleRow(pg, "VULKAN RENDERER", "Experimental: draws with Vulkan instead of OpenGL ES (off: OpenGL ES)", "vulkan", vulkanDefault());
        toggleRow(pg, "FAST SHADERS", "Lower precision in pixel shaders: faster on Mali and weaker GPUs, rare visual glitches", "fast_shaders", false);
        toggleRow(pg, "PERFORMANCE OVERLAY", "Frame time, GPU time, GPU clock, battery and temperatures under the FPS counter", "perf_overlay", false);
        LinearLayout recRow = optionRow(pg, "RECOMMENDED SETTINGS", "Renderer, render resolution and upscaler suggested for this phone's GPU");
        TextView recBtn = arrow("CHECK  ▶");
        recBtn.setOnClickListener(v -> autoSetup(true));
        recRow.addView(recBtn);

        // SYSTEM
        pg = tabPages[3]; curReset = resetters.get(3);
        toggleRow(pg, "CHECK FOR UPDATES", "At the start, looks for a new stable version on GitHub and offers to download it", "update_check", true);
        toggleRow(pg, "LOG FILE", "Writes /sdcard/" + (BuildConfig.STEAM ? "ra3_native_steam.log" : "ra3_native.log") + " for bug reports, and a short copy, " + (BuildConfig.STEAM ? "ra3_native_steam_short.log" : "ra3_native_short.log") + " (a few KB: settings, speed, frame pacing, errors)", "log", logDefault());

        for (int i = 0; i < TABS.length; i++) if (!resetters.get(i).isEmpty()) resetButton(tabPages[i], i);
        curReset = null;

        statusText = label("", 10, YELLOW, true, 0.15f);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.LEFT);
        slp.leftMargin = dp(28); slp.bottomMargin = dp(14);
        root.addView(statusText, slp);

        setContentView(root);
        selectTab(prefs.getInt("tab", 0), false);
        animateIn(left, panel);
    }

    // the screen comes together: the title and buttons slide in one after another, the panel from the right
    void animateIn(LinearLayout left, View panel) {
        android.view.animation.DecelerateInterpolator di = new android.view.animation.DecelerateInterpolator(2f);
        for (int i = 0; i < left.getChildCount(); i++) {
            View c = left.getChildAt(i);
            c.setAlpha(0f);
            c.setTranslationX(-dp(40));
            c.animate().alpha(1f).translationX(0f).setStartDelay(80 + 55L * i).setDuration(420).setInterpolator(di).start();
        }
        panel.setAlpha(0f);
        panel.setTranslationX(dp(70));
        panel.animate().alpha(1f).translationX(0f).setStartDelay(160).setDuration(520).setInterpolator(di).start();
    }

    // ---- recommended settings: the GPU's name from a throw-away OpenGL ES context
    static String gpuName() {
        android.opengl.EGLDisplay d = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY);
        String r = "";
        try {
            int[] ver = new int[2];
            if (!android.opengl.EGL14.eglInitialize(d, ver, 0, ver, 1)) return "";
            int[] attr = {android.opengl.EGL14.EGL_RENDERABLE_TYPE, android.opengl.EGL14.EGL_OPENGL_ES2_BIT, android.opengl.EGL14.EGL_SURFACE_TYPE, android.opengl.EGL14.EGL_PBUFFER_BIT, android.opengl.EGL14.EGL_NONE};
            android.opengl.EGLConfig[] cfgs = new android.opengl.EGLConfig[1];
            int[] n = new int[1];
            if (!android.opengl.EGL14.eglChooseConfig(d, attr, 0, cfgs, 0, 1, n, 0) || n[0] < 1) return "";
            android.opengl.EGLContext c = android.opengl.EGL14.eglCreateContext(d, cfgs[0], android.opengl.EGL14.EGL_NO_CONTEXT, new int[]{android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, android.opengl.EGL14.EGL_NONE}, 0);
            android.opengl.EGLSurface sf = android.opengl.EGL14.eglCreatePbufferSurface(d, cfgs[0], new int[]{android.opengl.EGL14.EGL_WIDTH, 1, android.opengl.EGL14.EGL_HEIGHT, 1, android.opengl.EGL14.EGL_NONE}, 0);
            if (android.opengl.EGL14.eglMakeCurrent(d, sf, sf, c)) {
                String g = android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_RENDERER);
                if (g != null) r = g;
            }
            android.opengl.EGL14.eglMakeCurrent(d, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT);
            android.opengl.EGL14.eglDestroySurface(d, sf);
            android.opengl.EGL14.eglDestroyContext(d, c);
        } catch (Throwable ignored) {
        } finally {
            android.opengl.EGL14.eglTerminate(d);
        }
        return r;
    }

    // Adreno 7xx and newer (Snapdragon 8 Gen 1 and later): Vulkan with the 3D at 85% (interface sharp), SGSR; older Adreno,
    // Mali / Immortalis, PowerVR, Xclipse: OpenGL ES (the Vulkan renderer is tested on Adreno only) at 75%, SGSR
    void autoSetup(final boolean asked) {
        new Thread(() -> {
            final String gpu = gpuName();
            runOnUiThread(() -> {
                if (isFinishing()) return;
                prefs.edit().putBoolean("auto_setup_done", true).apply();
                boolean vk = false; int scale = 75; int up = 1;
                String why;
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("Adreno[^0-9]*([0-9]{3})").matcher(gpu);
                if (m.find()) {
                    int n = Integer.parseInt(m.group(1));
                    if (n >= 800) { vk = true; scale = 100; why = "a very fast Adreno: Vulkan, full resolution"; }
                    else if (n >= 700) { vk = true; scale = -1; why = "a fast Adreno: Vulkan, the 3D's resolution picked at each start from the GPU clock the phone allows, menus sharp"; }
                    else if (n >= 600) { scale = 75; why = "an Adreno 600-series: OpenGL ES at 75%"; }
                    else { scale = 67; why = "an older Adreno: OpenGL ES at 67%"; }
                } else if (gpu.isEmpty()) { why = "the GPU could not be read: OpenGL ES at 75%"; }
                else { why = "not an Adreno (the Vulkan renderer is tested on Adreno only): OpenGL ES at 75%"; }
                final boolean fvk = vk; final int fscale = scale, fup = up;
                String msg = "GPU: " + (gpu.isEmpty() ? "unknown" : gpu) + "\n\nSuggested for " + why + ":\n\n"
                        + "•  RENDERER: " + (vk ? "VULKAN" : "OPENGL ES") + "\n"
                        + "•  RENDER RESOLUTION: " + (scale < 0 ? "AUTO" : scale + "%") + "\n"
                        + "•  UPSCALER: SGSR\n\nEverything can be changed later in GRAPHICS.";
                new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("RECOMMENDED SETTINGS")
                        .setMessage(msg)
                        .setPositiveButton("APPLY", (dlg, w) -> {
                            prefs.edit().putBoolean("vulkan", fvk).putInt("render_scale", fscale).putInt("upscaler", fup).apply();
                            status("RECOMMENDED SETTINGS APPLIED", YELLOW);
                            recreate();
                        })
                        .setNegativeButton(asked ? "CANCEL" : "KEEP MINE", null)
                        .show();
            });
        }).start();
    }

    // what may hold the GPU's clock down, for the log: battery saver, the thermal status, Android's game mode, charge
    String deviceState() {
        StringBuilder b = new StringBuilder();
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                b.append("battery saver ").append(pm.isPowerSaveMode() ? "ON" : "off");
                String[] ts = {"none", "light", "moderate", "severe", "critical", "emergency", "shutdown"};
                int t = pm.getCurrentThermalStatus();
                b.append(", thermal status ").append(t >= 0 && t < ts.length ? ts[t] : String.valueOf(t));
                b.append(", idle ").append(pm.isDeviceIdleMode() ? "yes" : "no");
            }
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                android.app.GameManager gm = (android.app.GameManager) getSystemService(android.content.Context.GAME_SERVICE);
                if (gm != null) {
                    String[] gn = {"unsupported", "standard", "performance", "battery", "custom"};
                    int g = gm.getGameMode();
                    b.append(", game mode ").append(g >= 0 && g < gn.length ? gn[g] : String.valueOf(g));
                }
            }
            android.os.BatteryManager bm = (android.os.BatteryManager) getSystemService(BATTERY_SERVICE);
            if (bm != null) b.append(", battery ").append(bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)).append("%").append(bm.isCharging() ? " charging" : "");
            b.append(", ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append(", Android ").append(android.os.Build.VERSION.RELEASE);
        } catch (Throwable e) { b.append(" (").append(e.getClass().getSimpleName()).append(')'); }
        return b.toString().replace('\n', ' ');
    }

    void openGamepad() {
        if (padEditor != null) return;
        padEditor = new GamepadEditor(this);
        padEditor.open(rootView);
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (padEditor != null) {
            if (padEditor.onKey(e)) return true;
            if (e.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK) { if (e.getAction() == android.view.KeyEvent.ACTION_UP) padEditor.close(); return true; }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        if (padEditor != null && padEditor.onMotion(e)) return true;
        return super.dispatchGenericMotionEvent(e);
    }

    void selectTab(int i, boolean anim) {
        i = Math.max(0, Math.min(TABS.length - 1, i));
        int old = curTab;
        if (old == i) return;
        curTab = i;
        prefs.edit().putInt("tab", i).apply();
        for (int k = 0; k < TABS.length; k++) {
            tabLabels[k].setTextColor(k == i ? TEXT : TEXT_DIM);
            tabPages[k].setVisibility(k == i ? View.VISIBLE : View.GONE);
        }
        optScroll.scrollTo(0, 0);
        placeIndicator(anim);
        if (anim && old >= 0) {
            LinearLayout pg = tabPages[i];
            pg.setAlpha(0f);
            pg.setTranslationX(dp(old < i ? 28 : -28));
            pg.animate().alpha(1f).translationX(0f).setDuration(230).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            tabLabels[i].performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    void placeIndicator(boolean anim) {
        if (curTab < 0 || tabIndicator == null) return;
        View tl = tabLabels[curTab];
        if (tl.getWidth() == 0) return;
        ViewGroup.LayoutParams lp = tabIndicator.getLayoutParams();
        if (lp.width != tl.getWidth()) { lp.width = tl.getWidth(); tabIndicator.setLayoutParams(lp); }
        if (anim) tabIndicator.animate().translationX(tl.getLeft()).setDuration(240).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        else { tabIndicator.animate().cancel(); tabIndicator.setTranslationX(tl.getLeft()); }
    }

    void status(final String text, final int color) {
        runOnUiThread(() -> {
            if (!text.equals(statusText.getText().toString())) {
                statusText.setAlpha(0.2f);
                statusText.animate().alpha(1f).setDuration(200).start();
            }
            statusText.setText(text); statusText.setTextColor(color);
        });
    }

    LinearLayout.LayoutParams buttonLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(230), dp(40));
        lp.bottomMargin = dp(9);
        return lp;
    }

    TextView label(String s, float sp, int color, boolean bold, float spacing) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(bold ? condensedBold : condensed);
        t.setLetterSpacing(spacing);
        t.setIncludeFontPadding(false);
        return t;
    }

    TextView arrow(String s) {
        TextView t = label(s, 12, YELLOW, true, 0f);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(9), dp(5), dp(9), dp(5));
        t.setBackground(bevel(STEEL_LIGHT, STEEL, STEEL_EDGE, 0xff5a6066, 0xff33373b));
        pressable(t);
        return t;
    }

    // angled red/steel button, as in the game's menus
    TextView menuButton(String s, boolean primary) {
        TextView t = label(s, 15, TEXT, true, 0.2f);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(18), 0, dp(14), 0);
        t.setBackground(new ButtonDrawable(primary));
        t.setClickable(true);
        pressable(t);
        return t;
    }

    // shrinks a little under the finger (the click itself goes on as usual)
    void pressable(View v) {
        v.setOnTouchListener((x, e) -> {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN && x.isEnabled()) x.animate().scaleX(0.96f).scaleY(0.96f).setDuration(70).start();
            else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL) x.animate().scaleX(1f).scaleY(1f).setDuration(160).start();
            return false;
        });
    }

    StateListDrawable bevel(int top, int bottom, int edge, int topP, int bottomP) {
        GradientDrawable n = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        n.setStroke(dp(1), edge);
        GradientDrawable p = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{topP, bottomP});
        p.setStroke(dp(1), RED_GLOW);
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed}, p);
        d.addState(new int[]{}, n);
        return d;
    }

    // a faint highlight while pressed (rows and tabs)
    StateListDrawable rowBg() {
        StateListDrawable d = new StateListDrawable();
        GradientDrawable p = new GradientDrawable();
        p.setColor(0x26ffffff);
        d.addState(new int[]{android.R.attr.state_pressed}, p);
        d.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0));
        d.setExitFadeDuration(180);
        return d;
    }

    LinearLayout optionRow(LinearLayout parent, String name, String hint) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(4), dp(7), dp(4), dp(7));
        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.addView(label(name, 12, TEXT, true, 0.1f));
        TextView h = label(hint, 9.5f, TEXT_DIM, false, 0f);
        h.setPadding(0, dp(2), dp(8), 0);
        txt.addView(h);
        r.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));
        parent.addView(r);
        View sep = new View(this);
        sep.setBackgroundColor(0x22ffffff);
        parent.addView(sep, new LinearLayout.LayoutParams(-1, 1));
        return r;
    }

    // a value with arrows; the value itself opens the full list
    TextView chooserRow(LinearLayout parent, String name, String hint, final java.util.function.IntConsumer step, final Runnable pick) {
        LinearLayout r = optionRow(parent, name, hint);
        LinearLayout sel = new LinearLayout(this);
        sel.setGravity(Gravity.CENTER_VERTICAL);
        TextView prev = arrow("◀"), next = arrow("▶");
        final TextView v = label("", 12, TEXT, true, 0.12f);
        v.setGravity(Gravity.CENTER);
        v.setMinWidth(dp(84));
        v.setMaxWidth(dp(150));
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setPadding(dp(6), dp(5), dp(6), dp(5));
        v.setBackground(rowBg());
        v.setOnClickListener(x -> pick.run());
        prev.setOnClickListener(x -> { step.accept(-1); bump(v); });
        next.setOnClickListener(x -> { step.accept(1); bump(v); });
        sel.addView(prev); sel.addView(v); sel.addView(next);
        r.addView(sel);
        return v;
    }

    void bump(View v) {
        v.animate().cancel();
        v.setScaleX(0.86f); v.setScaleY(0.86f); v.setAlpha(0.4f);
        v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(180).start();
        v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
    }

    // a percent value: drag the slider (or tap a point on it)
    void sliderRow(LinearLayout parent, String name, String hint, final String key, final int[] values, final int def) {
        LinearLayout r = optionRow(parent, name, hint);
        final TextView value = label("", 13, YELLOW, true, 0.1f);
        value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        value.setMinWidth(dp(52));
        r.addView(value);
        final StepSlider s = new StepSlider(this, values, indexOf(values, prefs.getInt(key, def)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(32));
        lp.bottomMargin = dp(2);
        parent.addView(s, parent.indexOfChild(r) + 1, lp);
        final Runnable show = () -> value.setText(prefs.getInt(key, def) + "%");
        s.listener = i -> { prefs.edit().putInt(key, values[i]).apply(); show.run(); };
        show.run();
        curReset.add(() -> { prefs.edit().remove(key).apply(); s.setIndex(indexOf(values, def), true); show.run(); });
    }

    // a value from a list (stored as a number): arrows, and the full list on its name
    void listRow(LinearLayout parent, final String name, String hint, final String key, final String[] labels, final int[] values, final int def) {
        final TextView[] holder = new TextView[1];
        final java.util.function.IntSupplier cur = () -> {
            int v = prefs.getInt(key, def), i = 0;
            for (int k = 0; k < values.length; k++) if (values[k] == v) i = k;
            return i;
        };
        final Runnable show = () -> holder[0].setText(labels[cur.getAsInt()]);
        holder[0] = chooserRow(parent, name, hint,
                d -> { int i = (cur.getAsInt() + d + values.length) % values.length; prefs.edit().putInt(key, values[i]).apply(); show.run(); },
                () -> pickFrom(name, Arrays.asList(labels), cur.getAsInt(), k -> { prefs.edit().putInt(key, values[k]).apply(); show.run(); bump(holder[0]); }));
        show.run();
        curReset.add(() -> { prefs.edit().remove(key).apply(); show.run(); });
    }

    static int indexOf(int[] values, int v) {
        int i = 0;
        for (int k = 0; k < values.length; k++) if (values[k] <= v) i = k;
        return i;
    }

    void toggleRow(LinearLayout parent, String name, String hint, final String key, final boolean def) {
        LinearLayout r = optionRow(parent, name, hint);
        final SwitchView sw = new SwitchView(this, prefs.getBoolean(key, def));
        r.addView(sw, new LinearLayout.LayoutParams(dp(54), dp(26)));
        r.setClickable(true);
        r.setBackground(rowBg());
        r.setOnClickListener(v -> {
            boolean on = !prefs.getBoolean(key, def);
            prefs.edit().putBoolean(key, on).apply();
            sw.set(on, true);
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        });
        curReset.add(() -> { prefs.edit().remove(key).apply(); sw.set(prefs.getBoolean(key, def), true); });
    }

    void resetButton(LinearLayout page, final int tab) {
        TextView b = label("RESET TO DEFAULTS", 10, TEXT_DIM, true, 0.15f);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), dp(7), dp(12), dp(7));
        b.setBackground(bevel(0xff24272b, 0xff1a1c1f, 0xff3d4247, 0xff3a3f45, 0xff24272b));
        pressable(b);
        b.setOnClickListener(v -> {
            for (Runnable rr : resetters.get(tab)) rr.run();
            status(TABS[tab] + " OPTIONS RESET", YELLOW);
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = Gravity.END;
        lp.topMargin = dp(12);
        page.addView(b, lp);
    }

    // a list to pick from, in the launcher's dark style
    void pickFrom(String title, final List<String> items, int checked, final java.util.function.IntConsumer onPick) {
        if (items.isEmpty()) return;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setSingleChoiceItems(items.toArray(new String[0]), checked, (dlg, which) -> { dlg.dismiss(); onPick.accept(which); })
                .setNegativeButton("CANCEL", null)
                .show();
    }

    void pickLanguage() {
        List<String> names = new ArrayList<>();
        for (String l : languages) names.add(l.toUpperCase(Locale.ROOT).replace('_', ' '));
        pickFrom("INTERFACE LANGUAGE", names, languages.indexOf(prefs.getString("language", "")), i -> {
            prefs.edit().putString("language", languages.get(i)).apply();
            showLanguage();
            bump(langValue);
            if (!gamePath.isEmpty()) checkFiles();
        });
    }

    void pickMod() {
        List<String> names = new ArrayList<>();
        for (String m : mods) names.add(modLabel(m));
        pickFrom("MOD", names, mods.indexOf(prefs.getString("mod", "")), i -> {
            prefs.edit().putString("mod", mods.get(i)).apply();
            showMod();
            bump(modValue);
        });
    }

    // ---------------------------------------------------------------- game folder and languages
    void refreshGame() {
        if (!hasStorage()) {
            gameText.setText("STORAGE ACCESS NEEDED  \u2022  tap PLAY to grant it");
            setPlayEnabled(true);
            playButton.setOnClickListener(v -> requestStorage());
            gameText.setTextColor(YELLOW);
            languages = new ArrayList<>(Collections.singletonList(prefs.getString("language", "russian")));
            showLanguage();
            return;
        }
        // a remembered game file that is not this app's build any more: look in its folder again
        if (!gamePath.isEmpty() && new File(gamePath).exists()) {
            File p = new File(gamePath).getParentFile();
            File g = p == null ? null : gameFileIn(p);
            String np = g == null ? "" : g.getAbsolutePath();
            if (!np.equals(gamePath)) { gamePath = np; prefs.edit().putString("gamepath", gamePath).apply(); }
        }
        if ((gamePath.isEmpty() || !new File(gamePath).exists()) && !busy) {
            // search in the background, the stripe bar runs meanwhile
            busy = true;
            backdrop.setIndeterminate(true);
            status("SEARCHING FOR THE GAME...", YELLOW);
            new Thread(() -> {
                final String found = findGame();
                runOnUiThread(() -> {
                    busy = false;
                    backdrop.setIndeterminate(false);
                    backdrop.setProgress(0f);
                    if (found != null) { gamePath = found; prefs.edit().putString("gamepath", gamePath).apply(); status("", YELLOW); }
                    else { gamePath = ""; status("", YELLOW); }
                    showGame();
                });
            }).start();
            return;
        }
        showGame();
    }

    void showGame() {
        playButton.setOnClickListener(v -> play());
        if (gamePath.isEmpty()) {
            gameText.setText((BuildConfig.STEAM ? "STEAM VERSION (ra3_1.13.game) NOT FOUND" : "GAME (ra3_1.12.game) NOT FOUND") + "  \u2022  choose GAME FOLDER");
            gameText.setTextColor(YELLOW);
            setPlayEnabled(false);
        } else {
            gameText.setText("GAME: " + gameRoot());
            gameText.setTextColor(TEXT_DIM);
        }
        scanLanguages();
    }

    String gameRoot() {
        File dir = new File(gamePath).getParentFile();
        if (dir != null && dir.getName().equalsIgnoreCase("data") && dir.getParentFile() != null) dir = dir.getParentFile();
        return dir == null ? "" : dir.getAbsolutePath();
    }

    void scanLanguages() {
        languages.clear();
        File[] files = gamePath.isEmpty() ? null : new File(gameRoot()).listFiles();
        if (files != null)
            for (File f : files) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                // RA3_<language>_<version>.SkuDef: the language config of the game build in use (1.12, Steam 1.13)
                String suffix = "_" + gameVersion() + ".skudef";
                if (n.startsWith("ra3_") && n.endsWith(suffix)) {
                    String l = n.substring(4, n.length() - suffix.length());
                    if (!l.isEmpty() && !languages.contains(l)) languages.add(l);
                }
            }
        Collections.sort(languages);
        if (languages.isEmpty()) languages.add(prefs.getString("language", "russian"));
        String cur = prefs.getString("language", "");
        if (!languages.contains(cur)) prefs.edit().putString("language", languages.contains("english") ? "english" : languages.get(0)).apply();
        showLanguage();
        scanMods();
        checkFiles();
    }

    // ---------------------------------------------------------------- mods
    static File childCI(File dir, String name) {
        File[] l = dir == null ? null : dir.listFiles();
        if (l != null) for (File f : l) if (f.getName().equalsIgnoreCase(name)) return f;
        return null;
    }

    // a mod folder can hold several versions (Mod_1.0.skudef, Mod_1.1.skudef): the newest one
    static int cmpVersion(String a, String b) {
        String[] x = a.split("[^0-9]+"), y = b.split("[^0-9]+");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length && !x[i].isEmpty() ? Long.parseLong(x[i].length() > 12 ? x[i].substring(0, 12) : x[i]) : -1;
            long q = i < y.length && !y[i].isEmpty() ? Long.parseLong(y[i].length() > 12 ? y[i].substring(0, 12) : y[i]) : -1;
            if (p != q) return Long.compare(p, q);
        }
        return a.compareToIgnoreCase(b);
    }

    void scanMods() {
        mods.clear();
        mods.add("");
        File md = gamePath.isEmpty() ? null : childCI(new File(gameRoot()), "Mods");
        File[] dirs = md == null ? null : md.listFiles();
        if (dirs != null) {
            List<String> found = new ArrayList<>();
            for (File d : dirs) {
                if (!d.isDirectory()) continue;
                File[] fs = d.listFiles();
                String best = null;
                if (fs != null)
                    for (File f : fs)
                        if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".skudef") && (best == null || cmpVersion(f.getName(), best) > 0)) best = f.getName();
                if (best != null) found.add(d.getName() + "/" + best);
            }
            Collections.sort(found, String.CASE_INSENSITIVE_ORDER);
            mods.addAll(found);
        }
        if (!mods.contains(prefs.getString("mod", ""))) prefs.edit().putString("mod", "").apply();
        showMod();
    }

    void stepMod(int d) {
        int i = mods.indexOf(prefs.getString("mod", ""));
        i = ((i < 0 ? 0 : i) + d + mods.size()) % mods.size();
        prefs.edit().putString("mod", mods.get(i)).apply();
        showMod();
    }

    void showMod() {
        if (modValue == null) return;
        modValue.setText(modLabel(prefs.getString("mod", "")));
    }

    String modLabel(String m) {
        if (m.isEmpty()) return mods.size() > 1 ? "NONE" : "NONE FOUND";
        String f = m.substring(m.indexOf('/') + 1);
        return f.substring(0, f.length() - ".skudef".length()).replace('_', ' ').toUpperCase(Locale.ROOT);
    }

    // the log is on by default in test builds (nightly) and off in releases (it costs CPU time and storage)
    // the Vulkan switch starts on for testers who picked Vulkan with the /sdcard/ra3_vulkan file
    static boolean vulkanDefault() { return new java.io.File("/sdcard/ra3_vulkan").exists(); }
    static boolean logDefault() { return !Character.isDigit(BuildConfig.VERSION_NAME.isEmpty() ? 'x' : BuildConfig.VERSION_NAME.charAt(0)); }

    static final int[] UI_SCALES = {100, 110, 120, 130, 140, 150, 160, 170, 180, 190, 200};

    void stepLanguage(int d) {
        if (languages.isEmpty()) return;
        int i = languages.indexOf(prefs.getString("language", languages.get(0)));
        i = ((i < 0 ? 0 : i) + d + languages.size()) % languages.size();
        prefs.edit().putString("language", languages.get(i)).apply();
        showLanguage();
        if (!gamePath.isEmpty()) checkFiles();
    }

    void showLanguage() {
        String l = prefs.getString("language", languages.isEmpty() ? "russian" : languages.get(0));
        langValue.setText(l.toUpperCase(Locale.ROOT).replace('_', ' '));
        warnText.setText(languages.size() <= 1 ? "Only one language is installed in this copy of the game." : "");
    }

    // internal storage first, then memory cards and USB drives
    List<File> storageRoots() {
        List<File> roots = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        List<File> cand = new ArrayList<>();
        cand.add(Environment.getExternalStorageDirectory());
        try {
            StorageManager sm = (StorageManager) getSystemService(Context.STORAGE_SERVICE);
            for (StorageVolume v : sm.getStorageVolumes()) {
                File d = null;
                if (Build.VERSION.SDK_INT >= 30) d = v.getDirectory();
                else try { d = (File) StorageVolume.class.getMethod("getPathFile").invoke(v); } catch (Exception ignored) {}
                if (d != null) cand.add(d);
            }
        } catch (Exception ignored) {}
        File[] st = new File("/storage").listFiles();
        if (st != null) for (File f : st) if (!f.getName().equals("emulated") && !f.getName().equals("self")) cand.add(f);
        for (File f : cand) {
            String key;
            try { key = f.getCanonicalPath(); } catch (Exception e) { key = f.getAbsolutePath(); }
            if (seen.contains(key) || f.listFiles() == null) continue;
            seen.add(key);
            roots.add(f);
        }
        return roots;
    }

    String rootLabel(File root) {
        if (root.equals(Environment.getExternalStorageDirectory())) return "Internal storage";
        try {
            StorageManager sm = (StorageManager) getSystemService(Context.STORAGE_SERVICE);
            StorageVolume v = sm.getStorageVolume(root);
            if (v != null) return v.getDescription(this);
        } catch (Exception ignored) {}
        return root.getName();
    }

    // The game build this app runs: RA3 Native - the retail / EA app 1.12, RA3 Native Steam - the Steam 1.13 (the
    // Steam folder also holds the old 1.12, which the Steam app ignores). File name, SHA-256 (runtime/game_build.h).
    static final String[] GAME_FILES = BuildConfig.STEAM ? new String[] {"ra3_1.13.game"} : new String[] {"ra3_1.12.game"};
    static final String[] GAME_SHA256 = BuildConfig.STEAM
        ? new String[] {"e4016847423869b3d4e6a5ae4c74228f2083c65e34416104635602c5526b3eee"}    // 1.13, Steam
        : new String[] {"5d6540ca9d2ee431a99d8051f5cfe22f8240b42a3b52d0de094dda8d7d4508e8"};   // 1.12, retail / EA app
    static boolean isGameFile(String name) { for (String g : GAME_FILES) if (name.equalsIgnoreCase(g)) return true; return false; }
    // the preferred game file directly in this folder
    static File gameFileIn(File dir) {
        File[] l = dir.listFiles();
        if (l == null) return null;
        for (String g : GAME_FILES) for (File f : l) if (f.getName().equalsIgnoreCase(g)) return f;
        return null;
    }
    String gameVersion() { return BuildConfig.STEAM ? "1.13" : "1.12"; }
    boolean steamBuild() { return BuildConfig.STEAM; }
    Class<?> gameActivity() { return steamBuild() ? MainActivity113.class : MainActivity.class; }

    // the game file up to three levels below the root of the internal storage, a memory card or a USB drive
    String findGame() {
        ArrayDeque<File> q = new ArrayDeque<>();
        ArrayDeque<Integer> depth = new ArrayDeque<>();
        for (File r : storageRoots()) { q.add(r); depth.add(0); }
        int visited = 0;
        while (!q.isEmpty() && visited++ < 20000) {
            File d = q.poll(); int dd = depth.poll();
            File[] list = d.listFiles();
            if (list == null) continue;
            for (File f : list) {
                if (isGameFile(f.getName())) { File g = gameFileIn(d); return (g != null ? g : f).getAbsolutePath(); }
                if (f.isDirectory() && dd < 3 && !f.getName().startsWith(".") && !f.getName().equalsIgnoreCase("android")) { q.add(f); depth.add(dd + 1); }
            }
        }
        return null;
    }

    void chooseFolder() {
        if (!hasStorage()) { requestStorage(); return; }
        browse(gamePath.isEmpty() ? Environment.getExternalStorageDirectory() : new File(gameRoot()));
    }

    void browse(final File dir) {
        File[] list = dir.listFiles();
        final List<File> dirs = new ArrayList<>();
        if (list != null) for (File f : list) if (f.isDirectory() && !f.getName().startsWith(".")) dirs.add(f);
        Collections.sort(dirs, (a, c) -> a.getName().compareToIgnoreCase(c.getName()));
        // at the top of a storage the other storages (memory card, USB drive) are offered instead of ".."
        final List<File> roots = storageRoots();
        boolean isRoot = false;
        for (File r : roots) if (r.getAbsolutePath().equals(dir.getAbsolutePath())) isRoot = true;
        final List<File> others = new ArrayList<>();
        if (isRoot || dir.getParentFile() == null) for (File r : roots) if (!r.getAbsolutePath().equals(dir.getAbsolutePath())) others.add(r);
        final boolean canUp = !isRoot && dir.getParentFile() != null;
        List<String> names = new ArrayList<>();
        if (canUp) names.add("\u2191  ..");
        for (File r : others) names.add("\u21C4  " + rootLabel(r));
        for (File f : dirs) names.add("\u25A0  " + f.getName());
        final File game = findIn(dir);
        AlertDialog.Builder bld = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(isRoot ? rootLabel(dir) : dir.getAbsolutePath())
                .setItems(names.toArray(new String[0]), (dlg, which) -> {
                    int i = which;
                    if (canUp) { if (i == 0) { browse(dir.getParentFile()); return; } i--; }
                    if (i < others.size()) { browse(others.get(i)); return; }
                    browse(dirs.get(i - others.size()));
                })
                .setNegativeButton("CANCEL", null);
        if (game != null) bld.setPositiveButton("USE THIS FOLDER", (dlg, w) -> {
            gamePath = game.getAbsolutePath();
            prefs.edit().putString("gamepath", gamePath).apply();
            refreshGame();
        });
        bld.show();
    }

    // the game file in this folder or in its Data subfolder
    File findIn(File dir) {
        for (File base : new File[]{dir, new File(dir, "Data"), new File(dir, "data")}) {
            File g = gameFileIn(base);
            if (g != null) return g;
        }
        return null;
    }

    void requestStorage() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    // ---------------------------------------------------------------- launch
    // (the look of a disabled PLAY is drawn by the button, so the view's alpha stays free for the entrance animation)
    void setPlayEnabled(boolean on) {
        playButton.setEnabled(on);
        playButton.setTextColor(on ? TEXT : 0xff8a6a6a);
        ((ButtonDrawable) playButton.getBackground()).setReady(on);
    }

    void play() {
        if (!hasStorage()) { requestStorage(); return; }
        if (busy || !filesOk) return;
        status("STARTING...", YELLOW);
        launch();
    }

    boolean filesOk;
    int checkGen;
    // runs in the background when the launcher opens (and after the language or folder changes): PLAY unlocks when done
    void checkFiles() {
        filesOk = false;
        setPlayEnabled(false);
        if (gamePath.isEmpty()) { status("GAME NOT FOUND - CHOOSE THE GAME FOLDER", RED_GLOW); return; }
        final int gen = ++checkGen;
        busy = true;
        backdrop.setProgress(0f);
        final String lang = prefs.getString("language", "russian");
        final String ver = gameVersion();
        final File gameFile = new File(gamePath);
        new Thread(() -> {
            // the files the language configuration asks for (RA3_<lang>_<version>.SkuDef and the configs it chains to)
            File root = new File(gameRoot());
            List<String> files = new ArrayList<>();
            ArrayDeque<String> configs = new ArrayDeque<>();
            configs.add("RA3_" + lang + "_" + ver + ".SkuDef");
            List<String> seen = new ArrayList<>();
            while (!configs.isEmpty()) {
                String c = configs.poll();
                if (seen.contains(c.toLowerCase(Locale.ROOT))) continue;
                seen.add(c.toLowerCase(Locale.ROOT));
                File cf = resolve(root, c);
                files.add(c);
                if (cf == null) continue;
                for (String line : readText(cf).split("\n")) {
                    String[] w = line.trim().split("\\s+", 2);
                    if (w.length < 2) continue;
                    if (w[0].equalsIgnoreCase("add-big")) files.add(w[1].trim());
                    else if (w[0].equalsIgnoreCase("add-config")) configs.add(w[1].trim());
                }
            }
            files.add("Data/" + gameFile.getName());
            List<String> missing = new ArrayList<>();
            long start = System.currentTimeMillis();
            for (int i = 0; i < files.size(); i++) {
                String f = files.get(i);
                File h = resolve(root, f);
                if (h == null || !h.canRead() || h.length() == 0) missing.add(f.replace('\\', '/'));
                else if (f.toLowerCase(Locale.ROOT).endsWith(".big")) preloadIndex(h);
                if (gen != checkGen) return;   // superseded by a newer check
                status("LOADING GAME FILES  " + (i + 1) + " / " + files.size(), YELLOW);
                final float pr = (i + 1) / (float) files.size();
                runOnUiThread(() -> backdrop.setProgress(pr));
                // keep the bar readable even when the check is instant
                long due = start + (long) (1200 * pr);
                long now = System.currentTimeMillis();
                if (due > now) try { Thread.sleep(due - now); } catch (InterruptedException ignored) {}
            }
            // the exact build: the recompiled code only runs the file it was made from
            final String sha = sha256(gameFile);
            boolean known = false;
            for (String h : GAME_SHA256) if (h.equals(sha)) known = true;
            final boolean buildOk = known;
            final boolean libOk = hasLibrary(steamBuild() ? "ra3native113" : "ra3native");
            runOnUiThread(() -> {
                if (gen != checkGen) return;
                busy = false;
                if (!libOk) { status("THIS APK HAS NO GAME LIBRARY - REINSTALL IT", RED_GLOW); return; }
                // the game skips archives that are not there (e.g. MapsExtra.big is absent from many copies):
                // only the executable and the language configuration itself are required
                boolean critical = false;
                for (String m : missing) { String l = m.toLowerCase(Locale.ROOT); if (l.endsWith(".game") || l.endsWith(".skudef")) critical = true; }
                // another build of the executable (another edition or language, a patched copy): it often runs the same
                // code, so it is allowed with a warning instead of being refused
                if (!critical && !buildOk) {
                    filesOk = true; setPlayEnabled(true);
                    status("UNKNOWN GAME BUILD (" + gameFile.getName() + " SHA-256 " + (sha.length() > 12 ? sha.substring(0, 12) : sha) + "...) - MAY NOT WORK, SEE THE README", YELLOW);
                }
                else if (!critical) { filesOk = true; setPlayEnabled(true); status("READY", 0xff7ddc6a); }
                else status("MISSING: " + missing.get(0) + (missing.size() > 1 ? "  (+" + (missing.size() - 1) + " MORE)" : "") + "  -  CHECK THE GAME FOLDER", RED_GLOW);
            });
        }).start();
    }

    // the native library is in the APK (installs keep libraries inside the APK, uncompressed, instead of extracting them)
    boolean hasLibrary(String name) {
        String file = "lib" + name + ".so";
        if (new File(getApplicationInfo().nativeLibraryDir, file).exists()) return true;
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(getApplicationInfo().sourceDir)) {
            return z.getEntry("lib/arm64-v8a/" + file) != null;
        } catch (Exception e) { return false; }
    }

    static String sha256(File f) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int k; (k = in.read(buf)) > 0; ) md.update(buf, 0, k);
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest()) sb.append(String.format("%02x", x & 255));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    // read the archive's header and file index, so it is already in memory when the game opens the archive
    static void preloadIndex(File f) {
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "r")) {
            byte[] h = new byte[16];
            r.readFully(h);
            int index = ((h[12] & 255) << 24) | ((h[13] & 255) << 16) | ((h[14] & 255) << 8) | (h[15] & 255);   // big-endian
            int n = (int) Math.min(Math.max(index, 0), Math.min(r.length(), 8L << 20));
            byte[] buf = new byte[64 << 10];
            for (int done = 16; done < n; ) { int k = r.read(buf, 0, Math.min(buf.length, n - done)); if (k <= 0) break; done += k; }
        } catch (Exception ignored) {}
    }

    // a path from the game's configs (backslashes, any letter case) inside the game folder
    static File resolve(File root, String rel) {
        File cur = root;
        for (String part : rel.replace('\\', '/').split("/")) {
            if (part.isEmpty()) continue;
            File exact = new File(cur, part);
            if (exact.exists()) { cur = exact; continue; }
            File[] l = cur.listFiles();
            File hit = null;
            if (l != null) for (File f : l) if (f.getName().equalsIgnoreCase(part)) { hit = f; break; }
            if (hit == null) return null;
            cur = hit;
        }
        return cur;
    }

    void launch() {
        StringBuilder cfg = new StringBuilder();
        cfg.append("language=").append(prefs.getString("language", "russian")).append('\n');
        cfg.append("cutscenes=").append(prefs.getBoolean("cutscenes", true) ? 1 : 0).append('\n');
        if (!prefs.getString("mod", "").isEmpty()) cfg.append("mod=").append(prefs.getString("mod", "")).append('\n');
        cfg.append("log=").append(prefs.getBoolean("log", logDefault()) ? 1 : 0).append('\n');
        cfg.append("ui_scale=").append(prefs.getInt("ui_scale", 110)).append('\n');
        cfg.append("wide_screen=").append(prefs.getBoolean("wide_screen", false) ? 1 : 0).append('\n');
        cfg.append("renderer=").append(prefs.getBoolean("vulkan", vulkanDefault()) ? "vulkan" : "opengl").append('\n');
        cfg.append("render_scale=").append(prefs.getInt("render_scale", 0)).append('\n');
        cfg.append("upscaler=").append(prefs.getInt("upscaler", 1)).append('\n');
        cfg.append("frame_pacing=").append(prefs.getBoolean("frame_pacing", true) ? 1 : 0).append('\n');
        cfg.append("fxaa=").append(prefs.getBoolean("fxaa", false) ? 1 : 0).append('\n');
        cfg.append("perf_overlay=").append(prefs.getBoolean("perf_overlay", false) ? 1 : 0).append('\n');
        cfg.append("fast_shaders=").append(prefs.getBoolean("fast_shaders", false) ? 1 : 0).append('\n');
        cfg.append("button_size=").append(prefs.getInt("button_size", 100)).append('\n');
        cfg.append("button_opacity=").append(prefs.getInt("button_opacity", 100)).append('\n');
        cfg.append("rotate_speed=").append(prefs.getInt("rotate_speed", 300)).append('\n');
        cfg.append("pan_invert=").append(prefs.getBoolean("pan_invert", false) ? 1 : 0).append('\n');
        cfg.append("touch_mode=").append(prefs.getInt("touch_mode", 0)).append('\n');
        cfg.append("cursor_speed=").append(prefs.getInt("cursor_speed", 100)).append('\n');
        cfg.append("stick_response=").append(prefs.getInt("stick_response", 1)).append('\n');
        cfg.append("mouse_speed=").append(prefs.getInt("mouse_speed", 100)).append('\n');
        cfg.append("pad_pan_speed=").append(prefs.getInt("pad_pan_speed", 100)).append('\n');
        for (int i = 0; i < GamepadEditor.KEYS.length; i++)
            cfg.append("pad_").append(GamepadEditor.KEYS[i]).append('=').append(prefs.getString("pad_" + GamepadEditor.KEYS[i], GamepadEditor.DEFAULTS[i])).append('\n');
        // the second layer: its button, and the buttons that do something else while it is held
        cfg.append("pad_shift=").append(prefs.getString("pad_shift", "none")).append('\n');
        for (int i = 0; i < GamepadEditor.LS; i++) {
            String v2 = prefs.getString("pad2_" + GamepadEditor.KEYS[i], "same");
            if (!v2.equals("same")) cfg.append("pad2_").append(GamepadEditor.KEYS[i]).append('=').append(v2).append('\n');
        }
        for (int r = 0; r < 8; r++) cfg.append("pad_radial_").append(r).append('=').append(GamepadEditor.radialValue(prefs, r)).append('\n');
        cfg.append("button_haptics=").append(prefs.getBoolean("button_haptics", true) ? 1 : 0).append('\n');
        cfg.append("device=").append(deviceState()).append('\n');
        cfg.append("hide_buttons=").append(prefs.getBoolean("hide_buttons", true) ? 1 : 0).append('\n');
        if (!gamePath.isEmpty()) cfg.append("gamepath=").append(gamePath).append('\n');
        try (FileOutputStream o = new FileOutputStream(new File(getFilesDir(), "launcher.cfg"))) {
            o.write(cfg.toString().getBytes("UTF-8"));
        } catch (Exception ignored) {}
        writeLoadingScreen();
        startActivity(new Intent(this, gameActivity()));
        finish();
    }

    // ---------------------------------------------------------------- the game's loading screen
    // The screen the game shows while it starts is drawn by the native side; here its still parts are painted in the
    // launcher's style and fonts (the backdrop, the titles, LOADING) with the glyphs of the percentage and a few tips,
    // to <files>/loading.bin (redrawn when the build or the screen size changes). The native side adds the moving parts.
    static final String[] TIPS = {
        "TWO-FINGER DRAG TURNS THE CAMERA  •  ITS SPEED IS IN THE LAUNCHER, CONTROLS",
        "THE BUTTONS ALONG THE TOP OF THE SCREEN ACT AS KEYBOARD KEYS AND MOUSE BUTTONS",
        "HUD SIZE, BUTTON SIZE AND OPACITY  •  LAUNCHER, CONTROLS",
        "VULKAN RENDERER AND THE PERFORMANCE OVERLAY  •  LAUNCHER, GRAPHICS",
        "THE FIRST START PREPARES THE SHADERS AND TAKES LONGER  •  LATER STARTS ARE FASTER",
        "WIDE SCREEN SHOWS MORE OF THE MAP  •  LAUNCHER, GRAPHICS",
        "GAMEPADS, MICE AND KEYBOARDS WORK TOO  •  GAMEPAD BUTTONS: LAUNCHER, CONTROLS",
    };

    void writeLoadingScreen() {
        try {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            getWindowManager().getDefaultDisplay().getRealMetrics(dm);
            final int W = Math.max(dm.widthPixels, dm.heightPixels), H = Math.min(dm.widthPixels, dm.heightPixels);
            if (W <= 0 || H <= 0) return;
            File out = new File(getFilesDir(), "loading.bin"), stampFile = new File(getFilesDir(), "loading.stamp");
            String stamp = BuildConfig.BUILD_ID + " " + W + "x" + H + " 1";
            if (out.exists() && readText(stampFile).trim().equals(stamp)) return;

            android.graphics.Bitmap bg = android.graphics.Bitmap.createBitmap(W, H, android.graphics.Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bg);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(0, 0, 0, H, 0xff0d0e11, 0xff040404, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, W, H, p);
            p.setShader(new RadialGradient(W * 0.5f, H * 0.42f, Math.max(W, H) * 0.55f, 0x70a00d10, 0x00000000, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, W, H, p);
            // smoke and two searchlights, as the launcher's backdrop (still)
            java.util.Random r = new java.util.Random(7);
            int[] cols = {0x2a5a0b0d, 0x22303338, 0x20701013, 0x1c2a2c30};
            for (int col : cols) {
                float rad = Math.max(W, H) * (0.22f + 0.1f * r.nextFloat()), x = W * (0.1f + 0.8f * r.nextFloat()), y = H * (0.25f + 0.6f * r.nextFloat());
                p.setShader(new RadialGradient(x, y, rad, col, 0x00000000, Shader.TileMode.CLAMP));
                c.drawCircle(x, y, rad, p);
            }
            float len = H * 1.25f, half = H * 0.16f;
            Path beam = new Path();
            beam.moveTo(-dp(6), 0); beam.lineTo(dp(6), 0); beam.lineTo(half, -len); beam.lineTo(-half, -len); beam.close();
            p.setShader(new LinearGradient(0, 0, 0, -len, 0x24fff1d6, 0x00fff1d6, Shader.TileMode.CLAMP));
            c.save(); c.translate(W * 0.2f, H + dp(10)); c.rotate(-18); c.drawPath(beam, p); c.restore();
            c.save(); c.translate(W * 0.78f, H + dp(10)); c.rotate(20); c.drawPath(beam, p); c.restore();
            p.setShader(null);
            p.setColor(0x10ffffff);
            for (int y = 0; y < H; y += Math.max(2, dp(3))) c.drawRect(0, y, W, y + 1, p);
            p.setShader(new RadialGradient(W * 0.5f, H * 0.5f, Math.max(W, H) * 0.72f, new int[]{0x00000000, 0x00000000, 0xb0000000}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, W, H, p);
            p.setShader(null);
            p.setColor(0x55d0161a);
            c.drawRect(0, dp(6), W, dp(7), p);

            // titles, centred
            Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
            t.setTypeface(condensedBold);
            t.setTextAlign(Paint.Align.CENTER);
            float cy = H * 0.40f;
            t.setTextSize(H * 0.034f); t.setLetterSpacing(0.3f); t.setColor(TEXT_DIM);
            c.drawText("COMMAND & CONQUER", W / 2f, cy - H * 0.115f, t);
            t.setTextSize(H * 0.13f); t.setLetterSpacing(0.04f); t.setColor(RED);
            t.setShadowLayer(H * 0.02f, 0, H * 0.006f, 0xcc000000);
            c.drawText("RED ALERT 3", W / 2f, cy, t);
            t.clearShadowLayer();
            t.setTextSize(H * 0.028f); t.setLetterSpacing(0.35f); t.setColor(YELLOW);
            c.drawText(BuildConfig.STEAM ? "NATIVE  •  ANDROID  •  STEAM" : "NATIVE  •  ANDROID", W / 2f, cy + H * 0.06f, t);
            // a red rule under the titles
            p.setColor(RED);
            c.drawRect(W / 2f - H * 0.22f, cy + H * 0.085f, W / 2f + H * 0.22f, cy + H * 0.085f + dp(2), p);
            // LOADING, the percentage follows it (glyphs below, drawn by the native side)
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setTypeface(condensedBold);
            g.setTextSize(H * 0.04f);
            g.setLetterSpacing(0.2f);
            String loading = "LOADING  ";
            float lw = g.measureText(loading), pw = g.measureText("100%");
            float lx = W / 2f - (lw + pw) / 2f;
            Paint.FontMetrics fm = g.getFontMetrics();
            int gh = (int) Math.ceil(fm.descent - fm.ascent) + 2;
            float base = cy + H * 0.2f;
            g.setColor(TEXT);
            c.drawText(loading, lx, base, g);
            int pctX = (int) (lx + lw), pctY = (int) (base + fm.ascent) - 1;
            int tipY = (int) (H * 0.80f);

            java.io.ByteArrayOutputStream mem = new java.io.ByteArrayOutputStream();
            java.nio.ByteBuffer hdr = java.nio.ByteBuffer.allocate(4 * 10).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            hdr.put(new byte[]{'R', 'A', '3', 'L'}).putInt(1).putInt(W).putInt(H).putInt(pctX).putInt(pctY).putInt(YELLOW).putInt(W / 2).putInt(tipY).putInt(TEXT_DIM);
            java.io.BufferedOutputStream o = new java.io.BufferedOutputStream(new FileOutputStream(out), 1 << 20);
            o.write(hdr.array());
            java.nio.ByteBuffer px = java.nio.ByteBuffer.allocate(bg.getByteCount());
            bg.copyPixelsToBuffer(px);   // R, G, B, A in memory (opaque, so premultiplying changes nothing)
            o.write(px.array(), 0, W * H * 4);
            bg.recycle();
            // the glyphs 0-9 and %, one height
            String gl = "0123456789%";
            byte[][] glyphs = new byte[gl.length()][];
            int[] gw = new int[gl.length()];
            for (int i = 0; i < gl.length(); i++) {
                String ch = gl.substring(i, i + 1);
                gw[i] = Math.max(1, (int) Math.ceil(g.measureText(ch)));
                glyphs[i] = alphaOf(ch, g, gw[i], gh, -fm.ascent + 1);
            }
            o.write(le(gh));
            for (int w : gw) o.write(le(w));
            for (byte[] a : glyphs) o.write(a);
            // the tips
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setTypeface(condensedBold);
            tp.setTextSize(H * 0.028f);
            tp.setLetterSpacing(0.12f);
            Paint.FontMetrics tfm = tp.getFontMetrics();
            int th = (int) Math.ceil(tfm.descent - tfm.ascent) + 2;
            o.write(le(TIPS.length));
            for (String tip : TIPS) {
                String s = "TIP  •  " + tip;
                int tw = Math.min(W, (int) Math.ceil(tp.measureText(s)) + 2);
                o.write(le(tw)); o.write(le(th));
                o.write(alphaOf(s, tp, tw, th, -tfm.ascent + 1));
            }
            o.close();
            try (FileOutputStream so = new FileOutputStream(stampFile)) { so.write(stamp.getBytes("UTF-8")); }
        } catch (Throwable e) {
            new File(getFilesDir(), "loading.bin").delete();   // the plain loading screen then
        }
    }

    static byte[] le(int v) { return new byte[]{(byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)}; }

    // the text's coverage, one byte a pixel
    static byte[] alphaOf(String s, Paint paint, int w, int h, float baseline) {
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint q = new Paint(paint);
        q.setColor(0xffffffff);
        q.setTextAlign(Paint.Align.LEFT);
        c.drawText(s, 0, baseline, q);
        int[] pix = new int[w * h];
        b.getPixels(pix, 0, w, 0, 0, w, h);
        b.recycle();
        byte[] a = new byte[w * h];
        for (int i = 0; i < pix.length; i++) a[i] = (byte) (pix[i] >>> 24);
        return a;
    }

    static String readText(File f) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
        } catch (Exception ignored) {}
        return sb.toString();
    }

    // ---------------------------------------------------------------- drawing
    // Animated battlefield backdrop: drifting smoke, two searchlights sweeping the night sky, embers rising, slowly
    // scrolling scan lines; hazard stripes along the bottom edge double as the progress bar. About 30 frames a
    // second while the launcher is in front, nothing while it is not.
    class Backdrop extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint scan = new Paint(), beam = new Paint(Paint.ANTI_ALIAS_FLAG), ember = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint[] smoke = new Paint[6];
        final float[] smokeX = new float[6], smokeY = new float[6], smokeR = new float[6], smokeS = new float[6], smokePh = new float[6];
        static final int EMBERS = 46;
        final float[] ex = new float[EMBERS], ey = new float[EMBERS], evx = new float[EMBERS], evy = new float[EMBERS], elife = new float[EMBERS], emax = new float[EMBERS], esz = new float[EMBERS];
        final java.util.Random rnd = new java.util.Random(3);
        final android.graphics.Matrix scanM = new android.graphics.Matrix();
        Shader base, vignette, glow;
        Path beamPath;
        float target = 0f, shown = 0f;
        boolean indeterminate, running = true;
        long t0 = System.currentTimeMillis(), last;

        Backdrop(Context c) { super(c); }
        void setProgress(float v) { target = v; if (v < shown) shown = v; invalidate(); }
        void setIndeterminate(boolean on) { indeterminate = on; invalidate(); }
        void setRunning(boolean on) { running = on; last = 0; if (on) invalidate(); }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            base = new LinearGradient(0, 0, 0, h, 0xff0d0e11, 0xff040404, Shader.TileMode.CLAMP);
            glow = new RadialGradient(w * 0.3f, h * 0.38f, Math.max(w, h) * 0.62f, 0x70a00d10, 0x00000000, Shader.TileMode.CLAMP);
            vignette = new RadialGradient(w * 0.5f, h * 0.5f, Math.max(w, h) * 0.72f, new int[]{0x00000000, 0x00000000, 0xb0000000}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
            // scan lines: one bright row in three
            int step = Math.max(2, dp(3));
            android.graphics.Bitmap sb = android.graphics.Bitmap.createBitmap(1, step, android.graphics.Bitmap.Config.ARGB_8888);
            sb.setPixel(0, 0, 0x10ffffff);
            scan.setShader(new android.graphics.BitmapShader(sb, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
            // smoke: large soft clouds, dark red and grey
            int[] cols = {0x2a5a0b0d, 0x22303338, 0x20701013, 0x1c2a2c30, 0x24480a0c, 0x1a3a3d42};
            for (int i = 0; i < smoke.length; i++) {
                smokeR[i] = Math.max(w, h) * (0.22f + 0.1f * rnd.nextFloat());
                smokeX[i] = w * (0.1f + 0.8f * rnd.nextFloat());
                smokeY[i] = h * (0.25f + 0.6f * rnd.nextFloat());
                smokeS[i] = 0.00006f + 0.00008f * rnd.nextFloat();
                smokePh[i] = rnd.nextFloat() * 6.28f;
                smoke[i] = new Paint(Paint.ANTI_ALIAS_FLAG);
                smoke[i].setShader(new RadialGradient(0, 0, smokeR[i], cols[i], 0x00000000, Shader.TileMode.CLAMP));
            }
            // a searchlight beam pointing up from its foot, fading out with distance
            float len = h * 1.25f, half = h * 0.16f;
            beamPath = new Path();
            beamPath.moveTo(-dp(6), 0); beamPath.lineTo(dp(6), 0); beamPath.lineTo(half, -len); beamPath.lineTo(-half, -len); beamPath.close();
            beam.setShader(new LinearGradient(0, 0, 0, -len, 0x2cfff1d6, 0x00fff1d6, Shader.TileMode.CLAMP));
            for (int i = 0; i < EMBERS; i++) spawnEmber(i, w, h, true);
        }

        void spawnEmber(int i, int w, int h, boolean anywhere) {
            ex[i] = rnd.nextFloat() * w;
            ey[i] = anywhere ? rnd.nextFloat() * h : h + dp(4);
            evx[i] = (rnd.nextFloat() - 0.5f) * dp(14);
            evy[i] = -(dp(16) + rnd.nextFloat() * dp(36));
            emax[i] = 3f + rnd.nextFloat() * 5f;
            elife[i] = anywhere ? rnd.nextFloat() * emax[i] : 0f;
            esz[i] = dp(1) + rnd.nextFloat() * dp(1.8f);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (base == null) return;
            long now = System.currentTimeMillis(), t = now - t0;
            float dt = last == 0 ? 0f : Math.min(0.1f, (now - last) / 1000f);
            last = now;

            p.setShader(base); c.drawRect(0, 0, w, h, p);
            p.setShader(glow); c.drawRect(0, 0, w, h, p);
            p.setShader(null);
            // smoke drifting in slow loops
            for (int i = 0; i < smoke.length; i++) {
                float a = t * smokeS[i] + smokePh[i];
                float x = smokeX[i] + (float) Math.sin(a) * w * 0.08f, y = smokeY[i] + (float) Math.cos(a * 0.7f) * h * 0.06f;
                c.save(); c.translate(x, y); c.drawCircle(0, 0, smokeR[i], smoke[i]); c.restore();
            }
            // searchlights from below the horizon, sweeping out of step
            float s1 = (float) Math.sin(t * 0.00042) * 24f - 12f, s2 = (float) Math.sin(t * 0.00031 + 2.1) * 22f + 14f;
            c.save(); c.translate(w * 0.18f, h + dp(10)); c.rotate(s1); c.drawPath(beamPath, beam); c.restore();
            c.save(); c.translate(w * 0.62f, h + dp(10)); c.rotate(s2); c.drawPath(beamPath, beam); c.restore();
            // embers rising and swaying, fading at the end of their life
            for (int i = 0; i < EMBERS; i++) {
                elife[i] += dt;
                if (elife[i] >= emax[i] || ey[i] < -dp(10)) { spawnEmber(i, w, h, false); continue; }
                ex[i] += (evx[i] + (float) Math.sin((t * 0.002) + i) * dp(6)) * dt;
                ey[i] += evy[i] * dt;
                float k = elife[i] / emax[i], fade = k < 0.15f ? k / 0.15f : 1f - (k - 0.15f) / 0.85f;
                int al = (int) (220 * Math.max(0f, fade));
                ember.setColor((al << 24) | (i % 3 == 0 ? 0xffd27a : 0xff8a2a));
                c.drawCircle(ex[i], ey[i], esz[i], ember);
            }
            // scan lines creeping down
            scanM.setTranslate(0, (t / 60f) % Math.max(2, dp(3)));
            scan.getShader().setLocalMatrix(scanM);
            c.drawRect(0, 0, w, h, scan);
            p.setShader(vignette); c.drawRect(0, 0, w, h, p);
            p.setShader(null);

            // red bar + hazard stripes at the bottom
            int bh = dp(8);
            p.setColor(RED_DARK);
            c.drawRect(0, h - bh - dp(3), w, h - bh, p);
            p.setColor(0xff111111);
            c.drawRect(0, h - bh, w, h, p);
            // hazard stripes double as the progress bar: dim track, bright filled part (or a moving block while searching)
            float off = indeterminate ? (t / 12f) % (bh * 2) : 0f;
            float fillFrom = 0, fillTo = w * Math.max(0f, Math.min(1f, shown));
            if (indeterminate) { float span = w * 0.25f, pos = (t / 4f) % (w + span); fillFrom = pos - span; fillTo = pos; }
            Path s = new Path();
            for (float x = -bh * 2 + off; x < w + bh; x += bh * 2) {
                s.reset();
                s.moveTo(x, h); s.lineTo(x + bh, h - bh); s.lineTo(x + bh * 2, h - bh); s.lineTo(x + bh, h); s.close();
                boolean lit = x + bh >= fillFrom && x <= fillTo;
                p.setColor(lit ? YELLOW : 0x40ffc21a);
                c.drawPath(s, p);
            }
            if (!indeterminate && shown < target) shown = Math.min(target, shown + 0.04f);
            // thin top rule
            p.setColor(0x55d0161a);
            c.drawRect(0, dp(6), w, dp(7), p);

            if (running) postInvalidateDelayed(33);
            else if (indeterminate || shown < target) postInvalidateOnAnimation();
        }
    }

    // steel panel with bevelled edge and a red corner notch
    class PanelDrawable extends android.graphics.drawable.Drawable {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override
        public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            float cut = dp(18);
            Path path = new Path();
            path.moveTo(b.left + cut, b.top); path.lineTo(b.right, b.top); path.lineTo(b.right, b.bottom - cut);
            path.lineTo(b.right - cut, b.bottom); path.lineTo(b.left, b.bottom); path.lineTo(b.left, b.top + cut); path.close();
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, b.top, 0, b.bottom, 0xe6202327, 0xe6101214, Shader.TileMode.CLAMP));
            c.drawPath(path, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.5f));
            p.setColor(STEEL_EDGE);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(RED);
            Path notch = new Path();
            notch.moveTo(b.left, b.top + cut); notch.lineTo(b.left + cut, b.top); notch.lineTo(b.left + cut + dp(6), b.top);
            notch.lineTo(b.left, b.top + cut + dp(6)); notch.close();
            c.drawPath(notch, p);
            // rivets in the corners
            p.setColor(0xff5a6066);
            float rr = dp(1.6f), in = dp(7);
            c.drawCircle(b.right - in, b.top + in, rr, p);
            c.drawCircle(b.left + in, b.bottom - in, rr, p);
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(android.graphics.ColorFilter f) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    // slanted menu button; brighter while pressed; the primary one (PLAY) breathes and a shine runs across it when ready
    class ButtonDrawable extends android.graphics.drawable.Drawable {
        final boolean primary;
        boolean pressed, disabled;
        float pulse, shine = -1f;
        android.animation.ValueAnimator anim;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        ButtonDrawable(boolean primary) { this.primary = primary; }

        void setReady(boolean on) {
            disabled = !on;
            if (on && primary && anim == null) {
                anim = android.animation.ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(2600);
                anim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                anim.addUpdateListener(a -> {
                    float f = (float) a.getAnimatedValue();
                    pulse = 0.5f - 0.5f * (float) Math.cos(f * Math.PI * 2);
                    shine = f < 0.45f ? f / 0.45f : -1f;
                    invalidateSelf();
                });
                anim.start();
            } else if (!on && anim != null) { anim.cancel(); anim = null; pulse = 0f; shine = -1f; }
            invalidateSelf();
        }

        @Override public boolean isStateful() { return true; }

        @Override
        protected boolean onStateChange(int[] state) {
            boolean pr = false;
            for (int s : state) if (s == android.R.attr.state_pressed) pr = true;
            if (pr != pressed) { pressed = pr; invalidateSelf(); return true; }
            return false;
        }

        @Override
        public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            float sl = dp(14);
            Path path = new Path();
            path.moveTo(b.left, b.top); path.lineTo(b.right - sl, b.top); path.lineTo(b.right, b.top + (b.height() / 2f));
            path.lineTo(b.right - sl, b.bottom); path.lineTo(b.left, b.bottom); path.close();
            int top, bot, edge;
            if (primary && disabled) { top = 0xff4a1416; bot = 0xff2a0c0d; edge = 0xff5a2a2a; }
            else if (primary) { top = pressed ? 0xffff4a3e : RED; bot = pressed ? RED : RED_DARK; edge = blend(0xffff7a6e, 0xffffe08a, pulse); }
            else { top = pressed ? 0xff5e646a : STEEL_LIGHT; bot = pressed ? STEEL_LIGHT : STEEL; edge = pressed ? RED_GLOW : STEEL_EDGE; }
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, b.top, 0, b.bottom, top, bot, Shader.TileMode.CLAMP));
            c.drawPath(path, p);
            p.setShader(null);
            if (shine >= 0f) {
                // a bright band sweeping left to right
                float x = b.left - b.height() + (b.width() + b.height() * 2) * shine;
                c.save(); c.clipPath(path);
                p.setShader(new LinearGradient(x - b.height(), 0, x + b.height(), 0, new int[]{0x00ffffff, 0x50ffffff, 0x00ffffff}, null, Shader.TileMode.CLAMP));
                c.drawRect(b, p);
                p.setShader(null);
                c.restore();
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.5f) + (primary ? dp(1f) * pulse : 0f));
            p.setColor(edge);
            c.drawPath(path, p);
            // accent bar on the left
            p.setStyle(Paint.Style.FILL);
            p.setColor(primary ? (disabled ? 0xff6a5a20 : YELLOW) : RED);
            c.drawRect(b.left, b.top, b.left + dp(5), b.bottom, p);
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(android.graphics.ColorFilter f) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static int blend(int a, int b, float k) {
        k = Math.max(0f, Math.min(1f, k));
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255, aa = (a >>> 24);
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255, ba = (b >>> 24);
        return ((int) (aa + (ba - aa) * k) << 24) | ((int) (ar + (br - ar) * k) << 16) | ((int) (ag + (bg - ag) * k) << 8) | (int) (ab + (bb - ab) * k);
    }

    // on/off switch: a steel track that turns red, with a knob sliding across
    class SwitchView extends View {
        boolean on;
        float pos;
        android.animation.ValueAnimator anim;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.graphics.RectF r = new android.graphics.RectF();

        SwitchView(Context c, boolean on) { super(c); this.on = on; pos = on ? 1f : 0f; }

        void set(boolean v, boolean animate) {
            on = v;
            if (anim != null) anim.cancel();
            if (!animate) { pos = v ? 1f : 0f; invalidate(); return; }
            anim = android.animation.ValueAnimator.ofFloat(pos, v ? 1f : 0f);
            anim.setDuration(170);
            anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
            anim.addUpdateListener(a -> { pos = (float) a.getAnimatedValue(); invalidate(); });
            anim.start();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), in = dp(1);
            r.set(in, in + dp(2), w - in, h - in - dp(2));
            float rad = dp(3);
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, blend(STEEL, RED, pos), blend(0xff1c1e21, RED_DARK, pos), Shader.TileMode.CLAMP));
            c.drawRoundRect(r, rad, rad, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1));
            p.setColor(blend(STEEL_EDGE, 0xffff6a5e, pos));
            c.drawRoundRect(r, rad, rad, p);
            // ON / OFF letters on the free side
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(condensedBold);
            p.setTextSize(dp(9));
            p.setTextAlign(Paint.Align.CENTER);
            float kw = h - dp(2);
            float kx = r.left + (r.width() - kw) * pos;
            p.setColor(blend(0x00ffffff, TEXT, pos));
            c.drawText("ON", r.left + (r.width() - kw) / 2f, h / 2f + dp(3), p);
            p.setColor(blend(TEXT_DIM, 0x00ffffff, pos));
            c.drawText("OFF", r.right - (r.width() - kw) / 2f, h / 2f + dp(3), p);
            // the knob
            r.set(kx + dp(1), dp(1), kx + kw - dp(1), h - dp(1));
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, 0xffd9dcdf, 0xff8d939a, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, rad, rad, p);
            p.setShader(null);
            p.setColor(blend(0xff3a3f45, YELLOW, pos));
            c.drawRect(r.centerX() - dp(1), r.top + dp(5), r.centerX() + dp(1), r.bottom - dp(5), p);
        }
    }

    interface IntListener { void on(int i); }

    // a row of steps: drag along it (or tap a point); snaps to the values, ticks under the finger
    class StepSlider extends View {
        final int[] values;
        int index;
        float shown, downX, downY;
        boolean dragging;
        IntListener listener;
        android.animation.ValueAnimator anim;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final int slop;

        StepSlider(Context c, int[] values, int index) {
            super(c);
            this.values = values; this.index = index; shown = index;
            slop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
        }

        float xOf(float i) { float l = dp(14), r = getWidth() - dp(14); return values.length < 2 ? l : l + (r - l) * i / (values.length - 1); }
        int nearest(float x) {
            float l = dp(14), r = getWidth() - dp(14);
            int i = Math.round((x - l) / Math.max(1f, r - l) * (values.length - 1));
            return Math.max(0, Math.min(values.length - 1, i));
        }

        void setIndex(int i, boolean animate) {
            index = i;
            if (anim != null) anim.cancel();
            if (!animate) { shown = i; invalidate(); return; }
            anim = android.animation.ValueAnimator.ofFloat(shown, i);
            anim.setDuration(140);
            anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
            anim.addUpdateListener(a -> { shown = (float) a.getAnimatedValue(); invalidate(); });
            anim.start();
        }

        void moveTo(float x) {
            int i = nearest(x);
            if (i == index) return;
            setIndex(i, true);
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            if (listener != null) listener.on(i);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = e.getX(); downY = e.getY(); dragging = false;
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (!dragging && Math.abs(e.getX() - downX) > slop && Math.abs(e.getX() - downX) > Math.abs(e.getY() - downY)) {
                        dragging = true;
                        getParent().requestDisallowInterceptTouchEvent(true);   // the panel does not scroll away under the drag
                        invalidate();
                    }
                    if (dragging) moveTo(e.getX());
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    if (!dragging) moveTo(e.getX());   // a tap: straight to that point
                    dragging = false;
                    getParent().requestDisallowInterceptTouchEvent(false);
                    invalidate();
                    return true;
                case android.view.MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    invalidate();
                    return true;
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cy = getHeight() / 2f, x0 = xOf(0), x1 = xOf(values.length - 1), xs = xOf(shown);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xff2a2d31);
            c.drawRect(x0, cy - dp(2), x1, cy + dp(2), p);
            p.setColor(0xff4a4f55);
            c.drawRect(x0, cy - dp(2), x1, cy - dp(1), p);
            p.setShader(new LinearGradient(x0, 0, Math.max(x0 + 1, xs), 0, RED_DARK, RED, Shader.TileMode.CLAMP));
            c.drawRect(x0, cy - dp(2), xs, cy + dp(2), p);
            p.setShader(null);
            for (int i = 0; i < values.length; i++) {
                float x = xOf(i);
                p.setColor(i <= shown + 0.01f ? 0xffffc21a : 0x55ffffff);
                c.drawRect(x - dp(0.75f), cy + dp(5), x + dp(0.75f), cy + dp(8), p);
            }
            // the thumb: a diamond, bigger while dragged
            float s = dragging ? dp(10) : dp(8);
            Path d = new Path();
            d.moveTo(xs, cy - s); d.lineTo(xs + s, cy); d.lineTo(xs, cy + s); d.lineTo(xs - s, cy); d.close();
            if (dragging) { p.setColor(0x40ffc21a); c.drawCircle(xs, cy, s * 1.7f, p); }
            p.setColor(YELLOW);
            c.drawPath(d, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.2f));
            p.setColor(0xff3a2a00);
            c.drawPath(d, p);
        }
    }

    // "V0.2.0 · BUILD 1A2B3C4D" for releases, "NIGHTLY · BUILD 1A2B3C4D" for test builds
    private static String versionLabel() {
        String id = BuildConfig.BUILD_ID.substring(0, Math.min(8, BuildConfig.BUILD_ID.length())).toUpperCase(Locale.ROOT);
        String v = BuildConfig.VERSION_NAME;
        String head = Character.isDigit(v.isEmpty() ? 'x' : v.charAt(0)) ? "V" + v : v.toUpperCase(Locale.ROOT);
        return head + " \u00b7 BUILD " + id;
    }
}
