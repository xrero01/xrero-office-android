# Keyboard corpus and replay (plan risk 1, milestones M1 / M4 typing-safety)

Question: do Gboard, Samsung Keyboard and SwiftKey type into the Xrero editors on Android with **zero lost, doubled or
misordered characters**? It is answered by replaying what **models** of those keyboards send through a **real
InputConnection**, first into the editor and then into a native field. The two results are compared, Undo is checked
after every run, and the saved `.docx` is checked.

**What this proves and what it does not.** The keyboards here are MODELS (`KeyboardPlayer`): AOSP LatinIME's rules for
Gboard and AOSP, community-documented behaviour for Samsung Keyboard and SwiftKey, with some of their rules
**assumed** (section 3). Every result below is "against MODELLED keyboards". A PASS says the editor and a native field
agree for the same modelled keyboard calls; it does not say a real Gboard, Samsung Keyboard or SwiftKey sends those
calls. The real-keyboard recording on a phone (plan M1, record mode, section 3) is still pending, and it still blocks
the keyboard sign-off.

| Piece | Path |
|---|---|
| Corpus (data) | `app/src/androidTest/assets/ime/corpus.json` |
| Test keyboard | `app/src/androidTest/java/com/xrero/office/ime/ReplayIme.java` (a real `InputMethodService`) |
| Keyboard rules | `.../ime/KeyboardPlayer.java` (with `KeyboardPlayer.Field`: what a LatinIME keyboard reads from EditorInfo) |
| Harness | `.../ime/ImeInstrumentation.java`, `EditorHarness.java`, `DocxText.java`, `assets/xrtest/{port,trace}.js` (+ `bridge.js` for an APK without the Android bridge); the screen is `app/src/debug/.../ImeHarnessActivity.java` (debug builds only) |
| Fix under test | `web-android/xr-android-input.js` (see `docs/ime/ANDROID-INPUT-PATHS.md`) |
| CI | main's `.github/workflows/build.yml` (emulator job, suite `keyboard`): API 36 and API 33, `summarize.py --gate fix` REQUIRED (layer on), the layer-off run reported only; `.github/workflows/ime.yml` on demand (other modes / ids, API 29 control replay); `scripts/ime/run-ime-replay.sh`, `scripts/ime/summarize.py` (gate), `scripts/ime/docx_check.py` (saved file), `scripts/ime/test_ime_scripts.py` (their unit tests) |
| App | `EditorEngine.load()` injects `xr-android-input.js` into the real editor (third document-start script, after `xr-host.js`); EngineSpikeTest asserts it is installed before the typing-safety rounds |
| Shipped editor | Every sequence that fails at baseline is ALSO typed into the real editor (EditorActivity, the app's bridge + focus guard + layer): `EngineSpikeTest#l_keyboardRoundsThatFailWithoutTheLayerPassInTheShippedEditor`, steps from `scripts/engine/make_typing_corpus.py` (`keyboardRounds`, the Samsung model's calls of the layer-on run), REQUIRED in the same keyboard jobs (API 36 + 33, `<out>/real-editor`, a SKIPPED test fails) |

## 1. How a run works

1. `ReplayIme` lives in the androidTest APK. The instrumentation makes it the device keyboard (`ime enable` / `ime set`)
   and restores the previous one at the end. This is the Android CTS **MockIme** pattern.
   - Calls go through the framework path: `InputMethodManager` → the focused view's `InputConnection`. For the editor,
     that is Chromium's `ThreadedInputConnection` behind the hidden `#area_id` textarea, exactly as Gboard reaches it.
   - Nothing is injected with CDP or `dispatchEvent`.
   The instrumentation also turns on `svc power stayon` and `show_ime_with_hard_keyboard`; it reads both settings first
   and puts them back at the end (record mode runs on a person's phone).
2. The screen is an empty debug-only activity (`ImeHarnessActivity`, `app/src/debug`, never in a release build), so
   the replay does not depend on the app's launcher screen. It holds two fields:
   - a native multi-line `EditText` (**control**) with the **editor field's own inputType**
     (`TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_WEB_EDIT_TEXT | TYPE_TEXT_FLAG_MULTI_LINE`, measured 0x200a1). A keyboard
     that reads EditorInfo (autocorrection, suggestions, Enter) therefore treats both fields alike; the report compares
     the two EditorInfos and the gate fails if a keyboard could tell them apart (`editorInfoParity`);
   - the editor WebView. It loads the app's own packaged editors from `assets/web`, with the iOS routes, the app's
     own bridge `xr-bridge-android.js` (the shipped `XreroHost`, with the `#editor_sdk` focus guard and the save-end
     hook) behind a stub of the app's end of the port (`assets/xrtest/port.js`: `__xrHostConfig` + `xrNative`; blank
     template in, save kept in memory), the shared `xr-host.js` and `xr-android-input.js`. Word, blank document, phone
     layout. The report says `productionBridge: true`. (Before 6 Dec 2026 the page ran a test `XreroHost`,
     `assets/xrtest/bridge.js`, without the focus guard: the measured path was not the shipped one.)
