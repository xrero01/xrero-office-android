package com.xrero.office.matrix

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The app's own class and extra names (strings, so this module needs no compile-time view of the app's code). */
object Names {
    const val MAIN = "$APP.MainActivity"
    const val EDITOR = "$APP.editor.EditorActivity"
    const val STUB = "$APP.editor.StubEditorActivity"
    const val EXTRA_FILE = "com.xrero.office.extra.FILE"
    const val TEST_SESSION = "XR_TEST_SESSION"
    val EXT = mapOf("word" to "docx", "cell" to "xlsx", "slide" to "pptx")
}

/**
 * JavaScript run inside the editor's frame (the realm of window.__xrApi), the same way the app's own
 * EditorEngine.call does. Read-only probes, plus the two edits a user makes through the editor's menus (Select all,
 * Bold) for builds whose native chrome is not wired yet.
 */
object Js {
    /** Word: the document's text (paragraphs joined by \n) read from the runs, its composition state and direction */
    const val WORD_READ = """
var a=window.__xrApi;if(!a||!a.WordControl||!a.WordControl.m_oLogicDocument)return JSON.stringify({err:'no word document'});
var ld=a.WordControl.m_oLogicDocument,ic=window.AscCommon&&AscCommon.g_inputContext,out=[];
var R=window.AscWord&&AscWord.ParaRun;
var tx=function(el,o){if(!el)return;var c=el.Content;if(R&&el instanceof R){for(var k=0;k<c.length;k++){var it=c[k];
if((it.IsText&&it.IsText())||(it.IsSpace&&it.IsSpace()))o.push(String.fromCodePoint(it.GetCodePoint()));
else if(it.IsTab&&it.IsTab())o.push('\t');else if(it.IsBreak&&it.IsBreak())o.push('\n');}return;}
if(c&&typeof c.length==='number')for(var j=0;j<c.length;j++)tx(c[j],o);};
var i;if(!R){for(i=0;i<ld.Content.length;i++){var p=ld.Content[i];out.push(p.GetText?p.GetText():'');}}
else{for(i=0;i<ld.Content.length;i++){var o=[];tx(ld.Content[i],o);out.push(o.join(''));}}
var rtl=null;try{rtl=a.asc_isRtlTextDirection?!!a.asc_isRtlTextDirection():null;}catch(e){}
return JSON.stringify({text:out.join('\n'),paras:out.length,comp:!!(ic&&ic.IsComposition),area:(ic&&ic.HtmlArea)?ic.HtmlArea.value:null,rtl:rtl,layer:!!window.__xrAndroidInput,via:R?'ParaRun':'GetText'});
"""

    /** Word: empties the document (select all + delete) and the engine's input field; the caret stays in the page */
    const val WORD_RESET = """
var a=window.__xrApi,ic=window.AscCommon&&AscCommon.g_inputContext;if(!a)return 'no editor';
try{if(ic&&ic.apiCompositeEnd)ic.apiCompositeEnd();a.asc_EditSelectAll();a.asc_Remove();if(ic&&ic.clear)ic.clear();return 'ok';}catch(e){return 'reset error '+e;}
"""

    /** every caret-like element (#id_target_cursor = Word/Slides caret, the cell editor's cursor) in page px */
    const val CARET = """
var fr=window.frameElement?window.frameElement.getBoundingClientRect():{left:0,top:0},res=[];
var els=document.querySelectorAll('[id*=cursor]');
for(var i=0;i<els.length;i++){var c=els[i],r=c.getBoundingClientRect(),cs=getComputedStyle(c);
res.push({id:c.id,x:r.left+fr.left,y:r.top+fr.top,w:r.width,h:r.height,display:cs.display,visibility:cs.visibility,opacity:cs.opacity});}
return JSON.stringify({c:res,dpr:window.devicePixelRatio,vh:top.innerHeight,vw:top.innerWidth});
"""

    /** the direction of the editor's own interface and the page's language */
    const val UI = """
var d=top.document,tb=d.body,fb=document.body;
return JSON.stringify({top:tb?top.getComputedStyle(tb).direction:null,frame:fb?getComputedStyle(fb).direction:null,
htmlDir:document.documentElement.getAttribute('dir'),frameLang:document.documentElement.lang,path:location.pathname,
layer:!!window.__xrAndroidInput,toggle:typeof window.__xrToggle,api:!!window.__xrApi,ua:navigator.userAgent});
"""

