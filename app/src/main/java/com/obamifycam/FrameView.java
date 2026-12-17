package com.obamifycam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewOutlineProvider;

/** Shows one bitmap at the size of the view, keeping its shape. Cheap to redraw every frame. */
final class FrameView extends View {
    private Bitmap bmp;
    private final Paint paint = new Paint();
    private final RectF dst = new RectF();
    private float aspect = 1f; // width / height
    private final float radius;

    FrameView(Context c) {
        super(c);
        radius = 14 * c.getResources().getDisplayMetrics().density;
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        setClipToOutline(true);
    }

    void setAspect(float a) {
        if (Math.abs(a - aspect) > 1e-3f) { aspect = a; requestLayout(); }
    }

    void show(Bitmap b, boolean smooth) {
        bmp = b;
        paint.setFilterBitmap(smooth);
        invalidate();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = Math.round(w / aspect);
        int maxH = Math.round(w * 1.34f);
        if (h > maxH) h = maxH;
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(Color.BLACK);
        if (bmp == null) return;
        float vw = getWidth(), vh = getHeight();
        float s = Math.min(vw / bmp.getWidth(), vh / bmp.getHeight());
        float dw = bmp.getWidth() * s, dh = bmp.getHeight() * s;
        dst.set((vw - dw) / 2, (vh - dh) / 2, (vw + dw) / 2, (vh + dh) / 2);
        c.drawBitmap(bmp, null, dst, paint);
    }
}
