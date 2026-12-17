package com.obamifycam;

/**
 * Draws frames of the morph animation. Pure Java so it can be tested off-device.
 *
 * The morph works on a small grid (gw x gh cells). Each cell is drawn as a tile
 * taken from a {@link Texture}: either a flat colour (pixel-art look) or the
 * matching patch of the full-resolution photo (native-resolution look).
 * Small gaps that open up between moving tiles are filled from their
 * neighbours, so frames never flash black specks.
 *
 * Thread-safe: every render call uses its own {@link Scratch}.
 */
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

        public Settings copy() {
            Settings s = new Settings();
            s.style = style; s.mode = mode; s.morphSec = morphSec; s.holdSec = holdSec;
            return s;
        }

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

    /**
     * What each grid cell looks like at a given output size. Cell (cx, cy) covers
     * texture pixels [ex[cx], ex[cx+1]) x [ey[cy], ey[cy+1]).
     * Exactly one of argb / index is set. If cellArgb / cellIndex is set, every
     * tile is a flat colour and drawing is a fast fill.
     */
    public static final class Texture {
        public final int w, h;
        public final int[] ex, ey;
        public int[] argb;          // w*h, or null
        public byte[] index;        // w*h palette indices (1..254), or null
        public int[] cellArgb;      // per source cell, for flat tiles
        public byte[] cellIndex;    // per source cell, for flat tiles

        Texture(int gw, int gh, int w, int h) {
            this.w = w; this.h = h;
            ex = edges(gw, w);
            ey = edges(gh, h);
        }
    }

    /** Per-thread working memory. */
    public final class Scratch {
        final float[] x = new float[n], y = new float[n];
    }

    /** Value in an output buffer meaning "no tile here yet". */
    private static final int EMPTY_ARGB = 0;
    private static final byte EMPTY_INDEX = 0;

    private final int gw, gh, n;
    private final int[] assign;
    private final float[] r1, r2;

    public MorphRenderer(int gw, int gh, int[] assign) {
        this.gw = gw;
        this.gh = gh;
        this.n = gw * gh;
        this.assign = assign;
        r1 = new float[n];
        r2 = new float[n];
        long r = 42;
        for (int i = 0; i < n; i++) {
            r = r * 6364136223846793005L + 1442695040888963407L;
            r1[i] = ((r >>> 40) & 0xffff) / 65535f;
            r = r * 6364136223846793005L + 1442695040888963407L;
            r2[i] = ((r >>> 40) & 0xffff) / 65535f;
        }
    }

    public int gridW() { return gw; }
    public int gridH() { return gh; }
    public Scratch newScratch() { return new Scratch(); }

    static int[] edges(int cells, int size) {
        int[] e = new int[cells + 1];
        for (int i = 0; i <= cells; i++) e[i] = (int) Math.round((double) i * size / cells);
        return e;
    }

    // ---------- textures ----------

    /** Flat-colour tiles (pixel-art look) from the grid's own pixels. */
    public Texture flatTexture(int[] gridPixels, int outW, int outH) {
        Texture t = new Texture(gw, gh, outW, outH);
        t.cellArgb = gridPixels;
        return t;
    }

    /** Flat-colour tiles using palette indices (for GIF). */
    public Texture flatIndexTexture(byte[] gridIndex, int outW, int outH) {
        Texture t = new Texture(gw, gh, outW, outH);
        t.cellIndex = gridIndex;
        return t;
    }

    /** Photo tiles: photo is the photo crop scaled to outW x outH (ARGB). */
    public Texture photoTexture(int[] photo, int outW, int outH) {
        Texture t = new Texture(gw, gh, outW, outH);
        for (int i = 0; i < outW * outH; i++) photo[i] |= 0xff000000; // 0 means "empty"
        t.argb = photo;
        return t;
    }

    /** Photo tiles as palette indices (for GIF). */
    public Texture photoIndexTexture(byte[] photoIndex, int outW, int outH) {
        Texture t = new Texture(gw, gh, outW, outH);
        t.index = photoIndex;
        return t;
    }

    // ---------- animation ----------

    private static float clamp01(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }
    private static float smooth(float v) { v = clamp01(v); return v * v * (3 - 2 * v); }
    private static float cubicInOut(float v) {
        v = clamp01(v);
        if (v < 0.5f) return 4 * v * v * v;
        float u = -2 * v + 2;
        return 1 - u * u * u / 2;
    }

    /** Fills s.x/s.y with each target cell's position (in cell units) at progress t. */
    private void positions(float t, int style, Scratch s) {
        final float cx = (gw - 1) / 2f, cy = (gh - 1) / 2f;
        final float maxR = (float) Math.sqrt(cx * cx + cy * cy) + 1;
        final float side = (float) Math.sqrt((double) gw * gh);
        final float[] ox = s.x, oy = s.y;
        // Fast exits: nothing is moving.
        if (t <= 0f || t >= 1f) {
            boolean start = t <= 0f;
            for (int i = 0; i < n; i++) {
                int p = start ? assign[i] : i;
                ox[i] = p % gw; oy[i] = p / gw;
            }
            return;
        }
        for (int i = 0; i < n; i++) {
            int a = assign[i];
            float sx = a % gw, sy = a / gw;
            float tx = i % gw, ty = i / gw;
            float lt, x, y;
            switch (style) {
                case 0: // Smooth: everything together
                    lt = cubicInOut(t);
                    x = sx + (tx - sx) * lt; y = sy + (ty - sy) * lt;
                    break;
                case 2: { // Wave: diagonal sweep
                    float d = 0.45f * (tx / gw + ty / gh) / 2f;
                    lt = smooth((t - d) / 0.55f);
                    x = sx + (tx - sx) * lt; y = sy + (ty - sy) * lt;
                    break;
                }
                case 3: { // Swirl around the centre
                    lt = smooth((t - r1[i] * 0.15f) / 0.85f);
                    float lx = sx + (tx - sx) * lt - cx, ly = sy + (ty - sy) * lt - cy;
                    float dist = (float) Math.sqrt(lx * lx + ly * ly) / maxR;
                    float ang = (float) (Math.PI * 1.6 * Math.sin(Math.PI * lt) * (1.1f - 0.7f * dist));
                    float cs = (float) Math.cos(ang), sn = (float) Math.sin(ang);
                    x = cx + lx * cs - ly * sn; y = cy + lx * sn + ly * cs;
                    break;
                }
                case 4: { // Explode outwards, then gather
                    lt = smooth((t - r1[i] * 0.2f) / 0.8f);
                    float bump = (float) Math.sin(Math.PI * lt);
                    float lx = sx + (tx - sx) * lt, ly = sy + (ty - sy) * lt;
                    float ang = r2[i] * 6.2831855f;
                    float burst = side * (0.25f + 0.55f * r1[i]) * bump;
                    x = lx + (lx - cx) * 0.9f * bump + (float) Math.cos(ang) * burst;
                    y = ly + (ly - cy) * 0.9f * bump + (float) Math.sin(ang) * burst;
                    break;
                }
                case 5: { // Bounce: overshoot and settle
                    float v = clamp01((t - r1[i] * 0.3f) / 0.7f) - 1;
                    lt = 1 + 2.70158f * v * v * v + 1.70158f * v * v;
                    x = sx + (tx - sx) * lt; y = sy + (ty - sy) * lt;
                    break;
                }
                case 6: { // Rain: slide sideways, then fall into place
                    float d = 0.35f * (1 - ty / gh) + 0.1f * r1[i];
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
            ox[i] = x; oy[i] = y;
        }
    }

    /**
     * Largest gap (in output pixels) that gets filled from neighbouring tiles. Explode keeps
     * its open space; the other styles never show background through the picture.
     */
    private static int maxGap(Texture tex, int gw, int gh, int style) {
        float cell = Math.max(tex.w / (float) gw, tex.h / (float) gh);
        return Math.max(2, (int) Math.ceil(cell * (style == 4 ? 2 : 10)));
    }

    /** Renders an ARGB frame of tex.w x tex.h pixels. */
    public void renderArgb(float t, int style, Texture tex, int[] frame, int bg, Scratch s) {
        positions(t, style, s);
        final int W = tex.w, H = tex.h;
        java.util.Arrays.fill(frame, 0, W * H, EMPTY_ARGB);
        final float cw = W / (float) gw, ch = H / (float) gh;
        final float[] xs = s.x, ys = s.y;
        final int[] ex = tex.ex, ey = tex.ey;
        for (int i = 0; i < n; i++) {
            int x0 = Math.round(xs[i] * cw), x1 = Math.round((xs[i] + 1) * cw);
            int y0 = Math.round(ys[i] * ch), y1 = Math.round((ys[i] + 1) * ch);
            if (x1 <= 0 || y1 <= 0 || x0 >= W || y0 >= H || x1 <= x0 || y1 <= y0) continue;
            int src = assign[i];
            int cxs = src % gw, cys = src / gw;
            int dx0 = Math.max(0, x0), dx1 = Math.min(W, x1), dy0 = Math.max(0, y0), dy1 = Math.min(H, y1);
            if (tex.cellArgb != null) {
                int c = tex.cellArgb[src] | 0xff000000;
                for (int y = dy0; y < dy1; y++) {
                    java.util.Arrays.fill(frame, y * W + dx0, y * W + dx1, c);
                }
            } else {
                int tx0 = ex[cxs], tw = ex[cxs + 1] - tx0, ty0 = ey[cys], th = ey[cys + 1] - ty0;
                int dw = x1 - x0, dh = y1 - y0;
                int[] tp = tex.argb;
                for (int y = dy0; y < dy1; y++) {
                    int sy = ty0 + (y - y0) * th / dh;
                    int srow = sy * W, drow = y * W;
                    if (dw == tw) {
                        System.arraycopy(tp, srow + tx0 + (dx0 - x0), frame, drow + dx0, dx1 - dx0);
                    } else {
                        for (int x = dx0; x < dx1; x++) frame[drow + x] = tp[srow + tx0 + (x - x0) * tw / dw] | 0xff000000;
                    }
                }
            }
        }
        if (t > 0f && t < 1f) fillGapsArgb(frame, W, H, maxGap(tex, gw, gh, style));
        for (int i = 0, len = W * H; i < len; i++) if (frame[i] == EMPTY_ARGB) frame[i] = bg;
    }

    /** Renders a palette-indexed frame of tex.w x tex.h. Index 0 is the background. */
    public void renderIndexed(float t, int style, Texture tex, byte[] frame, Scratch s) {
        positions(t, style, s);
        final int W = tex.w, H = tex.h;
        java.util.Arrays.fill(frame, 0, W * H, EMPTY_INDEX);
        final float cw = W / (float) gw, ch = H / (float) gh;
        final float[] xs = s.x, ys = s.y;
        final int[] ex = tex.ex, ey = tex.ey;
        for (int i = 0; i < n; i++) {
            int x0 = Math.round(xs[i] * cw), x1 = Math.round((xs[i] + 1) * cw);
            int y0 = Math.round(ys[i] * ch), y1 = Math.round((ys[i] + 1) * ch);
            if (x1 <= 0 || y1 <= 0 || x0 >= W || y0 >= H || x1 <= x0 || y1 <= y0) continue;
            int src = assign[i];
            int cxs = src % gw, cys = src / gw;
            int dx0 = Math.max(0, x0), dx1 = Math.min(W, x1), dy0 = Math.max(0, y0), dy1 = Math.min(H, y1);
            if (tex.cellIndex != null) {
                byte c = tex.cellIndex[src];
                for (int y = dy0; y < dy1; y++) {
                    java.util.Arrays.fill(frame, y * W + dx0, y * W + dx1, c);
                }
            } else {
                int tx0 = ex[cxs], tw = ex[cxs + 1] - tx0, ty0 = ey[cys], th = ey[cys + 1] - ty0;
                int dw = x1 - x0, dh = y1 - y0;
                byte[] tp = tex.index;
                for (int y = dy0; y < dy1; y++) {
                    int sy = ty0 + (y - y0) * th / dh;
                    int srow = sy * W, drow = y * W;
                    if (dw == tw) {
                        System.arraycopy(tp, srow + tx0 + (dx0 - x0), frame, drow + dx0, dx1 - dx0);
                    } else {
                        for (int x = dx0; x < dx1; x++) frame[drow + x] = tp[srow + tx0 + (x - x0) * tw / dw];
                    }
                }
            }
        }
        if (t > 0f && t < 1f) fillGapsIndex(frame, W, H, maxGap(tex, gw, gh, style));
        // Remaining empty pixels are background, which is index 0 already.
    }

    // ---------- gap filling ----------
    // A run of empty pixels no longer than maxGap is filled half from the pixel
    // before it and half from the pixel after it, first along rows, then columns.
    // Larger empty areas (e.g. while exploding) stay background.

    private static void fillGapsArgb(int[] f, int W, int H, int maxGap) {
        for (int y = 0; y < H; y++) fillLineArgb(f, y * W, 1, W, maxGap);
        for (int x = 0; x < W; x++) fillLineArgb(f, x, W, H, maxGap);
    }

    private static void fillLineArgb(int[] f, int start, int step, int len, int maxGap) {
        int i = 0;
        while (i < len) {
            if (f[start + i * step] != EMPTY_ARGB) { i++; continue; }
            int j = i;
            while (j < len && f[start + j * step] == EMPTY_ARGB) j++;
            int run = j - i;
            if (run <= maxGap) {
                boolean hasL = i > 0, hasR = j < len;
                if (hasL || hasR) {
                    int cl = hasL ? f[start + (i - 1) * step] : f[start + j * step];
                    int cr = hasR ? f[start + j * step] : cl;
                    int mid = i + (run + 1) / 2;
                    for (int k = i; k < j; k++) f[start + k * step] = k < mid ? cl : cr;
                }
            }
            i = j;
        }
    }

    private static void fillGapsIndex(byte[] f, int W, int H, int maxGap) {
        for (int y = 0; y < H; y++) fillLineIndex(f, y * W, 1, W, maxGap);
        for (int x = 0; x < W; x++) fillLineIndex(f, x, W, H, maxGap);
    }

    private static void fillLineIndex(byte[] f, int start, int step, int len, int maxGap) {
        int i = 0;
        while (i < len) {
            if (f[start + i * step] != EMPTY_INDEX) { i++; continue; }
            int j = i;
            while (j < len && f[start + j * step] == EMPTY_INDEX) j++;
            int run = j - i;
            if (run <= maxGap) {
                boolean hasL = i > 0, hasR = j < len;
                if (hasL || hasR) {
                    byte cl = hasL ? f[start + (i - 1) * step] : f[start + j * step];
                    byte cr = hasR ? f[start + j * step] : cl;
                    int mid = i + (run + 1) / 2;
                    for (int k = i; k < j; k++) f[start + k * step] = k < mid ? cl : cr;
                }
            }
            i = j;
        }
    }
}
