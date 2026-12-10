package com.zoeykl.simplegallery;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.Base64;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Gallery's static SVG rasterizer. All painting and geometry use Android's Java graphics APIs. */
final class SvgImages {
    private static final int MAX_XML = 4 * 1024 * 1024;
    private static final int MAX_NODES = 16000, MAX_DEPTH = 96;
    private static final String SVG_NS = "http://www.w3.org/2000/svg";
    private static final Pattern COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern RULE = Pattern.compile("([^{}]+)\\{([^{}]*)\\}");
    private static final Pattern COMPONENT = Pattern.compile("([.#]?)([a-zA-Z0-9_-]+|\\*)");
    private static final Pattern LENGTH = Pattern.compile(
            "([+-]?(?:[0-9]*\\.[0-9]+|[0-9]+\\.?[0-9]*)(?:[eE][+-]?[0-9]+)?)([%a-zA-Z]*)");
    private static final String[] INHERITED = {
            "fill", "stroke", "fill-opacity", "stroke-opacity", "fill-rule", "clip-rule",
            "stroke-width", "stroke-linecap", "stroke-linejoin", "stroke-miterlimit",
            "stroke-dasharray", "stroke-dashoffset", "color", "visibility", "font-size",
            "font-family", "font-weight", "font-style", "text-anchor", "dominant-baseline"
    };

    private final Map<String, Node> ids = new HashMap<>();
    private final ArrayList<Rule> rules = new ArrayList<>();
    private final HashSet<Node> references = new HashSet<>();
    private int drawCount;
    private long layerPixels;
    private long imagePixels;

    private SvgImages() { }

    static boolean looksLikeXml(byte[] data) {
        int i = 0;
        if (data.length >= 3 && (data[0] & 255) == 239 && (data[1] & 255) == 187
                && (data[2] & 255) == 191) i = 3;
        else if (data.length > 3 && ((data[0] & 255) == 255 && (data[1] & 255) == 254
                || (data[0] & 255) == 254 && (data[1] & 255) == 255)) i = 2;
        for (; i < data.length && i < 512; i++) {
            int ch = data[i] & 255;
            if (ch == '<') return true;
            if (ch != 0 && ch != ' ' && ch != '\r' && ch != '\n' && ch != '\t') return false;
        }
        return false;
    }

