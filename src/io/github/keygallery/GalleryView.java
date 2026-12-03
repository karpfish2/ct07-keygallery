package io.github.keygallery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Весь экран — один View: альбомы (2 колонки), сетка (3×3), просмотр, панель-список, подсказки.
 * Состояние хранит GalleryActivity, здесь отрисовка и раскладка.
 */
final class GalleryView extends View {
    static final int S_PERM = 0, S_ALBUMS = 1, S_GRID = 2, S_VIEW = 3, S_EMPTY = 4;
    static final int GRID_COLS = 3, ALBUM_COLS = 2;

    /** Выдвижная панель-список. */
    static final class Sheet {
        String title;
        String[] main = new String[0], value;
        boolean[] adjust;
        int[] ids;
        int sel, top, kind;
        boolean danger; // первый пункт — опасное действие (удаление)

        int size() {
            return main.length;
        }
    }

    ThemeColors t;
    Thumbs thumbs;
    Viewer viewer;
    int screen = S_ALBUMS;
    boolean loading;
    String pickTitle;               // режим выбора (GET_CONTENT/PICK)

    List<Media.Album> albums;
    int albumSel, albumTop;
    Media.Album album;
    int gridSel, gridTop;
    int viewIdx;
    boolean overlay = true, slideshow;
    String pill;                    // «3 / 12», «2×» — на секунду
    Sheet sheet;

    private final float d, baseSp;
    private float sp, fontScale = 1f;
    private String snack;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint img = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF r = new RectF();
    private final Matrix sm = new Matrix();
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("d MMMM yyyy, HH:mm", new Locale("ru"));

    private final Runnable hideSnack = new Runnable() {
        @Override
        public void run() {
            snack = null;
            invalidate();
        }
    };
    private final Runnable hidePill = new Runnable() {
        @Override
        public void run() {
            pill = null;
            invalidate();
        }
    };

    GalleryView(Context c) {
        super(c);
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        d = dm.density;
        baseSp = dm.scaledDensity;
        sp = baseSp;
    }

    void setFontScale(float s) {
        fontScale = s;
        sp = baseSp * s;
        invalidate();
    }

    void showSnack(String s) {
        snack = s;
        removeCallbacks(hideSnack);
        postDelayed(hideSnack, 2200);
        invalidate();
    }

    void showPill(String s) {
        pill = s;
        removeCallbacks(hidePill);
        postDelayed(hidePill, 1200);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (viewer != null) viewer.resize(w, h);
    }

    // ---------------- раскладка (нужна и активити для навигации) ----------------

    float softH() {
        return Math.max(28 * d, 15 * sp * 1.9f);
    }

    float topH() {
        return Math.max(32 * d, 17 * sp * 2.1f);
    }

    private float gap() {
        return Math.max(1, Math.round(2 * d));
    }

    float cell() {
        return (getWidth() - (GRID_COLS - 1) * gap()) / GRID_COLS;
    }

    /** Сколько рядов сетки помещается целиком. */
    int gridRows() {
        float area = getHeight() - topH() - softH();
        return Math.max(1, (int) ((area + gap()) / (cell() + gap())));
    }

    private float albumPad() {
        return 8 * d;
    }

    float albumCover() {
        return (getWidth() - (ALBUM_COLS + 1) * albumPad()) / ALBUM_COLS;
    }

    private float albumRowH() {
        return albumCover() + 15 * sp * 1.25f + 12 * sp * 1.3f + 6 * d;
    }

    int albumRows() {
        float area = getHeight() - topH() - softH() - albumPad();
        return Math.max(1, (int) (area / albumRowH()));
    }

    int gridThumbSize() {
        return Math.min(96, (int) cell());
    }

    int coverSize() {
        return Math.min(160, (int) albumCover());
    }

    // ---------------- текст ----------------

    private float mid(float cy) {
        return cy - (text.ascent() + text.descent()) / 2;
    }

    private void set(Typeface tf, float size, int color) {
        text.setTypeface(tf);
        text.setTextSize(size);
        text.setColor(color);
    }

