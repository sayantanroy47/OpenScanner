#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""The PDF interop lane (M1 plan 1.11-13).

The device test `InteropCorpusTest` writes the export corpus with the real writer. This pulls it from the emulator or phone and
gives it to readers that are not ours:

  - pdf.js (always; `npm install` runs once, in this folder) - page sizes, text in every script, word boxes (IoU >= 0.8);
  - `qpdf --check` and `mutool clean` / `mutool draw` - when they are on the PATH, and reported as skipped when they are not.

usage: python tools/interop/run.py [--skip-device]   (--skip-device re-checks the files already pulled)
Exit status is 0 only when every reader that ran was satisfied.
"""
import argparse
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
CORPUS = HERE / "corpus"
DEVICE_FOLDER = "/data/local/tmp/os-interop"


def run(command, **kwargs):
    print("$", " ".join(str(part) for part in command))
    return subprocess.run(command, **kwargs)


def pull():
    gradlew = ROOT / ("gradlew.bat" if sys.platform == "win32" else "gradlew")
    run([str(gradlew), ":engine:pdf:mupdf:connectedDebugAndroidTest",
         "-Pandroid.testInstrumentationRunnerArguments.class=app.openscanner.engine.pdf.mupdf.InteropCorpusTest"],
        cwd=ROOT, check=True)
    shutil.rmtree(CORPUS, ignore_errors=True)
    CORPUS.mkdir(parents=True)
    run(["adb", "pull", DEVICE_FOLDER + "/.", str(CORPUS)], check=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--skip-device", action="store_true")
    args = parser.parse_args()
    if not args.skip_device:
        pull()
    if not (CORPUS / "manifest.json").exists():
        print("no corpus; run without --skip-device first")
        return 2

    failed = False
    if not (HERE / "node_modules" / "pdfjs-dist").exists():
        run(["npm", "install", "--no-audit", "--no-fund"], cwd=HERE, check=True, shell=sys.platform == "win32")
    if run(["node", "pdfjs-check.mjs", str(CORPUS)], cwd=HERE).returncode != 0:
        failed = True

    pdfs = sorted(CORPUS.glob("*.pdf"))
    if shutil.which("qpdf"):
        for pdf in pdfs:
            if run(["qpdf", "--check", str(pdf)]).returncode != 0:
                failed = True
    else:
        print("qpdf: not installed, skipped")
    if shutil.which("mutool"):
        for pdf in pdfs:
            cleaned = CORPUS / (pdf.stem + ".cleaned.pdf")
            if run(["mutool", "clean", "-s", str(pdf), str(cleaned)]).returncode != 0:
                failed = True
            elif run(["mutool", "draw", "-o", str(CORPUS / (pdf.stem + "-%d.png")), str(pdf)]).returncode != 0:
                failed = True
    else:
        print("mutool: not installed, skipped")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