    static Bitmap read(byte[] xml, int maximum) throws IOException {
        if (xml.length > MAX_XML) throw new IOException("SVG is too large.");
        SvgImages renderer = new SvgImages();
        Node root = renderer.parse(xml);
        RectF box = viewBox(root.attr("viewBox"));
        float naturalWidth = box == null ? 300 : box.width();
        float naturalHeight = box == null ? 150 : box.height();
        float w = length(root.attr("width"), naturalWidth, 16, naturalWidth);
        float h = length(root.attr("height"), naturalHeight, 16, naturalHeight);
        if (box != null && root.attr("height") == null && root.attr("width") != null) h = w * naturalHeight / naturalWidth;
        if (box != null && root.attr("width") == null && root.attr("height") != null) w = h * naturalWidth / naturalHeight;
        if (!(w > 0 && h > 0)) throw new IOException("SVG has no visible viewport.");
        float scale = Math.min(Math.max(1, maximum), 2048) / Math.max(w, h);
        int width = Math.max(1, Math.round(w * scale)), height = Math.max(1, Math.round(h * scale));
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            canvas.scale(width / w, height / h);
            renderer.draw(root, new Viewport(w, h), new HashMap<>(), canvas, true, 0);
            return bitmap;
        } catch (IOException | RuntimeException ex) {
            bitmap.recycle();
            throw ex;
        }
    }

    private Node parse(byte[] data) throws IOException {
        ArrayDeque<Node> stack = new ArrayDeque<>();
        Node document = null;
        int size = 0;
        try {
            XmlPullParser parser = Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
            parser.setInput(new ByteArrayInputStream(data), null);
            int event;
            while ((event = parser.nextToken()) != XmlPullParser.END_DOCUMENT) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("SVG loading cancelled.");
                if (event == XmlPullParser.START_TAG) {
                    if (++size > MAX_NODES || stack.size() >= MAX_DEPTH) throw new IOException("SVG nesting or element limit reached.");
                    String namespace = parser.getNamespace();
                    Node parent = stack.peek();
                    Node node = new Node((namespace == null || namespace.isEmpty() || SVG_NS.equals(namespace))
                            ? parser.getName() : "", parent);
                    for (int i = 0; i < parser.getAttributeCount(); i++)
                        node.attrs.put(parser.getAttributeName(i), parser.getAttributeValue(i));
                    if (parent != null) {
                        parent.children.add(node);
                        parent.content.add(node);
                    } else {
                        document = node;
                    }
                    String id = node.attr("id");
                    if (id != null && !id.isEmpty()) ids.putIfAbsent(id, node);
                    stack.push(node);
                } else if (event == XmlPullParser.END_TAG) {
                    Node node = stack.pop();
                    if ("style".equals(node.tag)) addRules(node.plainText());
                } else if (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT
                        || event == XmlPullParser.ENTITY_REF) {
                    String text = parser.getText();
                    if (text != null && !stack.isEmpty()) stack.peek().content.add(text);
                }
            }
        } catch (XmlPullParserException ex) {
            throw new IOException("SVG XML could not be read.", ex);
        }
        if (document == null || !"svg".equals(document.tag)) throw new IOException("The document has no SVG root.");
        return document;
    }

    private void draw(Node node, Viewport viewport, Map<String, String> inherited, Canvas canvas,
                      boolean allowSymbol, int depth) throws IOException {
        if (depth >= MAX_DEPTH || ++drawCount > MAX_NODES * 2) throw new IOException("SVG drawing is too complex.");
        if ((drawCount & 63) == 0 && Thread.currentThread().isInterrupted())
            throw new IOException("SVG loading cancelled.");
        switch (node.tag) {
            case "": case "defs": case "style": case "linearGradient": case "radialGradient":
            case "stop": case "clipPath": case "mask": case "filter": case "pattern":
            case "metadata": case "title": case "desc": case "script": case "foreignObject": return;
            case "symbol": if (!allowSymbol) return; break;
            default: break;
        }
        Map<String, String> style = style(node, inherited);
        if ("none".equals(style.get("display"))) return;
        boolean shown = !"hidden".equals(style.get("visibility")) && !"collapse".equals(style.get("visibility"));
        float alpha = fraction(style.get("opacity"), 1);
        if (alpha <= 0) return;
        int saved = canvas.save();
        long layer = 0;
        try {
            canvas.concat(transform(node.attr("transform")));
            if ("svg".equals(node.tag) || "symbol".equals(node.tag)) {
                boolean root = node.parent == null;
                float x = root ? 0 : viewport.x(node.attr("x"), 0), y = root ? 0 : viewport.y(node.attr("y"), 0);
                float w = root ? viewport.w : viewport.x(node.attr("width"), viewport.w);
                float h = root ? viewport.h : viewport.y(node.attr("height"), viewport.h);
                if (!(w > 0 && h > 0)) return;
                canvas.translate(x, y);
                canvas.clipRect(0, 0, w, h);
                viewport = mapViewport(canvas, viewBox(node.attr("viewBox")), w, h, node.attr("preserveAspectRatio"));
            }
            float font = fontSize(style);
            Path shape = geometry(node, viewport, font);
            if (shape != null) clip(canvas, style.get("clip-path"), viewport, bounds(shape));
            else clip(canvas, style.get("clip-path"), viewport, new RectF(0, 0, viewport.w, viewport.h));
            if (alpha < 1) {
                RectF clip = new RectF(canvas.getClipBounds());
                Matrix matrix = new Matrix();
                canvas.getMatrix(matrix);
                matrix.mapRect(clip);
                long area = Math.min((long) canvas.getWidth() * canvas.getHeight(),
                        (long) Math.max(0, clip.width()) * (long) Math.max(0, clip.height()));
                if (layerPixels + area > 12L * 1024 * 1024) throw new IOException("Too many stacked SVG opacity layers.");
                layer = area;
                layerPixels += layer;
                canvas.saveLayerAlpha(null, Math.round(alpha * 255));
            }
            if (shape != null) {
                if (shown) paintPath(shape, style, viewport, font, canvas);
            } else if ("use".equals(node.tag)) {
                drawReference(node, viewport, style, canvas, depth);
            } else if ("image".equals(node.tag)) {
                if (shown) drawImage(node, viewport, canvas);
            } else if ("text".equals(node.tag)) {
                Cursor cursor = new Cursor(viewport.x(node.attr("x"), 0), viewport.y(node.attr("y"), 0));
                drawText(node, cursor, style, viewport, canvas, depth, shown);
            } else {
                for (Node child : node.children) {
                    draw(child, viewport, style, canvas, false, depth + 1);
                    if ("switch".equals(node.tag)) break;
                }
            }
        } finally {
            layerPixels -= layer;
            canvas.restoreToCount(saved);
        }
    }

    private void drawReference(Node node, Viewport viewport, Map<String, String> style, Canvas canvas, int depth)
            throws IOException {
        Node target = localReference(node.attr("href"));
        if (target == null || !references.add(target)) return;
        int saved = canvas.save();
        try {
            canvas.translate(viewport.x(node.attr("x"), 0), viewport.y(node.attr("y"), 0));
            Viewport targetViewport = viewport;
            if ("svg".equals(target.tag) || "symbol".equals(target.tag)) {
                targetViewport = new Viewport(viewport.x(node.attr("width"), viewport.w),
                        viewport.y(node.attr("height"), viewport.h));
            }
            draw(target, targetViewport, style, canvas, true, depth + 1);
        } finally {
            canvas.restoreToCount(saved);
            references.remove(target);
        }
    }

    private void drawText(Node node, Cursor cursor, Map<String, String> style, Viewport viewport,
                          Canvas canvas, int depth, boolean shown) throws IOException {
        if (depth >= MAX_DEPTH || ++drawCount > MAX_NODES * 2) throw new IOException("SVG text is too complex.");
        float font = fontSize(style);
        if (node.attr("x") != null) cursor.x = viewport.x(node.attr("x"), cursor.x);
        if (node.attr("y") != null) cursor.y = viewport.y(node.attr("y"), cursor.y);
        cursor.x += viewport.x(node.attr("dx"), 0);
        cursor.y += viewport.y(node.attr("dy"), 0);
        Paint measure = new Paint(Paint.ANTI_ALIAS_FLAG);
        configureText(measure, style, font);
        String anchor = style.get("text-anchor");
        if ("text".equals(node.tag) || node.attr("x") != null) {
            String text = node.plainText().replaceAll("\\s+", " ").trim();
            float width = measure.measureText(text);
            if ("middle".equals(anchor)) cursor.x -= width / 2;
            else if ("end".equals(anchor)) cursor.x -= width;
        }
        for (Object part : node.content) {
            if (part instanceof Node) {
                Node child = (Node) part;
                if (!"tspan".equals(child.tag) && !"a".equals(child.tag)) continue;
                Map<String, String> childStyle = style(child, style);
                if ("none".equals(childStyle.get("display"))) continue;
                drawText(child, cursor, childStyle, viewport, canvas, depth + 1,
                        !"hidden".equals(childStyle.get("visibility")) && !"collapse".equals(childStyle.get("visibility")));
            } else {
                String text = ((String) part).replaceAll("\\s+", " ");
                if (!cursor.started) text = text.replaceFirst("^ +", "");
                if (text.isEmpty()) continue;
                cursor.started = true;
                float width = measure.measureText(text);
                if (shown) {
                    float baseline = cursor.y;
                    String alignment = style.get("dominant-baseline");
                    if ("middle".equals(alignment) || "central".equals(alignment))
                        baseline -= (measure.ascent() + measure.descent()) / 2;
                    RectF bounds = new RectF(cursor.x, baseline + measure.ascent(), cursor.x + width, baseline + measure.descent());
                    for (boolean stroke : new boolean[]{false, true}) {
                        Paint p = paint(style, stroke, viewport, bounds, font);
                        if (p == null) continue;
                        configureText(p, style, font);
                        canvas.drawText(text, cursor.x, baseline, p);
                    }
                }
                cursor.x += width;
            }
        }
    }

    private static void configureText(Paint paint, Map<String, String> style, float size) {
        int face = Typeface.NORMAL;
        String weight = style.get("font-weight"), slant = style.get("font-style");
        if ("bold".equals(weight) || number(weight, 400) >= 600) face |= Typeface.BOLD;
        if ("italic".equals(slant) || "oblique".equals(slant)) face |= Typeface.ITALIC;
        String family = style.get("font-family");
        if (family != null) family = family.split(",", 2)[0].trim().replace("\"", "").replace("'", "");
        paint.setTypeface(Typeface.create(family, face));
        paint.setTextSize(size);
    }

    private void drawImage(Node node, Viewport viewport, Canvas canvas) {
        String href = node.attr("href");
        if (href == null || !href.startsWith("data:image/") || href.length() > MAX_XML) return;
        int delimiter = href.indexOf(',');
        if (delimiter < 0) return;
        String header = href.substring(0, delimiter).toLowerCase(Locale.ROOT);
        if (!header.matches("data:image/(png|jpe?g|webp|gif|bmp);base64")) return;
        float x = viewport.x(node.attr("x"), 0), y = viewport.y(node.attr("y"), 0);
        float w = viewport.x(node.attr("width"), 0), h = viewport.y(node.attr("height"), 0);
        if (!(w > 0 && h > 0)) return;
        Bitmap bitmap = null;
        try {
            byte[] bytes = Base64.decode(href.substring(delimiter + 1), Base64.DEFAULT);
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opt);
            if (opt.outWidth <= 0 || opt.outHeight <= 0) return;
            opt.inSampleSize = 1;
            while (Math.max(opt.outWidth, opt.outHeight) / opt.inSampleSize > 1536) opt.inSampleSize *= 2;
            imagePixels += (long) (opt.outWidth / opt.inSampleSize) * (opt.outHeight / opt.inSampleSize);
            if (imagePixels > 12L * 1024 * 1024) return;
            opt.inJustDecodeBounds = false;
            bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opt);
            if (bitmap == null) return;
            int saved = canvas.save();
            try {
                canvas.translate(x, y);
                canvas.clipRect(0, 0, w, h);
                mapViewport(canvas, new RectF(0, 0, bitmap.getWidth(), bitmap.getHeight()), w, h,
                        node.attr("preserveAspectRatio"));
                canvas.drawBitmap(bitmap, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
            } finally {
                canvas.restoreToCount(saved);
            }
        } catch (IllegalArgumentException ignored) {
            // The linked data URI is malformed.
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    private void clip(Canvas canvas, String value, Viewport viewport, RectF bounds) throws IOException {
        Node node = urlReference(value);
        if (node == null || !"clipPath".equals(node.tag)) return;
        boolean object = "objectBoundingBox".equals(node.attr("clipPathUnits"));
        Path path = clipGeometry(node, object ? new Viewport(1, 1) : viewport, new HashMap<>(), 0);
        if (object) {
            Matrix units = new Matrix();
            units.setScale(bounds.width(), bounds.height());
            units.postTranslate(bounds.left, bounds.top);
            path.transform(units);
        }
        canvas.clipPath(path);
    }

    private Path clipGeometry(Node node, Viewport viewport, Map<String, String> inherited, int depth) throws IOException {
        if (depth >= MAX_DEPTH || ++drawCount > MAX_NODES * 2) throw new IOException("SVG clipping is too complex.");
        Map<String, String> style = style(node, inherited);
        Path result = new Path();
        if ("none".equals(style.get("display")) || "hidden".equals(style.get("visibility"))) return result;
        Path own = geometry(node, viewport, fontSize(style));
        if (own != null) {
            own.setFillType("evenodd".equals(style.get("clip-rule")) ? Path.FillType.EVEN_ODD : Path.FillType.WINDING);
            result = own;
        } else if ("use".equals(node.tag)) {
            Node target = localReference(node.attr("href"));
            if (target != null && references.add(target)) {
                try {
                    result = clipGeometry(target, viewport, style, depth + 1);
                    result.offset(viewport.x(node.attr("x"), 0), viewport.y(node.attr("y"), 0));
                } finally { references.remove(target); }
            }
        } else {
            for (Node child : node.children) {
                Path piece = clipGeometry(child, viewport, style, depth + 1);
                if (result.isEmpty()) result = piece;
                else if (!piece.isEmpty()) result.op(piece, Path.Op.UNION);
            }
        }
        result.transform(transform(node.attr("transform")));
        return result;
    }

    private void paintPath(Path shape, Map<String, String> style, Viewport viewport, float font, Canvas canvas) throws IOException {
        if ("evenodd".equals(style.get("fill-rule"))) shape.setFillType(Path.FillType.EVEN_ODD);
        RectF bounds = bounds(shape);
        Paint fill = paint(style, false, viewport, bounds, font);
        if (fill != null) canvas.drawPath(shape, fill);
        Paint stroke = paint(style, true, viewport, bounds, font);
        if (stroke != null) canvas.drawPath(shape, stroke);
    }

    private Paint paint(Map<String, String> style, boolean stroke, Viewport viewport, RectF bounds, float font) throws IOException {
        String value = style.get(stroke ? "stroke" : "fill");
        if ("none".equals(value) || stroke && value == null) return null;
        float alpha = fraction(style.get(stroke ? "stroke-opacity" : "fill-opacity"), 1);
        if (alpha <= 0) return null;
        int current = color(style.get("color"), Color.BLACK);
        Shader shader = null;
        if (value != null && value.startsWith("url(")) {
            Node target = urlReference(value);
            if (target != null) shader = gradient(target, viewport, bounds, current);
            int end = value.indexOf(')');
            value = end >= 0 ? value.substring(end + 1).trim() : "";
            if ("none".equals(value) && shader == null) return null;
            if (value.isEmpty() && shader == null) return null;
        }
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (shader == null) {
            int base = color(value, current);
            paint.setColor((base & 0xffffff) | (Math.round(Color.alpha(base) * alpha) << 24));
        } else {
            paint.setShader(shader);
            paint.setAlpha(Math.round(alpha * 255));
        }
        if (!stroke) return paint;
        float width = length(style.get("stroke-width"), viewport.diagonal(), font, 1);
        if (width <= 0) return null;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        String cap = style.get("stroke-linecap"), join = style.get("stroke-linejoin");
        paint.setStrokeCap("round".equals(cap) ? Paint.Cap.ROUND : "square".equals(cap) ? Paint.Cap.SQUARE : Paint.Cap.BUTT);
        paint.setStrokeJoin("round".equals(join) ? Paint.Join.ROUND : "bevel".equals(join) ? Paint.Join.BEVEL : Paint.Join.MITER);
        paint.setStrokeMiter(Math.max(1, number(style.get("stroke-miterlimit"), 4)));
        String dash = style.get("stroke-dasharray");
        if (dash != null && !dash.equals("none")) {
            String[] pieces = dash.trim().split("[\\s,]+");
            int count = pieces.length;
            if (count > 0 && count <= 80) {
                float[] intervals = new float[count % 2 == 0 ? count : count * 2];
                boolean usable = true;
                for (int i = 0; i < intervals.length; i++) {
                    intervals[i] = length(pieces[i % count], viewport.diagonal(), font, 0);
                    usable &= intervals[i] > 0;
                }
                if (usable) paint.setPathEffect(new DashPathEffect(intervals,
                        length(style.get("stroke-dashoffset"), viewport.diagonal(), font, 0)));
            }
        }
        return paint;
    }

    private Shader gradient(Node source, Viewport viewport, RectF bounds, int current) throws IOException {
        boolean radial = "radialGradient".equals(source.tag);
        if (!radial && !"linearGradient".equals(source.tag)) return null;
        HashMap<String, String> values = new HashMap<>();
        ArrayList<Node> stops = new ArrayList<>();
        HashSet<Node> visited = new HashSet<>();
        for (Node node = source; node != null && visited.add(node) && visited.size() <= 32;
             node = localReference(node.attr("href"))) {
            for (Map.Entry<String, String> attr : node.attrs.entrySet()) values.putIfAbsent(attr.getKey(), attr.getValue());
            if (stops.isEmpty()) for (Node stop : node.children) if ("stop".equals(stop.tag)) stops.add(stop);
        }
        if (stops.isEmpty()) return null;
        int[] colors = new int[Math.max(2, stops.size())];
        float[] positions = new float[colors.length];
        float last = 0;
        Map<String, String> inherited = style(source, new HashMap<>());
        for (int i = 0; i < stops.size(); i++) {
            Node stop = stops.get(i);
            Map<String, String> style = style(stop, inherited);
            positions[i] = last = Math.max(last, fraction(stop.attr("offset"), 0));
            int base = color(style.get("stop-color"), color(style.get("color"), current));
            colors[i] = (base & 0xffffff) | (Math.round(Color.alpha(base) * fraction(style.get("stop-opacity"), 1)) << 24);
        }
        if (stops.size() == 1) {
            colors[1] = colors[0];
            positions[0] = 0; positions[1] = 1;
        }
        boolean object = !"userSpaceOnUse".equals(values.get("gradientUnits"));
        if (object && bounds.isEmpty()) return null;
        Viewport space = object ? new Viewport(1, 1) : viewport;
        String spread = values.get("spreadMethod");
        Shader.TileMode tile = "reflect".equals(spread) ? Shader.TileMode.MIRROR
                : "repeat".equals(spread) ? Shader.TileMode.REPEAT : Shader.TileMode.CLAMP;
        Shader shader;
        if (radial) {
            float x = space.x(values.get("cx"), space.w / 2), y = space.y(values.get("cy"), space.h / 2);
            float r = length(values.get("r"), space.diagonal(), 16, space.diagonal() / 2);
            if (r <= 0) return new LinearGradient(0, 0, 1, 0, colors[colors.length - 1], colors[colors.length - 1], tile);
            shader = new RadialGradient(x, y, r, colors, positions, tile);
        } else {
            float x1 = space.x(values.get("x1"), 0), y1 = space.y(values.get("y1"), 0);
            float x2 = space.x(values.get("x2"), space.w), y2 = space.y(values.get("y2"), 0);
            if (x1 == x2 && y1 == y2)
                return new LinearGradient(0, 0, 1, 0, colors[colors.length - 1], colors[colors.length - 1], tile);
            shader = new LinearGradient(x1, y1, x2, y2, colors, positions, tile);
        }
        Matrix matrix = new Matrix();
        if (object) {
            matrix.setScale(bounds.width(), bounds.height());
            matrix.postTranslate(bounds.left, bounds.top);
        }
        matrix.preConcat(transform(values.get("gradientTransform")));
        shader.setLocalMatrix(matrix);
        return shader;
    }

    private Node localReference(String href) {
        return href != null && href.startsWith("#") ? ids.get(href.substring(1)) : null;
    }

    private Node urlReference(String value) {
        if (value == null || !value.startsWith("url(")) return null;
        int end = value.indexOf(')');
        if (end < 0) return null;
        String href = value.substring(4, end).trim();
        if (href.length() >= 2 && (href.charAt(0) == '\'' || href.charAt(0) == '"')
                && href.charAt(href.length() - 1) == href.charAt(0)) href = href.substring(1, href.length() - 1);
        return localReference(href);
    }

    private static RectF bounds(Path path) {
        RectF result = new RectF();
        path.computeBounds(result, true);
        return result;
    }

    private static Path geometry(Node node, Viewport viewport, float font) throws IOException {
        Path path = new Path();
        switch (node.tag) {
            case "path":
                if (node.parsedPath == null) node.parsedPath = Paths.read(node.attr("d"));
                return new Path(node.parsedPath);
            case "rect": {
                float x = viewport.x(node.attr("x"), 0), y = viewport.y(node.attr("y"), 0);
                float w = viewport.x(node.attr("width"), 0), h = viewport.y(node.attr("height"), 0);
                if (!(w > 0 && h > 0)) return path;
                float rx = viewport.x(node.attr("rx"), -1), ry = viewport.y(node.attr("ry"), -1);
                if (rx < 0) rx = Math.max(0, ry);
                if (ry < 0) ry = rx;
                path.addRoundRect(x, y, x + w, y + h, Math.min(rx, w / 2), Math.min(ry, h / 2), Path.Direction.CW);
                return path;
            }
            case "circle": case "ellipse": {
                float x = viewport.x(node.attr("cx"), 0), y = viewport.y(node.attr("cy"), 0);
                float r = length(node.attr("r"), viewport.diagonal(), font, 0);
                float rx = "circle".equals(node.tag) ? r : viewport.x(node.attr("rx"), 0);
                float ry = "circle".equals(node.tag) ? r : viewport.y(node.attr("ry"), 0);
                if (rx > 0 && ry > 0) path.addOval(x - rx, y - ry, x + rx, y + ry, Path.Direction.CW);
                return path;
            }
            case "line":
                path.moveTo(viewport.x(node.attr("x1"), 0), viewport.y(node.attr("y1"), 0));
                path.lineTo(viewport.x(node.attr("x2"), 0), viewport.y(node.attr("y2"), 0));
                return path;
            case "polygon": case "polyline": {
                Numbers points = new Numbers(node.attr("points"));
                if (points.more()) {
                    path.moveTo(points.next(), points.next());
                    while (points.more()) path.lineTo(points.next(), points.next());
                }
                if ("polygon".equals(node.tag)) path.close();
                return path;
            }
            default:
                return null;
        }
    }

    private static Matrix transform(String transform) throws IOException {
        Matrix result = new Matrix();
        if (transform == null || transform.trim().isEmpty() || "none".equals(transform.trim())) return result;
        int at = 0;
        while (at < transform.length()) {
            while (at < transform.length() && Numbers.separator(transform.charAt(at))) at++;
            if (at == transform.length()) break;
            int left = transform.indexOf('(', at), right = left < 0 ? -1 : transform.indexOf(')', left + 1);
            if (right < 0) throw new IOException("Malformed SVG transform.");
            String name = transform.substring(at, left).trim();
            Numbers values = new Numbers(transform.substring(left + 1, right));
            Matrix next = new Matrix();
            float a = values.next();
            switch (name) {
                case "matrix": {
                    float b = values.next(), c = values.next(), d = values.next(), e = values.next(), f = values.next();
                    next.setValues(new float[]{a, c, e, b, d, f, 0, 0, 1});
                    break;
                }
                case "translate": next.setTranslate(a, values.more() ? values.next() : 0); break;
                case "scale": next.setScale(a, values.more() ? values.next() : a); break;
                case "rotate":
                    if (values.more()) next.setRotate(a, values.next(), values.next()); else next.setRotate(a);
                    break;
                case "skewX": next.setSkew((float) Math.tan(Math.toRadians(a)), 0); break;
                case "skewY": next.setSkew(0, (float) Math.tan(Math.toRadians(a))); break;
                default: throw new IOException("Unknown SVG transform.");
            }
            if (values.more()) throw new IOException("Unexpected SVG transform value.");
            result.preConcat(next);
            at = right + 1;
        }
        return result;
    }

    private static RectF viewBox(String value) throws IOException {
        if (value == null) return null;
        Numbers fields = new Numbers(value);
        float x = fields.next(), y = fields.next(), w = fields.next(), h = fields.next();
        if (!(w > 0 && h > 0) || fields.more()) throw new IOException("Invalid SVG viewBox.");
        RectF rect = new RectF(x, y, x + w, y + h);
        if (rect.isEmpty()) throw new IOException("Invalid SVG viewBox.");
        return rect;
    }

    private static Viewport mapViewport(Canvas canvas, RectF box, float w, float h, String aspect) {
        if (box == null) return new Viewport(w, h);
        String mode = aspect == null ? "xMidYMid" : aspect.trim();
        float sx = w / box.width(), sy = h / box.height();
        if (!mode.equals("none")) {
            float scale = mode.contains("slice") ? Math.max(sx, sy) : Math.min(sx, sy);
            float extraX = w - box.width() * scale, extraY = h - box.height() * scale;
            canvas.translate(mode.contains("xMin") ? 0 : mode.contains("xMax") ? extraX : extraX / 2,
                    mode.contains("YMin") ? 0 : mode.contains("YMax") ? extraY : extraY / 2);
            sx = sy = scale;
        }
        canvas.scale(sx, sy);
        canvas.translate(-box.left, -box.top);
        return new Viewport(box.width(), box.height());
    }

    private void addRules(String css) {
        Matcher matcher = RULE.matcher(COMMENT.matcher(css).replaceAll(""));
        while (rules.size() < 300 && matcher.find()) {
            Map<String, String> props = declarations(matcher.group(2));
            for (String selector : matcher.group(1).split(",")) {
                if (rules.size() >= 300) break;
                Rule rule = Rule.create(selector.trim(), props);
                if (rule != null) rules.add(rule);
            }
        }
    }

    private Map<String, String> style(Node node, Map<String, String> inherited) {
        Map<String, String> result = new HashMap<>();
        for (String key : INHERITED) if (inherited.containsKey(key)) result.put(key, inherited.get(key));
        for (Map.Entry<String, String> attribute : node.attrs.entrySet()) result.put(attribute.getKey(), attribute.getValue());
        Map<String, Integer> ranks = new HashMap<>();
        for (Rule rule : rules) {
            if (!rule.matches(node)) continue;
            for (Map.Entry<String, String> property : rule.properties.entrySet()) {
                int highest = ranks.getOrDefault(property.getKey(), -1);
                if (rule.rank < highest) continue;
                result.put(property.getKey(), property.getValue());
                ranks.put(property.getKey(), rule.rank);
            }
        }
        result.putAll(declarations(node.attr("style")));
        for (String key : INHERITED) {
            if ("inherit".equals(result.get(key))) {
                if (inherited.get(key) == null) result.remove(key);
                else result.put(key, inherited.get(key));
            }
        }
        String font = result.get("font-size");
        if (font != null && (font.endsWith("%") || font.endsWith("em") || font.endsWith("ex"))
                && (node.attr("font-size") != null || !font.equals(inherited.get("font-size")))) {
            float previous = fontSize(inherited);
            result.put("font-size", Float.toString(length(font, previous, previous, previous)));
        }
        return result;
    }

    private static Map<String, String> declarations(String input) {
        Map<String, String> pairs = new HashMap<>();
        if (input != null) for (String part : input.split(";")) {
            int colon = part.indexOf(':');
            if (colon <= 0) continue;
            String value = part.substring(colon + 1).trim();
            if (value.endsWith("!important")) value = value.substring(0, value.length() - 10).trim();
            pairs.put(part.substring(0, colon).trim().toLowerCase(Locale.ROOT), value);
        }
        return pairs;
    }

    private static float fontSize(Map<String, String> style) {
        return Math.max(1, Math.min(2000, length(style.get("font-size"), 16, 16, 16)));
    }

    private static float number(String value, float fallback) {
        return length(value, 1, 1, fallback);
    }

    private static float fraction(String value, float fallback) {
        return Math.max(0, Math.min(1, length(value, 1, 1, fallback)));
    }

    private static float length(String text, float percent, float font, float fallback) {
        if (text == null) return fallback;
        Matcher matcher = LENGTH.matcher(text.trim());
        if (!matcher.matches()) return fallback;
        float value;
        try { value = Float.parseFloat(matcher.group(1)); }
        catch (NumberFormatException ex) { return fallback; }
        switch (matcher.group(2).toLowerCase(Locale.ROOT)) {
            case "": case "px": break;
            case "%": value *= percent / 100; break;
            case "em": value *= font; break;
            case "ex": value *= font / 2; break;
            case "in": value *= 96; break;
            case "cm": value *= 96 / 2.54f; break;
            case "mm": value *= 96 / 25.4f; break;
            case "q": value *= 96 / 101.6f; break;
            case "pt": value *= 96 / 72f; break;
            case "pc": value *= 16; break;
            default: return fallback;
        }
        return Float.isFinite(value) && Math.abs(value) <= 1e8f ? value : fallback;
    }

    private static int color(String value, int current) {
        if (value == null) return Color.BLACK;
        value = value.trim().toLowerCase(Locale.ROOT);
        if ("currentcolor".equals(value) || "inherit".equals(value)) return current;
        if ("transparent".equals(value) || "none".equals(value)) return Color.TRANSPARENT;
        try {
            if (value.startsWith("#")) {
                String digits = value.substring(1);
                if (digits.length() == 3 || digits.length() == 4) {
                    StringBuilder expanded = new StringBuilder();
                    for (char digit : digits.toCharArray()) expanded.append(digit).append(digit);
                    digits = expanded.toString();
                }
                if (digits.length() == 8) return (int) ((Long.parseLong(digits, 16) >>> 8)
                        | (Long.parseLong(digits.substring(6), 16) << 24));
                return Color.parseColor("#" + digits);
            }
            int open = value.indexOf('(');
            if (open > 0 && value.endsWith(")")) {
                String[] parts = value.substring(open + 1, value.length() - 1).trim().split("[,\\s/]+");
                if (parts.length == 3 || parts.length == 4) {
                    int a = parts.length == 4 ? Math.round(fraction(parts[3], 1) * 255) : 255;
                    if (value.startsWith("rgb")) return Color.argb(a, channel(parts[0]), channel(parts[1]), channel(parts[2]));
                    if (value.startsWith("hsl")) {
                        float light = fraction(parts[2], 0), saturation = fraction(parts[1], 0);
                        float v = light + saturation * Math.min(light, 1 - light);
                        float hue = (number(parts[0].replaceFirst("deg$", ""), 0) % 360 + 360) % 360;
                        return Color.HSVToColor(a, new float[]{hue, v == 0 ? 0 : 2 * (1 - light / v), v});
                    }
                }
            }
            switch (value) {
                case "green": return 0xff008000;
                case "gray": case "grey": return 0xff808080;
                case "rebeccapurple": return 0xff663399;
                case "orange": return 0xffffa500;
                case "pink": return 0xffffc0cb;
                case "brown": return 0xffa52a2a;
                case "gold": return 0xffffd700;
                case "violet": return 0xffee82ee;
                case "steelblue": return 0xff4682b4;
                case "whitesmoke": return 0xfff5f5f5;
                default: return Color.parseColor(value);
            }
        } catch (IllegalArgumentException | IndexOutOfBoundsException ignored) {
            return current;
        }
    }

    private static int channel(String text) { return Math.round(Math.max(0, Math.min(255, length(text, 255, 1, 0)))); }

    private static final class Node {
        final String tag;
        final Node parent;
        final Map<String, String> attrs = new HashMap<>();
        final ArrayList<Node> children = new ArrayList<>();
        final ArrayList<Object> content = new ArrayList<>();
        Path parsedPath;
        Node(String tag, Node parent) { this.tag = tag; this.parent = parent; }
        String attr(String key) { return attrs.get(key); }

        String plainText() {
            StringBuilder text = new StringBuilder();
            appendText(text);
            return text.toString();
        }

        private void appendText(StringBuilder out) {
            for (Object value : content) {
                if (value instanceof Node) ((Node) value).appendText(out);
                else out.append((String) value);
            }
        }
    }

    private static final class Cursor {
        float x, y;
        boolean started;
        Cursor(float x, float y) { this.x = x; this.y = y; }
    }

    private static final class Viewport {
        final float w, h;
        Viewport(float w, float h) { this.w = w; this.h = h; }
        float x(String value, float fallback) { return length(value, w, 16, fallback); }
        float y(String value, float fallback) { return length(value, h, 16, fallback); }
        float diagonal() { return (float) (Math.hypot(w, h) / Math.sqrt(2)); }
    }

    private static final class Rule {
        final Part[] path;
        final boolean[] direct;
        final int rank;
        final Map<String, String> properties;

        Rule(Part[] path, boolean[] direct, int rank, Map<String, String> properties) {
            this.path = path;
            this.direct = direct;
            this.rank = rank;
            this.properties = properties;
        }

        static Rule create(String selector, Map<String, String> properties) {
            if (selector.isEmpty() || selector.startsWith("@")) return null;
            String[] tokens = selector.replace(">", " > ").trim().split("\\s+");
            ArrayList<Part> parts = new ArrayList<>();
            boolean[] direct = new boolean[tokens.length];
            int rank = 0;
            boolean child = false;
            for (String token : tokens) {
                if (token.equals(">")) {
                    if (parts.isEmpty() || child) return null;
                    child = true;
                    continue;
                }
                Matcher match = COMPONENT.matcher(token);
                Part part = new Part();
                int offset = 0;
                while (match.find()) {
                    if (match.start() != offset) return null;
                    offset = match.end();
                    String name = match.group(2);
                    switch (match.group(1)) {
                        case "#": part.id = name; rank += 100; break;
                        case ".": part.classes.add(name); rank += 10; break;
                        default: if (!"*".equals(name)) { part.tag = name; rank++; } break;
                    }
                }
                if (offset != token.length()) return null;
                direct[parts.size()] = child;
                child = false;
                parts.add(part);
            }
            if (child || parts.isEmpty() || parts.size() > 12) return null;
            return new Rule(parts.toArray(new Part[0]), direct, rank, properties);
        }

        boolean matches(Node node) {
            for (int i = path.length - 1; i >= 0; i--) {
                if (node == null || !path[i].matches(node)) return false;
                if (i == 0) return true;
                node = node.parent;
                if (!direct[i]) while (node != null && !path[i - 1].matches(node)) node = node.parent;
            }
            return false;
        }
    }

    private static final class Part {
        String tag, id;
        final ArrayList<String> classes = new ArrayList<>();
        boolean matches(Node node) {
            if (tag != null && !tag.equals(node.tag) || id != null && !id.equals(node.attr("id"))) return false;
            if (!classes.isEmpty()) {
                String list = node.attr("class");
                if (list == null) return false;
                String[] tokens = list.trim().split("\\s+");
                for (String required : classes) {
                    boolean exists = false;
                    for (String token : tokens) if (token.equals(required)) { exists = true; break; }
                    if (!exists) return false;
                }
            }
            return true;
        }
    }

    private static final class Numbers {
        final String value;
        int position;
        Numbers(String value) { this.value = value == null ? "" : value; }
        static boolean separator(char c) { return c == ',' || Character.isWhitespace(c); }
        boolean more() {
            while (position < value.length() && separator(value.charAt(position))) position++;
            return position < value.length();
        }
        char peek() { return more() ? value.charAt(position) : '\0'; }
        boolean flag() throws IOException {
            char c = peek();
            if (c != '0' && c != '1') throw new IOException("Invalid SVG arc flag.");
            position++;
            return c == '1';
        }
        float next() throws IOException {
            if (!more()) throw new IOException("Missing SVG coordinate.");
            int start = position;
            if (value.charAt(position) == '+' || value.charAt(position) == '-') position++;
            while (digit()) position++;
            if (position < value.length() && value.charAt(position) == '.') {
                position++;
                while (digit()) position++;
            }
            if (position < value.length() && (value.charAt(position) == 'e' || value.charAt(position) == 'E')) {
                position++;
                if (position < value.length() && (value.charAt(position) == '+' || value.charAt(position) == '-')) position++;
                while (digit()) position++;
            }
            if (position == start || position - start > 48) throw new IOException("Invalid SVG coordinate.");
            try {
                float result = Float.parseFloat(value.substring(start, position));
                if (Float.isFinite(result) && Math.abs(result) <= 1e8f) return result;
            } catch (NumberFormatException ignored) { }
            throw new IOException("Invalid SVG coordinate.");
        }
        private boolean digit() {
            return position < value.length() && value.charAt(position) >= '0' && value.charAt(position) <= '9';
        }
    }

    private static final class Paths {
        private final Path path = new Path();
        private final Numbers numbers;
        private float x, y, startX, startY, cx, cy;
        private char command, previous;

        private Paths(String definition) { numbers = new Numbers(definition); }

        static Path read(String definition) throws IOException { return new Paths(definition).read(); }

        private Path read() throws IOException {
            int segments = 0;
            while (numbers.more()) {
                if (++segments > 65536) throw new IOException("SVG path has too many segments.");
                char next = numbers.peek();
                if (Character.isLetter(next)) {
                    command = next;
                    numbers.position++;
                }
                if (command == 0 || previous == 0 && Character.toUpperCase(command) != 'M')
                    throw new IOException("SVG path must begin with M.");
                boolean relative = Character.isLowerCase(command);
                char upper = Character.toUpperCase(command);
                switch (upper) {
                    case 'M':
                        x = px(relative); y = py(relative);
                        startX = x; startY = y;
                        path.moveTo(x, y);
                        command = relative ? 'l' : 'L';
                        break;
                    case 'Z':
                        path.close(); x = startX; y = startY; command = 0;
                        break;
                    case 'L': line(px(relative), py(relative)); break;
                    case 'H': line(px(relative), y); break;
                    case 'V': line(x, py(relative)); break;
                    case 'C': {
                        float a = px(relative), b = py(relative), c = px(relative), d = py(relative);
                        cubic(a, b, c, d, px(relative), py(relative));
                        break;
                    }
                    case 'S': {
                        float a = previous == 'C' || previous == 'S' ? 2 * x - cx : x;
                        float b = previous == 'C' || previous == 'S' ? 2 * y - cy : y;
                        float c = px(relative), d = py(relative);
                        cubic(a, b, c, d, px(relative), py(relative));
                        break;
                    }
                    case 'Q': {
                        float a = px(relative), b = py(relative);
                        quad(a, b, px(relative), py(relative));
                        break;
                    }
                    case 'T':
                        quad(previous == 'Q' || previous == 'T' ? 2 * x - cx : x,
                                previous == 'Q' || previous == 'T' ? 2 * y - cy : y, px(relative), py(relative));
                        break;
                    case 'A': {
                        float rx = numbers.next(), ry = numbers.next(), angle = numbers.next();
                        boolean large = numbers.flag(), sweep = numbers.flag();
                        arc(rx, ry, angle, large, sweep, px(relative), py(relative));
                        break;
                    }
                    default: throw new IOException("Unsupported SVG path command.");
                }
                previous = upper;
            }
            return path;
        }

        private float px(boolean relative) throws IOException { return numbers.next() + (relative ? x : 0); }
        private float py(boolean relative) throws IOException { return numbers.next() + (relative ? y : 0); }
        private void line(float endX, float endY) { path.lineTo(endX, endY); x = endX; y = endY; }

        private void cubic(float a, float b, float c, float d, float endX, float endY) {
            path.cubicTo(a, b, c, d, endX, endY); cx = c; cy = d; x = endX; y = endY;
        }

        private void quad(float a, float b, float endX, float endY) {
            path.quadTo(a, b, endX, endY); cx = a; cy = b; x = endX; y = endY;
        }

        private void arc(double rx, double ry, double degrees, boolean large, boolean sweep, float endX, float endY) {
            if (endX == x && endY == y) return;
            rx = Math.abs(rx); ry = Math.abs(ry);
            if (rx == 0 || ry == 0) { line(endX, endY); return; }
            double angle = Math.toRadians(degrees % 360), cos = Math.cos(angle), sin = Math.sin(angle);
            double dx = (x - endX) / 2.0, dy = (y - endY) / 2.0;
            double u = cos * dx + sin * dy, v = -sin * dx + cos * dy;
            double radius = Math.hypot(u / rx, v / ry);
            if (radius > 1) { rx *= radius; ry *= radius; }
            double uu = u / rx, vv = v / ry, sum = uu * uu + vv * vv;
            double factor = (large == sweep ? -1 : 1) * Math.sqrt(Math.max(0, (1 - sum) / sum));
            double centerU = factor * vv, centerV = -factor * uu;
            double centerX = (x + endX) / 2.0 + cos * centerU * rx - sin * centerV * ry;
            double centerY = (y + endY) / 2.0 + sin * centerU * rx + cos * centerV * ry;
            double start = Math.atan2(vv - centerV, uu - centerU);
            double end = Math.atan2(-vv - centerV, -uu - centerU);
            double delta = end - start;
            if (sweep && delta < 0) delta += 2 * Math.PI;
            if (!sweep && delta > 0) delta -= 2 * Math.PI;
            int segments = Math.max(1, (int) Math.ceil(Math.abs(delta) / (Math.PI / 2)));
            double step = delta / segments, tangent = 4.0 / 3 * Math.tan(step / 4);
            double a = rx * cos, b = -ry * sin, c = rx * sin, d = ry * cos;
            for (int i = 0; i < segments; i++) {
                double t = start + i * step, n = t + step;
                double tx = Math.cos(t), ty = Math.sin(t), nx = Math.cos(n), ny = Math.sin(n);
                double p = tx - tangent * ty, q = ty + tangent * tx;
                double r = nx + tangent * ny, s = ny - tangent * nx;
                path.cubicTo((float) (centerX + a * p + b * q), (float) (centerY + c * p + d * q),
                        (float) (centerX + a * r + b * s), (float) (centerY + c * r + d * s),
                        i + 1 == segments ? endX : (float) (centerX + a * nx + b * ny),
                        i + 1 == segments ? endY : (float) (centerY + c * nx + d * ny));
            }
            x = endX; y = endY;
        }
    }
}
