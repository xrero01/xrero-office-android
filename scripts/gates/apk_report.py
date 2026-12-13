#!/usr/bin/env python3
"""apk_report.py <apk> <assembled web dir> [--limit-mb 190] [--aab release.aab] [--out report.md] - the APK gate
and size report.

Fails (exit 1) when:
  - the download is larger than the plan's budget (section 5: 190 MB, counted in decimal MB = 1,000,000 bytes, the
    stricter reading). Without --aab the debug APK itself is the measured proxy (M0: one APK with everything in it
    and unminified code). With --aab (the integrated app, M2+) the budget applies to the RELEASE bundle (R8): its
    base module + the install-time editors asset pack as compressed in the .aab (BUNDLE-METADATA is never
    downloaded) - an estimate of the Play download; the exact figure is `bundletool get-size total` (G-size, release
    pipeline). The debug APK's size is then reported for information only: its code is unminified (Compose's
    material-icons-extended alone is tens of MB of debug dex that R8 removes);
  - any file of the assembled web folder is missing from the APK's assets/web/ or has another size, or the APK has
    files under assets/web/ that the folder does not have (nothing dropped by aapt's ignore rules or by Gradle);
  - native code (plan G-native): Xrero ships none of its own, so any lib/**.so must come from a dependency
    (today androidx.graphics:graphics-path, pulled in by Compose) AND pass the 16 KB page-size check on the 64-bit
    ABIs (arm64-v8a, x86_64): every ELF LOAD segment aligned to >= 16 KB and, when the library is stored
    uncompressed, its data 16 KB-aligned in the zip (what `zipalign -c -P 16` checks). A library not in
    ALLOWED_NATIVE fails, so a new native dependency is a deliberate, reviewed change;
  - the launcher activity com.xrero.office.MainActivity is not in the APK's code;
  - any asset holds an absolute path of a Windows build PC ('C:/Users/...', any case; F-023): the bundled font
    tools' outputs (fonts-gen/fonts.log, AllFonts.native.js, font_selection.bin) carried the build PC's folders and
    user name into the public APK / AAB. scripts/assemble_web.sh drops those three files (the app never reads them).
Writes a Markdown report (size by part) to --out; CI appends it to the job summary."""
import argparse, os, struct, sys, zipfile

# Native libraries that dependencies may bring (file name -> where it comes from). Xrero has no native code.
ALLOWED_NATIVE = {
    "libandroidx.graphics.path.so": "androidx.graphics:graphics-path (Compose UI: Path iteration below API 34)",
}
ABI_64 = ("arm64-v8a", "x86_64")
PAGE_16K = 16384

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
BUILD_PATH = b"c:/users/"   # F-023: compared with each asset's bytes in lower case


def build_path_leaks(entries):
    """entries: (name, bytes) pairs. The names of those holding a Windows build PC's absolute path (F-023)."""
    return [n for n, data in entries if BUILD_PATH in data.lower()]


