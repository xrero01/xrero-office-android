#!/usr/bin/env python3
"""Stress + lifecycle suites on the connected emulator (one suite per CI job, .github/workflows/stress.yml).

    python3 tools/stress/run_suite.py --suite monkey|lifecycle|lowram|leaks|network --api 36 \
        --apk app-debug.apk --fixtures fixtures --out out/api36-monkey [--seeds 11,23,...] [--events 20000]

Scenarios (the track's numbering):
  1 monkey     adb monkey, 20k events with the editor open, --pct-syskeys 0 --pct-appswitch 0, no --ignore-* flag
               (a crash or ANR ends that seed's run and is recorded), a list of seeds
  2 lifecycle  rotate / fold (window size) / dark mode switched every 1.5 s while typing, while saving, and while Back
               closes the editor; the document must hold every typed word and the editor must not reload
  3 lifecycle  background -> am kill | Don't keep activities | kill 1 s after Home -> return: no data loss
  4 lifecycle  WebView renderer killed (SIGKILL = Android reclaiming memory), crashed (SIGSEGV, DevTools Page.crash),
               twice in 60 s (the too-large screen), in the background and during a save
  5 lowram     (2 GB emulator) open large .docx files, edit, save: every original paragraph survives
  6 leaks      N open/close cycles (docx, xlsx, pptx, pdf); PSS / Java heap / Activities / WebViews every 10 cycles
  7 network    airplane mode and an unreachable server (REJECT / DROP) on the account wall's sign-in and create
               account, mid-request rotation, signed-in paths offline, one made-up sign-in online as the control
Exit 1 when any check FAILED, a phase was INVALID (it did not test what it says, e.g. an input method decoded keys in
a 'no input method' phase), a scenario raised (ERROR) or the app could not be installed (said at once, before any
scenario). SKIP and BLOCKED never count as a pass: BLOCKED = an editor scenario on an image whose WebView is below
the app's minimum (the WebView gate's TOO_OLD), where the app must show its update screen instead (checked).
"""
import argparse
import json
import os
import re
import sys
import threading
import time
from collections import Counter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import xr  # noqa: E402
from xr import (PKG, say, sh, key, tap, type_text, pid, renderer_pids, set_rotation, set_night, set_fold,  # noqa: E402
                reset_display, airplane, editor_on_top, words_in, docx_paragraphs, main_guard, hard_reset_app,
                meminfo, gc, sys_mem, uia_dump, uia_find, uia_tap, screen_size, LAUNCH, STALE_RX, ime_ids, ime_current,
                ime_active, ime_shown, IME_DECODE_RX)

FX = {}


def fx(name):
    return FX[name]


def low(ws):
    return [w.lower() for w in ws]


def lower_paras(paras):
    return [p.lower() for p in paras]


def miss(expected, paras):
    """expected words that are not in the document, in any order (a word counts once per occurrence). Not the ordered
    subsequence of xr.missing_words: a tap that gives the editor the focus puts the caret where it lands, so later
    words can sit before earlier ones (run 47579804359: the no-input-method words went in before 'fd046 cfd047' and
    the ordered check called all 95 of them missing although every one was in the file)."""
    have = Counter(words_in(lower_paras(paras)))
    out = []
    for w in low(expected):
        if have[w] > 0:
            have[w] -= 1
        else:
            out.append(w)
    return out


def classify(expected, paras):
    """the typed words [expected] in the document's text: (as typed, [(word, token)] inside a longer token, lost).
    A word inside a longer token did arrive: either the caret stood inside text that was there already ('cnkr000' =
    the 'c' of 'cfd045' + 'nkr000': stress 47887590715, the focus tap left the caret after that c) - placement, not a
    loss - or a SPACE key was lost between typed words ('sav0asav0b': every part is a typed word, see glued())."""
    have = Counter(words_in(lower_paras(paras)))
    intact, rest = [], []
    for w in low(expected):
        if have[w] > 0:
            have[w] -= 1
            intact.append(w)
        else:
            rest.append(w)
    left = [t for t, n in have.items() if n > 0]
    merged, lost = [], []
    for w in rest:
        tok = next((t for t in left if w in t and t != w), None)
        if tok:
            merged.append((w, tok))
        else:
            lost.append(w)
    return intact, merged, lost


def doubled(word, token):
    """[token] is [word] with keys typed twice - every extra character repeats the one before it ('cff004' arrived as
    'cff0044': stress 47914165196, fold with Gboard) - an extra key, not a loss and not the caret's place"""
    if len(token) <= len(word):
        return False
    i = 0
    for j, c in enumerate(token):
        if i < len(word) and c == word[i]:
            i += 1
        elif not (j > 0 and c == token[j - 1]):
            return False
    return i == len(word)


def glued(merged, typed):
    """the merged words whose token is made of typed words only: a SPACE key was lost there (a key loss)"""
    alt = "|".join(re.escape(w) for w in sorted(set(low(typed)), key=len, reverse=True))
    rx = re.compile(f"(?:{alt})+") if alt else None
    return [(w, t) for w, t in merged if rx and rx.fullmatch(t)]


def doc_ok(data):
    """(paragraphs, error) of saved .docx bytes"""
    if not data:
        return None, "empty file"
    try:
        return docx_paragraphs(data), None
    except Exception as e:  # noqa: BLE001
        return None, f"{e.__class__.__name__}: {e}"


def infra_cell(run, scenario, fn, *args):
    """runs one cell; adb losing the emulator (xr.Infra: 'device offline' that did not come back, a failed pull) makes
    the cell INFRA - never a PASS read from adb's error text, never a FAIL of the app (stress round 2, run
    49124310030) - and the suite goes on with the next cell"""
    try:
        return fn(*args)
    except xr.Infra as e:
        run.record(scenario, "cell", "INFRA", f"{e}"[:600])
        return None


def editor_or_blocked(run, S, st, v):
    """True when the editor is ready; else records why and returns False. A WebView below the app's minimum (the
    gate's TOO_OLD) makes the scenario BLOCKED (as the matrix does: the emulator image, not the app) and the app must
    show its "Update Android System WebView" screen - a missing screen is a FAIL. BLOCKED is never a pass."""
    if st == "ready":
        run.info(S, "editor ready", f"{v} ms")
        return True
    if st == "too-old":
        shown, detail = run.update_screen()
        run.check(S, "the app shows its 'Update Android System WebView' screen instead of the editor", shown,
                  f"{v}; {detail}", shot_name=f"{S}-update-webview-screen")
        run.record(S, "editor scenario", "BLOCKED",
                   f"the emulator's Android System WebView is below the app's minimum ({v}): the editor cannot run here")
        return False
    run.check(S, "editor opens", False, str(v))
    return False


def words(prefix, n):
    return [f"{prefix}{i:03d}" for i in range(n)]


def type_words(ws, per=6):
    for i in range(0, len(ws), per):
        type_text(" ".join(ws[i:i + per]) + " ")


def on_screen(run, ws):
    """the typed words [ws] that are in the editor's document now (the baseline of every lifecycle check: a word the
    key-event typing itself lost is a typing finding, not a lifecycle one); (kept words, probe)"""
    paras, p = run.probe_words()
    have = set(" ".join(lower_paras(paras)).split())
    return [w for w in ws if w.lower() in have], p


# ============================================================================================ 1 monkey

