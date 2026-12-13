package com.obamifycam;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Minimal animated GIF writer with one global 256-colour palette.
 * Every frame of the morph uses only the photo's own pixels plus the background,
 * so one palette built from the photo fits all frames.
 */
public final class GifEncoder {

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

    public void addFrame(byte[] indices, int delayCentis) throws IOException {
        out.write(new byte[]{0x21, (byte) 0xF9, 4, 0});
        le16(Math.max(2, delayCentis));
        out.write(0); out.write(0);
        out.write(0x2C);
        le16(0); le16(0); le16(w); le16(h);
        out.write(0);
        out.write(8); // LZW minimum code size
        lzw(indices, w * h);
    }

    public void finish() throws IOException {
        out.write(0x3B);
        out.flush();
    }

    private void le16(int v) throws IOException { out.write(v & 0xff); out.write((v >> 8) & 0xff); }

    // ---- LZW ----
    private static final int HSIZE = 16411; // prime, > 4096 * 4
    private final int[] hKeys = new int[HSIZE];
    private final short[] hVals = new short[HSIZE];
    private final byte[] block = new byte[255];
    private int blockLen, bitBuf, bitCount;

    private void lzw(byte[] px, int len) throws IOException {
        final int clear = 256, eoi = 257;
        int codeSize = 9, next = 258;
        java.util.Arrays.fill(hKeys, -1);
        blockLen = 0; bitBuf = 0; bitCount = 0;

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
    }

    private void emit(int code, int size) throws IOException {
        bitBuf |= code << bitCount;
        bitCount += size;
        while (bitCount >= 8) {
            putByte(bitBuf & 0xff);
            bitBuf >>>= 8;
            bitCount -= 8;
        }
    }

    private void putByte(int b) throws IOException {
        block[blockLen++] = (byte) b;
        if (blockLen == 255) { out.write(255); out.write(block, 0, 255); blockLen = 0; }
    }

    // ---- palette ----

    /**
     * Median-cut palette of up to 255 colours from the photo; index 0 is the background.
     * @return palette (256 entries) and fills srcIndex with each source pixel's palette index.
     */
    public static int[] buildPalette(int[] pixels, int bg, byte[] srcIndex) {
        int n = pixels.length;
        int[] idx = new int[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        int[][] boxes = new int[255][]; // {start, end}
        int boxCount = 1;
        boxes[0] = new int[]{0, n};
        while (boxCount < 255) {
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
            for (int k = s; k < e; k++) srcIndex[idx[k]] = (byte) (b + 1);
        }
        return pal;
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
