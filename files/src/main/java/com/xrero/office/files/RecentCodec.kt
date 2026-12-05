package com.xrero.office.files

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * One Recent row (port of iOS RecentFiles.Item).
 *
 * @property key `own:<path relative to the Xrero Office folder>` for the app's own files, else the content URI.
 * @property place "device" for the app's own folder, else the content authority (worded at render time).
 * @property persisted the app holds a persisted URI permission (survives reboot); false: a grant that ends at reboot.
 * @property writable the app may write the file in place.
 */
data class RecentItem(
    val key: String,
    val name: String,
    val mime: String,
    val openedAt: Long,
    val place: String,
    val persisted: Boolean,
    val writable: Boolean,
) {
    val isOwn: Boolean get() = key.startsWith(OWN_PREFIX)
    val format: OfficeFormat? get() = OfficeFormats.detect(name, mime)

    companion object {
        const val OWN_PREFIX = "own:"
        const val PLACE_DEVICE = "device"
    }
}

/** The Recent list on disk: a versioned, line-based, percent-encoded text file. Pure Kotlin: unit-tested. */
object RecentCodec {
    private const val HEADER = "xr-recents v1"

    fun encode(items: List<RecentItem>): String = buildString {
        append(HEADER).append('\n')
        for (i in items) {
            append(listOf(i.key, i.name, i.mime, i.openedAt.toString(), i.place, flag(i.persisted), flag(i.writable))
                .joinToString("\t") { enc(it) })
            append('\n')
        }
    }

    fun decode(text: String): List<RecentItem> {
        val lines = text.split('\n')
        if (lines.firstOrNull() != HEADER) return emptyList()
        return lines.drop(1).mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            val f = line.split('\t').map { dec(it) }
            if (f.size < 7) return@mapNotNull null
            val at = f[3].toLongOrNull() ?: return@mapNotNull null
            RecentItem(f[0], f[1], f[2], at, f[4], f[5] == "1", f[6] == "1")
        }
    }

    private fun flag(b: Boolean) = if (b) "1" else "0"
    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String): String = URLDecoder.decode(s, "UTF-8")
}
