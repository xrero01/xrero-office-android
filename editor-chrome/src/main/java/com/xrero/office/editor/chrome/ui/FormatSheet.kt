package com.xrero.office.editor.chrome.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import com.xrero.office.editor.chrome.DocKind
import com.xrero.office.editor.chrome.EditorChromeController.Companion.q
import com.xrero.office.editor.chrome.EditorChromeSession
import com.xrero.office.editor.chrome.R
import com.xrero.office.editor.chrome.bridge.EditorState
import java.util.Locale
import kotlin.math.abs

/**
 * The Aa format sheet for Word text (iOS `FormatSheet`, plan S1): style, font, size, B / I / U / S, text colour and
 * highlight (Text); direction, alignment, lists, indent and line spacing (Paragraph); table, photo and page break
 * (Insert); "All tools" for the rest. Phone: a Material bottom sheet. >= 600 dp: a 375 dp popover under the bar.
 *
 * Reads [EditorState] and writes through [com.xrero.office.editor.chrome.EditorChromeController.format]: one bridge
 * call per tap, never per keystroke. It opens only after __xrEndComposition (a word being composed is committed first,
 * EditorChromeSession.showFormat) and gives the keyboard back on Done / swipe.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FormatSheetHost(session: EditorChromeSession, state: EditorState, wide: Boolean) {
    if (!session.formatShown) return
    val close: (Boolean) -> Unit = { keyboard -> session.closeFormat(keyboard) }
    if (wide) {
        val density = LocalDensity.current
        val top = WindowInsets.statusBars.getTop(density) + with(density) { 56.dp.roundToPx() }
        val side = with(density) { 8.dp.roundToPx() }
        Popup(
            alignment = Alignment.TopEnd,
            offset = IntOffset(-side, top),
            onDismissRequest = { close(true) },
            properties = PopupProperties(focusable = true),
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                tonalElevation = 3.dp,
                shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.width(375.dp).heightIn(max = 560.dp).testTag("xr-fmt-popover"),
            ) {
                FormatSheetContent(session, state, close)
            }
        }
    } else {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
        ModalBottomSheet(
            onDismissRequest = { close(true) },
            sheetState = sheet,
            dragHandle = { ChromeDragHandle() },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.testTag("xr-fmt-sheet"),
        ) {
            FormatSheetContent(session, state, close)
        }
    }
}

private enum class FmtTab { TEXT, PARAGRAPH, INSERT }

/** Style names as the engine stores them (put_Style / asc_onParaStyleName), with labels and a preview size. */
private class StyleChoice(val name: String, val label: Int, val size: Int, val weight: FontWeight)

private val STYLES = listOf(
    StyleChoice("Title", R.string.xrc_style_title, 24, FontWeight.Normal),
    StyleChoice("Heading 1", R.string.xrc_style_h1, 20, FontWeight.SemiBold),
    StyleChoice("Heading 2", R.string.xrc_style_h2, 17, FontWeight.SemiBold),
    StyleChoice("Heading 3", R.string.xrc_style_h3, 15, FontWeight.SemiBold),
    StyleChoice("Normal", R.string.xrc_style_normal, 15, FontWeight.Normal),
)

/** Font sizes the stepper walks through (the ribbon's own list). */
internal val FONT_SIZES = listOf(8.0, 9.0, 10.0, 11.0, 12.0, 14.0, 16.0, 18.0, 20.0, 22.0, 24.0, 26.0, 28.0, 36.0, 48.0, 72.0)

/** The document fonts the app ships (web/fonts-gen), Arabic-capable ones first in Arabic. */
internal object FormatFonts {
    val latin = listOf("Carlito", "Caladea", "Liberation Sans", "Liberation Serif", "Liberation Mono", "Open Sans", "Roboto", "Montserrat", "DejaVu Sans")
    val arabic = listOf("Cairo", "Tajawal", "Amiri", "Noto Naskh Arabic")
    fun families(arabicFirst: Boolean) = if (arabicFirst) arabic + latin else latin + arabic
    fun sample(f: String) = if (f in arabic) "$f  عربي" else f
}

