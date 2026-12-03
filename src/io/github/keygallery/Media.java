package io.github.keygallery;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.ExifInterface;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/** Фото и видео из MediaStore, сгруппированные по папкам. */
final class Media {

    static final class Item {
        long id = -1;            // -1 — файл не из MediaStore (открыт по ссылке)
        boolean video;
        Uri uri;
        String path, name, mime, bucket;
        long bucketId, date, size, duration;
        int width, height, orientation;

        Uri contentUri() {
            return uri;
        }

        boolean isJpeg() {
            return mime != null ? mime.equals("image/jpeg") || mime.equals("image/jpg")
                    : path != null && path.toLowerCase(Locale.ROOT).matches(".*\\.jpe?g$");
        }

        String key() {
            return (video ? "v" : "i") + (id >= 0 ? String.valueOf(id) : String.valueOf(uri));
        }
    }

    static final class Album {
        static final int ALL = 1, VIDEOS = 2, BUCKET = 0;
        int kind;
        long bucketId;
        String name;
        final List<Item> items = new ArrayList<>();
    }

    static final Uri IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    static final Uri VIDEOS = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;

    private static final String[] IMG_COLS = {
            "_id", "_data", "_display_name", "mime_type", "bucket_id", "bucket_display_name",
            "datetaken", "date_modified", "_size", "width", "height", "orientation",
    };
    private static final String[] VID_COLS = {
            "_id", "_data", "_display_name", "mime_type", "bucket_id", "bucket_display_name",
            "datetaken", "date_modified", "_size", "width", "height", "duration",
    };

    private Media() {}

    /** Все альбомы: «Все», «Видео» (если есть), затем папки — «Камера» первой, дальше по свежести. */
    static List<Album> load(Context c, boolean images, boolean videos, boolean oldFirst) {
        ContentResolver cr = c.getContentResolver();
        List<Item> all = new ArrayList<>();
        if (images) query(cr, IMAGES, IMG_COLS, false, null, null, all);
        if (videos) query(cr, VIDEOS, VID_COLS, true, null, null, all);
        sort(all, oldFirst);

        HashMap<Long, Album> byBucket = new HashMap<>();
        List<Album> buckets = new ArrayList<>();
        Album vids = new Album();
        vids.kind = Album.VIDEOS;
        vids.name = "Видео";
        for (Item it : all) {
            Album a = byBucket.get(it.bucketId);
            if (a == null) {
                a = new Album();
                a.kind = Album.BUCKET;
                a.bucketId = it.bucketId;
                a.name = niceName(it.bucket, it.path);
                byBucket.put(it.bucketId, a);
                buckets.add(a);
            }
            a.items.add(it);
            if (it.video) vids.items.add(it);
        }
        // Порядок папок: камера, потом по самому свежему снимку.
        Collections.sort(buckets, new Comparator<Album>() {
            @Override
            public int compare(Album x, Album y) {
                boolean cx = isCamera(x), cy = isCamera(y);
                if (cx != cy) return cx ? -1 : 1;
                return Long.compare(newest(y), newest(x));
            }
        });
        List<Album> out = new ArrayList<>();
        if (images && videos && buckets.size() > 1) {
            Album a = new Album();
            a.kind = Album.ALL;
            a.name = "Все";
            a.items.addAll(all);
            out.add(a);
        }
        if (images && !vids.items.isEmpty()) out.add(vids);
        out.addAll(buckets);
        return out;
    }

    private static long newest(Album a) {
        long m = 0;
        for (Item it : a.items) m = Math.max(m, it.date);
        return m;
    }

    private static boolean isCamera(Album a) {
        if (a.items.isEmpty()) return false;
        String p = a.items.get(0).path;
        return p != null && p.contains("/DCIM/Camera/");
    }

    static void sort(List<Item> list, final boolean oldFirst) {
        Collections.sort(list, new Comparator<Item>() {
            @Override
            public int compare(Item x, Item y) {
                int r = Long.compare(y.date, x.date);
                if (r == 0) r = Long.compare(y.id, x.id);
                return oldFirst ? -r : r;
            }
        });
    }

    private static String niceName(String bucket, String path) {
        if (bucket == null || bucket.isEmpty()) {
            if (path == null) return "Без папки";
            File parent = new File(path).getParentFile();
            bucket = parent != null ? parent.getName() : "Без папки";
        }
        switch (bucket.toLowerCase(Locale.ROOT)) {
            case "camera": return "Камера";
            case "screenshots": return "Скриншоты";
            case "download": case "downloads": return "Загрузки";
            case "pictures": return "Изображения";
            case "movies": return "Фильмы";
            case "bluetooth": return "Bluetooth";
            case "wallpaper": case "wallpapers": return "Обои";
            case "dcim": return "DCIM";
            default: return bucket;
        }
    }

