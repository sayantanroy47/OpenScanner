# Market and user research: October 2026

| | |
|---|---|
| **Date** | 2026-10-05 |
| **Method** | Four parallel desk-research passes: (1) mobile scanner apps, (2) PDF suites and e-sign, (3) smart/AI features and on-device models, (4) user needs, complaints and niche workflows. Sources: official feature pages, release notes, help centres, GitHub issue trackers of open-source scanners, forums, review aggregators. |
| **Limitations** | Reddit couldn't be fetched directly, so its content came only through mirrors and snippets. Search budgets ran out on some passes. Claims marked *(unverified)* need confirmation before they are cited publicly. Review aggregators are directional only. |
| **Feeds** | [PRD](../PRD.md) feature catalog, personas and priorities; [ARD](../ARD.md) model, licensing and engine choices |

---

## 1. Market context (2025–2026)

**Scanner apps**
- **Microsoft Lens:** retired. It was removed from the stores on 9 Feb 2026 and scanning stopped on 9 Mar 2026. Microsoft points users to the OneDrive scanner, which is cloud-only (scans can't be saved locally) and caps multi-page scans at 10 pages. The Microsoft 365 Copilot app also scans. **This leaves a large group of users without a replacement.**
- **Google Drive:** its redesigned scanner (May 2026) adds hover/continuous capture, best-frame selection and duplicate-page skipping, but **needs ≥ 8 GB RAM**. Mid- and low-end phones don't get those features.
- **Files by Google:** now has a scanner and auto-sorts IDs, health and travel documents into an "Important" section.
- **Samsung (One UI 8.5 / Galaxy S26):** the camera has a "Document Scan" mode that removes fingers, creases, folds and shadows and saves multi-page scans to one PDF. Users can add an optional scan icon to the app drawer.
- **Adobe Scan (2025–26):**
  - AI Assistant with cited answers, and Generative Summary.
  - "High-speed scan" for continuous capture of loose sheets.
  - Curvature correction even when page edges aren't visible, and finger removal at page edges.
  - Still requires sign-in.
- **CamScanner:**
  - Says it has more than 300 M users. Features include AI Q&A and study tools, "Mega Scan" stitching for oversize documents, a watermark/evidence camera, and auto page-turn capture.
  - The free tier still adds watermarks and shows ads.
  - Trust problems: a malicious ad SDK was found in it in 2019, and it was banned in India in 2020.
- **Genius Scan:**
  - Privacy-friendly, but most export destinations are gated behind its Plus/Ultra tiers.
  - Offers a scanner-as-a-service intent for other apps, a "continue last scan?" prompt, edge-drag cropping, export status badges and an Enterprise MDM configuration.
- **vFlat:** leads in book scanning (dewarp, finger removal, page-turn capture), with subscriptions and usage limits.
- **WhatsApp:** added document scanning to its attachment flow in 2025.
- **Scanbot SDK:** acquired by Apryse.
- **Open-source Android scanners** (FairScan, MakeACopy, OSS Document Scanner, Open Note Scanner) are maturing. Their issue trackers show the most-requested gaps:
  - scan-for-result via `GET_CONTENT`
  - automatic export and delete after sync
  - importing OCR models offline
  - choosing the right lens and locking focus
  - re-cropping a single page by hand

**PDF suites**
- **Adobe Acrobat:**
  - AI Assistant with citations.
  - PDF Spaces: multi-document workspaces with audio overviews.
  - Prompt-based editing (Jan 2026).
  - Contract intelligence, including comparing up to 10 contracts.
  - Liquid Mode reflow.
- **DocuSign Iris (Jan 2026):** "explain before you sign" summaries, plus AI field placement.
- **Other AI PDF editors** (UPDF, PDFgear, Foxit, WPS):
  - copilots that run tools from natural language
  - auto-generated bookmarks
  - mind maps
  - translation that keeps the layout
- **Stirling-PDF:** an open-source web app with the most complete public tool list. Useful as a feature checklist: multi-tool workbench, pipelines, sanitize, compare, redaction, certificate signing and validation with trust lists.
- **Privacy-focused users** report that no good privacy-respecting Android PDF *annotator* exists. Open-source options are mostly readers.

**On-device AI and licensing**
- **Gemma 4** (released Apr 2026) is reported as **Apache-2.0**. The E2B/E4B variants are phone-class and multimodal. *Verify the license before adopting it (ARD spike).*
- **EmbeddingGemma, Gemma 3/3n and FunctionGemma** are under the **Gemma Terms**, which are not OSI-approved. F-Droid would likely flag them as non-free assets, so they can't ship in the `foss` flavor.
- **Gemini Nano via ML Kit GenAI:**
  - works only while the app is the foreground app, and has per-app and battery quotas
  - available only on certain devices, with features that differ by Nano version
  - so it can't be used for background processing
- **MediaPipe LLM Inference** is in maintenance mode. **LiteRT-LM** replaces it (Apache-2.0, multimodal, function calling).
- **Piper TTS** moved to GPL-3.0, which is compatible with AGPL. **Kokoro-82M** (Apache-2.0) is an alternative.

---

## 2. Top user complaints and how we respond

| # | Complaint (apps) | Our response |
|---|---|---|
| 1 | Watermarks on free exports (CamScanner, Adobe free) | Never watermark; say so in the store listing |
| 2 | Unskippable 15–30 s ads between scans (CamScanner) | No ads in any build |
| 3 | Paywall revealed *after* scanning (OCR, export, multi-page) | Core is free forever; anything gated is shown before capture; scans are never held hostage |
| 4 | Subscriptions, surprise renewals | One-time Pro unlock, offered last; F-Droid build is fully unlocked |
| 5 | Forced login (Adobe, Lens/OneDrive) | No account, ever, for local use |
| 6 | Cloud lock-in; can't save locally (OneDrive, Drive scanner) | Local-first; auto-export to a folder; open-format library export |
| 7 | Privacy distrust (CamScanner SDK incident; unrelated permissions) | Minimal permissions explained in plain words; zero trackers; reproducible builds; egress log on by default |
| 8 | Cloud destinations sold as upgrades (Genius Plus/Ultra) | Every destination free |
| 9 | OCR fails on handwriting and non-Latin scripts | Script packs (Indic first), confidence display, editable OCR, proofreading UI |
| 10 | Crashes or data loss on long documents (30–50+ pages) | Streamed pipeline, per-page autosave, draft recovery, CI tests with 300+ pages |
| 11 | Blurry scans and cut-off edges (wrong lens, focus doesn't lock) | Lens selection, focus lock, quality gate, edge-drag crop with margin |
| 12 | Too automatic *or* too fiddly | Automatic by default, one-tap manual override, per-page re-crop |
| 13 | Output size wrong for portals; "medium = high" | Real predicted size before export; "Fit under X" presets |
| 14 | Upsell nags even for paying users (Acrobat) | No nag screens, ever |
| 15 | Bloat and battery drain (Adobe Scan 200–300 MB) | < 30 MB base; models on demand or sideloaded; battery budgets |

PDF-specific complaints to avoid:
- Fill & Sign losing typed input.
- Destructive flattening on save.
- Treating real AcroForms as flat forms.
- 300–400 ms UI latency (Acrobat Android).
- Garbled text when copying from PDFs with broken font mappings.
- "Fake" redaction that leaves the text underneath.
- Signing and timestamping split into separate tools.

---

## 3. Differentiators to build toward

1. **Privacy-first and local-first, with proof:** zero trackers, an egress log, a no-INTERNET build option, and reproducible F-Droid builds.
2. **Every destination free**, including self-hosted ones: Paperless-ngx, WebDAV/Nextcloud, SMB, SFTP, S3, generic HTTP/webhook.
3. **Trust-first AI:** every extracted value shows its source crop, a confidence score and a validator check (checksums, arithmetic). A review inbox means nothing is applied silently.
4. **Offline life-admin autopilot:** due dates, renewals, warranties and action items become suggestions you can confirm, without OEM lock-in or the cloud.
5. **A classifier that learns from your corrections**, on device: Paperless-grade auto-filing with no server.
6. **Share-safe check and a privacy firewall:** masked copies of Aadhaar, PAN or card numbers when sharing; PII stripped before any cloud LLM call.
7. **India-ready from day one:** exam photo and signature presets, "Fit under X KB" export, Aadhaar masking, self-attestation, Indic OCR, GST e-invoice QR reading.
8. **A pro PDF toolkit on mobile:** real redaction, PAdES B-B through B-LTA in one flow, a validation panel with trust lists, compare, recipes.
9. **Scanner-as-a-service** for other apps and web portals (`GET_CONTENT`, `IMAGE_CAPTURE`, a SCAN intent), plus Tasker hooks.
10. **Works on 3 GB phones:** the premium experience isn't limited to 8 GB flagships.

---

## 4. Model and library notes (licenses matter for the `foss` flavor)

| Capability | Recommended (`foss`) | License | Notes |
|---|---|---|---|
| LLM runtime | LiteRT-LM (alt: llama.cpp) | Apache-2.0 / MIT | Multimodal, function calling, constrained decoding |
| LLM, flagship tier (≥ 8 GB) | Gemma 4 E2B (E4B optional) | Apache-2.0 *(verify)* | ≈ 2.6 GB; image and audio input |
| LLM, mid tier | Qwen3-0.6B / 1.7B | Apache-2.0 | ≈ 0.6 GB; classification, JSON extraction, NL → filters |
| `play` accelerator | Gemini Nano (ML Kit GenAI) | Proprietary | Foreground only; quotas; device-gated |
| OCR | PP-OCRv5 mobile + Tesseract 5 (alt: docTR) | Apache-2.0 | Detection < 10 MB, recognition ≈ 8–16 MB |
| Layout, tables, formulas | PP-StructureV3 / PP-DocLayout; Granite-Docling-258M | Apache-2.0 | Granite-Docling: page image → structured markup |
| VLM parsing (flagship) | PaddleOCR-VL 0.9B *(license to verify)*; Qwen3-VL-2B | Apache-2.0 | Paddle→LiteRT conversion needs a spike |
| Captions, alt text | Florence-2 (0.23B); SmolVLM2-256M/500M | MIT / Apache-2.0 | `foss` replacement for ML Kit image description |
| Embeddings | multilingual-e5-small (118M, 384-d) or granite-embedding-107m-multilingual | MIT / Apache-2.0 | EmbeddingGemma only in `play` |
| PII detection | GLiNER multi-PII + regex/checksums (Luhn, Verhoeff, PAN, MRZ) | Apache-2.0 | |
| Speech-to-text | Moonshine (≤ 245M), whisper.cpp, Vosk | MIT / MIT / Apache-2.0 | Voice notes, voice commands |
| Text-to-speech | Android TTS; Kokoro-82M via sherpa-onnx; Piper | system / Apache-2.0 / GPL-3.0 | |
| Translation | Bergamot (Firefox Translations) | MPL-2.0 | BabelDOC is a *design* reference only (Python, AGPL) |
| Provenance | c2pa-rs | MIT / Apache-2.0 | "Verified scan" (P2) |

**Do not use** (non-OSI or non-commercial weights): LayoutLMv3 (CC BY-NC-SA), Nougat weights (CC-BY-NC),
Surya weights (CC-BY-NC-SA + revenue terms), Llama (community license), Gemma 3/3n, EmbeddingGemma and
FunctionGemma (Gemma Terms) in `foss`.

---

## 5. MuPDF capability notes (input to ARD spikes)

- **Available (recent releases):**
  - journal undo/redo, `bake` (flatten), font subsetting, page labels, layers (OCG), embedded files
  - FDF, ZUGFeRD profile reading and skew detection (1.25)
  - barcode detection and creation, CSV table extraction and structured-text JSON (1.26)
  - cross-page regex search and Markdown input (1.28)
  - inputs: EPUB, MOBI, FB2, XPS, CBZ, TXT, SVG, TIFF, PSD
  - redaction: text, image and line-art methods
- **Gaps:**
  - **No XFA, ever** (upstream "won't fix"). Use pdf.js in a WebView if XFA is needed (P2).
  - **No PDF/A writer:** we must write the output intent, XMP and full font embedding ourselves, then validate with veraPDF.
  - **No tagged-PDF writer** *(likely)*.
  - **No TIFF or JBIG2 writer** *(likely)*.
  - **Linearization support unclear** in current tools *(verify)*.
  - **Default signature SubFilter is `adbe.pkcs7.detached`**, so PAdES needs a patch.

---

## 6. Regulatory and regional notes

- **India:**
  - Exam and government portals cap file sizes, e.g. SSC documents 50–200 KB (photo 20–50 KB, signature 10–20 KB), UPSC ≤ 300 KB, IBPS photo 200×230 px. University online exams cap uploads at 2–5 MB with timed windows. Rajasthan High Court e-filing caps at 20 MB and requires OCR'd PDF/A on A4.
  - UIDAI and RBI guidance: mask the first 8 Aadhaar digits *and* the QR code.
  - GST e-invoices carry a signed QR code (IRN, GSTIN, amounts).
  - DigiLocker documents are digitally signed.
- **EU:**
  - Businesses must be able to receive structured e-invoices (XRechnung/ZUGFeRD) since 1 Jan 2025 (Germany).
  - The European Accessibility Act has been enforced since June 2025 (PDF/UA relevance).
  - eIDAS and PAdES levels B-B / B-T / B-LT / B-LTA (ETSI EN 319 142).
- **US:**
  - ADA Title II document accessibility (WCAG 2.1 AA), deadline reported as 26 Apr 2027 *(verify)*.
  - Courts commonly require text-searchable PDFs under about 25 MB.
  - IRS record retention runs 3–7 years.
- **Japan:** the Electronic Bookkeeping Act sets scanner requirements (≥ 200 dpi, 24-bit colour, timestamps, searchable by date, amount and counterparty).
- **AI transparency:** label AI-generated content. EU AI Act transparency obligations are phasing in *(verify the timeline)*.
- **Camera:** some regions (e.g. Japan, Korea) require an audible shutter, so a mute option must respect that.

---

## 7. Selected sources

**Scanner market:**
- [Microsoft Lens retirement](https://support.microsoft.com/en-gb/topic/retirement-of-microsoft-lens-fc965de7-499d-4d38-aeae-f6e48271652d) · [Lens timeline](https://www.androidauthority.com/microsoft-lens-pdf-scanner-retirement-timeline-3631730/)
- [Google Drive scanner 2026](https://9to5google.com/2026/05/29/google-drive-document-scanner-wide/) · [ML Kit Document Scanner](https://developers.google.com/ml-kit/vision/doc-scanner)
- [Samsung upgraded scanner](https://www.androidauthority.com/samsung-upgraded-pdf-scanner-for-older-flagships-3660864/)
- [Adobe Scan release notes](https://www.adobe.com/go/scan-android-release-notes) · [CamScanner 2025 summary](https://blog.camscanner.com/2025/12/19/camscanner-releases-2025-annual-summary-highlighting-breakthrough-innovation-and-a-global-user-base-exceeding-300-million/)
- [Genius Scan plans](https://help.geniusscan.com/subscription-plans-and-account-management/plan-details-and-comparison) · [Genius Scan launch-from-app guide](https://help.geniusscan.com/advanced-and-developer-resources/launch-genius-scan-from-another-app-developers-guide.md) · [Genius Scan MDM](https://thegrizzlylabs.com/genius-scan/enterprise/mdm-configuration/)
- [Scanbot Document Quality Analyzer](https://docs.scanbot.io/ios/document-scanner-sdk/document-quality-analyzer/introduction/) · [Scanner Pro smart categories](https://readdle.com/blog/scanner-pro-smart-categories)

**Open-source scanners and integrations:**
- [FairScan](https://github.com/pynicolas/FairScan) · [MakeACopy](https://github.com/egdels/makeacopy) · [OSS Document Scanner issues](https://github.com/ossappscollective/OSS-DocumentScanner/issues) · [Open Note Scanner](https://github.com/allgood/OpenNoteScanner)
- [ODK forum: scanner integration](https://forum.getodk.org/t/a-document-scanning-app-that-integrates-with-collect/57214)
- [Paperless-ngx API](https://raw.githubusercontent.com/paperless-ngx/paperless-ngx/dev/docs/api.md) · [Paperless-ngx advanced usage](https://docs.paperless-ngx.com/advanced_usage) · [paperless-gpt](https://github.com/icereed/paperless-gpt) · [DocuElevate mobile scanning](https://docuelevate.readthedocs.io/en/latest/howto/MobileScanning/)

**PDF suites:**
- [Stirling-PDF docs](https://docs.stirlingpdf.com/) · [Acrobat Android release notes](https://www.adobe.com/go/acrobat-android-release-notes) · [Acrobat prompt editing (TechCrunch)](https://www.techcrunch.com/2026/01/21/adobe-acrobat-now-lets-you-edit-files-using-prompts-generate-podcast-summaries/)
- [DocuSign January 2026 release](https://www.docusign.com/en-gb/releases/january-2026) · [Sejda alternate & mix](https://www.sejda.com/alternate-mix-pdf) · [PDF24 tools](https://tools.pdf24.org/en/all-tools) · [iLovePDF forms](https://www.ilovepdf.com/pdf-forms)
- [MuPDF release history](https://mupdf.com/releases/history) · [MuPDF PDFDocument API](https://mupdf.readthedocs.io/en/latest/reference/javascript/types/PDFDocument.html) · [MuPDF XFA won't-fix](https://bugs.ghostscript.com/show_bug.cgi?id=693446) · [pdf.js XFA](https://hacks.mozilla.org/2021/10/implementing-form-filling-and-accessibility-in-the-firefox-pdf-viewer/)
- [PAdES levels explained](https://idura.eu/blog/pades-signature-levels-explained) · [PDF/UA-2](https://itextpdf.com/blog/itext-news/pdfua-2-introducing-new-pdf-accessibility-standard)

**On-device AI:**
- [ML Kit GenAI](https://developers.google.com/ml-kit/genai) · [LiteRT-LM](https://developers.google.com/edge/litert-lm/overview) · [Gemma 4 Apache-2.0 launch](https://thenextweb.com/news/google-gemma-4-open-models-apache-2-launch)
- [EmbeddingGemma](https://developers.googleblog.com/introducing-embeddinggemma/) · [PP-OCRv5](https://huggingface.co/blog/baidu/ppocrv5) · [Granite-Docling](https://ibm.com/new/announcements/granite-docling-end-to-end-document-conversion)
- [F-Droid forum: policy on libre AI](https://forum.f-droid.org/t/f-droid-policy-on-libre-ai/33279) · [C2PA Android example](https://opensource.contentauthenticity.org/docs/c2pa-android-example/)

**User needs, India and regulation:**
- [UIDAI masking guidance (summary)](https://authbridge.com/checks/aadhaar-masking/) · [Exam photo specs](https://truejobs.co.in/blog/government-exam-photo-upload-guide-size-background-live-phot) · [Gauhati Univ. upload limits](https://web.gauhati.ac.in/otbe/limits)
- [Rajasthan HC e-filing guidelines](https://hcraj.nic.in/hcraj/Allfiles/GuidelinesForEfiling.pdf) · [GST e-invoice QR verification](https://cleartax.in/s/qr-code-verify-app-e-invoicing) · [DigiLocker partner API spec](https://img1.digitallocker.gov.in/assets/img/Digital%20Locker%20Authorized%20Partner%20API%20Specification%20v1.11.pdf)
- [Germany e-invoicing](https://www.cleartax.com/de/en/e-invoicing-for-small-businesses-in-germany) · [Japan e-bookkeeping](https://imagetotable.ai/blog/japan-electronic-bookkeeping-act-guide) · [ADA Title II documents](https://www.siteimprove.com/blog/ada-title-ii-document-accessibility/)
- [Privacy Guides: FairScan](https://discuss.privacyguides.net/t/fairscan-a-simple-and-respectful-document-scanner-for-android/31915) · [Privacy Guides: Android PDF editor](https://discuss.privacyguides.net/t/android-pdf-editor/19836) · [Scanner apps ranked 2026 (aggregator)](https://unstar.app/blog/adobe-scan-camscanner-microsoft-lens-genius-scan-swiftscan-pdf-scanner-apps-ranked-2026)
