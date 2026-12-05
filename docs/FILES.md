# Files layer (module `:files`, branch feat/files)

Parity with the iOS file flows (`App/DocumentOpener.swift`, `IncomingFiles.swift`, `Documents.swift`,
`ThumbnailCache.swift`, `Editor/DocumentMenu.swift`). Package `com.xrero.office.files`. No permission is added.

## What it does

| Flow | Android | Code |
|---|---|---|
| Open with / Share from other apps | `IncomingFileActivity` (no UI): VIEW, EDIT, SEND, SEND_MULTIPLE for docx, xlsx, pptx and pdf only: the formats iOS 21.0.1 opens (Info.plist `CFBundleDocumentTypes`, `DocumentOpener.browse`, `OfficeDocument.readableContentTypes`). content:// only (file:// and this app's own FileProvider URIs are refused). | `IncomingFileActivity`, `IncomingIntents`, `XreroFiles.acceptIntent` |
| Wait behind the account wall | Every request becomes an `OpenRequest` held until the `AccountGate` is open and Home has attached a `DocumentLauncher`; the newest request wins (iOS rule). | `OpenQueue`, `XreroFiles` |
| Keep access | Persistable grant: persisted (survives reboot). Other grants: re-granted to the app itself (until reboot); if the provider refuses, the bytes are staged in `no_backup/xr-inbox` before the hand-over activity finishes (at most 300 MB per file: a larger one, by its declared size or while copying, is refused with "Couldn't open the file"). | `UriAccess`, `Inbox`, `Capped` |
| Read-only sources | Opened READ_ONLY; the first edit (or first save) copies the source into "Xrero Office" ("Report.docx", "Report 2.docx"…, never replacing a file); later saves go to the copy; a one-time `CopyNotice`. SEND is never written back. | `DocumentSession`, `CopyNotice` |
| Save in place | Own files: temp + fsync + rename, read back. Other apps' files: `rwt` (else `wt`), read back size + SHA-256; on failure the edits are saved as a copy and the user is told (`SAVE_FAILED`). | `DocumentSession.save`, `VerifiedWrite` |
| "Xrero Office" in the Files app and every picker | `XreroDocumentsProvider` over `files/Documents`: list, open, write, create, rename, delete, search, thumbnails. Root title "Xrero Office", in Arabic «إكسريرو أوفيس» (the place the copy notice names). The root takes every Save As type, so Save As can target it. | `XreroDocumentsProvider`, `XreroDocuments` |
| Recent | 20 rows, newest first, stored in no-backup storage; persisted permissions released when a row leaves; unreachable rows dropped at `refresh()`. | `RecentFiles`, `RecentCodec` |
| Thumbnails | Editor capture (`Thumbnails.storeCaptured`) > provider thumbnail > picture inside the file (docProps/thumbnail.*, Thumbnails/thumbnail.png; read at most 8 MB deep whatever size the zip declares) > PDF first page; cached by key + mtime + size. | `Thumbnails`, `Capped` |
| Browse / Save As / Export | `OpenOfficeDocument` (ACTION_OPEN_DOCUMENT) → `XreroFiles.openPicked`. `CreateOfficeDocument` (ACTION_CREATE_DOCUMENT, opens in "Xrero Office") → `SafSave.writeCopy`. Formats: `OfficeFormats.saveAs(kind)` (xr-host SAVE_AS) and `OfficeFormats.export(kind)` (iOS Export subset). No PDF, TXT, CSV or ODS output. A copy in a format the app does not open (.odt, .rtf, templates) is written but not listed in Recent. | `SafContracts`, `SafSave`, `OfficeFormats` |
| Share sheet out | Read-only content URIs of the app's own FileProvider (Xrero Office folder, or a copy in `cache/xr-share`). Never a file path. Export ▸ copies (`cache/xr-export`, not served) are moved into `cache/xr-share` after a canonical-path check. Xrero Office itself is excluded from its own share sheet. | `ShareOut`, `XreroFileProvider` |

## Wiring for the other branches

```kotlin
// Application.onCreate (lead / feat/ui): the account code implements AccountGate (signedIn: StateFlow<Boolean>)
XreroFiles.install(this, accountGate)

// Home while shown (feat/ui): opens the editor for each request (main thread, only when signed in)
XreroFiles.attachLauncher(launcher)   // onStart
XreroFiles.detachLauncher(launcher)   // onStop
// Sign-out: XreroFiles.clearHeld()

// New blank / template / scan (feat/ui, feat/scan): write into the folder, then open
val f = XreroDocuments.create(ctx, name, OfficeFormats.native(kind), bytes, XreroFiles.defaultBase(ctx, kind))
XreroFiles.openOwn(ctx, f)

// Editor (feat/engine), per open document, all on a worker thread:
val session = DocumentSession(ctx, request.file)      // lists it in Recent
session.openInput()                                   // bytes for /xr-io/open/<token>
session.noteEdited()                                  // first "modified" -> CopyNotice? (snackbar, once)
session.save(bytes)                                   // Saved | SavedAsCopy(notice?) | Failed
Thumbnails.storeCaptured(ctx, session.ref.key, png)   // first page drawn by the editor, on save / close
session.close()

// Save As / Export: launch CreateOfficeDocument, convert in the editor, then
SafSave.writeCopy(ctx, picked, format, bytes)
// Share: ShareOut.chooserForSession(ctx, session, title) or ShareOut.chooserForBytes(...)
// Export ▸ (the editor's "export" event, param = the path it wrote in cache/xr-export), on a worker thread:
ShareOut.chooserForExport(ctx, path, title)?.let { startActivity(it) } ?: /* "Couldn't export" */ Unit
```

Strings live in `files/src/main/res/values{,-ar}/strings_files.xml` (Arabic brand «إكسريرو أوفيس» in prose).
Only `IncomingFileActivity` may declare document intent filters (one "Xrero Office" entry in the system chooser).

## Tests

- JVM: `OfficeFormatsTest` (also checks the manifest's intent filters against the table), `CappedTest`,
  `FileNamesTest`, `OpenQueueTest`, `RecentCodecTest`, `VerifiedWriteTest`.
- Emulator (API 36 and 29, `.github/workflows/files.yml`, `scripts/files/device-tests.sh`): a second app
  (`:files-fixtures`, only built with `-PxrFilesFixtures=true`) hands documents over through `adb shell am start` with
  the grants a real app gives. Open-in for every action, the wall queue, copy-on-first-edit, the provider,
  Recent and thumbnails, the inbox cap, Save As, share and Export share, and persisted permissions across a real
  `adb reboot` (phase A / phase B). The workflow runs on pushes to `main` that touch the files layer or the build,
  and on demand for any branch (`gh workflow run files.yml --ref <branch>`).
