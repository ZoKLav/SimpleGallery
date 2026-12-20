package com.zoeykl.simplegallery;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class GalleryLibrary {
    private static final String PRIMARY = "external_primary";
    private static final String UNKNOWN = "external_other";
    private final Context context;
    private final ContentResolver resolver;

    GalleryLibrary(Context context) {
        this.context = context;
        this.resolver = context.getContentResolver();
    }

    Feed feed(ArrayList<Folder> trail, int filter) {
        Feed feed = new Feed();
        Folder active = trail.isEmpty() ? null : trail.get(trail.size() - 1);
        if (active != null && active.tree != null) {
            addDocuments(trail, filter, feed);
        } else {
            addIndexed(active, filter, feed);
            for (Folder pinned : pinnedFolders()) {
                if (Thread.currentThread().isInterrupted()) break;
                ArrayList<Folder> from = new ArrayList<>();
                from.add(pinned);
                if (active != null) {
                    Folder storage = storagePathForDocument(pinned.tree, pinned.id);
                    if (storage == null || !storage.volume.equals(active.volume)) continue;
                    if (active.path.startsWith(storage.path)) {
                        from = documentTrail(pinned.tree, active.path.substring(storage.path.length()));
                        if (from == null) continue;
                    } else if (!storage.path.startsWith(active.path)) {
                        continue;
                    }
                }
                addDocuments(from, filter, feed);
            }
        }
        feed.sections.addAll(feed.byKey.values());
        feed.sections.sort((a, b) -> comparePaths(a.trail, b.trail));
        return feed;
    }

    private static int comparePaths(ArrayList<Folder> a, ArrayList<Folder> b) {
        int limit = Math.min(a.size(), b.size());
        for (int i = 0; i < limit; i++) {
            String left = a.get(i).label, right = b.get(i).label;
            int comparison = String.CASE_INSENSITIVE_ORDER.compare(left, right);
            if (comparison == 0) comparison = left.compareTo(right);
            if (comparison != 0) return comparison;
        }
        return Integer.compare(a.size(), b.size());
    }

    private void addIndexed(Folder scope, int filter, Feed result) {
        if (Build.VERSION.SDK_INT >= 29) {
            for (String volume : MediaStore.getExternalVolumeNames(context)) {
                if (scope != null && !volume.equals(scope.volume)) continue;
                if (filter != 2) addIndexed(MediaStore.Images.Media.getContentUri(volume), volume, false, scope, result);
                if (filter != 1) addIndexed(MediaStore.Video.Media.getContentUri(volume), volume, true, scope, result);
            }
        } else {
            if (filter != 2) addIndexed(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, null, false, scope, result);
            if (filter != 1) addIndexed(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, null, true, scope, result);
        }
    }

    private void addIndexed(Uri collection, String volume, boolean video, Folder scope, Feed result) {
        boolean legacy = volume == null;
        String[] columns = legacy
                ? new String[]{"_id", "_display_name", "mime_type", "date_modified", "_data"}
                : new String[]{"_id", "_display_name", "mime_type", "date_modified", "relative_path", "_data"};
        String selection = null;
        String[] args = null;
        if (!legacy && scope != null && !scope.path.isEmpty()) {
            selection = "relative_path >= ? AND relative_path < ?";
            args = new String[]{scope.path, scope.path.substring(0, scope.path.length() - 1) + "0"};
        }
        try (Cursor cursor = resolver.query(collection, columns, selection, args, null)) {
            while (cursor != null && cursor.moveToNext() && !Thread.currentThread().isInterrupted()) {
                String path = cursor.getString(4);
                String absolutePath = legacy ? path : cursor.getString(5);
                // MediaStore may still return rows for thumbnail caches or deleted files.
                if (isThumbnailPath(path) || isThumbnailPath(absolutePath)) continue;
                Folder location = legacy ? folderForAbsolutePath(path) :
                        Folder.indexed(volume, normalizeRelative(path));
                if (location == null) location = Folder.indexed(UNKNOWN, "");
                if (scope != null && (!scope.volume.equals(location.volume) || !location.path.startsWith(scope.path)))
                    continue;
                Uri uri = ContentUris.withAppendedId(collection, cursor.getLong(0));
                if (!isReadableIndexedFile(uri, absolutePath)) continue;
                String key = storageKey(location);
                Section section = result.byKey.get(key);
                if (section == null) {
                    section = new Section(key, indexedTrail(location), true);
                    result.byKey.put(key, section);
                }
                Media item = new Media(uri, cursor.getString(1), cursor.getString(2),
                        video, cursor.getLong(3), true);
                section.add(item);
            }
        } catch (RuntimeException ignored) {
            // Indexed access can be revoked while the activity is in the background.
        }
    }

    private boolean isReadableIndexedFile(Uri uri, String absolutePath) {
        // Use the direct path when possible to avoid a provider call for every item.
        if (absolutePath != null && !absolutePath.isEmpty()) {
            try {
                File file = new File(absolutePath);
                if (file.isFile() && file.canRead()) return true;
            } catch (SecurityException ignored) { }
        }
        // Scoped storage may prevent direct access to otherwise readable media.
        // Open the original URI rather than relying on a cached thumbnail.
        try (ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r")) {
            return descriptor != null;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    private static boolean isThumbnailPath(String path) {
        if (path == null) return false;
        for (String part : path.split("/")) {
            if (".thumbnails".equalsIgnoreCase(part) || ".thumnails".equalsIgnoreCase(part))
                return true;
        }
        return false;
    }

    private static boolean isThumbnailFolder(Folder folder) {
        if (isThumbnailPath(folder.label)) return true;
        Folder storage = folder.tree == null ? folder : storagePathForDocument(folder.tree, folder.id);
        return storage != null && isThumbnailPath(storage.path);
    }

    ArrayList<Folder> pinnedFolders() {
        ArrayList<Folder> folders = new ArrayList<>();
        for (UriPermission grant : resolver.getPersistedUriPermissions()) {
            Uri uri = grant.getUri();
            if (!grant.isReadPermission() || !DocumentsContract.isTreeUri(uri)) continue;
            Folder folder = rootForTree(uri);
            if (folder != null) folders.add(folder);
        }
        folders.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.label, b.label));
        return folders;
    }

    private void addDocuments(ArrayList<Folder> from, int filter, Feed feed) {
        for (Folder folder : from) if (isThumbnailFolder(folder)) return;
        ArrayDeque<ArrayList<Folder>> pending = new ArrayDeque<>();
        HashSet<String> visited = new HashSet<>();
        pending.push(from);
        while (!pending.isEmpty() && !Thread.currentThread().isInterrupted()) {
            ArrayList<Folder> path = pending.pop();
            Folder folder = path.get(path.size() - 1);
            if (isThumbnailFolder(folder) || !visited.add(folder.id)) continue;
            Listing listing = new Listing();
            listDocuments(folder, filter, listing);
            if (listing.folderUnavailable) feed.folderUnavailable = true;
            if (!listing.media.isEmpty()) {
                Folder storage = storagePathForDocument(folder.tree, folder.id);
                String key = storage == null ? folder.tree.getAuthority() + "/document/" + folder.id : storageKey(storage);
                Section section = feed.byKey.get(key);
                if (section == null) {
                    section = new Section(key, storage == null ? path : indexedTrail(storage), storage != null);
                    feed.byKey.put(key, section);
                }
                for (Media media : listing.media) section.add(media);
            }
            for (Folder child : listing.folders) {
                ArrayList<Folder> childPath = new ArrayList<>(path);
                childPath.add(child);
                pending.push(childPath);
            }
        }
    }

    private static String storageKey(Folder folder) { return folder.volume + ":" + folder.path; }

    Folder rootForTree(Uri tree) {
        try {
            String id = DocumentsContract.getTreeDocumentId(tree);
            Uri document = DocumentsContract.buildDocumentUriUsingTree(tree, id);
            String label = documentName(document);
            if (label == null || label.isEmpty()) {
                String tail = id.substring(Math.max(id.lastIndexOf('/'), id.lastIndexOf(':')) + 1);
                label = tail.isEmpty() ? "Shared storage" : tail;
            }
            return Folder.document(tree, id, label);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private String documentName(Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                null, null, null)) {
            return cursor != null && cursor.moveToFirst() ? cursor.getString(0) : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void listDocuments(Folder folder, int filter, Listing result) {
        if (isThumbnailFolder(folder)) return;
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED};
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(folder.tree, folder.id);
        try (Cursor cursor = resolver.query(children, columns, null, null, null)) {
            if (cursor == null) { result.folderUnavailable = true; return; }
            while (cursor.moveToNext() && !Thread.currentThread().isInterrupted()) {
                String id = cursor.getString(0), name = cursor.getString(1), mime = cursor.getString(2);
                if (id == null || name == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    Folder child = Folder.document(folder.tree, id, name);
                    if (!id.equals(folder.id) && !isThumbnailFolder(child)) result.folders.add(child);
                } else {
                    boolean video = Media.isVideo(name, mime);
                    boolean photo = !video && Media.isImage(name, mime);
                    if ((video && filter != 1) || (photo && filter != 2)) {
                        Uri uri = DocumentsContract.buildDocumentUriUsingTree(folder.tree, id);
                        result.media.add(new Media(uri, name, mime, video, cursor.getLong(3) / 1000L, false));
                    }
                }
            }
        } catch (RuntimeException ex) {
            result.folderUnavailable = true;
        }
    }

    Location companionLocation(Media opened) {
        Folder origin = folderFromCompanion(opened.uri);
        if (origin == null) return null;
        Location best = null;
        int longest = -1;
        for (UriPermission grant : resolver.getPersistedUriPermissions()) {
            Uri tree = grant.getUri();
            if (!grant.isReadPermission() || !DocumentsContract.isTreeUri(tree)) continue;
            Folder storage = storagePathForDocument(tree, DocumentsContract.getTreeDocumentId(tree));
            if (storage == null || !storage.volume.equals(origin.volume) || !origin.path.startsWith(storage.path)
                    || storage.path.length() <= longest) continue;
            ArrayList<Folder> path = documentTrail(tree, origin.path.substring(storage.path.length()));
            if (path == null) continue;
            Listing files = new Listing();
            listDocuments(path.get(path.size() - 1), 0, files);
            int index = matchingIndex(files.media, opened);
            if (index >= 0) {
                longest = storage.path.length();
                best = new Location(path, files.media, index);
            }
        }
        if (best != null) return best;
        Feed indexed = new Feed();
        addIndexed(origin, 0, indexed);
        Section section = indexed.byKey.get(storageKey(origin));
        if (section == null) return null;
        int index = matchingIndex(section.media, opened);
        return index < 0 ? null : new Location(section.trail, section.media, index);
    }

    private ArrayList<Folder> documentTrail(Uri tree, String remainder) {
        Folder folder = rootForTree(tree);
        if (folder == null) return null;
        ArrayList<Folder> result = new ArrayList<>();
        result.add(folder);
        for (String part : remainder.split("/")) {
            if (part.isEmpty()) continue;
            Listing children = new Listing();
            listDocuments(folder, 0, children);
            Folder match = null;
            for (Folder child : children.folders) {
                if (part.equals(child.label)) { match = child; break; }
            }
            if (match == null) return null;
            folder = match;
            result.add(folder);
        }
        return result;
    }

    private static Folder storagePathForDocument(Uri tree, String id) {
        String authority = tree.getAuthority();
        if (authority == null || (!"com.android.externalstorage.documents".equals(authority)
                && !(authority.endsWith(".documents")
                && SimpleFilesLink.isPackage(authority.substring(0, authority.length() - 10))))) return null;
        try {
            int colon = id.indexOf(':');
            if (colon < 1) return null;
            String volume = id.substring(0, colon).toLowerCase(Locale.ROOT);
            if ("primary".equals(volume)) volume = PRIMARY;
            return Folder.indexed(volume, normalizeRelative(id.substring(colon + 1)));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static int matchingIndex(ArrayList<Media> files, Media opened) {
        for (int i = 0; i < files.size(); i++) {
            Media item = files.get(i);
            if (item.name.equals(opened.name) && item.video == opened.video) return i;
        }
        return -1;
    }

    Uri indexedUriFor(Media media) {
        if (MediaActions.isMediaUri(media.uri)) return media.uri;
        if (Build.VERSION.SDK_INT >= 29 && "com.android.providers.media.documents".equals(media.uri.getAuthority())) {
            try {
                Uri direct = MediaStore.getMediaUri(context, media.uri);
                if (direct != null && MediaActions.isMediaUri(direct)) return direct;
            } catch (RuntimeException ignored) { }
        }
        Folder folder = "file".equals(media.uri.getScheme()) ? folderForAbsolutePath(media.uri.getPath()) :
                folderFromCompanion(media.uri);
        if (folder == null && "com.android.externalstorage.documents".equals(media.uri.getAuthority())) {
            try {
                String id = DocumentsContract.getDocumentId(media.uri);
                int slash = id.lastIndexOf('/');
                folder = storagePathForDocument(media.uri, slash < 0
                        ? id.substring(0, id.indexOf(':') + 1) : id.substring(0, slash));
            } catch (RuntimeException ignored) { }
        }
        if (folder == null) return null;
        Feed feed = new Feed();
        addIndexed(folder, media.video ? 2 : 1, feed);
        Section section = feed.byKey.get(storageKey(folder));
        if (section == null) return null;
        int index = matchingIndex(section.media, media);
        return index >= 0 ? section.media.get(index).uri : null;
    }

    private Folder folderFromCompanion(Uri uri) {
        String authority = uri.getAuthority();
        if (authority == null || !"content".equals(uri.getScheme())) return null;
        try {
            if (authority.endsWith(".files") && SimpleFilesLink.isPackage(authority.substring(0, authority.length() - 6)))
                return folderForAbsolutePath(uri.getLastPathSegment());
            if (authority.endsWith(".documents")
                    && SimpleFilesLink.isPackage(authority.substring(0, authority.length() - 10))) {
                String id = DocumentsContract.getDocumentId(uri);
                if (!id.startsWith("primary:")) return null;
                String relative = id.substring("primary:".length());
                int slash = relative.lastIndexOf('/');
                return Folder.indexed(PRIMARY, slash < 0 ? "" : normalizeRelative(relative.substring(0, slash)));
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    private static Folder folderForAbsolutePath(String path) {
        if (path == null || path.isEmpty()) return null;
        int slash = path.lastIndexOf('/');
        if (slash <= 0) return null;
        String directory = path.substring(0, slash);
        File external = Environment.getExternalStorageDirectory();
        String primary = external.getAbsolutePath();
        try { primary = external.getCanonicalPath(); } catch (IOException ignored) { }
        if (directory.equals(primary) || directory.startsWith(primary + "/"))
            return Folder.indexed(PRIMARY, normalizeRelative(directory.substring(primary.length())));
        if (directory.equals("/sdcard") || directory.startsWith("/sdcard/"))
            return Folder.indexed(PRIMARY, normalizeRelative(directory.substring(7)));
        for (String prefix : new String[]{"/storage/", "/mnt/media_rw/"}) {
            if (!directory.startsWith(prefix)) continue;
            String rest = directory.substring(prefix.length());
            int split = rest.indexOf('/');
            String volume = (split < 0 ? rest : rest.substring(0, split)).toLowerCase(Locale.ROOT);
            if (!volume.isEmpty() && !"emulated".equals(volume) && !"self".equals(volume))
                return Folder.indexed(volume, split < 0 ? "" : normalizeRelative(rest.substring(split + 1)));
        }
        return null;
    }

    private static String normalizeRelative(String path) {
        if (path == null || path.isEmpty()) return "";
        StringBuilder relative = new StringBuilder();
        for (String part : path.split("/")) {
            if (part.isEmpty()) continue;
            if (".".equals(part) || "..".equals(part)) return "";
            relative.append(part).append('/');
        }
        return relative.toString();
    }

    private static ArrayList<Folder> indexedTrail(Folder leaf) {
        ArrayList<Folder> result = new ArrayList<>();
        result.add(Folder.indexed(leaf.volume, ""));
        String path = "";
        for (String name : leaf.path.split("/")) {
            if (name.isEmpty()) continue;
            path += name + "/";
            result.add(Folder.indexed(leaf.volume, path));
        }
        return result;
    }

    static final class Location {
        final ArrayList<Folder> trail;
        final ArrayList<Media> media;
        final int index;

        Location(ArrayList<Folder> trail, ArrayList<Media> media, int index) {
            this.trail = trail;
            this.media = media;
            this.index = index;
        }
    }

    static final class Feed {
        final Map<String, Section> byKey = new LinkedHashMap<>();
        final ArrayList<Section> sections = new ArrayList<>();
        boolean folderUnavailable;
    }

    static final class Section {
        final String key;
        final ArrayList<Folder> trail;
        final ArrayList<Media> media = new ArrayList<>();
        private final HashSet<String> identities = new HashSet<>();
        private final boolean physical;

        Section(String key, ArrayList<Folder> trail, boolean physical) {
            this.key = key;
            this.trail = trail;
            this.physical = physical;
        }

        void add(Media item) {
            String identity = physical ? item.name : DocumentsContract.getDocumentId(item.uri);
            if (identities.add(identity)) media.add(item);
        }

        String title() { return trail.get(trail.size() - 1).label; }

        String path() { return displayPath(trail); }
    }

    static String displayPath(List<Folder> trail) {
        StringBuilder path = new StringBuilder();
        for (Folder folder : trail) {
            if (path.length() > 0) path.append(" / ");
            path.append(folder.label);
        }
        return path.toString();
    }

    static final class Listing {
        final ArrayList<Folder> folders = new ArrayList<>();
        final ArrayList<Media> media = new ArrayList<>();
        boolean folderUnavailable;
    }

    static final class Folder {
        final String volume, path, id, label;
        final Uri tree;

        private Folder(String volume, String path, Uri tree, String id, String label) {
            this.volume = volume;
            this.path = path;
            this.tree = tree;
            this.id = id;
            this.label = label;
        }

        static Folder indexed(String volume, String path) {
            String title = PRIMARY.equals(volume) ? "Internal storage" :
                    UNKNOWN.equals(volume) ? "Other storage" : "Storage " + volume.toUpperCase(Locale.ROOT);
            if (!path.isEmpty()) {
                String trimmed = path.substring(0, path.length() - 1);
                title = trimmed.substring(trimmed.lastIndexOf('/') + 1);
            }
            return new Folder(volume, path, null, null, title);
        }

        static Folder document(Uri tree, String id, String name) {
            return new Folder(null, null, tree, id, name);
        }

        Bundle save() {
            Bundle out = new Bundle();
            out.putString("volume", volume);
            out.putString("path", path);
            out.putParcelable("tree", tree);
            out.putString("id", id);
            out.putString("label", label);
            return out;
        }

        static Folder restore(Bundle state) {
            return new Folder(state.getString("volume"), state.getString("path"), state.getParcelable("tree"),
                    state.getString("id"), state.getString("label"));
        }
    }

    static final class Media {
        final Uri uri;
        final String name, mime;
        final boolean video, indexed;
        final long date;

        Media(Uri uri, String name, String mime, boolean video, long date, boolean indexed) {
            this.uri = uri;
            this.name = name == null || name.trim().isEmpty() ? "Untitled file" : name;
            this.mime = mime;
            this.video = video;
            this.date = date;
            this.indexed = indexed;
        }

        boolean gif() { return "image/gif".equals(mime) || name.toLowerCase(Locale.ROOT).endsWith(".gif"); }

        static boolean isVideo(String name, String mime) {
            return mime != null && mime.startsWith("video/")
                    || (mime == null || !mime.startsWith("image/")) && extensionIn(name,
                    "mp4,m4v,mov,webm,mkv,3gp,3g2,avi,mpg,mpeg,ts,m2ts,ogv,wmv,flv");
        }

        static boolean isImage(String name, String mime) {
            return mime != null && mime.startsWith("image/") || extensionIn(name,
                    "jpg,jpeg,jfif,png,apng,bmp,dib,gif,webp,wbmp,heif,heic,hif,avif,jxl,svg,svgz,tif,tiff,ico,cur,"
                            + "tga,icb,vda,vst,pcx,qoi,pbm,pgm,ppm,pam,pnm,ff,farbfeld,psd,dng,cr2,cr3,nef,nrw,"
                            + "arw,srw,orf,raf,rw2,pef");
        }

        private static boolean extensionIn(String name, String types) {
            if (name == null) return false;
            int dot = name.lastIndexOf('.');
            return dot >= 0 && dot < name.length() - 1 && ("," + types + ",").contains(
                    "," + name.substring(dot + 1).toLowerCase(Locale.ROOT) + ",");
        }
    }
}
