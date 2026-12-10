package com.zoeykl.simplegallery;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

final class GalleryIcon extends Drawable {
    enum Shape {
        PENCIL, HIGHLIGHT, ERASER, FILL, DROPPER, TEXT, LINE, RECTANGLE, OVAL, CROP,
        ROTATE, UNDO, COLOR, PRESETS, SIZE, SAVE, SHARE, DELETE, DETAILS, WALLPAPER
    }

    private final Shape shape;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    GalleryIcon(Shape shape, int color) {
        this.shape = shape;
        paint.setColor(color);
        paint.setStrokeWidth(1.7f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStyle(Paint.Style.STROKE);
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        int save = canvas.save();
        canvas.translate(bounds.left, bounds.top);
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f);
        switch (shape) {
            case PENCIL:
                line(canvas, 4, 20, 5, 15, 16.5f, 3.5f, 20.5f, 7.5f, 9, 19, 4, 20);
                line(canvas, 14, 6, 18, 10);
                break;
            case HIGHLIGHT:
                line(canvas, 4, 18, 7, 13, 15, 4, 20, 8, 12, 17, 8, 18, 4, 18);
                line(canvas, 7, 13, 12, 17);
                line(canvas, 3, 21, 20, 21);
                break;
            case ERASER:
                line(canvas, 6, 19, 2.5f, 15.5f, 12.5f, 5.5f, 21.5f, 14.5f, 17, 19, 6, 19);
                line(canvas, 7.5f, 10.5f, 16, 19);
                line(canvas, 16, 19, 22, 19);
                break;
            case FILL:
                line(canvas, 5, 11, 11, 5, 18, 12, 12, 18, 5, 11);
                line(canvas, 7, 4, 11, 8);
                line(canvas, 5.5f, 11.5f, 17, 11.5f);
                line(canvas, 20, 15, 18, 19, 20, 21, 22, 19, 20, 15);
                break;
            case DROPPER:
                line(canvas, 3, 21, 4, 16, 13, 7, 17, 11, 8, 20, 3, 21);
                line(canvas, 12, 6, 15.5f, 2.5f, 21.5f, 8.5f, 18, 12);
                break;
            case TEXT:
                line(canvas, 5, 7, 5, 4, 19, 4, 19, 7);
                line(canvas, 12, 4, 12, 20);
                line(canvas, 8, 20, 16, 20);
                break;
            case LINE:
                line(canvas, 4, 20, 20, 4);
                break;
            case RECTANGLE:
                canvas.drawRect(3, 5, 21, 19, paint);
                break;
            case OVAL:
                canvas.drawOval(3, 5, 21, 19, paint);
                break;
            case CROP:
                line(canvas, 7, 2, 7, 17, 22, 17);
                line(canvas, 2, 7, 17, 7, 17, 22);
                break;
            case ROTATE:
                canvas.drawArc(5, 6, 19, 20, 215, 310, false, paint);
                line(canvas, 13, 3, 19, 6, 19, 12);
                break;
            case UNDO:
                line(canvas, 8, 5, 3, 10, 8, 15);
                canvas.drawArc(8, 10, 21, 21, -90, 180, false, paint);
                line(canvas, 3, 10, 14.5f, 10);
                break;
            case COLOR:
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12, 12, 8.5f, paint);
                paint.setStyle(Paint.Style.STROKE);
                break;
            case PRESETS:
                canvas.drawRoundRect(3, 4, 17, 20, 2, 2, paint);
                canvas.drawCircle(7, 8, 1, paint);
                canvas.drawCircle(12, 8, 1, paint);
                canvas.drawCircle(7, 14, 1, paint);
                line(canvas, 15, 16, 22, 16);
                line(canvas, 18.5f, 12.5f, 18.5f, 19.5f);
                break;
            case SIZE:
                line(canvas, 4, 5, 20, 5);
                line(canvas, 4, 12, 20, 12);
                line(canvas, 4, 19, 20, 19);
                canvas.drawCircle(9, 5, 2, paint);
                canvas.drawCircle(15, 12, 2, paint);
                canvas.drawCircle(10, 19, 2, paint);
                break;
            case SAVE:
                line(canvas, 4, 3, 17, 3, 20, 6, 20, 21, 4, 21, 4, 3);
                line(canvas, 8, 3, 8, 9, 16, 9, 16, 3);
                line(canvas, 8, 21, 8, 14, 16, 14, 16, 21);
                break;
            case SHARE:
                canvas.drawCircle(5, 12, 2.8f, paint);
                canvas.drawCircle(19, 4, 2.8f, paint);
                canvas.drawCircle(19, 20, 2.8f, paint);
                line(canvas, 7.5f, 10.5f, 16.5f, 5.5f);
                line(canvas, 7.5f, 13.5f, 16.5f, 18.5f);
                break;
            case DELETE:
                line(canvas, 3, 6, 21, 6);
                line(canvas, 9, 6, 9, 3, 15, 3, 15, 6);
                line(canvas, 5.5f, 6, 7, 21, 17, 21, 18.5f, 6);
                line(canvas, 10, 10, 10, 17);
                line(canvas, 14, 10, 14, 17);
                break;
            case DETAILS:
                canvas.drawCircle(12, 12, 9, paint);
                canvas.drawPoint(12, 7, paint);
                line(canvas, 12, 11, 12, 17);
                break;
            case WALLPAPER:
                canvas.drawRoundRect(3, 4, 21, 20, 2, 2, paint);
                canvas.drawCircle(16, 9, 1.5f, paint);
                line(canvas, 4, 16, 9, 11, 15, 17, 18, 14, 21, 17);
                break;
        }
        canvas.restoreToCount(save);
    }

    private void line(Canvas canvas, float... points) {
        Path path = new Path();
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        canvas.drawPath(path, paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
