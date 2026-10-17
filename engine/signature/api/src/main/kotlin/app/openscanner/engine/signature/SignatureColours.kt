// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

/**
 * The inks a placed signature or stamp can be set in (M3 3.4, FR-SIG-003: colour). Each is 0xRRGGBB, the same form the engine uses
 * everywhere. The choice is data, so the screen can show a swatch for each and the PDF writer can recolour a picture to it.
 */
object SignatureColours {
    /** The default blue-black of a pen on paper, the colour a drawn signature is made in. */
    const val NAVY: Int = 0x1B2A4A

    const val BLUE: Int = 0x1F4FBF
    const val BLACK: Int = 0x000000
    const val RED: Int = 0xB3261E

    /** The choices in the order the screen shows them. */
    val ALL: List<Int> = listOf(NAVY, BLUE, BLACK, RED)
}
