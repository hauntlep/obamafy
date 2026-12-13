package com.obamifycam;

import android.animation.TimeAnimator;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Typeface;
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
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {

    private static final int REQ_CAMERA = 1, REQ_PICK_PHOTO = 2, REQ_PICK_TARGET = 3;
    private static final int CANVAS = 384;          // preview render size in pixels
    private static final int TARGET_STORE_SIDE = 256;
    private static final int[] GIF_SIZES = {256, 384, 512, 640};
    private static final int[] GIF_FPS = {10, 15, 20, 25, 30};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ImageView display, targetThumb;
    private TextView status, resLabel, proxLabel, speedLabel, holdLabel, gifInfo;
    private ProgressBar progress;
    private Button btnPlay, btnSave, btnGif, btnShare;
    private SeekBar resBar, proxBar, speedBar, holdBar, scrubBar;
    private Spinner styleSpin, modeSpin, sizeSpin, fpsSpin;
    private final View[] needsResult = new View[5];

    private Bitmap target;
    private Uri pendingCameraUri, lastGif;
    private volatile int jobId = 0;
    private volatile boolean exporting = false;

    // last result
    private int[] resultSrc, resultAssign;
    private int resultSide;
    private MorphRenderer renderer;

    // preview player
    private final MorphRenderer.Settings settings = new MorphRenderer.Settings();
    private TimeAnimator player;
    private float playhead = 0f;          // seconds within the cycle
    private int[] frame;
    private Bitmap frameBmp;
    private boolean scrubbing = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        File f = targetFile();
        if (f.exists()) target = BitmapFactory.decodeFile(f.getAbsolutePath());
        targetThumb.setImageBitmap(target);
        if (b != null && b.getString("cam") != null) pendingCameraUri = Uri.parse(b.getString("cam"));
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (pendingCameraUri != null) out.putString("cam", pendingCameraUri.toString());
    }

    @Override
    protected void onPause() {
        super.onPause();
        pausePlayer();
    }

    // ---------- UI ----------

    private void buildUi() {
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.rgb(18, 18, 22));

        TextView title = text("Obamify Cam", 26);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        root.addView(title);

        LinearLayout targetRow = new LinearLayout(this);
        targetRow.setGravity(Gravity.CENTER_VERTICAL);
        targetThumb = new ImageView(this);
        targetThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        targetThumb.setBackgroundColor(Color.DKGRAY);
        targetRow.addView(targetThumb, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = dp(12);
        targetRow.addView(button("Set target face", v -> pick(REQ_PICK_TARGET)), tlp);
        root.addView(targetRow, margins(dp(12)));

        LinearLayout row1 = new LinearLayout(this);
        row1.addView(button("Take photo", v -> takePhoto()), weight());
        row1.addView(button("From gallery", v -> pick(REQ_PICK_PHOTO)), weight());
        root.addView(row1, margins(dp(8)));

        // --- preview ---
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

        LinearLayout playRow = new LinearLayout(this);
        playRow.setGravity(Gravity.CENTER_VERTICAL);
        btnPlay = button("▶", v -> { if (player != null && player.isStarted()) pausePlayer(); else startPlayer(); });
        playRow.addView(btnPlay, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        scrubBar = new SeekBar(this);
        scrubBar.setMax(1000);
        scrubBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) { playhead = p / 1000f * settings.cycleSec(); drawFrame(); }
            }
            public void onStartTrackingTouch(SeekBar s) { scrubbing = true; }
            public void onStopTrackingTouch(SeekBar s) { scrubbing = false; }
        });
        playRow.addView(scrubBar, weight());
        root.addView(playRow, margins(dp(4)));
        needsResult[0] = btnPlay;
        needsResult[1] = scrubBar;

        // --- animation settings ---
        root.addView(header("Animation"));
        root.addView(text("Style", 14));
        styleSpin = spinner(MorphRenderer.STYLES, settings.style);
        root.addView(styleSpin);
        root.addView(text("Direction", 14), margins(dp(8)));
        modeSpin = spinner(MorphRenderer.MODES, settings.mode);
        root.addView(modeSpin);

        speedLabel = text("", 14);
        root.addView(speedLabel, margins(dp(8)));
        speedBar = new SeekBar(this);
        speedBar.setMax(30);            // 0.5 s .. 8 s in 0.25 s steps
        speedBar.setProgress(10);       // 3 s
        speedBar.setOnSeekBarChangeListener(simple(this::onAnimSettingsChanged));
        root.addView(speedBar);

        holdLabel = text("", 14);
        root.addView(holdLabel);
        holdBar = new SeekBar(this);
        holdBar.setMax(12);             // 0 .. 3 s in 0.25 s steps
        holdBar.setProgress(4);         // 1 s
        holdBar.setOnSeekBarChangeListener(simple(this::onAnimSettingsChanged));
        root.addView(holdBar);

        // --- gif ---
        root.addView(header("GIF export"));
        LinearLayout gifRow = new LinearLayout(this);
        LinearLayout sizeCol = new LinearLayout(this);
        sizeCol.setOrientation(LinearLayout.VERTICAL);
        sizeCol.addView(text("Size", 14));
        String[] sizes = new String[GIF_SIZES.length];
        for (int i = 0; i < sizes.length; i++) sizes[i] = GIF_SIZES[i] + " px";
        sizeSpin = spinner(sizes, 1);
        sizeCol.addView(sizeSpin);
        gifRow.addView(sizeCol, weight());
        LinearLayout fpsCol = new LinearLayout(this);
        fpsCol.setOrientation(LinearLayout.VERTICAL);
        fpsCol.addView(text("Frame rate", 14));
        String[] fps = new String[GIF_FPS.length];
        for (int i = 0; i < fps.length; i++) fps[i] = GIF_FPS[i] + " fps";
        fpsSpin = spinner(fps, 1);
        fpsCol.addView(fpsSpin);
        gifRow.addView(fpsCol, weight());
        root.addView(gifRow);
        gifInfo = text("", 13);
        gifInfo.setAlpha(0.7f);
        root.addView(gifInfo, margins(dp(4)));

        LinearLayout gifBtns = new LinearLayout(this);
        btnGif = button("Export GIF", v -> exportGif());
        btnShare = button("Share GIF", v -> shareGif());
        btnShare.setEnabled(false);
        gifBtns.addView(btnGif, weight());
        gifBtns.addView(btnShare, weight());
        root.addView(gifBtns, margins(dp(4)));
        btnSave = button("Save final image (PNG)", v -> savePng());
        root.addView(btnSave);
        needsResult[2] = btnGif;
        needsResult[3] = btnSave;
        needsResult[4] = scrubBar;

        // --- generation ---
        root.addView(header("Obamify settings (apply to next photo)"));
        resLabel = text("", 14);
        root.addView(resLabel);
        resBar = new SeekBar(this);
        resBar.setMax(4); // 64, 96, 128, 160, 192
        resBar.setProgress(2);
        resBar.setOnSeekBarChangeListener(simple(this::updateLabels));
        root.addView(resBar);
        proxLabel = text("", 14);
        root.addView(proxLabel);
        proxBar = new SeekBar(this);
        proxBar.setMax(49);
        proxBar.setProgress(12); // 13 = obamify default
        proxBar.setOnSeekBarChangeListener(simple(this::updateLabels));
        root.addView(proxBar);

        TextView credit = text("Algorithm ported from github.com/Spu7Nix/obamify (MIT)", 12);
        credit.setAlpha(0.6f);
        root.addView(credit, margins(dp(16)));

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
        setResultControls(false);
        onAnimSettingsChanged();
    }

    private void onAnimSettingsChanged() {
        if (speedBar == null || holdBar == null || styleSpin == null || modeSpin == null) return;
        float oldCycle = settings.cycleSec();
        float frac = oldCycle > 0 ? playhead / oldCycle : 0;
        settings.style = styleSpin.getSelectedItemPosition();
        settings.mode = modeSpin.getSelectedItemPosition();
        settings.morphSec = 0.5f + speedBar.getProgress() * 0.25f;
        settings.holdSec = holdBar.getProgress() * 0.25f;
        playhead = frac * settings.cycleSec();
        updateLabels();
        if (renderer != null && (player == null || !player.isStarted())) drawFrame();
    }

    private void updateLabels() {
        if (resLabel == null || speedLabel == null || gifInfo == null || proxLabel == null) return;
        resLabel.setText("Resolution: " + side() + " × " + side() + "  (higher = sharper, slower)");
        proxLabel.setText("Proximity importance: " + prox() + "  (higher = more subtle)");
        speedLabel.setText(String.format("Morph duration: %.2f s", settings.morphSec));
        holdLabel.setText(String.format("Pause at ends: %.2f s", settings.holdSec));
        if (sizeSpin != null && fpsSpin != null) {
            int fps = GIF_FPS[fpsSpin.getSelectedItemPosition()];
            gifInfo.setText(String.format("GIF length %.1f s, %d frames, loops forever",
                    settings.cycleSec(), Math.round(settings.cycleSec() * fps)));
        }
    }

    private void setResultControls(boolean on) {
        for (View v : needsResult) if (v != null) v.setEnabled(on);
    }

    private int side() { return 64 + 32 * resBar.getProgress(); }
    private long prox() { return proxBar.getProgress() + 1; }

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
                Object thumb = data.getExtras().get("data");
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
                targetThumb.setImageBitmap(target);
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
        pausePlayer();
        final int side = side();
        final long prox = prox();
        final int myJob = ++jobId;

        Bitmap srcBmp = FaceCrop.squareAroundFace(photo, side);
        Bitmap tgtBmp = Bitmap.createScaledBitmap(target, side, side, true);
        final int[] src = new int[side * side], tgt = new int[side * side];
        srcBmp.getPixels(src, 0, side, 0, 0, side, side);
        tgtBmp.getPixels(tgt, 0, side, 0, 0, side, side);

        renderer = null;
        setResultControls(false);
        btnShare.setEnabled(false);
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
                renderer = new MorphRenderer(side, src, result);
                progress.setProgress(1000);
                status.setText(String.format("Done in %.1fs. Every pixel is from your photo.", secs));
                setResultControls(true);
                playhead = 0;
                startPlayer();
            });
        }, "obamify").start();
    }

    private void showPixels(int[] px, int side) {
        Bitmap b = Bitmap.createBitmap(px, side, side, Bitmap.Config.ARGB_8888);
        BitmapDrawable d = new BitmapDrawable(getResources(), b);
        d.setFilterBitmap(false);
        display.setImageDrawable(d);
    }

    // ---------- preview player ----------

    private void ensureFrame() {
        if (frameBmp == null) {
            frame = new int[CANVAS * CANVAS];
            frameBmp = Bitmap.createBitmap(CANVAS, CANVAS, Bitmap.Config.ARGB_8888);
        }
        if (display.getDrawable() == null
                || !(display.getDrawable() instanceof BitmapDrawable)
                || ((BitmapDrawable) display.getDrawable()).getBitmap() != frameBmp) {
            display.setImageBitmap(frameBmp);
        }
    }

    private void drawFrame() {
        if (renderer == null) return;
        ensureFrame();
        renderer.renderArgb(settings.progressAt(playhead), settings.style, frame, CANVAS, Color.BLACK);
        frameBmp.setPixels(frame, 0, CANVAS, 0, 0, CANVAS, CANVAS);
        display.invalidate();
        if (!scrubbing) scrubBar.setProgress((int) (playhead / settings.cycleSec() * 1000));
    }

    private void startPlayer() {
        if (renderer == null) return;
        pausePlayer();
        player = new TimeAnimator();
        player.setTimeListener((anim, total, delta) -> {
            if (!scrubbing) playhead = (playhead + delta / 1000f) % settings.cycleSec();
            drawFrame();
        });
        player.start();
        btnPlay.setText("❚❚");
    }

    private void pausePlayer() {
        if (player != null) { player.cancel(); player = null; }
        if (btnPlay != null) btnPlay.setText("▶");
    }

    // ---------- GIF export ----------

    private void exportGif() {
        if (renderer == null || exporting) return;
        exporting = true;
        btnGif.setEnabled(false);
        btnShare.setEnabled(false);
        final MorphRenderer r = renderer;
        final MorphRenderer.Settings s = new MorphRenderer.Settings();
        s.style = settings.style; s.mode = settings.mode;
        s.morphSec = settings.morphSec; s.holdSec = settings.holdSec;
        final int size = GIF_SIZES[sizeSpin.getSelectedItemPosition()];
        final int fps = GIF_FPS[fpsSpin.getSelectedItemPosition()];
        final int[] src = resultSrc;
        status.setText("Exporting GIF…");
        progress.setProgress(0);

        new Thread(() -> {
            Uri uri = null;
            String error = null;
            try {
                byte[] srcIndex = new byte[src.length];
                int[] pal = GifEncoder.buildPalette(src, Color.BLACK, srcIndex);
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, "obamified_" + System.currentTimeMillis() + ".gif");
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/gif");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Obamify");
                uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new Exception("no media store");
                int frames = Math.max(1, Math.round(s.cycleSec() * fps));
                try (OutputStream os = new BufferedOutputStream(getContentResolver().openOutputStream(uri), 1 << 16)) {
                    GifEncoder gif = new GifEncoder(os, size, size, pal);
                    byte[] cur = new byte[size * size];
                    byte[] pending = null;
                    float pendingT = -1;
                    int pendingDelay = 0;
                    for (int i = 0; i < frames; i++) {
                        float t = s.progressAt(i / (float) fps);
                        int delay = Math.round((i + 1) * 100f / fps) - Math.round(i * 100f / fps);
                        if (pending != null && t == pendingT) { pendingDelay += delay; continue; } // merge pauses
                        if (pending != null) gif.addFrame(pending, pendingDelay);
                        r.renderIndexed(t, s.style, cur, size, srcIndex, (byte) 0);
                        byte[] swap = pending == null ? new byte[size * size] : pending;
                        pending = cur; cur = swap;
                        pendingT = t; pendingDelay = delay;
                        final int p = (int) ((i + 1) * 1000L / frames);
                        ui.post(() -> progress.setProgress(p));
                    }
                    if (pending != null) gif.addFrame(pending, pendingDelay);
                    gif.finish();
                }
            } catch (Exception e) {
                error = e.toString();
                if (uri != null) {
                    try { getContentResolver().delete(uri, null, null); } catch (Exception ignored) { }
                    uri = null;
                }
            }
            final Uri done = uri;
            final String err = error;
            ui.post(() -> {
                exporting = false;
                btnGif.setEnabled(renderer != null);
                if (done != null) {
                    lastGif = done;
                    btnShare.setEnabled(true);
                    status.setText("GIF saved to Pictures/Obamify");
                    toast("GIF saved");
                } else {
                    status.setText("GIF export failed: " + err);
                }
            });
        }, "gif").start();
    }

    private void shareGif() {
        if (lastGif == null) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("image/gif");
        i.putExtra(Intent.EXTRA_STREAM, lastGif);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "Share GIF"));
    }

    private void savePng() {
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

    private TextView header(String s) {
        TextView t = text(s, 18);
        t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setPadding(0, dp(20), 0, dp(4));
        return t;
    }

    private Spinner spinner(String[] items, int selected) {
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(a);
        sp.setSelection(selected);
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { onAnimSettingsChanged(); }
            public void onNothingSelected(AdapterView<?> p) { }
        });
        return sp;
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
