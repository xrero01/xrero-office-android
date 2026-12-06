package com.xrero.office.editor

import android.content.res.AssetManager
import android.graphics.Typeface
import android.util.Log

/**
 * The face of typed Arabic signatures (the PDF bar's Sign sheet, EditorChromeHost.arabicSignatureTypeface): Amiri, the
 * same file the editors use (fonts-gen, shipped in the editors asset pack). AllFonts.js names each family's files by
 * index - `["Amiri",4,0,3,...]` is the regular face in `__fonts_files[4]` - so the file is looked up, never guessed.
 */
internal object SignatureFont {
    const val ALL_FONTS = "web/fonts-gen/AllFonts.js"
    const val FONTS_DIR = "web/fonts-gen/fonts/"
    const val FAMILY = "Amiri"

    private const val TAG = "XrSignatureFont"
    private val FILES = Regex("""__fonts_files"\]\s*=\s*\[(.*?)\]""", RegexOption.DOT_MATCHES_ALL)
    private val QUOTED = Regex("\"([^\"]*)\"")

    /** The regular face's file name ("004") of [family] in AllFonts.js [js]; null when either list does not have it. */
    fun fileOf(js: String, family: String = FAMILY): String? {
        val files = FILES.find(js)?.groupValues?.get(1)?.let { list -> QUOTED.findAll(list).map { it.groupValues[1] }.toList() }
            ?: return null
        // ["<family>",<index of the regular face's file>, ...
        val info = Regex(Regex.escape("[\"$family\",") + """(\d+),""").find(js) ?: return null
        return files.getOrNull(info.groupValues[1].toInt())
    }

    /** Amiri from the app's assets; null (the sheet then uses the system serif) when the editors pack lacks it. */
    fun load(assets: AssetManager): Typeface? = try {
        val js = assets.open(ALL_FONTS).use { it.readBytes().toString(Charsets.UTF_8) }
        fileOf(js)?.let { Typeface.createFromAsset(assets, FONTS_DIR + it) }
    } catch (e: Exception) {          // IOException (no AllFonts.js), RuntimeException "Font asset not found"
        Log.w(TAG, "no $FAMILY for typed signatures: $e")
        null
    }
}
