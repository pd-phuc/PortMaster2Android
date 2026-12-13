// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * On-screen controller drawn over the game, in the way of emulator apps (RetroArch, PPSSPP, Dolphin, Lemuroid): a d-pad
 * or analog stick on the left, A/B/X/Y on the right, shoulder buttons in the top corners, Select/Start at the bottom
 * and a small menu button at the top. Fingers can slide from one button to the next, and a finger between two face
 * buttons presses both. Touches that start away from the controls go to the game as touch. It hides itself when a
 * physical controller is used and comes back at the next touch. Layout, size, opacity and vibration are kept in the
 * app's preferences; the layout can be edited by dragging.
 *
 * Buttons are reported as Android key codes (KEYCODE_BUTTON_A ...), the d-pad as KEYCODE_DPAD_*, the stick as x/y in
 * -1..1, so the activity treats them as one more gamepad.
 */
final class VirtualPad extends View {
    interface Listener {
        void onPadButton(int keyCode, boolean down);

        void onPadStick(float x, float y);

        /** A touch that is not on a control, for the game. Action is Runner.TOUCH_*. */
        void onGameTouch(int action, int pointerId, float x, float y);

        /** The controls were shown or hidden. */
        void onPadShown(boolean shown);

        void onPadMenu();
    }

    // --- settings ---

    static final class Settings {
        private static final String PREFS = "pm2a_touch_controls";
        final SharedPreferences prefs;

        Settings(Context context) {
            prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }

        boolean enabled() { return prefs.getBoolean("enabled", true); }
        boolean autoHide() { return prefs.getBoolean("auto_hide", true); }
        boolean vibrate() { return prefs.getBoolean("vibrate", true); }
        boolean stick() { return prefs.getBoolean("left_stick", false); }
        float opacity() { return prefs.getFloat("opacity", 0.55f); }
        float scale() { return prefs.getFloat("scale", 1f); }

        void put(String key, boolean value) { prefs.edit().putBoolean(key, value).apply(); }
        void put(String key, float value) { prefs.edit().putFloat(key, value).apply(); }
    }

    // --- controls ---

    private static final int KIND_BUTTON = 0;  // round face button
    private static final int KIND_PILL = 1;    // shoulder, Select, Start
    private static final int KIND_DPAD = 2;
    private static final int KIND_STICK = 3;
    private static final int KIND_MENU = 4;

    /** One control: its kind, key code, label and default centre (x in short-side units from the left (negative: from
     * the right), y in short-side units from the top (negative: from the bottom); 1000 = middle of the width). */
    private static final class Control {
        final String id;
        final int kind;
        final int keyCode;
        final String label;
        final float defX;
        final float defY;
        final float w;  // radius for round controls, half width for pills, in short-side units
        final float h;  // half height for pills
        boolean visible = true;
        float cx;
        float cy;
        boolean pressed;

        Control(String id, int kind, int keyCode, String label, float defX, float defY, float w, float h) {
            this.id = id;
            this.kind = kind;
            this.keyCode = keyCode;
            this.label = label;
            this.defX = defX;
            this.defY = defY;
            this.w = w;
            this.h = h;
        }

        boolean round() {
            return kind != KIND_PILL;
        }
    }

    private static final float MIDDLE = 1000f;
    private final List<Control> controls = new ArrayList<>();
    private final Control dpad;
    private final Control stick;
    private final Control menu;

    private static final int OWNER_GAME = -1;
    // Pointer id -> what it holds: OWNER_GAME, or the index of the control it went down on.
    private final SparseArray<Integer> owners = new SparseArray<>();
    // Pointer id -> current position, for pointers on buttons.
    private final SparseArray<float[]> positions = new SparseArray<>();
    private int dpadDirs;  // bit 0 up, 1 down, 2 left, 3 right
    private int stickPointer = -1;
    private float stickX;
    private float stickY;

