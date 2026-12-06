"""report.py <device out dir> --profile <name> --app-commit <sha> [--fixtures <dir>] [--verify <json>] [--md <out.md>]

One report of a real-user run on one emulator profile: every step of every test (realuser-out/steps-*.json, written
on the device) as a PASS / FAIL table with its numbers and screenshot names, then the independent python check of the
saved files (verify_saved.py) and the document facts (fixtures.json, LibreOffice page count). Prints the Markdown.
"""
import glob
import json
import os
import sys


def arg(name, default=None):
    a = sys.argv
    return a[a.index(name) + 1] if name in a else default


def main():
    out = sys.argv[1]
    dev = os.path.join(out, "realuser-out")
    md = [f"## Real-user flow - {arg('--profile', '?')}", ""]
    md.append(f"App commit under test: `{arg('--app-commit', '?')}` ({arg('--app-ref', '?')})")
    if os.path.exists(os.path.join(out, "device.txt")):
        md += ["", "```", open(os.path.join(out, "device.txt"), encoding="utf-8").read().strip(), "```"]
    fx = arg("--fixtures")
    if fx and os.path.exists(os.path.join(fx, "fixtures.json")):
        f = json.load(open(os.path.join(fx, "fixtures.json"), encoding="utf-8"))
        c = f["docx"]["counts"]
        md.append("")
        md.append(f"Documents: real-200p.docx {f['files']['real-200p.docx']:,} B ({c['pages']} pages planned, "
                  f"{c['headings1']} chapters, {c['tables']} tables, {c['images']} pictures, {c['footnotes']} footnotes); "
                  f"real-30sheets.xlsx {f['files']['real-30sheets.xlsx']:,} B ({f['xlsx']['sheets']} sheets); "
                  f"real-60slides.pptx {f['files']['real-60slides.pptx']:,} B ({f['pptx']['slides']} slides).")
        lo = os.path.join(fx, "libreoffice-pages.txt")
        if os.path.exists(lo):
            md.append(f"LibreOffice page count of real-200p.docx: {open(lo).read().strip()}")
    totals = {"PASS": 0, "FAIL": 0, "INFO": 0, "SKIP": 0}
    files = sorted(glob.glob(os.path.join(dev, "steps-*.json")))
    if not files:
        md += ["", "**No step table came back from the device** (the instrumentation did not run or crashed: see "
               "instrument-*.txt and logcat.txt)."]
    for path in files:
        s = json.load(open(path, encoding="utf-8"))
        md += ["", f"### {s['test']}", "", "| step | what | result | ms | detail | screenshots |", "|---|---|---|---|---|---|"]
        for r in s["steps"]:
            totals[r["status"]] = totals.get(r["status"], 0) + 1
            shots = ", ".join(r.get("shots", []))
            detail = r["detail"].replace("|", "/").replace("\n", " ")[:700]
            md.append(f"| {r['id']} | {r['title']} | **{r['status']}** | {r.get('ms', '')} | {detail} | {shots} |")
        if s.get("metrics"):
            md += ["", "<details><summary>numbers</summary>", "", "```json",
                   json.dumps(s["metrics"], ensure_ascii=False, indent=1)[:4000], "```", "</details>"]
    v = arg("--verify")
    if v and os.path.exists(v):
        rows = json.load(open(v, encoding="utf-8"))
        md += ["", "### Saved files, checked in python (verify_saved.py)", "", "| id | check | result | detail |", "|---|---|---|---|"]
        for r in rows:
            totals[r["status"]] = totals.get(r["status"], 0) + 1
            md.append(f"| {r['id']} | {r['title']} | **{r['status']}** | {r['detail'].replace('|', '/')[:700]} |")
    md.insert(2, f"**{totals['PASS']} PASS, {totals['FAIL']} FAIL** ({totals['INFO']} info rows, {totals['SKIP']} skipped)")
    md.insert(3, "")
    text = "\n".join(md) + "\n"
    print(text)
    if arg("--md"):
        open(arg("--md"), "w", encoding="utf-8").write(text)


if __name__ == "__main__":
    main()
