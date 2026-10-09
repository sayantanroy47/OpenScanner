// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.content.ContentValues
import android.content.Intent
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.CommonDataKinds.Website
import app.openscanner.core.domain.extract.ContactDraft
import app.openscanner.core.domain.extract.PhoneLabel

/**
 * A business card as a request to the Contacts app (M1 1.14-02).
 *
 * `ACTION_INSERT` hands the fields to the person's own Contacts app, which shows them and saves only if they confirm. That
 * is why this feature needs **no contacts permission**: OpenScanner never reads or writes the address book, it only
 * proposes a contact. The first three phone numbers and e-mail addresses go in the extras the Contacts app documents for
 * them; anything beyond that, and every web address, goes in the generic data list, which the app reads the same way.
 */
internal object ContactIntent {
    private val PHONE_KEYS = listOf(
        ContactsContract.Intents.Insert.PHONE to ContactsContract.Intents.Insert.PHONE_TYPE,
        ContactsContract.Intents.Insert.SECONDARY_PHONE to ContactsContract.Intents.Insert.SECONDARY_PHONE_TYPE,
        ContactsContract.Intents.Insert.TERTIARY_PHONE to ContactsContract.Intents.Insert.TERTIARY_PHONE_TYPE,
    )
    private val EMAIL_KEYS = listOf(
        ContactsContract.Intents.Insert.EMAIL to ContactsContract.Intents.Insert.EMAIL_TYPE,
        ContactsContract.Intents.Insert.SECONDARY_EMAIL to ContactsContract.Intents.Insert.SECONDARY_EMAIL_TYPE,
        ContactsContract.Intents.Insert.TERTIARY_EMAIL to ContactsContract.Intents.Insert.TERTIARY_EMAIL_TYPE,
    )

    fun insert(draft: ContactDraft): Intent {
        val intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
            type = ContactsContract.RawContacts.CONTENT_TYPE
        }
        if (draft.name.isNotBlank()) intent.putExtra(ContactsContract.Intents.Insert.NAME, draft.name)
        if (draft.company.isNotBlank()) intent.putExtra(ContactsContract.Intents.Insert.COMPANY, draft.company)
        if (draft.title.isNotBlank()) intent.putExtra(ContactsContract.Intents.Insert.JOB_TITLE, draft.title)
        if (draft.address.isNotBlank()) {
            intent.putExtra(ContactsContract.Intents.Insert.POSTAL, draft.address)
            intent.putExtra(ContactsContract.Intents.Insert.POSTAL_TYPE, StructuredPostal.TYPE_WORK)
        }

        val data = ArrayList<ContentValues>()
        draft.phones.forEachIndexed { i, phone ->
            val type = phoneType(phone.label)
            val keys = PHONE_KEYS.getOrNull(i)
            if (keys != null) {
                intent.putExtra(keys.first, phone.number).putExtra(keys.second, type)
            } else {
                data += ContentValues().apply {
                    put(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                    put(Phone.NUMBER, phone.number)
                    put(Phone.TYPE, type)
                }
            }
        }
        draft.emails.forEachIndexed { i, address ->
            val keys = EMAIL_KEYS.getOrNull(i)
            if (keys != null) {
                intent.putExtra(keys.first, address).putExtra(keys.second, Email.TYPE_WORK)
            } else {
                data += ContentValues().apply {
                    put(ContactsContract.Data.MIMETYPE, Email.CONTENT_ITEM_TYPE)
                    put(Email.ADDRESS, address)
                    put(Email.TYPE, Email.TYPE_WORK)
                }
            }
        }
        draft.websites.forEach { site ->
            data += ContentValues().apply {
                put(ContactsContract.Data.MIMETYPE, Website.CONTENT_ITEM_TYPE)
                put(Website.URL, site)
                put(Website.TYPE, Website.TYPE_WORK)
            }
        }
        if (data.isNotEmpty()) intent.putParcelableArrayListExtra(ContactsContract.Intents.Insert.DATA, data)
        return intent
    }

    /** A card's numbers are work numbers unless the card says otherwise. */
    private fun phoneType(label: PhoneLabel): Int = when (label) {
        PhoneLabel.MOBILE -> Phone.TYPE_MOBILE
        PhoneLabel.HOME -> Phone.TYPE_HOME
        PhoneLabel.FAX -> Phone.TYPE_FAX_WORK
        PhoneLabel.WORK, PhoneLabel.OTHER -> Phone.TYPE_WORK
    }
}
