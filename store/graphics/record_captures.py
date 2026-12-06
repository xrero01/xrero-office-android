"""record_captures.py - write captures.json next to raw store screenshots, in the CI job that captured them.

The capture job (store-shots.yml, plan 7.4 / 11.2: the release-config build on the emulators, or a screenshot-test /
control-matrix job) saves its raws as <raw>/<device>/<lang>/<screen id>.png and then runs

    python store/graphics/record_captures.py --raw <raw> --build-type release --version-code <versionCode>

and uploads <raw> (raws + captures.json) as the artifact `store-raw`. Nothing is typed by hand: the repository,
commit, run id, run URL and workflow file come from the GitHub Actions environment (GITHUB_*), the SHA-256 of every
raw is measured here, and the capture time is now. Outside GitHub Actions the file says "ci": false, which
check_graphics.py --release refuses.

build.py --raw <raw> checks every raw against this list and copies it to out/captures.json; check_graphics.py
--release then requires: a CI capture of this repo at a named commit, a run (and run attempt) of an allowed capture
workflow that GitHub reports as successful at that commit (--run-facts), build type "release", captured_at inside
GitHub's own start .. end of that run and the run started at most 7 days ago, and every screenshot composed from a
raw on the list. The release job (release.sh) fetches the store-raw artifact itself and checks it against GitHub's
artifact digest. Placeholder raws (tEXt xrero-placeholder=1) are refused here.
"""
import argparse, datetime, json, os, pathlib, re, sys

from common import DEVICES, LANGS, is_placeholder, sha256

SCHEMA = "xrero-store-captures/1"


def workflow_path(ref):
    """GITHUB_WORKFLOW_REF 'owner/repo/.github/workflows/x.yml@refs/heads/b' -> '.github/workflows/x.yml'"""
    m = re.match(r"^[^/]+/[^/]+/(.+?)@", ref or "")
    return m.group(1) if m else ""


def record(raw, build_type, version_code, version_name="", artifact="store-raw", env=None):
    env = os.environ if env is None else env
    raw = pathlib.Path(raw)
    files = []
    for device in DEVICES:
        for lang in LANGS:
            for p in sorted((raw / device / lang).glob("*.png")):
                if is_placeholder(p):
                    raise SystemExit(f"{p}: a PLACEHOLDER raw (tEXt xrero-placeholder=1) is not a capture")
                files.append({"path": p.relative_to(raw).as_posix(), "sha256": sha256(p), "bytes": p.stat().st_size})
    if not files:
        raise SystemExit(f"{raw}: no raw screenshots in <device>/<lang>/*.png")
    repo, run_id = env.get("GITHUB_REPOSITORY", ""), env.get("GITHUB_RUN_ID", "")
    server = env.get("GITHUB_SERVER_URL", "https://github.com")
    caps = {
        "schema": SCHEMA,
        "ci": env.get("GITHUB_ACTIONS") == "true",
        "repo": repo,
        "commit": env.get("GITHUB_SHA", ""),
        "run_id": int(run_id) if run_id.isdigit() else None,
        "run_attempt": int(env.get("GITHUB_RUN_ATTEMPT", "0") or 0),
        "run_url": f"{server}/{repo}/actions/runs/{run_id}" if repo and run_id else "",
        "workflow": workflow_path(env.get("GITHUB_WORKFLOW_REF")),
        "job": env.get("GITHUB_JOB", ""),
        "artifact": artifact,
        "build_type": build_type,
        "version_code": version_code,
        "version_name": version_name,
        "captured_at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "files": files,
    }
    with open(raw / "captures.json", "w", encoding="utf-8", newline="\n") as fh:
        fh.write(json.dumps(caps, ensure_ascii=False, indent=1) + "\n")
    return caps


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--raw", required=True)
    ap.add_argument("--build-type", required=True, help='"release" for the release-config build')
    ap.add_argument("--version-code", required=True, type=int)
    ap.add_argument("--version-name", default="")
    ap.add_argument("--artifact", default="store-raw", help="name of the artifact the raws are uploaded as")
    a = ap.parse_args()
    caps = record(a.raw, a.build_type, a.version_code, a.version_name, a.artifact)
    print(f"captures.json: {len(caps['files'])} raws, {caps['repo']} {caps['commit'][:12]} run {caps['run_id']} "
          f"({caps['workflow']}), build {caps['build_type']}, ci={caps['ci']}")
    if not caps["ci"]:
        print("WARN not in GitHub Actions: check_graphics.py --release will refuse these captures", file=sys.stderr)


if __name__ == "__main__":
    main()
