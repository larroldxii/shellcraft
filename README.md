# Shellcraft

Shellcraft makes printed art inserts for **clear iPod front shells**, on **Windows and Android**. The insert sits behind the clear shell, in front of the logic board, with cutouts for the screen and click wheel. You load a picture, position it, and export print-ready files at exact 1:1 size. It can also print stickers for the click wheel and centre button, and lift a subject out of a photo with on-device AI.

Supported models:

| Preset | Covers |
|---|---|
| iPod classic (6th / 6.5th / 7th gen) | 80 / 120 / 160 GB, 2007–2009 |
| iPod Video (5th / 5.5th gen) | 30 / 60 / 80 GB, 2005–2007 |

The Windows app is written in Rust with [Tauri](https://tauri.app): the cut geometry, the AI cut-out and every export (PDF, PNG, SVG) run in Rust; the window is a web page (`ui\`). The Android app is written in Kotlin with Jetpack Compose (`android\`). Both read and write the same projects, and both are checked against the same reference files (`tests\reference\`), so a design cuts and prints the same from either.

*iPod is a trademark of Apple Inc. Shellcraft is an independent project, not made by or affiliated with Apple.*

## Install

**[Download the newest version](https://github.com/larroldxii/shellcraft/releases/latest)**, or build it yourself (below):

| File | What it is |
|---|---|
| `Shellcraft-<version>-windows-setup.exe` | Windows installer. It also makes projects (`.shellcraft`, and `.ipodinsert` from the earlier version) open with a double-click. |
| `Shellcraft-<version>-windows.exe` | The same app as one file that runs without installing. |
| `Shellcraft-<version>-android.apk` | Android 8 or later. Opening the APK may first ask you to allow installing apps from your file manager or browser. |

## Making an insert

1. **Pick the model** at the top of the *Design* tab. Then choose the **Shape** on the *Fit* tab:
   - **Full face**: covers everything around the screen and the wheel, with a hole for each.
   - **Below screen only**: a panel that starts in a straight line under the screen, with an optional wheel hole. This is the common lower-panel insert.
     - Set **Panel top edge** to where your shell's lower recess begins (from the top of the face). Inside the metal frame the default is 55.5 mm, so the click-wheel hole opens through the panel's top edge. At full shell width it is 50.5 mm, measured from a photo of a clear-shell classic (roughly ±1 mm). Each width keeps its own value.
     - **Panel fits → Inside the metal frame** (the default) keeps the panel inside the opening of the metal mid-frame that holds the LCD and logic board. Defaults: 3.9 mm in from each side and a bottom edge at 100.6 mm (54.0 × 45.1 mm), adjustable with **Frame side margin** and **Frame bottom edge**. These come from the same photo, so check them with a fit test.
     - **Full shell width** fills the whole inside of the clear shell instead (59.8 mm wide).
     - If your insert sits behind the click-wheel assembly, turn off **Cut a hole for the click wheel**.
2. **Add pictures** with **Add image…**, from the web with **Link…**, or (on Windows) by dropping them on the preview (or beside it, for the piece being edited). On Android you can also **Share** a picture or a link to Shellcraft from your gallery, browser or another app. Each picture is a **layer**. See [Pictures from the web](#pictures-from-the-web).
   - The insert, the click wheel and the centre button each have their **own layers**. Switch with the **Insert / Click wheel / Centre button** buttons above the list, or click that piece in the preview.
   - A piece's first picture fills it; later ones come in at sticker size.
   - Reorder with ▲/▼, show or hide with the eye, rename by double-clicking (on Android: the pencil button), and use **Duplicate** or **Delete**. **Undo** (Ctrl+Z) takes back anything, deleting included.
   - **Text…** (Ctrl+T) adds words, with a font, colours and an outline. Change them later with **Edit text…**. The fonts are the ones your computer or phone has: a project looks the same on both until you edit its text on the other one.
   - The *Adjust* box changes a layer's **brightness, contrast and saturation**, or makes it black and white. The picture itself isn't changed, so you can always go back.
3. **Position the selected layer.** Click a picture in the preview to select it (the blue dashed box shows the selection).
   - Windows: drag to move, scroll to zoom (Shift for fine steps), Ctrl+scroll to rotate, arrow keys to nudge, double-click to fill.
   - Android: drag with one finger to move; use two fingers to zoom and rotate.
   - A dragged picture **snaps** to the middle, the cut lines, the bleed, the screen and the click wheel. Hold Alt to move it freely (Windows), or turn snapping off in the preview's menu.
   - The *Position* box has exact width, rotation and offset fields.
   - Zoom the preview itself with the − / + buttons (or Alt+scroll), and pan with the middle mouse button or Space+drag. On Android, press the button with four arrows to move the view instead of the picture, and press it again to go back.
   - A picture that fills its piece keeps filling it when you change the bleed, the panel's edges or other sizes.
   - The dark band around the edges is the **bleed**: it gets printed, then cut away.
   - The *Layers* box shows the print resolution. Aim for 300 DPI or more. Exporting with a picture below 150 DPI asks first, because it will look blurry.
4. **Print a fit test first** (**Fit-test PDF**) on plain paper, then cut it out and lay it in the shell.
   - Too tight → raise **Outline inset**.
   - Screen edge covered → raise **Screen cutout grow**.
   - Paper touching the wheel → raise **Wheel cutout grow**.
   - If the cut lines run into each other or past the edge, every export says so first.
   - Once it fits, press **Save this fit…** under *Saved fits*, and use it again in your next design.
5. **Export the print PDF** and print it at **100% / Actual size** (not "Fit to page"). The 50 mm bar on the sheet must measure exactly 50 mm. If it doesn't, open **Printer correction** on the *Print* tab and type what it measures: later sheets are scaled to make up for it. The correction is kept on this device, not in projects.
6. **Cut on the magenta lines.** A hobby knife and a steel ruler work for the outline and screen. For the wheel hole, a compass or circle cutter works best: put the point on the small cross at the wheel's centre.

On Android, exports and projects are saved to **Downloads › Shellcraft**. Exporting again replaces the earlier file. The **Share** button on the message sends the file to a printing app, Drive, email or your PC. **Print from this phone** opens Android's print screen with the sheet. Some printers shrink pages sent that way, so print a fit test first, check the 50 mm bar, and use **Printer correction** if it's off.

### Pictures from the web

Press **Link…** (Ctrl+L) and paste an address. It can be:
- the picture's own address (in a browser: right-click the picture, then *Copy image address*),
- the address of a page that shows it. Shellcraft downloads the picture the site picks for link previews, which can be smaller than the original,
- a Google or Bing image result.

On Windows you can also press **Ctrl+V** anywhere to paste a link or a copied picture, or drag a picture from a web page onto the preview.

The picture is downloaded once (up to 60 MB) and stored in the project, so the design keeps working if the page goes away. PNG, JPEG, WebP, BMP, GIF and TIFF work; SVG doesn't. HEIC and AVIF open on Android phones that support them (they're stored as JPEG or PNG, so the project still opens on Windows), but not on Windows. Some sites refuse downloads from apps, and Shellcraft says so: save the picture and add the file instead. Check the print resolution, since web pictures are often small.

### AI Cut-Out (stickers)

Select a photo layer and press **AI Cut-Out…** (Ctrl+K). The sticker is added to the same piece's layers, exactly where it was in the photo. The original is hidden, not deleted.
- **Tap the object** you want. Tap more of it to add to the selection. To leave areas out, right-click them (Windows) or switch to **Remove** and tap.
- Or press **Auto-select subject** and the AI finds the main subject.
- Adjust **Edge softness**, and add a white, black or custom **sticker outline**.

The AI runs on your computer or phone; nothing is uploaded. The models download once, the first time you use each mode, and are checked against their SHA-256:
- **Tap to select** ([MobileSAM](https://github.com/ChaoningZhang/MobileSAM) encoder with the [Segment Anything](https://github.com/facebookresearch/segment-anything) decoder): about 45 MB.
- **Auto-select subject** ([ISNet / DIS](https://github.com/xuebinqin/DIS)): about 180 MB.

They come from the [rembg](https://github.com/danielgatis/rembg) project's releases and run with [tract](https://github.com/sonos/tract) on Windows and [ONNX Runtime](https://onnxruntime.ai) on Android. On Windows, models the earlier Python version downloaded are used as they are.

### Click wheel and centre button pieces

You can also print stickers for the click wheel and centre button:
- **Click-wheel ring** (turn on *Print a click-wheel ring*): Ø37.6 mm with a Ø14.3 mm hole by default (the wheel is 38.0 mm). It's printed in a row under the insert.
- **Centre-button circle** (on by default): Ø13.2 mm (the button is about 13.7 mm). It's printed inside the wheel hole when there is one, since that area is waste anyway. Otherwise it goes in the row under the insert.

Each piece prints only its own layers, so nothing on the insert spills onto the wheel or button, and the other way round. A piece with no layers prints blank, or in the background colour if you've set one. When the wheel ring is on, the preview hides the wheel's printed labels, because the sticker covers them.

### Transparency

- **Background → Transparent** (the default): nothing is printed where your picture doesn't cover. The PNG stays see-through there.
- **All artwork** opacity fades everything at once, so the iPod's insides show through. This is most useful on clear film. Each layer also has its own opacity.
- **Preview → iPod look → Clear** shows a see-through shell, the board and the click-wheel flex. **Click wheel** switches the wheel between white and black.

### Several designs on one sheet

**Print › Other designs on this sheet** adds saved projects to the print PDF, each with its own shape, fit and number of copies. Shellcraft arranges them and tells you if they don't all fit. The paper, cut lines and mirroring come from the open design. The list lasts until you close the app; it isn't saved in the project.

### Projects

*Save* writes a `.shellcraft` project with every layer, the options and any geometry edits. Each picture (AI cut-outs included) is stored inside the project once, so a project keeps working after the photos are moved, and opens on a phone too. `.ipodinsert` projects from the earlier Python version (iPod Insert Designer) open as well; on Windows their pictures are found by their saved path or next to the project, and **Save** makes a new `.shellcraft` file instead of replacing the old one. A phone can't look there, so open an old project on Windows and save it as `.shellcraft` to take it along with its pictures.

The app remembers your print settings, preview look and last folder between launches (opening a project doesn't change the print settings), and asks before closing with unsaved changes. On Windows, recent projects are in the **⋯** menu and on the empty start screen, and a copy of the unsaved design is kept while you work: if the app or the computer crashes, Shellcraft offers to bring it back the next time it starts. On Android there's nothing to ask: the design is kept as you left it, saved or not, until you open or start another one.

### Exports

| Export | What it is | Use it for |
|---|---|---|
| Print PDF | 1:1 sheet (Letter or A4) with up to 12 copies of each design, cut lines, optional crop marks and a calibration ruler | Home printer + knife |
| Fit-Test PDF | Cut lines only, no artwork | Checking the fit before spending ink |
| PNG | Artwork plus bleed at 300/600/1200 DPI with DPI metadata, transparent outside the insert and inside the holes. The cut lines can be drawn on it too | Cutting machines, print shops, other editors |
| SVG cut file | Cut paths in real millimetres (outline, screen, wheel hole, wheel ring, centre button), with an optional artwork layer | Cricut, Silhouette, laser cutters, Inkscape or Illustrator |

The PNG and SVG share the same canvas: outline plus bleed, with the origin at its top-left. They line up if you import both at the same position.

**Printing on transparency film?** Turn on **Mirror**. Print on the rough side, and put the printed side toward the logic board so the ink is protected. Home printers have no white ink, so film inserts are see-through.

**Materials people have used:** glossy photo paper covered with a laminating sheet. That one is reported working in a 7th-gen clear shell, and it's easy to swap designs. Keep the insert thin so the shell still closes and the wheel doesn't bind.

## Build it

For the Windows app you need Rust (https://rustup.rs, MSVC toolchain) and the Tauri CLI:

```
cargo install tauri-cli --version "^2" --locked
```

- **Windows:** `powershell -ExecutionPolicy Bypass -File scripts\build-windows.ps1` puts the installer and the standalone exe in `dist\`.
- **Android:** needs a JDK 17 or later and the Android SDK (no Rust). Then `powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1` puts the APK in `dist\` (add `-Emulator` to include x86_64 for the emulator). The first run makes a signing key in `signing\`: keep it safe and private, because Android only installs an update over the app when it's signed with the same key.
- **Try it while developing:** `cargo run -p shellcraft` (Windows), or open `android\` in Android Studio. The Android checks leave pictures of its screens and exports in `android\app\build\test-output`.

| Folder | What's in it |
|---|---|
| `core\` | The engine: cut geometry (`geometry.rs`), projects (`project.rs`), the unsaved design's copy (`recovery.rs`), the PDF (`pdf.rs`), PNG (`raster.rs`) and SVG (`svg.rs`) exports, pictures from links (`fetch.rs`) and the AI cut-out (`cutout.rs`) |
| `app\` | The Windows app (`src\lib.rs`), its settings and icons |
| `ui\` | The Windows app's window: `index.html`, `styles.css` and `js\` (the preview is `preview.js`) |
| `android\` | The Android app: the engine (`core\`), the state (`Editor.kt`) and the screens (`ui\`), under `app\src\main\java\com\shellcraft\studio` |

**Checks.** GitHub runs these on every push and pull request (`.github\workflows\ci.yml`):

| Command | What it checks |
|---|---|
| `cargo test -p shellcraft-core` | The engine, also against reference output from the earlier Python version (shapes, PNG, SVG) |
| `node --test tests/ui.test.mjs` | The preview's maths, and that both apps have the same version number |
| `gradlew testDebugUnitTest` in `android\` | The Android app's engine and screens |

`tests\reference\shared.json` holds colour, sheet and snapping results that both apps must match.

These are run by hand. `core\examples\cutout_parity.rs` compares the AI cut-out's masks with the Python version's. Starting the app with `SHELLCRAFT_SELFTEST=<folder>` (holding `photo.jpg`, `sticker.png` and an old `A.ipodinsert` project) runs `ui\js\selftest.js`, which clicks, drags, pinches and cuts out through the app and exports everything into `<folder>\out` (its link checks need the internet). It ends with an unsaved change: kill the app then, and the next run checks that the design comes back. `cargo run -p shellcraft-core --example fetch_link -- <link>` tries a link from the command line.

## Geometry and sources

All values are in mm, seen from the front, measured from the top-left corner of the face. Every value can be edited under **Fit › Model geometry (advanced)**.

| | iPod classic | iPod Video 5G | Source |
|---|---|---|---|
| Face | 61.8 × 103.5, R6.0 | 61.8 × 103.5, R6.0 | Apple drawings |
| Screen window | 52.0 × 39.5 at (4.90, 4.89), R1.4 | 52.42 × 39.94 at (4.69, 4.69), R1.6 | Apple drawings (labelled sizes; positions and radii measured) |
| Click wheel | Ø38.0, centre (30.90, 73.06) | Ø38.1 opening, centre (30.90, 73.07) | Apple drawings |
| Centre button | Ø13.7 | Ø13.7 | Apple drawings |
| LCD pixel area (preview only) | 49.92 × 37.44, centred | same | 320 × 240 px at Apple's 0.156 mm dot pitch |
| **Insert outline** | 59.8 × 102.5, R5.0 at (1.0, 0.5) | same | Community insert reported to fit a 7th-gen clear shell. **Not from Apple.** |
| **Wheel cutout** | Ø38.5 | Ø38.6 | Wheel opening + 0.25 mm clearance per side |
| **Below-screen top edge**, inside the frame | 55.5 | 55.5 | Set from an iPod Video build. Not checked on a classic |
| **Below-screen top edge**, full shell width | 50.5 | 50.5 | Measured from a photo of a clear-shell classic (about ±1 mm). Not checked on a 5G |
| **Metal-frame opening** (below-screen panel) | 3.9 mm side margins, bottom at 100.6, R2.5 | same | Same photo: the area the insert's art filled inside the frame rim (about ±1 mm). Not checked on a 5G |

The Apple values come from the dimensional drawings in Apple's *Case Design Guidelines for Apple Devices* (Release R11):
- Fig. 3-53 and 3-54: iPod classic 160 GB and 80 GB
- Fig. 3-55 and 3-56: iPod 5th generation 60/80 GB and 30 GB

They were measured from the PDF's vector paths and match the labelled dimensions on the drawings.

**How sure each value is:**
- **Screen and wheel positions:** high confidence; they come straight from Apple's drawings.
- **Insert outline:** less certain. Aftermarket clear shells vary, and the inside of the 5G shell wasn't measured. That's why the fit test and the *Outline inset* control exist.
- **LCD pixel area:** assumed to sit in the centre of the window. It's only used to draw the preview.

## License

Shellcraft is free and open source under the [MIT License](LICENSE). The AI models it downloads have their own licenses; see their projects linked above.
