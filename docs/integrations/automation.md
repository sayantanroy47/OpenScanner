# Automation: Tasker, MacroDroid and Automate

OpenScanner can be driven by another app: a scan, an export, an upload to a destination, and a search of the library.
It can also tell that app when a scan has finished or its text has been read. This page lists every action, extra and
event, with an example in Tasker, MacroDroid and `adb`.

Requirement FR-WFL-004. Decision D10 in `docs/implementation/M7-connected.md` (at tag v1.0.2) sets the rules this page follows.

## Before anything works

1. Open OpenScanner, go to **Automations (under Tools) → Other apps** and turn on **Allow automation apps**. While it is off, every command
   from another app is ignored, and nothing is answered.
2. Tap **Copy key**. The key is 43 characters, kept in the Android Keystore, and it is never shown on screen.
3. Tick the automation apps that should be told of events (Tasker, MacroDroid, Automate, when installed).
4. Optionally, turn on **Include recognised text**. Off by default: events and search results then carry no text.
5. Optionally, choose an **Output folder**. An export is then also written there.

**Make a new key** stops the old key working at once. Update every automation that uses it.

## Two ways in

| Path | Who can use it | How the caller is checked |
|---|---|---|
| **Key** | Any app that can send an explicit intent | The extra `app.openscanner.extra.KEY` must equal the key from Settings. Compared in constant time. |
| **Permission** | An app that holds the permission `<package>.permission.AUTOMATE`: `app.openscanner.permission.AUTOMATE` in the release build, `app.openscanner.debug.permission.AUTOMATE` in the debug build | The system checks the permission before it delivers. A caller without it never reaches the code. |

The package name below is `app.openscanner.debug` for the debug build and `app.openscanner` for the release build. Use
the package that is installed.

The **key path** is the one Tasker, MacroDroid and Automate use. A custom dangerous permission can be held only by an app that
declares it, and those three apps do not declare the permission. The **permission path** is for another app the developer
builds, which declares `<uses-permission android:name="app.openscanner.permission.AUTOMATE" />` (the debug build's is
`app.openscanner.debug.permission.AUTOMATE`) and is granted it by the person.

The key path takes an **explicit** component. The permission path takes the scan alias, or the permitted receiver. The
components are:

| Component | Used for | Path |
|---|---|---|
| `app.openscanner.feature.automation.impl.AutomationActivity` | SCAN | key |
| `app.openscanner.feature.automation.impl.AutomationPermittedScanActivity` (alias, implicit intent works) | SCAN | permission |
| `app.openscanner.feature.automation.impl.AutomationReceiver` | EXPORT, UPLOAD, QUERY | key |
| `app.openscanner.feature.automation.impl.AutomationPermittedReceiver` | EXPORT, UPLOAD, QUERY (implicit broadcast works) | permission |

A request that the guard refuses is **not answered**. A caller cannot tell a wrong key from a switch that is off.

## Commands

### SCAN (activity)

Opens the camera, in the mode named, and returns nothing. It starts an activity, not a broadcast, because a scan must
start from a screen that is in front.

| Extra | Type | Required | Meaning |
|---|---|---|---|
| `app.openscanner.extra.KEY` | string | key path | The automation key. |
| `mode` | string | no | A capture mode: `document`, `idcard`, `book`, `whiteboard`, `receipt`, `barcode`. Lowercase letters, digits and `_`. Unknown modes open the camera in its default mode. |

A SCAN sent as a **broadcast** is ignored: a broadcast cannot start the camera from the background.

### EXPORT (broadcast)

Exports a document and sends the file back to the app named in `reply_package`, and also saves it to the output folder
when one is set.

