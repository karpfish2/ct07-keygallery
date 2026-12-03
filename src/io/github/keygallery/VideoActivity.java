package io.github.keygallery;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextPaint;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.VideoView;

/**
 * Видеоплеер под кнопки (заменяет MovieActivity стоковой галереи).
 * OK — пауза, ←/→ — ±10 с, ↑/↓ — громкость, 1–9 — переход к 10…90 %, 0 — в начало,
 * левая софт или * — повернуть экран, правая софт — выход.
 */
public final class VideoActivity extends Activity {
    static final String EXTRA_TITLE = "title";
    private static final int STEP_MS = 10000;

    private VideoView video;
    private Overlay overlay;
    private AudioManager audio;
    private final Handler h = new Handler();
    private boolean landscape, prepared, ended, wasPlaying = true;
    private int resumePos, seekTarget = -1, downCode = -1;
    private long seekAt;
    private String title;

    private final ContentObserver mouseObserver = new ContentObserver(h) {
        @Override
        public void onChange(boolean self) {
            MouseMode.removeSelf(VideoActivity.this);
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            overlay.invalidate();
            h.postDelayed(this, 500);
        }
    };

    private final Runnable hide = new Runnable() {
        @Override
        public void run() {
            if (video.isPlaying()) { overlay.shown = false; overlay.invalidate(); }
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        Store st = new Store(this);
        Uri uri = getIntent().getData();
        title = getIntent().getStringExtra(EXTRA_TITLE);
        if (title == null && uri != null) title = uri.getLastPathSegment();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        video = new VideoView(this);
        video.setFocusable(false);
        root.addView(video, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        overlay = new Overlay(this, ThemeColors.from(ThemeColors.SEEDS[st.seed], true), Store.FONT[st.font]);
        overlay.setFocusable(false);
        root.addView(overlay, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);

        video.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                prepared = true;
                overlay.invalidate();
            }
        });
        video.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                ended = true;
                show();
            }
        });
        video.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                overlay.error = "Не удаётся воспроизвести";
                show();
                return true; // без системного диалога
            }
        });
        if (uri == null) {
            overlay.error = "Нет файла";
        } else {
            video.setVideoURI(uri);
            video.start();
        }
        show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        MouseMode.removeSelf(this);
        getContentResolver().registerContentObserver(MouseMode.URI, false, mouseObserver);
        if (resumePos > 0) video.seekTo(resumePos);
        if (wasPlaying && overlay.error == null) video.start();
        h.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        getContentResolver().unregisterContentObserver(mouseObserver);
        wasPlaying = video.isPlaying();
        resumePos = video.getCurrentPosition();
        video.pause();
        h.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        h.removeCallbacksAndMessages(null);
        video.stopPlayback();
    }

    private void show() {
        overlay.shown = true;
        overlay.invalidate();
        h.removeCallbacks(hide);
        h.postDelayed(hide, 3000);
    }

    // ---------------- клавиши ----------------

    /** В горизонтальном режиме клавиатура не поворачивается: переводим физические стрелки в экранные. */
    private int remap(int code) {
        if (!landscape) return code;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: return KeyEvent.KEYCODE_DPAD_LEFT;
            case KeyEvent.KEYCODE_DPAD_DOWN: return KeyEvent.KEYCODE_DPAD_RIGHT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return KeyEvent.KEYCODE_DPAD_UP;
            case KeyEvent.KEYCODE_DPAD_LEFT: return KeyEvent.KEYCODE_DPAD_DOWN;
            default: return code;
        }
    }

    private static boolean isBack(int c) {
        return c == KeyEvent.KEYCODE_BACK || c == KeyEvent.KEYCODE_SOFT_RIGHT || c == KeyEvent.KEYCODE_DEL;
    }

    private static boolean isMenu(int c) {
        return c == KeyEvent.KEYCODE_MENU || c == KeyEvent.KEYCODE_SOFT_LEFT;
    }

    private static boolean isOk(int c) {
        return c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER;
    }

    @Override
    public boolean onKeyDown(int raw, KeyEvent e) {
        int code = remap(raw);
        boolean first = e.getRepeatCount() == 0;
        if (first) downCode = raw;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: seekBy(-STEP_MS); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: seekBy(STEP_MS); return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_VOLUME_UP: volume(AudioManager.ADJUST_RAISE); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_VOLUME_DOWN: volume(AudioManager.ADJUST_LOWER); return true;
            case KeyEvent.KEYCODE_STAR: if (first) toggleOrientation(); return true;
        }
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
            int dur = video.getDuration();
            if (first && dur > 0) {
                seekTo(dur * (code - KeyEvent.KEYCODE_0) / 10);
                show();
            }
            return true;
        }
        if (isOk(code) || isBack(code) || isMenu(code) || code == KeyEvent.KEYCODE_CALL || code == KeyEvent.KEYCODE_POUND) return true;
        return super.onKeyDown(raw, e);
    }

    @Override
    public boolean onKeyUp(int raw, KeyEvent e) {
        boolean mine = raw == downCode;
        if (mine) downCode = -1;
        int code = remap(raw);
        if (isBack(code)) { if (mine) finish(); return true; }
        if (isMenu(code)) { if (mine) toggleOrientation(); return true; }
        if (isOk(code)) { if (mine) togglePlay(); return true; }
        if (code == KeyEvent.KEYCODE_CALL) return true;
        return super.onKeyUp(raw, e);
    }

    private void togglePlay() {
        if (overlay.error != null) return;
        if (video.isPlaying()) {
            video.pause();
        } else {
            if (ended) { video.seekTo(0); ended = false; }
            video.start();
        }
        show();
    }

    private void seekBy(int delta) {
        int dur = video.getDuration();
        if (dur <= 0) return;
        long now = System.currentTimeMillis();
        // при удержании позиция ещё не обновилась — считаем от прошлой цели
        int from = seekTarget >= 0 && now - seekAt < 1500 ? seekTarget : video.getCurrentPosition();
        seekTo(Math.max(0, Math.min(dur - 500, from + delta)));
        show();
    }

    private void seekTo(int ms) {
        seekTarget = ms;
        seekAt = System.currentTimeMillis();
        ended = false;
        video.seekTo(ms);
    }

    private void volume(int dir) {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0);
        int v = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        overlay.pill("Громкость " + v + " из " + max);
        show();
    }

    private void toggleOrientation() {
        landscape = !landscape;
        setRequestedOrientation(landscape ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_NOSENSOR);
        overlay.pill(landscape ? "Поверните телефон влево" : "Обычный экран");
        show();
    }

    // ---------------- поверх видео ----------------

    private final class Overlay extends View {
        final ThemeColors t;
        final float d, sp;
        boolean shown = true;
        String error, pill;
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
        final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        final RectF r = new RectF();
        final Runnable hidePill = new Runnable() {
            @Override
            public void run() {
                pill = null;
                invalidate();
            }
        };

        Overlay(Context c, ThemeColors t, float font) {
            super(c);
            this.t = t;
            d = c.getResources().getDisplayMetrics().density;
            sp = c.getResources().getDisplayMetrics().scaledDensity * font;
        }

        void pill(String s) {
            pill = s;
            removeCallbacks(hidePill);
            postDelayed(hidePill, 1500);
            invalidate();
        }

        private float mid(float cy) {
            return cy - (text.ascent() + text.descent()) / 2;
        }

        private void set(Typeface tf, float size, int color) {
            text.setTypeface(tf);
            text.setTextSize(size);
            text.setColor(color);
        }

        private String fit(String s, float max) {
            if (s == null) return "";
            if (text.measureText(s) <= max) return s;
            while (s.length() > 1 && text.measureText(s + "…") > max) s = s.substring(0, s.length() - 1);
            return s + "…";
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), hh = getHeight();
            boolean playing = video.isPlaying();
            if (error != null) {
                set(regular, 15 * sp, 0xFFFFFFFF);
                c.drawText(error, (w - text.measureText(error)) / 2, mid(hh / 2f), text);
            } else if (!prepared) {
                set(regular, 15 * sp, 0xFFCCCCCC);
                String s = "Загрузка…";
                c.drawText(s, (w - text.measureText(s)) / 2, mid(hh / 2f), text);
            } else if (!playing) {
                float rad = 26 * d;
                fill.setColor(ThemeColors.withAlpha(t.primaryContainer, 230));
                c.drawCircle(w / 2f, hh / 2f, rad, fill);
                fill.setColor(t.onPrimaryContainer);
                Icons.draw(c, Icons.PLAY, w / 2f + 2 * d, hh / 2f, 1.4f * d, fill);
            }
            if (pill != null) {
                set(medium, 13 * sp, t.onPrimaryContainer);
                float tw = text.measureText(pill), ph = 13 * sp * 2f;
                float top = shown ? 34 * d : 8 * d;
                r.set((w - tw) / 2 - 12 * d, top, (w + tw) / 2 + 12 * d, top + ph);
                fill.setColor(ThemeColors.withAlpha(t.primaryContainer, 230));
                c.drawRoundRect(r, ph / 2, ph / 2, fill);
                c.drawText(pill, (w - tw) / 2, mid(r.centerY()), text);
            }
            if (!shown) return;

            // заголовок
            float th = 15 * sp * 2f;
            fill.setColor(0xA0000000);
            c.drawRect(0, 0, w, th, fill);
            set(medium, 15 * sp, 0xFFFFFFFF);
            c.drawText(fit(title, w - 20 * d), 10 * d, mid(th / 2), text);

            // прогресс + время + софт-клавиши
            float softH = Math.max(28 * d, 15 * sp * 1.9f);
            float barH = 13 * sp * 2.2f;
            float top = hh - softH - barH;
            c.drawRect(0, top, w, hh, fill);
            int dur = Math.max(0, video.getDuration());
            int pos = seekTarget >= 0 && System.currentTimeMillis() - seekAt < 1000 ? seekTarget : video.getCurrentPosition();
            if (dur > 0 && pos > dur) pos = dur;
            set(regular, 12 * sp, 0xFFFFFFFF);
            String a = GalleryView.duration(pos), b = dur > 0 ? GalleryView.duration(dur) : "--:--";
            float aw = text.measureText(a), bw = text.measureText(b);
            float cy = top + barH / 2;
            c.drawText(a, 8 * d, mid(cy), text);
            c.drawText(b, w - 8 * d - bw, mid(cy), text);
            float x0 = 8 * d + aw + 8 * d, x1 = w - 8 * d - bw - 8 * d;
            float track = 4 * d;
            fill.setColor(0x55FFFFFF);
            r.set(x0, cy - track / 2, x1, cy + track / 2);
            c.drawRoundRect(r, track / 2, track / 2, fill);
            float px = dur > 0 ? x0 + (x1 - x0) * pos / (float) dur : x0;
            fill.setColor(t.primary);
            r.set(x0, cy - track / 2, px, cy + track / 2);
            c.drawRoundRect(r, track / 2, track / 2, fill);
            c.drawCircle(px, cy, 6 * d, fill);

            float st = hh - softH;
            set(regular, 15 * sp, 0xFFFFFFFF);
            float base = mid(st + softH / 2);
            // в горизонтальном режиме софт-клавиши уже не под подписями — не подписываем
            String left = landscape ? "" : "Повернуть", right = landscape ? "" : "Выход";
            c.drawText(left, 8 * d, base, text);
            c.drawText(right, w - 8 * d - text.measureText(right), base, text);
            String center = error != null ? "" : playing ? "Пауза" : "Играть";
            if (!center.isEmpty()) {
                set(medium, 15 * sp, 0xFFFFFFFF);
                float cw = text.measureText(center), ph = softH - 8 * d;
                r.set((w - cw) / 2 - 12 * d, st + 4 * d, (w + cw) / 2 + 12 * d, st + 4 * d + ph);
                fill.setColor(0x40FFFFFF);
                c.drawRoundRect(r, ph / 2, ph / 2, fill);
                c.drawText(center, (w - cw) / 2, base, text);
            }
        }
    }
}
