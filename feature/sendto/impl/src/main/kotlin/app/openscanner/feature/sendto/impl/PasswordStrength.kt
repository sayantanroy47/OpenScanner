// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

/**
 * How hard a one-off share password is to guess (A10b-103), for the hint under the field.
 *
 * A protected PDF can be tried offline, as fast as a computer can open it, so length counts for more than anything: the rule is
 * the NIST SP 800-63B one (length first, no composition rules forced on the person), with mixed kinds of character only lifting a
 * password that is already long enough. It is a hint, never a refusal: the person decides.
 */
enum class PasswordStrength {
    /** Under 8 characters, or only digits under 12: a few minutes for a computer that tries passwords. */
    WEAK,

    /** Long enough to stop a casual guess. */
    FAIR,

    /** 12 or more characters of two kinds, or 8 or more of three kinds. */
    STRONG,
    ;

    companion object {
        const val MIN_LENGTH = 8
        const val LONG_LENGTH = 12

        fun of(password: String): PasswordStrength {
            val length = password.codePointCount(0, password.length)
            val kinds = listOf(
                password.any { it.isLowerCase() },
                password.any { it.isUpperCase() },
                password.any { it.isDigit() },
                password.any { !it.isLetterOrDigit() },
            ).count { it }
            return when {
                length < MIN_LENGTH -> WEAK
                password.all { it.isDigit() } && length < LONG_LENGTH -> WEAK
                length >= LONG_LENGTH && kinds >= 2 -> STRONG
                kinds >= 3 -> STRONG
                else -> FAIR
            }
        }
    }
}