| Extra | Type | Required | Meaning |
|---|---|---|---|
| `app.openscanner.extra.KEY` | string | key path | The automation key. |
| `document_id` | string | yes | The document's id. Letters, digits, `_` and `-`, up to 64. |
| `format` | string | no | `pdf` (the default), `jpg` or `txt`. |
| `reply_package` | string | yes, to get the file | The package the reply goes to. Without it nothing is sent back, though the output folder still receives the file. |
| `request_id` | string | no | Echoed in the reply. Letters, digits, `_`, `.`, `:` and `-`, up to 64. |

The reply is a `RESULT` broadcast with `uri` (a content URI, read-granted to `reply_package` for the one file), `mime`
and `file_name`. The file is a copy in the app's cache folder; the next export replaces it.

### UPLOAD (broadcast)

Queues a document for a destination, through the same upload queue the share sheet uses.

| Extra | Type | Required | Meaning |
|---|---|---|---|
| `app.openscanner.extra.KEY` | string | key path | The automation key. |
| `document_id` | string | yes | The document's id. |
| `destination` | string | yes | A destination id, such as `folder`, `email-self`, `drive`, `onedrive`, or `profile:<id>` for a saved profile. |
| `reply_package` | string | no | The package the reply goes to. |
| `request_id` | string | no | Echoed in the reply. |

The reply carries `job_id`, and `started` (`true` when a new send started, `false` when the same content was already queued
or sent, so nothing was sent again).

### QUERY (broadcast)

Searches titles and recognised text, as the search screen does. At most 20 documents, one per document.

| Extra | Type | Required | Meaning |
|---|---|---|---|
| `app.openscanner.extra.KEY` | string | key path | The automation key. |
| `text` | string | yes | What to find. Up to 200 characters, trimmed. |
| `reply_package` | string | yes, to get the result | The package the reply goes to. |
| `request_id` | string | no | Echoed in the reply. |

The reply carries `count` and `results`, a JSON array. Each item is `{"document_id": "...", "title": "...", "snippet": "..."}`.
`snippet` is present only when **Include recognised text** is on.

## Replies and events

Every reply and event carries `command`, `ok` (boolean), and, when `ok` is false, `error`. Only the fields that apply are
present. `request_id` is echoed when the request had one.

| Broadcast | Sent to | When |
|---|---|---|
| `app.openscanner.event.RESULT` | the `reply_package` of the request | every answered EXPORT, UPLOAD, QUERY, and a request that was malformed but whose sender named a valid reply package |
| `app.openscanner.event.SCAN_FINISHED` | each package ticked in Settings | a scan has been saved as a document |
| `app.openscanner.event.OCR_DONE` | each package ticked in Settings | a document's pages have been read and it is whole |

Events are sent only while automation is on. Each event carries `document_id`, `title`, `page_count`, and for
`SCAN_FINISHED` also `created` (`true` for a new document). `OCR_DONE` carries `text` only when **Include recognised text**
is on, and `text_truncated` is then present: `true` when the text was cut at 10,000 characters.

### Error codes

| `error` | Meaning |
|---|---|
| `invalid_action` | The action is not one of the four above. |
| `invalid_<field>` | A field did not match its shape. The field is named: `invalid_document_id`, `invalid_format`, `invalid_destination`, `invalid_text`, `invalid_mode`, `invalid_request_id`, `invalid_reply_package`. |
| `locked` | The app lock is up. EXPORT, UPLOAD and QUERY wait for an unlock. |
| `not_found` | No such document, or it is in the trash, or it is marked sensitive. |
| `no_destination` | The destination is not offered in this build, or the profile does not exist. |
| `folder_write_failed` | The output folder could not be written. |
| `failed` | The work failed; the app log says why. |

## Tasker

Send Intent (Action → Send Intent):

- **Action:** `app.openscanner.automation.QUERY`
- **Target:** Broadcast Receiver
- **Package:** `app.openscanner.debug`
- **Class:** `app.openscanner.feature.automation.impl.AutomationReceiver`
- **Extra:** `app.openscanner.extra.KEY:%okey` (store the key in a Tasker variable, `%okey`, once)
- **Extra:** `text:invoice`
- **Extra:** `request_id:q1`
- **Extra:** `reply_package:net.dinglisch.android.taskerm`

