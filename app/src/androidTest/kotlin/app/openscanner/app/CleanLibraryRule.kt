// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import kotlinx.coroutines.runBlocking
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Leaves the library as the test found it (M1 1.17-1.18).
 *
 * A device test that imports pages starts background work for them - rendering, then the recogniser - and that work goes on
 * after the test has finished, on the one emulator the next test is also using. A later test that is about timing (the return
 * sheet's Send) then runs on a busy machine and fails for a reason that has nothing to do with it. This puts a stop to the
 * work and removes the documents the test made, so each test class starts quiet.
 */
class CleanLibraryRule : TestWatcher() {
    private val application: OpenScannerApplication
        get() = ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication

    private var before: Set<String> = emptySet()

    override fun starting(description: Description) {
        before = runBlocking { application.container.documentRepository.allDocumentIds().map { it.value }.toSet() }
    }

    override fun finished(description: Description) {
        WorkManager.getInstance(application).cancelAllWork()
        runBlocking {
            val repository = application.container.documentRepository
            repository.allDocumentIds().filter { it.value !in before }.forEach { repository.purge(it) }
        }
    }
}
