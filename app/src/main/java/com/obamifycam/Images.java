package com.obamifycam;

import android.graphics.Bitmap;
import android.graphics.Rect;

/** Bitmap helpers. */
final class Images {
    private Images() {}

    /**
     * Crops and resizes with good quality: big reductions are done in halving steps, so
     * every source pixel counts and small pictures don't sparkle.
     */
    static Bitmap scale(Bitmap in, Rect crop, int w, int h) {
        w = Math.max(1, w);
        h = Math.max(1, h);
        Bitmap cur = (crop.left == 0 && crop.top == 0 && crop.width() == in.getWidth() && crop.height() == in.getHeight())
                ? in : Bitmap.createBitmap(in, crop.left, crop.top, crop.width(), crop.height());
        while (cur.getWidth() >= w * 2 && cur.getHeight() >= h * 2) {
            Bitmap half = Bitmap.createScaledBitmap(cur, cur.getWidth() / 2, cur.getHeight() / 2, true);
            if (cur != in) cur.recycle();
            cur = half;
        }
        if (cur.getWidth() == w && cur.getHeight() == h) return cur == in ? cur.copy(Bitmap.Config.ARGB_8888, false) : cur;
        Bitmap out = Bitmap.createScaledBitmap(cur, w, h, true);
        if (cur != in && cur != out) cur.recycle();
        return out;
    }

    static int[] pixels(Bitmap b) {
        int[] px = new int[b.getWidth() * b.getHeight()];
        b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
        return px;
    }

    /** Fits w x h (aspect kept) inside a box whose long edge is longEdge. */
    static int[] fit(int w, int h, int longEdge) {
        if (w >= h) return new int[]{longEdge, Math.max(1, Math.round(longEdge * h / (float) w))};
        return new int[]{Math.max(1, Math.round(longEdge * w / (float) h)), longEdge};
    }
}
