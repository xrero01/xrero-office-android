#!/usr/bin/env python3
"""webview_share.py [--min 105] [--weeks 4] [--tsv <local copy>] --md share.md --out share.json

How much real traffic still runs an Android System WebView older than the app's minimum - the public evidence for
docs/webview/WEBVIEW-MINIMUM.md section 4. Source: Wikimedia's published pageview counts by OS version and browser
version (weekly, cells under the publication threshold are "Redacted"):
  https://analytics.wikimedia.org/published/datasets/periodic/reports/metrics/browser/all_sites_by_os_and_browser.tsv
Browser family "Chrome Mobile WebView" = in-app web views on Android.

These are PAGEVIEWS of apps that show Wikipedia in a WebView, not devices; heavy readers weigh more and devices that
never go online are absent. Redacted cells can hide old WebViews (each below the threshold) - reported, not guessed."""
import argparse, csv, io, json, sys, urllib.request

URL = "https://analytics.wikimedia.org/published/datasets/periodic/reports/metrics/browser/all_sites_by_os_and_browser.tsv"


def num(x):
    try:
        return int(x)
    except (TypeError, ValueError):
        return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--min", type=int, default=105)
    ap.add_argument("--weeks", type=int, default=4)
    ap.add_argument("--tsv")
    ap.add_argument("--md", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    if a.tsv:
        text = open(a.tsv, encoding="utf-8").read()
    else:
        req = urllib.request.Request(URL, headers={"User-Agent": "webview-share-check/1.0 (CI)"})
        with urllib.request.urlopen(req, timeout=300) as r:
            text = r.read().decode("utf-8")
    rows = [r for r in csv.DictReader(io.StringIO(text), delimiter="\t") if r["browser_family"] == "Chrome Mobile WebView"]
    weeks = sorted({r["date"] for r in rows})[-a.weeks:]
    rows = [r for r in rows if r["date"] in weeks]
    v = lambda r: int(r["view_count"])
    total = sum(map(v, rows))
    android = lambda r: r["os_family"] == "Android"
    ge10 = [r for r in rows if android(r) and (num(r["os_major"]) or 0) >= 10]
    ge10_major = [r for r in ge10 if num(r["browser_major"]) is not None]
    old = [r for r in rows if num(r["browser_major"]) is not None and num(r["browser_major"]) < a.min]
    a10 = [r for r in rows if android(r) and r["os_major"] == "10"]
    res = {
        "source": URL, "weeks": weeks, "minimum": a.min, "webview_pageviews": total,
        "android10plus_published": sum(map(v, ge10)),
        "android10plus_published_with_major": sum(map(v, ge10_major)),
        "android10plus_oldest_published_major": min([num(r["browser_major"]) for r in ge10_major] or [0]),
        "android10plus_below_minimum": sum(v(r) for r in ge10_major if num(r["browser_major"]) < a.min),
        "android10_pageviews": sum(map(v, a10)),
        "android10_majors": sorted({r["browser_major"] for r in a10}),
        "below_minimum_cells": [{"date": r["date"], "os": "%s %s" % (r["os_family"], r["os_major"]),
                                 "webview": r["browser_major"], "views": v(r)} for r in old],
        "below_minimum_any_os": sum(map(v, old)),
        "major_redacted": sum(v(r) for r in rows if num(r["browser_major"]) is None),
        "os_redacted_or_other": sum(v(r) for r in rows if not android(r) or num(r["os_major"]) is None),
    }
    json.dump(res, open(a.out, "w", encoding="utf-8"), indent=1)
    pct = lambda n: "%.2f %%" % (100.0 * n / total) if total else "-"
    md = ["## Old WebViews in public traffic (Wikimedia, weeks of %s)" % ", ".join(weeks), "",
          "Chrome Mobile WebView pageviews: %d. Pageviews, not devices." % total, "",
          "| | pageviews | share |", "|---|---|---|",
          "| Android 10+ with OS and WebView version published | %d | %s |" % (res["android10plus_published_with_major"],
                                                                         pct(res["android10plus_published_with_major"])),
          "| ... of which WebView older than %d | %d | %s |" % (a.min, res["android10plus_below_minimum"],
                                                               pct(res["android10plus_below_minimum"])),
          "| oldest WebView published on Android 10+ | %s | |" % res["android10plus_oldest_published_major"],
          "| Android 10 (WebView versions: %s) | %d | %s |" % (", ".join(res["android10_majors"]) or "-",
                                                             res["android10_pageviews"], pct(res["android10_pageviews"])),
          "| WebView older than %d, any OS | %d | %s |" % (a.min, res["below_minimum_any_os"], pct(res["below_minimum_any_os"])),
          "| WebView version redacted (could hide old ones) | %d | %s |" % (res["major_redacted"], pct(res["major_redacted"])),
          "| OS redacted or not Android | %d | %s |" % (res["os_redacted_or_other"], pct(res["os_redacted_or_other"])),
          "", "Cells older than the minimum: " + (", ".join("%s %s WebView %s: %d" % (c["date"], c["os"], c["webview"], c["views"])
                                                         for c in res["below_minimum_cells"]) or "none"), "",
          "Source: " + URL]
    open(a.md, "w", encoding="utf-8").write("\n".join(md) + "\n")
    print("\n".join(md))


if __name__ == "__main__":
    sys.exit(main())
