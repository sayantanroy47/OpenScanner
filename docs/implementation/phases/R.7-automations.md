# Phase R.7 One automation model: when this happens, do these steps

Roadmap: [ROADMAP §10a, row R.7](../../ROADMAP.md#10a-milestone-r-one-app) and the call "Rules in Settings (S2) and automations
(A2)". Pick A2 ([plan/03-tools.md](../../design/explorations/2026-10-redesign/plan/03-tools.md)). Plan:
[MR-one-app.md](../MR-one-app.md) D2, D10, D13. Built on R.1 (`OsBottomSheet`, `OsMenu`, the 8 s `UndoHost`, the states kit,
`AdvancedRow`/`AdvancedScreen`, `WorkTags`) and R.2 (one Trash, `TrashKindHandler`).

## What was built

- **One stored shape** (`core/model/.../Automation.kt`): `Automation(id, name, enabled, trigger, conditions, steps, options,
  lastRunAt, createdAt, updatedAt)`. Triggers: `Scanned(mode)`, `Imported`, `Finished`, `Scheduled(every)`, `Manual` ("I tap
  Run"), `OtherApp` ("another app asks"). Conditions are the rules' `RuleCondition` tree. Steps: the seven rule actions (Rename,
  File in a folder, Add tag, Remove tag, Colour, Pin, Share), `FileStep(type, params)` for Make smaller, Make searchable, Page
  numbers, Watermark, Protect (and any step a later build adds), `ReadTotals`, `AddToExpenses(category)`. `StepKind` is the shared
  list of 14 and says which trigger offers which step. `AutomationCodec` (stored JSON, `FORMAT_VERSION` 1), `AutomationStepTypes`,
  `AutomationTrashKinds`, and three new log changes (`TotalsRead`, `ExpenseAdded`, `CopyQueued`).
- **Conversion** (`AutomationConversion.kt`): rule → automation (every trigger and action), recipe file → "I tap Run" automation
  (every step, settings untouched, unknown types kept), the shared step ↔ rule action, the step ↔ recipe step a copy runs, the run
  order of a copy, and a Trash payload of either shape.
- **Schema 28** (`core/database`): `AutomationEntity`/`AutomationDao` (`Automations.kt`), `MIGRATION_27_28`
  (`MigrationAutomation.kt`): creates `automation` and converts every `automation_rule` row (in run order) and every `recipe` row (by
  name, after the rules), each keeping its id. `automation_rule` and `recipe` stay, unread (D10).
- **Store** (`core/data/.../rules/RuleRepository.kt`): `RuleStore` keeps its name and its log methods (the inbox reads them) and
  now holds automations. `RuleTrash.kt` → `AutomationTrash` + `deleteAutomation` + `indexOf`.
- **One engine** (`core/domain/.../rules/RuleEngine.kt`): runs from the automation table. Events, schedules and `runNow` ("I tap
  Run" in place) share `applyOne`; the money steps go through `AutomationMoney`, copies through `AutomationCopies`
  (`AutomationSeams.kt`, with `OtherAppsTrigger` and `AutomationTriggers`). `RulePlanner.planSteps`, new `PlannedStep`s and
  `SkipReason`s; `DryRunOutcome.NOT_A_PDF`.
- **One log** (`AutomationLog.kt`): the rule log and the copy runs merged, newest first; `statsOf` for "Ran 14 times";
  `AutomationRunIds` (a copy run's id names its automation).
- **Files** (`core/domain/.../recipe/AutomationFile.kt`): export writes `{"schema":"openscanner.automation","formatVersion":1,
  "automation":{…}}`; import reads that and the 5.5 recipe files. `RecipeLibrary` is now the automation file and copy-recipe
  adapter over the store; `RecipeEngine.progressOf`.
- **Workers**: `RuleScheduleWorker` tagged `RULES` + periodic; `RecipeBatchWorker` tagged `RECIPE`, progress as documents done of
  total.
- **Screens** (`feature/rules/impl`): `AutomationsScreen` (sentences, On or Run on…, menu: change, earlier/later, Share as a
  file, Delete to Trash with Undo; Import a file; the Other apps card; Log), `AutomationEditorScreen` (the sentence builder:
  trigger and condition chips each opening a sheet, numbered steps each opening a sheet, Add a step, Preview on recent documents,
  Advanced, Save automation), `AutomationLogScreen`, the Settings link row (`RulesSection`), the trash handlers, and the runtime
  (`AutomationRuntime.kt`: `LedgerAutomationMoney`, `RecipeAutomationCopies`, the seven copy document steps as recipe
  executors). `feature/recipes/impl`: "Run on…" (chooses recent documents when none were chosen; in place or copies) and the run
  screen. `feature/automation/impl`: `OtherAppsScreens.kt` (the trigger's screen and its Advanced page) and `AutomationApiTrigger`.
- **Routes** (`core/navigation/.../RoutesR7.kt`): `AutomationsRoute`, `AutomationEditRoute`, `AutomationLogRoute`,
  `AutomationOtherAppsRoute`, `AutomationOtherAppsAdvancedRoute`. The old `RecipesRoute`, `RecipeEditRoute`, `RuleEditRoute` and
  `RuleLogRoute` open their part of Automations.

## Design decisions

- **Two ways of acting, one rule for which.** An automation with a file step makes a new PDF from each document (as recipes did)
  and every step runs on that copy; one without changes the document itself, and the log can undo it. A recipe that had only Rename
  and Send now renames and shares the document itself rather than a renamed copy; every other recipe runs exactly as before.
- **No dead steps.** A scan is pages, not a PDF, so file steps are not offered for "a document is scanned"; an automation that makes
  copies leaves scans alone and logs nothing for them. Protect needs the password typed at the start, so it is offered only for
  "I tap Run". The editor refuses a step that does not fit its trigger.
- **The copy's document steps are recipe steps.** File it, tag it, colour, pin, read totals and add to Expenses run after the copy
  is published, as recipe executors contributed by the rules feature, so the recipe engine's resume and its run log cover them.
  The editor saves a copy's steps in run order (the steps that make it, then the ones that act on it), so the sentence reads as it
  runs.
- **The sentence is one template.** Each trigger, condition and step is a whole string with positional placeholders, lists join
  through list templates, and the changeable words are bold (`AutomationSentence`, pure and tested). The changeable words are real
  48 dp chips under the sentence, not inline links, so each is a full target and a translation can reorder the sentence.
- **"Another app asks" is one entry.** Its key, events and Advanced stay with the automation API (`AutomationSettings`, the vault);
  the list shows its sentence and switch through `OtherAppsTrigger`; choosing it in the trigger sheet opens its screen. Every
  documented intent works unchanged. The extra's name is shown behind Advanced as the contract constant, never as a string resource.
- **Names are optional.** The sentence names an automation the person did not name (log and Trash need a name); the name field is
  under Advanced with the two rule options.
- **Undo and Undone.** Add to expenses is undone by removing the entry; reading totals and making a copy cannot be undone and are
  said so. A deleted automation goes to Trash (`automation` kind) with the 8 s Undo; rules and recipes deleted before R.7 keep their
  kinds and come back converted.
- **One log** merges rather than migrates: `rule_log` keeps its idempotency index and `recipe_run` its resumable progress.
- **Format version.** Exported files are the new shape, which builds before R.7 cannot read; the recipe format is still read, so
  files made before R.7 keep importing (the plan's open question 3, answered yes).

## Try it (emulator)

1. Settings › Automations (the link row) or Tools › Automations: the list shows each converted rule and recipe as a sentence, and
   the Other apps card with its switch.
2. New automation › tap "When a document has been read" › A document is scanned › Receipt; "And it mentions…" › type "Lidl"; Add a
   step › Read totals, Add to expenses, File in a folder › pick one. The sentence reads "When a receipt is scanned and it mentions
   Lidl, read its totals, add it to Expenses and file it in …". Preview on recent documents shows "1 of 5 would match". Save
   automation.
3. Scan a receipt that mentions Lidl: Log shows the automation, "Totals read", "Added to Expenses", "Filed in a folder", Undo. Undo:
   "Undone"; the Expenses entry is gone.
4. A "When I tap Run" automation with Make smaller › Run on… › choose two PDFs › Run on 2 documents: the run screen; the log lists
   the copies.
5. Delete an automation from its menu: "… is in Trash", Undo puts it back in its place.
6. Other apps card › Copy key, Make a new key (old key to Trash, Undo), Advanced shows the extra's name and the four commands.
7. Menu › Import a file: a recipe JSON from before R.7 imports as "When I tap Run"; Share as a file writes the new shape.

## Tests

- `core/model`: `AutomationConversionTest` (every trigger, condition, action and recipe step converts; stored shape round-trips;
  Trash payloads of both shapes; run order; the step list per trigger).
- `core/database` (device lane): `MigrationAutomationTest` (rules then recipes in order, ids kept, a newer row left, old tables kept).
- `core/data`: `RuleRepositoryTest` (rewritten for automations; Trash of automations, old rules and old recipes).
- `core/domain`: `AutomationEngineTest` (money steps, Undo of an expense, copies, scans left alone, "I tap Run" in place, held
  match with money steps, dry run), `AutomationFileTest` (export → import, recipe files, problems, newer format, step types equal
  the executors'), `AutomationLogTest`; `RuleFakes` moved onto automations so `RuleEngineTest` and `ReceiptFilingEndToEndTest`
  run unchanged through the conversion.
- `feature/rules`: `AutomationSentenceTest` (each trigger's sentence, conditions, every step, list joining, placeholders,
  emphasis), `AutomationDraftTest`, `AutomationsScreenshotTest` (replaces `RulesScreenshotTest`; `RuleDraftTest` removed).
- `feature/recipes`: `RecipeRunSetupViewModelTest` (rewritten: copies, Protect, in place, choosing documents),
  `RecipeScreensScreenshotTest` (run screens only); the list and editor tests went with their screens.

## Not delivered

- No Gradle was run (the rule); goldens are re-recorded by the orchestrator.
- The "another app asks" card shows no run count: the automation API keeps no history of commands.
- A copy's Read totals reads the copy's recorded text, which a fresh PDF copy has only once it has been read.
