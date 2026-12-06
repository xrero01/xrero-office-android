"""fetch_release_inputs.py - fetch the --release inputs of check_graphics.py from GitHub itself (the release job).

    python store/graphics/fetch_release_inputs.py --capture-run <run id> --dest DIR

Run by release.sh in the store-graphics.yml "release" job, with GH_TOKEN = the job's token. Nothing comes from the
person who starts the job except the capture run id:

  DIR/facts/<id>.json     GitHub's record of the capture run and of the verified_by run (gh api .../actions/runs/<id>);
                          the verified_by run is read from copy.json (every screen must cite the same run)
  DIR/raw/                the capture run's artifact "store-raw" (raws + captures.json)
  DIR/matrix-report.json  the verified_by run's artifact "control-matrix-report" (tools/qa/matrix_report.py JSON)
  DIR/fetch.json          what was fetched: artifact ids, names, digests, sizes

Each artifact is listed through the API for exactly that run (GET .../runs/<id>/artifacts), or, when its id is given,
read with GET .../artifacts/<id>, which must name that run and that artifact name (the rehearsal does this:
an artifact uploaded seconds earlier can be missing from the run's listing; CI run 47582432635 listed 0 two seconds
after the upload, and the listing retries 3 times 20 s apart for the same reason; the read by id can answer 404 just
as briefly, CI run 47597897782, so a 404 by id is read again the same way). It is downloaded as its zip through the API, and its
SHA-256 must equal the digest GitHub recorded when the run uploaded it (upload-artifact v4+), so the files are the
ones that run produced. The zip is unpacked without absolute or '..' paths. captures.json inside store-raw must name the run it
was downloaded from and that artifact.
Exit code 1 on any problem (nothing is half-fetched silently).
"""
import argparse, hashlib, io, json, pathlib, re, subprocess, sys, time, zipfile

HERE = pathlib.Path(__file__).resolve().parent
REPO = "xrero01/xrero-office-android"
RUN_URL = re.compile(r"^https://github\.com/xrero01/xrero-office-android/actions/runs/(\d+) ")


def gh_api(path, binary=False):
    r = subprocess.run(["gh", "api", "-H", "Accept: application/vnd.github+json", path], capture_output=True)
    if r.returncode:
        raise SystemExit(f"gh api {path}: {r.stderr.decode('utf-8', 'replace').strip()}")
    return r.stdout if binary else json.loads(r.stdout)


def pick_artifact(listing, run_id, name):
    """(artifact, problems): the one unexpired artifact called `name` of run `run_id` in a
    GET /repos/{repo}/actions/runs/{run_id}/artifacts response"""
    arts = [a for a in listing.get("artifacts", []) if a.get("name") == name]
    if len(arts) != 1:
        return None, [f"run {run_id} has {len(arts)} artifacts named {name!r} (need exactly 1)"]
    a = arts[0]
    probs = []
    if a.get("expired"):
        probs.append(f"artifact {name!r} of run {run_id} has expired")
    if (a.get("workflow_run") or {}).get("id") != run_id:
        probs.append(f"artifact {name!r} belongs to run {(a.get('workflow_run') or {}).get('id')}, not {run_id}")
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", a.get("digest") or ""):
        probs.append(f"artifact {name!r} of run {run_id} has no sha256 digest in GitHub's record ({a.get('digest')!r})")
    return a, probs


def verify_zip(artifact, data):
    """problems if the downloaded zip is not the artifact GitHub recorded (SHA-256 vs its digest)"""
    got = "sha256:" + hashlib.sha256(data).hexdigest()
    if got != artifact.get("digest"):
        return [f"artifact {artifact.get('name')!r} ({artifact.get('id')}): the downloaded zip is {got}, GitHub's "
                f"digest is {artifact.get('digest')}"]
    return []


def safe_extract(data, dest):
    """unpack a zip into dest; refuses absolute paths and '..' (returns the extracted relative paths)"""
    dest = pathlib.Path(dest)
    dest.mkdir(parents=True, exist_ok=True)
    names = []
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        for info in z.infolist():
            p = pathlib.PurePosixPath(info.filename)
            if p.is_absolute() or ".." in p.parts or re.match(r"^[A-Za-z]:", info.filename):
                raise SystemExit(f"zip member {info.filename!r}: absolute or '..' path refused")
            if info.is_dir():
                continue
            target = dest.joinpath(*p.parts)
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(z.read(info))
            names.append(p.as_posix())
    return names


def claims_run(copy):
    """the one run id every non-empty verified_by of copy.json cites, or None when no claim is verified yet"""
    runs = set()
    for s in copy["screens"]:
        m = RUN_URL.match((s.get("verified_by") or "").strip() + " ")
        if m:
            runs.add(int(m.group(1)))
    if len(runs) > 1:
        raise SystemExit(f"copy.json verified_by cites {sorted(runs)}: one control-matrix run must verify every claim")
    return runs.pop() if runs else None


def get_retrying_not_found(api, path, tries, wait):
    """GET path; a 404 is read again up to `tries` times, `wait` s apart: an artifact uploaded seconds earlier can
    answer 404 when read by id (CI run 47597897782). Any other error, or a 404 that lasts, stops as before."""
    for i in range(tries):
        try:
            return api(path)
        except SystemExit as e:
            if "HTTP 404" not in str(e) or i == tries - 1:
                raise
            print(f"{path}: not found yet, reading it again in {wait} s ({i + 1}/{tries})")
            time.sleep(wait)


