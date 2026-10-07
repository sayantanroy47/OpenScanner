# M1 implementation: working state

> Companion to [M1-scanning.md](implementation/M1-scanning.md). That file is the plan; this one is where the
> work actually stands, what is verified, and what is next. It is kept current as phases land.

| | |
|---|---|
| **Started** | 2026-10-07 |
| **Current phase** | 1.1 Foundations on JDK 24 — **7 of 24 tasks done and verified** |
| **Last verified** | commit `3ef033c`; `./gradlew checkModuleGraph check :app:lintFossDebug --continue` → BUILD SUCCESSFUL |
| **Owned decisions** | Full Metro migration (D2, owner's choice) · whole of M1 in scope (owner's choice) |

Each verified step is committed, so `git log` is the record of what actually passed.

---

## 1. Verified green

Everything in this section was run and passed. Nothing else may be assumed.

| Task | State | Evidence |
|---|---|---|
| **1.1-01** JDK 24 | Done | `ANDROID_JAVA_TOOLCHAIN` is gone; `JDK_TOOLCHAIN = 24` in `build-logic`. Gradle, `build-logic` and every module compile and test on JDK 24.0.2, the only JDK on this machine. The foojay resolver is removed from both `settings.gradle.kts` files and the `jdk-toolchain` catalog entry is deleted. `jvmTarget` is now actually set (`AndroidConfig.JVM_TARGET`) for Android and JVM modules alike. |
| **1.1-02** Robolectric on JDK 24 | Done, canary green | Robolectric 4.17 **is** the newest release, so the plan's first choice (upgrade) was already exhausted. The fix is the second choice: `ROBOLECTRIC_JVM_ARGS` in `AndroidCommon.kt` opens the packages Robolectric reflects into. `core/testing/src/test/…/RobolectricCanaryTest.kt` proves the framework loads, a `View` constructs, a descriptor-backed stream reads, every `ThemeVariant` qualifier parses, and night mode reaches the configuration. 5 tests, 0 failures. |
| **1.1-04** `core/testing` | Done | `TestDispatchers`, `TemporaryFileStoreRule`, `FakeClock`, `ThemeVariant` (the 24-combination matrix), `OsScreenshotRule`. The seven private `TestDispatchers` copies are gone; `FileStoreTest` uses the shared rule. `app` and `core:data` depend on it as `testImplementation` only. |
| **1.1-03** Build hygiene (partial) | Mostly done | `TEMPORARY PROBE` deleted; `app/proguard-rules.pro` written; `applyCommonPolicy` de-duplicated with honest KDoc; the orphaned KDoc reattached; the `Â§` mojibake fixed in the files touched; dead `AndroidConfig` helpers removed (`Project.libs`, `Project.version`, `Project.nativeProvider`, `reportLine`); the stale Metro comment in `gradle.properties` replaced with the real `openscanner.native` note; the duplicate `zxing-cpp-android` alias deleted. |
| **1.1-07 `checkModuleGraph`** | Done, green | `[checkModuleGraph] 58 projects, 250 dependency edges, no violation`. One real inversion was found and fixed: see §3. |
| **1.1-08 Lint, no baseline** | Done, green | **0 errors, 0 warnings in all 38 reports** (37 modules + `app:fossDebug`), verified by deleting every lint output directory first so the analysis was real. Policy untouched: `warningsAsErrors`, `abortOnError`, `checkDependencies`, `checkTestSources` and the three `error +=` entries all still on. No `lint-baseline.xml`. No inline `@Suppress`. The only suppressions are three `disable +=` lines with a stated reason, see §2a. |
| **1.1-12 `verifyAll`** | Registered | One root task; `--dry-run` resolves 4,092 tasks. |
| Build fixes found on the way | Done | The catalog pinned `androidx.test:runner 1.8.0` and `espresso 3.8.0`, which **do not exist** on Google Maven; they are now 1.7.0 / 3.7.0. The Compose BOM is applied to `test` and `androidTest` as well as `implementation`, without which `ui-test-junit4` resolves with no version. 197 duplicated test-dependency lines across 28 modules moved into `prepareLibraryUnitTests()` / `prepareUnitTests()`. |

