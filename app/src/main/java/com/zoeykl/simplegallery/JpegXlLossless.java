package com.zoeykl.simplegallery;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.TreeMap;

/**
 * First-party reader for the sRGB, integer Modular profile of JPEG XL.
 * Bitstream layout follows ISO/IEC 18181-1 and 18181-2. The reader reports
 * unsupported coding tools before publishing a bitmap.
 */
final class JpegXlLossless {
    private static final int MAX_PIXELS = 12_000_000;
    private static final int MAX_CODESTREAM = 40 * 1024 * 1024;

    static Image read(byte[] file, int limit) throws IOException {
        Bits input = codestream(file);
        Header image = Header.read(input);
        int group = frame(input, image);
        int columns = ceil(image.width, group);
        int rows = ceil(image.height, group);
        boolean one = columns == 1 && rows == 1;
        int lfCount = ceil(image.width, group * 8) * ceil(image.height, group * 8);
        int[] sizes = readToc(input, one ? 1 : 2 + lfCount + rows * columns);
        Bits[] sections = new Bits[sizes.length];
        for (int i = 0; i < sections.length; i++) sections[i] = input.slice(sizes[i]);

        Bits global = sections[0];
        require(global.flag(), "Nonstandard DC scaling");
        require(global.flag(), "Local modular tree");
        Tree tree = readTree(global);
        Codes codes = Codes.read(global, tree.leaves);
        Transform transform = groupHeader(global, image.channels, true);
        Samples common = codes.samples(global);
        int[] table = null;
        if (transform.colors > 0) {
            int distanceWidth = Math.max(image.width, transform.colors);
            table = channel(common, tree, transform.colors, image.channels, 0, 0, distanceWidth);
        }
        int stride = ceil(Math.max(image.width, image.height), Math.max(1, limit));
        Image output = new Image(ceil(image.width, stride), ceil(image.height, stride), image.orientation);
        int planes = table == null ? image.channels : 1;
        for (int j = 0; j < rows; j++) {
            for (int i = 0; i < columns; i++) {
                int tile = j * columns + i;
                int startX = i * group, startY = j * group;
                int w = Math.min(group, image.width - startX), h = Math.min(group, image.height - startY);
                Samples data = common;
                int streamId = 0;
                if (!one) {
                    Bits section = sections[2 + lfCount + tile];
                    groupHeader(section, planes, false);
                    data = codes.samples(section);
                    streamId = 18 + 3 * lfCount + tile;
                }
                int[][] values = new int[planes][];
                for (int c = 0; c < planes; c++)
                    values[c] = channel(data, tree, w, h, table == null || !one ? c : 1, streamId,
                            table != null && one ? Math.max(w, transform.colors) : w);
                require(data.remaining == 0, "Excess modular copy");
                render(image, output, transform, table, values, w, h, startX, startY, stride);
            }
        }
        return output;
    }

