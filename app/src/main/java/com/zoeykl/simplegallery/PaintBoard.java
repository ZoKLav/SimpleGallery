package com.zoeykl.simplegallery;

import java.util.Arrays;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayDeque;
import java.util.ArrayList;

final class PaintBoard extends View {
    enum Tool { PENCIL, HIGHLIGHT, ERASER, FILL, DROPPER, TEXT, LINE, RECTANGLE, OVAL, CROP }

    interface TapListener {
        void tap(Tool tool, int x, int y);
    }
    private static final long HISTORY_BYTES = 28L * 1024 * 1024;
    private final ArrayDeque<EditState> history = new ArrayDeque<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF frame = new RectF(), crop = new RectF();
    private final PorterDuffXfermode clear = new PorterDuffXfermode(PorterDuff.Mode.CLEAR);
    private EditState state;
    private Stroke active;
    private Bitmap preview;
    private Tool tool = Tool.PENCIL;
    private int ink = Color.WHITE, highlighter = 0xffffdd57, handle;
    private TapListener tapListener;
    private float brush = 7, downX, downY;
    private int accent = 0xffff5265;
    private RectF initialCrop;
    private long historyBytes;
    private boolean edited;

    PaintBoard(Context context, Bitmap source) {
        super(context);
        state = new EditState(source);
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        setContentDescription("Image editing canvas");
        setFocusable(true);
    }

    boolean isCropping() { return tool == Tool.CROP; }
    boolean edited() { return edited; }
    Tool tool() { return tool; }
    int ink() { return tool == Tool.HIGHLIGHT ? highlighter : ink; }
    void setInk(int color) {
        if (tool == Tool.HIGHLIGHT) highlighter = color;
        else ink = color;
    }
    void onTap(TapListener listener) { tapListener = listener; }
    void setBrush(float size) { brush = size; }
    void setAccent(int color) { accent = color; invalidate(); }

    void setTool(Tool next) {
        if (next == Tool.CROP && tool != Tool.CROP)
            crop.set(0, 0, state.base.getWidth(), state.base.getHeight());
        tool = next;
        active = null;
        invalidate();
    }

    void rotate() {
        Bitmap flat = export();
        Matrix matrix = new Matrix();
        matrix.setRotate(90);
        Bitmap rotated = Bitmap.createBitmap(flat, 0, 0, flat.getWidth(), flat.getHeight(), matrix, true);
        if (rotated != flat) flat.recycle();
        replace(rotated);
    }

    void applyCrop() {
        int x = Math.max(0, Math.round(crop.left)), y = Math.max(0, Math.round(crop.top));
        int w = Math.min(state.base.getWidth() - x, Math.max(1, Math.round(crop.right) - x));
        int h = Math.min(state.base.getHeight() - y, Math.max(1, Math.round(crop.bottom) - y));
        if (w != state.base.getWidth() || h != state.base.getHeight()) {
            Bitmap flat = export();
            Bitmap cropped = Bitmap.createBitmap(flat, x, y, w, h);
            if (cropped != flat) flat.recycle();
            replace(cropped);
        }
        setTool(Tool.PENCIL);
    }

    void undo() {
        if (isCropping()) { setTool(Tool.PENCIL); return; }
        int size = state.strokes.size();
        if (size > 0) {
            state.strokes.remove(size - 1);
        } else if (!history.isEmpty()) {
            EditState previous = history.removeLast();
            historyBytes -= previous.base.getAllocationByteCount();
            state = previous;
        } else {
            return;
        }
        invalidatePreview();
        changed();
    }

    void replace(Bitmap bitmap) {
        history.addLast(state);
        historyBytes += state.base.getAllocationByteCount();
        while (!history.isEmpty() && (historyBytes > HISTORY_BYTES || history.size() > 8))
            historyBytes -= history.removeFirst().base.getAllocationByteCount();
        state = new EditState(bitmap);
        invalidatePreview();
        if (isCropping()) crop.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
        changed();
    }

    private void changed() {
        edited = true;
        invalidate();
    }

    private void invalidatePreview() {
        if (preview != null) { preview.recycle(); preview = null; }
    }

