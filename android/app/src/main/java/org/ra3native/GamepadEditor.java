package org.ra3native;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

// Gamepad set-up (launcher, CONTROLS): a drawn controller with a label for every button and stick; tap one to choose
// what it does. A button pressed on a connected gamepad lights up here, so it is easy to find. Stored as pad_<name>
// preferences, written to launcher.cfg in the format the native side reads (input.cpp).
class GamepadEditor extends FrameLayout {
    // buttons in the native order (input.cpp kPadNames), then the two sticks
    static final String[] KEYS = {"a", "b", "x", "y", "lb", "rb", "lt", "rt", "l3", "r3", "start", "back", "up", "down", "left", "right", "ls", "rs"};
    static final String[] NAMES = {"A", "B", "X", "Y", "LB", "RB", "LT", "RT", "L3 · PRESS", "R3 · PRESS", "START", "BACK", "D-PAD UP", "D-PAD DOWN", "D-PAD LEFT", "D-PAD RIGHT", "LEFT STICK", "RIGHT STICK"};
    static final String[] DEFAULTS = {"lmb", "rmb", "k83", "k68", "rotl", "rotr", "lmb", "radial", "k17", "k18", "k27", "k32", "zin", "zout", "k81", "k87", "pan", "cursor"};
    static final int LS = 16, RS = 17;

