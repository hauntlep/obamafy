package com.obamifycam;

/**
 * Java port of the "genetic" pixel-swap algorithm from obamify
 * (https://github.com/Spu7Nix/obamify, MIT licence, (c) 2025 Spu7Nix).
 *
 * Every pixel of the source image is kept, only moved. Random pairs of
 * positions are proposed for a swap; a swap is kept when it lowers the
 * total cost of "colour difference to the target pixel + distance moved".
 * The search radius shrinks by 1% per generation until almost nothing moves.
 */
public final class Morpher {

    public interface Listener {
        /** @return false to cancel. assignments[targetPos] = source pixel index. */
        boolean onGeneration(float progress, int[] assignments);
    }

    private static final int SWAPS_PER_GENERATION_PER_PIXEL = 128;
    private static final long COLOR_WEIGHT = 255; // uniform weights, as obamify uses for custom targets

    private Morpher() {}

    private static long heuristic(int ax, int ay, int bx, int by,
                                  int ca, int cb, long prox) {
        long dx = ax - bx, dy = ay - by;
        long spatial = dx * dx + dy * dy;
        long dr = ((ca >> 16) & 0xff) - ((cb >> 16) & 0xff);
        long dg = ((ca >> 8) & 0xff) - ((cb >> 8) & 0xff);
        long db = (ca & 0xff) - (cb & 0xff);
        long color = dr * dr + dg * dg + db * db;
        long s = spatial * prox;
        return color * COLOR_WEIGHT + s * s;
    }

    /**
     * @param src  side*side ARGB pixels of the photo
     * @param tgt  side*side ARGB pixels of the target face
     * @return assignments (target position -> source pixel index), or null if cancelled
     */
    public static int[] run(int[] src, int[] tgt, int side, long proximityImportance, Listener l) {
        final int n = side * side;
        final int[] at = new int[n];      // source pixel index currently at each position
        final long[] h = new long[n];     // current cost at each position
        for (int i = 0; i < n; i++) {
            at[i] = i;
            int x = i % side, y = i / side;
            h[i] = heuristic(x, y, x, y, src[i], tgt[i], proximityImportance);
        }

        long rng = 0x9E3779B97F4A7C15L ^ 12345L;
        final long swapsPerGen = (long) SWAPS_PER_GENERATION_PER_PIXEL * n;
        int maxDist = side;

        while (true) {
            int swaps = 0;
            final int span = 2 * maxDist + 1;
            for (long k = 0; k < swapsPerGen; k++) {
                rng ^= rng << 13; rng ^= rng >>> 7; rng ^= rng << 17;
                int apos = (int) ((rng >>> 33) % n);
                rng ^= rng << 13; rng ^= rng >>> 7; rng ^= rng << 17;
                int offx = (int) ((rng >>> 33) % span) - maxDist;
                int offy = (int) ((rng & 0x7fffffffL) % span) - maxDist;

                int ax = apos % side, ay = apos / side;
                int bx = ax + offx; if (bx < 0) bx = 0; else if (bx >= side) bx = side - 1;
                int by = ay + offy; if (by < 0) by = 0; else if (by >= side) by = side - 1;
                int bpos = by * side + bx;

                int pa = at[apos], pb = at[bpos];
                long aOnB = heuristic(pa % side, pa / side, bx, by, src[pa], tgt[bpos], proximityImportance);
                long bOnA = heuristic(pb % side, pb / side, ax, ay, src[pb], tgt[apos], proximityImportance);

                if ((h[apos] - bOnA) + (h[bpos] - aOnB) > 0) {
                    at[apos] = pb; at[bpos] = pa;
                    h[apos] = bOnA; h[bpos] = aOnB;
                    swaps++;
                }
            }

            boolean done = maxDist < 4 && swaps < 10;
            if (l != null && !l.onGeneration(done ? 1f : 1f - maxDist / (float) side, at.clone())) {
                return null;
            }
            if (done) return at;
            maxDist = Math.max(2, (int) (maxDist * 0.99f));
        }
    }

    /** Builds the rearranged image for a set of assignments. */
    public static int[] render(int[] src, int[] assignments) {
        int[] out = new int[assignments.length];
        for (int i = 0; i < assignments.length; i++) out[i] = src[assignments[i]];
        return out;
    }
}
