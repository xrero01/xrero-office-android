# Keyboard corpus and replay (plan risk 1, milestones M1 / M4 typing-safety)

Question: do Gboard, Samsung Keyboard and SwiftKey type into the Xrero editors on Android with **zero lost, doubled or
misordered characters**? It is answered by replaying what those keyboards send through a **real InputConnection**,
first into the editor and then into a native field. The two results are compared, and the saved `.docx` is checked.

| Piece | Path |
|---|---|
| Corpus (data) | `app/src/androidTest/assets/ime/corpus.json` |
| Test keyboard | `app/src/androidTest/java/com/xrero/office/ime/ReplayIme.java` (a real `InputMethodService`) |
| Keyboard rules | `.../ime/KeyboardPlayer.java` |
| Harness | `.../ime/ImeInstrumentation.java`, `EditorHarness.java`, `DocxText.java`, `assets/xrtest/{port,trace}.js` (+ `bridge.js` for an APK without the Android bridge) |
| Fix under test | `web-android/xr-android-input.js` (see `docs/ime/ANDROID-INPUT-PATHS.md`) |
| CI | main's `.github/workflows/build.yml` (emulator job, suite `keyboard`): API 36 and API 33, `summarize.py --gate fix` REQUIRED (layer on), the layer-off run reported only; `.github/workflows/ime.yml` on demand (other modes / ids, API 29 control replay); `scripts/ime/run-ime-replay.sh`, `scripts/ime/summarize.py` |
| App | `EditorEngine.load()` injects `xr-android-input.js` into the real editor (third document-start script, after `xr-host.js`); EngineSpikeTest asserts it is installed before the typing-safety rounds |
| Shipped editor | Every sequence that fails at baseline is ALSO typed into the real editor (EditorActivity, the app's bridge + focus guard + layer): `EngineSpikeTest#l_keyboardRoundsThatFailWithoutTheLayerPassInTheShippedEditor`, steps from `scripts/engine/make_typing_corpus.py` (`keyboardRounds`, the Samsung model's calls of the layer-on run), REQUIRED in the same keyboard jobs (API 36 + 33, `<out>/real-editor`, a SKIPPED test fails) |

## 1. How a run works

1. `ReplayIme` lives in the androidTest APK. The instrumentation makes it the device keyboard (`ime enable` / `ime set`)
   and restores the previous one at the end. This is the Android CTS **MockIme** pattern.
   - Calls go through the framework path: `InputMethodManager` → the focused view's `InputConnection`. For the editor,
     that is Chromium's `ThreadedInputConnection` behind the hidden `#area_id` textarea, exactly as Gboard reaches it.
   - Nothing is injected with CDP or `dispatchEvent`.
2. The screen holds two fields:
   - a native multi-line `EditText` (**control**);
   - the editor WebView. It loads the app's own packaged editors from `assets/web`, with the iOS routes, the app's
     own bridge `xr-bridge-android.js` (the shipped `XreroHost`, with the `#editor_sdk` focus guard and the save-end
     hook) behind a stub of the app's end of the port (`assets/xrtest/port.js`: `__xrHostConfig` + `xrNative`; blank
     template in, save kept in memory), the shared `xr-host.js` and `xr-android-input.js`. Word, blank document, phone
     layout. The report says `productionBridge: true`. (Before 6 Dec 2026 the page ran a test `XreroHost`,
     `assets/xrtest/bridge.js`, without the focus guard: the measured path was not the shipped one.)
3. For each sequence × keyboard model:
   1. the keyboard types it into the control, and the control's text is read;
   2. the document is emptied (select all + Delete), the keyboard types the same user actions into the editor, and the
      document text is read back **through the engine** (`Paragraph.GetText`, paragraphs joined by `\n`) once it stops
      changing;
   3. **PASS** = editor text == control text, and the keyboard reported no error.
4. Modes:
   - `baseline`: `xr-android-input.js` switched off. These are the editors exactly as they behave on iOS.
   - `fix`: the layer is on.
   - `fix0` / `fix1`: the layer with no context, or with one character of it (diagnostics).
5. Save test (`saveTest`): mixed Arabic + English + digits + Enter, typed into the **Arabic right-to-left** blank, then:
   - saved through the real save path (`asc_Save` → engine → x2t WebAssembly → `.docx` → `XreroHost.saveFile`);
   - `word/document.xml` is read (`DocxText`, the `check_saved.py` way);
   - its text must equal the control's text; the right-to-left paragraph count (`w:bidi`) is reported.
