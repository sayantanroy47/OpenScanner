// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.rules

import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationCodec
import app.openscanner.core.model.AutomationConversion
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationTrashKinds
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Automations in Trash (Milestone R D3, R.7): a deleted automation waits there for 30 days, and Put back returns it to its old
 * place in the order automations run. Its log stays where it is: the log is what it did, and it names the automation by id, so an
 * automation put back finds its log again.
 *
 * Rows deleted before R.7 are put back too: a rule's row ([TrashKinds.RULE]) holds the rule and its place, a recipe's
 * ([TrashKinds.RECIPE]) holds its recipe file; each is converted to an automation on the way back.
 */
class AutomationTrash(
    private val store: RuleStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Puts the automation back at its old place. True when it is back, or was already. */
    suspend fun putBack(item: TrashItem): Boolean {
        val (automation, index) = when (item.kind) {
            TrashKinds.RECIPE -> {
                val stamp = now()
                AutomationConversion.fromRecipeJson(item.ownerRef, item.payload, createdAt = stamp, updatedAt = stamp)
                    ?.let { it to Int.MAX_VALUE }
            }

            else -> {
                decode(item.payload)
            }
        } ?: return false
        if (store.automation(automation.id) != null) return true
        store.save(automation)
        val ids = store.automations().map { it.id }.filterNot { it == automation.id }.toMutableList()
        ids.add(index.coerceIn(0, ids.size), automation.id)
        store.reorder(ids)
        return true
    }

    /** The payload: the automation (or, in a row written before R.7, the rule) as JSON, and where it stood in the order. */
    @Serializable
    private data class Payload(val index: Int, val definition: String)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** The Trash row's payload: the automation's own definition and where it stood in the order. */
        fun payload(automation: Automation, index: Int): String =
            json.encodeToString(Payload.serializer(), Payload(index, AutomationCodec.encode(automation)))

        /**
         * The automation and its place, or null when the payload cannot be read. A definition that is a rule (a row written
         * before R.7) is converted.
         */
        fun decode(payload: String): Pair<Automation, Int>? = runCatching {
            val read = json.decodeFromString(Payload.serializer(), payload)
            AutomationConversion.fromAutomationOrRuleJson(read.definition)?.let { it to read.index }
        }.getOrNull()
    }
}

/**
 * Deletes [automation] to Trash (Y2): its Trash row first, then the automation. [index] is its place in the order automations
 * run. Returns the item, whose id the snackbar's Undo puts back.
 */
suspend fun TrashRepository.deleteAutomation(store: RuleStore, automation: Automation, index: Int): TrashItem {
    val item = add(
        kind = AutomationTrashKinds.AUTOMATION,
        ownerRef = automation.id.value,
        title = automation.name,
        payload = AutomationTrash.payload(automation, index),
    )
    store.delete(automation.id)
    return item
}

/** The place of [id] in the order automations run, or the end when it is not there. */
suspend fun RuleStore.indexOf(id: AutomationId): Int {
    val all = automations()
    return all.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: all.size
}