    private static void query(ContentResolver cr, Uri base, String[] cols, boolean video,
                              String sel, String[] args, List<Item> out) {
        Cursor q = null;
        try {
            q = cr.query(base, cols, sel, args, null);
            if (q == null) return;
            while (q.moveToNext()) {
                Item it = new Item();
                it.video = video;
                it.id = q.getLong(0);
                it.uri = ContentUris.withAppendedId(base, it.id);
                it.path = q.getString(1);
                it.name = q.getString(2);
                it.mime = q.getString(3);
                it.bucketId = q.getLong(4);
                it.bucket = q.getString(5);
                long taken = q.getLong(6);
                it.date = taken > 0 ? taken : q.getLong(7) * 1000;
                it.size = q.getLong(8);
                it.width = q.getInt(9);
                it.height = q.getInt(10);
                if (video) it.duration = q.getLong(11);
                else it.orientation = norm(q.getInt(11));
                if (it.name == null && it.path != null) it.name = new File(it.path).getName();
                out.add(it);
            }
        } catch (Exception ignored) {
            // нет доступа к памяти или провайдер недоступен — пустой список
        } finally {
            if (q != null) q.close();
        }
    }

    static int norm(int deg) {
        return ((deg % 360) + 360) % 360 / 90 * 90;
    }

    /** Элемент по ссылке из чужого приложения: content://media/…, file://…, любой content://. */
    static Item resolve(Context c, Uri uri, String type) {
        ContentResolver cr = c.getContentResolver();
        List<Item> found = new ArrayList<>();
        String s = uri.toString();
        if ("media".equals(uri.getAuthority())) {
            boolean video = s.contains("/video/");
            try {
                long id = ContentUris.parseId(uri);
                query(cr, video ? VIDEOS : IMAGES, video ? VID_COLS : IMG_COLS, video, "_id=?",
                        new String[]{String.valueOf(id)}, found);
            } catch (Exception ignored) {
            }
        } else if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            String[] a = {uri.getPath()};
            query(cr, IMAGES, IMG_COLS, false, "_data=?", a, found);
            if (found.isEmpty()) query(cr, VIDEOS, VID_COLS, true, "_data=?", a, found);
        }
        if (!found.isEmpty()) return found.get(0);

        Item it = new Item();
        it.uri = uri;
        it.mime = type != null ? type : cr.getType(uri);
        it.video = it.mime != null && it.mime.startsWith("video/");
        if ("file".equals(uri.getScheme())) {
            it.path = uri.getPath();
            File f = new File(it.path);
            it.name = f.getName();
            it.size = f.length();
            it.date = f.lastModified();
            File parent = f.getParentFile();
            it.bucket = parent != null ? parent.getName() : null;
        } else {
            Cursor q = null;
            try {
                q = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null);
                if (q != null && q.moveToFirst()) {
                    it.name = q.getString(0);
                    it.size = q.getLong(1);
                }
            } catch (Exception ignored) {
            } finally {
                if (q != null) q.close();
            }
        }
        if (it.name == null) it.name = uri.getLastPathSegment();
        if (it.path != null && !it.video) it.orientation = exifOrientation(it.path);
        return it;
    }

    static int exifOrientation(String path) {
        try {
            switch (new ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                case ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case ExifInterface.ORIENTATION_ROTATE_270: return 270;
                default: return 0;
            }
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * Поворот без перекодирования: EXIF-ориентация в JPEG (если можно) + колонка orientation в MediaStore,
     * как делала стоковая Gallery2. Возвращает false, если не удалось ничего записать.
     */
    static boolean rotate(Context c, Item it, int delta) {
        int deg = norm(it.orientation + delta);
        boolean ok = false;
        if (it.path != null && it.isJpeg()) {
            try {
                ExifInterface e = new ExifInterface(it.path);
                int v = deg == 90 ? ExifInterface.ORIENTATION_ROTATE_90
                        : deg == 180 ? ExifInterface.ORIENTATION_ROTATE_180
                        : deg == 270 ? ExifInterface.ORIENTATION_ROTATE_270 : ExifInterface.ORIENTATION_NORMAL;
                e.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(v));
                e.saveAttributes();
                ok = true;
            } catch (Exception ignored) {
            }
        }
        if (it.id >= 0 && !it.video) {
            try {
                ContentValues v = new ContentValues();
                v.put("orientation", deg);
                ok |= c.getContentResolver().update(it.uri, v, null, null) > 0;
            } catch (Exception ignored) {
            }
        }
        if (ok) it.orientation = deg;
        return ok;
    }

    /** Удаление через MediaStore (провайдер стирает и файл), затем страховочно — сам файл. */
    static boolean delete(Context c, Item it) {
        boolean ok = false;
        try {
            if (it.id >= 0) ok = c.getContentResolver().delete(it.uri, null, null) > 0;
        } catch (Exception ignored) {
        }
        if (it.path != null) {
            File f = new File(it.path);
            if (f.exists()) ok = f.delete();
            else ok = true;
        }
        return ok;
    }
}
