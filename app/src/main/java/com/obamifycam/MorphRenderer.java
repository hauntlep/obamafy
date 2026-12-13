package com.obamifycam;

/** Draws frames of the morph animation. Pure Java so it can be tested off-device. */
public final class MorphRenderer {

    public static final String[] STYLES = {
            "Smooth", "Scatter", "Wave", "Swirl", "Explode", "Bounce", "Rain"
    };
    public static final String[] MODES = {
            "Photo → Face", "Face → Photo", "Boomerang"
    };

    /** Animation settings shared by preview and GIF export. */
    public static final class Settings {
        public int style = 1;          // index into STYLES
        public int mode = 2;           // index into MODES
        public float morphSec = 3f;    // duration of one morph
        public float holdSec = 1f;     // pause at each end

        public float cycleSec() {
            return mode == 2 ? 2 * (holdSec + morphSec) : 2 * holdSec + morphSec;
        }

        /** Morph progress (0 = photo, 1 = face) at a time within one cycle. */
        public float progressAt(float time) {
            float c = cycleSec();
            time = ((time % c) + c) % c;
            float t;
            if (time < holdSec) t = 0;
            else if (time < holdSec + morphSec) t = (time - holdSec) / morphSec;
            else if (mode != 2 || time < 2 * holdSec + morphSec) t = 1;
            else t = 1 - (time - 2 * holdSec - morphSec) / morphSec;
            return mode == 1 ? 1 - t : t;
        }
    }

    private final int side, n;
    private final int[] src, assign;
    private final float[] r1, r2, px, py;

    public MorphRenderer(int side, int[] src, int[] assign) {
        this.side = side;
        this.n = side * side;
        this.src = src;
        this.assign = assign;
        r1 = new float[n];
        r2 = new float[n];
        px = new float[n];
        py = new float[n];
        long r = 42;
        for (int i = 0; i < n; i++) {
            r = r * 6364136223846793005L + 1442695040888963407L;
            r1[i] = ((r >>> 40) & 0xffff) / 65535f;
            r = r * 6364136223846793005L + 1442695040888963407L;
            r2[i] = ((r >>> 40) & 0xffff) / 65535f;
        }
    }

    public int side() { return side; }

    private static float clamp01(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }
    private static float smooth(float v) { v = clamp01(v); return v * v * (3 - 2 * v); }
    private static float cubicInOut(float v) {
        v = clamp01(v);
        return v < 0.5f ? 4 * v * v * v : 1 - (float) Math.pow(-2 * v + 2, 3) / 2;
    }

    /** Fills px/py with each pixel's position (in source-pixel units) at progress t. */
    private void positions(float t, int style) {
        final float c = (side - 1) / 2f;
        final float maxR = (float) Math.sqrt(2) * c + 1;
        for (int i = 0; i < n; i++) {
            int s = assign[i];
            float sx = s % side, sy = s / side;
            float tx = i % side, ty = i / side;
            float lt, x, y;
            switch (style) {
                case 0: // Smooth: everything together
                    lt = cubicInOut(t);
                    x = sx + (tx - sx) * lt; y = sy + (ty - sy) * lt;
                    break;
                case 2: { // Wave: diagonal sweep
                    float d = 0.45f * (tx + ty) / (2f * side);
                    lt = smooth((t - d) / 0.55f);
                    x = sx + (tx - sx) * lt; y = sy + (ty - sy) * lt;
                    break;
                }
                case 3: { // Swirl around the centre
                    lt = smooth((t - r1[i] * 0.15f) / 0.85f);
                    float lx = sx + (tx - sx) * lt - c, ly = sy + (ty - sy) * lt - c;
                    float dist = (float) Math.sqrt(lx * lx + ly * ly) / maxR;
                    float ang = (float) (Math.PI * 1.6 * Math.sin(Math.PI * lt) * (1.1f - 0.7f * dist));
                    float cs = (float) Math.cos(ang), sn = (float) Math.sin(ang);
                    x = c + lx * cs - ly * sn; y = c + lx * sn + ly * cs;
                    break;
                }
                case 4: { // Explode outwards, then gather
                    lt = smooth((t - r1[i] * 0.2f) / 0.8f);
                    float bump = (float) Math.sin(Math.PI * lt);
                    float lx = sx + (tx - sx) * lt, ly = sy + (ty - sy) * lt;
                    float a = r2[i] * 6.2831855f;
                    float burst = side * (0.25f + 0.55f * r1[i]) * bump;
                    x = lx + (lx - c) * 0.9f * bump + (float) Math.cos(a) * burst;
                    y = ly + (ly - c) * 0.9f * bump + (float) Math.sin(a) * burst;
                    break;
                }
                case 5: { // Bounce: overshoot and settle
                    float v = clamp01((t - r1[i] * 0.3f) / 0.7f) - 1;
                    lt = 1 + 2.70158f * v * v * v + 1.70158f * v * v;
                    x = sx + (tx - sx) * lt; y = sy + (ty - sy) * lt;
                    break;
                }
                case 6: { // Rain: slide sideways, then fall into place
                    float d = 0.35f * (1 - ty / side) + 0.1f * r1[i];
                    float v = clamp01((t - d) / 0.55f);
                    float hx = smooth(v * 1.6f);
                    float vy = v * v;
                    x = sx + (tx - sx) * hx; y = sy + (ty - sy) * vy;
                    break;
                }
                default: // 1, Scatter: random start times
                    lt = smooth((t - r1[i] * 0.4f) / 0.6f);
                    x = sx + (tx - sx) * lt; y = sy + (ty - sy) * lt;
            }
            px[i] = x; py[i] = y;
        }
    }

    /** Renders an ARGB frame of size*size pixels. */
    public void renderArgb(float t, int style, int[] frame, int size, int bg) {
        positions(t, style);
        java.util.Arrays.fill(frame, 0, size * size, bg);
        float cell = size / (float) side;
        int block = (int) Math.ceil(cell);
        for (int i = 0; i < n; i++) fill(frame, size, px[i] * cell, py[i] * cell, block, src[assign[i]]);
    }

    /** Renders a palette-indexed frame; srcIndex[k] is the palette index of source pixel k. */
    public void renderIndexed(float t, int style, byte[] frame, int size, byte[] srcIndex, byte bg) {
        positions(t, style);
        java.util.Arrays.fill(frame, 0, size * size, bg);
        float cell = size / (float) side;
        int block = (int) Math.ceil(cell);
        for (int i = 0; i < n; i++) {
            int x0 = Math.round(px[i] * cell), y0 = Math.round(py[i] * cell);
            byte c = srcIndex[assign[i]];
            int x1 = Math.min(size, x0 + block), y1 = Math.min(size, y0 + block);
            for (int y = Math.max(0, y0); y < y1; y++) {
                int row = y * size;
                for (int x = Math.max(0, x0); x < x1; x++) frame[row + x] = c;
            }
        }
    }

    private static void fill(int[] frame, int size, float fx, float fy, int block, int color) {
        int x0 = Math.round(fx), y0 = Math.round(fy);
        int x1 = Math.min(size, x0 + block), y1 = Math.min(size, y0 + block);
        for (int y = Math.max(0, y0); y < y1; y++) {
            int row = y * size;
            for (int x = Math.max(0, x0); x < x1; x++) frame[row + x] = color;
        }
    }
}
