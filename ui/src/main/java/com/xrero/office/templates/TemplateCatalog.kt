package com.xrero.office.templates

import android.util.Log
import com.xrero.office.home.FileKind
import org.json.JSONObject
import java.io.InputStream

/** A name in both template languages. */
data class Words(val en: String, val ar: String) {
    fun text(lang: String): String = if (lang == "ar") ar else en
}

data class GalleryCategory(val id: String, val name: Words)

/** One UAE template of web/templates/gallery.json (scripts/make_gallery_templates.py). */
data class GalleryTemplate(
    val id: String,
    val category: String,
    val kind: FileKind,
    /** The drawn preview's layout: letter, invoice, cv, minutes, budget. */
    val thumbnail: String,
    val names: Words,
    val files: Words,
) {
    fun name(lang: String): String = names.text(lang)

    /** The bundled file under web/templates/ in one language ("ar/gallery/letter.docx"). */
    fun file(lang: String): String = files.text(lang)
}

/**
 * The template gallery's manifest (iOS TemplateManifest): categories and templates, read from the same
 * web/templates/gallery.json the iOS app ships (assets of the editors pack, scripts/assemble_web.sh).
 */
data class TemplateCatalog(val categories: List<GalleryCategory>, val templates: List<GalleryTemplate>) {

    /** Templates of one category; "all" (or null) = every template. */
    fun inCategory(id: String?): List<GalleryTemplate> =
        if (id == null || id == ALL) templates else templates.filter { it.category == id }

    companion object {
        const val ALL = "all"
        val EMPTY = TemplateCatalog(emptyList(), emptyList())

        fun parse(json: String): TemplateCatalog {
            val root = JSONObject(json)
            fun words(o: JSONObject?) = Words(o?.optString("en").orEmpty(), o?.optString("ar").orEmpty())
            val cats = root.optJSONArray("categories")
            val tpls = root.optJSONArray("templates")
            val categories = (0 until (cats?.length() ?: 0)).mapNotNull { i ->
                val c = cats!!.optJSONObject(i) ?: return@mapNotNull null
                GalleryCategory(c.optString("id"), words(c.optJSONObject("name"))).takeIf { it.id.isNotEmpty() }
            }
            val templates = (0 until (tpls?.length() ?: 0)).mapNotNull { i ->
                val t = tpls!!.optJSONObject(i) ?: return@mapNotNull null
                val kind = FileKind.byId(t.optString("kind")) ?: return@mapNotNull null
                GalleryTemplate(
                    id = t.optString("id"),
                    category = t.optString("category"),
                    kind = kind,
                    thumbnail = t.optString("thumbnail"),
                    names = words(t.optJSONObject("name")),
                    files = words(t.optJSONObject("file")),
                ).takeIf { it.id.isNotEmpty() && it.files.en.isNotEmpty() && it.files.ar.isNotEmpty() }
            }
            return TemplateCatalog(categories, templates)
        }

        /** Reads the manifest; an unreadable one gives an empty gallery (logged), never a crash. */
        fun load(open: () -> InputStream): TemplateCatalog = try {
            open().use { parse(it.readBytes().toString(Charsets.UTF_8)) }
        } catch (e: Exception) {
            Log.w("XR templates", "gallery.json missing or unreadable: $e")
            EMPTY
        }
    }
}