6. Report: `ime-report/report-api<N>.json`. It holds, per run:
   - every InputConnection call the keyboard made, with time and return value (`imeCalls`); these are the recorded
     sequences;
   - every DOM event the textarea received (`events`: keydown keyCode/key, beforeinput/input inputType/data,
     composition data, the value and caret after each);
   - the textarea's final value and the fix's counters.

   The job summary shows one PASS/FAIL row per sequence × keyboard per mode.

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
| `ic` | Raw InputConnection calls, e.g. `[["setComposingText","ab",1],["finishComposingText"],["deleteSurroundingText",1,0],["setComposingRegionRel",5,0],["setSelectionRel",-2],["sendKeyEvent","DEL"]]`. |
| `wait` / `delay` | Pause / change the time between keys (default 90 ms; `keyDelayMs` per sequence, 0 = burst). |

`expect` is what a person expects. A run also reports whether the control matched it (`controlMatchesExpect`). That
cross-checks the keyboard model; the editor is judged against the control, not against `expect`.

## 3. Keyboard models (the rules, with sources)

The player decides like a real keyboard: from what the field reports (`getTextBeforeCursor`, `getTextAfterCursor`,
`getExtractedText`, `onUpdateSelection`), not from a fixed script. So the editor gets the calls a real keyboard would
send **to it, in its state**: when sdkjs has just emptied its field, a keyboard sees no text there.

An unexpected caret move resets the keyboard, finishing any composition. This is LatinIME's `onUpdateSelection` →
`resetEntireInputState`.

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
| Enter | `commitText("\n")`. WebView turns exactly `"\n"` into an Enter key press. | S1 `sendKeyCodePoint`; S2 (crbug 577967) |
| Digits | Gboard / AOSP: `KEYCODE_0..9` down/up key events. Others: `commitText`. Arabic-Indic digits: `commitText` always. | S1 `sendKeyCodePoint` |
| Key events | `KeyEvent(ACTION_DOWN/UP, code, VIRTUAL_KEYBOARD, FLAG_SOFT_KEYBOARD \| FLAG_KEEP_TOUCH_MODE)` | S1 `sendDownUpKeyEvent` |

### Evidence level, per model

