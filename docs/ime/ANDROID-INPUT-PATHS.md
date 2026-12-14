# Android keyboards and the Xrero editors: which input paths Android System WebView takes

Plan risk 1 ("Android keyboards vs sdkjs input"), milestone M1. This was studied read-only in the engine the app ships:
ONLYOFFICE `sdkjs` 9.4.0, inside the Xrero 21.0 editors package (`editors/sdkjs/word/sdk-all.js` / `sdk-all-min.js`),
with `web/xr-host.js` as shipped on iOS. The findings were then checked on emulators by the keyboard corpus replay
(`docs/ime/KEYBOARD-CORPUS.md`). Measured results are in section 6.

## 1. One hidden textarea receives every keyboard

- `AscCommon.InitBrowserInputContext` creates **one** `CTextInput2` (`AscCommon.CTextInput`, `AscCommon.g_inputContext`).
  It holds one `<textarea id="area_id">` in `#area_id_parent` inside `#area_id_main`.
  - `#area_id_main` uses `pointer-events:none; z-index:-1`.
  - The textarea is transparent with a transparent caret. It is 1000 px wide, scaled down with `scaleX(0.2)`.
  - On Android and Apple devices (`isUseLeftOffset`, `HtmlAreaOffset` 50 px) it sits just below the caret.
  - xr-host.js `pinForTouch` overrides this on every touch screen (`navigator.maxTouchPoints > 0`, so Android too): it
    pins `#area_id_parent` to the corner (`position:fixed; left:0; top:0`) and resets page scrolling.
- Textarea attributes: `spellcheck=false`, `autocapitalize=none`, `autocorrect=off`, and on Chrome
  `autocomplete="extremely_off"` (a workaround for Chromium autofill bug 914451).
- `ElementType` is always `TextArea`. The `ContentEditableDiv` branch exists but is never chosen.

### What Android makes of that field (Chromium `ImeUtils.computeEditorInfo`)

| Attribute | EditorInfo effect |
|---|---|
| textarea | `TYPE_CLASS_TEXT \| TYPE_TEXT_VARIATION_WEB_EDIT_TEXT \| TYPE_TEXT_FLAG_MULTI_LINE` |
| `autocorrect=off` | **no** `TYPE_TEXT_FLAG_AUTO_CORRECT`. A LatinIME keyboard (Gboard, AOSP) then does not autocorrect in this field at all, and so cannot undo an autocorrection with Backspace either (`InputAttributes`: a `WEB_EDIT_TEXT` field without `AUTO_CORRECT`). Closed-source keyboards (Samsung, SwiftKey) may still autocorrect; the replay models them as doing so (assumed) until the M1 recording shows what they do. |
| `autocomplete="extremely_off"` | not the keyword `off`, so **no** `TYPE_TEXT_FLAG_NO_SUGGESTIONS`. Keyboards keep composing words and showing suggestions. |
| `autocapitalize=none` | no `CAP_*` flags |

The replay prints the EditorInfo of the editor field it actually got on each emulator (report `webEditorInfo`,
job summary): inputType 0x200a1, imeOptions 0x12000001 (`IME_ACTION_NONE`: Enter types a new line). Its keyboard
models apply these rules, and its control field gets the same inputType, so the comparison is fair.

## 2. Events sdkjs listens to

`CTextInput2.init` wires these handlers:

- `onkeydown` → `onKeyDown`
- `onkeypress` → `onKeyPress` (does nothing while editing)
- `onkeyup` → `onKeyUp`
- `input`, `compositionstart`, `compositionupdate`, `compositionend` → `onInput` (the `textInput` handler is commented out)

There is **no `beforeinput` handler**, and no `keyCode 229` / `"Unidentified"` branch. Android input therefore never
gets special treatment on the typing path. The text comes from the textarea's **value**:

- **`onInput`, no composition open:** sdkjs compares the value with what it last saw (`this.Text`). The comparison uses
  the **common prefix only**.
  - Removed tail + added tail: `asc_correctEnterText(removed, added)`.
  - Added only: `asc_enterText(added)`.
  - A new tail that ends in `\n` is ignored, and the field is emptied (the "Enter" workaround).
- **`asc_correctEnterText`** (`CDocument.CorrectEnterText`) is **history-gated** by
  `CHistory.checkAsYouTypeEnterText`. It succeeds only if the **last undo step** typed exactly the last removed
  character right before the caret. Otherwise it returns `false`, and sdkjs then just types the new text: the removal
  is dropped.
