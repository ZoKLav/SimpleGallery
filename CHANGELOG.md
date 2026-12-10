# SimpleGallery changelog

## 1.2.7

- Added Files access in Settings for local deletion after Gallery’s own confirmation. Writable document grants are also used when available.
- Enabled the shared-storage write permission on Android 10 and added Music and audio alongside Photos and videos in Settings on Android 13 and later.
- Kept Android’s per-file approval for files the app cannot delete with its current access.

## 1.2.6

- Removed the bundled JXLatte decoder. SimpleGallery reads the supported static lossless JPEG XL variants with its own Java decoder.
- Matched the release version with SimpleFiles.

## 1.2.4

- Added an original Java reader for supported static lossless JPEG XL files. It handles Huffman-coded Modular RGB, grayscale, alpha, reversible color transforms, and explicit palettes, including images split across multiple groups.
- Added recognition of JPEG XL containers with single or fragmented codestreams.
- Kept JXLatte for JPEG XL variants outside the built-in reader’s coverage. Removed its unused command-line front end and PFM writer.

## 1.2.3

- Replaced AndroidSVG with an original Java SVG and SVGZ rasterizer for static images, including paths, gradients, basic styling and text, clipping, and local references.
- Preserved JPEG XL support through JXLatte and retained its MIT notice. The installable APK no longer includes AndroidSVG.
- Consolidated related package-private Java classes and packaged the release with 99 files.

## 1.2.2

- Ported SimpleFiles’ light and dark presets, RGB sliders, hex input, dark brightness control, and independent appearance overrides.
- Added optional one-way theme sync from SimpleFiles 1.2.5 or later. Gallery retains its own theme and falls back to it when the sender is unavailable.
- Applied the theme to gallery surfaces, controls, viewer and editor chrome, crop guides, and folder and media placeholders. Drawing colors remain separate.

## 1.2.1

- Fixed a crash when opening the color picker or preset manager before a custom color was saved. Invalid saved values are skipped.
- Moved preset management from Settings to the drawing toolbar. The editor can use, add, and remove saved colors.

## 1.2.0

- Rebuilt the editor controls with labeled red icon tools, matching the gallery’s command rows.
- Added text placement, translucent highlighting, connected-color fill, and an eyedropper. Text and fill support undo.
- Added persistent custom color presets and a Settings screen for managing presets and folder access.
- Added **Developed by ZoeyKL** at the bottom of Settings.
- Added visible Share, Details, and Delete controls in the viewer and the thumbnail menu. Details shows file size, dimensions, date, duration, and folder where the source provides them.
- Added media deletion through Android’s system confirmation or writable document providers.
- Kept the existing format readers, application ID, and signing key.

## 1.1.1

- Replaced folder tiles with a continuous, vertically scrolling thumbnail grid. Photos and videos are grouped by their full folder paths, with descendants following their parent.
- Adapted SimpleFiles' title bar, icon controls, outlined tabs, navigation arrows, address bar, and bottom command strip to the gallery's red and black theme.
- Added search by file name or folder path, sorting inside each folder section, section jumps, and navigation history for scoped views. The viewer browses within the section that opened it.
- Integrated media from granted folders into the thumbnail stream and merged overlapping local MediaStore entries.
- Kept the application ID, signing key, and existing SimpleFiles picker and viewer handoff.

## 1.1.0

- Switched the app, launcher icon, and crop guides to red and black.
- Changed the application ID and first-party Java package to `com.zoeykl.simplegallery`. Android installs it separately from the previous ID. The original signing key signs the new package.
- Grouped indexed media by storage volume and actual folder hierarchy. Added a navigable folder path and kept the photo, video, and wallpaper filters within the active folder.
- Added persistent folder shortcuts through Android's folder picker so the app can browse granted folders and subfolders directly, including supported files absent from MediaStore.
- Added the SimpleFiles picker to the Open menu when installed. Files opened from SimpleFiles retain their content URIs. If the gallery has independent access to the parent folder, the viewer uses it for adjacent navigation and returns to it from the app toolbar.
- Kept the Android file picker, exported `ACTION_VIEW` support, and standalone access.
- Repacked the release with the APK, Java source and Android resources, signing credentials, README, and changelog.


## 1.0.1

- Renamed Commonlight to SimpleGallery in the launcher, app header, and Android’s Open with menu.
- Updated the project, APK filename, documentation, and default export folder to use SimpleGallery. Existing copies remain in Pictures/Commonlight.
- Kept the original application ID and signing key for in-place updates.

## 1.0.0

Initial release for Android 8.0 and later.

- Added a local MediaStore grid with an adaptive thumbnail layout, Photos and Videos tabs, descending modification-date sorting, and refresh on media changes.
- Added Android’s document picker for individual files and support for selected-media permissions on Android 14 and later.
- Registered Android `ACTION_VIEW` for image and video MIME types, `ACTION_ATTACH_DATA` for images, and `ACTION_SET_WALLPAPER` for the wallpaper picker.
- Added an image viewer with pinch zoom, double-tap zoom, image panning, adjacent-file navigation, and Android’s share chooser.
- Added platform still and animated image decoding, EXIF orientation and embedded RAW thumbnail fallbacks, Java parsers for TIFF, ICO/CUR, TGA, PCX, QOI, Netpbm, farbfeld, and flattened PSD, plus AndroidSVG for SVG/SVGZ and JXLatte for JPEG XL.
- Added local video playback with play, pause, seeking, and playback error feedback.
- Added a centered wallpaper preview and home, lock, or both-screen destinations.
- Added a layer-based drawing canvas with crop handles, 90-degree clockwise rotation, pencil, straight lines, rectangle and oval outlines, drawing-layer eraser, custom colors, adjustable brush size, and bounded undo.
- Added PNG copy export through MediaStore on Android 10 and later and through Android’s save dialog on Android 8 and 9.
- Packaged the signed APK, matching PKCS#12 key, complete Java project, direct SDK build script, changelog, and third-party notices.