Tasker's extras are typed as `name:value`; put a colon inside a value as `\:`.

Scan, as an Action → Send Intent with **Target: Activity**, class `app.openscanner.feature.automation.impl.AutomationActivity`,
action `app.openscanner.automation.SCAN`, extras `app.openscanner.extra.KEY:%okey` and `mode:receipt`.

Event: Profile → Event → Intent Received, action `app.openscanner.event.OCR_DONE`. Its `%command`, `%document_id` and
`%title` variables are filled from the extras.

## MacroDroid

Actions → Apps → **Send Intent** (or **Send Broadcast**):

- **Action:** `app.openscanner.automation.EXPORT`
- **Target:** Broadcast Receiver
- **Package name:** `app.openscanner.debug`
- **Class name:** `app.openscanner.feature.automation.impl.AutomationReceiver`
- **Extras:** `app.openscanner.extra.KEY` (String) = your key, `document_id` (String) = the id, `format` (String) = `pdf`,
  `reply_package` (String) = the app that will receive the file.

Trigger: **Intent Received**, action `app.openscanner.event.SCAN_FINISHED`, with `title` and `page_count` available as
`[lv=...]` local variables.

## Automate

Use the **Send Broadcast** block with the same action, package, class, and extras as above. For a scan, use the
**Start Activity** block with the action `app.openscanner.automation.SCAN` and the explicit activity class. A received
event is a **Broadcast Received** block with the event action.

## adb

These run on the emulator or a phone with USB debugging. The key is read from Settings.

```sh
KEY='paste-the-key-here'

# QUERY through the key path, and read the reply
adb shell am broadcast -a app.openscanner.automation.QUERY \
  -n app.openscanner.debug/app.openscanner.feature.automation.impl.AutomationReceiver \
  --es app.openscanner.extra.KEY "$KEY" --es text invoice --es request_id q1 \
  --es reply_package com.example.reply

# EXPORT a document as a JPEG
adb shell am broadcast -a app.openscanner.automation.EXPORT \
  -n app.openscanner.debug/app.openscanner.feature.automation.impl.AutomationReceiver \
  --es app.openscanner.extra.KEY "$KEY" --es document_id d01ABC --es format jpg \
  --es reply_package com.example.reply

# UPLOAD to the folder destination
adb shell am broadcast -a app.openscanner.automation.UPLOAD \
  -n app.openscanner.debug/app.openscanner.feature.automation.impl.AutomationReceiver \
  --es app.openscanner.extra.KEY "$KEY" --es document_id d01ABC --es destination folder

# SCAN a receipt through the activity
adb shell am start -a app.openscanner.automation.SCAN \
  -n app.openscanner.debug/app.openscanner.feature.automation.impl.AutomationActivity \
  --es app.openscanner.extra.KEY "$KEY" --es mode receipt

# A wrong key is refused silently: nothing is answered
adb shell am broadcast -a app.openscanner.automation.QUERY \
  -n app.openscanner.debug/app.openscanner.feature.automation.impl.AutomationReceiver \
  --es app.openscanner.extra.KEY wrong --es text invoice
```

`adb` runs as the `shell` user, which does not hold the permission. So the permission path cannot be
tried from `adb`; use a test app that declares the permission and is granted it.

To read the events on a phone, a small receiver app or Tasker's event profile is needed; `adb` can only send.

## Limits

- A query returns at most 20 documents; a text at most 10,000 characters.
- An export's cache copy is the last one only.
- Trashed documents, and documents marked sensitive, are never exported, uploaded, searched or named in an event.
- While the app lock is up, EXPORT, UPLOAD and QUERY are answered `locked`. SCAN is allowed: it opens the camera, and the app
  asks for the lock.
- The automation key is a vault secret. It is not in the settings file, not in a backup, and not on a device restored from one.