    private static Bits codestream(byte[] file) throws IOException {
        if (file.length >= 2 && file[0] == (byte) 0xff && file[1] == 10)
            return new Bits(file, 0, file.length);
        require(file.length >= 12 && big32(file, 0) == 12 && big32(file, 4) == ascii('J', 'X', 'L', ' ')
                && big32(file, 8) == 0x0d0a870aL, "JPEG XL signature");
        TreeMap<Long, Segment> fragments = new TreeMap<>();
        Segment single = null;
        long finalFragment = -1;
        int position = 12;
        while (position < file.length) {
            require(file.length - position >= 8, "Incomplete JPEG XL box");
            long size = big32(file, position), type = big32(file, position + 4);
            int header = 8;
            if (size == 1) {
                require(file.length - position >= 16 && big32(file, position + 8) == 0, "Large JPEG XL box");
                size = big32(file, position + 12);
                header = 16;
            } else if (size == 0) {
                size = file.length - position;
            }
            require(size >= header && size <= file.length - position, "Invalid JPEG XL box size");
            int payload = position + header, end = position + (int) size;
            if (type == ascii('j', 'x', 'l', 'c')) {
                require(single == null && fragments.isEmpty(), "Multiple JPEG XL codestreams");
                single = new Segment(payload, end);
            } else if (type == ascii('j', 'x', 'l', 'p')) {
                require(single == null && end - payload >= 4 && fragments.size() < 4096,
                        "Invalid JPEG XL fragment");
                long marker = big32(file, payload);
                long index = marker & 0x7fffffffL;
                require(fragments.put(index, new Segment(payload + 4, end)) == null,
                        "Repeated JPEG XL fragment");
                if ((marker & 0x80000000L) != 0) {
                    require(finalFragment < 0, "Multiple final JPEG XL fragments");
                    finalFragment = index;
                }
            }
            position = end;
        }
        if (single != null) return new Bits(file, single.start, single.end);
        require(!fragments.isEmpty() && finalFragment == fragments.size() - 1L,
                "Incomplete JPEG XL codestream");
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        long next = 0;
        for (java.util.Map.Entry<Long, Segment> entry : fragments.entrySet()) {
            Segment segment = entry.getValue();
            int size = segment.end - segment.start;
            require(entry.getKey() == next++ && size <= MAX_CODESTREAM - joined.size(),
                    "Invalid JPEG XL fragment sequence");
            joined.write(file, segment.start, size);
        }
        byte[] bytes = joined.toByteArray();
        return new Bits(bytes, 0, bytes.length);
    }

    private static long ascii(char a, char b, char c, char d) {
        return ((long) a << 24) | ((long) b << 16) | ((long) c << 8) | d;
    }

    private static long big32(byte[] bytes, int offset) {
        return ((bytes[offset] & 255L) << 24) | ((bytes[offset + 1] & 255L) << 16)
                | ((bytes[offset + 2] & 255L) << 8) | (bytes[offset + 3] & 255L);
    }

    private static int frame(Bits bits, Header header) throws IOException {
        require(!bits.flag() && bits.read(2) == 0 && bits.flag(), "Not a regular Modular frame");
        require(bits.read(2) == 0 && !bits.flag(), "Unsupported Modular frame flags or YCbCr");
        for (int i = 0; i <= (header.alpha ? 1 : 0); i++)
            require(bits.read(2) == 0, "Frame uses resampling");
        int group = 128 << bits.read(2);
        require(bits.read(2) == 0 && !bits.flag(), "Progressive or cropped frame");
        for (int i = 0; i <= (header.alpha ? 1 : 0); i++)
            require(bits.read(2) == 0, "Frame uses blending");
        require(bits.flag(), "Multiple frames");
        int name = bits.choice(0, 0, 0, 4, 16, 5, 48, 10);
        bits.skip(name * 8);
        require(!bits.flag() && !bits.flag() && bits.read(2) == 0, "Frame uses restoration filters");
        require(bits.read(2) == 0, "Restoration extensions");
        require(bits.read(2) == 0, "Frame extensions");
        return group;
    }

    private static int[] readToc(Bits bits, int entries) throws IOException {
        require(entries > 0 && entries <= 16384 && !bits.flag(), "Permuted or oversized TOC");
        bits.align();
        int[] sizes = new int[entries];
        for (int i = 0; i < entries; i++)
            sizes[i] = bits.choice(0, 10, 1024, 14, 17408, 22, 4211712, 30);
        bits.align();
        return sizes;
    }

    private static Transform groupHeader(Bits bits, int channels, boolean global) throws IOException {
        require(bits.flag() && bits.flag(), "Custom tree or predictor weights");
        int count = bits.choice(0, 0, 1, 0, 2, 4, 18, 8);
        if (count == 0) return new Transform(-1, 0);
        require(global && count == 1, "Multiple or local Modular transforms");
        int kind = bits.read(2);
        require(kind == 0 || kind == 1, "Squeeze or unknown transform");
        int begin = bits.choice(0, 3, 8, 6, 72, 10, 1096, 13);
        require(begin == 0, "Transform starts after the first channel");
        if (kind == 0) {
            int type = bits.choice(6, 0, 0, 2, 2, 4, 10, 6);
            require(channels >= 3 && type <= 6, "Reordered color transform");
            return new Transform(type, 0);
        }
        int components = bits.choice(1, 0, 3, 0, 4, 0, 1, 13);
        int colors = bits.choice(0, 8, 256, 10, 1280, 12, 5376, 16);
        int deltas = bits.choice(0, 0, 1, 8, 257, 10, 1281, 16);
        int prediction = bits.read(4);
        require(components == channels && colors > 0 && colors <= 4096 && deltas == 0 && prediction == 0,
                "Delta or partial palette");
        return new Transform(-1, colors);
    }