/** Xrero's own eight text colours after Automatic (not an office suite's palette), and five highlights. */
private val COLORS = listOf(
    "000000" to R.string.xrc_colour_black, "595959" to R.string.xrc_colour_grey, "C0392B" to R.string.xrc_colour_red,
    "E67E22" to R.string.xrc_colour_orange, "1E8449" to R.string.xrc_colour_green, "1F7A8C" to R.string.xrc_colour_teal,
    "2E5AAC" to R.string.xrc_colour_blue, "7D3C98" to R.string.xrc_colour_purple,
)
private val HIGHLIGHTS = listOf(
    "FFFF00" to R.string.xrc_colour_yellow, "00FF00" to R.string.xrc_colour_green, "00FFFF" to R.string.xrc_colour_cyan,
    "FF00FF" to R.string.xrc_colour_pink, "D3D3D3" to R.string.xrc_colour_grey,
)

/** Ends the bridge call when no text is selected (can_CopyCut = a non-empty selection): highlight acts on a selection. */
private const val IF_SELECTED =
    "if(!a.can_CopyCut()){if(window.XreroHost)XreroHost.log('format sheet: highlight - nothing selected');return 'ok';}"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FormatSheetContent(session: EditorChromeSession, state: EditorState, close: (Boolean) -> Unit) {
    var tab by rememberSaveable { mutableStateOf(FmtTab.TEXT) }
    val accent = ChromeColors.accent(DocKind.WORD)
    val apply: (String, String) -> Unit = { name, js -> session.controller.format("format sheet", name, js) }
    // A large font size (over 130 %): Done takes a line of its own and the three tabs the sheet's whole width, their
    // names capped at 130 % - at 200 % three names and Done in one row would cut "Paragraph" to "Parag".
    val density = LocalDensity.current
    val large = density.fontScale > MAX_TAB_FONT_SCALE
    val done = @Composable {
        TextButton(onClick = { close(true) }, colors = chromeTextButtonColors(), modifier = Modifier.heightIn(min = 48.dp).testTag("xr-fmt-done")) {
            Text(stringResource(R.string.xrc_done), fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
    Column(Modifier.fillMaxWidth().testTag("xr-fmt")) {
        if (large) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp), horizontalArrangement = Arrangement.End) { done() }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = if (large) 16.dp else 8.dp, top = if (large) 0.dp else 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SingleChoiceSegmentedButtonRow(Modifier.weight(1f).testTag("xr-fmt-tabs")) {
                val tabs = listOf(FmtTab.TEXT to R.string.xrc_fmt_tab_text, FmtTab.PARAGRAPH to R.string.xrc_fmt_tab_paragraph, FmtTab.INSERT to R.string.xrc_fmt_tab_insert)
                val tabDensity = if (large) Density(density.density, MAX_TAB_FONT_SCALE) else density
                tabs.forEachIndexed { i, (t, label) ->
                    SegmentedButton(
                        selected = tab == t,
                        onClick = { tab = t },
                        shape = SegmentedButtonDefaults.itemShape(index = i, count = tabs.size),
                        modifier = Modifier.testTag("xr-fmt-tab-" + t.name.lowercase(Locale.ROOT)),
                        // the fill shows the open tab (as iOS's segmented control): no check mark taking a third of
                        // a phone tab's room, so "Paragraph" stays whole
                        icon = {},
                        label = {
                            CompositionLocalProvider(LocalDensity provides tabDensity) {
                                Text(stringResource(label), maxLines = 1, softWrap = false)
                            }
                        },
                    )
                }
            }
            if (!large) done()
        }
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (tab) {
                FmtTab.TEXT -> TextTab(session, state, accent, apply)
                FmtTab.PARAGRAPH -> ParagraphTab(state, accent, apply)
                FmtTab.INSERT -> InsertTab(session, apply, close)
            }
            HorizontalDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { close(false); session.controller.allTools() }
                    .testTag("xr-fmt-all-tools"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(ChromeIcons.AllTools, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.xrc_all_tools), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun TextTab(session: EditorChromeSession, state: EditorState, accent: androidx.compose.ui.graphics.Color, apply: (String, String) -> Unit) {
    var showFonts by remember { mutableStateOf(false) }
    // styles with live previews
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (s in STYLES) {
            val on = state.style.equals(s.name, ignoreCase = true)          // a file may store "heading 1"
            val label = stringResource(s.label)
            // a tap on the chip that is already on does nothing: the engine's SetParagraphStyle CLEARS the paragraph's
            // formatting when the style is applied a second time
            ChromePill(
                selected = on, label = label, accent = accent,
                tag = "xr-fmt-style-" + s.name.lowercase(Locale.ROOT).replace(" ", ""),
                onClick = { if (!on) apply("style", "if(window.__xrStyle)__xrStyle(${q(s.name)});else a.put_Style(${q(s.name)})") },
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Text(label, fontSize = s.size.sp, fontWeight = s.weight, maxLines = 1, modifier = Modifier.padding(horizontal = 12.dp))
            }
        }
    }
    Card {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { showFonts = !showFonts }
                .testTag("xr-fmt-font"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.xrc_fmt_font), style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.weight(1f))
            Text(state.fontName.ifEmpty { "—" }, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                modifier = Modifier.widthIn(max = 200.dp))
            Icon(if (showFonts) ChromeIcons.Collapse else ChromeIcons.Expand, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showFonts) {
            for (f in FormatFonts.families(arabicFirst = session.ar)) {
                HorizontalDivider()
                val on = state.fontName == f
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(selected = on, role = Role.RadioButton) { apply("font", "a.put_TextPrFontName(${q(f)})") }
                        .semantics { contentDescription = f }
                        .testTag("xr-fmt-font-" + f.lowercase(Locale.ROOT).replace(" ", "")),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(FormatFonts.sample(f), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    if (on) Icon(ChromeIcons.Check, null, tint = accent)
                }
            }
        }
        HorizontalDivider()
        SizeRow(state, apply)
    }
    // B / I / U / S read the same in both languages
    ForceLtr {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChromeToggle(state.bold, stringResource(R.string.xrc_fmt_bold), "xr-fmt-bold", accent, Modifier.weight(1f),
                onClick = { apply("bold", "a.put_TextPrBold(${!state.bold})") }) { Glyph(ChromeIcons.Bold) }
            ChromeToggle(state.italic, stringResource(R.string.xrc_fmt_italic), "xr-fmt-italic", accent, Modifier.weight(1f),
                onClick = { apply("italic", "a.put_TextPrItalic(${!state.italic})") }) { Glyph(ChromeIcons.Italic) }
            ChromeToggle(state.underline, stringResource(R.string.xrc_fmt_underline), "xr-fmt-underline", accent, Modifier.weight(1f),
                onClick = { apply("underline", "a.put_TextPrUnderline(${!state.underline})") }) { Glyph(ChromeIcons.Underline) }
            ChromeToggle(state.strikeout, stringResource(R.string.xrc_fmt_strike), "xr-fmt-strike", accent, Modifier.weight(1f),
                onClick = { apply("strikethrough", "a.put_TextPrStrikeout(${!state.strikeout})") }) { Glyph(ChromeIcons.Strike) }
        }
    }
    SectionLabel(R.string.xrc_fmt_text_colour)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Swatch(null, state.textColor == "auto", stringResource(R.string.xrc_fmt_automatic), "xr-fmt-color-auto", accent) {
            apply("color auto", "var c=new Asc.asc_CColor();c.put_auto(true);a.put_TextColor(c)")
        }
        for ((hex, label) in COLORS) {
            Swatch(hex, state.textColor == hex, stringResource(label), "xr-fmt-color-$hex", accent) {
                apply("color $hex", "a.put_TextColor(new Asc.asc_CColor(${rgbArgs(hex)}))")
            }
        }
    }
    // highlight paints the SELECTED text (the engine's marker on with a colour, applied, off again at once)
    SectionLabel(R.string.xrc_fmt_highlight)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Swatch(null, false, stringResource(R.string.xrc_fmt_no_highlight), "xr-fmt-highlight-none", accent) {
            apply("highlight none", IF_SELECTED + "a.SetMarkerFormat(true,false);a.SetMarkerFormat(false)")
        }
        for ((hex, label) in HIGHLIGHTS) {
            Swatch(hex, false, stringResource(label), "xr-fmt-highlight-$hex", accent) {
                apply("highlight $hex", IF_SELECTED + "a.SetMarkerFormat(true,true,${rgbArgs(hex)});a.SetMarkerFormat(false)")
            }
        }
    }
}

