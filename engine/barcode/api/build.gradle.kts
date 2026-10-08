// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.kotlin.jvm")
}

// Pure Kotlin on purpose: what a barcode *means* (a web address, a Wi-Fi network, a contact) is parsed here, and a
// parser that needs no Android is one a host test can hammer with every malformed payload there is.
