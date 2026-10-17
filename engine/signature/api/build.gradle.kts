// SPDX-License-Identifier: AGPL-3.0-or-later
// The signature engine (M3 3.4, FR-SIG-001 and FR-SIG-003): pure Kotlin, so every algorithm runs on the host. Background removal,
// stroke rendering, ruled-line detection and placement geometry are all arithmetic over pixels and points.
plugins {
    id("openscanner.kotlin.jvm")
}
