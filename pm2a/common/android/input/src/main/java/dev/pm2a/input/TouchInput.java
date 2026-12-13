// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.input;

import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * What the on-screen controls do with each touch. TouchControls draws the controls and hands this class their layout (centres normalized to the view, radii
 * in units of its height) and every touch. A touch that lands on a control drives it: a stick for the finger's whole life, a button or the D-pad under the
 * finger now (it slides from control to control). Every other touch inside the game's picture is a finger on the game's touchscreen. Changes go to the
 * listener as Android pad buttons, sticks (-1..1, y down) and touches in view pixels.
 */
public final class TouchInput {
    public interface Listener {
        /** A pad button (KeyEvent.KEYCODE_BUTTON_*, KEYCODE_DPAD_*) pressed or let go on the screen. */
        void onPadButton(int keyCode, boolean down);

        /** An on-screen stick moved: 0 left, 1 right, each axis -1..1 with y down, as Android reports a pad. */
        void onPadStick(int stick, float x, float y);

        /** A touch that is not on a control, for the game. Action is TOUCH_DOWN, TOUCH_UP or TOUCH_MOVE, x and y in view pixels. */
        void onGameTouch(int action, int pointerId, float x, float y);

        /** The controls were shown or hidden (the virtual pad comes and goes with them). */
        void onPadShown(boolean shown);

        /** The game menu: the on-screen Home, or a long press on the show / hide button. */
        void onPadMenu();
    }

    /** onGameTouch actions. */
    public static final int TOUCH_DOWN = 0, TOUCH_UP = 1, TOUCH_MOVE = 2;

    static final int BUTTON = 0, STICK = 1, DPAD = 2, MAX = 24;
    static final int FINGER_POINT = 0, CONTACT_AREA = 1, BOTH = 2;

    // Button bits, in ControlsDoc.PRESS order: a b x y l3 r3 l r zl zr plus minus left up right down
    static final long A = 1, B = 1 << 1, X = 1 << 2, Y = 1 << 3, L = 1 << 6, R = 1 << 7, ZL = 1 << 8, ZR = 1 << 9;
    static final long LEFT = 1 << 12, UP = 1 << 13, RIGHT = 1 << 14, DOWN = 1 << 15;
    /** The Android key each bit presses: the face buttons by name, which is also their place on an Xbox-style pad */
    static final int[] KEYS = {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN,
    };

    // Reach: a touch this close to a control's centre (times its radius) takes it. Hold: a control a finger presses counts this much larger for that finger,
    // so a small drift does not drop it and a slide to a neighbour moves over a little past the middle
    static final float STICK_GRAB = 1.4f, STICK_FULL = 0.8f, STICK_DEAD = 0.1f;
    static final float DPAD_GRAB = 1.3f, DPAD_HOLD = 1.4f;
    static final float BUTTON_GRAB = 1.5f, BUTTON_HOLD = 1.5f;   // out to GRAB only between two buttons that can be pressed together

    private static final float OUT = 1e9f;

    private final Listener listener;

    // The layout
    private final int[] kind = new int[MAX], stick = new int[MAX];
    private final long[] buttons = new long[MAX];
    private final float[] cx = new float[MAX], cy = new float[MAX], cr = new float[MAX];
    private int n;
    private boolean enabled = true;
    private float sw = 16, sh = 9;                        // the view in pixels
    private float gx, gy, gw = 1, gh = 1;                 // the game's picture in the view, normalized
    private int pair = 50, diagonal = 80, method = FINGER_POINT, contact = 100;
    private boolean dpadSlide = true;

    // The fingers: ctl is the control a finger landed on, -1 a finger on the game's touchscreen (in slot), -2 a touch that goes nowhere
    private static final int FINGERS = 16;
    private final int[] pid = new int[FINGERS], pctl = new int[FINGERS], pslot = new int[FINGERS];
    private final float[] px = new float[FINGERS], py = new float[FINGERS], psize = new float[FINGERS];
    private final int[] pon = new int[FINGERS];
    private final long[] pdir = new long[FINGERS];
    private int np;

    // What the controls hold, and what the listener was last told
    private final long[] pressed = new long[MAX];
    private final float[] sx = new float[2], sy = new float[2];
    private long told;
    private final float[] toldX = new float[2], toldY = new float[2];