    // what a button can do: value (as in launcher.cfg) and its name
    static final String[][] ACTIONS = {
        {"lmb", "LEFT CLICK"}, {"rmb", "RIGHT CLICK"}, {"mmb", "MIDDLE CLICK"},
        {"rotl", "TURN CAMERA LEFT"}, {"rotr", "TURN CAMERA RIGHT"}, {"zin", "ZOOM IN"}, {"zout", "ZOOM OUT"},
        {"k27", "MENU (ESC)"}, {"k32", "LAST EVENT (SPACE)"}, {"k17", "FORCE FIRE (CTRL)"}, {"k18", "WAYPOINTS (ALT)"}, {"k16", "SHIFT"},
        {"k83", "STOP (S)"}, {"k68", "SPECIAL ABILITY (D)"}, {"k81", "KEY Q"}, {"k87", "KEY W"}, {"k69", "KEY E"}, {"k82", "KEY R"},
        {"k9", "TAB"}, {"k13", "ENTER"},
        {"other", "OTHER KEY…"}, {"none", "NOTHING"},
        {"radial", "RADIAL MENU (HOLD)"},
        {"shift", "SHIFT LAYER (HOLD)"},
    };
    // the radial menu: 8 slots clockwise from the top, each a key with a short name shown on the ring (pad_radial_<n>)
    static final String[] RADIAL_DEFAULTS = {"k49|GROUP 1", "k50|GROUP 2", "k51|GROUP 3", "k52|GROUP 4", "k81|KEY Q", "k87|KEY W", "k83|STOP", "k32|EVENT"};
    static final String[] SLOT_NAMES = {"UP", "UP-RIGHT", "RIGHT", "DOWN-RIGHT", "DOWN", "DOWN-LEFT", "LEFT", "UP-LEFT"};
    static String[][] radialChoices() {
        List<String[]> l = new ArrayList<>();
        for (int g = 1; g <= 9; g++) l.add(new String[]{"k" + (48 + g), "GROUP " + g});
        for (int g = 1; g <= 4; g++) l.add(new String[]{"ck" + (48 + g), "SET GROUP " + g});
        for (String[] r : ACTIONS) if (r[0].startsWith("k")) l.add(r);
        l.add(new String[]{"other", "OTHER KEY…"});
        l.add(new String[]{"none", "NOTHING"});
        return l.toArray(new String[0][]);
    }
    // the ring's font has capitals, digits and a few signs: "STOP (S)" -> "STOP"
    static String shortLabel(String name) {
        String n = name.replaceAll("\\s*\\(.*?\\)", "").toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9 +\\-:/.]", "").trim();
        if (n.isEmpty()) n = "KEY";
        return n.length() > 12 ? n.substring(0, 12) : n;
    }
    // the second layer's list: "same" keeps the main action
    static final String[][] ACTIONS2;
    static {
        ACTIONS2 = new String[ACTIONS.length][];
        ACTIONS2[0] = new String[]{"same", "SAME AS MAIN"};
        for (int i = 0, j = 1; i < ACTIONS.length; i++) if (!ACTIONS[i][0].equals("shift")) ACTIONS2[j++] = ACTIONS[i];
    }
    static final String[][] STICK_ROLES = {{"pan", "SCROLL THE MAP"}, {"cursor", "MOVE THE CURSOR"}, {"rotate", "TURN CAMERA + ZOOM"}, {"none", "NOTHING"}};

    final LauncherActivity a;
    final PadView pad;
    int layer;                 // 0 main, 1 while the shift button is held
    TextView tabMain, tabShift;

    GamepadEditor(LauncherActivity act) {
        super(act);
        a = act;
        setBackgroundColor(0xf20b0c0e);
        setClickable(true);   // touches stay here

        pad = new PadView();
        addView(pad, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.VERTICAL);
        head.addView(a.label("CONTROLS", 10, LauncherActivity.TEXT_DIM, true, 0.3f));
        head.addView(a.label("GAMEPAD", 24, LauncherActivity.RED, true, 0.06f));
        TextView hint = a.label("Tap a button or its label to choose what it does  •  press a button on your gamepad to find it", 10, LauncherActivity.TEXT_DIM, false, 0f);
        hint.setPadding(0, a.dp(3), 0, 0);
        head.addView(hint);
        // layer tabs: MAIN / WITH <shift> HELD
        LinearLayout tabs = new LinearLayout(act);
        tabMain = a.label("MAIN", 11, LauncherActivity.TEXT, true, 0.15f);
        tabShift = a.label("SHIFT LAYER", 11, LauncherActivity.TEXT, true, 0.15f);
        for (TextView tv : new TextView[]{tabMain, tabShift}) {
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(a.dp(14), a.dp(5), a.dp(14), a.dp(5));
            a.pressable(tv);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
            tl.leftMargin = tl.rightMargin = a.dp(3);
            tabs.addView(tv, tl);
        }
        tabMain.setOnClickListener(v -> setLayer(0));
        tabShift.setOnClickListener(v -> {
            if (shiftIndex() < 0) { a.status("FIRST GIVE A BUTTON: SHIFT LAYER (HOLD)", LauncherActivity.YELLOW); return; }
            setLayer(1);
        });
        LinearLayout.LayoutParams tsl = new LinearLayout.LayoutParams(-2, -2);
        tsl.topMargin = a.dp(6);
        head.addView(tabs, tsl);
        setLayer(0);
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hl.topMargin = a.dp(12);
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        addView(head, hl);

        LinearLayout btns = new LinearLayout(act);
        TextView reset = a.label("RESET TO DEFAULTS", 10, LauncherActivity.TEXT_DIM, true, 0.15f);
        reset.setGravity(Gravity.CENTER);
        reset.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        reset.setBackground(a.bevel(0xff24272b, 0xff1a1c1f, 0xff3d4247, 0xff3a3f45, 0xff24272b));
        a.pressable(reset);
        reset.setOnClickListener(v -> {
            android.content.SharedPreferences.Editor e = a.prefs.edit();
            for (String k : KEYS) { e.remove("pad_" + k); e.remove("pad2_" + k); }
            e.remove("pad_shift");
            for (int r = 0; r < 8; r++) e.remove("pad_radial_" + r);
            e.apply();
            setLayer(0);
            pad.invalidate();
            a.status("GAMEPAD RESET", LauncherActivity.YELLOW);
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        });
        TextView done = a.label("DONE", 13, LauncherActivity.TEXT, true, 0.2f);
        done.setGravity(Gravity.CENTER);
        done.setPadding(a.dp(26), a.dp(8), a.dp(26), a.dp(8));
        done.setBackground(a.bevel(LauncherActivity.RED, LauncherActivity.RED_DARK, 0xffff6a5e, LauncherActivity.RED_GLOW, LauncherActivity.RED));
        a.pressable(done);
        done.setOnClickListener(v -> close());
        TextView radial = a.label("RADIAL MENU…", 10, LauncherActivity.TEXT_DIM, true, 0.15f);
        radial.setGravity(Gravity.CENTER);
        radial.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        radial.setBackground(a.bevel(0xff24272b, 0xff1a1c1f, 0xff3d4247, 0xff3a3f45, 0xff24272b));
        a.pressable(radial);
        radial.setOnClickListener(v -> editRadial());
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
        rl.rightMargin = a.dp(10);
        btns.addView(radial, rl);
        btns.addView(reset);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, -2);
        dl.leftMargin = a.dp(10);
        btns.addView(done, dl);
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
        bl.rightMargin = a.dp(20); bl.bottomMargin = a.dp(14);
        addView(btns, bl);
    }

    void open(FrameLayout root) {
        root.addView(this, new FrameLayout.LayoutParams(-1, -1));
        setAlpha(0f);
        pad.setScaleX(0.94f); pad.setScaleY(0.94f);
        animate().alpha(1f).setDuration(200).start();
        pad.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    void close() {
        animate().alpha(0f).setDuration(160).withEndAction(() -> { if (getParent() != null) ((FrameLayout) getParent()).removeView(this); a.padEditor = null; }).start();
    }

    String value(int i) {
        if (i == shiftIndex()) return "shift";
        if (layer == 1 && i < LS) return a.prefs.getString("pad2_" + KEYS[i], "same");
        return a.prefs.getString("pad_" + KEYS[i], DEFAULTS[i]);
    }

    // the button that holds the second layer (-1: none)
    int shiftIndex() {
        String sh = a.prefs.getString("pad_shift", "none");
        for (int i = 0; i < LS; i++) if (KEYS[i].equals(sh)) return i;
        return -1;
    }

    void setLayer(int l) {
        layer = l;
        int si = shiftIndex();
        tabShift.setText(si >= 0 ? "WITH " + NAMES[si].replace(" · PRESS", "") + " HELD" : "SHIFT LAYER");
        tabMain.setBackground(a.bevel(l == 0 ? LauncherActivity.RED : 0xff24272b, l == 0 ? LauncherActivity.RED_DARK : 0xff1a1c1f, l == 0 ? 0xffff6a5e : 0xff3d4247, l == 0 ? LauncherActivity.RED_GLOW : 0xff3a3f45, l == 0 ? LauncherActivity.RED : 0xff24272b));
        tabShift.setBackground(a.bevel(l == 1 ? LauncherActivity.RED : 0xff24272b, l == 1 ? LauncherActivity.RED_DARK : 0xff1a1c1f, l == 1 ? 0xffff6a5e : 0xff3d4247, l == 1 ? LauncherActivity.RED_GLOW : 0xff3a3f45, l == 1 ? LauncherActivity.RED : 0xff24272b));
        tabShift.setAlpha(si >= 0 ? 1f : 0.5f);
        if (pad != null) pad.invalidate();
    }

    static String actionName(String v) {
        if (v.equals("same")) return "SAME AS MAIN";
        for (String[] r : ACTIONS) if (r[0].equals(v)) return r[1];
        for (String[] r : STICK_ROLES) if (r[0].equals(v)) return r[1];
        if (v.startsWith("ck")) return "CTRL+" + keyName(v.substring(1));
        if (v.startsWith("k")) return "KEY " + keyName(v);
        return v.toUpperCase(java.util.Locale.ROOT);
    }

    // every key of the "other key" list: letters, digits, F1-F12 and the rest of the keyboard
    static List<String[]> allKeys() {
        List<String[]> l = new ArrayList<>();
        for (char c = 'A'; c <= 'Z'; c++) l.add(new String[]{"k" + (int) c, String.valueOf(c)});
        for (char c = '0'; c <= '9'; c++) l.add(new String[]{"k" + (int) c, String.valueOf(c)});
        for (int f = 1; f <= 12; f++) l.add(new String[]{"k" + (0x6f + f), "F" + f});
        int[] vk = {27, 32, 9, 13, 8, 16, 17, 18, 46, 45, 36, 35, 33, 34, 38, 40, 37, 39, 192};
        String[] nm = {"ESC", "SPACE", "TAB", "ENTER", "BACKSPACE", "SHIFT", "CTRL", "ALT", "DELETE", "INSERT", "HOME", "END", "PAGE UP", "PAGE DOWN", "UP", "DOWN", "LEFT", "RIGHT", "`"};
        for (int i = 0; i < vk.length; i++) l.add(new String[]{"k" + vk[i], nm[i]});
        return l;
    }

    static String keyName(String v) {
        for (String[] k : allKeys()) if (k[0].equals(v)) return k[1];
        return v;
    }

    void choose(final int i) {
        pad.selected = i;
        pad.invalidate();
        if (layer == 1 && i == shiftIndex()) { a.status("THIS BUTTON HOLDS THE LAYER", LauncherActivity.YELLOW); return; }
        final String[][] list = i >= LS ? STICK_ROLES : layer == 1 ? ACTIONS2 : ACTIONS;
        List<String> names = new ArrayList<>();
        int checked = -1;
        String cur = value(i);
        for (int k = 0; k < list.length; k++) { names.add(list[k][1]); if (list[k][0].equals(cur)) checked = k; }
        a.pickFrom(layer == 1 && i < LS ? NAMES[i] + " · SHIFT LAYER" : NAMES[i], names, checked, k -> {
            String v = list[k][0];
            if (v.equals("other")) { chooseKey(i); return; }
            set(i, v);
        });
    }

    static String radialValue(android.content.SharedPreferences p, int slot) { return p.getString("pad_radial_" + slot, RADIAL_DEFAULTS[slot]); }

    // the 8 slots, then what the chosen one does
    void editRadial() {
        List<String> slots = new ArrayList<>();
        for (int r = 0; r < 8; r++) {
            String v = radialValue(a.prefs, r);
            slots.add(SLOT_NAMES[r] + ":  " + (v.contains("|") ? v.substring(v.indexOf('|') + 1) : v));
        }
        a.pickFrom("RADIAL MENU · HOLD ITS BUTTON, POINT A STICK, LET GO", slots, -1, slot -> {
            final String[][] ch = radialChoices();
            List<String> names = new ArrayList<>();
            String cur = radialValue(a.prefs, slot);
            String curKey = cur.contains("|") ? cur.substring(0, cur.indexOf('|')) : cur;
            int checked = -1;
            for (int k = 0; k < ch.length; k++) { names.add(ch[k][1]); if (ch[k][0].equals(curKey)) checked = k; }
            a.pickFrom("RADIAL · " + SLOT_NAMES[slot], names, checked, k -> {
                String v = ch[k][0];
                if (v.equals("other")) {
                    final List<String[]> keys = allKeys();
                    List<String> kn = new ArrayList<>();
                    for (String[] kk : keys) kn.add(kk[1]);
                    a.pickFrom("RADIAL · " + SLOT_NAMES[slot] + " · KEY", kn, -1, j -> { setRadial(slot, keys.get(j)[0], "KEY " + keys.get(j)[1]); editRadial(); });
                    return;
                }
                setRadial(slot, v, v.equals("none") ? "-" : ch[k][1]);
                editRadial();
            });
        });
    }

    void setRadial(int slot, String v, String name) {
        a.prefs.edit().putString("pad_radial_" + slot, v + "|" + shortLabel(name)).apply();
        pad.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
    }

    void chooseKey(final int i) {
        final List<String[]> keys = allKeys();
        List<String> names = new ArrayList<>();
        int checked = -1;
        for (int k = 0; k < keys.size(); k++) { names.add(keys.get(k)[1]); if (keys.get(k)[0].equals(value(i))) checked = k; }
        a.pickFrom(NAMES[i] + " · KEY", names, checked, k -> set(i, keys.get(k)[0]));
    }

    void set(int i, String v) {
        android.content.SharedPreferences.Editor e = a.prefs.edit();
        if (v.equals("shift")) e.putString("pad_shift", KEYS[i]);   // (the button's own action is kept for when it stops being the shift)
        else if (layer == 1 && i < LS) e.putString("pad2_" + KEYS[i], v);
        else { e.putString("pad_" + KEYS[i], v); if (i == shiftIndex()) e.remove("pad_shift"); }
        e.apply();
        setLayer(layer);
        pad.flash(i);
        pad.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
    }

    // ---- a connected gamepad: its buttons and sticks light up their places
    static int indexOfKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: return 0;
            case KeyEvent.KEYCODE_BUTTON_B: return 1;
            case KeyEvent.KEYCODE_BUTTON_X: return 2;
            case KeyEvent.KEYCODE_BUTTON_Y: return 3;
            case KeyEvent.KEYCODE_BUTTON_L1: return 4;
            case KeyEvent.KEYCODE_BUTTON_R1: return 5;
            case KeyEvent.KEYCODE_BUTTON_L2: return 6;
            case KeyEvent.KEYCODE_BUTTON_R2: return 7;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return 8;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return 9;
            case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_MENU: return 10;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return 11;
            case KeyEvent.KEYCODE_DPAD_UP: return 12;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 13;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 14;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 15;
            // DirectInput pads (numbered buttons), in the native side's order
            case KeyEvent.KEYCODE_BUTTON_1: return 2;
            case KeyEvent.KEYCODE_BUTTON_2: return 0;
            case KeyEvent.KEYCODE_BUTTON_3: return 1;
            case KeyEvent.KEYCODE_BUTTON_4: return 3;
            case KeyEvent.KEYCODE_BUTTON_5: return 4;
            case KeyEvent.KEYCODE_BUTTON_6: return 5;
            case KeyEvent.KEYCODE_BUTTON_7: return 6;
            case KeyEvent.KEYCODE_BUTTON_8: return 7;
            case KeyEvent.KEYCODE_BUTTON_9: return 11;
            case KeyEvent.KEYCODE_BUTTON_10: return 10;
            case KeyEvent.KEYCODE_BUTTON_11: return 8;
            case KeyEvent.KEYCODE_BUTTON_12: return 9;
        }
        return -1;
    }

    static boolean fromPad(InputDevice d, int source) {
        return (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    // true: the key belonged to the gamepad (handled here)
    boolean onKey(KeyEvent e) {
        if (!fromPad(e.getDevice(), e.getSource())) return false;
        int i = indexOfKey(e.getKeyCode());
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK || e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) i = 1;
        if (i < 0) return false;
        boolean sh = i == shiftIndex();
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            pad.held[i] = true; pad.flash(i);
            if (sh) setLayer(1); else pad.selected = i;   // (holding the shift button shows its layer)
        }
        else if (e.getAction() == KeyEvent.ACTION_UP) { pad.held[i] = false; if (sh) setLayer(0); pad.invalidate(); }
        return true;
    }

    boolean onMotion(MotionEvent e) {
        if (!fromPad(e.getDevice(), e.getSource()) || (e.getSource() & InputDevice.SOURCE_CLASS_POINTER) != 0) return false;
        float rx = e.getAxisValue(MotionEvent.AXIS_Z), ry = e.getAxisValue(MotionEvent.AXIS_RZ);
        if (rx == 0 && ry == 0) { rx = e.getAxisValue(MotionEvent.AXIS_RX); ry = e.getAxisValue(MotionEvent.AXIS_RY); }
        pad.stick[0] = e.getAxisValue(MotionEvent.AXIS_X); pad.stick[1] = e.getAxisValue(MotionEvent.AXIS_Y);
        pad.stick[2] = rx; pad.stick[3] = ry;
        float lt = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE));
        float rt = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS));
        float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        pad.axisHeld[6] = lt > 0.5f; pad.axisHeld[7] = rt > 0.5f;
        pad.axisHeld[14] = hx < -0.5f; pad.axisHeld[15] = hx > 0.5f; pad.axisHeld[12] = hy < -0.5f; pad.axisHeld[13] = hy > 0.5f;
        pad.invalidate();
        return true;
    }

    // ---- the drawing
    class PadView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final boolean[] held = new boolean[KEYS.length], axisHeld = new boolean[KEYS.length];
        final float[] stick = new float[4];
        final long[] flashAt = new long[KEYS.length];
        int selected = -1;
        final RectF body = new RectF();
        final RectF[] boxes = new RectF[KEYS.length];
        final float[][] anchor = new float[KEYS.length][2];
        // label columns, top to bottom
        final int[] leftCol = {6, 4, LS, 8, 11, 12, 14, 15, 13};
        final int[] rightCol = {7, 5, 3, 2, 1, 0, 10, RS, 9};
        // where each button sits on the controller (share of the body's width / height)
        final float[][] at = {
            {0.735f, 0.43f}, {0.80f, 0.33f}, {0.67f, 0.33f}, {0.735f, 0.23f},   // A B X Y
            {0.21f, 0.035f}, {0.79f, 0.035f}, {0.19f, -0.05f}, {0.81f, -0.05f},   // LB RB LT RT
            {0.265f, 0.33f}, {0.62f, 0.58f},                                      // L3 R3 (the sticks)
            {0.575f, 0.30f}, {0.425f, 0.30f},                                     // START BACK
            {0.38f, 0.50f}, {0.38f, 0.66f}, {0.33f, 0.58f}, {0.43f, 0.58f},      // d-pad
            {0.265f, 0.33f}, {0.62f, 0.58f},                                      // sticks
        };

        PadView() { super(a); for (int i = 0; i < boxes.length; i++) boxes[i] = new RectF(); }

        void flash(int i) { flashAt[i] = android.os.SystemClock.uptimeMillis(); invalidate(); }

        float bx(float u) { return body.left + body.width() * u; }
        float by(float v) { return body.top + body.height() * v; }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            float bw = Math.min(w * 0.40f, h * 0.95f), bh = bw * 0.62f;
            float cy = h * 0.56f;
            body.set(w / 2f - bw / 2, cy - bh / 2, w / 2f + bw / 2, cy + bh / 2);
            float colW = Math.min(w * 0.24f, a.dp(210)), top = h * 0.21f, bottom = h - a.dp(56), rowH = (bottom - top) / 9f, boxH = Math.min(rowH - a.dp(4), a.dp(38));
            for (int r = 0; r < 9; r++) {
                float y = top + r * rowH;
                boxes[leftCol[r]].set(a.dp(16), y, a.dp(16) + colW, y + boxH);
                boxes[rightCol[r]].set(w - a.dp(16) - colW, y, w - a.dp(16), y + boxH);
            }
            for (int i = 0; i < KEYS.length; i++) { anchor[i][0] = bx(at[i][0]); anchor[i][1] = by(at[i][1]); }
        }

        boolean lit(int i) { return held[i] || axisHeld[i] || (i == LS && Math.hypot(stick[0], stick[1]) > 0.3) || (i == RS && Math.hypot(stick[2], stick[3]) > 0.3); }

        @Override
        protected void onDraw(Canvas c) {
            long now = android.os.SystemClock.uptimeMillis();
            boolean animating = false;
            float u = body.width();
            // the controller: a band with two grips
            Path shape = new Path();
            shape.addRoundRect(new RectF(body.left, body.top + u * 0.02f, body.right, body.top + body.height() * 0.72f), u * 0.12f, u * 0.12f, Path.Direction.CW);
            Path grips = new Path();
            grips.addOval(new RectF(bx(0.02f), by(0.30f), bx(0.36f), by(1.0f)), Path.Direction.CW);
            grips.addOval(new RectF(bx(0.64f), by(0.30f), bx(0.98f), by(1.0f)), Path.Direction.CW);
            shape.op(grips, Path.Op.UNION);
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, body.top, 0, body.bottom, 0xff3a3e43, 0xff17191c, Shader.TileMode.CLAMP));
            c.drawPath(shape, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(a.dp(1.5f));
            p.setColor(0xff7b828a);
            c.drawPath(shape, p);
            // shoulder buttons and triggers
            for (int i = 4; i <= 7; i++) {
                boolean trig = i >= 6;
                float w = u * 0.17f, h = trig ? u * 0.07f : u * 0.035f, x = anchor[i][0], y = anchor[i][1];
                drawKey(c, i, new RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2), trig ? (i == 6 ? "LT" : "RT") : (i == 4 ? "LB" : "RB"), now);
            }
            // d-pad
            float ds = u * 0.045f;
            for (int i = 12; i <= 15; i++) drawKey(c, i, new RectF(anchor[i][0] - ds, anchor[i][1] - ds, anchor[i][0] + ds, anchor[i][1] + ds), i == 12 ? "▲" : i == 13 ? "▼" : i == 14 ? "◀" : "▶", now);
            // BACK / START
            float sw = u * 0.035f;
            drawKey(c, 11, new RectF(anchor[11][0] - sw * 1.3f, anchor[11][1] - sw * 0.7f, anchor[11][0] + sw * 1.3f, anchor[11][1] + sw * 0.7f), "", now);
            drawKey(c, 10, new RectF(anchor[10][0] - sw * 1.3f, anchor[10][1] - sw * 0.7f, anchor[10][0] + sw * 1.3f, anchor[10][1] + sw * 0.7f), "", now);
            // face buttons in their usual colours
            int[] faceCol = {0xff3fae4a, 0xffd0392f, 0xff2f76d0, 0xffe0b31c};
            String[] faceTxt = {"A", "B", "X", "Y"};
            for (int i = 0; i < 4; i++) {
                float r = u * 0.042f;
                boolean on = lit(i) || i == selected;
                p.setStyle(Paint.Style.FILL);
                p.setShader(new RadialGradient(anchor[i][0], anchor[i][1] - r * 0.3f, r * 1.3f, LauncherActivity.blend(0xff4a4f55, faceCol[i], on ? 1f : 0.35f), 0xff15171a, Shader.TileMode.CLAMP));
                c.drawCircle(anchor[i][0], anchor[i][1], r, p);
                p.setShader(null);
                animating |= glow(c, i, anchor[i][0], anchor[i][1], r, now);
                text(c, faceTxt[i], anchor[i][0], anchor[i][1], r * 1.1f, on ? 0xffffffff : faceCol[i]);
            }
            // sticks: they move with the real ones
            for (int s = 0; s < 2; s++) {
                int i = s == 0 ? LS : RS;
                float r = u * 0.075f, x = anchor[i][0], y = anchor[i][1];
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xff0f1113);
                c.drawCircle(x, y, r, p);
                float kx = x + stick[s * 2] * r * 0.35f, ky = y + stick[s * 2 + 1] * r * 0.35f;
                boolean on = lit(i) || lit(s == 0 ? 8 : 9) || selected == i || selected == (s == 0 ? 8 : 9);
                p.setShader(new RadialGradient(kx, ky - r * 0.25f, r, on ? 0xff7a2a26 : 0xff4a4f55, 0xff1c1e21, Shader.TileMode.CLAMP));
                c.drawCircle(kx, ky, r * 0.7f, p);
                p.setShader(null);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(a.dp(1));
                p.setColor(on ? LauncherActivity.RED_GLOW : 0xff5a6066);
                c.drawCircle(kx, ky, r * 0.7f, p);
                animating |= glow(c, i, x, y, r, now) | glow(c, s == 0 ? 8 : 9, x, y, r, now);
            }
            // labels with lines to their buttons
            for (int i = 0; i < KEYS.length; i++) {
                RectF b = boxes[i];
                boolean right = b.left > getWidth() / 2f, on = lit(i) || i == selected;
                float fl = flashK(i, now);
                if (fl > 0) animating = true;
                float lx = right ? b.left : b.right, ly = b.centerY();
                float ax = anchor[i][0], ay = anchor[i][1];
                if (i == 8 || i == 9) ay += u * 0.075f;      // the press goes to the bottom of the stick
                else if (i == LS || i == RS) ay -= u * 0.075f;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(a.dp(on ? 1.5f : 1f));
                p.setColor(on ? 0xccff3b30 : 0x44ffffff);
                float mx = right ? lx - a.dp(14) : lx + a.dp(14);
                Path line = new Path();
                line.moveTo(lx, ly); line.lineTo(mx, ly); line.lineTo(ax, ay);
                c.drawPath(line, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(ax, ay, a.dp(2.5f), p);
                // the box
                p.setShader(new LinearGradient(0, b.top, 0, b.bottom, on ? 0xff5a1412 : 0xff2a2d31, on ? 0xff2a0807 : 0xff1a1c1f, Shader.TileMode.CLAMP));
                c.drawRect(b, p);
                p.setShader(null);
                if (fl > 0) { p.setColor(((int) (fl * 140) << 24) | 0xffc21a); c.drawRect(b, p); }
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(a.dp(1));
                p.setColor(on ? LauncherActivity.RED_GLOW : 0xff3d4247);
                c.drawRect(b, p);
                p.setStyle(Paint.Style.FILL);
                // accent bar on the controller side
                p.setColor(on ? LauncherActivity.RED : 0xff4a4f55);
                if (right) c.drawRect(b.left, b.top, b.left + a.dp(3), b.bottom, p); else c.drawRect(b.right - a.dp(3), b.top, b.right, b.bottom, p);
                float pad = a.dp(9);
                p.setTypeface(a.condensedBold);
                p.setTextAlign(right ? Paint.Align.LEFT : Paint.Align.RIGHT);
                float tx = right ? b.left + pad : b.right - pad;
                p.setTextSize(Math.min(b.height() * 0.30f, a.dp(9)));
                p.setColor(LauncherActivity.TEXT_DIM);
                p.setLetterSpacing(0.15f);
                c.drawText(NAMES[i], tx, b.top + b.height() * 0.40f, p);
                p.setTextSize(Math.min(b.height() * 0.40f, a.dp(13)));
                p.setColor(on ? 0xffffffff : LauncherActivity.YELLOW);
                p.setLetterSpacing(0.06f);
                String v = actionName(value(i));
                float maxW = b.width() - pad * 2;
                while (v.length() > 3 && p.measureText(v) > maxW) v = v.substring(0, v.length() - 2) + "…";
                c.drawText(v, tx, b.top + b.height() * 0.83f, p);
            }
            p.setLetterSpacing(0f);
            if (animating) postInvalidateOnAnimation();
        }

        float flashK(int i, long now) { long d = now - flashAt[i]; return flashAt[i] == 0 || d > 450 ? 0f : 1f - d / 450f; }

        boolean glow(Canvas c, int i, float x, float y, float r, long now) {
            float fl = flashK(i, now);
            if (fl <= 0 && !lit(i)) return false;
            float k = Math.max(fl, lit(i) ? 0.6f : 0f);
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(x, y, r * 2.2f, ((int) (k * 150) << 24) | 0xff3b30, 0x00ff3b30, Shader.TileMode.CLAMP));
            c.drawCircle(x, y, r * 2.2f, p);
            p.setShader(null);
            return fl > 0;
        }

        void drawKey(Canvas c, int i, RectF r, String t, long now) {
            boolean on = lit(i) || i == selected;
            glow(c, i, r.centerX(), r.centerY(), Math.max(r.width(), r.height()) / 2, now);
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, on ? 0xff8a2420 : 0xff4a4f55, on ? 0xff3a0c0a : 0xff1c1e21, Shader.TileMode.CLAMP));
            float rad = Math.min(r.width(), r.height()) * 0.3f;
            c.drawRoundRect(r, rad, rad, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(a.dp(1));
            p.setColor(on ? LauncherActivity.RED_GLOW : 0xff6b7176);
            c.drawRoundRect(r, rad, rad, p);
            if (!t.isEmpty()) text(c, t, r.centerX(), r.centerY(), Math.min(r.height(), r.width()) * 0.62f, on ? 0xffffffff : LauncherActivity.TEXT_DIM);
        }

        void text(Canvas c, String t, float x, float y, float size, int color) {
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(a.condensedBold);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(size);
            p.setColor(color);
            Paint.FontMetrics fm = p.getFontMetrics();
            c.drawText(t, x, y - (fm.ascent + fm.descent) / 2, p);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() != MotionEvent.ACTION_UP) return true;
            float x = e.getX(), y = e.getY();
            for (int i = 0; i < KEYS.length; i++) if (boxes[i].contains(x, y)) { choose(i); return true; }
            // on the controller: the nearest button (a stick: its role; tapped twice in a row: the press)
            int best = -1; double bd = body.width() * 0.08;
            for (int i = 0; i < KEYS.length; i++) {
                if (i == 8 || i == 9) continue;
                double d = Math.hypot(anchor[i][0] - x, anchor[i][1] - y);
                if (d < bd) { bd = d; best = i; }
            }
            if (best == LS && selected == LS) best = 8;
            else if (best == RS && selected == RS) best = 9;
            if (best >= 0) choose(best);
            return true;
        }
    }
}
