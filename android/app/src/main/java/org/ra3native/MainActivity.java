package org.ra3native;

import android.app.NativeActivity;
import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;

// NativeActivity cannot show a soft keyboard on its own (its view is not a text editor), so a tiny invisible EditText provides the
// input connection and forwards every typed character / key to the native side.
public class MainActivity extends NativeActivity {
    static volatile boolean running;   // the game runs in this process (the launcher then just brings it back)
    static volatile boolean running113;   // ... and it is the Steam build (MainActivity113)
    private EditText edit;

    @Override
    protected void onCreate(android.os.Bundle b) {
        running = true;
        running113 = this instanceof MainActivity113;
        hideSystemUi();   // before the window is shown: the game's surface starts at the full screen size
        super.onCreate(b);
        hideSystemUi();
        hidePointer();
        getWindow().getDecorView().addOnLayoutChangeListener((v, l, t, r, b2, ol, ot, or, ob) -> sendViewSize());
        // Wi-Fi drops broadcast/multicast packets unless a multicast lock is held: LAN games find each other by broadcast
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("ra3-lan");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Exception ignored) {}
    }
    // the game draws its own cursor (the game's cursors, like on the PC): no system mouse arrow on top of it. The decor view's
    // pointer icon applies wherever its children do not set their own.
    private void hidePointer() {
        try {
            android.view.PointerIcon none = android.view.PointerIcon.getSystemIcon(this, android.view.PointerIcon.TYPE_NULL);
            View d = getWindow().getDecorView();
            d.setPointerIcon(none);
            setPointerIconAll(d, none);
        } catch (Exception ignored) {}
    }
    private static void setPointerIconAll(View v, android.view.PointerIcon icon) {
        v.setPointerIcon(icon);
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) setPointerIconAll(((ViewGroup) v).getChildAt(i), icon);
    }
    // full screen without the status and navigation bars (as the launcher); a swipe from the edge shows them for a moment
    @SuppressWarnings("deprecation")
    void hideSystemUi() {
        try {
            android.view.Window w = getWindow();
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
            View d = w.getDecorView();
            d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.hide(android.view.WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            }
        } catch (Exception ignored) {}
    }
    // a short buzz for an on-screen button (called from native code)
    public void haptic() {
        runOnUiThread(() -> {
            try { getWindow().getDecorView().performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY, android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING); } catch (Exception ignored) {}
        });
    }
    // Android 13+: tell the system a game is being played (and loading at first); some phones raise the clocks for it
    void gameState(boolean loading) {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        try {
            android.app.GameManager gm = (android.app.GameManager) getSystemService(android.content.Context.GAME_SERVICE);
            if (gm != null) gm.setGameState(new android.app.GameState(loading, android.app.GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE));
        } catch (Throwable ignored) {}
    }
    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        gameState(firstResume);
        if (firstResume) { firstResume = false; getWindow().getDecorView().postDelayed(() -> gameState(false), 25000); }   // (loading: about the first 25 s)
    }
    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) { hideSystemUi(); hidePointer(); }   // (back from another app or the keyboard; views added later: the keyboard's text field)
        if (has) getWindow().getDecorView().post(this::sendViewSize);
        if (has && captureMouse()) {
            final View d = getWindow().getDecorView();
            d.post(() -> { try { d.requestPointerCapture(); } catch (Exception ignored) {} });
        }
    }
    // Mouse capture (launcher: Controls → MOUSE CAPTURE): the game takes the mouse, the system cursor goes away and the
    // game's own cursor follows the mouse's motion. AUTO: in Samsung DeX or on an external screen, where the system
    // cursor stayed over the game and drifted from the game's (#20). The capture ends when the game loses focus.
    private boolean captureMouse() {
        int mode = getSharedPreferences("launcher", MODE_PRIVATE).getInt("mouse_capture", 0);
        if (mode == 1) return true;
        if (mode == 2) return false;
        try {
            @SuppressWarnings("deprecation")
            android.view.Display dsp = android.os.Build.VERSION.SDK_INT >= 30 ? getDisplay() : getWindowManager().getDefaultDisplay();
            if (dsp != null && dsp.getDisplayId() != android.view.Display.DEFAULT_DISPLAY) return true;
        } catch (Throwable ignored) {}
        try {
            android.content.res.Configuration c = getResources().getConfiguration();
            int v = c.getClass().getField("semDesktopModeEnabled").getInt(c);
            int on = c.getClass().getField("SEM_DESKTOP_MODE_ENABLED").getInt(null);
            if (v == on) return true;
        } catch (Throwable ignored) {}
        return false;
    }
    private android.net.wifi.WifiManager.MulticastLock multicastLock;
    private boolean shown;
    private boolean firstResume = true;

    // registered from native code (RegisterNatives)
    public static native void nativeChar(int codeUnit);
    public static native void nativeKey(int androidKey, boolean down);
    public static native void nativeViewSize(int w, int h);
    // the size that touch and mouse coordinates come in: the native side compares it with the picture's surface
    private void sendViewSize() {
        View d = getWindow().getDecorView();
        if (d.getWidth() > 0) { try { nativeViewSize(d.getWidth(), d.getHeight()); } catch (Throwable ignored) {} }   // (before the natives are registered)
    }

    public void toggleKeyboard() {
        runOnUiThread(new Runnable() {
            public void run() {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (edit == null) {
                    edit = new EditText(MainActivity.this);
                    edit.setAlpha(0.01f);
                    edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                    edit.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
                    edit.addTextChangedListener(new TextWatcher() {
                        public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                        public void onTextChanged(CharSequence s, int start, int before, int count) {
                            for (int i = start; i < start + count && i < s.length(); i++) nativeChar(s.charAt(i));
                        }
                        public void afterTextChanged(Editable e) { if (e.length() > 0) e.clear(); }
                    });
                    edit.setOnKeyListener(new View.OnKeyListener() {
                        public boolean onKey(View v, int keyCode, KeyEvent ev) {
                            if (keyCode == KeyEvent.KEYCODE_BACK) return false;
                            // volume keys belong to the system
                            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) return false;
                            if (ev.getAction() == KeyEvent.ACTION_DOWN || ev.getAction() == KeyEvent.ACTION_UP) nativeKey(keyCode, ev.getAction() == KeyEvent.ACTION_DOWN);
                            return true;
                        }
                    });
                    edit.setOnEditorActionListener(new android.widget.TextView.OnEditorActionListener() {
                        public boolean onEditorAction(android.widget.TextView v, int actionId, KeyEvent ev) {
                            nativeKey(KeyEvent.KEYCODE_ENTER, true);
                            nativeKey(KeyEvent.KEYCODE_ENTER, false);
                            return true;
                        }
                    });
                    addContentView(edit, new FrameLayout.LayoutParams(8, 8));
                }
                if (!shown) {
                    edit.setVisibility(View.VISIBLE);
                    edit.requestFocus();
                    imm.showSoftInput(edit, InputMethodManager.SHOW_FORCED);
                    shown = true;
                } else {
                    imm.hideSoftInputFromWindow(edit.getWindowToken(), 0);
                    edit.clearFocus();
                    edit.setVisibility(View.GONE);   // otherwise it keeps the focus and swallows hardware keys
                    shown = false;
                }
            }
        });
    }
}
