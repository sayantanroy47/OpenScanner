// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.security.SecretVault
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.emptyTrash
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * "Make a new key" sends the old key to Trash (Milestone R, Y2): a key in Trash is refused, it never lands in Trash in the
 * clear, and Put back swaps it with the newer key so neither is lost.
 */
class AutomationKeyTrashTest {
    private val vault = MemoryVault()
    private val items = FakeTrashItemDao()
    private lateinit var keys: AutomationKeyTrash
    private val trash = emptyTrash(handlers = setOf(KeyHandler()), items = items)

    init {
        keys = AutomationKeyTrash(vault = vault, trash = { trash }, titleOfOldKey = { "Old automation key" })
    }

    private inner class KeyHandler : TrashKindHandler {
        override val kind: String = TrashKinds.AUTOMATION_KEY
        override val labelRes: Int = 0

        override suspend fun putBack(item: TrashItem): Boolean = keys.putBack(item)

        override suspend fun deleteForever(item: TrashItem) = keys.deleteForever(item)
    }

    private fun accepted(key: String): Boolean =
        AutomationGuard.decide(
            enabled = true,
            permissionEnforced = false,
            suppliedKey = key,
            storedKey = keys.current(),
        ) !=
            GuardDecision.Refused

    @Test
    fun `a key in Trash is refused, and the new one works`() = runTest {
        vault.write(AutomationKey.VAULT_NAME, AutomationKey.generate())
        val old = keys.current()!!

        val item = keys.replace()

        assertThat(item).isNotNull()
        val now = keys.current()!!
        assertThat(now).isNotEqualTo(old)
        assertThat(accepted(old)).isFalse()
        assertThat(accepted(now)).isTrue()
    }

    @Test
    fun `the key is never written into Trash in the clear`() = runTest {
        vault.write(AutomationKey.VAULT_NAME, AutomationKey.generate())
        val old = keys.current()!!

        keys.replace()

        val row = items.snapshot.single()
        assertThat(row.kind).isEqualTo(TrashKinds.AUTOMATION_KEY)
        assertThat(row.payload).doesNotContain(old)
        assertThat(row.title).doesNotContain(old)
        assertThat(row.ownerRef).doesNotContain(old)
        assertThat(row.ownerRef).startsWith(AutomationKeyTrash.TRASHED_PREFIX)
    }

    @Test
    fun `put back makes the old key the key again and sends the newer one to Trash`() = runTest {
        vault.write(AutomationKey.VAULT_NAME, AutomationKey.generate())
        val old = keys.current()!!
        val item = keys.replace()!!
        val newer = keys.current()!!

        assertThat(trash.putBack(item)).isTrue()

        assertThat(keys.current()).isEqualTo(old)
        assertThat(accepted(old)).isTrue()
        assertThat(accepted(newer)).isFalse()
        // The newer key is the one waiting in Trash now, so putting it back again would swap them once more.
        val waiting = items.snapshot.single()
        assertThat(vault.read(waiting.ownerRef)).isEqualTo(newer)
    }

    @Test
    fun `delete forever takes the trashed key out of the vault`() = runTest {
        vault.write(AutomationKey.VAULT_NAME, AutomationKey.generate())
        val item = keys.replace()!!
        val name = items.snapshot.single().ownerRef

        assertThat(trash.deleteForever(item)).isTrue()

        assertThat(vault.read(name)).isNull()
        assertThat(items.snapshot).isEmpty()
    }

    @Test
    fun `the first key has nothing to send to Trash`() = runTest {
        assertThat(keys.replace()).isNull()
        assertThat(keys.current()).isNotNull()
        assertThat(items.snapshot).isEmpty()
    }

    @Test
    fun `a key whose Trash row cannot be written is not left behind in the vault`() = runTest {
        val failing = AutomationKeyTrash(vault = vault, trash = { error("Trash is unavailable") }, titleOfOldKey = { "Old automation key" })
        vault.write(AutomationKey.VAULT_NAME, AutomationKey.generate())
        val before = vault.read(AutomationKey.VAULT_NAME)

        assertThat(runCatching { failing.replace() }.isFailure).isTrue()

        assertThat(vault.names()).containsExactly(AutomationKey.VAULT_NAME)
        assertThat(vault.read(AutomationKey.VAULT_NAME)).isEqualTo(before)
    }

    private class MemoryVault : SecretVault {
        private val values = mutableMapOf<String, String>()

        override fun read(name: String): String? = values[name]

        override fun write(name: String, value: String) {
            values[name] = value
        }

        override fun delete(name: String) {
            values.remove(name)
        }

        fun names(): Set<String> = values.keys.toSet()
    }
}
