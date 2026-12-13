// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.godot;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import dev.pm2a.input.TouchInput;

/**
 * The touches the on-screen controller passes on (those on no control), turned back into Android touch events for
 * Godot's view. The controller's view sits over Godot's and takes every touch, so a multi-finger gesture on the game
 * is rebuilt here: one MotionEvent per change, holding every finger still down, as Android itself would send it.
 */
final class GameTouches {
    private static final int MAX = 16;
    private final int[] ids = new int[MAX];
    private final float[] xs = new float[MAX], ys = new float[MAX];
    private int count;
    private long downTime;

    /** One change from TouchInput.Listener.onGameTouch, in the view's pixels (the controller covers the same area). */
    void on(View view, int action, int pointerId, float x, float y) {
        int i = indexOf(pointerId);
        switch (action) {
            case TouchInput.TOUCH_DOWN:
                if (i >= 0 || count == MAX) return;
                if (count == 0) downTime = SystemClock.uptimeMillis();
                ids[count] = pointerId;
                xs[count] = x;
                ys[count] = y;
                count++;
                send(view, count == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN, count - 1);
                break;
            case TouchInput.TOUCH_MOVE:
                if (i < 0) return;
                xs[i] = x;
                ys[i] = y;
                send(view, MotionEvent.ACTION_MOVE, 0);
                break;
            case TouchInput.TOUCH_UP:
                if (i < 0) return;
                xs[i] = x;
                ys[i] = y;
                send(view, count == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP, i);
                System.arraycopy(ids, i + 1, ids, i, count - i - 1);
                System.arraycopy(xs, i + 1, xs, i, count - i - 1);
                System.arraycopy(ys, i + 1, ys, i, count - i - 1);
                count--;
                break;
            default:
                break;
        }
    }

    private int indexOf(int pointerId) {
        for (int i = 0; i < count; i++) if (ids[i] == pointerId) return i;
        return -1;
    }

    private void send(View view, int action, int index) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        for (int k = 0; k < count; k++) {
            props[k] = new MotionEvent.PointerProperties();
            props[k].id = ids[k];
            props[k].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[k] = new MotionEvent.PointerCoords();
            coords[k].x = xs[k];
            coords[k].y = ys[k];
            coords[k].pressure = 1f;
            coords[k].size = 1f;
        }
        int full = action | (index << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        MotionEvent e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), full, count, props, coords, 0, 0,
                1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        view.dispatchTouchEvent(e);
        e.recycle();
    }
}
