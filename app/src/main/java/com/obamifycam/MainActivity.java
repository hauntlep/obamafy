package com.obamifycam;

import android.animation.TimeAnimator;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {

    private static final int REQ_CAMERA = 1, REQ_PICK_PHOTO = 2, REQ_PICK_TARGET = 3;
    private static final int PREVIEW_MAX = 720;      // preview render size (long edge, pixels)
    private static final int MAX_PHOTO = 3072;       // photos are used at their own size up to this
    private static final int TARGET_STORE_SIDE = 512;
    private static final int[] GIF_SIZES = {320, 480, 640, 800, 1080};
    private static final int[] GIF_DELAYS = {10, 5, 4, 3, 2};      // 1/100 s per frame, always even
    private static final String[] GIF_FPS_LABELS = {"10 fps", "20 fps", "25 fps", "33 fps", "50 fps"};
    private static final String[] LOOKS = {"Pixel art", "Full detail"};
    private static final String[] FRAMINGS = {"Face close-up", "Whole photo"};
    private static final int ACCENT = 0xFFFF7A45;
    private static final int CARD = 0xFF1C1C24;
    private static final int BG = 0xFF121217;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread renderThread;
    private Handler render;

    private FrameView display;
    private ImageView targetThumb;
    private TextView status, resLabel, proxLabel, speedLabel, holdLabel, gifInfo;
    private ProgressBar progress;
    private TextView btnPlay, btnSave, btnGif, btnShare, btnRedo;
    private SeekBar resBar, proxBar, speedBar, holdBar, scrubBar;
    private Chips lookChips, styleChips, modeChips, sizeChips, fpsChips, framingChips;

    private Bitmap target;
    private volatile Bitmap lastPhoto;
    private Uri pendingCameraUri, lastGif;
    private volatile int jobId = 0;
    private volatile boolean busy = false, exporting = false, destroyed = false;

    /** Everything about the finished morph. */
    private static final class Result {
        int gw, gh;
        int[] src, assign;
        Bitmap crop;               // the photo crop at its own resolution
        MorphRenderer renderer;
    }

    /** What the preview draws with. Built on the render thread. */
    private static final class Preview {
        Result res;
        MorphRenderer.Texture tex;
        int[] buf;
        Bitmap bmp;
        MorphRenderer.Scratch scratch;
        boolean smooth;
    }

    private Result result;
    private Preview preview;
    private Bitmap gridBmp;

    // preview player
    private final MorphRenderer.Settings settings = new MorphRenderer.Settings();
    private TimeAnimator player;
    private float playhead = 0f;          // seconds within the cycle
    private boolean scrubbing = false, frameBusy = false, frameWanted = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        renderThread = new HandlerThread("preview");
        renderThread.start();
        render = new Handler(renderThread.getLooper());
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        buildUi();
        loadPrefs();
        if (b != null && b.getString("cam") != null) pendingCameraUri = Uri.parse(b.getString("cam"));
        worker("target", () -> {
            File f = targetFile();
            Bitmap t = f.exists() ? BitmapFactory.decodeFile(f.getAbsolutePath()) : null;
            ui.post(() -> {
                if (target == null) target = t;
                targetThumb.setImageBitmap(target);
                if (target != null && result == null && !busy) status.setText("Take a photo or pick one from your gallery.");
            });
        });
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
        savePrefs();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        destroyed = true;
        jobId++;
        pausePlayer();
        renderThread.quitSafely();
    }

    // ---------- UI ----------

    private void buildUi() {
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, dp(32));
        root.setBackgroundColor(BG);

        // header: title + target face
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Obamify Cam", 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, weight());
        LinearLayout tcol = new LinearLayout(this);
        tcol.setOrientation(LinearLayout.VERTICAL);
        tcol.setGravity(Gravity.CENTER_HORIZONTAL);
        targetThumb = new ImageView(this);
        targetThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        targetThumb.setBackground(round(0xFF2A2A34, 28, 0));
        targetThumb.setClipToOutline(true);
        targetThumb.setOnClickListener(v -> pick(REQ_PICK_TARGET));
        tcol.addView(targetThumb, new LinearLayout.LayoutParams(dp(56), dp(56)));
        TextView tl = text("Target face", 11);
        tl.setAlpha(0.6f);
        tcol.addView(tl);
        head.addView(tcol);
        root.addView(head);

        LinearLayout row1 = new LinearLayout(this);
        row1.addView(button("Take photo", true, v -> takePhoto()), weightGap());
        row1.addView(button("From gallery", false, v -> pick(REQ_PICK_PHOTO)), weightGap());
        btnRedo = button("Redo", false, v -> redo());
        row1.addView(btnRedo, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(row1, margins(dp(12)));

        // --- preview ---
        display = new FrameView(this);
        root.addView(display, margins(dp(12)));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(ACCENT));
        root.addView(progress, margins(dp(6)));

        status = text("Tap the circle at the top right to pick a target face.", 14);
        status.setAlpha(0.85f);
        root.addView(status);

        LinearLayout playRow = new LinearLayout(this);
        playRow.setGravity(Gravity.CENTER_VERTICAL);
        btnPlay = button("▶", false, v -> { if (player != null) pausePlayer(); else startPlayer(); });
        playRow.addView(btnPlay, new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        scrubBar = seek(1000, 0);
        scrubBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) { playhead = p / 1000f * settings.cycleSec(); requestFrame(); }
            }
            public void onStartTrackingTouch(SeekBar s) { scrubbing = true; }
            public void onStopTrackingTouch(SeekBar s) { scrubbing = false; }
        });
        playRow.addView(scrubBar, weight());
        root.addView(playRow, margins(dp(4)));

        // --- animation ---
        LinearLayout anim = card(root, "Animation");
        anim.addView(label("Look"));
        lookChips = new Chips(LOOKS, 0, i -> rebuildPreview());
        anim.addView(lookChips.view);
        anim.addView(label("Style"));
        styleChips = new Chips(MorphRenderer.STYLES, settings.style, i -> onAnimSettingsChanged());
        anim.addView(styleChips.view);
        anim.addView(label("Direction"));
        modeChips = new Chips(MorphRenderer.MODES, settings.mode, i -> onAnimSettingsChanged());
        anim.addView(modeChips.view);
        speedLabel = label("");
        anim.addView(speedLabel);
        speedBar = seek(30, 10);         // 0.5 s .. 8 s in 0.25 s steps; 3 s
        speedBar.setOnSeekBarChangeListener(simple(this::onAnimSettingsChanged));
        anim.addView(speedBar);
        holdLabel = label("");
        anim.addView(holdLabel);
        holdBar = seek(12, 4);           // 0 .. 3 s in 0.25 s steps; 1 s
        holdBar.setOnSeekBarChangeListener(simple(this::onAnimSettingsChanged));
        anim.addView(holdBar);

        // --- export ---
        LinearLayout exp = card(root, "Save and share");
        exp.addView(label("GIF size (long edge)"));
        String[] sizes = new String[GIF_SIZES.length];
        for (int i = 0; i < sizes.length; i++) sizes[i] = GIF_SIZES[i] + " px";
        sizeChips = new Chips(sizes, 2, i -> updateLabels());
        exp.addView(sizeChips.view);
        exp.addView(label("Frame rate"));
        fpsChips = new Chips(GIF_FPS_LABELS, 2, i -> updateLabels());
        exp.addView(fpsChips.view);
        gifInfo = text("", 13);
        gifInfo.setAlpha(0.6f);
        exp.addView(gifInfo, margins(dp(6)));
        LinearLayout gifBtns = new LinearLayout(this);
        btnGif = button("Export GIF", true, v -> exportGif());
        btnShare = button("Share GIF", false, v -> shareGif());
        gifBtns.addView(btnGif, weightGap());
        gifBtns.addView(btnShare, weightGap());
        exp.addView(gifBtns, margins(dp(10)));
        btnSave = button("Save final picture (full resolution PNG)", false, v -> savePng());
        exp.addView(btnSave, margins(dp(8)));

        // --- generation ---
        LinearLayout gen = card(root, "Obamify settings (used for the next photo, or Redo)");
        gen.addView(label("Framing"));
        framingChips = new Chips(FRAMINGS, 0, i -> updateLabels());
        gen.addView(framingChips.view);
        resLabel = label("");
        gen.addView(resLabel);
        resBar = seek(8, 2); // 64 .. 320 in steps of 32; 128
        resBar.setOnSeekBarChangeListener(simple(this::updateLabels));
        gen.addView(resBar);
        proxLabel = label("");
        gen.addView(proxLabel);
        proxBar = seek(49, 12); // 13 = obamify default
        proxBar.setOnSeekBarChangeListener(simple(this::updateLabels));
        gen.addView(proxBar);

        TextView credit = text("Algorithm ported from github.com/Spu7Nix/obamify (MIT)", 12);
        credit.setAlpha(0.45f);
        root.addView(credit, margins(dp(18)));

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(root);
        // Draw behind the system bars (Android 15 always does), keeping content clear of them.
        sv.setOnApplyWindowInsetsListener((v, insets) -> {
            root.setPadding(pad, pad + insets.getSystemWindowInsetTop(), pad, dp(32) + insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(sv);
        setResultControls(false);
        enable(btnShare, false);
        enable(btnRedo, false);
        onAnimSettingsChanged();
    }

    private void onAnimSettingsChanged() {
        if (speedBar == null || holdBar == null || styleChips == null || modeChips == null) return;
        float oldCycle = settings.cycleSec();
        float frac = oldCycle > 0 ? playhead / oldCycle : 0;
        settings.style = styleChips.selected;
        settings.mode = modeChips.selected;
        settings.morphSec = 0.5f + speedBar.getProgress() * 0.25f;
        settings.holdSec = holdBar.getProgress() * 0.25f;
        playhead = frac * settings.cycleSec();
        updateLabels();
        if (player == null) requestFrame();
    }

    private void updateLabels() {
        if (resLabel == null || speedLabel == null || gifInfo == null || proxLabel == null
                || sizeChips == null || fpsChips == null || framingChips == null) return;
        int c = cells();
        resLabel.setText(String.format("Grid: %d × %d  (%,d pixels move; higher is sharper and slower)", c, c, c * c));
        proxLabel.setText("Proximity importance: " + prox() + "  (higher = more subtle)");
        speedLabel.setText(String.format("Morph duration: %.2f s", settings.morphSec));
        holdLabel.setText(String.format("Pause at each end: %.2f s", settings.holdSec));
        int delay = GIF_DELAYS[fpsChips.selected];
        int frames = Math.max(1, Math.round(settings.cycleSec() * 100f / delay));
        String size = "";
        if (result != null) {
            int[] sz = gifSize(result);
            size = sz[0] + " × " + sz[1] + ", ";
        }
        gifInfo.setText(String.format("%s%.1f s loop, %d frames, plays forever", size, settings.cycleSec(), frames));
    }

    private void setResultControls(boolean on) {
        enable(btnPlay, on);
        enable(scrubBar, on);
        enable(btnGif, on && !exporting);
        enable(btnSave, on);
    }

    private static void enable(View v, boolean on) {
        if (v == null) return;
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.4f);
    }

    private int cells() { return 64 + 32 * resBar.getProgress(); }
    private long prox() { return proxBar.getProgress() + 1; }
    private boolean detailLook() { return lookChips.selected == 1; }

    // ---------- settings memory ----------

    private void loadPrefs() {
        SharedPreferences p = getPreferences(MODE_PRIVATE);
        styleChips.select(p.getInt("style", settings.style), false);
        modeChips.select(p.getInt("mode", settings.mode), false);
        lookChips.select(p.getInt("look", 0), false);
        sizeChips.select(p.getInt("gifSize", 2), false);
        fpsChips.select(p.getInt("gifFps", 2), false);
        framingChips.select(p.getInt("framing", 0), false);
        speedBar.setProgress(p.getInt("speed", speedBar.getProgress()));
        holdBar.setProgress(p.getInt("hold", holdBar.getProgress()));
        resBar.setProgress(p.getInt("grid", resBar.getProgress()));
        proxBar.setProgress(p.getInt("prox", proxBar.getProgress()));
        onAnimSettingsChanged();
    }

    private void savePrefs() {
        getPreferences(MODE_PRIVATE).edit()
                .putInt("style", styleChips.selected).putInt("mode", modeChips.selected)
                .putInt("look", lookChips.selected).putInt("gifSize", sizeChips.selected)
                .putInt("gifFps", fpsChips.selected).putInt("framing", framingChips.selected)
                .putInt("speed", speedBar.getProgress()).putInt("hold", holdBar.getProgress())
                .putInt("grid", resBar.getProgress()).putInt("prox", proxBar.getProgress())
                .apply();
    }

    // ---------- input ----------

    private void pick(int req) {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        try { startActivityForResult(i, req); }
        catch (ActivityNotFoundException e) { toast("No gallery app found"); }
    }

    private void takePhoto() {
        if (target == null) { toast("Pick a target face first (top right)"); return; }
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
            Bitmap thumb = null;
            if (data != null && data.getExtras() != null) {
                Object o = data.getExtras().get("data");
                if (o instanceof Bitmap) thumb = (Bitmap) o;
            }
            Uri uri = pendingCameraUri;
            pendingCameraUri = null;
            startMorph(uri, thumb);
        } else if (res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            if (req == REQ_PICK_TARGET) setTarget(uri);
            else if (req == REQ_PICK_PHOTO) {
                if (target == null) { toast("Pick a target face first (top right)"); return; }
                startMorph(uri, null);
            }
        }
    }

    private void setTarget(Uri uri) {
        status.setText("Setting target face…");
        worker("target", () -> {
            Bitmap bmp = decode(uri, 2048);
            Bitmap t = bmp == null ? null : FaceCrop.squareAroundFace(bmp, TARGET_STORE_SIDE);
            if (t != null) {
                try (FileOutputStream os = new FileOutputStream(targetFile())) {
                    t.compress(Bitmap.CompressFormat.PNG, 100, os);
                } catch (Exception ignored) { }
            }
            ui.post(() -> {
                if (t == null) { toast("Couldn't open that image"); return; }
                target = t;
                targetThumb.setImageBitmap(t);
                status.setText(result == null ? "Target set. Now take a photo!" : "Target set. Tap Redo to use it on the last photo.");
            });
        });
    }

    /** Decodes at the picture's own size, but no bigger than maxSide on the long edge. */
    private Bitmap decode(Uri uri, int maxSide) {
        try {
            ImageDecoder.Source s = ImageDecoder.createSource(getContentResolver(), uri);
            Bitmap b = ImageDecoder.decodeBitmap(s, (decoder, info, src) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                int m = Math.max(w, h);
                if (m > maxSide) {
                    float k = maxSide / (float) m;
                    decoder.setTargetSize(Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)));
                }
            });
            if (b.getConfig() != Bitmap.Config.ARGB_8888) {
                Bitmap c = b.copy(Bitmap.Config.ARGB_8888, false);
                b.recycle();
                b = c;
            }
            return b;
        } catch (Throwable e) {
            return null;
        }
    }

    private File targetFile() { return new File(getFilesDir(), "target.png"); }

    // ---------- processing ----------

    private void redo() {
        if (lastPhoto == null || busy) return;
        startMorph(null, lastPhoto);
    }

    private void startMorph(Uri uri, Bitmap given) {
        if (target == null) { toast("Pick a target face first (top right)"); return; }
        pausePlayer();
        final int myJob = ++jobId;
        final int cells = cells();
        final long prox = prox();
        final boolean whole = framingChips.selected == 1;
        final Bitmap tgtBmp = target;
        busy = true;
        result = null;
        preview = null;
        setResultControls(false);
        enable(btnShare, false);
        enable(btnRedo, false);
        status.setText("Opening photo…");
        progress.setProgress(0);

        worker("obamify", () -> {
            Bitmap photo = given;
            if (uri != null) {
                Bitmap full = decode(uri, MAX_PHOTO);
                if (full != null) photo = full;
            }
            if (photo == null) {
                ui.post(() -> { if (jobId == myJob) { busy = false; status.setText("Couldn't read that photo."); enable(btnRedo, lastPhoto != null); } });
                return;
            }
            lastPhoto = photo;
            if (jobId != myJob) return;

            Rect crop = whole ? new Rect(0, 0, photo.getWidth(), photo.getHeight()) : FaceCrop.faceSquare(photo);
            float aspect = crop.width() / (float) crop.height();
            final int gw = Math.max(8, Math.round(cells * (float) Math.sqrt(aspect)));
            final int gh = Math.max(8, Math.round(cells / (float) Math.sqrt(aspect)));
            Bitmap native_ = (crop.width() == photo.getWidth() && crop.height() == photo.getHeight())
                    ? photo : Bitmap.createBitmap(photo, crop.left, crop.top, crop.width(), crop.height());
            final int[] src = Images.pixels(Images.scale(native_, new Rect(0, 0, crop.width(), crop.height()), gw, gh));
            final int[] tgt = Images.pixels(Images.scale(tgtBmp,
                    FaceCrop.cover(tgtBmp.getWidth(), tgtBmp.getHeight(), aspect), gw, gh));
            final int[] shown = new int[gw * gh];
            ui.post(() -> {
                if (jobId != myJob) return;
                display.setAspect(aspect);
                gridBmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888);
                showGrid(src);
                status.setText("Obamifying…");
            });

            final long t0 = SystemClock.elapsedRealtime();
            final long[] lastUi = {0};
            int[] assign = Morpher.run(src, tgt, gw, gh, prox, 0, (p, a) -> {
                if (jobId != myJob) return false;
                long now = SystemClock.elapsedRealtime();
                if (now - lastUi[0] > 100 || p >= 1f) {
                    lastUi[0] = now;
                    final int[] img = Morpher.render(src, a);
                    ui.post(() -> {
                        if (jobId != myJob) return;
                        progress.setProgress((int) (p * 1000), true);
                        showGrid(img);
                    });
                }
                return true;
            });
            if (assign == null) return;
            final float secs = (SystemClock.elapsedRealtime() - t0) / 1000f;
            Result r = new Result();
            r.gw = gw; r.gh = gh; r.src = src; r.assign = assign; r.crop = native_;
            r.renderer = new MorphRenderer(gw, gh, assign);
            ui.post(() -> {
                if (jobId != myJob) return;
                busy = false;
                result = r;
                progress.setProgress(1000, true);
                status.setText(String.format("Done in %.1f s. All %,d pixels come from your photo.", secs, gw * gh));
                setResultControls(true);
                enable(btnRedo, true);
                updateLabels();
                playhead = 0;
                rebuildPreview();
                startPlayer();
            });
        });
    }

    private void showGrid(int[] px) {
        if (gridBmp == null || gridBmp.getWidth() * gridBmp.getHeight() != px.length) return;
        gridBmp.setPixels(px, 0, gridBmp.getWidth(), 0, 0, gridBmp.getWidth(), gridBmp.getHeight());
        display.show(gridBmp, false);
    }

    // ---------- preview player ----------

    /** Builds the preview texture off the UI thread, then shows the current frame. */
    private void rebuildPreview() {
        final Result r = result;
        if (r == null) return;
        final boolean detail = detailLook();
        int view = display.getWidth() > 0 ? display.getWidth() : getResources().getDisplayMetrics().widthPixels;
        final int longEdge = Math.max(Math.max(r.gw, r.gh), Math.min(PREVIEW_MAX, view));
        render.post(() -> {
            int[] sz = Images.fit(r.crop.getWidth(), r.crop.getHeight(), longEdge);
            int w = Math.max(sz[0], r.gw), h = Math.max(sz[1], r.gh);
            Preview p = new Preview();
            p.res = r;
            p.tex = detail
                    ? r.renderer.photoTexture(Images.pixels(Images.scale(r.crop, new Rect(0, 0, r.crop.getWidth(), r.crop.getHeight()), w, h)), w, h)
                    : r.renderer.flatTexture(r.src, w, h);
            p.buf = new int[w * h];
            p.bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            p.scratch = r.renderer.newScratch();
            p.smooth = detail;
            ui.post(() -> {
                if (result != r) return;
                preview = p;
                requestFrame();
            });
        });
    }

    /** Asks for the frame at the playhead. Rendering happens on its own thread; frames are dropped if it falls behind. */
    private void requestFrame() {
        if (preview == null) return;
        frameWanted = true;
        if (!frameBusy) renderNext();
    }

    private void renderNext() {
        final Preview p = preview;
        if (p == null) { frameWanted = false; return; }
        frameWanted = false;
        frameBusy = true;
        final float t = settings.progressAt(playhead);
        final int style = settings.style;
        render.post(() -> {
            p.res.renderer.renderArgb(t, style, p.tex, p.buf, Color.BLACK, p.scratch);
            ui.post(() -> {
                frameBusy = false;
                if (preview == p) {
                    p.bmp.setPixels(p.buf, 0, p.tex.w, 0, 0, p.tex.w, p.tex.h);
                    display.show(p.bmp, p.smooth);
                }
                if (frameWanted) renderNext();
            });
        });
        if (!scrubbing) scrubBar.setProgress((int) (playhead / settings.cycleSec() * 1000));
    }

    private void startPlayer() {
        if (result == null) return;
        pausePlayer();
        player = new TimeAnimator();
        player.setTimeListener((anim, total, delta) -> {
            if (!scrubbing) playhead = (playhead + delta / 1000f) % settings.cycleSec();
            requestFrame();
        });
        player.start();
        btnPlay.setText("❚❚");
    }

    private void pausePlayer() {
        if (player != null) { player.cancel(); player = null; }
        if (btnPlay != null) btnPlay.setText("▶");
    }

    // ---------- GIF export ----------

    private int[] gifSize(Result r) {
        int l = Math.max(GIF_SIZES[sizeChips.selected], Math.max(r.gw, r.gh));
        int[] sz = Images.fit(r.crop.getWidth(), r.crop.getHeight(), l);
        return new int[]{Math.max(sz[0], r.gw), Math.max(sz[1], r.gh)};
    }

    private void exportGif() {
        final Result r = result;
        if (r == null || exporting) return;
        exporting = true;
        enable(btnGif, false);
        enable(btnShare, false);
        final MorphRenderer.Settings s = settings.copy();
        final int[] sz = gifSize(r);
        final int delay = GIF_DELAYS[fpsChips.selected];
        final boolean detail = detailLook();
        status.setText("Making GIF…");
        progress.setProgress(0);

        worker("gif", () -> {
            Uri uri = null;
            String error = null;
            try {
                final int w = sz[0], h = sz[1];
                int[] pal;
                MorphRenderer.Texture tex;
                if (detail) {
                    int[] px = Images.pixels(Images.scale(r.crop, new Rect(0, 0, r.crop.getWidth(), r.crop.getHeight()), w, h));
                    pal = GifEncoder.buildPaletteSampled(px, Color.BLACK);
                    tex = r.renderer.photoIndexTexture(GifEncoder.quantize(px, w, h, pal, true), w, h);
                } else {
                    byte[] idx = new byte[r.src.length];
                    pal = GifEncoder.buildPalette(r.src, Color.BLACK, idx);
                    tex = r.renderer.flatIndexTexture(idx, w, h);
                }
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, "obamified_" + System.currentTimeMillis() + ".gif");
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/gif");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Obamify");
                uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new Exception("couldn't create the file");
                boolean ok;
                try (OutputStream os = new BufferedOutputStream(getContentResolver().openOutputStream(uri), 1 << 16)) {
                    ok = GifExporter.export(r.renderer, tex, pal, s, delay, os, 0, f -> {
                        ui.post(() -> progress.setProgress((int) (f * 1000), true));
                        return !destroyed;
                    });
                }
                if (!ok) throw new Exception("cancelled");
            } catch (Throwable e) {
                error = e instanceof OutOfMemoryError ? "not enough memory, try a smaller size" : e.getMessage();
                if (uri != null) {
                    try { getContentResolver().delete(uri, null, null); } catch (Exception ignored) { }
                    uri = null;
                }
            }
            final Uri done = uri;
            final String err = error;
            ui.post(() -> {
                exporting = false;
                enable(btnGif, result != null);
                if (done != null) {
                    lastGif = done;
                    enable(btnShare, true);
                    status.setText("GIF saved to Pictures/Obamify.");
                } else {
                    status.setText("GIF export failed: " + err);
                    enable(btnShare, lastGif != null);
                }
            });
        });
    }

    private void shareGif() {
        if (lastGif == null) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("image/gif");
        i.putExtra(Intent.EXTRA_STREAM, lastGif);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "Share GIF"));
    }

    /** Saves the finished picture at the photo's own resolution. */
    private void savePng() {
        final Result r = result;
        if (r == null) return;
        final boolean detail = detailLook();
        enable(btnSave, false);
        status.setText("Saving picture…");
        worker("png", () -> {
            String msg;
            try {
                int w = Math.max(r.crop.getWidth(), r.gw), h = Math.max(r.crop.getHeight(), r.gh);
                MorphRenderer.Texture tex = detail
                        ? r.renderer.photoTexture(Images.pixels(Images.scale(r.crop, new Rect(0, 0, r.crop.getWidth(), r.crop.getHeight()), w, h)), w, h)
                        : r.renderer.flatTexture(r.src, w, h);
                int[] frame = new int[w * h];
                r.renderer.renderArgb(1f, 0, tex, frame, Color.BLACK, r.renderer.newScratch());
                tex = null;
                Bitmap big = Bitmap.createBitmap(frame, w, h, Bitmap.Config.ARGB_8888);
                frame = null;
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, "obamified_" + System.currentTimeMillis() + ".png");
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Obamify");
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new Exception();
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    big.compress(Bitmap.CompressFormat.PNG, 100, os);
                }
                big.recycle();
                msg = String.format("Saved %d × %d picture to Pictures/Obamify.", w, h);
            } catch (Throwable e) {
                msg = "Couldn't save the picture.";
            }
            final String m = msg;
            ui.post(() -> { status.setText(m); enable(btnSave, result != null); });
        });
    }

    // ---------- helpers ----------

    private void worker(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    /** A row of pill buttons where one is selected. Scrolls sideways if it doesn't fit. */
    private final class Chips {
        final HorizontalScrollView view;
        final TextView[] items;
        final java.util.function.IntConsumer onPick;
        int selected;

        Chips(String[] labels, int sel, java.util.function.IntConsumer onPick) {
            this.onPick = onPick;
            view = new HorizontalScrollView(MainActivity.this);
            view.setHorizontalScrollBarEnabled(false);
            view.setOverScrollMode(View.OVER_SCROLL_NEVER);
            LinearLayout row = new LinearLayout(MainActivity.this);
            items = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int k = i;
                TextView t = text(labels[i], 14);
                t.setPadding(dp(14), dp(8), dp(14), dp(8));
                t.setOnClickListener(v -> select(k, true));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.rightMargin = dp(8);
                row.addView(t, lp);
                items[i] = t;
            }
            view.addView(row);
            select(sel, false);
            LinearLayout.LayoutParams lp = margins(dp(4));
            view.setLayoutParams(lp);
        }

        void select(int i, boolean fire) {
            if (i < 0 || i >= items.length) i = 0;
            selected = i;
            for (int k = 0; k < items.length; k++) {
                boolean on = k == i;
                items[k].setBackground(ripple(round(on ? ACCENT : 0x00000000, 18, on ? 0 : 0xFF3A3A48)));
                items[k].setTextColor(on ? 0xFF1A1208 : 0xFFE6E6EC);
                items[k].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
            if (fire) onPick.accept(i);
        }
    }

    private LinearLayout card(LinearLayout root, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(CARD, 16, 0));
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        TextView t = text(title, 17);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        c.addView(t);
        root.addView(c, margins(dp(14)));
        return c;
    }

    private GradientDrawable round(int color, int radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private RippleDrawable ripple(GradientDrawable content) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, null);
    }

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(0xFFF2F2F5);
        return t;
    }

    private TextView label(String s) {
        TextView t = text(s, 13);
        t.setAlpha(0.7f);
        t.setPadding(0, dp(10), 0, 0);
        return t;
    }

    private TextView button(String label, boolean primary, View.OnClickListener l) {
        TextView b = text(label, 15);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(ripple(round(primary ? ACCENT : 0xFF2A2A34, 14, 0)));
        if (primary) b.setTextColor(0xFF1A1208);
        b.setOnClickListener(l);
        return b;
    }

    private SeekBar seek(int max, int value) {
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setProgress(value);
        s.setProgressTintList(ColorStateList.valueOf(ACCENT));
        s.setThumbTintList(ColorStateList.valueOf(ACCENT));
        s.setPadding(dp(8), dp(10), dp(8), dp(10));
        return s;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private LinearLayout.LayoutParams weightGap() {
        LinearLayout.LayoutParams lp = weight();
        lp.rightMargin = dp(8);
        return lp;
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
