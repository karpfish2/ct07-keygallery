package io.github.keygallery;

import android.content.ContentResolver;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.DisplayMetrics;

import java.io.File;
import java.io.InputStream;

/**
 * Полноэкранный просмотр одного файла: базовый битмап под размер экрана + при зуме чёткий фрагмент
 * через BitmapRegionDecoder. Координаты: raw (как в файле) → oriented (после EXIF-поворота) → экран.
 * Декодирование — в общем фоновом потоке io; результаты с устаревшим поколением отбрасываются.
 */
final class Viewer {
    static final float[] ZOOMS = {1f, 1.5f, 2f, 3f, 4f, 6f};
    private static final int MAX_SAMPLE = 1024;

    private final ContentResolver cr;
    private final Handler io, main = new Handler(Looper.getMainLooper());
    private final Runnable onChange;

    Media.Item item;
    int zoomIdx;
    float cx, cy;            // центр экрана в oriented-координатах
    boolean failed, loading;

    private volatile int gen;
    private int rw, rh;      // размеры файла
    private Bitmap base;     // весь кадр, уменьшенный в baseSample раз
    private int baseSample;
    private Bitmap region;   // чёткий фрагмент
    private final Rect regionRaw = new Rect();
    private int regionZoom = -1;
    // decoder* трогаем только из потока io
    private BitmapRegionDecoder decoder;
    private Media.Item decoderFor;
    private boolean decoderFailed;
    private int vw, vh;

    private final Matrix m = new Matrix(), tmp = new Matrix();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF rf = new RectF();

    private final Runnable requestRegion = new Runnable() {
        @Override
        public void run() {
            loadRegion();
        }
    };

    Viewer(ContentResolver cr, Handler io, Runnable onChange) {
        this.cr = cr;
        this.io = io;
        this.onChange = onChange;
    }

    // ---------------- геометрия ----------------

    private int orient() {
        return item == null || item.video ? 0 : item.orientation;
    }

    float ow() {
        return orient() % 180 == 0 ? rw : rh;
    }

    float oh() {
        return orient() % 180 == 0 ? rh : rw;
    }

    private float fit() {
        if (rw <= 0 || rh <= 0 || vw <= 0 || vh <= 0) return 1;
        return Math.min(vw / ow(), vh / oh());
    }

    float scale() {
        return fit() * ZOOMS[zoomIdx];
    }

    boolean zoomed() {
        return zoomIdx > 0;
    }

    /** raw → экран. */
    private void rawToScreen(Matrix out) {
        out.reset();
        int o = orient();
        // raw → oriented
        out.postRotate(o);
        switch (o) {
            case 90: out.postTranslate(rh, 0); break;
            case 180: out.postTranslate(rw, rh); break;
            case 270: out.postTranslate(0, rw); break;
        }
        // oriented → экран
        float s = scale();
        out.postTranslate(-cx, -cy);
        out.postScale(s, s);
        out.postTranslate(vw / 2f, vh / 2f);
    }

    private void clampCenter() {
        float s = scale(), w = ow(), h = oh();
        float hw = vw / (2 * s), hh = vh / (2 * s);
        cx = w * s <= vw ? w / 2 : Math.max(hw, Math.min(w - hw, cx));
        cy = h * s <= vh ? h / 2 : Math.max(hh, Math.min(h - hh, cy));
    }

    // ---------------- управление ----------------