    private String ellipsize(String s, float max) {
        if (s == null) return "";
        if (text.measureText(s) <= max) return s;
        while (s.length() > 1 && text.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    static String duration(long ms) {
        long s = ms / 1000;
        long h = s / 3600, m = s / 60 % 60;
        s %= 60;
        return h > 0 ? h + ":" + two(m) + ":" + two(s) : m + ":" + two(s);
    }

    private static String two(long v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    String date(long ms) {
        return ms > 0 ? dateFmt.format(new Date(ms)) : "";
    }

    static String files(int n) {
        int m10 = n % 10, m100 = n % 100;
        String w = m10 == 1 && m100 != 11 ? "файл" : m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14) ? "файла" : "файлов";
        return n + " " + w;
    }

    // ---------------- отрисовка ----------------

    @Override
    protected void onDraw(Canvas c) {
        if (t == null) return;
        int w = getWidth(), h = getHeight();
        if (screen == S_VIEW) {
            drawViewer(c, w, h);
        } else {
            c.drawColor(t.surface);
            switch (screen) {
                case S_PERM: drawMessage(c, w, h, Icons.LOCK, "Нет доступа к фото", "Нажмите OK, чтобы разрешить"); break;
                case S_EMPTY: drawMessage(c, w, h, Icons.PHOTO, loading ? "Загрузка…" : "Нет фото и видео",
                        loading ? null : "Снимки с камеры появятся здесь"); break;
                case S_ALBUMS: drawAlbums(c, w, h); break;
                case S_GRID: drawGrid(c, w, h); break;
            }
        }
        if (sheet != null) {
            fill.setColor(t.scrim);
            c.drawRect(0, 0, w, h, fill);
            drawSheet(c, w, h);
        }
        if (screen != S_VIEW || overlay || sheet != null) drawSoftBar(c, w, h);
        if (snack != null) drawSnack(c, w, h);
    }

    private void drawTop(Canvas c, int w, String title, String right) {
        float th = topH();
        set(regular, 14 * sp, t.onSurfaceVariant);
        float rw = right != null ? text.measureText(right) : 0;
        if (right != null) c.drawText(right, w - 12 * d - rw, mid(th / 2), text);
        set(medium, 18 * sp, t.onSurface);
        c.drawText(ellipsize(title, w - 28 * d - rw), 12 * d, mid(th / 2), text);
    }

    private void drawMessage(Canvas c, int w, int h, int icon, String title, String sub) {
        drawTop(c, w, pickTitle != null ? pickTitle : "Галерея", null);
        float cy = (topH() + h - softH()) / 2 - 16 * d;
        float rad = 30 * d;
        fill.setColor(t.secondaryContainer);
        c.drawCircle(w / 2f, cy - 12 * d, rad, fill);
        stroke.setColor(t.onSecondaryContainer);
        Icons.draw(c, icon, w / 2f, cy - 12 * d, 1.5f * d, stroke);
        set(medium, 17 * sp, t.onSurface);
        String s = ellipsize(title, w - 24 * d);
        c.drawText(s, (w - text.measureText(s)) / 2, cy + rad + 14 * sp, text);
        if (sub != null) {
            set(regular, 14 * sp, t.onSurfaceVariant);
            s = ellipsize(sub, w - 24 * d);
            c.drawText(s, (w - text.measureText(s)) / 2, cy + rad + 34 * sp, text);
        }
    }

    // ---- альбомы ----

    private void drawAlbums(Canvas c, int w, int h) {
        drawTop(c, w, pickTitle != null ? pickTitle : "Галерея", null);
        int n = albums.size();
        int rows = albumRows();
        int selRow = albumSel / ALBUM_COLS;
        if (selRow < albumTop) albumTop = selRow;
        if (selRow >= albumTop + rows) albumTop = selRow - rows + 1;
        float pad = albumPad(), cov = albumCover(), rowH = albumRowH();
        float top = topH() + pad / 2, bottom = h - softH();
        c.save();
        c.clipRect(0, topH(), w, bottom);
        for (int i = albumTop * ALBUM_COLS; i < n; i++) {
            int row = i / ALBUM_COLS - albumTop, col = i % ALBUM_COLS;
            float y = top + row * rowH;
            if (y > bottom) break;
            float x = pad + col * (cov + pad);
            Media.Album a = albums.get(i);
            boolean sel = i == albumSel;
            float rad = 16 * d;
            r.set(x, y, x + cov, y + cov);
            if (sel) {
                fill.setColor(t.primary);
                c.drawRoundRect(r.left - 3 * d, r.top - 3 * d, r.right + 3 * d, r.bottom + 3 * d, rad + 3 * d, rad + 3 * d, fill);
                fill.setColor(t.surface);
                c.drawRoundRect(r.left - 1 * d, r.top - 1 * d, r.right + 1 * d, r.bottom + 1 * d, rad + 1 * d, rad + 1 * d, fill);
            }
            Media.Item cover = a.items.isEmpty() ? null : a.items.get(0);
            drawThumb(c, cover, coverSize(), r, rad);
            if (a.kind == Media.Album.VIDEOS) badge(c, r, Icons.VIDEO);
            float ty = y + cov + 15 * sp * 1.15f;
            set(sel ? medium : regular, 15 * sp, sel ? t.primary : t.onSurface);
            c.drawText(ellipsize(a.name, cov), x + 2 * d, ty, text);
            set(regular, 12 * sp, t.onSurfaceVariant);
            c.drawText(files(a.items.size()), x + 2 * d, ty + 12 * sp * 1.35f, text);
        }
        c.restore();
    }

    private void badge(Canvas c, RectF cell, int icon) {
        float rad = 11 * d;
        float bx = cell.right - rad - 5 * d, by = cell.top + rad + 5 * d;
        fill.setColor(0x99000000);
        c.drawCircle(bx, by, rad, fill);
        stroke.setColor(0xFFFFFFFF);
        Icons.draw(c, icon, bx, by, 0.75f * d, stroke);
    }

    /** Миниатюра в прямоугольник со скруглением; заглушка, пока грузится. */
    private void drawThumb(Canvas c, Media.Item it, int size, RectF dst, float rad) {
        Thumbs.Thumb th = it != null ? thumbs.get(it, size) : null;
        if (th == null) {
            fill.setColor(t.surfaceContainerHighest);
            if (rad > 0) c.drawRoundRect(dst, rad, rad, fill);
            else c.drawRect(dst, fill);
            if (it == null || thumbs.failed(it, size)) {
                stroke.setColor(t.onSurfaceVariant);
                Icons.draw(c, it == null ? Icons.PHOTO : Icons.BROKEN, dst.centerX(), dst.centerY(), 0.9f * d, stroke);
            }
            return;
        }
        float s = dst.width() / th.bmp.getWidth();
        if (rad > 0) {
            sm.setScale(s, dst.height() / th.bmp.getHeight());
            sm.postTranslate(dst.left, dst.top);
            th.shader.setLocalMatrix(sm);
            img.setShader(th.shader);
            c.drawRoundRect(dst, rad, rad, img);
            img.setShader(null);
        } else {
            c.drawBitmap(th.bmp, null, dst, img);
        }
    }

    /**
     * Подкачка ряда за экраном. Вызывается до отрисовки видимых: очередь LIFO, поэтому видимые
     * (запрошенные позже, в drawThumb) загрузятся первыми, а этот ряд — следом.
     */
    private void prefetchRow(int from) {
        int n = album.items.size();
        for (int i = Math.min(n, from + GRID_COLS) - 1; i >= from; i--) thumbs.get(album.items.get(i), gridThumbSize());
    }

    // ---- сетка ----

    private void drawGrid(Canvas c, int w, int h) {
        int n = album.items.size();
        drawTop(c, w, album.name, n > 0 ? (gridSel + 1) + "/" + n : null);
        int rows = gridRows();
        int selRow = gridSel / GRID_COLS;
        if (selRow < gridTop) gridTop = selRow;
        if (selRow >= gridTop + rows) gridTop = selRow - rows + 1;
        float g = gap(), cs = cell();
        float top = topH(), bottom = h - softH();
        c.save();
        c.clipRect(0, top, w, bottom);
        int first = gridTop * GRID_COLS;
        int last = Math.min(n, (int) (first + Math.ceil((bottom - top) / (cs + g)) * GRID_COLS));
        prefetchRow(last);
        int size = gridThumbSize();
        for (int i = first; i < last; i++) {
            int row = i / GRID_COLS - gridTop, col = i % GRID_COLS;
            float x = col * (cs + g), y = top + row * (cs + g);
            if (y > bottom) break;
            Media.Item it = album.items.get(i);
            boolean sel = i == gridSel;
            if (sel) {
                fill.setColor(t.secondaryContainer);
                c.drawRect(x, y, x + cs, y + cs, fill);
                float in = 5 * d, rad = 14 * d;
                r.set(x + in, y + in, x + cs - in, y + cs - in);
                drawThumb(c, it, size, r, rad);
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(2.5f * d);
                stroke.setColor(t.primary);
                c.drawRoundRect(r.left - 1.5f * d, r.top - 1.5f * d, r.right + 1.5f * d, r.bottom + 1.5f * d, rad + 1.5f * d, rad + 1.5f * d, stroke);
            } else {
                r.set(x, y, x + cs, y + cs);
                drawThumb(c, it, size, r, 0);
            }
            if (it.video) drawVideoMark(c, r, it);
        }
        // полоса прокрутки
        int totalRows = (n + GRID_COLS - 1) / GRID_COLS;
        if (totalRows > rows) {
            float area = bottom - top;
            float bh = Math.max(16 * d, area * rows / totalRows);
            float by = top + (area - bh) * gridTop / Math.max(1, totalRows - rows);
            fill.setColor(ThemeColors.withAlpha(t.onSurface, 120));
            r.set(w - 3 * d, by + 2 * d, w - 1 * d, by + bh - 2 * d);
            c.drawRoundRect(r, d, d, fill);
        }
        c.restore();
    }

    private void drawVideoMark(Canvas c, RectF cell, Media.Item it) {
        set(medium, 11 * sp, 0xFFFFFFFF);
        String dur = it.duration > 0 ? duration(it.duration) : "";
        float tw = text.measureText(dur);
        float ph = 11 * sp * 1.6f;
        float u = 0.55f * d;
        float pw = tw + 12 * u * 2 + (dur.isEmpty() ? 0 : 3 * d);
        r.set(cell.right - pw - 3 * d, cell.bottom - ph - 3 * d, cell.right - 3 * d, cell.bottom - 3 * d);
        fill.setColor(0x99000000);
        c.drawRoundRect(r, ph / 2, ph / 2, fill);
        stroke.setColor(0xFFFFFFFF);
        Icons.draw(c, Icons.PLAY, r.left + 11 * u + 2 * d, r.centerY(), u, stroke);
        if (!dur.isEmpty()) c.drawText(dur, r.right - tw - 6 * u, mid(r.centerY()), text);
    }

    // ---- просмотр ----

    private void drawViewer(Canvas c, int w, int h) {
        c.drawColor(0xFF000000);
        Media.Item it = viewer.item;
        viewer.draw(c);
        if (it == null) return;
        if (viewer.failed || viewer.loading) {
            set(regular, 15 * sp, 0xFFCCCCCC);
            String s = viewer.failed ? "Не удаётся открыть" : "Загрузка…";
            c.drawText(s, (w - text.measureText(s)) / 2, mid(h / 2f), text);
        }
        if (it.video && !viewer.loading) {
            float rad = 28 * d;
            fill.setColor(t.primaryContainer);
            c.drawCircle(w / 2f, h / 2f, rad, fill);
            fill.setColor(t.onPrimaryContainer);
            Icons.draw(c, Icons.PLAY, w / 2f + 2 * d, h / 2f, 1.5f * d, fill);
        }
        if (overlay && !slideshow) {
            float th = topH() + 14 * sp;
            fill.setColor(0xA0000000);
            c.drawRect(0, 0, w, th, fill);
            set(medium, 15 * sp, 0xFFFFFFFF);
            String pos = album != null && album.items.size() > 1 ? (viewIdx + 1) + "/" + album.items.size() : null;
            float pw = 0;
            if (pos != null) {
                set(regular, 13 * sp, 0xFFDDDDDD);
                pw = text.measureText(pos) + 8 * d;
                c.drawText(pos, w - 10 * d - text.measureText(pos), 10 * d + 15 * sp, text);
            }
            set(medium, 15 * sp, 0xFFFFFFFF);
            c.drawText(ellipsize(it.name, w - 20 * d - pw), 10 * d, 10 * d + 15 * sp, text);
            set(regular, 12 * sp, 0xFFCCCCCC);
            String sub = date(it.date);
            if (it.video && it.duration > 0) sub = duration(it.duration) + (sub.isEmpty() ? "" : " · " + sub);
            c.drawText(ellipsize(sub, w - 20 * d), 10 * d, 10 * d + 15 * sp + 12 * sp * 1.4f, text);
        }
        String p = pill;
        if (viewer.zoomed() && p == null && !slideshow) p = trimZoom(Viewer.ZOOMS[viewer.zoomIdx]);
        if (p != null) {
            set(medium, 13 * sp, t.onPrimaryContainer);
            float tw = text.measureText(p), ph = 13 * sp * 2f;
            float top = overlay && !slideshow ? topH() + 14 * sp + 6 * d : 8 * d;
            r.set((w - tw) / 2 - 12 * d, top, (w + tw) / 2 + 12 * d, top + ph);
            fill.setColor(ThemeColors.withAlpha(t.primaryContainer, 230));
            c.drawRoundRect(r, ph / 2, ph / 2, fill);
            c.drawText(p, (w - tw) / 2, mid(r.centerY()), text);
        }
    }

    static String trimZoom(float z) {
        return (z == (int) z ? String.valueOf((int) z) : String.valueOf(z)).replace('.', ',') + "×";
    }

    // ---- нижняя панель ----

    private void drawSoftBar(Canvas c, int w, int h) {
        float softH = softH(), top = h - softH;
        boolean dark = screen == S_VIEW && sheet == null;
        fill.setColor(sheet != null ? t.surfaceContainerHigh : dark ? 0xA0000000 : t.surface);
        c.drawRect(0, top, w, h, fill);
        String left, center, right;
        if (sheet != null) {
            left = "";
            center = sheet.size() > 0 ? "Выбрать" : "";
            right = "Назад";
        } else {
            left = "Меню";
            right = "Назад";
            switch (screen) {
                case S_PERM: center = "Разрешить"; left = ""; right = "Выход"; break;
                case S_EMPTY: center = ""; right = "Выход"; break;
                case S_ALBUMS: center = "Открыть"; right = "Выход"; break;
                case S_GRID:
                    Media.Item it = album.items.isEmpty() ? null : album.items.get(gridSel);
                    center = pickTitle != null ? "Выбрать" : it != null && it.video ? "Смотреть" : "Открыть";
                    break;
                default:
                    Media.Item vi = viewer.item;
                    center = slideshow ? "Стоп" : vi != null && vi.video ? "Смотреть" : "Скрыть";
                    if (viewer.zoomed()) right = "1×";
            }
        }
        int fg = dark ? 0xFFFFFFFF : t.onSurface;
        set(regular, 15 * sp, fg);
        float base = mid(top + softH / 2);
        c.drawText(left, 8 * d, base, text);
        c.drawText(right, w - 8 * d - text.measureText(right), base, text);
        if (!center.isEmpty()) {
            set(medium, 15 * sp, dark ? 0xFFFFFFFF : t.onSecondaryContainer);
            float cw = text.measureText(center);
            float ph = softH - 8 * d;
            r.set((w - cw) / 2 - 12 * d, top + 4 * d, (w + cw) / 2 + 12 * d, top + 4 * d + ph);
            fill.setColor(dark ? 0x40FFFFFF : t.secondaryContainer);
            c.drawRoundRect(r, ph / 2, ph / 2, fill);
            c.drawText(center, (w - cw) / 2, base, text);
        }
    }

    // ---- панель-список ----

    private void drawSheet(Canvas c, int w, int h) {
        Sheet s = sheet;
        float rowH = 34 * sp / baseSp * d;
        float titleH = 40 * d * fontScale;
        float bottom = h - softH();
        float maxList = h * 0.82f - softH() - titleH;
        int visible = Math.max(1, (int) (maxList / rowH));
        int rows = Math.min(visible, Math.max(1, s.size()));
        if (s.sel < s.top) s.top = s.sel;
        if (s.sel >= s.top + visible) s.top = s.sel - visible + 1;
        float top = bottom - titleH - rows * rowH - 8 * d;
        float rad = 24 * d;

        fill.setColor(t.surfaceContainerHigh);
        r.set(0, top, w, bottom + rad);
        c.drawRoundRect(r, rad, rad, fill);

        set(medium, 17 * sp, t.onSurface);
        float tb = mid(top + titleH / 2) + 2 * d;
        String pos = s.size() > visible ? (s.sel + 1) + "/" + s.size() : null;
        float posW = 0;
        if (pos != null) {
            set(regular, 13 * sp, t.onSurfaceVariant);
            posW = text.measureText(pos) + 8 * d;
            c.drawText(pos, w - 20 * d - text.measureText(pos), tb, text);
        }
        set(medium, 17 * sp, t.onSurface);
        c.drawText(ellipsize(s.title, w - 40 * d - posW), 20 * d, tb, text);
        float y = top + titleH;
        for (int k = s.top; k < Math.min(s.size(), s.top + visible); k++, y += rowH) {
            boolean sel = k == s.sel;
            boolean danger = s.danger && k == 0;
            if (sel) {
                fill.setColor(danger ? t.error : t.primaryContainer);
                r.set(8 * d, y + 2 * d, w - 8 * d, y + rowH - 2 * d);
                c.drawRoundRect(r, (rowH - 4 * d) / 2, (rowH - 4 * d) / 2, fill);
            }
            int onSel = danger ? (t.dark ? 0xFF601410 : 0xFFFFFFFF) : t.onPrimaryContainer;
            float left = 20 * d, right = w - 20 * d;
            String val = s.value != null ? s.value[k] : null;
            if (val != null) {
                if (sel && s.adjust != null && s.adjust[k]) val = "‹ " + val + " ›";
                set(regular, 14 * sp, sel ? onSel : t.onSurfaceVariant);
                val = ellipsize(val, (right - left) * 0.62f);
                float vw = text.measureText(val);
                c.drawText(val, right - vw, mid(y + rowH / 2), text);
                right -= vw + 8 * d;
            }
            set(sel ? medium : regular, 16 * sp, sel ? onSel : danger ? t.error : t.onSurface);
            c.drawText(ellipsize(s.main[k], right - left), left, mid(y + rowH / 2), text);
        }
    }

    private void drawSnack(Canvas c, int w, int h) {
        set(regular, 14 * sp, t.surface);
        String s = ellipsize(snack, w - 48 * d);
        float tw = text.measureText(s);
        float ch = 14 * sp * 2.2f;
        float bottom = h - softH() - 8 * d;
        r.set((w - tw) / 2 - 16 * d, bottom - ch, (w + tw) / 2 + 16 * d, bottom);
        fill.setColor(t.onSurface);
        c.drawRoundRect(r, ch / 2, ch / 2, fill);
        c.drawText(s, (w - tw) / 2, mid(r.centerY()), text);
    }
}