    public TouchInput(Listener listener) { this.listener = listener; }

    Listener listener() { return listener; }

    /** The controls, 6 floats each: kind, button bits, stick, x, y, radius. Every finger on a control lets go. Returns how many were taken */
    synchronized int set(float[] f) {
        dropAll();
        n = Math.min(MAX, f.length / 6);
        for (int i = 0; i < n; i++) {
            kind[i] = (int) f[6 * i]; buttons[i] = (long) f[6 * i + 1]; stick[i] = f[6 * i + 2] == 1 ? 1 : 0;
            cx[i] = f[6 * i + 3]; cy[i] = f[6 * i + 4]; cr[i] = f[6 * i + 5];
        }
        update();
        publish();
        return n;
    }

    /** Off: the controls are hidden, every finger on them lets go and every new touch is the game's */
    synchronized void enable(boolean on) {
        if (enabled == on) return;
        enabled = on;
        if (!on) {
            for (int k = np - 1; k >= 0; k--) if (pctl[k] >= 0) remove(k);
            update();
            publish();
        }
    }

    /** The view's size in pixels and the game's picture in it, normalized */
    synchronized void layout(int w, int h, float x, float y, float pw, float ph) {
        sw = w; sh = h; gx = x; gy = y; gw = pw; gh = ph;
    }

    /** The feel: pair and diagonal as shares (0-100 %), the D-pad slide, how a finger is read and its contact size (50-300 %) */
    synchronized void tune(int pair, int diagonal, boolean dpadSlide, int method, int contact) {
        this.pair = clamp(pair, 0, 100); this.diagonal = clamp(diagonal, 0, 100); this.dpadSlide = dpadSlide;
        this.method = clamp(method, FINGER_POINT, BOTH); this.contact = clamp(contact, 50, 300);
    }

    /** What each control holds now (its bits; the D-pad its directions) and the sticks (x, y up, per stick), for drawing */
    synchronized void state(long[] out, float[] st) {
        System.arraycopy(pressed, 0, out, 0, Math.min(out.length, n));
        for (int i = n; i < out.length; i++) out[i] = 0;
        st[0] = sx[0]; st[1] = sy[0]; st[2] = sx[1]; st[3] = sy[1];
    }

    /** Every finger lets go (the activity pauses, the menu opens) */
    public synchronized void releaseAll() {
        dropAll();
        update();
        publish();
    }

    /** One touch: a MotionEvent action, its pointer id, where it is (normalized to the view) and its contact size (in units of the view's height, 0 none) */
    synchronized void event(int action, int id, float x, float y, float size) {
        size = !(size > 0) ? 0 : Math.min(1, size);
        int k = -1;
        for (int i = 0; i < np; i++) if (pid[i] == id) k = i;
        if (action == MotionEvent.ACTION_CANCEL) {
            dropAll();
            update();
            publish();
            return;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (k >= 0 || np >= FINGERS) return;
            k = np++;
            pid[k] = id; pslot[k] = -1; px[k] = x; py[k] = y; psize[k] = size; pon[k] = 0; pdir[k] = 0;
            pctl[k] = enabled ? hit(x, y) : -1;
            if (pctl[k] >= 0 && kind[pctl[k]] == STICK)   // a stick has one finger
                for (int i = 0; i < np - 1; i++) if (pctl[i] == pctl[k]) { pctl[k] = -2; return; }
            if (pctl[k] >= 0) {
                if (kind[pctl[k]] != STICK) feel(k);
                update();
                publish();
                return;
            }
            if (!inGame(x, y)) { pctl[k] = -2; return; }
            pctl[k] = -1;
            int used = 0;
            for (int i = 0; i < np - 1; i++) if (pctl[i] == -1) used |= 1 << pslot[i];
            for (int s = 0; s < FINGERS; s++) if ((used & 1 << s) == 0) { pslot[k] = s; break; }   // the lowest free finger slot
            gameTouch(TOUCH_DOWN, k);
            return;
        }
        if (k < 0) return;
        px[k] = x; py[k] = y; psize[k] = size;
        if (action == MotionEvent.ACTION_MOVE) {
            if (pctl[k] >= 0) {
                if (kind[pctl[k]] != STICK) feel(k);
                update();
                publish();
            } else if (pctl[k] == -1) gameTouch(TOUCH_MOVE, k);
            return;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            boolean onControl = pctl[k] >= 0;
            remove(k);
            if (onControl) { update(); publish(); }
        }
    }

