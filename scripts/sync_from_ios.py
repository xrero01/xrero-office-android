#!/usr/bin/env python3
"""sync_from_ios.py - the platform-neutral web layer of Xrero Office, copied byte for byte from the iOS app repo
(xrero01/xrero-office-ios) at one pinned commit, with its provenance (plan section 2.4 and milestone M0).

  python3 scripts/sync_from_ios.py --ios-git <clone of xrero-office-ios> [--commit <sha>]
      Copies every file under SYNC from that commit. The bytes come from the git objects themselves (git cat-file),
      so no checkout setting or line-ending conversion can change them. Files listed in ADAPTED are NOT copied:
      Android keeps its own version, and only the iOS original's hashes are recorded so the change stays reviewable.
      Rewrites docs/provenance.json (machine-readable) and docs/PROVENANCE.md (the same, for people).

  python3 scripts/sync_from_ios.py --check [--ios-git <clone, blobs optional>]
      The CI gate. Every synced file in this repo must still have the recorded size and SHA-256 (byte identity), and
      no file may appear in a synced folder without being recorded. With --ios-git (a clone that has the pinned
      commit and the shipped-21.0 commit; `git clone --filter=blob:none` is enough) it also proves that every
      recorded git blob id is the one in both commits' own trees, and prints the diff of each ADAPTED file against
      its iOS original.

Changing a synced file for Android: move its entry from "files" to "adapted" (with the reason) by adding it to
ADAPTED below and re-running the sync, so the gate keeps telling identical files from Android changes."""
import argparse, difflib, hashlib, json, os, subprocess, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
MANIFEST = os.path.join(ROOT, "docs", "provenance.json")
REPORT = os.path.join(ROOT, "docs", "PROVENANCE.md")

IOS_REPO = "xrero01/xrero-office-ios"
IOS_BRANCH = "xr/ios-account-required"
IOS_COMMIT = "9e58cef0e4bb00e31081a673f23f2c4f632fe23c"   # plan section 3: web/, fonts-gen/, vendor/ = shipped 21.0
IOS_SHIPPED_21_0 = "47e95bff752f19963957395716ea612a4314b828"

# iOS paths (a folder means every file below it), copied to the same path here
SYNC = [
    "LICENSE",                                  # GNU AGPL-3.0 (the editors' licence)
    "licenses",                                 # AGPL-3.0, Apache-2.0, GPL-2.0, OFL-1.1, DejaVu: shown in About
    # web/xr-host.js (the editor host) and web/xr-contract.json (the engine contract): ADAPTED below
    "web/xr-editor.html",                       # the editor page (copied into web-apps/apps/api/documents/)
    "web/x2t-worker.js",                        # x2t WebAssembly converter in a Web Worker
    "web/templates",                            # Arabic right-to-left blanks + template gallery (EN/AR) + gallery.json
    "vendor/x2t-wasm",                          # x2t.js + x2t.wasm (+ .br copies, sha512 of the CryptPad build)
    "fonts-gen",                                # the app's fonts: AllFonts.js, font_selection.bin, 69 fonts, sprites
    "fonts-src/LICENSES.md",                    # font licences (assemble_web.sh copies it next to the fonts)
    "fonts-src/OFL-Amiri.txt",
    "fonts-src/OFL-Cairo.txt",
    "scripts/patch_amd_deps.py",                # build patches applied to the packaged editors
    "scripts/patch_field_ap_ios.py",            # PDF form-field appearance fix (platform-neutral despite the name)
    "scripts/check_contract.py",                # engine-contract gate
    "scripts/check_saved.py",                   # reads saved docx/xlsx/pptx/pdf (save checks)
    "scripts/make_blank_templates.py",          # generator + --verify of the Arabic blanks
    "scripts/make_gallery_templates.py",        # generator + --verify of the template gallery
    "scripts/make_reading_fixtures.py",         # generator + --verify of tests/reading_6p.*
    "scripts/make_editors_zip.py",              # how the editors package (release asset) was built
    "harness",                                  # desktop-browser harness (same editors, no app)
    "tests",                                    # test documents (Arabic letter, forms, 6-page reading files)
]

