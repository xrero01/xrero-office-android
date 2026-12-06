package com.xrero.office.editor.chrome.ui

import android.graphics.BitmapFactory
import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.DocKind
import com.xrero.office.editor.chrome.EditorChromeHost
import com.xrero.office.editor.chrome.EditorChromeSession
import com.xrero.office.editor.chrome.R
import com.xrero.office.editor.chrome.pdf.PdfPictures
import com.xrero.office.editor.chrome.pdf.PdfToolModel
import com.xrero.office.editor.chrome.pdf.PdfToolModel.Tool

/**
 * The PDF editor's own tool bar (iOS PDFToolBar, plan S7): what people do with a PDF on a phone - highlight,
 * underline, strike out, pen, note; text, check mark, cross, date and a visual signature - two taps away instead of
 * inside the web ribbon. A 56 dp bar at the bottom with a segmented Annotate | Fill & Sign; while a tool is on, Done
 * takes the switch's place and ends it. Every tap is ONE bridge call (__xrPdfTool / __xrPdfAdd / __xrPdfPlace).
 * Pictures are handed to the editor through its own Insert > Image path (EditorBridge.stagePick), so the document
 * keeps them as its own media and saving writes them into the file. Hidden while reading.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PdfToolBar(session: EditorChromeSession, host: EditorChromeHost, wide: Boolean) {
    val model = session.pdfModel
    val c = session.controller
    val compact = !wide
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().testTag("xr-pdf-bar")) {
        Column {
            HorizontalDivider()
            Row(Modifier.height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (model.tool != Tool.NONE) {
                    val doneLabel = stringResource(R.string.xrc_pdf_done_label)
                    Button(
                        onClick = { model.select(Tool.NONE, c) },
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = doneLabel }.testTag("xr-pdf-done"),
                    ) { Text(stringResource(R.string.xrc_done), fontWeight = FontWeight.SemiBold) }
                } else {
                    val setLabel = stringResource(R.string.xrc_pdf_tool_set)
                    // tablet: at least the iOS segment width (176), and every label whole on ONE line. The row sizes
                    // its segments from their MIN intrinsic width, and a Text reports its widest WORD there whatever
                    // softWrap says («تعبئة» of «تعبئة وتوقيع»: wrapped, then clipped). width(IntrinsicSize.Max) on the
                    // label reports (and lays it out at) the whole label's width, so both segments fit the longer one.
                    SingleChoiceSegmentedButtonRow(
                        Modifier.then(if (compact) Modifier else Modifier.widthIn(min = 176.dp))
                            .semantics { contentDescription = setLabel }.testTag("xr-pdf-mode"),
                    ) {
                        val modes = listOf(
                            Triple(PdfToolModel.Mode.ANNOTATE, R.string.xrc_pdf_annotate, ChromeIcons.Highlight),
                            Triple(PdfToolModel.Mode.FILL, R.string.xrc_pdf_fill, ChromeIcons.Signature),
                        )
                        modes.forEachIndexed { i, (m, label, icon) ->
                            val text = stringResource(label)
                            SegmentedButton(
                                selected = model.mode == m,
                                onClick = { model.chooseMode(m) },
                                shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                                modifier = Modifier.semantics { contentDescription = text }.testTag("xr-pdf-mode-" + m.wire),
                                icon = {},
                                label = {
                                    // phone: the two glyphs (labels stay for TalkBack); tablet: the words
                                    // (a word's width is not the label's: the row sizes its two halves from the WHOLE
                                    // label, so "تعبئة وتوقيع" is not cut to one word's room)
                                    if (compact) {
                                        Icon(icon, null, Modifier.size(20.dp))
                                    } else {
                                        Text(
                                            text,
                                            Modifier.width(IntrinsicSize.Max),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (model.mode == PdfToolModel.Mode.ANNOTATE) AnnotateTools(session, compact) else FillTools(session)
                }
            }
        }
    }
    if (session.signatureShown) {
        SignatureSheet(
            arabicTypeface = host.arabicSignatureTypeface(),
            onInsert = { png, aspect, mine ->
                session.signatureShown = false
                if (mine) { model.signatures?.save(png); model.refreshSignature() }
                place(session, "signature", png, widthMm = 45.0, aspect = aspect)
            },
            onCancel = { session.signatureShown = false },
        )
    }
}

@Composable
private fun AnnotateTools(session: EditorChromeSession, compact: Boolean) {
    val model = session.pdfModel
    val c = session.controller
    ToolButton(session, Tool.HIGHLIGHT, ChromeIcons.Highlight, R.string.xrc_pdf_highlight)
    ToolButton(session, Tool.UNDERLINE, ChromeIcons.Underline, R.string.xrc_pdf_underline)
    ToolButton(session, Tool.STRIKE, ChromeIcons.Strike, R.string.xrc_pdf_strike)
    ToolButton(session, Tool.PEN, ChromeIcons.Pen, R.string.xrc_pdf_pen)
    // phone: the Eraser shows only while the pen is on, the Note only while no tool is on, so every tool fits
    if (!compact || model.tool == Tool.PEN || model.tool == Tool.ERASER) {
        ToolButton(session, Tool.ERASER, ChromeIcons.Eraser, R.string.xrc_pdf_eraser)
    }
    if (!compact || model.tool == Tool.NONE) {
        ActionButton(ChromeIcons.Note, R.string.xrc_pdf_note, "xr-pdf-note", on = false) {
            model.select(Tool.NONE, c)
            c.pdfAdd("note") { r -> c.log("pdf bar tap: note -> " + r.text) }
        }
    }
    ColorMenu(session)
}

@Composable
private fun FillTools(session: EditorChromeSession) {
    val model = session.pdfModel
    val c = session.controller
    val ar = session.ar
    ActionButton(ChromeIcons.Text, R.string.xrc_pdf_text, "xr-pdf-text", on = false) {
        c.pdfAdd("text") { r -> c.log("pdf bar tap: text -> " + r.text) }
    }
    ActionButton(ChromeIcons.Check, R.string.xrc_pdf_check, "xr-pdf-check", on = model.placing == "xr-pdf-check") {
        place(session, "check", PdfPictures.mark(cross = false, color = model.inkColor), widthMm = 6.0, aspect = 1.0)
    }
    ActionButton(ChromeIcons.Close, R.string.xrc_pdf_cross, "xr-pdf-cross", on = model.placing == "xr-pdf-cross") {
        place(session, "cross", PdfPictures.mark(cross = true, color = model.inkColor), widthMm = 6.0, aspect = 1.0)
    }
    ActionButton(ChromeIcons.Date, R.string.xrc_pdf_date, "xr-pdf-date", on = model.placing == "xr-pdf-date") {
        PdfPictures.date(ar, model.inkColor)?.let { (png, aspect) -> place(session, "date", png, widthMm = 5 * aspect, aspect = aspect) }
    }
    SignatureButton(session)
}

/** Signature: with a saved "My signature" a menu (insert it = 2 taps, or a new one, or delete it); without, the sheet. */
@Composable
private fun SignatureButton(session: EditorChromeSession) {
    val model = session.pdfModel
    var menu by remember { mutableStateOf(false) }
    Box {
        ActionButton(ChromeIcons.Signature, R.string.xrc_pdf_signature, "xr-pdf-signature", on = model.placing == "xr-pdf-signature") {
            if (model.hasMySignature) menu = true else session.signatureShown = true
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.xrc_pdf_sig_mine)) }, leadingIcon = { Icon(ChromeIcons.Signature, null) },
                onClick = {
                    menu = false
                    val png = model.signatures?.load()
                    val bmp = png?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    if (png == null || bmp == null || bmp.height <= 0) {
                        model.refreshSignature(); session.signatureShown = true
                    } else {
                        place(session, "signature", png, widthMm = 45.0, aspect = bmp.width.toDouble() / bmp.height)
                    }
                },
                modifier = Modifier.testTag("xr-pdf-sig-mine"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.xrc_pdf_sig_new)) }, leadingIcon = { Icon(ChromeIcons.Add, null) },
                onClick = { menu = false; session.signatureShown = true }, modifier = Modifier.testTag("xr-pdf-sig-new"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.xrc_pdf_sig_delete), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(ChromeIcons.Delete, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { menu = false; model.signatures?.delete(); model.refreshSignature() },
                modifier = Modifier.testTag("xr-pdf-sig-delete"),
            )
        }
    }
}

