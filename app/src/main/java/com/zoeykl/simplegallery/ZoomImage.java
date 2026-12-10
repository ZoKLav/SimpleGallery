package com.zoeykl.simplegallery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Movie;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

final class ZoomImage extends View {
    private final ScaleGestureDetector pinch;
    private final GestureDetector gesture;
    private final Runnable previous, next;
    private Drawable drawable;
    private Movie movie;
    private long movieStart;
    private float scale = 1, panX, panY, fit = 1;
    private boolean multitouch;

    ZoomImage(Context context, Runnable previous, Runnable next) {
        super(context);
        this.previous = previous;
        this.next = next;
        setBackgroundColor(Color.BLACK);
        setContentDescription("Image preview. Double tap to zoom. Swipe to browse.");
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                zoom(scale * detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        gesture = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                zoom(scale > 1 ? 1 : 2.5f, e.getX(), e.getY());
                return true;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { return performClick(); }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (scale > 1 && !pinch.isInProgress() && !multitouch) {
                    panX -= dx;
                    panY -= dy;
                    clampPan();
                    invalidate();
                }
                return true;
            }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (a == null || b == null || scale > 1 || multitouch || Math.abs(vx) < Math.abs(vy)
                        || Math.abs(b.getX() - a.getX()) < 45 * getResources().getDisplayMetrics().density)
                    return false;
                if (vx > 0) ZoomImage.this.previous.run();
                else ZoomImage.this.next.run();
                return true;
            }
        });
    }

    void show(Drawable image, Movie gif) {
        if (drawable instanceof Animatable) ((Animatable) drawable).stop();
        if (drawable != null) drawable.setCallback(null);
        drawable = image;
        movie = gif;
        movieStart = SystemClock.uptimeMillis();
        scale = 1;
        panX = panY = 0;
        if (gif != null) setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        if (image != null) {
            image.setCallback(this);
            image.setBounds(0, 0, image.getIntrinsicWidth(), image.getIntrinsicHeight());
            if (image instanceof Animatable) ((Animatable) image).start();
        }
        invalidate();
    }

    private int imageWidth() { return movie != null ? movie.width() : drawable == null ? 1 : drawable.getIntrinsicWidth(); }
    private int imageHeight() { return movie != null ? movie.height() : drawable == null ? 1 : drawable.getIntrinsicHeight(); }

    @Override protected void onDraw(Canvas canvas) {
        if (drawable == null && movie == null) return;
        int w = imageWidth(), h = imageHeight();
        fit = Math.min((float) getWidth() / w, (float) getHeight() / h);
        float zoom = fit * scale;
        clampPan();
        canvas.save();
        canvas.translate((getWidth() - w * zoom) / 2 + panX, (getHeight() - h * zoom) / 2 + panY);
        canvas.scale(zoom, zoom);
        if (movie != null) {
            movie.setTime((int) ((SystemClock.uptimeMillis() - movieStart) % Math.max(1, movie.duration())));
            movie.draw(canvas, 0, 0);
            postInvalidateDelayed(33);
        } else {
            drawable.draw(canvas);
        }
        canvas.restore();
    }

    private void zoom(float requested, float x, float y) {
        float target = Math.max(1, Math.min(8, requested)), factor = target / scale;
        float offsetX = x - getWidth() / 2f, offsetY = y - getHeight() / 2f;
        panX = offsetX - (offsetX - panX) * factor;
        panY = offsetY - (offsetY - panY) * factor;
        scale = target;
        clampPan();
        invalidate();
    }

    private void clampPan() {
        float x = Math.max(0, (imageWidth() * fit * scale - getWidth()) / 2);
        float y = Math.max(0, (imageHeight() * fit * scale - getHeight()) / 2);
        panX = Math.max(-x, Math.min(x, panX));
        panY = Math.max(-y, Math.min(y, panY));
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) multitouch = false;
        if (event.getPointerCount() > 1) multitouch = true;
        pinch.onTouchEvent(event);
        gesture.onTouchEvent(event);
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    @Override protected boolean verifyDrawable(Drawable who) { return who == drawable || super.verifyDrawable(who); }

    @Override protected void onDetachedFromWindow() {
        if (drawable instanceof Animatable) ((Animatable) drawable).stop();
        super.onDetachedFromWindow();
    }
}
