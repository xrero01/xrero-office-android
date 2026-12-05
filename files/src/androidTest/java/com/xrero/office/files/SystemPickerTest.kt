package com.xrero.office.files

import android.content.Intent
import android.provider.DocumentsContract
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xrero.office.files.Support.context
import com.xrero.office.files.Support.instrumentation
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * The real system picker (DocumentsUI) lists "Xrero Office" (Arabic: «إكسريرو أوفيس») as a place and shows the files in it: what a user sees
 * in "Open from" of any app, and in the Files app.
 */
@RunWith(AndroidJUnit4::class)
class SystemPickerTest {
    private val device get() = UiDevice.getInstance(instrumentation)
    private val documentsUi = Pattern.compile("com\\.(google\\.)?android\\.documentsui")

    @Before
    fun setUp() {
        Support.cleanSlate()
        XreroDocuments.create(context, "Picker check", OfficeFormats.DOCX, Support.docxWithThumbnail("picker"), "Document")
        device.pressHome()
    }

    @After
    fun tearDown() {
        repeat(3) { device.pressBack() }
        device.pressHome()
    }

    @Test
    fun xreroOfficeIsAPlaceInTheSystemPicker_andShowsItsFiles() {
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(pick)
        assertTrue("the system picker did not open", device.wait(Until.hasObject(By.pkg(documentsUi)), 20_000))

        // the root's title in the device's language ("Xrero Office", «إكسريرو أوفيس» in Arabic)
        val root = By.text(context.getString(R.string.files_root_title))
        var found = device.wait(Until.hasObject(root), 4_000)
        if (!found) {
            // phones keep the places in a drawer
            val toggle = device.findObject(By.desc(Pattern.compile("(?i).*(show roots|navigation drawer|open drawer).*")))
            Log.i(Support.TAG, "drawer toggle: ${toggle != null}")
            toggle?.click()
            found = device.wait(Until.hasObject(root), 8_000)
        }
        assertTrue("\"Xrero Office\" is not a place in the system picker", found)

        repeat(2) { device.pressBack() }

        // the picker opened at the Xrero Office folder (as Save As does) lists its files. Opened by its location
        // rather than by a tap on the place: on API 36 the tap on the Recent screen's app row was not taken (CI run
        // 47558899141); what this checks is the listing, not the system's own tap handling.
        val atFolder = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, XreroDocumentsProvider.rootDocumentUri(context))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(atFolder)
        assertTrue("the system picker did not open", device.wait(Until.hasObject(By.pkg(documentsUi)), 20_000))
        val file = By.text(Pattern.compile("Picker check(\\.docx)?"))
        assertTrue("the file in Xrero Office is not listed", device.wait(Until.hasObject(file), 15_000))
    }
}
