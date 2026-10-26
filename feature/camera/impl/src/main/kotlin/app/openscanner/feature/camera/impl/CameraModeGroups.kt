// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

/**
 * The groups of the More modes sheet (Milestone R, R.10, the C1 call): every mode the carousel does not hold, in four
 * groups with a word each. The order of the groups is the order the sheet shows them.
 */
enum class ModeGroup {
    /** Paper: the modes for pages and sheets. */
    PAPER,

    /** Cards and IDs: the modes for a card, a passport or an ID photo. */
    CARDS_AND_IDS,

    /** Text and codes: reading text or a code without keeping a page. */
    TEXT_AND_CODES,

    /** Special: the modes with a purpose of their own. */
    SPECIAL,
}

/**
 * Which group a mode is in, and the order inside each group. A mode this build has not heard of is listed under [ModeGroup.SPECIAL]
 * at the end, so no registered mode is ever unreachable.
 */
internal object CameraModeGroups {
    /** The modes in the order the sheet shows them within each group, the carousel's five first. */
    private val order = listOf(
        "receipt", "idcard", "document", "book", "barcode",
        "whiteboard", "book_rtl", "long", "table",
        "passport", "businesscard", "idphoto",
        "textgrab",
        "evidence", "photo",
    )

    /** The group of [modeId]. */
    fun groupOf(modeId: String): ModeGroup = when (modeId) {
        "receipt", "document", "book", "whiteboard", "book_rtl", "long", "table" -> ModeGroup.PAPER
        "idcard", "passport", "businesscard", "idphoto" -> ModeGroup.CARDS_AND_IDS
        "barcode", "textgrab" -> ModeGroup.TEXT_AND_CODES
        else -> ModeGroup.SPECIAL
    }

    /**
     * The modes in [modeIds] sorted into their groups. A group with no modes in it is still in the map, empty, so a caller
     * can show the groups in their fixed order.
     */
    fun grouped(modeIds: Collection<String>): Map<ModeGroup, List<String>> {
        val rank = { id: String -> order.indexOf(id).let { if (it < 0) Int.MAX_VALUE else it } }
        return ModeGroup.entries.associateWith { group ->
            modeIds.filter { groupOf(it) == group }.sortedWith(compareBy<String>(rank, { it }))
        }
    }
}
