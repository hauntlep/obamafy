package com.obamifycam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Animated GIF writer with one global palette.
 *
 * Palette index 0 is the background, 1..254 are colours, 255 is transparent.
 * Frames after the first store only the rectangle that changed, with unchanged
 * pixels transparent, and are never cleared between frames ("do not dispose"),
 * so files are smaller and nothing flashes between frames. Every frame of the
 * morph uses colours from the photo only, so one palette fits all frames and
 * no colour ever changes from frame to frame.
 */
public final class GifEncoder {

    public static final int TRANSPARENT = 255;
    public static final int MAX_COLORS = 254;

    private final OutputStream out;
    private final int w, h;

    public GifEncoder(OutputStream out, int w, int h, int[] palette256) throws IOException {
        this.out = out;
        this.w = w;
        this.h = h;
        out.write(new byte[]{'G', 'I', 'F', '8', '9', 'a'});
        le16(w); le16(h);
        out.write(0xF7);          // global colour table, 8 bits, 256 entries
        out.write(0);             // background index
        out.write(0);             // aspect
        for (int i = 0; i < 256; i++) {
            int c = i < palette256.length ? palette256[i] : 0;
            out.write((c >> 16) & 0xff); out.write((c >> 8) & 0xff); out.write(c & 0xff);
        }
        // loop forever
        out.write(new byte[]{0x21, (byte) 0xFF, 0x0B,
                'N', 'E', 'T', 'S', 'C', 'A', 'P', 'E', '2', '.', '0', 3, 1, 0, 0, 0});
    }

    /** One compressed frame, ready to write. */
    public static final class Frame {
        int x, y, w, h, delay;
        boolean transparent;
        byte[] data; // LZW min code size, sub-blocks, terminator
    }

    /** Writes a full, opaque frame. */
    public void addFrame(byte[] indices, int delayCentis) throws IOException {
        addFrame(encode(indices, null, w, h, delayCentis));
    }

    public void addFrame(Frame f) throws IOException {
        out.write(0x21); out.write(0xF9); out.write(4);
        out.write((1 << 2) | (f.transparent ? 1 : 0)); // disposal: do not dispose
        le16(Math.max(2, f.delay));
        out.write(f.transparent ? TRANSPARENT : 0);
        out.write(0);
        out.write(0x2C);
        le16(f.x); le16(f.y); le16(f.w); le16(f.h);
        out.write(0);
        out.write(f.data);
    }

    public void finish() throws IOException {
        out.write(0x3B);
        out.flush();
    }

    private void le16(int v) throws IOException { out.write(v & 0xff); out.write((v >> 8) & 0xff); }

    /**
     * Compresses a W x H frame. With prev set, only the changed rectangle is kept and
     * pixels equal to prev become transparent. Thread-safe.
     */
    public static Frame encode(byte[] cur, byte[] prev, int W, int H, int delay) {
        Frame f = new Frame();
        f.delay = delay;
        if (prev == null) {
            f.x = 0; f.y = 0; f.w = W; f.h = H;
            f.data = lzw(cur, W * H);
            return f;
        }
        int minX = W, minY = H, maxX = -1, maxY = -1;
        for (int y = 0; y < H; y++) {
            int row = y * W;
            int first = -1, last = -1;
            for (int x = 0; x < W; x++) {
                if (cur[row + x] != prev[row + x]) { first = x; break; }
            }
            if (first < 0) continue;
            for (int x = W - 1; x >= first; x--) {
                if (cur[row + x] != prev[row + x]) { last = x; break; }
            }
            if (first < minX) minX = first;
            if (last > maxX) maxX = last;
            if (y < minY) minY = y;
            maxY = y;
        }
        f.transparent = true;
        if (maxX < 0) { // nothing changed: one transparent pixel
            f.x = 0; f.y = 0; f.w = 1; f.h = 1;
            f.data = lzw(new byte[]{(byte) TRANSPARENT}, 1);
            return f;
        }
        int fw = maxX - minX + 1, fh = maxY - minY + 1;
        byte[] sub = new byte[fw * fh];
        for (int y = 0; y < fh; y++) {
            int s = (minY + y) * W + minX, d = y * fw;
            for (int x = 0; x < fw; x++) {
                byte c = cur[s + x];
                sub[d + x] = c == prev[s + x] ? (byte) TRANSPARENT : c;
            }
        }
        f.x = minX; f.y = minY; f.w = fw; f.h = fh;
        f.data = lzw(sub, fw * fh);
        return f;
    }

