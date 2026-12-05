package com.xrero.office.editor.chrome.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.rounded.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.KeyboardTab
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.FormatTextdirectionLToR
import androidx.compose.material.icons.automirrored.rounded.FormatTextdirectionRToL
import androidx.compose.material.icons.automirrored.rounded.WrapText
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.rounded.FormatAlignJustify
import androidx.compose.material.icons.rounded.FormatAlignLeft
import androidx.compose.material.icons.rounded.FormatAlignRight
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.FormatStrikethrough
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Backspace
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.ModeComment
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.TextFormat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Every glyph the chrome draws, in one place (Material Symbols Rounded via material-icons-extended; R8 keeps only
 * these). Arrows, back, undo / redo, list and indent glyphs are AutoMirrored: they flip in right-to-left layouts.
 * Never mirrored (plan §9.4): digits, check marks, the play glyph, B / I / U / S, alignment pills (visual edges,
 * drawn inside a forced left-to-right row), text-direction glyphs.
 */
object ChromeIcons {
    val Back: ImageVector get() = Icons.AutoMirrored.Rounded.ArrowBack
    val Undo: ImageVector get() = Icons.AutoMirrored.Rounded.Undo
    val Redo: ImageVector get() = Icons.AutoMirrored.Rounded.Redo
    val More: ImageVector get() = Icons.Rounded.MoreVert
    val Format: ImageVector get() = Icons.Rounded.TextFormat
    val Present: ImageVector get() = Icons.Rounded.PlayArrow
    val Find: ImageVector get() = Icons.Rounded.Search
    val Save: ImageVector get() = Icons.Rounded.Save
    val Share: ImageVector get() = Icons.Rounded.Share
    val Export: ImageVector get() = Icons.Rounded.FileUpload
    val Info: ImageVector get() = Icons.Rounded.Info
    val About: ImageVector get() = Icons.Outlined.Info
    val Language: ImageVector get() = Icons.Rounded.Language
    val Account: ImageVector get() = Icons.Rounded.AccountCircle
    val AllTools: ImageVector get() = Icons.Rounded.Tune
    val Reading: ImageVector get() = Icons.AutoMirrored.Rounded.MenuBook
    val Rename: ImageVector get() = Icons.Rounded.DriveFileRenameOutline
    val Duplicate: ImageVector get() = Icons.Rounded.ContentCopy
    val Move: ImageVector get() = Icons.Rounded.Folder
    val Check: ImageVector get() = Icons.Rounded.Check
    val Close: ImageVector get() = Icons.Rounded.Close
    val Add: ImageVector get() = Icons.Rounded.Add
    val Remove: ImageVector get() = Icons.Rounded.Remove
    val Delete: ImageVector get() = Icons.Rounded.Delete
    val Expand: ImageVector get() = Icons.Rounded.KeyboardArrowDown
    val Collapse: ImageVector get() = Icons.Rounded.KeyboardArrowUp
    val Forward: ImageVector get() = Icons.AutoMirrored.Rounded.KeyboardArrowRight
    val Backward: ImageVector get() = Icons.AutoMirrored.Rounded.KeyboardArrowLeft
    // format
    val Bold: ImageVector get() = Icons.Rounded.FormatBold
    val Italic: ImageVector get() = Icons.Rounded.FormatItalic
    val Underline: ImageVector get() = Icons.Rounded.FormatUnderlined
    val Strike: ImageVector get() = Icons.Rounded.FormatStrikethrough
    // direction glyphs are drawn inside a forced left-to-right row (never mirrored)
    val Ltr: ImageVector get() = Icons.AutoMirrored.Rounded.FormatTextdirectionLToR
    val Rtl: ImageVector get() = Icons.AutoMirrored.Rounded.FormatTextdirectionRToL
    // alignment pills are VISUAL edges (drawn in a forced left-to-right row): the plain, never-mirrored glyphs
    @Suppress("DEPRECATION") val AlignLeft: ImageVector get() = Icons.Rounded.FormatAlignLeft
    val AlignCenter: ImageVector get() = Icons.Rounded.FormatAlignCenter
    @Suppress("DEPRECATION") val AlignRight: ImageVector get() = Icons.Rounded.FormatAlignRight
    @Suppress("DEPRECATION") val AlignJustify: ImageVector get() = Icons.Rounded.FormatAlignJustify
    val Bullets: ImageVector get() = Icons.AutoMirrored.Rounded.FormatListBulleted
    val Numbering: ImageVector get() = Icons.Rounded.FormatListNumbered
    val Outdent: ImageVector get() = Icons.AutoMirrored.Rounded.FormatIndentDecrease
    val Indent: ImageVector get() = Icons.AutoMirrored.Rounded.FormatIndentIncrease
    val Table: ImageVector get() = Icons.Rounded.TableChart
    val Photo: ImageVector get() = Icons.Rounded.Image
    val PageBreak: ImageVector get() = Icons.AutoMirrored.Rounded.WrapText
    // sheets
    val Sum: ImageVector get() = Icons.Rounded.Functions
    val NextCell: ImageVector get() = Icons.AutoMirrored.Rounded.KeyboardTab
    val HideKeyboard: ImageVector get() = Icons.Rounded.KeyboardHide
    // slides
    val Visible: ImageVector get() = Icons.Rounded.Visibility
    val Hidden: ImageVector get() = Icons.Rounded.VisibilityOff
    // pdf
    // a marker over a line (Material's "highlight" glyph is a torch, wrong for a highlighter)
    val Highlight: ImageVector get() = Icons.Rounded.BorderColor
    val Pen: ImageVector get() = Icons.Rounded.Edit
    @Suppress("DEPRECATION") val Eraser: ImageVector get() = Icons.Rounded.Backspace
    val Note: ImageVector get() = Icons.Rounded.ModeComment
    val Text: ImageVector get() = Icons.Rounded.TextFields
    val Date: ImageVector get() = Icons.Rounded.CalendarToday
    val Signature: ImageVector get() = Icons.Rounded.Gesture
}
