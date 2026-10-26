// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import app.openscanner.core.ui.SettingsGroup
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The row-level search matcher (Milestone R, R.13). Pure JVM: the rules are tested with plain items, so a synonym or an accent
 * fold cannot regress without a failing test.
 */
class SettingsSearchTest {
    private fun row(
        id: String,
        title: String,
        room: SettingsGroup,
        section: String,
        keywords: List<String> = emptyList(),
        subPage: String? = null,
    ) = SettingsSearchItem(
        group = room,
        sectionId = section,
        entryId = id,
        title = title,
        pathTitles = listOfNotNull(room.name, section, subPage),
        keywords = keywords,
    )

    private val items = listOf(
        row("applock.lock", "App lock", SettingsGroup.PRIVACY, "app_lock", listOf("lock", "pin", "passphrase", "password")),
        row(
            "applock.change_pin", "Change PIN", SettingsGroup.PRIVACY, "app_lock",
            listOf("pin", "password", "passphrase", "passcode"),
        ),
        row("appearance.theme", "Theme", SettingsGroup.LOOK, "appearance", listOf("dark", "light", "night", "black")),
        row(
            "sendto.wifi_only", "Wi-Fi only", SettingsGroup.SENDING, "destinations",
            listOf("wifi", "wireless", "network", "mobile data"),
        ),
        row(
            "recognition.enabled", "Recognise text", SettingsGroup.SCANNING, "recognition",
            listOf("ocr", "text", "searchable", "read"),
        ),
        row("scanning.auto_capture", "Auto-capture", SettingsGroup.SCANNING, "scanning", listOf("capture", "steady")),
        row("naming.template", "Template", SettingsGroup.LIBRARY, "naming", listOf("pattern", "date", "issuer")),
        row("storage.manager", "Open the storage manager", SettingsGroup.LIBRARY, "storage", listOf("space", "disk")),
        row(
            "privacy.downloads", "Allow language pack downloads", SettingsGroup.PRIVACY, "privacy",
            listOf("network", "model", "download"),
        ),
        row("about.licences", "Licences", SettingsGroup.LOOK, "about", listOf("license", "notices")),
    )

    private fun titlesFound(query: String): List<String> =
        SettingsSearch.search(query, items).map { it.item.title }

    @Test
    fun `a blank query matches nothing`() {
        assertThat(SettingsSearch.search("", items)).isEmpty()
        assertThat(SettingsSearch.search("   ", items)).isEmpty()
    }

    @Test
    fun `password finds the PIN and passphrase rows`() {
        assertThat(titlesFound("password")).containsAtLeast("App lock", "Change PIN")
        assertThat(titlesFound("password")).doesNotContain("Theme")
    }

    @Test
    fun `dark finds the theme row`() {
        assertThat(titlesFound("dark")).contains("Theme")
    }

    @Test
    fun `wifi, wireless and mobile data find the network rows`() {
        assertThat(titlesFound("wifi")).contains("Wi-Fi only")
        assertThat(titlesFound("wireless")).contains("Wi-Fi only")
        assertThat(titlesFound("mobile data")).containsAtLeast("Wi-Fi only", "Allow language pack downloads")
    }

    @Test
    fun `OCR finds text recognition`() {
        assertThat(titlesFound("OCR")).contains("Recognise text")
    }

    @Test
    fun `OCR returns only the text recognition rows, not the rows of a room named for text`() {
        // The room is "Scanning and text": its name must not make the OCR synonym "text" match the camera rows in it.
        val room = "Scanning and text"
        val scanning = listOf(
            SettingsSearchItem(
                group = SettingsGroup.SCANNING,
                sectionId = "recognition",
                entryId = "recognition.enabled",
                title = "Recognise text",
                pathTitles = listOf(room, "Text recognition"),
                keywords = listOf("ocr", "text", "searchable", "read", "recognition"),
            ),
            SettingsSearchItem(
                group = SettingsGroup.SCANNING,
                sectionId = "scanning",
                entryId = "scanning.auto_capture",
                title = "Auto-capture",
                pathTitles = listOf(room, "Scanning"),
                keywords = listOf("capture", "steady", "sharp", "automatic", "camera"),
            ),
            SettingsSearchItem(
                group = SettingsGroup.SCANNING,
                sectionId = "scanning",
                entryId = "scanning.shutter_sound",
                title = "Shutter sound",
                pathTitles = listOf(room, "Scanning"),
                keywords = listOf("sound", "silent", "mute", "click"),
            ),
        )
        val found = SettingsSearch.search("OCR", scanning).map { it.item }
        assertThat(found.map { it.entryId }).containsExactly("recognition.enabled")
        assertThat(found.map { it.sectionId }).containsExactly("recognition")
    }

    @Test
    fun `a synonym matches a row's name, never the names of its page`() {
        val pathOnly = listOf(
            SettingsSearchItem(
                group = SettingsGroup.LOOK,
                sectionId = "about",
                entryId = "about.version",
                title = "Version",
                pathTitles = listOf("Look and about", "About"),
            ),
        )
        // "dark" means theme and its kin; the room called "Look and about" must not make the row match.
        assertThat(SettingsSearch.search("dark", pathOnly)).isEmpty()
        // The word the person typed still matches the names of the page it sits on.
        assertThat(SettingsSearch.search("about", pathOnly).map { it.item.entryId }).containsExactly("about.version")
    }

    @Test
    fun `accents and case are folded`() {
        val accented = listOf(row("x.reglages", "Réglages", SettingsGroup.LOOK, "appearance"))
        assertThat(SettingsSearch.search("REGLAGES", accented).map { it.item.title }).containsExactly("Réglages")
        assertThat(SettingsSearch.search("réglages", accented).map { it.item.title }).containsExactly("Réglages")
    }

    @Test
    fun `a typed prefix finds a word that starts with it`() {
        assertThat(titlesFound("auto-cap")).contains("Auto-capture")
        assertThat(titlesFound("licen")).contains("Licences")
    }

    @Test
    fun `a prefix does not match in the middle of a word`() {
        // "pin" is a word of "Change PIN", not a fragment of "shipping".
        val shipping = listOf(row("x.shipping", "Shipping", SettingsGroup.LOOK, "about"))
        assertThat(SettingsSearch.search("pin", shipping)).isEmpty()
    }

    @Test
    fun `every word of the query must be met`() {
        assertThat(titlesFound("theme dark")).contains("Theme")
        assertThat(titlesFound("theme zebra")).isEmpty()
    }

    @Test
    fun `a match on the row's own name ranks above a match on its keywords`() {
        val results = SettingsSearch.search("pin", items)
        assertThat(results.first().item.title).isEqualTo("Change PIN")
    }

    @Test
    fun `every row is findable by its own title`() {
        items.forEach { item ->
            val found = SettingsSearch.search(item.title, items).map { it.item.entryId }
            assertThat(found).contains(item.entryId)
        }
    }

    @Test
    fun `synonyms used are named so the screen can explain them`() {
        assertThat(SettingsSearch.synonymsUsed("password")).contains("password")
        assertThat(SettingsSearch.synonymsUsed("OCR")).contains("ocr")
        assertThat(SettingsSearch.synonymsUsed("mobile data")).contains("mobile data")
        assertThat(SettingsSearch.synonymsUsed("Theme")).isEmpty()
    }

    @Test
    fun `fold removes accents, lower-cases and maps typographic dashes`() {
        assertThat(SettingsSearch.fold("Wi‑Fi Ünïcode")).isEqualTo("wi-fi unicode")
        assertThat(SettingsSearch.fold("  Don’t  ")).isEqualTo("don't")
    }
}