- **`onInput`, composition open:**
  - The first `compositionstart` / `compositionupdate` stores `TextBeforeComposition = this.Text` and opens the
    engine's composite input (`Begin_CompositeInput`).
  - Each event then replaces the composite text with `value.substr(TextBeforeComposition.length)`. This happens **only
    if the value is at least as long as `TextBeforeComposition`**. A shorter or changed value is ignored.
  - `compositionend` commits the composite input (`End_CompositeInput`).
- **`clear()` empties the textarea.** It runs:
  - after a space, `.` or `,` (outside a composition);
  - after 100 characters (desktop mode; 20 in the mobile editors);
  - on keydown of Enter, Tab, Backspace, Delete, arrows, Home/End, PageUp/PageDown;
  - 500 ms after the field gets focus;
  - on every touch **pointer-up on Android**: `CMobileTouchManagerBase.checkPointerMultiTouchRemove` calls
    `apiCompositeEnd`, with the comment "on Android onCompositeEnd is not called".

## 3. What Chromium sends for each InputConnection call (Android System WebView)

Sources: Chromium `ThreadedInputConnection.java` and `ImeAdapterImpl.java`.

| Keyboard call | DOM events in the textarea |
|---|---|
| `setComposingText` / `commitText` | `keydown 229 "Unidentified"`, then composition and/or `beforeinput` + `input`, then `keyup 229` (`ImeAdapterImpl.sendCompositionToNative`) |
| `commitText("\n")` (exactly) | `commitText("")`, then a **synthetic Enter key press**: `keydown 13` (crbug 577967). sdkjs adds the paragraph from the keydown. |
| `deleteSurroundingText(b, a)` | `keydown 229`, `beforeinput deleteContentBackward`, `input`, `keyup 229`. **If nothing is before the caret, only `keydown 229` / `keyup 229` arrive** (Blink deletes nothing and fires no input event). |
| `sendKeyEvent(KEYCODE_DEL / KEYCODE_0..9 / ENTER)` | a real `keydown` with keyCode 8 / 48–57 / 13. sdkjs handles Backspace and Enter on keydown (and prevents the default). Digits arrive through `input`. |
| `setComposingRegion` | `compositionstart` (Chrome 65+) + `compositionupdate`, no key events (R. Landay, W3C editing TF, 2018). |
| `finishComposingText` | `compositionend` |

The replay records these events for every sequence (`events` in the report: type, keyCode/key, inputType, data, value
and caret after the event), so this table is checked against the real WebView.

## 4. xr-host.js on Android

xr-host.js does not touch the typing path; it wraps the engine around it. It runs unchanged on Android:

- `pinForTouch` (section 1).
- `endComposition()` / `__xrEndComposition`: `apiCompositeEnd` before Undo, the Aa sheet and reading view.
- `__xrToggle` ignores key chords while the focus is in another text box (`el.id !== 'area_id'`).
- The edit-menu long-press logic (touch timing), and `readKeyboard` (read-only field in reading view).

Nothing in it is iOS-only on the input path. Its iOS-specific branches (iPad portrait, Mac menu bar) only change
layout.

## 5. The paths Android takes, and where characters get lost or doubled

| Situation | Path in sdkjs | Outcome on Android (before the fix) |
|---|---|---|
| Typing a word (Gboard / Samsung / SwiftKey compose it) | composition, appended after `TextBeforeComposition` | correct |
| Space / `.` / `,` after a word | commit + input, then `clear()` | correct; **the field is emptied** |
| Enter (`commitText("\n")` → `keydown 13`) | keydown | correct |
| Digits as key events (Gboard) | keydown, then `input` | correct |
| Backspace inside the word being composed | shorter composition, appended case | correct |
| Backspace with text before the caret in the field, **not composing** (Samsung without prediction, a keyboard that has committed) | `deleteSurroundingText` → input → `asc_correctEnterText` | **1st backspace correct, 2nd in a row lost**: the history gate refuses it |
| Keyboard re-opens the word at the caret (`setComposingRegion`) and makes it shorter / different | composition shorter than `TextBeforeComposition` | **ignored**: the backspace or replacement is lost |
| Backspace right after a space / at the start of a paragraph (the field was just emptied) | Gboard: `KEYCODE_DEL` → keydown 8 → correct. Samsung / AOSP LatinIME: `deleteSurroundingText(1,0)` on an empty field → only keydown/keyup 229 | **lost** with deleteSurroundingText keyboards |
| Double-space period, undo autocorrect with Backspace, smart punctuation after a picked word | the keyboard reads the text before the caret: the field is empty | the feature does nothing (`"Hi  "`, `"the "` stays, `"hello ,"`) |
| Keyboard moves the caret inside the field (`setSelection`) and types | prefix diff re-types the tail (correct if the history gate accepts) | lost or doubled when the gate refuses |

