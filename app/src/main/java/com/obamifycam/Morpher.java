package com.obamifycam;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Java port of the "genetic" pixel-swap algorithm from obamify
 * (https://github.com/Spu7Nix/obamify, MIT licence, (c) 2025 Spu7Nix).
 *
 * Every pixel of the source image is kept, only moved. Random pairs of
 * positions are proposed for a swap; a swap is kept when it lowers the
 * total cost of "colour difference to the target pixel + distance moved".
 * The search radius shrinks by 1% per generation until almost nothing moves.
 *
 * The grid can be any w x h. Each generation is split into bands that are
 * processed on all CPU cores at once; a swap never crosses a band, and the
 * bands change direction and position every generation, so pixels can still
 * travel anywhere over a few generations.
 */
public final class Morpher {

    public interface Listener {
        /**
         * @param assignments assignments[targetPos] = source pixel index. Only valid during the
         *                    call: copy it if you need it later.
         * @return false to cancel.
         */
        boolean onGeneration(float progress, int[] assignments);
    }

    private static final int SWAPS_PER_GENERATION_PER_PIXEL = 128;
    private static final long COLOR_WEIGHT = 255; // uniform weights, as obamify uses for custom targets
    private static final int MIN_BAND = 8;

    private Morpher() {}

    /** Square grid, all cores. */
    public static int[] run(int[] src, int[] tgt, int side, long proximityImportance, Listener l) {
        return run(src, tgt, side, side, proximityImportance, 0, l);
    }

    /**
     * @param src     w*h ARGB pixels of the photo
     * @param tgt     w*h ARGB pixels of the target face
     * @param threads number of threads, 0 = all cores
     * @return assignments (target position -> source pixel index), or null if cancelled
     */
    public static int[] run(int[] src, int[] tgt, int w, int h, long prox, int threads, Listener l) {
        final int n = w * h;
        final int[] at = new int[n];      // source pixel index currently at each position
        final long[] cost = new long[n];  // current cost at each position
        final int[] sxy = new int[n];     // original position of source pixel: x << 16 | y
        final int[] srgb = new int[n], trgb = new int[n];
        for (int i = 0; i < n; i++) {
            at[i] = i;
            sxy[i] = (i % w) << 16 | (i / w);
            srgb[i] = src[i] & 0xffffff;
            trgb[i] = tgt[i] & 0xffffff;
        }
        final Ctx c = new Ctx(w, h, prox, at, cost, sxy, srgb, trgb);
        for (int i = 0; i < n; i++) cost[i] = c.heuristic(i, i % w, i / w, trgb[i]);

        if (threads <= 0) threads = Runtime.getRuntime().availableProcessors();
        threads = Math.max(1, Math.min(threads, 8));
        ExecutorService pool = threads > 1 ? Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "morph");
            t.setDaemon(true);
            return t;
        }) : null;
        try {
            final long swapsPerGen = (long) SWAPS_PER_GENERATION_PER_PIXEL * n;
            final int big = Math.max(w, h);
            int maxDist = big;
            final long seed = 0x9E3779B97F4A7C15L ^ 12345L;
            for (int gen = 0; ; gen++) {
                boolean rows = (gen & 1) == 0;           // bands of rows, or of columns
                int len = rows ? h : w;
                int bands = pool == null ? 1 : Math.max(1, Math.min(threads, len / MIN_BAND));
                List<int[]> parts = new ArrayList<>();
                if (bands == 1) {
                    parts.add(new int[]{0, len});
                } else {
                    int bandLen = (len + bands - 1) / bands;
                    int off = (int) ((mix(seed + gen) >>> 33) % bandLen);
                    int lo = 0;
                    for (int cut = off; cut < len; cut += bandLen) {
                        if (cut > lo) { parts.add(new int[]{lo, cut}); lo = cut; }
                    }
                    parts.add(new int[]{lo, len});
                }
                final int md = maxDist;
                int swaps = 0;
                final long genSeed = seed ^ (gen * 0x632BE59BD9B4E019L);
                if (pool == null || parts.size() == 1) {
                    int[] p = parts.get(0);
                    swaps = c.band(rows, p[0], p[1], swapsPerGen, md, mix(genSeed));
                } else {
                    List<Callable<Integer>> jobs = new ArrayList<>();
                    for (int b = 0; b < parts.size(); b++) {
                        final int[] p = parts.get(b);
                        final long count = swapsPerGen * (p[1] - p[0]) / len;
                        final long bandSeed = mix(genSeed ^ (b * 0x9E3779B97F4A7C15L));
                        final boolean fr = rows;
                        jobs.add(() -> c.band(fr, p[0], p[1], count, md, bandSeed));
                    }
                    for (Future<Integer> f : pool.invokeAll(jobs)) swaps += f.get();
                }

                boolean done = maxDist < 4 && swaps < 10;
                if (l != null && !l.onGeneration(done ? 1f : 1f - maxDist / (float) big, at)) {
                    return null;
                }
                if (done) return at;
                maxDist = Math.max(2, (int) (maxDist * 0.99f));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.util.concurrent.ExecutionException e) {
            throw new RuntimeException(e.getCause());
        } finally {
            if (pool != null) pool.shutdownNow();
        }
    }

    /** Total cost of a set of assignments (lower is better). For tests. */
    public static long totalCost(int[] src, int[] tgt, int w, int h, long prox, int[] assign) {
        long sum = 0;
        for (int i = 0; i < w * h; i++) {
            int s = assign[i];
            long dx = s % w - i % w, dy = s / w - i / w;
            int a = src[s], b = tgt[i];
            long dr = ((a >> 16) & 0xff) - ((b >> 16) & 0xff);
            long dg = ((a >> 8) & 0xff) - ((b >> 8) & 0xff);
            long db = (a & 0xff) - (b & 0xff);
            long sp = (dx * dx + dy * dy) * prox;
            sum += (dr * dr + dg * dg + db * db) * COLOR_WEIGHT + sp * sp;
        }
        return sum;
    }

    private static long mix(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static final class Ctx {
        final int w, h;
        final long prox;
        final int[] at;
        final long[] cost;
        final int[] sxy, srgb, trgb;

        Ctx(int w, int h, long prox, int[] at, long[] cost, int[] sxy, int[] srgb, int[] trgb) {
            this.w = w; this.h = h; this.prox = prox; this.at = at; this.cost = cost;
            this.sxy = sxy; this.srgb = srgb; this.trgb = trgb;
        }

        /** Cost of source pixel s sitting at (x, y), where the target colour is t. */
        long heuristic(int s, int x, int y, int t) {
            int xy = sxy[s];
            long dx = (xy >>> 16) - x, dy = (xy & 0xffff) - y;
            long sp = (dx * dx + dy * dy) * prox;
            int a = srgb[s];
            int dr = (a >>> 16) - (t >>> 16);
            int dg = ((a >> 8) & 0xff) - ((t >> 8) & 0xff);
            int db = (a & 0xff) - (t & 0xff);
            return (long) (dr * dr + dg * dg + db * db) * COLOR_WEIGHT + sp * sp;
        }

        /** Runs `count` swap proposals inside one band. Touches only positions in the band. */
        int band(boolean rows, int lo, int hi, long count, int maxDist, long rng) {
            final int w = this.w;
            final int[] at = this.at;
            final long[] cost = this.cost;
            final int[] trgb = this.trgb;
            final int span = 2 * maxDist + 1;
            final int xLo = rows ? 0 : lo, xHi = rows ? w - 1 : hi - 1;
            final int yLo = rows ? lo : 0, yHi = rows ? hi - 1 : this.h - 1;
            final long bw = xHi - xLo + 1, bh = yHi - yLo + 1;
            if (rng == 0) rng = 1;
            int swaps = 0;
            for (long k = 0; k < count; k++) {
                rng ^= rng << 13; rng ^= rng >>> 7; rng ^= rng << 17;
                long r1 = rng;
                rng ^= rng << 13; rng ^= rng >>> 7; rng ^= rng << 17;
                long r2 = rng;
                int ax = xLo + (int) (((r1 >>> 32) * bw) >>> 32);
                int ay = yLo + (int) (((r1 & 0xffffffffL) * bh) >>> 32);
                int bx = ax + (int) (((r2 >>> 32) * span) >>> 32) - maxDist;
                int by = ay + (int) (((r2 & 0xffffffffL) * span) >>> 32) - maxDist;
                if (bx < xLo) bx = xLo; else if (bx > xHi) bx = xHi;
                if (by < yLo) by = yLo; else if (by > yHi) by = yHi;
                int apos = ay * w + ax, bpos = by * w + bx;
                if (apos == bpos) continue;

                int pa = at[apos], pb = at[bpos];
                long aOnB = heuristic(pa, bx, by, trgb[bpos]);
                long bOnA = heuristic(pb, ax, ay, trgb[apos]);
                if ((cost[apos] - bOnA) + (cost[bpos] - aOnB) > 0) {
                    at[apos] = pb; at[bpos] = pa;
                    cost[apos] = bOnA; cost[bpos] = aOnB;
                    swaps++;
                }
            }
            return swaps;
        }
    }

    /** Builds the rearranged image for a set of assignments. */
    public static int[] render(int[] src, int[] assignments) {
        int[] out = new int[assignments.length];
        render(src, assignments, out);
        return out;
    }

    /** Fills out with the rearranged image (no allocation). */
    public static void render(int[] src, int[] assignments, int[] out) {
        for (int i = 0; i < assignments.length; i++) out[i] = src[assignments[i]];
    }
}
