# OpenScanner

[![License: AGPL v3](https://img.shields.io/badge/License-AGPL_v3-blue.svg)](LICENSE)
![Platform: Android](https://img.shields.io/badge/platform-Android-3DDC84.svg)
![Status: Planning](https://img.shields.io/badge/status-planning-orange.svg)

**OpenScanner** is a fast, private, open-source document scanner and PDF suite for Android. It captures
documents with real-time edge detection and auto-capture and lets you re-edit every page later without
loss. OCR makes every page searchable, and the app sorts and names your documents automatically. It
includes a full PDF toolkit (view, annotate, fill forms, sign, certificate-sign with PAdES, merge, split,
compress, convert) and sends files with one tap to your own cloud: Google Drive, OneDrive, Dropbox,
WebDAV/Nextcloud, SFTP, SMB, S3 and more.

No account. No watermark. No ads. Processing stays on-device by default.

> **Status:** product and architecture planning. No code yet.

## Documents

- [Product Requirements (PRD)](docs/PRD.md): vision, personas, feature requirements, roadmap
- [Architecture Requirements & Design (ARD)](docs/ARD.md): system design, modules, data, security, performance
- [Implementation plan (v1.0)](docs/IMPLEMENTATION_PLAN.md): 14 phases, each ending in a testable app; extension architecture
- [Architecture Decision Records](docs/adr/README.md)
- [Design: "Glass on paper"](docs/design/README.md): design direction and prototype sources
- [Market & user research (Oct 2026)](docs/research/2026-10-market-and-user-research.md): competitor teardown, user complaints, model licensing

## License

OpenScanner is free software, licensed under the [GNU Affero General Public License v3.0](LICENSE).
It builds on [MuPDF](https://mupdf.com/) (AGPL-3.0) by Artifex Software.
