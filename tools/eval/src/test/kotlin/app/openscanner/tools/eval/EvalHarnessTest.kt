// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.tools.eval

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The eval harness (M1 plan 1.1-22, decisions D7 and D8).
 *
 * The harness has no runners yet — an engine arrives in Phase 1.3 — so what is worth testing is everything
 * that decides whether a *later* number can be trusted: that a manifest round-trips, that a corpus is
 * verified against its hashes, that a modified corpus is caught rather than silently averaged in, and that
 * an empty corpus is reported as measuring nothing rather than as a pass.
 *
 * That last one is not hypothetical. Six gates in this project have already been found green while checking
 * nothing, and an eval over an empty corpus is the same failure with a number attached.
 */
class EvalHarnessTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun corpus(vararg items: CorpusItem): Corpus =
        Corpus(name = "test-corpus", licence = "CC0-1.0", source = "file:///dev/null", items = items.toList())

    private fun writeFile(name: String, content: String): File =
        temp.newFile(name).apply { writeText(content) }

    private fun itemFor(file: File, expectations: Map<String, String> = emptyMap()): CorpusItem =
        CorpusItem(
            path = file.name,
            sha256 = file.sha256(),
            licence = "CC0-1.0",
            expectations = expectations,
        )

    @Test
    fun `a manifest round-trips through its own JSON`() {
        val manifest = writeFile(
            "corpus.json",
            """
            {
              "name": "capture-detection",
              "licence": "CC-BY-4.0",
              "source": "https://example.invalid/corpora",
              "items": [
                {
                  "path": "pages/one.jpg",
                  "sha256": "abc123",
                  "licence": "CC-BY-4.0",
                  "expectations": { "corners": "0,0;1,0;1,1;0,1" }
                }
              ]
            }
            """.trimIndent(),
        )

        val corpus = Corpus.load(manifest)

        assertEquals("capture-detection", corpus.name)
        assertEquals(1, corpus.items.size)
        assertEquals(
            "0,0;1,0;1,1;0,1",
            corpus.items.first().expectations["corners"],
            "expectations are free-form so a detector and an OCR engine can both use this manifest shape",
        )
    }

    @Test
    fun `an unknown manifest key is an error, not a silence`() {
        // A lenient parser would load the corpus and ignore the field, and the eval would report a number
        // whose provenance nobody can reconstruct — so the manifest changing shape has to be a message.
        val manifest = writeFile(
            "corpus.json",
            """
            {
              "name": "c",
              "licence": "CC0-1.0",
              "source": "x",
              "items": [],
              "provenanceNote": "added by a later version of the tool"
            }
            """.trimIndent(),
        )

        val failure = assertFailsWith<IllegalArgumentException> { Corpus.load(manifest) }
        assertTrue(
            failure.message!!.contains(manifest.path),
            "the message must name the file; 'Unexpected JSON token' alone is not a lead",
        )
    }

    @Test
    fun `a complete corpus verifies`() {
        val file = writeFile("page.jpg", "not really a jpeg")
        val problems = corpus(itemFor(file)).verify(temp.root)

        assertTrue(problems.isEmpty(), "expected no problems, found $problems")
    }

    @Test
    fun `a modified corpus is caught`() {
        // This is the check that makes an eval reproducible. Without it, a corpus that changed under us
        // would make every previously reported number meaningless while looking exactly like an engine
        // regression — the most expensive kind of wrong answer an eval can give.
        val file = writeFile("page.jpg", "original")
        val entry = itemFor(file)
        file.writeText("changed after the manifest was written")

        val problems = corpus(entry).verify(temp.root)

        assertEquals(1, problems.size)
        assertTrue(problems.first().reason.contains("sha256 differs"), problems.first().reason)
    }

    @Test
    fun `every problem is reported, not only the first`() {
        // A developer who has just fetched a corpus wants to know whether one file failed or twenty;
        // stopping at the first turns one round of fixing into twenty.
        val present = writeFile("present.jpg", "here")
        val problems = corpus(
            itemFor(present),
            CorpusItem(path = "missing-one.jpg", sha256 = "0".repeat(64), licence = "CC0-1.0"),
            CorpusItem(path = "missing-two.jpg", sha256 = "1".repeat(64), licence = "CC0-1.0"),
        ).verify(temp.root)

        assertEquals(2, problems.size, "both missing items should be listed: $problems")
    }

    @Test
    fun `an empty corpus verifies but reports nothing`() {
        // Both halves matter. `verify` over no items is vacuously clean — an empty list of problems — which
        // is why the harness reports the item count separately and why `Main` fails on a zero-item manifest.
        val problems = corpus().verify(temp.root)

        assertTrue(problems.isEmpty())
        assertEquals(0, corpus().items.size)
    }

    @Test
    fun `the markdown report states the licence and the corpus`() {
        // A number derived from a dataset inherits that dataset's terms, so a report that omits the licence
        // is a number nobody can publish.
        val report = EvalReport(
            corpus = "capture-detection",
            corpusLicence = "CC-BY-4.0",
            runner = "detector-iou",
            engineVersions = mapOf("onnxruntime" to "1.20.0"),
            items = listOf(ItemResult("a.jpg", mapOf("iou" to 0.91))),
        )

        val markdown = report.toMarkdown()

        assertTrue(markdown.contains("CC-BY-4.0"), "the licence must appear in the report")
        assertTrue(markdown.contains("capture-detection"))
        assertTrue(markdown.contains("onnxruntime"), "an eval without engine versions is not reproducible")
        assertTrue(markdown.contains("0.9100"), "the metric should be printed to four places")
    }

    @Test
    fun `a report with no metrics says so rather than printing zeros`() {
        // A zero and an absence look identical in a table, and only one of them means the engine measured
        // badly. Saying "no metrics were produced" is the honest form.
        val report = EvalReport(
            corpus = "c",
            corpusLicence = "CC0-1.0",
            runner = "r",
            items = listOf(ItemResult("a.jpg", emptyMap(), failure = "the engine threw")),
        )

        val markdown = report.toMarkdown()

        assertTrue(markdown.contains("No metrics were produced"), markdown)
        assertTrue(markdown.contains("the engine threw"), "a failure is reported rather than hidden")
        assertEquals(1, report.failures)
        assertTrue(report.means.isEmpty())
    }

    @Test
    fun `means average only the items that produced a metric`() {
        // A failed item must not be averaged in as a zero, which would make a broken runner look like a
        // worse-but-working one.
        val report = EvalReport(
            corpus = "c",
            corpusLicence = "CC0-1.0",
            runner = "r",
            items = listOf(
                ItemResult("a.jpg", mapOf("iou" to 1.0)),
                ItemResult("b.jpg", mapOf("iou" to 0.0)),
                ItemResult("c.jpg", emptyMap(), failure = "threw"),
            ),
        )

        assertEquals(0.5, report.means.getValue("iou"))
        assertEquals(1, report.failures)
    }

    @Test
    fun `both report forms are written and the json is diffable`() {
        val report = EvalReport(
            corpus = "c",
            corpusLicence = "CC0-1.0",
            runner = "r",
            items = listOf(ItemResult("a.jpg", mapOf("iou" to 0.5))),
        )

        val written = report.write(temp.root)

        assertEquals(2, written.size, "a JSON form for a machine and a Markdown form for a reviewer")
        assertTrue(written.all { it.isFile })
        val json = written.first { it.extension == "json" }.readText()
        assertTrue(
            json.lines().size > 3,
            "the JSON is pretty-printed on purpose: a report is reviewed as a diff, and one long line makes " +
                "the diff unreadable, which is how a number changes without anybody noticing",
        )
    }
}
