// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import java.time.LocalDate

/**
 * What the person may do with a thing found in the text (FR-OCR-018). A description only: the Android intent for each is
 * built by the feature, and it is started only from a tap on the matching control.
 */
sealed interface EntityAction {
    /** Opens the dialer with the number. Nothing is dialled until the person presses call. */
    data class Call(val number: String) : EntityAction

    /** Opens the Contacts app with the number filled in. Nothing is saved until the person saves there. */
    data class SaveContact(val number: String) : EntityAction

    /** Opens the mail app addressed to the address. Nothing is sent until the person sends there. */
    data class Email(val address: String) : EntityAction

    /** Opens the link in the browser. */
    data class Open(val url: String) : EntityAction

    /** Opens the map at the address. */
    data class ShowOnMap(val address: String) : EntityAction

    /** Opens the calendar with an all-day event on the date. Nothing is added until the person saves it there. */
    data class AddToCalendar(val date: LocalDate) : EntityAction

    /** Copies the text to the clipboard. */
    data class Copy(val text: String) : EntityAction
}

/** The actions each kind of thing offers (FR-OCR-018). Copy is offered for every kind, so nothing found is a dead end. */
object EntityActions {
    fun forEntity(entity: FoundEntity): List<EntityAction> {
        val copy = EntityAction.Copy(entity.text)
        return when (entity.kind) {
            EntityKind.PHONE -> listOf(EntityAction.Call(entity.value), EntityAction.SaveContact(entity.value), copy)

            EntityKind.EMAIL -> listOf(EntityAction.Email(entity.value), copy)

            EntityKind.URL -> listOf(EntityAction.Open(entity.value), copy)

            EntityKind.ADDRESS -> listOf(EntityAction.ShowOnMap(entity.text), copy)

            EntityKind.DATE -> listOfNotNull(
                runCatching { LocalDate.parse(entity.value) }.getOrNull()?.let { EntityAction.AddToCalendar(it) },
                copy,
            )

            EntityKind.AMOUNT -> listOf(copy)
        }
    }
}
