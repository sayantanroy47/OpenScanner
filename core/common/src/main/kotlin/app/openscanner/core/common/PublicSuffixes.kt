// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import java.io.InputStream
import java.net.IDN
import java.util.Locale

/**
 * Which part of a host name a site owns (A5b-026, A7c-022): the registrable domain, and whether a name ends in a real public suffix.
 *
 * The answer comes from the Public Suffix List (publicsuffix.org, MPL 2.0), which the app carries as the Java resource [RESOURCE_PATH].
 * If that resource cannot be read, the answers come from a small hand-written stand-in ([Fallback]): the common second-level labels
 * under a country code and the common shared-hosting suffixes. Callers do not see the difference.
 */
object PublicSuffixes {
    /** Where the list is read from, on the class path. */
    const val RESOURCE_PATH: String = "/app/openscanner/core/common/public_suffix_list.dat"

    /** The bundled list, read once; null when it could not be read. */
    private val bundled: PublicSuffixRules? by lazy {
        runCatching { PublicSuffixes::class.java.getResourceAsStream(RESOURCE_PATH)?.use(PublicSuffixRules::read) }.getOrNull()
    }

    /** True when the answers come from the Public Suffix List rather than the stand-in. */
    val isBundled: Boolean get() = bundled != null

    /**
     * The registrable domain of [host]: `example.co.uk` for `shop.example.co.uk`, `someone.github.io` for `a.someone.github.io`. An IP
     * address, a host with a port, and a host that is itself a public suffix are their own answer.
     */
    fun registrableDomain(host: String): String = registrableDomain(host, bundled)

    /**
     * True when [host] ends in a suffix the list knows (`.com`, `.co.uk`, `.github.io`), so a typed `example.com` is a web address and
     * `notes.txt` is not. Without the list, a last label of two or more letters (or an `xn--` name) is taken as one.
     */
    fun hasKnownSuffix(host: String): Boolean = hasKnownSuffix(host, bundled)

    /** [registrableDomain] with the given [rules], or the stand-in when null; for tests. */
    fun registrableDomain(host: String, rules: PublicSuffixRules?): String {
        val clean = host.trim().trimEnd('.').lowercase(Locale.ROOT)
        val labels = clean.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() } || clean.all { it.isDigit() || it == '.' } || ':' in clean) return clean
        val suffixLabels = rules?.suffixLabels(labels) ?: return Fallback.registrableDomain(labels)
        return if (labels.size <= suffixLabels) clean else labels.takeLast(suffixLabels + 1).joinToString(".")
    }

    /** [hasKnownSuffix] with the given [rules], or the stand-in when null; for tests. */
    fun hasKnownSuffix(host: String, rules: PublicSuffixRules?): Boolean {
        val labels = host.trim().trimEnd('.').lowercase(Locale.ROOT).split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() }) return false
        if (rules != null) return rules.matchesExplicitRule(labels)
        val last = labels.last()
        return last.startsWith("xn--") || (last.length >= 2 && last.all { it in 'a'..'z' })
    }

    /** The hand-written stand-in for the list, used when the list cannot be read. */
    private object Fallback {
        /** Second-level labels that sit under a country code, as in `example.co.uk` or `example.com.au`. */
        val SECOND_LEVEL_LABELS = setOf("ac", "co", "com", "edu", "gov", "ltd", "net", "nic", "org", "plc", "sch")

        /** Suffixes that hosting services give to many unrelated sites, each under its own name. */
        val SHARED_HOSTING_SUFFIXES = listOf(
            "github.io", "gitlab.io", "netlify.app", "pages.dev", "vercel.app", "web.app", "firebaseapp.com", "herokuapp.com",
            "blogspot.com", "wordpress.com", "tumblr.com", "substack.com", "appspot.com", "azurewebsites.net", "workers.dev",
            "onrender.com", "glitch.me",
        )

        fun registrableDomain(labels: List<String>): String {
            val host = labels.joinToString(".")
            if (labels.size <= 2) return host
            // A site under a shared hosting suffix is its own site: `someone.github.io` and `other.github.io` are two sites, not one.
            val shared = SHARED_HOSTING_SUFFIXES.firstOrNull { host.endsWith(".$it") }
            if (shared != null) return labels.takeLast(shared.count { it == '.' } + 2).joinToString(".")
            val countrySecondLevel = labels.last().length == 2 && labels[labels.size - 2] in SECOND_LEVEL_LABELS
            return labels.takeLast(if (countrySecondLevel) 3 else 2).joinToString(".")
        }
    }
}

/**
 * The rules of a Public Suffix List file, as publicsuffix.org defines them: plain rules (`co.uk`), wildcard rules (`*.ck`) and
 * exceptions (`!www.ck`). Both the ICANN and the private sections are read, so a shared-hosting suffix is a suffix too.
 */
class PublicSuffixRules private constructor(
    private val plain: Set<String>,
    /** The part after `*.` of each wildcard rule. */
    private val wildcards: Set<String>,
    /** The part after `!` of each exception rule. */
    private val exceptions: Set<String>,
) {
    /**
     * How many labels at the end of [labels] are the public suffix, by the list's algorithm: an exception wins, otherwise the rule
     * with the most labels, otherwise the implicit `*` (the last label).
     */
    fun suffixLabels(labels: List<String>): Int = match(labels) ?: 1

    /** True when some rule of the list, not only the implicit `*`, matches the end of [labels]. */
    fun matchesExplicitRule(labels: List<String>): Boolean = match(labels) != null

    private fun match(hostLabels: List<String>): Int? {
        // The list writes an international suffix in its own script and a browser hands over `xn--` labels: both are compared as ASCII.
        val labels = hostLabels.map(::ascii)
        var best: Int? = null
        for (start in labels.indices) {
            val candidate = labels.subList(start, labels.size).joinToString(".")
            val count = labels.size - start
            // An exception names a host that is not a suffix: the suffix is the rule without its first label.
            if (candidate in exceptions) return count - 1
            val wild = start + 1 < labels.size && labels.subList(start + 1, labels.size).joinToString(".") in wildcards
            if ((candidate in plain || wild) && (best == null || count > best)) best = count
        }
        return best
    }

    companion object {
        /** Reads a list in the publicsuffix.org format: one rule per line, `//` comments, the first word of a line the rule. */
        fun read(input: InputStream): PublicSuffixRules = parse(input.bufferedReader(Charsets.UTF_8).readText())

        fun parse(text: String): PublicSuffixRules {
            val plain = HashSet<String>()
            val wildcards = HashSet<String>()
            val exceptions = HashSet<String>()
            text.lineSequence().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("//")) return@forEach
                val rule = line.substringBefore(' ').substringBefore('\t').lowercase(Locale.ROOT)
                when {
                    rule.startsWith("!") -> exceptions += ascii(rule.drop(1))
                    rule.startsWith("*.") -> wildcards += ascii(rule.drop(2))
                    else -> plain += ascii(rule)
                }
            }
            return PublicSuffixRules(plain, wildcards, exceptions)
        }

        /** [name] in its ASCII form; a name `IDN` cannot convert stays as it is, and simply matches nothing. */
        private fun ascii(name: String): String =
            if (name.all { it.code < 0x80 }) name else runCatching { IDN.toASCII(name, IDN.ALLOW_UNASSIGNED) }.getOrDefault(name)
    }
}