    Bitmap export() {
        Bitmap result = state.base.copy(Bitmap.Config.ARGB_8888, true);
        if (state.strokes.isEmpty()) return result;
        Bitmap overlay = Bitmap.createBitmap(result.getWidth(), result.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(overlay);
        Paint brushPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (Stroke stroke : state.strokes) drawStroke(canvas, stroke, brushPaint);
        new Canvas(result).drawBitmap(overlay, 0, 0, null);
        overlay.recycle();
        return result;
    }

    void addText(int x, int y, String text, float size) {
        locateFrame();
        float scale = frame.width() / state.base.getWidth();
        if (!(scale > 0)) return;
        TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setTextSize(size / scale);
        textPaint.setColor(ink);
        textPaint.setTypeface(android.graphics.Typeface.DEFAULT);
        int width = state.base.getWidth(), height = state.base.getHeight();
        int desired = Math.max(1, (int) Math.ceil(Layout.getDesiredWidth(text, textPaint)));
        int measured = Math.min(width, desired);
        StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), textPaint, measured)
                .setIncludePad(false).build();
        float left = Math.max(0, Math.min(x, width - measured));
        float top = Math.max(0, Math.min(y, height - layout.getHeight()));
        Stroke stamp = new Stroke(Tool.TEXT, ink, 1, left, top);
        stamp.text = layout;
        state.strokes.add(stamp);
        invalidatePreview();
        changed();
    }

    int colorAt(int x, int y) {
        int base = state.base.getPixel(x, y);
        if (state.strokes.isEmpty()) return base;
        preparePreview();
        int top = preview.getPixel(x, y);
        int foreground = Color.alpha(top);
        if (foreground == 0) return base;
        int background = Color.alpha(base) * (255 - foreground);
        int alpha = foreground * 255 + background;
        return Color.argb((alpha + 127) / 255,
                (Color.red(top) * foreground * 255 + Color.red(base) * background + alpha / 2) / alpha,
                (Color.green(top) * foreground * 255 + Color.green(base) * background + alpha / 2) / alpha,
                (Color.blue(top) * foreground * 255 + Color.blue(base) * background + alpha / 2) / alpha);
    }

    private void preparePreview() {
        if (preview != null || state.strokes.isEmpty()) return;
        preview = Bitmap.createBitmap(state.base.getWidth(), state.base.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas overlay = new Canvas(preview);
        for (Stroke stroke : state.strokes) drawStroke(overlay, stroke, paint);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        locateFrame();
        drawCheckerboard(canvas);
        if (frame.isEmpty()) return;
        paint.setColor(Color.WHITE);
        canvas.drawBitmap(state.base, null, frame, paint);
        if (!state.strokes.isEmpty() || active != null) {
            preparePreview();
            int layer = canvas.saveLayer(frame, null);
            if (preview != null) canvas.drawBitmap(preview, null, frame, paint);
            if (active != null) {
                canvas.translate(frame.left, frame.top);
                canvas.scale(frame.width() / state.base.getWidth(), frame.height() / state.base.getHeight());
                drawStroke(canvas, active, paint);
            }
            canvas.restoreToCount(layer);
        }
        if (isCropping()) drawCrop(canvas);
    }

    private void locateFrame() {
        int w = state.base.getWidth(), h = state.base.getHeight();
        float scale = Math.min((float) getWidth() / w, (float) getHeight() / h);
        float left = (getWidth() - w * scale) / 2, top = (getHeight() - h * scale) / 2;
        frame.set(left, top, left + w * scale, top + h * scale);
    }

    private void drawCheckerboard(Canvas canvas) {
        canvas.drawColor(0xff131313);
        float size = 12 * getResources().getDisplayMetrics().density;
        canvas.save();
        canvas.clipRect(frame);
        canvas.drawColor(0xff373737);
        paint.setColor(0xff292929);
        for (int row = 0; row * size < frame.height(); row++)
            for (int col = row % 2; col * size < frame.width(); col += 2) {
                float x = frame.left + col * size, y = frame.top + row * size;
                canvas.drawRect(x, y, x + size, y + size, paint);
            }
        canvas.restore();
    }

    private void drawCrop(Canvas canvas) {
        float scale = frame.width() / state.base.getWidth();
        float l = frame.left + crop.left * scale, t = frame.top + crop.top * scale;
        float r = frame.left + crop.right * scale, b = frame.top + crop.bottom * scale;
        paint.setColor(0x99000000);
        canvas.drawRect(frame.left, frame.top, frame.right, t, paint);
        canvas.drawRect(frame.left, b, frame.right, frame.bottom, paint);
        canvas.drawRect(frame.left, t, l, b, paint);
        canvas.drawRect(r, t, frame.right, b, paint);
        paint.setColor(accent);
        float weight = 2 * getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(weight);
        canvas.drawRect(l, t, r, b, paint);
        paint.setColor(0x80ffffff);
        for (int i = 1; i <= 2; i++) {
            float x = l + (r - l) * i / 3, y = t + (b - t) * i / 3;
            canvas.drawLine(x, t, x, b, paint);
            canvas.drawLine(l, y, r, y, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(accent);
        canvas.drawCircle(l, t, weight * 2.5f, paint);
        canvas.drawCircle(r, t, weight * 2.5f, paint);
        canvas.drawCircle(l, b, weight * 2.5f, paint);
        canvas.drawCircle(r, b, weight * 2.5f, paint);
    }

    private void drawStroke(Canvas canvas, Stroke stroke, Paint brushPaint) {
        if (stroke.text != null) {
            canvas.save();
            canvas.translate(stroke.x, stroke.y);
            stroke.text.draw(canvas);
            canvas.restore();
            return;
        }
        brushPaint.setColor(stroke.color);
        brushPaint.setStrokeWidth(stroke.width);
        brushPaint.setStrokeCap(Paint.Cap.ROUND);
        brushPaint.setStrokeJoin(Paint.Join.ROUND);
        brushPaint.setStyle(Paint.Style.STROKE);
        if (stroke.tool == Tool.ERASER) brushPaint.setXfermode(clear);
        if (stroke.tool == Tool.RECTANGLE || stroke.tool == Tool.OVAL) {
            RectF box = new RectF(Math.min(stroke.x, stroke.endX), Math.min(stroke.y, stroke.endY),
                    Math.max(stroke.x, stroke.endX), Math.max(stroke.y, stroke.endY));
            if (stroke.tool == Tool.OVAL) canvas.drawOval(box, brushPaint);
            else canvas.drawRect(box, brushPaint);
        } else if (stroke.tool == Tool.LINE) {
            canvas.drawLine(stroke.x, stroke.y, stroke.endX, stroke.endY, brushPaint);
        } else if (stroke.moved) {
            canvas.drawPath(stroke.path, brushPaint);
        } else {
            brushPaint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(stroke.x, stroke.y, stroke.width / 2, brushPaint);
        }
        brushPaint.setXfermode(null);
        brushPaint.setStyle(Paint.Style.FILL);
        brushPaint.setColor(Color.WHITE);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (frame.isEmpty()) return false;
        if (!isEnabled()) return true;
        float scale = frame.width() / state.base.getWidth();
        float x = clamp((event.getX() - frame.left) / scale, 0, state.base.getWidth());
        float y = clamp((event.getY() - frame.top) / scale, 0, state.base.getHeight());
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!isCropping() && !frame.contains(event.getX(), event.getY())) return false;
            if (isCropping()) beginCrop(x, y, scale);
            else if (!tapTool()) {
                int color = tool == Tool.HIGHLIGHT ? (highlighter & 0xffffff) | 0x56000000 : ink;
                float width = tool == Tool.HIGHLIGHT ? brush * 2.5f : brush;
                active = new Stroke(tool, color, Math.max(1, width / scale), x, y);
            }
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            if (isCropping() && initialCrop != null) moveCrop(x, y);
            else if (active != null) {
                for (int i = 0; i < event.getHistorySize(); i++)
                    active.move(clamp((event.getHistoricalX(i) - frame.left) / scale, 0, state.base.getWidth()),
                            clamp((event.getHistoricalY(i) - frame.top) / scale, 0, state.base.getHeight()));
                active.move(x, y);
                if (action == MotionEvent.ACTION_UP) {
                    state.strokes.add(active);
                    invalidatePreview();
                    active = null;
                    changed();
                }
            }
            if (action == MotionEvent.ACTION_UP) {
                initialCrop = null;
                if (tapTool() && tapListener != null && frame.contains(event.getX(), event.getY()))
                    tapListener.tap(tool, Math.min(state.base.getWidth() - 1, (int) x),
                            Math.min(state.base.getHeight() - 1, (int) y));
                performClick();
            }
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            active = null;
            initialCrop = null;
            invalidate();
        }
        return true;
    }

    private boolean tapTool() { return tool == Tool.DROPPER || tool == Tool.FILL || tool == Tool.TEXT; }

    @Override public boolean performClick() { super.performClick(); return true; }

    private void beginCrop(float x, float y, float scale) {
        initialCrop = new RectF(crop);
        downX = x; downY = y;
        float reach = 24 * getResources().getDisplayMetrics().density / scale;
        handle = 0;
        if (Math.abs(x - crop.left) <= reach && Math.abs(x - crop.left) <= Math.abs(x - crop.right)) handle |= 1;
        else if (Math.abs(x - crop.right) <= reach) handle |= 2;
        if (Math.abs(y - crop.top) <= reach && Math.abs(y - crop.top) <= Math.abs(y - crop.bottom)) handle |= 4;
        else if (Math.abs(y - crop.bottom) <= reach) handle |= 8;
        if (!crop.contains(x, y) && handle == 0) handle = 16;
    }

    private void moveCrop(float x, float y) {
        float dx = x - downX, dy = y - downY;
        float w = state.base.getWidth(), h = state.base.getHeight();
        crop.set(initialCrop);
        if (handle == 0) {
            crop.offset(clamp(dx, -crop.left, w - crop.right), clamp(dy, -crop.top, h - crop.bottom));
        } else if (handle == 16) {
            crop.set(Math.min(x, downX), Math.min(y, downY), Math.max(x, downX), Math.max(y, downY));
            if (crop.width() < 1 || crop.height() < 1) crop.set(initialCrop);
        } else {
            if ((handle & 1) != 0) crop.left = clamp(crop.left + dx, 0, crop.right - 1);
            if ((handle & 2) != 0) crop.right = clamp(crop.right + dx, crop.left + 1, w);
            if ((handle & 4) != 0) crop.top = clamp(crop.top + dy, 0, crop.bottom - 1);
            if ((handle & 8) != 0) crop.bottom = clamp(crop.bottom + dy, crop.top + 1, h);
        }
    }

    private static float clamp(float n, float min, float max) { return Math.max(min, Math.min(max, n)); }

    private static final class EditState {
        final Bitmap base;
        final ArrayList<Stroke> strokes = new ArrayList<>();
        EditState(Bitmap base) { this.base = base; }
    }

    private static final class Stroke {
        final Tool tool;
        final int color;
        final float width, x, y;
        final Path path = new Path();
        StaticLayout text;
        float endX, endY;
        boolean moved;

        Stroke(Tool tool, int color, float width, float x, float y) {
            this.tool = tool; this.color = color; this.width = width; this.x = x; this.y = y;
            endX = x; endY = y;
            path.moveTo(x, y);
        }

        void move(float x, float y) {
            if (x != endX || y != endY) {
                endX = x; endY = y;
                if (tool == Tool.PENCIL || tool == Tool.ERASER || tool == Tool.HIGHLIGHT) path.lineTo(x, y);
                moved = true;
            }
        }
    }
}

