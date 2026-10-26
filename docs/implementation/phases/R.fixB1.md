# Phase R.fixB1: the library, Tools, Find and Suggestions fixes

Fixes from the emulator round on the library, the Tools stop, Find and Suggestions. Owner: fixer FixB1. Milestone R, after R.4 to
R.6 (see [R.4](R.4-four-stops.md), [R.5](R.5-the-desk.md), [R.6](R.6-do-more.md)). Glossary words: [MR-one-app](../MR-one-app.md#glossary).

## What changed, by defect

1. **Library selection Share.** One selected document now opens its own share sheet (`ShareRoute`, R.9), with the selection cleared.
   Several documents still go to the system chooser, but each file is copied into `cache/export/share/` under its title
   (`shareFileNames`: sanitised, the format's extension once, `(2)` after a repeated name). The export cache keeps storage names
   (`d01M57…_original_….pdf`), so the copy is what the share sheet shows. The copy runs on the IO dispatcher. A folder of parts
   (a PDF cut to fit a size) shares its parts, already named.
2. **Selection hides the dock.** `DockHold` (new, `core/navigation/DockHold.kt`) with `LocalDockHold`. The shell provides one holder
   and computes `dockVisible` with `!dockHold.held`, so the dock, its orb and the work chip step aside. The library sets `held`
   from `state.selecting` in a `SideEffect` and clears it on leave. The selection bar takes the bottom edge with
   `navigationBarsPadding()`.
3. **Tools stop title.** "Tools", no back arrow (`ToolsScreen` no longer takes `onBack`; `ToolsContent` takes `onBack: (() -> Unit)?`,
   null on the stop). The subtitle stays. The heading lines up with the subtitle when there is no arrow.
4. **Tools stop jobs and rows.**
   - Six jobs: Images to PDF, **Convert a file** (`convert.file`, second), Import, Merge documents, Share with a computer, Copy
     library to a folder.
   - Recent drops every job (`ToolsCatalog.recentOf`), so a job is never repeated.
   - The Automations heading stays; its row reads "Your automations" with its subtitle.
   - "Money and records" has the same heading as the others, with no picture.
   - "Share library" is renamed "Copy library to a folder" (label in the migration module's `strings.xml`).
5. **Find opens a document chooser.** A tool that needs a document is opened as `AllToolsRoute(openToolId = tool.id)`. The All tools
   screen opens that tool at once, so its document chooser shows. The chooser opens once per visit (`rememberSaveable`), so a
   return from the tool does not open it again. A tool that needs no document still opens its own screen.
6. **Find ranking.** `FindCandidate.advanced` (set from `advancedOf != null`). `FindMatcher` sorts advanced candidates after every
   everyday one, then by match and name. "compress" offers Make a PDF smaller before Expert compression. The "Save as smart folder"
   row starts at the edge, so its text sits on the 16 dp margin (a text button has its own 16 dp inset).
7. **Find's empty states clear the dock.** The three empty states take `padding(bottom = 148.dp)`, the clearance the other browsing
   screens use.
8. **Suggestions header.** The subtitle moved from the header into the body (`InboxContent(subtitle = …)`), so `OsScreen`'s
   back arrow is centred on the title alone. `OsScreen` itself is unchanged.
9. **Continue on imports.** The Continue button goes to the newest camera scan of today: `continueHereId` over
   `Document.isCameraScan` (`kind == SCAN && sourceMode != IMPORT`). An imported PDF or picture never wears it.

## Design decisions

- **A holder, not a route.** Selection mode lives in the library's ViewModel, and the shell cannot read it directly. A
  `CompositionLocal` holder keeps the feature and the shell apart, and a screen drawn with no shell (a screenshot) reads an unused
  default.
- **Find uses All tools, not the Tools stop.** `AllToolsRoute` already takes a document id and has the same chooser, so the route
  gained one optional field and no new route needed registering.
- **Copies, not a new FileProvider root.** `FileProvider` serves only `cache/export/`, so the share folder sits inside it
  (`export/share`). The `FileProvider` paths file is unchanged.
- **Advanced last, always.** A plain rank would still lift an advanced tool whose title matches exactly, so the advanced flag comes
  before the match rank.

## Tests

- `LibraryShareTest` (new): titles become `.pdf` names; an existing extension is kept once; dots, unsafe characters, a blank title;
  repeated names and names differing only in case get numbers; parts keep their names.
- `LibraryContinueTest` (new): the newest camera scan of today wears it; an imported PDF or picture never does; nothing wears it
  when no camera scan changed today.
- `FindMatcherTest`: an advanced tool ranks after the everyday tool it lives in, even with an exact title match.
- `ToolsCatalogTest`: six jobs in order; Recent drops the jobs.
- `ToolsScreenshotTest`: the stop's screenshots pass `onBack = null`.

Not run: no Gradle, no emulator (the orchestrator builds).

## Wiring for the orchestrator

- None for Metro or routes. `AllToolsRoute` is a `@Serializable` data class with a new optional field, so no serializer line changes.
- `DockHold` is provided by the shell itself (`OpenScannerShell.kt`), not by the graph.

## Not delivered

- The share copies in `export/share/` stay on disk after the chooser closes. The next share replaces them, and the export cache's own
  clear (its Undo) does not remove the folder, so the copies can outlive an Undo until then.
- The emulator check of each fix (the "Try it" script): Tools stop, Find "compress" then Make smaller, select one document then
  Share, select two documents then Share, Suggestions header.