    /** Bold ON for the selection (Word / Slides api.put_TextPrBold), else the native chrome's toggle */
    const val BOLD_ON = "var a=window.__xrApi;if(a&&a.put_TextPrBold){a.put_TextPrBold(true);return 'put_TextPrBold(true)';}" +
        "return window.__xrToggle?('__xrToggle: '+window.__xrToggle('bold')):'no bold command';"

    /** Excel: the active cell's name (the Name box, e.g. C10) and whether a cell is being edited */
    const val CELL_STATE = """
var a=window.__xrApi,n=document.getElementById('ce-cell-name'),name=n?n.value:null,edit=null;
try{edit=a&&a.asc_getCellEditMode?!!a.asc_getCellEditMode():null;}catch(e){}
if(!name){try{var i=a.asc_getCellInfo();name=i&&i.asc_getName?String(i.asc_getName()):null;}catch(e){}}
return JSON.stringify({name:name||'?',edit:edit});
"""

    /** Excel: ends the cell edit (keeps the text), as a tap elsewhere would */
    const val CELL_CLOSE_EDITOR = "var a=window.__xrApi;try{if(a.asc_getCellEditMode&&a.asc_getCellEditMode()){a.asc_closeCellEditor(false);return 'closed';}return 'not editing';}catch(e){return 'error '+e;}"

    /** Excel: select a cell by name (the Name box's Go to) */
    fun cellGo(name: String) =
        "var a=window.__xrApi;if(a&&a.asc_findCell){a.asc_findCell('" + name.filter { it.isLetterOrDigit() } + "');return 'ok';}return 'no asc_findCell';"

    /** top document: a plain <textarea> over the page (control field outside the editor); its rect in page px */
    const val TA_ADD = """
var d=document,t=d.getElementById('xrmx-ta');if(!t){t=d.createElement('textarea');t.id='xrmx-ta';d.body.appendChild(t);}
t.setAttribute('style','position:fixed;left:5%;top:12%;width:90%;height:16%;z-index:2147483647;font-size:22px;background:#fff6c0;color:#000;border:3px solid #c00;');
t.value='';var r=t.getBoundingClientRect();return JSON.stringify({x:r.left,y:r.top,w:r.width,h:r.height,dpr:window.devicePixelRatio});
"""
    const val TA_READ = "var t=document.getElementById('xrmx-ta');return JSON.stringify({v:t?t.value:null,focus:document.activeElement?(document.activeElement.id||document.activeElement.tagName):null});"
    const val TA_REMOVE = "var t=document.getElementById('xrmx-ta');if(t)t.remove();return 'ok';"
    const val TA_FOCUS = "var t=document.getElementById('xrmx-ta');if(!t)return 'none';t.focus();return document.activeElement===t?'ok':'not focused';"
    const val TA_FOCUSED = "var t=document.getElementById('xrmx-ta');return t&&document.activeElement===t?'yes':'no';"

    /** every keyboard / input event this document sees (window, capture phase: before any page handler), for the Enter probes */
    const val EVENTS_ON = """
var w=window;if(!w.__xrMxEv){w.__xrMxEv=[];['keydown','keypress','keyup','beforeinput','input','compositionstart','compositionupdate','compositionend','textInput'].forEach(function(n){
w.addEventListener(n,function(e){if(w.__xrMxEv.length>200)return;var t=e.target||{};w.__xrMxEv.push({t:n,key:e.key===undefined?null:e.key,code:e.keyCode===undefined?null:e.keyCode,
it:e.inputType||null,d:e.data===undefined?null:e.data,id:t.id||t.tagName||'',v:('value' in t)?String(t.value).slice(-16):null});},true);});}
w.__xrMxEv.length=0;return 'ok';
"""
    const val EVENTS_READ = "return JSON.stringify(window.__xrMxEv||[]);"