    private static Tree readTree(Bits input) throws IOException {
        Samples encoded = Codes.read(input, 6).samples(input);
        ArrayList<Branch> nodes = new ArrayList<>();
        int[] depth = new int[4095];
        nodes.add(null);
        int leaves = 0;
        for (int i = 0; i < nodes.size(); i++) {
            int property = encoded.value(1, 0) - 1;
            if (property < 0) {
                int predictor = encoded.value(2, 0);
                int offset = signed(encoded.value(3, 0));
                int power = encoded.value(4, 0), increment = encoded.value(5, 0);
                require(predictor != 6 && predictor <= 13 && power <= 24,
                        "Unsupported Modular predictor or multiplier");
                long factor = ((long) increment + 1) << power;
                require(factor <= 1_000_000, "Large Modular multiplier");
                nodes.set(i, Branch.leaf(leaves++, predictor, offset, (int) factor));
            } else {
                require(property <= 14 && property != 8, "Unsupported tree property");
                int child = nodes.size();
                require(depth[i] < 32 && child < depth.length - 1, "Modular tree exceeds its limits");
                int boundary = signed(encoded.value(0, 0));
                nodes.set(i, Branch.split(property, boundary, child));
                depth[child] = depth[child + 1] = depth[i] + 1;
                nodes.add(null);
                nodes.add(null);
            }
        }
        require(encoded.remaining == 0, "Excess tree symbols");
        return new Tree(nodes.toArray(new Branch[0]), leaves);
    }