### Measured facts worth keeping

- **Qualifier order.** Robolectric 4.17 accepts `ldrtl-night` and rejects `night-ldrtl`. The canary test
  asserts the whole matrix parses, so a Robolectric upgrade that changes this fails there.
- **Compose test rule.** `androidx.compose.ui.test.junit4.createComposeRule` is deprecated in favour of
  `…junit4.v2`, which drives composition on a `StandardTestDispatcher`. The v2 rule is what the design
  system needs, because a resting-state screenshot must not show a frame mid-animation (1.2-05).
- **`ResourceName`.** An application module must **not** declare a `resourcePrefix`: lint then treats it as
  binding and rejects the launcher icon and `Theme.OpenScanner`. That single line accounted for 63 of 188
  lint errors. Library modules keep their prefix, where a clash is actually possible.

---

## 2. Next: finish 1.1

### 2a. Lint, with no baseline (1.1-08) — **done, green**

Result: `./gradlew lintDebug :app:lintFossDebug --continue` finds **0 errors and 0 warnings** across all
38 reports, with every lint output directory deleted first so the analysis was genuine. The policy was not
weakened. Verify it again with:

```powershell
Remove-Item -Recurse -Force */build/intermediates/lint_intermediate_text_report, app/build/intermediates/lint_intermediate_text_report -ErrorAction SilentlyContinue
.\gradlew.bat lintDebug :app:lintFossDebug --console=plain --continue
```

**The only suppressions** are three `disable +=` entries in `applyCommonLintPolicy()` in `AndroidCommon.kt`,
each with a stated reason, because each is a version-pinning decision rather than a defect:

| Suppressed | Reason |
|---|---|
| `AndroidGradlePluginVersion` | Fires on the mere existence of a newer AGP. The catalog is the one place a version lives and every re-pin is reviewed (ARD §17.1). |
| `NewerVersionAvailable` | Same policy; the flagged `opencv 5.0.0.1` is a major bump, not a re-pin. |
| `OldTargetApi` | The deliberate `compileSdk 37` / `targetSdk 36` gap in `AndroidConfig`: targeting a preview changes runtime behaviour nothing has been tested against. |

There is **no** `lint-baseline.xml` and **no** inline `@Suppress`/`SuppressLint` anywhere.

Substantive fixes made rather than suppressed, so the next reader knows these moved:

- `StaticFieldLeak`: `printPdf` no longer parks a `WebView` in a static field. It returns the view and
  `ShareScreen` holds it in remembered state, destroying it in `DisposableEffect.onDispose`. (1.11-11
  deletes this path entirely.)
- `QueryPermissionsNeeded`: a new `feature/sendto/impl/src/main/AndroidManifest.xml` with `<queries>` for
  `SEND`/`SEND_MULTIPLE` — the first manifest in a library module.
- `NewApi`: `app/src/main/res/values-v29/themes.xml` carries the API-29 contrast attributes over a new
  `Theme.OpenScanner.Base`.
- `ResourceName`: the 17 `os_privacy_*` keys in `feature/settings/impl` became `os_feature_settings_impl_privacy_*`.
- 12 `PluralsCandidate` entries became 8 `<plurals>`; 5 `ConstantLocale` formatters are built per call;
  3 `SuspiciousIndentation`, `EmptySuperCall`, 2 `UseKtx`, 3 `ModifierParameter` and 5 `BomWithoutPlatform`
  all fixed properly.
- **Dead strings were wired up rather than deleted where the current code needed them**: the shell
  placeholders now use the `shell_*` resources; `EnhancePanel` and `DesignGalleryScreen` had their
  hard-coded text externalized (the gallery's token and type *names* stay literal on purpose — they are
  board identifiers); the camera banner maps `camera_unavailable`, and `CameraViewModel.onCameraState`
  records `lastErrorKey` from `CameraState.Failed`.

> **Behaviour change to be aware of:** a camera start failure now shows the error banner. It was silent
> before. No test covered that path.

