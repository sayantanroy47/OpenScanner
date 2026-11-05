// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.evidence.CounterSigner
import app.openscanner.core.evidence.EvidenceSigner
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.feature.camera.impl.settings.ScanningViewModel
import app.openscanner.feature.document.impl.settings.RecognitionViewModel
import app.openscanner.feature.library.impl.LibraryViewModel
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The generated ViewModel factory, exercised (M1 plan 1.1-19).
 *
 * **A compiling graph is not evidence that the factory works, and here that gap is wide.** Metro's
 * generated `MetroViewModelFactory` reads three multibindings that nothing in this repository lists by
 * hand: a ViewModel contributes itself from a feature module with `@ContributesIntoMap` +
 * `@ViewModelKey`, the compiler adds it to a map on the graph, and the factory looks it up by `KClass` at
 * runtime. Every one of those steps can be wrong while the build stays green —
 *
 * - the contribution can be *hungrier* than a `KClass` lookup expects (an intermediate base class would
 *   bind the ViewModel under the wrong key, which is what `metrox-viewmodel`'s README warns about);
 * - the key can be the ViewModel's *supertype* rather than the ViewModel;
 * - the map can be empty, and an empty map is exactly what a factory that found nothing looks like.
 *
 * So this builds the real graph from a real `AppContainer` and asks the factory to create a ViewModel
 * from a feature module, which is the whole chain end to end.
 *
 * ## Why a Robolectric test rather than a plain one
 *
 * `AppContainer` takes an `Application` and builds a database, a file store and a DataStore from it —
 * this is the application graph, so it needs an Android environment. That is also why the graph is built
 * once here rather than per test: constructing it is the expensive part, and the factory's behaviour is
 * what is under test, not the container.
 *
 * ## The container is the test's own, with software keys
 *
 * The evidence service takes the phone's Keystore keys, and the Android Keystore is not on the host JVM:
 * building it fails with `KeyStoreException: AndroidKeyStore not found`. The container is therefore built
 * here over a plain `Application` (not `OpenScannerApplication`, whose own container would use the real
 * keys), with software keys standing in, as the evidence tests in `core:domain` do. The factory under test
 * is the same one the app builds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewModelFactoryTest {
    // One container, shared by the graph and the tests in this instance. The ledger is in memory because Room's bundled SQLite
    // has no host-JVM library.
    private val container: AppContainer by lazy {
        val key = SoftwareEvidenceKey()
        AppContainer(
            ApplicationProvider.getApplicationContext<Application>(),
            InMemoryEgressAuditLog(),
            signer = key,
            counterSigner = key,
        )
    }

    private val graph: AppGraph by lazy { createAppGraph(container) }

    @Test
    fun `the factory creates a ViewModel contributed by a feature module`() {
        val factory: ViewModelProvider.Factory = graph.metroViewModelFactory

        // `LibraryViewModel::class`, **not** `::class.java`. The two-argument `create` is
        // `create(KClass<T>, CreationExtras)`, so passing a `java.lang.Class` does not compile against it
        // and Kotlin instead selects the *deprecated* `create(Class<T>)` overload — whose AndroidX default
        // implementation throws `UnsupportedOperationException`. The message says
        // "Factory.create(String, CreationExtras) is not implemented", which names a method nobody called
        // and makes it look like a missing override in `MetroViewModelFactory`.
        val created = factory.create(LibraryViewModel::class, CreationExtras.Empty)

        assertIs<LibraryViewModel>(
            created,
            "The factory must return the requested ViewModel. `create` returning a different type, or " +
                "throwing, is what a map keyed on the wrong class looks like at runtime.",
        )
    }

    /**
     * The two Settings sections 1.2-07 added resolve, and this is the test that proves it.
     *
     * **Compiling is not evidence.** `ScanningViewModel` and `RecognitionViewModel` take constructor
     * parameters (`SettingsStoreFactory`, and for recognition `LanguagePackManager`) that Metro resolves from
     * the graph at *runtime*; a missing `@Provides` is a `[Metro/MissingBinding]` that the Kotlin compiler
     * cannot always see from a feature module, and the app builds green either way. Constructing both through
     * the real factory is the only check that the two new sections open at all — and a Settings screen that
     * crashes when scrolled to is a defect that no screenshot of the *top* of the screen would catch.
     */
    @Test
    fun `the Settings sections added in 1_2-07 resolve from the graph`() {
        val factory = graph.metroViewModelFactory

        val scanning = factory.create(ScanningViewModel::class, CreationExtras.Empty)
        assertIs<ScanningViewModel>(
            scanning,
            "Settings -> Scanning is contributed by `feature:camera:impl` (1.2-07). A failure here means " +
                "`SettingsStoreFactory` is not reaching the camera module's graph.",
        )

        val recognition = factory.create(RecognitionViewModel::class, CreationExtras.Empty)
        assertIs<RecognitionViewModel>(
            recognition,
            "Settings -> Text recognition is contributed by `feature:document:impl` (1.2-07), and it takes " +
                "`LanguagePackManager` as well as the store factory. A failure here means the language-pack " +
                "binding is not visible from that module, which would make the section a `MissingBinding` " +
                "crash the moment a user scrolled to it.",
        )
    }

    /**
     * The two duplicated constants that must not drift.
     *
     * The auto-capture window is 1.5 s in the design system (`DEFAULT_AUTO_CAPTURE_MILLIS`, which the ring
     * animates over) and 1.5 s in the settings schema (`ScanningSettings.DEFAULT_AUTO_CAPTURE_MILLIS`, which
     * the row reports). They are separate constants because `core:designsystem` may not depend on
     * `core:datastore` — a theme does not need a settings schema — and the duplication is only acceptable
     * because this asserts they agree. Without it, a change to one would make the ring count down over a
     * window the Settings screen describes differently, and nothing would fail.
     */
    @Test
    fun `the auto-capture window agrees between the design system and the settings schema`() {
        assertEquals(
            app.openscanner.core.designsystem.motion.DEFAULT_AUTO_CAPTURE_MILLIS,
            app.openscanner.core.datastore.scanning.ScanningSettings.DEFAULT_AUTO_CAPTURE_MILLIS,
            "The ring's duration and the settings row's number are the same 1.5 s and must stay equal.",
        )
    }

    /**
     * The map is populated, and that assertion is not decoration.
     *
     * A factory over an **empty** map is indistinguishable from a working one until something asks it for
     * a ViewModel a screen actually uses — and if the contribution were silently dropped, `create` would
     * throw `IllegalArgumentException` on a device rather than here. Asserting the size proves the
     * contribution was aggregated across a module boundary, which is the part of this mechanism most
     * likely to break.
     */
    @Test
    fun `the contributed ViewModel is in the factory's map, keyed by its own class`() {
        val factory = graph.metroViewModelFactory as OpenScannerViewModelFactory
        val names = factory.knownViewModelNames()

        assertTrue(
            names.isNotEmpty(),
            "The factory knows no ViewModels, so no @ViewModelKey contribution reached the graph. Without " +
                "this assertion the test above would still pass on a build where the map is populated " +
                "and fail only on a device.",
        )
        assertTrue(
            "LibraryViewModel" in names,
            "`LibraryViewModel` contributes itself in `feature:library:impl` and must be keyed by its own " +
                "class. Keys present: $names",
        )
    }

    @Test
    fun `the factory is a singleton on the graph`() {
        // `@SingleIn(AppScope::class)`: a second instance would rebuild three maps and give two screens
        // two factories, which is invisible until one of them is asked for a ViewModel the other cached.
        assertSame(
            graph.metroViewModelFactory,
            graph.metroViewModelFactory,
            "The factory must be the graph's own, not a new instance per read",
        )
    }
}

/**
 * An ECDSA P-256 key in software, standing in for the phone's Keystore key in both roles: the evidence signature and the
 * counter-signature. The arithmetic is the same as the phone's; only where the private key lives differs.
 */
private class SoftwareEvidenceKey : EvidenceSigner, CounterSigner {
    private val pair = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }
        .generateKeyPair()

    override fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(pair.private)
        update(data)
        sign()
    }

    override fun publicKeyDer(): ByteArray = pair.public.encoded

    override fun attestationChainPem(): String = ""

    /** The test's device has no screen lock to wait for, so a counter-signature is never asked for here. */
    override fun unavailable(): CounterSigner.Unavailable? = null
}
