# The eval lane

> **This file lives in `docs/` rather than in `eval/` on purpose.** `eval/` is gitignored (D8) — it holds the
> corpora and nothing else — and a README inside an ignored directory cannot be committed. So the rule is
> simple to state: **everything under `eval/` is a corpus, and everything about the eval lane is here.**

The corpora this repository measures its engines against, and how to run those measurements.

**The corpora are not in git** (M1 decision D8). They are large — thousands of photographs — and several
carry per-item licences that this repository has no right to redistribute. What *is* committed is the
**manifest**: the file list, each item's SHA-256, and its licence. That is what makes a fetched corpus
verifiable rather than merely present.

## Where things live

| Path | In git? | What it is |
|---|---|---|
| `eval/` | **No** (`/eval/` in `.gitignore`) | The corpora themselves, and nothing else |
| `tools/eval/manifest/*.json` | Yes | One manifest per corpus |
| `tools/eval/` | Yes | The harness: loader, `Runner` seam, report writers |
| `tools/eval/build/eval/` | No | The reports a run produces |
| `docs/eval.md` | Yes | This file |

## Running

```bash
./gradlew :tools:eval:runEval     # verify the corpora, then measure
./gradlew :tools:eval:fetch       # where each corpus comes from
```

`fetch` does **not** download. It prints where each corpus lives and exits non-zero while any is missing,
because this repository fetches nothing at build time and because a `fetch` that silently did nothing would
let an eval run against an empty corpus and report a perfect score on nothing. A gate that inspects nothing
has already cost this project six times; an eval over nothing would be the seventh.

`runEval` verifies every item against its manifest hash **before** any runner sees it, and writes nothing if
a corpus is incomplete or modified. A report produced against an unverified corpus is a number with no
provenance — and a corpus that changed under us would make every previously reported number meaningless while
looking exactly like an engine regression.

## Why there are no runners registered yet

A `Runner` needs an engine; the engines arrive in Phases 1.3–1.9 (ONNX Runtime for the detector and
orientation, PP-OCR for recognition). What exists today is the harness around them.

This is deliberate rather than incomplete. A runner that returned a fixed number would make `runEval` emit a
report of `0.0`, and **a report of zero reads as a measurement.** An empty registry is honest; a placeholder
runner is not.

## Adding a runner

1. Implement `Runner` in `tools/eval` — `name`, and `run(image, item)` returning named scalars.
2. Register it in `Main.kt`'s list, which is currently empty.
3. Add the corpus it measures against to `manifest/`, with a hash and a licence for every item.

The harness never decides pass or fail. A threshold is a product decision that moves with the phase, and
baking one in here would make every eval a hard-coded opinion. What it does is make a number reproducible
and comparable, which is the part worth automating.

## The manifest format

```json
{
  "name": "capture-detection",
  "licence": "CC-BY-4.0",
  "source": "https://example.invalid/corpora",
  "items": [
    {
      "path": "pages/one.jpg",
      "sha256": "…64 hex characters…",
      "licence": "CC-BY-4.0",
      "expectations": { "corners": "0,0;1,0;1,1;0,1" }
    }
  ]
}
```

- **`path` uses `/` separators** so a manifest is portable between Windows and Linux.
- **`licence` is per item**, because several public datasets mix sources and one licence for the whole
  corpus would be a claim the corpus does not support.
- **`expectations` is free-form**, so a detector's corpus can record a quad and an OCR corpus can record
  text without the harness knowing about either.
- **Unknown keys are an error.** A manifest is the record of what a number was measured against; a parser
  that silently ignored a field would let a report be published whose provenance nobody can reconstruct.
