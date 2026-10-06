# Premium, high-fidelity yet performant UI in Jetpack Compose ("Glass on paper") — state as of October 2026

Scope: libraries, platform APIs and techniques for frosted glass over a paper-texture background, a glass dock with a Scan orb, border-beam animation, circular reveal, spring and shared-element motion, haptics and typography in Compose. Also performance tooling, and 2025–2026 premium-UI trends and the critiques of them. Research date: 2026-10-06. Version and date facts come from release pages and Maven metadata fetched on that date. Small summarisation errors are possible where a page did not show the year, and these are flagged.

Version snapshot (verified Oct 2026):

| Component | Latest stable | Date | Notes |
|---|---|---|---|
| Compose UI / Animation (core) | 1.12.1 | 2026-09-09 | 1.12.0 released 2026-08-12. 1.13.0-alpha03 released 2026-09-09 |
| Compose BOM (April release) | 2026-04.01 (Compose 1.11.0) | 2026-04-22 | Compose 1.12 needs compileSdk 37 |
| Compose Material3 | 1.4.0 stable; 1.5.0-alpha29 | alpha29 2026-09-23 | Most Expressive APIs are still experimental in stable |
| androidx.graphics:graphics-shapes | 1.1.0 | 2025-10-22 | RoundedPolygon / Morph |
| Haze (chrisbanes) | 2.0.1 | 2026-09-29 | 2.0.0 released 2026-09-22 (redesign). 1.7.3 is legacy |
| Kyant0 Backdrop (liquid glass) | 2.0.1 | Maven updated 2026-08-26 | Apache-2.0 |
| lottie-compose | 6.7.1 | 2025-10-31 | No release in about 11 months |
| rive-android | 11.14.0 | 2026-10-06 | Large native library |
| JankStats (metrics-performance) | 1.0.0 | 2025-10-08 | Stable |

---

## 1. Backdrop blur / glass in Compose (Haze, Modifier.blur, RenderEffect, AGSL liquid glass, built-in options)

### Takeaway
Haze 2.0.1 (29 Sep 2026, Apache-2.0, no Play Services) is the mature choice for frosted glass. It splits into a stable typed `haze-blur` module and an experimental `haze-glass` module (refraction, depth blur, lighting). Real backdrop blur needs API 31+. On API 26–30, Haze by default falls back to a translucent scrim. Refraction / "liquid glass" (Haze Glass or Kyant0 Backdrop `lens`) needs RuntimeShader, so API 33+ in practice. Neither Material 3 nor stable Compose 1.12 has a built-in backdrop blur or glass. Compose 1.13 alphas add progressive `Modifier.blur {}` and blur properties for Dialog and Popup windows.

