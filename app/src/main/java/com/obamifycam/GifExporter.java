package com.obamifycam;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Renders and writes the whole GIF, using all CPU cores. Pure Java, testable off-device. */
public final class GifExporter {

    public interface Progress {
        /** @return false to cancel. */
        boolean update(float fraction);
    }

    private GifExporter() {}

    /** Frame times (morph progress) and delays for one loop, with repeated frames merged. */
    static final class Plan {
        final List<Float> t = new ArrayList<>();
        final List<Integer> delay = new ArrayList<>();
    }

    static Plan plan(MorphRenderer.Settings s, int delayCs) {
        Plan p = new Plan();
        int frames = Math.max(1, Math.round(s.cycleSec() * 100f / delayCs));
        for (int i = 0; i < frames; i++) {
            float t = s.progressAt(i * delayCs / 100f);
            int last = p.t.size() - 1;
            if (last >= 0 && p.t.get(last) == t) p.delay.set(last, p.delay.get(last) + delayCs);
            else { p.t.add(t); p.delay.add(delayCs); }
        }
        return p;
    }

    /**
     * @param tex     indexed texture (flatIndexTexture or photoIndexTexture), its size is the GIF size
     * @param palette 256 colours, index 0 = background
     * @param delayCs frame delay in 1/100 s; even delays keep motion smooth
     * @return false if cancelled
     */
    public static boolean export(MorphRenderer r, MorphRenderer.Texture tex, int[] palette,
                                 MorphRenderer.Settings s, int delayCs, OutputStream out,
                                 int threads, Progress progress) throws IOException {
        final int W = tex.w, H = tex.h;
        final Plan plan = plan(s, delayCs);
        final int frames = plan.t.size();
        if (threads <= 0) threads = Runtime.getRuntime().availableProcessors();
        threads = Math.max(1, Math.min(threads, 8));
        final int batch = threads * 2;
        final byte[][] buf = new byte[batch][W * H];
        final byte[] last = new byte[W * H];
        final ThreadLocal<MorphRenderer.Scratch> scratch = ThreadLocal.withInitial(r::newScratch);
        ExecutorService pool = Executors.newFixedThreadPool(threads, run -> {
            Thread t = new Thread(run, "gif");
            t.setDaemon(true);
            return t;
        });
        try {
            GifEncoder gif = new GifEncoder(out, W, H, palette);
            for (int start = 0; start < frames; start += batch) {
                final int count = Math.min(batch, frames - start);
                final int first = start;
                List<Callable<Object>> render = new ArrayList<>();
                for (int j = 0; j < count; j++) {
                    final int jj = j;
                    render.add(() -> {
                        r.renderIndexed(plan.t.get(first + jj), s.style, tex, buf[jj], scratch.get());
                        return null;
                    });
                }
                for (Future<Object> f : pool.invokeAll(render)) f.get();
                List<Callable<GifEncoder.Frame>> enc = new ArrayList<>();
                for (int j = 0; j < count; j++) {
                    final int jj = j;
                    final byte[] prev = first + jj == 0 ? null : jj == 0 ? last : buf[jj - 1];
                    enc.add(() -> GifEncoder.encode(buf[jj], prev, W, H, plan.delay.get(first + jj)));
                }
                for (Future<GifEncoder.Frame> f : pool.invokeAll(enc)) gif.addFrame(f.get());
                System.arraycopy(buf[count - 1], 0, last, 0, W * H);
                if (progress != null && !progress.update((start + count) / (float) frames)) return false;
            }
            gif.finish();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof IOException) throw (IOException) c;
            if (c instanceof RuntimeException) throw (RuntimeException) c;
            throw new RuntimeException(c);
        } finally {
            pool.shutdownNow();
        }
    }
}
