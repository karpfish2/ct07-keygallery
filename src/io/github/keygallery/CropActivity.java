package io.github.keygallery;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.provider.MediaStore;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * com.android.camera.action.CROP — нужен Контактам для фото контакта (раньше это делала Gallery2).
 * Рамка двигается стрелками, * / # — меньше/больше, OK — готово, правая софт — отмена.
 * Поддержаны экстры aspectX/aspectY, outputX/outputY, output (EXTRA_OUTPUT), return-data, outputFormat.
 */
public final class CropActivity extends Activity {
    private CropView view;
    private final Handler h = new Handler();
    private File tmp;
    private int rw, rh, orient, ax, ay, outX, outY;
    private Bitmap base;
    private final RectF crop = new RectF(); // в oriented-координатах
    private boolean busy = true, failed;
    private int downCode = -1;

    private final ContentObserver mouseObserver = new ContentObserver(h) {
        @Override
        public void onChange(boolean self) {
            MouseMode.removeSelf(CropActivity.this);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        Intent i = getIntent();
        Bundle x = i.getExtras();
        ax = x != null ? x.getInt("aspectX", 0) : 0;
        ay = x != null ? x.getInt("aspectY", 0) : 0;
        if (ax <= 0 || ay <= 0) { ax = 1; ay = 1; }
        outX = x != null ? x.getInt("outputX", 0) : 0;
        outY = x != null ? x.getInt("outputY", 0) : 0;
        Store st = new Store(this);
        view = new CropView(this, ThemeColors.from(ThemeColors.SEEDS[st.seed], true));
        view.setFocusable(false);
        setContentView(view);
        setResult(RESULT_CANCELED);
        final Uri src = i.getData();
        if (src == null) { finish(); return; }
        new Thread(new Runnable() {
            @Override
            public void run() {
                load(src);
            }
        }, "crop").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        MouseMode.removeSelf(this);
        getContentResolver().registerContentObserver(MouseMode.URI, false, mouseObserver);
    }

    @Override
    protected void onPause() {
        super.onPause();
        getContentResolver().unregisterContentObserver(mouseObserver);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (tmp != null) tmp.delete();
        if (base != null) base.recycle();
    }

    // ---------------- загрузка ----------------

    /** Копия во временный файл: так доступны EXIF и BitmapRegionDecoder для любого content://. */
    private void load(Uri src) {
        Bitmap b = null;
        try {
            tmp = new File(getCacheDir(), "crop_src");
            InputStream in = getContentResolver().openInputStream(src);
            OutputStream out = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                in.close();
                out.close();
            }
            orient = Media.exifOrientation(tmp.getPath());
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(tmp.getPath(), o);
            rw = o.outWidth;
            rh = o.outHeight;
            if (rw > 0 && rh > 0) {
                int s = 1;
                while (Math.max(rw, rh) / (s * 2) >= 400) s *= 2;
                BitmapFactory.Options d = new BitmapFactory.Options();
                d.inSampleSize = s;
                d.inPreferredConfig = Bitmap.Config.RGB_565;
                b = BitmapFactory.decodeFile(tmp.getPath(), d);
            }
        } catch (Throwable ignored) {
        }
        final Bitmap fb = b;
        h.post(new Runnable() {
            @Override
            public void run() {
                busy = false;
                if (fb == null) { failed = true; view.invalidate(); return; }
                base = fb;
                float w = ow(), hh = oh();
                float cw = Math.min(w, hh * ax / ay) * 0.9f;
                float ch = cw * ay / ax;
                crop.set((w - cw) / 2, (hh - ch) / 2, (w + cw) / 2, (hh + ch) / 2);
                view.invalidate();
            }
        });
    }

    private float ow() {
        return orient % 180 == 0 ? rw : rh;
    }

    private float oh() {
        return orient % 180 == 0 ? rh : rw;
    }

    /** raw → oriented. */
    private void orientMatrix(Matrix m) {
        m.reset();
        m.postRotate(orient);
        switch (orient) {
            case 90: m.postTranslate(rh, 0); break;
            case 180: m.postTranslate(rw, rh); break;
            case 270: m.postTranslate(0, rw); break;
        }
    }