@main_guard
def s1_monkey(run, seeds, total, throttle):
    S = "1-monkey"
    per = max(1, total // len(seeds))
    hard_reset_app(run)
    run.launch_home()
    run.place(fx("blank.docx"), "monkey.docx")
    st, v = run.open_editor("monkey.docx")
    editor = editor_or_blocked(run, S, st, v)
    if not editor:
        # "monkey with the editor open" cannot run without the editor: no seeds on the update screen (on API 29 that
        # stalled input dispatch - 0 of 2000 events per seed, runs 47776422829 / 47570813008 - and said nothing about
        # the editor)
        return
    injected_total = 0
    closed_by_monkey = 0
    for k, seed in enumerate(seeds):
        if not editor_on_top():
            closed_by_monkey += 1
            run.info(S, f"seed {seed}: editor was not on top after the previous seed - reopened", top_activity_s(),
                     shot_name=f"monkey-before-seed{seed}-not-on-top")
            hard_reset_app(run)
            run.launch_home()
            st, v = run.open_editor("monkey.docx")
        m = run.log.mark()
        app_pid = pid()
        t0 = time.time()
        out = sh(f"monkey -p {PKG} -s {seed} --pct-syskeys 0 --pct-appswitch 0 --throttle {throttle} "
                 f"--monitor-native-crashes -v -v {per}", timeout=int(per * throttle / 1000 * 4) + 900)
        dt = time.time() - t0
        left = xr.kill_monkey()
        if left:
            out += f"\n// harness: adb gave up on this seed; the device-side monkey (pid {' '.join(left)}) was killed\n"
        with open(os.path.join(run.out, f"monkey-seed-{seed}.txt"), "w", encoding="utf-8") as f:
            f.write(out)
        mi = re.search(r"Events injected: (\d+)", out)
        injected = int(mi.group(1)) if mi else 0
        injected_total += injected
        crash = "// CRASH" in out
        anr = "NOT RESPONDING" in out
        aborted = "Monkey aborted" in out or "** Error" in out
        fat = run.fatals(m)
        rend = run.log.grep(r"XrEditor.*(web renderer ended|too large|recovered)", m)
        detail = (f"{injected}/{per} events in {dt:.0f} s; crash={crash} anr={anr} aborted={aborted}; "
                  f"fatal lines={len(fat)}; renderer events={len(rend)}; app pid {app_pid}->{pid()}")
        if crash or anr or aborted:
            blk = re.findall(r"// (?:CRASH|NOT RESPONDING|Long Msg|Short Msg|Build Label).*", out)[:12]
            detail += " | " + " | ".join(blk)
        if rend:
            detail += " | " + " | ".join(r.split("XrEditor", 1)[-1][:120] for r in rend[:4])
        ok = not crash and not anr and not fat and injected >= per
        run.check(S, f"seed {seed}: {per} events with no crash / ANR / abort", ok, detail,
                  shot_name=f"monkey-after-seed{seed}")
        mem = meminfo(pid() or PKG)
        run.add_series("monkey", {"seed": seed, "injected": injected, "pss_kb": mem.get("pss_kb"),
                                  "java_kb": mem.get("java_kb"), "editor_on_top": editor_on_top()})
        sh("cmd statusbar collapse")
        sh("settings put global always_finish_activities 0")
        if sh("settings get global airplane_mode_on").strip() == "1":
            run.info(S, f"seed {seed}: airplane mode was on after the seed (switched off again)")
            airplane(False)
        reset_display()
    run.record(S, "events injected in total", "INFO", f"{injected_total} of {per * len(seeds)} "
               f"({len(seeds)} seeds); editor reopened {closed_by_monkey} time(s) after a seed closed it")
    if not editor:
        return
    # the monkey-edited document must still save and reopen
    if not editor_on_top():
        hard_reset_app(run)
        run.launch_home()
        st, v = run.open_editor("monkey.docx")
    m = run.log.mark()
    closed = run.close_editor_back(300)
    line = run.log.wait(r"XrEditor.*(saved to the document|save failed|native save request: unmodified)", m, 120)
    data = run.pull_doc("monkey.docx", "monkey-final.docx")
    paras, err = doc_ok(data)
    run.check(S, "after the monkey: Back saves a valid .docx", closed and err is None and (line is None or "failed" not in line),
              f"closed={closed}; save line: {line.split('XrEditor', 1)[-1] if line else 'none'}; docx: "
              f"{err or f'{len(paras)} paragraphs, {len(data)} bytes'}")
    st, v = run.open_editor("monkey.docx")
    run.check(S, "the monkey-edited document reopens", st == "ready", f"{st} {v}", shot_name="monkey-reopened")
    run.close_editor_back(120)


def top_activity_s():
    return xr.top_activity() or "?"


# ============================================================================================ 2 rotate / fold / dark

class Toggler:
    ACTS = [("landscape", lambda: set_rotation(1)), ("dark", lambda: set_night(True)), ("portrait", lambda: set_rotation(0)),
            ("unfold", lambda: set_fold(True)), ("light", lambda: set_night(False)), ("fold", lambda: set_fold(False))]

    KINDS = {"rotate": ("landscape", "portrait"), "fold": ("unfold", "fold"), "dark": ("dark", "light")}

    def __init__(self, every=1.5, kind=None):
        self.every = every
        self.acts = [a for a in self.ACTS if kind is None or a[0] in self.KINDS[kind]]
        self.stop_ev = threading.Event()
        self.done = []
        self.th = threading.Thread(target=self._loop, daemon=True)

    def _loop(self):
        i = 0
        while not self.stop_ev.is_set():
            name, f = self.acts[i % len(self.acts)]
            try:
                f()
            except Exception:  # noqa: BLE001
                pass
            self.done.append(name)
            i += 1
            self.stop_ev.wait(self.every)

    def start(self):
        self.th.start()
        return self

    def stop(self):
        self.stop_ev.set()
        self.th.join(30)
        reset_display()
        return len(self.done)


IME_OFF = {"ids": [], "pkgs": []}


def ime_off():
    """no input method at all for the next phases: every enabled one disabled - and, because Android enables the
    system's default keyboard again when none is left (stress 47887590715: `ime disable` ended Gboard at 18:39:36.597,
    Android started it again at 18:39:36.807 and it decoded the 'no input method' phases' keys), the package of every
    input method Android makes current again is disabled too (pm disable-user; ime_on enables it again). Returns (ids,
    packages, verified): verified = no current input method and none enabled."""
    ids = ime_ids()
    for i in ids:
        sh(f"ime disable {i}")
    pkgs = []
    for _ in range(5):
        time.sleep(3)
        cur = ime_current()
        if not cur:
            break
        p = cur.split("/")[0]
        if p in pkgs:
            break
        sh(f"pm disable-user --user 0 {p}")
        pkgs.append(p)
    IME_OFF["ids"], IME_OFF["pkgs"] = ids, pkgs
    time.sleep(2)
    return ids, pkgs, not ime_active() and not ime_ids()


def ime_on(ids=None, pkgs=None):
    """undoes ime_off: the packages enabled, the input methods enabled, the first one made current; True once it is
    current and its process runs (the keyboard is bound again)"""
    ids = IME_OFF["ids"] if ids is None else ids
    pkgs = IME_OFF["pkgs"] if pkgs is None else pkgs
    for p in pkgs:
        sh(f"pm enable --user 0 {p}")
    for i in ids:
        sh(f"ime enable {i}")
    if ids:
        sh(f"ime set {ids[0]}")
    IME_OFF["ids"], IME_OFF["pkgs"] = [], []
    for _ in range(30):
        if not ids or (ime_current() == ids[0] and pid(ids[0].split("/")[0])):
            time.sleep(3)          # the keyboard binds to the editor window and creates its session
            return True
        time.sleep(1)
    return False


# Focus round-trip counter inside the editor frame (diagnostic only, the page's own behaviour is unchanged while
# guard=false): counts web-apps' #editor_sdk.focus() calls and the blurs of sdkjs' hidden text field #area_id - each
# such blur makes Chromium end the keyboard's composition and restart its input connection (feat/engine a66cd65).
# guard=true applies the same skip as feat/engine's xr-bridge-android.js focus guard (A/B on the subject build).
FOCUS_COUNTER = ("var D=document,H=window.HTMLElement;if(!window.__xrS&&H){var S=window.__xrS={guard:false,sdk:0,skip:0,"
                 "blur:0,foc:0};var nf=H.prototype.focus;H.prototype.focus=function(){if(this&&this.id==='editor_sdk'){S.sdk++;"
                 "var ae=D.activeElement;if(S.guard&&ae&&ae!==this&&ae.id==='area_id'){S.skip++;return;}}"
                 "return nf.apply(this,arguments);};D.addEventListener('blur',function(e){if(e.target&&e.target.id"
                 "==='area_id')S.blur++;},true);D.addEventListener('focus',function(e){if(e.target&&e.target.id"
                 "==='area_id')S.foc++;},true);}var X=window.__xrS;if(!X)return JSON.stringify({err:'no HTMLElement'});")


def focus_counter(run, guard=None):
    """installs the counter once; returns its counts and resets them; guard True/False switches the A/B skip"""
    js = (FOCUS_COUNTER + ("" if guard is None else f"X.guard={'true' if guard else 'false'};")
          + "var r=JSON.stringify(X);X.sdk=0;X.skip=0;X.blur=0;X.foc=0;return r;")
    v, err = run.cdp.frame(js)
    if err:
        return {"err": err}
    try:
        return json.loads(v) if isinstance(v, str) else {"err": f"value {v!r}"}
    except ValueError:
        return {"err": f"bad json {str(v)[:80]}"}


def typing_phase(run, S, kind, prefix, baseline, ime=True, guard=False):
    """one switch, the editor's focus after it, then 48 words typed while [kind] switches run every 1.5 s. ime=False:
    the phase is valid only when no input method is current before and after it and none decoded a key in it
    (stress 47887590715's 'no input method' phases ran with Gboard: INVALID, never PASS)"""
    label = f"{kind}{'' if ime else ' (no input method)'}{' + focus guard injected' if guard else ''}"
    a, b = [x for x in Toggler.ACTS if x[0] in Toggler.KINDS[kind]]
    a[1]()
    time.sleep(2)
    f1 = run.cdp.probe().get("focus")
    b[1]()
    time.sleep(2)
    f2 = run.cdp.probe().get("focus")
    run.info(S, f"{label}: the editor input keeps the focus across one switch each way", f"after {a[0]}: {f1}; after {b[0]}: {f2}")
    wk = words(prefix, 48)
    focus_counter(run, guard)
    m = run.log.mark()
    ime_before = ime_active()
    st0 = input_stats(run)
    t = Toggler(kind=kind).start()
    for bi, i in enumerate(range(0, len(wk), 6)):
        type_text(" ".join(wk[i:i + 6]) + " ")
        if i == 24:
            run.shot(f"s2-typing-while-{prefix}")
        # the same switching for every phase: at least 2 switches per 6 words (16 in all). Without an input method
        # the keys go in at once - stress 47914165196's 'no input method' phases saw only 1 and 3 switches
        until = time.time() + 20
        while len(t.done) < 2 * (bi + 1) and time.time() < until:
            time.sleep(0.2)
    n = t.stop()
    time.sleep(3)
    # key events Android's input dispatcher dropped before any app got them (waited > 10 s): named apart, never an app loss
    stale = len(run.log.grep(STALE_RX, m))
    fc = focus_counter(run, False if guard else None)
    d = run.ime_diag(m)
    ime_after = ime_active()
    decoded = len(run.log.grep(IME_DECODE_RX, m))
    run.info(S, f"{label}: focus round trips while typing",
             f"#editor_sdk.focus() calls {fc.get('sdk')}, skipped by the guard {fc.get('skip')}, "
             f"#area_id blurs (= keyboard input restarts) {fc.get('blur')}, focus events {fc.get('foc')}; "
             f"{fc.get('err') or ''}; input method: {json.dumps(d)}", data=d)
    st = stats_delta(st0, input_stats(run))
    paras, p = run.probe_words()
    intact, merged, lost = classify(wk, paras)
    space_lost = glued(merged, wk)
    twice = [x for x in merged if x not in space_lost and doubled(*x)]
    placed = [x for x in merged if x not in space_lost and x not in twice]
    gone = lost + [w for w, _ in space_lost]
    detail = (f"{len(wk) - len(gone)}/{len(wk)} words arrived ({len(intact)} as typed, {len(twice)} with a key typed "
              f"twice, {len(placed)} next to text that was there already); lost: {' '.join(lost[:24]) or 'none'}"
              + (f"; SPACE lost between: {' '.join(t for _, t in space_lost[:8])}" if space_lost else "")
              + f" ({baseline}); key events Android dropped as stale (> 10 s old, never delivered to the app): {stale}; "
              f"edits the keyboard made on a replaced input connection (dropped by Android): {d['inactive_edits']}; "
              f"'Timeout waiting for IME' fallbacks: {d['ime_timeouts_2500ms']}; the keyboard's process not answering "
              f"/ killed: {d['ime_deaths'] or 'no'}; focus after: {p.get('focus')}; probe err={p.get('err')}")
    check = f"typing during {n} {label} switches (every 1.5 s): every typed word is in the document"
    if not ime and (ime_before or ime_after or decoded):
        run.record(S, check, "INVALID",
                   f"an input method was active, so this phase says nothing about typing without one: current before "
                   f"'{ime_before or 'none'}', after '{ime_after or 'none'}', its key decodes in the phase {decoded}; "
                   + detail, [x for x in [run.shot(f"s2-after-typing-while-{prefix}")] if x])
    else:
        run.check(S, check, not gone, detail, shot_name=f"s2-after-typing-while-{prefix}")
    # a word glued to text that was already there arrived, but the caret was not where the harness typed (a focus tap
    # inside a word): the harness puts the caret at the end after every focusing tap, so this must not happen
    run.check(S, f"{label}: every typed word stands alone (the caret was at the document's end)", not placed,
              " ".join(f"{w}->{t}" for w, t in placed[:12]) or "all")
    # an extra character is a typing defect of its own (the word did arrive): named with what the phase shows of the
    # keyboard and of the page's input layer (xr-android-input.js counters: corrections, recompositions, held keys)
    run.check(S, f"{label}: no key typed twice", not twice,
              (" ".join(f"{w}->{t}" for w, t in twice[:12]) or "none") + f"; 'Timeout waiting for IME' fallbacks "
              f"{d['ime_timeouts_2500ms']}, the keyboard's process not answering / killed: {d['ime_deaths'] or 'no'}, "
              f"edits on a replaced connection {d['inactive_edits']}, the keyboard's 500 ms waits {d['ime_500ms_waits']}; "
              f"page input layer in this phase: {json.dumps(st)}", data={"stats": st, "ime": d})
    if gone or merged:
        frags = [x for x in " ".join(paras or []).split() if x.lower().startswith(prefix) and x.lower() not in wk]
        run.info(S, f"{label}: mangled typed tokens (keys lost, doubled or glued inside or across words)",
                 " ".join(frags[:20]) + (f" | Android's 2500 ms 'Timeout waiting for IME' fallback in this phase "
                                         f"{d['ime_timeouts_2500ms']}x: the key went to the page and, later, through "
                                         f"the keyboard as well (a doubled key)" if d["ime_timeouts_2500ms"] else ""))
    return wk


def input_stats(run):
    """the page's Android input layer counters (web-android/xr-android-input.js window.__xrAndroidInput.stats)"""
    v, err = run.cdp.frame("var X=window.__xrAndroidInput;return JSON.stringify(X?X.stats:{err:'no input layer'});")
    try:
        return json.loads(v) if not err and v else {"err": err}
    except (TypeError, ValueError):
        return {"err": str(v)[:80]}


def stats_delta(a, b):
    """the counters that changed between two input_stats reads (lastError when it changed)"""
    out = {k: b[k] - a.get(k, 0) for k in b if isinstance(b.get(k), int) and b[k] != a.get(k, 0)}
    if b.get("lastError") and b.get("lastError") != a.get("lastError"):
        out["lastError"] = b["lastError"]
    return out


# Tap trace (diagnostic, the page unchanged): every pointer / touch / mouse / click / focus / blur / composition event
# the editor frame sees (target, the focused element then, whether its default was prevented once dispatched), every
# focus() / blur() call with its caller, and the hidden field's readonly flips - what a tap does to the editor input
TAP_TRACE = ("var D=document,W=window;if(!W.__xrT){var T=W.__xrT=[];var id=function(n){return n?(n.id?'#'+n.id:"
             "String(n.nodeName||'?').toLowerCase()):'-';};var now=function(){return Math.round(performance.now());};"
             "var rec=function(o){if(T.length<300)T.push(o);};"
             "['pointerdown','pointerup','touchstart','touchend','mousedown','mouseup','click','focus','blur',"
             "'compositionstart','compositionend'].forEach(function(ty){D.addEventListener(ty,function(e){"
             "rec({t:now(),e:ty,tg:id(e.target),ae:id(D.activeElement),rt:id(e.relatedTarget)});},true);"
             "if(!/focus|blur|composition/.test(ty))W.addEventListener(ty,function(e){rec({t:now(),e:ty+'.done',"
             "dp:e.defaultPrevented});},false);});var H=W.HTMLElement.prototype;['focus','blur'].forEach(function(m){"
             "var o=H[m];H[m]=function(){rec({t:now(),e:m+'()',tg:id(this),ae:id(D.activeElement),st:String((new Error())"
             ".stack||'').split('\\n').slice(2,6).map(function(x){return x.trim().slice(0,90);}).join(' < ')});"
             "return o.apply(this,arguments);};});var a=D.getElementById('area_id');if(a&&W.MutationObserver)"
             "new MutationObserver(function(ms){ms.forEach(function(x){rec({t:now(),e:'attr '+x.attributeName,"
             "v:a.getAttribute(x.attributeName)});});}).observe(a,{attributes:true,attributeFilter:['readonly',"
             "'disabled']});}")


def tap_trace(run, take=False):
    """installs the trace once and empties it; take=True returns what it holds"""
    v, err = run.cdp.frame(TAP_TRACE + ("var r=JSON.stringify(W.__xrT);W.__xrT.length=0;return r;" if take
                                        else "W.__xrT.length=0;return '[]';"))
    try:
        return json.loads(v) if not err and v else [{"err": err}]
    except (TypeError, ValueError):
        return [{"err": str(v)[:80]}]


def new_inputs(before, after):
    """the StartInput entries of [after] that [before] did not have (by time)"""
    last = before[-1][0] if before else ""
    return [x for x in after if x[0] > last]


def trace_text(tr):
    """a compact line per trace entry, times relative to the first"""
    if not tr or "t" not in tr[0]:
        return json.dumps(tr)[:400]
    t0 = tr[0]["t"]
    return " | ".join(f"+{x.get('t', 0) - t0} {x.get('e')} " + " ".join(f"{k}={x[k]}" for k in ("tg", "ae", "rt", "dp", "v", "st")
                                                                     if k in x and x[k] not in ("-", None, ""))
                      for x in tr)[:2600]


def tap_keeps(run, S):
    """F-011: a tap on the page while the editor's input has the focus - first with the keyboard as the lag tap left
    it (up), then with it hidden (Back while it is shown: the keyboard takes that Back). After each tap the keyboard must
    be up and no new input connection may start for the app (StartInput APP_CALLED_RESTART_INPUT_API). Before
    xr-bridge-android.js's tap guard every such tap restarted it ~120 ms after the touch (the tap's compatibility
    mousedown moved the focus from #area_id to #editor_sdk and sdkjs moved it back: runs 47914165196, 47922753733)."""
    w, h = screen_size()
    out = []
    for state in ("as left", "hidden"):
        hid = None
        if state == "hidden" and ime_shown():
            key("KEYCODE_BACK")
            time.sleep(2)
            hid = ime_shown() is False
        on_top = editor_on_top()
        tag = "up" if state == "as left" else "hidden"
        before = run.start_inputs(f"before-tap-{tag}")
        tap_trace(run)
        shown0 = ime_shown()
        tap(w * 0.5, h * 0.35)
        time.sleep(3)
        tr = tap_trace(run, take=True)
        shown = ime_shown()
        new = new_inputs(before, run.start_inputs(f"after-tap-{tag}"))
        app_new = [x for x in new if x[1] == "APP_CALLED_RESTART_INPUT_API"]
        run.check(S, f"a tap on the focused page (keyboard {state}): the keyboard is up after it and no new input "
                     f"connection starts for the app", bool(shown) and not app_new,
                  f"keyboard shown before the tap: {shown0}" + (f" (hidden by Back: {hid})" if state == "hidden" else "")
                  + f"; shown after it: {shown}; editor still on top: {on_top}; new input connections: {new or 'none'}; "
                  f"page events: {trace_text(tr)}",
                  data={"hidden_before": hid, "shown": [shown0, shown], "new_inputs": new, "trace": tr[:120]},
                  shot_name=f"s2-tap-{tag}")
        out.append((shown, new))
    return out


def webview_line():
    """the editor WebView's line of the view hierarchy (View.toString flags; the 2nd group starts with F when it has
    Android's focus)"""
    out = sh("dumpsys activity top", timeout=60)
    return next((ln.strip()[:140] for ln in out.splitlines() if "android.webkit.WebView{" in ln), "no WebView line")


def lag_tap(run, S, since, prefix="lag"):
    """F-011, stress 47887590715 phase B: a tap on the page while the keyboard (Gboard) is still working through
    the configuration changes the switching before it queued (each reset waits on the editor's answers). Stress
    47914165196 isolated it: the tap made the page's WebView restart the keyboard's input connection (StartInput
    APP_CALLED_RESTART_INPUT_API 121 ms after the touch; the hidden field #area_id lost and got the focus once on the
    tap); the keyboard, 6 configuration changes behind, kept committing to its old connection until it reached that
    StartInput, and Android dropped all 12 words ('commitText on inactive InputConnection'). Measured right after a
    switching phase: how far behind the keyboard is, what the tap did in the page (event trace), which input
    connections started (StartInput: reason), whether the keyboard is shown, and whether 12 words typed at once after
    the tap arrive. The tap guard in xr-bridge-android.js (this branch) keeps the focus on #area_id, so the tap starts no
    new connection: a StartInput APP_CALLED_RESTART_INPUT_API after it is reported with the words."""
    d0 = run.ime_diag(since)
    behind = d0["sys_config_changes"] - d0["ime_config_resets"]
    wl = words(prefix, 12)
    focus_counter(run, None)
    tap_trace(run)
    shown0 = ime_shown()
    before = run.start_inputs(f"before-{prefix}-tap")
    view_before = webview_line()
    m = run.log.mark()
    w, h = screen_size()
    tap(w * 0.5, h * 0.35)
    end = run.caret_to_end()
    for i in range(0, len(wl), 6):
        type_text(" ".join(wl[i:i + 6]) + " ")
    time.sleep(6)
    tr = tap_trace(run, take=True)
    fc = focus_counter(run, None)
    fc["webview_before"], fc["webview_after"] = view_before, webview_line()
    d = run.ime_diag(m)
    new = new_inputs(before, run.start_inputs(f"after-{prefix}-tap"))
    shown1 = ime_shown()
    paras, p = run.probe_words()
    intact, merged, lost = classify(wl, paras)
    gone = lost + [x for x, _ in glued(merged, wl)]
    run.info(S, f"tap while the keyboard catches up ({prefix}): the system's, the keyboard's and the page's side",
             json.dumps({"keyboard_behind_by_config_changes": behind, "before_tap": d0, "after_tap": d, "caret_to_end": end,
                         "page_focus_events": fc,
                         "keyboard_shown_before_after": [shown0, shown1], "new_input_connections": new})[:3000]
             + " || page events: " + trace_text(tr),
             data={"behind": behind, "after_tap": d, "new_inputs": new, "focus": fc, "trace": tr[:200],
                   "shown": [shown0, shown1]})
    detail = (f"{len(wl) - len(gone)}/{len(wl)} words; lost: {' '.join(gone) or 'none'}; edits the keyboard made on a "
              f"replaced input connection (dropped by Android): {d['inactive_edits']} {d['inactive_edit_calls']} "
              f"({d['inactive_from']} .. {d['inactive_to']}); new input connections for the app after the tap "
              f"(StartInput): {new or 'none'}" + ("" if behind > 0 else "; the keyboard had caught up - the race was "
                                                 "not set up"))
    name = (f"a tap right after the switching (the keyboard {behind} configuration changes behind): every word typed "
            f"at once after it is in the document")
    run.check(S, name + ("" if prefix == "lag" else " (again, after fold switching)"), not gone, detail,
              shot_name=f"s2-after-{prefix}-tap")
    return wl


@main_guard
def s2_config(run):
    S = "2-rotate-fold-dark"
    hard_reset_app(run)
    run.launch_home()
    run.place(fx("blank.docx"), "s2.docx")
    st, v = run.open_editor("s2.docx")
    if not editor_or_blocked(run, S, st, v):
        # the update screen under the same switching: no crash
        m = run.log.mark()
        t = Toggler().start()
        time.sleep(20)
        n = t.stop()
        fat = run.fatals(m)
        run.check(S, f"update-WebView screen survives {n} rotate/fold/dark switches", not fat and pid() is not None,
                  f"fatal lines {len(fat)}", shot_name="s2-update-screen-after-switching")
        return
    ok, p = run.focus_editor(end=True)
    run.check(S, "a tap gives the editor input the focus", ok, json.dumps(p)[:300])
    m0 = run.log.mark()
    app_pid = pid()
    # control: the same key-event typing without any switching (separates a typing loss from a switching loss)
    wc = words("ctl", 30)
    type_words(wc)
    time.sleep(2)
    kept_c, p = on_screen(run, wc)
    run.check(S, "control (no switching): every typed word reaches the document", len(kept_c) == len(wc),
              f"{len(kept_c)}/{len(wc)} typed words on screen; probe err={p.get('err')}", shot_name="s2-control-typed")
    # A: typing while switching, one switch kind at a time (rotation, window size = fold, dark mode), so that a loss
    # is attributed; every one of the 48 words must arrive. (Until F-011 up to 2 missing words counted as "the
    # key-event typing's own loss": that loss was Android dropping the stale tail of one `input text` call - one
    # event time for ~84 key events - while Gboard rebuilt its keyboard; type_text now stamps each key itself and the
    # stale drops are counted per phase.)
    # Rotation and window size are typed twice: with the soft keyboard (Gboard) up, and with no input method enabled
    # (the key events then go straight to the page): a loss only with the keyboard up is the input method's restart,
    # not the app's.
    ws = []
    for kind in ("rotate", "fold", "dark"):
        ws += typing_phase(run, S, kind, "cf" + kind[0], f"control without switching: {len(kept_c)}/{len(wc)}")
    # A/B: the same keyboard phases with feat/engine a66cd65's focus guard injected into this build's editor frame
    # (removed again after them): when the loss goes away the cause is the page's focus round trip, not the keyboard
    mg = run.log.mark()
    for kind in ("rotate", "fold"):
        ws += typing_phase(run, S, kind, "cg" + kind[0], f"control without switching: {len(kept_c)}/{len(wc)}",
                           guard=True)
    # right after the longest switching (the keyboard is then furthest behind): a tap and typing at once
    ws += lag_tap(run, S, mg)
    # a tap on the focused page with the keyboard up and with it hidden: the keyboard up after it, no new connection
    tap_keeps(run, S)
    run.caret_to_end()
    # the same lag again (fold switching, no typing), then the tap and the 12 words again
    mg2 = run.log.mark()
    t = Toggler(kind="fold").start()
    time.sleep(45)
    run.info(S, "fold switching again before the second lag tap", f"{t.stop()} switches")
    ws += lag_tap(run, S, mg2, prefix="lg2")
    ids, pkgs, off = ime_off()
    run.info(S, "input methods disabled for the next phases",
             f"disabled: {' '.join(ids) or 'none listed'}; packages disabled because Android made them current again: "
             f"{' '.join(pkgs) or 'none'}; no input method now: {off} (current '{ime_current() or 'none'}', able to take keys "
             f"'{ime_active() or 'none'}')")
    run.focus_editor(end=True)
    try:
        for kind in ("rotate", "fold"):
            ws += typing_phase(run, S, kind, "nk" + kind[0], "no input method", ime=False)
    finally:
        on = ime_on()
    run.info(S, "input methods enabled again", f"current '{ime_current() or 'none'}', the keyboard bound: {on}")
    ok, p = run.focus_editor(end=True)
    run.info(S, "the tap before saving while switching (caret to the end)", json.dumps(p)[:300])
    run.info(S, "new input connections for the app after that tap (StartInput history, last 6)",
             str(run.start_inputs("after-tap-before-B")[-6:]))
    reload_lines = run.log.grep(r"XrEditor.*load #([2-9]|\d\d)", m0)
    run.check(S, "no editor reload while switching (undo and selection kept)", not reload_lines,
              " | ".join(x.split("XrEditor", 1)[-1][:140] for x in reload_lines[:3]))
    theme = run.log.grep(r"XrEditor.*appearance (dark|light)", m0)
    run.info(S, "theme sync lines", f"{len(theme)}: " + " | ".join(x.split("XrEditor", 1)[-1][:60] for x in theme[:6]))
    # B: saving while switching (every 1.0 s, all six switches) - each save's file is read back: which of the words
    # typed so far it holds (a word still on its way through the keyboard reaches the next save; the strict check is
    # the final file below)
    mB = run.log.mark()
    t = Toggler(every=1.0).start()
    saved = 0
    extra = []
    for k in range(4):
        w2 = [f"sav{k}a", f"sav{k}b"]
        extra += w2
        type_text(" ".join(w2) + " ")
        m = run.log.mark()
        r = run.save_editor_via_page()
        line = run.log.wait(r"XrEditor.*(saved to the document|save failed)", m, 180)
        if line and "saved to the document" in line:
            saved += 1
        fp, ferr = doc_ok(run.pull_doc("s2.docx"))
        held = [w for w in extra if w not in miss(extra, fp or [])]
        run.record(S, f"save {k + 1} while switching", "PASS" if line and "saved to" in line else "FAIL",
                   f"request={r}; {line.split('XrEditor', 1)[-1] if line else 'no save line in 180 s'}; this file holds "
                   f"{len(held)}/{len(extra)} of the words typed in B so far ({ferr or 'docx ok'}); missing now: "
                   f"{' '.join(w for w in extra if w not in held) or 'none'}")
    dB = run.ime_diag(mB)
    run.info(S, "saving while switching: the input method's side", json.dumps(dB), data=dB)
    run.info(S, "new input connections for the app during B (StartInput history, last 6)",
             str(run.start_inputs("after-B")[-6:]))
    # C: Back while switching - the file must hold what was on screen right before Back
    w3 = ["fin001", "fin002", "fin003"]
    type_text(" ".join(w3) + " ")
    time.sleep(1.5)
    all_typed = wc + ws + extra + w3
    shown, p = on_screen(run, all_typed)
    m = run.log.mark()
    closed = run.close_editor_back(240)
    n2 = t.stop()
    line = run.log.wait(r"XrEditor.*(saved to the document|save failed)", m, 60)
    data = run.pull_doc("s2.docx", "s2-final.docx")
    paras, err = doc_ok(data)
    mw = miss(shown, paras or [])
    run.check(S, f"Back during switching ({n2} switches while saving / closing): the saved .docx holds every word that was on screen",
              closed and err is None and bool(shown) and not mw,
              f"closed={closed}; last save: {line.split('XrEditor', 1)[-1] if line else 'none'}; docx: {err or 'ok'}; "
              f"on screen before Back {len(shown)}/{len(all_typed)} typed words; {len(mw)} of them missing from the file: "
              f"{' '.join(mw[:20])}", shot_name="s2-after-back")
    # every word typed in B and C (sav*, fin*) must be in the saved file - not only the ones that reached the screen
    # (stress 47887590715: sav0a / sav0b never reached the page, and the on-screen check above passed)
    bc = extra + w3
    i2, m2, l2 = classify(bc, paras or [])
    sp2 = glued(m2, bc)
    g2 = l2 + [w for w, _ in sp2]
    dBC = run.ime_diag(mB)
    run.check(S, f"saving + Back while switching: every word typed in B and C ({len(bc)}) is in the saved .docx",
              err is None and not g2,
              f"{len(bc) - len(g2)}/{len(bc)} in the file ({len(i2)} as typed, {len(m2) - len(sp2)} next to other text); "
              f"lost: {' '.join(g2) or 'none'}; never on screen: {' '.join(w for w in g2 if w not in low(shown)) or 'none'}; "
              f"edits the keyboard made on a replaced input connection in B + C (dropped by Android): "
              f"{dBC['inactive_edits']} {dBC['inactive_edit_calls']} ({dBC['inactive_from']} .. {dBC['inactive_to']}); "
              f"docx: {err or 'ok'}")
    ia, ma, la = classify(all_typed, paras or [])
    run.info(S, "every word typed in scenario 2 vs the saved .docx",
             f"{len(all_typed)} typed: {len(ia)} as typed, {len(ma)} inside a longer token "
             f"({' '.join(f'{w}->{t}' for w, t in ma[:10])}), {len(la)} not in the file: {' '.join(la[:30]) or 'none'}")
    fat = run.fatals(m0)
    run.check(S, "no FATAL / ANR, same app process", not fat and (pid() in (app_pid, None)),
              f"fatal lines {len(fat)}: {' | '.join(fat[:3])}")


# ============================================================================================ 3 background / kill

def task_present():
    """the app still has a task (an Overview card)"""
    out = sh("dumpsys activity activities")
    return bool(re.search(r"Task\{[^}]*A=\d+:" + re.escape(PKG) + r"\b", out))


def set_dka_ui(run, on, tries=30):
    """Developer options > Don't keep activities, switched through the Settings screen: the switch calls
    ActivityManager.setAlwaysFinish(); 'settings put global always_finish_activities' alone is only read at boot.
    The stored value is first set to the opposite, so one tap on the row always lands on [on]. True when switched."""
    sh("settings put global development_settings_enabled 1")
    sh(f"settings put global always_finish_activities {0 if on else 1}")
    sh("am start -W -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS", timeout=60)
    time.sleep(3)
    w, h = screen_size()
    row = None
    for _ in range(tries):
        nodes = uia_dump()
        row = next((n for n in nodes if re.search(r"keep activities", n["text"] or "", re.I)), None)
        if row and row["bounds"] and row["bounds"][3] < h * 0.92:
            break
        row = None
        sh(f"input swipe {w // 2} {int(h * 0.75)} {w // 2} {int(h * 0.35)} 250")
        time.sleep(1)
    ok = False
    if row:
        uia_tap(row)
        time.sleep(2)
        ok = sh("settings get global always_finish_activities").strip() == ("1" if on else "0")
    run.info("dka", f"Don't keep activities {'on' if on else 'off'} through Settings", f"switched={ok}",
             shot_name=f"dka-{'on' if on else 'off'}")
    key("KEYCODE_HOME")
    time.sleep(1)
    return ok


@main_guard
def s3_background(run, mode):
    try:
        _s3_background(run, mode)
    finally:
        if mode.startswith("dka"):
            set_dka_ui(run, False)        # never leave Don't keep activities on for the next scenario


def _s3_background(run, mode):
    """mode: am-kill (Home, 8 s, am kill), kill-1s (Home, 1 s, SIGKILL), dka (Don't keep activities, Home),
    dka-switch (Don't keep activities, Home, another app, back)"""
    S = f"3-background-{mode}"
    hard_reset_app(run)
    if mode.startswith("dka"):
        # on before the editor opens: every activity of the app that leaves the screen is destroyed
        if not set_dka_ui(run, True):
            run.shot(f"s3-{mode}-dka-toggle")
            run.skip(S, "Don't keep activities could not be switched on through the Settings screen", top_activity_s())
            return
    run.launch_home()
    name = f"s3-{mode}.docx"
    run.place(fx("blank.docx"), name)
    st, v = run.open_editor(name)
    editor = editor_or_blocked(run, S, st, v)
    typed = words(re.sub(r"[^a-z]", "", mode)[:4] + "x", 40)
    ws = typed
    if editor:
        ok, p = run.focus_editor()
        type_words(typed)
        time.sleep(2)
        ws, p = on_screen(run, typed)
        run.check(S, "precondition: the typed words are in the editor (key-event typing baseline: at most 1 of 40 lost)",
                  len(ws) >= len(typed) - 1, f"{len(ws)}/{len(typed)} on screen; {p.get('err')}", shot_name=f"s3-{mode}-typed")
    m = run.log.mark()
    if mode == "recents-swipe":
        # Overview, then the user swipes the card away about 2 s later (the task is removed, the process ends).
        # In Overview the editor stays RESUMED (live tile): only onTopResumedActivityChanged(false) runs before the swipe
        key("KEYCODE_APP_SWITCH")
        time.sleep(2)
        run.shot(f"s3-{mode}-overview")
        w, h = screen_size()
        gone = False
        for k, (y0, y1, ms) in enumerate(((0.50, 0.05, 200), (0.60, 0.10, 350), (0.40, 0.02, 120))):
            sh(f"input swipe {w // 2} {int(h * y0)} {w // 2} {int(h * y1)} {ms}")
            time.sleep(3)
            if not task_present():
                gone = True
                break
        time.sleep(5)
        life = run.log.grep(r"wm_on_(paused|stop|destroy)_called: \[\d+,com.xrero.office.editor.EditorActivity|"
                            r"am_kill : \[\d+,\d+,com.xrero.office,|wm_finish_activity: .*EditorActivity", m)
        run.info(S, "after the swipe", f"task removed={gone} (swipes {k + 1}); app pid {pid()}; top {top_activity_s()}; "
                 + " | ".join(re.sub(r"^\S+ \S+\s+\d+\s+\d+ \w ", "", x)[:90] for x in life[:6]),
                 shot_name=f"s3-{mode}-after-swipe")
        if not gone:
            run.skip(S, "the Overview card could not be swiped away (3 tries)", top_activity_s())
            sh(f"am start -W {LAUNCH}", timeout=120)
            return
    else:
        key("KEYCODE_HOME")
        time.sleep(1 if mode == "kill-1s" else 8)
    if mode == "recents-swipe":
        saves = run.log.grep(r"XrEditor.*(native save request|saved to the document|save failed)", m)
        data = run.pull_doc(name, f"s3-{mode}-file-after-swipe.docx")
        fparas, ferr = doc_ok(data)
        mf = miss(ws, fparas or [])
        if editor:
            run.check(S, "swiped away from Recents 2 s after typing: the typed text is in the saved file",
                      bool(ws) and ferr is None and not mf,
                      f"{len(ws) - len(mf)}/{len(ws)} on-screen words in the file ({ferr or 'docx ok'}); save lines: "
                      + (" | ".join(x.split("XrEditor", 1)[-1][:80] for x in saves) or "none"))
        sh(f"am start -W {LAUNCH}", timeout=120)
        time.sleep(4)
        fat = run.fatals(m)
        run.check(S, "relaunch after the swipe: the app starts, no FATAL / ANR", not fat and pid() is not None,
                  f"top={top_activity_s()}; " + " | ".join(fat[:3]), shot_name=f"s3-{mode}-relaunch")
        return
    if mode == "dka-switch":
        sh("am start -W -a android.settings.SETTINGS")
        time.sleep(4)
    saves = run.log.grep(r"XrEditor.*(native save request|saved to the document|save failed)", m)
    run.info(S, "after Home: save lines", " | ".join(x.split("XrEditor", 1)[-1][:100] for x in saves) or "none")
    killed = ""
    if "kill" in mode:
        p0 = pid()
        if mode == "am-kill":
            sh(f"am kill {PKG}")
            time.sleep(3)
            if pid():
                killed = "am kill left the process running; SIGKILL instead"
                sh(f"kill -9 {pid()}")
        elif p0:
            sh(f"kill -9 {p0}")
        time.sleep(3)
        run.check(S, "the app process is gone (as after the low-memory killer)", pid() is None,
                  f"pid {p0} -> {pid()} {killed}")
    if mode.startswith("dka"):
        destroyed = run.log.grep(r"XrEditor|wm_on_destroy_called: \[\d+,com.xrero.office.editor.EditorActivity", m)
        run.info(S, "Don't keep activities: editor lines after Home",
                 " | ".join(x.split("XrEditor", 1)[-1][:100] if "XrEditor" in x else "EditorActivity.onDestroy"
                            for x in destroyed[-8:]) or "none")
        if not any("wm_on_destroy_called" in x for x in destroyed):
            run.record(S, "Don't keep activities took effect (the editor activity was destroyed after Home)", "FAIL",
                       "no EditorActivity.onDestroy after Home: the setting did not reach the activity manager (harness)")
    file_after_bg = run.pull_doc(name, f"s3-{mode}-file-while-away.docx")
    fparas, ferr = doc_ok(file_after_bg)
    m2 = run.log.mark()
    sh(f"am start -W {LAUNCH}", timeout=120)
    # the editor's "ready" (or its / the WebView gate's too-old answer: then the update screen comes back)
    line = run.log.wait(xr.OPEN_RX, m2, 300)
    time.sleep(3)
    on_top = editor_on_top()
    shot = run.shot(f"s3-{mode}-after-return")
    if not editor:
        fat = run.fatals(m)
        run.check(S, "return after the process / activity went away: the screen comes back, no crash",
                  not fat and pid() is not None, f"top={top_activity_s()} fatal={len(fat)}")
        return
    eparas, p = run.probe_words() if line and "ready" in line else ([], {"err": "editor not ready"})
    miss_file = miss(ws, fparas or [])
    miss_editor = miss(ws, eparas)
    run.record(S, "returning shows the editor with the document", "PASS" if on_top and line and "ready" in line else "FAIL",
               f"top={top_activity_s()}; {line.split('XrEditor', 1)[-1][:80] if line else 'no ready line in 300 s'}",
               [shot] if shot else [])
    run.check(S, "no data loss: the typed text is in the saved file or back on screen", bool(ws) and (not miss_file or not miss_editor),
              f"file while away: {ferr or f'{len(ws) - len(miss_file)}/{len(ws)} typed words'}; editor after return: "
              f"{len(ws) - len(miss_editor)}/{len(ws)} typed words; probe err={p.get('err')}")
    run.check(S, "the ON_STOP save wrote the typed text before the app went away", bool(ws) and not miss_file,
              f"{len(miss_file)} of {len(ws)} typed words missing from the file; save lines: "
              + (" | ".join(x.split("XrEditor", 1)[-1][:80] for x in saves) or "none"))
    fat = run.fatals(m)
    run.check(S, "no FATAL / ANR", not fat, " | ".join(fat[:3]))
    run.close_editor_back(120)


# ============================================================================================ 4 renderer

def kill_renderers(sig):
    rp = renderer_pids()
    for p, _ in rp:
        sh(f"kill -{sig} {p}")
    return rp


@main_guard
def s4_renderer(run, how):
    """how: sigkill | sigsegv | page-crash | double | background | during-save"""
    S = f"4-renderer-{how}"
    hard_reset_app(run)
    run.launch_home()
    name = f"s4-{how}.docx"
    run.place(fx("reading_6p.docx"), name)
    orig = docx_paragraphs(open(fx("reading_6p.docx"), "rb").read())
    st, v = run.open_editor(name)
    if not editor_or_blocked(run, S, st, v):
        return
    ok, p = run.focus_editor()
    type_words(words("rnd", 12))
    time.sleep(2)
    ws, _ = on_screen(run, words("rnd", 12))
    app_pid = pid()
    m = run.log.mark()
    rp = []
    if how == "background":
        key("KEYCODE_HOME")
        run.log.wait(r"XrEditor.*(saved to the document|save failed)", m, 120)
        time.sleep(2)
        rp = kill_renderers(9)
        time.sleep(6)
        sh(f"am start -W {LAUNCH}", timeout=120)
    elif how == "during-save":
        r = run.save_editor_via_page()
        time.sleep(0.4)
        rp = kill_renderers(9)
        done = run.log.grep(r"XrEditor.*(saved to the document|save failed)", m)
        run.info(S, "renderer killed 0.4 s after the save started",
                 f"request={r}; save finished before the kill: {done[0].split('XrEditor', 1)[-1][:100] if done else 'no'}")
    elif how == "page-crash":
        res, err = run.cdp.send("Page.crash", {}, timeout=15)
        run.info(S, "DevTools Page.crash sent", f"result={res} err={err}")
    else:
        rp = kill_renderers(11 if how == "sigsegv" else 9)
    if rp:
        run.info(S, "renderer processes signalled", ", ".join(f"{p} {n[:70]}" for p, n in rp))
    ended = run.log.wait(r"XrEditor.*web renderer ended", m, 90)
    run.check(S, "the app saw the renderer end (onRenderProcessGone) and stayed alive",
              bool(ended) and pid() == app_pid, f"{ended.split('XrEditor', 1)[-1][:160] if ended else 'no line in 90 s'}; "
              f"pid {app_pid}->{pid()}")
    if how == "double":
        rec1 = run.log.wait(r"XrEditor.*recovered:", m, 240)
        run.info(S, "first loss recovered", rec1.split("XrEditor", 1)[-1][:120] if rec1 else "no", shot_name="s4-double-after-first")
        m1 = run.log.mark()
        kill_renderers(9)
        tl = run.log.wait(r"XrEditor.*not reopening \(too large\)", m1, 90)
        time.sleep(3)
        nodes = uia_dump()
        back = uia_find(nodes, text="Back to Documents")
        run.check(S, "second loss within 60 s: the too-large screen (Share / Back), app alive", bool(tl) and pid() == app_pid,
                  f"{tl.split('XrEditor', 1)[-1][:120] if tl else 'no too-large line'}; back button={'yes' if back else 'no'}",
                  shot_name="s4-double-too-large-screen")
        if back:
            uia_tap(back)
            time.sleep(3)
            run.check(S, "Back to Documents leaves the editor", not editor_on_top() and pid() == app_pid, top_activity_s())
        data = run.pull_doc(name, f"s4-{how}-file.docx")
        paras, err = doc_ok(data)
        run.check(S, "the file is intact after two renderer losses", err is None, err or f"{len(paras)} paragraphs")
        return
    rec = run.log.wait(r"XrEditor.*recovered: last saved version back on screen", m, 240)
    time.sleep(2)
    run.check(S, "the editor reopened the last saved version in a new WebView", bool(rec) and editor_on_top(),
              rec.split("XrEditor", 1)[-1][:140] if rec else "no 'recovered' line in 240 s",
              shot_name=f"s4-{how}-after-recovery")
    eparas, p = run.probe_words()
    ow = set(" ".join(orig).split())
    sw = set(" ".join(eparas).split())
    cover = len(ow & sw) / max(1, len(ow))
    run.check(S, "the document's own text is back on screen", bool(eparas) and cover >= 0.9,
              f"{cover:.0%} of the original's distinct words on screen ({len(eparas)} top-level paragraphs); "
              f"probe err={p.get('err')}")
    if how in ("background", "during-save"):
        data = run.pull_doc(name, f"s4-{how}-file.docx")
        paras, err = doc_ok(data)
        mw = miss(ws, paras or [])
        exp = "the save before the kill" if how == "background" else "the save or the previous version"
        run.check(S, f"the file is a valid .docx ({exp})", err is None,
                  f"{err or f'{len(paras)} paragraphs'}; typed words in file: {len(ws) - len(mw)}/{len(ws)}")
        if how == "background":
            run.check(S, "background loss: the edits saved at ON_STOP are back on screen", not miss(ws, eparas),
                      f"{len(ws) - len(miss(ws, eparas))}/{len(ws)} typed words on screen")
    # the editor works after the recovery: type, save, check the file (a space first: the tap may put the caret
    # inside a word, and the first typed word would join it)
    ok, p = run.focus_editor()
    w2 = words("aft", 6)
    type_text(" ")
    type_words(w2)
    m3 = run.log.mark()
    closed = run.close_editor_back(180)
    line = run.log.wait(r"XrEditor.*(saved to the document|save failed)", m3, 60)
    data = run.pull_doc(name, f"s4-{how}-final.docx")
    paras, err = doc_ok(data)
    run.check(S, "after the recovery: typing + Back saves", closed and err is None and not miss(w2, paras or []),
              f"closed={closed}; {line.split('XrEditor', 1)[-1][:100] if line else 'no save line'}; {err or 'docx ok'}; "
              f"{len(w2) - len(miss(w2, paras or []))}/{len(w2)} new words in the file")
    fat = run.fatals(m)
    run.check(S, "no FATAL / ANR of the app", not fat, " | ".join(fat[:3]))


# ============================================================================================ 5 low RAM

@main_guard
def s5_lowram(run):
    S0 = "5-low-ram"
    mem = sys_mem()
    run.info(S0, "device memory", json.dumps(mem))
    for name in ("large.docx", "xlarge.docx", "ar_reading_50p.docx"):
        infra_cell(run, f"{S0}-{name}", _s5_doc, run, S0, mem, name)


def _s5_doc(run, S0, mem, name):
    S = f"{S0}-{name}"
    hard_reset_app(run)
    run.launch_home()
    run.place(fx(name), name)
    orig = docx_paragraphs(open(fx(name), "rb").read())
    m = run.log.mark()
    t0 = time.time()
    st, v = run.open_editor(name, timeout=900)
    dt = time.time() - t0
    app = meminfo(pid() or PKG)
    rend = [meminfo(p).get("pss_kb") for p, _ in renderer_pids()]
    lmk = run.log.grep(r"lowmemorykiller|lmkd.*[Kk]ill|am_kill ", m)
    gone = run.log.grep(r"XrEditor.*(web renderer ended|too large)", m)
    run.add_series("lowram", {"doc": name, "state": st, "open_s": round(dt, 1), "app_pss_kb": app.get("pss_kb"),
                              "renderer_pss_kb": rend, "avail_kb": sys_mem().get("MemAvailable"), "lmk": len(lmk)})
    if st == "too-old":
        editor_or_blocked(run, S, st, v)
        return
    run.check(S, f"opens on a {mem.get('MemTotal', 0) // 1024} MB device", st == "ready",
              f"{st} {v} after {dt:.0f} s; app PSS {app.get('pss_kb')} KB, renderer PSS {rend} KB; "
              f"renderer losses {len(gone)}: {' | '.join(g.split('XrEditor', 1)[-1][:90] for g in gone[:3])}; "
              f"LMK/am_kill lines {len(lmk)}", shot_name=f"s5-{name}-opened")
    if lmk:
        run.info(S, "low-memory kills while opening", " | ".join(x[-140:] for x in lmk[:8]))
    if st != "ready":
        return
    p = run.cdp.probe()
    run.info(S, "pages in the editor", f"pages={p.get('pages')} paragraphs={p.get('nparas') or len(p.get('paras') or [])}")
    for _ in range(4):
        w, h = screen_size()
        sh(f"input swipe {w // 2} {int(h * 0.75)} {w // 2} {int(h * 0.25)} 300")
        time.sleep(1)
    run.shot(f"s5-{name}-scrolled")
    ok, p = run.focus_editor()
    type_words(words("lowr", 10))
    time.sleep(2)
    ws, _ = on_screen(run, words("lowr", 10))
    run.info(S, "typed words on screen before Back", f"{len(ws)}/10")
    out = sh(f"am send-trim-memory {PKG} RUNNING_CRITICAL")
    time.sleep(3)
    run.check(S, "onTrimMemory(RUNNING_CRITICAL) with the document open: app alive", pid() is not None,
              out.strip()[:120], shot_name=f"s5-{name}-after-trim")
    m2 = run.log.mark()
    closed = run.close_editor_back(900)
    line = run.log.wait(r"XrEditor.*(saved to the document|save failed)", m2, 120)
    data = run.pull_doc(name, f"s5-{name}")
    on_device = f"on the device {run.last_pull['device_bytes']} B (pulled {run.last_pull['pulled_bytes']} B)"
    paras, err = doc_ok(data)
    lost = [q for q in orig if q.strip() and q not in set(paras or [])]
    mw = miss(ws, paras or [])
    run.check(S, "Back saves; every original paragraph and the typed words are in the saved file",
              closed and err is None and len(lost) <= 1 and not mw,
              f"closed={closed}; {line.split('XrEditor', 1)[-1][:100] if line else 'no save line'}; {on_device}; "
              f"{err or f'{len(paras)} paragraphs, {len(data)} bytes'}; original paragraphs lost {len(lost)} of "
              f"{len([q for q in orig if q.strip()])} (1 may hold the typing): {' || '.join(x[:60] for x in lost[:3])}; "
              f"typed {len(ws) - len(mw)}/{len(ws)}")
    fat = run.fatals(m)
    run.check(S, "no FATAL / ANR", not fat, " | ".join(fat[:3]))


# ============================================================================================ 6 leaks

def slope(points):
    n = len(points)
    if n < 3:
        return None
    mx = sum(x for x, _ in points) / n
    my = sum(y for _, y in points) / n
    den = sum((x - mx) ** 2 for x, _ in points)
    return sum((x - mx) * (y - my) for x, y in points) / den if den else None


def devtools_targets(run):
    """The app WebView's DevTools targets now (one /json call): (pages, kinds). pages = targets of type 'page' - a
    WebView's document; the pre-warmed Word page that Home keeps behind it (EditorWarmup, F-014) is one. kinds = 'type
    name' of EVERY target, for the record: a page's dedicated worker - the warm page starts its x2t worker at once
    (web-android/xr-bridge-android.js startEarly) - is listed by the WebView as its own target of type 'worker', not
    as a page (scripts/release/cdp_eval.py counts pages the same way)."""
    ts = [t for t in run.cdp.targets() if "url" in t]
    kinds = [f"{t.get('type', '?')} {t.get('url', '').split('?', 1)[0].rstrip('/').rsplit('/', 1)[-1][:60]}" for t in ts]
    return len([t for t in ts if t.get("type") == "page"]), kinds


@main_guard
def s6_leaks(run, cycles):
    S = "6-open-close-leaks"
    hard_reset_app(run)
    run.launch_home()
    docs = []
    for src, name in (("blank.docx", "leak.docx"), ("blank.xlsx", "leak.xlsx"), ("blank.pptx", "leak.pptx"),
                      ("reading_6p.pdf", "leak.pdf")):
        run.place(fx(src), name)
        docs.append(name)
    time.sleep(3)
    app_pid = pid()
    gc(app_pid)
    base = meminfo(app_pid)
    base_pages, base_kinds = devtools_targets(run)
    run.add_series("leaks", {"cycle": 0, **base, "renderers": len(renderer_pids()), "pages": base_pages, "targets": base_kinds})
    run.info(S, "baseline (Home)", json.dumps(base))
    fails = restarts = 0
    open_ms = []
    too_old = False
    for i in range(1, cycles + 1):
        name = docs[(i - 1) % len(docs)]
        st, v = run.open_editor(name, timeout=300)
        if st == "too-old":
            # open/close cycles of the editor cannot run on this image: BLOCKED (with the update-screen check), and
            # no 200 cycles of the update screen
            editor_or_blocked(run, S, st, v)
            run.close_editor_back(120)
            return
        elif st == "ready":
            open_ms.append(v)
        else:
            fails += 1
            run.check(S, f"cycle {i}: {name} opens", False, str(v))
        if i % 50 == 1:
            run.shot(f"s6-cycle{i}-{name}")
        closed = run.close_editor_back(120)
        if not closed:
            fails += 1
            run.check(S, f"cycle {i}: Back closes {name}", False, top_activity_s())
            key("KEYCODE_BACK")
            time.sleep(3)
        p = pid()
        if p != app_pid:
            restarts += 1
            run.check(S, f"cycle {i}: same app process", False, f"pid {app_pid} -> {p}")
            app_pid = p
        if i % 10 == 0:
            time.sleep(2)
            gc(app_pid)
            gc(app_pid)
            mi = meminfo(app_pid)
            rps = renderer_pids()
            rpss = sum((meminfo(rp).get("pss_kb") or 0) for rp, _ in rps)
            pages, kinds = devtools_targets(run)
            pt = {"cycle": i, **mi, "renderers": len(rps), "renderer_pss_kb": rpss, "pages": pages, "targets": kinds}
            run.add_series("leaks", pt)
            say(f"cycle {i}: pss {mi.get('pss_kb')} java {mi.get('java_kb')} act {mi.get('activities')} "
                f"webviews {mi.get('webviews')} renderers {len(rps)} pages {pages}")
    ser = run.series.get("leaks", [])
    pts = [(p["cycle"], p["pss_kb"]) for p in ser if p.get("pss_kb") and p["cycle"] >= 20]
    jpts = [(p["cycle"], p["java_kb"]) for p in ser if p.get("java_kb") and p["cycle"] >= 20]
    s_pss = slope(pts)
    s_java = slope(jpts)
    last = ser[-1] if ser else {}
    first = ser[0] if ser else {}
    run.record(S, "open/close cycles run", "INFO",
               f"{cycles} cycles; open failures {fails}; process restarts {restarts}; editor runnable={not too_old}; "
               f"open ms median {sorted(open_ms)[len(open_ms) // 2] if open_ms else '-'}")
    run.check(S, "no open/close failure and no process restart", fails == 0 and restarts == 0, f"{fails} failures, {restarts} restarts")
    run.check(S, "no leaked activity or WebView after the cycles (GC'd counts back to the Home baseline)",
              (last.get("activities") or 0) <= (first.get("activities") or 1) and (last.get("webviews") or 0) <= (first.get("webviews") or 0)
              and last.get("pages", 0) <= 1,
              f"Activities {first.get('activities')} -> {last.get('activities')}, WebViews {first.get('webviews')} -> "
              f"{last.get('webviews')}, DevTools pages {first.get('pages')} -> {last.get('pages')}, renderers "
              f"{first.get('renderers')} -> {last.get('renderers')}; DevTools targets {first.get('targets')} -> "
              f"{last.get('targets')}")
    limit = 150.0
    run.check(S, f"PSS trend over cycles 20-{cycles} below {limit:.0f} KB per cycle", s_pss is not None and s_pss < limit,
              f"PSS slope {s_pss if s_pss is None else round(s_pss, 1)} KB/cycle; Java heap slope "
              f"{s_java if s_java is None else round(s_java, 1)} KB/cycle; PSS {first.get('pss_kb')} -> {last.get('pss_kb')} KB; "
              f"Java {first.get('java_kb')} -> {last.get('java_kb')} KB; renderer PSS {last.get('renderer_pss_kb')} KB")
    fat = run.fatals()
    run.check(S, "no FATAL / ANR", not fat, " | ".join(fat[:3]))


# ============================================================================================ 7 network

def wall_nodes(timeout=30):
    end = time.time() + timeout
    nodes = []
    while time.time() < end:
        nodes = uia_dump()
        if uia_find(nodes, rid="xr-acct-wall") or uia_find(nodes, rid="xr-acct-email"):
            return nodes
        time.sleep(2)
    return nodes


def clear_field():
    sh("input keyevent KEYCODE_MOVE_END")
    sh("input keyevent " + " ".join(["67"] * 45))


def fill(rid, text):
    nodes = uia_dump()
    n = uia_find(nodes, rid=rid)
    if not n:
        return False
    uia_tap(n)
    time.sleep(0.6)
    clear_field()
    sh(f"input text '{text}'")
    time.sleep(0.4)
    return True


ACCT_LOG = r"XR account: (no answer|answer) "


def wall_message(nodes):
    """the wall's error banner (xr-acct-error): its text, or the text of the nodes inside it (the banner merges its
    children for TalkBack, so uiautomator may put the words on the child); None when there is no banner"""
    err = uia_find(nodes, rid="xr-acct-error")
    if not err:
        return None
    t = err["text"] or err["desc"]
    b = err["bounds"]
    if not t and b:
        t = " ".join((n["text"] or n["desc"]) for n in nodes
                     if n is not err and n["bounds"] and (n["text"] or n["desc"])
                     and b[0] <= n["bounds"][0] and b[1] <= n["bounds"][1] and n["bounds"][2] <= b[2] and n["bounds"][3] <= b[3])
    return t or "(error banner shown; its text was not readable)"


def attempt(run, S, label, create=False, timeout=90, during=None):
    """a fresh wall (force-stop + launch: no message left from the previous attempt), fills it and submits with the
    keyboard's Go key on the password field (ImeAction.Go -> submit); the Continue button only when no request
    started within 6 s. Never Back: the wall has no back handler (by design), Back leaves the app.
    returns (message shown or None, seconds, home reached, why); why carries the app's own log line of the answer"""
    sh(f"am force-stop {PKG}")
    run.launch_home(test_session=False)
    nodes = wall_nodes()
    tab = uia_find(nodes, rid="xr-acct-tab-new" if create else "xr-acct-tab-in")
    if tab:
        uia_tap(tab)
        time.sleep(1)
    if create:
        fill("xr-acct-name", "Stress Test")
    fill("xr-acct-email", "stress.offline@example.invalid")
    fill("xr-acct-password", "NotARealPassword1")
    m = run.log.mark()
    t0 = time.time()
    key("KEYCODE_ENTER")
    fired = False
    tapped = False
    answer = ""
    answer_t = None
    while time.time() - t0 < timeout:
        if during and not fired and time.time() - t0 > during[0]:
            during[1]()
            fired = True
        nodes = uia_dump()
        lines = run.log.grep(ACCT_LOG, m)
        if lines and answer_t is None:
            answer, answer_t = lines[0].split("XR account:", 1)[1].strip(), time.time() - t0
        msg = wall_message(nodes)
        if msg:
            return msg, time.time() - t0, False, f"app log: {answer or '-'}"
        if nodes and not uia_find(nodes, rid="xr-acct-wall") and not uia_find(nodes, rid="xr-acct-email"):
            return None, time.time() - t0, True, f"left the wall ({top_activity_s()}); app log: {answer or '-'}"
        if not tapped and time.time() - t0 > 6 and not lines and not run.log.grep(r"XR account", m):
            sub = uia_find(nodes, rid="xr-acct-submit")
            if sub and sub["bounds"]:
                w, h = xr.screen_size()
                if (sub["bounds"][1] + sub["bounds"][3]) / 2 > h * 0.55:   # under the keyboard: scroll the form up
                    sh(f"input swipe {w // 2} {int(h * 0.45)} {w // 2} {int(h * 0.2)} 300")
                    time.sleep(1)
                    sub = uia_find(uia_dump(), rid="xr-acct-submit") or sub
                run.info(S, f"{label}: the Go key started no request in 6 s - Continue tapped", str(sub["bounds"]))
                uia_tap(sub)
            tapped = True
        time.sleep(1)
    return None, time.time() - t0, False, f"timeout; app log: {answer or '-'}" + (f" after {answer_t:.1f} s" if answer_t else "")


def iptables(action, target):
    for tool in ("iptables", "ip6tables"):
        extra = " --reject-with tcp-reset" if target == "REJECT" else ""
        sh(f"{tool} {action} OUTPUT -p tcp --dport 443 -j {target}{extra}")


@main_guard
def s7_network(run):
    S = "7-network"
    hard_reset_app(run)
    airplane(False)
    sh(f"pm clear {PKG}")
    m0 = run.log.mark()
    run.launch_home(test_session=False)
    nodes = wall_nodes(40)
    run.check(S, "fresh install shows the account wall", bool(uia_find(nodes, rid="xr-acct-wall") or uia_find(nodes, rid="xr-acct-email")),
              f"{len(nodes)} nodes", shot_name="s7-wall")

    # a) airplane mode: sign in
    airplane(True)
    run.info(S, "airplane on", xr.net_state())
    msg, dt, home, why = attempt(run, S, "airplane sign-in")
    run.check(S, "airplane mode: Sign in answers with a message within 30 s, no crash",
              bool(msg) and dt < 30 and pid() is not None, f"{dt:.1f} s: {msg or why}", shot_name="s7-airplane-signin")
    # b) airplane mode: create account
    msg, dt, home, why = attempt(run, S, "airplane create", create=True)
    run.check(S, "airplane mode: Create account answers with a message within 30 s",
              bool(msg) and dt < 30, f"{dt:.1f} s: {msg or why}", shot_name="s7-airplane-create")
    airplane(False)
    time.sleep(5)

    # c) server refuses the connection (TCP reset on 443)
    iptables("-I", "REJECT")
    msg, dt, home, why = attempt(run, S, "reject")
    run.check(S, "server unreachable (connection reset): a message within 30 s", bool(msg) and dt < 30,
              f"{dt:.1f} s: {msg or why}", shot_name="s7-reject")
    iptables("-D", "REJECT")

    # d) server does not answer (packets dropped): the 25 s timeout, a rotation while waiting
    iptables("-I", "DROP")
    msg, dt, home, why = attempt(run, S, "drop", timeout=120,
                                 during=(6, lambda: (set_rotation(1), time.sleep(3), set_rotation(0))))
    run.check(S, "server silent (packets dropped) + rotation while waiting: a message or a usable form within 120 s, no crash",
              (bool(msg) or why == "timeout" and uia_find(uia_dump(), rid="xr-acct-submit") is not None) and pid() is not None,
              f"{dt:.1f} s: {msg or why}", shot_name="s7-drop-rotated")
    if not msg:
        nodes = uia_dump()
        sub = uia_find(nodes, rid="xr-acct-submit")
        run.info(S, "after the rotation the request's answer is not shown (the form was recreated)",
                 f"submit enabled={sub['enabled'] if sub else None}")
    msg, dt, home, why = attempt(run, S, "drop-norotate", timeout=120)
    run.check(S, "server silent, no rotation: the timeout message within 60 s", bool(msg) and dt < 60,
              f"{dt:.1f} s: {msg or why}", shot_name="s7-drop")
    # e) airplane mode switched on while a request hangs
    msg, dt, home, why = attempt(run, S, "drop-then-airplane", timeout=120, during=(4, lambda: airplane(True)))
    run.check(S, "airplane mode switched on during a hanging request: a message within 60 s, no crash",
              bool(msg) and dt < 60 and pid() is not None, f"{dt:.1f} s: {msg or why}", shot_name="s7-drop-airplane")
    iptables("-D", "DROP")
    airplane(False)
    time.sleep(5)

    # f) privacy link on the wall while offline
    airplane(True)
    nodes = wall_nodes()
    pr = uia_find(nodes, rid="xr-acct-privacy")
    if pr:
        uia_tap(pr)
        time.sleep(6)
        run.info(S, "privacy link while offline opens", top_activity_s(), shot_name="s7-privacy-offline")
        key("KEYCODE_BACK")
        time.sleep(3)
        if PKG not in xr.top_activity():
            sh(f"am start -W {LAUNCH}")
            time.sleep(3)
        run.check(S, "back from the privacy page returns to the wall, app alive", pid() is not None and PKG in xr.top_activity(),
                  top_activity_s())

    # g) signed in (test session) and offline: Home and an editor work
    sh(f"am force-stop {PKG}")
    run.launch_home(test_session=True)
    time.sleep(4)
    nodes = uia_dump()
    run.check(S, "offline + signed in: Home (not the wall)", not uia_find(nodes, rid="xr-acct-wall"), f"{len(nodes)} nodes",
              shot_name="s7-home-offline")
    run.place(fx("blank.docx"), "s7.docx")
    st, v = run.open_editor("s7.docx")
    if editor_or_blocked(run, S, st, v):
        ok, p = run.focus_editor()
        type_words(words("off", 8))
        time.sleep(2)
        ws, _ = on_screen(run, words("off", 8))
        m = run.log.mark()
        closed = run.close_editor_back(180)
        data = run.pull_doc("s7.docx", "s7-offline.docx")
        paras, err = doc_ok(data)
        run.check(S, "offline: open, type, Back saves", closed and err is None and bool(ws) and not miss(ws, paras or []),
                  f"{err or 'docx ok'}; typed {len(ws) - len(miss(ws, paras or []))}/{len(ws)}")
    airplane(False)
    time.sleep(5)

    # h) the control: one made-up sign-in online (the server's own error; no account is created)
    sh(f"am force-stop {PKG}")
    sh(f"pm clear {PKG}")
    run.launch_home(test_session=False)
    msg, dt, home, why = attempt(run, S, "online control")
    run.check(S, "online control (made-up email): the server's refusal is shown as a message", bool(msg) and not home,
              f"{dt:.1f} s: {msg or why}", shot_name="s7-online-control")
    fat = run.fatals(m0)
    run.check(S, "no FATAL / ANR", not fat, " | ".join(fat[:3]))


# ============================================================================================ main

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--suite", required=True, choices=["monkey", "lifecycle", "lowram", "leaks", "network"])
    ap.add_argument("--api", default="?")
    ap.add_argument("--apk", required=True)
    ap.add_argument("--fixtures", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--seeds", default="11,23,37,41,53,67,79,83,97,101")
    ap.add_argument("--events", type=int, default=20000)
    ap.add_argument("--throttle", type=int, default=40)
    ap.add_argument("--cycles", type=int, default=200)
    ap.add_argument("--only", default="", help="comma list of scenario keys inside the suite (default: all)")
    a = ap.parse_args()
    for f in os.listdir(a.fixtures):
        FX[f] = os.path.join(a.fixtures, f)
    os.makedirs(a.out, exist_ok=True)
    run = xr.Run(a.out, a.api, a.suite)
    try:
        run.setup(a.apk)
    except xr.InstallFailed as e:
        # loud and at once: no scenario can run without the app (results.json has the FAIL row, device.json the
        # adb answers)
        print(f"::error title=stress {a.suite} API {a.api}: the app is not installed::{str(e)[:1500]}", flush=True)
        sys.exit(1)
    only = set(x for x in a.only.split(",") if x)

    def want(k):
        return not only or k in only

    gone = None
    try:
        if a.suite == "monkey":
            s1_monkey(run, [int(s) for s in a.seeds.split(",") if s], a.events, a.throttle)
        elif a.suite == "lifecycle":
            if want("config"):
                s2_config(run)
            for mode in ("am-kill", "kill-1s", "dka", "dka-switch", "recents-swipe"):
                if want(mode):
                    infra_cell(run, f"3-background-{mode}", s3_background, run, mode)
            for how in ("sigkill", "sigsegv", "page-crash", "background", "during-save", "double"):
                if want(how):
                    infra_cell(run, f"4-renderer-{how}", s4_renderer, run, how)
        elif a.suite == "lowram":
            s5_lowram(run)
        elif a.suite == "leaks":
            s6_leaks(run, a.cycles)
        elif a.suite == "network":
            s7_network(run)
    except xr.InstallFailed as e:
        gone = e                          # recorded as ERROR by main_guard; the remaining scenarios are not run
    except xr.Infra as e:
        # adb lost the emulator outside a guarded cell: INFRA (not the app), the remaining scenarios are not run
        run.record(a.suite, "suite stopped: adb lost the emulator", "INFRA", f"{e}"[:600])
    finally:
        try:
            if IME_OFF["ids"] or IME_OFF["pkgs"]:
                ime_on()
        except Exception:  # noqa: BLE001
            pass
        try:
            iptables("-D", "DROP")
            iptables("-D", "REJECT")
            airplane(False)
            reset_display()
        except Exception:  # noqa: BLE001
            pass
        run.collect()
    if gone is not None:
        print(f"::error title=stress {a.suite} API {a.api}: the app is not installed::{str(gone)[:1500]}", flush=True)
    bad = [r for r in run.results if r["status"] in ("FAIL", "ERROR", "INVALID")]
    blocked = [r for r in run.results if r["status"] == "BLOCKED"]
    print(f"\n{a.suite} API {a.api}: {len(run.results)} records, {len(bad)} FAIL/ERROR/INVALID, {len(blocked)} BLOCKED "
          "(the emulator cannot run the editor: never a pass)")
    for r in bad:
        print(f"  {r['status']} {r['scenario']} / {r['check']}: {r['detail'][:300]}")
    for r in blocked:
        print(f"  BLOCKED {r['scenario']}: {r['detail'][:200]}")
    for r in [r for r in run.results if r["status"] == "INFRA"]:
        # not the app, and never a pass: the cell has to run again on a healthy emulator
        print(f"::warning title=stress {a.suite} API {a.api}: INFRA (adb lost the emulator; not measured)::"
              f"{r['scenario']} / {r['check']}: {r['detail'][:300]}", flush=True)
    sys.exit(1 if bad or gone is not None else 0)


if __name__ == "__main__":
    main()
