// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

/** The things a "My Profile" holds that a form may ask for (M4 4.1, FR-FRM-005). The values themselves are kept sealed by the app. */
enum class ProfileField {
    FULL_NAME,
    FIRST_NAME,
    LAST_NAME,
    ADDRESS,
    EMAIL,
    PHONE,
    DATE_OF_BIRTH,
    PASSPORT_NUMBER,
    DRIVING_LICENCE_NUMBER,
    NATIONAL_ID_NUMBER,
    TAX_ID_NUMBER,
    POSTCODE,
    IBAN,
}

/**
 * What a form field says about itself, from three places in order of weight: its name (`/T`), its tooltip (`/TU`) and the text printed
 * just beside it on the page. Any of them may be blank.
 */
data class FieldHint(val name: String = "", val tooltip: String = "", val label: String = "")

/** One suggestion for a field: the profile entry, and how strongly the field's own words point at it. Higher is stronger. */
data class ProfileSuggestion(val field: ProfileField, val score: Int)

/**
 * Matches a form field to the "My Profile" entries it probably asks for (M4 4.1, FR-FRM-005). The matching is on words, not on the
 * whole text: `Applicant's full name` and `FullName` both give the name, and `Email address` gives the email, but `IP address` does not
 * give the postal address. Suggestions are offered for the person to tap; nothing is filled without a tap.
 */
object ProfileMatching {
    /** The weight of a match in the name, in the tooltip and in the nearby label. A name is the form's own word for the field. */
    const val NAME_WEIGHT: Int = 3
    const val TOOLTIP_WEIGHT: Int = 2
    const val LABEL_WEIGHT: Int = 1

    /** The suggestions for a field, strongest first; a field with no match gets none. Each profile entry appears at most once. */
    fun suggest(hint: FieldHint): List<ProfileSuggestion> {
        val scores = HashMap<ProfileField, Int>()
        for ((text, weight) in listOf(hint.name to NAME_WEIGHT, hint.tooltip to TOOLTIP_WEIGHT, hint.label to LABEL_WEIGHT)) {
            if (text.isBlank()) continue
            for (field in matchesOf(text)) {
                scores[field] = maxOf(scores[field] ?: 0, weight)
            }
        }
        return scores.entries
            .map { ProfileSuggestion(it.key, it.value) }
            .sortedWith(compareByDescending<ProfileSuggestion> { it.score }.thenBy { it.field.ordinal })
    }

    /** The profile entries one piece of text points at, by its words. */
    fun matchesOf(text: String): Set<ProfileField> {
        val words = words(text)
        if (words.isEmpty()) return emptySet()
        // A field about someone else (an employer, an emergency contact, a witness) is not the person's own name, address or number.
        if (words.any { it in SOMEONE_ELSE }) return emptySet()
        val joined = words.joinToString("")
        val found = LinkedHashSet<ProfileField>()
        if (isFullName(words, joined)) found += ProfileField.FULL_NAME
        if (isFirstName(words, joined)) found += ProfileField.FIRST_NAME
        if (isLastName(words, joined)) found += ProfileField.LAST_NAME
        if (isAddress(words, joined)) found += ProfileField.ADDRESS
        if (isEmail(words, joined)) found += ProfileField.EMAIL
        if (isPhone(words, joined)) found += ProfileField.PHONE
        if (isBirth(words, joined)) found += ProfileField.DATE_OF_BIRTH
        if (isPassport(words)) found += ProfileField.PASSPORT_NUMBER
        if (isLicence(words)) found += ProfileField.DRIVING_LICENCE_NUMBER
        if (isNationalId(words, joined)) found += ProfileField.NATIONAL_ID_NUMBER
        if (isTaxId(words, joined)) found += ProfileField.TAX_ID_NUMBER
        if (isPostcode(words, joined)) found += ProfileField.POSTCODE
        if (isIban(words, joined)) found += ProfileField.IBAN
        return found
    }

    /**
     * The lowercase words of [text]: runs of letters and digits, with a lowercase-to-uppercase change starting a new word, so
     * `DateOfBirth` is date, of, birth and `e-mail` is e, mail.
     */
    fun words(text: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        for ((index, c) in text.withIndex()) {
            if (!c.isLetterOrDigit()) {
                flush(current, out)
                continue
            }
            val camelBreak = c.isUpperCase() && index > 0 && text[index - 1].isLowerCase()
            if (camelBreak) flush(current, out)
            current.append(c)
        }
        flush(current, out)
        return out
    }

    private fun flush(current: StringBuilder, out: MutableList<String>) {
        if (current.isNotEmpty()) {
            out += current.toString().lowercase()
            current.clear()
        }
    }

