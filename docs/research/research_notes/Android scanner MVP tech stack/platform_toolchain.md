# Android platform, build toolchain and core Jetpack/Kotlin libraries for OpenScanner (state as of 6 October 2026)

Scope: Kotlin/KSP/Gradle/AGP/JDK, SDK levels and Play requirements, Compose and Material 3, Navigation 3, core AndroidX and kotlinx libraries, dependency injection, persistence (Room/SQLite/DataStore/WorkManager), image loading, startup and runtime performance tooling, test and lint tooling, and minSdk trade-offs. Camera, OCR and PDF libraries are out of scope (other researchers cover them).

Notes on method and date reliability (applies throughout):
- Versions for androidx come from developer.android.com release pages (androidx versions page last updated 23 Sep 2026). Versions for non-Google libraries come from Maven Central `maven-metadata.xml` (`<release>` plus `<lastUpdated>` timestamp). `<lastUpdated>` is normally the publish time of the newest version; that is how dates are inferred where no release page gave one.
- GitHub release pages show dates without a year for the current year. Several fetches mislabelled them as "2024". Where that happened I corrected the year to 2026 using the Maven `lastUpdated` timestamp or the Kotlin version the release was built against, and I say so.
- "Inferences" are my reasoning, not things the sources state.

---

## 1. Kotlin (K2), KSP2, Gradle, AGP, JDK, configuration cache / isolated projects, compileSdk/targetSdk and Google Play rules

### Takeaway
Latest stable toolchain: **Kotlin 2.4.20** (7 Sep 2026), **KSP 2.3.12** (9 Sep 2026), **AGP 9.4.0** (Sep 2026, needs Gradle 9.6.0+ and JDK 17+, supports up to API 37), and **Gradle 9.8.0** (late Sep / 1 Oct 2026). Google Play has required **targetSdk 36 (Android 16)** for new apps and updates since **31 Aug 2026**. Android 17 (API 37) has been stable since June 2026, and AGP 9.4 can compile against it. The configuration cache is mature but still off by default. Isolated Projects only became "incubating" in Gradle 9.7, so it isn't ready to depend on yet.