# Android has its own version of these; the iOS original is recorded, not copied
ADAPTED = {
    "scripts/assemble_web.sh": "Android: the output folder is the 'editors' install-time asset pack "
                               "(editors/src/main/assets/web); unzip instead of ditto; web-android/*.js copied when present; "
                               "scripts/patch_rtl_tables.py applied and verified (F-005: right-to-left tables keep "
                               "w:bidiVisual through save); scripts/patch_rtl_table_layout.py applied and verified "
                               "(F-005 part 2: right-to-left tables drawn mirrored);"
                               " scripts/patch_rtl_sheet_touch.py applied and verified (F-042: right-to-left sheets: the touch"
                               " selection handles on the selected cell).",
    "web/xr-host.js": "Android first, marked /*XR-ANDROID*/ (F-015): while editing, the status bar's \"Page X of Y\" "
                      "(the phone's page pill) names the page on screen after a scroll, not the caret's page (pillFollow, "
                      "after readWatch; started in readOpen). The same change for iOS: docs/ios-notes/F-015.md."
                      " F-041 (Android first, the same change for iOS: docs/ios-notes/F-041.md): a long press the busy page"
                      " handled as a tap (the touch manager times its 750 ms between its own handlers) still selects the"
                      " word and shows the edit menu when the finger's own event times say it was held 750 ms or more"
                      " (editMenu 'late').",
    "web/xr-contract.json": "Android first (F-015): the engine members pillFollow in web/xr-host.js relies on "
                            "(WordControl.OnScroll, m_dScrollY, m_nZoomValue), 'why' marked XR-ANDROID.",
}


def git(repo, *args, data=None):
    return subprocess.run(["git", "-C", repo] + list(args), input=data, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, check=True).stdout


def ios_tree(repo, commit):
    """{path: blob id} of every file in the commit (trees only: works on a blob-less partial clone)."""
    out = {}
    for line in git(repo, "ls-tree", "-r", "-z", commit).split(b"\0"):
        if not line:
            continue
        meta, path = line.split(b"\t", 1)
        mode, kind, oid = meta.split()
        if kind == b"blob":
            out[path.decode("utf-8")] = oid.decode()
    return out


def blob_id(data):
    return hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest()


def selected(tree):
    files = []
    for p in sorted(tree):
        if "__pycache__" in p.split("/"):
            continue
        if any(p == s or p.startswith(s + "/") for s in SYNC):
            files.append(p)
    for s in SYNC:
        if not any(p == s or p.startswith(s + "/") for p in files):
            sys.exit("error: %s is not in the iOS commit" % s)
    return files