    // ---- LZW ----
    private static final int HSIZE = 16411; // prime, > 4096 * 4

    private static byte[] lzw(byte[] px, int len) {
        return new Lzw().run(px, len);
    }

    private static final class Lzw {
        final int[] hKeys = new int[HSIZE];
        final short[] hVals = new short[HSIZE];
        final byte[] block = new byte[255];
        final ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 14);
        int blockLen, bitBuf, bitCount;

        byte[] run(byte[] px, int len) {
            final int clear = 256, eoi = 257;
            int codeSize = 9, next = 258;
            java.util.Arrays.fill(hKeys, -1);
            out.write(8); // LZW minimum code size
            emit(clear, codeSize);
            int prefix = px[0] & 0xff;
            for (int i = 1; i < len; i++) {
                int c = px[i] & 0xff;
                int key = (prefix << 8) | c;
                int hIdx = (key * 31 + c) % HSIZE;
                if (hIdx < 0) hIdx += HSIZE;
                int found = -1;
                while (hKeys[hIdx] != -1) {
                    if (hKeys[hIdx] == key) { found = hVals[hIdx]; break; }
                    if (++hIdx == HSIZE) hIdx = 0;
                }
                if (found >= 0) { prefix = found; continue; }

                emit(prefix, codeSize);
                if (next == 4096) {
                    emit(clear, codeSize);
                    java.util.Arrays.fill(hKeys, -1);
                    codeSize = 9; next = 258;
                } else {
                    if (next >= (1 << codeSize)) codeSize++;
                    hKeys[hIdx] = key;
                    hVals[hIdx] = (short) next++;
                }
                prefix = c;
            }
            emit(prefix, codeSize);
            emit(eoi, codeSize);
            if (bitCount > 0) putByte(bitBuf & 0xff);
            if (blockLen > 0) { out.write(blockLen); out.write(block, 0, blockLen); }
            out.write(0); // block terminator
            return out.toByteArray();
        }

        void emit(int code, int size) {
            bitBuf |= code << bitCount;
            bitCount += size;
            while (bitCount >= 8) {
                putByte(bitBuf & 0xff);
                bitBuf >>>= 8;
                bitCount -= 8;
            }
        }

