# OpenScanner

[![License: AGPL v3](https://img.shields.io/badge/License-AGPL_v3-blue.svg)](LICENSE)
![Platform: Android](https://img.shields.io/badge/platform-Android-3DDC84.svg)
![Status: In development](https://img.shields.io/badge/status-in%20development-orange.svg)

**OpenScanner** is a fast, private, open-source document scanner and PDF suite for Android. It captures
documents with real-time edge detection and auto-capture and lets you re-edit every page later without
loss. OCR makes every page searchable, and the app sorts and names your documents automatically. It
includes a full PDF toolkit (view, annotate, fill forms, sign, certificate-sign with PAdES, merge, split,
compress, convert) and sends files with one tap to your own cloud: Google Drive, OneDrive, Dropbox,
WebDAV/Nextcloud, SFTP, SMB, S3 and more.

No account. No watermark. No ads. Processing stays on-device by default.

> **Status:** in development. M1 (the v1.0 scanner) is underway: **phases 1.1 Foundations and 1.2 Quiet
> glass are complete** — the JDK 24 toolchain and every host-side gate, the design system with its full
> motion vocabulary, and the Library, Settings, Search, Document and Share screens brought to their approved
> artboards. Next is 1.3 Detection. There is no installable release yet; the release criteria are in
> [Milestone 1](docs/ROADMAP.md#4-milestone-1-scanning), and the task-by-task position is in
> [STATE.md](docs/implementation/STATE.md).

## Documents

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
classpath audit, the module-graph check and the screenshot lane (324 baselines). `./gradlew designFidelity`
builds a report putting each baseline next to its approved artboard; it needs Node and a Chrome or Edge
install, and **skips with a message naming the missing tool** rather than failing.

## License

OpenScanner is free software, licensed under the [GNU Affero General Public License v3.0](LICENSE).
It builds on [MuPDF](https://mupdf.com/) (AGPL-3.0) by Artifex Software.