def write_report(m):
    src = m["source"]
    lines = [
        "# Provenance of the shared web layer",
        "",
        "Generated by `scripts/sync_from_ios.py`; checked on every CI run by `scripts/sync_from_ios.py --check`.",
        "",
        "| | |",
        "|---|---|",
        "| Source repo | [%s](https://github.com/%s) |" % (src["repo"], src["repo"]),
        "| Commit | [`%s`](https://github.com/%s/commit/%s) (branch `%s`) |" % (src["commit"], src["repo"], src["commit"], src["branch"]),
        "| Shipped iOS 21.0 | `%s`: every file below (and the adapted original) is identical in both commits |" % src["shipped_21_0"],
        "| Files copied byte for byte | %d (%.1f MB) |" % (len(m["files"]), sum(f["size"] for f in m["files"]) / 1e6),
        "| Files adapted for Android | %d |" % len(m["adapted"]),
        "",
        "**Byte identity.** Each file below was written from the iOS commit's git object (`git cat-file`), not from a",
        "checkout. The CI gate re-hashes every file (SHA-256 + size) and compares each git blob id with the iOS commit's",
        "tree (fetched without file contents), so a changed byte fails the build.",
        "",
        "**Editors package.** The ONLYOFFICE 21.0 web editors (Xrero payload subset) are not in this repo: CI downloads",
        "the iOS release asset named in `scripts/editors.lock` and checks its full SHA-256 before",
        "`scripts/assemble_web.sh` unpacks it into the APK's assets.",
        "",
        "## Adapted for Android",
        "",
        "| File | iOS original SHA-256 | Why |",
        "|---|---|---|",
    ]
    for a in m["adapted"]:
        lines.append("| `%s` | `%s` | %s |" % (a["path"], a["ios_sha256"], a["why"]))
    lines += ["", "## Copied byte for byte", "", "| File | Bytes | SHA-256 |", "|---|---:|---|"]
    for f in m["files"]:
        lines.append("| `%s` | %d | `%s` |" % (f["path"], f["size"], f["sha256"]))
    with open(REPORT, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\n".join(lines) + "\n")


def sync(repo, commit):
    tree = ios_tree(repo, commit)
    files = selected(tree)
    data = {}
    # one git process for every blob
    req = b"".join(("%s\n" % tree[p]).encode() for p in files)
    out = git(repo, "cat-file", "--batch", data=req)
    i = 0
    for p in files:
        header_end = out.index(b"\n", i)
        oid, kind, size = out[i:header_end].split()
        size = int(size)
        body = out[header_end + 1:header_end + 1 + size]
        assert oid.decode() == tree[p] and kind == b"blob" and len(body) == size, p
        data[p] = body
        i = header_end + 1 + size + 1
    entries = []
    for p in files:
        dest = os.path.join(ROOT, *p.split("/"))
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        with open(dest, "wb") as fh:
            fh.write(data[p])
        entries.append({"path": p, "size": len(data[p]), "sha256": hashlib.sha256(data[p]).hexdigest(),
                        "git_blob": tree[p]})
    adapted = []
    for p, why in sorted(ADAPTED.items()):
        body = git(repo, "cat-file", "blob", tree[p])
        adapted.append({"path": p, "ios_sha256": hashlib.sha256(body).hexdigest(), "ios_git_blob": tree[p],
                        "why": why})
    m = {"source": {"repo": IOS_REPO, "branch": IOS_BRANCH, "commit": commit, "shipped_21_0": IOS_SHIPPED_21_0},
         "files": entries, "adapted": adapted}
    with open(MANIFEST, "w", encoding="utf-8", newline="\n") as fh:
        json.dump(m, fh, indent=1, ensure_ascii=False)
        fh.write("\n")
    write_report(m)
    print("synced %d files (%.1f MB) from %s@%s; %d adapted file(s) recorded"
          % (len(entries), sum(e["size"] for e in entries) / 1e6, IOS_REPO, commit[:12], len(adapted)))


def check(repo):
    m = json.load(open(MANIFEST, encoding="utf-8"))
    commit = m["source"]["commit"]
    errors = 0
    recorded = {f["path"] for f in m["files"]}
    for f in m["files"]:
        p = os.path.join(ROOT, *f["path"].split("/"))
        if not os.path.isfile(p):
            print("error: provenance: %s is missing" % f["path"]); errors += 1; continue
        body = open(p, "rb").read()
        if len(body) != f["size"] or hashlib.sha256(body).hexdigest() != f["sha256"] or blob_id(body) != f["git_blob"]:
            print("error: provenance: %s differs from the iOS commit (move it to ADAPTED if the change is meant)"
                  % f["path"]); errors += 1
    # nothing unrecorded inside a synced folder
    for s in SYNC:
        d = os.path.join(ROOT, *s.split("/"))
        if os.path.isdir(d):
            for base, dirs, names in os.walk(d):
                dirs[:] = [x for x in dirs if x != "__pycache__"]
                for n in names:
                    rel = os.path.relpath(os.path.join(base, n), ROOT).replace(os.sep, "/")
                    if rel not in recorded:
                        print("error: provenance: %s is in a synced folder but not from the iOS commit" % rel)
                        errors += 1
    for a in m["adapted"]:
        if not os.path.isfile(os.path.join(ROOT, *a["path"].split("/"))):
            print("error: provenance: adapted file %s is missing" % a["path"]); errors += 1
    print("provenance: %d files re-hashed (SHA-256 + git blob id), %d adapted" % (len(m["files"]), len(m["adapted"])))
    if repo:
        # the pinned commit, and the commit that shipped iOS 21.0 (same files)
        for c in (commit, m["source"]["shipped_21_0"]):
            tree = ios_tree(repo, c)
            bad = [f["path"] for f in m["files"] if tree.get(f["path"]) != f["git_blob"]]
            bad += [a["path"] for a in m["adapted"] if tree.get(a["path"]) != a["ios_git_blob"]]
            for p in bad:
                print("error: provenance: %s is not the file of %s@%s" % (p, m["source"]["repo"], c)); errors += 1
            print("provenance: every recorded blob id compared with the tree of %s@%s: %d mismatch(es)"
                  % (m["source"]["repo"], c[:12], len(bad)))
        for a in m["adapted"]:
            old = git(repo, "cat-file", "blob", a["ios_git_blob"]).decode("utf-8").splitlines(True)
            new = open(os.path.join(ROOT, *a["path"].split("/")), encoding="utf-8").read().splitlines(True)
            print("---- diff of the adapted %s against iOS %s (%s)" % (a["path"], commit[:12], a["why"]))
            sys.stdout.writelines(difflib.unified_diff(old, new, "ios/" + a["path"], "android/" + a["path"]))
    print("provenance:", "PASS" if not errors else "FAIL (%d)" % errors)
    return 1 if errors else 0


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--ios-git", help="a clone of %s that has the pinned commit" % IOS_REPO)
    ap.add_argument("--commit", default=IOS_COMMIT)
    ap.add_argument("--check", action="store_true")
    a = ap.parse_args()
    if a.check:
        sys.exit(check(a.ios_git))
    if not a.ios_git:
        ap.error("--ios-git is required to sync")
    sync(a.ios_git, a.commit)