        void putByte(int b) {
            block[blockLen++] = (byte) b;
            if (blockLen == 255) { out.write(255); out.write(block, 0, 255); blockLen = 0; }
        }
    }

    // ---- palette ----

    /**
     * Median-cut palette of up to 254 colours; index 0 is the background, 255 stays free for
     * transparency. Fills srcIndex (if not null) with each pixel's palette index.
     */
    public static int[] buildPalette(int[] pixels, int bg, byte[] srcIndex) {
        int n = pixels.length;
        int[] idx = new int[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        int[][] boxes = new int[MAX_COLORS][]; // {start, end}
        int boxCount = 1;
        boxes[0] = new int[]{0, n};
        while (boxCount < MAX_COLORS) {
            int best = -1, bestRange = 0, bestCh = 0;
            for (int b = 0; b < boxCount; b++) {
                int s = boxes[b][0], e = boxes[b][1];
                if (e - s < 2) continue;
                for (int ch = 0; ch < 3; ch++) {
                    int lo = 255, hi = 0, sh = 16 - 8 * ch;
                    for (int k = s; k < e; k++) {
                        int v = (pixels[idx[k]] >> sh) & 0xff;
                        if (v < lo) lo = v;
                        if (v > hi) hi = v;
                    }
                    if (hi - lo > bestRange) { bestRange = hi - lo; best = b; bestCh = ch; }
                }
            }
            if (best < 0) break;
            int s = boxes[best][0], e = boxes[best][1], sh = 16 - 8 * bestCh;
            sortByChannel(pixels, idx, s, e, sh);
            int mid = (s + e) / 2;
            boxes[best] = new int[]{s, mid};
            boxes[boxCount++] = new int[]{mid, e};
        }
        int[] pal = new int[256];
        pal[0] = bg;
        for (int b = 0; b < boxCount; b++) {
            long r = 0, g = 0, bl = 0;
            int s = boxes[b][0], e = boxes[b][1];
            for (int k = s; k < e; k++) {
                int p = pixels[idx[k]];
                r += (p >> 16) & 0xff; g += (p >> 8) & 0xff; bl += p & 0xff;
            }
            int cnt = Math.max(1, e - s);
            pal[b + 1] = 0xff000000 | (int) (r / cnt) << 16 | (int) (g / cnt) << 8 | (int) (bl / cnt);
            if (srcIndex != null) for (int k = s; k < e; k++) srcIndex[idx[k]] = (byte) (b + 1);
        }
        for (int i = boxCount + 1; i < 256; i++) pal[i] = pal[1]; // unused entries
        return pal;
    }

    /** Palette for a large image, built from an even sample of at most 65536 of its pixels. */
    public static int[] buildPaletteSampled(int[] pixels, int bg) {
        int n = pixels.length, step = Math.max(1, n / 65536);
        int[] sample = new int[(n + step - 1) / step];
        for (int i = 0, k = 0; i < n && k < sample.length; i += step) sample[k++] = pixels[i];
        return buildPalette(sample, bg, null);
    }

    /**
     * Maps an image to palette indices 1..254 with Floyd-Steinberg dithering. The result is
     * fixed per pixel, so tiles that move keep their exact pattern and never shimmer.
     */
    public static byte[] quantize(int[] argb, int W, int H, int[] pal, boolean dither) {
        final int colors = MAX_COLORS; // unused entries repeat pal[1], so ties go to the real one
        final int[] lut = new int[1 << 18]; // 6 bits per channel -> palette index + 1
        byte[] out = new byte[W * H];
        int[] err = dither ? new int[(W + 2) * 3 * 2] : null; // two rows of r,g,b error
        for (int y = 0; y < H; y++) {
            int cur = (y & 1) * (W + 2) * 3, nxt = ((y + 1) & 1) * (W + 2) * 3;
            if (dither) java.util.Arrays.fill(err, nxt, nxt + (W + 2) * 3, 0);
            for (int x = 0; x < W; x++) {
                int p = argb[y * W + x];
                int r = (p >> 16) & 0xff, g = (p >> 8) & 0xff, b = p & 0xff;
                if (dither) {
                    int e = cur + (x + 1) * 3;
                    r = clamp(r + err[e] / 16); g = clamp(g + err[e + 1] / 16); b = clamp(b + err[e + 2] / 16);
                }
                int key = (r >> 2) << 12 | (g >> 2) << 6 | (b >> 2);
                int k = lut[key];
                if (k == 0) {
                    k = nearest(pal, colors, (r & ~3) | 2, (g & ~3) | 2, (b & ~3) | 2) + 1;
                    lut[key] = k;
                }
                int pi = k - 1;
                out[y * W + x] = (byte) pi;
                if (dither) {
                    int c = pal[pi];
                    int er = r - ((c >> 16) & 0xff), eg = g - ((c >> 8) & 0xff), eb = b - (c & 0xff);
                    int e = cur + (x + 2) * 3;          // right
                    err[e] += er * 7; err[e + 1] += eg * 7; err[e + 2] += eb * 7;
                    e = nxt + x * 3;                    // below left
                    err[e] += er * 3; err[e + 1] += eg * 3; err[e + 2] += eb * 3;
                    e = nxt + (x + 1) * 3;              // below
                    err[e] += er * 5; err[e + 1] += eg * 5; err[e + 2] += eb * 5;
                    e = nxt + (x + 2) * 3;              // below right
                    err[e] += er; err[e + 1] += eg; err[e + 2] += eb;
                }
            }
            if (dither) java.util.Arrays.fill(err, cur, cur + (W + 2) * 3, 0);
        }
        return out;
    }

    private static int clamp(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

    /** Index (1..colors) of the closest palette colour. */
    private static int nearest(int[] pal, int colors, int r, int g, int b) {
        int best = 1, bestD = Integer.MAX_VALUE;
        for (int i = 1; i <= colors; i++) {
            int c = pal[i];
            int dr = ((c >> 16) & 0xff) - r, dg = ((c >> 8) & 0xff) - g, db = (c & 0xff) - b;
            int d = 2 * dr * dr + 4 * dg * dg + 3 * db * db;
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    private static void sortByChannel(int[] pixels, int[] idx, int s, int e, int sh) {
        int[] counts = new int[257];
        for (int k = s; k < e; k++) counts[((pixels[idx[k]] >> sh) & 0xff) + 1]++;
        for (int i = 1; i < 257; i++) counts[i] += counts[i - 1];
        int[] tmp = new int[e - s];
        for (int k = s; k < e; k++) tmp[counts[(pixels[idx[k]] >> sh) & 0xff]++] = idx[k];
        System.arraycopy(tmp, 0, idx, s, e - s);
    }
}
