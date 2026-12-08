#!/usr/bin/env python3
"""trace_draws.py <out dir> [--md FILE] - where the CPU went during a cold editor open, from the Perfetto traces that
scripts/perf/run-ab.sh pulls (first iteration of each EditorBenchmark test, per build and round). Diagnostics only:
it never fails a job (exit 0 always; "not analysed" with the reason when trace_processor is not available).

For the window of the first XR.editor.ready section (EditorActivity.onCreate -> the document on screen), split at the
end of XR.editor.loaded (the engine has the document), per trace:
  - the app's RenderThread: DrawFrame slices (count, ms) and the WebView's draw functor inside them (slices whose name
    has "drawgl" / "functor", any case): on the CI emulator (-gpu swiftshader_indirect) each WebView frame is
    composited and rasterised in software, on the CPUs the page's boot needs (finding F-014: the investigation of the
    traces of perf-fix run 47779994324 put most of a 5.5 s cold open's RenderThread time into such draws; this script
    measures it on every A/B run);
  - CPU (sched) of the WebView's in-process GPU thread (Chrome_InProcGpuThread), of the renderer's main thread
    (CrRendererMain) and of the app's UI thread, and the UI thread's postAndWait (it waits for RenderThread);
  - the RenderThread slice names with the most time (so a renamed slice is seen, not silently counted as 0).

Needs the `perfetto` Python package (pip install perfetto; it fetches trace_processor on first use)."""
import argparse
import glob
import json
import os
import re
import sys

READY, LOADED = "XR.editor.ready", "XR.editor.loaded"


def clip(ts, dur, a, b):
    return max(0, min(ts + dur, b) - max(ts, a))


def q(tp, sql):
    return list(tp.query(sql))