    private final Settings settings;
    private final Listener listener;
    private boolean shown;
    private boolean editing;
    private int dragged = -1;
    private float dragDx;
    private float dragDy;
    private float unit;  // short side of the view, in pixels

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint editStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    /**
     * @param useful the key codes that do something in this game, or null when every button does (the port takes
     *               gamepads). Controls for other buttons are left out.
     */
    VirtualPad(Context context, Listener listener, Set<Integer> useful) {
        super(context);
        this.listener = listener;
        this.settings = new Settings(context);
        float r = 0.075f;    // face button radius
        float o = 0.125f;    // face button offset from the cluster centre
        float fx = -0.27f;   // face cluster centre, from the right
        float fy = -0.33f;   // and from the bottom
        dpad = new Control("dpad", KIND_DPAD, 0, "", 0.27f, -0.33f, 0.17f, 0);
        stick = new Control("stick", KIND_STICK, 0, "", 0.27f, -0.33f, 0.16f, 0);
        menu = new Control("menu", KIND_MENU, 0, "", MIDDLE, 0.07f, 0.045f, 0);
        controls.add(dpad);
        controls.add(stick);
        controls.add(new Control("a", KIND_BUTTON, KeyEvent.KEYCODE_BUTTON_A, "A", fx, fy + o, r, 0));
        controls.add(new Control("b", KIND_BUTTON, KeyEvent.KEYCODE_BUTTON_B, "B", fx + o, fy, r, 0));
        controls.add(new Control("x", KIND_BUTTON, KeyEvent.KEYCODE_BUTTON_X, "X", fx - o, fy, r, 0));
        controls.add(new Control("y", KIND_BUTTON, KeyEvent.KEYCODE_BUTTON_Y, "Y", fx, fy - o, r, 0));
        controls.add(new Control("l2", KIND_PILL, KeyEvent.KEYCODE_BUTTON_L2, "L2", 0.2f, 0.08f, 0.11f, 0.05f));
        controls.add(new Control("l1", KIND_PILL, KeyEvent.KEYCODE_BUTTON_L1, "L1", 0.2f, 0.2f, 0.11f, 0.05f));
        controls.add(new Control("r2", KIND_PILL, KeyEvent.KEYCODE_BUTTON_R2, "R2", -0.2f, 0.08f, 0.11f, 0.05f));
        controls.add(new Control("r1", KIND_PILL, KeyEvent.KEYCODE_BUTTON_R1, "R1", -0.2f, 0.2f, 0.11f, 0.05f));
        controls.add(new Control("select", KIND_PILL, KeyEvent.KEYCODE_BUTTON_SELECT, "SELECT", MIDDLE - 0.13f, -0.07f,
                0.09f, 0.04f));
        controls.add(new Control("start", KIND_PILL, KeyEvent.KEYCODE_BUTTON_START, "START", MIDDLE + 0.13f, -0.07f,
                0.09f, 0.04f));
        controls.add(menu);
        if (useful != null) {
            boolean anyDpad = useful.contains(KeyEvent.KEYCODE_DPAD_UP) || useful.contains(KeyEvent.KEYCODE_DPAD_DOWN)
                    || useful.contains(KeyEvent.KEYCODE_DPAD_LEFT) || useful.contains(KeyEvent.KEYCODE_DPAD_RIGHT);
            for (Control c : controls) {
                if (c.kind == KIND_BUTTON || c.kind == KIND_PILL) c.visible = useful.contains(c.keyCode);
                else if (c.kind == KIND_DPAD || c.kind == KIND_STICK) c.visible = anyDpad;
            }
        }
        stroke.setStyle(Paint.Style.STROKE);
        editStroke.setStyle(Paint.Style.STROKE);
        editStroke.setColor(0xFFFFD54F);
        editStroke.setPathEffect(new DashPathEffect(new float[] {12, 8}, 0));
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        shown = settings.enabled();
        setHapticFeedbackEnabled(true);
    }

    Settings settings() {
        return settings;
    }

    boolean isPadShown() {
        return shown;
    }

    /** Show or hide the controls (not the setting): hiding lets every held button go. */
    void setPadShown(boolean show) {
        show = show && settings.enabled();
        if (show == shown) return;
        if (!show) releaseAll();
        shown = show;
        listener.onPadShown(show);
        invalidate();
    }

    /** A physical controller was used: hide the controls when the settings say so. */
    void onPhysicalInput() {
        if (shown && settings.autoHide() && !editing) setPadShown(false);
    }

    /** The settings changed: lay out and draw again. */
    void reload() {
        layoutControls();
        if (!settings.enabled()) setPadShown(false);
        invalidate();
    }

    void setEditing(boolean edit) {
        releaseAll();
        editing = edit;
        if (edit && !shown) {
            shown = true;
            listener.onPadShown(true);
        }
        invalidate();
    }

