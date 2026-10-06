# 0011. Quiet glass on Haze, in three tiers

- Status: Accepted
- Date: 2026-10-06
- Related: ARD §6 Presentation architecture, ARD §16 Performance; PRD §12 (Quiet glass), FR-UX-001;
  [design/README.md](../design/README.md)

## Context
The "Quiet glass" direction (PRD §12) puts glass only on things that float: the dock, the Scan orb, the
resume card and the camera controls. Everything else is flat paper. The ARD planned `RenderEffect` blur
on Android 12+ with a tinted fallback.

Neither Material 3 nor stable Compose offers backdrop blur. `Modifier.blur` blurs a composable's own
content and is ignored below Android 12. **Haze 2.0.1** (29 Sep 2026, Apache-2.0, no Play services) is a
redesigned backdrop-blur library with a stable `haze-blur` module. It behaves differently by API level:
API 33+ needs no workarounds, API 31–32 redraws progressive gradients several times, and API 30 and lower
falls back to a translucent scrim. Haze's release-build benchmarks put one effect at 5.6 ms P90 CPU and
nine effects at 8.1 ms on a Pixel 6 at 60 Hz. At 120 Hz the frame budget is 8.3 ms, so every surface
counts.

The camera screen is a special case. The preview changes every frame, so a blur over it pays full cost
every frame. `CameraXViewfinder` prefers a `SurfaceView`, whose pixels are composited outside the app's
render tree, so a backdrop blur would probably force the costlier `TextureView` path (to be confirmed in
spike S12).

## Decision
- **Haze 2.0.1 (`haze-blur`)** is the glass engine. It is wrapped in an in-house **`GlassSurface`**
  composable in `core:designsystem`; feature code never calls Haze directly. The wrapper can fall back to
  the Haze 1.7.3 line or to a plain tint.
- Glass is limited to **at most 3–4 floating surfaces** on screen. In v1.0 these are the dock with the
  Scan orb in its cut-out, the resume card, and the camera controls. The camera controls always use the
  frosted tier. (The tier names describe how glass is rendered; the PRD's "frosted, amber-tinted" orb is
  a look, drawn in whichever tier the device gets.)
- Three tiers, picked at runtime:

  | Tier | Rendering | Used when |
  |---|---|---|
  | Full | Haze blur with progressive gradient, tint, baked grain and a 1 dp light rim | API 33+ (default) |
  | Reduced | A plain uniform Haze blur with tint and rim; no progressive gradient | API 31–32; or when the user picks Reduced |
  | Frosted | No blur: an 80–90 % tint, the same baked grain and a 1 dp light rim | Below API 31; battery saver; reduced transparency or increased contrast; 3 GB devices; when the user picks Frosted; **always over the live camera viewfinder** |

- A user-facing **Glass** setting (Full, Reduced, Frosted; FR-UX-018) can lower the tier but never raise it
  above what the device gets. The prototype's Settings screen shows it.
- The app checks battery saver itself, because the platform's automatic blur shutdown covers only
  cross-window blur.
- No refraction: no `haze-glass` and no Backdrop `lens` (they need API 33+ and belong to the rejected
  "Liquid lens" direction). Haze's experimental Android 17 native backdrop input stays off (it measured
  23–46 % higher CPU P90).
- Text on glass always sits on a tint of at least 80 % opacity, and contrast is checked against the worst
  pixel behind the glass.
- Cost rules: animate tint alpha, never `graphicsLayer` alpha on a glass subtree; never animate the blur
  radius; draw rim and tint in one pass; stop infinite animations off-screen and under reduced motion.
- The paper texture is one static, pre-baked tileable bitmap per theme (256–512 px, `drawable-nodpi`),
  drawn with an `ImageShader` inside `drawWithCache` on its own `graphicsLayer` that reads no animated
  state. No procedural (AGSL) paper.

## Consequences
- + Backdrop blur from API 31 through one code path, with measured costs that fit 16.7 ms at 60 Hz.
- + The camera controls look like glass over the dark viewfinder at almost no cost.
- + Accessibility settings and weak devices degrade to a solid, legible tier automatically.
- − Haze 2.0 is weeks old. The `GlassSurface` wrapper limits the blast radius.
- − No public blur benchmark exists for the Galaxy A55's Xclipse 530 GPU. Spike S14 sets the pass bar:
  glass adds ≤ 2 ms P90 per frame.
- − Real blur over the viewfinder is not the default; it is a measured upgrade if S12/S14 show it is
  cheap enough.

## Alternatives considered
- **`RenderEffect` directly:** API 31+ only, blurs own content, so we would have to build the backdrop
  capture ourselves.
- **Haze 1.7.3:** the legacy line. Kept as the wrapper's fallback.
- **Kyant Backdrop 2.0.1 / `haze-glass` refraction:** API 33+, and part of the rejected "Liquid lens"
  direction.
- **Live blur over the camera preview:** full cost every frame over a changing source, and likely forces
  `TextureView`.
- **Procedural AGSL paper:** reruns per pixel on every invalidation and needs API 33+, for no visible gain.
