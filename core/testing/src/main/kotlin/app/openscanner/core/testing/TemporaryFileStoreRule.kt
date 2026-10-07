// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.files.FileStore
import org.junit.rules.ExternalResource
import java.io.File
import java.nio.file.Files

/**
 * A [FileStore] over a fresh temporary tree (1.1-04).
 *
 * Every storage test used to create its own directories and delete them in a `finally`; a failure
 * before the `finally` left them behind, and two tests that named the same directory could race.
 * This rule creates the tree before the test and removes it afterwards whether the test passed or
 * threw.
 *
 * The directory is asked for under `java.io.tmpdir` through [Files.createTempDirectory] rather than
 * by a fixed name, so two test classes cannot collide even when they run at the same time.
 */
class TemporaryFileStoreRule(
    private val dispatchers: AppDispatchers = TestDispatchers(eager = true),
) : ExternalResource() {
    private lateinit var root: File

    /** The store under test; valid from `before` until `after`. */
    val store: FileStore by lazy {
        FileStore(filesDir = filesDir, cacheDir = cacheDir, dispatchers = dispatchers)
    }

    /** The `files/` directory, for a test that inspects the layout directly. */
    val filesDir: File get() = File(root, "files")

    /** The `cache/` directory. */
    val cacheDir: File get() = File(root, "cache")

    override fun before() {
        root = Files.createTempDirectory("openscanner-test-").toFile()
    }

    override fun after() {
        if (::root.isInitialized) root.deleteRecursively()
    }
}
