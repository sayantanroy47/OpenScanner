# Redesign board: shared brief for every area agent

You are one of eight design agents. Each owns one area of the OpenScanner redesign and produces two files. The
owner will open one board with every area, mark each option Yes, Maybe or No, and the build then follows the picks.
The owner asked to be impressed. Treat this as an award-level design studio pitch: specific, opinionated, real.

## The product

OpenScanner: an Android document scanner and PDF suite, privacy-first (nothing leaves the phone unless the person
shares it), Jetpack Compose, Material 3 underneath a custom design system. Repo root:
`B:\Github Projects\OpenScanner\OpenScanner`. Read these before designing:

- The critique you are answering: `.impeccable\critique\2026-10-19T22-48-17Z__openscanner-app-shell-openscannershell-kt-61a75625.md`
- The design direction and its signature details: `docs\design\README.md` ("Quiet glass": glass only on things that
  float; documents are the hero; one saffron accent per screen; Mona Sans, wide cut for titles; Fold line icons with
  one saffron detail when active; paper texture; the Scan orb).
- The owner's earlier picks live in `docs\design\README.md` "Signature details". Keep them unless your option says
  why it changes one.
- The code of your area (paths in your task). Use real strings from `strings.xml` where the screen keeps them.

## What the owner decided (do not re-ask)

- Deliverable: this board plus a written plan. Two or three options per area, ordered safe to bold
  (`data-tier="refine"`, `"bold"`, `"wild"`). Every area has at least one Refine and one Bold option.
- Features: merge and hide, cut nothing. Every capability stays reachable; duplicates merge; expert controls move
  behind "Advanced".
- Navigation: open to anything (the glass dock may change, gain a slot, or be rethought).
- Identity: carry Quiet glass through every screen, not only the scanning core.
- Scope now: plan and mockups only. No Kotlin changes. Do not run Gradle, the emulator or adb.

## Your two outputs

1. `docs\design\explorations\2026-10-redesign\sections\NN-area.html`: one `<section>` fragment (no `<html>`, `<head>`,
   `<body>`, no `<script>`). Structure, exactly:

```html
<section class="sec" id="s-AREA" data-area="Short area name">
  <style>/* optional, every selector starts with #s-AREA */</style>
  <header class="sechead"><h2>Area title</h2><p>One or two sentences: the problem in the owner's words.</p></header>
  <div class="today"> one to three <img src="today/NAME.jpg" alt="..."> in .shots, then <h4>Today</h4><ul> evidence </ul></div>
  <!-- optional: a .prose block, an IA .map, or a .tbl when the area needs one -->
  <div class="opts wide">   <!-- .wide when a stage holds two phones; plain .opts for one phone -->
    <article class="opt" data-id="X1" data-tier="refine"> .stage (phones) + .body (row1, h3, pitch, mklist, delta) </article>
    ...
  </div>
</section>
```

2. `docs\design\explorations\2026-10-redesign\plan\NN-area.md`: the written plan for your area:
   problem and evidence; each option (ID, name, what changes screen by screen, Compose components and routes touched
   with file paths, strings added/renamed, effort S/M/L, risks); your recommendation and why; what to build first;
   open questions for the owner (at most three).

## The kit (use it, do not restyle it)

Read `kit.css`, `kit.js` and the worked example `sections\00-kit-reference.html` first. Everything inside a phone uses
kit classes: `.phone > .scr`, `.sb`, `.body-s`, `.topbar`, `.ib`, `.t-hero/.t-h1/.t-h2/.t-grp/.t-meta/.t-eye`,
`.search`, `.chips/.chip(.on)`, `.btn(.pri/.txt/.danger/.sm/.block)`, `.rows/.row`, `.sw(.on)`, `.seg`, `.tile`,
`.grid2/.grid3`, `.docgrid/.doccell`, `.stack[data-k][data-n][data-count]`, `.sh[data-k]` (kinds: invoice, receipt,
id, book, letter, form, photo, blank), `.dockwrap/.dock(.four)/.slot/.orb`, `.gbar/.gtool`, `.cbar`, `.scrim`,
`.bsheet`, `.snack`, `.dialog`, `.prog`, `.skel`, camera parts (`.scr.cam`, `.vf`, `.camchip`, `.camib`, `.shutter`,
`.modes`, `.quad`), annotation markers `.mk` with a matching `.mklist`. Icons: `<i data-i="NAME"></i>` (add class
`on` for the saffron detail); the names are the keys of `I` in `kit.js`. If you need an icon that is missing, draw it
inline as an `<svg>` in the same style (24 grid, stroke 1.75, round caps) rather than editing `kit.js`.

Rules inside the phone:
- One saffron accent per screen (the orb or one primary button), as the app's own rule says.
- Screen text at real sizes: nothing under 10px; tap targets at least 40px (= 48dp at this scale).
- Real content: realistic document names (Invoice March, Tenancy letter, Lidl receipt, Passport, Rental application
  form, Tax 2026 folder), real counts, real dates in October 2026. No lorem ipsum.
- Show the moment that sells the option: a sheet half open, a snackbar after the action, the list mid-scroll with the
  collapsed bar. One `.mk` marker per thing you explain, two to five per option.
- Scoped CSS only for layout (positions, sizes, a grid). No new colours: use the tokens. No `position:fixed`.
  No external assets. No JavaScript.
- Camera screens stay dark in both themes (`.scr.cam`).

## Copy

Write like the app already does at its best: plain, calm, specific, active voice. A control names its action
("Delete forever", "Share PDF"); a confirm names the consequence. No jargon on primary surfaces (PDF/A, OCR, DPI,
hOCR, MRZ live behind "Advanced" or get a plain label). Section and option copy on the board: short sentences, no
em-dash asides, no "not X but Y", no marketing filler, no emoji. British/US: the app mostly writes "colour",
"recognised"; keep that.

## Check your work, once

`sh shot.sh NN` (from the 2026-10-redesign folder) builds `preview-NN.html` and writes `shots/NN-dark-small.png` and
`shots/NN-light-small.png`. Pass a page height as a second argument if your section is taller than 5200px
(`sh shot.sh 03 7000`). Look at both once, fix what is broken (overflow, clipped text, overlaps, unreadable
contrast, a phone that looks unlike the app), look once more at most, then stop. Do not touch other agents' files,
`kit.css`, `kit.js`, `board.src.html` or `build.py`. If the kit truly lacks something, say so in your final reply.

## Final reply

Under 200 words: your option IDs and names with one line each, your recommendation, anything in the kit you needed
but could not get, and anything you noticed that belongs to another area.
