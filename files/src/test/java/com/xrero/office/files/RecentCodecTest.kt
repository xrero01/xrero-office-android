package com.xrero.office.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentCodecTest {
    @Test
    fun roundTripKeepsEveryField() {
        val items = listOf(
            RecentItem("own:تقرير\tمالي.docx", "تقرير\tمالي.docx", OfficeFormats.DOCX.mime, 1733400000000, "device", false, true),
            RecentItem(
                "content://com.android.providers.downloads.documents/document/msf%3A42", "Budget 2026.xlsx",
                OfficeFormats.XLSX.mime, 1733400001000, "com.android.providers.downloads.documents", true, false,
            ),
        )
        assertEquals(items, RecentCodec.decode(RecentCodec.encode(items)))
    }

    @Test
    fun unknownOrBrokenInputGivesAnEmptyList() {
        assertTrue(RecentCodec.decode("").isEmpty())
        assertTrue(RecentCodec.decode("something else\nx").isEmpty())
        assertEquals(0, RecentCodec.decode("xr-recents v1\nbroken line\n").size)
    }

    @Test
    fun ownKeysAreRecognised() {
        val own = RecentItem("own:a.docx", "a.docx", OfficeFormats.DOCX.mime, 1, "device", false, true)
        assertTrue(own.isOwn)
        assertEquals(OfficeFormats.DOCX, own.format)
    }
}
