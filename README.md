# Frames

A camera app for Android (built for the Samsung Galaxy A33 5G) that shoots stills in
cinema aspect ratios and develops them like a frame of motion-picture film: a colour
look (3D LUT), halation, bloom, grain, lens softness, aberration and vignette. The
look is applied live in the viewfinder, and the photo is developed at full sensor
resolution with exactly the same GPU pipeline.

## Install on the phone

The ready-to-install APK is `dist/Frames-1.0.apk` (about 7 MB).

**Option A: USB (adb)**
1. On the phone: *Settings → About phone → Software information*, tap **Build number** 7 times.
2. *Settings → Developer options* → turn on **USB debugging**.
3. Plug the phone in, accept the "Allow USB debugging" prompt, then:
   ```bash
   adb install -r dist/Frames-1.0.apk
   ```

**Option B: copy the file**
Copy `dist/Frames-1.0.apk` to the phone (USB, cloud drive, etc.), open it in *My Files*
and allow *Install unknown apps* for My Files when asked.

The APK is signed with this computer's Android debug key. Updates built on the same
computer install over the top; a build from another computer needs the old app
uninstalled first.

## Using it

Hold the phone sideways. The UI is landscape; if you do shoot with the phone upright,
the photo comes out as a tall frame the right way up.

| Control | What it does |
|---|---|
| **LOOK** | Pick a look. Thumbnails show the current scene in each look. The last card imports your own `.cube` LUT; long-press an imported look to remove it. |
| **FRAME** | Aspect ratio: 2.76 Ultra 70, 2.39 Scope, 2.00 Univisium, 1.85 Flat, 1.78 (16:9), 1.66 European, 1.43 IMAX, 1.37 Academy. |
| **FILM** | Exposure (EV), look strength, grain, grain size, halation, bloom, vignette, softness, aberration, frame guides. Saved separately for each look; **RESET** restores the look's defaults. |
| **FLASH** | Off / Auto / On. |
| **LENS** | Back / front camera. |
| Shutter, volume keys | Take a photo. |
| Tap the viewfinder | Focus and meter there. Pinch to zoom; tap the `1.0×` readout to jump to 2×. |
| Thumbnail | Open the last photo in the gallery. |

Photos are saved to **DCIM/Frames** as JPEGs. The camera's EXIF data (exposure, ISO,
lens) is kept, and the look and frame are written into the image description.

## The looks

All looks are original grades made by `tools/lutgen/generate_luts.py`. Each one also
comes with its own grain, halation, bloom and vignette defaults, like a film stock.

| Look | Character |
|---|---|
| Natural | Gentle print film: soft contrast, warm highlights, calm greens. |
| Blockbuster | Teal shadows, orange skin. Big-budget action grade. |
| Tungsten | Night-time tungsten stock: cyan shadows, amber lights, strong halation. |
| Print | Classic theatrical release print: dense blacks, rich reds, warm light. |
| Bleach | Bleach bypass: silver, gritty, low saturation, hard contrast. |
| Muted | Low-contrast cinema negative: pastel colour, green-cyan shadows. |
| Golden | Sun-baked western: amber light, teal skies, dusty shadows. |
| Noir | High-contrast black and white with a red filter for dark skies. |
| Seventies | Faded 70s print: warm cast, creamy highlights, milky blacks. |
| Neon | Rain-soaked city nights: magenta and cyan, deep blue shadows. |
| Thriller | Cold modern thriller: cyan shadows, yellow-green light. |

### Your own LUTs

Any 3D `.cube` file works (1D `.cube` files and custom input domains are converted
on import). Use LUTs made for **Rec.709 / sRGB input**, the kind sold as "creative" or
"film emulation" LUTs for phone and photo editing. LUTs built for camera log footage
(LogC, S-Log3, V-Log…) expect a flat log image and will look far too contrasty here.

## How it works

```
camera (CameraX)
 ├─ preview stream ──▶ GL texture ──┐
 └─ 12 MP JPEG ──────▶ GL texture ──┤   same shaders (app/src/main/assets/shaders)
                                    ▼
   crop to frame + rotate upright (one matrix: FrameMath.kt)
   1. prefilter    highlights → small texture (thresholded before shrinking,
                   so small light sources keep their glow)
   2. blur A       tight Gaussian → halation (red-orange, as in film)
   3. blur B       wide Gaussian → bloom
   4. composite    lens (aberration, softness, vignette) → negative (halation,
                   bloom) → print (3D LUT) → grain (luminance-weighted, slightly
                   coloured, animated in the viewfinder)
```

The blur textures have a fixed size relative to the frame and grain is scaled to the
output width, so the viewfinder and the full-resolution photo match.

| Path | |
|---|---|
| `app/src/main/assets/shaders/` | The GLSL ES 3.00 shaders (shared with the desktop tool). |
| `app/src/main/assets/luts/` | Built-in looks (`.cube`) and `looks.json` with their film defaults. |
| `app/src/main/java/com/frames/camera/gl/` | Pipeline, live renderer, off-screen "darkroom", frame geometry. |
| `.../camera/CameraController.kt` | CameraX: preview into the GL texture, capture, focus, zoom, exposure. |
| `.../look/` | `.cube` parser, look repository, settings model. |
| `.../ui/` | Compose UI. |
| `tools/lutgen/generate_luts.py` | Builds the looks. Edit `LOOKS` and re-run to change them. |
| `tools/lutgen/preview_luts.py` | Contact sheet of every look on your own photos. |
| `tools/preview/render_photo.py` | Runs a photo through the real shaders on your computer. |

## Building

Requirements: JDK 17+ (Android Studio's bundled JBR works), Android SDK platform 37.

```bash
export JAVA_HOME=/opt/android-studio/jbr
./gradlew :app:testDebugUnitTest        # frame geometry + .cube parser tests
./gradlew :app:assembleRelease          # -> app/build/outputs/apk/release/app-release.apk
```

Or open the folder in Android Studio and press Run with the phone connected.

Desktop tools (Python 3):

```bash
pip install numpy pillow moderngl
python3 tools/lutgen/generate_luts.py                       # regenerate the looks
python3 tools/lutgen/preview_luts.py photo1.jpg photo2.jpg  # looks_sheet.jpg
python3 tools/preview/render_photo.py photo.jpg --look tungsten --ratio 2.39
```

## Limitations

- Samsung keeps its multi-frame processing (Night mode, HDR merging) for its own camera
  app. Like every third-party camera, Frames gets single-frame JPEGs, so low-light shots
  are noisier than the stock camera's. Grain hides a lot of that, but use the stock app
  for very dark scenes.
- Photos are ~12 MP before cropping (a 2.39 frame is 4000×1674).
- Stills only, no video.
# frames
