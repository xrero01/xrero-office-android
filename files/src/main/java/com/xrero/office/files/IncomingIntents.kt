package com.xrero.office.files

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat

/**
 * Reads what another app handed over: VIEW / EDIT (the file in `data`), SEND (one EXTRA_STREAM) and SEND_MULTIPLE
 * (a list of EXTRA_STREAM). ClipData items are read as well (the system moves streams there to carry the grants).
 *
 * Only content:// URIs are accepted. A file:// URI is refused: no other app may send one since Android 7, and an
 * app that still did could point it at this app's private files (an account session, another document) to have them
 * copied into the visible "Xrero Office" folder.
 */
object IncomingIntents {
    data class Item(val uri: Uri, val mimeHint: String?)

    fun source(intent: Intent): OpenRequest.Source? = when (intent.action) {
        Intent.ACTION_VIEW -> OpenRequest.Source.VIEW
        Intent.ACTION_EDIT -> OpenRequest.Source.EDIT
        Intent.ACTION_SEND -> OpenRequest.Source.SEND
        Intent.ACTION_SEND_MULTIPLE -> OpenRequest.Source.SEND_MULTIPLE
        else -> null
    }

    /** The URIs in the intent, in order, without duplicates (all schemes: [accepted] filters them). */
    fun items(intent: Intent): List<Item> {
        val type = intent.type
        val out = LinkedHashMap<Uri, Item>()
        when (intent.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data?.let { out[it] = Item(it, type) }
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { out[it] = Item(it, type) }
                clipUris(intent, type, out)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.forEach { u -> if (u != null && u !in out) out[u] = Item(u, type?.takeUnless { it.endsWith("/*") }) }
                clipUris(intent, type, out)
            }
        }
        return out.values.toList()
    }

    /** content:// only. */
    fun accepted(item: Item): Boolean = item.uri.scheme == ContentResolver.SCHEME_CONTENT && !item.uri.authority.isNullOrEmpty()

    private fun clipUris(intent: Intent, type: String?, out: LinkedHashMap<Uri, Item>) {
        val clip = intent.clipData ?: return
        for (i in 0 until clip.itemCount) {
            val u = clip.getItemAt(i).uri ?: continue
            if (u !in out) {
                val hint = if (clip.itemCount == 1) type else clip.description?.let { d ->
                    if (d.mimeTypeCount == clip.itemCount) d.getMimeType(i) else null
                }
                out[u] = Item(u, hint?.takeUnless { it.endsWith("/*") })
            }
        }
    }
}