### Cited Findings
**Kotlin**
- Kotlin 2.4.20 is the latest stable release (tooling release), released 7 Sep 2026. Earlier: 2.4.10 (14 Jul 2026), 2.4.0 language release (3 Jun 2026), 2.3.21 (23 Apr 2026), 2.3.20 (16 Mar 2026), 2.3.0 (16 Dec 2025). Next planned: 2.5.0 in Dec 2026, 2.5.20 in Mar 2027. — [Kotlin releases](https://kotlinlang.org/docs/releases.html)
- Kotlin 2.4.20 is "fully compatible with Gradle 7.6.3 through 9.7.0", and newer Gradle versions can also be used. It adds an experimental native-image `kotlinc` for faster compiler startup. Compiling `when` via `invokedynamic` (JVM 21+ targets) is now stable and on by default. The release notes say nothing new about KAPT. — [What's new in Kotlin 2.4.20](https://kotlinlang.org/docs/whatsnew2420.html)

**KSP**
- KSP latest is **2.3.12** (Maven `release` 2.3.12, `lastUpdated` 2026-09-09). Earlier 2.3.x releases go back to 2.3.3. — [Maven Central metadata: symbol-processing-api](https://repo1.maven.org/maven2/com/google/devtools/ksp/symbol-processing-api/maven-metadata.xml)
- KSP1 is deprecated. A property `warn.on.ksp1.usage=false` was added to silence the KSP1 warnings. KSP2 now uses its own version numbers (2.x.y) that no longer track Kotlin versions. 2.3.7 "bumped Kotlin target language version to 2.3". 2.3.10 deprecated the `ksp(...)` configuration in KMP projects. — [KSP GitHub releases](https://github.com/google/ksp/releases) (the fetch printed the release dates with the wrong year, 2024; Maven metadata confirms 2.3.12 is from Sep 2026)

**Android Gradle Plugin**
- **AGP 9.4.0** is the latest stable release ("September 2026"; the page was last updated 1 Oct 2026). Minimum and default Gradle **9.6.0**, SDK Build Tools 36.0.0, default NDK 28.2.13676358, **JDK 17** (minimum and default), **max API level 37**. It adds `android.newDsl.optOut=:module` as a temporary escape hatch before AGP 10 makes the new Variant API mandatory, and strict dynamic-feature flavor parity (`android.enforceDynamicFeatureVariantMatching=true`, which becomes the default in AGP 10). — [AGP release notes](https://developer.android.com/build/releases/gradle-plugin)
- AGP 9.5 is in alpha (core 1.19.1 notes mention "AGP 9.5.0-alpha04+"). — [androidx core releases](https://developer.android.com/jetpack/androidx/releases/core)
- **AGP 9.0** (Jan 2026; 9.0.1 notes) introduced **built-in Kotlin support, on by default**: "you no longer have to apply the `org.jetbrains.kotlin.android` … plugin". AGP 9.0 has a runtime dependency on KGP 2.2.10, needs Gradle 9.1.0+ and JDK 17, and uses the new DSL interfaces only (`applicationVariants`/`libraryVariants` removed in favour of `androidComponents.onVariants`). New defaults: `android.r8.optimizedResourceShrinking=true`, `android.r8.strictFullModeForKeepRules=true`, `android.uniquePackageNames=true`, `android.enableAppCompileTimeRClass=true` (non-final R in apps), `android.sdk.defaultTargetSdkToCompileSdkIfUnset=true`, `resValues` and `shaders` build features off by default, `proguard-android.txt` disallowed, and library consumer rules can't contain global options such as `-dontoptimize`. It also adds the R8 option `-processkotlinnullchecks [keep|remove_message|remove]` (default `remove_message`). — [AGP 9.0 release notes](https://developer.android.com/build/releases/agp-9-0-0-release-notes)
- AGP 9.3+ adds a simplified release DSL, `optimization { enable = true }`, which turns on code and resource optimization. R8 full mode has been the default since AGP 8.0. Optimized resource shrinking is on by default from AGP 9.0, and Google reports "over 50% in app size" improvements for apps that share many resources across form factors. — [Enable app optimization](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization)

**Gradle and JDK**
- **Gradle 9.8.0** is the latest stable release. The releases page dates it **24 Sep 2026**, but the 9.8.0 release notes say **1 Oct 2026** (conflict, see Gaps). Earlier: 9.7.1 (19 Aug 2026), 9.7.0 (6 Aug 2026), 9.6.1 (26 Jun 2026), 9.6.0 (18 Jun 2026). The 8.x line still gets patches (8.14.5, 7 May 2026). — [Gradle releases](https://gradle.org/releases/); [Gradle 9.8.0 release notes](https://docs.gradle.org/current/release-notes.html)
- Gradle 9.8.0: "A JVM version between 17 and 27 is required to execute Gradle". The embedded Kotlin is 2.4.10 (language version 2.2). It is tested with Kotlin 2.0.0 through 2.4.20-RC2 and with AGP 9.0 through 9.5.0-alpha02. — [Gradle compatibility matrix](https://docs.gradle.org/current/userguide/compatibility.html)
- Gradle 9.8.0 claims Windows builds on affected machines are "up to 45% faster" (it detects slow system clocks). — [Gradle 9.8.0 release notes](https://docs.gradle.org/current/release-notes.html)
- **Configuration cache:** "By default, Gradle does not use the Configuration Cache." Turn it on with `org.gradle.configuration-cache=true`. Loading is always parallel. Parallel storing (`org.gradle.configuration-cache.parallel=true`) is still incubating. — [Gradle docs: enabling configuration cache](https://docs.gradle.org/current/userguide/configuration_cache_enabling.html)
- **Isolated Projects:** "an incubating feature", promoted from experimental to incubating in **Gradle 9.7.0**. Turn it on with `org.gradle.isolated-projects=true`. The docs do not say whether AGP or KGP are compatible. — [Gradle docs: Isolated Projects](https://docs.gradle.org/current/userguide/isolated_projects.html)

**SDK levels and Google Play**
- Google Play: "Starting August 31 2026: New apps and app updates must target Android 16 (API level 36) or higher" (Wear OS and Automotive 35; TV and XR 34). Existing apps must target API 35+ to stay visible to new users on newer OS versions. Extensions to **1 Nov 2026** are available on request. — [Play target API requirements](https://developer.android.com/google/play/requirements/target-sdk)
- Android 17 (API 37) went stable on **16 Jun 2026**. A "Minor SDK Release" is planned for Q4 2026. — [Wikipedia: Android 17](https://en.wikipedia.org/wiki/Android_17). Google's Android 17 page (last updated 1 Jul 2026) confirms API 37 and lists QPR betas (37.1/37.2). Behavior changes for apps targeting 37 include "Restrictions on orientation and resizability are ignored", background audio hardening and a MessageQueue behavior change. — [Android 17 developer page](https://developer.android.com/about/versions/17)
- androidx core 1.18.0 moved its compileSdk to API 36.1. — [androidx core releases](https://developer.android.com/jetpack/androidx/releases/core)

### Inferences
- **Recommended baseline:** Kotlin 2.4.20, AGP 9.4.0 with built-in Kotlin (drop `kotlin-android` from the convention plugins), Gradle 9.8.0 (inside Gradle's tested AGP range 9.0–9.5α), JDK 17 toolchain (21 is fine for running Gradle), KSP 2.3.12 only where needed (Room). Use **compileSdk 37 and targetSdk 36** now. Move to 37 once the camera/crop screens have been tested against the Android 17 rule that orientation and resizability restrictions are ignored, because a scanner UI usually locks portrait. API 36 already meets the Play rule.
- Turn on the **configuration cache** (`org.gradle.configuration-cache=true`) and build caching from day one. It is mature, and AGP 9 is built around it. Don't enable Isolated Projects in CI until AGP and Kotlin explicitly support it; just keep the convention plugins free of cross-project configuration (`allprojects`/`subprojects`) so it can be switched on later.
- Kotlin 2.4.20 is only listed as "fully compatible" with Gradle up to 9.7.0. Gradle 9.8 tests Kotlin up to 2.4.20-RC2. Expect deprecation warnings at most. If the team wants zero warnings, pinning Gradle 9.7.1 is a safe fallback.
- Built-in Kotlin plus the new DSL means older third-party Gradle plugins can break. Choose plugins that state AGP 9 support (for example the Baseline Profile plugin in benchmark 1.5.0 and Paparazzi 2.0.0-alpha, both covered below).

### Gaps
- Exact AGP 9.4.0 release day: the page only says "September 2026".
- Gradle 9.8.0 date: the releases page says 24 Sep, the release notes say 1 Oct. Not resolved.
- Whether core 1.19.x requires compileSdk 37: one fetch claimed it, but that was the summarizer's guess, so it's unverified.
- K2 KAPT status in 2026 wasn't checked (not needed if the project avoids KAPT).
- Isolated Projects compatibility of AGP 9.4 and KGP 2.4.20 wasn't found in primary docs.

---

## 2. Jetpack Compose versions, Material 3 Expressive, MotionScheme and Compose performance features

### Takeaway
**Compose BOM 2026.09.00** maps to ui/foundation/runtime/animation **1.12.1** (9 Sep 2026), **material3 1.4.0** and **material3-adaptive 1.3.0**. Material 3 Expressive components are being promoted to non-experimental, but **only in the 1.5.0 alpha line** (1.5.0-alpha29, 23 Sep 2026). On stable 1.4.0 most Expressive APIs still need opt-in. Strong skipping has been on by default since Kotlin 2.0.20. Pausable composition in lazy prefetch was turned on by default in Compose 1.10, then turned off by default again in 1.10.6 for stability. The new SlotTable (1.11) is opt-in.

### Cited Findings
- Latest BOM is **2026.09.00**: ui 1.12.1, foundation 1.12.1, runtime 1.12.1, animation 1.12.1, material3 1.4.0, material3-adaptive 1.3.0. Earlier BOMs: 2026.08.00 (1.12.0), 2026.06.01 (1.11.4), 2026.06.00 (1.11.3), 2026.05.01 (1.11.2). Material3 has been 1.4.0 in every one of these. — [Compose BOM mapping](https://developer.android.com/develop/ui/compose/bom/bom-mapping)
- AndroidX versions table (updated 23 Sep 2026): compose ui/foundation/runtime/animation/material stable 1.12.1, alpha 1.13.0-alpha03. material3 stable 1.4.0, alpha 1.5.0-alpha29. material3.adaptive stable 1.3.0, alpha 1.4.0-alpha02. The `compose.compiler` androidx artifact is frozen at 1.5.15 (Aug 2024) because the compiler now ships with Kotlin. — [AndroidX versions](https://developer.android.com/jetpack/androidx/versions)
- Compose runtime and foundation stable dates: 1.10.0 on 3 Dec 2025, 1.11.0 on 22 Apr 2026, 1.12.0 on 12 Aug 2026, 1.12.1 on 9 Sep 2026. — [Compose runtime releases](https://developer.android.com/jetpack/androidx/releases/compose-runtime); [Compose foundation releases](https://developer.android.com/jetpack/androidx/releases/compose-foundation)
- **Material 3 Expressive:** the 1.5.0-alpha releases promote Expressive APIs to non-experimental. Examples: expressive Button APIs; FAB and FAB Menu ("Graduate FAB and FAB Menu APIs from Experimental Expressive"); ToggleButtons (alpha19); ButtonGroup and FloatingToolbar (alpha22); TopAppBar/Flexible app bars and expressive list items (alpha23); slot-based SearchBar/SearchBarState (alpha24). — [Compose Material3 releases](https://developer.android.com/jetpack/androidx/releases/compose-material3)
- Compose Dec '25 release (blog, 3 Dec 2025): Compose 1.10, Material 3 1.4, BOM 2025.12.00. "Pausable composition in lazy prefetch is now enabled by default". Internal benchmarks show "Compose now matches the performance you would see if using Views" for scrolling. It also introduced the new `retain()` API. — [Android Developers Blog, Dec 2025](https://android-developers.googleblog.com/2025/12/whats-new-in-jetpack-compose-december.html)
- Foundation 1.10.6 (11 Mar 2026): "`ComposeFoundationFlags.isPausableCompositionInPrefetchEnabled` is disabled by default to address stability concerns". The flag was removed entirely in 1.13.0-alpha03. 1.12.0-alpha01 added an opt-in **dynamic cache window** for lazy lists, grids and staggered grids: prefetch ahead by the average visible item size, minimum 10% and maximum 50% of the viewport. 1.11/1.12 added BasicTextField min-size and height-in-lines optimizations. 1.11.0-alpha01 added `MeasuredSizeAwareModifierNode`. — [Compose foundation releases](https://developer.android.com/jetpack/androidx/releases/compose-foundation)
- Runtime 1.11.0 has a **rewritten SlotTable** ("link buffer"). Reordering a long list "can recompose over twice as fast", and "most other operations are on the order of 10% faster". It is **off by default**: enable `ComposeRuntimeFlags.isLinkBufferComposerEnabled`, or use the R8 `-assumevalues` rule given in the notes. 1.10.0 added `retain`/`RetainedEffect`. 1.11.0-alpha01 added `RecompositionTracer`. 1.11.0-alpha03 added `SnapshotFlowManager`. 1.10.0-alpha03 added group-key stack traces that work in minified apps (mapping generated by the Compose compiler plugin from Kotlin 2.3.0; off by default, enable with `ComposeStackTraceMode.GroupKeys`). 1.12.0 added `SideEffect` with keys. — [Compose runtime releases](https://developer.android.com/jetpack/androidx/releases/compose-runtime)
- **Strong skipping:** "Strong Skipping is enabled by default in Kotlin 2.0.20." All restartable composables become skippable, and lambdas with unstable captures are remembered automatically. — [Strong skipping docs](https://developer.android.com/develop/ui/compose/performance/stability/strongskipping)
- Compose compiler Gradle plugin `featureFlags`: `StrongSkipping` (on by default) and `OptimizeNonSkippingGroups` (off by default). — [Compose compiler options](https://kotlinlang.org/docs/compose-compiler-options.html)

### Inferences
- Use **BOM 2026.09.00** (Compose 1.12.1, M3 1.4.0, adaptive 1.3.0). For Expressive, two options. (a) Stay on stable 1.4.0 and `@OptIn(ExperimentalMaterial3ExpressiveApi::class)` only for MotionScheme and a few components (theme, LoadingIndicator, button groups). (b) Pin `material3:1.5.0-alpha29`, where most Expressive APIs are now non-experimental. Option (a) is safer for a small team. Option (b) means alpha churn, but the APIs the app writes against are much closer to final. Since the 1.5 alpha line has reached alpha29 with APIs graduating, a 1.5.0 stable looks fairly close, but no source gives a date.
- Performance switches worth testing behind Macrobenchmark and JankStats before shipping:
  1. the new SlotTable flag (gains up to 2x on reorder-heavy grids such as the library grid);
  2. the dynamic lazy cache window flag;
  3. `OptimizeNonSkippingGroups`.

  Turn each on only if the benchmarks show a measurable win and no regressions. Pausable prefetch is currently off by default for stability reasons, so don't force it on.
- Strong skipping is the default, so a stability configuration file (`stabilityConfigurationFiles`) is mainly useful to mark domain models from non-Compose modules (for example `core:model`) as stable, which avoids needless recompositions when equality matters. Using `kotlinx.collections.immutable` types in UI state also helps here.

### Gaps
- **Material3 1.4.0 release date conflicts.** The material3 page fetch said 23 Sep 2026, but the Dec 2025 blog already lists "Material 3: 1.4", and BOM 2026.05.01 already maps to 1.4.0. So 1.4.0 must be from 2025 (probably Sep 2025, not verified). The 23 Sep 2026 date almost certainly belongs to 1.5.0-alpha29.
- I couldn't confirm whether `MaterialExpressiveTheme` and `MotionScheme.expressive()` are still `@ExperimentalMaterial3ExpressiveApi` in stable 1.4.0.
- What removing the pausable-prefetch flag in 1.13.0-alpha03 means: always on, or removed altogether? Not stated in the excerpt.
- `PausableComposition` as a Compose compiler feature flag and its default weren't found.

---

## 3. Navigation 3, adaptive layouts and predictive back

### Takeaway
**Navigation 3 is stable.** 1.0.0 shipped 19 Nov 2025 and **1.2.0** shipped 23 Sep 2026 (1.3.0-alpha01 the same day). It has built-in predictive-back handling, a results API, a KMP-ready deep-link API and ViewModel scoping per entry through `lifecycle-viewmodel-navigation3`. Classic Navigation is at 2.10.2. **material3-adaptive is 1.3.0.** It's a good fit for a new Compose-only, single-Activity app.

### Cited Findings
- navigation3: 1.0.0 stable on 19 Nov 2025; **1.2.0 stable on 23 Sep 2026**; 1.3.0-alpha01 on 23 Sep 2026. 1.2.0 adds `ResultEventBus` and `ResultEffect` (results between entries); a deep-link API (`DeepLinkRequest`, `UriDeepLinkMatcher` with a kotlinx.serialization serializer) that works on KMP; `NavigationBackHandler` and `rememberNavigationEventState`; support for predictive back starting mid-way through a forward animation; and a default `NavEntry.contentKey` made of key plus class. Shared elements were added in 1.1.0-alpha01 (pass a `SharedTransitionScope` to `NavDisplay`). `NavBackStack` is `@Serializable`. The runtime is KMP; the UI artifact is Android-only. 1.3.0-alpha01 fixes the predictive back animation handoff by switching to `DeferredAnimatedContent`. — [Navigation3 releases](https://developer.android.com/jetpack/androidx/releases/navigation3)
- androidx navigation (classic) stable 2.10.2; material3.adaptive stable 1.3.0, alpha 1.4.0-alpha02 (versions table, 23 Sep 2026). — [AndroidX versions](https://developer.android.com/jetpack/androidx/versions)
- Lifecycle 2.10.0 added the `lifecycle-viewmodel-navigation3` artifact, used with `rememberViewModelStoreNavEntryDecorator()` in `NavDisplay`. In 2.11.0, `ViewModelStoreNavEntryDecorator` accepts a `ViewModelStoreOwner` (to pass `CreationExtras` and factories), and `removeViewModelStoreOnPop` is deprecated in favour of automatic clearing. — [Lifecycle releases](https://developer.android.com/jetpack/androidx/releases/lifecycle)
- Activity 1.12.0 (19 Nov 2025) rebuilt `OnBackPressed` on top of the new **NavigationEvent** library. `NavigationEventDispatcher` is available in `ComponentActivity`. Predictive back callbacks and `PredictiveBackHandler` have existed since activity 1.8.0. — [Activity releases](https://developer.android.com/jetpack/androidx/releases/activity)

### Inferences
- Use **Navigation 3 1.2.0** with type-safe `@Serializable` keys: Home/Library → Camera → Crop/Enhance → Export. The back stack is a plain `SnapshotStateList` the app owns, which suits UDF and makes it easy to handle deep links from the home-screen widget (straight to the Camera key) without loading extra graph machinery at startup.
- For the widget-to-camera budget (< 700 ms), make the widget's intent start the Activity with an initial back stack of `[Camera]` (or `[Home, Camera]`). That way Home and its data never compose before the camera preview starts.
- material3-adaptive 1.3.0 (list-detail for library/document on tablets and foldables) is optional for the MVP. With minSdk 26 phones as the reference devices, add it only when needed to keep startup class loading down.

### Gaps
- Whether a `material3-adaptive-navigation3` scene-strategy artifact exists, and its version: not verified.
- Navigation3 1.1.0 release date: not captured.

---

## 4. Lifecycle/ViewModel, Activity, Core, kotlinx.coroutines, kotlinx.serialization, kotlinx.collections.immutable

### Takeaway
Latest stable: **lifecycle 2.11.0** (17 Jun 2026), **activity 1.13.0** (11 Mar 2026), **core 1.19.1** (23 Sep 2026), **kotlinx.coroutines 1.11.0** (~8 May 2026), **kotlinx.serialization 1.11.0** (9 Apr 2026; 1.12.0-RC on 4 Sep 2026), **kotlinx.collections.immutable 0.5.2** (~28 Aug 2026). Many androidx libraries raised their minSdk to 23 in 2025 and WorkManager 2.12 raised it to 24, so minSdk 26 is still above every library floor found here.

### Cited Findings
- Lifecycle: 2.9.0 on 7 May 2025; 2.10.0 on 19 Nov 2025 ("The minSdk has changed from API 21 to API 23"; adds `rememberLifecycleOwner` and the navigation3 ViewModel decorator); **2.11.0 on 17 Jun 2026** (`rememberViewModelStoreProvider`/`rememberViewModelStoreOwner` for scoped ViewModels, for example per pager page; ViewModel-Compose and ViewModel-Navigation3 on all KMP targets); 2.12.0-alpha04 on 23 Sep 2026. — [Lifecycle releases](https://developer.android.com/jetpack/androidx/releases/lifecycle)
- Activity: 1.11.0 on 10 Sep 2025; 1.12.0 on 19 Nov 2025 (NavigationEvent integration; minSdk 21 → 23); **1.13.0 on 11 Mar 2026** (`OnPictureInPictureUiStateChangedProvider`; EdgeToEdge re-invoked on configuration changes). 1.14.0-alpha03 is in progress. — [Activity releases](https://developer.android.com/jetpack/androidx/releases/activity); [AndroidX versions](https://developer.android.com/jetpack/androidx/versions)
- Core: 1.17.0 on 13 Aug 2025; 1.18.0 on 11 Mar 2026 (compileSdk 36.1); 1.19.0 on 3 Jun 2026 (core-ktx merged into core, so core-ktx is now an empty artifact); **1.19.1 on 23 Sep 2026** (updates lifecycle-runtime to 2.10.0 for lint checks with AGP 9.5.0-alpha04+). — [Core releases](https://developer.android.com/jetpack/androidx/releases/core)
- kotlinx.coroutines latest release **1.11.0** (Maven `lastUpdated` 2026-05-08; 1.11.0-rc01/rc02 came before it). — [Maven metadata: kotlinx-coroutines-core](https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core/maven-metadata.xml)
- kotlinx.serialization: latest stable **1.11.0** (9 Apr, built on Kotlin 2.3.20), **1.12.0-RC** (4 Sep, built on Kotlin 2.4.10; API stabilization, faster ASCII parsing and `JsonElement` handling, exceptions now wrapped in `JsonException`), 1.10.0 (21 Jan, Kotlin 2.3.0). — [kotlinx.serialization releases](https://github.com/Kotlin/kotlinx.serialization/releases) (the year printed as 2024 is wrong given the Kotlin versions; [Maven metadata](https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-core/maven-metadata.xml) shows `lastUpdated` 2026-09-04 for 1.12.0-RC)
- kotlinx.collections.immutable latest **0.5.2** (Maven `lastUpdated` 2026-08-28; the 0.5.x line followed 0.4.0). — [Maven metadata: kotlinx-collections-immutable](https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-collections-immutable/maven-metadata.xml)

### Inferences
- Pin lifecycle 2.11.0, activity 1.13.0, core 1.19.1, coroutines 1.11.0, serialization 1.11.0 (move to 1.12.0 when it's final, since its JSON parsing improvements help export metadata and Navigation keys), and collections-immutable 0.5.2 (use `ImmutableList` in UI state so composables taking lists stay skippable).
- core 1.19 merged core-ktx into core, so the version catalog can drop `core-ktx`.

### Gaps
- Exact coroutines 1.11.0 release notes and highlights weren't fetched. The date is inferred from Maven metadata.

---

## 5. Dependency injection: Hilt/Dagger vs Metro vs Koin 4.x vs kotlin-inject

### Takeaway
**Recommendation: Metro 1.4.x**, with Hilt as the conservative fallback. Metro is a Kotlin compiler plugin, stable since **1.0.0 (27 Apr 2026)**, latest **1.4.5 (24 Sep 2026)**. It is compile-time validated, needs no KSP or KAPT, and comes out fastest in its own benchmarks for both ABI-change builds (about 4x faster than Dagger+KSP) and graph init (about 0.1 ms on Android). Square/Cash migrated more than 7,000 modules and measured 21–48% faster production-app builds. Koin resolves at runtime and costs about 24 ms of graph init on Android in the same benchmark. That's a real slice of a 500 ms cold-start budget, so Koin isn't the right choice here.

### Cited Findings
- **Metro:** latest **1.4.5** (Maven `release` 1.4.5, `lastUpdated` 2026-09-24). Versions 1.0.0 → 1.2.x → 1.3.x → 1.4.x. — [Maven metadata: dev.zacsweers.metro:runtime](https://repo1.maven.org/maven2/dev/zacsweers/metro/runtime/maven-metadata.xml)
- Metro dates: 1.0.0 on 27 Apr 2026 ("first stable release"; runtime APIs are stable unless marked experimental, compiler internals can change), 1.2.0 on 10 Jun 2026, 1.3.0 on 1 Jul 2026, 1.4.0 on 30 Jul 2026, 1.4.5 on 24 Sep 2026. Android artifacts `metrox-android` and `metrox-viewmodel`; experimental Dagger interop (`@InstallIn`/`@EntryPoint`); KMP targets JVM, Android, iOS/macOS/tvOS/watchOS, Linux, Wasm, JS. The compiler plugin supports Kotlin 2.2.20 up to 2.5.0 dev builds. — [Metro CHANGELOG](https://raw.githubusercontent.com/ZacSweers/metro/main/CHANGELOG.md); [Metro GitHub releases](https://github.com/ZacSweers/metro/releases)
- Metro benchmarks (published 30 Jul 2026, Gradle Profiler median of 10 runs). **ABI change:** Metro 5.54 s; Dagger (KSP) 23.24 s (4.19x slower); Dagger (KAPT) 25.19 s (4.54x); kotlin-inject 11.61 s (2.10x); Koin 5.75 s (1.04x). **Non-ABI change:** Metro 3.33 s vs Dagger KSP 4.24 s (1.27x). **Graph init, Android microbenchmark:** Metro 0.101 ms; Dagger (KSP) 0.131 ms; kotlin-inject 17.688 ms; Koin 23.686 ms. JVM JMH: Metro 0.168 ms, Dagger 0.178 ms, kotlin-inject 0.238 ms, Koin 6.491 ms. — [Metro performance docs](https://zacsweers.github.io/metro/latest/performance/)
- Square Android migrated to Metro (post dated 14 Apr 2026): more than 7,000 Gradle modules, 22 production apps; dev app builds 5–56% faster, production app builds 21–48% faster for most changes, more than 4,800 CI build-hours saved per week. Problems they hit: Metro only processes Kotlin (Java had to be converted), Anvil's `rank` was missing, and there were bugs during active development. "any large Kotlin project should seriously evaluate Metro over Dagger 2." — [Block engineering blog](https://engineering.block.xyz/blog/metro-migration-at-square-android); see also [Cash Android moves to Metro](https://code.cash.app/cash-android-moves-to-metro)
- **Hilt/Dagger:** `com.google.dagger:hilt-android` latest **2.60.1** (Maven `lastUpdated` 2026-07-06). androidx.hilt 1.4.0 (1 Jul 2026). — [Maven metadata: hilt-android](https://repo1.maven.org/maven2/com/google/dagger/hilt-android/maven-metadata.xml); [AndroidX versions](https://developer.android.com/jetpack/androidx/versions)
- **Koin:** latest **4.2.2** (Maven `lastUpdated` 2026-06-15); no 5.0. 4.2.0 introduced "Core Resolver V2". — [Maven metadata: koin-core](https://repo1.maven.org/maven2/io/insert-koin/koin-core/maven-metadata.xml); [Koin releases](https://github.com/InsertKoinIO/koin/releases). An optional Koin Compiler Plugin "checks at build time that every dependency of the assembled graph is declared", but Koin still has a runtime container: "Runtime container… [and] Compile-time checks (optional)". The plugin is verified per Kotlin version. — [Koin docs](https://insert-koin.io/docs/intro/what-is-koin)
- **kotlin-inject:** latest **0.9.0** (Maven `lastUpdated` 2026-01-07). — [Maven metadata: kotlin-inject-runtime](https://repo1.maven.org/maven2/me/tatarka/inject/kotlin-inject-runtime/maven-metadata.xml)

### Inferences
- **Why Metro for OpenScanner:**
  - Graph init costs almost nothing, the same as Dagger.
  - No KSP pass for DI: with Room on KSP, only the database module needs KSP, which shortens builds in a multi-module project.
  - Errors are caught at compile time.
  - Contribution-style aggregation (`@ContributesBinding`/`@ContributesTo`) fits feature modules without hand-written module lists.
  - It is KMP-ready if a desktop or iOS port ever happens.
  - Everything is Apache-licensed and open source, so the FOSS flavor is unaffected.
- **Risks:** Metro is a compiler plugin tied to Kotlin compiler internals, so every Kotlin upgrade waits on a matching Metro release (it already tracks 2.4.20 and 2.5.0 dev builds). The project is younger than Dagger, has a single core maintainer, and has fewer Stack Overflow answers. The headline benchmarks are by Metro's author, so treat them as indicative. Square's independent production data points the same way, but it measures build time, not runtime.
- **Hilt fallback:** choose Hilt 2.60.1 if the team values Google docs and `hiltViewModel` conventions over build speed. Runtime cost is about the same as Metro. The cost is mostly build time: KSP plus the Hilt Gradle plugin bytecode transform.
- **Not recommended:** Koin, because of the roughly 24 ms runtime graph cost and runtime failures unless the compiler plugin is used. Also kotlin-inject: its 17.7 ms Android init figure in Metro's benchmark looks odd next to its 0.24 ms JVM figure, so treat it carefully; either way it is KSP-based and slower to build.

### Gaps
- No independent (non-Metro-author) runtime startup benchmark of DI frameworks on Android in 2026.
- Hilt 2.60.1 release notes (Kotlin 2.4 / KSP2 compatibility details) weren't fetched.
- Version and maturity of the Koin Compiler Plugin weren't verified (a release note mentions "Koin Compiler 1.0.0-RC1").

---

## 6. Persistence: Room, androidx.sqlite bundled driver (FTS5/trigram), SQLDelight, DataStore, WorkManager

### Takeaway
There are now two Room lines. **Room 3.0** (`androidx.room3`) has been stable since **1 Jul 2026**, latest **3.0.3** (9 Sep 2026): Kotlin, KSP and coroutines only, an SQLiteDriver is required, and it adds a first-class **`@Fts5` annotation with a `TOKENIZER_TRIGRAM` constant**. **Room 2.8.5** (9 Sep 2026) is the 2.x maintenance line. `androidx.sqlite` **2.7.1**'s **BundledSQLiteDriver** is compiled with **`SQLITE_ENABLE_FTS5`** (plus FTS3/4, JSON1, RTREE, math functions). For a new app that needs full-text search over OCR text, **Room 3.0.3 with BundledSQLiteDriver** is the best fit. DataStore is at 1.2.1 and WorkManager at 2.12.0. Neither pulls in Play Services.

### Cited Findings
- **Room 3.0:** 3.0.0-rc01 on 17 Jun 2026; **3.0.0 on 1 Jul 2026**; 3.0.1 on 29 Jul; 3.0.2 on 26 Aug; **3.0.3 on 9 Sep 2026**; 3.1.0-alpha01 on 9 Sep 2026. Breaking changes: new package `androidx.room3`; SupportSQLite APIs removed except through `room3-sqlite-wrapper`; "SQLiteDriver is now required"; KSP required (no KAPT or Java AP); DAO functions must be `suspend` or return `Flow`; no Executor, a CoroutineContext instead; `InvalidationTracker.createFlow()`. 3.0.0-alpha02: "Added FTS5 support to Room via the `@Fts5` annotation. This includes new constants for FTS5 tokenizers (`TOKENIZER_ASCII` and `TOKENIZER_TRIGRAM`) and an enum for the 'detail' FTS option (`FULL`, `COLUMN`, and `NONE`)." 3.1.0-alpha01 adds `setConnectionPoolTimeout` and a `kotlin.uuid.Uuid` converter. — [Room3 releases](https://developer.android.com/jetpack/androidx/releases/room3)
- The first Room 3.0 alpha was announced 27 Apr 2026, with KMP, JS and Wasm support. — [i-programmer](https://i-programmer.info/news/193-android/18829-google-releases-alpha-of-room-30.html); [Android Developers blog: "Modernizing the Room"](https://developer.android.com/blog/posts/modernizing-the-room?hl=de)
- **Room 2.x:** 2.8.0 on 10 Sep 2025 ("Updated the library's Android minSDK from API 21 to API 23"; `room-sqlite-wrapper`); 2.8.4 on 19 Nov 2025 (prepared-statement cache for connection pools); latest **2.8.5 on 9 Sep 2026**. 2.7.0 (9 Apr 2025) brought KMP, the SQLiteDriver APIs, `setQueryCoroutineContext` and `useReaderConnection`/`useWriterConnection`. — [Room releases](https://developer.android.com/jetpack/androidx/releases/room)
- **androidx.sqlite:** stable **2.7.1** (9 Sep 2026), 2.8.0-alpha01 (9 Sep 2026). 2.6.0-beta01 added `BundledSQLiteDriver.addExtension` to load SQLite extensions. 2.6.2 (19 Nov 2025): "Improve `BundledSQLiteDriver` performance by using `@FastNative`". 2.7.0 (1 Jul 2026) added web targets and async driver APIs (`sqlite-async`). — [androidx.sqlite releases](https://developer.android.com/jetpack/androidx/releases/sqlite)
- **sqlite-bundled compile options** (androidx-main build file) include `SQLITE_ENABLE_FTS3`, `SQLITE_ENABLE_FTS3_PARENTHESIS`, `SQLITE_ENABLE_FTS4`, **`SQLITE_ENABLE_FTS5`**, `SQLITE_ENABLE_JSON1`, `SQLITE_ENABLE_MATH_FUNCTIONS`, `SQLITE_ENABLE_RTREE`, `SQLITE_ENABLE_STAT4`, `SQLITE_ENABLE_NORMALIZE`, `SQLITE_ENABLE_COLUMN_METADATA`, `SQLITE_DEFAULT_WAL_SYNCHRONOUS=1`, `SQLITE_DEFAULT_AUTOVACUUM=1`, `SQLITE_DEFAULT_MEMSTATUS=0`, `SQLITE_TEMP_STORE=3`, `SQLITE_THREADSAFE=2`, `SQLITE_SECURE_DELETE`, `SQLITE_OMIT_SHARED_CACHE`, `SQLITE_OMIT_DEPRECATED`, and others. The SQLite source configured on androidx-main is **3.53.4**. — [androidx sqlite-bundled build.gradle (androidx-main)](https://raw.githubusercontent.com/androidx/androidx/androidx-main/sqlite/sqlite-bundled/build.gradle)
- **SQLDelight** latest **2.4.0** (Maven `lastUpdated` 2026-09-18, after 2.4.0-rc1/rc2). — [Maven metadata: sqldelight android-driver](https://repo1.maven.org/maven2/app/cash/sqldelight/android-driver/maven-metadata.xml)
- **DataStore:** 1.1.0 on 17 Apr 2024 (KMP, multiprocess); 1.2.0 on 19 Nov 2025 (`datastore-guava`, direct-boot `createInDeviceProtectedStorage()`, R8 fixes); **1.2.1 on 11 Mar 2026** (stable); 1.3.0-alpha07 on 11 Mar 2026 (`datastore-tink` encryption, `DataStore.Builder` API, CoroutineContext instead of scope); 1.3.0-alpha11 on 9 Sep 2026. — [DataStore releases](https://developer.android.com/jetpack/androidx/releases/datastore)
- **WorkManager:** 2.10.0 on 30 Oct 2024; 2.11.0 on 22 Oct 2025 (minSdk 23); **2.12.0 on 23 Sep 2026** (minSdk 24; new experimental `work-analytics` metrics and event listener APIs). `work-runtime` doesn't depend on Play Services; `work-gcm` is a separate optional artifact. — [WorkManager releases](https://developer.android.com/jetpack/androidx/releases/work)

### Inferences
- **Recommendation: Room 3.0.3 + `androidx.sqlite:sqlite-bundled` 2.7.1 (`BundledSQLiteDriver`).**
  - For a greenfield, coroutines-first, KSP-only codebase, Room 3's breaking changes cost nothing to adopt.
  - `@Fts5(tokenizer = TOKENIZER_TRIGRAM)` gives substring and fuzzy-ish search over OCR text without hand-written virtual-table SQL.
  - The bundled driver means every device from API 26 to 37 gets the same, current SQLite with FTS5 and JSON1, instead of the OS-provided build.
  - **Trade-offs:** a native .so per ABI makes the APK bigger; ship an AAB and ABI splits. A small JNI cost remains (reduced by `@FastNative`).
- Trigram needs care. Trigram indexes are much larger than unicode61 indexes and only match queries of 3 or more characters. Consider two FTS5 tables (unicode61 with `detail=column` for word search, trigram for substrings), or trigram on titles only. Benchmark index size on realistic OCR volumes (hundreds of pages).
- Platform note: Room 3 "no longer bundles SQLite" and examples use `AndroidSQLiteDriver`. I infer `BundledSQLiteDriver` (an `SQLiteDriver` implementation) plugs in through `setDriver()` the same way. That fits the docs but wasn't confirmed by a Room3-specific example.
- **SQLDelight 2.4.0** is a credible alternative (SQL-first, KMP, FTS5 works when the driver supports it). Room 3 is closer to the rest of Jetpack (Paging, `Flow` invalidation) and now has native FTS5 annotations. SQLDelight's Android driver runs on the framework SQLite unless configured otherwise, so FTS5 availability depends on the device (see Gaps).
- **DataStore:** use typed DataStore 1.2.1 with a kotlinx.serialization serializer rather than Proto. That avoids the protobuf Gradle plugin and the protobuf-lite runtime, which keeps the build simpler for a small team. Keep it off the cold-start critical path: read it lazily, or collect it after the first frame.
- **WorkManager 2.12.0:** use only `work-runtime` (OCR indexing and background PDF generation). Never add `work-gcm` to `foss`. Don't initialize WorkManager eagerly through App Startup if no work runs at launch; use on-demand initialization so the content provider isn't on the startup path.

### Gaps
- **Trigram tokenizer:** FTS5's trigram tokenizer has been built in since SQLite 3.34 (2020) according to the SQLite docs, but I didn't fetch https://www.sqlite.org/fts5.html this session. The `TOKENIZER_TRIGRAM` constant in Room 3 strongly suggests the bundled driver supports it.
- The build file read is androidx-main head. The SQLite version and flags inside the *released* `sqlite-bundled:2.7.1` weren't confirmed.
- Whether the Android framework SQLite enables FTS5 on API 26–37: not verified. It matters if the plan ever used `AndroidSQLiteDriver` or SQLDelight's default driver.
- APK size cost of `sqlite-bundled` per ABI: not found.
- Room 3 minSdk not stated (Room 2.8 is 23).

---

## 7. Image loading: Coil 3

### Takeaway
**Coil 3.6.3** (18 Sep 2026) is the latest release. It's Kotlin-first, Compose-native and KMP, with minSdk 23 since 3.5.0, and it's updated monthly (Kotlin 2.4.10 and Compose 1.12 in 3.6.0). It's the right default. For page thumbnails, a custom `Fetcher`/`Decoder` keyed on page id plus revision, combined with downsampled hardware bitmaps, matters more than which library loads them.

### Cited Findings
- Coil latest **3.6.3** (Maven `release`, `lastUpdated` 2026-09-18). — [Maven metadata: io.coil-kt.coil3:coil](https://repo1.maven.org/maven2/io/coil-kt/coil3/coil/maven-metadata.xml)
- Changelog:
  - 3.6.3 (18 Sep 2026) fixes invalid Kotlin module-name metadata under AGP 9.4.0 + R8.
  - 3.6.2 (4 Sep 2026) fixes hangs in `DeDupeConcurrentRequestStrategy`.
  - 3.6.0 (26 Aug 2026) adds `allowPartialImage`; Compose `filterQuality` now applies to drawable-backed images; Kotlin 2.4.10 and Compose 1.12.0.
  - 3.5.0 (10 Jun 2026): "Increased Android minimum SDK to 23".
  - 3.4.0 (24 Feb 2026) introduced `ConcurrentRequestStrategy` (request de-duplication) and Compose transition helpers `useExistingImageAsPlaceholder` and `preferEndFirstIntrinsicSize`.
  
  — [Coil CHANGELOG](https://github.com/coil-kt/coil/blob/main/CHANGELOG.md)

### Inferences
- Use Coil 3.6.3 with only `coil-compose` (plus `coil-core`). Leave out the network artifacts: the scanner loads local files, so no OkHttp or Ktor is needed, which saves APK size and startup class loading.
- Write a custom `Fetcher.Factory` for a `PageThumbnail(pageId, revision)` model. It should read pre-generated small WebP/JPEG thumbnails from app storage, fall back to decoding the full image downsampled, and use a stable memory-cache key. Turn on `ConcurrentRequestStrategy` de-duplication for grids.
- Hardware bitmaps (Coil's default on API 26+, from prior knowledge, not re-verified this session) keep pixel memory off the Java heap. That's good for 3 GB devices, but they can't be read on the CPU. The crop/enhance pipeline must request software bitmaps (`allowHardware(false)`) or decode separately.
- No faster general-purpose alternative stood out. Glide is View-centric and Fresco is heavier. The real wins come from pre-generating thumbnails at capture time and sizing requests to the cell.

### Gaps
- No 2026 benchmark comparing Coil 3 with Glide or Landscapist was found.
- Coil's current default for `allowHardware` and its exact `Fetcher` API signatures weren't re-verified in the Coil docs this session.

---

## 8. Startup and runtime performance: Baseline/Startup Profiles, Macrobenchmark, R8, App Startup, cloud profiles, achievable cold-start numbers

### Takeaway
Use Baseline Profiles **plus** Startup Profiles (DEX layout), generated with the Baseline Profile Gradle plugin from **benchmark 1.5.0** (9 Sep 2026, now AGP 9-compatible) and installed by **profileinstaller 1.4.1**. Google cites about 30% faster code from the first launch with Baseline Profiles and about 15% more from Startup Profiles. Now in Android (Compose) reaches **229 ms time-to-initial-display (TTID) on a Pixel 7** with Baseline Profiles versus 325 ms without. Play cloud profiles don't exist for F-Droid installs, so shipping a Baseline Profile in the APK matters even more for the `foss` flavor.

### Cited Findings
- Baseline Profiles "improve code execution speed by about 30% from the first launch by avoiding interpretation and just-in-time (JIT) compilation steps". Startup Profiles feed D8/R8 DEX layout (`startup-prof.txt`), giving about 15% more (AGP 8.2+). "We recommend using both". `baseline.prof` must be under 1.5 MB. Recommended minimums: AGP 8.0, `benchmark-macro-junit4:1.5.0`, `profileinstaller:1.4.1`. Generate with `isMinifyEnabled = false` on the benchmark build; release builds use R8, which rewrites the rules. **Cloud profiles** are aggregated by Google Play, take "several hours to days" to arrive after an update, and work only on Android 9 (API 28)+. — [Baseline Profiles overview](https://developer.android.com/topic/performance/baselineprofiles/overview)
- Now in Android on Pixel 7, cold TTID: CompilationMode.None 324.8 ms; Full 315.0 ms; Partial 312.0 ms; **Partial(BaselineProfileMode.Require) 229.0 ms**. Google recommends `StartupMode.COLD`, physical devices, and measuring time-to-full-display (TTFD) through `reportFullyDrawn()`. — [Measure Baseline Profiles](https://developer.android.com/topic/performance/baselineprofiles/measure-baselineprofile)
- benchmark: 1.4.0 on 30 Jul 2025; 1.4.1 on 10 Sep 2025; **1.5.0 on 9 Sep 2026**. `MacrobenchmarkScope` extends UiAutomator 2.4's `UiAutomatorTestScope` (`onElement { }.click()`). The Baseline Profile Gradle plugin "No longer requires `newDsl=false` in AGP 9.0" and supports KMP modules. Perfetto v56. `androidx.benchmark.requireAot` is now `true` by default. — [Benchmark releases](https://developer.android.com/jetpack/androidx/releases/benchmark)
- profileinstaller stable 1.4.1 (2 Oct 2024); startup (App Startup) stable 1.2.0 (18 Sep 2024). Neither has a newer stable release. — [AndroidX versions](https://developer.android.com/jetpack/androidx/versions)
- R8: full mode has been the default since AGP 8.0. AGP 9.0 turns on optimized resource shrinking and strict full-mode keep rules by default. The AGP 9.3+ `optimization { enable = true }` DSL is available. — [Enable app optimization](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization); [AGP 9.0 release notes](https://developer.android.com/build/releases/agp-9-0-0-release-notes)
- Real-world case (Vodafone "MyCU", 11 Apr 2025): startup 2.42 s → 1.98 s (more than 20%) with Baseline Profiles; jank frames down 38.7% (dashboard) and 33.8% (coupons). — [Vodafone tech blog](https://tech.gr.vodafone.com/post/android-baseline-profiles)
- Compose runtime has a rewritten SlotTable (opt-in), and pausable lazy prefetch is currently off by default (see section 2). — [Compose runtime releases](https://developer.android.com/jetpack/androidx/releases/compose-runtime); [Compose foundation releases](https://developer.android.com/jetpack/androidx/releases/compose-foundation)
- DI graph-init cost on Android: Metro 0.10 ms, Dagger 0.13 ms, Koin 23.7 ms (see section 5). — [Metro performance docs](https://zacsweers.github.io/metro/latest/performance/)
- **F-Droid:** "Sometimes the `baseline.prof` file is not reproducible". Workarounds: rebuild until it matches, use the same CPU core count as upstream, or disable the profile task. `baseline.profm` has a similar issue. Update R8 to "8.6.33, 8.7.20, 8.8 or newer" to fix bytecode differences that depend on CPU core count. — [F-Droid Reproducible Builds](https://f-droid.org/docs/Reproducible_Builds/)

### Inferences
- **Feasibility of < 500 ms cold start to interactive home (Pixel 6a / Galaxy A55):** NIA's 229 ms TTID on a Pixel 7 is a lighter workload than OpenScanner's home, which adds a Room query and thumbnails, but NIA has more modules and libraries. Pixel 6a (Tensor G1) is roughly Pixel 6/7 class, and Galaxy A55 (Exynos 1480) is probably 20–40% slower. A realistic target is **TTID about 250–350 ms and TTFD about 400–500 ms** on the 6a with Baseline+Startup profiles, R8 full mode, Metro/Dagger-style DI, and no eager initializers. This is an inference, not a measured result. Meeting < 500 ms on the A55 will need the Home screen to render from a small cached snapshot (for example DataStore or an in-memory first page) before the full FTS-backed list loads.
- **Startup hygiene checklist:**
  - no `ContentProvider` initializers except profileinstaller;
  - turn off WorkManager auto-init;
  - initialize Coil lazily;
  - open the Room database on a background dispatcher;
  - don't bind CameraX on the Home path;
  - avoid splash-screen delays beyond the platform SplashScreen;
  - call `reportFullyDrawn()` when the first library page is shown.
- **Widget to camera < 700 ms:** add a dedicated Baseline Profile journey for "widget intent → camera preview first frame". Pre-warm the CameraX provider (`ProcessCameraProvider.getInstance`) only on this path, and include it in the Startup Profile so the camera classes sit in the primary DEX. Detailed CameraX init cost is another researcher's scope.
- **FOSS flavor:** F-Droid installs never get Play cloud profiles, so the bundled `baseline.prof` (applied by profileinstaller on first launch, or at install by package managers that support it) is the only AOT boost. Keep it. Handle reproducibility by pinning AGP/R8 versions and building in a container with a fixed CPU count. If F-Droid still can't reproduce, disable the profile only for the F-Droid build recipe.
- **Jank-free ≥ 99% target:** use JankStats or the Macrobenchmark `FrameTimingMetric` in CI on a physical mid-range device, and run the Compose compiler stability reports on feature modules.

### Gaps
- No published 2026 cold-start benchmarks for Compose apps on Pixel 6a or Galaxy A55 were found.
- I found no 2026 Google post with numbers for DEX layout (Startup Profiles) beyond "~15%".
- The impact of ART mainline (Android 12+ ART updates through Play system updates) on profile behavior wasn't researched.

---

## 9. Testing and tooling: screenshot testing, detekt/ktlint, module-graph checks

### Takeaway
For JVM-side Compose screenshot tests, **Roborazzi 1.76.0** (29 Sep 2026) is the mature, actively released choice. Paparazzi's stable line is still **1.3.5**. 2.0 (alpha05.1, 28 Sep 2026) adds AGP 9 support and a new layoutlib window model. Google's **Compose Preview Screenshot Testing is still 0.0.1-alpha16**. **detekt 2.0 is still alpha** (2.0.0-alpha.6, 4 Aug 2026, built against Kotlin 2.4.10); the last stable is 1.23.8 (Feb 2025). **ktlint 1.8.0** (Dec 2025). For module hygiene, use the **Dependency Analysis Gradle Plugin 3.19.2** (14 Sep 2026).

### Cited Findings
- Roborazzi latest **1.76.0** (Maven `lastUpdated` 2026-09-29). — [Maven metadata: roborazzi](https://repo1.maven.org/maven2/io/github/takahirom/roborazzi/roborazzi/maven-metadata.xml)
- Paparazzi: latest stable **1.3.5** (released "November 7"; the release page shows no year, probably 2024). Latest **2.0.0-alpha05.1** (28 Sep; Maven `lastUpdated` 2026-09-28). 2.0 uses layoutlib's "simplified window and render model", treats dialogs, popups and sheets as real windows, supports AGP 9.0.0, updates to Compose 1.11.2 and Kotlin 2.3.0, and some goldens must be re-recorded. — [Paparazzi releases](https://github.com/cashapp/paparazzi/releases); [Maven metadata: paparazzi](https://repo1.maven.org/maven2/app/cash/paparazzi/paparazzi/maven-metadata.xml)
- Compose Preview Screenshot Testing plugin `com.android.compose.screenshot` **0.0.1-alpha16**, described as "Experimental". It needs AGP 9.0+ for IDE integration (8.5.0+ for Gradle tasks only) and Kotlin 2.2.10+ for IDE integration. — [Compose Preview Screenshot Testing](https://developer.android.com/studio/preview/compose-screenshot-testing)
- detekt: v2.0.0-alpha.6 (4 Aug 2026, "built against Kotlin 2.4.10", JDK 25 support), alpha.5 (17 Jun 2026), alpha.4 (13 Jun 2026), alpha.3 (24 Apr 2026), alpha.2 (27 Jan 2026). Latest stable **v1.23.8 (21 Feb 2025)**. — [detekt releases](https://github.com/detekt/detekt/releases)
- ktlint latest **1.8.0** (Maven `lastUpdated` 2025-12-15). — [Maven metadata: ktlint-cli](https://repo1.maven.org/maven2/com/pinterest/ktlint/ktlint-cli/maven-metadata.xml)
- Dependency Analysis Gradle Plugin `com.autonomousapps.dependency-analysis` **3.19.2**, "Created 14 September 2026". — [Gradle Plugin Portal](https://plugins.gradle.org/plugin/com.autonomousapps.dependency-analysis)
- Macrobenchmark/Baseline Profile tooling: benchmark 1.5.0 (see section 8). — [Benchmark releases](https://developer.android.com/jetpack/androidx/releases/benchmark)

### Inferences
- **Screenshot tests:** use Roborazzi (Robolectric-based, works with AGP 9, covers interactions and component tests), or move to Paparazzi 2.0 once it's stable. Don't bet on Compose Preview Screenshot Testing while it's in alpha. Keep screenshot tests in a `:core:designsystem` test module so feature-module builds stay fast.
- **Linting:** ktlint 1.8.0 (through a Gradle wrapper plugin, or Spotless) for formatting. For detekt, either pin 2.0.0-alpha.6, which matches the Kotlin 2.4 toolchain, or skip detekt in the MVP and rely on Android Lint plus Compose lint checks. detekt 1.23.8 predates Kotlin 2.1–2.4 and may not parse newer syntax. This is inferred from its age; check its embedded Kotlin version.
- **Module graph:** use the Dependency Analysis Gradle Plugin (unused or misdeclared deps, `api` vs `implementation`). Add a simple convention-plugin check that `feature:*` modules never depend on other `feature:*` modules; a tool like module-graph-assert, or a custom task, can enforce it.

### Gaps
- Latest versions of Compose-specific lint rules (for example the mrmans0n compose-rules for ktlint/detekt), of the module-graph-assert plugin, and of Spotless weren't verified.
- Release date of Compose Preview Screenshot Testing alpha16 wasn't captured.

---

## 10. minSdk: what raising 26 → 28/29/30/31 buys, and what share of devices is lost

### Takeaway
Keep **minSdk 26**, or at most raise it to **28**. Going 26 → 28 drops only about 3% of active devices (Google data from Dec 2025) and gains `ImageDecoder` and Play cloud-profile eligibility. Going to 29 or 30 costs 8–16%, and 31 costs about 30%, for features (RenderEffect blur at 31, AGSL at 33, AVIF at 34) that can be applied conditionally at runtime instead. Every library found in this research has a floor at or below 24.

### Cited Findings
- **Google's distribution data** (Android Studio `distributions.json`, data dated 1 Dec 2025), share per API level: 21: 0.1%, 22: 0.3%, 23: 0.4%, 24: 0.4%, 25: 0.4%, **26: 0.8%, 27: 2.3%, 28: 4.5%, 29: 7.8%, 30: 13.7%**, 31 (incl. 12L): 11.4%, 33: 13.9%, 34: 17.2%, 35: 19.3%, 36: 7.4%. — [Google distributions.json](https://dl.google.com/android/studio/metadata/distributions.json)
- **StatCounter-based cumulative shares** (apilevels.com, April 2026 data, updated 28 May 2026): API 26+ 96.1%, 27+ 94.8%, 28+ 93.5%, 29+ 91.1%, 30+ 86.9%, 31+ 78.8%, 33+ 68.9%, 34+ 54.5%, 35+ 41.0%, 36+ 22.3%, 37 ~0%. — [apilevels.com](https://apilevels.com/)
- StatCounter worldwide mobile+tablet, September 2026 (top six only): Android 16 37.6%, 15 15.9%, 14 12.07%, 13 11.6%, 12 7.64%, 11 6.35%. — [StatCounter](https://gs.statcounter.com/android-version-market-share/mobile-tablet/worldwide)
- **Library floors:** lifecycle 2.10+, activity 1.12+ and Room 2.8 moved to minSdk 23; Coil 3.5.0 moved to 23; WorkManager 2.12.0 moved to **24**. — [Lifecycle releases](https://developer.android.com/jetpack/androidx/releases/lifecycle); [Activity releases](https://developer.android.com/jetpack/androidx/releases/activity); [Room releases](https://developer.android.com/jetpack/androidx/releases/room); [Coil CHANGELOG](https://github.com/coil-kt/coil/blob/main/CHANGELOG.md); [WorkManager releases](https://developer.android.com/jetpack/androidx/releases/work)
- **Image formats:** HEIF decode Android 8.0+ (no platform encoder listed); AVIF encode and decode on Android 14+ ("mandatory beginning with Android 14"); WebP lossless encoding Android 10+ (quality 100). — [Supported media formats](https://developer.android.com/media/platform/supported-formats)
- **AGSL/RuntimeShader:** "used by Android 13 and above" (API 33). — [AGSL overview](https://developer.android.com/develop/ui/views/graphics/agsl)
- **Play cloud profiles** only work on Android 9 (API 28)+. — [Baseline Profiles overview](https://developer.android.com/topic/performance/baselineprofiles/overview)

### Inferences
- **Device loss vs a minSdk 26 audience,** computed from Google's Dec 2025 table (cumulative: 26+ 98.4%, 28+ 95.3%, 29+ 90.8%, 30+ 83.0%, 31+ 69.3%, 33+ 57.9%):

  | Raise minSdk to | Devices lost (Google, Dec 2025) | Devices lost (StatCounter, Apr 2026) |
  |---|---|---|
  | 28 | 3.1 pts | 2.6 pts |
  | 29 | 7.6 pts | 5.0 pts |
  | 30 | 15.4 pts | 9.2 pts |
  | 31 | 29.1 pts | 17.3 pts |
  | 33 | 40.5 pts | 27.2 pts |

  Google's numbers come from devices that check in with Play. StatCounter is based on web traffic. They differ, and Google's is the more relevant for app installs. Its newest snapshot is 10 months old, so 2026 shares on old versions are likely a bit lower.
- **What each level buys a scanner:**
  - **28:** `ImageDecoder` (a hardware-allocator decode path, animated images, HEIF via ImageDecoder) and eligibility for Play cloud profiles. API levels for `ImageDecoder` (28) and `RenderEffect` (31) come from prior knowledge; the reference pages couldn't be fetched this session.
  - **29:** scoped storage is the baseline (simpler MediaStore export code with no legacy-storage branches), dark theme APIs and `Bitmap.Config.HARDWARE` refinements. Inferred, not verified.
  - **30:** `WindowInsets` APIs and the R+ storage model. Modest benefit.
  - **31:** `RenderEffect.createBlurEffect` for glassy blurs and splash-screen APIs natively (androidx core-splashscreen backports them anyway). Material You dynamic color is available at runtime on 31+ whatever minSdk is.
  - **33:** AGSL runtime shaders (for example GPU-side enhance previews), photo picker natively (the androidx backport covers older versions).
  - **34:** native AVIF encode.
- **Recommendation:** use **minSdk 26** (or **28** if the team wants to remove pre-`ImageDecoder` decode paths and treat Play cloud profiles as universal). Gate RenderEffect, AGSL and AVIF behind `Build.VERSION.SDK_INT` checks with graceful fallbacks. The performance budgets are defined on Pixel 6a / A55-class hardware (Android 13–16), so a low minSdk doesn't compromise them. It only adds test-matrix cost, mainly on API 26–27 Go-class devices that fall outside the 3 GB RAM minimum anyway.
- **FOSS flags for everything in this section and the ones above:** none of the recommended libraries pull in Google Play Services or Firebase. That covers Compose, Material 3, Navigation 3, Lifecycle, Activity, Core, Room/Room3, sqlite-bundled, DataStore, WorkManager `work-runtime`, Coil (without network modules), Metro or Hilt/Dagger, kotlinx, profileinstaller and benchmark. Several are documented here and the rest follow from their nature as open-source AndroidX/JetBrains/Square-style libraries. Never put these in `foss`: `work-gcm`, Firebase (Crashlytics, Performance Monitoring), `play-services-*`, Play In-App Review/Update, ML Kit and camera-mlkit-vision. Note that Play cloud profiles are a distribution feature, not a dependency, so `foss` relies on the bundled Baseline Profile.

### Gaps
- No Google distribution snapshot newer than 1 Dec 2025 was found. The 2026 figures are StatCounter only.
- `ImageDecoder` (API 28) and `RenderEffect` (API 31) levels weren't re-verified, because the reference pages didn't render in the fetch tool.
- I didn't do a full license and transitive-dependency audit of each artifact for hidden GMS dependencies. A CI check such as `./gradlew :app:dependencies --configuration fossReleaseRuntimeClasspath | grep -i "gms\|firebase"` is recommended.
- F-Droid's position on the AGP-embedded dependency-metadata signing block (`dependenciesInfo { includeInApk = false }`) wasn't covered by the F-Droid page fetched.