### Cited Findings
**Haze: versions and architecture**
- Haze releases: 2.0.1 (Sep 29), 2.0.0 (Sep 22), 2.0.0-rc02 (Sep 18), rc01 (Sep 13), beta03 (Sep 7), beta02 / 1.7.3 (Aug 27), beta01 (Aug 20), all in 2026 — [Haze releases](https://github.com/chrisbanes/haze/releases); dates confirmed in [Haze CHANGELOG](https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md)
- Haze 2.0.0 (2026-09-22) is a "major architectural redesign" with "typed, modular visual effects":
  - a separate `haze-blur` artifact with a typed `Modifier.hazeBlur`;
  - an experimental `haze-glass` artifact with refraction, depth blur and lighting;
  - optional `haze-blur-material3` and `haze-glass-material3` artifacts.

  The old mutable `Modifier.hazeEffect` DSL is replaced. "Styles are immutable, replayable configurations; rendering resources are owned by their modifier nodes." — [Haze CHANGELOG](https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md)
- Haze 2.0.0 builds against Kotlin 2.4.20, Compose Multiplatform 1.12.0 and Jetpack Compose 1.12.1. 2.0.1 updates to CMP 1.12.1 and AndroidX Core 1.19.1 — [Haze CHANGELOG](https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md)
- Haze 2.0.1 fixes:
  - glass styles now follow the system light/dark appearance;
  - "unnecessary effect redraws during screen transitions" are fixed;
  - "blur capture layer flickering during transitions like bottom sheet opening" is fixed;
  - `HazePerformanceMode.Default` now selects a fixed `Balanced` profile, and `Adaptive` is deprecated.

  — [Haze CHANGELOG](https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md)
- Haze 2.0 adds `HazeInput.Content`, `HazeInput.Sources` and `HazeInput.Backdrop` to choose the effect's input explicitly. beta03 added "`HazeInput.Backdrop` with portable fallback and experimental native Android 17 QPR2 backend", plus `GlassAccessibilitySettings` for reduced transparency and increased contrast — [Haze CHANGELOG](https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md)
- Haze 2.0 betas include:
  - built-in `GlassStyle.regular` and `GlassStyle.clear`;
  - `RefractionProfile.Edge(width)`;
  - Clear Glass "calibrated against iOS 27 captures";
  - CameraX / Kamera samples for processing a live preview.

  — [Haze CHANGELOG](https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md)
- Haze 1.x history:
  - 1.5.0 (2025-03-06) added an optimised progressive-blur shader and `HazeProgressive.Brush` custom masks;
  - 1.6.0 (2025-05-12) stated "Haze now supports blurring for all versions of Android, using RenderScript underneath" and added foreground (content) blur;
  - 1.7.0 (2025-11-10) optimised noise-texture handling and was billed as "the last of the v1.x releases".

  — [Haze CHANGELOG](https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md)

**Haze: behaviour per API level**
- API 33+ works without workarounds. API 31–32 need workarounds: "linear gradient HazeProgressive effects are implemented by drawing the effect multiple times" in full-resolution quality, while downsampled tiers use masking, which performs better — [Haze platforms](https://chrisbanes.github.io/haze/latest/blur/platforms/)
- On Android 12, a manual invalidation mechanism based on ViewTreeObserver pre-draw re-enables blur. It "will trigger more invalidations than what is really needed" — [Haze platforms](https://chrisbanes.github.io/haze/latest/blur/platforms/)
- API 30 and lower: "Blurring is disabled by default, falling back to a scrim effect" (a translucent overlay). An optional RenderScript blur exists but is experimental, off by default and "quite slow", because content must be copied in and out. Updates look "laggy" because "Haze will only ever process one frame at a time" — [Haze platforms](https://chrisbanes.github.io/haze/latest/blur/platforms/)
  - Contradiction note: the 1.6.0 changelog line ("supports blurring for all versions of Android") reads stronger than the current platform docs. In current docs, RenderScript blur is opt-in and experimental.

**Haze: measured performance (Haze's own Macrobenchmark-style numbers, release builds, measured 12–18 Sep 2026)**
- Pixel 8a (Android 17, 60 Hz), blur workload, P90 CPU frame duration / overrun (negative = headroom):

  | Mode | Stable source | Changing source |
  |---|---|---|
  | Quality | 4.60 ms / −6.85 ms | 5.49 ms / −4.91 ms |
  | Balanced | 4.67 ms / −6.93 ms | 5.35 ms / −5.50 ms |
  | Performance | 4.58 ms / −7.02 ms | 5.47 ms / −5.70 ms |

  — [Haze benchmark results](https://github.com/chrisbanes/haze/blob/main/docs/benchmark-results.md)
- Pixel 8a, Glass workload, changing source: 4.45 ms (Quality), 4.27 ms (Balanced), 4.08 ms (Performance). Peak GPU memory was 110,226 KB in Quality and 100,148 KB in Performance, "roughly 9% less" — [Haze benchmark results](https://github.com/chrisbanes/haze/blob/main/docs/benchmark-results.md); [Haze performance](https://chrisbanes.github.io/haze/latest/performance/)
- Pixel 6 (Android 17, 60 Hz), representative workloads, P90 CPU:

  | Workload | P90 CPU |
  |---|---|
  | Steady state, 1 effect | 5.6 ms |
  | Steady state, 9 effects | 8.1 ms |
  | Product pager | 7.5 ms |
  | Animated timeline | 11.2 ms |

  Glass quality fraction 0 gave 3.17 ms against 4.74 ms at 1.0 (Quality) — [Haze benchmark results](https://github.com/chrisbanes/haze/blob/main/docs/benchmark-results.md)
- The native Android 17 Backdrop input showed "23–46% higher CPU frame P90 than Sources" (10–46% across workloads in the results file). In other words, the native path is not yet faster — [Haze performance](https://chrisbanes.github.io/haze/latest/performance/); [Haze benchmark results](https://github.com/chrisbanes/haze/blob/main/docs/benchmark-results.md)
- Haze's performance guidance:
  - reduce the affected area and unnecessary effects first;
  - try lower quality modes before simplifying the styling;
  - "keep unrelated animations outside captured sources";
  - use masks instead of progressive blur when you only need an opacity fade;
  - start with `expandLayerBounds` and `GlassStyle.regular`;
  - measure on physical devices in release builds.

  — [Haze performance](https://chrisbanes.github.io/haze/latest/performance/)

**Haze Glass (experimental)**
- Haze Glass combines refraction-driven distortion, depth blur, specular highlights, Fresnel / ambient edge lift and tint, with optional chromatic aberration and surface profiles (Circle, Squircle, Lip, Concave). Where full support is missing, fallbacks keep "tint, alpha, and rounded shape" and drop refraction, blur and progressive optics. The native Backdrop path needs a process-wide flag that defaults to false — [Haze Glass docs](https://github.com/chrisbanes/haze/blob/main/docs/effects/glass.md)
- `LocalGlassAccessibilitySettings` supports three preferences: "Reduced Transparency reduces the authored blur contribution. Increased Contrast and Show Borders enforce a visible edge." — [Haze Glass docs](https://github.com/chrisbanes/haze/blob/main/docs/effects/glass.md)

**Kyant0 Backdrop ("AndroidLiquidGlass")**
- Compose Multiplatform library `io.github.kyant0:backdrop`. It "can draw a copy of the background (backdrop) to a foreground with various effects" for a liquid-glass look. It ships low-level primitives only ("does not include any high-level components"); its samples include LiquidButton, Toggle, Slider and BottomTabs. Apache-2.0, about 4.1k stars, 36 open issues — [AndroidLiquidGlass repo](https://github.com/Kyant0/AndroidLiquidGlass); [Backdrop docs](https://kyant.gitbook.io/backdrop)
- Latest on Maven Central: 2.0.1. Version history: 1.0.0-rc02 … 1.0.6, 2.0.0-alpha01–03, 2.0.0-rc01, 2.0.0, 2.0.1. Metadata last updated 2026-08-26 — [Maven metadata](https://repo1.maven.org/maven2/io/github/kyant0/backdrop/maven-metadata.xml)
- Effects:
  - colour filter, opacity, `colorControls`, `vibrancy()` ("Multiply saturation with 1.5"), exposure;
  - `blur(radius, edgeTreatment)`;
  - `lens(refractionHeight, refractionAmount, depthEffect, chromaticAberration)`, Android 13+;
  - gamma adjustment, Android 13+;
  - custom RuntimeShader effects, Android 13+.

  Overall: "They only take effect with Android 12 and above" — [Backdrop effects](https://kyant.gitbook.io/backdrop/api/backdrop-effects)
- The FAQ documents a known SIGSEGV crash signature, with a tutorial link, and says effects need `Modifier.layerBackdrop(...)` — [Backdrop FAQ](https://kyant.gitbook.io/backdrop/faq)

**Built-in Compose and platform options**
- `Modifier.blur(radiusX, radiusY, edgeTreatment)` blurs the composable's own content (foreground), not the backdrop. "The blur effect is only supported on Android 12 and later. Attempts to use this modifier on older Android versions are ignored." — [Compose: customize images](https://developer.android.com/develop/ui/compose/graphics/images/customize)
- Compose UI 1.13.0-alpha03 (2026-09-09): "Added `Modifier.blur { ... }` API to support progressive blurs (e.g., gradients and custom shaders)". 1.13.0-alpha01 (2026-08-12): "Added `blurBehindRadius`, `backgroundBlurRadius`, `scrimAlpha`, and `windowShape` properties to `DialogProperties`, as well as `blurBehindRadius` and `scrimAlpha` to `PopupProperties`." — [Compose UI release notes](https://developer.android.com/jetpack/androidx/releases/compose-ui)
  - An earlier summary of the same page attributed the progressive blur to alpha01. The verbatim-quote pass says alpha03. Treat it as 1.13 alpha either way.
- Material3 release notes (stable 1.4.0, 1.5.0-alpha29 dated 2026-09-23) mention no blur or glass APIs — [Compose Material3 releases](https://developer.android.com/jetpack/androidx/releases/compose-material3)
- AGSL: `RuntimeShader` can be a `Paint` shader (Compose: `ShaderBrush(RuntimeShader)`) or a `RenderEffect` via `RenderEffect.createRuntimeShaderEffect`. The RenderEffect path "is more expensive than drawing a custom View". "Your shader code is called for each drawn pixel". Shaders compile at `RuntimeShader` construction, so create once and update uniforms per frame — [Using AGSL](https://developer.android.com/develop/ui/views/graphics/agsl/using-agsl)
- Window-level blur, a related platform feature: "Cross-window blurring is an expensive operation, so it's supported only on selected devices". "Avoid blur radii higher than 150 px". The system "might temporarily disable window blurs at runtime, for example, during battery saving mode". "Lower-end devices might not be able to handle the extra load, which can cause dropped frames." Apps should check `WindowManager#isCrossWindowBlurEnabled()` and listen with `addCrossWindowBlurEnabledListener()`. When blur is off, raise background opacity or the dim amount — [AOSP window blurs](https://source.android.com/docs/core/display/window-blurs)
- Other community libraries: skydoves/Cloudy (RenderEffect on 31+, native C++/NEON CPU blur on 30 and below) and NadeemIqbal/liquid-glass (claims quality tiers for low-end devices). These are only seen via aggregators and were not evaluated — [Cloudy on klibs](https://klibs.io/project/skydoves/Cloudy); [liquid-glass on klibs](https://klibs.io/project/NadeemIqbal/liquid-glass)

### Inferences
- **Recommended stack:** use Haze 2.0.1 `haze-blur` for the dock, top bars and sheets. It is Apache-2.0, pure Kotlin/Compose and fine for `foss`. It forces Kotlin 2.4.20, Compose 1.12.x and compileSdk 37, which should match the rest of the stack anyway.
  - Use `haze-glass` or Kyant Backdrop `lens` only for the single 80 dp Scan orb, and perhaps the dock rim, where refraction reads as "premium". Both are newer, and Haze Glass is explicitly experimental, so isolate them behind your own `GlassSurface` composable so the backend can be swapped.
- **Fallback tiers to implement** (see the sketch after this list):
  - API 33+: full glass (blur + refraction).
  - API 31–32: blur only, avoiding full-resolution progressive blur because of the multi-draw workaround.
  - API 26–30: no blur. Use a "frosted" stand-in: high-opacity tinted fill (about 80–90 %), the same noise grain, a 1 dp light rim and a soft shadow. This is the scrim fallback Haze already does, plus noise and a rim.
  - Battery saver, reduce transparency or the low-end tier also drop to the API 26–30 style.
  - Note that the `isCrossWindowBlurEnabled` signal covers window blur only. In-app RenderEffect blur is not auto-disabled, so the app must check `PowerManager.isPowerSaveMode` itself.
- **Budget check:** Pixel 6 numbers (5.6 ms P90 CPU for one effect, 8.1 ms for nine) fit a 60 Hz 16.7 ms budget with room. They would be tight at 120 Hz (8.3 ms) for animated screens like "animated timeline" (11.2 ms). Keep the number of simultaneous blurred surfaces small (dock + 1 sheet). Never blur over the live camera preview at full quality. Prefer `Performance` mode on the camera screen.
- **Biggest practical risk:** transitions. Haze's own 2.0.1 fixes for flicker and redraws during transitions suggest glass + shared elements + bottom sheets need explicit testing.

A minimal sketch of the tier selection (assumed names, not a library API):

```kotlin
enum class GlassTier { Full, BlurOnly, Frosted }

fun glassTier(sdk: Int, powerSave: Boolean, reduceTransparency: Boolean, lowEnd: Boolean) = when {
    powerSave || reduceTransparency || lowEnd || sdk < 31 -> GlassTier.Frosted
    sdk < 33 -> GlassTier.BlurOnly
    else -> GlassTier.Full
}
```

### Gaps
- There are no published Haze or Backdrop numbers for low-end Mali GPUs (for example a Galaxy A15/A25 class), for the Xclipse 530 in the Galaxy A55, or for 120 Hz. Haze's tables are CPU frame time at 60 Hz on Pixel 6 and 8a, and GPU time is not reported. OpenScanner must measure itself.
- Haze Glass's minimum API is not stated explicitly. It uses RuntimeShader, which implies API 33+.
- Kyant Backdrop 2.x release notes and its performance were not retrieved.
- No primary Android documentation was found for the "Android 17 QPR2" native backdrop API that Haze references.

---

## 2. Procedural paper texture and grain: AGSL vs pre-baked, dithering, keeping it static

### Takeaway
For minSdk 26, the universal and cheapest approach is a pre-baked texture. Generate (or ship) a small tileable noise or fibre bitmap once, then draw it through a repeated `ImageShader` / `ShaderBrush` inside `drawWithCache`, on a layer whose draw lambda reads no animated state. AGSL is API 33+ only and costs per pixel on every redraw. Use it only if the texture must be resolution-perfect or animated. Grain itself acts as a dither and hides banding in dark gradients.

### Cited Findings
- AGSL `RuntimeShader` runs "for each drawn pixel". Shaders should be created once (compiled at construction) and only uniforms updated — [Using AGSL](https://developer.android.com/develop/ui/views/graphics/agsl/using-agsl)
- Kyant Backdrop and Haze note that RuntimeShader effects need Android 13+ — [Backdrop effects](https://kyant.gitbook.io/backdrop/api/backdrop-effects)
- Haze optimised its own noise-texture handling on Android in 1.7.0, and noise is a first-class `HazeBlurStyle` property (blur radius, tint, noise) — [Haze CHANGELOG](https://github.com/chrisbanes/haze/blob/main/CHANGELOG.md); [Haze blur docs](https://chrisbanes.github.io/haze/latest/blur/)
- Kirill Grouchnikov's frosted-glass Skia shader (Compose Desktop) breaks up radial-gradient banding by compositing fractal noise as luminance: `noiseLuminance = dot(n.rgb, vec3(0.2126, 0.7152, 0.0722))`. It merges blur, gradient, noise and shadow into "a single composite shader" instead of several passes — [Pushing Pixels](https://www.pushing-pixels.org/2022/04/09/shader-based-render-effects-in-compose-desktop-with-skia.html)
- Dithering breaks banding by adding calibrated noise before quantisation. Film grain or sensor noise acts as a built-in dither — [Game Developer: banding and dithering](https://www.gamedeveloper.com/design/banding-and-dithering)
- Compose phase rules:
  - `drawBehind` and `graphicsLayer {}` lambdas skip composition and layout and go "straight to the draw phase";
  - lambda modifiers defer state reads;
  - `remember` caches expensive work.

  — [Compose performance best practices](https://developer.android.com/develop/ui/compose/performance/bestpractices)
- Compose UI 1.12.0 replaced `Modifier.meshGradient` with a hardware-accelerated `MeshGradientPainter` (`Canvas.drawMesh`). It also preserves non-sRGB colour spaces (Display P3) on API 29+ — [Compose UI release notes](https://developer.android.com/jetpack/androidx/releases/compose-ui) (from a page summary; not verbatim-verified)

### Inferences
- Recipe for "photo-like paper" (an engineering inference, not measured):
  1. Pre-generate on a background dispatcher, or bake at build time into `res/drawable-nodpi`, a 256–512 px tileable fibre/relief + grain bitmap, in light and dark variants. A one-time CPU cost of about a few ms.
  2. Draw it full-screen with `Modifier.drawWithCache { val brush = ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated)); onDrawBehind { drawRect(brush) } }`.
  3. Draw the soft light falloff as a radial gradient on top.
  4. Put the background in its own `graphicsLayer` (its own RenderNode), so foreground animations and Haze capture do not re-record it. Its draw lambda must read no animated state.
- An AGSL version (API 33+) could compute fibres and grain procedurally and be resolution-independent. But each invalidation re-runs the shader over every screen pixel, and Haze captures the background as a blur source. That is extra per-frame GPU work for no visible gain over a tile. Not recommended as the default.
- Dark-theme banding: add ±1/255 grain in the same layer, or bake grain into the gradient bitmap. Avoid wide, low-contrast gradients drawn without noise. Requesting a P3 / 10-bit surface is possible but not needed if grain is present.
- Keep the grain static. Animated grain prevents the GPU from idling and is expensive on battery.

### Gaps
- No measured numbers were found for AGSL full-screen noise cost on mid or low-end Android GPUs, or for an ImageShader-tile vs AGSL comparison.
- Whether Compose's gradient brushes enable Paint dithering by default on Android was not verified.

---

## 3. Animations: springs, MotionScheme, shape morphing, shared elements, predictive back, circular reveal, border beam, Lottie vs Rive

### Takeaway
Native Compose covers almost all of this direction:
- springs via `spring()`, `Animatable` and `updateTransition`;
- Material 3 Expressive `MotionScheme` (still experimental via `MaterialExpressiveTheme`);
- `graphics-shapes` 1.1.0 morphing;
- shared elements, stable since Compose 1.10 (3 Dec 2025), with visual debugging in 1.11 and more control in 1.12;
- `PredictiveBackHandler`.

Circular reveal and the border beam have no built-in API. They are cheap to hand-roll in the draw phase. Prefer native Compose over Lottie or Rive. Lottie (6.7.1, Oct 2025) is fine for an occasional illustration. Rive (11.14.0, Oct 2026) adds about 5–6 MB of download per device.

### Cited Findings
- Compose Animation 1.10.0 (2025-12-03): "Shared transition APIs are now stable." 1.10 also added dynamic enable/disable of shared elements, `Modifier.skipToLookaheadPosition`, and initial velocity for fling-initiated shared transitions — [Compose Animation release notes](https://developer.android.com/jetpack/androidx/releases/compose-animation)
- Compose Animation 1.11.0 (2026-04-22) added `LookaheadAnimationVisualDebugging`. It shows "target bounds, the trajectory of the bounds animation, number of matches found, whether the transition is active". `SeekableTransitionState` now handles off-thread state changes — [Compose Animation release notes](https://developer.android.com/jetpack/androidx/releases/compose-animation); [Compose April '26 blog](https://android-developers.googleblog.com/2026/04/jetpack-compose-april-2026-updates.html)
- Compose Animation 1.12.0 (2026-08-12) added:
  - `CapturedAnimatedVisibility`, which "immediately disposes child composition on exit and animates the last rendered frame via a GraphicsLayer";
  - `permitTransformDuringDeferredTransition` on `SharedContentConfig`;
  - removal of `ExperimentalAnimatableApi`.

  Latest is 1.12.1 (2026-09-09), with 1.13.0-alpha03 (2026-09-09) — [Compose Animation release notes](https://developer.android.com/jetpack/androidx/releases/compose-animation)
- The Compose 1.10 (Dec '25) release enabled pausable composition in lazy prefetch by default, "designed to significantly reduce jank" — [Compose Dec '25 blog](https://android-developers.googleblog.com/2025/12/whats-new-in-jetpack-compose-december.html)
- `MotionScheme` "provides all the FiniteAnimationSpecs for a MaterialTheme". The built-ins are `standardMotionScheme` and `expressiveMotionScheme`, with specs such as `defaultSpatialSpec`, `fastSpatialSpec` and effects specs — [MotionScheme reference](https://developer.android.com/reference/kotlin/androidx/compose/material3/MotionScheme)
- Material3 status:
  - Stable 1.4.0 keeps Expressive APIs under `@ExperimentalMaterial3ExpressiveApi`.
  - The 1.5.0 alphas promoted FloatingToolbar and ButtonGroup (alpha22), Expressive buttons, FAB / FAB menu and toggle buttons (alpha19), and flexible top app bars (alpha23).
  - `MaterialExpressiveTheme`, shape-morphing components and `LoadingIndicator` remain experimental.
  - `MotionScheme` access moves to `MaterialTheme.motionScheme`.

  — [Compose Material3 releases](https://developer.android.com/jetpack/androidx/releases/compose-material3)
  - Date caveat: the release page lists 1.4.0 next to a 2026-09-23 date, but the Dec '25 Compose release already contained "version 1.4 of Material 3" — [Compose Dec '25 blog](https://android-developers.googleblog.com/2025/12/whats-new-in-jetpack-compose-december.html)
- `androidx.graphics:graphics-shapes` 1.1.0 (2025-10-22, API 21+) provides `RoundedPolygon` (with smoothing), `Morph`, and SVG path import via `SvgPathParser`. 1.1.0 improved feature mapping "for natural morphs" — [androidx.graphics releases](https://developer.android.com/jetpack/androidx/releases/graphics)
- Predictive back:
  - "Starting with Android 15, the developer option for predictive back animations is no longer available". Back-to-home, cross-task and cross-activity animations appear for opted-in apps.
  - Compose offers `PredictiveBackHandler` with a `Flow<BackEventCompat>` of progress (activity-compose 1.8.0+).
  - Navigation Compose 2.8.0+ cross-fades automatically.
  - Intercepting back at the root activity disables the back-to-home animation.

  — [Predictive back guide](https://developer.android.com/guide/navigation/predictive-back-gesture); [Compose predictive back setup](https://developer.android.com/develop/ui/compose/system/predictive-back-setup)
- Phase-deferral rules for cheap animation: animated colour via `drawBehind` skips composition and layout. Offsets via `Modifier.offset {}` skip composition — [Compose performance best practices](https://developer.android.com/develop/ui/compose/performance/bestpractices)
- Lottie:
  - Latest `lottie-compose` is 6.7.1, Maven last updated 2025-10-31 (the GitHub page shows "Oct 31" without a year). 6.7.0 added "Initial support for 3D animations", and 6.7.1 guards against huge Bitmap creation — [Lottie Maven metadata](https://repo1.maven.org/maven2/com/airbnb/android/lottie-compose/maven-metadata.xml); [Lottie releases](https://github.com/airbnb/lottie-android/releases)
- Rive:
  - Latest `rive-android` is 11.14.0, Maven last updated 2026-10-06 (the GitHub page shows "October 6" without a year). It adds a Compose focus mode, CJK fallback fonts, virtualised scroll and faster virtualised lists.
  - 11.12.1 cut the "stripped library … from 6.17 MB to 5.19 MB".
  - 11.13.0 added direct-target GPU Canvas rendering on Vulkan.

  — [Rive Maven metadata](https://repo1.maven.org/maven2/app/rive/rive-android/maven-metadata.xml); [Rive releases](https://github.com/rive-app/rive-android/releases)
- Wikimedia's Android spike (closed 2026-09-01) measured the cost of adding Rive:
  - about 14.8 MB AAB increase;
  - about 12.3 MB of native libraries across ABIs;
  - 5–6 MB extra Play download per device;
  - about 11–12 MB installed size.

  They chose to stay with Lottie because critical text and controls must stay native for accessibility — [Wikimedia Phabricator T433250](https://phabricator.wikimedia.org/T433250)
- Callstack (2023, React Native on an old Sony Xperia Z3) measured Lottie at about 17 FPS vs Rive at about 60 FPS for the same animation. Total memory was 246 MB for Lottie and 276 MB for Rive (graphics memory 123 MB vs 184 MB). File size was 24.37 KB for Lottie and 2 KB for Rive. This is old, RN-specific data — [Callstack](https://callstack.com/blog/lottie-vs-rive-optimizing-mobile-app-animation)
- Rive's vendor claim is that files are "10–15x smaller" than Lottie (240 KB → 16 KB). This is a vendor source — [Rive blog](https://rive.app/blog/rive-as-a-lottie-alternative)

### Inferences
- **Springs:** standardise on 2–3 tokens in a `MotionTokens` object: a snappy spatial spring (for example `dampingRatio` 0.8, stiffness medium-high) for taps and the dock, a bouncy expressive spring for the Scan orb press and release, and a non-bouncy effects spec for colour and alpha.
  - Wrapping `MaterialExpressiveTheme(motionScheme = MotionScheme.expressive())` gets Google's tuned values for free. The cost is an experimental opt-in. Specific stiffness and damping values were not retrieved, so verify them in source.
- **Shared elements:** thumbnail → editor → viewer is supported with stable APIs since 1.10. Use `LookaheadAnimationVisualDebugging` (1.11) while tuning. Keep blurred glass surfaces outside the moving shared bounds, or use `renderInSharedTransitionScopeOverlay` deliberately, because Haze has had transition flicker bugs. Test with Haze 2.0.1+.
- **Circular reveal (Tools drawer):** there is no Compose API. Use `Modifier.graphicsLayer { clip = true; shape = CircleRevealShape(progress, origin) }` or `drawWithContent { clipPath(...) }`, driven by an `Animatable` read in the layer lambda, so it is draw-phase only.
  - Stagger items with per-item `animateFloatAsState` delays, or a single `Transition` with `animateFloat(transitionSpec = { spring(...) })` and `delayMillis` offsets.
  - Avoid placing a Haze blur inside the revealing clip during the animation. Reveal a tinted surface first and fade the blur in afterwards.
- **Border beam:** use `drawWithCache` to build the rounded-rect path and a `Brush.sweepGradient` once. Rotate it per frame by reading an `rememberInfiniteTransition` angle only inside `onDrawWithContent`, using `rotate(angle, pivot) { drawPath(path, brush, style = Stroke(...)) }`.
  - Only that node re-records each frame, with no composition or layout. An AGSL conic shader adds no visible benefit and is API 33+ only.
  - Because any infinite animation keeps the renderer at full frame rate (battery), run it slowly, only on one hero element, only while visible (`Modifier.onVisibilityChanged`, available in 1.11), and stop it under battery saver or reduce motion.
- **Predictive back:** opt in via the manifest. Use Navigation Compose's built-ins plus `PredictiveBackHandler` for the editor → grid return, scaling the editor card by `backEvent.progress` and morphing it back to the thumbnail.
- **Lottie vs Rive vs native:** build all interactive UI motion natively. Lottie (Apache-2.0, no GMS, small) is acceptable for an empty-state or onboarding illustration. Rive's roughly 5–6 MB per-device cost plus a native library is hard to justify for a scanner MVP. Both runtimes appear open source, so they should be usable in `foss`, but license and F-Droid build compatibility were not verified here.

### Gaps
- Exact spring constants for `MotionScheme.expressive()` were not retrieved.
- Whether Compose animations honour the system "Remove animations" / animator duration scale automatically was not verified. Implement an explicit reduce-motion check.
- No measured Compose-native vs Lottie numbers were found on modern devices.
- Rive and Lottie licenses and F-Droid acceptance were not verified in this pass.

---

## 4. Haptics

### Takeaway
Use Compose `LocalHapticFeedback` with the extended `HapticFeedbackType` set (Confirm, Reject, ToggleOn/Off, SegmentTick, and others). These map to `HapticFeedbackConstants`, which honour user settings and need no fallback. Use `VibrationEffect.Composition` primitives only for a signature "scan captured" effect, and only after checking `areAllPrimitivesSupported()`, because unsupported primitives make the whole composition silent. Haptics need no Play Services.

### Cited Findings
- `HapticFeedbackConstants` via `View.performHapticFeedback()`:
  - needs no permission;
  - honours `View.hapticFeedbackEnabled` and the system touch-feedback setting;
  - "No need to provide fallback behavior".

  `CONFIRM` / `REJECT` arrived in API 30. `GESTURE_START` / `GESTURE_END` and `SEGMENT_TICK` arrived in API 34 — [Android haptics APIs](https://developer.android.com/develop/ui/views/haptics/haptics-apis)
- Predefined `VibrationEffect` (CLICK, TICK, DOUBLE_CLICK; Android 10+) needs the VIBRATE permission. It has platform fallbacks, and optimised support can be checked with `areEffectsSupported()` — [Android haptics APIs](https://developer.android.com/develop/ui/views/haptics/haptics-apis)
- "Unlike `VibrationEffect.Builder`, the `VibrationEffect.Composition` API doesn't have automatic platform fallbacks. If a composition contains even a single primitive that isn't supported by the device, the entire `VibrationEffect.Composition` will fail to play any vibration." Composition arrived in API 30, per-primitive checks in API 31. Check `hasAmplitudeControl()` before using varying amplitudes — [Android haptics APIs](https://developer.android.com/develop/ui/views/haptics/haptics-apis)
- The newer `VibrationEffect.Builder` (presets + envelopes) has built-in automatic fallback, except `WaveformEnvelopeBuilder`. The page associates it with recent Android releases; the exact API level shown was ambiguous in the fetch — [Android haptics APIs](https://developer.android.com/develop/ui/views/haptics/haptics-apis)
- Compose `HapticFeedbackType` includes:
  - Confirm ("confirmation or successful completion");
  - Reject;
  - ToggleOn / ToggleOff;
  - SegmentTick ("switching between a series of potential choices");
  - LongPress, TextHandleMove and others.

  — [composables.com HapticFeedbackType](https://composables.com/docs/androidx.compose.ui/ui/classes/HapticFeedbackType); [HapticFeedbackType reference](https://developer.android.com/reference/kotlin/androidx/compose/ui/hapticfeedback/HapticFeedbackType)

### Inferences
- Suggested mapping:

  | Interaction | Haptic |
  |---|---|
  | Dock tab change / filter carousel | `SegmentTick` |
  | Scan orb press-down | `GestureThresholdActivate` or `ContextClick`-like, where available |
  | Shutter capture | Composition `PRIMITIVE_CLICK` + `PRIMITIVE_TICK` if supported, otherwise `Confirm` |
  | Auto-capture lock-on | `Confirm` |
  | Edge-detect fail / delete | `Reject` |
  | Toggles | `ToggleOn` / `ToggleOff` |

- On API 26–29, the newer constants degrade inside Compose's mapping (presumably to basic clicks or no-ops). Cheap Galaxy A-series motors lack crisp primitives, so do not rely on Composition for meaning. Use it only as a bonus.
- The ≤ 100 ms tap-acknowledgement budget: trigger the haptic and a press-state scale (draw-phase) on `PointerEventPass.Initial` down, not on click-up.

### Gaps
- The Compose `HapticFeedbackType` reference page did not render. The exact Compose version that added the extended types, and their behaviour on API < 30, were not verified.
- No data was found on primitive support across the Pixel 6a and Galaxy A55.

---

## 5. Typography: variable Sora / Plus Jakarta Sans, downloadable vs bundled, startup impact

### Takeaway
Bundle both fonts as variable TTFs in `res/font`. Compose variable fonts need API 26+, which matches minSdk 26. Downloadable Google Fonts go through the GMS font provider (`com.google.android.gms.fonts`), so they cannot be used in `foss`, and the docs say variable fonts are not supported via downloadable fonts. Both families are OFL and available as variable fonts.

### Cited Findings
- "Variable fonts are only supported on Android O and above." Declare them with `Font(R.font.x, variationSettings = FontVariation.Settings(FontVariation.weight(...), ...))`. Place the `.ttf` in `res/font` with a lowercase name — [Compose fonts](https://developer.android.com/develop/ui/compose/text/fonts)
- Downloadable fonts:
  - need `androidx.compose.ui:ui-text-google-fonts` and a `GoogleFont.Provider(providerAuthority = "com.google.android.gms.fonts", providerPackage = "com.google.android.gms", certificates = …)` (Play Services);
  - load asynchronously and render a fallback first;
  - "Variable fonts are not currently supported via downloadable fonts."

  — [Compose fonts](https://developer.android.com/develop/ui/compose/text/fonts)
  - Possible conflict: Compose UI 1.12.0 release notes include "Variable Fonts & Zero-Config GMS certificates!" and "Stabilized `Font` factory function taking `variationSettings`." This suggests 1.12 improved variable and downloadable support, and the docs page may be stale — [Compose UI release notes](https://developer.android.com/jetpack/androidx/releases/compose-ui)
- Plus Jakarta Sans (Tokotype, Gumpita Rahayu; open source) has a variable `wght` axis from 200 to 800 — [PlusJakartaSans GitHub](https://github.com/tokotype/PlusJakartaSans); [Fontsource](https://fontsource.org/fonts/plus-jakarta-sans/about)
- Sora (Jonathan Barnbrook and Julián Moncada; OFL) is variable, with weights from 100 to 800 — [Sora font repo](https://github.com/vv-monsalve/sora-font); [Fontsource Sora](https://fontsource.org/fonts/sora/cdn)

### Inferences
- In `foss`, bundle `sora_variable.ttf` and `plusjakartasans_variable.ttf`, plus the italic file if needed. In `play`, bundle them too, for consistency and offline first frame. Do not use GMS downloadable fonts in either flavor.
- **Startup:** resource fonts load on first use. Because the default for resource fonts is blocking, a first-frame text layout pays the parse cost. A warm-up is cheap: touch the `FontFamily` via `Typeface` resolution off the main thread during splash, or add it to the Baseline Profile startup journey.
- Subsetting to Latin plus needed scripts (with `fonttools`) cuts APK size. Keep two variable files instead of 8–12 static weights.
- Use variable weight for subtle "premium" touches, for example a heading weight that springs slightly on press or selection. These touches are draw and layout only, but changing `FontVariation` triggers re-layout of the text, so use them sparingly.

### Gaps
- File sizes of the variable TTFs were not retrieved.
- No measured startup cost of variable-font loading in Compose was found.
- It is unconfirmed whether Compose 1.12 truly added variable downloadable fonts. This is irrelevant for `foss`.

---

## 6. Performance tooling and pitfalls (stability, graphicsLayer, offscreen compositing, overdraw, GPU, JankStats, Macrobenchmark, Mali/Adreno)

### Takeaway
The design is feasible within a ≥ 99 % jank-free budget if every continuous animation is draw-phase only, blurred surfaces are few and small, and the paper background is static. Verify with:
- Macrobenchmark `FrameTimingMetric` (frameDurationCpuMs / frameOverrunMs, as Haze uses);
- JankStats 1.0.0 in production builds;
- Perfetto / GPU rendering profiles.

Low-end GPUs are the documented weak spot for blur.

### Cited Findings
- JankStats (`androidx.metrics:metrics-performance`) 1.0.0 is stable (2025-10-08). It has zero per-frame allocations: the `FrameData` object is reused and only valid during the listener call. The executor was removed from the constructor — [Metrics release notes](https://developer.android.com/jetpack/androidx/releases/metrics)
- Haze's benchmark methodology reports P90 `frameDurationCpuMs` and `frameOverrunMs` on physical devices in fixed-performance mode at 60 Hz. It recommends release builds and consistent conditions — [Haze benchmark results](https://github.com/chrisbanes/haze/blob/main/docs/benchmark-results.md); [Haze performance](https://chrisbanes.github.io/haze/latest/performance/)
- Phase rules:

  | Approach | Phases run |
  |---|---|
  | Normal state read | Composition → Layout → Draw |
  | Lambda modifiers (`offset {}`) | Layout → Draw |
  | `drawBehind` / `graphicsLayer {}` | Draw only |
  | `derivedStateOf` | Fewer recompositions |

  Also: use stable lazy keys, and avoid backwards writes — [Compose performance best practices](https://developer.android.com/develop/ui/compose/performance/bestpractices)
- Compose 1.10 enabled pausable composition in lazy prefetch by default (to reduce jank) — [Compose Dec '25 blog](https://android-developers.googleblog.com/2025/12/whats-new-in-jetpack-compose-december.html)
- Compose 1.11 shipped experimental SlotTable v2 (internal performance work, disabled by default) and noted that "Compose 1.12.0 will require compileSdk 37" — [Compose April '26 blog](https://android-developers.googleblog.com/2026/04/jetpack-compose-april-2026-updates.html)
- Compose UI 1.12 shares `ImageBitmap` resources across identical `ImageVector`s and enables a single-line text-height optimisation by default — [Compose UI release notes](https://developer.android.com/jetpack/androidx/releases/compose-ui) (from a page summary; not verbatim-verified)
- RenderEffect-based effects cost more than direct drawing — [Using AGSL](https://developer.android.com/develop/ui/views/graphics/agsl/using-agsl)
- Blur cost grows with radius: "The GPU samples colors from a bigger area for a higher blur radius". Lower-end devices "can cause dropped frames" — [AOSP window blurs](https://source.android.com/docs/core/display/window-blurs)
- Reference hardware: the Galaxy A55 uses the Exynos 1480 with the AMD RDNA2-based Xclipse 530 GPU, replacing Mali, with a claimed 53 % faster GPU than the Exynos 1380 — [GSMArena Exynos 1480](https://m.gsmarena.com/samsung_exynos_1480_official-news-62203.php); [GSMArena A55 Geekbench](https://m.gsmarena.com/samsung_galaxy_a55_runs_geekbench_xclipse_530_gpu_confirmed-news-60977.php)

### Inferences
- **Checklist:**
  1. Run every infinite or long animation (border beam, orb breathing, shimmer) through draw-phase reads only. Use none on screens where the camera preview is live.
  2. Each Haze surface allocates an offscreen layer and a blur pass, so cap blurred surfaces at about 2 per screen. Downsampled (Performance or Balanced) is the default. Never animate the blur radius every frame. Animate alpha or tint instead.
  3. Give the paper background its own RenderNode via `graphicsLayer` and keep it out of the effect's changing inputs (Haze advice: "keep unrelated animations outside captured sources").
  4. Avoid `graphicsLayer { alpha = … }` on large glass subtrees. It forces offscreen compositing. Animate the tint colour's alpha instead.
  5. Check overdraw: paper + tint + rim + content can easily reach 4x. Merge rim and tint into one draw.
  6. Mark UI models `@Immutable`, or rely on strong skipping (default in Kotlin 2.x Compose), and check with the Compose compiler metrics report.
  7. Ship Baseline Profiles (and a startup profile), because the animation code paths are first-run JIT-sensitive.
  8. Gate on device class: a "low-end" tier (for example `ActivityManager.isLowRamDevice()`, RAM below about 4 GB, or a measured first-launch frame-time probe) uses the API 26–30 frosted fallback even on API 31+.
- **Macrobenchmark journeys to add:** home grid scroll with the dock blurred, Tools drawer reveal, thumbnail → editor shared transition, and the camera screen with the orb. Track P90/P99 `frameOverrunMs` on a Pixel 6a and a Galaxy A55, plus one low-end Mali device. Production: JankStats with `PerformanceMetricsState` tags per screen.

### Gaps
- No public measurements were found specific to blur jank on Mali-G5x/G6x-class low-end GPUs or the Adreno 6xx low tier. There is no data on Xclipse 530 behaviour with RenderEffect blur.
- The latest Macrobenchmark / benchmark library version and date were not retrieved.
- The Pixel 6a GPU details were not re-verified in this pass. It is widely reported to share the Pixel 6's Tensor G1, which would make Haze's Pixel 6 numbers a reasonable proxy, but that is an inference.

---

## 7. Premium mobile UI trends 2025–2026 and critiques; best-in-class scanner app UIs

### Takeaway
2025–2026 "premium" means three things: physical material metaphors (Apple Liquid Glass, Android's own blur in M3 Expressive), expressive spring motion and shape, and tactile or skeuomorphic detail. The legibility backlash is well documented. NN/g called Liquid Glass "cracked", and Apple's iOS 27 (WWDC 2026) answered with "more uniform refraction and improved contrast" and a user slider from ultraclear to fully tinted. For scanners, premium comes from a fast, confident capture flow, on-device intelligence and coherent native styling. Microsoft Lens's retirement (2026) leaves a gap for a local-first scanner.

### Cited Findings
**Apple Liquid Glass**
- Apple introduced Liquid Glass in June 2025 as a translucent material that "reflects and refracts its surroundings" across all its platforms — [Apple Newsroom, Jun 2025](https://www.apple.com/newsroom/2025/06/apple-introduces-a-delightful-and-elegant-new-software-design/)
- NN/g (Raluca Budiu, 10 Oct 2025), "Liquid Glass Is Cracked, and Usability Suffers in iOS 26", raised these problems:
  - transparency hurts legibility and contrast (Messages, Mail, Maps);
  - shimmering and wiggling animation steals focus;
  - tap targets shrank below the roughly 1 cm × 1 cm guideline;
  - controls that appear and collapse dynamically reduce predictability;
  - moved search and back conventions slow experienced users.

  The article likens the effect to a fogged-up window and argues motion for motion's sake is a distraction, not usability — [NN/g](https://www.nngroup.com/articles/liquid-glass/)
- iOS 27 (WWDC June 2026, shipped September 2026): "Updates to Liquid Glass ensure exceptional readability with more uniform refraction and improved contrast". "A new slider lets you easily customize how Liquid Glass looks, from ultraclear to fully tinted" — [Apple iOS 27](https://www.apple.com/os/ios/); also reported by [Tech Advisor](https://www.techadvisor.com/article/3160730/apples-liquid-glass-heading-in-a-bold-new-direction-to-an-off-switch.html)

**Glassmorphism accessibility**
- Axess Lab (Nicko Syropoulos, 11 Jun 2025) lists the problems: low contrast (WCAG 2.2: 4.5:1 for body text, 3:1 for large text and UI components), background interference, blur and motion sensitivity, a weakened hierarchy, and poor performance on low-powered devices. It recommends:
  - semi-opaque fills behind text;
  - avoiding heavy blur;
  - borders and shadows to define layers;
  - support for reduce-transparency and reduce-motion;
  - testing with TalkBack and VoiceOver.

  — [Axess Lab](https://axesslab.com/glassmorphism-meets-accessibility-can-frosted-glass-be-inclusive/)
- Contrast on glass "depends on what is behind the glass": text can pass over a dark area and fail over a bright one — [Axess Lab](https://axesslab.com/glassmorphism-meets-accessibility-can-frosted-glass-be-inclusive/) (via search summary)

**Material 3 Expressive**
- Google's research behind it is reported as 46 studies with 18,000 participants in 8 countries ("the most-researched update … ever"). Reported results: key UI elements spotted up to 4x faster, and 87 % of younger users preferring it — [Android Authority](https://www.androidauthority.com/google-material-3-expressive-details-3554486/) (as reported by press; not primary)
- Android 16 QPR1 brought the M3 Expressive redesign to Pixels from 3 Sep 2025. It includes physics-based animation, new dynamic colour schemes, and background blur effects in system UI — [9to5Google](https://9to5google.com/2025/09/03/android-16-qpr1-pixel/); [Android Authority](https://www.androidauthority.com/material-3-expressive-android-16-qpr1-beta-3557763)

**Nothing OS**
- Nothing OS 4.0 (announced 17 Sep 2025, Android 16 based) brought a refined design, updated dark mode and Quick Settings, and a new icon pack and widget style — [GSMArena](https://m.gsmarena.com/newscomm-69546.php); [nextpit](https://www.nextpit.de/news/nothing-os-4-update-basiertes-android-16-macht-telefon-schneller)
- The dot-matrix language is reportedly used "more intentionally… where it can define character rather than compromise readability". This is a secondary source — [DEV Community](https://dev.to/logicverse_2025/nothing-os-40-steps-up-the-game-with-a-cleaner-smarter-interface-1p1h)

**Design trend roundups (agency blogs — low authority)**
- Skeuomorphism is "returning as a family of material languages" using depth and texture — [Clay](https://clay.global/blog/skeuomorphism-ui)
- Bento grids remain a staple in 2026 — [daisyUI trends 2026](https://trends.daisyui.com/ui-design-trends-2026/)
- Renewed interest in tactile design and microinteractions — [Apiko](https://apiko.com/blog/ux-design-trends/)

**Scanner apps**
- Best iPhone scanners 2026 (Asma Hussain, 29 Jun 2026):
  - Genius Scan had "the most thorough visual refresh", "a full Liquid Glass redesign covering the icon, scanning experience, document views, and navigation", plus AI naming;
  - Scanner Pro has on-device OCR and on-device translation in 20+ languages;
  - Adobe Scan has a "Straighten tool" for curved or tilted pages and very clear PDFs;
  - SwiftScan added Liquid Glass, tinted widgets and AI file names;
  - iScanner added "Lens Smudge Detection".

  — [iThinkDiff](https://www.ithinkdiff.com/best-iphone-document-scanner-apps-ios-26/)
- Genius Scan has 20M+ users and was rated the most user-friendly app tested — [iThinkDiff via search summary](https://www.ithinkdiff.com/best-iphone-document-scanner-apps-ios-26/)
- Microsoft Lens was retired: removed from stores starting 9 Jan 2026, with new scans possible until 9 Mar 2026. Microsoft points users to OneDrive's scanner, which saves to the cloud, not locally — [Neowin](https://www.neowin.net/news/microsoft-lens-has-been-retired/); [Microsoft Support](https://support.microsoft.com/en-us/lens/)

### Inferences
- **What to borrow from Liquid Glass:** depth and material, a light rim, and refraction confined to small hero controls (the orb, the dock). Leave out glass behind body text, shimmering idle motion, shrinking tap targets, and collapsing or unpredictable navigation.
- **Build Apple's iOS 27 fix in from day one:** a "Glass intensity" setting (Clear / Regular / Tinted / Solid) wired to Haze's `GlassAccessibilitySettings` and the app's own fallback tier. Default to "Regular", with text always on a ≥ 80 % opaque tint.
- **Practical contrast rule:** compute contrast against the worst case of the paper texture (lightest fibre highlight in light mode, darkest in dark mode). Do not compute it against the average.
- **M3 Expressive alignment:** using `MotionScheme.expressive()` springs, shape morphing on the orb (graphics-shapes `Morph`, circle → squircle on press) and bold emphasised type gets the "2026 Android-native" feel. The glass layer is OpenScanner's own differentiation, and Android 16 system UI already normalises blur.
- **Premium in scanner terms:**
  1. Instant camera-ready launch.
  2. Confident live edge overlay with a satisfying lock-on (haptic + border beam).
  3. Zero-friction batch capture.
  4. Smart auto-naming and auto-straighten.
  5. On-device OCR and privacy, a natural FOSS selling point now that Lens is gone and OneDrive is cloud-only.
  6. Delightful but fast transitions from thumbnail to editor.
- Nothing's dot-matrix motif could inspire a restrained detail (for example the page-count badge or the scanning progress indicator). It should not be used for body text.

### Gaps
- No primary descriptions were retrieved of the Apple Notes / Files scanner UI, the Adobe Scan Android UI, or Genius Scan Android's design. The review covers iOS only.
- No primary Nothing OS 4 design spec was retrieved. A claim seen in search snippets that "Geist becomes the system typeface" was not verified and should not be used.
- No measured user-preference data was found on glass UIs on Android specifically.
- The Material 3 Expressive research numbers come from press coverage, not a Google primary source fetched here.