    // ---------------- клавиши ----------------

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (e.getRepeatCount() == 0) downCode = code;
        if (base != null && !busy) {
            float step = Math.min(ow(), oh()) * 0.05f;
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_LEFT: move(-step, 0); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT: move(step, 0); return true;
                case KeyEvent.KEYCODE_DPAD_UP: move(0, -step); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: move(0, step); return true;
                case KeyEvent.KEYCODE_POUND: resize(1.1f); return true;
                case KeyEvent.KEYCODE_STAR: resize(1 / 1.1f); return true;
            }
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_SOFT_RIGHT:
            case KeyEvent.KEYCODE_MENU: case KeyEvent.KEYCODE_SOFT_LEFT: case KeyEvent.KEYCODE_CALL:
                return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        boolean mine = code == downCode;
        if (mine) downCode = -1;
        switch (code) {
            case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (mine && !busy) finish();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                if (mine && base != null && !busy) save();
                return true;
            case KeyEvent.KEYCODE_MENU: case KeyEvent.KEYCODE_SOFT_LEFT: case KeyEvent.KEYCODE_CALL:
                return true;
        }
        return super.onKeyUp(code, e);
    }

    private void move(float dx, float dy) {
        dx = Math.max(-crop.left, Math.min(ow() - crop.right, dx));
        dy = Math.max(-crop.top, Math.min(oh() - crop.bottom, dy));
        crop.offset(dx, dy);
        view.invalidate();
    }

    private void resize(float k) {
        float cw = crop.width() * k;
        float max = Math.min(ow(), oh() * ax / ay), min = Math.min(ow(), oh()) * 0.15f;
        cw = Math.max(min, Math.min(max, cw));
        float ch = cw * ay / ax;
        float cx = crop.centerX(), cy = crop.centerY();
        crop.set(cx - cw / 2, cy - ch / 2, cx + cw / 2, cy + ch / 2);
        move(0, 0); // вернуть в границы
        if (crop.left < 0) crop.offset(-crop.left, 0);
        if (crop.top < 0) crop.offset(0, -crop.top);
        if (crop.right > ow()) crop.offset(ow() - crop.right, 0);
        if (crop.bottom > oh()) crop.offset(0, oh() - crop.bottom);
        view.invalidate();
    }

    // ---------------- сохранение ----------------

    private void save() {
        busy = true;
        view.invalidate();
        final RectF c = new RectF(crop);
        final Intent in = getIntent();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Intent result = new Intent();
                boolean ok = false;
                try {
                    Bitmap out = cropBitmap(c);
                    Uri dst = in.getParcelableExtra(MediaStore.EXTRA_OUTPUT);
                    String fmt = in.getStringExtra("outputFormat");
                    Bitmap.CompressFormat cf = fmt != null && fmt.toUpperCase().contains("PNG")
                            ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG;
                    if (dst != null) {
                        OutputStream os = getContentResolver().openOutputStream(dst);
                        try {
                            ok = out.compress(cf, 90, os);
                        } finally {
                            if (os != null) os.close();
                        }
                        result.setData(dst);
                    }
                    if (dst == null || in.getBooleanExtra("return-data", false)) {
                        // через Binder — только маленькая картинка
                        Bitmap small = out;
                        int m = Math.max(out.getWidth(), out.getHeight());
                        if (m > 256) small = Bitmap.createScaledBitmap(out, out.getWidth() * 256 / m, out.getHeight() * 256 / m, true);
                        result.putExtra("data", small);
                        ok = true;
                    }
                } catch (Throwable ignored) {
                }
                final boolean fok = ok;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (fok) {
                            setResult(RESULT_OK, result);
                            finish();
                        } else {
                            busy = false;
                            failed = true;
                            view.invalidate();
                        }
                    }
                });
            }
        }, "crop-save").start();
    }

    private Bitmap cropBitmap(RectF c) throws Exception {
        Matrix o = new Matrix(), inv = new Matrix();
        orientMatrix(o);
        o.invert(inv);
        RectF rawF = new RectF(c);
        inv.mapRect(rawF);
        Rect raw = new Rect();
        rawF.round(raw);
        raw.intersect(0, 0, rw, rh);
        int tw, th;
        if (outX > 0 && outY > 0) { tw = outX; th = outY; }
        else {
            float k = Math.min(1f, 1024f / Math.max(c.width(), c.height()));
            tw = Math.max(1, Math.round(c.width() * k));
            th = Math.max(1, Math.round(c.height() * k));
        }
        int s = 1;
        float need = Math.max(tw / c.width(), th / c.height()); // во сколько раз уменьшаем
        while (need * s * 2 <= 1f) s *= 2;
        BitmapRegionDecoder dec = BitmapRegionDecoder.newInstance(tmp.getPath(), false);
        Bitmap part;
        try {
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = s;
            part = dec.decodeRegion(raw, opt);
        } finally {
            dec.recycle();
        }
        Bitmap out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Matrix m = new Matrix();
        // part (сэмплированный raw-фрагмент) → raw → oriented → выход
        m.setScale(raw.width() / (float) part.getWidth(), raw.height() / (float) part.getHeight());
        m.postTranslate(raw.left, raw.top);
        m.postConcat(o);
        m.postTranslate(-c.left, -c.top);
        m.postScale(tw / c.width(), th / c.height());
        cv.drawBitmap(part, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        part.recycle();
        return out;
    }

    // ---------------- отрисовка ----------------

    private final class CropView extends View {
        final ThemeColors t;
        final float d, sp;
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), img = new Paint(Paint.FILTER_BITMAP_FLAG);
        final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final Matrix m = new Matrix(), o = new Matrix();
        final RectF r = new RectF();

        CropView(Context c, ThemeColors t) {
            super(c);
            this.t = t;
            d = c.getResources().getDisplayMetrics().density;
            sp = c.getResources().getDisplayMetrics().scaledDensity;
        }

        private float mid(float cy) {
            return cy - (text.ascent() + text.descent()) / 2;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), hh = getHeight();
            c.drawColor(0xFF000000);
            float softH = Math.max(28 * d, 15 * sp * 1.9f), top = 15 * sp * 2f;
            float aw = w - 16 * d, ah = hh - softH - top - 8 * d;
            text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            text.setTextSize(13 * sp);
            text.setColor(0xFFDDDDDD);
            String hint = failed ? "Не удалось открыть или сохранить" : busy ? "Подождите…" : "Стрелки — сдвиг, * # — размер";
            c.drawText(hint, (w - text.measureText(hint)) / 2, mid(top / 2), text);
            if (base != null) {
                float s = Math.min(aw / ow(), ah / oh());
                float ox = (w - ow() * s) / 2, oy = top + (ah - oh() * s) / 2 + 4 * d;
                orientMatrix(o);
                m.setScale(rw / (float) base.getWidth(), rh / (float) base.getHeight());
                m.postConcat(o);
                m.postScale(s, s);
                m.postTranslate(ox, oy);
                c.drawBitmap(base, m, img);
                r.set(ox + crop.left * s, oy + crop.top * s, ox + crop.right * s, oy + crop.bottom * s);
                fill.setStyle(Paint.Style.FILL);
                fill.setColor(0x99000000);
                float il = ox, it = oy, ir = ox + ow() * s, ib = oy + oh() * s;
                c.drawRect(il, it, ir, r.top, fill);
                c.drawRect(il, r.bottom, ir, ib, fill);
                c.drawRect(il, r.top, r.left, r.bottom, fill);
                c.drawRect(r.right, r.top, ir, r.bottom, fill);
                fill.setStyle(Paint.Style.STROKE);
                fill.setStrokeWidth(2 * d);
                fill.setColor(t.primary);
                c.drawRect(r, fill);
                fill.setStyle(Paint.Style.FILL);
                float k = 4 * d;
                c.drawCircle(r.left, r.top, k, fill);
                c.drawCircle(r.right, r.top, k, fill);
                c.drawCircle(r.left, r.bottom, k, fill);
                c.drawCircle(r.right, r.bottom, k, fill);
            }
            float st = hh - softH;
            text.setTextSize(15 * sp);
            text.setColor(0xFFFFFFFF);
            float base2 = mid(st + softH / 2);
            String right = "Отмена";
            c.drawText(right, w - 8 * d - text.measureText(right), base2, text);
            if (!busy && CropActivity.this.base != null) {
                String center = "Готово";
                text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                float cw = text.measureText(center), ph = softH - 8 * d;
                r.set((w - cw) / 2 - 12 * d, st + 4 * d, (w + cw) / 2 + 12 * d, st + 4 * d + ph);
                fill.setColor(t.primaryContainer);
                c.drawRoundRect(r, ph / 2, ph / 2, fill);
                text.setColor(t.onPrimaryContainer);
                c.drawText(center, (w - cw) / 2, base2, text);
            }
        }
    }
}