**Strings deliberately deleted, and the phase that must add them back.** The plan's rule is that a dead
string goes rather than lingering, so these were removed and are named here so no phase is surprised:

| Deleted | Phase that re-adds it |
|---|---|
| `capture/*/values/strings.xml` (the 6 `capture_mode_*` mode titles) | 1.4/1.7 — and the mode picker must also start resolving `CaptureModeInfo.titleKey`, which today names no resource (as `capture/document` never did) |
| `restore`, `empty_trash` | 1.1-16, the Trash screen |
| `go_to_page` | 1.10, the page scrubber |
| `diagnostics_*` | 1.25-02 |
| app-language strings | 1.26-06 |
| Licences and Trash placeholder strings (they move out of `app`) | 1.1-16 builds those screens in `feature/settings/impl` and `feature/library/impl` |

One user-visible hard-coded literal is knowingly left: `ShareScreen.kt`'s `OsChip(text = "x")` clear-range
affordance. 1.11-09 rebuilds that sheet and its own bullet says "strings fixed", so it is fixed there
rather than half-fixed now.

### 2b. Remaining 1.1 tasks, in dependency order

1. **1.1-05 ktlint — set up, formatter working, 219 violations left.** `openscanner.quality` registers
   `ktlintCheck` and `ktlintFormat` on every module (via `JavaExec` over `ktlint-cli` 1.8.0 from the
   catalog, so the CLI version is the pinned one), `.editorconfig` states the style, and `.gitattributes`
   ends the LF/CRLF noise. **`core:model` is fully green**, and 171 files were reformatted safely —
   `checkModuleGraph check :app:lintFossDebug` is still BUILD SUCCESSFUL afterwards.

   **The flag is `-F`, not `--format`.** ktlint 1.8 accepts `--format` and rewrites *nothing*, while
   exiting 1 and printing real violations — so it looks like unfixable violations rather than a dead
   flag. That is now spelled out in `openscanner.quality.gradle.kts`. Run `ktlintFormat` twice: some
   rules need the file to settle first, and the second pass is not a no-op for the first.

   What remains, **89 violations across 28 modules** (351 when the formatter was first made to work,
   219 when this list was first written, 148 after the first hand pass, 112 after the second):

   | Count | Rule | Note |
   |---|---|---|
   | 0 | `when-entry-bracing` | **Done.** Was 62. Eleven files braced by hand; each carries a one-line comment saying why the whole `when` is consistent. |
   | 0 | `import-ordering` | **Done.** Was 17. See the sort rule below — the one that looks trivial and is not. |
   | 0 | `no-empty-first-line-in-class-body` | **Done.** Was 19. The matcher had to key off the opening brace rather than the keyword, because a class header can span lines (`) : Clock() {`). |
   | 0 | `statement-wrapping` | **Done.** Was 6. Every case was two statements on one line inside a lambda (`{ scaleX = scale; scaleY = scale }`) or an `if`-chain used as a value. |
   | 0 | `annotation` (in `core:designsystem`) | **Done there.** Was 10. `OsTheme`'s accessors stacked `@Composable @ReadOnlyComposable` on one line before a `get()`; each annotation now has its own line. Two remain elsewhere. |
   | | | **`core:designsystem` is fully green — a whole module done, so it can be used as the reference.** |
   | 29 | `indent` | needs a hand; contextual |
   | 15 | `blank-line-between-when-conditions` | insert a blank line between `when` conditions once any condition is multi-line |
   | 13 | `if-else-wrapping` | stylistic |
   | 8 | `max-line-length` | needs a hand |
   | 4 | `no-blank-line-in-list` | mechanical |
   | 3 each | `binary-expression-wrapping`, `modifier-list-spacing`, `kdoc`, `no-consecutive-comments`, `annotation-spacing` | the `kdoc`/`no-consecutive-comments` pairs are two KDoc blocks in a row, where the first is dangling and should merge into the one that follows |
   | 2 | `annotation` | the same stacked-annotation case outside the design system |
   | 1 each | `filename`, `wrapping`, `spacing-between-declarations-with-annotations` | mechanical |

   **`kdoc` + `no-consecutive-comments` come as a pair.** A block comment that ends up above another one
   is a *dangling* KDoc: ktlint rejects it, and the fix is to merge its text into the block that follows
   rather than delete it. `core:designsystem/glass/GlassSurface.kt` and `component/Display.kt` were both
   this, and both had a genuinely useful paragraph that belonged on the declaration below — the glass
   surface's constraints (at most 3–4 surfaces per screen, camera controls always frosted) and the
   display components' shared purpose.

   **How ktlint orders imports** (this cost two attempts; the first *increased* the count from 17 to 49,
   which is how the mistake was caught):

   - Case-sensitive **ordinal** comparison, not culture-aware. `Sort-Object` is culture-aware and puts
     `draw` before `Modifier` and `blur` before `HazeInput`; ordinal puts every capital first, because
     `'M'` is 0x4D and `'d'` is 0x64.
   - Two tiers. Tier 0 is everything else; tier 1 is `java.`, `javax.`, bare `kotlin.` and aliased
     imports. A whole-line ordinal sort does **not** achieve this, because `kotlinx.` sorts after `java.`
     (`'k'` > `'j'`) — so `kotlinx.coroutines.withContext` must stay in tier 0 for `kotlin.time.Clock` to
     land after it. That was the `CapturePersistence.kt` case.
   - No comment may sit inside the import block. `OsScreenshotRule.kt` had a four-line note between two
     imports; the note moved below the block, where it still explains the choice.

   **Do not script anything beyond these two rules.** Two attempts at `when-entry-bracing` were made and
   both were reverted, because a block-aware rewrite of Kotlin in PowerShell corrupts the file quietly:
   the first dropped the whitespace between entries and welded `}}` onto the end of each block, and the
   second mistook the `let {` lambda inside a `when` subject for the `when` body and rewrote the rest of
   the file as entries. **Both were caught by reading the diff, not by a test**, which is the whole reason
   that pass was done by hand. The rules marked "mechanical" above are mechanical to *recognise*, not to
   rewrite.

   `tools/oneshot/ktlint-mechanical.ps1` did the safe text transforms (final newlines, blank first
   lines, consecutive blank lines, blank line before a brace). **It was too eager in one way and
   `tools/oneshot/fix-kdoc-annotation-gap.ps1` reverses it**: it inserted a blank line between a KDoc
   block and its annotation, which detaches documentation from the declaration it documents. Both
   scripts are idempotent and both are kept as the record of what was done. Do not re-run the first
   without the second.

   **`verifyAll` now includes `ktlintCheck`** — it resolves gates by name, so it picked up all 42 tasks
   and its graph grew to 4,135. `verifyAll` therefore fails until these 219 are cleared. That is the
   gate working, not a regression.
