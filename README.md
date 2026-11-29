# OpenScanner

[![License: AGPL v3](https://img.shields.io/badge/License-AGPL_v3-blue.svg)](LICENSE)
![Platform: Android](https://img.shields.io/badge/platform-Android-3DDC84.svg)
![Release: 1.0.1](https://img.shields.io/badge/release-1.0.1-brightgreen.svg)

**OpenScanner** is a private, open-source document scanner and PDF suite for Android. It finds the page's
edges as you point the camera, takes the shot by itself, straightens the page, and lets you re-edit every
page later without loss. Text recognition on the phone makes pages searchable, and the app can sort and
name documents by rules. It includes a PDF toolkit (view, annotate, fill forms, sign, edit content, redact,
merge, split, compress, convert) and shares files through Android's share sheet, to a folder on the phone,
to a computer on the same Wi-Fi, or as a backup archive.

No account. No watermark. No ads. Nothing leaves the phone unless you share it.

> **Release 1.0.1** is the current release. What is in it, what it does not do, the measured quality and the
> checksums of its files are in the [release notes](docs/release/v1.0.1.md). It is not in F-Droid or Google
> Play; the APKs are on the repository's Releases page.

## Documents

- [Release notes 1.0.1](docs/release/v1.0.1.md): what is in the release and what is not
- [Product Requirements (PRD)](docs/PRD.md): vision, personas, feature requirements, roadmap
- [Architecture Requirements & Design (ARD)](docs/ARD.md): system design, modules, data, security, performance
- [Roadmap](docs/ROADMAP.md): milestones and phases for every requirement
- [Implementation plan, M1: Scanning](docs/implementation/M1-scanning.md): task-level plan for v1.0
- [Working state](docs/implementation/STATE.md): where the work actually stands, task by task
- [Deferrals](docs/DEFERRALS.md): what the MVP left out, and why
- [Architecture Decision Records](docs/adr/README.md)
- [Design: "Quiet glass"](docs/design/README.md): design direction and prototype sources
- [Database](docs/database.md) · [OCR models](docs/models.md) · [Eval harness](docs/eval.md)
- [Market & user research (Oct 2026)](docs/research/2026-10-market-and-user-research.md): competitor teardown, user complaints, model licensing

## Building

Requires **JDK 24** and nothing else — no Android Studio and no hand-installed SDK. `./gradlew verifyAll`
runs every host-side gate: lint, ktlint, the Konsist architecture rules, SPDX and licence checks, the FOSS
classpath audit, the module-graph check and the screenshot lane. `./gradlew designFidelity`
builds a report putting each baseline next to its approved artboard; it needs Node and a Chrome or Edge
install, and **skips with a message naming the missing tool** rather than failing.

## CI and releases

GitHub Actions runs the same gates on every pull request and every push to `main` (`.github/workflows/ci.yml`): the
static gates, the unit and screenshot tests in five shards (`./gradlew ciTests -Popenscanner.ciShard=N/5`), Android lint,
and the unsigned R8 release build. Pushing a `vX.Y.Z` tag drafts a release with the unsigned APKs; it is signed on the
owner's machine with `tools/release/sign-release.ps1`, because the signing key never enters CI
([publishing checklist](docs/release/publishing-checklist.md)). The emulator and Lite-phone lanes run by hand.

## License

OpenScanner is free software, licensed under the [GNU Affero General Public License v3.0](LICENSE).
It builds on [MuPDF](https://mupdf.com/) (AGPL-3.0) by Artifex Software.
