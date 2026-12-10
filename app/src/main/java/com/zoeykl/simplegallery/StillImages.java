package com.zoeykl.simplegallery;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;

import java.io.IOException;
import java.io.InputStream;

final class StillImages {
    static Drawable animated(ContentResolver resolver, Uri uri, int limit) {
        if (Build.VERSION.SDK_INT < 28) return null;
        try { return Api28.drawable(resolver, uri, limit); }
        catch (IOException | RuntimeException ex) { return null; }
    }

    static Bitmap read(ContentResolver resolver, Uri uri, int limit) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                return Api28.bitmap(resolver, uri, limit);
            } catch (IOException | RuntimeException ignored) {
                // Try Android's legacy decoder and the Java formats below.
            }
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(input, null, options);
        }
        if (options.outWidth > 0 && options.outHeight > 0) {
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > limit)
                options.inSampleSize *= 2;
            Bitmap bitmap;
            try (InputStream input = resolver.openInputStream(uri)) {
                bitmap = BitmapFactory.decodeStream(input, null, options);
            }
            if (bitmap != null) return orient(bitmap, exif(resolver, uri));
        }
        try (InputStream input = resolver.openInputStream(uri)) {
            Bitmap bitmap = JavaImages.read(input, limit);
            if (bitmap != null) return bitmap;
        } catch (IOException | RuntimeException ignored) {
            // Raw files may have a camera-generated preview even without a full decoder.
        }
        ExifInterface exif = exif(resolver, uri);
        if (exif != null) {
            byte[] preview = exif.getThumbnail();
            if (preview != null) {
                Bitmap bitmap = BitmapFactory.decodeByteArray(preview, 0, preview.length);
                if (bitmap != null) return orient(bitmap, exif);
            }
        }
        throw new IOException("This image format or variant could not be opened.");
    }

    private static ExifInterface exif(ContentResolver resolver, Uri uri) {
        try (InputStream input = resolver.openInputStream(uri)) {
            return new ExifInterface(input);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private static Bitmap orient(Bitmap bitmap, ExifInterface exif) {
        return exif == null ? bitmap : orient(bitmap, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1));
    }

    static Bitmap orient(Bitmap bitmap, int orientation) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case 2: matrix.setScale(-1, 1); break;
            case 3: matrix.setRotate(180); break;
            case 4: matrix.setScale(1, -1); break;
            case 5: matrix.setRotate(90); matrix.postScale(-1, 1); break;
            case 6: matrix.setRotate(90); break;
            case 7: matrix.setRotate(270); matrix.postScale(-1, 1); break;
            case 8: matrix.setRotate(270); break;
            default: return bitmap;
        }
        Bitmap oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(),
                matrix, true);
        if (oriented != bitmap) bitmap.recycle();
        return oriented;
    }

    private static final class Api28 {
        static Drawable drawable(ContentResolver resolver, Uri uri, int limit) throws IOException {
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(resolver, uri),
                    (decoder, info, source) -> size(decoder, info, limit));
        }

        static Bitmap bitmap(ContentResolver resolver, Uri uri, int limit) throws IOException {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri),
                    (decoder, info, source) -> {
                        size(decoder, info, limit);
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    });
        }

        private static void size(ImageDecoder decoder, ImageDecoder.ImageInfo info, int limit) {
            int width = info.getSize().getWidth(), height = info.getSize().getHeight();
            double factor = Math.min(1, (double) limit / Math.max(width, height));
            decoder.setTargetSize(Math.max(1, (int) (width * factor)), Math.max(1, (int) (height * factor)));
        }
    }

}