2. **1.1-06 Konsist** — new standalone module `tools/konsist` added to the standalone list in
   `settings.gradle.kts`. Rules: layering from `extra["openscanner.moduleTaxonomy"]`; no `Color(`/hex or
   `FontFamily` outside `core:designsystem`; no `java.net`/`HttpURLConnection` outside `core:security`; no
   `android.*` in `engine:*:api`; every `EntryInstaller` is registered.
3. **1.1-09 Licenses** — `licensee` **1.14.1** in `app` with an OSI allowlist (the catalog says 5.0.0, which
   does not exist); a `checkFossClasspath` task rejecting `com.google.android.gms`, `com.google.mlkit`,
   `com.google.firebase` from `fossReleaseRuntimeClasspath`; commit `gradle/verification-metadata.xml` and
   `renovate.json`.
4. **1.1-10 SPDX** — add `// SPDX-License-Identifier: AGPL-3.0-or-later` to every source file, and an
   `spdxCheck` task in `openscanner.quality` that keeps it.
5. **1.1-11 Screenshot tests** — `openscanner.screenshots` applying Roborazzi, parameterised by
   `ThemeVariant`. Cover Library, Document, Review, Share, Search, Settings sections, Camera chrome (fake
   facade) and the design gallery. Also fix `DesignGalleryScreen.GlassSection`, which ignores
   `GlassSurface`'s `tierOverride` and so draws the same tier three times.
