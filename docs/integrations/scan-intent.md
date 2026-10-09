# Asking OpenScanner for a scan

Another app can ask OpenScanner to scan something and get the result back as a file. The person sees OpenScanner's own camera and
review screens, then a sheet that says what is about to be sent and to which app, and **nothing is returned until they press
Send**. Cancelling returns `RESULT_CANCELED` and leaves nothing behind.

Three intents are answered. Use the one your app already speaks.

| You are | Send | You get |
|---|---|---|
| Anyone | `app.openscanner.action.SCAN` (or `ScanContract`) | a PDF, or one image; options below |
| A form that wants a photo of a document | `MediaStore.ACTION_IMAGE_CAPTURE` | a JPEG at `EXTRA_OUTPUT`, or a thumbnail in `data` |
| An "attach a file" picker | `ACTION_GET_CONTENT` or `ACTION_OPEN_DOCUMENT`, `CATEGORY_OPENABLE`, type `image/*`, `application/pdf` or `*/*` | a `content://` URI |

OpenScanner appears in the system's picker as "Scan with OpenScanner" for the picker intents. A picker request for any other type
(`text/plain`, say), or without `CATEGORY_OPENABLE`, is not answered.

## The full contract: `app.openscanner.action.SCAN`

Send it with `startActivityForResult` (or `registerForActivityResult`). Address it to the package so a lookalike cannot answer it:
`intent.setPackage("app.openscanner")`.

| Extra | Type | Meaning |
|---|---|---|
| `app.openscanner.extra.MODE` | String | A capture mode: `document` (default), `idcard`, `book`, `whiteboard`, `receipt`, `businesscard`, `passport`, `barcode`. An unknown mode is ignored. |
| `app.openscanner.extra.FORMAT` | String | `pdf` (default, all pages) or `image` (the first page, as a JPEG). |
| `app.openscanner.extra.MAX_BYTES` | Long | The result must fit under this many bytes. OpenScanner lowers quality, then resolution, then (for a PDF) goes to one bit per pixel, and stops at the first setting that fits. Below 20,000 it is ignored. If nothing fits, the person is told and sends the smallest it could make. |
| `app.openscanner.extra.KEEP_COPY` | Boolean | Also keep the scan in the person's library. Default false: the scan is removed once it has been handed over. The person can switch it on in the sheet. |
| `output` (`MediaStore.EXTRA_OUTPUT`) | Uri | A `content://` URI you own. Grant write access with `ClipData` and `FLAG_GRANT_WRITE_URI_PERMISSION`. The result is written there. |

### The result

`RESULT_OK` with:

- `data`: a `content://` URI with a **read grant for that one file** (`FLAG_GRANT_READ_URI_PERMISSION`, and a `ClipData` carrying it),
  or your own `output` URI when you gave one - in which case nothing else is shared. `type` is `application/pdf` or `image/jpeg`.
- `app.openscanner.extra.PAGES` (Int), `app.openscanner.extra.SIZE_BYTES` (Long), `app.openscanner.extra.MIME_TYPE` (String).
- `app.openscanner.extra.DOCUMENT` (String): the library id, only when a copy was kept.

`RESULT_CANCELED`: the person closed the scanner. `RESULT_OK` with `app.openscanner.extra.ERROR` and no data: the scan could not
be prepared.

The URI is valid for as long as your activity or task holds the grant; read it straight away, or copy it. Do not store it.

## `ACTION_IMAGE_CAPTURE`

Answered like the platform camera: with `EXTRA_OUTPUT` the JPEG is written there and the result carries no thumbnail; without it the
result has a small `Bitmap` in `data` (at most 512 pixels on a side). The picture is the first page, after straightening.

## `GET_CONTENT` / `OPEN_DOCUMENT`

`image/*` gives one JPEG, `application/pdf` and `*/*` give a PDF. `EXTRA_ALLOW_MULTIPLE` is ignored: one scan is one result.

## Kotlin

```kotlin
// build.gradle: implementation(project(":feature:camera:api"))  -- or copy ScanContract.kt, it depends on nothing else
val scan = registerForActivityResult(ScanContract()) { result ->
    when (result) {
        is ScanResult.Success -> upload(result.uri, result.mimeType)
        ScanResult.Cancelled -> Unit
        is ScanResult.Failed -> showError(result.reason)
    }
}

scan.launch(ScanRequest(mode = "receipt", maxBytes = 500_000))
```

## Java (no dependency)

```java
Intent intent = new Intent("app.openscanner.action.SCAN")
        .setPackage("app.openscanner")
        .putExtra("app.openscanner.extra.FORMAT", "pdf")
        .putExtra("app.openscanner.extra.MAX_BYTES", 500_000L);
startActivityForResult(intent, REQUEST_SCAN);
```

Android 11 and later hide other apps from yours: add `<queries><package android:name="app.openscanner" /></queries>` to your
manifest, or the intent will not resolve.

## What it is not

- It does not return anything without the person pressing Send. A caller cannot read a scan out of the app by starting it.
- It does not give access to the library. The result is one file, and the document id only if the person kept a copy.
- It does not have a size or page limit of its own beyond the export's (a long image holds 25 pages).
- It is not a service: OpenScanner opens on the screen and the person scans. There is no headless mode.

## How it was checked (spike S10)

- `app/src/androidTest/.../ScanForResultTest.kt`: the three ways of answering (a `content://` URI, a caller-supplied output, a
  thumbnail), a size cap being met, the contract reading the answer back, a request it does not answer finishing at once,
  leaving the camera cancelling the request, and Send on the return sheet delivering a PDF and removing the scan.
- `tools/scan-caller` is a dependency-free Java app that stands for someone else's. `python tools/scan-caller/exercise.py`
  installs it beside the debug app and sends all nine requests (the three actions, the options, and a picker request for a
  type that is not answered). On the emulator every request was answered by OpenScanner's scan activity, backing out returned
  `RESULT_CANCELED` to the caller, and the text-file picker request was not answered.
- **Not done:** holding a page up to the camera from the caller's side (the emulator's virtual scene needs a person), Chrome's
  `<input type=file>` (which uses `GET_CONTENT`), and ODK Collect. These are manual checks and have not been made.
