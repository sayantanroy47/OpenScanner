// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormDesignKind

/**
 * Suggests the name a field gets from the label printed beside it (M4 4.2, FR-FRM-006). A name is what the form's scripts refer to, so it
 * is lower-case words joined by underscores, has no dots (a dot makes a hierarchy), and is unique within the form.
 */
object FieldNamer {
    const val MAX_LENGTH: Int = 60

    /** A name for a field of [kind] labelled [label] (or unlabelled), that is not in [taken]. */
    fun suggest(label: String?, kind: FormDesignKind, taken: Set<String>): String {
        val base = clean(label.orEmpty()).ifEmpty { defaultFor(kind) }
        return unique(base, taken)
    }

    /**
     * [text] as a name: letters and digits kept in lower case, every other run of characters turned into one underscore, and the result
     * trimmed of underscores and cut to [MAX_LENGTH] characters. Empty when nothing in [text] can be kept.
     */
    fun clean(text: String): String {
        val out = StringBuilder()
        var pendingSeparator = false
        for (char in text) {
            if (char.isLetterOrDigit()) {
                if (pendingSeparator && out.isNotEmpty()) out.append('_')
                pendingSeparator = false
                out.append(char.lowercaseChar())
            } else {
                pendingSeparator = true
            }
        }
        return out.toString().take(MAX_LENGTH).trimEnd('_')
    }

    /** [base], or [base] with the smallest number from 2 that makes it unused: `name`, `name_2`, `name_3`. */
    fun unique(base: String, taken: Set<String>): String {
        if (base !in taken) return base
        var number = 2
        while ("${base}_$number" in taken) number++
        return "${base}_$number"
    }

    /** The name an unlabelled field of [kind] is given. */
    fun defaultFor(kind: FormDesignKind): String = when (kind) {
        FormDesignKind.TEXT -> "text_field"
        FormDesignKind.CHECKBOX -> "checkbox"
        FormDesignKind.RADIO_GROUP -> "radio_group"
        FormDesignKind.COMBO_BOX -> "combo_box"
        FormDesignKind.LIST_BOX -> "list_box"
        FormDesignKind.PUSH_BUTTON -> "button"
        FormDesignKind.SIGNATURE -> "signature"
    }
}
