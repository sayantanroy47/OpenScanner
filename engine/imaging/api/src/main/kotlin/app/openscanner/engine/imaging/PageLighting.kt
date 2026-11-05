// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

/**
 * A page's lighting, as a model sees it (SH1, docs/models.md `shadow_light_v1`).
 *
 * The colour looks lift the page by it before they whiten, so a hand's, a phone's or a book's shadow goes (down to a
 * quarter of the light), while a dark printed design, which is ink and not lighting, keeps its tone. The page reaches the model squashed to [size] x
 * [size]: each cell the mean of the pixels it covers, as three planes R, G, B of 0-1 floats.
 */
interface PageLighting {
    /** The side of the square the page is squashed to. */
    val size: Int

    /**
     * The lighting of the squashed page [input]: the same three planes, 1 where the paper is best lit and lower where less light
     * falls. Null when the page has no shadow to remove or the model cannot run: the look's classic lighting pass then works
     * alone, exactly as it did before the model.
     */
    fun lightingOf(input: FloatArray): FloatArray?
}
