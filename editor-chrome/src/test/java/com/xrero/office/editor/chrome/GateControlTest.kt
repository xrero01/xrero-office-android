package com.xrero.office.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.ui.ChromeIcons
import com.xrero.office.editor.chrome.ui.XreroChromeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The gate's own controls: each check of [a11yGate] and [assertInsertGrid] fails on the defect it is there for, and the
 * gate passes a target that is right (an M3 IconButton: 40 dp drawn inside its 48 dp box). The first version of the
 * gate measured Compose's touch bounds, which Compose stretches to 48 dp for any clickable: it passed a 20 dp button,
 * a toolbar action squeezed to its paddings and 5ddc1b4's 48 x 36 dp Insert-grid cells.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class GateControlTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        XreroChromeTheme(false) {
            // centred: nothing near the window edge, so Compose can stretch a small target's touch bounds whole
            Surface(Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() } }
        }
    }

    /** The gate's failure message on what is on screen, null when it passes. */
    private fun gateError(): String? = runCatching { rule.a11yGate("control") }.exceptionOrNull()?.let { it.message ?: it.toString() }

    private fun px(dp: Int) = with(rule.density) { dp.dp.toPx() }

    @Test fun compose_stretches_the_touch_bounds_of_a_20dp_button() {
        show { Box(Modifier.size(20.dp).clickable { }.semantics { contentDescription = "x" }.testTag("b")) }
        val n = rule.onNodeWithTag("b").fetchSemanticsNode()
        assertEquals("its box", px(20), n.size.width.toFloat(), 1f)
        assertTrue("touch bounds ${n.touchBoundsInRoot} (why the first gate could not fail)", n.touchBoundsInRoot.width >= px(48) - 1f)
    }

    @Test fun a_labelled_20dp_button_fails() {
        show { Box(Modifier.size(20.dp).clickable { }.semantics { contentDescription = "x" }) }
        val e = gateError()
        assertTrue("the gate passed a 20 dp button: $e", e != null && "under 48 dp" in e)
    }

    @Test fun an_unlabelled_48dp_button_fails() {
        show { Box(Modifier.size(48.dp).clickable { }) }
        val e = gateError()
        assertTrue("the gate passed a button with no label: $e", e != null && "no spoken label" in e)
    }

    /** The selection toolbar's Italic at 5ddc1b4 (font 200 %): a 48 dp-minimum action squeezed by its row to its paddings. */
    @Test fun an_action_squeezed_to_its_paddings_fails() {
        show {
            Row(Modifier.width(24.dp)) {
                Box(
                    Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(role = Role.Button) { }.padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) { Text("Italic", maxLines = 1, softWrap = false) }
            }
        }
        val e = gateError()
        assertTrue("the gate passed an action squeezed to 24 dp: $e", e != null && "under 48 dp" in e)
    }

    /** One Insert-grid cell as 5ddc1b4 drew it: 48 x 36 dp. */
    @Test fun a_48_by_36dp_cell_fails() {
        show { Box(Modifier.size(width = 48.dp, height = 36.dp).clickable { }.semantics { contentDescription = "1 x 1" }) }
        val e = gateError()
        assertTrue("the gate passed a 48 x 36 dp cell: $e", e != null && "under 48 dp" in e)
    }

    @Test fun a_labelled_m3_icon_button_passes() {
        show { IconButton(onClick = { }, modifier = Modifier.testTag("ok")) { Icon(ChromeIcons.Close, "Close") } }
        assertNull(gateError())
        val n = rule.onNodeWithTag("ok").fetchSemanticsNode()
        assertTrue("an M3 IconButton draws 40 dp (${n.size}) inside its 48 dp box (${n.tapBox()})", n.size.width < px(48) - 1f)
    }

    /** A 6 x 6 grid the way 5ddc1b4 drew it (48 x 36 dp cells, 4 dp apart): the grid check fails it. */
    @Test fun the_5ddc1b4_insert_grid_fails() {
        show { Grid(cellHeight = 36, gap = 4) }
        val e = runCatching { rule.assertInsertGrid("control") }.exceptionOrNull()?.message
        assertTrue("the grid check passed 48 x 36 dp cells 4 dp apart: $e", e != null && "under 48 dp" in e)
    }

    /** 48 dp cells only 4 dp apart: the spacing alone fails. */
    @Test fun a_grid_4dp_apart_fails() {
        show { Grid(cellHeight = 48, gap = 4) }
        val e = runCatching { rule.assertInsertGrid("control") }.exceptionOrNull()?.message
        assertTrue("the grid check passed cells 4 dp apart: $e", e != null && "under 8 dp apart" in e)
    }

    @Test fun the_grid_as_drawn_now_passes() {
        show { Grid(cellHeight = 48, gap = 8) }
        rule.assertInsertGrid("control")
    }

    @Composable
    private fun Grid(cellHeight: Int, gap: Int) {
        Column(verticalArrangement = Arrangement.spacedBy(gap.dp)) {
            for (r in 1..6) Row(horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
                for (c in 1..6) Box(
                    Modifier.size(width = 48.dp, height = cellHeight.dp).background(Color.LightGray)
                        .clickable { }.semantics { contentDescription = "$c x $r" }.testTag("xr-fmt-table-${c}x$r"),
                )
            }
        }
    }
}
