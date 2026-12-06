package com.xrero.office.templates

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xrero.office.design.KindIcon
import com.xrero.office.design.WidthClass
import com.xrero.office.design.XrShape
import com.xrero.office.design.XrSpace
import com.xrero.office.home.FileKind
import com.xrero.office.ui.R

/** Test tags of the gallery (docs/qa/controls.json): chips and cards carry the manifest's own ids. */
object GalleryTags {
    const val GALLERY = "xr-templates"
    const val CLOSE = "xr-templates-close"
    const val LANG_EN = "xr-templates-lang-en"
    const val LANG_AR = "xr-templates-lang-ar"
    const val EMPTY = "xr-templates-empty"
    const val ALL = "xr-tpl-cat-all"
    fun category(id: String) = "xr-tpl-cat-$id"
    fun template(id: String) = "xr-tpl-$id"
}

/**
 * The template gallery (plan 9.5 C; iOS TemplateGalleryView): a full-screen dialog on phones, a large dialog on
 * tablets. Category chips from gallery.json, the templates' own EN | ع language switch (independent of the
 * interface language), a grid of drawn first-page previews; a tap copies the template into "Xrero Office" and opens
 * it ([onPick] with the chosen language). [kind] narrows it to one kind (the New tile's "From a template…").
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TemplateGalleryDialog(
    catalog: TemplateCatalog,
    initialLang: String,
    kind: FileKind?,
    busy: Boolean,
    onPick: (GalleryTemplate, String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val width = WidthClass.of(maxWidth)
            val compact = width == WidthClass.COMPACT
            Surface(
                modifier = if (compact) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.widthIn(max = 960.dp).heightIn(max = 800.dp).padding(XrSpace.xl)
                }.semantics { testTagsAsResourceId = true },
                shape = if (compact) RectangleShape else MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = if (compact) 0.dp else 6.dp,
            ) {
                TemplateGallery(catalog, initialLang, kind, busy, onPick, onDismiss)
            }
        }
    }
}

/** The gallery's content (also the screenshot tests' subject, without a dialog window around it). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplateGallery(
    catalog: TemplateCatalog,
    initialLang: String,
    kind: FileKind?,
    busy: Boolean,
    onPick: (GalleryTemplate, String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var lang by rememberSaveable { mutableStateOf(if (initialLang == "ar") "ar" else "en") }
    var category by rememberSaveable { mutableStateOf(TemplateCatalog.ALL) }
    val ofKind = if (kind == null) catalog.templates else catalog.templates.filter { it.kind == kind }
    val categories = catalog.categories.filter { c -> ofKind.any { it.category == c.id } }
    val shown = if (category == TemplateCatalog.ALL) ofKind else ofKind.filter { it.category == category }

    Column(modifier.fillMaxSize().testTag(GalleryTags.GALLERY)) {
        TopAppBar(
            title = { Text(stringResource(R.string.xr_home_templates)) },
            navigationIcon = {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag(GalleryTags.CLOSE)) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.xr_close))
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
        )
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = when (WidthClass.of(maxWidth)) {
                WidthClass.COMPACT -> 2
                WidthClass.MEDIUM -> 3
                WidthClass.EXPANDED -> 4
            }
            val margin = XrSpace.margin(WidthClass.of(maxWidth))
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                contentPadding = PaddingValues(start = margin, end = margin, bottom = XrSpace.xl),
                horizontalArrangement = Arrangement.spacedBy(XrSpace.m),
                verticalArrangement = Arrangement.spacedBy(XrSpace.l),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(XrSpace.s)) {
                        LanguageSwitch(lang) { lang = it }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(XrSpace.s),
                        ) {
                            CategoryChip(stringResource(R.string.xr_tpl_all), category == TemplateCatalog.ALL, GalleryTags.ALL) {
                                category = TemplateCatalog.ALL
                            }
                            categories.forEach { c ->
                                CategoryChip(c.name.text(lang), category == c.id, GalleryTags.category(c.id)) {
                                    category = c.id
                                }
                            }
                        }
                    }
                }
                if (shown.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            stringResource(R.string.xr_tpl_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = XrSpace.xl).testTag(GalleryTags.EMPTY),
                        )
                    }
                }
                items(shown, key = { it.id }) { t ->
                    TemplateCard(t, lang, enabled = !busy) { onPick(t, lang) }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        stringResource(R.string.xr_tpl_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = XrSpace.s),
                    )
                }
            }
            if (busy) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
    }
}

@Composable
private fun LanguageSwitch(lang: String, onChange: (String) -> Unit) {
    val label = stringResource(R.string.xr_tpl_language)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XrSpace.m)) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SingleChoiceSegmentedButtonRow(Modifier.width(160.dp)) {
            val options = listOf(
                Triple("en", R.string.xr_tpl_lang_en_short, GalleryTags.LANG_EN),
                Triple("ar", R.string.xr_tpl_lang_ar_short, GalleryTags.LANG_AR),
            )
            options.forEachIndexed { i, (code, short, tag) ->
                val spoken = stringResource(if (code == "en") R.string.xr_lang_english else R.string.xr_lang_arabic)
                SegmentedButton(
                    selected = lang == code,
                    onClick = { onChange(code) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                    modifier = Modifier.heightIn(min = XrSpace.touch).testTag(tag)
                        .semantics { contentDescription = "$label: $spoken" },
                    icon = {},
                ) {
                    Text(stringResource(short))
                }
            }
        }
    }
}

@Composable
private fun CategoryChip(text: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text) },
        shape = XrShape.Chip,
        modifier = Modifier.heightIn(min = XrSpace.touch).testTag(tag),
    )
}

@Composable
private fun TemplateCard(t: GalleryTemplate, lang: String, enabled: Boolean, onClick: () -> Unit) {
    val name = t.name(lang)
    val label = stringResource(R.string.xr_tpl_card, name, t.kind.ext)
    val hint = stringResource(R.string.xr_tpl_pick_hint)
    Column(
        Modifier
            .testTag(GalleryTags.template(t.id))
            .clickable(enabled = enabled, onClickLabel = hint, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics { contentDescription = label }
            .padding(XrSpace.xs),
        verticalArrangement = Arrangement.spacedBy(XrSpace.s),
    ) {
        Surface(
            shape = XrShape.Thumbnail,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TemplateThumbnail(t.thumbnail, lang, name, Modifier.fillMaxWidth())
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XrSpace.s)) {
            KindIcon(t.kind, 20.dp)
            Text(
                name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Box(Modifier.padding(start = 28.dp)) {
            Text(
                "\u2066.${t.kind.ext}\u2069",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.size(0.dp))
    }
}
