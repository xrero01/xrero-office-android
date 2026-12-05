package com.xrero.office.files

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.files.Support.context
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/**
 * The private inbox (copies of handed-over files whose grant could not be kept) takes at most 300 MB per file: a
 * larger one is refused before anything is written to the device, so a huge or endless source cannot fill it.
 */
@RunWith(AndroidJUnit4::class)
class InboxTest {
    @Before
    fun setUp() {
        Inbox.dir(context).deleteRecursively()
    }

    /** A content URI this app can read (its own share cache) holding `bytes`. */
    private fun source(bytes: ByteArray): Uri =
        ShareOut.uriFor(context, ShareOut.stage(context, "Source.docx", OfficeFormats.DOCX, bytes))

    private fun inboxIsEmpty() = Inbox.dir(context).listFiles().isNullOrEmpty()

    @Test
    fun aFileUnderTheCap_isStagedWhole() {
        val bytes = Support.docxWithThumbnail("inbox " + System.nanoTime())
        val staged = Inbox.stage(context, source(bytes), "Small.docx", bytes.size.toLong())
        assertTrue(Inbox.isInbox(context, staged))
        assertArrayEquals(bytes, staged.readBytes())
    }

    @Test
    fun aFileSaidToBeLargerThan300MB_isRefusedBeforeAnythingIsCopied() {
        val e = assertThrows(IOException::class.java) {
            Inbox.stage(context, source("small".toByteArray()), "Big.docx", 300L * 1024 * 1024 + 1)
        }
        assertTrue("refused for another reason: ${e.message}", e.message.orEmpty().contains("too large"))
        assertTrue("something was left in the inbox", inboxIsEmpty())
    }
}
