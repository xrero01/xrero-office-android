#!/usr/bin/env python3
"""chromium_snapshot.py <major> <out dir>  ->  prints the path of a Chromium <major> binary for Linux x64

Fetches an official Chromium build of one milestone from the public snapshot bucket that Chromium's own tooling
(and Puppeteer before Chrome for Testing) downloads from: gs://chromium-browser-snapshots/Linux_x64/<position>/
chrome-linux.zip. A milestone N is every trunk position after milestone N-1 branched and up to N's own branch point,
so the newest snapshot at or below N's branch position is a build that reports version N.0.x.0. The binary is run
with --version and the job fails unless the major is exactly <major>.

Used only by .github/workflows/webview-gate.yml (CI); nothing here runs on a user's machine or in the app."""
import io, json, os, subprocess, sys, time, urllib.error, urllib.parse, urllib.request, zipfile

BUCKET = "https://www.googleapis.com/storage/v1/b/chromium-browser-snapshots/o"
FILES = "https://storage.googleapis.com/chromium-browser-snapshots/Linux_x64"

# Fallback only (the live answer comes from chromiumdash): the trunk position each milestone branched at.
BRANCH_POSITION = {
    74: 638880, 75: 652427, 76: 665002, 77: 681094, 78: 693954, 79: 706915, 80: 722274, 81: 737173, 83: 756066,
    84: 768962, 85: 782793, 86: 800218, 87: 812852, 88: 827102, 89: 843830, 90: 857950, 91: 870763, 92: 885287,
    93: 902210, 94: 911515, 95: 920003, 96: 929512, 97: 938553, 98: 950365, 99: 961656, 100: 972766, 101: 982481,
    102: 992738, 103: 1002911, 104: 1012729, 105: 1027018, 106: 1036826, 107: 1047731, 108: 1058933, 109: 1070081,
    110: 1084008, 111: 1097615, 112: 1109224,
}


def get(url, tries=5):
    for i in range(tries):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "ci"}), timeout=120) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            err = e
        except Exception as e:  # network hiccup: retry
            err = e
        time.sleep(3 * (i + 1))
    raise RuntimeError("GET %s failed: %s" % (url, err))


def branch_position(major):
    for url in ("https://chromiumdash.appspot.com/fetch_milestones?only_branched=true",
                "https://chromiumdash.appspot.com/fetch_milestones"):
        try:
            data = json.loads(get(url) or b"[]")
            for m in data:
                if int(m.get("milestone", 0)) == major and m.get("chromium_main_branch_position"):
                    return int(m["chromium_main_branch_position"]), "chromiumdash fetch_milestones"
        except Exception as e:
            print("  chromiumdash: %s" % e, file=sys.stderr)
    try:
        data = json.loads(get("https://chromiumdash.appspot.com/fetch_releases?channel=Stable&platform=Linux"
                              "&milestone=%d&num=1" % major) or b"[]")
        for r in data:
            if r.get("chromium_main_branch_position"):
                return int(r["chromium_main_branch_position"]), "chromiumdash fetch_releases"
    except Exception as e:
        print("  chromiumdash releases: %s" % e, file=sys.stderr)
    if major in BRANCH_POSITION:
        return BRANCH_POSITION[major], "built-in table"
    raise SystemExit("no branch position known for Chromium %d" % major)


def positions(prefix):
    """every snapshot position whose number starts with <prefix>"""
    out, token = [], None
    while True:
        q = {"delimiter": "/", "prefix": "Linux_x64/%s" % prefix, "fields": "prefixes,nextPageToken",
             "maxResults": "1000"}
        if token:
            q["pageToken"] = token
        d = json.loads(get(BUCKET + "?" + urllib.parse.urlencode(q)) or b"{}")
        for p in d.get("prefixes", []):
            n = p.rstrip("/").split("/")[-1]
            if n.isdigit():
                out.append(int(n))
        token = d.get("nextPageToken")
        if not token:
            return out


def candidates(pos):
    """snapshot positions at or below pos, newest first (searching down to ~10000 positions below)"""
    s = str(pos)
    seen = set()
    for cut in (2, 3, 4):
        base = int(s[:-cut]) if len(s) > cut else 0
        for b in (base, base - 1):
            if b < 0:
                continue
            for p in positions(str(b)):
                if p <= pos and p not in seen:
                    seen.add(p)
        if seen:
            break
    return sorted(seen, reverse=True)


def version_of(chrome):
    r = subprocess.run([chrome, "--version"], capture_output=True, text=True, timeout=60)
    v = (r.stdout or r.stderr).strip()
    if r.returncode != 0:
        ldd = subprocess.run(["ldd", chrome], capture_output=True, text=True).stdout
        missing = [l.strip() for l in ldd.splitlines() if "not found" in l]
        raise RuntimeError("%s --version failed (%d): %s; missing libraries: %s" % (chrome, r.returncode, v, missing))
    return v


def main():
    major, out = int(sys.argv[1]), sys.argv[2]
    pos, src = branch_position(major)
    print("Chromium %d: branch position %d (%s)" % (major, pos, src), file=sys.stderr)
    for p in candidates(pos)[:12]:
        blob = get("%s/%d/chrome-linux.zip" % (FILES, p))
        if not blob:
            continue
        dest = os.path.join(out, "chromium-%d" % major)
        os.makedirs(dest, exist_ok=True)
        zipfile.ZipFile(io.BytesIO(blob)).extractall(dest)
        chrome = os.path.join(dest, "chrome-linux", "chrome")
        for root, _, files in os.walk(dest):          # zipfile drops the executable bits
            for f in files:
                os.chmod(os.path.join(root, f), 0o755)
        v = version_of(chrome)
        got = int(v.split()[1].split(".")[0]) if len(v.split()) > 1 else -1
        print("  snapshot %d: %s" % (p, v), file=sys.stderr)
        if got != major:
            raise SystemExit("snapshot %d is Chromium %d, not %d (branch position table wrong?)" % (p, got, major))
        with open(os.path.join(dest, "snapshot.json"), "w") as f:
            json.dump({"major": major, "position": p, "branch_position": pos, "position_source": src,
                       "version": v, "url": "%s/%d/chrome-linux.zip" % (FILES, p), "bytes": len(blob)}, f)
        print(chrome)
        return
    raise SystemExit("no Linux_x64 snapshot found at or below position %d" % pos)


if __name__ == "__main__":
    main()