/** The colour dot: six swatches and the opacity, used by the next highlight / line / pen stroke / mark (remembered). */
@Composable
private fun ColorMenu(session: EditorChromeSession) {
    val model = session.pdfModel
    var open by remember { mutableStateOf(false) }
    val swatch = PdfToolModel.SWATCHES.firstOrNull { it.hex == model.color }
    val label = stringResource(R.string.xrc_pdf_colour)
    val value = (swatch?.let { stringResource(it.label) } ?: model.color) + " " + model.opacity + "%"
    Box {
        Box(
            Modifier
                .size(48.dp)
                .clickable(role = Role.Button) { open = true }
                .semantics { contentDescription = label; stateDescription = value }
                .testTag("xr-pdf-color"),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(24.dp).clip(CircleShape)
                    .background(hexColor(model.color).copy(alpha = model.opacity / 100f))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            for (s in PdfToolModel.SWATCHES) {
                DropdownMenuItem(
                    text = { Text(stringResource(s.label)) },
                    leadingIcon = { Box(Modifier.size(20.dp).clip(CircleShape).background(hexColor(s.hex))) },
                    trailingIcon = { if (model.color == s.hex) Icon(ChromeIcons.Check, null) },
                    onClick = { model.setColor(s.hex, session.controller); open = false },
                    modifier = Modifier.testTag("xr-pdf-color-${s.hex}"),
                )
            }
            HorizontalDivider()
            Text(stringResource(R.string.xrc_pdf_opacity), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            for (o in PdfToolModel.OPACITIES) {
                DropdownMenuItem(
                    text = { ForceLtr { Text("$o%") } },
                    trailingIcon = { if (model.opacity == o) Icon(ChromeIcons.Check, null) },
                    onClick = { model.setOpacity(o, session.controller); open = false },
                    modifier = Modifier.testTag("xr-pdf-opacity-$o"),
                )
            }
        }
    }
}

@Composable
private fun ToolButton(session: EditorChromeSession, t: Tool, icon: ImageVector, label: Int) {
    val model = session.pdfModel
    val on = model.tool == t
    ActionButton(icon, label, "xr-pdf-" + t.wire, on = on, selectable = true) {
        model.select(if (on) Tool.NONE else t, session.controller)
    }
}

/** A 24 dp glyph in a 48 dp target; the active tool sits in a 36 dp rounded square in the PDF accent at 15 %. */
@Composable
private fun ActionButton(icon: ImageVector, label: Int, tag: String, on: Boolean, selectable: Boolean = false, onClick: () -> Unit) {
    val accent = ChromeColors.accent(DocKind.PDF)
    val text = stringResource(label)
    Box(
        Modifier
            .size(48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = text; if (selectable) selected = on }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)).background(if (on) accent.copy(alpha = 0.15f) else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            // pen and text glyphs are drawn as they are in both languages
            ForceLtr { Icon(icon, null, tint = if (on) ChromeColors.onTint(accent) else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp)) }
        }
    }
}

