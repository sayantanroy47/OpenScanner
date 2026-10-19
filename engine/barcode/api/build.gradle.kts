// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.kotlin.jvm")
}

dependencies {
    // Drawing a code the app read (FR-LIB-016): the zxing core writers, which are pure Java and Apache-2.0. The zxing-cpp engine
    // reads codes and does not write them, so the writer lives here, beside the parser, and not in the native module.
    implementation(libs.zxing.core)
}

// Pure Kotlin on purpose: what a barcode *means* (a web address, a Wi-Fi network, a contact) is parsed here, and a
// parser that needs no Android is one a host test can hammer with every malformed payload there is.