    const val SELECT_ALL = "var a=window.__xrApi;if(!a)return 'no editor';if(!a.asc_EditSelectAll)return 'no asc_EditSelectAll';a.asc_EditSelectAll();return 'ok';"
    const val END_COMPOSITION = "return window.__xrEndComposition?window.__xrEndComposition():'no __xrEndComposition';"
    const val BOLD_TOGGLE = "return window.__xrToggle?window.__xrToggle('bold'):'no __xrToggle';"
    const val CELL_BOLD = "var a=window.__xrApi;if(a&&a.asc_setCellBold){a.asc_setCellBold(true);return 'ok';}return 'no asc_setCellBold';"
}

/** One open EditorActivity of the app (found on screen, or started by [Editors.open]). */
class EditorSession(val activity: Activity) {

    private fun invoke(target: Any?, method: String): Any? = try {
        if (target == null) null else target.javaClass.getMethod(method).invoke(target)
    } catch (t: Throwable) {
        null
    }

    private fun engine(): Any? = invoke(activity, "getEngine")

    fun ready(): Boolean = Kit.onMain { invoke(engine(), "getReady") == true }

    /** false = the editor could not start (the "Update Android System WebView" screen), null = unknown */
    fun started(): Boolean? = Kit.onMain { invoke(activity, "getEditorStarted") as? Boolean }

    fun openMs(): Long = Kit.onMain { (invoke(engine(), "getOpenMs") as? Number)?.toLong() ?: -1L }

    fun lang(): String = Kit.onMain { invoke(engine(), "getLang")?.toString() ?: "?" }

    fun log(): List<String> = Kit.onMain {
        (invoke(engine(), "logSnapshot") as? List<*>)?.map { it.toString() } ?: emptyList()
    }

    fun gone(): Boolean = Kit.onMain { activity.isFinishing || activity.isDestroyed }

    fun web(): WebView? = Kit.onMain { Kit.findWebView(activity.window.decorView) }

    /** the WebView's bounds on screen (px) */
    fun webRect(): Rect? = Kit.onMain {
        val w = Kit.findWebView(activity.window.decorView)
        if (w == null || !w.isShown) {
            null
        } else {
            val loc = IntArray(2)
            w.getLocationOnScreen(loc)
            Rect(loc[0], loc[1], loc[0] + w.width, loc[1] + w.height)
        }
    }

    /** runs a function body in the editor frame; {v: value} or {e: error} */
    fun js(body: String, timeoutMs: Long = 20_000, top: Boolean = false): JSONObject {
        val src = JSONArray().put(body).toString()
        val frame = if (top) "var w=window;" else "var f=document.querySelector('iframe');var w=f&&f.contentWindow;"
        val code = "(function(){" + frame +
            "if(!w||!w.Function)return JSON.stringify({e:'no editor frame'});" +
            "try{var v=(new w.Function(" + src + "[0])).call(w);return JSON.stringify({v:(v===undefined?null:v)});}" +
            "catch(e){return JSON.stringify({e:'error: '+(e&&e.message||e)});}})()"
        val latch = CountDownLatch(1)
        var raw: String? = null
        Kit.onMain {
            val w = Kit.findWebView(activity.window.decorView)
            if (w == null) {
                latch.countDown()
            } else {
                w.evaluateJavascript(code) { r ->
                    raw = r
                    latch.countDown()
                }
            }
        }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return JSONObject().put("e", "timeout")
        val r = raw ?: return JSONObject().put("e", "no webview")
        return try {
            JSONObject(JSONArray("[$r]").getString(0))
        } catch (e: Exception) {
            JSONObject().put("e", "unreadable result: ${r.take(200)}")
        }
    }

    /** a body that returns JSON.stringify({...}): the object, or {err: ...} */
    fun jsObj(body: String, top: Boolean = false): JSONObject {
        val o = js(body, top = top)
        if (o.has("e")) return JSONObject().put("err", o.optString("e"))
        val v = o.opt("v")
        return try {
            JSONObject(v.toString())
        } catch (e: Exception) {
            JSONObject().put("err", "not an object: $v")
        }
    }

    fun jsText(body: String, top: Boolean = false): String {
        val o = js(body, top = top)
        return if (o.has("e")) "error: " + o.optString("e") else o.opt("v").toString()
    }