`web-android/xr-android-input.js` addresses the four "lost" rows (its header explains each fix). It wraps
`CTextInput2` methods (`addTextCodes`, `onInput`, `clear`; fix 4 adds `onKeyDown` and `getAreaValue`), Word documents only. Fix 1 also turns a single backspace the field cannot place (after Undo,
Paste or Select All the field still holds older text than the document) into one engine Backspace. Any other removal
it cannot place (two or more characters, or a replacement) is REFUSED: nothing is deleted and the keyboard's new text
is typed, as sdkjs itself does - that deletion is lost (`KEYBOARD-CORPUS.md` section 5). In both cases it leaves the
field as the keyboard has it: the fix runs inside sdkjs `onInput`, which afterwards stores the keyboard's value as its
own copy, so changing the field there makes the keyboard's next text land after stale text. The REFUSED branch did
refill the field there until commit 01bc8a3 (corpus `paste-delete-two`, `undo-delete-two-commit`, `paste-replace-two`).

Fix 4 (keys while the engine is busy): during a long action of the engine (`Api.isLongAction()`, e.g. the font loader
fetching the font of a first Arabic letter) sdkjs `onKeyDown` / `onKeyUp` / `onInput` return at once, and afterwards
the font loader replays only the field's text. Enters (Chromium turns the keyboard's `commitText("\n")` into keydown
13) and a composition's end were lost: engine CI run 47626111711, API 36 tablet, typing-safety round 2 - the five
Enters after the Arabic sentence. The layer holds such key presses and input events in order (consecutive input
events folded to one: the field is read when it is handled) and passes them to the same handlers once the engine is
free, every 30 ms, waiting again if a replayed key starts another long action. A keyboard's text (keyCode 229) is not
held: it is read from the field. Text typed after a held key within the same busy window (F-046) stays after it:
the field holds no order, so each held key keeps the field's value of its time, and while a held event is replayed
`getAreaValue` answers the value of the first key held at or after it (only when the keyboard typed more since); a
replayed key's `clear` then only clears the engine's state (`Text` = that value) and never writes the field, so the
keyboard's composing region stays and the word it is still composing goes on in the new paragraph. Before the fix
(build 49183670559, API 33, typing-safety EN 3 of 3 rounds) the replay of the held text read the whole field and the
next word's letters were saved before the five Enters ('مرحبا بالعالمB', '', '', '', '', 'Bold'; the letters doubled
where the keyboard's next `setComposingText` started a new composition after the replayed Enter emptied the field).
A first attempt (ebbc0de) wrote the field during the replay and was left out. Limit: a replayed event whose text makes
the engine load another font is re-run by sdkjs later and then reads the field as it is. Tests:
`scripts/engine/input_layer_test.js` (node, checks job: a stand-in that follows CTextInput2 with the field, the
document and Chromium's composing region; it reproduces the three saved shapes of that build before the fix),
`EngineSpikeTest#m_keysWhileTheEngineIsBusyAreNotLost`, `#m4_aWordStartedAfterHeldEntersStaysAfterThem` and
`#m5_aWordCommittedAfterHeldEntersStaysAfterThem` (a long action started on purpose in the shipped editor).

It reads the document only through what the engine exports: `AscWord.ParaRun`, `AscWord.ParaMath`,
`AscWord.Paragraph` and the run elements' own `IsText` / `IsSpace` / `IsTab` / `IsBreak` / `GetCodePoint`. The
`para_*` type constants and `CParagraphRunElements` are private to the engine bundle (they are not on `window`; a
first version that used them never installed). `window.__xrAndroidInput.installed` says whether it is active, and it
logs through `XreroHost.log` when it gives up.

## 6. Measured on emulators

Against MODELLED keyboards (`KEYBOARD-CORPUS.md` section 3; the recording of real keyboards on a phone, M1, is
still pending and still blocks the keyboard sign-off). API 36 (WebView 133) and API 33 (WebView 109), run 47598850972:
without the layer 76 of 100 runs pass and 24 lose an edit; with it 100 of 100 pass (including the 7 rows that reach
the REFUSED branch, which failed with the layer on before commit 01bc8a3, run 47596142775), Undo and Redo work in
100 of 100, the typing-safety `.docx` keeps its text, right-to-left paragraphs, Bold and empty lines, and spreadsheet
cells and slide text are unchanged by the layer. API 29's stock WebView 74 is below the app's minimum (105; the app shows "Update
Android System WebView"), so the editor is NOT RUN there. Details, per sequence: section 6 of
`docs/ime/KEYBOARD-CORPUS.md`. The event traces in the reports confirm the table in section 3.
