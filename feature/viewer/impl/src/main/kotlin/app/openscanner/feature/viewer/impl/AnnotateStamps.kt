// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.replaceEach
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * The standard stamps the PDF specification names (FR-ANN-011). MuPDF draws each from its name, so a standard stamp is an icon
 * with no picture of the app's own. Names that are not in this list ("Paid", "Sign here") are custom stamps, drawn from text.
 */
internal object StampCatalogue {
    /** The /Name of each standard stamp, in the order the library offers them. */
    val standard: List<String> = listOf(
        "Approved",
        "NotApproved",
        "Confidential",
        "Draft",
        "Final",
        "Experimental",
        "Expired",
        "Sold",
        "ForComment",
        "ForPublicRelease",
        "NotForPublicRelease",
        "Departmental",
        "AsIs",
        "TopSecret",
    )

    /** The custom text stamps the library starts with, as their text. */
    val starterText: List<String> = listOf("Paid", "Sign here")

    fun isStandard(name: String): Boolean = name in standard
}

/** The stamp the stamp tool places (FR-ANN-011): a standard stamp by its name, or a custom stamp written from text. */
sealed interface StampChoice {
    /** A standard stamp, by its PDF /Name, such as "Approved". */
    data class Standard(val name: String) : StampChoice

    /** A custom stamp whose text may carry dynamic tokens such as `{date}`; the text is filled in when the stamp is placed. */
    data class Text(val template: String) : StampChoice
}

/** What a dynamic stamp's tokens are filled from: the moment it is placed, who placed it and the page it is on. */
internal data class StampContext(
    val date: LocalDate,
    val time: LocalTime,
    /** The reviewer's name from settings; empty when none is set, and the author token is then empty. */
    val author: String,
    /** The zero-based page the stamp is placed on. The token shows the page number from 1. */
    val page: Int,
)

/**
 * Dynamic stamps (FR-ANN-011): a stamp whose text carries tokens that are filled in when it is placed. `{date}` is the day
 * (2026-10-17), `{time}` the time (14:05), `{datetime}` both, `{author}` the reviewer and `{page}` the page number from 1. A token
 * the library does not know stays as it was typed, so a stamp that names an unknown token is still a readable stamp.
 *
 * The result is plain text, so it is what the stamp shows and what its contents carry; a dynamic stamp placed with a date is not
 * re-dated when the document is opened again.
 */
internal object DynamicStamp {
    /** The tokens a dynamic stamp can use, without their braces. */
    val tokens: List<String> = listOf("date", "time", "datetime", "author", "page")

    private val tokenPattern = Regex("\\{(date|time|datetime|author|page)\\}")

    private val dateFormat: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val dateTimeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** [template] with each known token replaced by its value in [context]. */
    fun expand(template: String, context: StampContext): String = tokenPattern.replaceEach(template) { match ->
        when (match.groupValues[1]) {
            "date" -> context.date.format(dateFormat)
            "time" -> context.time.format(timeFormat)
            "datetime" -> context.date.atTime(context.time).format(dateTimeFormat)
            "author" -> context.author.trim()
            "page" -> (context.page + 1).toString()
            else -> match.value
        }
    }
}