    /** the caret on screen (px) if one is drawn: Rect, or null with the probe's raw answer in [why] */
    fun caretOnScreen(why: StringBuilder): Rect? {
        val web = webRect() ?: run { why.append("no webview"); return null }
        repeat(10) {
            val o = jsObj(Js.CARET)
            if (o.has("err")) {
                why.append(o.optString("err"))
                return null
            }
            val dpr = o.optDouble("dpr", 1.0)
            val arr = o.optJSONArray("c") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                val visible = c.optString("display") != "none" && c.optString("visibility") != "hidden" &&
                    c.optDouble("h") > 2 && c.optDouble("opacity", 1.0) > 0.05
                if (!visible) continue
                val left = web.left + (c.optDouble("x") * dpr).toInt()
                val top = web.top + (c.optDouble("y") * dpr).toInt()
                val r = Rect(left, top, left + maxOf(1, (c.optDouble("w") * dpr).toInt()), top + (c.optDouble("h") * dpr).toInt())
                why.append("${c.optString("id")} at $r (dpr $dpr, webview $web)")
                return r
            }
            if (it == 9) why.append("no visible caret element: ${arr.toString().take(600)}")
            Kit.sleep(180)
        }
        return null
    }

    /** InputMethodManager.showSoftInput on the editor's WebView (fallback when a tap brings up no keyboard) */
    fun showKeyboard() {
        Kit.onMain {
            val w = Kit.findWebView(activity.window.decorView)
            if (w != null) {
                w.requestFocus()
                activity.getSystemService(InputMethodManager::class.java)?.showSoftInput(w, 0)
            }
        }
    }
}

object Editors {
    /** opens [file] in the app's editor the way the app does (an app file by path) */
    fun open(file: File): EditorSession? {
        val before = Kit.resumed()
        // the editor is behind the account wall once integrated (main d87ab0d): the debug-only local test session
        // goes with every direct start, as the app's own EngineKit.open does (ignored by builds without the wall)
        val i = Intent().setClassName(APP, Names.EDITOR)
            .putExtra(Names.EXTRA_FILE, file.absolutePath)
            .putExtra(Names.TEST_SESSION, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        Kit.app.startActivity(i)
        val ok = Kit.waitUntil(30_000) { Kit.resumedName() == Names.EDITOR && Kit.resumed() !== before }
        val a = Kit.resumed()
        return if (ok && a != null) EditorSession(a) else null
    }

    /** waits for the editor: "ready", "webview" (the update screen), "closed" or "timeout" */
    fun waitReady(ed: EditorSession, timeoutMs: Long = 240_000): String {
        Kit.waitUntil(timeoutMs, 500) { ed.ready() || ed.started() == false || ed.gone() }
        return when {
            ed.ready() -> "ready"
            ed.started() == false -> "webview"
            ed.gone() -> "closed"
            else -> "timeout"
        }
    }

    /**
     * Back, the user's way out: the first press takes the keyboard down, the next one makes the editor save (if
     * something changed) and close. Returns how many presses it took, or -1 when the editor stayed open.
     */
    fun closeWithBack(ed: EditorSession, timeoutMs: Long = 120_000): Int {
        var presses = 0
        val end = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (ed.gone()) return presses
            if (presses < 4) {
                Kit.device.pressBack()
                presses++
            }
            Kit.waitUntil(if (presses <= 1) 2500 else 20_000, 250) { ed.gone() }
        }
        return if (ed.gone()) presses else -1
    }

    /** the newest file with [ext] under the app's files/ written at or after [since] (ms) */
    fun newestFile(ext: String, since: Long): File? =
        Kit.app.filesDir.walkTopDown()
            .filter { it.isFile && it.extension.equals(ext, true) && it.lastModified() >= since - 3000 }
            .maxByOrNull { it.lastModified() }

    /** a blank of the app's own (web/templates/<lang>/new.<ext>) copied into files/Documents */
    fun blankFromAssets(kind: String, lang: String, name: String): File {
        val ext = Names.EXT.getValue(kind)
        val dir = File(Kit.app.filesDir, "Documents").apply { mkdirs() }
        val f = File(dir, "$name.$ext")
        Kit.app.assets.open("web/templates/${if (lang == "ar") "ar" else "en"}/new.$ext").use { inp ->
            f.outputStream().use { inp.copyTo(it) }
        }
        return f
    }
}
