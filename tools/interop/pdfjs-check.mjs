// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Reads the export corpus with pdf.js, a PDF reader that is not ours (M1 plan 1.11-13), and checks what the files promise:
//
//   - the page count and every page's size match the manifest;
//   - every word the manifest lists comes out of pdf.js's text extraction, in any script;
//   - where pdf.js reports the word on its own, its box overlaps the recognised box by at least 0.8 (FR-OCR-004).
//
// usage: node pdfjs-check.mjs <folder with manifest.json and the PDFs>
// Exits 1 when anything is wrong, and prints one line per check.

import { readFile } from "node:fs/promises";
import path from "node:path";
import { getDocument } from "pdfjs-dist/legacy/build/pdf.mjs";

const folder = process.argv[2];
if (!folder) {
  console.error("usage: node pdfjs-check.mjs <folder>");
  process.exit(2);
}

const MIN_IOU = 0.8;
const manifest = JSON.parse(await readFile(path.join(folder, "manifest.json"), "utf8"));
let failures = 0;

function fail(message) {
  failures++;
  console.log(`FAIL ${message}`);
}

function iou(a, b) {
  const w = Math.min(a[2], b[2]) - Math.max(a[0], b[0]);
  const h = Math.min(a[3], b[3]) - Math.max(a[1], b[1]);
  if (w <= 0 || h <= 0) return 0;
  const inter = w * h;
  return inter / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter);
}

// Right-to-left text comes out of pdf.js in visual order for some readers and logical for others; the words are compared
// as sets of characters when they are not found verbatim.
const sorted = (s) => [...s].sort().join("");

for (const entry of manifest.files) {
  const bytes = new Uint8Array(await readFile(path.join(folder, entry.file)));
  const task = getDocument({ data: bytes, useSystemFonts: false, verbosity: 0 });
  const doc = await task.promise;
  if (doc.numPages !== entry.pages.length) {
    fail(`${entry.file}: ${doc.numPages} pages, expected ${entry.pages.length}`);
    continue;
  }
  for (let p = 0; p < entry.pages.length; p++) {
    const expected = entry.pages[p];
    const page = await doc.getPage(p + 1);
    const view = page.view;
    const widthPt = view[2] - view[0];
    const heightPt = view[3] - view[1];
    if (Math.abs(widthPt - expected.widthPt) > 0.5 || Math.abs(heightPt - expected.heightPt) > 0.5) {
      fail(`${entry.file} p${p + 1}: size ${widthPt}x${heightPt}, expected ${expected.widthPt}x${expected.heightPt}`);
    }
    const content = await page.getTextContent({ disableCombineTextItems: true });
    const items = content.items.filter((item) => item.str && item.str.trim());
    const joined = items.map((item) => item.str).join(" ");
    for (const word of expected.words) {
      const direct = items.find((item) => item.str === word.text);
      const reversed = items.find((item) => sorted(item.str) === sorted(word.text) && item.str.length === word.text.length);
      const found = direct ?? reversed;
      if (!found) {
        if (!joined.includes(word.text)) fail(`${entry.file} p${p + 1}: "${word.text}" was not extracted`);
        continue;
      }
      // pdf.js reports the baseline origin and the run's width and height, in points from the bottom-left.
      const [, , , , x, y] = found.transform;
      const box = [
        x / expected.widthPt,
        1 - (y + found.height) / expected.heightPt,
        (x + found.width) / expected.widthPt,
        1 - y / expected.heightPt,
      ];
      const overlap = iou(box, word.box);
      if (overlap < MIN_IOU) {
        fail(`${entry.file} p${p + 1}: "${word.text}" at [${box.map((v) => v.toFixed(3))}] is IoU ${overlap.toFixed(2)} of ${word.box}`);
      }
    }
    console.log(`ok   ${entry.file} p${p + 1}: ${expected.words.length} words`);
  }
  await task.destroy();
}

console.log(failures === 0 ? "pdf.js: every check passed" : `pdf.js: ${failures} check(s) failed`);
process.exit(failures === 0 ? 0 : 1);
