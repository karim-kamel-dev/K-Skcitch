# K-Skcitch (GreaseSketch)

An Android app for drawing 2D animation inside a 3D scene, in the spirit of Blender's Grease
Pencil, built for a touch screen. The drawing engine is a single HTML page
(`app/src/main/assets/index.html`) inside a WebView.

**Status: early version, incomplete.** The canvas, frames, strokes, layers and onion skin work.
It is a prototype: some tools are missing, and nothing has been tested beyond the author's own
tablet.

## What it can do

- Draw freehand strokes on a 2D canvas that sits in a 3D scene, so a drawing can be seen from the
  camera's point of view.
- Frames, layers and strokes, with onion skin for the frames around the current one.
- Basic drawing tools and colour, sized for a finger or a stylus.
- Export what you drew.

## What it cannot do

- No project files: nothing is saved between sessions except the export.
- No timeline playback beyond stepping between frames, no interpolation, no rigging.
- No pressure sensitivity.
- No automated tests.
- English only.

## How to run

Build the APK with the Android SDK 34 and JDK 17:

```
./gradlew assembleDebug
```

Install `app/build/outputs/apk/debug/app-debug.apk`. `.github/workflows/build-apk.yml` does the
same build in GitHub Actions and attaches the APK to a pre-release.

The drawing engine alone can be opened in a desktop browser by loading
`app/src/main/assets/index.html`.

## Licence

MIT, see [LICENSE](LICENSE).