    private static int[] channel(Samples data, Tree tree, int w, int h, int index, int stream, int distanceWidth)
            throws IOException {
        require((long) w * h <= MAX_PIXELS, "Modular plane exceeds memory limit");
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("JPEG XL decoding cancelled.");
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int here = row + x;
                int west = x > 0 ? pixels[here - 1] : y > 0 ? pixels[here - w] : 0;
                int north = y > 0 ? pixels[here - w] : west;
                int nw = x > 0 && y > 0 ? pixels[here - w - 1] : west;
                int ne = y > 0 && x + 1 < w ? pixels[here - w + 1] : north;
                int nn = y > 1 ? pixels[here - 2 * w] : north;
                int ww = x > 1 ? pixels[here - 2] : west;
                int nee = y > 0 && x + 2 < w ? pixels[here - w + 2] : ne;
                int noClamp = west + north - nw;
                int p = 0;
                Branch node;
                while ((node = tree.nodes[p]).property >= 0) {
                    int property = property(node.property, index, stream, x, y, west, north, nw, ne, nn, ww);
                    p = node.firstChild + (property > node.threshold ? 0 : 1);
                }
                int predicted = predict(node.predictor, west, north, nw, ne, nn, ww, nee, noClamp);
                long value = (long) signed(data.value(node.context, distanceWidth)) * node.factor + node.offset + predicted;
                require(value >= -1_000_000 && value <= 1_000_000, "Modular sample is out of range");
                pixels[here] = (int) value;
            }
        }
        return pixels;
    }

    private static int property(int name, int channel, int stream, int x, int y, int w, int n,
                                int nw, int ne, int nn, int ww) {
        switch (name) {
            case 0: return channel;
            case 1: return stream;
            case 2: return y;
            case 3: return x;
            case 4: return Math.abs(n);
            case 5: return Math.abs(w);
            case 6: return n;
            case 7: return w;
            case 9: return w + n - nw;
            case 10: return w - nw;
            case 11: return nw - n;
            case 12: return n - ne;
            case 13: return n - nn;
            case 14: return w - ww;
            default: throw new IllegalArgumentException();
        }
    }

    private static int predict(int p, int w, int n, int nw, int ne, int nn, int ww, int nee, int gradient) {
        switch (p) {
            case 0: return 0;
            case 1: return w;
            case 2: return n;
            case 3: return (w + n) / 2;
            case 4: return Math.abs(n - nw) < Math.abs(w - nw) ? w : n;
            case 5: return Math.max(Math.min(w, n), Math.min(Math.max(w, n), gradient));
            case 7: return ne;
            case 8: return nw;
            case 9: return ww;
            case 10: return (w + nw) / 2;
            case 11: return (nw + n) / 2;
            case 12: return (n + ne) / 2;
            case 13: return (8 + 6 * n + 7 * w + ww + nee + 3 * ne - 2 * nn) / 16;
            default: throw new IllegalArgumentException();
        }
    }

    private static void render(Header image, Image output, Transform transform, int[] table,
                               int[][] planes, int w, int h, int startX, int startY, int stride)
            throws IOException {
        int y0 = (stride - startY % stride) % stride, x0 = (stride - startX % stride) % stride;
        int rgbMax = (1 << image.bits) - 1, aMax = (1 << image.alphaBits) - 1;
        for (int y = y0; y < h; y += stride) {
            int target = ((startY + y) / stride) * output.width;
            for (int x = x0; x < w; x += stride) {
                int p = y * w + x;
                int r, g, b, a = aMax;
                if (table != null) {
                    int index = planes[0][p];
                    require(index >= 0 && index < transform.colors, "Implicit palette color");
                    r = table[index];
                    g = image.gray ? r : table[transform.colors + index];
                    b = image.gray ? r : table[2 * transform.colors + index];
                    if (image.alpha) a = table[(image.channels - 1) * transform.colors + index];
                } else {
                    r = planes[0][p]; g = image.gray ? r : planes[1][p]; b = image.gray ? r : planes[2][p];
                    if (image.alpha) a = planes[image.channels - 1][p];
                    switch (transform.rct) {
                        case 1: b += r; break;
                        case 2: g += r; break;
                        case 3: g += r; b += r; break;
                        case 4: g += (r + b) >> 1; break;
                        case 5: b += r; g += (r + b) >> 1; break;
                        case 6: {
                            int t = r - (b >> 1);
                            int blue = t - (g >> 1);
                            int red = blue + g;
                            g = t + b;
                            r = red;
                            b = blue;
                            break;
                        }
                        default: break;
                    }
                }
                int alpha = toByte(a, aMax);
                if (image.premultiplied && a > 0 && a < aMax) {
                    r = (int) (((long) r * aMax + a / 2) / a);
                    g = (int) (((long) g * aMax + a / 2) / a);
                    b = (int) (((long) b * aMax + a / 2) / a);
                }
                int red = toByte(r, rgbMax), green = toByte(g, rgbMax), blue = toByte(b, rgbMax);
                output.pixels[target + (startX + x) / stride] = alpha << 24 | red << 16 | green << 8 | blue;
            }
        }
    }

    private static int toByte(int value, int max) {
        return (Math.min(max, Math.max(0, value)) * 255 + max / 2) / max;
    }

    private static int signed(int value) { return (value >>> 1) ^ -(value & 1); }
    private static int ceil(int n, int d) { return (n + d - 1) / d; }
    private static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }

    static final class Image {
        final int width, height, orientation;
        final int[] pixels;
        Image(int width, int height, int orientation) {
            this.width = width;
            this.height = height;
            this.orientation = orientation;
            pixels = new int[width * height];
        }
    }

    private static final class Segment {
        final int start, end;
        Segment(int start, int end) { this.start = start; this.end = end; }
    }

    private static final class Header {
        final int width, height, orientation, bits, alphaBits, channels;
        final boolean alpha, gray, premultiplied;

        Header(int width, int height, int orientation, int bits, int alphaBits, boolean alpha, boolean gray,
               boolean premultiplied) {
            this.width = width; this.height = height; this.orientation = orientation;
            this.bits = bits; this.alphaBits = alphaBits; this.alpha = alpha; this.gray = gray;
            this.premultiplied = premultiplied;
            channels = (gray ? 1 : 3) + (alpha ? 1 : 0);
        }

        static Header read(Bits input) throws IOException {
            require(input.read(16) == 0x0aff, "JPEG XL codestream signature");
            boolean compact = input.flag();
            int height = dimension(input, compact);
            int ratio = input.read(3);
            int[] numerators = {0, 1, 6, 4, 3, 16, 5, 2}, denominators = {1, 1, 5, 3, 2, 9, 4, 1};
            long width = ratio == 0 ? dimension(input, compact)
                    : (long) height * numerators[ratio] / denominators[ratio];
            require(width > 0 && width <= 32768 && height <= 32768 && width * height <= MAX_PIXELS,
                    "JPEG XL image exceeds decoding limit");
            require(!input.flag(), "Default image metadata describes XYB");
            boolean extra = input.flag();
            int orientation = 1;
            if (extra) {
                orientation = input.read(3) + 1;
                if (input.flag()) {
                    boolean compactIntrinsic = input.flag();
                    dimension(input, compactIntrinsic);
                    if (input.read(3) == 0) dimension(input, compactIntrinsic);
                }
                require(!input.flag() && !input.flag(), "Preview or animation");
            }
            int bits = bitDepth(input);
            input.flag();
            int channels = input.choice(0, 0, 1, 0, 2, 4, 1, 12);
            require(channels <= 1, "Multiple extra channels");
            int alphaBits = 8;
            boolean associated = false;
            if (channels == 1 && !input.flag()) {
                require(input.enumeration() == 0, "Extra channel is not alpha");
                alphaBits = bitDepth(input);
                require(input.choice(0, 0, 3, 0, 4, 0, 1, 3) == 0, "Subsampled alpha");
                input.skip(input.choice(0, 0, 0, 4, 16, 5, 48, 10) * 8);
                associated = input.flag();
            }
            require(!input.flag(), "XYB color space");
            boolean gray = false;
            if (!input.flag()) {
                require(!input.flag(), "Embedded ICC profile");
                int kind = input.enumeration();
                require(kind == 0 || kind == 1, "Non-RGB color encoding");
                gray = kind == 1;
                require(input.enumeration() == 1, "Non-D65 white point");
                if (!gray) require(input.enumeration() == 1, "Non-sRGB primaries");
                require(!input.flag() && input.enumeration() == 13, "Non-sRGB transfer curve");
                input.enumeration();
            }
            if (extra) require(input.flag(), "Custom tone mapping");
            require(input.read(2) == 0 && input.flag(), "Image extensions or custom kernels");
            input.align();
            return new Header((int) width, height, orientation, bits, alphaBits, channels == 1, gray, associated);
        }

        private static int dimension(Bits input, boolean small) throws IOException {
            return small ? 8 * (1 + input.read(5)) : input.choice(1, 9, 1, 13, 1, 18, 1, 30);
        }

        private static int bitDepth(Bits input) throws IOException {
            require(!input.flag(), "Floating-point channels");
            int depth = input.choice(8, 0, 10, 0, 12, 0, 1, 6);
            require(depth <= 16, "Channel precision above 16 bits");
            return depth;
        }
    }

    private static final class Transform {
        final int rct, colors;
        Transform(int rct, int colors) { this.rct = rct; this.colors = colors; }
    }

    private static final class Tree {
        final Branch[] nodes;
        final int leaves;
        Tree(Branch[] nodes, int leaves) { this.nodes = nodes; this.leaves = leaves; }
    }

    private static final class Branch {
        final int property, threshold, firstChild, context, predictor, offset, factor;
        private Branch(int property, int threshold, int firstChild, int context, int predictor, int offset, int factor) {
            this.property = property; this.threshold = threshold; this.firstChild = firstChild;
            this.context = context; this.predictor = predictor; this.offset = offset; this.factor = factor;
        }
        static Branch split(int property, int threshold, int firstChild) {
            return new Branch(property, threshold, firstChild, 0, 0, 0, 0);
        }
        static Branch leaf(int context, int predictor, int offset, int factor) {
            return new Branch(-1, 0, 0, context, predictor, offset, factor);
        }
    }

    private static final class Codes {
        final int[] map;
        final Prefix[] prefixes;
        final Hybrid[] integers;
        final Hybrid lengths;
        final int runSymbol, runBase;

        Codes(int[] map, Prefix[] prefixes, Hybrid[] integers, Hybrid lengths, int runSymbol, int runBase) {
            this.map = map; this.prefixes = prefixes; this.integers = integers;
            this.lengths = lengths; this.runSymbol = runSymbol; this.runBase = runBase;
        }

        static Codes read(Bits input, int contexts) throws IOException {
            int runSymbol = Integer.MAX_VALUE, runBase = 0;
            Hybrid lengths = null;
            if (input.flag()) {
                runSymbol = input.choice(224, 0, 512, 0, 4096, 0, 8, 15);
                runBase = input.choice(3, 0, 4, 0, 5, 2, 9, 8);
                lengths = Hybrid.read(input, 8);
                contexts++;
            }
            int[] map = new int[contexts];
            int clusters = 1;
            if (contexts > 1) {
                require(input.flag(), "Entropy-coded context map");
                int width = input.read(2);
                for (int i = 0; i < map.length; i++) {
                    map[i] = input.read(width);
                    clusters = Math.max(clusters, map[i] + 1);
                }
            }
            require(input.flag(), "ANS entropy coding");
            Hybrid[] integers = new Hybrid[clusters];
            for (int i = 0; i < clusters; i++) integers[i] = Hybrid.read(input, 15);
            int[] alphabets = new int[clusters];
            for (int i = 0; i < clusters; i++) {
                if (input.flag()) {
                    int n = input.read(4);
                    alphabets[i] = 1 + (1 << n) + input.read(n);
                } else alphabets[i] = 1;
                require(alphabets[i] <= 4096, "Large prefix alphabet");
            }
            Prefix[] symbols = new Prefix[clusters];
            for (int i = 0; i < clusters; i++) symbols[i] = Prefix.read(input, alphabets[i]);
            return new Codes(map, symbols, integers, lengths, runSymbol, runBase);
        }

        Samples samples(Bits section) { return new Samples(this, section); }
    }

    private static final class Samples {
        private final Codes codes;
        private final Bits section;
        private int[] history;
        private int written, copyAt;
        int remaining;

        Samples(Codes codes, Bits section) {
            this.codes = codes;
            this.section = section;
            if (codes.lengths != null) history = new int[256];
        }

        int value(int context, int width) throws IOException {
            require(context >= 0 && context < codes.map.length, "Invalid prefix context");
            if (remaining > 0) {
                remaining--;
                return add(history[copyAt++ & (history.length - 1)]);
            }
            int lane = codes.map[context];
            int symbol = codes.prefixes[lane].symbol(section);
            if (symbol < codes.runSymbol) return add(codes.integers[lane].value(section, symbol));
            remaining = codes.runBase + codes.lengths.value(section, symbol - codes.runSymbol);
            require(remaining > 0 && remaining <= MAX_PIXELS * 4, "Invalid Modular copy length");
            lane = codes.map[codes.map.length - 1];
            int code = codes.integers[lane].value(section, codes.prefixes[lane].symbol(section));
            int distance;
            if (width == 0) distance = code + 1;
            else if (code == 0) distance = width;
            else if (code == 1) distance = 1;
            else if (code == 2) distance = width + 1;
            else if (code == 3) distance = Math.max(1, width - 1);
            else if (code >= 120) distance = code - 119;
            else throw new IOException("Special Modular copy distance");
            distance = Math.min(Math.min(distance, written), 1 << 20);
            require(distance > 0 && distance <= history.length, "Invalid Modular copy distance");
            copyAt = written - distance;
            remaining--;
            return add(history[copyAt++ & (history.length - 1)]);
        }

        private int add(int value) {
            if (history == null) return value;
            if (written == history.length && history.length < (1 << 20))
                history = Arrays.copyOf(history, history.length * 2);
            history[written++ & (history.length - 1)] = value;
            return value;
        }
    }

    private static final class Hybrid {
        final int exponent, high, low;
        Hybrid(int exponent, int high, int low) { this.exponent = exponent; this.high = high; this.low = low; }

        static Hybrid read(Bits bits, int logAlphabet) throws IOException {
            int exponent = bits.read(bitWidth(logAlphabet));
            require(exponent <= logAlphabet, "Invalid hybrid split");
            if (exponent == logAlphabet) return new Hybrid(exponent, 0, 0);
            int high = bits.read(bitWidth(exponent));
            require(high <= exponent, "Invalid high hybrid bits");
            int low = bits.read(bitWidth(exponent - high));
            require(high + low <= exponent, "Invalid low hybrid bits");
            return new Hybrid(exponent, high, low);
        }

        int value(Bits input, int symbol) throws IOException {
            int threshold = 1 << exponent;
            if (symbol < threshold) return symbol;
            int payload = symbol - threshold;
            int extra = exponent - high - low + (payload >>> (high + low));
            require(extra >= 0 && extra + high + low <= 30, "Oversized hybrid value");
            int lead = (1 << high) | ((payload >>> low) & ((1 << high) - 1));
            return (((lead << extra) | input.read(extra)) << low) | (payload & ((1 << low) - 1));
        }
    }

    /** Canonical prefix lookup, using code counts and symbol order rather than a copied lookup table. */
    private static final class Prefix {
        private static final int[] SEQUENCE = {1, 2, 3, 4, 0, 5, 17, 6, 16, 7, 8, 9, 10, 11, 12, 13, 14, 15};
        final int constant;
        final int[] counts = new int[16], starts = new int[16], bases = new int[16];
        final int[] ordered;

        Prefix(int value) { constant = value; ordered = new int[0]; }

        Prefix(int[] lengths) throws IOException {
            int only = -1, total = 0;
            for (int i = 0; i < lengths.length; i++) {
                int n = lengths[i];
                require(n >= 0 && n <= 15, "Invalid prefix code length");
                if (n == 0) continue;
                counts[n]++;
                total++;
                only = i;
            }
            require(total != 0, "Empty prefix code");
            constant = total == 1 ? only : -1;
            ordered = new int[total];
            int code = 0, start = 0;
            for (int n = 1; n <= 15; n++) {
                code = (code + counts[n - 1]) << 1;
                require(code + counts[n] <= (1 << n), "Oversubscribed prefix code");
                bases[n] = code;
                starts[n] = start;
                start += counts[n];
            }
            int[] next = starts.clone();
            for (int i = 0; i < lengths.length; i++) if (lengths[i] != 0) ordered[next[lengths[i]]++] = i;
        }

        int symbol(Bits input) throws IOException {
            if (constant >= 0) return constant;
            int code = 0;
            for (int n = 1; n <= 15; n++) {
                code = (code << 1) | input.read(1);
                int offset = code - bases[n];
                if (offset >= 0 && offset < counts[n]) return ordered[starts[n] + offset];
            }
            throw new IOException("Invalid prefix symbol");
        }

        static Prefix read(Bits input, int alphabet) throws IOException {
            if (alphabet == 1) return new Prefix(0);
            int skip = input.read(2);
            int[] lengths = new int[alphabet];
            if (skip == 1) {
                int count = 1 + input.read(2);
                int[] symbols = new int[count];
                for (int i = 0; i < count; i++) {
                    symbols[i] = input.read(bitWidth(alphabet - 1));
                    require(symbols[i] < alphabet && lengths[symbols[i]] == 0, "Invalid simple prefix alphabet");
                    lengths[symbols[i]] = 1;
                }
                if (count == 1) return new Prefix(symbols[0]);
                if (count == 3) lengths[symbols[1]] = lengths[symbols[2]] = 2;
                if (count == 4) {
                    if (input.flag()) {
                        lengths[symbols[1]] = 2;
                        lengths[symbols[2]] = lengths[symbols[3]] = 3;
                    } else {
                        for (int symbol : symbols) lengths[symbol] = 2;
                    }
                }
                return new Prefix(lengths);
            }
            int[] preliminary = new int[18];
            int capacity = 32;
            for (int i = skip; i < SEQUENCE.length && capacity > 0; i++) {
                int first = input.read(2), depth;
                if (first == 0) depth = 0;
                else if (first == 1) depth = 4;
                else if (first == 2) depth = 3;
                else if (!input.flag()) depth = 2;
                else depth = input.flag() ? 5 : 1;
                preliminary[SEQUENCE[i]] = depth;
                if (depth > 0) capacity -= 32 >> depth;
            }
            Prefix lengthCode = new Prefix(preliminary);
            require(capacity == 0 || lengthCode.constant >= 0, "Incomplete code-length tree");
            int used = 0, previous = 8, lastRepeat = -1, run = 0, usedSpace = 0, distinct = 0;
            while (used < alphabet && usedSpace < 32768) {
                int symbol = lengthCode.symbol(input);
                int depth, count;
                if (symbol < 16) {
                    depth = symbol;
                    count = 1;
                    run = 0;
                    lastRepeat = -1;
                    if (depth > 0) previous = depth;
                } else {
                    int width = symbol == 16 ? 2 : 3;
                    depth = symbol == 16 ? previous : 0;
                    int prior = lastRepeat == symbol ? run : 0;
                    run = (prior == 0 ? 0 : (prior - 2) << width) + 3 + input.read(width);
                    count = run - prior;
                    lastRepeat = symbol;
                }
                require(count > 0 && count <= alphabet - used, "Prefix repetition exceeds its alphabet");
                Arrays.fill(lengths, used, used + count, depth);
                used += count;
                if (depth > 0) {
                    usedSpace += count * (32768 >> depth);
                    distinct += count;
                }
            }
            require(usedSpace == 32768 || distinct == 1, "Incomplete prefix code");
            return new Prefix(lengths);
        }
    }

    private static int bitWidth(int number) { return 32 - Integer.numberOfLeadingZeros(number); }

    private static final class Bits {
        private final byte[] data;
        private final int end;
        private int cursor;
        private int bits;
        private long pool;

        Bits(byte[] data, int start, int end) {
            this.data = data; this.cursor = start; this.end = end;
        }

        int read(int count) throws IOException {
            if (count == 0) return 0;
            require(count > 0 && count <= 30, "Invalid JPEG XL bit count");
            while (bits < count) {
                if (cursor == end) throw new IOException("Truncated JPEG XL codestream");
                pool |= (long) (data[cursor++] & 255) << bits;
                bits += 8;
            }
            int value = (int) (pool & ((1L << count) - 1));
            pool >>>= count;
            bits -= count;
            return value;
        }

        boolean flag() throws IOException { return read(1) != 0; }

        void skip(int count) throws IOException {
            while (count > 0) {
                int n = Math.min(24, count);
                read(n);
                count -= n;
            }
        }

        int enumeration() throws IOException { return choice(0, 0, 1, 0, 2, 4, 18, 6); }

        int choice(int a, int wa, int b, int wb, int c, int wc, int d, int wd) throws IOException {
            switch (read(2)) {
                case 0: return a + read(wa);
                case 1: return b + read(wb);
                case 2: return c + read(wc);
                default: return d + read(wd);
            }
        }

        void align() throws IOException {
            require(read(bits % 8) == 0, "Invalid codestream padding");
        }

        Bits slice(int length) throws IOException {
            require(bits == 0 && length >= 0 && length <= end - cursor, "Truncated JPEG XL group");
            Bits part = new Bits(data, cursor, cursor + length);
            cursor += length;
            return part;
        }
    }
}
