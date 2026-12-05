#!/usr/bin/env python3
"""What the scan build flag puts into the release app, as evidence for the Play Data safety answer.

Usage: data_safety_evidence.py <deps-off.txt> <manifest-off.xml> <deps-on.txt> <manifest-on.xml> <out.md>

deps-*.txt     ./gradlew :app:dependencies --configuration releaseRuntimeClasspath  (-Pxr.scan.mlkit=false|true)
manifest-*.xml the merged release manifest of :app for the same flag

Fails (exit 1) when the DEFAULT build (flag off) carries any ML Kit / Firebase / Google data-transport library or any
permission outside the plan's allow-list, or when EITHER build declares a provider that starts ML Kit / Firebase when
the app process starts (MlKitInitProvider, FirebaseInitProvider): with the flag on, ML Kit must start with the first
scan, not at launch. Otherwise the flag-on build is reported, not judged: that is the owner's decision.
"""
import re
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
ALLOWED_PERMISSIONS = {"android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"}
# libraries that collect or send diagnostics on their own (ML Kit's logging goes through Google's data transport)
TELEMETRY = re.compile(r"(com\.google\.mlkit|com\.google\.android\.datatransport|com\.google\.firebase|"
                       r"play-services-mlkit)", re.I)
# content providers run when the app process starts, before any screen: these would start ML Kit / Firebase then
LAUNCH_TIME_INIT = re.compile(r"\.(MlKitInitProvider|FirebaseInitProvider)$")


def artifacts(path):
    found = set()
    for line in open(path, encoding="utf-8", errors="replace"):
        m = re.search(r"--- ([\w.\-]+:[\w.\-]+)(?::([\w.\-]+))?(?: -> ([\w.\-]+))?", line)
        if m:
            found.add(f"{m.group(1)}:{m.group(3) or m.group(2) or '?'}")
    return found


def components(path):
    root = ET.parse(path).getroot()
    # androidx.core defines this signature-level permission for the app itself (ContextCompat.registerReceiver
    # with RECEIVER_NOT_EXPORTED); it grants nothing to anyone else and is not a user-data permission
    own = (root.get("package") or "") + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    out = {"uses-permission": set(), "activity": set(), "service": set(), "receiver": set(), "provider": set(),
           "meta-data": set()}
    for el in root.iter():
        tag = el.tag
        if tag in ("uses-permission", "uses-permission-sdk-23"):
            name = el.get(ANDROID + "name")
            if name != own:
                out["uses-permission"].add(name)
        elif tag in out and tag != "uses-permission":
            out[tag].add(el.get(ANDROID + "name"))
    return out


def main(argv):
    deps_off, man_off, deps_on, man_on, out_md = argv[1:6]
    a_off, a_on = artifacts(deps_off), artifacts(deps_on)
    c_off, c_on = components(man_off), components(man_on)
    problems = []
    tele_off = sorted(a for a in a_off if TELEMETRY.search(a))
    if tele_off:
        problems.append("default build carries telemetry-capable libraries: " + ", ".join(tele_off))
    extra_perm_off = sorted(c_off["uses-permission"] - ALLOWED_PERMISSIONS)
    if extra_perm_off:
        problems.append("default build asks for permissions outside the allow-list: " + ", ".join(extra_perm_off))
    launch_off = sorted(p for p in c_off["provider"] if p and LAUNCH_TIME_INIT.search(p))
    if launch_off:
        problems.append("default build starts ML Kit / Firebase at app launch: " + ", ".join(launch_off))
    launch_on = sorted(p for p in c_on["provider"] if p and LAUNCH_TIME_INIT.search(p))
    flag_problems = []
    if launch_on:
        flag_problems.append("`-Pxr.scan.mlkit=true` starts ML Kit / Firebase at app launch (before any scan): "
                             + ", ".join(launch_on))

    lines = ["# Scan to PDF: what the ML Kit flag adds to the release app", ""]
    lines.append("Default build (`xr.scan.mlkit` off): " + ("**PASS** - no ML Kit, no Firebase, no Google data "
                 "transport; permissions within the allow-list." if not problems else "**FAIL**"))
    for p in problems:
        lines.append(f"- {p}")
    lines += ["", "## Libraries added by `-Pxr.scan.mlkit=true`", ""]
    added = sorted(a_on - a_off)
    lines += [f"- `{a}`" + ("  <- diagnostics/telemetry stack" if TELEMETRY.search(a) else "") for a in added] or ["- none"]
    lines += ["", "## Manifest entries added by `-Pxr.scan.mlkit=true`", ""]
    for kind in ("uses-permission", "provider", "service", "receiver", "activity", "meta-data"):
        new = sorted(x for x in c_on[kind] - c_off[kind] if x)
        if new:
            lines.append(f"**{kind}**")
            lines += [f"- `{x}`" for x in new]
    perm_on = sorted(c_on["uses-permission"] - ALLOWED_PERMISSIONS)
    lines += ["", "Permissions outside the allow-list with the flag on: " + (", ".join(perm_on) if perm_on else "none")]
    lines += ["", "ML Kit at app launch with the flag on: " + ("**FAIL** - " + "; ".join(flag_problems) if flag_problems
              else "**PASS** - no start-at-launch provider; ML Kit starts with the first scan")]
    open(out_md, "w", encoding="utf-8").write("\n".join(lines) + "\n")
    print("\n".join(lines))
    return 1 if problems or flag_problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
