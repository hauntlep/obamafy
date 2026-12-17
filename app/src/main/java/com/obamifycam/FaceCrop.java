package com.obamifycam;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.Rect;
import android.media.FaceDetector;

/** Finds crops: a square around the largest face so eyes line up, or the whole picture. */
final class FaceCrop {
    private FaceCrop() {}

    /** Square around the largest face, in the bitmap's own pixels; centre square if no face. */
    static Rect faceSquare(Bitmap in) {
        int w = in.getWidth(), h = in.getHeight();
        try {
            // FaceDetector wants RGB_565 with even width; detect on a small copy.
            float scale = Math.min(1f, 480f / Math.max(w, h));
            int dw = Math.max(2, ((int) (w * scale)) & ~1), dh = Math.max(2, (int) (h * scale));
            Bitmap small = Bitmap.createBitmap(dw, dh, Bitmap.Config.RGB_565);
            Bitmap scaled = Images.scale(in, new Rect(0, 0, w, h), dw, dh);
            new Canvas(small).drawBitmap(scaled, 0, 0, null);
            FaceDetector.Face[] faces = new FaceDetector.Face[4];
            int found = new FaceDetector(dw, dh, faces.length).findFaces(small, faces);
            FaceDetector.Face best = null;
            for (int i = 0; i < found; i++) {
                if (best == null || faces[i].eyesDistance() > best.eyesDistance()) best = faces[i];
            }
            if (best != null && best.confidence() > 0.3f) {
                PointF mid = new PointF();
                best.getMidPoint(mid);
                float sx = w / (float) dw, sy = h / (float) dh;
                float eyes = best.eyesDistance() * sx;
                float cx = mid.x * sx, cy = mid.y * sy + eyes * 0.35f;
                int sideLen = (int) Math.min(Math.min(w, h), eyes * 4.2f);
                int left = clamp((int) (cx - sideLen / 2f), 0, w - sideLen);
                int top = clamp((int) (cy - sideLen / 2f), 0, h - sideLen);
                return new Rect(left, top, left + sideLen, top + sideLen);
            }
        } catch (Throwable ignored) { }
        int s = Math.min(w, h);
        int left = (w - s) / 2, top = (h - s) / 2;
        return new Rect(left, top, left + s, top + s);
    }

    /** Largest rectangle with the given aspect (w / h) in the centre of a w x h picture. */
    static Rect cover(int w, int h, float aspect) {
        int cw = w, ch = h;
        if (w / (float) h > aspect) cw = Math.max(1, Math.round(h * aspect));
        else ch = Math.max(1, Math.round(w / aspect));
        int left = (w - cw) / 2, top = (h - ch) / 2;
        return new Rect(left, top, left + cw, top + ch);
    }

    static Bitmap squareAroundFace(Bitmap in, int outSide) {
        Rect crop = faceSquare(in);
        Bitmap out = Bitmap.createBitmap(outSide, outSide, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        new Canvas(out).drawBitmap(Images.scale(in, crop, Math.min(crop.width(), outSide * 2),
                Math.min(crop.height(), outSide * 2)), null, new Rect(0, 0, outSide, outSide), p);
        return out;
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