@Composable
private fun SizeRow(state: EditorState, apply: (String, String) -> Unit) {
    val size = state.fontSize
    val down = FONT_SIZES.lastOrNull { it < size } ?: FONT_SIZES.first()
    val up = FONT_SIZES.firstOrNull { it > size } ?: FONT_SIZES.last()
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.xrc_fmt_size), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.weight(1f))
        // mixed or not known yet (0): no step at all - "one step down / up" from nothing would jump to 8 pt
        IconButton(
            onClick = { apply("size ${pt(down)}", "a.put_TextPrFontSize(${pt(down)})") },
            enabled = size > 0 && size > FONT_SIZES.first(),
            modifier = Modifier.testTag("xr-fmt-size-down"),
        ) { Icon(ChromeIcons.Remove, stringResource(R.string.xrc_fmt_smaller)) }
        ForceLtr {
            Text(
                if (size > 0) pt(size) else "—",
                style = ltrText(MaterialTheme.typography.bodyLarge),
                modifier = Modifier.widthIn(min = 44.dp).testTag("xr-fmt-size"),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        IconButton(
            onClick = { apply("size ${pt(up)}", "a.put_TextPrFontSize(${pt(up)})") },
            enabled = size > 0 && size < FONT_SIZES.last(),
            modifier = Modifier.testTag("xr-fmt-size-up"),
        ) { Icon(ChromeIcons.Add, stringResource(R.string.xrc_fmt_larger)) }
    }
}

