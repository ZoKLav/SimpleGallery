package com.zoeykl.simplegallery;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.format.DateUtils;
import android.text.format.Formatter;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Date;

final class MediaActions {
    private MediaActions() { }

    static String mime(GalleryLibrary.Media media) {
        if (media.mime != null && media.mime.contains("/") && !media.mime.equals("application/octet-stream"))
            return media.mime;
        int dot = media.name.lastIndexOf('.');
        if (dot >= 0) {
            String suffix = media.name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
            String inferred = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(suffix);
            if (inferred != null && (inferred.startsWith("image/") || inferred.startsWith("video/"))) return inferred;
            switch (suffix) {
                case "jxl": return "image/jxl";
                case "qoi": return "image/qoi";
                case "tga": return "image/x-tga";
                case "pcx": return "image/x-pcx";
                case "psd": return "image/vnd.adobe.photoshop";
                case "svgz": return "image/svg+xml";
                default: break;
            }
        }
        return media.video ? "video/*" : "image/*";
    }

    static String details(Context context, GalleryLibrary.Media media, String folder) {
        ContentResolver resolver = context.getContentResolver();
        StringBuilder body = new StringBuilder();
        append(body, "Type", mime(media));
        long bytes = mediaSize(resolver, media.uri);
        if (bytes >= 0) append(body, "Size", Formatter.formatShortFileSize(context, bytes));
        if (media.video) addVideo(context, media.uri, body);
        else addImage(resolver, media.uri, body);
        if (media.date > 0) {
            Date date = new Date(media.date * 1000L);
            append(body, "Modified", android.text.format.DateFormat.getMediumDateFormat(context).format(date)
                    + " · " + android.text.format.DateFormat.getTimeFormat(context).format(date));
        }
        if (folder == null && isMediaUri(media.uri) && Build.VERSION.SDK_INT >= 29) {
            try (Cursor cursor = resolver.query(media.uri, new String[]{MediaStore.MediaColumns.RELATIVE_PATH},
                    null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) folder = cursor.getString(0);
            } catch (RuntimeException ignored) { }
        }
        if (folder == null && "file".equals(media.uri.getScheme()) && media.uri.getPath() != null)
            folder = new File(media.uri.getPath()).getParent();
        if (folder != null && !folder.isEmpty()) append(body, "Folder", folder);
        else if (media.uri.getAuthority() != null) append(body, "Source", media.uri.getAuthority());
        return body.toString();
    }

    private static long mediaSize(ContentResolver resolver, Uri uri) {
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            File file = new File(uri.getPath());
            return file.isFile() ? file.length() : -1;
        }
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0);
        } catch (RuntimeException ignored) { }
        return -1;
    }

    private static void addImage(ContentResolver resolver, Uri uri, StringBuilder lines) {
        BitmapFactory.Options size = new BitmapFactory.Options();
        size.inJustDecodeBounds = true;
        try (InputStream stream = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(stream, null, size);
        } catch (IOException | RuntimeException ignored) { }
        if (size.outWidth > 0 && size.outHeight > 0)
            append(lines, "Dimensions", size.outWidth + " × " + size.outHeight);
    }

    private static void addVideo(Context context, Uri uri, StringBuilder lines) {
        MediaMetadataRetriever metadata = new MediaMetadataRetriever();
        try {
            metadata.setDataSource(context, uri);
            String width = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String height = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            String rotation = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if (width != null && height != null) append(lines, "Dimensions",
                    "90".equals(rotation) || "270".equals(rotation) ? height + " × " + width : width + " × " + height);
            String duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (duration != null) append(lines, "Duration", DateUtils.formatElapsedTime(Long.parseLong(duration) / 1000L));
        } catch (RuntimeException ignored) {
        } finally {
            try { metadata.release(); } catch (Exception ignored) { }
        }
    }

    private static void append(StringBuilder lines, String label, String value) {
        if (lines.length() > 0) lines.append('\n');
        lines.append(label).append("   ").append(value);
    }

    static boolean isMediaUri(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || !"media".equals(uri.getAuthority())) return false;
        java.util.List<String> parts = uri.getPathSegments();
        if (parts.size() != 4 || !"media".equals(parts.get(2))
                || !("images".equals(parts.get(1)) || "video".equals(parts.get(1)))) return false;
        String last = parts.get(parts.size() - 1);
        return !last.isEmpty() && last.matches("[0-9]+");
    }
}