    private val NOT_A_PERSON_NAME = setOf(
        "first", "last", "middle", "given", "family", "maiden", "surname", "company", "business", "user", "login", "file",
        "nick", "domain", "account", "bank", "father", "mother", "spouse", "guardian", "employer", "pet", "project",
        "document", "form", "sign", "signature", "organisation", "organization", "org", "previous", "other", "parent",
        "child", "street", "town", "city", "country", "beneficiary", "agent", "witness",
    )

    /**
     * The words of a field about another person, a business or a place the person does not live: a suggestion from the profile for it
     * would be the wrong value. Bank is not here, since a bank account number is the person's own (IBAN).
     */
    private val SOMEONE_ELSE = setOf(
        "emergency", "reference", "referee", "nominee", "guarantor", "employer", "company", "business", "organisation", "organization",
        "school", "witness", "spouse", "partner", "parent", "father", "mother", "child", "guardian", "dependant", "dependent",
        "beneficiary", "agent", "landlord", "tenant", "doctor", "physician", "previous", "former", "next", "kin", "work", "office",
        "trustee", "executor", "attorney", "proxy", "lawyer",
    )

    private fun isFullName(words: List<String>, joined: String): Boolean {
        if (joined in setOf("fullname", "yourname", "applicantname", "nameofapplicant", "personname", "name")) return true
        if ("name" !in words) return false
        return words.none { it in NOT_A_PERSON_NAME } && words.none { it == "first" || it == "last" }
    }

    private fun isFirstName(words: List<String>, joined: String): Boolean {
        if (joined in setOf("firstname", "givenname", "forename", "firstnames")) return true
        return "name" in words && ("first" in words || "given" in words) && "last" !in words
    }

    private fun isLastName(words: List<String>, joined: String): Boolean {
        if (joined in setOf("lastname", "surname", "familyname")) return true
        return "name" in words && ("last" in words || "surname" in words || "family" in words) && "first" !in words
    }

    private fun isAddress(words: List<String>, joined: String): Boolean {
        if (joined in setOf("address", "postaladdress", "homeaddress", "residentialaddress", "streetaddress")) return true
        val places = "address" in words || "street" in words || "residence" in words || "addr" in words
        // "E-mail address" splits into e, mail, address: its joined words still say email, so it is not a postal address.
        return places && !joined.contains("email") &&
            words.none { it in setOf("email", "ip", "mac", "web", "url", "website", "memo", "bank", "account") }
    }

    private fun isEmail(words: List<String>, joined: String): Boolean {
        if (joined == "email" || joined == "emailaddress" || joined == "emailid") return true
        // A "Mail address" is the postal address; "E-mail" (mail as a word of its own) is the email address.
        return "email" in words || joined.contains("email") ||
            ("mail" in words && "mailing" !in words && "address" !in words)
    }

    private fun isPhone(words: List<String>, joined: String): Boolean {
        if (words.any { it in setOf("phone", "telephone", "tel", "mobile", "cell") } && "fax" !in words) return true
        return joined == "contactnumber" && "fax" !in words
    }

    private fun isBirth(words: List<String>, joined: String): Boolean {
        if (joined in setOf("dob", "dateofbirth", "birthdate", "birthday", "dateborn")) return true
        return "dob" in words || ("birth" in words && "date" in words) || ("born" in words && "date" in words)
    }

    private fun isPassport(words: List<String>): Boolean =
        "passport" in words && words.none { it == "country" || it == "expiry" || it == "issue" }

    private fun isLicence(words: List<String>): Boolean =
        ("licence" in words || "license" in words) && words.none { it == "plate" || it == "expiry" || it == "issue" }

    private fun isNationalId(words: List<String>, joined: String): Boolean {
        if (joined in setOf("nationalid", "nationalidnumber", "nric", "nin")) return true
        return "nric" in words || "nin" in words || ("national" in words && "id" in words)
    }

    private fun isTaxId(words: List<String>, joined: String): Boolean {
        if (joined in setOf("taxid", "taxnumber", "taxidnumber", "ssn", "socialsecuritynumber", "socialsecurity")) return true
        return "ssn" in words || "tin" in words || "ein" in words || ("tax" in words && ("id" in words || "number" in words))
    }

    private fun isPostcode(words: List<String>, joined: String): Boolean {
        if (joined in setOf("postcode", "postalcode", "zipcode", "zip", "pincode", "postzip")) return true
        return "postcode" in words || "zip" in words || ("postal" in words && "code" in words) || ("pin" in words && "code" in words)
    }

    private fun isIban(words: List<String>, joined: String): Boolean {
        if (joined in setOf("iban", "ibannumber", "bankaccountnumber")) return true
        return "iban" in words
    }
}