    boolean isEditing() {
        return editing;
    }

    void resetLayout() {
        SharedPreferences.Editor e = settings.prefs.edit();
        for (Control c : controls) e.remove("pos_" + c.id);
        e.apply();
        layoutControls();
        invalidate();
    }

    /** Let every held control go (pause, hide, menu). */
    void releaseAll() {
        for (int i = 0; i < owners.size(); i++) {
            int key = owners.keyAt(i);
            if (owners.valueAt(i) == OWNER_GAME) positionsGone(key);
        }
        owners.clear();
        positions.clear();
        stickPointer = -1;
        updateButtons();
        updateDpad(0);
        updateStick(0, 0);
    }

    private void positionsGone(int pointerId) {
        listener.onGameTouch(Runner.TOUCH_UP, pointerId, 0, 0);
    }

    /** Where a control is drawn (centre x, y in pixels), for tests; null if there is no such control. */
    float[] centreOf(String id) {
        for (Control c : controls) if (c.id.equals(id)) return new float[] {c.cx, c.cy, size(c)};
        return null;
    }

    // --- layout ---

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        layoutControls();
    }

    private float size(Control c) {
        return c.w * unit * (c.kind == KIND_MENU ? 1f : settings.scale());  // the menu button keeps its size
    }

    private float halfHeight(Control c) {
        return c.h * unit * settings.scale();
    }

    private void layoutControls() {
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) return;
        unit = Math.min(w, h);
        float s = settings.scale();
        for (Control c : controls) {
            String saved = settings.prefs.getString("pos_" + c.id, null);
            if (saved != null) {
                String[] p = saved.split(",");
                try {
                    c.cx = Float.parseFloat(p[0]) * w;
                    c.cy = Float.parseFloat(p[1]) * h;
                    continue;
                } catch (RuntimeException ignored) {
                    // fall through to the default place
                }
            }
            float x = c.defX;
            if (x > MIDDLE / 2) {
                c.cx = w / 2f + (x - MIDDLE) * unit * s;
            } else {
                c.cx = x >= 0 ? x * unit * s : w + x * unit * s;
            }
            c.cy = c.defY >= 0 ? c.defY * unit * s : h + c.defY * unit * s;
            if (c.kind == KIND_MENU) c.cy = c.defY * unit;
        }
    }

    private void savePosition(Control c) {
        settings.prefs.edit().putString("pos_" + c.id, (c.cx / getWidth()) + "," + (c.cy / getHeight())).apply();
    }

    private boolean active(Control c) {
        if (!c.visible) return false;
        if (c.kind == KIND_DPAD) return !settings.stick();
        if (c.kind == KIND_STICK) return settings.stick();
        return true;
    }

    /** Is (x, y) on the control? slack > 1 widens the area, so a finger between two buttons hits both. */
    private boolean hits(Control c, float x, float y, float slack) {
        if (c.round()) {
            float r = size(c) * slack;
            float dx = x - c.cx;
            float dy = y - c.cy;
            return dx * dx + dy * dy <= r * r;
        }
        return Math.abs(x - c.cx) <= size(c) * slack && Math.abs(y - c.cy) <= halfHeight(c) * slack;
    }

    private int controlAt(float x, float y) {
        // The menu and sticks first, then the closest button.
        for (int i = 0; i < controls.size(); i++) {
            Control c = controls.get(i);
            if (active(c) && c.kind != KIND_BUTTON && c.kind != KIND_PILL && hits(c, x, y, 1.25f)) return i;
        }
        for (int i = 0; i < controls.size(); i++) {
            Control c = controls.get(i);
            if (active(c) && (c.kind == KIND_BUTTON || c.kind == KIND_PILL) && hits(c, x, y, 1.25f)) return i;
        }
        return OWNER_GAME;
    }

    // --- touch ---

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (editing) return editTouch(event);
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int id = event.getPointerId(index);
                float x = event.getX(index);
                float y = event.getY(index);
                int owner = controlAt(x, y);
                if (owner != OWNER_GAME && controls.get(owner).kind == KIND_MENU) {
                    // The menu button stays (dimmed) while the controls are hidden.
                    listener.onPadMenu();
                    return true;
                }
                if (!shown) {
                    // The first touch after a controller was used brings the controls back and goes to the game.
                    setPadShown(true);
                    owner = OWNER_GAME;
                }
                owners.put(id, owner);
                if (owner == OWNER_GAME) {
                    listener.onGameTouch(Runner.TOUCH_DOWN, id, x, y);
                } else {
                    positions.put(id, new float[] {x, y});
                    if (controls.get(owner).kind == KIND_STICK && stickPointer < 0) stickPointer = id;
                    track();
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                boolean changed = false;
                for (int i = 0; i < event.getPointerCount(); i++) {
                    int id = event.getPointerId(i);
                    Integer owner = owners.get(id);
                    if (owner == null) continue;
                    if (owner == OWNER_GAME) {
                        listener.onGameTouch(Runner.TOUCH_MOVE, id, event.getX(i), event.getY(i));
                    } else {
                        positions.put(id, new float[] {event.getX(i), event.getY(i)});
                        changed = true;
                    }
                }
                if (changed) track();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (action == MotionEvent.ACTION_CANCEL) {
                    releaseAll();
                    return true;
                }
                int id = event.getPointerId(index);
                Integer owner = owners.get(id);
                owners.remove(id);
                positions.remove(id);
                if (owner == null) return true;
                if (owner == OWNER_GAME) {
                    listener.onGameTouch(Runner.TOUCH_UP, id, event.getX(index), event.getY(index));
                } else {
                    if (id == stickPointer) stickPointer = -1;
                    track();
                }
                return true;
            }
            default:
                return true;
        }
    }

    /** Work out what the fingers on controls hold now, and report the changes. */
    private void track() {
        updateButtons();
        int dirs = 0;
        for (int i = 0; i < owners.size(); i++) {
            int owner = owners.valueAt(i);
            if (owner == OWNER_GAME || controls.get(owner).kind != KIND_DPAD) continue;
            float[] p = positions.get(owners.keyAt(i));
            if (p != null) dirs |= dpadDirections(p[0], p[1]);
        }
        updateDpad(dirs);
        float sx = 0;
        float sy = 0;
        float[] p = stickPointer >= 0 ? positions.get(stickPointer) : null;
        if (p != null) {
            float r = size(stick);
            sx = (p[0] - stick.cx) / r;
            sy = (p[1] - stick.cy) / r;
            float len = (float) Math.sqrt(sx * sx + sy * sy);
            if (len > 1f) {
                sx /= len;
                sy /= len;
            }
        }
        updateStick(sx, sy);
    }

    /** The d-pad directions a finger at (x, y) holds: eight 45-degree sectors around a small dead centre. */
    private int dpadDirections(float x, float y) {
        float dx = x - dpad.cx;
        float dy = y - dpad.cy;
        float r = size(dpad);
        if (dx * dx + dy * dy < (0.22f * r) * (0.22f * r)) return 0;
        double angle = Math.toDegrees(Math.atan2(-dy, dx));  // 0 = right, 90 = up
        if (angle < 0) angle += 360;
        int sector = (int) Math.floor((angle + 22.5) / 45.0) % 8;
        final int up = 1;
        final int down = 2;
        final int left = 4;
        final int right = 8;
        int[] dirs = {right, right | up, up, up | left, left, left | down, down, down | right};
        return dirs[sector];
    }

    private void updateButtons() {
        boolean redraw = false;
        for (Control c : controls) {
            if (c.kind != KIND_BUTTON && c.kind != KIND_PILL) continue;
            boolean held = false;
            if (active(c)) {
                for (int i = 0; i < owners.size() && !held; i++) {
                    int owner = owners.valueAt(i);
                    if (owner == OWNER_GAME) continue;
                    int kind = controls.get(owner).kind;
                    if (kind != KIND_BUTTON && kind != KIND_PILL) continue;
                    float[] p = positions.get(owners.keyAt(i));
                    // A finger slides from button to button; between two face buttons it holds both.
                    held = p != null && hits(c, p[0], p[1], c.kind == KIND_BUTTON ? 1.25f : 1.1f);
                }
            }
            if (held != c.pressed) {
                c.pressed = held;
                redraw = true;
                if (held) feedback();
                listener.onPadButton(c.keyCode, held);
            }
        }
        if (redraw) invalidate();
    }

    private void updateDpad(int dirs) {
        if (dirs == dpadDirs) return;
        int[] codes = {KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT};
        for (int bit = 0; bit < 4; bit++) {
            boolean was = (dpadDirs & (1 << bit)) != 0;
            boolean is = (dirs & (1 << bit)) != 0;
            if (was == is) continue;
            if (is) feedback();
            listener.onPadButton(codes[bit], is);
        }
        dpadDirs = dirs;
        invalidate();
    }

    private void updateStick(float x, float y) {
        if (x == stickX && y == stickY) return;
        stickX = x;
        stickY = y;
        listener.onPadStick(x, y);
        invalidate();
    }

    private void feedback() {
        if (settings.vibrate()) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    private boolean editTouch(MotionEvent event) {
        int action = event.getActionMasked();
        float x = event.getX();
        float y = event.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            dragged = -1;
            for (int i = controls.size() - 1; i >= 0; i--) {
                Control c = controls.get(i);
                if (active(c) && hits(c, x, y, 1.1f)) {
                    dragged = i;
                    dragDx = c.cx - x;
                    dragDy = c.cy - y;
                    break;
                }
            }
            if (dragged >= 0 && controls.get(dragged).kind == KIND_MENU) {
                dragged = -1;
                listener.onPadMenu();
            }
        } else if (action == MotionEvent.ACTION_MOVE && dragged >= 0) {
            Control c = controls.get(dragged);
            c.cx = Math.max(0, Math.min(getWidth(), x + dragDx));
            c.cy = Math.max(0, Math.min(getHeight(), y + dragDy));
            invalidate();
        } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && dragged >= 0) {
            Control c = controls.get(dragged);
            savePosition(c);
            // The d-pad and the stick share a place unless moved apart.
            if (c == dpad || c == stick) {
                Control other = c == dpad ? stick : dpad;
                other.cx = c.cx;
                other.cy = c.cy;
                savePosition(other);
            }
            dragged = -1;
        }
        return true;
    }

    // --- drawing ---

    @Override
    protected void onDraw(Canvas canvas) {
        if (unit == 0) return;
        int alpha = Math.round(255 * Math.max(0.1f, Math.min(1f, settings.opacity())));
        stroke.setStrokeWidth(Math.max(2f, unit * 0.006f));
        editStroke.setStrokeWidth(Math.max(2f, unit * 0.005f));
        for (Control c : controls) {
            if (!active(c)) continue;
            if (!shown && c.kind != KIND_MENU) continue;
            int a = c.kind == KIND_MENU && !shown ? alpha / 2 : alpha;
            switch (c.kind) {
                case KIND_DPAD: drawDpad(canvas, c, a); break;
                case KIND_STICK: drawStick(canvas, c, a); break;
                case KIND_MENU: drawMenu(canvas, c, a); break;
                default: drawButton(canvas, c, a); break;
            }
            if (editing) {
                if (c.round()) {
                    canvas.drawCircle(c.cx, c.cy, size(c) * 1.1f, editStroke);
                } else {
                    rect.set(c.cx - size(c) * 1.1f, c.cy - halfHeight(c) * 1.3f, c.cx + size(c) * 1.1f,
                            c.cy + halfHeight(c) * 1.3f);
                    canvas.drawRect(rect, editStroke);
                }
            }
        }
        if (editing) {
            text.setColor(0xFFFFD54F);
            text.setTextSize(unit * 0.04f);
            canvas.drawText("Drag the controls. Tap the menu button when done.", getWidth() / 2f, getHeight() / 2f,
                    text);
        }
    }

    private void setColours(boolean pressed, int alpha) {
        fill.setColor(pressed ? 0xFFFFFFFF : 0xFF202020);
        fill.setAlpha(pressed ? alpha * 3 / 4 : alpha / 2);
        stroke.setColor(0xFFFFFFFF);
        stroke.setAlpha(alpha);
        text.setColor(pressed ? 0xFF000000 : 0xFFFFFFFF);
        text.setAlpha(alpha);
    }

    private void drawButton(Canvas canvas, Control c, int alpha) {
        setColours(c.pressed, alpha);
        float r = size(c);
        if (c.round()) {
            canvas.drawCircle(c.cx, c.cy, r, fill);
            canvas.drawCircle(c.cx, c.cy, r, stroke);
            text.setTextSize(r * 0.9f);
        } else {
            float hh = halfHeight(c);
            rect.set(c.cx - r, c.cy - hh, c.cx + r, c.cy + hh);
            canvas.drawRoundRect(rect, hh, hh, fill);
            canvas.drawRoundRect(rect, hh, hh, stroke);
            text.setTextSize(hh * (c.label.length() > 2 ? 0.8f : 1.1f));
        }
        canvas.drawText(c.label, c.cx, c.cy - (text.descent() + text.ascent()) / 2, text);
    }

    private void drawDpad(Canvas canvas, Control c, int alpha) {
        float r = size(c);
        float arm = r * 0.36f;  // half width of the cross arms
        // The cross, then each held arm lit.
        setColours(false, alpha);
        path.reset();
        path.moveTo(c.cx - arm, c.cy - r);
        path.lineTo(c.cx + arm, c.cy - r);
        path.lineTo(c.cx + arm, c.cy - arm);
        path.lineTo(c.cx + r, c.cy - arm);
        path.lineTo(c.cx + r, c.cy + arm);
        path.lineTo(c.cx + arm, c.cy + arm);
        path.lineTo(c.cx + arm, c.cy + r);
        path.lineTo(c.cx - arm, c.cy + r);
        path.lineTo(c.cx - arm, c.cy + arm);
        path.lineTo(c.cx - r, c.cy + arm);
        path.lineTo(c.cx - r, c.cy - arm);
        path.lineTo(c.cx - arm, c.cy - arm);
        path.close();
        canvas.drawPath(path, fill);
        canvas.drawPath(path, stroke);
        setColours(true, alpha);
        if ((dpadDirs & 1) != 0) canvas.drawRect(c.cx - arm, c.cy - r, c.cx + arm, c.cy - arm, fill);
        if ((dpadDirs & 2) != 0) canvas.drawRect(c.cx - arm, c.cy + arm, c.cx + arm, c.cy + r, fill);
        if ((dpadDirs & 4) != 0) canvas.drawRect(c.cx - r, c.cy - arm, c.cx - arm, c.cy + arm, fill);
        if ((dpadDirs & 8) != 0) canvas.drawRect(c.cx + arm, c.cy - arm, c.cx + r, c.cy + arm, fill);
        // Arrow heads.
        setColours(false, alpha);
        fill.setColor(0xFFFFFFFF);
        fill.setAlpha(alpha);
        float t = arm * 0.55f;
        float d = r * 0.72f;
        arrow(canvas, c.cx, c.cy - d, 0, -1, t);
        arrow(canvas, c.cx, c.cy + d, 0, 1, t);
        arrow(canvas, c.cx - d, c.cy, -1, 0, t);
        arrow(canvas, c.cx + d, c.cy, 1, 0, t);
    }

    private void arrow(Canvas canvas, float x, float y, float dx, float dy, float t) {
        path.reset();
        path.moveTo(x + dx * t, y + dy * t);
        path.lineTo(x - dx * t * 0.5f - dy * t, y - dy * t * 0.5f - dx * t);
        path.lineTo(x - dx * t * 0.5f + dy * t, y - dy * t * 0.5f + dx * t);
        path.close();
        canvas.drawPath(path, fill);
    }

    private void drawStick(Canvas canvas, Control c, int alpha) {
        float r = size(c);
        setColours(false, alpha);
        canvas.drawCircle(c.cx, c.cy, r, fill);
        canvas.drawCircle(c.cx, c.cy, r, stroke);
        setColours(stickPointer >= 0, alpha);
        float kx = c.cx + stickX * r * 0.6f;
        float ky = c.cy + stickY * r * 0.6f;
        canvas.drawCircle(kx, ky, r * 0.45f, fill);
        canvas.drawCircle(kx, ky, r * 0.45f, stroke);
    }

    private void drawMenu(Canvas canvas, Control c, int alpha) {
        setColours(false, alpha);
        float r = size(c);
        canvas.drawCircle(c.cx, c.cy, r, fill);
        canvas.drawCircle(c.cx, c.cy, r, stroke);
        fill.setColor(0xFFFFFFFF);
        fill.setAlpha(alpha);
        float bar = r * 0.5f;
        float gap = r * 0.3f;
        for (int i = -1; i <= 1; i++) {
            rect.set(c.cx - bar, c.cy + i * gap - r * 0.06f, c.cx + bar, c.cy + i * gap + r * 0.06f);
            canvas.drawRect(rect, fill);
        }
    }
}