def fetch_artifact(run_id, name, dest, record, api=gh_api, artifact_id=None, tries=3, wait=20):
    if artifact_id:
        a = get_retrying_not_found(api, f"repos/{REPO}/actions/artifacts/{artifact_id}", tries, wait)
        if a.get("id") != artifact_id or a.get("name") != name:
            raise SystemExit(f"artifact {artifact_id} is {a.get('name')!r} (id {a.get('id')}) of run "
                             f"{(a.get('workflow_run') or {}).get('id')}, not {name!r} of run {run_id}")
        art, probs = pick_artifact({"artifacts": [a]}, run_id, name)
    else:
        for i in range(tries):                       # a just-uploaded artifact can be missing from the listing
            listing = api(f"repos/{REPO}/actions/runs/{run_id}/artifacts?per_page=100")
            art, probs = pick_artifact(listing, run_id, name)
            if art is not None or i == tries - 1 or any(x.get("name") == name for x in listing.get("artifacts", [])):
                break
            time.sleep(wait)
    if probs:
        raise SystemExit("\n".join(probs))
    data = api(f"repos/{REPO}/actions/artifacts/{art['id']}/zip", binary=True)
    probs = verify_zip(art, data)
    if probs:
        raise SystemExit("\n".join(probs))
    files = safe_extract(data, dest)
    record.append({"run_id": run_id, "name": name, "id": art["id"], "digest": art["digest"],
                   "size_in_bytes": art.get("size_in_bytes"), "created_at": art.get("created_at"),
                   "files": len(files)})
    print(f"artifact {name} of run {run_id}: {len(files)} files, zip {art['digest']} = GitHub's digest")
    return files


def fetch(capture_run, dest, copy_path, raw_artifact="store-raw", matrix_artifact="control-matrix-report",
          api=gh_api, raw_artifact_id=None, matrix_artifact_id=None, tries=3, wait=20):
    dest = pathlib.Path(dest)
    (dest / "facts").mkdir(parents=True, exist_ok=True)
    copy = json.loads(pathlib.Path(copy_path).read_text(encoding="utf-8"))
    claim = claims_run(copy)
    record = []
    for run_id in sorted({capture_run} | ({claim} if claim else set())):
        facts = api(f"repos/{REPO}/actions/runs/{run_id}")
        if facts.get("id") != run_id or (facts.get("repository") or {}).get("full_name") != REPO:
            raise SystemExit(f"GitHub's record for run {run_id} is run {facts.get('id')} of "
                             f"{(facts.get('repository') or {}).get('full_name')}")
        (dest / "facts" / f"{run_id}.json").write_text(json.dumps(facts, indent=1), encoding="utf-8")
        print(f"run {run_id}: {facts.get('path')} at {str(facts.get('head_sha'))[:12]}, {facts.get('status')} / "
              f"{facts.get('conclusion')}, attempt {facts.get('run_attempt')}, started {facts.get('run_started_at')}")
    fetch_artifact(capture_run, raw_artifact, dest / "raw", record, api, raw_artifact_id, tries, wait)
    caps_path = dest / "raw" / "captures.json"
    if not caps_path.exists():
        raise SystemExit(f"artifact {raw_artifact} of run {capture_run} has no captures.json (record_captures.py)")
    caps = json.loads(caps_path.read_text(encoding="utf-8"))
    if caps.get("run_id") != capture_run or caps.get("artifact") != raw_artifact:
        raise SystemExit(f"captures.json in artifact {raw_artifact} of run {capture_run} says run {caps.get('run_id')}, "
                         f"artifact {caps.get('artifact')!r}")
    if claim:
        mdir = dest / "matrix"
        files = fetch_artifact(claim, matrix_artifact, mdir, record, api, matrix_artifact_id, tries, wait)
        reports = [f for f in files if pathlib.PurePosixPath(f).name == "matrix-report.json"]
        if len(reports) != 1:
            raise SystemExit(f"artifact {matrix_artifact} of run {claim} holds {len(reports)} matrix-report.json")
        (dest / "matrix-report.json").write_bytes((mdir / reports[0]).read_bytes())
    else:
        print("copy.json cites no verified_by run yet: no matrix report fetched (the --release gate will fail)")
    (dest / "fetch.json").write_text(json.dumps({"repo": REPO, "capture_run": capture_run, "claims_run": claim,
                                                 "artifacts": record}, indent=1), encoding="utf-8")
    return record


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--capture-run", required=True, type=int)
    ap.add_argument("--dest", required=True)
    ap.add_argument("--copy", default=str(HERE / "copy.json"))
    ap.add_argument("--raw-artifact", default="store-raw")
    ap.add_argument("--matrix-artifact", default="control-matrix-report")
    ap.add_argument("--raw-artifact-id", type=int, default=None,
                    help="read this artifact id (GET .../artifacts/<id>) instead of listing the capture run")
    ap.add_argument("--matrix-artifact-id", type=int, default=None, help="the same for the matrix report artifact")
    a = ap.parse_args()
    fetch(a.capture_run, a.dest, a.copy, a.raw_artifact, a.matrix_artifact, raw_artifact_id=a.raw_artifact_id,
          matrix_artifact_id=a.matrix_artifact_id)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