@Composable
private fun ParagraphTab(state: EditorState, accent: androidx.compose.ui.graphics.Color, apply: (String, String) -> Unit) {
    val rtl = state.direction == EditorState.Direction.RTL
    // the visual edge the paragraph is aligned to: the state is logical, put_PrAlign takes the visual edge
    // (AscCommon.align_Left = 1, align_Center = 2, align_Right = 0, align_Justify = 3)
    val edge = when (state.alignment) {
        EditorState.Alignment.CENTER -> "center"
        EditorState.Alignment.JUSTIFY, EditorState.Alignment.DISTRIBUTED -> "justify"
        EditorState.Alignment.RIGHT -> if (rtl) "left" else "right"
        EditorState.Alignment.LEFT -> if (rtl) "right" else "left"
        EditorState.Alignment.NONE -> ""
    }
    // direction glyphs are never mirrored
    ForceLtr {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChromePill(!rtl, stringResource(R.string.xrc_fmt_ltr), "xr-fmt-ltr", accent, Modifier.weight(1f),
                onClick = { apply("direction ltr", "a.asc_setRtlTextDirection(false)") }) { Glyph(ChromeIcons.Ltr) }
            ChromePill(rtl, stringResource(R.string.xrc_fmt_rtl), "xr-fmt-rtl", accent, Modifier.weight(1f),
                onClick = { apply("direction rtl", "a.asc_setRtlTextDirection(true)") }) { Glyph(ChromeIcons.Rtl) }
        }
    }
    // visual edges: left stays left
    ForceLtr {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((name, value, label) in listOf(
                Triple("left", 1, R.string.xrc_fmt_align_left), Triple("center", 2, R.string.xrc_fmt_align_center),
                Triple("right", 0, R.string.xrc_fmt_align_right), Triple("justify", 3, R.string.xrc_fmt_align_justify),
            )) {
                ChromePill(edge == name, stringResource(label), "xr-fmt-align-$name", accent, Modifier.weight(1f),
                    onClick = { apply("align $name", "a.put_PrAlign($value)") }) {
                    Glyph(
                        when (name) {
                            "left" -> ChromeIcons.AlignLeft
                            "center" -> ChromeIcons.AlignCenter
                            "right" -> ChromeIcons.AlignRight
                            else -> ChromeIcons.AlignJustify
                        },
                    )
                }
            }
        }
    }
    // lists and indent follow the reading direction (their glyphs mirror in Arabic)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val bullet = state.list == EditorState.ListKind.BULLET
        val number = state.list == EditorState.ListKind.NUMBER
        ChromeToggle(bullet, stringResource(R.string.xrc_fmt_bullets), "xr-fmt-bullets", accent, Modifier.weight(1f),
            onClick = { apply("bullets", "a.put_ListTypeCustom('{\"Type\":\"${if (bullet) "remove" else "bullet"}\"}')") }) { Glyph(ChromeIcons.Bullets) }
        ChromeToggle(number, stringResource(R.string.xrc_fmt_numbering), "xr-fmt-numbering", accent, Modifier.weight(1f),
            onClick = { apply("numbering", "a.put_ListTypeCustom('{\"Type\":\"${if (number) "remove" else "number"}\"}')") }) { Glyph(ChromeIcons.Numbering) }
        ChromeToggle(false, stringResource(R.string.xrc_fmt_outdent), "xr-fmt-outdent", accent, Modifier.weight(1f),
            onClick = { apply("outdent", "a.DecreaseIndent()") }) { Glyph(ChromeIcons.Outdent) }
        ChromeToggle(false, stringResource(R.string.xrc_fmt_indent), "xr-fmt-indent", accent, Modifier.weight(1f),
            onClick = { apply("indent", "a.IncreaseIndent()") }) { Glyph(ChromeIcons.Indent) }
    }
    SectionLabel(R.string.xrc_fmt_spacing)
    ForceLtr {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (v in listOf(1.0, 1.15, 1.5, 2.0)) {
                val label = if (v == 1.15) "1.15" else String.format(Locale.ROOT, "%.1f", v)
                ChromePill(
                    abs(state.lineSpacing - v) < 0.001, stringResource(R.string.xrc_fmt_spacing_value, label),
                    "xr-fmt-spacing-" + label.replace(".", ""), accent, Modifier.weight(1f),
                    onClick = { apply("spacing $label", "a.put_PrLineSpacing(Asc.linerule_Auto,$label)") },
                ) { Text(label, style = MaterialTheme.typography.bodyLarge) }
            }
        }
    }
}

