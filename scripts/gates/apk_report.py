#!/usr/bin/env python3
"""apk_report.py <apk> <assembled web dir> [--limit-mb 190] [--out report.md] - the M0 APK gate and size report.

Fails (exit 1) when:
  - the APK is larger than the plan's download budget (section 5: 190 MB, counted in decimal MB = 1,000,000 bytes,
    the stricter reading). At M0 the debug APK is the measured proxy: one APK with everything in it and unminified
    code. From M2 the G-size gate measures the release bundle with bundletool (arm64 phone download size);
  - any file of the assembled web folder is missing from the APK's assets/web/ or has another size, or the APK has
    files under assets/web/ that the folder does not have (nothing dropped by aapt's ignore rules or by Gradle);
  - the APK contains native code (lib/**.so): plan G-native, no .so means the 16 KB page-size rule holds;
  - the launcher activity com.xrero.office.MainActivity is not in the APK's code.
Writes a Markdown report (size by part) to --out; CI appends it to the job summary."""
import argparse, os, sys, zipfile

PARTS = [  # (label, test on the entry name) - first match wins
    ("Web: editors / sdkjs (engines)", lambda n: n.startswith("assets/web/editors/sdkjs/")),
    ("Web: editors / web-apps (editor UI)", lambda n: n.startswith("assets/web/editors/web-apps/")),
    ("Web: x2t converter (WebAssembly)", lambda n: n.startswith("assets/web/x2t/")),
    ("Web: fonts", lambda n: n.startswith("assets/web/fonts-gen/")),
    ("Web: templates", lambda n: n.startswith("assets/web/templates/")),
    ("Web: other (xr-host.js, contract, editors root)", lambda n: n.startswith("assets/web/")),
    ("App code (dex)", lambda n: n.startswith("classes") and n.endswith(".dex")),
    ("App resources", lambda n: n.startswith("res/") or n == "resources.arsc" or n == "AndroidManifest.xml"),
    ("Native libraries", lambda n: n.startswith("lib/")),
    ("Signature and metadata", lambda n: n.startswith("META-INF/")),
    ("Other", lambda n: True),
]
MB = 1_000_000


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("web")
    ap.add_argument("--limit-mb", type=float, default=190.0)
    ap.add_argument("--out")
    a = ap.parse_args()

    errors = []
    apk_size = os.path.getsize(a.apk)
    z = zipfile.ZipFile(a.apk)
    infos = [i for i in z.infolist() if not i.filename.endswith("/")]

    parts = {label: [0, 0, 0] for label, _ in PARTS}   # files, bytes unpacked, bytes in the APK
    for i in infos:
        for label, test in PARTS:
            if test(i.filename):
                p = parts[label]; p[0] += 1; p[1] += i.file_size; p[2] += i.compress_size
                break

    # the assembled web folder, file by file
    want = {}
    for base, _, names in os.walk(a.web):
        for n in names:
            full = os.path.join(base, n)
            rel = os.path.relpath(full, a.web).replace(os.sep, "/")
            want["assets/web/" + rel] = os.path.getsize(full)
    have = {i.filename: i.file_size for i in infos if i.filename.startswith("assets/web/")}
    missing = sorted(set(want) - set(have))
    extra = sorted(set(have) - set(want))
    resized = sorted(n for n in set(want) & set(have) if want[n] != have[n])
    for n in missing[:20]:
        errors.append("missing from the APK: " + n)
    for n in extra[:20]:
        errors.append("in the APK but not in the assembled web folder: " + n)
    for n in resized[:20]:
        errors.append("size differs in the APK: %s (%d vs %d bytes)" % (n, have[n], want[n]))
    if len(missing) + len(extra) + len(resized) > 60:
        errors.append("... %d missing, %d extra, %d resized in total" % (len(missing), len(extra), len(resized)))
    if not want:
        errors.append("the assembled web folder %s is empty" % a.web)

    so = [i.filename for i in infos if i.filename.startswith("lib/") and i.filename.endswith(".so")]
    for n in so:
        errors.append("native library in the APK (plan G-native): " + n)

    dex = b"".join(z.read(i.filename) for i in infos if i.filename.startswith("classes") and i.filename.endswith(".dex"))
    if b"Lcom/xrero/office/MainActivity;" not in dex:
        errors.append("com.xrero.office.MainActivity is not in the APK's code")

    limit = int(a.limit_mb * MB)
    if apk_size > limit:
        errors.append("APK is %.1f MB, above the %.0f MB budget (plan section 5)" % (apk_size / MB, a.limit_mb))

    unpacked = sum(i.file_size for i in infos)
    lines = [
        "## APK size report",
        "",
        "`%s`: **%.1f MB** (%d bytes) against the **%.0f MB** download budget of plan section 5 -> %s"
        % (os.path.basename(a.apk), apk_size / MB, apk_size, a.limit_mb, "PASS" if apk_size <= limit else "FAIL"),
        "",
        "Debug APK = one file with every asset and unminified code (the M0 proxy). The Play download size of the",
        "release bundle is measured with bundletool from M2 (G-size gate). MB = 1,000,000 bytes.",
        "",
        "| Part | Files | Unpacked MB | In the APK MB |",
        "|---|---:|---:|---:|",
    ]
    for label, _ in PARTS:
        f, u, c = parts[label]
        if f:
            lines.append("| %s | %d | %.1f | %.1f |" % (label, f, u / MB, c / MB))
    lines += [
        "| **Total** | **%d** | **%.1f** | **%.1f** |" % (len(infos), unpacked / MB, sum(i.compress_size for i in infos) / MB),
        "",
        "Assets check: %d files of the assembled web folder, %d under assets/web/ in the APK, %d missing, %d extra, "
        "%d with another size. Native libraries: %d." % (len(want), len(have), len(missing), len(extra), len(resized), len(so)),
        "",
        "Gate: " + ("**PASS**" if not errors else "**FAIL**"),
    ]
    lines += ["- " + e for e in errors]
    report = "\n".join(lines) + "\n"
    print(report)
    if a.out:
        with open(a.out, "w", encoding="utf-8") as fh:
            fh.write(report)
    for e in errors:
        print("error: apk gate: " + e)
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