/** A picture into the page: staged as the editor's next picker answer, then the editor's own Insert > Image. */
private fun place(session: EditorChromeSession, what: String, png: ByteArray, widthMm: Double, aspect: Double) {
    val model = session.pdfModel
    val c = session.controller
    model.select(Tool.NONE, c)
    val w = widthMm.coerceIn(4.0, 120.0)
    val h = maxOf(3.0, w / maxOf(aspect, 0.05))
    session.bridge.stagePick("$what.png", png)
    model.placing = "xr-pdf-$what"
    c.pdfPlace(what, w, h) { r ->
        if (!r.ok) { session.bridge.clearStagedPick(); model.placing = null }
        c.log("pdf bar tap: place $what -> " + r.text)
    }
}

/**
 * Draw / Type / Image a signature, then insert it as "My signature" (kept on this device only) or once for someone
 * else. Labelled honestly: a picture of a signature, not a certified electronic signature.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignatureSheet(arabicTypeface: Typeface?, onInsert: (ByteArray, Double, Boolean) -> Unit, onCancel: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var source by remember { mutableStateOf(0) }           // 0 draw, 1 type, 2 image
    var mine by remember { mutableStateOf(true) }
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var name by remember { mutableStateOf("") }
    var arabicFont by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            picked = runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } }.getOrNull()
        }
    }
    val scriptFace = if (arabicFont) (arabicTypeface ?: Typeface.SERIF) else Typeface.create("cursive", Typeface.BOLD)
    val canInsert = when (source) {
        0 -> strokes.isNotEmpty()
        1 -> name.isNotBlank()
        else -> picked != null
    }
    fun output(): Pair<ByteArray, Double>? = when (source) {
        0 -> PdfPictures.strokes(strokes.map { s -> s.map { it.x to it.y } })
        1 -> PdfPictures.text(name, scriptFace, 120f, android.graphics.Color.BLACK)
        else -> picked?.let { PdfPictures.photo(it) }
    }
    ModalBottomSheet(onDismissRequest = onCancel, sheetState = sheet, dragHandle = { ChromeDragHandle() }, modifier = Modifier.testTag("xr-sig-sheet")) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.xrc_pdf_signature), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (source == 0) {
                    TextButton(onClick = { strokes.clear(); current = emptyList() }, colors = chromeTextButtonColors(), modifier = Modifier.testTag("xr-sig-clear")) {
                        Text(stringResource(R.string.xrc_sig_clear))
                    }
                }
                TextButton(onClick = onCancel, colors = chromeTextButtonColors(), modifier = Modifier.testTag("xr-sig-cancel")) { Text(stringResource(R.string.xrc_cancel)) }
            }
            Text(
                stringResource(R.string.xrc_sig_label), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().testTag("xr-sig-label"),
            )
            Segments(
                listOf(R.string.xrc_sig_draw, R.string.xrc_sig_type, R.string.xrc_sig_image), source, "xr-sig-source",
            ) { source = it }
            when (source) {
                0 -> {
                    val canvasLabel = stringResource(R.string.xrc_sig_canvas)
                    ForceLtr {
                        Canvas(
                            Modifier
                                .fillMaxWidth()
                                .height(200.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                                .pointerInput(Unit) {
                                    detectDragGestures(
                                        onDragStart = { p -> current = listOf(p) },
                                        onDragEnd = { if (current.isNotEmpty()) strokes.add(current); current = emptyList() },
                                        onDragCancel = { current = emptyList() },
                                    ) { change, _ -> current = current + change.position }
                                }
                                .semantics { contentDescription = canvasLabel }
                                .testTag("xr-sig-canvas"),
                        ) {
                            val y = size.height - 44.dp.toPx()
                            drawLine(Color.Gray.copy(alpha = 0.5f), Offset(24.dp.toPx(), y), Offset(size.width - 24.dp.toPx(), y), 1.dp.toPx())
                            for (s in strokes + listOf(current)) {
                                if (s.isEmpty()) continue
                                val p = Path().apply { moveTo(s[0].x, s[0].y); for (i in 1 until s.size) lineTo(s[i].x, s[i].y) }
                                drawPath(p, Color.Black, style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                            }
                        }
                    }
                }
                1 -> {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it.take(80) }, singleLine = true,
                        label = { Text(stringResource(R.string.xrc_sig_name)) },
                        modifier = Modifier.fillMaxWidth().testTag("xr-sig-name"),
                    )
                    Segments(listOf(R.string.xrc_sig_font_script, R.string.xrc_sig_font_arabic), if (arabicFont) 1 else 0, "xr-sig-font") {
                        arabicFont = it == 1
                    }
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 110.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).testTag("xr-sig-preview"),
                        contentAlignment = Alignment.Center,
                    ) {
                        PdfPictures.text(name.ifBlank { " " }, scriptFace, 120f, android.graphics.Color.BLACK)?.let { (png, _) ->
                            BitmapFactory.decodeByteArray(png, 0, png.size)?.let {
                                Image(it.asImageBitmap(), null, contentScale = ContentScale.Fit, modifier = Modifier.height(90.dp).padding(8.dp))
                            }
                        }
                    }
                }
                else -> {
                    OutlinedButton(
                        onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        colors = chromeOutlinedButtonColors(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("xr-sig-photo"),
                    ) {
                        Icon(ChromeIcons.Photo, null)
                        Text(stringResource(R.string.xrc_sig_photo), modifier = Modifier.padding(start = 8.dp))
                    }
                    picked?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(120.dp)) }
                }
            }
            Segments(listOf(R.string.xrc_sig_mine, R.string.xrc_sig_other), if (mine) 0 else 1, "xr-sig-owner") { mine = it == 0 }
            Text(
                stringResource(if (mine) R.string.xrc_sig_kept else R.string.xrc_sig_once),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = { output()?.let { (png, aspect) -> onInsert(png, aspect, mine) } },
                enabled = canInsert,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("xr-sig-insert"),
            ) { Text(stringResource(R.string.xrc_sig_insert), fontWeight = FontWeight.SemiBold) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Segments(labels: List<Int>, selected: Int, tag: String, onSelect: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag(tag)) {
        labels.forEachIndexed { i, l ->
            SegmentedButton(
                selected = selected == i,
                onClick = { onSelect(i) },
                shape = SegmentedButtonDefaults.itemShape(i, labels.size),
                modifier = Modifier.testTag("$tag-$i"),
                label = { Text(stringResource(l), maxLines = 1) },
            )
        }
    }
}