def analyse(tp):
    app = q(tp, """
        select p.upid as upid, p.pid as pid, s.ts as ts, s.dur as dur
        from slice s join process_track t on s.track_id = t.id join process p using (upid)
        where s.name = '%s' order by s.ts limit 1""" % READY)
    if not app:
        return {"error": "no %s section in the trace" % READY}
    upid, pid, a, dur = app[0].upid, app[0].pid, app[0].ts, app[0].dur
    if dur is None or dur <= 0:
        return {"error": "%s has no end in the trace" % READY}
    b = a + dur
    ld = q(tp, """select s.ts + s.dur as e from slice s join process_track t on s.track_id = t.id
                  where t.upid = %d and s.name = '%s' order by s.ts limit 1""" % (upid, LOADED))
    m = ld[0].e if ld and ld[0].e else b
    m = min(max(m, a), b)
    phases = (("before", a, m), ("after", m, b))

    def threads(where, proc_where):
        return [(r.utid, r.name) for r in q(tp, """select t.utid as utid, t.name as name from thread t
            join process p using (upid) where (%s) and (%s)""" % (where, proc_where))]

    app_proc = "p.upid = %d" % upid
    rt = threads("t.name = 'RenderThread'", app_proc)
    ui = threads("t.tid = %d" % pid, app_proc)
    gpu = threads("t.name like 'Chrome_InProcGp%'", app_proc)
    rmain = threads("t.name like 'CrRendererMain%'", "p.name like '%sandboxed_process%'")

    def slices(utids, name_sql):
        if not utids:
            return []
        return q(tp, """select s.ts as ts, s.dur as dur, s.name as name, s.depth as depth from slice s
            join thread_track tt on s.track_id = tt.id where tt.utid in (%s) and (%s)
            and s.ts < %d and s.ts + s.dur > %d""" % (",".join(str(u) for u, _ in utids), name_sql, b, a))

    def cpu(utids):
        if not utids:
            return None
        rows = q(tp, """select ts, dur from sched_slice where utid in (%s) and ts < %d and ts + dur > %d"""
                 % (",".join(str(u) for u, _ in utids), b, a))
        return {k: round(sum(clip(r.ts, r.dur, x, y) for r in rows) / 1e6) for k, x, y in phases}

    def summed(rows):
        return {k: {"n": sum(1 for r in rows if x <= r.ts < y), "ms": round(sum(clip(r.ts, r.dur, x, y) for r in rows) / 1e6)}
                for k, x, y in phases}

    out = {
        "windowMs": round(dur / 1e6), "loadedAtMs": round((m - a) / 1e6),
        "drawFrames": summed(slices(rt, "s.name like 'DrawFrame%'")),
        "functor": summed(slices(rt, "lower(s.name) like '%drawgl%' or lower(s.name) like '%functor%'")),
        "postAndWait": summed(slices(ui, "s.name like '%postAndWait%'")),
        "cpu": {"gpuThread": cpu(gpu), "rendererMain": cpu(rmain), "uiThread": cpu(ui), "renderThread": cpu(rt)},
    }
    if rt:
        top = q(tp, """select s.name as name, count(*) as n, sum(s.dur) as d from slice s join thread_track tt
            on s.track_id = tt.id where tt.utid in (%s) and s.ts >= %d and s.ts < %d
            group by s.name order by d desc limit 6""" % (",".join(str(u) for u, _ in rt), a, b))
        out["renderThreadTop"] = [[re.sub(r"\d+", "N", r.name or "")[:40], r.n, round((r.d or 0) / 1e6)] for r in top]
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--md")
    a = ap.parse_args()
    traces = sorted(glob.glob(os.path.join(a.out, "device-out", "*", "*.perfetto-trace")))
    md = ["### Where the CPU went in the first cold open of each run (Perfetto, diagnostics)", "",
          "Window = XR.editor.ready (onCreate -> on screen), split at the end of XR.editor.loaded (engine has the "
          "document): **before / after** ms. DrawFrame = the app's RenderThread frames; functor = the WebView's draw "
          "inside them (software GL on this emulator); CPU = sched time of the thread.", ""]
    if not traces:
        md.append("not analysed: no trace pulled")
    else:
        try:
            from perfetto.trace_processor import TraceProcessor
        except Exception as e:  # noqa: BLE001 - diagnostics only
            TraceProcessor = None
            md.append("not analysed: the perfetto package is not available (%s)" % e)
        if TraceProcessor:
            md += ["| run | test | window | loaded at | DrawFrame n / ms | functor ms | GPU thread CPU | renderer main CPU "
                   "| UI postAndWait | RenderThread top |", "|---|---|---|---|---|---|---|---|---|---|"]
            for t in traces:
                run = os.path.basename(os.path.dirname(t))
                test = re.search(r"(editorReady\w+?|memory\w+?)_iter", os.path.basename(t))
                test = test.group(1) if test else os.path.basename(t)[:40]
                try:
                    tp = TraceProcessor(trace=t)
                    try:
                        r = analyse(tp)
                    finally:
                        tp.close()
                except Exception as e:  # noqa: BLE001
                    r = {"error": "%s: %s" % (type(e).__name__, str(e)[:200])}
                print(json.dumps({"run": run, "test": test, **r}))
                if "error" in r:
                    md.append("| %s | %s | %s | | | | | | | |" % (run, test, r["error"]))
                    continue

                def ba(x, key="ms"):
                    return "%s / %s" % (x["before"][key], x["after"][key]) if x else "-"

                c = r["cpu"]
                md.append("| %s | %s | %d | %d | %s n, %s ms | %s | %s | %s | %s | %s |" % (
                    run, test, r["windowMs"], r["loadedAtMs"], ba(r["drawFrames"], "n"), ba(r["drawFrames"]),
                    ba(r["functor"]), ("%s / %s" % (c["gpuThread"]["before"], c["gpuThread"]["after"])) if c["gpuThread"] else "-",
                    ("%s / %s" % (c["rendererMain"]["before"], c["rendererMain"]["after"])) if c["rendererMain"] else "-",
                    ba(r["postAndWait"]), "; ".join("%s x%d %d" % tuple(x) for x in r.get("renderThreadTop", [])[:3])))
    text = "\n".join(md) + "\n"
    print(text)
    if a.md:
        open(a.md, "w", encoding="utf-8").write(text)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as e:  # noqa: BLE001 - never fail the job
        print("trace_draws.py: not analysed (%s: %s)" % (type(e).__name__, e))
        sys.exit(0)