    void open(Media.Item it, int viewW, int viewH) {
        release();
        item = it;
        vw = viewW;
        vh = viewH;
        zoomIdx = 0;
        failed = false;
        loading = true;
        rw = rh = 0;
        final int g = ++gen;
        final Media.Item fi = it;
        final int w = viewW, h = viewH;
        io.post(new Runnable() {
            @Override
            public void run() {
                final int[] size = new int[2];
                final int[] sample = new int[1];
                Bitmap b = null;
                try {
                    b = decodeBase(fi, w, h, size, sample);
                } catch (Throwable ignored) {
                }
                final Bitmap fb = b;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (g != gen) { if (fb != null) fb.recycle(); return; }
                        loading = false;
                        if (fb == null) { failed = true; onChange.run(); return; }
                        base = fb;
                        rw = size[0];
                        rh = size[1];
                        baseSample = sample[0];
                        cx = ow() / 2;
                        cy = oh() / 2;
                        onChange.run();
                    }
                });
            }
        });
    }

    void resize(int w, int h) {
        if (w == vw && h == vh) return;
        vw = w;
        vh = h;
        if (base != null) { clampCenter(); scheduleRegion(); }
    }

    /** dir: +1 ближе, -1 дальше. Возвращает false, если менять некуда. */
    boolean zoom(int dir) {
        if (base == null || item.video) return false;
        int n = Math.max(0, Math.min(maxZoom(), zoomIdx + dir));
        if (n == zoomIdx) return false;
        zoomIdx = n;
        clampCenter();
        scheduleRegion();
        return true;
    }

    /** Предел: пока пиксель файла не крупнее 3 пикселей экрана. */
    private int maxZoom() {
        int i = 0;
        while (i + 1 < ZOOMS.length && fit() * ZOOMS[i + 1] <= 3f) i++;
        return Math.max(i, Math.min(2, ZOOMS.length - 1));
    }

    void resetZoom() {
        zoomIdx = 0;
        cx = ow() / 2;
        cy = oh() / 2;
        dropRegion();
    }

    /** Сдвиг на долю экрана; false — упёрлись в край. */
    boolean pan(float fx, float fy) {
        float s = scale();
        float ox = cx, oy = cy;
        cx += fx * vw / s;
        cy += fy * vh / s;
        clampCenter();
        boolean moved = Math.abs(cx - ox) > 0.5f || Math.abs(cy - oy) > 0.5f;
        if (moved) scheduleRegion();
        return moved;
    }

    String size() {
        return rw > 0 ? (orient() % 180 == 0 ? rw + "×" + rh : rh + "×" + rw) : null;
    }

    // ---------------- отрисовка ----------------

    void draw(Canvas c) {
        if (base == null) return;
        rawToScreen(m);
        tmp.set(m);
        tmp.preScale(rw / (float) base.getWidth(), rh / (float) base.getHeight());
        c.drawBitmap(base, tmp, paint);
        if (region != null && regionZoom == zoomIdx) {
            tmp.set(m);
            tmp.preTranslate(regionRaw.left, regionRaw.top);
            tmp.preScale(regionRaw.width() / (float) region.getWidth(), regionRaw.height() / (float) region.getHeight());
            c.drawBitmap(region, tmp, paint);
        }
    }

    // ---------------- фрагмент при зуме ----------------

    private void scheduleRegion() {
        main.removeCallbacks(requestRegion);
        if (!zoomed()) { dropRegion(); return; }
        // базового битмапа хватает, пока он не мельче экрана
        if (scale() * baseSample <= 1.05f) return;
        main.postDelayed(requestRegion, 220);
    }

    private void dropRegion() {
        main.removeCallbacks(requestRegion);
        if (region != null) { region.recycle(); region = null; }
        regionZoom = -1;
    }

    private void loadRegion() {
        if (base == null || item == null) return;
        rawToScreen(m);
        Matrix inv = new Matrix();
        if (!m.invert(inv)) return;
        rf.set(0, 0, vw, vh);
        inv.mapRect(rf);
        final Rect r = new Rect();
        rf.roundOut(r);
        if (!r.intersect(0, 0, rw, rh)) return;
        int s = 1;
        float sc = scale();
        while (sc * s * 2 <= 1.01f) s *= 2;
        final int sample = s;
        final int g = gen, z = zoomIdx;
        final Media.Item fi = item;
        io.post(new Runnable() {
            @Override
            public void run() {
                Bitmap b = null;
                try {
                    if (g == gen && !(decoderFor == fi && decoderFailed)) {
                        if (decoderFor != fi) {
                            if (decoder != null) decoder.recycle();
                            decoder = null;
                            decoderFor = fi;
                            decoderFailed = false;
                            decoder = openDecoder(fi);
                        }
                        if (decoder != null) {
                            BitmapFactory.Options o = new BitmapFactory.Options();
                            o.inSampleSize = sample;
                            o.inPreferredConfig = Bitmap.Config.RGB_565;
                            b = decoder.decodeRegion(r, o);
                        }
                    }
                } catch (Throwable e) {
                    decoderFailed = true;
                }
                final Bitmap fb = b;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (g != gen || z != zoomIdx || fb == null) { if (fb != null) fb.recycle(); return; }
                        if (region != null) region.recycle();
                        region = fb;
                        regionRaw.set(r);
                        regionZoom = z;
                        onChange.run();
                    }
                });
            }
        });
    }

    private BitmapRegionDecoder openDecoder(Media.Item it) throws Exception {
        if (it.path != null && new File(it.path).canRead()) return BitmapRegionDecoder.newInstance(it.path, false);
        InputStream in = cr.openInputStream(it.uri);
        try {
            return BitmapRegionDecoder.newInstance(in, false);
        } finally {
            if (in != null) in.close();
        }
    }

    // ---------------- базовый кадр (фоновый поток) ----------------

    private Bitmap decodeBase(Media.Item it, int w, int h, int[] size, int[] sample) throws Exception {
        if (it.video) {
            Bitmap b = null;
            if (it.id >= 0) b = MediaStore.Video.Thumbnails.getThumbnail(cr, it.id, MediaStore.Video.Thumbnails.MINI_KIND, null);
            if (b == null && it.path != null) b = android.media.ThumbnailUtils.createVideoThumbnail(it.path, MediaStore.Video.Thumbnails.MINI_KIND);
            if (b == null) return null;
            size[0] = b.getWidth();
            size[1] = b.getHeight();
            sample[0] = 1;
            return b;
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        decode(it, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        size[0] = o.outWidth;
        size[1] = o.outHeight;
        boolean swap = it.orientation % 180 != 0;
        float ow = swap ? o.outHeight : o.outWidth, oh = swap ? o.outWidth : o.outHeight;
        // Экран мог быть ещё 0×0 (внешнее открытие до первой раскладки) — берём размеры дисплея.
        if (w <= 0 || h <= 0) {
            DisplayMetrics dm = Resources.getSystem().getDisplayMetrics();
            w = dm.widthPixels;
            h = dm.heightPixels;
        }
        if (w <= 0 || h <= 0) { w = 240; h = 320; }
        // Берём запас для экрана без статус-бара (полноэкранный режим) — обе стороны ≥ вписанного размера.
        float fit = Math.min(w / ow, h / oh);
        if (!(fit > 0f)) fit = 1f; // 0/NaN не должны зациклить подбор sample
        int s = 1;
        while (s < MAX_SAMPLE && s * 2 * fit <= 1f) s *= 2;
        String mime = o.outMimeType;
        boolean alpha = mime != null && (mime.contains("png") || mime.contains("gif") || mime.contains("webp"));
        Bitmap b = null;
        for (int attempt = 0; attempt < 3 && b == null; attempt++) {
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = s;
            d.inPreferredConfig = alpha ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
            try {
                b = decode(it, d);
            } catch (OutOfMemoryError e) {
                s *= 2;
            }
        }
        sample[0] = s;
        return b;
    }

    private Bitmap decode(Media.Item it, BitmapFactory.Options o) throws Exception {
        if (it.path != null && new File(it.path).canRead()) return BitmapFactory.decodeFile(it.path, o);
        InputStream in = cr.openInputStream(it.uri);
        try {
            return BitmapFactory.decodeStream(in, null, o);
        } finally {
            if (in != null) in.close();
        }
    }

    void release() {
        gen++;
        main.removeCallbacks(requestRegion);
        if (base != null) { base.recycle(); base = null; }
        dropRegion();
        io.post(new Runnable() {
            @Override
            public void run() {
                if (decoder != null) decoder.recycle();
                decoder = null;
                decoderFor = null;
            }
        });
    }
}
