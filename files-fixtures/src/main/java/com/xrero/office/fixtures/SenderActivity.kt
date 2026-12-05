package com.xrero.office.fixtures

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log

/**
 * Hands documents to Xrero Office like another app does. Started from adb / the tests:
 *
 *   am start -n com.xrero.office.fixtures/.SenderActivity -a android.intent.action.VIEW \
 *      -d content://com.xrero.office.fixtures.provider/ro/Report.docx -t <mime> \
 *      --es target <package> [--ez write true] [--ez persist true] [--es more ro/Deck.pptx]
 *
 * It forwards the same action (VIEW / EDIT / SEND / SEND_MULTIPLE) to `target` (setPackage: the target's own intent
 * filters must match), with a read grant, plus write / persistable when asked. SEND puts the URI in EXTRA_STREAM;
 * SEND_MULTIPLE adds the `more` documents (comma-separated area/name).
 */
class SenderActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val inIntent = intent
        val target = inIntent.getStringExtra("target") ?: "com.xrero.office"
        val uri = inIntent.data
        val action = inIntent.action ?: Intent.ACTION_VIEW
        if (uri == null) { finish(); return }
        val type = inIntent.type ?: Fixtures.mimeOf(uri.lastPathSegment ?: "")
        var flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (inIntent.getBooleanExtra("write", false)) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (inIntent.getBooleanExtra("persist", false)) flags = flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

        val out = Intent(action).setPackage(target)
        when (action) {
            Intent.ACTION_SEND -> {
                out.type = type
                out.putExtra(Intent.EXTRA_STREAM, uri)
                out.clipData = ClipData.newRawUri("doc", uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val all = arrayListOf(uri)
                inIntent.getStringExtra("more")?.split(',')?.filter { it.isNotBlank() }?.forEach {
                    all.add(Uri.parse("content://com.xrero.office.fixtures.provider/" + it.trim()))
                }
                out.type = "application/*"
                out.putParcelableArrayListExtra(Intent.EXTRA_STREAM, all)
                val clip = ClipData.newRawUri("docs", all[0])
                for (u in all.drop(1)) clip.addItem(ClipData.Item(u))
                out.clipData = clip
            }
            else -> out.setDataAndType(uri, type)
        }
        out.addFlags(flags)
        try {
            startActivity(out)
            Log.i("XR fixtures", "sent $action ${uri.lastPathSegment} to $target flags=$flags")
        } catch (e: Exception) {
            Log.e("XR fixtures", "send failed: $e")
        }
        finish()
    }
}
