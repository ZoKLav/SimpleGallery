package com.zoeykl.simplegallery;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Read-only access to copies explicitly staged for the system share chooser. */
public final class GalleryShareProvider extends ContentProvider {
    private static final long MAX_AGE = 24L * 60 * 60 * 1000;

    @Override public boolean onCreate() { return true; }

    static Uri stage(Context context, GalleryLibrary.Media media) throws IOException {
        File directory = root(context);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException();
        clearExpired(directory);
        String token = UUID.randomUUID().toString();
        File entry = new File(directory, token);
        if (!entry.mkdir()) throw new IOException();
        String name = media.name.replace('/', '_').replace('\\', '_').replaceAll("\\p{Cntrl}", "_").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) name = "Shared file";
        if (name.length() > 74) name = name.substring(0, 56) + name.substring(name.length() - 18);
        File output = new File(entry, name);
        boolean complete = false;
        try (InputStream input = context.getContentResolver().openInputStream(media.uri);
             FileOutputStream stream = new FileOutputStream(output)) {
            if (input == null) throw new FileNotFoundException();
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new IOException();
                stream.write(buffer, 0, read);
            }
            complete = true;
        } finally {
            if (!complete) { output.delete(); entry.delete(); }
        }
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".share")
                .appendPath(token).appendPath(name).build();
    }

    private static File root(Context context) { return new File(context.getCacheDir(), "outgoing"); }

    private static void clearExpired(File directory) {
        File[] entries = directory.listFiles();
        if (entries == null) return;
        long cutOff = System.currentTimeMillis() - MAX_AGE;
        for (File entry : entries) {
            if (entry.lastModified() >= cutOff) continue;
            File[] files = entry.listFiles();
            if (files != null) for (File file : files) file.delete();
            entry.delete();
        }
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        List<String> parts = uri.getPathSegments();
        if (getContext() == null || parts.size() != 2 || !parts.get(0).matches("[0-9a-f-]{36}"))
            throw new FileNotFoundException();
        String name = parts.get(1);
        if (name.isEmpty() || ".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) throw new FileNotFoundException();
        try {
            File directory = root(getContext()).getCanonicalFile();
            File entry = new File(directory, parts.get(0));
            File file = new File(entry, name).getCanonicalFile();
            if (!entry.equals(file.getParentFile()) || !file.isFile()) throw new FileNotFoundException();
            return file;
        } catch (IOException ex) {
            throw new FileNotFoundException();
        }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}
                : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        try {
            File file = resolve(uri);
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (String column : columns) row.add(OpenableColumns.DISPLAY_NAME.equals(column) ? file.getName()
                    : OpenableColumns.SIZE.equals(column) ? file.length() : null);
        } catch (FileNotFoundException ignored) { }
        return cursor;
    }

    @Override public String getType(Uri uri) {
        try {
            String name = resolve(uri).getName();
            int dot = name.lastIndexOf('.');
            if (dot >= 0) {
                String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
                if (mime != null) return mime;
            }
        } catch (FileNotFoundException ignored) { }
        return "application/octet-stream";
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
}