6. **1.1-13 first `androidTest` source sets** — `core/database` (`MigrationTestHelper` harness) and
   `core/data` (`CapturePersistence`, trash).
7. **1.1-14 database baseline v2** — `fallbackToDestructiveMigrationFrom(1)`, fix the KDoc that claims a
   1→2 migration exists, and write `docs/database.md`.
8. **1.1-15 reconciliation bug** — `DocumentDao.allIds()` excludes trashed documents, so
   `CapturePersistence.reconcileAtStartup()` deletes trashed documents' files. Add
   `allIdsIncludingTrashed()` and use it.
9. **1.1-16 remove stand-ins** — delete `Flags.SAMPLE`, `SampleFlagCard`, its strings and the hard-coded
   `"ml_detection"` key in `AppContainer`; build the **Trash screen** (trashed documents, days left,
   restore, delete forever with undo — completes FR-LIB-006); build the **Licenses screen** from licensee
   output (NFR-LEGAL-001); remove `DiagnosticsRoute` and delete `PendingScreen`. The `shell_*` placeholder
   strings currently in `app` go with the placeholder screens, and the real Trash and Licences strings move
   into `feature/library/impl` and `feature/settings/impl`.
10. **1.1-17 WorkManager** — `OpenScannerApplication` implements `Configuration.Provider`; the manifest
    drops `WorkManagerInitializer`; a `WorkerFactory` registry in `core:domain` replaces the static
    `TrashWorkerFactory` bridge.
11. **1.1-18 `EngineSessions` → `core/common` `EngineMemory`**, so an engine module can register a session
    without depending on `app`.
