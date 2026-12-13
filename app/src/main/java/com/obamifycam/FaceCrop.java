package com.obamifycam;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.Rect;
import android.media.FaceDetector;

/** Crops a square around the largest face so eyes line up between photo and target. */
final class FaceCrop {
    private FaceCrop() {}

    static Bitmap squareAroundFace(Bitmap in, int outSide) {
        int w = in.getWidth(), h = in.getHeight();
        Rect crop = null;
        try {
            // FaceDetector wants RGB_565 with even width; detect on a small copy.
            float scale = Math.min(1f, 480f / Math.max(w, h));
            int dw = Math.max(2, ((int) (w * scale)) & ~1), dh = Math.max(2, (int) (h * scale));
            Bitmap small = Bitmap.createBitmap(dw, dh, Bitmap.Config.RGB_565);
            new Canvas(small).drawBitmap(Bitmap.createScaledBitmap(in, dw, dh, true), 0, 0, null);
            FaceDetector.Face[] faces = new FaceDetector.Face[4];
            int found = new FaceDetector(dw, dh, faces.length).findFaces(small, faces);
            FaceDetector.Face best = null;
            for (int i = 0; i < found; i++) {
                if (best == null || faces[i].eyesDistance() > best.eyesDistance()) best = faces[i];
            }
            if (best != null && best.confidence() > 0.3f) {
                PointF mid = new PointF();
                best.getMidPoint(mid);
                float eyes = best.eyesDistance() / scale;
                float cx = mid.x / scale, cy = mid.y / scale + eyes * 0.35f;
                int sideLen = (int) Math.min(Math.min(w, h), eyes * 4.2f);
                int left = clamp((int) (cx - sideLen / 2f), 0, w - sideLen);
                int top = clamp((int) (cy - sideLen / 2f), 0, h - sideLen);
                crop = new Rect(left, top, left + sideLen, top + sideLen);
            }
        } catch (Throwable ignored) { }

        if (crop == null) {
            int s = Math.min(w, h);
            int left = (w - s) / 2, top = (h - s) / 2;
            crop = new Rect(left, top, left + s, top + s);
        }
        Bitmap out = Bitmap.createBitmap(outSide, outSide, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        new Canvas(out).drawBitmap(in, crop, new Rect(0, 0, outSide, outSide), p);
        return out;
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
