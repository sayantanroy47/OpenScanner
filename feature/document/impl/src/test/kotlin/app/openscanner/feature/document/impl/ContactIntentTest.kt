// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.content.ContentValues
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import app.openscanner.core.domain.extract.ContactDraft
import app.openscanner.core.domain.extract.ContactPhone
import app.openscanner.core.domain.extract.PhoneLabel
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A card as a request to the Contacts app: the fields land where that app reads them, and no permission is involved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class ContactIntentTest {
    private val draft = ContactDraft(
        name = "Priya Raman",
        title = "Senior Product Manager",
        company = "Northwind Technologies Pvt Ltd",
        phones = listOf(
            ContactPhone("+91 98765 43210", PhoneLabel.MOBILE),
            ContactPhone("+91 80 4123 4567", PhoneLabel.WORK),
            ContactPhone("+91 80 4123 4568", PhoneLabel.FAX),
            ContactPhone("+91 80 4123 4569", PhoneLabel.OTHER),
        ),
        emails = listOf("priya.raman@northwind.example"),
        websites = listOf("www.northwind.example"),
        address = "14 MG Road, Indiranagar, Bengaluru 560038",
    )

    @Test
    fun it_is_an_insert_of_a_raw_contact_which_needs_no_permission() {
        val intent = ContactIntent.insert(draft)

        assertThat(intent.action).isEqualTo(ContactsContract.Intents.Insert.ACTION)
        assertThat(intent.type).isEqualTo(ContactsContract.RawContacts.CONTENT_TYPE)
    }

    @Test
    fun the_name_company_title_and_address_go_in_their_extras() {
        val intent = ContactIntent.insert(draft)

        assertThat(intent.getStringExtra(ContactsContract.Intents.Insert.NAME)).isEqualTo("Priya Raman")
        assertThat(intent.getStringExtra(ContactsContract.Intents.Insert.COMPANY))
            .isEqualTo("Northwind Technologies Pvt Ltd")
        assertThat(intent.getStringExtra(ContactsContract.Intents.Insert.JOB_TITLE)).isEqualTo("Senior Product Manager")
        assertThat(intent.getStringExtra(ContactsContract.Intents.Insert.POSTAL))
            .isEqualTo("14 MG Road, Indiranagar, Bengaluru 560038")
        assertThat(intent.getStringExtra(ContactsContract.Intents.Insert.EMAIL))
            .isEqualTo("priya.raman@northwind.example")
    }

    @Test
    fun the_first_three_numbers_keep_their_labels_and_the_rest_go_in_the_data_list() {
        val intent = ContactIntent.insert(draft)

        assertThat(intent.getStringExtra(ContactsContract.Intents.Insert.PHONE)).isEqualTo("+91 98765 43210")
        assertThat(intent.getIntExtra(ContactsContract.Intents.Insert.PHONE_TYPE, -1)).isEqualTo(Phone.TYPE_MOBILE)
        assertThat(intent.getIntExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE_TYPE, -1))
            .isEqualTo(Phone.TYPE_WORK)
        assertThat(intent.getIntExtra(ContactsContract.Intents.Insert.TERTIARY_PHONE_TYPE, -1))
            .isEqualTo(Phone.TYPE_FAX_WORK)

        val rows = intent.getParcelableArrayListExtra<ContentValues>(ContactsContract.Intents.Insert.DATA)!!
        val fourth = rows.single { it.getAsString(ContactsContract.Data.MIMETYPE) == Phone.CONTENT_ITEM_TYPE }
        assertThat(fourth.getAsString(Phone.NUMBER)).isEqualTo("+91 80 4123 4569")
        val site = rows.single {
            it.getAsString(ContactsContract.Data.MIMETYPE) ==
                ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE
        }
        assertThat(site.getAsString(ContactsContract.CommonDataKinds.Website.URL)).isEqualTo("www.northwind.example")
    }

    @Test
    fun a_field_that_is_empty_is_left_out_rather_than_sent_blank() {
        val intent = ContactIntent.insert(ContactDraft(name = "Jane Doe"))

        assertThat(intent.hasExtra(ContactsContract.Intents.Insert.COMPANY)).isFalse()
        assertThat(intent.hasExtra(ContactsContract.Intents.Insert.PHONE)).isFalse()
        assertThat(intent.hasExtra(ContactsContract.Intents.Insert.DATA)).isFalse()
    }
}
