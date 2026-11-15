// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.PersistableBundle
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import app.openscanner.engine.barcode.BarcodeContent
import app.openscanner.engine.barcode.WifiSecurity

/**
 * Carries out a [BarcodeAction] by handing it to the system (M1 1.7-08).
 *
 * Nothing here does the work itself: a web address goes to the browser, a contact to the Contacts app's "new contact"
 * screen, a calendar event to the calendar's "new event" screen, a network to the system's own "add this network?"
 * dialog. Each of those asks the person, which is the point - the app never joins a network, adds a contact or opens a page
 * on its own authority. It also asks for **no permission** for any of it.
 *
 * Every call reports whether it worked, because an intent with no app to take it (a phone with no calendar) is an
 * ordinary state and the sheet must say so rather than appear to do nothing.
 */
internal class BarcodeActionRunner(private val context: Context) {
    fun run(action: BarcodeAction): Boolean = runCatching {
        when (action) {
            is BarcodeAction.OpenUrl -> start(
                Intent(Intent.ACTION_VIEW, action.url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE),
            )

            is BarcodeAction.JoinWifi -> joinWifi(action)

            is BarcodeAction.CopyPassword -> copy(action.password, sensitive = true)

            is BarcodeAction.AddContact -> start(contactIntent(action))

            is BarcodeAction.ComposeEmail -> start(emailIntent(action))

            is BarcodeAction.Dial -> start(Intent(Intent.ACTION_DIAL, ("tel:" + Uri.encode(action.number)).toUri()))

            is BarcodeAction.SendSms -> start(smsIntent(action))

            is BarcodeAction.ShowOnMap -> start(mapIntent(action))

            is BarcodeAction.AddEvent -> start(eventIntent(action))

            // A Wi-Fi code carries its password in the text, so it is copied as sensitive, as the password copy is.
            is BarcodeAction.Copy -> copy(action.text, sensitive = action.text.startsWith("WIFI:", ignoreCase = true))

            is BarcodeAction.Share -> share(action.text)
        }
    }.getOrDefault(false)

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    private fun copy(text: String, sensitive: Boolean): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val clip = ClipData.newPlainText("OpenScanner", text)
        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Keeps the password out of the clipboard preview the system shows after a copy.
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        clipboard.setPrimaryClip(clip)
        return true
    }

    private fun share(text: String): Boolean {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        return start(Intent.createChooser(send, null))
    }

    /**
     * Android 11 and up have a system dialog that adds a network (`ACTION_WIFI_ADD_NETWORKS`); the person confirms it and
     * the app needs no Wi-Fi permission. A WEP network cannot be suggested by the platform, and below Android 11 there is no
     * such dialog, so those open the Wi-Fi settings and leave the password for the Copy button.
     */
    private fun joinWifi(action: BarcodeAction.JoinWifi): Boolean {
        val wifi = action.content
        val canSuggest = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wifi.security != WifiSecurity.WEP
        // The platform refuses a name or a passphrase outside its limits (a passphrase under 8 characters, a name over 32
        // bytes) by throwing; such a code still names a network, so the Wi-Fi settings open, as for WEP, instead of the
        // sheet saying there is no app.
        val suggestion = if (canSuggest) {
            try {
                addNetworkIntent(wifi)
            } catch (_: RuntimeException) {
                null
            }
        } else {
            null
        }
        return start(suggestion ?: Intent(Settings.ACTION_WIFI_SETTINGS))
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun addNetworkIntent(wifi: BarcodeContent.WiFi): Intent {
        val suggestion = WifiNetworkSuggestion.Builder().setSsid(wifi.ssid).setIsHiddenSsid(wifi.hidden).apply {
            val password = wifi.password
            if (password != null) {
                if (wifi.security == WifiSecurity.WPA3) setWpa3Passphrase(password) else setWpa2Passphrase(password)
            }
        }.build()
        return Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
            .putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(suggestion))
    }

    private fun contactIntent(action: BarcodeAction.AddContact): Intent {
        val contact = action.contact
        return Intent(ContactsContract.Intents.Insert.ACTION).apply {
            type = ContactsContract.RawContacts.CONTENT_TYPE
            contact.name?.let { putExtra(ContactsContract.Intents.Insert.NAME, it) }
            contact.organisation?.let { putExtra(ContactsContract.Intents.Insert.COMPANY, it) }
            contact.title?.let { putExtra(ContactsContract.Intents.Insert.JOB_TITLE, it) }
            contact.phones.firstOrNull()?.let { putExtra(ContactsContract.Intents.Insert.PHONE, it) }
            contact.phones.getOrNull(1)?.let { putExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE, it) }
            contact.emails.firstOrNull()?.let { putExtra(ContactsContract.Intents.Insert.EMAIL, it) }
            contact.address?.let { putExtra(ContactsContract.Intents.Insert.POSTAL, it) }
            val notes = listOfNotNull(contact.note, contact.urls.firstOrNull()).joinToString("\n")
            if (notes.isNotEmpty()) putExtra(ContactsContract.Intents.Insert.NOTES, notes)
        }
    }

    private fun emailIntent(action: BarcodeAction.ComposeEmail): Intent {
        val email = action.email
        return Intent(Intent.ACTION_SENDTO, "mailto:".toUri()).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(email.address))
            email.subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
            email.body?.let { putExtra(Intent.EXTRA_TEXT, it) }
        }
    }

    private fun smsIntent(action: BarcodeAction.SendSms): Intent =
        Intent(Intent.ACTION_SENDTO, ("smsto:" + Uri.encode(action.number)).toUri()).apply {
            action.body?.let { putExtra("sms_body", it) }
        }

    private fun mapIntent(action: BarcodeAction.ShowOnMap): Intent {
        val label = action.label?.let { "(" + Uri.encode(it) + ")" }.orEmpty()
        // Plain decimals: a coordinate near zero prints as "5.0E-4" otherwise, which no map reads.
        val place = "${plainDecimal(action.latitude)},${plainDecimal(action.longitude)}"
        return Intent(Intent.ACTION_VIEW, "geo:$place?q=$place$label".toUri())
    }

    private fun plainDecimal(value: Double): String = java.math.BigDecimal.valueOf(value).toPlainString()

    private fun eventIntent(action: BarcodeAction.AddEvent): Intent {
        val event = action.event
        return Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
            event.summary?.let { putExtra(CalendarContract.Events.TITLE, it) }
            event.location?.let { putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
            event.description?.let { putExtra(CalendarContract.Events.DESCRIPTION, it) }
            // A time the code wrote in a named zone is read in that zone, and the calendar is told it (A1c-021); a floating time
            // is the person's own.
            val allDay = IcalTime.allDayRange(event.start, event.end)
            if (allDay != null) {
                // The calendar keeps an all-day event as UTC midnight to UTC midnight in the UTC zone, so it lands on the same day in any zone.
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, allDay.first)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, allDay.second)
                putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
                putExtra(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
            } else {
                val startZone = IcalTime.zoneOf(event.startZone)
                val endZone = IcalTime.zoneOf(event.endZone) ?: startZone
                val local = java.time.ZoneId.systemDefault()
                IcalTime.parse(event.start, startZone ?: local)?.let { putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, it) }
                IcalTime.parse(event.end, endZone ?: local)?.let { putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it) }
                startZone?.let { putExtra(CalendarContract.Events.EVENT_TIMEZONE, it.id) }
            }
        }
    }
}