3. For each sequence × keyboard model:
   1. the keyboard types it into the control, and the control's text is read;
   2. the document is emptied (select all + Delete), the engine's undo history is cleared and the layer's counters
      are zeroed (so every run reports its own counters); the keyboard types the same user actions into the editor,
      and the document text is read back **through the engine** (paragraphs joined by `\n`) once it stops changing;
   3. **PASS** = editor text == control text, and the keyboard reported no error. For sequences with a host step the
      control cannot model (the editor's own Undo) the reference is the editor's state right after that step with the
      keyboard's later edits applied (`oracle`, section 2);
   4. **Undo check**: Undo until there is nothing to undo must give the empty document, Redo until there is nothing to
      redo must give the run's text, and no undo step may hold a character that was never typed; for runs that only
      append (letters, words, Enter, emoji in the sequence, and no deleting, caret-moving or word-reopening call by
      the keyboard itself - double-space period and smart punctuation delete a space on their own) every undo step
      must be a start of the text.
4. Modes:
   - `baseline`: `xr-android-input.js` switched off. These are the editors exactly as they behave on iOS.
   - `fix`: the layer is on.
   - `fix0` / `fix1`: the layer with no context, or with one character of it (diagnostics).
5. Typing-safety + save (`saveTest`, `typing-safety`), Gboard model, in the **Arabic right-to-left** blank, with a
   screenshot after each step (`ime-report/shots/`):
   1. ASCII sentence `The quick brown fox.`;
   2. Enter + Arabic sentence `مرحبا بالعالم`;
   3. Enter + mixed line `مرحبا Hello العدد ١٢ و 34`;
   4. 5× Enter;
   5. Bold (xr-host `__xrToggle('bold')`, as the app's Bold button) and the word `Bold`;
   6. Select All (xr-host `__xrEditMenu('selectall')`): the selection must hold every typed line;
   7. saved through the real save path (`asc_Save` → engine → x2t WebAssembly → `.docx` → `XreroHost.saveFile`).
   The `.docx` is then checked by `scripts/ime/docx_check.py`: its text equals the typed text and the editor's; every
   paragraph is right-to-left by its **effective** direction (own `w:pPr/w:bidi`, else the style chain - the default
   paragraph style when there is no `w:pStyle` - else `w:docDefaults/w:pPrDefault`, as `check_saved.py para_bidi`
   resolves it; the Arabic blank sets it in `pPrDefault`, and the saved file carries it there and in the default
   style `Normal`, never on the paragraphs themselves);
   `Bold` is in a bold run and the ASCII sentence is not; there are 4 empty paragraphs before `Bold`.
6. Spreadsheet cells and slide text (`otherEditors`): 11 of the sequence × keyboard runs are typed into the selected
   cell of a blank spreadsheet (read from the cell editor, then from the cell once it is closed) and into a blank
   slide's title, in both modes. `xr-android-input.js` acts on Word only, so no regression means: the same text with
   the layer on as off, and the layer's counters all 0. The native field's text is reported next to it.
7. Hardware keyboard sequences (`"device": "hardware"`): key events with `SOURCE_KEYBOARD` injected into the focused
   window (letters with Shift, Backspace, Enter, Ctrl+Backspace, Shift+Left), as a tablet / Chromebook / Bluetooth
   keyboard delivers them, into the control and the editor.
8. Report: `ime-report/report-api<N>.json`. It holds, per run:
   - every InputConnection call the keyboard made, with time and return value (`imeCalls`); these are the recorded
     sequences; the field's EditorInfo as the keyboard read it (`imeField`) and whether it autocorrected there;
   - every DOM event the textarea received (`events`: keydown keyCode/key, beforeinput/input inputType/data,
     composition data, the value and caret after each);
   - the textarea's final value, the layer's counters for that run (`fix`) and the Undo check (`undo`).

   The job summary shows one PASS/FAIL row per sequence × keyboard per mode, the Undo result, the per-mode totals of
   the layer's counters, the typing-safety / `.docx` checks and the cells / slides table.

Run it: push to `feat/ime` (or, once merged, "Run workflow" on `ime`, with optional `modes` and `ids`). By hand on an
emulator:
`adb shell am instrument -w -r -e modes baseline,fix [-e ids en-basic,ar-basic] com.xrero.office.test/com.xrero.office.ime.ImeInstrumentation`.

## 2. Corpus format

```json
{ "id": "en-autocorrect", "what": "...", "keyboards": ["gboard", "samsung", "swiftkey"],
  "keys": [ {"type": "teh"}, {"auto": "the"}, {"type": " cat"} ], "expect": "the cat" }
```

User actions (one key press, gesture or tap each; LatinIME wraps each one in `beginBatchEdit` / `endBatchEdit`, and so
does the player):

| Action | Meaning |
|---|---|
| `type` | Each code point is one key. The model's rule is picked by character class: letter, space, `\n`, ASCII digit, punctuation (`. , ! ? ; : ' " ( ) - ، ؛ ؟`), anything else committed as a symbol. |
| `key` | One key that produces this text, e.g. the Arabic lam-alef key `لا` (2 code points). |
| `auto` | The keyboard's autocorrection for the word being typed (applied at the next separator). |
| `pick` | Suggestion strip tap. |
| `swipe` | A glide-typed word. |
| `bs` / `enter` | n × Backspace / Enter. |
| `emoji` | Committed text (surrogate pairs, modifiers). |
| `ic` | Raw InputConnection calls, e.g. `[["setComposingText","ab",1],["finishComposingText"],["deleteSurroundingText",1,0],["setComposingRegionRel",5,0],["setSelectionRel",-2],["setSelectionRelRange",-2,0],["sendKeyEvent","DEL"]]` (`setSelectionRelRange a b` selects from the caret + a to the caret + b). |
| `host` | A user action outside the keyboard, done by the test in the field being typed into while the keyboard waits: `undo` (`n` times; editor: xr-host `__xrUndo`, the top bar's Undo; control: the EditText's Undo), `paste` (`text`; editor: `__xrPaste`; control: the text replaces the selection), `selectAll`, `bold` (editor only), `shot` (a screenshot). Any of them can carry `"shot": "<name>"`. The keyboard first finishes its word, as a tap does, and the test waits until the editor has closed that composition (a person cannot tap a menu item in the same millisecond). |
| `hw` / `hwKey` | Hardware keyboard (sequences with `"device": "hardware"`): `hw` = text as key events of the virtual keyboard map; `hwKey` = one key (`DEL`, `ENTER`, `DPAD_LEFT` ...) with optional `"meta": "ctrl" \| "shift"` held, `n` times. |
| `wait` / `delay` | Pause / change the time between keys (default 90 ms; `keyDelayMs` per sequence, 0 = burst). |

`expect` is what a person expects. A run also reports whether the control matched it (`controlMatchesExpect`). That
cross-checks the keyboard model; the editor is judged against the control, not against `expect`.
`expectNoAutoCorrect` is the expectation when the keyboard does not autocorrect in that field (a keyboard that honours
the field's EditorInfo, section 3). `modelDependent` marks a result that depends on the model's rule (the emoji
backspace). `oracle` (`{"dropLast": n, "append": "..."}`) replaces the control for host-step sequences: the reference
is the editor's own text right after the host step (caret at its end), minus `n` characters, plus `append`.
`layerMin` (`{"refused": 1}`) names the path of `xr-android-input.js` a sequence was written for: in every mode with
the layer on, the row FAILS unless that counter of the layer reached the number in that run (`ImeInstrumentation`),
and `summarize.py --gate` checks it again from the row's counters. A sequence that stops reaching its path cannot keep
passing unnoticed.

## 3. Keyboard models (the rules, with sources)

The player decides like a real keyboard: from what the field reports (`getTextBeforeCursor`, `getTextAfterCursor`,
`getExtractedText`, `onUpdateSelection`), not from a fixed script. So the editor gets the calls a real keyboard would
send **to it, in its state**: when sdkjs has just emptied its field, a keyboard sees no text there.

An unexpected caret move resets the keyboard, finishing any composition. This is LatinIME's `onUpdateSelection` →
`resetEntireInputState`.

**The field's EditorInfo decides what the keyboard does in it** (LatinIME `InputAttributes`, S11, and `InputTypeUtils`,
S12), as on a phone. The player reads the focused field's EditorInfo at `onStartInput` (inputType, imeOptions,
actionLabel, initial selection) and applies:

| Field rule (LatinIME) | Effect in the editor's field (0x200a1: TEXT \| WEB_EDIT_TEXT \| MULTI_LINE, no AUTO_CORRECT) |
|---|---|
| `mInputTypeNoAutoCorrect` = (WEB_EDIT_TEXT and no `AUTO_CORRECT`) or `NO_SUGGESTIONS` or (no `AUTO_CORRECT` and not multi-line) | **no autocorrection**, so no "undo autocorrection" with Backspace either: an `auto` action is skipped and logged (`autoSkipped`) |
| `mShouldShowSuggestions` (text class, not password / e-mail / URI / filter, no `NO_SUGGESTIONS` / `AUTO_COMPLETE`) | words are composed and suggestions shown |
| `mIsGeneralTextInput` | double-space period on |
| `isAutoSpaceFriendlyType` | the space after a picked suggestion |
| `getImeOptionsActionIdFromEditorInfo` (`IME_FLAG_NO_ENTER_ACTION` → none; `actionLabel` → custom; else the action bits) | anything but none: Enter = `performEditorAction`, no text. Both fields here resolve to none: Enter types a new line |
| Backspace with a selection (`hasSelection`) | caret to the selection's end + `deleteSurroundingText(length, 0)` |

Gboard and AOSP honour the autocorrect flag (that is LatinIME's code). Samsung Keyboard and SwiftKey are closed source:
their models are **assumed** NOT to honour it (`honorsAutoCorrectFlag: false`, listed under `assumed` in the corpus) -
the harder case for the editor - until the M1 recording shows what they do.

| Behaviour | Calls | Source |
|---|---|---|
| Letters | `setComposingText(word so far, 1)` (predictive text off: `commitText(letter)`) | S1 `setComposingTextInternal`; S5 |
| Separator after a word | `commitText(word or its autocorrection)` + `commitText(" ")`. Samsung: `setComposingText(correction)` + `finishComposingText()` + `commitText(" ")`. SwiftKey (assumed): `commitText("word ")` | S1 `commitCurrentAutoCorrection`, `commitChosenWord` |
| Suggestion tap | `commitText(word)`. Gboard / Samsung / SwiftKey: `+ commitText(" ")` at once. AOSP: "phantom" space committed before the next word. | S1 `onPickSuggestionManually`, `insertAutomaticSpaceIfOptionsAndTextAllow` |
| Swipe word | Start: commit any word; phantom space if a letter or punctuation is before the caret. End: `commitText(" ")` if phantom, then `setComposingText(word)`. Backspace deletes the whole swipe word (`commitText("")`). | S1 `onStartBatchInput`, `onUpdateTailBatchInputCompleted`, `handleBackspaceEvent` (batch) |
| Backspace while composing | `setComposingText(word minus last code point)`, or `commitText("")` when empty | S1 `handleBackspaceEvent` |
| Backspace, not composing | `deleteSurroundingText(1 or 2 for a surrogate pair, 0)`. With nothing before the caret: Gboard / SwiftKey send `KEYCODE_DEL`; Samsung / AOSP send `deleteSurroundingText(1,0)`. | S1 (current AOSP main: `deleteTextBeforeCursor(1)`; older LatinIME: `sendDownUpKeyEvent(KEYCODE_DEL)`), S9 |
| Re-open the word after backspace | `setComposingRegion(start of the word at the caret, caret)` | S1 `restartSuggestionsOnWordTouchedByCursor`; S6 (Gboard); S8 (SwiftKey) |
| Undo autocorrection | Backspace right after "the ": `deleteSurroundingText(4,0)` + `commitText("teh")` (phantom space) | S1 `revertCommit` |
| Double-space period | `"<letter> "` + space within 1.1 s: `deleteSurroundingText(1,0)` + `commitText(". ")` | S1 `tryPerformDoubleSpacePeriod` |
| Comma after a picked word | `deleteSurroundingText(1,0)` + `commitText(",")` + `commitText(" ")` | S1 `trySwapSwapperAndSpace` |
| Enter | Field action none: `commitText("\n")`; WebView turns exactly `"\n"` into an Enter key press. Otherwise `performEditorAction(action)`. | S1 `CODE_ENTER`, `sendKeyCodePoint`; S12; S2 (crbug 577967) |
| Digits | Gboard / AOSP: `KEYCODE_0..9` down/up key events. Others: `commitText`. Arabic-Indic digits: `commitText` always. | S1 `sendKeyCodePoint` |
| Key events | `KeyEvent(ACTION_DOWN/UP, code, VIRTUAL_KEYBOARD, FLAG_SOFT_KEYBOARD \| FLAG_KEEP_TOUCH_MODE)` | S1 `sendDownUpKeyEvent` |

### Evidence level, per model

| Model | Evidence | Autocorrects in a web field without `AUTO_CORRECT` |
|---|---|---|
| `gboard` | AOSP LatinIME (Gboard's open-source ancestor) plus documented Gboard behaviour - a model | no (LatinIME rule) |
| `aosp` | The rules of LatinIME main (S1, S11, S12) re-implemented - a model, not the LatinIME binary | no (LatinIME rule) |
| `samsung`, `samsung-nopredict` | Community-documented behaviour (closed source) | yes - **assumed** |
| `swiftkey` | Two documented rules (re-open on backspace, autocorrection) plus **assumed** ones (word + space in one commit, digits as text) | yes - **assumed** |
| `hardware` | Key events with `SOURCE_KEYBOARD` through `Instrumentation.sendKeySync` (the input system's path for a physical keyboard) | - |

**All of them must be confirmed by recording a real phone at M1.** Until then every result is a result against
models.

### Recording a real keyboard (M1, owner's phone, about 10 minutes)

Record mode (`RecordingWebView`) opens the same editor with the phone's **own** keyboard. It wraps the WebView's
InputConnection and logs every call the keyboard makes. Nothing is switched or replayed.

With the debug APK and the androidTest APK of a `feat/ime` / `ime` run installed (`adb install -r -t`):

```bash
adb shell am instrument -w -r -e record 300 com.xrero.office.test/com.xrero.office.ime.ImeInstrumentation      # English
adb shell am instrument -w -r -e record 300 -e lang ar com.xrero.office.test/com.xrero.office.ime.ImeInstrumentation  # Arabic
adb pull /sdcard/Android/data/com.xrero.office/files/ime-report
```

While it runs, type a few of the corpus sequences by hand: autocorrect, a suggestion tap, a swipe word, backspace after
a space, Arabic with lam-alef, emoji.

`recording-<time>.json` holds:

- the keyboard's id;
- the editor field's EditorInfo;
- every call as `[ms, name, args..., "=result"]`. This is the corpus `ic` format, so recorded stretches go into
  `corpus.json` unchanged;
- the DOM events;
- the document text.

### Sources

| Key | Source |
|---|---|
| S1 | AOSP LatinIME `InputLogic.java`: https://android.googlesource.com/platform/packages/inputmethods/LatinIME/+/refs/heads/main/java/src/com/android/inputmethod/latin/inputlogic/InputLogic.java |
| S2 | Chromium `ThreadedInputConnection.java` (`commitText("\n")` → Enter key press): https://source.chromium.org/chromium/chromium/src/+/main:content/public/android/java/src/org/chromium/content/browser/input/ThreadedInputConnection.java |
| S3 | Chromium `ImeAdapterImpl.java` (keydown/keyup 229 around `sendCompositionToNative` and `deleteSurroundingText`) |
| S4 | Chromium `ImeUtils.java` (`computeEditorInfo`: `autocomplete=off` → `NO_SUGGESTIONS`, `autocorrect=off` → no `AUTO_CORRECT`) |
| S5 | Android `InputConnection`: https://developer.android.com/reference/android/view/inputmethod/InputConnection |
| S6 | R. Landay, Chromium, W3C public-editing-tf, Feb 2018 (Gboard re-opens a tapped word with `setComposingRegion`; Chrome 65+ fires `compositionstart`/`compositionupdate` for it): https://lists.w3.org/Archives/Public/public-editing-tf/2018Feb/0000.html |
| S7 | ProseMirror view CHANGELOG (Chrome Android: no backspace key events during composition; SwiftKey backspace read as Enter; Gboard Enter cases): https://github.com/ProseMirror/prosemirror-view/blob/master/CHANGELOG.md |
| S8 | Mozilla bug 672661 (SwiftKey re-opens a composition on backspace) |
| S9 | Chromium review 1126203013 / crrev 283989 (backspace on an empty field arrives as `deleteSurroundingText`, no key event; Samsung keyboard mixes in key events) |
| S10 | Android CTS MockIme (test keyboard in its own APK, driven by broadcasts) |
| S11 | AOSP LatinIME `InputAttributes.java` (autocorrection / suggestions / general text per field): https://android.googlesource.com/platform/packages/inputmethods/LatinIME/+/refs/heads/main/java/src/com/android/inputmethod/latin/InputAttributes.java |
| S12 | AOSP LatinIME `InputTypeUtils.java` (`getImeOptionsActionIdFromEditorInfo`, `isAutoSpaceFriendlyType`): https://android.googlesource.com/platform/packages/inputmethods/LatinIME/+/refs/heads/main/java/src/com/android/inputmethod/latin/utils/InputTypeUtils.java |

## 4. Sequences

There are 47 sequences, giving 100 sequence × keyboard runs per mode (97 with a soft-keyboard model, 3 with the
hardware keyboard), plus the typing-safety test and 11 cell + 11 slide runs. Groups:

- **English:**
  - basic sentence;
  - autocorrect on space;
  - suggestion tap;
  - swipe words;
  - backspace in the word, after a space, and a 6× run;
  - paragraph join;
  - undo autocorrect;
  - double-space period;
  - Enter lines;
  - digits;
  - comma after a pick;
  - 136-character word (sdkjs empties its field at 100);
  - held backspace.
- **Arabic** (no harakat):
  - words;
  - the lam-alef key;
  - Arabic comma `،` and question mark `؟`;
  - Arabic-Indic and Western digits;
  - autocorrect;
  - backspace in the word and after a space.
- **Mixed Arabic + English** on one line; a swipe word then Arabic.
- **Emoji:** surrogate pairs, skin-tone modifier backspace, emoji right after a composing word.
- **Raw InputConnection patterns:**
  - composition replaced by another word;
  - `finishComposingText` then separator;
  - `setComposingRegion` over committed text then a shorter word;
  - two `deleteSurroundingText` in a row;
  - `deleteSurroundingText` right after the engine emptied its field;
  - caret moved by `setSelection`.
- **Bursts:** English with no pause, Arabic with 5 ms.
- **Risky paths of the layer** (each with a host step or a caret move):
  - `undo-then-backspace`: toolbar Undo ×2, then Backspace. The engine's field still holds the undone text, so the
    keyboard's deletion cannot be matched to the document: this is the layer's **forced-backspace** path (one
    Backspace the field cannot place still deletes the character before the caret). Reference: the editor's text
    after the Undo minus one character;
  - `undo-then-type`: Undo ×2, then more words;
  - `paste-backspace`: Paste `abc` after a word, Backspace, a letter (the field does not hold the pasted text, so this
    is the forced-backspace path too, followed by the keyboard re-opening the word it sees);
  - `caret-dpad-backspace`: caret moved into a word with arrow keys, Backspace, a letter;
  - `caret-setselection-backspace`: the keyboard moves the caret into the word with `setSelection` (a cursor swipe on
    the space bar), Backspace, a letter;
  - `select-all-replace`, `select-all-backspace`: Select All, then a letter / Backspace and a word (the Backspace
    is a forced backspace that deletes the selection);
  - the **REFUSED** path (`layerMin` `refused` 1): a removal the field cannot place that is not a single backspace.
    The field still holds text from before a Paste or an Undo, so the characters the keyboard removes are not the
    ones before the caret in the document; the layer then deletes nothing and types the keyboard's new text, as sdkjs
    itself does. Raw calls, because the models never send these across a host step (section 5):
    - `paste-delete-two`: Paste `abc` after `hello `, `deleteSurroundingText(2,0)` (a word delete, or an
      autocorrection undo the keyboard still holds), then a letter. Reference: the text after the Paste + `x`;
    - `undo-delete-two-commit`: Undo ×2, `deleteSurroundingText(2,0)` + `commitText("ok")` in one batch (the shape of
      an autocorrection undo), then a letter. Reference: the text after the Undo + `okx`;
    - `paste-replace-two`: Paste, `setSelection` over the two characters before the keyboard's caret +
      `commitText("X")` (one input event that removes and adds), then a letter. Reference: the text after the Paste
      + `Xy`.

    None of them is `deleteSurroundingText(1,0)` + `commitText` (a smart-punctuation swap): WebView turns each call of
    a keyboard batch into its own input event (run 47601547305, both emulators, layer on: `undo-delete-two-commit`
    gives `deleteContentBackward` then `insertText "ok"`; `en-punct-after-pick` gives `deleteContentBackward`,
    `insertText ","`, `insertText " "`).
    A one-character `deleteSurroundingText` therefore reaches the layer alone, as a single backspace, and takes the
    forced-backspace path, not REFUSED (section 5). One input event that removes and adds needs a selection replaced
    by `commitText`, as in `paste-replace-two`.
- **Hardware keyboard:** letters with Shift, Backspace, Enter; Ctrl+Backspace; Shift+Left ×5 then typing over the
  selection.

## 5. Limits (stated, not hidden)

- **No real keyboard.** The keyboards are models built from sources; Samsung Keyboard and SwiftKey partly assumed.
  A real-phone recording (M1) is the check, and the replay then takes the recorded calls as they are. Until then
  every headline reads "against MODELLED keyboards".
- **The harness is not the app's editor screen.** It loads the same packaged editors and the same `xr-host.js` into a
  debug-only empty activity.
  - Input never passes through the app's Kotlin code (the text path is WebView → sdkjs), so this does not change what
    is measured.
  - If the app's EditorActivity later wraps `onCreateInputConnection` or changes WebView settings, the harness should
    switch to it (feat/engine was not available when this was written).
- **Host steps use the app's xr-host.js hooks** (`__xrUndo`, `__xrPaste`, `__xrEditMenu`, `__xrToggle`) as the app's
  buttons call them; the app's own buttons are not tapped.
- **The models forget their state at every host step.** `KeyboardPlayer.host()` drops the space state, the pending
  autocorrection and the autocorrection that Backspace could undo before every Undo / Paste / Select All. A real
  keyboard drops them only when the field reports a change, and the editor's field does not change on those actions
  (it keeps the text from before them). Whether tapping the app's toolbar restarts the keyboard's input (which would
  reset it like the model) is not measured. So a real keyboard may send, as its first action after a host step, an
  autocorrection undo (`deleteSurroundingText(n,0)` + `commitText`), a word delete or a smart-punctuation swap
  against text the document no longer has. The models never do; the three REFUSED sequences (section 4) send a word
  delete and an autocorrection undo at a fixed point instead. No sequence sends a smart-punctuation swap there (it
  takes the forced-backspace path, next point). The M1 recording shows what real keyboards do there.
- **A removal the field cannot place is lost, never forced (except one Backspace).** After a Paste / Undo / Select All
  the field is stale until the next space or punctuation mark refills it from the document. Until then a single
  `deleteSurroundingText(1,0)` still deletes the character before the caret (forced backspace: that is what a
  Backspace means, but a keyboard that sends it for its own feature, e.g. a smart-punctuation swap, would delete a
  pasted character: read from the code and the event traces in section 4, NOT measured, because no sequence sends a
  swap right after a host step and no reference fits both a Backspace and a swap there), and any other removal is
  REFUSED: nothing is deleted and the keyboard's new text is typed. An autocorrection undo right after a Paste
  therefore adds the typed word after the pasted text instead of replacing the corrected word: no character is
  doubled or garbled, but that deletion does not happen. Making the field follow the document after host steps, so
  that such removals can be placed, is not done.
- **Cells and slides** are covered for "no regression with the layer on" only: the layer stays off there by design.
- **Emulators** run x86_64 `google_apis` images with the WebView they ship. Below WebView 105 the app shows Update
  Android System WebView (feat/engine WebViewGateTest); typing is tested on WebView 109 and 133 only. On the API 29
  image (WebView 74) the editor is therefore NOT RUN: the job is named so, the gate accepts it only with
  `--allow-unavailable-below 105` for a WebView below 105, and the summary never shows it as a pass.

## 6. Results

GitHub Actions run 47598850972 (workflow `ime`, commit 01bc8a3, 6 Dec 2026). **Every number here is against MODELLED
keyboards** (section 3): it says the editor types what a native field types for the same modelled calls, not what a
real Gboard / Samsung Keyboard / SwiftKey sends. The real-keyboard recording (M1) is still owner work and still blocks
the keyboard sign-off. Full per-sequence tables: the job summaries; everything else (report JSON with every
InputConnection call and every textarea event, logcat, the saved `.docx` files, the typing-safety screenshots): the
artifacts `ime-report-api36`, `ime-report-api33`, `ime-report-api29`.

| Emulator | System WebView | Editor | baseline (layer off) | fix (layer on) | Undo + Redo (fix) | typing-safety `.docx` | cells + slides, layer on vs off |
|---|---|---|---|---|---|---|---|
| API 36, x86_64 google_apis | Chrome 133.0.6943.137 | ran | 76 / 100 PASS (5 PASS*) | **100 / 100 PASS** (7 PASS*) | 100 / 100 | PASS (both modes) | 22 / 22 the same, layer idle 22 / 22 |
| API 33, x86_64 google_apis | Chrome 109.0.5414.123 | ran | 76 / 100 PASS (5 PASS*) | **100 / 100 PASS** (7 PASS*) | 100 / 100 | PASS (both modes) | 22 / 22 the same, layer idle 22 / 22 |
| API 29, x86_64 google_apis | Chrome 74.0.3729.185 | **NOT RUN** (below the app's minimum WebView 105) | - | - | - | - | - |

- PASS = the editor holds exactly what the native field made of the same keyboard calls (for the Undo sequences: the
  editor's own state after the Undo with the keyboard's later edits applied).
- PASS* = the same characters, and the only difference is a capital letter that the editor's own AutoCorrect gave to
  the first word of a sentence (Word does this for typed text on every platform; the native field has no
  AutoCorrect). In fix mode: `en-backspace-composing`, `en-backspace-after-space`, `caret-setselection-backspace`
  (samsung-nopredict), `en-revert-autocorrect` (swiftkey) and the 3 hardware-keyboard rows.
- 100 runs per mode: 97 with a soft-keyboard model, 3 with the hardware keyboard. The gate (`summarize.py --gate fix`)
  passes only with every fix row PASS, Undo ok, no layer error, every `layerMin` met (the three REFUSED sequences:
  `refused` 1 in each of their 7 rows), the typing-safety `.docx` checks green, cells and
  slides unchanged by the layer, and the editor and control fields alike to a keyboard (`editorInfoParity`: the same
  inputType 0x200a1; the editor's imeOptions 0x12000001 = Enter types a new line, the control's `NO_ENTER_ACTION`
  gives the keyboard the same Enter).
- API 33 and API 36 gave the same verdict for every row.

### Rows that FAIL without the layer and PASS with it (API 36 and API 33, 24 rows)

| Sequence | Keyboard | Without the layer | With it | Reference |
|---|---|---|---|---|
| en-backspace-after-space | samsung, aosp | `good s` | `goods` | `goods` |
| en-backspace-after-space | samsung-nopredict | `Good s` | `Goods` (PASS*) | `goods` |
| en-backspace-run | samsung | `ab cd x` | `x` | `x` |
| en-backspace-run | samsung-nopredict | `Ab cd x` | `x` | `x` |
| en-paragraph-join | samsung | `one` / `!` (2 paragraphs) | `one!` | `one!` |
| en-revert-autocorrect | swiftkey | `the x` | `Teh x` (PASS*) | `teh x` |
| en-revert-autocorrect | aosp | `teh  x` | `teh x` | `teh x` |
| en-double-space-period | gboard, samsung, swiftkey | `Hi  ok` | `Hi. ok` | `Hi. ok` |
| en-punct-after-pick | gboard | `hello ,there` | `hello, there` | `hello, there` |
| ar-backspace-after-space | samsung, samsung-nopredict | `قلم م` | `قلم` | `قلم` |
| raw-recompose-region | gboard | `hello` | `help` | `help` |
| raw-delete-run | gboard | `abZ` | `aZ` | `aZ` |
| raw-empty-delete | gboard | `ab !` | `a!` | `a!` |
| en-backspace-hold | samsung | `hello ok` | `ok` | `ok` |
| undo-then-backspace | gboard, samsung | `hello` | `hell` | `hello` after Undo, minus one |
| undo-then-backspace | samsung-nopredict | `hello ` | `hello` | `hello ` after Undo, minus one |
| paste-backspace | samsung | `hello abcd` | `hello abd` | `hello abd` |
| caret-dpad-backspace | samsung | `hello woXrld` | `hello wXrld` | `hello wXrld` |
| caret-setselection-backspace | gboard | `hello wrldd` | `hello wXrld` | `hello wXrld` |

Every failure without the layer is a lost edit (a lost backspace, a lost paragraph join, a keyboard feature that
reads the text before the caret, a backspace after Undo or Paste, a caret move), except `caret-setselection-backspace`
where the new letter is lost and the last one doubled (`wrldd`).

### The layer's risky paths (fix mode, both emulators)

| Sequence | Keyboards | Result | What the layer did |
|---|---|---|---|
| undo-then-backspace | gboard, samsung, samsung-nopredict | PASS (one character deleted after the Undo) | 1 forced backspace each |
| undo-then-type | gboard, samsung-nopredict | PASS | context refills only |
| paste-backspace | gboard, samsung | PASS `hello abd` | 1 forced backspace each |
| caret-dpad-backspace | gboard, samsung | PASS `hello wXrld` | 1 deletion |
| caret-setselection-backspace | gboard, samsung-nopredict | PASS `hello wXrld` (samsung-nopredict PASS*) | corrections accepted by the engine; 1 recomposition (gboard) |
| select-all-replace | gboard, samsung-nopredict | PASS `x` | nothing |
| select-all-backspace | gboard, samsung | PASS `ok` | 1 forced backspace each (deletes the selection) |
| paste-delete-two | gboard, samsung, samsung-nopredict | PASS `hello abcx` (`Hello abcx`) | 1 refused each (nothing deleted) |
| undo-delete-two-commit | gboard, samsung-nopredict | PASS `hellookx` / `hello okx` | 1 refused each (nothing deleted) |
| paste-replace-two | gboard, samsung-nopredict | PASS `hello abcXy` (`Hello abcXy`) | 1 refused each (nothing deleted, `X` typed) |
| hw-typing, hw-ctrl-backspace, hw-shift-select | hardware | PASS* (sentence capital) in both modes | context refills only |

These sequences found a bug in the layer: run 47573262848 (commit 591b0fe) had `paste-backspace` (`hello abd ab`) and
`select-all-backspace` (`ok` lost) FAIL with the layer on, while they PASS without it for Gboard. The forced backspace
refilled the input field from inside sdkjs `onInput`, which then stored the keyboard's old value as its own copy, so
the keyboard's next word was typed after stale text. Commit 12d3640 leaves the field as the keyboard has it; both
sequences PASS since run 47577795516.

The REFUSED branch had the same bug, and no sequence reached it until the three REFUSED sequences were added (refused
was 0 in every row of runs 47588521021 and 47591470543). They were committed first (e00b370) without a fix: run
47596142775 has all **7 of their rows FAIL with the layer on, on both emulators**, while they PASS without it, and the
layer's `refused` counter is 1-2 in each row, so the branch was reached:

| Sequence | Keyboard | Reference | Layer on, before the fix (e00b370) |
|---|---|---|---|
| paste-delete-two | gboard, samsung | `hello abcx` | `hello abcxo abc` |
| paste-delete-two | samsung-nopredict | `Hello abcx` | `Hello abcxo abc` |
| undo-delete-two-commit | gboard | `hellookx` | `hellox` |
| undo-delete-two-commit | samsung-nopredict | `hello okx` | `hello hello x` |
| paste-replace-two | gboard | `hello abcXy` | `hello abco abcy` |
| paste-replace-two | samsung-nopredict | `Hello abcXy` | `Hello abco abcy` |

The event trace shows the mechanism, e.g. `paste-delete-two` (Gboard model): the keyboard's
`deleteSurroundingText(2,0)` leaves `hell` in the field; the layer refused it and refilled the field with
`hello abc` inside sdkjs `onInput`, which then kept `hell` as its own copy; the next letter's composition was read as
`xo abc` and typed after the pasted text. Commit 01bc8a3 leaves the field as the keyboard has it in that branch too;
run 47598850972 has the 7 rows PASS on both emulators (the field ends as `hellx`, stale, the document as
`hello abcx`). What the user then sees is in section 5: the two-character deletion is not done.

### Undo

Undo until nothing is left gives the empty document and Redo gives the run's text back in **100 / 100 fix runs** on
both emulators, with no undo step holding a character that was never typed. Without the layer, 99 / 100: in
`undo-then-backspace` (samsung-nopredict) the keyboard's backspace after Undo is lost, so the redo stack is still
there and Redo brings back `Hello world` (the run's text is `hello `). Not gated (baseline), and it is the lost edit the
layer fixes.

### Typing-safety and the saved `.docx` (API 36 and API 33, both modes)

Gboard model, Arabic right-to-left blank: `The quick brown fox.`, Enter + `مرحبا بالعالم`, Enter +
`مرحبا Hello العدد ١٢ و 34`, 5× Enter, Bold + `Bold`, Select All, save.

| Check | API 36 baseline / fix | API 33 baseline / fix |
|---|---|---|
| editor text = control = typed | yes / yes | yes / yes |
| Select All selects every typed line | yes / yes | yes / yes |
| `.docx` text = editor text | yes / yes | yes / yes |
| paragraphs right-to-left (effective direction) | 8 / 8, 8 / 8 | 8 / 8, 8 / 8 |
| `Bold` in a bold run, the ASCII sentence not bold | yes / yes | yes / yes |
| 4 empty paragraphs before `Bold` | yes / yes | yes / yes |

The direction comes from `<w:bidi w:val="true"/>` in `pPrDefault` and in the default paragraph style `Normal` (style
`662` in the saved file); no paragraph has its own `w:bidi`, which is why the old "explicit `w:bidi`" count said 0.
The screenshots `ts1`–`ts7` (`ime-report/shots/`) were looked at: every line right-aligned, the English sentence shown
with its period on the left as in a right-to-left paragraph in Word, `Bold` in bold after four empty lines, and Select
All highlighting all of it including the empty lines.

### Spreadsheet cells and slide text (layer on vs off)

11 runs in a spreadsheet cell and 11 in a slide title, both modes, on both emulators: **22 / 22 the same text with the
layer on as off, and the layer's counters 0 in all 22** (it acts on Word only). Compared with the native field, 9 of
the 11 match in both editors; 2 lose an edit **with and without the layer** - the engine's own cell / slide input, the
same paths the layer fixes in Word:

| Sequence | Keyboard | Cell and slide (both modes) | Native field |
|---|---|---|---|
| en-backspace-after-space | samsung | `good s` | `goods` |
| en-double-space-period | gboard | `Hi  ok` | `Hi. ok` |

This is not a regression of the layer; it is an open gap of the spreadsheet and slide editors on Android (recorded
for the cells / slides milestone, not changed here).

### Three harness problems, found and fixed on the way

None involves the layer (its counters were 0 in the affected runs); the first two hit baseline and fix alike:

- `slide burst-en` differed between the modes in run 47577795516 (`...over the la` / `...over the laz`): the harness
  read the slide while the WebView was still working through the queued burst (~200 ms per event on that emulator),
  after a fixed 6 s. Commit 46c28ca reads only once the text, the composition, the field and its event trace have been
  still for 800 ms (at most 30 s).
- `select-all-replace` with the Gboard model sometimes added the letter after the word (`hellox`) instead of
  replacing the selection: 4 of 12 runs over runs 47573262848 / 47577795516 / 47581660745, in both modes, with the same
  textarea events as in the passing runs. The model ends its word and the test ran Select All in the same millisecond,
  which a person cannot do (on Android the touch itself ends the editor's composition first). Commit ade565b makes
  every host step wait until the editor has closed the composition; the report records the wait
  (`waitedForCompositionEnd`: 0-62 ms on API 36, 0-60 ms on API 33 in run 47598850972). The likely cause, read from the sdkjs code and not proven: a
  composition end that arrives after Select All makes sdkjs re-type the composed word, which shrinks the selection to
  the paragraph mark. If a real keyboard can produce that order, it is an engine issue in both modes; the M1 recording
  is where it would show.
- API 33 stopped before typing in both attempts of run 47584752061 ("the test keyboard never connected to the control
  field"): the system had not listed the test keyboard installed a second earlier, so `ime enable` found nothing.
  Commit 26b4f93 waits for the listing (run-ime-replay.sh, up to 60 s) and repeats `ime enable` (up to 30 s).

### API 29: editor NOT RUN

The stock WebView of the API 29 image is Chrome 74, below the app's minimum (105): the app itself shows "Update
Android System WebView" there (feat/engine `WebViewGateTest`). The harness still loads the editor page and confirms it
cannot work (`x2t.js`: `Uncaught SyntaxError: Unexpected token .`), so the job is named "editor not run", the summary
says "NOT a pass", and the gate accepts it only with `--allow-unavailable-below 105` for a WebView below 105. Typing in
the editor is measured on WebView 109 and 133 only. The keyboard replay into the native field did run: **88 / 88**
control runs match the corpus expectation (run 47573262848 had 87 / 88: `ar-autocorrect` with the Samsung model typed
`ششكرا لك` because the model started from a stale caret; fixed in `KeyboardPlayer.start`, commit 12d3640).

### What the layer did (fix mode, totals of the per-run counters)

Each run starts its counters at 0 (`RESET`), and the summary adds them up. API 36: 30 corrections accepted by the
engine itself, 22 deletions, 22 recompositions, 7 forced backspaces, 30 context refills, 134 kept field values,
**7 refused** (one in each row of the three REFUSED sequences, nowhere else), 0 refused recompositions
(`recomposeRefused`, fix 2's own refusal, counted apart since commit e00b370), **0 errors**; API 33 the same. The
earlier report (run 47563811934) said 911 / 561 / 494 / 585 / 5697: those were the running totals of the whole session
added once per run, not what the layer did.

Unexpected caret moves seen by the keyboard model (each one makes a real keyboard restart its word): API 36 159
without the layer, 13 with it; API 33 150 / 15. The ones left are at Enter (the field then shows the paragraph break),
in the 136-character word (sdkjs empties its field every 100 characters), after an Undo (`undo-then-type`) and in
three raw sequences. They cost no characters.
