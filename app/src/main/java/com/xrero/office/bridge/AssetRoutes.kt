package com.xrero.office.bridge

import android.content.res.AssetManager
import android.net.Uri
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves the editors to the WebView without a server: the Android form of iOS WebResources.swift (xrero://).
 * One origin, https://appassets.androidplatform.net (androidx WebViewAssetLoader), never file://:
 *
 *   /app/<path>                          assets "web/<path>": the editors, x2t WebAssembly, the host scripts
 *   /app/fonts/<id>                      the app's font files (web/fonts-gen/fonts/<id>)
 *   /app/__fontsprite?s=<scale>          font-picker previews (web/fonts-gen/images/fonts_thumbnail<scale>.png)
 *   /app/editors/sdkjs/common/AllFonts.js  the app's own font list (web/fonts-gen/AllFonts.js)
 *   /media/<name>                        pictures of the open document (in memory, sent by the page through the bridge)
 *   /xr-io/<kind>/<token>                bytes the app hands to the page, streamed: the open document ("open") and a
 *                                        picked picture ("pick"), see [IoSource]
 *
 * Anything else on that host is a 404, and requests to any OTHER http(s) host are refused (403): the editor page
 * reaches nothing outside the app. Responses carry the iOS headers (Access-Control-Allow-Origin: *, no-cache) and
 * the MIME type of the iOS table, so x2t.wasm arrives as application/wasm (WebAssembly.instantiateStreaming) - served
 * as the plain .wasm bytes, never the .br copy, with no Content-Encoding.
 */
class AssetRoutes(private val assets: AssetManager, private val io: IoSource) {

    /** Bytes the app hands to the page (the open document, a picked picture): (MIME type, stream) or null. */
    fun interface IoSource {
        fun open(kind: String, token: String): Pair<String, InputStream>?
    }

    /** /media/<name>: the open document's pictures (EditorEngine fills it from the bridge's "media" messages). */
    val media = ConcurrentHashMap<String, ByteArray>()

    private val loader = WebViewAssetLoader.Builder()
        .setDomain(HOST)
        .addPathHandler("/app/", WebViewAssetLoader.PathHandler { path -> app(path) })
        .addPathHandler("/media/", WebViewAssetLoader.PathHandler { path -> mediaFile(path) })
        .addPathHandler("/xr-io/", WebViewAssetLoader.PathHandler { path -> ioFile(path) })
        .build()

    /** WebViewClient.shouldInterceptRequest (any thread). */
    fun intercept(url: Uri): WebResourceResponse? {
        val scheme = url.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null          // data:, blob:, chrome: stay with WebView
        if (url.host != HOST) return refused()
        // WebViewAssetLoader hands a path handler only the path: the sprite's scale goes into it
        val u = if (url.path == "/app/__fontsprite") {
            url.buildUpon().path("/app/__fontsprite/" + (url.getQueryParameter("s") ?: "")).clearQuery().build()
        } else url
        return loader.shouldInterceptRequest(u) ?: notFound()
    }

    private fun app(path: String): WebResourceResponse {
        val file = Routes.assetFor(path) ?: return notFound()
        return try {
            response(200, Routes.mime(file), assets.open(file, AssetManager.ACCESS_STREAMING))
        } catch (e: IOException) {
            notFound()
        }
    }

    private fun mediaFile(path: String): WebResourceResponse {
        val bytes = media[path] ?: media[Uri.decode(path)] ?: return notFound()
        return response(200, Routes.mime(path), ByteArrayInputStream(bytes))
    }

    private fun ioFile(path: String): WebResourceResponse {
        val kind = path.substringBefore('/')
        val token = path.substringAfter('/', "")
        if (kind.isEmpty() || token.isEmpty() || '/' in token) return notFound()
        val opened = try {
            io.open(kind, token)
        } catch (e: Exception) {
            null
        }
        val (mime, stream) = opened ?: return notFound()
        return response(200, mime, stream)
    }

    private fun response(code: Int, mime: String, body: InputStream): WebResourceResponse {
        val type = mime.substringBefore(';').trim()
        val charset = mime.substringAfter("charset=", "").trim().ifEmpty { null }
        val reason = when (code) { 200 -> "OK"; 403 -> "Forbidden"; else -> "Not Found" }
        return WebResourceResponse(type, charset, code, reason, HEADERS, body)
    }

    private fun notFound() = response(404, "text/plain; charset=utf-8", ByteArrayInputStream("not found".toByteArray()))
    private fun refused() = response(403, "text/plain; charset=utf-8", ByteArrayInputStream(ByteArray(0)))

    companion object {
        const val HOST = "appassets.androidplatform.net"
        const val ORIGIN = "https://$HOST"
        private val HEADERS = mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-cache")
    }
}

/** The route table itself, without Android types (unit-tested on the JVM: RoutesTest). */
object Routes {
    private const val SCALE_CHARS = "0123456789.@x_ea"

    /**
     * The asset file for /app/<path> (path without the "/app/" prefix, already URL-decoded), or null when the path
     * leaves the web folder or is empty. Same rules as iOS WebResources.localFile.
     */
    fun assetFor(path: String): String? {
        if (path.startsWith("fonts/")) {
            val id = path.substringAfterLast('/')
            return if (safeSegment(id)) "web/fonts-gen/fonts/$id" else null
        }
        if (path == "__fontsprite" || path.startsWith("__fontsprite/")) {
            val scale = path.substringAfter("__fontsprite", "").removePrefix("/").filter { it in SCALE_CHARS }
            return "web/fonts-gen/images/fonts_thumbnail$scale.png"
        }
        if (path == "editors/sdkjs/common/AllFonts.js") return "web/fonts-gen/AllFonts.js"
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { !safeSegment(it) }) return null
        return "web/" + parts.joinToString("/")
    }

    private fun safeSegment(s: String) = s.isNotEmpty() && s != "." && s != ".." && '\\' !in s && '\u0000' !in s

    /** MIME type by extension: the iOS WebResources.mime table (+ "mjs", "bin", "map"). */
    fun mime(name: String): String = when (name.substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html; charset=utf-8"
        "js", "mjs" -> "text/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "json", "map" -> "application/json"
        "wasm" -> "application/wasm"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "emf", "wmf" -> "image/x-emf"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "xml" -> "application/xml"
        "txt" -> "text/plain; charset=utf-8"
        else -> "application/octet-stream"
    }
}
