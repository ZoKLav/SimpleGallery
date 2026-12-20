package com.zoeykl.simplegallery;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.WallpaperManager;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Movie;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Process;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import com.zoeykl.simplegallery.GalleryLibrary.Folder;
import com.zoeykl.simplegallery.GalleryLibrary.Feed;
import com.zoeykl.simplegallery.GalleryLibrary.Section;
import com.zoeykl.simplegallery.GalleryLibrary.Location;
import com.zoeykl.simplegallery.GalleryLibrary.Media;
import com.zoeykl.simplegallery.GalleryIcon.Shape;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class GalleryActivity extends Activity {
    private int BG, PANEL, BORDER, INK, MUTED, ACCENT, TOOLBAR, ON_ACCENT, FOLDER, FILE_COLOR;
    private ThemeSync.Palette activeTheme;
    private final ArrayList<Runnable> themeBindings = new ArrayList<>();
    private final ExecutorService themeReads = Executors.newSingleThreadExecutor();
    private boolean followingTheme, waitingForTheme, observingTheme;
    private int themeRequest;
    private static final int PICK = 10, PICK_WALLPAPER = 11, SAVE = 12, PERMISSION = 13, PICK_FOLDER = 14;
    private static final int DELETE_SYSTEM = 15, DELETE_RETRY = 16, DELETE_PERMISSION = 17;
    private static final int FILES_ACCESS = 18, AUDIO_ACCESS = 19;
    private static final int EDIT_LIMIT = 2400;

    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ExecutorService scans = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbnails = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };
    // Updated on the UI thread; late thumbnail jobs must not refill an invalidated cache.
    private int thumbnailEpoch;
    private final ArrayList<Media> items = new ArrayList<>();
    private final ArrayList<Folder> trail = new ArrayList<>();
    private final ArrayDeque<Place> backHistory = new ArrayDeque<>(), forwardHistory = new ArrayDeque<>();
    private Feed feed = new Feed();
    private String search = "", scrollAnchor;
    private int sort;
    private GalleryLibrary library;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::reload;
    private final Runnable onMasterColorChange = this::masterColorChanged;
    private final ContentObserver themeObserver = new ContentObserver(handler) {
        @Override public void onChange(boolean selfChange) {
            handler.removeCallbacks(onMasterColorChange);
            handler.postDelayed(onMasterColorChange, 90);
        }
    };
    private final ContentObserver changes = new ContentObserver(handler) {
        @Override public void onChange(boolean selfChange) {
            if (!foreground) return;
            handler.removeCallbacks(refresh);
            handler.postDelayed(refresh, 300);
        }
    };

    private LinearLayout root;
    private android.widget.ScrollView settingsScroll;
    private ListView feedView;
    private TextView count, empty;
    private GalleryAdapter adapter;
    private Media current;
    private String currentFolder, deleteName;
    private Uri deleteOriginal, deleteTarget;
    private final EnumMap<PaintBoard.Tool, Command> editorCommands = new EnumMap<>(PaintBoard.Tool.class);
    private PaintBoard.Tool beforeDropper = PaintBoard.Tool.PENCIL;
    private Command inkCommand, sizeCommand;
    private int brushDp = 6, textDp = 30;
    private VideoView video;
    private MediaController controller;
    private PaintBoard editor;
    private File pendingExport;
    private Future<?> visibleLoad, folderLoad;
    private boolean resumedOnce, pickingWallpaper, wallpaperDirect, editorBusy, destroyed, foreground;
    private boolean externalView;
    private int generation, queryGeneration, filter, index = -1, scrollIndex, scrollOffset, videoPosition;
    private Screen screen = Screen.GALLERY;

    private enum Screen { GALLERY, VIEWER, EDITOR, WALLPAPER, SETTINGS }

    @Override public void onCreate(Bundle saved) {
        applyPalette(ThemeSync.local(new Appearance(this)));
        super.onCreate(saved);
        tintSystemBars();
        library = new GalleryLibrary(this);
        sort = getPreferences(MODE_PRIVATE).getInt("sort", 0);
        if (saved != null) {
            ArrayList<Bundle> entries = saved.getParcelableArrayList("folders");
            if (entries != null) for (Bundle entry : entries) trail.add(Folder.restore(entry));
            externalView = saved.getBoolean("externalView");
            filter = saved.getInt("filter");
            scrollIndex = saved.getInt("scroll");
            scrollOffset = saved.getInt("offset");
            scrollAnchor = saved.getString("anchor");
            search = saved.getString("search", "");
            String export = saved.getString("export");
            if (export != null) pendingExport = new File(getCacheDir(), export);
            deleteOriginal = saved.getParcelable("deleteOriginal");
            deleteTarget = saved.getParcelable("deleteTarget");
            deleteName = saved.getString("deleteName");
            currentFolder = saved.getString("currentFolder");
            Uri uri = saved.getParcelable("current");
            if (uri != null) {
                current = new Media(uri, saved.getString("name"), saved.getString("mime"),
                        saved.getBoolean("video"), 0, saved.getBoolean("indexed"));
                videoPosition = saved.getInt("position");
                wallpaperDirect = saved.getBoolean("wallpaperDirect");
                pickingWallpaper = saved.getBoolean("pickingWallpaper");
                if (saved.getBoolean("wallpaper") && pendingExport == null) showWallpaper();
                else showViewer();
            } else {
                pickingWallpaper = saved.getBoolean("pickingWallpaper");
                if (saved.getBoolean("settings")) showSettings();
                else showGallery();
            }
        } else {
            accept(getIntent());
        }
        getContentResolver().registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, changes);
        getContentResolver().registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, changes);
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        refreshTheme(false);
        if (resumedOnce && screen == Screen.GALLERY) reloadFromForeground();
        resumedOnce = true;
    }

    @Override protected void onPause() {
        foreground = false;
        handler.removeCallbacks(refresh);
        themeRequest++;
        handler.removeCallbacks(onMasterColorChange);
        observeTheme(false);
        if (video != null) {
            videoPosition = video.getCurrentPosition();
            video.pause();
            if (controller != null) controller.hide();
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        observeTheme(false);
        themeReads.shutdownNow();
        getContentResolver().unregisterContentObserver(changes);
        handler.removeCallbacksAndMessages(null);
        releasePlayback();
        cancelFolderLoad();
        work.shutdown();
        scans.shutdownNow();
        thumbnails.shutdownNow();
        super.onDestroy();
    }

    private void masterColorChanged() {
        if (foreground && syncEnabled()) refreshTheme(false);
    }

    private boolean syncEnabled() {
        return getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("follow_simplefiles", false);
    }

    private void observeTheme(boolean observe) {
        if (observingTheme == observe) return;
        if (!observe) {
            getContentResolver().unregisterContentObserver(themeObserver);
            observingTheme = false;
            return;
        }
        try {
            if (getPackageManager().resolveContentProvider(ThemeSync.CURRENT.getAuthority(), 0) == null) return;
            getContentResolver().registerContentObserver(ThemeSync.CURRENT, false, themeObserver);
            observingTheme = true;
        } catch (RuntimeException ignored) { }
    }

    private void refreshTheme(boolean redrawSettings) {
        int request = ++themeRequest;
        Appearance appearance = new Appearance(this);
        ThemeSync.Palette local = ThemeSync.local(appearance);
        boolean enabled = syncEnabled();
        observeTheme(enabled && foreground);
        if (!enabled) {
            applyThemeResult(local, false, redrawSettings);
            return;
        }
        if (!followingTheme && !local.sameColors(activeTheme)) applyThemeResult(local, false, false);
        if (redrawSettings && screen == Screen.SETTINGS && !followingTheme) {
            waitingForTheme = true;
            showSettings();
        }
        themeReads.submit(() -> {
            ThemeSync.Palette master = ThemeSync.fromFiles(getApplicationContext());
            runOnUiThread(() -> {
                if (destroyed || !foreground || request != themeRequest) return;
                applyThemeResult(master == null ? local : master, master != null, redrawSettings);
            });
        });
    }

    private void applyThemeResult(ThemeSync.Palette palette, boolean following, boolean redrawSettings) {
        boolean changed = !palette.sameColors(activeTheme);
        boolean sourceChanged = following != followingTheme || waitingForTheme;
        followingTheme = following;
        waitingForTheme = false;
        if (changed) {
            applyPalette(palette);
            tintSystemBars();
        }
        if (screen == Screen.SETTINGS && (changed || sourceChanged || redrawSettings)) {
            showSettings();
        } else if (screen == Screen.GALLERY && changed) {
            rememberScroll();
            showGallery();
        } else if (changed) {
            for (Runnable recolor : themeBindings) recolor.run();
        }
    }

    private void applyPalette(ThemeSync.Palette palette) {
        activeTheme = palette;
        BG = palette.color("background");
        PANEL = palette.color("surface");
        INK = palette.color("text");
        ACCENT = palette.color("accent");
        TOOLBAR = palette.color("toolbarColor");
        FOLDER = palette.color("folderColor");
        FILE_COLOR = palette.color("fileColor");
        MUTED = Appearance.blend(INK, PANEL, .42f);
        BORDER = Appearance.blend(INK, PANEL, .80f);
        ON_ACCENT = Color.luminance(ACCENT) > .18f ? Color.BLACK : Color.WHITE;
        setTheme(palette.dark ? R.style.AppTheme : R.style.AppThemeLight);
    }

    private void tintSystemBars() {
        getWindow().setStatusBarColor(PANEL);
        getWindow().setNavigationBarColor(BG);
        View decor = getWindow().getDecorView();
        int flags = decor.getSystemUiVisibility() & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (Color.luminance(PANEL) > .5f) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Color.luminance(BG) > .5f) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility(flags);
    }

    private void bindTheme(Runnable update) {
        themeBindings.add(update);
        update.run();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        rememberScroll();
        out.putInt("filter", filter);
        out.putInt("scroll", scrollIndex);
        out.putInt("offset", scrollOffset);
        out.putString("anchor", scrollAnchor);
        out.putString("search", search);
        ArrayList<Bundle> entries = new ArrayList<>();
        for (Folder folder : trail) entries.add(folder.save());
        out.putParcelableArrayList("folders", entries);
        out.putBoolean("pickingWallpaper", pickingWallpaper);
        out.putBoolean("externalView", externalView);
        out.putBoolean("settings", screen == Screen.SETTINGS);
        out.putString("currentFolder", currentFolder);
        if (deleteTarget != null) {
            out.putParcelable("deleteOriginal", deleteOriginal);
            out.putParcelable("deleteTarget", deleteTarget);
            out.putString("deleteName", deleteName);
        }
        if (pendingExport != null) out.putString("export", pendingExport.getName());
        if (current != null) {
            out.putParcelable("current", current.uri);
            out.putString("name", current.name);
            out.putString("mime", current.mime);
            out.putBoolean("video", current.video);
            out.putBoolean("indexed", current.indexed);
            out.putBoolean("wallpaper", screen == Screen.WALLPAPER);
            out.putBoolean("wallpaperDirect", wallpaperDirect);
            out.putInt("position", video == null ? videoPosition : video.getCurrentPosition());
        }
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (feedView != null) {
            rememberScroll();
            showGallery();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        accept(intent);
    }

    private void accept(Intent intent) {
        String action = intent.getAction();
        Uri uri = intent.getData();
        if (Intent.ACTION_SET_WALLPAPER.equals(action)) {
            pickingWallpaper = true;
            showGallery();
            return;
        }
        if ((Intent.ACTION_VIEW.equals(action) || Intent.ACTION_ATTACH_DATA.equals(action))
                && readableUri(uri)) {
            externalView = true;
            index = -1;
            videoPosition = 0;
            wallpaperDirect = Intent.ACTION_ATTACH_DATA.equals(action);
            openDocument(uri, intent.getType(), wallpaperDirect);
            return;
        }
        showGallery();
    }

    private boolean readableUri(Uri uri) {
        if (uri == null) return false;
        if ("content".equals(uri.getScheme())) return true;
        if (!"file".equals(uri.getScheme()) || uri.getPath() == null) return false;
        try {
            String path = new File(uri.getPath()).getCanonicalPath();
            return path.startsWith("/storage/") || path.startsWith("/mnt/media_rw/");
        } catch (IOException ex) {
            return false;
        }
    }

    private void openDocument(Uri uri, String suppliedType, boolean wallpaper) {
        screen = wallpaper ? Screen.WALLPAPER : Screen.VIEWER;
        int token = begin();
        header("Opening file", this::showGallery);
        status("Reading file…", true);
        visibleLoad = work.submit(() -> {
            String mime = suppliedType;
            String name = uri.getLastPathSegment();
            try {
                String offered = getContentResolver().getType(uri);
                if (offered != null && (mime == null || (!mime.startsWith("video/") && !mime.startsWith("image/"))))
                    mime = offered;
                try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                        null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
                }
            } catch (RuntimeException ignored) { }
            Media media = new Media(uri, name, mime, Media.isVideo(name, mime), 0, false);
            Location origin = wallpaper ? null : library.companionLocation(media);
            publish(token, () -> {
                current = media;
                currentFolder = origin == null ? null : GalleryLibrary.displayPath(origin.trail);
                if (origin != null) setOrigin(origin);
                if (wallpaper) showWallpaper();
                else showViewer();
            });
        });
    }

    private void setOrigin(Location origin) {
        trail.clear();
        trail.addAll(origin.trail);
        backHistory.clear();
        forwardHistory.clear();
        filter = 0;
        search = "";
        items.clear();
        items.addAll(origin.media);
        items.sort(this::compareMedia);
        Media selected = origin.media.get(origin.index);
        index = items.indexOf(selected);
        scrollAnchor = "file:" + selected.uri;
        scrollIndex = scrollOffset = 0;
    }

    private int compareMedia(Media left, Media right) {
        if (sort < 2) {
            int result = sort == 0 ? Long.compare(right.date, left.date) : Long.compare(left.date, right.date);
            if (result != 0) return result;
        }
        int name = String.CASE_INSENSITIVE_ORDER.compare(left.name, right.name);
        return sort == 3 ? -name : name;
    }

    private void visit(ArrayList<Folder> path) {
        Folder before = trail.isEmpty() ? null : trail.get(trail.size() - 1);
        Folder after = path.isEmpty() ? null : path.get(path.size() - 1);
        if (before == after || (before != null && after != null && Objects.equals(before.volume, after.volume)
                && Objects.equals(before.path, after.path) && Objects.equals(before.tree, after.tree)
                && Objects.equals(before.id, after.id))) return;
        rememberScroll();
        backHistory.push(currentPlace());
        forwardHistory.clear();
        trail.clear();
        trail.addAll(path);
        resetGalleryPosition();
    }

    private Place currentPlace() {
        return new Place(new ArrayList<>(trail), scrollAnchor, scrollIndex, scrollOffset);
    }

    private void moveHistory(ArrayDeque<Place> source, ArrayDeque<Place> destination) {
        if (source.isEmpty()) return;
        rememberScroll();
        destination.push(currentPlace());
        Place target = source.pop();
        trail.clear();
        trail.addAll(target.trail);
        scrollAnchor = target.anchor;
        scrollIndex = target.row;
        scrollOffset = target.offset;
        showGallery();
    }

    private void openParent() {
        if (!trail.isEmpty()) openAncestor(trail.size() - 1);
    }

    private void openAncestor(int depth) {
        visit(new ArrayList<>(trail.subList(0, depth)));
    }

    private void resetGalleryPosition() {
        scrollAnchor = null;
        scrollIndex = scrollOffset = 0;
        showGallery();
    }

    private static final class Place {
        final ArrayList<Folder> trail;
        final String anchor;
        final int row, offset;

        Place(ArrayList<Folder> trail, String anchor, int row, int offset) {
            this.trail = trail;
            this.anchor = anchor;
            this.row = row;
            this.offset = offset;
        }
    }

    private int begin() {
        generation++;
        if (visibleLoad != null) { visibleLoad.cancel(true); visibleLoad = null; }
        cancelFolderLoad();
        releasePlayback();
        feedView = null;
        themeBindings.clear();
        settingsScroll = null;
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        bindTheme(() -> root.setBackgroundColor(BG));
        setContentView(root);
        return generation;
    }

    private void publish(int token, Runnable update) {
        runOnUiThread(() -> { if (!destroyed && token == generation) update.run(); });
    }

    private void showGallery() {
        externalView = false;
        current = null;
        currentFolder = null;
        index = -1;
        wallpaperDirect = false;
        editor = null;
        screen = Screen.GALLERY;
        begin();
        feed = new Feed();
        boolean compact = getResources().getConfiguration().screenHeightDp < 420;
        LinearLayout chrome = new LinearLayout(this);
        chrome.setOrientation(LinearLayout.VERTICAL);
        chrome.setBackgroundColor(PANEL);
        root.addView(chrome);

        LinearLayout top = row();
        top.setPadding(dp(16), 0, dp(4), 0);
        TextView title = label(pickingWallpaper ? "Choose wallpaper" : "SimpleGallery", 21, INK);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(title, new LinearLayout.LayoutParams(0, dp(compact ? 48 : 56), 1));
        addIcon(top, "⌕", "Search gallery", this::searchGallery);
        addIcon(top, "↻", "Refresh gallery", this::reloadFromForeground);
        addIcon(top, "⚙", "Settings", this::showSettings);
        chrome.addView(top);

        LinearLayout tabs = row();
        tabs.setPadding(dp(8), 0, dp(8), 0);
        if (pickingWallpaper) {
            tabs.addView(tab("Gallery", false, () -> { pickingWallpaper = false; showGallery(); }));
            tabs.addView(tab("Wallpaper", true, () -> { }));
        } else {
            String[] labels = {"All", "Photos", "Videos"};
            for (int i = 0; i < labels.length; i++) {
                final int selected = i;
                tabs.addView(tab(labels[i], i == filter, () -> {
                    if (filter == selected) return;
                    filter = selected;
                    resetGalleryPosition();
                }));
            }
        }
        if (compact) {
            tabs.addView(actionLabel("Sort", this::chooseSort), new LinearLayout.LayoutParams(-2, dp(40)));
            if (!search.isEmpty()) tabs.addView(actionLabel("Clear search", () -> setSearch("")),
                    new LinearLayout.LayoutParams(-2, dp(40)));
        }
        HorizontalScrollView tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.addView(tabs);
        chrome.addView(tabScroll, new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout address = row();
        setNavigationEnabled(addIcon(address, "←", "Back", () -> moveHistory(backHistory, forwardHistory)),
                !backHistory.isEmpty());
        setNavigationEnabled(addIcon(address, "→", "Forward", () -> moveHistory(forwardHistory, backHistory)),
                !forwardHistory.isEmpty());
        setNavigationEnabled(addIcon(address, "↑", "Parent folder", this::openParent), !trail.isEmpty());
        setNavigationEnabled(addIcon(address, "⌂", "All folders", () -> visit(new ArrayList<>())), !trail.isEmpty());
        TextView pathLabel = label(trail.isEmpty() ? "All folders" : GalleryLibrary.displayPath(trail), 12, MUTED);
        pathLabel.setSingleLine(true);
        pathLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        pathLabel.setPadding(dp(8), 0, dp(12), 0);
        pathLabel.setContentDescription("Gallery location. " + pathLabel.getText() + ". Jump to a folder section.");
        pathLabel.setOnClickListener(v -> jumpToFolder());
        address.addView(pathLabel, new LinearLayout.LayoutParams(0, dp(48), 1));
        chrome.addView(address);

        if (!compact && !trail.isEmpty()) {
            HorizontalScrollView scroll = new HorizontalScrollView(this);
            scroll.setHorizontalScrollBarEnabled(false);
            LinearLayout crumbs = row();
            crumbs.setPadding(dp(8), 0, dp(8), 0);
            addCrumb(crumbs, "All folders", 0);
            for (int i = 0; i < trail.size(); i++) addCrumb(crumbs, trail.get(i).label, i + 1);
            scroll.addView(crumbs);
            chrome.addView(scroll, new LinearLayout.LayoutParams(-1, dp(36)));
            scroll.post(() -> scroll.fullScroll(View.FOCUS_RIGHT));
        }

        LinearLayout controls = row();
        controls.setPadding(dp(8), 0, dp(8), 0);
        TextView sortControl = label("↕  Sort", 13, INK);
        sortControl.setGravity(Gravity.CENTER);
        sortControl.setTypeface(null, Typeface.BOLD);
        sortControl.setOnClickListener(v -> chooseSort());
        if (!compact) controls.addView(sortControl, new LinearLayout.LayoutParams(dp(80), dp(44)));
        if (!compact && !search.isEmpty()) {
            TextView clear = label("×  " + search, 13, ACCENT);
            clear.setSingleLine(true);
            clear.setEllipsize(TextUtils.TruncateAt.END);
            clear.setOnClickListener(v -> setSearch(""));
            clear.setContentDescription("Clear search: " + search);
            controls.addView(clear, new LinearLayout.LayoutParams(0, dp(44), 1));
        } else {
            controls.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        }
        if (!hasFullPermission()) {
            TextView access = actionLabel(hasSelectedPermission() ? "Manage access" : "Allow media access", this::requestGallery);
            controls.addView(access, new LinearLayout.LayoutParams(-2, dp(44)));
        }
        if (!compact || !hasFullPermission()) chrome.addView(controls);

        FrameLayout collection = new FrameLayout(this);
        feedView = new ListView(this);
        feedView.setDivider(null);
        feedView.setClipToPadding(false);
        feedView.setItemsCanFocus(true);
        feedView.setPadding(dp(8), dp(5), dp(8), dp(12));
        feedView.setSelector(android.R.color.transparent);
        adapter = new GalleryAdapter();
        feedView.setAdapter(adapter);
        collection.addView(feedView, new FrameLayout.LayoutParams(-1, -1));
        empty = label("Loading media…", 15, MUTED);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), 0, dp(24), 0);
        collection.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        feedView.setEmptyView(empty);
        root.addView(collection, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout actions = row();
        actions.setBackgroundColor(PANEL);
        actions.addView(actionLabel("Open", () -> showOpenChoices(pickingWallpaper)),
                new LinearLayout.LayoutParams(0, dp(48), 1));
        if (!pickingWallpaper) actions.addView(actionLabel("Wallpaper", () -> {
            rememberScroll();
            pickingWallpaper = true;
            showGallery();
        }), new LinearLayout.LayoutParams(0, dp(48), 1));
        actions.addView(actionLabel("Add folder access", this::chooseFolder),
                new LinearLayout.LayoutParams(0, dp(48), 1.35f));
        root.addView(actions);
        count = label("", 12, MUTED);
        count.setPadding(dp(14), 0, dp(14), 0);
        count.setBackgroundColor(PANEL);
        root.addView(count, new LinearLayout.LayoutParams(-1, dp(compact ? 24 : 32)));
        reload();
    }

    private TextView addIcon(LinearLayout parent, String glyph, String description, Runnable action) {
        TextView icon = label(glyph, 23, TOOLBAR);
        if (screen != Screen.GALLERY && screen != Screen.SETTINGS) bindTheme(() -> icon.setTextColor(TOOLBAR));
        icon.setTypeface(null, Typeface.BOLD);
        icon.setGravity(Gravity.CENTER);
        icon.setContentDescription(description);
        icon.setOnClickListener(v -> action.run());
        parent.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return icon;
    }

    private void setNavigationEnabled(TextView view, boolean enabled) {
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : .3f);
    }

    private TextView actionLabel(String text, Runnable action) {
        TextView view = label(text, 13, TOOLBAR);
        view.setTypeface(null, Typeface.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(10), 0, dp(10), 0);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private TextView tab(String text, boolean selected, Runnable action) {
        TextView view = label(text, 13, INK);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), 0, dp(12), 0);
        if (selected) view.setTypeface(null, Typeface.BOLD);
        view.setBackground(background(selected ? BG : PANEL, 5, selected ? ACCENT : BORDER));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(40));
        params.setMargins(dp(3), dp(4), dp(3), dp(4));
        view.setLayoutParams(params);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private void addCrumb(LinearLayout crumbs, String name, int depth) {
        TextView view = actionLabel(name + (depth == trail.size() ? "" : "  ›"), () -> openAncestor(depth));
        crumbs.addView(view, new LinearLayout.LayoutParams(-2, dp(36)));
    }

    private void chooseSort() {
        new AlertDialog.Builder(this).setTitle("Sort within folders")
                .setSingleChoiceItems(new String[]{"Newest first", "Oldest first", "Name A–Z", "Name Z–A"}, sort,
                        (dialog, chosen) -> {
                            dialog.dismiss();
                            rememberScroll();
                            sort = chosen;
                            getPreferences(MODE_PRIVATE).edit().putInt("sort", sort).apply();
                            refreshFeed();
                        }).setNegativeButton("Cancel", null).show();
    }

    private void searchGallery() {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setHint("File name or folder path");
        input.setText(search);
        input.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this).setTitle("Search gallery").setView(input)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Clear", (d, w) -> setSearch(""))
                .setPositiveButton("Search", (d, w) -> setSearch(input.getText().toString().trim())).show();
    }

    private void setSearch(String value) {
        if (search.equals(value)) return;
        search = value;
        resetGalleryPosition();
    }

    private void showSettings() {
        int position = settingsScroll == null ? 0 : settingsScroll.getScrollY();
        rememberScroll();
        screen = Screen.SETTINGS;
        begin();
        header("Settings", this::showGallery);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        settingsScroll = scroll;
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(8), dp(12), dp(12));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        android.widget.Switch sync = new android.widget.Switch(this);
        sync.setText("Follow SimpleFiles theme");
        sync.setTextColor(INK);
        sync.setPadding(dp(14), 0, dp(14), 0);
        sync.setChecked(syncEnabled());
        content.addView(sync, new LinearLayout.LayoutParams(-1, dp(54)));
        TextView status = label(followingTheme ? "Using SimpleFiles’ appearance." :
                waitingForTheme ? "Looking for SimpleFiles…" :
                syncEnabled() ? "SimpleFiles theme unavailable. Gallery is using its own colors." :
                        "Gallery uses its own colors.", 13, MUTED);
        status.setPadding(dp(14), 0, dp(14), dp(10));
        content.addView(status, new LinearLayout.LayoutParams(-1, -2));
        sync.setOnCheckedChangeListener((view, enabled) -> {
            getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("follow_simplefiles", enabled).apply();
            refreshTheme(true);
        });

        content.addView(settingsAction("Manage folder access", this::manageFolders));
        content.addView(settingsAction("Photos and videos", this::requestGallery));
        content.addView(settingsAction(hasFileWriteAccess() ? "Files access · Allowed" : "Files access",
                this::requestFilesAccess));
        if (Build.VERSION.SDK_INT >= 33) {
            content.addView(settingsAction(allowed(Manifest.permission.READ_MEDIA_AUDIO)
                    ? "Music and audio · Allowed" : "Music and audio", this::requestAudioAccess));
        }
        if (!followingTheme) content.addView(new ThemeControls(this, new Appearance(this), () -> refreshTheme(true)));
        TextView credit = label("Developed by ZoeyKL", 14, MUTED);
        credit.setGravity(Gravity.CENTER);
        credit.setBackgroundColor(PANEL);
        root.addView(credit, new LinearLayout.LayoutParams(-1, dp(48)));
        if (position > 0) scroll.post(() -> scroll.scrollTo(0, position));
    }

    private TextView settingsAction(String text, Runnable action) {
        TextView item = label(text, 16, INK);
        item.setPadding(dp(14), 0, dp(14), 0);
        item.setBackground(background(PANEL, 5, BORDER));
        LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(-1, dp(54));
        margin.topMargin = dp(6);
        item.setLayoutParams(margin);
        item.setOnClickListener(v -> action.run());
        return item;
    }

    private void manageFolders() {
        int token = generation;
        work.submit(() -> {
            ArrayList<Folder> pinned = library.pinnedFolders();
            publish(token, () -> {
                if (pinned.isEmpty()) { tell("No folders have been added."); return; }
                String[] labels = new String[pinned.size()];
                for (int i = 0; i < pinned.size(); i++) labels[i] = pinned.get(i).label;
                new AlertDialog.Builder(this).setTitle("Remove folder access")
                        .setItems(labels, (d, i) -> {
                            removeFolder(pinned.get(i));
                            for (Folder active : trail) {
                                if (pinned.get(i).tree.equals(active.tree)) {
                                    trail.clear();
                                    backHistory.clear();
                                    forwardHistory.clear();
                                    scrollAnchor = null;
                                    scrollIndex = scrollOffset = 0;
                                    break;
                                }
                            }
                            showSettings();
                        }).setNegativeButton("Cancel", null).show();
            });
        });
    }

    private void jumpToFolder() {
        ArrayList<Section> sections = new ArrayList<>(adapter.visibleSections);
        if (sections.isEmpty()) { tell("There are no folder sections to jump to."); return; }
        String[] names = new String[sections.size()];
        for (int i = 0; i < sections.size(); i++) names[i] = sections.get(i).path();
        new AlertDialog.Builder(this).setTitle("Jump to section").setItems(names, (dialog, position) -> {
            scrollAnchor = "section:" + sections.get(position).key;
            scrollOffset = 0;
            restoreScroll();
        }).setNegativeButton("Cancel", null).show();
    }

    private int columnCount() {
        int width = getResources().getConfiguration().screenWidthDp;
        return Math.max(2, Math.min(6, width / 115));
    }

    private void rememberScroll() {
        if (feedView == null || feedView.getChildCount() == 0 || adapter == null) return;
        int row = feedView.getFirstVisiblePosition();
        if (row < 0 || row >= adapter.getCount()) return;
        scrollIndex = row;
        scrollAnchor = adapter.getItem(row).anchor();
        scrollOffset = feedView.getChildAt(0).getTop() - feedView.getPaddingTop();
    }

    private void restoreScroll() {
        if (adapter == null || adapter.getCount() == 0) return;
        int row = adapter.findAnchor(scrollAnchor);
        if (row < 0) row = Math.min(scrollIndex, adapter.getCount() - 1);
        feedView.setSelectionFromTop(row, scrollOffset);
    }

    private void refreshFeed() {
        adapter.rebuild();
        restoreScroll();
        count.setText(adapter.mediaCount + (adapter.mediaCount == 1 ? " item" : " items"));
        if (!search.isEmpty()) empty.setText("No files match this search.");
        else if (feed.folderUnavailable) empty.setText("This folder is unavailable.");
        else if (!trail.isEmpty()) empty.setText("No matching media under this folder.");
        else if (!hasFullPermission() && !hasSelectedPermission())
            empty.setText("Allow media access or add a folder to see its thumbnails.");
        else empty.setText("No matching media.");
    }

    private void reloadFromForeground() {
        if (screen != Screen.GALLERY || feedView == null || destroyed) return;
        handler.removeCallbacks(refresh);
        rememberScroll();
        // Do not leave the old feed visible during the fresh scan.
        feed = new Feed();
        adapter.rebuild();
        empty.setText("Loading media…");
        count.setText("");
        invalidateThumbnails();
        reload();
    }

    private void invalidateThumbnails() {
        thumbnailEpoch++;
        cache.evictAll();
    }

    private void reload() {
        if (screen != Screen.GALLERY || feedView == null || destroyed) return;
        rememberScroll();
        int query = ++queryGeneration;
        int show = pickingWallpaper ? 1 : filter;
        ArrayList<Folder> location = new ArrayList<>(trail);
        cancelFolderLoad();
        folderLoad = scans.submit(() -> {
            Feed loaded = library.feed(location, show);
            if (Thread.currentThread().isInterrupted()) return;
            runOnUiThread(() -> {
                if (destroyed || query != queryGeneration || feedView == null) return;
                feed = loaded;
                invalidateThumbnails();
                refreshFeed();
            });
        });
    }

    private void cancelFolderLoad() {
        if (folderLoad != null) {
            folderLoad.cancel(true);
            folderLoad = null;
        }
    }

    private void showOpenChoices(boolean wallpaper) {
        ComponentName companion = SimpleFilesLink.findPicker(this);
        if (companion == null) {
            pick(wallpaper, null);
            return;
        }
        String[] choices = {"Open with SimpleFiles", "Android file picker", "Launch SimpleFiles"};
        new AlertDialog.Builder(this).setTitle("Open").setItems(choices, (dialog, choice) -> {
            if (choice == 2) {
                Intent launch = getPackageManager().getLaunchIntentForPackage(companion.getPackageName());
                try {
                    if (launch != null) startActivity(launch);
                    else tell("SimpleFiles could not be launched.");
                } catch (RuntimeException ex) { tell("SimpleFiles could not be launched."); }
            } else {
                pick(wallpaper, choice == 0 ? companion : null);
            }
        }).show();
    }

    private void pick(boolean wallpaper, ComponentName picker) {
        Intent intent = SimpleFilesLink.pickerIntent();
        if (picker != null) intent.setComponent(picker);
        try { startActivityForResult(intent, wallpaper ? PICK_WALLPAPER : PICK); }
        catch (RuntimeException ex) {
            if (picker != null) pick(wallpaper, null);
            else tell("This device has no document picker.");
        }
    }

    private void chooseFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(intent, PICK_FOLDER); }
        catch (RuntimeException ex) { tell("This device has no folder picker."); }
    }

    private void addFolder(Intent data) {
        Uri tree = data.getData();
        if (tree == null || !DocumentsContract.isTreeUri(tree)) {
            tell("The picker did not return a folder.");
            return;
        }
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | (data.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            getContentResolver().takePersistableUriPermission(tree, flags);
        } catch (RuntimeException ex) {
            try { getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (RuntimeException ignored) { tell("Android did not grant access to the folder."); return; }
        }
        int token = generation;
        work.submit(() -> {
            Folder folder = library.rootForTree(tree);
            publish(token, () -> {
                if (folder != null) {
                    ArrayList<Folder> path = new ArrayList<>();
                    path.add(folder);
                    if (trail.size() == 1 && tree.equals(trail.get(0).tree)) reload();
                    else visit(path);
                } else {
                    tell("The folder provider did not return a usable folder.");
                    reload();
                }
            });
        });
    }

    private void removeFolder(Folder folder) {
        try {
            for (android.content.UriPermission grant : getContentResolver().getPersistedUriPermissions()) {
                if (!folder.tree.equals(grant.getUri())) continue;
                int flags = (grant.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                        | (grant.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
                if (flags != 0) getContentResolver().releasePersistableUriPermission(folder.tree, flags);
                break;
            }
        } catch (SecurityException ignored) { }
    }

    private boolean allowed(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasFullPermission() {
        if (Build.VERSION.SDK_INT < 33) return allowed(Manifest.permission.READ_EXTERNAL_STORAGE);
        return allowed(Manifest.permission.READ_MEDIA_IMAGES)
                && (pickingWallpaper || allowed(Manifest.permission.READ_MEDIA_VIDEO));
    }

    private boolean hasSelectedPermission() {
        return Build.VERSION.SDK_INT >= 34 && allowed(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
    }

    private void requestGallery() {
        if (Build.VERSION.SDK_INT >= 34)
            requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED}, PERMISSION);
        else if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO}, PERMISSION);
        else requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, PERMISSION);
    }

    private boolean hasFileWriteAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return (Build.VERSION.SDK_INT < 29 || Environment.isExternalStorageLegacy())
                && allowed(Manifest.permission.WRITE_EXTERNAL_STORAGE);
    }

    private void requestFilesAccess() {
        if (Build.VERSION.SDK_INT < 30) {
            if (!allowed(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, FILES_ACCESS);
            } else openPermissionSettings();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Files access")
                .setMessage("Allow access to manage shared files. SimpleGallery can then delete local files after its own confirmation.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open system settings", (dialog, which) -> {
                    try {
                        startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.fromParts("package", getPackageName(), null)), FILES_ACCESS);
                    } catch (RuntimeException ex) {
                        try {
                            startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                                    FILES_ACCESS);
                        } catch (RuntimeException unavailable) { tell("Files access settings are unavailable."); }
                    }
                }).show();
    }

    private void requestAudioAccess() {
        if (allowed(Manifest.permission.READ_MEDIA_AUDIO)) openPermissionSettings();
        else requestPermissions(new String[]{Manifest.permission.READ_MEDIA_AUDIO}, AUDIO_ACCESS);
    }

    private void openPermissionSettings() {
        try {
            startActivityForResult(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)), FILES_ACCESS);
        } catch (RuntimeException ex) { tell("App permission settings are unavailable."); }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == PERMISSION && screen == Screen.GALLERY) showGallery();
        else if ((code == PERMISSION || code == FILES_ACCESS || code == AUDIO_ACCESS)
                && screen == Screen.SETTINGS) showSettings();
        else if (code == DELETE_PERMISSION) {
            if ((grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED)
                    || (Build.VERSION.SDK_INT == 29 && MediaActions.isMediaUri(deleteTarget))) {
                performDelete(true);
            } else clearDelete();
        }
    }

    private void showViewer() {
        if (current == null) { showGallery(); return; }
        screen = Screen.VIEWER;
        editor = null;
        int token = begin();
        Media media = current;
        header(media.name, this::showGallery);
        if (externalView) {
            TextView foldersButton = root.findViewWithTag("headerBack");
            foldersButton.setContentDescription("Open gallery folder");
        }
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        if (media.video) showVideo(stage, media);
        else showImage(stage, media, token);
        if (index >= 0 && items.size() > 1) {
            LinearLayout navigation = row();
            bindTheme(() -> navigation.setBackgroundColor(PANEL));
            TextView previous = addIcon(navigation, "←", "Previous file", () -> go(-1));
            setNavigationEnabled(previous, index > 0);
            TextView order = label((index + 1) + " / " + items.size(), 12, MUTED);
            bindTheme(() -> order.setTextColor(MUTED));
            order.setGravity(Gravity.CENTER);
            navigation.addView(order, new LinearLayout.LayoutParams(0, dp(48), 1));
            TextView next = addIcon(navigation, "→", "Next file", () -> go(1));
            setNavigationEnabled(next, index + 1 < items.size());
            root.addView(navigation);
        }
        LinearLayout actions = commandRow();
        if (!media.video) {
            addCommand(actions, Shape.PENCIL, "Edit", this::showEditor, false);
            addCommand(actions, Shape.WALLPAPER, "Wallpaper", () -> {
                wallpaperDirect = false;
                showWallpaper();
            }, false);
        }
        addCommand(actions, Shape.SHARE, "Share", () -> share(media), false);
        addCommand(actions, Shape.DETAILS, "Details", () -> showDetails(media, currentFolder), false);
        addCommand(actions, Shape.DELETE, "Delete", () -> delete(media), false);
    }

    private void go(int direction) {
        int position = index + direction;
        if (index < 0 || position < 0 || position >= items.size()) return;
        index = position;
        current = items.get(index);
        videoPosition = 0;
        showViewer();
    }

    private void showImage(FrameLayout stage, Media media, int token) {
        ZoomImage preview = new ZoomImage(this, () -> go(-1), () -> go(1));
        stage.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        View loading = stageStatus(stage, "Opening image…", true);
        visibleLoad = work.submit(() -> {
            try {
                Drawable drawable = StillImages.animated(getContentResolver(), media.uri, 3000);
                Movie gif = null;
                if (drawable == null && Build.VERSION.SDK_INT < 28 && media.gif()) {
                    try (InputStream input = getContentResolver().openInputStream(media.uri)) {
                        if (input != null) {
                            BufferedInputStream stream = new BufferedInputStream(input);
                            BitmapFactoryBounds bounds = BitmapFactoryBounds.read(stream);
                            if (bounds.smallGif()) gif = Movie.decodeStream(stream);
                        }
                    } catch (IOException | RuntimeException ignored) { }
                }
                if (gif == null && drawable == null) drawable = new BitmapDrawable(getResources(),
                        StillImages.read(getContentResolver(), media.uri, 3000));
                Drawable image = drawable;
                Movie animation = gif;
                publish(token, () -> { stage.removeView(loading); preview.show(image, animation); });
            } catch (IOException | RuntimeException | OutOfMemoryError ex) {
                publish(token, () -> {
                    stage.removeView(loading);
                    stageStatus(stage, "This image could not be opened.", false);
                });
            }
        });
    }

    private void showVideo(FrameLayout stage, Media media) {
        video = new VideoView(this);
        VideoView playback = video;
        stage.addView(playback, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        View loading = stageStatus(stage, "Opening video…", true);
        controller = new MediaController(this);
        playback.setMediaController(controller);
        playback.setOnPreparedListener(player -> {
            stage.removeView(loading);
            if (videoPosition > 0) playback.seekTo(videoPosition);
            if (foreground) playback.start();
            if (foreground && controller != null) controller.show(2500);
        });
        playback.setOnCompletionListener(player -> { if (controller != null) controller.show(0); });
        playback.setOnErrorListener((player, what, extra) -> {
            stage.removeView(loading);
            stageStatus(stage, "This device could not play the video. Its container or codec may be unsupported.", false);
            return true;
        });
        playback.setVideoURI(media.uri);
    }

    private void releasePlayback() {
        if (controller != null) { controller.hide(); controller = null; }
        if (video != null) { video.stopPlayback(); video = null; }
    }

    private void itemMenu(Media media, String folder) {
        new AlertDialog.Builder(this).setTitle(media.name)
                .setItems(new String[]{"Share", "Details", "Delete"}, (dialog, which) -> {
                    if (which == 0) share(media);
                    else if (which == 1) showDetails(media, folder);
                    else delete(media);
                }).setNegativeButton("Close", null).show();
    }

    private void showDetails(Media media, String folder) {
        int token = generation;
        work.submit(() -> {
            String details = MediaActions.details(this, media, folder);
            publish(token, () -> new AlertDialog.Builder(this).setTitle(media.name).setMessage(details)
                    .setPositiveButton("Close", null).show());
        });
    }

    private void share(Media media) {
        if ("content".equals(media.uri.getScheme())) {
            try { launchShare(media, media.uri); return; }
            catch (SecurityException ignored) { }
            catch (RuntimeException ex) { tell("There is no available share target."); return; }
        }
        int token = generation;
        work.submit(() -> {
            try {
                Uri outgoing = GalleryShareProvider.stage(this, media);
                publish(token, () -> {
                    try { launchShare(media, outgoing); }
                    catch (RuntimeException ex) { tell("There is no available share target."); }
                });
            } catch (IOException | RuntimeException ex) {
                publish(token, () -> tell("This file could not be prepared for sharing."));
            }
        });
    }

    private void launchShare(Media media, Uri uri) {
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType(MediaActions.mime(media));
        share.putExtra(Intent.EXTRA_STREAM, uri);
        share.setClipData(ClipData.newRawUri(media.name, uri));
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(share, "Share file"));
    }

    private void delete(Media media) {
        if (deleteOriginal != null) return;
        deleteOriginal = media.uri;
        deleteName = media.name;
        int token = generation;
        work.submit(() -> {
            boolean document = DocumentsContract.isDocumentUri(this, media.uri);
            boolean writableDocument = document && canDeleteDocument(media.uri);
            Uri indexed = writableDocument ? null : library.indexedUriFor(media);
            runOnUiThread(() -> {
                if (destroyed || !media.uri.equals(deleteOriginal)) return;
                if (generation != token) { clearDelete(); return; }
                if (indexed != null) {
                    deleteTarget = indexed;
                    if (Build.VERSION.SDK_INT >= 30 && !hasFileWriteAccess()) {
                        requestIndexedDelete(indexed);
                        return;
                    }
                } else if (document || (Build.VERSION.SDK_INT <= 29 || hasFileWriteAccess())
                        && "file".equals(media.uri.getScheme()) && readableUri(media.uri)) {
                    deleteTarget = media.uri;
                } else {
                    deleteFailed();
                    return;
                }
                AlertDialog confirm = new AlertDialog.Builder(this)
                        .setTitle("Delete file?").setMessage(deleteName)
                        .setNegativeButton("Cancel", (dialog, which) -> clearDelete())
                        .setPositiveButton("Delete", (dialog, which) -> {
                            if (Build.VERSION.SDK_INT <= 29 && (MediaActions.isMediaUri(deleteTarget)
                                    || "file".equals(deleteTarget.getScheme()))
                                    && !allowed(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, DELETE_PERMISSION);
                            } else {
                                performDelete(true);
                            }
                        }).create();
                confirm.setOnCancelListener(dialog -> clearDelete());
                confirm.show();
            });
        });
    }

    private boolean canDeleteDocument(Uri uri) {
        if (checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                != PackageManager.PERMISSION_GRANTED) return false;
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{DocumentsContract.Document.COLUMN_FLAGS}, null, null, null)) {
            return cursor != null && cursor.moveToFirst()
                    && (cursor.getInt(0) & DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0;
        } catch (RuntimeException ex) { return false; }
    }

    private void requestIndexedDelete(Uri indexed) {
        try {
            android.app.PendingIntent approval = MediaStore.createDeleteRequest(getContentResolver(),
                    java.util.Collections.singletonList(indexed));
            askAndroidToDelete(approval, DELETE_SYSTEM);
        } catch (RuntimeException ex) { deleteFailed(); }
    }

    private void askAndroidToDelete(android.app.PendingIntent approval, int request) {
        try { startIntentSenderForResult(approval.getIntentSender(), request, null, 0, 0, 0); }
        catch (android.content.IntentSender.SendIntentException | RuntimeException ex) { deleteFailed(); }
    }

    private void performDelete(boolean mayAsk) {
        Uri target = deleteTarget;
        if (target == null) return;
        work.submit(() -> {
            try {
                boolean deleted;
                if ("file".equals(target.getScheme())) {
                    deleted = deleteLocalFile(target);
                } else if (MediaActions.isMediaUri(target)) {
                    deleted = deleteIndexedFile(target);
                } else {
                    deleted = DocumentsContract.deleteDocument(getContentResolver(), target);
                }
                runOnUiThread(() -> {
                    if (!destroyed && target.equals(deleteTarget)) {
                        if (deleted) deleteFinished();
                        else if (mayAsk && Build.VERSION.SDK_INT >= 30 && MediaActions.isMediaUri(target))
                            requestIndexedDelete(target);
                        else deleteFailed();
                    }
                });
            } catch (IOException | RuntimeException ex) {
                runOnUiThread(() -> {
                    if (destroyed || !target.equals(deleteTarget)) return;
                    android.app.PendingIntent approval = mayAsk && Build.VERSION.SDK_INT == 29
                            ? DeleteApi29.approval(ex) : null;
                    if (approval != null) askAndroidToDelete(approval, DELETE_RETRY);
                    else if (mayAsk && Build.VERSION.SDK_INT >= 30 && MediaActions.isMediaUri(target))
                        requestIndexedDelete(target);
                    else deleteFailed();
                });
            }
        });
    }

    private boolean deleteIndexedFile(Uri target) throws IOException {
        try {
            if (getContentResolver().delete(target, null, null) > 0) return true;
        } catch (SecurityException denied) {
            if (!hasFileWriteAccess() || !deleteIndexedPath(target)) throw denied;
            return true;
        }
        return hasFileWriteAccess() && deleteIndexedPath(target);
    }

    private boolean deleteIndexedPath(Uri target) throws IOException {
        String path;
        try (Cursor cursor = getContentResolver().query(target, new String[]{MediaStore.MediaColumns.DATA},
                null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) return false;
            path = cursor.getString(0);
        }
        return path != null && deleteLocalFile(Uri.fromFile(new File(path)));
    }

    private boolean deleteLocalFile(Uri uri) {
        if (!hasFileWriteAccess() || !readableUri(uri)) return false;
        File file = new File(uri.getPath()).getAbsoluteFile();
        if (!file.isFile() || !file.delete()) return false;
        if (Build.VERSION.SDK_INT <= 29) {
            android.media.MediaScannerConnection.scanFile(this, new String[]{file.getPath()}, null, null);
        }
        return true;
    }

    private static final class DeleteApi29 {
        static android.app.PendingIntent approval(Exception error) {
            if (!(error instanceof android.app.RecoverableSecurityException)) return null;
            return ((android.app.RecoverableSecurityException) error).getUserAction().getActionIntent();
        }
    }

    private void deleteFinished() {
        Uri original = deleteOriginal, target = deleteTarget;
        clearDelete();
        tell("File deleted.");
        if (current != null && (current.uri.equals(original) || current.uri.equals(target))) {
            showGallery();
        } else {
            int at = index;
            items.removeIf(item -> item.uri.equals(original) || item.uri.equals(target));
            if (at >= 0 && current != null) {
                index = -1;
                for (int i = 0; i < items.size(); i++) if (items.get(i).uri.equals(current.uri)) { index = i; break; }
            }
            reload();
        }
    }

    private void deleteFailed() {
        clearDelete();
        tell("This file could not be deleted. Its source may be read-only.");
    }

    private void clearDelete() {
        deleteOriginal = null;
        deleteTarget = null;
        deleteName = null;
    }

    private void showEditor() {
        Media media = current;
        screen = Screen.EDITOR;
        int token = begin();
        header("Edit image", this::exitEditor);
        View loading = status("Preparing the canvas…", true);
        visibleLoad = work.submit(() -> {
            try {
                Bitmap bitmap = StillImages.read(getContentResolver(), media.uri, EDIT_LIMIT);
                publish(token, () -> { root.removeView(loading); buildEditor(bitmap); });
            } catch (IOException | RuntimeException | OutOfMemoryError ex) {
                publish(token, () -> { root.removeView(loading); status("This image could not be prepared for editing.", false); });
            }
        });
    }

    private void buildEditor(Bitmap bitmap) {
        editor = new PaintBoard(this, bitmap);
        editor.setBrush(dp(brushDp));
        editor.onTap(this::editorTap);
        PaintBoard board = editor;
        bindTheme(() -> board.setAccent(ACCENT));
        root.addView(editor, new LinearLayout.LayoutParams(-1, 0, 1));
        editorCommands.clear();
        boolean compact = getResources().getConfiguration().screenHeightDp < 440;
        LinearLayout first = compact ? toolbar() : commandRow();
        addTool(first, PaintBoard.Tool.PENCIL, Shape.PENCIL, "Pencil", compact);
        addTool(first, PaintBoard.Tool.HIGHLIGHT, Shape.HIGHLIGHT, "Highlight", compact);
        addTool(first, PaintBoard.Tool.ERASER, Shape.ERASER, "Eraser", compact);
        addTool(first, PaintBoard.Tool.FILL, Shape.FILL, "Fill", compact);
        addTool(first, PaintBoard.Tool.DROPPER, Shape.DROPPER, "Dropper", compact);
        addTool(first, PaintBoard.Tool.TEXT, Shape.TEXT, "Text", compact);

        LinearLayout second = compact ? first : commandRow();
        addTool(second, PaintBoard.Tool.LINE, Shape.LINE, "Line", compact);
        addTool(second, PaintBoard.Tool.RECTANGLE, Shape.RECTANGLE, "Rectangle", compact);
        addTool(second, PaintBoard.Tool.OVAL, Shape.OVAL, "Oval", compact);
        addTool(second, PaintBoard.Tool.CROP, Shape.CROP, "Crop", compact);
        addCommand(second, Shape.ROTATE, "Rotate", () -> doEdit(editor::rotate), compact);
        addCommand(second, Shape.UNDO, "Undo", () -> {
            doEdit(editor::undo);
            updateEditorCommands();
        }, compact);

        LinearLayout actions = commandRow();
        inkCommand = addCommand(actions, Shape.COLOR, "Color", () -> {
            if (!editorBusy) chooseInk();
        }, false);
        addCommand(actions, Shape.PRESETS, "Presets", () -> {
            if (!editorBusy) manageColorPresets();
        }, false);
        sizeCommand = addCommand(actions, Shape.SIZE, "Brush size", () -> {
            if (!editorBusy) chooseSize();
        }, false);
        addCommand(actions, Shape.SAVE, "Save copy", this::saveEdit, false);
        updateEditorCommands();
    }

    private void addTool(LinearLayout row, PaintBoard.Tool tool, Shape shape, String name, boolean scroll) {
        Command command = addCommand(row, shape, name, () -> {
            if (editorBusy) return;
            if (tool == PaintBoard.Tool.CROP && editor.isCropping()) {
                doEdit(editor::applyCrop);
            } else {
                if (tool == PaintBoard.Tool.DROPPER && editor.tool() != PaintBoard.Tool.DROPPER)
                    beforeDropper = editor.isCropping() ? PaintBoard.Tool.PENCIL : editor.tool();
                editor.setTool(tool);
            }
            updateEditorCommands();
        }, scroll);
        editorCommands.put(tool, command);
    }

    private void editorTap(PaintBoard.Tool tool, int x, int y) {
        if (editorBusy) return;
        if (tool == PaintBoard.Tool.TEXT) {
            enterText(x, y);
        } else if (tool == PaintBoard.Tool.DROPPER) {
            doEdit(() -> {
                int color = editor.colorAt(x, y);
                editor.setTool(beforeDropper);
                editor.setInk(color);
            });
            updateEditorCommands();
        } else if (tool == PaintBoard.Tool.FILL) {
            fillAt(x, y);
        }
    }

    private void fillAt(int x, int y) {
        PaintBoard board = editor;
        int color = board.ink();
        Bitmap image;
        try {
            if (board.colorAt(x, y) == color) return;
            image = board.export();
        } catch (RuntimeException | OutOfMemoryError ex) {
            tell("The canvas could not be prepared for filling.");
            return;
        }
        editorBusy = true;
        board.setEnabled(false);
        work.submit(() -> {
            boolean changed = false, failed = false;
            try { changed = BucketFill.apply(image, x, y, color); }
            catch (RuntimeException | OutOfMemoryError ex) { failed = true; }
            boolean apply = changed, error = failed;
            runOnUiThread(() -> {
                if (destroyed || editor != board) { image.recycle(); return; }
                editorBusy = false;
                board.setEnabled(true);
                if (apply) board.replace(image);
                else image.recycle();
                if (error) tell("The selected area could not be filled.");
            });
        });
    }

    private void enterText(int x, int y) {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setHint("Text to place");
        input.setMinLines(2);
        input.setMaxLines(7);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(1000)});
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Add text").setView(input)
                .setNegativeButton("Cancel", null).setPositiveButton("Place text", null).create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String phrase = input.getText().toString();
                if (phrase.trim().isEmpty()) { input.setError("Enter some text."); return; }
                doEdit(() -> editor.addText(x, y, phrase, dp(textDp)));
                dialog.dismiss();
            });
            input.requestFocus();
            if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        });
        dialog.show();
    }

    private void doEdit(Runnable action) {
        if (editorBusy) return;
        try { action.run(); }
        catch (RuntimeException | OutOfMemoryError ex) { tell("There was not enough room to apply that edit."); }
    }

    private void updateEditorCommands() {
        PaintBoard.Tool active = editor.tool();
        for (java.util.Map.Entry<PaintBoard.Tool, Command> entry : editorCommands.entrySet())
            entry.getValue().select(entry.getKey() == active);
        editorCommands.get(PaintBoard.Tool.CROP).caption(editor.isCropping() ? "Apply crop" : "Crop");
        inkCommand.swatch(editor.ink());
        boolean sizing = active != PaintBoard.Tool.FILL && active != PaintBoard.Tool.DROPPER && active != PaintBoard.Tool.CROP;
        sizeCommand.caption(active == PaintBoard.Tool.TEXT ? "Text size" : "Brush size");
        sizeCommand.setEnabled(sizing);
        sizeCommand.setAlpha(sizing ? 1 : .4f);
    }

    private void chooseSize() {
        boolean text = editor.tool() == PaintBoard.Tool.TEXT;
        SeekBar size = new SeekBar(this);
        int minimum = text ? 10 : 1;
        size.setMax(text ? 110 : 47);
        size.setProgress((text ? textDp : brushDp) - minimum);
        TextView amount = label("", 14, MUTED);
        amount.setGravity(Gravity.CENTER);
        amount.setText((size.getProgress() + minimum) + " dp");
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                amount.setText((value + minimum) + " dp");
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.addView(amount, new LinearLayout.LayoutParams(-1, dp(30)));
        layout.addView(size, new LinearLayout.LayoutParams(-1, dp(48)));
        new AlertDialog.Builder(this).setTitle(text ? "Text size" : "Brush size").setView(layout)
                .setNegativeButton("Cancel", null).setPositiveButton("Apply", (d, w) -> {
                    if (text) textDp = size.getProgress() + minimum;
                    else {
                        brushDp = size.getProgress() + minimum;
                        editor.setBrush(dp(brushDp));
                    }
                }).show();
    }

    private void chooseInk() {
        int[] colors = {Color.WHITE, Color.BLACK, 0xffef4545, 0xffff963f, 0xffffdf55,
                0xff3edc82, 0xff44d8e9, 0xff5285f5, 0xffb576ff};
        String[] names = {"White", "Black", "Red", "Orange", "Yellow", "Green", "Cyan", "Blue", "Purple"};
        ArrayList<String> labels = new ArrayList<>(java.util.Arrays.asList(names));
        ArrayList<Integer> palette = new ArrayList<>();
        for (int color : colors) palette.add(color);
        for (int preset : savedColors()) {
            labels.add(hexColor(preset));
            palette.add(preset);
        }
        labels.add("Custom hex…");
        int chosen = palette.indexOf(editor.ink());
        new AlertDialog.Builder(this).setTitle("Drawing color")
                .setSingleChoiceItems(labels.toArray(new String[0]), chosen, (dialog, i) -> {
                    dialog.dismiss();
                    if (i < palette.size()) { editor.setInk(palette.get(i)); updateEditorCommands(); }
                    else editHexColor(false);
                }).setNeutralButton("Save current color", (dialog, which) -> savePreset(editor.ink()))
                .setNegativeButton("Close", null).show();
    }

    private ArrayList<Integer> savedColors() {
        ArrayList<Integer> values = new ArrayList<>();
        String raw = getPreferences(MODE_PRIVATE).getString("drawing_colors", "");
        if (raw.isEmpty()) return values;
        for (String entry : raw.split(",")) {
            try { values.add(parsePresetHex(entry)); }
            catch (IllegalArgumentException ignored) { }
        }
        return values;
    }

    private static int parsePresetHex(String input) {
        String digits = input.trim();
        if (digits.startsWith("#")) digits = digits.substring(1);
        if (!digits.matches("[0-9a-fA-F]{6}|[0-9a-fA-F]{8}"))
            throw new IllegalArgumentException("Expected six RGB or eight ARGB hexadecimal digits");
        return Color.parseColor("#" + digits);
    }

    private static String hexColor(int color) {
        return Color.alpha(color) == 255
                ? String.format(Locale.ROOT, "#%06X", color & 0xffffff)
                : String.format(Locale.ROOT, "#%08X", color);
    }

    private void savePreset(int color) {
        ArrayList<Integer> colors = savedColors();
        if (colors.contains(color)) { tell("This color is already saved."); return; }
        colors.add(color);
        writePresets(colors);
        tell("Color saved.");
    }

    private void writePresets(ArrayList<Integer> colors) {
        ArrayList<String> entries = new ArrayList<>();
        for (int color : colors) entries.add(hexColor(color));
        getPreferences(MODE_PRIVATE).edit().putString("drawing_colors", String.join(",", entries)).apply();
    }

    private void editHexColor(boolean save) {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setHint("#RRGGBB or #AARRGGBB");
        if (!save && editor != null) {
            input.setText(hexColor(editor.ink()));
            input.setSelectAllOnFocus(true);
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(save ? "Save color preset" : "Custom color")
                .setView(input).setNegativeButton("Cancel", null)
                .setPositiveButton(save ? "Save" : "Use color", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            try {
                int color = Color.parseColor(value.startsWith("#") ? value : "#" + value);
                if (save) savePreset(color);
                else { editor.setInk(color); updateEditorCommands(); }
                dialog.dismiss();
            } catch (IllegalArgumentException ex) { input.setError("Enter six RGB or eight ARGB hexadecimal digits."); }
        }));
        dialog.show();
    }

    private void manageColorPresets() {
        ArrayList<Integer> colors = savedColors();
        String[] values = new String[colors.size()];
        for (int i = 0; i < values.length; i++) values[i] = hexColor(colors.get(i));
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Saved color presets")
                .setPositiveButton("Add hex color", (d, w) -> editHexColor(true))
                .setNeutralButton("Save current", (d, w) -> savePreset(editor.ink()))
                .setNegativeButton("Close", null);
        if (colors.isEmpty()) dialog.setMessage("No custom colors saved.");
        else dialog.setItems(values, (d, index) -> new AlertDialog.Builder(this).setTitle(values[index])
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Remove", (confirm, button) -> {
                    colors.remove(index);
                    writePresets(colors);
                    manageColorPresets();
                })
                .setPositiveButton("Use color", (confirm, button) -> {
                    editor.setInk(colors.get(index));
                    updateEditorCommands();
                }).show());
        dialog.show();
    }

    private void exitEditor() {
        if (editorBusy) return;
        if (editor == null || !editor.edited()) { showViewer(); return; }
        new AlertDialog.Builder(this).setTitle("Leave editor?")
                .setMessage("Edits since the canvas was opened will be cleared.")
                .setNegativeButton("Keep editing", null).setPositiveButton("Leave", (d, w) -> showViewer()).show();
    }

    private void saveEdit() {
        if (editorBusy || pendingExport != null) return;
        if (editor.isCropping()) { tell("Apply the crop before saving."); return; }
        Bitmap result;
        try { result = editor.export(); }
        catch (RuntimeException | OutOfMemoryError ex) { tell("The image could not be prepared for saving."); return; }
        editorBusy = true;
        String base = current.name.replaceFirst("\\.[^.]+$", "").replaceAll("[/\\\\]", "_");
        String filename = (base.isEmpty() ? "SimpleGallery" : base) + "-edited-" + System.currentTimeMillis() + ".png";
        if (Build.VERSION.SDK_INT >= 29) {
            work.submit(() -> saveMediaStore(result, filename));
        } else {
            work.submit(() -> prepareDocument(result, filename));
        }
    }

    private void saveMediaStore(Bitmap image, String filename) {
        Uri output = null;
        boolean success = false;
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SimpleGallery");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            output = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (output == null) throw new IOException();
            try (OutputStream stream = getContentResolver().openOutputStream(output, "w")) { writePng(image, stream); }
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            success = getContentResolver().update(output, values, null, null) > 0;
        } catch (IOException | RuntimeException ignored) {
        } finally {
            if (!success && output != null)
                try { getContentResolver().delete(output, null, null); } catch (RuntimeException ignored) { }
            image.recycle();
        }
        completeSave(success);
    }

    private void prepareDocument(Bitmap image, String filename) {
        File temporary = null;
        try {
            temporary = File.createTempFile("edit-", ".png", getCacheDir());
            try (OutputStream stream = new FileOutputStream(temporary)) { writePng(image, stream); }
            File file = temporary;
            runOnUiThread(() -> {
                if (destroyed) { file.delete(); return; }
                pendingExport = file;
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.setType("image/png");
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.putExtra(Intent.EXTRA_TITLE, filename);
                try { startActivityForResult(intent, SAVE); }
                catch (RuntimeException ex) { pendingExport = null; file.delete(); completeSave(false); }
            });
        } catch (IOException | RuntimeException ex) {
            if (temporary != null) temporary.delete();
            completeSave(false);
        } finally {
            image.recycle();
        }
    }

    private static void writePng(Bitmap image, OutputStream stream) throws IOException {
        if (stream == null || !image.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw new IOException();
    }

    private void completeSave(boolean ok) {
        runOnUiThread(() -> {
            if (destroyed) return;
            editorBusy = false;
            tell(ok ? "Edited copy saved." : "The edited copy could not be saved.");
        });
    }

    private void showWallpaper() {
        if (current == null) { showGallery(); return; }
        screen = Screen.WALLPAPER;
        int token = begin();
        Media media = current;
        header("Wallpaper preview", this::exitWallpaper);
        View loading = status("Preparing wallpaper…", true);
        if (media.video) {
            root.removeView(loading);
            status("Choose a still image for wallpaper.", false);
            return;
        }
        visibleLoad = work.submit(() -> {
            try {
                Bitmap photo = StillImages.read(getContentResolver(), media.uri, 3000);
                publish(token, () -> {
                    root.removeView(loading);
                    wallpaperPreview(photo);
                });
            } catch (IOException | RuntimeException | OutOfMemoryError ex) {
                publish(token, () -> { root.removeView(loading); status("This image could not be prepared as wallpaper.", false); });
            }
        });
    }

    private void wallpaperPreview(Bitmap bitmap) {
        FrameLayout stage = new FrameLayout(this);
        bindTheme(() -> stage.setBackgroundColor(PANEL));
        stage.setPadding(dp(14), dp(14), dp(14), dp(14));
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        ImageView preview = new ImageView(this);
        preview.setContentDescription("Centered wallpaper crop");
        preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.setImageBitmap(bitmap);
        stage.addView(preview, new FrameLayout.LayoutParams(1, 1, Gravity.CENTER));
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            float aspect = displayAspect();
            int h = Math.max(1, b - t - dp(28)), w = Math.max(1, r - l - dp(28));
            int width = Math.min(w, Math.max(1, Math.round(h * aspect)));
            int height = Math.min(h, Math.max(1, Math.round(w / aspect)));
            if (preview.getLayoutParams().width != width || preview.getLayoutParams().height != height)
                preview.setLayoutParams(new FrameLayout.LayoutParams(width, height, Gravity.CENTER));
        });
        TextView note = label("Center crop · " + current.name, 13, MUTED);
        bindTheme(() -> note.setTextColor(MUTED));
        note.setSingleLine(true);
        note.setEllipsize(TextUtils.TruncateAt.END);
        note.setPadding(dp(16), dp(8), dp(16), 0);
        root.addView(note, new LinearLayout.LayoutParams(-1, dp(34)));
        LinearLayout controls = toolbar();
        controls.addView(button("Home screen", () -> setWallpaper(bitmap, WallpaperManager.FLAG_SYSTEM), false));
        controls.addView(button("Lock screen", () -> setWallpaper(bitmap, WallpaperManager.FLAG_LOCK), false));
        controls.addView(button("Both screens", () -> setWallpaper(bitmap,
                WallpaperManager.FLAG_SYSTEM | WallpaperManager.FLAG_LOCK), true));
    }

    private float displayAspect() {
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        return Math.max(1, metrics.widthPixels) / (float) Math.max(1, metrics.heightPixels);
    }

    private void setWallpaper(Bitmap photo, int targets) {
        if (editorBusy) return;
        WallpaperManager manager = WallpaperManager.getInstance(this);
        if (!manager.isWallpaperSupported() || !manager.isSetWallpaperAllowed()) {
            tell("Wallpaper changes are unavailable on this device."); return;
        }
        editorBusy = true;
        int w = photo.getWidth(), h = photo.getHeight();
        float aspect = displayAspect();
        int cw = Math.max(1, Math.min(w, Math.round(h * aspect)));
        int ch = Math.max(1, Math.min(h, Math.round(w / aspect)));
        work.submit(() -> {
            boolean success;
            Bitmap crop = null;
            try {
                crop = Bitmap.createBitmap(photo, (w - cw) / 2, (h - ch) / 2, cw, ch);
                success = manager.setBitmap(crop, null, false, targets) != 0;
            } catch (IOException | RuntimeException | OutOfMemoryError ex) {
                success = false;
            } finally {
                if (crop != null && crop != photo) crop.recycle();
            }
            boolean applied = success;
            runOnUiThread(() -> {
                if (destroyed) return;
                editorBusy = false;
                tell(applied ? "Wallpaper set." : "Wallpaper could not be set.");
            });
        });
    }

    private void exitWallpaper() {
        if (editorBusy) return;
        if (externalView && wallpaperDirect) finish();
        else if (pickingWallpaper || wallpaperDirect) showGallery();
        else showViewer();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == FILES_ACCESS) {
            if (screen == Screen.SETTINGS) showSettings();
            else if (screen == Screen.GALLERY) showGallery();
        } else if (request == DELETE_SYSTEM || request == DELETE_RETRY) {
            if (deleteTarget == null) return;
            if (result != RESULT_OK) clearDelete();
            else if (request == DELETE_RETRY) performDelete(false);
            else deleteFinished();
        } else if (request == PICK_FOLDER) {
            if (result == RESULT_OK && data != null) addFolder(data);
        } else if (request == SAVE) {
            File file = pendingExport;
            pendingExport = null;
            if (file == null) { editorBusy = false; return; }
            if (result != RESULT_OK || data == null || data.getData() == null) {
                file.delete();
                editorBusy = false;
                return;
            }
            Uri destination = data.getData();
            work.submit(() -> {
                boolean saved = false;
                try (InputStream input = new FileInputStream(file);
                     OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                    if (output == null) throw new IOException();
                    byte[] bytes = new byte[16384];
                    int n;
                    while ((n = input.read(bytes)) != -1) output.write(bytes, 0, n);
                    saved = true;
                } catch (IOException | RuntimeException ignored) {
                    saved = false;
                } finally { file.delete(); }
                completeSave(saved);
            });
        } else if ((request == PICK || request == PICK_WALLPAPER) && result == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (!readableUri(uri)) { tell("The picker did not provide an accessible file."); return; }
            index = -1;
            videoPosition = 0;
            wallpaperDirect = request == PICK_WALLPAPER;
            openDocument(uri, data.getType(), wallpaperDirect);
        }
    }

    @Override public void onBackPressed() {
        if (screen == Screen.EDITOR) exitEditor();
        else if (screen == Screen.SETTINGS) showGallery();
        else if (screen == Screen.WALLPAPER) exitWallpaper();
        else if (externalView) finish();
        else if (screen == Screen.VIEWER) showGallery();
        else if (pickingWallpaper) { pickingWallpaper = false; showGallery(); }
        else if (!search.isEmpty()) setSearch("");
        else if (!backHistory.isEmpty()) moveHistory(backHistory, forwardHistory);
        else if (!trail.isEmpty()) openParent();
        else super.onBackPressed();
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setOrientation(LinearLayout.HORIZONTAL);
        return line;
    }

    private void header(String title, Runnable action) {
        LinearLayout bar = row();
        bar.setPadding(dp(4), dp(4), dp(14), dp(4));
        bindTheme(() -> bar.setBackgroundColor(PANEL));
        TextView backButton = addIcon(bar, "←", "Back", action);
        backButton.setTag("headerBack");
        TextView text = label(title, 19, INK);
        bindTheme(() -> text.setTextColor(INK));
        text.setTypeface(null, Typeface.BOLD);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(text, new LinearLayout.LayoutParams(0, dp(50), 1));
        root.addView(bar);
    }

    private LinearLayout toolbar() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        bindTheme(() -> scroll.setBackgroundColor(PANEL));
        LinearLayout content = row();
        content.setPadding(dp(8), dp(3), dp(8), dp(4));
        scroll.addView(content, new HorizontalScrollView.LayoutParams(-2, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        return content;
    }

    private LinearLayout commandRow() {
        LinearLayout actions = row();
        bindTheme(() -> actions.setBackgroundColor(PANEL));
        actions.setPadding(dp(3), 0, dp(3), 0);
        root.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        return actions;
    }

    private Command addCommand(LinearLayout row, Shape shape, String text, Runnable action, boolean wide) {
        Command command = new Command(shape, text, action);
        row.addView(command, new LinearLayout.LayoutParams(wide ? dp(70) : 0, dp(52), wide ? 0 : 1));
        return command;
    }

    private final class Command extends LinearLayout {
        private final ImageView glyph;
        private final TextView name;
        private final Shape shape;
        private Integer swatch;

        Command(Shape shape, String text, Runnable action) {
            super(GalleryActivity.this);
            this.shape = shape;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setPadding(dp(2), dp(2), dp(2), dp(2));
            glyph = new ImageView(GalleryActivity.this);
            glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(glyph, new LinearLayout.LayoutParams(dp(22), dp(22)));
            name = label("", 11, INK);
            name.setGravity(Gravity.CENTER);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(name, new LinearLayout.LayoutParams(-1, dp(24)));
            caption(text);
            bindTheme(this::restyle);
            setFocusable(true);
            setOnClickListener(v -> action.run());
        }

        void caption(String text) {
            name.setText(text);
            setContentDescription(text);
        }

        void select(boolean selected) {
            setSelected(selected);
            restyle();
        }

        void swatch(int color) {
            swatch = color;
            restyle();
        }

        private void restyle() {
            name.setTextColor(INK);
            glyph.setImageDrawable(new GalleryIcon(shape, swatch == null ? TOOLBAR : swatch));
            if (swatch != null) glyph.setBackground(background(PANEL, 12, MUTED));
            setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf((ACCENT & 0xffffff) | 0x44000000),
                    background(isSelected() ? BG : PANEL, 5, isSelected() ? ACCENT : 0), null));
        }
    }

    private View status(String message, boolean busy) {
        FrameLayout frame = new FrameLayout(this);
        stageStatus(frame, message, busy);
        root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
        return frame;
    }

    private View stageStatus(FrameLayout stage, String message, boolean busy) {
        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        center.setPadding(dp(24), dp(12), dp(24), dp(12));
        if (busy) {
            ProgressBar progress = new ProgressBar(this);
            center.addView(progress, new LinearLayout.LayoutParams(dp(30), dp(30)));
        }
        TextView text = label(message, 16, MUTED);
        bindTheme(() -> text.setTextColor(MUTED));
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, dp(8), 0, 0);
        center.addView(text);
        stage.addView(center, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        return center;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private Button button(String text, Runnable action, boolean primary) {
        Button view = new Button(this);
        view.setText(text);
        view.setTextSize(13);
        view.setAllCaps(false);
        view.setLetterSpacing(0);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(0);
        view.setMinimumHeight(0);
        view.setPadding(dp(12), 0, dp(12), 0);
        if (screen != Screen.GALLERY && screen != Screen.SETTINGS) bindTheme(() -> styleButton(view, primary));
        else styleButton(view, primary);
        view.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(44));
        params.setMargins(0, dp(2), dp(5), dp(2));
        view.setLayoutParams(params);
        return view;
    }

    private void styleButton(Button view, boolean selected) {
        view.setTextColor(selected ? ON_ACCENT : INK);
        view.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(((selected ? ON_ACCENT : ACCENT) & 0xffffff) | 0x33000000),
                background(selected ? ACCENT : PANEL, 5, selected ? ACCENT : BORDER), null));
    }

    private GradientDrawable background(int color, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        if (stroke != 0) shape.setStroke(dp(1), stroke);
        return shape;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void tell(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    private final class GalleryAdapter extends BaseAdapter {
        private final ArrayList<FeedRow> rows = new ArrayList<>();
        private final ArrayList<Section> visibleSections = new ArrayList<>();
        private int mediaCount;

        void rebuild() {
            rows.clear();
            visibleSections.clear();
            mediaCount = 0;
            int columns = columnCount();
            String query = search.toLowerCase(Locale.ROOT);
            for (Section section : feed.sections) {
                ArrayList<Media> media = new ArrayList<>();
                boolean pathMatches = query.isEmpty() || section.path().toLowerCase(Locale.ROOT).contains(query);
                for (Media item : section.media) {
                    if (pathMatches || item.name.toLowerCase(Locale.ROOT).contains(query)) media.add(item);
                }
                if (media.isEmpty()) continue;
                media.sort(GalleryActivity.this::compareMedia);
                visibleSections.add(section);
                mediaCount += media.size();
                rows.add(new FeedRow(section, media, -1, columns));
                for (int first = 0; first < media.size(); first += columns)
                    rows.add(new FeedRow(section, media, first, columns));
            }
            notifyDataSetChanged();
        }

        int findAnchor(String anchor) {
            if (anchor == null) return -1;
            for (int position = 0; position < rows.size(); position++) {
                if (rows.get(position).matches(anchor)) return position;
            }
            return -1;
        }

        @Override public int getCount() { return rows.size(); }
        @Override public FeedRow getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return getItem(position).isHeading() ? 0 : 1; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            FeedRow row = getItem(position);
            if (row.isHeading()) {
                SectionHeading heading = recycled instanceof SectionHeading ? (SectionHeading) recycled : new SectionHeading();
                heading.bind(row.section);
                return heading;
            }
            ThumbnailRow thumbnails = recycled instanceof ThumbnailRow ? (ThumbnailRow) recycled : new ThumbnailRow();
            thumbnails.bind(row);
            return thumbnails;
        }
    }

    private static final class FeedRow {
        final Section section;
        final ArrayList<Media> media;
        final int first, columns;

        FeedRow(Section section, ArrayList<Media> media, int first, int columns) {
            this.section = section;
            this.media = media;
            this.first = first;
            this.columns = columns;
        }

        boolean isHeading() { return first < 0; }

        String anchor() { return isHeading() ? "section:" + section.key : "file:" + media.get(first).uri; }

        boolean matches(String anchor) {
            if (isHeading()) return anchor.equals("section:" + section.key);
            for (int i = first; i < Math.min(first + columns, media.size()); i++)
                if (anchor.equals("file:" + media.get(i).uri)) return true;
            return false;
        }
    }

    private final class SectionHeading extends LinearLayout {
        private final TextView title;
        private final TextView path;

        SectionHeading() {
            super(GalleryActivity.this);
            setOrientation(VERTICAL);
            setPadding(dp(8), dp(12), dp(8), dp(5));
            setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, -2));
            title = label("", 15, FOLDER);
            title.setTypeface(null, Typeface.BOLD);
            path = label("", 12, MUTED);
            path.setMaxLines(2);
            path.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            addView(title, new LinearLayout.LayoutParams(-1, -2));
            addView(path, new LinearLayout.LayoutParams(-1, -2));
            if (Build.VERSION.SDK_INT >= 28) setAccessibilityHeading(true);
        }

        void bind(Section section) {
            title.setText(section.title());
            boolean parent = section.trail.size() > 1;
            path.setVisibility(parent ? VISIBLE : GONE);
            path.setText(parent ? GalleryLibrary.displayPath(
                    section.trail.subList(0, section.trail.size() - 1)) : "");
            setOnClickListener(v -> visit(section.trail));
            setFocusable(true);
            setContentDescription("Folder section: " + section.path());
        }
    }

    private final class ThumbnailRow extends LinearLayout {
        ThumbnailRow() {
            super(GalleryActivity.this);
            setOrientation(HORIZONTAL);
            setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, -2));
        }

        void bind(FeedRow row) {
            while (getChildCount() > row.columns) {
                int position = getChildCount() - 1;
                ((ThumbnailCell) getChildAt(position)).clear();
                removeViewAt(position);
            }
            while (getChildCount() < row.columns) {
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
                params.setMargins(dp(3), dp(3), dp(3), dp(3));
                addView(new ThumbnailCell(), params);
            }
            for (int column = 0; column < row.columns; column++) {
                ThumbnailCell cell = (ThumbnailCell) getChildAt(column);
                int position = row.first + column;
                if (position >= row.media.size()) cell.clear();
                else {
                    Media media = row.media.get(position);
                    cell.bind(media, () -> openFeedMedia(row, position), () -> itemMenu(media, row.section.path()));
                }
            }
        }
    }

    private final class ThumbnailCell extends LinearLayout {
        private final Tile thumbnail;
        private final TextView name;

        ThumbnailCell() {
            super(GalleryActivity.this);
            setOrientation(VERTICAL);
            setBackground(background(PANEL, 4, 0));
            setClipToOutline(true);
            thumbnail = new Tile();
            addView(thumbnail, new LinearLayout.LayoutParams(-1, -2));
            name = label("", 12, INK);
            name.setPadding(dp(6), 0, dp(6), 0);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(name, new LinearLayout.LayoutParams(-1, dp(24)));
        }

        void bind(Media media, Runnable click, Runnable menu) {
            setVisibility(VISIBLE);
            name.setText(media.name);
            name.setOnClickListener(v -> click.run());
            name.setOnLongClickListener(v -> { menu.run(); return true; });
            thumbnail.bind(media, click);
            thumbnail.setOnLongClickListener(v -> { menu.run(); return true; });
        }

        void clear() {
            thumbnail.unbind();
            name.setOnClickListener(null);
            name.setOnLongClickListener(null);
            thumbnail.setOnLongClickListener(null);
            setVisibility(INVISIBLE);
        }
    }

    private void openFeedMedia(FeedRow row, int position) {
        rememberScroll();
        items.clear();
        items.addAll(row.media);
        index = position;
        current = items.get(index);
        currentFolder = row.section.path();
        videoPosition = 0;
        if (pickingWallpaper) showWallpaper();
        else showViewer();
    }

    private final class Tile extends FrameLayout {
        final ImageView image;
        final TextView fallback, videoMark;
        Future<?> load;
        String bound;

        Tile() {
            super(GalleryActivity.this);
            setForeground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x44ff5265), null, null));
            setBackground(background(PANEL, 4, 0));
            setClipToOutline(true);
            image = new ImageView(GalleryActivity.this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(image, new FrameLayout.LayoutParams(-1, -1));
            fallback = label("", 14, FILE_COLOR);
            fallback.setGravity(Gravity.CENTER);
            fallback.setMaxLines(2);
            fallback.setEllipsize(TextUtils.TruncateAt.END);
            fallback.setPadding(dp(8), 0, dp(8), 0);
            addView(fallback, new FrameLayout.LayoutParams(-1, -1));
            videoMark = label("▶", 13, Color.WHITE);
            videoMark.setGravity(Gravity.CENTER);
            videoMark.setBackground(background(0xb0101010, 8, 0));
            FrameLayout.LayoutParams mark = new FrameLayout.LayoutParams(dp(27), dp(24), Gravity.BOTTOM | Gravity.END);
            mark.setMargins(0, 0, dp(5), dp(5));
            addView(videoMark, mark);
        }

        void unbind() {
            if (load != null) { load.cancel(true); load = null; }
            bound = null;
            setOnClickListener(null);
            image.setImageDrawable(null);
        }

        void bind(Media media, Runnable open) {
            unbind();
            setOnClickListener(v -> open.run());
            setFocusable(true);
            setContentDescription(media.name + (media.video ? ", video" : ", image"));
            videoMark.setVisibility(media.video ? VISIBLE : GONE);
            fallback.setText(media.name);
            image.setImageDrawable(null);
            fallback.setVisibility(VISIBLE);
            String key = media.uri + "@" + media.date;
            int epoch = thumbnailEpoch;
            bound = key;
            Bitmap cached = cache.get(key);
            if (cached != null) { show(cached); return; }
            load = thumbnails.submit(() -> {
                if (Thread.currentThread().isInterrupted()) return;
                Bitmap bitmap = thumbnail(media);
                if (bitmap == null || Thread.currentThread().isInterrupted()) return;
                runOnUiThread(() -> {
                    if (destroyed || epoch != thumbnailEpoch) return;
                    cache.put(key, bitmap);
                    if (key.equals(bound)) show(bitmap);
                });
            });
        }

        private void show(Bitmap bitmap) {
            image.setImageBitmap(bitmap);
            fallback.setVisibility(GONE);
        }

        @Override protected void onMeasure(int width, int height) {
            int side = MeasureSpec.getSize(width);
            super.onMeasure(width, MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY));
        }
    }

    private Bitmap thumbnail(Media media) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                try { return getContentResolver().loadThumbnail(media.uri, new Size(260, 260), null); }
                catch (IOException | RuntimeException ignored) { }
            } else if (media.indexed) {
                try {
                    long id = ContentUris.parseId(media.uri);
                    Bitmap thumb = media.video
                            ? MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(), id, MediaStore.Video.Thumbnails.MINI_KIND, null)
                            : MediaStore.Images.Thumbnails.getThumbnail(getContentResolver(), id, MediaStore.Images.Thumbnails.MINI_KIND, null);
                    if (thumb != null) return thumb;
                } catch (RuntimeException ignored) { }
            }
            if (media.video) {
                android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
                try {
                    retriever.setDataSource(this, media.uri);
                    if (Build.VERSION.SDK_INT >= 27)
                        return retriever.getScaledFrameAtTime(-1, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 260, 260);
                    return retriever.getFrameAtTime();
                } finally { retriever.release(); }
            }
            return StillImages.read(getContentResolver(), media.uri, 360);
        } catch (IOException | RuntimeException | OutOfMemoryError ex) {
            return null;
        }
    }

    private static final class BitmapFactoryBounds {
        final int w, h;
        BitmapFactoryBounds(int w, int h) { this.w = w; this.h = h; }

        static BitmapFactoryBounds read(BufferedInputStream input) throws IOException {
            input.mark(64);
            byte[] header = new byte[10];
            int count = 0, n;
            while (count < header.length && (n = input.read(header, count, header.length - count)) > 0) count += n;
            input.reset();
            if (count < 10 || header[0] != 'G' || header[1] != 'I' || header[2] != 'F')
                return new BitmapFactoryBounds(0, 0);
            return new BitmapFactoryBounds((header[6] & 255) | (header[7] & 255) << 8,
                    (header[8] & 255) | (header[9] & 255) << 8);
        }

        boolean smallGif() { return w > 0 && h > 0 && (long) w * h <= 4_000_000; }
    }
}
