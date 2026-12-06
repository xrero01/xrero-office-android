package com.xrero.office.editor

import android.content.Context
import android.net.Uri
import android.util.Log
import com.xrero.office.files.FileRef
import com.xrero.office.files.OfficeFormats
import com.xrero.office.files.Origin
import com.xrero.office.files.RecentFiles
import com.xrero.office.files.RecentItem
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What an open document's files-layer session needs to come back after Android ended the process while the editor
 * was in the background (the token's [com.xrero.office.files.DocumentSession] lives only in memory, EditorSessions):
 * the document it CURRENTLY writes to - after a copy on the first edit or a failed save in place, the copy in
 * "Xrero Office", not the source the editor was opened with. Pure Kotlin codec: unit-tested.
 */
data class SessionRecord(
    /** the Recent key: `own:<relative path>` or the content URI */
    val key: String,
    val name: String,
    val mime: String,
    val origin: Origin,
    /** an app-private copy a READ_ONLY source was read from (its grant ended with the hand-over) */
    val staged: String?,
    val place: String,
    val persisted: Boolean,
    /** when it was written (old records are dropped) */
    val at: Long,
) {
    fun encode(): String = listOf(VERSION, key, name, mime, origin.name, staged ?: "", place, if (persisted) "1" else "0", at.toString())
        .joinToString("\t") { URLEncoder.encode(it, "UTF-8") }

    /** The row RecentFiles.resolve reads the document's current access from. */
    fun toRecent(): RecentItem = RecentItem(
        key = key, name = name, mime = mime, openedAt = at, place = place, persisted = persisted,
        writable = origin != Origin.READ_ONLY,
    )

    companion object {
        private const val VERSION = "xr-session v1"

        fun of(ref: FileRef, now: Long = System.currentTimeMillis()) = SessionRecord(
            key = ref.key, name = ref.name, mime = ref.mime, origin = ref.origin, staged = ref.staged?.path,
            place = ref.place, persisted = ref.persisted, at = now,
        )

        fun decode(s: String?): SessionRecord? {
            if (s.isNullOrEmpty()) return null
            val f = s.split('\t').map { URLDecoder.decode(it, "UTF-8") }
            if (f.size != 9 || f[0] != VERSION || f[1].isEmpty()) return null
            val origin = Origin.entries.firstOrNull { it.name == f[4] } ?: return null
            return SessionRecord(
                key = f[1], name = f[2], mime = f[3], origin = origin, staged = f[5].ifEmpty { null }, place = f[6],
                persisted = f[7] == "1", at = f[8].toLongOrNull() ?: 0L,
            )
        }
    }
}

/**
 * The records of the editors that are open, by their session token, in the app's private preferences: written when an
 * editor opens and each time its document moves to a copy, dropped when the editor finishes. (The activity's saved
 * state holds the same record; this one is also current when the copy was made after the state was saved - the
 * ON_STOP save runs on while Android takes the state.)
 */
class SessionMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("xr-editor-sessions", Context.MODE_PRIVATE)

    fun remember(token: String, ref: FileRef) {
        val now = System.currentTimeMillis()
        val e = prefs.edit().putString(token, SessionRecord.of(ref, now).encode())
        // records of editors that never finished (the task was swiped away) go after a week
        for ((k, v) in prefs.all) {
            if (k == token) continue
            val r = SessionRecord.decode(v as? String)
            if (r == null || now - r.at > MAX_AGE_MS) e.remove(k)
        }
        e.apply()
    }

    fun recall(token: String): SessionRecord? = SessionRecord.decode(prefs.getString(token, null))

    fun forget(token: String) {
        prefs.edit().remove(token).apply()
    }

    companion object {
        private const val TAG = "XrEditor"
        private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        /**
         * The document of [record] as it is now, or null when it is gone or can no longer be read: the app's own file
         * (the copy) in place, another app's file through the grant the app still holds (RecentFiles.resolve, the
         * same as a Recent row), a staged copy of a read-only source as it was.
         */
        fun rebuild(context: Context, record: SessionRecord): FileRef? = try {
            val staged = record.staged?.let { File(it) }
            if (record.origin == Origin.READ_ONLY && staged != null && staged.isFile) {
                OfficeFormats.detect(record.name, record.mime)?.let { format ->
                    FileRef(
                        key = record.key, name = record.name, format = format, origin = Origin.READ_ONLY,
                        uri = Uri.parse(record.key), staged = staged, place = record.place,
                    )
                }
            } else {
                RecentFiles.get(context).resolve(record.toRecent())?.let { ref ->
                    // never more access than the session had: a source that was read-only stays read-only
                    if (record.origin == Origin.READ_ONLY && ref.origin != Origin.READ_ONLY) ref.copy(origin = Origin.READ_ONLY) else ref
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "session not rebuilt: $e")
            null
        }
    }
}