| Model | Evidence |
|---|---|
| `gboard` | AOSP LatinIME (Gboard's open-source ancestor) plus documented Gboard behaviour |
| `aosp` | LatinIME main exactly |
| `samsung`, `samsung-nopredict` | Community-documented behaviour (closed source) |
| `swiftkey` | Two documented rules (re-open on backspace, autocorrection) plus two **assumed** ones (word + space in one commit, digits as text) |

**All five must be confirmed by recording a real phone at M1.**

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

## 4. Sequences

There are 34 sequences, giving 75 sequence × keyboard runs per mode, plus the save test. Groups:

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

## 5. Limits (stated, not hidden)

- **No real keyboard.** The keyboards are models built from sources. A real-phone recording (M1) is the check, and the
  replay then takes the recorded calls as they are.
- **The harness is not the app's editor screen.** It loads the same packaged editors and the same `xr-host.js`.
  - Input never passes through the app's Kotlin code (the text path is WebView → sdkjs), so this does not change what
    is measured.
  - If the app's EditorActivity later wraps `onCreateInputConnection` or changes WebView settings, the harness should
    switch to it (feat/engine was not available when this was written).
- **Word only.** Spreadsheet cells and slide text use the same `CTextInput2`, but are not replayed yet. The fix is off
  for them.
- **Emulators** run x86_64 `google_apis` images with the WebView they ship. API 29's WebView is old; it is printed in
  the report and the job summary.

## 6. Results

GitHub Actions run 47563811934 (workflow `ime`, commit 4a6b3b3, 6 Dec 2026). The full per-sequence tables are in
the job summaries and in the artifacts `ime-report-api36`, `ime-report-api33` and `ime-report-api29`
(report JSON with every InputConnection call and every textarea event, logcat, saved .docx files).

| Emulator | System WebView | Editor | baseline (layer off) | fix (layer on) |
|---|---|---|---|---|
| API 36, x86_64 google_apis | Chrome 133.0.6943.137 | ran | 56 PASS / 19 FAIL of 75 | **75 / 75 PASS** (5 of them PASS*) |
| API 33, x86_64 google_apis | Chrome 109.0.5414.123 | ran | 56 PASS / 19 FAIL of 75 | **75 / 75 PASS** (5 of them PASS*) |
| API 29, x86_64 google_apis | Chrome 74.0.3729.185 | **did not run** | - | - |

PASS = the editor holds exactly what the native EditText made of the same keyboard calls. PASS* = the same
characters, and the only difference is a capital letter that the editor's own AutoCorrect gave to the first word of
a sentence (Word does this for typed text on every platform; the native field has no AutoCorrect).

API 33 and API 36 gave the same verdict for every row.

### Rows that FAIL without the layer and PASS with it (API 36 and API 33)

| Sequence | Keyboard | Without the layer | With it | Control |
|---|---|---|---|---|
| en-backspace-after-space | samsung, aosp | `good s` | `goods` | `goods` |
| en-backspace-after-space | samsung-nopredict | `Good s` | `Goods` (PASS*) | `goods` |
| en-backspace-run | samsung, samsung-nopredict | `ab cd x` | `x` | `x` |
| en-paragraph-join | samsung | `one` / `!` (2 paragraphs) | `one!` | `one!` |
| en-revert-autocorrect | gboard, swiftkey | `the x` | `Teh x` (PASS*) | `teh x` |
| en-revert-autocorrect | aosp | `the  x` | `Teh x` (PASS*) | `teh x` |
| en-double-space-period | gboard, samsung, swiftkey | `Hi  ok` | `Hi. ok` | `Hi. ok` |
| en-punct-after-pick | gboard | `hello ,there` | `hello, there` | `hello, there` |
| ar-backspace-after-space | samsung, samsung-nopredict | `قلم م` | `قلم` | `قلم` |
| raw-recompose-region | gboard | `hello` | `help` | `help` |
| raw-delete-run | gboard | `abZ` | `aZ` | `aZ` |
| raw-empty-delete | gboard | `ab !` | `a!` | `a!` |
| en-backspace-hold | samsung | `hello ok` | `ok` | `ok` |

That is 19 rows: a lost backspace, a lost paragraph join, and keyboard features that read the text before the
caret (double-space period, undo autocorrect with Backspace, smart punctuation). None of them doubles or reorders
characters; every failure is a lost edit.

### Rows that PASS in both modes

All the others: English and Arabic word-by-word typing, autocorrect, suggestion tap, swipe (English and mixed
Arabic/English), backspace inside the word being composed, Arabic lam-alef, Arabic comma and question mark, Arabic
and Western digits, Arabic autocorrect, Arabic backspace, the mixed Arabic/English line, Enter between lines,
emoji (with and without a space before), a 136-character word, raw composition replace / finish-then-commit /
cursor move, and the English and Arabic bursts. `en-backspace-composing` with samsung-nopredict is PASS* in both
modes (sentence capital).

### Save test (.docx)

`save-mixed` (Gboard model, Arabic template): `مرحبا Hello` + Enter + `العدد ١٢ و 34 تمام`, saved through the
app's own save path (asc_Save -> x2t -> XreroHost.saveFile) and read back from word/document.xml:

| Emulator | Mode | Editor text = control | .docx text = editor text |
|---|---|---|---|
| API 36 | baseline / fix | yes / yes | PASS / PASS |
| API 33 | baseline / fix | yes / yes | PASS / PASS |

The saved files are in the artifacts (`save-fix-36.docx` ...). Their paragraphs carry no `w:bidi` of their own: the
right-to-left direction comes from the template's document defaults (`<w:bidi w:val="true"/>` in `pPrDefault`,
`ar-AE` language), and the Arabic runs are marked complex script (`<w:cs/>`, Cairo). The report column "RTL
paragraphs" counts only explicit `w:bidi` in document.xml, so it shows 0.

### API 29

The stock WebView of the API 29 image is Chrome 74. The editor page loads (the layer logs that it installed), but the
document never opens: `x2t.js` fails to parse (`Uncaught SyntaxError: Unexpected token .`, optional chaining), and the
UI scripts use `Object.hasOwn` (Chrome 93+). The keyboard replay into the native field ran: 75 of 75 control runs
match the corpus expectation. Phones on Android 10 that have updated Android System WebView from Google Play (93 or
later) are not affected; a phone whose WebView is older cannot open documents at all, keyboard or not. This is an
engine/minimum-WebView matter, not an input one (see the risks in the branch notes).

### What the layer did (API 36, fix mode, all 75 runs)

Counters from `window.__xrAndroidInput.stats`: 911 corrections accepted by the engine itself, 561 deletions and 494
recompositions done by the layer, 585 context refills and 5697 kept field values, **0 refused, 0 forced backspaces,
0 errors**.

Unexpected caret moves seen by the keyboard model (each one makes a real keyboard restart its word): 119 without the
layer, 16 with it. The 16 left are at Enter (the field then shows the paragraph break), in the 136-character word
(sdkjs empties its field every 100 characters) and in three raw sequences. They cost no characters.