    // ---- fingers ----

    private void gameTouch(int action, int k) {
        listener.onGameTouch(action, pslot[k], px[k] * sw, py[k] * sh);
    }

    /** A finger gone: a game finger lifts where it is */
    private void remove(int k) {
        if (pctl[k] == -1) gameTouch(TOUCH_UP, k);
        np--;
        pid[k] = pid[np]; pctl[k] = pctl[np]; pslot[k] = pslot[np]; px[k] = px[np]; py[k] = py[np]; psize[k] = psize[np]; pon[k] = pon[np]; pdir[k] = pdir[np];
    }

    private void dropAll() { for (int k = np - 1; k >= 0; k--) remove(k); }

    private boolean inGame(float x, float y) { return x >= gx && y >= gy && x < gx + gw && y < gy + gh; }

    private float aspect() { return sh > 0 && sw > 0 ? sw / sh : 1; }

    /** Distance from a control's centre in units of the view's height; d gets dx, dy */
    private float dist(int i, float x, float y, float[] d) {
        d[0] = (x - cx[i]) * aspect(); d[1] = y - cy[i];
        return (float) Math.sqrt(d[0] * d[0] + d[1] * d[1]);
    }

    private float grab(int i) { return kind[i] == STICK ? STICK_GRAB : kind[i] == DPAD ? DPAD_GRAB : BUTTON_GRAB; }

    /** Two buttons a finger between them presses together: face buttons, or D-pad neighbours (not opposites) */
    private boolean chordable(int a, int b) {
        long face = A | B | X | Y, pad = UP | DOWN | LEFT | RIGHT, u = buttons[a] | buttons[b];
        if (kind[a] != BUTTON || kind[b] != BUTTON || buttons[a] == 0 || buttons[b] == 0) return false;
        if ((u & ~face) == 0) return true;
        return (u & ~pad) == 0 && !((u & UP) != 0 && (u & DOWN) != 0) && !((u & LEFT) != 0 && (u & RIGHT) != 0);
    }

    /**
     * Each button and D-pad's distance from a point in its own radii (those finger k holds count their hold larger), or OUT. A button reaches 1.0 radius;
     * the ring out to BUTTON_GRAB is only for the middle between two buttons that can be pressed together
     */
    private void reach(int k, float x, float y, float[] s) {
        float[] d = new float[2];
        for (int i = 0; i < n; i++) {
            s[i] = OUT;
            if (kind[i] == STICK) continue;
            boolean holds = k >= 0 && (pon[k] >> i & 1) != 0;
            float v = dist(i, x, y, d) / cr[i] / (holds ? kind[i] == DPAD ? DPAD_HOLD : BUTTON_HOLD : 1);
            if (v <= grab(i)) s[i] = v;
        }
        float[] keep = s.clone();
        for (int i = 0; i < n; i++) {
            if (kind[i] != BUTTON || !(s[i] > 1 && s[i] < OUT) || k >= 0 && (pon[k] >> i & 1) != 0) continue;
            boolean pr = false;
            for (int j = 0; j < n && !pr; j++) pr = j != i && s[j] < OUT && chordable(i, j);
            if (!pr) keep[i] = OUT;
        }
        System.arraycopy(keep, 0, s, 0, n);
    }

    /** The control a new touch lands on, or -1 */
    private int hit(float x, float y) {
        int best = -1;
        float bd = 0;
        float[] s = new float[MAX], d = new float[2];
        reach(-1, x, y, s);
        for (int i = 0; i < n; i++) {
            float v = s[i];
            if (kind[i] == STICK) { v = dist(i, x, y, d) / cr[i]; if (!(v <= STICK_GRAB)) continue; }
            else if (v >= OUT) continue;
            if (best < 0 || v < bd) { best = i; bd = v; }
        }
        return best;
    }

    /** A share (0-100 %) as the tangent of the angle where a diagonal or a pair starts: 100 % is 22.5° (even eight ways), 0 % 45° (none) */
    private static float slope(int pct) { float f = 2f * pct / (100f + pct); return (float) Math.tan(Math.toRadians(45 - 22.5f * f)); }