final class BucketFill {
    private BucketFill() { }

    static boolean apply(Bitmap image, int x, int y, int color) {
        int width = image.getWidth(), height = image.getHeight();
        int old = image.getPixel(x, y);
        if (old == color) return false;
        int[] pixels = new int[width * height];
        image.getPixels(pixels, 0, width, 0, 0, width, height);
        Seeds seeds = new Seeds();
        seeds.push(y * width + x);
        while (seeds.size != 0) {
            if (Thread.currentThread().isInterrupted()) return false;
            int seed = seeds.points[--seeds.size];
            if (pixels[seed] != old) continue;
            int row = seed / width, start = row * width, end = start + width;
            int a = seed, b = seed + 1;
            while (a > start && pixels[a - 1] == old) a--;
            while (b < end && pixels[b] == old) b++;
            Arrays.fill(pixels, a, b, color);
            if (row > 0) seeds.addRuns(pixels, a - width, b - width, old);
            if (row + 1 < height) seeds.addRuns(pixels, a + width, b + width, old);
        }
        image.setPixels(pixels, 0, width, 0, 0, width, height);
        return true;
    }

    private static final class Seeds {
        int[] points = new int[128];
        int size;

        void push(int point) {
            if (size == points.length) points = Arrays.copyOf(points, points.length * 2);
            points[size++] = point;
        }

        void addRuns(int[] colors, int start, int end, int color) {
            boolean inRun = false;
            for (int i = start; i < end; i++) {
                if (colors[i] == color) {
                    if (!inRun) push(i);
                    inRun = true;
                } else {
                    inRun = false;
                }
            }
        }
    }
}
