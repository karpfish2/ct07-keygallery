package io.github.keygallery;

import android.Manifest;
import android.app.Activity;
import android.app.WallpaperManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Галерея для кнопочного CT07.
 * Альбомы → сетка 3×3 (цифры 1–9 открывают ячейку) → просмотр (←/→ листать, * / # масштаб, 1/3 поворот).
 * Левая софт — меню, правая софт — назад, зелёная — отправить, долгое OK — меню.
 */
public final class GalleryActivity extends Activity {
    private static final int MODE_NORMAL = 0, MODE_EXTERNAL = 1, MODE_PICK = 2;
    private static final int SHEET_MENU = 1, SHEET_SETTINGS = 2, SHEET_INFO = 3, SHEET_DELETE = 4;
    private static final int M_SLIDESHOW = 0, M_ROT_R = 1, M_ROT_L = 2, M_INFO = 3, M_SHARE = 4,
            M_WALLPAPER = 5, M_DELETE = 6, M_SETTINGS = 7;
    private static final int P_SORT = 0, P_COLOR = 1, P_THEME = 2, P_FONT = 3, P_SLIDE = 4;
    private static final int REQ_PERM = 1;

    private GalleryView view;
    private Store st;
    private Thumbs thumbs;
    private Viewer viewer;
    private HandlerThread ioThread;
    private Handler io;
    private final Handler h = new Handler();

    private int mode = MODE_NORMAL;
    private boolean wantImages = true, wantVideos = true;
    private int loadGen;
    private boolean dirty, resumed, observing;
    private int downCode = -1, swallowUp = -1;
    private boolean okDown;

    private final Runnable redraw = new Runnable() {
        @Override
        public void run() {
            view.invalidate();
        }
    };

    private final ContentObserver mouseObserver = new ContentObserver(h) {
        @Override
        public void onChange(boolean self) {
            MouseMode.removeSelf(GalleryActivity.this);
        }
    };

    private final ContentObserver mediaObserver = new ContentObserver(h) {
        @Override
        public void onChange(boolean self) {
            dirty = true;
            if (resumed) {
                h.removeCallbacks(reloadLater);
                h.postDelayed(reloadLater, 700);
            }
        }
    };

    private final Runnable reloadLater = new Runnable() {
        @Override
        public void run() {
            reload();
        }
    };

    private final Runnable hideOverlay = new Runnable() {
        @Override
        public void run() {
            if (view.screen == GalleryView.S_VIEW && view.sheet == null) {
                view.overlay = false;
                view.invalidate();
            }
        }
    };

    private final Runnable slideNext = new Runnable() {
        @Override
        public void run() {
            if (!view.slideshow || view.album == null) return;
            nextPhoto();
            h.postDelayed(this, Store.SLIDE[st.slide] * 1000L);
            view.invalidate();
        }
    };

    /** Следующее фото по кругу (видео пропускаем). */
    private void nextPhoto() {
        int n = view.album.items.size();
        for (int k = 1; k <= n; k++) {
            int i = (view.viewIdx + k) % n;
            if (!view.album.items.get(i).video) {
                view.viewIdx = i;
                viewer.open(view.album.items.get(i), view.getWidth(), view.getHeight());
                return;
            }
        }
    }

    // ---------------- жизненный цикл ----------------

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        st = new Store(this);
        ioThread = new HandlerThread("io");
        ioThread.start();
        io = new Handler(ioThread.getLooper());
        view = new GalleryView(this);
        view.setFocusable(false); // все клавиши приходят в onKeyDown активити
        setContentView(view);
        thumbs = new Thumbs(getContentResolver(), redraw);
        viewer = new Viewer(getContentResolver(), io, redraw);
        view.thumbs = thumbs;
        view.viewer = viewer;
        view.setFontScale(Store.FONT[st.font]);
        applyTheme();
        handleIntent(getIntent());
    }

    private boolean hasPerm() {
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void handleIntent(Intent i) {
        String a = i.getAction();
        Uri data = i.getData();
        String type = i.getType();
        if (Intent.ACTION_GET_CONTENT.equals(a) || Intent.ACTION_PICK.equals(a)) {
            mode = MODE_PICK;
            String t = type != null ? type : data != null ? data.toString() : "";
            boolean video = t.startsWith("video/") || t.endsWith("/video") || t.contains("/video/");
            boolean image = t.startsWith("image/") || t.endsWith("/image") || t.contains("/images/");
            wantVideos = video || !image;
            wantImages = image || !video;
            view.pickTitle = wantImages && wantVideos ? "Выберите файл" : wantVideos ? "Выберите видео" : "Выберите фото";
            setResult(RESULT_CANCELED);
        } else if (data != null && (Intent.ACTION_VIEW.equals(a) || "com.android.camera.action.REVIEW".equals(a))) {
            mode = MODE_EXTERNAL;
            openExternal(data, type);
            return;
        }
        if (hasPerm()) startLoading();
        else view.screen = GalleryView.S_PERM;
    }

    private void startLoading() {
        if (!observing) {
            observing = true;
            getContentResolver().registerContentObserver(Media.IMAGES, true, mediaObserver);
            getContentResolver().registerContentObserver(Media.VIDEOS, true, mediaObserver);
        }
        if (mode != MODE_EXTERNAL && view.albums == null) {
            view.screen = GalleryView.S_EMPTY;
            view.loading = true;
        }
        reload();
    }

    /** Файл от камеры/файлового менеджера/MMS: сразу показываем его, соседей по папке — после загрузки. */
    private void openExternal(final Uri uri, final String type) {
        view.screen = GalleryView.S_VIEW;
        setFullscreen(true);
        io.post(new Runnable() {
            @Override
            public void run() {
                final Media.Item it = Media.resolve(GalleryActivity.this, uri, type);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        if (it.video) {
                            playVideo(it);
                            finish();
                            return;
                        }
                        Media.Album single = new Media.Album();
                        single.name = it.bucket != null ? it.bucket : "";
                        single.items.add(it);
                        view.album = single;
                        view.viewIdx = 0;
                        enterViewer(0);
                        if (it.id >= 0 && hasPerm()) startLoading();
                    }
                });
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        MouseMode.removeSelf(this);
        getContentResolver().registerContentObserver(MouseMode.URI, false, mouseObserver);
        if (view.screen == GalleryView.S_PERM && hasPerm()) startLoading();
        else if (dirty) reload();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        getContentResolver().unregisterContentObserver(mouseObserver);
        if (view.slideshow) stopSlideshow();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (observing) getContentResolver().unregisterContentObserver(mediaObserver);
        h.removeCallbacksAndMessages(null);
        thumbs.quit();
        viewer.release();
        ioThread.quitSafely();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) thumbs.trim();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req == REQ_PERM && hasPerm()) startLoading();
        else view.showSnack("Доступ не выдан");
        view.invalidate();
    }

    private void applyTheme() {
        ThemeColors t = ThemeColors.from(ThemeColors.SEEDS[st.seed], st.dark);
        view.t = t;
        Window w = getWindow();
        w.setStatusBarColor(t.surface);
        w.setNavigationBarColor(t.surface);
        w.getDecorView().setSystemUiVisibility(st.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        view.invalidate();
    }

    private void setFullscreen(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
    }

    // ---------------- загрузка ----------------

    private void reload() {
        dirty = false;
        final int g = ++loadGen;
        final boolean img = wantImages, vid = wantVideos, old = st.oldFirst;
        io.post(new Runnable() {
            @Override
            public void run() {
                final List<Media.Album> list = Media.load(GalleryActivity.this, img, vid, old);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (g == loadGen && !isFinishing()) applyAlbums(list);
                    }
                });
            }
        });
    }

    private static boolean sameAlbum(Media.Album a, Media.Album b) {
        return a != null && b != null && a.kind == b.kind && a.bucketId == b.bucketId;
    }

    private static int indexOf(Media.Album a, String key) {
        if (key == null) return -1;
        for (int i = 0; i < a.items.size(); i++) if (a.items.get(i).key().equals(key)) return i;
        return -1;
    }

    private void applyAlbums(List<Media.Album> list) {
        view.loading = false;
        Media.Album oldAlbum = view.album;
        String gridKey = oldAlbum != null && view.gridSel < oldAlbum.items.size() ? oldAlbum.items.get(view.gridSel).key() : null;
        String viewKey = viewer.item != null ? viewer.item.key() : null;
        view.albums = list;

        if (mode == MODE_EXTERNAL) {
            if (viewer.item == null || viewer.item.id < 0) return;
            // соседи — та же папка
            for (Media.Album a : list) {
                if (a.kind != Media.Album.BUCKET || a.bucketId != viewer.item.bucketId) continue;
                int i = indexOf(a, viewKey);
                if (i >= 0) {
                    a.items.set(i, viewer.item); // тот же объект, что открыт в просмотре
                    view.album = a;
                    view.viewIdx = i;
                }
                break;
            }
            view.invalidate();
            return;
        }

        if (list.isEmpty()) {
            if (view.screen == GalleryView.S_VIEW) leaveViewer();
            view.album = null;
            view.screen = GalleryView.S_EMPTY;
            view.invalidate();
            return;
        }
        view.albumSel = Math.min(view.albumSel, list.size() - 1);

        Media.Album found = null;
        for (Media.Album a : list) if (sameAlbum(a, oldAlbum)) { found = a; break; }

        switch (view.screen) {
            case GalleryView.S_EMPTY:
            case GalleryView.S_PERM:
                if (list.size() == 1) enterGrid(list.get(0));
                else view.screen = GalleryView.S_ALBUMS;
                break;
            case GalleryView.S_GRID:
                if (found == null) {
                    if (list.size() == 1) enterGrid(list.get(0));
                    else view.screen = GalleryView.S_ALBUMS;
                } else {
                    view.album = found;
                    int i = indexOf(found, gridKey);
                    view.gridSel = i >= 0 ? i : Math.min(view.gridSel, found.items.size() - 1);
                }
                break;
            case GalleryView.S_VIEW:
                if (found == null) {
                    leaveViewer();
                    view.screen = list.size() == 1 ? GalleryView.S_GRID : GalleryView.S_ALBUMS;
                    if (list.size() == 1) enterGrid(list.get(0));
                } else {
                    view.album = found;
                    int i = indexOf(found, viewKey);
                    if (i >= 0) {
                        found.items.set(i, viewer.item);
                        view.viewIdx = i;
                    } else {
                        view.viewIdx = Math.min(view.viewIdx, found.items.size() - 1);
                        viewer.open(found.items.get(view.viewIdx), view.getWidth(), view.getHeight());
                    }
                }
                break;
            default:
                if (found != null) view.album = found;
        }
        view.invalidate();
    }

    // ---------------- переходы ----------------

    private void enterGrid(Media.Album a) {
        thumbs.cancelPending();
        view.album = a;
        view.gridSel = 0;
        view.gridTop = 0;
        view.screen = GalleryView.S_GRID;
    }

    private void enterViewer(final int idx) {
        thumbs.cancelPending();
        view.viewIdx = idx;
        view.screen = GalleryView.S_VIEW;
        view.overlay = true;
        setFullscreen(true);
        if (view.getWidth() > 0 && view.getHeight() > 0) {
            viewer.open(view.album.items.get(idx), view.getWidth(), view.getHeight());
        } else {
            // Внешнее VIEW/REVIEW до первой раскладки: не отдаём viewer 0×0.
            view.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                           int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (right - left <= 0 || bottom - top <= 0) return;
                    v.removeOnLayoutChangeListener(this);
                    if (view.screen == GalleryView.S_VIEW && view.album != null
                            && idx < view.album.items.size()) {
                        viewer.open(view.album.items.get(idx), right - left, bottom - top);
                    }
                }
            });
        }
        h.removeCallbacks(hideOverlay);
        h.postDelayed(hideOverlay, 3000);
    }

    private void leaveViewer() {
        stopSlideshow();
        h.removeCallbacks(hideOverlay);
        viewer.release();
        viewer.item = null;
        setFullscreen(false);
    }

    private void openItem(int idx) {
        Media.Item it = view.album.items.get(idx);
        view.gridSel = idx;
        if (mode == MODE_PICK) {
            Intent r = new Intent();
            r.setData(it.uri);
            r.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            setResult(RESULT_OK, r);
            finish();
        } else if (it.video) {
            playVideo(it);
        } else {
            enterViewer(idx);
        }
    }

    private void playVideo(Media.Item it) {
        Intent i = new Intent(this, VideoActivity.class);
        i.setDataAndType(it.uri, it.mime != null ? it.mime : "video/*");
        i.putExtra(VideoActivity.EXTRA_TITLE, it.name);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
    }

    private void go(int dir) {
        Media.Album a = view.album;
        int n = a.items.size();
        int i = view.viewIdx + dir;
        if (i < 0 || i >= n) {
            if (n > 1) view.showSnack(dir > 0 ? "Это последний файл" : "Это первый файл");
            return;
        }
        view.viewIdx = i;
        viewer.open(a.items.get(i), view.getWidth(), view.getHeight());
        view.showPill((i + 1) + " / " + n);
    }

    private void startSlideshow() {
        boolean any = false;
        for (Media.Item it : view.album.items) if (!it.video) { any = true; break; }
        if (!any) { view.showSnack("Нет фото для слайд-шоу"); return; }
        if (view.screen != GalleryView.S_VIEW) {
            int i = view.gridSel;
            while (view.album.items.get(i).video) i = (i + 1) % view.album.items.size();
            enterViewer(i);
        } else if (viewer.item != null && viewer.item.video) {
            nextPhoto();
        }
        viewer.resetZoom();
        view.slideshow = true;
        view.overlay = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        h.removeCallbacks(slideNext);
        h.postDelayed(slideNext, Store.SLIDE[st.slide] * 1000L);
        view.showPill("Слайд-шоу");
    }

    private void stopSlideshow() {
        if (!view.slideshow) return;
        view.slideshow = false;
        h.removeCallbacks(slideNext);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view.invalidate();
    }

    /** Текущий файл: в просмотре — открытый, в сетке — под рамкой. */
    private Media.Item current() {
        if (view.screen == GalleryView.S_VIEW) return viewer.item;
        if (view.screen == GalleryView.S_GRID && view.album != null && !view.album.items.isEmpty())
            return view.album.items.get(view.gridSel);
        return null;
    }

    // ---------------- клавиши ----------------

    private static boolean isDigit(int code) {
        return code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9;
    }

    private static boolean isOk(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER;
    }

    private static boolean isBack(int code) {
        return code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_SOFT_RIGHT || code == KeyEvent.KEYCODE_DEL;
    }

    private static boolean isMenu(int code) {
        return code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SOFT_LEFT;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        boolean first = e.getRepeatCount() == 0;
        if (first) { downCode = code; okDown = false; }
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyDown(code, e);
        if (view.slideshow) {
            // любая клавиша останавливает показ и больше ничего не делает
            if (first) { stopSlideshow(); swallowUp = code; view.showPill("Стоп"); }
            return true;
        }
        if (first && (isOk(code) || isBack(code))) e.startTracking();
        boolean handled;
        if (view.sheet != null) handled = sheetKeyDown(code, first);
        else {
            switch (view.screen) {
                case GalleryView.S_ALBUMS: handled = albumsKeyDown(code); break;
                case GalleryView.S_GRID: handled = gridKeyDown(code, first); break;
                case GalleryView.S_VIEW: handled = viewKeyDown(code, first); break;
                default: handled = false;
            }
        }
        if (isOk(code) && first) okDown = true;
        if (handled || isOk(code) || isBack(code) || isMenu(code) || code == KeyEvent.KEYCODE_CALL) {
            view.invalidate();
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyLongPress(int code, KeyEvent e) {
        if (isOk(code) && okDown && view.sheet == null && (view.screen == GalleryView.S_GRID || view.screen == GalleryView.S_VIEW)) {
            okDown = false;
            openMenu();
            view.invalidate();
            return true;
        }
        if (isOk(code) || isBack(code)) return true;
        return super.onKeyLongPress(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (code == swallowUp) { swallowUp = -1; downCode = -1; return true; }
        boolean mine = code == downCode; // нажатие началось у нас, а не в предыдущем окне
        if (mine) downCode = -1;
        boolean longPress = e.isCanceled() || (e.getFlags() & KeyEvent.FLAG_CANCELED_LONG_PRESS) != 0;
        if (isBack(code)) {
            if (mine && !longPress) back();
            view.invalidate();
            return true;
        }
        if (isMenu(code)) {
            if (mine) {
                if (view.sheet != null) view.sheet = null;
                else openMenu();
            }
            view.invalidate();
            return true;
        }
        if (isOk(code)) {
            if (mine && okDown && !longPress) ok();
            okDown = false;
            view.invalidate();
            return true;
        }
        if (code == KeyEvent.KEYCODE_CALL) return true; // иначе PhoneWindow откроет звонилку
        return super.onKeyUp(code, e);
    }

    private boolean albumsKeyDown(int code) {
        List<Media.Album> l = view.albums;
        if (l == null || l.isEmpty()) return false;
        int n = l.size(), s = view.albumSel;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: view.albumSel = Math.max(0, s - 1); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: view.albumSel = Math.min(n - 1, s + 1); return true;
            case KeyEvent.KEYCODE_DPAD_UP: if (s >= GalleryView.ALBUM_COLS) view.albumSel = s - GalleryView.ALBUM_COLS; return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (s + GalleryView.ALBUM_COLS < n) view.albumSel = s + GalleryView.ALBUM_COLS;
                else if (s / GalleryView.ALBUM_COLS < (n - 1) / GalleryView.ALBUM_COLS) view.albumSel = n - 1;
                return true;
        }
        if (isDigit(code) && code != KeyEvent.KEYCODE_0) {
            int i = code - KeyEvent.KEYCODE_1;
            if (i < n) { view.albumSel = i; enterGrid(l.get(i)); }
            return true;
        }
        return false;
    }

    private boolean gridKeyDown(int code, boolean first) {
        Media.Album a = view.album;
        int n = a.items.size(), s = view.gridSel, cols = GalleryView.GRID_COLS;
        if (n == 0) return false;
        int rows = view.gridRows();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: view.gridSel = Math.max(0, s - 1); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: view.gridSel = Math.min(n - 1, s + 1); return true;
            case KeyEvent.KEYCODE_DPAD_UP: if (s >= cols) view.gridSel = s - cols; return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (s + cols < n) view.gridSel = s + cols;
                else if (s / cols < (n - 1) / cols) view.gridSel = n - 1;
                return true;
            case KeyEvent.KEYCODE_STAR: // страница вверх
                view.gridSel = Math.max(s % cols, s - rows * cols);
                view.gridTop = Math.max(0, view.gridTop - rows);
                return true;
            case KeyEvent.KEYCODE_POUND: { // страница вниз
                int lastRow = (n - 1) / cols;
                view.gridSel = Math.min(n - 1, s + rows * cols);
                view.gridTop = Math.max(0, Math.min(lastRow - rows + 1, view.gridTop + rows));
                return true;
            }
            case KeyEvent.KEYCODE_0: view.gridSel = 0; view.gridTop = 0; return true;
            case KeyEvent.KEYCODE_CALL: if (first && mode != MODE_PICK) share(current()); return true;
        }
        if (isDigit(code)) {
            if (!first) return true;
            int k = code - KeyEvent.KEYCODE_1;
            int idx = (view.gridTop + k / cols) * cols + k % cols;
            if (idx < n) openItem(idx);
            return true;
        }
        return false;
    }

    private boolean viewKeyDown(int code, boolean first) {
        if (viewer.item == null) return false;
        boolean z = viewer.zoomed();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: if (z) viewer.pan(-0.25f, 0); else go(-1); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (z) viewer.pan(0.25f, 0); else go(1); return true;
            case KeyEvent.KEYCODE_DPAD_UP: if (z) viewer.pan(0, -0.25f); else zoomBy(1); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (z) viewer.pan(0, 0.25f); return true;
            case KeyEvent.KEYCODE_POUND: zoomBy(1); return true;
            case KeyEvent.KEYCODE_STAR: zoomBy(-1); return true;
            case KeyEvent.KEYCODE_0: if (z) { viewer.resetZoom(); view.showPill("1×"); } return true;
            case KeyEvent.KEYCODE_1: if (first) rotate(-90); return true;
            case KeyEvent.KEYCODE_3: if (first) rotate(90); return true;
            case KeyEvent.KEYCODE_5: if (first) showInfo(viewer.item); return true;
            case KeyEvent.KEYCODE_CALL: if (first) share(viewer.item); return true;
        }
        return isDigit(code);
    }

    private void zoomBy(int dir) {
        if (viewer.zoom(dir)) view.showPill(GalleryView.trimZoom(Viewer.ZOOMS[viewer.zoomIdx]));
    }

    private void ok() {
        if (view.sheet != null) { sheetOk(); return; }
        switch (view.screen) {
            case GalleryView.S_PERM:
                requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
                break;
            case GalleryView.S_ALBUMS:
                if (view.albums != null && !view.albums.isEmpty()) enterGrid(view.albums.get(view.albumSel));
                break;
            case GalleryView.S_GRID:
                if (!view.album.items.isEmpty()) openItem(view.gridSel);
                break;
            case GalleryView.S_VIEW:
                if (viewer.item == null) break;
                if (viewer.item.video) playVideo(viewer.item);
                else {
                    view.overlay = !view.overlay;
                    h.removeCallbacks(hideOverlay);
                }
                break;
        }
    }

    private void back() {
        if (view.sheet != null) { view.sheet = null; return; }
        switch (view.screen) {
            case GalleryView.S_VIEW:
                if (viewer.zoomed()) { viewer.resetZoom(); view.showPill("1×"); return; }
                if (mode == MODE_EXTERNAL) { finish(); return; }
                leaveViewer();
                view.gridSel = view.viewIdx;
                view.screen = GalleryView.S_GRID;
                return;
            case GalleryView.S_GRID:
                thumbs.cancelPending();
                if (view.albums != null && view.albums.size() > 1) {
                    view.screen = GalleryView.S_ALBUMS;
                    return;
                }
                finish();
                return;
            default:
                finish();
        }
    }

    // ---------------- меню ----------------

    private void openMenu() {
        Media.Item it = current();
        if (view.screen == GalleryView.S_PERM) return;
        if (it == null || mode == MODE_PICK) { openSettings(); return; }
        boolean viewing = view.screen == GalleryView.S_VIEW;
        boolean editable = it.path != null || it.id >= 0;
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<String> vals = new ArrayList<>();
        if (view.album != null && view.album.items.size() > 1 && !(it.video && viewing)) add(ids, names, vals, M_SLIDESHOW, "Слайд-шоу", null);
        if (viewing && !it.video && editable) {
            add(ids, names, vals, M_ROT_R, "Повернуть вправо", "3");
            add(ids, names, vals, M_ROT_L, "Повернуть влево", "1");
        }
        add(ids, names, vals, M_INFO, "Подробнее", viewing ? "5" : null);
        add(ids, names, vals, M_SHARE, "Отправить", "зелёная");
        if (!it.video) add(ids, names, vals, M_WALLPAPER, "Сделать обоями", null);
        if (editable) add(ids, names, vals, M_DELETE, "Удалить", null);
        add(ids, names, vals, M_SETTINGS, "Настройки", null);
        GalleryView.Sheet s = new GalleryView.Sheet();
        s.kind = SHEET_MENU;
        s.title = it.name != null ? it.name : "Меню";
        s.main = names.toArray(new String[0]);
        s.value = vals.toArray(new String[0]);
        s.ids = new int[ids.size()];
        for (int i = 0; i < s.ids.length; i++) s.ids[i] = ids.get(i);
        view.sheet = s;
        view.overlay = true;
        h.removeCallbacks(hideOverlay);
    }

    private static void add(List<Integer> ids, List<String> names, List<String> vals, int id, String n, String v) {
        ids.add(id);
        names.add(n);
        vals.add(v);
    }

    private void openSettings() {
        GalleryView.Sheet s = new GalleryView.Sheet();
        s.kind = SHEET_SETTINGS;
        s.title = "Настройки";
        s.ids = new int[]{P_SORT, P_COLOR, P_THEME, P_FONT, P_SLIDE};
        s.main = new String[]{"Порядок", "Цвет", "Тема", "Шрифт", "Слайд-шоу"};
        s.adjust = new boolean[]{true, true, true, true, true};
        fillSettings(s);
        view.sheet = s;
    }

    private void fillSettings(GalleryView.Sheet s) {
        s.value = new String[]{
                st.oldFirst ? "Старые сверху" : "Новые сверху",
                ThemeColors.SEED_NAMES[st.seed],
                st.dark ? "Тёмная" : "Светлая",
                Store.FONT_NAMES[st.font],
                Store.SLIDE[st.slide] + " с",
        };
    }

    private void adjustSetting(int id, int dir) {
        switch (id) {
            case P_SORT:
                st.oldFirst = !st.oldFirst;
                if (view.albums != null) {
                    for (Media.Album a : view.albums) Media.sort(a.items, st.oldFirst);
                    view.gridSel = 0;
                    view.gridTop = 0;
                }
                break;
            case P_COLOR: st.seed = (st.seed + dir + ThemeColors.SEEDS.length) % ThemeColors.SEEDS.length; applyTheme(); break;
            case P_THEME: st.dark = !st.dark; applyTheme(); break;
            case P_FONT: st.font = Math.max(0, Math.min(Store.FONT.length - 1, st.font + dir)); view.setFontScale(Store.FONT[st.font]); break;
            case P_SLIDE: st.slide = Math.max(0, Math.min(Store.SLIDE.length - 1, st.slide + dir)); break;
        }
        st.save();
        fillSettings(view.sheet);
    }

    private boolean sheetKeyDown(int code, boolean first) {
        GalleryView.Sheet s = view.sheet;
        int n = s.size();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: s.sel = (s.sel + n - 1) % n; return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: s.sel = (s.sel + 1) % n; return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (first && s.kind == SHEET_SETTINGS) adjustSetting(s.ids[s.sel], code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return true;
        }
        if (isDigit(code) && code != KeyEvent.KEYCODE_0 && first && s.kind == SHEET_MENU) {
            int i = code - KeyEvent.KEYCODE_1;
            if (i < n) { s.sel = i; sheetOk(); }
            return true;
        }
        return isDigit(code) || code == KeyEvent.KEYCODE_STAR || code == KeyEvent.KEYCODE_POUND;
    }

    private void sheetOk() {
        GalleryView.Sheet s = view.sheet;
        if (s.size() == 0) { view.sheet = null; return; }
        switch (s.kind) {
            case SHEET_SETTINGS:
                adjustSetting(s.ids[s.sel], 1);
                return;
            case SHEET_INFO:
                view.sheet = null;
                return;
            case SHEET_DELETE:
                view.sheet = null;
                if (s.sel == 0) delete(current());
                return;
        }
        view.sheet = null;
        Media.Item it = current();
        if (it == null) return;
        switch (s.ids[s.sel]) {
            case M_SLIDESHOW: startSlideshow(); break;
            case M_ROT_R: rotate(90); break;
            case M_ROT_L: rotate(-90); break;
            case M_INFO: showInfo(it); break;
            case M_SHARE: share(it); break;
            case M_WALLPAPER: setWallpaper(it); break;
            case M_DELETE: confirmDelete(it); break;
            case M_SETTINGS: openSettings(); break;
        }
    }

    // ---------------- действия ----------------

    private void showInfo(Media.Item it) {
        if (it == null) return;
        List<String> k = new ArrayList<>(), v = new ArrayList<>();
        String dt = view.date(it.date);
        if (!dt.isEmpty()) { k.add("Дата"); v.add(dt); }
        String res = it == viewer.item && viewer.size() != null && !it.video ? viewer.size()
                : it.width > 0 ? it.width + "×" + it.height : null;
        if (res != null) { k.add("Размер"); v.add(res); }
        if (it.size > 0) { k.add("Объём"); v.add(bytes(it.size)); }
        if (it.video && it.duration > 0) { k.add("Длительность"); v.add(GalleryView.duration(it.duration)); }
        if (it.path != null) {
            String dir = new File(it.path).getParent();
            if (dir != null) dir = dir.replaceFirst("^/storage/emulated/0/?", "").replaceFirst("^/sdcard/?", "");
            k.add("Папка");
            v.add(dir == null || dir.isEmpty() ? "Память" : dir);
        }
        if (it.mime != null) { k.add("Тип"); v.add(it.mime); }
        GalleryView.Sheet s = new GalleryView.Sheet();
        s.kind = SHEET_INFO;
        s.title = it.name != null ? it.name : "Подробнее";
        s.main = k.toArray(new String[0]);
        s.value = v.toArray(new String[0]);
        view.sheet = s;
    }

    private static String bytes(long b) {
        if (b < 1024) return b + " Б";
        if (b < 1024 * 1024) return (b / 1024) + " КБ";
        return String.format(java.util.Locale.ROOT, "%.1f МБ", b / 1048576.0).replace('.', ',');
    }

    private void share(Media.Item it) {
        if (it == null) return;
        Intent s = new Intent(Intent.ACTION_SEND);
        s.setType(it.mime != null ? it.mime : it.video ? "video/*" : "image/*");
        s.putExtra(Intent.EXTRA_STREAM, it.uri);
        s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(s, "Отправить"));
        } catch (ActivityNotFoundException e) {
            view.showSnack("Некуда отправить");
        }
    }

    private void rotate(final int delta) {
        final Media.Item it = viewer.item;
        if (it == null || it.video || (it.path == null && it.id < 0)) return;
        view.showPill(delta > 0 ? "↻" : "↺");
        io.post(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Media.rotate(GalleryActivity.this, it, delta);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!ok) { view.showSnack("Не удалось повернуть"); return; }
                        thumbs.forget(it);
                        if (viewer.item == it) viewer.open(it, view.getWidth(), view.getHeight());
                    }
                });
            }
        });
    }

    private void confirmDelete(Media.Item it) {
        GalleryView.Sheet s = new GalleryView.Sheet();
        s.kind = SHEET_DELETE;
        s.title = it.video ? "Удалить видео?" : "Удалить фото?";
        s.main = new String[]{"Удалить", "Отмена"};
        s.danger = true;
        s.sel = 1; // по умолчанию — безопасный вариант
        view.sheet = s;
    }

    private void delete(final Media.Item it) {
        if (it == null) return;
        io.post(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Media.delete(GalleryActivity.this, it);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!ok) { view.showSnack("Не удалось удалить"); return; }
                        removeItem(it);
                        view.showSnack("Удалено");
                        view.invalidate();
                    }
                });
            }
        });
    }

    private void removeItem(Media.Item it) {
        String key = it.key();
        if (view.albums != null) {
            for (Iterator<Media.Album> ai = view.albums.iterator(); ai.hasNext(); ) {
                Media.Album a = ai.next();
                int i = indexOf(a, key);
                if (i >= 0) a.items.remove(i);
                if (a.items.isEmpty()) ai.remove();
            }
        }
        Media.Album a = view.album;
        if (a != null) {
            int i = indexOf(a, key);
            if (i >= 0) a.items.remove(i);
        }
        thumbs.forget(it);
        if (a == null || a.items.isEmpty()) {
            if (view.screen == GalleryView.S_VIEW) leaveViewer();
            if (mode == MODE_EXTERNAL) { finish(); return; }
            view.album = null;
            if (view.albums == null || view.albums.isEmpty()) view.screen = GalleryView.S_EMPTY;
            else if (view.albums.size() == 1) enterGrid(view.albums.get(0));
            else { view.screen = GalleryView.S_ALBUMS; view.albumSel = Math.min(view.albumSel, view.albums.size() - 1); }
            return;
        }
        if (view.screen == GalleryView.S_VIEW) {
            view.viewIdx = Math.min(view.viewIdx, a.items.size() - 1);
            viewer.open(a.items.get(view.viewIdx), view.getWidth(), view.getHeight());
        } else {
            view.gridSel = Math.min(view.gridSel, a.items.size() - 1);
        }
    }

    private void setWallpaper(final Media.Item it) {
        view.showSnack("Устанавливаю обои…");
        io.post(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    WallpaperManager wm = WallpaperManager.getInstance(GalleryActivity.this);
                    int tw = Math.max(view.getWidth(), wm.getDesiredMinimumWidth());
                    int th = Math.max(view.getHeight(), wm.getDesiredMinimumHeight());
                    Bitmap b = decodeAtLeast(it, Math.min(tw, th));
                    if (b != null) {
                        if (it.orientation != 0) {
                            Matrix m = new Matrix();
                            m.postRotate(it.orientation);
                            Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
                            if (r != b) b.recycle();
                            b = r;
                        }
                        wm.setBitmap(b);
                        b.recycle();
                        ok = true;
                    }
                } catch (Throwable ignored) {
                }
                final boolean fok = ok;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        view.showSnack(fok ? "Обои установлены" : "Не удалось установить обои");
                    }
                });
            }
        });
    }

    /** Декодирование с наименьшей стороной не меньше minSide (степень двойки). */
    private Bitmap decodeAtLeast(Media.Item it, int minSide) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        decodeInto(it, o);
        if (o.outWidth <= 0) return null;
        int s = 1;
        while (Math.min(o.outWidth, o.outHeight) / (s * 2) >= minSide) s *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inSampleSize = s;
        return decodeInto(it, d);
    }

    private Bitmap decodeInto(Media.Item it, BitmapFactory.Options o) throws Exception {
        if (it.path != null && new File(it.path).canRead()) return BitmapFactory.decodeFile(it.path, o);
        java.io.InputStream in = getContentResolver().openInputStream(it.uri);
        try {
            return BitmapFactory.decodeStream(in, null, o);
        } finally {
            if (in != null) in.close();
        }
    }
}
