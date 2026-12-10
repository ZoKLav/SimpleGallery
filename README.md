# SimpleGallery

Every megacorporation is evil. The ones that want an account before they'll show you a picture from your own phone can get fucked. SimpleGallery has no accounts, ads, trackers, or internet permission.

## Screenshots

## Screenshots

<p align="center">
  <img src="media/1.jpg" width="32%" />
  <img src="media/2.jpg" width="32%" />
  <img src="media/3.jpg" width="32%" />
</p>

## Video of the editor

[Watch demonstration video](media/video.mp4)

## Install the APK

The APK is the file you install. If you open the source folder, all you'll get is a source folder. Android 8.0 or newer is required. The package is `com.zoeykl.simplegallery`. If you still have the early build with a different package name, Android keeps a separate launcher entry for it. Your photos and any exported copies stay in their existing folders.

## Appearance

Settings has the SimpleFiles light and dark presets, independent custom palettes, RGB sliders, hex entry, and the dark brightness control. These are app colors. Your saved drawing colors are still in the editor.

**Follow SimpleFiles theme** is off until you turn it on. With SimpleFiles 1.2.5 or later installed under the matching signature, Gallery follows its active light or dark mode and its UI colors. Gallery keeps its own palette for when you turn sync off or Files is unavailable. Both apps can run on their own. The colors pass through Android's app-to-app interface, so there is no file to hunt for in Documents.

## Find your files

Scroll down. The thumbnails are grouped under their real folder paths, and the subfolders follow their parent. Tap a section heading to narrow the stream to that folder and the folders under it. Tap the address bar to jump to a section, or use the arrows to go back, forward, or up. The home button brings back the entire gallery. Search looks at names and folder paths. Sort changes the order of files inside each section.

**Add folder access** lets you include files Android's media index missed. Android will ask which folder you want to share. Use the gear to remove that access later. Files stay on disk either way.

If SimpleFiles is installed, **Open** offers its picker alongside Android's. From SimpleFiles, open a photo or video with SimpleGallery. You can swipe through neighboring photos when the gallery has access to their folder. The app's top arrow opens that folder's thumbnails. Android's Back gesture returns to SimpleFiles when it launched the viewer. A grant for one file gives you access to that file.

## Open, share, or delete

The viewer has labeled controls for **Share**, **Details**, and **Delete**. The same actions are available from a long-press on a thumbnail. **Delete** removes the source file after confirmation when Android or the file provider allows it. If a folder only gave the app read access, Android may require you to grant folder access again.

## Edit or set wallpaper

Tap **Edit**. Pick a labeled drawing tool. **Text** places a note where you tap. **Fill** changes a contiguous area of matching color, **Dropper** picks up a color from the canvas, and **Highlight** draws a translucent stroke. You can also use the pencil, eraser, line, rectangle, and oval. The eraser removes marks on the drawing layer. Fill, crop, and rotation apply to the assembled image and can be undone.

Tap **Color** for the swatches, hex input, or **Save current color**. Tap **Presets** in the drawing toolbar to use, add, or remove saved colors. Drag the crop handles before tapping **Apply crop**. **Save copy** writes a PNG to Pictures/SimpleGallery on Android 10 and up. On Android 8 and 9, the save dialog asks where to put it. The original stays put. The canvas uses a single frame and a 2,400-pixel maximum long edge.

**Wallpaper** previews a center crop and offers the home screen, lock screen, or both. The launcher can crop it further.

## Formats

| Input | Coverage |
|---|---|
| JPEG, PNG, BMP, GIF, WebP, WBMP | Uses Android's image decoders. GIF animation also works on Oreo for smaller files. Animated WebP support depends on Android's drawable decoder. |
| HEIF and HEIC, AVIF | Available when supported by the Android version and installed codecs. AVIF support begins with Android 12. |
| JPEG XL | Gallery’s Java reader opens supported static lossless Huffman-coded Modular images in sRGB or grayscale, up to 12 megapixels. The reader does not handle lossy images, animation, ANS entropy coding, or embedded ICC profiles. |
| SVG and SVGZ | Gallery’s own Java rasterizer handles static shapes and paths (including arcs), transforms, linear and centered radial gradients, clipping, common CSS selectors, local references, basic text, and embedded bitmap data. Scripts, network-loaded assets, filters, masks, patterns, animation, and advanced text layout are outside its coverage. |
| TIFF | First image from common strip-based RGB, RGBA, grayscale, or palette TIFFs. Supports uncompressed, PackBits, LZW, and Deflate strips. Tiled, fax-compressed, JPEG-compressed, and BigTIFF variants are outside this reader's coverage. |
| ICO and CUR | The largest available entry in PNG or a supported uncompressed Windows bitmap encoding. |
| TGA, PCX, QOI | Java decoding for common raw or RLE TGA, classic RLE PCX, and QOI. |
| PBM, PGM, PPM, PAM, farbfeld | Common monochrome, grayscale, RGB, and alpha variants. |
| PSD | Flattened 8-bit grayscale or RGB composite from a PSD with raw or PackBits data. Layer editing and PSB are outside this reader's coverage. |
| Camera RAW | A camera-generated thumbnail when Android's EXIF reader can extract one. Full RAW development is outside this app's scope. |
| Video | Android's local player. MP4 with H.264/AAC and WebM with VP8/Vorbis are common choices. MOV, MKV, 3GP, HEVC, VP9, AV1, and other combinations depend on the device’s container and codec support. |
