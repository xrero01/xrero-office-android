#!/usr/bin/env python3
"""plan.py - the emulator jobs of one matrix run, written to $GITHUB_OUTPUT.

Inputs (environment): APIS, PROFILES, EXTRA, SUBCELLS, KINDS, KEYBOARD, SUBJECT_REF. Empty values (a push run) fall back to
matrix/scope.env, so a push to test/matrix runs the scope committed there and a workflow_dispatch runs what it asks.
One job = one API level x one device profile; the job runs every sub-cell (language x theme x font size) on that
emulator in turn (matrix/run-device.sh).
"""
import json
import os
import pathlib

PROFILES = {
    # name: (AVD device id, what it stands for)
    "phone": ("pixel_6", "6.4-inch phone"),
    "tablet": ("pixel_tablet", "10.95-inch tablet"),
    # the runners' cmdline-tools have no pixel_fold device (run 47585346209); "7.6in Foldable" is the SDK's generic
    # fold-in foldable with a 7.6-inch inner screen and an outer screen (the Pixel Fold / Galaxy Z Fold class)
    "foldable": ("7.6in Foldable", "foldable (7.6-inch inner screen)"),
}


def scope():
    out = {}
    p = pathlib.Path(__file__).with_name("scope.env")
    for line in p.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def main():
    s = scope()

    def get(name):
        v = (os.environ.get(name) or "").strip()
        return v or s.get(name, "")

    apis = [a.strip() for a in get("APIS").split(",") if a.strip()]
    profiles = [p.strip() for p in get("PROFILES").split(",") if p.strip()]
    unknown = [p for p in profiles if p not in PROFILES]
    if unknown:
        raise SystemExit(f"unknown profiles {unknown}; known: {list(PROFILES)}")
    include = []
    for a in apis:
        for p in profiles:
            include.append({"api": int(a), "profile": p, "device": PROFILES[p][0], "id": f"api{a}-{p}"})
    # EXTRA: more single jobs beyond APIS x PROFILES, e.g. "api35-phone,api35-tablet"
    for e in [x.strip() for x in get("EXTRA").split(",") if x.strip()]:
        a, _, p = e.partition("-")
        if not a.startswith("api") or not a[3:].isdigit() or p not in PROFILES:
            raise SystemExit(f"bad EXTRA job {e!r}: want api<level>-<profile>")
        if not any(j["id"] == e for j in include):
            include.append({"api": int(a[3:]), "profile": p, "device": PROFILES[p][0], "id": e})
    # newest API levels first: their editors open (API 29 / 31 images ship a WebView below the editors' minimum), so
    # with max-parallel the informative jobs report first
    include.sort(key=lambda j: (-j["api"], list(PROFILES).index(j["profile"])))
    plan = {
        "matrix": json.dumps({"include": include}),
        "subcells": get("SUBCELLS"),
        "kinds": get("KINDS"),
        "keyboard": get("KEYBOARD") or "true",
        "subject_ref": get("SUBJECT_REF"),
        "jobs": str(len(include)),
    }
    gh = os.environ.get("GITHUB_OUTPUT")
    lines = [f"{k}={v}" for k, v in plan.items()]
    if gh:
        with open(gh, "a", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
