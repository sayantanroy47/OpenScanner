# Architecture Decision Records

We record significant architectural decisions as short ADRs ([MADR](https://adr.github.io/madr/)-style).
An ADR is never edited once it is **Accepted**. To change a decision, write a new ADR that supersedes it.

| ADR | Title | Status |
|---|---|---|
| [0001](0001-kotlin-compose-nav3-udf.md) | Kotlin, Jetpack Compose, Navigation 3, single-activity UDF | Accepted |
| [0002](0002-mupdf-pdf-engine.md) | MuPDF as the PDF engine (AGPL-3.0) | Accepted |
| [0003](0003-oss-first-ml-engines.md) | OSS-first OCR/ML engines behind pluggable interfaces | Accepted |
| [0004](0004-non-destructive-scan-model.md) | Non-destructive scan document model | Accepted |
| [0005](0005-no-backend-v1.md) | No backend in v1: bring your own cloud | Accepted |
| [0006](0006-foss-and-play-flavors.md) | `foss` and `play` build flavors | Accepted |
| [0007](0007-tink-keystore-crypto.md) | Tink + Android Keystore for app-level cryptography | Accepted |

## Template

```markdown
# NNNN. Title

- Status: Proposed | Accepted | Superseded by NNNN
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
```