12. **1.1-19 Metro, full migration** (owner's decision: attempt the complete migration). Add the Metro
    runtime to the catalog (`metro-runtime` / `metro-compiler` aliases are already there), create the
    `AppGraph`, and move `EntryInstaller`, `SettingsSection`, `CaptureMode`, `Exporter`, `PipelineStep`,
    `DocumentDetector` and `TextRecognizer` out of `ShellContributions.kt` into `@ContributesIntoSet`
    contributions.
13. **1.1-20 `newModule`** — `./gradlew newModule -Pkind=feature|capture|engine -Pname=…` in `build-logic`,
    with templates (build file, manifest, package, strings, a test). Must work on Windows and Linux, so no
    shell scripts. Fix the `scripts/new-module` reference in `settings.gradle.kts`.
14. **1.1-21 native convention** — `openscanner.android.native` with `ndkVersion = "28.2.13676358"`,
    `externalNativeBuild { cmake }`, ABI filters and `-DOS_NATIVE_SOURCE=ON`, enforcing the
    `openscanner.native` rule (`prebuilt` only in debug; a release build fails). Prove it with
    **libjpeg-turbo 3.2.0** in a new `engine/imaging/codec` exposing `JpegCodec.encode/decode`.
    **NDK 28.2 is not installed** — only 25.1, 26.3 and 27.0 are under `B:\AndroidSDK\Sdk\ndk`.
15. **1.1-22 eval harness** — standalone `tools/eval` (JVM): a `Corpus` manifest loader, a `Runner`
    interface, JSON and Markdown reports in `build/eval/`, and a `tools/eval/fetch` Gradle task.
    `docs/models.md` (the model register) and `eval/README.md`.
16. **1.1-23 docs** — PRD §13 release table, ARD §17 (JDK 24), the `jdk 17` text in
    `settings.gradle.kts`, DEFERRALS.
17. **1.1-24 acceptance tests** — FR-LIB-005 rename and details sheet; FR-SEC-009 MediaStore finds no
    scans; FR-UX-005 every destructive action shows undo.

### 2c. Exit checklist

- A fresh clone builds and checks green with only JDK 24 installed.
- `./gradlew verifyAll` and the local emulator lane pass.
- `grep -rn "PendingScreen\|sample_placeholder\|TEMPORARY PROBE" --include=*.kt --include=*.kts` finds nothing.
- D2 resolved and recorded.

---

## 5. The two root gates (1.1-07, 1.1-12)

Both live in `build-logic/src/main/kotlin/app/openscanner/buildlogic/ProjectGraph.kt`, registered from the
new `openscanner.root` precompiled script plugin that the root build file applies by id. They are in a
convention plugin rather than in `build.gradle.kts` because a build-logic function is not visible to the
root script: the classpath `includeBuild("build-logic")` provides goes to subprojects.

- **`checkModuleGraph`** reads every project dependency edge and applies `ModuleGraph.allowed`. Verified
  working: it reported exactly the violations that exist and nothing else.
- **`verifyAll`** depends on the four assemble variants (`foss`/`play` × debug/release) plus `check`,
  `checkModuleGraph`, `verifyRoborazzi`, `ktlintCheck`, `spdxCheck` and `checkFossClasspath`. The last four
  do not exist yet and are resolved by name, so the gate grows as those tasks land — which is what the
  plan means by "plus the interop tasks once they exist". Verified: `--dry-run` resolves 4,092 tasks.

### The engine-family finding, and how it was resolved

`checkModuleGraph`'s first real run reported four edges. One was genuine:

```
:engine:ocr:api must not depend on :engine:pdf:api
```

`engine/ocr/api/…/PdfTextLayer.kt` built `PdfWord` values, a type owned by `engine:pdf:api`, so the OCR
contract depended on the PDF engine to describe its own output. Resolved by moving the conversion to where
it belongs: `PdfTextLayer.kt` and `PdfTextLayerTest.kt` now live in `engine/pdf/api` (the test moved out of
`OcrDocumentCodecTest`), and the dependency runs `engine:pdf:api → engine:ocr:api`. The writer is what needs
text; OCR must not have to know a PDF exists.

The other three were the rule being too blunt, and the rule was corrected rather than the code:

- `engine:pdf:mupdf → engine:pdf:api` and `engine:imaging:native → engine:imaging:api` are an engine
  *implementing* its own family's `api`. That is the seam working as designed.
- The remaining question was whether one engine family may reach another at all. It must: the PDF text
  layer converts OCR output. So the invariant is not prohibition but **direction**, now written down as
  `ModuleGraph.ENGINE_FAMILY_ORDER = [ocr, imaging, pdf]` — a higher family may depend on a lower one and
  never the reverse, which also makes a cycle between two engines impossible.

The `PdfTextLayer.overlapOf` defect the plan names in 1.8-13 (it compares the word's height with itself, so
it is always 1) was carried across **unchanged**, with a KDoc note saying so, because this change was a move
and nothing else. 1.8-13 fixes it and the test beside it asserts the corrected number.

---

## 4. Environment facts

| | |
|---|---|
| JDK | 24.0.2 (`C:\Program Files\Java\jdk-24`) — the only one installed |
| Gradle | 9.8.0 through the wrapper; `GRADLE_USER_HOME=D:\Gradle` |
| Android SDK | `B:\AndroidSDK\Sdk` |
| AVD | `Rekindle_API36` (API 36 google_apis_playstore x86_64). No API 26/30/35 image is installed. |
| NDK | 25.1.8937393, 26.3.11579264, 27.0.12077973 — **28.2 is not present** |
| CMake | 3.22.1 |
| Network | available (Maven Central, Google Maven, GitHub all reachable) |

---

## 5. How to verify

```powershell
# Every host-side gate the plan requires (1.1-12)
.\gradlew.bat verifyAll --console=plain

# The host test lane on its own
.\gradlew.bat check --console=plain --continue

# The module graph on its own (1.1-07)
.\gradlew.bat checkModuleGraph --console=plain

# One module's host tests
.\gradlew.bat :core:testing:testDebugUnitTest --console=plain

# Lint, no baseline
.\gradlew.bat :app:lintFossDebug --console=plain

# The full text report
# app\build\intermediates\lint_intermediate_text_report\fossDebug\lintReportFossDebug\lint-results-fossDebug.txt
```

The emulator lane needs an AVD with a matching system image; `Rekindle_API36` is the only one present, so
`connectedFossDebugAndroidTest` currently runs against API 36 rather than the API 26/30/35 the plan names.
