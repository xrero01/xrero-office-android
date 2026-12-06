#!/usr/bin/env python3
"""aab_size.py <app.aab> [--md out.md] - the size of a release bundle per module (base = the app, editors = the
install-time asset pack), compressed as stored in the .aab and unpacked. An ESTIMATE of the Play download for M1:
Play builds the device APKs from the bundle and compresses them again; the real figure is `bundletool get-size total`
(gate G-size, release pipeline)."""
import sys, zipfile

def main():
    aab = sys.argv[1]
    md = sys.argv[sys.argv.index("--md") + 1] if "--md" in sys.argv else None
    mods = {}
    with zipfile.ZipFile(aab) as z:
        for i in z.infolist():
            m = i.filename.split("/", 1)[0] if "/" in i.filename else "(root)"
            c, u, n = mods.get(m, (0, 0, 0))
            mods[m] = (c + i.compress_size, u + i.file_size, n + 1)
    import os
    total = os.path.getsize(aab)
    rows = ["| Module | Files | In the .aab (MB) | Unpacked (MB) |", "|---|---:|---:|---:|"]
    for m, (c, u, n) in sorted(mods.items(), key=lambda kv: -kv[1][0]):
        rows.append("| %s | %d | %.1f | %.1f |" % (m, n, c / 1e6, u / 1e6))
    rows.append("| **total .aab file** | | **%.1f** | |" % (total / 1e6))
    text = "### Release bundle (unsigned, R8) - size per module\n\n" + "\n".join(rows) + "\n"
    print(text)
    if md:
        open(md, "w", encoding="utf-8").write(text)

if __name__ == "__main__":
    main()