final class JavaImages {
    static Bitmap read(InputStream stream, int limit) throws IOException {
        if (stream == null) return null;
        byte[] data = bytes(stream, 40 * 1024 * 1024);
        if (data.length >= 2 && (data[0] & 255) == 31 && (data[1] & 255) == 139) {
            try (InputStream gzip = new GZIPInputStream(new ByteArrayInputStream(data))) {
                return SvgImages.read(bytes(gzip, 4 * 1024 * 1024), limit);
            }
        }
        Reader in = new Reader(data);
        if (in.starts("\0\0\0\fJXL \r\n\u0087\n") || (data.length >= 2 && in.at(0) == 255 && in.at(1) == 10))
            return jpegXl(data, limit);
        if (SvgImages.looksLikeXml(data)) return SvgImages.read(data, limit);
        if (in.starts("qoif")) return qoi(in, limit);
        if (in.starts("8BPS")) return psd(in, limit);
        if (in.starts("farbfeld")) return farbfeld(in, limit);
        if (data.length >= 3 && data[0] == 'P' && data[1] >= '1' && data[1] <= '7')
            return netpbm(in, limit);
        if (data.length >= 6 && in.at(0) == 0 && in.at(1) == 0
                && (in.at(2) == 1 || in.at(2) == 2) && in.at(3) == 0) {
            try { return icon(in, limit); }
            catch (IOException ignored) { in.pos = 0; }
        }
        if (in.starts("II*\0") || in.starts("MM\0*")) return tiff(in, limit);
        if (data.length >= 128 && in.at(0) == 10 && in.at(2) == 1) return pcx(in, limit);
        if (data.length >= 18 && in.at(1) <= 1) return tga(in, limit);
        return null;
    }

    private static Bitmap jpegXl(byte[] data, int limit) throws IOException {
        JpegXlLossless.Image image = JpegXlLossless.read(data, limit);
        Bitmap bitmap = Bitmap.createBitmap(image.pixels, image.width, image.height, Bitmap.Config.ARGB_8888);
        return StillImages.orient(bitmap, image.orientation);
    }

