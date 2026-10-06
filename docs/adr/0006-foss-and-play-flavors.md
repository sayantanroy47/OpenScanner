# 0006. `foss` and `play` build flavors

- Status: Accepted; amended 2026-10-06 (Metro bindings; identical engines in v1.0)
- Date: 2026-10-05
- Related: ADR-0002, ADR-0003, ARD §17 Build & delivery, ARD §20 Licensing

## Context
We want to be on F-Droid (no proprietary dependencies, reproducible builds) and on Google Play (where
users expect Play Asset Delivery and Google sign-in, and where proprietary accelerators like ML Kit or
Gemini Nano can help). The app is AGPL-3.0 and embeds AGPL MuPDF. Linking proprietary Google libraries
into the same binary is legally grey.

## Decision
- One Gradle flavor dimension, `distribution`, with two flavors:
  - **`foss`:** only free/open-source dependencies and models. Models are downloaded from our GitHub
    Releases (hash-verified, signed manifest). Reproducible builds. Published on F-Droid and GitHub
    Releases. Fully unlocked; Pro gating never applies.
  - **`play`:** adds Play-specific integrations in `src/play` (Play Asset/Feature Delivery, In-App
    Review/Update, Google Identity AuthorizationClient). Optionally adds the ML Kit / Gemini Nano
    accelerators, **only after a license review** confirms we may ship them alongside AGPL MuPDF.
    Otherwise `play` ships with the same engines as `foss`.
- Flavor-specific code lives behind interfaces bound with Hilt in each flavor's DI module. Feature
  modules never reference flavor code directly.
- CI enforces it: the `foss` runtime classpath must contain no `com.google.android.gms`,
  `com.google.mlkit`, `com.google.firebase` or other non-free artifacts. The build fails on a violation.
- **Every P0 feature must work in `foss`.**

## Consequences
- + F-Droid eligibility and a clean licensing story, while still offering the best experience on Play.
- − Two variants to test (the CI matrix covers both; most code is shared).
- − Google Drive auth in `foss` needs a path without Play Services: browser OAuth via AppAuth, or SAF
  through the Drive app. This is an open question in the PRD and spike S6.

## Alternatives considered
- **Play-only:** abandons the F-Droid/privacy audience that is core to our positioning.
- **FOSS-only:** forgoes Play distribution conveniences (asset delivery, review prompts).
- **Separate repositories:** duplication and drift.

## Amendment (2026-10-06)
- Flavor-specific code is bound with **Metro** in each flavor's source set, not Hilt
  ([ADR-0008](0008-metro-di.md)).
- In v1.0, `play` ships **the same engines as `foss`**: ONNX Runtime, PaddleOCR, zxing-cpp and MuPDF. No
  ML Kit, Gemini Nano or LiteRT in either flavor ([ADR-0009](0009-onnx-runtime-ml.md)), so the license
  review for proprietary accelerators is not needed for v1.0.
- Model packs come from the same signed manifest and GitHub Releases URLs in both flavors. Play Asset
  Delivery is optional for `play`, a convenience rather than a requirement.
- Google sign-in and Drive are v1.1 features (PRD §13), so spike S6 runs before v1.1.
