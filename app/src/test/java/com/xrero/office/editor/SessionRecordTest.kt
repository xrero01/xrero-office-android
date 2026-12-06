package com.xrero.office.editor

import com.xrero.office.files.Origin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The record a files-layer session comes back from after Android ended the process (review finding "process death"). */
class SessionRecordTest {

    private val copy = SessionRecord(
        key = "own:Report 2.docx", name = "Report 2.docx", mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        origin = Origin.OWN, staged = null, place = "device", persisted = false, at = 1_765_000_000_000,
    )

    @Test
    fun roundTripsEveryField() {
        assertEquals(copy, SessionRecord.decode(copy.encode()))
        val shared = SessionRecord(
            key = "content://com.whatsapp.provider.media/item/42?x=1&y=%20", name = "تقرير\tالربع.docx", mime = "application/octet-stream",
            origin = Origin.READ_ONLY, staged = "/data/user/0/com.xrero.office/files/inbox/1/تقرير.docx",
            place = "com.whatsapp.provider.media", persisted = true, at = 7,
        )
        assertEquals(shared, SessionRecord.decode(shared.encode()))
    }

    @Test
    fun anythingElseIsNoRecord() {
        assertNull(SessionRecord.decode(null))
        assertNull(SessionRecord.decode(""))
        assertNull(SessionRecord.decode("garbage"))
        assertNull(SessionRecord.decode(copy.encode().replace("OWN", "SOMEWHERE")))
        assertNull(SessionRecord.decode(copy.encode().replaceFirst("v1", "v9")))
    }

    @Test
    fun aReadOnlySourceIsResolvedAsNotWritable() {
        assertTrue(copy.toRecent().writable)
        assertFalse(copy.copy(origin = Origin.READ_ONLY).toRecent().writable)
        assertEquals(copy.key, copy.toRecent().key)
    }
}
