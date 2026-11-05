// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

/**
 * What an organisation has set for this app (FR-INT-004, D13).
 *
 * The person does not set these. An administrator's device-management tool writes them, the platform stores them, and the app reads
 * them through [ManagedConfigSource]. Each property is one key of `res/xml/os_core_enterprise_app_restrictions.xml`, and [Keys] names those keys: they are
 * the contract with every management tool, so they are never renamed.
 *
 * Every default is the least restrictive value. A key that is absent, or whose value cannot be read, leaves the app as it would be
 * on an unmanaged device, with one exception: a destination allowlist whose value has the wrong type allows nothing (see
 * [parseDestinations]).
 *
 * @property allowedDestinations the destination ids the person may use, or null for every destination.
 * @property defaultEmailRecipient the address "email to yourself" uses when the person has not set their own, or null.
 */
data class ManagedConfig(
    val allowedDestinations: Set<String>? = null,
    val disableCloud: Boolean = false,
    val disableAi: Boolean = false,
    val forceAppLock: Boolean = false,
    val forceSecureScreen: Boolean = false,
    val disableWifiTransfer: Boolean = false,
    val defaultEmailRecipient: String? = null,
    val allowAuditExport: Boolean = false,
) {
    /** True when the organisation has set any key to something other than its default. The Settings section appears on this. */
    val isAnySet: Boolean get() = this != NONE

    /** The restriction keys, as `os_core_enterprise_app_restrictions.xml` names them. */
    object Keys {
        const val ALLOWED_DESTINATIONS = "allowed_destinations"
        const val DISABLE_CLOUD = "disable_cloud"
        const val DISABLE_AI = "disable_ai"
        const val FORCE_APP_LOCK = "force_app_lock"
        const val FORCE_SECURE_SCREEN = "force_secure_screen"
        const val DISABLE_WIFI_TRANSFER = "disable_wifi_transfer"
        const val DEFAULT_EMAIL_RECIPIENT = "default_email_recipient"
        const val ALLOW_AUDIT_EXPORT = "allow_audit_export"
    }

    companion object {
        /** No restriction at all: what a device with no managed configuration gets. */
        val NONE = ManagedConfig()

        /** A pattern that accepts `name@host.tld` and rejects spaces and a second `@`. It is a sanity check, not a validator. */
        private val ADDRESS = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

        /**
         * Reads a configuration from [read], which returns the stored value of a key, or null when the key is absent.
         *
         * It takes a function rather than a `Bundle` so the parsing is plain Kotlin and can be tested on the host. The app passes
         * `bundle::get` (see [ManagedConfigSource]). A value of an unexpected type is treated as absent, except for the destination
         * allowlist (see [parseDestinations]).
         */
        fun parse(read: (String) -> Any?): ManagedConfig = ManagedConfig(
            allowedDestinations = parseDestinations(read(Keys.ALLOWED_DESTINATIONS)),
            disableCloud = parseFlag(read(Keys.DISABLE_CLOUD)),
            disableAi = parseFlag(read(Keys.DISABLE_AI)),
            forceAppLock = parseFlag(read(Keys.FORCE_APP_LOCK)),
            forceSecureScreen = parseFlag(read(Keys.FORCE_SECURE_SCREEN)),
            disableWifiTransfer = parseFlag(read(Keys.DISABLE_WIFI_TRANSFER)),
            defaultEmailRecipient = parseAddress(read(Keys.DEFAULT_EMAIL_RECIPIENT)),
            allowAuditExport = parseFlag(read(Keys.ALLOW_AUDIT_EXPORT)),
        )

        /**
         * A switch: a `Boolean`, or the text `true` or `false` in any case, as some management tools write it. Anything else is false,
         * which is the unrestricted value.
         */
        internal fun parseFlag(value: Any?): Boolean = when (value) {
            is Boolean -> value
            is String -> value.trim().equals("true", ignoreCase = true)
            else -> false
        }

        /**
         * The destination allowlist.
         *
         * - Absent, or an empty array or collection (the platform stores a multi-select with nothing ticked as absent): null, meaning
         *   every destination. An administrator who wants nothing to leave the device sets [Keys.DISABLE_CLOUD] instead.
         * - A string array, a collection, or a comma-separated string: those ids, trimmed, with blanks dropped.
         * - A value that holds no id, such as a blank string or a list of blanks, or any other type: an empty set, so the list allows
         *   nothing. A value this code cannot read must not widen what the organisation allowed, and an allowlist is the one
         *   restriction where "unreadable" has to mean "refuse". Only a multi-select with nothing ticked is "absent".
         */
        internal fun parseDestinations(value: Any?): Set<String>? {
            if (value == null) return null
            val (raw, nothingTicked) = when (value) {
                is Array<*> -> value.filterIsInstance<String>() to value.isEmpty()
                is Collection<*> -> value.filterIsInstance<String>() to value.isEmpty()
                is String -> value.split(',') to false
                else -> return emptySet()
            }
            val ids = raw.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            return when {
                ids.isNotEmpty() -> ids
                nothingTicked -> null
                else -> emptySet()
            }
        }

        /** A default recipient: an address that looks like one, trimmed. Anything else is absent, because a bad address is not a restriction. */
        internal fun parseAddress(value: Any?): String? {
            val text = (value as? String)?.trim() ?: return null
            return text.takeIf { ADDRESS.matches(it) }
        }

        /**
         * Reads a configuration kept by [toStored]. Unlike [parse], a stored value is already typed, so a missing or mistyped value
         * takes the unrestricted default. An allowlist kept as an empty set stays empty: it allows nothing.
         */
        internal fun fromStored(read: (String) -> Any?): ManagedConfig = ManagedConfig(
            allowedDestinations = (read(Keys.ALLOWED_DESTINATIONS) as? Set<*>)?.filterIsInstance<String>()?.toSet(),
            disableCloud = parseFlag(read(Keys.DISABLE_CLOUD)),
            disableAi = parseFlag(read(Keys.DISABLE_AI)),
            forceAppLock = parseFlag(read(Keys.FORCE_APP_LOCK)),
            forceSecureScreen = parseFlag(read(Keys.FORCE_SECURE_SCREEN)),
            disableWifiTransfer = parseFlag(read(Keys.DISABLE_WIFI_TRANSFER)),
            defaultEmailRecipient = read(Keys.DEFAULT_EMAIL_RECIPIENT) as? String,
            allowAuditExport = parseFlag(read(Keys.ALLOW_AUDIT_EXPORT)),
        )
    }

    /**
     * The configuration as typed values, for the copy [ManagedConfigSource] keeps on the device (A11c-023). The values are a Boolean,
     * a String or a Set of ids, which is what [fromStored] reads back. An absent property stays absent, so null is kept as null.
     */
    internal fun toStored(): Map<String, Any> = buildMap {
        allowedDestinations?.let { put(Keys.ALLOWED_DESTINATIONS, it) }
        put(Keys.DISABLE_CLOUD, disableCloud)
        put(Keys.DISABLE_AI, disableAi)
        put(Keys.FORCE_APP_LOCK, forceAppLock)
        put(Keys.FORCE_SECURE_SCREEN, forceSecureScreen)
        put(Keys.DISABLE_WIFI_TRANSFER, disableWifiTransfer)
        defaultEmailRecipient?.let { put(Keys.DEFAULT_EMAIL_RECIPIENT, it) }
        put(Keys.ALLOW_AUDIT_EXPORT, allowAuditExport)
    }
}