    private static byte[] bytes(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = input.read(buffer)) != -1) {
            require(n <= limit - output.size());
            output.write(buffer, 0, n);
        }
        return output.toByteArray();
    }

    private static Bitmap farbfeld(Reader in, int limit) throws IOException {
        in.pos = 8;
        in.little = false;
        int w = in.i32(), h = in.i32();
        Pixels pixels = new Pixels(w, h, limit);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int r = in.u16() >> 8, g = in.u16() >> 8, b = in.u16() >> 8, a = in.u16() >> 8;
                pixels.set(x, y, argb(a, r, g, b));
            }
        return pixels.bitmap();
    }

    private static Bitmap psd(Reader in, int limit) throws IOException {
        in.little = false;
        in.pos = 4;
        require(in.u16() == 1);
        in.pos += 6;
        int channels = in.u16(), h = in.i32(), w = in.i32(), depth = in.u16(), mode = in.u16();
        int components = mode == 3 ? 3 : 1;
        require((mode == 1 || mode == 3) && depth == 8 && channels >= components && channels <= 56);
        Pixels pixels = new Pixels(w, h, limit);
        for (int i = 0; i < 3; i++) {
            int skip = in.i32();
            require(skip >= 0 && skip <= in.data.length - in.pos);
            in.pos += skip;
        }
        int compression = in.u16();
        require(compression == 0 || compression == 1);
        int table = in.pos;
        if (compression == 1) {
            require((long) h * channels * 2 <= in.data.length - table);
            in.pos += h * channels * 2;
        }
        for (int channel = 0; channel < components; channel++) {
            for (int y = 0; y < h; y++) {
                byte[] row;
                int start = in.pos;
                if (compression == 1) {
                    int pos = table + 2 * (channel * h + y);
                    int length = (in.at(pos) << 8) | in.at(pos + 1);
                    require(length <= in.data.length - start);
                    row = tiffStrip(in.data, start, length, 32773, w);
                    in.pos += length;
                    start = 0;
                } else {
                    require(w <= in.data.length - start);
                    row = in.data;
                    in.pos += w;
                }
                if (y % pixels.step != 0) continue;
                for (int x = 0; x < w; x += pixels.step) {
                    int sample = row[start + x] & 255;
                    int index = y / pixels.step * pixels.width + x / pixels.step;
                    if (mode == 1) pixels.colors[index] = argb(255, sample, sample, sample);
                    else pixels.colors[index] |= 0xff000000 | sample << (16 - 8 * channel);
                }
            }
        }
        return pixels.bitmap();
    }

    private static Bitmap qoi(Reader in, int limit) throws IOException {
        in.pos = 4;
        in.little = false;
        int w = in.i32(), h = in.i32();
        int channels = in.u8();
        require((channels == 3 || channels == 4) && in.u8() <= 1);
        Pixels pixels = new Pixels(w, h, limit);
        int[] index = new int[64];
        int r = 0, g = 0, b = 0, a = 255, run = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (run > 0) {
                    run--;
                } else {
                    int tag = in.u8();
                    if (tag == 254 || tag == 255) {
                        r = in.u8(); g = in.u8(); b = in.u8();
                        if (tag == 255) a = in.u8();
                    } else if (tag < 64) {
                        int color = index[tag];
                        a = color >>> 24; r = color >>> 16 & 255; g = color >>> 8 & 255; b = color & 255;
                    } else if (tag < 128) {
                        r += (tag >> 4 & 3) - 2; g += (tag >> 2 & 3) - 2; b += (tag & 3) - 2;
                    } else if (tag < 192) {
                        int dg = (tag & 63) - 32, rgBg = in.u8();
                        r += dg + (rgBg >> 4) - 8; g += dg; b += dg + (rgBg & 15) - 8;
                    } else {
                        run = tag & 63;
                    }
                    r &= 255; g &= 255; b &= 255;
                    index[(r * 3 + g * 5 + b * 7 + a * 11) & 63] = argb(a, r, g, b);
                }
                pixels.set(x, y, argb(a, r, g, b));
            }
        }
        return pixels.bitmap();
    }

    private static Bitmap netpbm(Reader in, int limit) throws IOException {
        int type = in.at(1) - '0';
        in.pos = 2;
        int w, h, max, depth;
        if (type == 7) {
            w = h = max = depth = 0;
            while (true) {
                String key = in.token();
                if (key.equals("ENDHDR")) break;
                String value = in.token();
                if (key.equals("WIDTH")) w = Integer.parseInt(value);
                if (key.equals("HEIGHT")) h = Integer.parseInt(value);
                if (key.equals("MAXVAL")) max = Integer.parseInt(value);
                if (key.equals("DEPTH")) depth = Integer.parseInt(value);
            }
        } else {
            w = Integer.parseInt(in.token()); h = Integer.parseInt(in.token());
            max = type == 1 || type == 4 ? 1 : Integer.parseInt(in.token());
            depth = type == 3 || type == 6 ? 3 : 1;
        }
        require(max > 0 && max <= 65535 && depth >= 1 && depth <= 4);
        Pixels pixels = new Pixels(w, h, limit);
        if (type >= 4) {
            int separator = in.u8();
            require(separator <= 32);
            if (separator == 13 && in.pos < in.data.length && in.at(in.pos) == 10) in.pos++;
        }
        for (int y = 0; y < h; y++) {
            int packed = 0;
            for (int x = 0; x < w; x++) {
                if (type == 4) {
                    if (x % 8 == 0) packed = in.u8();
                    int gray = ((packed >> (7 - x % 8)) & 1) == 0 ? 255 : 0;
                    pixels.set(x, y, argb(255, gray, gray, gray));
                    continue;
                }
                int r = sample(in, type, max);
                if (type == 1) r = 255 - r;
                int g = depth >= 3 ? sample(in, type, max) : r;
                int b = depth >= 3 ? sample(in, type, max) : r;
                int a = depth == 2 || depth == 4 ? sample(in, type, max) : 255;
                pixels.set(x, y, argb(a, r, g, b));
            }
        }
        return pixels.bitmap();
    }

    private static int sample(Reader in, int type, int max) throws IOException {
        int value = type <= 3 ? Integer.parseInt(in.token()) : in.u8();
        if (type > 3 && max > 255) value = (value << 8) | in.u8();
        require(value >= 0 && value <= max);
        return value * 255 / max;
    }

    private static Bitmap tga(Reader in, int limit) throws IOException {
        int id = in.u8(), palettePresent = in.u8(), type = in.u8();
        require(type == 1 || type == 2 || type == 3 || type == 9 || type == 10 || type == 11);
        int first = in.u16(), count = in.u16(), paletteBits = in.u8();
        in.pos = 12;
        int w = in.u16(), h = in.u16(), bits = in.u8(), flags = in.u8();
        require((flags & 0xc0) == 0);
        in.pos += id;
        Pixels pixels = new Pixels(w, h, limit);
        int[] palette = null;
        if (palettePresent == 1) {
            palette = new int[count];
            for (int i = 0; i < count; i++) palette[i] = tgaColor(in, paletteBits, false, paletteBits == 32);
        }
        boolean indexed = (type & 7) == 1, gray = (type & 7) == 3;
        int remaining = 0, color = 0;
        boolean repeated = false;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean fresh = remaining == 0;
                if (fresh) {
                    int header = type >= 9 ? in.u8() : 0;
                    repeated = (header & 128) != 0;
                    remaining = (header & 127) + 1;
                }
                if (fresh || !repeated) {
                    if (indexed) {
                        require(palette != null && (bits == 8 || bits == 16));
                        int i = (bits == 8 ? in.u8() : in.u16()) - first;
                        require(i >= 0 && i < palette.length);
                        color = palette[i];
                    } else {
                        color = tgaColor(in, bits, gray, (flags & 15) != 0);
                    }
                }
                remaining--;
                pixels.set((flags & 16) == 0 ? x : w - 1 - x,
                        (flags & 32) == 0 ? h - 1 - y : y, color);
            }
        }
        return pixels.bitmap();
    }

    private static int tgaColor(Reader in, int bits, boolean gray, boolean alpha) throws IOException {
        if (gray) {
            require(bits == 8 || bits == 16);
            int g = in.u8();
            return argb(bits == 16 ? in.u8() : 255, g, g, g);
        }
        if (bits == 15 || bits == 16) {
            int color = in.u16();
            return argb(alpha && (color & 0x8000) == 0 ? 0 : 255,
                    (color >> 10 & 31) * 255 / 31, (color >> 5 & 31) * 255 / 31,
                    (color & 31) * 255 / 31);
        }
        require(bits == 24 || bits == 32);
        int b = in.u8(), g = in.u8(), r = in.u8(), a = bits == 32 ? in.u8() : 255;
        return argb(alpha ? a : 255, r, g, b);
    }

    private static Bitmap pcx(Reader in, int limit) throws IOException {
        int bits = in.at(3);
        in.pos = 4;
        int left = in.u16(), top = in.u16(), w = in.u16() - left + 1, h = in.u16() - top + 1;
        in.pos = 65;
        int planes = in.u8(), stride = in.u16();
        require((bits == 8 && (planes == 1 || planes == 3)) || (bits == 1 && planes >= 1 && planes <= 4)
                || ((bits == 2 || bits == 4) && planes == 1));
        require(stride > 0 && (long) stride * 8 >= (long) w * bits
                && (long) stride * planes * h <= 160_000_000);
        Pixels pixels = new Pixels(w, h, limit);
        int palette = bits == 8 ? in.data.length - 768 : 16;
        if (bits == 8 && planes == 1) require(palette > 128 && in.at(palette - 1) == 12);
        byte[] row = new byte[stride * planes];
        in.pos = 128;
        int run = 0, value = 0;
        for (int y = 0; y < h; y++) {
            for (int i = 0; i < row.length; i++) {
                if (run == 0) {
                    value = in.u8();
                    run = 1;
                    if (value >= 192) {
                        run = value & 63;
                        require(run > 0);
                        value = in.u8();
                    }
                }
                row[i] = (byte) value;
                run--;
            }
            for (int x = 0; x < w; x++) {
                int color;
                if (bits == 8 && planes == 3) {
                    color = argb(255, row[x] & 255, row[x + stride] & 255, row[x + 2 * stride] & 255);
                } else {
                    int bit = x * bits;
                    int shift = 8 - bits - bit % 8, index = 0;
                    for (int p = 0; p < planes; p++)
                        index |= ((row[bit / 8 + p * stride] >> shift) & ((1 << bits) - 1)) << p;
                    int offset = palette + index * 3;
                    color = argb(255, in.at(offset), in.at(offset + 1), in.at(offset + 2));
                }
                pixels.set(x, y, color);
            }
        }
        return pixels.bitmap();
    }

    private static Bitmap icon(Reader in, int limit) throws IOException {
        in.pos = 4;
        int entries = in.u16(), best = -1, area = 0;
        require(entries > 0 && 6 + entries * 16 <= in.data.length);
        for (int i = 0; i < entries; i++) {
            int pos = 6 + i * 16, w = in.at(pos), h = in.at(pos + 1);
            int candidate = (w == 0 ? 256 : w) * (h == 0 ? 256 : h);
            if (candidate >= area) { best = pos; area = candidate; }
        }
        in.pos = best + 8;
        int length = in.i32(), offset = in.i32();
        require(offset >= 0 && length > 0 && length <= in.data.length - offset);
        Bitmap png = BitmapFactory.decodeByteArray(in.data, offset, length);
        if (png != null) return png;
        in = new Reader(Arrays.copyOfRange(in.data, offset, offset + length));
        int header = in.i32(), w = in.i32(), totalH = in.i32(), h = Math.abs(totalH) / 2;
        int planes = in.u16(), bits = in.u16(), compression = in.i32();
        require(header >= 40 && planes == 1 && compression == 0 && w > 0 && w <= 256 && h > 0 && h <= 256);
        require(bits == 1 || bits == 4 || bits == 8 || bits == 24 || bits == 32);
        Pixels pixels = new Pixels(w, h, limit);
        in.pos = 32;
        int colors = in.i32();
        if (bits <= 8 && colors == 0) colors = 1 << bits;
        require(colors >= 0 && colors <= 256);
        int stride = ((w * bits + 31) / 32) * 4, maskStride = ((w + 31) / 32) * 4;
        long startLong = (long) header + colors * 4;
        require(startLong + (long) stride * h <= in.data.length);
        int start = (int) startLong, maskStart = start + stride * h;
        boolean hasMask = maskStart + maskStride * h <= in.data.length;
        boolean hasAlpha = false;
        if (bits == 32) {
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) hasAlpha |= in.at(start + y * stride + x * 4 + 3) != 0;
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int row = start + y * stride, offsetPixel;
                if (bits <= 8) {
                    int bit = x * bits;
                    int index = (in.at(row + bit / 8) >> (8 - bits - bit % 8)) & ((1 << bits) - 1);
                    require(index < colors);
                    offsetPixel = header + index * 4;
                } else {
                    offsetPixel = row + x * (bits / 8);
                }
                int a = hasAlpha ? in.at(offsetPixel + 3) : 255;
                if (!hasAlpha && hasMask && (in.at(maskStart + y * maskStride + x / 8) & (128 >> (x % 8))) != 0)
                    a = 0;
                pixels.set(x, totalH < 0 ? y : h - 1 - y,
                        argb(a, in.at(offsetPixel + 2), in.at(offsetPixel + 1), in.at(offsetPixel)));
            }
        }
        return pixels.bitmap();
    }

    private static Bitmap tiff(Reader in, int limit) throws IOException {
        in.little = in.at(0) == 'I';
        in.pos = 4;
        in.pos = in.i32();
        int tags = in.u16();
        int[][] values = new int[341][];
        for (int i = 0; i < tags; i++) {
            int tag = in.u16(), type = in.u16(), count = in.i32();
            int pos = in.pos;
            int size = type == 1 ? 1 : type == 3 ? 2 : type == 4 ? 4 : 0;
            if (tag < values.length && tiffTag(tag) && values[tag] == null
                    && size > 0 && count > 0 && count <= 65536) {
                if (count * size > 4) in.pos = in.i32();
                int[] field = new int[count];
                for (int n = 0; n < count; n++)
                    field[n] = size == 1 ? in.u8() : size == 2 ? in.u16() : in.i32();
                values[tag] = field;
            }
            in.pos = pos + 4;
        }
        int w = first(values[256], 0), h = first(values[257], 0);
        int bits = first(values[258], 1), compression = first(values[259], 1);
        int photo = first(values[262], 0), spp = first(values[277], 1), rows = first(values[278], h);
        int predict = first(values[317], 1);
        int[] offsets = values[273], lengths = values[279], palette = values[320];
        require(rows > 0 && offsets != null && lengths != null && first(values[284], 1) == 1
                && first(values[266], 1) == 1);
        require((photo == 2 && (spp == 3 || spp == 4) && bits == 8)
                || (photo <= 3 && photo != 2 && spp == 1 && (bits == 1 || bits == 2 || bits == 4 || bits == 8)));
        if (values[258] != null) for (int value : values[258]) require(value == bits);
        require(predict == 1 || (predict == 2 && bits == 8));
        if (photo == 3) require(palette != null && palette.length >= 3 * (1 << bits));
        Pixels pixels = new Pixels(w, h, limit);
        int stride = (w * spp * bits + 7) / 8;
        for (int y = 0, strip = 0; y < h; strip++) {
            require(strip < offsets.length && strip < lengths.length);
            int length = lengths[strip], start = offsets[strip], stripRows = Math.min(rows, h - y);
            require(start >= 0 && length >= 0 && length <= in.data.length - start);
            int expected = Math.multiplyExact(stride, stripRows);
            require(expected <= 48 * 1024 * 1024);
            byte[] decoded = tiffStrip(in.data, start, length, compression, expected);
            for (int row = 0; row < stripRows; row++, y++) {
                int base = row * stride;
                if (predict == 2)
                    for (int i = spp; i < stride; i++) decoded[base + i] += decoded[base + i - spp];
                for (int x = 0; x < w; x++) {
                    int color;
                    if (photo == 2) {
                        int pos = base + x * spp;
                        int a = spp == 4 ? decoded[pos + 3] & 255 : 255;
                        int r = decoded[pos] & 255, g = decoded[pos + 1] & 255, b = decoded[pos + 2] & 255;
                        if (spp == 4 && a > 0 && a < 255 && first(values[338], 2) == 1) {
                            r = Math.min(255, r * 255 / a); g = Math.min(255, g * 255 / a);
                            b = Math.min(255, b * 255 / a);
                        }
                        color = argb(a, r, g, b);
                    } else {
                        int bit = x * bits, levels = 1 << bits;
                        int sample = (decoded[base + bit / 8] >> (8 - bits - bit % 8)) & (levels - 1);
                        int gray = sample * 255 / (levels - 1);
                        if (photo == 0) gray = 255 - gray;
                        color = photo == 3 ? argb(255, palette[sample] >> 8,
                                palette[sample + levels] >> 8, palette[sample + 2 * levels] >> 8)
                                : argb(255, gray, gray, gray);
                    }
                    pixels.set(x, y, color);
                }
            }
        }
        return StillImages.orient(pixels.bitmap(), first(values[274], 1));
    }

    private static boolean tiffTag(int tag) {
        switch (tag) {
            case 256: case 257: case 258: case 259: case 262: case 266: case 273: case 274:
            case 277: case 278: case 279: case 284: case 317: case 320: case 338:
                return true;
            default: return false;
        }
    }

    private static byte[] tiffStrip(byte[] data, int start, int length, int compression, int expected)
            throws IOException {
        if (compression == 1) {
            require(length >= expected);
            return Arrays.copyOfRange(data, start, start + expected);
        }
        if (compression == 8 || compression == 32946) {
            try (InputStream stream = new InflaterInputStream(new ByteArrayInputStream(data, start, length))) {
                byte[] result = bytes(stream, expected);
                require(result.length == expected);
                return result;
            }
        }
        byte[] result = new byte[expected];
        if (compression == 5) return tiffLzw(data, start, length, result);
        require(compression == 32773);
        int end = start + length, out = 0;
        while (out < expected && start < end) {
            int n = data[start++];
            if (n >= 0) {
                int count = n + 1;
                require(count <= end - start && count <= expected - out);
                System.arraycopy(data, start, result, out, count);
                start += count; out += count;
            } else if (n != -128) {
                int count = 1 - n;
                require(start < end && count <= expected - out);
                Arrays.fill(result, out, out + count, data[start++]);
                out += count;
            }
        }
        require(out == expected);
        return result;
    }

    private static byte[] tiffLzw(byte[] data, int start, int length, byte[] result) throws IOException {
        int[] prefix = new int[4096];
        byte[] suffix = new byte[4096], stack = new byte[4096];
        int bit = 0, width = 9, next = 258, previous = -1, out = 0;
        int first = 0;
        while (bit + width <= (long) length * 8 && out < result.length) {
            int code = 0;
            for (int i = 0; i < width; i++, bit++)
                code = code * 2 + ((data[start + bit / 8] >> (7 - bit % 8)) & 1);
            if (code == 256) { width = 9; next = 258; previous = -1; continue; }
            if (code == 257) break;
            int current = code, count = 0;
            if (current == next && previous >= 0) { stack[count++] = (byte) first; current = previous; }
            require(current < next && current != 256 && current != 257);
            while (current >= 258) {
                stack[count++] = suffix[current];
                current = prefix[current];
            }
            first = current;
            stack[count++] = (byte) first;
            require(count <= result.length - out);
            while (count > 0) result[out++] = stack[--count];
            if (previous >= 0 && next < 4096) {
                prefix[next] = previous;
                suffix[next++] = (byte) first;
                if (width < 12 && next == (1 << width) - 1) width++;
            }
            previous = code;
        }
        require(out == result.length);
        return result;
    }

    private static int first(int[] array, int fallback) { return array == null ? fallback : array[0]; }

    private static int argb(int a, int r, int g, int b) { return a << 24 | r << 16 | g << 8 | b; }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid or unsupported image encoding.");
    }

    private static final class Pixels {
        final int step, width, height;
        final int[] colors;

        Pixels(int w, int h, int limit) throws IOException {
            require(w > 0 && h > 0 && w <= 65536 && h <= 65536 && (long) w * h <= 80_000_000);
            step = Math.max(1, (Math.max(w, h) + limit - 1) / limit);
            width = (w + step - 1) / step; height = (h + step - 1) / step;
            colors = new int[width * height];
        }

        void set(int x, int y, int color) {
            if (x % step == 0 && y % step == 0) colors[y / step * width + x / step] = color;
        }

        Bitmap bitmap() { return Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888); }
    }

    private static final class Reader {
        final byte[] data;
        int pos;
        boolean little = true;

        Reader(byte[] data) { this.data = data; }

        int at(int index) throws IOException {
            if (index < 0 || index >= data.length) throw new EOFException();
            return data[index] & 255;
        }

        int u8() throws IOException { return at(pos++); }

        int u16() throws IOException {
            int a = u8(), b = u8();
            return little ? a | b << 8 : a << 8 | b;
        }

        int i32() throws IOException {
            int a = u16(), b = u16();
            return little ? a | b << 16 : a << 16 | b;
        }

        boolean starts(String magic) {
            if (data.length < magic.length()) return false;
            for (int i = 0; i < magic.length(); i++) if ((data[i] & 255) != magic.charAt(i)) return false;
            return true;
        }

        String token() throws IOException {
            while (at(pos) <= 32 || at(pos) == '#') {
                if (at(pos) == '#') while (at(pos) != 10 && at(pos) != 13) pos++;
                else pos++;
            }
            StringBuilder token = new StringBuilder();
            while (pos < data.length && at(pos) > 32 && at(pos) != '#') {
                require(token.length() < 100);
                token.append((char) u8());
            }
            return token.toString();
        }
    }
}
