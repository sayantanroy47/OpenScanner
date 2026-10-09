// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.kotlin.jvm")
}

// Pure Kotlin on purpose (M1 1.22-03): the writers are plain arithmetic over strings and a ZIP, so a host test can open the
// bytes they make, and milestone M5's Office exports reuse them without an Android dependency.
