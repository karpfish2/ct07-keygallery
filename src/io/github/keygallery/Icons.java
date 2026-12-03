package io.github.keygallery;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/** Простые значки в духе Material Symbols. Поле ±10u вокруг (cx, cy). */
final class Icons {
    static final int PLAY = 0, PAUSE = 1, PHOTO = 2, VIDEO = 3, LOCK = 4, BROKEN = 5;
    private static final Path P = new Path();

    private Icons() {}

    static void draw(Canvas c, int kind, float cx, float cy, float u, Paint p) {
        p.setStrokeWidth(1.8f * u);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        P.reset();
        switch (kind) {
            case PLAY:
                p.setStyle(Paint.Style.FILL);
                P.moveTo(cx - 5 * u, cy - 8 * u);
                P.lineTo(cx + 8 * u, cy);
                P.lineTo(cx - 5 * u, cy + 8 * u);
                P.close();
                break;
            case PAUSE:
                p.setStyle(Paint.Style.FILL);
                P.addRect(cx - 6 * u, cy - 7 * u, cx - 2 * u, cy + 7 * u, Path.Direction.CW);
                P.addRect(cx + 2 * u, cy - 7 * u, cx + 6 * u, cy + 7 * u, Path.Direction.CW);
                break;
            case PHOTO:
                p.setStyle(Paint.Style.STROKE);
                c.drawRoundRect(cx - 9 * u, cy - 8 * u, cx + 9 * u, cy + 8 * u, 2.5f * u, 2.5f * u, p);
                c.drawCircle(cx + 3.5f * u, cy - 3 * u, 1.8f * u, p);
                P.moveTo(cx - 9 * u, cy + 5 * u);
                P.lineTo(cx - 3 * u, cy - 1 * u);
                P.lineTo(cx + 2 * u, cy + 4 * u);
                P.lineTo(cx + 4.5f * u, cy + 1.5f * u);
                P.lineTo(cx + 9 * u, cy + 6 * u);
                break;
            case VIDEO:
                p.setStyle(Paint.Style.STROKE);
                c.drawRoundRect(cx - 9 * u, cy - 6 * u, cx + 4 * u, cy + 6 * u, 2 * u, 2 * u, p);
                P.moveTo(cx + 4 * u, cy - 2 * u);
                P.lineTo(cx + 9 * u, cy - 5 * u);
                P.lineTo(cx + 9 * u, cy + 5 * u);
                P.lineTo(cx + 4 * u, cy + 2 * u);
                break;
            case LOCK:
                p.setStyle(Paint.Style.STROKE);
                c.drawRoundRect(cx - 7 * u, cy - 2 * u, cx + 7 * u, cy + 9 * u, 2 * u, 2 * u, p);
                P.moveTo(cx - 4 * u, cy - 2 * u);
                P.lineTo(cx - 4 * u, cy - 5 * u);
                P.arcTo(cx - 4 * u, cy - 9 * u, cx + 4 * u, cy - 1 * u, 180, 180, false);
                P.lineTo(cx + 4 * u, cy - 2 * u);
                break;
            case BROKEN:
                p.setStyle(Paint.Style.STROKE);
                c.drawRoundRect(cx - 9 * u, cy - 8 * u, cx + 9 * u, cy + 8 * u, 2.5f * u, 2.5f * u, p);
                P.moveTo(cx - 4 * u, cy - 4 * u);
                P.lineTo(cx + 4 * u, cy + 4 * u);
                P.moveTo(cx + 4 * u, cy - 4 * u);
                P.lineTo(cx - 4 * u, cy + 4 * u);
                break;
        }
        c.drawPath(P, p);
    }
}
