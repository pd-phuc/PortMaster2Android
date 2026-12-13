package dev.pm2a.input;

/**
 * Where the game's picture sits in the game view, normalized, so the touch mapping (TouchControls, TouchInput.layout) and the drawn picture agree. Fit keeps
 * the picture's aspect at the largest size that fits; Stretch fills the view; Picture size (SIZE_MIN..100 %) shrinks either about its own aspect; the result
 * sits at (px, py) of the free space (0 left / top, 0.5 centred, 1 right / bottom).
 */
public final class PictureFit {
    private PictureFit() {}

    public static final int SIZE_MIN = 50, SIZE_MAX = 100, SIZE_STEP = 5;

    /** A stored or typed size as the host reads it: 0 or above 100 = 100 (unset), below SIZE_MIN = SIZE_MIN */
    static int size(int pct) { return pct <= 0 || pct > SIZE_MAX ? SIZE_MAX : Math.max(SIZE_MIN, pct); }

    /** The panel's slider (0..steps()) and the size it stands for, in SIZE_STEP % steps from SIZE_MIN */
    static int steps() { return (SIZE_MAX - SIZE_MIN) / SIZE_STEP; }
    static int sizeOfStep(int step) { return size(SIZE_MIN + Math.max(0, Math.min(steps(), step)) * SIZE_STEP); }
    static int stepOfSize(int pct) { return Math.round((size(pct) - SIZE_MIN) / (float) SIZE_STEP); }

    /** {x, y, w, h} of the picture in a w x h view, normalized to it */
    static float[] rect(int w, int h, float px, float py, boolean stretch, int sizePct) { return rect(w, h, px, py, stretch, sizePct, 16f / 9f); }

    /** The same for a picture shown at aspect (width / height): 16:9 as the game draws it */
    static float[] rect(int w, int h, float px, float py, boolean stretch, int sizePct, float aspect) {
        float pw = 1, ph = 1;
        if (!(aspect > 0)) aspect = 16f / 9f;
        if (!stretch && w > 0 && h > 0) { if (w > h * aspect) pw = h * aspect / w; else ph = w / aspect / h; }
        float s = size(sizePct) / 100f;
        pw *= s; ph *= s;
        px = Math.max(0, Math.min(1, px)); py = Math.max(0, Math.min(1, py));
        return new float[] {(1 - pw) * px, (1 - ph) * py, pw, ph};
    }
}
