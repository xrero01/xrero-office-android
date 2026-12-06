# Editor chrome: every control, its hook, its test (G-promise input for docs/QA-MATRIX.md)

Each row is a visible native control of the editor chrome, the editor call it makes (web/xr-host.js, same as iOS),
and the JVM test that proves the binding + the state it shows (fake bridge). Device rows (visible effect in the real
editor, survives save → reopen, typing-safety) belong to the emulator / real-device QA matrix (feat/qa, M5).

| Control (test tag) | Kind | Hook / effect | Test |
|---|---|---|---|
| Back `xr-bar-back` | all | save if modified (`requestSave(onlyIfModified)`) → leave | TopBarAndMenuTest.back_saves_when_changed_then_leaves |
| Title + status line `xr-bar-title` / `xr-bar-status` | all | Opening… / Saving… / Edited / Saved from events + `saved` | TopBarAndMenuTest.status_line_opening_edited_saving_saved |
| Title menu › Rename `xr-title-rename` | all | host FileOps.rename → `__xrRename(name)` | TopBarAndMenuTest.rename_* |
| Title menu › Duplicate `xr-title-duplicate` | all | save → host FileOps.duplicate → snackbar | TopBarAndMenuTest.duplicate_and_move |
| Title menu › Move… `xr-title-move` | all | host FileOps.move → `__xrRename(name)` | TopBarAndMenuTest.duplicate_and_move |
| Undo `xr-bar-undo` | editing | `__xrUndo(false)`, enabled = canUndo | TopBarAndMenuTest.undo_follows_canUndo_and_sends_xrUndo |
| Redo `xr-bar-redo` (bar ≥ 600 dp, ⋮ on phones) | editing | `__xrUndo(true)`, enabled = canRedo | TopBarAndMenuTest.phone_has_redo_in_the_menu_not_the_bar, tablet_has_redo_in_the_bar |
| Aa `xr-bar-format` | Word, editing | `__xrEndComposition()` → sheet | TopBarAndMenuTest.aa_is_word_only_and_commits_composition_first, no_aa_for_* |
| Edit / Done `xr-bar-edit` | Word, PDF | `__xrReadMode(false/true)` | KindChromeTest.edit_and_back_to_reading_on_a_phone |
| Present `xr-bar-present` | Slides | `__xrPresent('start')` | KindChromeTest.present_full_screen_and_end |
| ⋮ `xr-bar-more` | all | opens the document menu | TopBarAndMenuTest.* |
| ⋮ › Reading view `xr-menu-reading` | Word, PDF, phone, editing | `__xrReadMode(true)` | KindChromeTest.edit_and_back_to_reading_on_a_phone |
| ⋮ › Find `xr-menu-find` | all | `__xrFind()` | TopBarAndMenuTest.menu_find_save_all_tools_about_account |
| ⋮ › Save `xr-bar-save` | all | `__xrApi.asc_Save()` (fallback: shell save) | TopBarAndMenuTest.menu_find_save_all_tools_about_account, EditorChromeControllerTest.user_save_falls_back_to_shell_save |
| ⋮ › Share… `xr-nav-share` | all | save → host.shareDocument | TopBarAndMenuTest.share_saves_first |
| ⋮ › Export ▸ `xr-menu-export` / `xr-export-<ext>` | Word: docx odt rtf · Sheets: xlsx · Slides: pptx odp · PDF: none | `__xrExport('<ext>')`, Exporting… capsule | TopBarAndMenuTest.export_lists_exactly_what_x2t_writes, pdf_has_no_export_entry, export_failure_says_so |
| ⋮ › Document info `xr-menu-info` | all | `__xrDocInfo()` → sheet with counts | TopBarAndMenuTest.document_info_sheet |
| ⋮ › Language ▸ `xr-nav-lang-en/ar` | all | confirm → save → host.switchLanguage; the current one is "selected" for TalkBack; the dialog is laid out in the target language's direction | TopBarAndMenuTest.language_switch_*, same_language_is_not_asked; TalkBackDetailsTest.current_language_is_selected*; ArabicTextDirectionTest.*_switch_dialog_* |
| ⋮ › Account `xr-nav-account` | all | host.openAccount | TopBarAndMenuTest.menu_find_save_all_tools_about_account |
| ⋮ › About & Licences `xr-menu-about` | all | host.openAbout | same |
| ⋮ › All tools `xr-menu-alltools` | all | `__xrAllTools()` | same |
| Save a copy as (editor backstage) `xr-saveas-<ext>` | all | `__xrSaveAs('<ext>')`, cancel `__xrSaveAs('')` | TopBarAndMenuTest.save_as_from_the_editor_backstage |
| Aa › styles `xr-fmt-style-*` | Word | `__xrStyle("<name>")` (not re-applied when on) | FormatSheetTest.style_chips_apply_once |
| Aa › Font `xr-fmt-font-*` | Word | `put_TextPrFontName` | FormatSheetTest.font_list_and_colours |
| Aa › Size −/+ `xr-fmt-size-down/up` | Word | `put_TextPrFontSize` (ribbon list; off when unknown) | FormatSheetTest.size_* |
| Aa › B / I / U / S `xr-fmt-bold/italic/underline/strike` | Word | `put_TextPrBold/Italic/Underline/Strikeout(!state)` | FormatSheetTest.bold_italic_underline_strike_toggle_from_state |
| Aa › Text colour `xr-fmt-color-*` | Word | `put_TextColor` | FormatSheetTest.font_list_and_colours |
| Aa › Highlight `xr-fmt-highlight-*` | Word | `SetMarkerFormat` on a selection only | FormatSheetTest.highlight_acts_on_a_selection_only |
| Aa › Direction `xr-fmt-ltr/rtl` | Word | `asc_setRtlTextDirection` | FormatSheetTest.paragraph_direction_alignment_lists_spacing |
| Aa › Alignment `xr-fmt-align-*` | Word | `put_PrAlign(visual edge)` | same |
| Aa › Lists / indent `xr-fmt-bullets/numbering/outdent/indent` | Word | `put_ListTypeCustom`, `Decrease/IncreaseIndent` | same |
| Aa › Line spacing `xr-fmt-spacing-*` | Word | `put_PrLineSpacing(Asc.linerule_Auto, v)` | same |
| Aa › Table `xr-fmt-table-CxR` | Word | `put_Table(c, r)` | FormatSheetTest.insert_table_closes_without_the_keyboard |
| Aa › Photo `xr-fmt-photo` | Word | `asc_addImage()` (host image picker) | (device QA) |
| Aa › Page break `xr-fmt-page-break` | Word | `put_AddPageBreak()` | FormatSheetTest.page_break |
| Aa › All tools `xr-fmt-all-tools` | Word | `__xrAllTools()` | FormatSheetTest.all_tools_opens_the_backstage |
| Aa › Done `xr-fmt-done` | Word | closes, keyboard back (`focusEditor`) | FormatSheetTest.done_gives_the_keyboard_back |
| Sum capsule `xr-sum` | Sheets | shows Sum (Western digits) for > 1 cell with numbers | KindChromeTest.sum_capsule_and_sheet, no_capsule_for_one_cell_or_text_only |
| Sum sheet › Insert below `xr-sum-insert-*` | Sheets | `__xrCellFunc('SUM/AVERAGE/MIN/MAX/COUNTA')` | KindChromeTest.sum_capsule_and_sheet |
| Formula keys `xr-fk-*` (flag, default off) | Sheets | `__xrCellKey(k)`; typed when no cell is open | KindChromeTest.formula_keys |
| Slide thumbnail `xr-slide-thumb-N` | Slides | `__xrSlideDo('go', N)`; current outlined | KindChromeTest.slide_strip_thumbnails_and_go |
| Slide long-press › Duplicate / Hide / Move / Delete | Slides | `__xrSlideDo('duplicate/hide/earlier/later/delete', N)` | KindChromeTest.slide_long_press_menu |
| New slide `xr-slide-add` › layout `xr-slide-layout-N` | Slides | `__xrSlideLayouts()`, `__xrSlideDo('add', cur, idx)` | KindChromeTest.add_slide_with_a_layout, add_slide_without_layouts |
| Present overlay tap / swipe / ✕ `xr-present-*` | Slides | `__xrPresent('next/prev/end')` | KindChromeTest.present_full_screen_and_end, a_show_started_in_the_editor_takes_the_overlay |
| PDF mode `xr-pdf-mode-annotate/fill` | PDF | switches the tool set | KindChromeTest.pdf_fill_and_sign |
| PDF Highlight / Underline / Strike / Pen / Eraser `xr-pdf-*` | PDF | `__xrPdfTool(tool, colour, opacity)` | KindChromeTest.pdf_annotate_tools |
| PDF Done `xr-pdf-done` | PDF | `__xrPdfTool('none', …)` | same |
| PDF Note `xr-pdf-note` | PDF | `__xrPdfAdd('note')` | same |
| PDF Colour / opacity `xr-pdf-color` | PDF | re-selects the tool that is on | same |
| PDF Text `xr-pdf-text` | PDF | `__xrPdfAdd('text')` | KindChromeTest.pdf_fill_and_sign |
| PDF Check / Cross / Date `xr-pdf-check/cross/date` | PDF | `stagePick` + `__xrPdfPlace(what, w, h)` | KindChromeTest.pdf_fill_and_sign, pdf_place_failure_drops_the_staged_picture |
| PDF Signature `xr-pdf-signature` (+ sheet `xr-sig-*`) | PDF | draw / type / photo → `stagePick` + `__xrPdfPlace('signature', 45, h)`; "My signature" on this device only | KindChromeTest.pdf_fill_and_sign |
| Page capsule `xr-read-page` › Go to page | Word, PDF reading | `__xrReadGoTo(i)` (any digits) | KindChromeTest.page_capsule_* |
| Selection toolbar `xr-sel-cut/copy/paste/selectall/bold/italic` | all (reading: copy + select all) | `__xrEditMenu(action)`; Paste reads the clipboard → `__xrPaste(text)` | EditorEventsTest.selection_toolbar_* |
| Selection toolbar overflow `xr-sel-more` (360 dp, large font) | all | the actions that do not fit one row open as a list under it, same tags; Back closes the toolbar first | SelectionToolbarFitTest |
| Clipboard bridge (no control) | all | 'copied' ok=false → Android clipboard; ribbon 'paste' → `__xrPaste` | EditorEventsTest.clipboard_bridge_copied_and_paste |
| Recovery snackbar `xr-recovered` / too-large `xr-recovery` › Share `xr-recovery-share` / Back `xr-recovery-back` | all | from engine events | EditorEventsTest |
| Keyboard switch (no control) | Word | `__xrKbDirection(rtl)` for an empty paragraph | EditorEventsTest.keyboard_switch_* |
| The editor page's own commands (no native control; iOS EditorScreen.handle) | all | 'close' → save if modified → host.leave · 'xrero:share' → save → host.shareDocument · 'xrero:lang:<code>' → save → host.switchLanguage · 'xrero:account' / 'xrero:signin' → host.openAccount · 'xrero:signout' → host.signOut · 'modified' 1 → host.onFirstEdit · 'export' → host.shareExport only for a file directly in cacheDir/xr-export | TopBarAndMenuTest.page_close_saves_when_changed_then_leaves, page_share_saves_then_shares, page_language_saves_then_reopens_in_it, page_account_and_sign_in_open_the_account_sheet, page_sign_out_signs_out, first_edit_tells_the_host, page_export_shares_only_a_copy_in_xr_export; ChromeUtilTest.export_copies_* |

**Absent everywhere (asserted):** Print, PDF export, TXT, CSV, ODS - `ChromeUtilTest.export_formats_are_exactly_what_x2t_writes`,
`TopBarAndMenuTest.export_lists_exactly_what_x2t_writes`, `pdf_has_no_export_entry`.