@Composable
private fun InsertTab(session: EditorChromeSession, apply: (String, String) -> Unit, close: (Boolean) -> Unit) {
    SectionLabel(R.string.xrc_fmt_table)
    // a 6 x 6 grid: the tapped cell gives columns x rows (columns run with the reading direction); each cell a whole
    // 48 dp target, 8 dp apart (328 dp: the width of a 360 dp phone's sheet)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (r in 1..6) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in 1..6) {
                    val label = stringResource(R.string.xrc_fmt_table_size, c.toString(), r.toString())
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))
                            .clickable(role = Role.Button) { apply("table ${c}x$r", "a.put_Table($c,$r)"); close(false) }
                            .semantics { contentDescription = label }
                            .testTag("xr-fmt-table-${c}x$r"),
                    )
                }
            }
        }
    }
    Card {
        InsertRow(R.string.xrc_fmt_photo, ChromeIcons.Photo, "xr-fmt-photo") {
            // the system photo picker comes up over the editor once the sheet is gone (the engine's own picture
            // path: asc_addImage -> the host's image picker -> document media)
            close(false)
            Handler(Looper.getMainLooper()).postDelayed({ apply("photo", "a.asc_addImage()") }, 500)
        }
        HorizontalDivider()
        InsertRow(R.string.xrc_fmt_page_break, ChromeIcons.PageBreak, "xr-fmt-page-break") {
            apply("page break", "a.put_AddPageBreak()")
            close(false)
        }
    }
}

@Composable
private fun InsertRow(label: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
    }
}

/** A grouped section on the sheet: rows on the lowest surface, 12 dp corners. */
@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 14.dp),
    ) { content() }
}

/** A section's name: a heading for TalkBack, so the sheet can be walked section by section. */
@Composable
private fun SectionLabel(label: Int) {
    Text(
        stringResource(label), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { heading() },
    )
}

/** The format sheet's tab names stop growing at 130 %. */
private const val MAX_TAB_FONT_SCALE = 1.3f

/** 11, 10.5: the size as the engine takes it (Western digits). */
private fun pt(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else String.format(Locale.ROOT, "%s", v)
