// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.buildlogic

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The offline manifest gate (D12, FR-SEC-014).
 *
 * The `fossOffline` flavour removes the network permissions in its own manifest (`app/src/fossOffline/AndroidManifest.xml`, with
 * `tools:node="remove"`). That removal is a request to the manifest merger, and a library can add the permission back in a patch
 * release with no edit here, so the claim is checked on the output: the **merged** manifest that AGP writes for each `fossOffline`
 * variant. The build fails if any `uses-permission` in it still names one of [FORBIDDEN_PERMISSIONS].
 */
internal object OfflineManifest {
    /** The namespace the platform's attributes live in. */
    const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

    /**
     * What lets an app reach the network. `INTERNET` is what a socket needs. The two state permissions are removed as well, because
     * an offline build has no use for them, and a library that reads them would otherwise be the only thing keeping them in.
     */
    val FORBIDDEN_PERMISSIONS: List<String> = listOf(
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.ACCESS_WIFI_STATE",
    )

    /**
     * The forbidden permissions the manifest at [file] requests, in document order.
     *
     * Every `uses-permission` element is read, including the `uses-permission-sdk-23` and `-sdk-m` forms, because a permission is
     * granted by any of them. The file is parsed as XML rather than searched as text, so a comment that names INTERNET is not an offender.
     */
    fun forbiddenPermissionsIn(file: File): List<String> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        val document = factory.newDocumentBuilder().parse(file)
        val manifest = document.documentElement
        val found = mutableListOf<String>()
        val children = manifest.childNodes
        for (index in 0 until children.length) {
            val element = children.item(index) as? Element ?: continue
            if (!element.localName.orEmpty().startsWith("uses-permission")) continue
            val name = element.getAttributeNS(ANDROID_NAMESPACE, "name")
            if (name in FORBIDDEN_PERMISSIONS) found += name
        }
        return found
    }
}

/**
 * Fails when the merged manifest of one `fossOffline` variant requests a network permission (D12).
 *
 * The input is the merged manifest itself, so the check runs after the merge and sees what the APK will contain, including
 * anything a library added. It has no outputs, so it runs each time it is asked for.
 */
abstract class OfflineManifestCheck : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mergedManifest: RegularFileProperty

    @TaskAction
    fun check() {
        val file = mergedManifest.get().asFile
        val found = OfflineManifest.forbiddenPermissionsIn(file)
        if (found.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("The merged manifest of a fossOffline build still requests network permissions:")
                    found.distinct().forEach { appendLine("  - $it") }
                    append(
                        "The fossOffline flavour must not be able to reach the network (D12, FR-SEC-014). Find the library or " +
                            "manifest that adds the permission (`apkanalyzer manifest permissions` on the APK shows the same list), " +
                            "and remove it there with tools:node=\"remove\" in app/src/fossOffline/AndroidManifest.xml.",
                    )
                },
            )
        }
        logger.lifecycle("[checkOfflineManifest] ${file.path} : no network permission")
    }
}

/**
 * Registers `checkOfflineManifest`, the aggregate, and one `checkOfflineManifest<Variant>` per `fossOffline` variant.
 *
 * The per-variant task reads AGP's merged manifest for that variant, so it runs after the merge and waits for it. The aggregate
 * is what `verifyAll` names, and it is registered eagerly so it exists even when no `fossOffline` variant is configured.
 */
fun Project.registerOfflineManifestCheck(components: ApplicationAndroidComponentsExtension) {
    val aggregate = tasks.register("checkOfflineManifest") {
        group = "verification"
        description = "Fails if a fossOffline variant's merged manifest requests INTERNET or another network permission (D12)."
    }
    components.onVariants { variant ->
        if (variant.flavorName == AndroidConfig.OFFLINE_FLAVOR) {
            val taskName = "checkOfflineManifest" + variant.name.replaceFirstChar { it.uppercaseChar() }
            val check = tasks.register(taskName, OfflineManifestCheck::class.java) {
                mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            }
            aggregate.configure { dependsOn(check) }
        }
    }
}
