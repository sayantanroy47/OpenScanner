#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Exercises every intent OpenScanner answers, from another app, on an emulator or phone (M1 plan 1.13-07, spike S10).

It installs the scan caller (tools/scan-caller) and the debug app, starts the caller with each request, and checks two things the
host tests cannot:

  1. the request is answered *by OpenScanner's scan activity* - the system resolves it, the activity comes to the front;
  2. leaving the scanner without scanning sends the caller RESULT_CANCELED (result=0), and a request OpenScanner does not
     answer (a text picker) is reported as not found rather than hanging.

What it does not do is hold a page up to the camera. The path that ends in a file - the sheet, the export, the grant on the URI -
is covered by `app/src/androidTest/.../ScanForResultTest.kt`. Doing the whole thing by hand, with a real or virtual-scene camera,
is the manual check recorded beside the spike's results in docs/integrations/scan-intent.md.

usage: python tools/scan-caller/exercise.py [--skip-install]
"""
import argparse
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCANNER = "app.openscanner.debug"
CALLER = "app.openscanner.scancaller"
SCANNER_ACTIVITY = "app.openscanner.app.result.ScanForResultActivity"

# request name -> does OpenScanner answer it?
REQUESTS = {
    "scan_pdf": True,
    "scan_image": True,
    "scan_capped": True,
    "image_capture": True,
    "image_capture_output": True,
    "get_content_image": True,
    "get_content_pdf": True,
    "open_document_pdf": True,
    "get_content_text": False,
}


def adb(*args, check=True):
    result = subprocess.run(["adb", *args], capture_output=True, text=True, env={**__import__("os").environ, "MSYS_NO_PATHCONV": "1"})
    if check and result.returncode != 0:
        raise SystemExit(f"adb {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout


def gradle(*tasks):
    wrapper = ROOT / ("gradlew.bat" if sys.platform == "win32" else "gradlew")
    subprocess.run([str(wrapper), *tasks], cwd=ROOT, check=True)


def install():
    gradle(":tools:scan-caller:assembleDebug", ":app:assembleFossDebug")
    caller = ROOT / "tools/scan-caller/build/outputs/apk/debug/scan-caller-debug.apk"
    apks = sorted((ROOT / "app/build/outputs/apk/foss/debug").glob("*x86_64*.apk")) or sorted(
        (ROOT / "app/build/outputs/apk/foss/debug").glob("*universal*.apk"))
    adb("install", "-r", str(caller))
    adb("install", "-r", str(apks[0]))
    adb("shell", "pm", "grant", SCANNER, "android.permission.CAMERA")


def top_activity():
    dump = adb("shell", "dumpsys", "activity", "activities")
    match = re.search(r"ResumedActivity: ActivityRecord\{\S+ u\d+ ([\w.]+)/([\w.$]+)", dump)
    return f"{match.group(1)}/{match.group(2)}" if match else ""


def outcome(name, answered):
    adb("logcat", "-c")
    adb("shell", "am", "force-stop", SCANNER)
    adb("shell", "am", "start", "-S", "-n", f"{CALLER}/.CallerActivity", "--es", "request", name, "--es", "scanner", SCANNER)
    deadline = time.time() + 20
    front = ""
    while time.time() < deadline:
        time.sleep(0.5)
        front = top_activity()
        log = adb("logcat", "-d", "-s", "ScanCaller")
        if f"request={name} result=NOT_FOUND" in log:
            return not answered, "not found"
        if SCANNER_ACTIVITY in front:
            break
    if not answered:
        return False, f"expected no answer but got {front}"
    if SCANNER_ACTIVITY not in front:
        return False, f"expected the scan activity in front, got {front or 'nothing'}"
    time.sleep(1.5)  # let the camera screen settle
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    deadline = time.time() + 15
    while time.time() < deadline:
        time.sleep(0.5)
        log = adb("logcat", "-d", "-s", "ScanCaller")
        match = re.search(rf"request={name} result=(\S+)", log)
        if match:
            return match.group(1) == "0", f"result={match.group(1)}"
    return False, "the caller was never told anything"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--skip-install", action="store_true")
    args = parser.parse_args()
    if not args.skip_install:
        install()
    failures = 0
    for name, answered in REQUESTS.items():
        ok, detail = outcome(name, answered)
        print(f"{'ok  ' if ok else 'FAIL'} {name}: {detail}")
        failures += 0 if ok else 1
    print("every request behaved" if failures == 0 else f"{failures} request(s) did not")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
