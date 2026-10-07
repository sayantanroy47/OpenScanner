# Architecture Decision Records

We record significant architectural decisions as short ADRs ([MADR](https://adr.github.io/madr/)-style).
The decision text of an **Accepted** ADR is never rewritten. A refinement that keeps the decision (scope,
build details, timing) is appended as a dated **Amendment** section, and the status line says so. A change
of decision gets a new ADR that supersedes the old one, in full or in part.

| ADR | Title | Status |
|---|---|---|
| [0001](0001-kotlin-compose-nav3-udf.md) | Kotlin, Jetpack Compose, Navigation 3, single-activity UDF | Accepted; partly superseded by 0008 (DI); amended 2026-10-06 |
| [0002](0002-mupdf-pdf-engine.md) | MuPDF as the PDF engine (AGPL-3.0) | Accepted; amended 2026-10-06 (writes scan PDFs from v1.0) |
| [0003](0003-oss-first-ml-engines.md) | OSS-first OCR/ML engines behind pluggable interfaces | Accepted; partly superseded by 0009 (runtime and `play` accelerators); amended 2026-10-06 |
| [0004](0004-non-destructive-scan-model.md) | Non-destructive scan document model | Accepted |
| [0005](0005-no-backend-v1.md) | No backend in v1: bring your own cloud | Accepted |
| [0006](0006-foss-and-play-flavors.md) | `foss` and `play` build flavors | Accepted; amended 2026-10-06 |
| [0007](0007-tink-keystore-crypto.md) | Tink + Android Keystore for app-level cryptography | Accepted; amended 2026-10-06 (deferred from v1.0) |
| [0008](0008-metro-di.md) | Metro for dependency injection | Accepted |
| [0009](0009-onnx-runtime-ml.md) | ONNX Runtime as the single on-device ML runtime | Accepted |
| [0010](0010-room3-fts5-search.md) | Room 3 with FTS5 on the bundled SQLite, and typed DataStore | Accepted |
| [0011](0011-haze-glass-tiers.md) | Quiet glass on Haze, in three tiers | Accepted |
| [0012](0012-camera-capture-pipeline.md) | CameraX capture with decoupled detection and latency-first capture | Accepted |
| [0013](0013-toolchain-sdk-native-builds.md) | Toolchain, SDK levels and from-source native builds | Accepted; amended 2026-10-07 (JDK 24; build timing) |
| [0014](0014-modules-and-extension-points.md) | Module taxonomy and extension points | Accepted |
| [0015](0015-theme-engine.md) | Token-based theme engine | Accepted |

## Template

```markdown
# NNNN. Title

- Status: Proposed | Accepted | Accepted; amended YYYY-MM-DD | Partly superseded by NNNN | Superseded by NNNN
- Date: YYYY-MM-DD
- Related: PRD/ARD sections, other ADRs

## Context
What forces are at play? What problem are we solving?

## Decision
What we decided, stated plainly.

## Consequences
Positive, negative and follow-up work.

## Alternatives considered
Each option with the reason it was rejected.

## Amendment (YYYY-MM-DD)
Optional, appended later: a dated refinement that keeps the decision.
```
