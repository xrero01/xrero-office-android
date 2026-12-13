package com.xrero.office.home

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.xrero.office.settings.LanguageChoice
import com.xrero.office.settings.SettingsTags
import com.xrero.office.shell.XreroOfficeApp
import com.xrero.office.templates.GalleryTags
import com.xrero.office.testing.FakeFiles
import com.xrero.office.testing.FakeLanguage
import com.xrero.office.testing.Fixed
import com.xrero.office.testing.RecordingLauncher
import com.xrero.office.testing.RecordingOutside
import com.xrero.office.testing.showIn
import com.xrero.office.testing.signedOutAccount
import com.xrero.office.testing.testServices
import com.xrero.office.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Home's controls do what they say (plan 9.5 B / B2 / C): every tap reaches the right place with the right file. */
@RunWith(RobolectricTestRunner::class)
class HomeUiTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val files = FakeFiles()
    private val launcher = RecordingLauncher()
    private val outside = RecordingOutside()
    private val language = FakeLanguage()

    private fun home(qualifiers: String = PHONE_EN, openExtra: (@Composable () -> Unit)? = null) {
        val account = signedOutAccount()
        account.startLocalSession("Xrero Test", "test@example.invalid")
        val services = testServices(account, files, launcher, outside)
        compose.showIn(qualifiers) { XreroOfficeApp(services, language, homeOpenExtra = openExtra) }
        compose.onNodeWithTag(HomeTags.HOME).assertExists()
    }

    /** the app's extra Open row (Scan to PDF in a build that ships a scanner; feat/scan, off by default) */
    private var extraTaps = 0
    private val extraRow: @Composable () -> Unit = {
        Text("Extra", Modifier.testTag(EXTRA).clickable { extraTaps++ })
    }

    @Test
    fun aNewTileMakesABlankInTheAppLanguageAndOpensItForEditing() {
        home()
        compose.onNodeWithTag(HomeTags.newTile(FileKind.SPREADSHEET)).performClick()
        compose.waitForIdle()
        assertEquals("blank:cell:en:Spreadsheet", files.asked.first { it.startsWith("blank:") })
        val r = launcher.requests.single()
        assertEquals(OpenOrigin.NEW_BLANK, r.origin)
        assertEquals(FileKind.SPREADSHEET, r.kind)
        assertFalse("new files open for editing", r.readingView)
        assertFalse(r.arabic)
    }

    @Test
    fun inArabicTheBlankIsArabicAndTheEditorIsToldSo() {
        home(PHONE_AR)
        compose.onNodeWithTag(HomeTags.newTile(FileKind.DOCUMENT)).performClick()
        compose.waitForIdle()
        assertEquals("blank:word:ar:مستند", files.asked.first { it.startsWith("blank:") })
        assertTrue(launcher.requests.single().arabic)
    }

    @Test
    fun longPressOffersBlankOrTemplate() {
        home()
        compose.onNodeWithTag(HomeTags.newTile(FileKind.DOCUMENT)).performTouchInput { longClick() }
        compose.onNodeWithTag(HomeTags.NEW_TEMPLATE).performClick()
        // the gallery opens on the documents' templates only
        compose.onNodeWithTag(GalleryTags.template("letter")).assertExists()
        compose.onNodeWithTag(GalleryTags.template("invoice")).assertDoesNotExist()
        compose.onNodeWithTag(GalleryTags.CLOSE).performClick()
        compose.onNodeWithTag(GalleryTags.GALLERY).assertDoesNotExist()
        compose.onNodeWithTag(HomeTags.newTile(FileKind.DOCUMENT)).performTouchInput { longClick() }
        compose.onNodeWithTag(HomeTags.NEW_BLANK).performClick()
        compose.waitForIdle()
        assertEquals(OpenOrigin.NEW_BLANK, launcher.requests.single().origin)
    }

    @Test
    fun theGalleryCopiesATemplateInTheChosenLanguageAndOpensIt() {
        home()
        compose.onNodeWithTag(HomeTags.TEMPLATES).performClick()
        compose.onNodeWithTag(GalleryTags.ALL).assertExists()
        for (t in Fixed.catalog().templates) compose.onNodeWithTag(GalleryTags.template(t.id)).assertExists()
        compose.onNodeWithTag(GalleryTags.category("finance")).performClick()
        compose.onNodeWithTag(GalleryTags.template("letter")).assertDoesNotExist()
        compose.onNodeWithTag(GalleryTags.ALL).performClick()
        compose.onNodeWithTag(GalleryTags.LANG_AR).performClick()
        compose.onNode(hasContentDescription("خطاب رسمي", substring = true) and hasTestTag(GalleryTags.template("letter")))
            .assertExists()
        compose.onNodeWithTag(GalleryTags.template("letter")).performClick()
        compose.waitForIdle()
        assertTrue(files.asked.contains("template:letter:ar"))
        val r = launcher.requests.single()
        assertEquals(OpenOrigin.TEMPLATE, r.origin)
        assertFalse(r.readingView)
        compose.onNodeWithTag(GalleryTags.GALLERY).assertDoesNotExist()
    }

    @Test
    fun aRecentRowOpensForReadingAndAMissingFileIsSaid() {
        home()
        compose.onAllNodesWithTag(HomeTags.RECENT_ROW).onFirst().performClick()
        compose.waitForIdle()
        val r = launcher.requests.single()
        assertEquals(OpenOrigin.RECENT, r.origin)
        assertEquals("Quarterly report.docx", r.name)
        assertTrue("reading view is on by default", r.readingView)

        files.missing += Fixed.recents[1].key
        compose.onNode(hasContentDescription("ميزانية المنزل", substring = true) and hasTestTag(HomeTags.RECENT_ROW))
            .performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(HomeTags.MISSING).assertExists()
        assertTrue(files.asked.contains("remove:" + Fixed.recents[1].key))
        compose.onNodeWithTag(HomeTags.MISSING_OK).performClick()
        assertEquals(1, launcher.requests.size)
    }

    @Test
    fun removeFromRecentCanBeUndone() {
        home()
        compose.onAllNodesWithTag(HomeTags.RECENT_MORE).onFirst().performClick()
        compose.onNodeWithTag(HomeTags.RECENT_SHOW).assertDoesNotExist() // not offered while it cannot work
        compose.onNodeWithTag(HomeTags.RECENT_REMOVE).performClick()
        compose.waitForIdle()
        assertEquals(3, files.recents.value.size)
        compose.onNodeWithTag(HomeTags.UNDO).performClick()
        compose.waitForIdle()
        assertEquals(Fixed.recents, files.recents.value)
        assertTrue(files.asked.contains("restore:" + Fixed.recents[0].key + ":0"))
    }

    @Test
    fun swipingARowRemovesIt() {
        home()
        compose.onAllNodesWithTag(HomeTags.RECENT_SWIPE).onFirst().performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(3, files.recents.value.size)
        compose.onNodeWithTag(HomeTags.UNDO).assertExists()
    }

    @Test
    fun shareGoesThroughTheShareSheet() {
        home()
        compose.onAllNodesWithTag(HomeTags.RECENT_MORE).onFirst().performClick()
        compose.onNodeWithTag(HomeTags.RECENT_SHARE).performClick()
        assertEquals(android.content.Intent.ACTION_CHOOSER, outside.intents.single().action)
    }

    @Test
    fun searchFiltersRecent() {
        home()
        compose.onNodeWithTag(HomeTags.SEARCH).performTextInput("board")
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithTag(HomeTags.RECENT_ROW).fetchSemanticsNodes().size)
        compose.onNodeWithTag(HomeTags.SEARCH_CLEAR).performClick()
        compose.onNodeWithTag(HomeTags.SEARCH).performTextInput("zzz")
        compose.onNodeWithTag(HomeTags.SEARCH_EMPTY).assertExists()
    }

    @Test
    fun theMenuSwitchesLanguageAndReadingViewAndOpensTheRest() {
        home()
        compose.onNodeWithTag(HomeTags.MORE).performClick()
        compose.onNodeWithTag(HomeTags.LANG).performClick()
        compose.onNodeWithTag(HomeTags.LANG_AR).performClick()
        assertEquals(listOf(LanguageChoice.ARABIC), language.set)

        compose.onNodeWithTag(HomeTags.MORE).performClick()
        compose.onNodeWithTag(HomeTags.READING).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(HomeTags.READING).assertExists() // the menu stays open on a switch
        compose.onNodeWithTag(HomeTags.PRIVACY).performClick()
        assertEquals(listOf("https://xrero.com/privacy"), outside.web)

        compose.onNodeWithTag(HomeTags.MORE).performClick()
        compose.onNodeWithTag(HomeTags.FEEDBACK).performClick()
        assertEquals(listOf(context.getString(R.string.xr_feedback_subject)), outside.mail)

        // reading view now off: a Recent file opens for editing
        compose.onAllNodesWithTag(HomeTags.RECENT_ROW).onFirst().performClick()
        compose.waitForIdle()
        assertFalse(launcher.requests.single().readingView)

        compose.onNodeWithTag(HomeTags.MORE).performClick()
        compose.onNodeWithTag(HomeTags.SETTINGS).performClick()
        compose.onNodeWithTag(SettingsTags.SCREEN).assertExists()
        compose.onNodeWithTag(SettingsTags.BACK).performClick()
        compose.onNodeWithTag(HomeTags.MORE).performClick()
        compose.onNodeWithTag(HomeTags.ABOUT).performClick()
        compose.onNodeWithTag(com.xrero.office.settings.AboutTags.VERSION).assertExists()
    }

    @Test
    fun anEmptyRecentInvitesToOpenAFile() {
        files.recents.value.forEach { files.remove(it) }
        home()
        compose.onNodeWithTag(HomeTags.EMPTY).assertExists()
        compose.onNodeWithTag(HomeTags.EMPTY_OPEN).assertExists()
    }

    @Test
    fun tabletsShowTwoPanesWithRecentAsAGrid() {
        home(TABLET_EN)
        compose.onNodeWithTag(HomeTags.PANES).assertExists()
        assertEquals(4, compose.onAllNodesWithTag(HomeTags.RECENT_GRID_ITEM).fetchSemanticsNodes().size)
        compose.onAllNodesWithTag(HomeTags.RECENT_GRID_ITEM).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(OpenOrigin.RECENT, launcher.requests.single().origin)
    }

    /**
     * F-008 / M1 (real-user run 47884478505, tablet B10): a tap on the file's NAME under a tablet Recent card opened
     * nothing - only the card was a button. On iOS the whole cell opens the file. TalkBack still has one stop per file.
     */
    @Test
    fun onTabletsTheNameUnderARecentCardOpensTheFileToo() {
        home(TABLET_EN)
        val card = compose.onAllNodesWithTag(HomeTags.RECENT_GRID_ITEM).onFirst()
        val label = card.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].first()
        // the name's row sits XrSpace.s (8 dp) under the card; its first line is about 12 dp further down
        card.performTouchInput { click(Offset(centerX, height + 20.dp.toPx())) }
        compose.waitForIdle()
        val r = launcher.requests.singleOrNull()
        assertTrue("F-008: a tap on the name under the tablet Recent card '$label' opened nothing", r != null)
        assertEquals(OpenOrigin.RECENT, r!!.origin)
        assertTrue("the card's own file opened ($label / ${r.name})", label.startsWith(r.name.substringBeforeLast('.') + ", "))
        val name = label.substringBefore(", ") + ", "
        val stops = compose.onAllNodes(hasClickAction() and hasContentDescription(name, substring = true))
        assertEquals("TalkBack: one stop per file (the card)", 1, stops.fetchSemanticsNodes().size)
    }

    @Test
    fun withoutAnExtraRowOpenEndsWithOpenAPdf() {
        home()
        compose.onNodeWithTag(HomeTags.PDF).assertExists()
        compose.onNodeWithTag(EXTRA).assertDoesNotExist()
    }

    @Test
    fun theAppsExtraRowComesRightAfterOpenAPdfAndWorks() {
        home(openExtra = extraRow)
        val pdf = compose.onNodeWithTag(HomeTags.PDF).fetchSemanticsNode().boundsInRoot
        val extra = compose.onNodeWithTag(EXTRA).fetchSemanticsNode().boundsInRoot
        assertTrue("the extra row is below Open a PDF ($pdf, $extra)", extra.top >= pdf.bottom)
        compose.onNodeWithTag(EXTRA).performClick()
        compose.waitForIdle()
        assertEquals(1, extraTaps)
    }

    @Test
    fun onTabletsTheExtraRowIsInTheOpenPane() {
        home(TABLET_EN, openExtra = extraRow)
        compose.onNodeWithTag(HomeTags.PANES).assertExists()
        compose.onNodeWithTag(EXTRA).assertExists()
    }

    /**
     * Tablet Recent grid (review round 2, ui-screenshots of run 49080946979): the name / date column is clipped to a
     * 12 dp rounded shape and its text sat flush with that edge, so the corners cut the first glyph in EN ('Tenancy',
     * '8:00', 'Dec 4') and the last one in AR. Every name and detail line must sit at least 2 dp inside the column.
     */
    @Test
    fun onTabletsRecentNamesAndDatesSitInsideTheirRoundedCaption() = captionInsets(TABLET_EN)

    @Test
    fun onArabicTabletsRecentNamesAndDatesSitInsideTheirRoundedCaption() = captionInsets(TABLET_AR)

    private fun captionInsets(qualifiers: String) {
        home(qualifiers)
        val min = 2f * context.resources.displayMetrics.density - 0.5f
        val cols = compose.onAllNodesWithTag(HomeTags.RECENT_GRID_CAPTION, useUnmergedTree = true).fetchSemanticsNodes()
        val names = compose.onAllNodesWithTag(HomeTags.RECENT_GRID_NAME, useUnmergedTree = true).fetchSemanticsNodes()
        val details = compose.onAllNodesWithTag(HomeTags.RECENT_GRID_DETAIL, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(4, cols.size)
        assertEquals(cols.size, names.size)
        assertEquals(cols.size, details.size)
        cols.indices.forEach { i ->
            val c = cols[i].boundsInRoot
            val n = names[i].boundsInRoot
            val d = details[i].boundsInRoot
            val why = "$qualifiers item $i: caption $c, name $n, detail $d (min inset $min px)"
            assertTrue("name flush with the caption's start/end edge - $why", n.left - c.left >= min && c.right - n.right >= min)
            assertTrue("detail flush with the caption's start/end edge - $why", d.left - c.left >= min && c.right - d.right >= min)
            assertTrue("name flush with the caption's top - $why", n.top - c.top >= min)
            assertTrue("detail flush with the caption's bottom - $why", c.bottom - d.bottom >= min)
        }
    }

    /**
     * Arabic at 200 % font (ui-screenshots ar-font-2.0/03-home.png of run 49080946979): the New tiles cut their names to
     * 'عرض تقد…' and 'جدول بيان..' - the word that says what the button makes was gone. No tile name may end in an
     * ellipsis.
     */
    @Test
    fun atDoubleFontTheArabicNewTilesShowTheirWholeName() {
        val account = signedOutAccount()
        account.startLocalSession("Xrero Test", "test@example.invalid")
        val services = testServices(account, files, launcher, outside)
        compose.showIn(PHONE_AR, fontScale = 2f) { XreroOfficeApp(services, language) }
        FileKind.entries.filter { kind ->
            compose.onAllNodesWithTag(HomeTags.newTile(kind)).fetchSemanticsNodes().isNotEmpty()
        }.also { assertEquals(3, it.size) }.forEach { kind ->
            val node = compose.onNodeWithTag(HomeTags.newTileName(kind), useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            val t = layouts.single()
            val cut = (0 until t.lineCount).any { t.isLineEllipsized(it) }
            assertFalse(
                "the ${kind.id} tile's name '${t.layoutInput.text}' is cut at 200 % font: ${t.lineCount} line(s), " +
                    "ellipsis=$cut, maxLines=${t.layoutInput.maxLines}, size=${t.size}, " +
                    "text height=${t.multiParagraph.height}, overflow=${t.hasVisualOverflow}",
                // only the ellipsis: TextLayoutResult.hasVisualOverflow / didOverflowWidth are true for an uncut
                // right-to-left word too ('مستند', 1 line, no ellipsis: proof run 49139071235)
                cut,
            )
        }
    }

    companion object {
        const val EXTRA = "xr-test-home-open-extra"
        const val PHONE_EN = "en-rUS-ldltr-w411dp-h891dp-port-notnight-xhdpi"
        const val PHONE_AR = "ar-ldrtl-w411dp-h891dp-port-notnight-xhdpi"
        const val TABLET_EN = "en-rUS-ldltr-w1280dp-h800dp-land-notnight-hdpi"
        const val TABLET_AR = "ar-ldrtl-w1280dp-h800dp-land-notnight-hdpi"
    }
}
