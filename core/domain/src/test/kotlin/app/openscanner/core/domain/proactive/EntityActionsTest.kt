// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate

class EntityActionsTest {
    private fun entity(kind: EntityKind, text: String, value: String = text) =
        FoundEntity(kind = kind, text = text, value = value, pageIndex = 0)

    @Test
    fun a_phone_number_can_be_called_or_saved_as_a_contact_or_copied() {
        val actions = EntityActions.forEntity(entity(EntityKind.PHONE, "+44 20 7946 0958", "+442079460958"))

        assertThat(actions).containsExactly(
            EntityAction.Call("+442079460958"),
            EntityAction.SaveContact("+442079460958"),
            EntityAction.Copy("+44 20 7946 0958"),
        ).inOrder()
    }

    @Test
    fun an_e_mail_address_can_be_written_to_or_copied() {
        val actions = EntityActions.forEntity(entity(EntityKind.EMAIL, "Ops@Acme.com", "ops@acme.com"))

        assertThat(actions).containsExactly(EntityAction.Email("ops@acme.com"), EntityAction.Copy("Ops@Acme.com")).inOrder()
    }

    @Test
    fun a_link_can_be_opened_or_copied() {
        val actions = EntityActions.forEntity(entity(EntityKind.URL, "acme.com/pay", "https://acme.com/pay"))

        assertThat(actions).containsExactly(EntityAction.Open("https://acme.com/pay"), EntityAction.Copy("acme.com/pay")).inOrder()
    }

    @Test
    fun an_address_can_be_shown_on_a_map_from_the_text_as_written() {
        val actions = EntityActions.forEntity(entity(EntityKind.ADDRESS, "14 MG Road"))

        assertThat(actions).containsExactly(EntityAction.ShowOnMap("14 MG Road"), EntityAction.Copy("14 MG Road")).inOrder()
    }

    @Test
    fun a_date_can_go_to_the_calendar_as_a_real_date() {
        val actions = EntityActions.forEntity(entity(EntityKind.DATE, "3 Mar 2026", "2026-03-03"))

        assertThat(actions.first()).isEqualTo(EntityAction.AddToCalendar(LocalDate.of(2026, 3, 3)))
        assertThat(actions.last()).isEqualTo(EntityAction.Copy("3 Mar 2026"))
    }

    @Test
    fun a_date_whose_value_does_not_parse_offers_no_calendar_action_but_still_copies() {
        val actions = EntityActions.forEntity(entity(EntityKind.DATE, "3 Mar 2026", "not a date"))

        assertThat(actions).containsExactly(EntityAction.Copy("3 Mar 2026"))
    }

    @Test
    fun an_amount_can_only_be_copied() {
        val actions = EntityActions.forEntity(entity(EntityKind.AMOUNT, "€12,50"))

        assertThat(actions).containsExactly(EntityAction.Copy("€12,50"))
    }

    @Test
    fun every_kind_offers_copy_so_nothing_found_is_a_dead_end() {
        EntityKind.entries.forEach { kind ->
            val actions = EntityActions.forEntity(entity(kind, "x", "2026-03-03"))

            assertThat(actions.filterIsInstance<EntityAction.Copy>()).hasSize(1)
        }
    }
}