    private static long dpadDir(float dx, float dy, float r, float k) {
        if (Math.sqrt(dx * dx + dy * dy) < r * 0.2f) return 0;   // a dead spot in the middle
        long b = 0;
        if (dx > Math.abs(dy) * k) b |= RIGHT;
        if (-dx > Math.abs(dy) * k) b |= LEFT;
        if (dy > Math.abs(dx) * k) b |= DOWN;
        if (-dy > Math.abs(dx) * k) b |= UP;
        return b;
    }

    /**
     * What finger k presses at one point: the nearest control in reach relative to its size, and the next nearest button too when the point lies between the
     * two by the slope (0: never two); the D-pad's directions go to dir[0] by kd
     */
    private int atPoint(int k, float x, float y, float slope, float kd, long[] dir) {
        int best = -1, next = -1;
        float bs = 0, ns = 0;
        float[] s = new float[MAX];
        reach(k, x, y, s);
        for (int i = 0; i < n; i++) if (s[i] < OUT && (best < 0 || s[i] < bs)) { best = i; bs = s[i]; }
        if (best < 0) return 0;
        if (kind[best] == DPAD) {
            float[] d = new float[2];
            dist(best, x, y, d);
            dir[0] |= dpadDir(d[0], d[1], cr[best], kd);
            return 1 << best;
        }
        for (int i = 0; i < n; i++) if (i != best && s[i] < OUT && chordable(best, i) && (next < 0 || s[i] < ns)) { next = i; ns = s[i]; }
        return 1 << best | (next >= 0 && slope > 0 && bs >= ns * slope ? 1 << next : 0);
    }

    /** A finger on the buttons and the D-pad: what it presses now */
    private void feel(int k) {
        if (!dpadSlide && pdir[k] != 0) return;   // D-pad slide off: the first direction stays until the finger lifts
        int on = 0;
        long[] dir = {0};
        if (method != CONTACT_AREA) on = atPoint(k, px[k], py[k], pair > 0 ? slope(pair) : 0, slope(diagonal), dir);
        if (method != FINGER_POINT) {   // the contact's centre and its four tips, each the one button or straight direction it lies on
            float[][] o = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            float r = psize[k] * contact / 200f, a = aspect();
            for (float[] t : o) on |= atPoint(k, px[k] + t[0] * r / a, py[k] + t[1] * r, 0, 1, dir);
        }
        pon[k] = on; pdir[k] = dir[0];
    }

    /** How far finger k tilts its stick */
    private void tilt(int k) {
        int c = pctl[k];
        float[] d = new float[2];
        dist(c, px[k], py[k], d);
        float x = d[0] / (cr[c] * STICK_FULL), y = -d[1] / (cr[c] * STICK_FULL), m = (float) Math.sqrt(x * x + y * y);
        if (m > 1) { x /= m; y /= m; }
        if (m < STICK_DEAD) x = y = 0;
        sx[stick[c]] = x; sy[stick[c]] = y;
    }

    /** Every control's state from the fingers on the controls */
    private void update() {
        java.util.Arrays.fill(pressed, 0);
        sx[0] = sy[0] = sx[1] = sy[1] = 0;
        for (int k = 0; k < np; k++) {
            if (pctl[k] < 0) continue;
            if (kind[pctl[k]] == STICK) { tilt(k); continue; }
            for (int i = 0; i < n; i++) if ((pon[k] >> i & 1) != 0) pressed[i] |= kind[i] == DPAD ? pdir[k] : buttons[i];
        }
    }

    /** The changes since the listener was last told: each button pressed or let go, each stick moved */
    private void publish() {
        long now = 0;
        for (int i = 0; i < n; i++) now |= pressed[i];
        long changed = now ^ told;
        told = now;
        for (int b = 0; b < KEYS.length; b++) if ((changed >> b & 1) != 0) listener.onPadButton(KEYS[b], (now >> b & 1) != 0);
        for (int s = 0; s < 2; s++) {
            if (sx[s] == toldX[s] && sy[s] == toldY[s]) continue;
            toldX[s] = sx[s]; toldY[s] = sy[s];
            listener.onPadStick(s, sx[s], -sy[s]);
        }
    }

    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }
}
