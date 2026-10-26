# Phase R.14b Convert, import, transfer: the converters on the workbench

Roadmap: [ROADMAP §10a, row R.14](../../ROADMAP.md#10a-milestone-r-one-app). Pick X2 (the workbench), the call "X2 for every tool that
changes a document; list screens use X2's frame without the page canvas", and the R.6 gaps that name this lane. Shared rules:
`plan/07-identity.md` (X2). Built on R.1 (`OsWorkbench`, `OsWorkbenchListFrame`, `WorkbenchJob`, the states kit) and R.6 (the
document actions, `ToolDescriptor` folds).

## What was built

- **Images to PDF** (`ImagesToPdfScreen.kt`, `ImagesPreview.kt`, `ImagesPagePreview`): the composed A4 (or Letter, or original-size) page is the
  live result on the desk. The picture is decoded small and turned upright off the main thread. The margin is a dashed guide. The pictures are a strip
  under the page; tap one to see it on the page, and move or remove it from the strip's row. Page size, Margin and Quality are the three everyday
  decisions. Orientation sits under Advanced. "Make PDF" names the action; Working shows real page progress ("Page 3 of 12").
- **Page geometry** (`ImagesPageLayout.kt`, pure): the same rules as the converter (fitted picture centred inside the margins, automatic
  orientation turns a wide picture, original-size page is the picture), as fractions, so the preview draws any size. Tested in
  `ImagesPageLayoutTest`.
- **One "Convert a file"** (`ConvertFileScreen.kt`, `ConvertFileKind.kt`, `RoutesR14b.kt`): one system picker for any file. The file's type comes
  from its extension first, then its MIME type (`ConvertFileKind.of`, tested in `ConvertFileKindTest`). The converters that take that type are
  listed as rows, and each opens its own screen with the file already chosen. "From a link" opens the web-page converter. The nine converters
  stay internal destinations.
- **Hand-off**: each converter route takes an optional `pickedUri` (the picked file) and, for the PDF converters, a `documentId`. The screen
  hands the URI to its ViewModel once (`OpenedWithFile`, saved across rotation). A document's PDF comes through `LocalDragOutSource.documentUri`
  (the same token a drag carries) and is copied in like a picked file, so the library's own file is never deleted by the converter.
- **PDF to pictures, PDF to document, Archival images, the text and book converters** are on `OsWorkbench`. The desk shows the file's name and
  its pages. Format is one segmented control (pictures, archival) or one row opening a sheet (six Office formats). Sharpness and pages sit under
  Advanced. Every save names its result and offers Try again after a failure.
- **Import and Export library** (`LibraryExportScreen.kt`, `MigrationImportScreen.kt`): `OsWorkbenchListFrame`. Export's progress reads "120 of 500
  files" from the job. The import of another app's scans keeps its summary and its keep-in-a-folder switch, and offers "Import another" when done.
- **Send to a computer** (`TransferScreen.kt`): `OsWorkbenchListFrame`. Start is the one action while choosing; a running server keeps its own Stop
  in the body. The screen opens with a document chosen when it is reached from a document (`TransferRoute(documentId)`).
  `TransferDocumentAction` puts it on a document's Do more sheet, gated by `TransferPolicy` as the Tools tool is (`TransferActionBindings`).

## Design decisions

1. **Converters take their file as a route argument, not a shared store.** The picked URI is a string in the route, as `ImportRoute.dropped`
   already does, and the converter copies it in on open. Nothing else holds the file.
2. **A document's PDF comes through the drag source, not the repository.** `feature/convert` has no `core:data` dependency, and the drag
   source already issues a short-lived URI per document for other apps. The screen asks it for the document's URI and then reads it like a picked file.
3. **Progress is real or absent.** Images to PDF reports each page (the `build` callback). The other converters report no page count, so their
   Working state shows a title without a count. That is the honest state, and it is listed under not delivered.
4. **Office and flow converters show the file on the desk, not a rendered page.** They do not change the look of a document, so the desk shows
   the name and page count. Only Images to PDF renders the result, as X2 asks.
5. **The sheet's three decisions are segmented controls, and a fourth or fifth is one row opening a sheet** (`ConvertChoiceRow`), so no sheet
   holds more than three choices at once.

## Try it

- Tools stop › Convert a file › pick a PDF: Pictures, Document and Archival images are the rows. Open Pictures: the PDF's name and pages are on the
  desk; Format and Output are the sheet; "Save pictures" names the save.
- Tools stop › Images to PDF › add three pictures: the first is on an A4 page with a dashed margin. Tap the second in the strip; the page changes.
  Move it, remove it, then "Make PDF": "Page 2 of 3" counts while it runs; Done says it was added to the library.
- A PDF's Do more › PDF to pictures: the screen opens with that PDF already on the desk; no picker is shown first.
- Library › Tools › Send to a computer › choose a document › Start: the list frame's one action starts the server; the PIN and address show in the
  body. Do more on a document › Send to a computer: the screen opens with that document chosen.
- Tools › Import › From another scanner app › pick a folder: the summary, then Start; the import reads "12 of 40 files" while it runs.

## Not delivered

- **Determinate progress for the Office, flow and archival converters.** Their ViewModels report no page count, so the Working state has no count
  line. The brief asks for one; it needs their conversion code to report pages, which is core/domain work.
- **Rendered previews for the converters that do not change the look** (PDF to pictures, Office, flow, archival). X2 asks for previews only where
  the look changes.
- **"Convert a file" from the Tools stop as the only conversion entry.** The Tools stop lists its jobs in `feature/tools`, which this lane does not
  own; the wiring suggests the job swap.

## Wiring

See the phase report's "Wiring for the orchestrator" (the route classes, the `build` callback, the transfer route, the subclass lines).