def load_aligns(elf):
    """p_align of every PT_LOAD segment of an ELF file (32- or 64-bit, either byte order)."""
    if elf[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    bits64 = elf[4] == 2
    end = "<" if elf[5] == 1 else ">"
    if bits64:
        phoff, = struct.unpack_from(end + "Q", elf, 0x20)
        phentsize, phnum = struct.unpack_from(end + "HH", elf, 0x36)
    else:
        phoff, = struct.unpack_from(end + "I", elf, 0x1C)
        phentsize, phnum = struct.unpack_from(end + "HH", elf, 0x2A)
    out = []
    for k in range(phnum):
        o = phoff + k * phentsize
        p_type, = struct.unpack_from(end + "I", elf, o)
        if p_type == 1:  # PT_LOAD
            align, = struct.unpack_from(end + "Q", elf, o + 48) if bits64 else struct.unpack_from(end + "I", elf, o + 28)
            out.append(align)
    return out


def data_offset(apk_path, info):
    """Offset of an entry's data in the zip file (after its local header)."""
    with open(apk_path, "rb") as fh:
        fh.seek(info.header_offset)
        head = fh.read(30)
        name_len, extra_len = struct.unpack("<HH", head[26:30])
        return info.header_offset + 30 + name_len + extra_len


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("web")
    ap.add_argument("--limit-mb", type=float, default=190.0)
    ap.add_argument("--aab", help="release bundle (R8): the budget applies to its download estimate")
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

    so = [i for i in infos if i.filename.startswith("lib/") and i.filename.endswith(".so")]
    native_rows = []
    for i in so:
        abi, name = i.filename.split("/")[1], i.filename.split("/")[-1]
        stored = i.compress_type == zipfile.ZIP_STORED
        try:
            aligns = load_aligns(z.read(i.filename))
            seg_ok = bool(aligns) and min(aligns) >= PAGE_16K
        except (ValueError, struct.error) as e:
            aligns, seg_ok = [], False
            errors.append("native library %s is not a readable ELF file (%s)" % (i.filename, e))
        zip_ok = (not stored) or data_offset(a.apk, i) % PAGE_16K == 0
        needs_16k = abi in ABI_64
        ok = name in ALLOWED_NATIVE and (not needs_16k or (seg_ok and zip_ok))
        native_rows.append("| `%s` | %s | %d | %s | %s | %s |" % (
            i.filename, "stored" if stored else "compressed", i.file_size,
            "%d KB" % (min(aligns) // 1024) if aligns else "?",
            ("yes" if zip_ok else "NO") if stored else "n/a",
            ("PASS" if ok else "FAIL") + ("" if needs_16k else " (32-bit ABI: 16 KB rule not applicable)")))
        if name not in ALLOWED_NATIVE:
            errors.append("native library not on the allow-list (plan G-native): " + i.filename)
        elif needs_16k and not (seg_ok and zip_ok):
            errors.append("native library fails the 16 KB page-size check: %s (LOAD align %s, zip-aligned %s)"
                          % (i.filename, aligns, zip_ok))

    dex = b"".join(z.read(i.filename) for i in infos if i.filename.startswith("classes") and i.filename.endswith(".dex"))
    if b"Lcom/xrero/office/MainActivity;" not in dex:
        errors.append("com.xrero.office.MainActivity is not in the APK's code")

    leaks = build_path_leaks((i.filename, z.read(i.filename)) for i in infos if i.filename.startswith("assets/"))
    for n in leaks[:20]:
        errors.append("asset holds a build PC's absolute path ('C:/Users/...', F-023): " + n)

    limit = int(a.limit_mb * MB)
    aab_rows = []
    if a.aab:
        mods = {}
        with zipfile.ZipFile(a.aab) as b:
            for i in b.infolist():
                m = i.filename.split("/", 1)[0] if "/" in i.filename else "(root)"
                c, u, n = mods.get(m, (0, 0, 0))
                mods[m] = (c + i.compress_size, u + i.file_size, n + 1)
        for need in ("base", "editors"):
            if need not in mods:
                errors.append("the release bundle has no '%s' module" % need)
        measured = sum(c for m, (c, u, n) in mods.items() if m != "BUNDLE-METADATA")
        measured_what = "release bundle `%s` (base + editors asset pack, compressed; estimate of the Play download)"             % os.path.basename(a.aab)
        for m, (c, u, n) in sorted(mods.items(), key=lambda kv: -kv[1][0]):
            aab_rows.append("| %s | %d | %.1f | %.1f | %s |" % (m, n, c / MB, u / MB, "not downloaded" if m == "BUNDLE-METADATA" else ""))
    else:
        measured = apk_size
        measured_what = "`%s`" % os.path.basename(a.apk)
    if measured > limit:
        errors.append("%s is %.1f MB, above the %.0f MB budget (plan section 5)"
                      % ("the release bundle download estimate" if a.aab else "APK", measured / MB, a.limit_mb))

    unpacked = sum(i.file_size for i in infos)
    lines = [
        "## APK size report",
        "",
        "%s: **%.1f MB** (%d bytes) against the **%.0f MB** download budget of plan section 5 -> %s"
        % (measured_what, measured / MB, measured, a.limit_mb, "PASS" if measured <= limit else "FAIL"),
        "",
    ]
    if a.aab:
        lines += [
            "| Bundle module | Files | In the .aab MB | Unpacked MB | |",
            "|---|---:|---:|---:|---|",
        ] + aab_rows + [
            "",
            "Debug APK `%s`: %.1f MB (%d bytes), for information: every asset in one file and unminified code (R8 "
            "shrinks the release code). The exact Play download is `bundletool get-size total` (G-size, release "
            "pipeline). MB = 1,000,000 bytes." % (os.path.basename(a.apk), apk_size / MB, apk_size),
            "",
        ]
    else:
        lines += [
            "Debug APK = one file with every asset and unminified code (the M0 proxy). The Play download size of the",
            "release bundle is measured with bundletool from M2 (G-size gate). MB = 1,000,000 bytes.",
            "",
        ]
    lines += [
        "Debug APK by part:",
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
        "%d with another size." % (len(want), len(have), len(missing), len(extra), len(resized)),
        "",
    ]
    if native_rows:
        lines += [
            "Native libraries (none are Xrero's; each must be on the allow-list and 16 KB-ready on 64-bit ABIs):",
            "",
            "| Library | Packed | Bytes | Min LOAD align | 16 KB zip-aligned | Result |",
            "|---|---|---:|---:|---|---|",
        ] + native_rows + [""]
    else:
        lines += ["Native libraries: none.", ""]
    lines += [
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
