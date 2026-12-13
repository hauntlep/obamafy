package com.obamifycam;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {

    private static final int REQ_CAMERA = 1, REQ_PICK_PHOTO = 2, REQ_PICK_TARGET = 3;
    private static final int CANVAS = 384;          // on-screen render size in pixels
    private static final int TARGET_STORE_SIDE = 256;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ImageView display, targetThumb;
    private TextView status, resLabel, proxLabel;
    private ProgressBar progress;
    private Button btnReplay, btnSave;
    private SeekBar resBar, proxBar;

    private Bitmap target;            // square target face
    private Uri pendingCameraUri;
    private volatile int jobId = 0;
    private ValueAnimator anim;

    // last result
    private int[] resultSrc, resultAssign;
    private int resultSide;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        File f = targetFile();
        if (f.exists()) target = BitmapFactory.decodeFile(f.getAbsolutePath());
        refreshTarget();
        if (b != null && b.getString("cam") != null) pendingCameraUri = Uri.parse(b.getString("cam"));
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (pendingCameraUri != null) out.putString("cam", pendingCameraUri.toString());
    }

    // ---------- UI ----------

    private void buildUi() {
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.rgb(18, 18, 22));

        TextView title = text("Obamify Cam", 26);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(title);

        LinearLayout targetRow = new LinearLayout(this);
        targetRow.setGravity(Gravity.CENTER_VERTICAL);
        targetThumb = new ImageView(this);
        targetThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        targetThumb.setBackgroundColor(Color.DKGRAY);
        targetRow.addView(targetThumb, new LinearLayout.LayoutParams(dp(56), dp(56)));
        Button setTarget = button("Set target face", v -> pick(REQ_PICK_TARGET));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = dp(12);
        targetRow.addView(setTarget, tlp);
        root.addView(targetRow, margins(dp(12)));

        display = new ImageView(this);
        display.setBackgroundColor(Color.BLACK);
        display.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int screen = getResources().getDisplayMetrics().widthPixels - 2 * pad;
        root.addView(display, new LinearLayout.LayoutParams(screen, screen));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        root.addView(progress, margins(dp(8)));

        status = text("Pick a target face, then take a photo.", 15);
        root.addView(status);

        LinearLayout row1 = new LinearLayout(this);
        row1.addView(button("Take photo", v -> takePhoto()), weight());
        row1.addView(button("From gallery", v -> pick(REQ_PICK_PHOTO)), weight());
        root.addView(row1, margins(dp(12)));

        LinearLayout row2 = new LinearLayout(this);
        btnReplay = button("Replay", v -> playMorph());
        btnSave = button("Save", v -> saveResult());
        btnReplay.setEnabled(false);
        btnSave.setEnabled(false);
        row2.addView(btnReplay, weight());
        row2.addView(btnSave, weight());
        root.addView(row2);

        resLabel = text("", 14);
        root.addView(resLabel, margins(dp(12)));
        resBar = new SeekBar(this);
        resBar.setMax(4); // 64, 96, 128, 160, 192
        resBar.setProgress(2);
        resBar.setOnSeekBarChangeListener(simple(this::updateLabels));
        root.addView(resBar);

        proxLabel = text("", 14);
        root.addView(proxLabel);
        proxBar = new SeekBar(this);
        proxBar.setMax(49); // 1..50
        proxBar.setProgress(12); // 13 = obamify default
        proxBar.setOnSeekBarChangeListener(simple(this::updateLabels));
        root.addView(proxBar);

        TextView credit = text("Algorithm ported from github.com/Spu7Nix/obamify (MIT)", 12);
        credit.setAlpha(0.6f);
        root.addView(credit, margins(dp(16)));

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
        updateLabels();
    }

    private void updateLabels() {
        resLabel.setText("Resolution: " + side() + " × " + side() + "  (higher = sharper, slower)");
        proxLabel.setText("Proximity importance: " + prox() + "  (higher = more subtle)");
    }

    private int side() { return 64 + 32 * resBar.getProgress(); }
    private long prox() { return proxBar.getProgress() + 1; }

    private void refreshTarget() {
        targetThumb.setImageBitmap(target);
    }

    // ---------- input ----------

    private void pick(int req) {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        try { startActivityForResult(i, req); }
        catch (ActivityNotFoundException e) { toast("No gallery app found"); }
    }

    private void takePhoto() {
        if (target == null) { toast("Set a target face first"); return; }
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Images.Media.DISPLAY_NAME, "obamify_src_" + System.currentTimeMillis() + ".jpg");
        cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Obamify");
        pendingCameraUri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        if (pendingCameraUri != null) {
            i.putExtra(MediaStore.EXTRA_OUTPUT, pendingCameraUri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try { startActivityForResult(i, REQ_CAMERA); }
        catch (ActivityNotFoundException e) { toast("No camera app found"); dropCameraUri(); }
    }

    private void dropCameraUri() {
        if (pendingCameraUri != null) {
            try { getContentResolver().delete(pendingCameraUri, null, null); } catch (Exception ignored) { }
            pendingCameraUri = null;
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_CAMERA) {
            if (res != RESULT_OK) { dropCameraUri(); return; }
            Bitmap bmp = pendingCameraUri != null ? decode(pendingCameraUri) : null;
            if (bmp == null && data != null && data.getExtras() != null) {
                Object thumb = data.getExtras().get("data"); // fallback: low-res thumbnail
                if (thumb instanceof Bitmap) bmp = (Bitmap) thumb;
            }
            pendingCameraUri = null;
            if (bmp == null) { toast("Couldn't read the photo"); return; }
            startMorph(bmp);
        } else if (res == RESULT_OK && data != null && data.getData() != null) {
            Bitmap bmp = decode(data.getData());
            if (bmp == null) { toast("Couldn't open that image"); return; }
            if (req == REQ_PICK_TARGET) {
                target = FaceCrop.squareAroundFace(bmp, TARGET_STORE_SIDE);
                try (FileOutputStream os = new FileOutputStream(targetFile())) {
                    target.compress(Bitmap.CompressFormat.PNG, 100, os);
                } catch (Exception e) { toast("Couldn't store target"); }
                refreshTarget();
                status.setText("Target set. Now take a photo!");
            } else if (req == REQ_PICK_PHOTO) {
                if (target == null) { toast("Set a target face first"); return; }
                startMorph(bmp);
            }
        }
    }

    private Bitmap decode(Uri uri) {
        try {
            ImageDecoder.Source s = ImageDecoder.createSource(getContentResolver(), uri);
            return ImageDecoder.decodeBitmap(s, (decoder, info, src) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int max = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                decoder.setTargetSampleSize(Math.max(1, max / 1024));
            });
        } catch (Exception e) {
            return null;
        }
    }

    private File targetFile() { return new File(getFilesDir(), "target.png"); }

    // ---------- processing ----------

    private void startMorph(Bitmap photo) {
        if (anim != null) anim.cancel();
        final int side = side();
        final long prox = prox();
        final int myJob = ++jobId;

        Bitmap srcBmp = FaceCrop.squareAroundFace(photo, side);
        Bitmap tgtBmp = Bitmap.createScaledBitmap(target, side, side, true);
        final int[] src = new int[side * side], tgt = new int[side * side];
        srcBmp.getPixels(src, 0, side, 0, 0, side, side);
        tgtBmp.getPixels(tgt, 0, side, 0, 0, side, side);

        btnReplay.setEnabled(false);
        btnSave.setEnabled(false);
        status.setText("Obamifying…");
        progress.setProgress(0);
        showPixels(src, side);

        new Thread(() -> {
            final long t0 = SystemClock.elapsedRealtime();
            final long[] lastUi = {0};
            int[] result = Morpher.run(src, tgt, side, prox, (p, assign) -> {
                if (jobId != myJob) return false;
                long now = SystemClock.elapsedRealtime();
                if (now - lastUi[0] > 120 || p >= 1f) {
                    lastUi[0] = now;
                    final int[] img = Morpher.render(src, assign);
                    ui.post(() -> {
                        if (jobId != myJob) return;
                        progress.setProgress((int) (p * 1000));
                        showPixels(img, side);
                    });
                }
                return true;
            });
            if (result == null) return;
            final float secs = (SystemClock.elapsedRealtime() - t0) / 1000f;
            ui.post(() -> {
                if (jobId != myJob) return;
                resultSrc = src; resultAssign = result; resultSide = side;
                progress.setProgress(1000);
                status.setText(String.format("Done in %.1fs. Every pixel is from your photo.", secs));
                btnReplay.setEnabled(true);
                btnSave.setEnabled(true);
                playMorph();
            });
        }, "obamify").start();
    }

    private void showPixels(int[] px, int side) {
        Bitmap b = Bitmap.createBitmap(px, side, side, Bitmap.Config.ARGB_8888);
        BitmapDrawable d = new BitmapDrawable(getResources(), b);
        d.setFilterBitmap(false); // crisp pixels
        display.setImageDrawable(d);
    }

    // ---------- animation ----------

    private void playMorph() {
        if (resultAssign == null) return;
        if (anim != null) anim.cancel();
        final int side = resultSide, n = side * side;
        final int[] src = resultSrc, assign = resultAssign;
        final float cell = CANVAS / (float) side;
        final int block = (int) Math.ceil(cell);
        final float[] delay = new float[n];
        long r = 42;
        for (int i = 0; i < n; i++) {
            r = r * 6364136223846793005L + 1442695040888963407L;
            delay[i] = ((r >>> 40) & 0xffff) / 65535f * 0.35f;
        }
        final int[] frame = new int[CANVAS * CANVAS];
        final Bitmap bmp = Bitmap.createBitmap(CANVAS, CANVAS, Bitmap.Config.ARGB_8888);
        display.setImageBitmap(bmp);

        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(3200);
        anim.setInterpolator(new AccelerateDecelerateInterpolator());
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            java.util.Arrays.fill(frame, Color.BLACK);
            for (int i = 0; i < n; i++) {
                int s = assign[i];
                float lt = (t - delay[i]) / 0.65f;
                lt = lt < 0 ? 0 : lt > 1 ? 1 : lt;
                lt = lt * lt * (3 - 2 * lt); // smoothstep
                float x = (s % side) + ((i % side) - (s % side)) * lt;
                float y = (s / side) + ((i / side) - (s / side)) * lt;
                int px = (int) (x * cell), py = (int) (y * cell);
                int c = src[s];
                for (int yy = py; yy < py + block && yy < CANVAS; yy++) {
                    int row = yy * CANVAS;
                    for (int xx = px; xx < px + block && xx < CANVAS; xx++) frame[row + xx] = c;
                }
            }
            bmp.setPixels(frame, 0, CANVAS, 0, 0, CANVAS, CANVAS);
            display.invalidate();
        });
        anim.start();
    }

    // ---------- saving ----------

    private void saveResult() {
        if (resultAssign == null) return;
        int side = resultSide, scale = Math.max(1, 768 / side);
        Bitmap small = Bitmap.createBitmap(Morpher.render(resultSrc, resultAssign), side, side, Bitmap.Config.ARGB_8888);
        Bitmap big = Bitmap.createScaledBitmap(small, side * scale, side * scale, false);
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Images.Media.DISPLAY_NAME, "obamified_" + System.currentTimeMillis() + ".png");
        cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Obamify");
        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) { toast("Save failed"); return; }
        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
            big.compress(Bitmap.CompressFormat.PNG, 100, os);
            toast("Saved to Pictures/Obamify");
        } catch (Exception e) {
            toast("Save failed");
        }
    }

    // ---------- helpers ----------

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.WHITE);
        return t;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private LinearLayout.LayoutParams margins(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = top;
        return lp;
    }

    private SeekBar.OnSeekBarChangeListener simple(Runnable r) {
        return new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean u) { r.run(); }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        };
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
