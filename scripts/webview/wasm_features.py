#!/usr/bin/env python3
"""wasm_features.py <assembled web folder> --bcd <browser-compat-data data.json> --out <json> --md <md>

The WebAssembly half of the static scan (.github/workflows/webview-gate.yml): every .wasm file the app ships (x2t,
the PDF engine, ...) is validated by wabt's wasm-validate with ONE post-MVP feature switched off at a time; when
validation then fails, the module uses that feature, and a WebView without it cannot compile the module at all.
Also: functions with i64 parameters or results at the JavaScript boundary (imports/exports) need the BigInt <-> i64
integration. Versions come from MDN browser-compat-data (webview_android). Every module must validate with the
default feature set plus the features found; a module that does not is reported."""
import argparse, json, os, subprocess, sys

# wabt switch -> (BCD key under "webassembly", fallback Chromium version). Default-on features are tested by
# switching them off; default-off ones by switching them on when the default validation fails.
DEFAULT_ON = {
    "mutable-globals": (["mutable-globals"], 74),
    "saturating-float-to-int": (["non-trapping-float-to-int"], 75),
    "sign-extension": (["sign-extension-operations"], 74),
    "simd": (["fixed-width-SIMD"], 91),
    "multi-value": (["multi-value"], 85),
    "reference-types": (["reference-types"], 96),
    "bulk-memory": (["bulk-memory-operations"], 75),
}
DEFAULT_OFF = {
    "exceptions": (["exception-handling"], 95),
    "threads": (["threads-and-atomics"], 74),
    "tail-call": (["tail-calls"], 112),
    "extended-const": (["extended-constant-expressions"], 114),
    "gc": (["garbage-collection"], 119),
    "memory64": (["memory64"], 133),
    "multi-memory": (["multi-memory"], 120),
    "relaxed-simd": (["relaxed-SIMD"], 114),
    "function-references": (["typed-function-references"], 119),
}
BIGINT = (["BigInt-to-i64-integration"], 85)


def bcd_version(bcd, keys, fallback):
    for k in keys:
        c = (bcd.get("webassembly", {}).get(k) or {}).get("__compat")
        if not c:
            continue
        for b in ("webview_android", "chrome_android", "chrome"):
            st = c.get("support", {}).get(b)
            for s in (st if isinstance(st, list) else [st]):
                if not s or s.get("flags") or s.get("partial_implementation") or s.get("version_removed"):
                    continue
                v = str(s.get("version_added") or "").lstrip("≤")
                try:
                    return float(v), "BCD webassembly.%s (%s)" % (k, b)
                except ValueError:
                    pass
    return fallback, "fallback (not in BCD: %s)" % ", ".join(keys)


def validate(path, flags):
    r = subprocess.run(["wasm-validate"] + flags + [path], capture_output=True, text=True)
    return r.returncode == 0, (r.stderr or r.stdout).strip().splitlines()[:2]


# ---- the JS boundary: i64 in an imported or exported function's type
def leb(b, i):
    r = s = 0
    while True:
        x = b[i]; i += 1
        r |= (x & 0x7F) << s; s += 7
        if x < 0x80:
            return r, i


def boundary_i64(path):
    b = open(path, "rb").read()
    if b[:4] != b"\0asm":
        return None
    i, types, imports, exports, funcs, n_imported_funcs = 8, [], [], [], [], 0
    while i < len(b):
        sid = b[i]; size, i = leb(b, i + 1); end = i + size
        if sid == 1:                                   # types
            n, j = leb(b, i)
            for _ in range(n):
                form = b[j]; j += 1
                if form != 0x60:                           # not a plain function type (GC proposals): stop here
                    types.append(None); break
                pc, j = leb(b, j); params = list(b[j:j + pc]); j += pc
                rc, j = leb(b, j); results = list(b[j:j + rc]); j += rc
                types.append((params, results))
        elif sid == 2:                                 # imports
            n, j = leb(b, i)
            for _ in range(n):
                ml, j = leb(b, j); mod = b[j:j + ml].decode("utf-8", "replace"); j += ml
                fl, j = leb(b, j); field = b[j:j + fl].decode("utf-8", "replace"); j += fl
                kind = b[j]; j += 1
                if kind == 0:
                    t, j = leb(b, j); imports.append((mod + "." + field, t)); n_imported_funcs += 1
                elif kind == 1:
                    j += 1; flags, j = leb(b, j); _, j = leb(b, j)
                    if flags & 1: _, j = leb(b, j)
                elif kind == 2:
                    flags, j = leb(b, j); _, j = leb(b, j)
                    if flags & 1: _, j = leb(b, j)
                elif kind == 3:
                    j += 2
                else:
                    break
        elif sid == 3:                                 # function -> type index
            n, j = leb(b, i)
            for _ in range(n):
                t, j = leb(b, j); funcs.append(t)
        elif sid == 7:                                 # exports
            n, j = leb(b, i)
            for _ in range(n):
                nl, j = leb(b, j); name = b[j:j + nl].decode("utf-8", "replace"); j += nl
                kind = b[j]; j += 1
                idx, j = leb(b, j)
                if kind == 0 and idx >= n_imported_funcs and idx - n_imported_funcs < len(funcs):
                    exports.append((name, funcs[idx - n_imported_funcs]))
                elif kind == 0 and idx < n_imported_funcs:
                    exports.append((name, imports[idx][1]))
        i = end
    I64 = 0x7E
    def has(t):
        return t is not None and t < len(types) and types[t] is not None and (I64 in types[t][0] or I64 in types[t][1])
    return {"imports": [n for n, t in imports if has(t)][:10], "exports": [n for n, t in exports if has(t)][:10],
            "importCount": len(imports), "exportCount": len(exports)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("web")
    ap.add_argument("--bcd", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--md", required=True)
    a = ap.parse_args()
    bcd = json.load(open(a.bcd, encoding="utf-8"))
    ver = subprocess.run(["wasm-validate", "--version"], capture_output=True, text=True).stdout.strip()
    mods = []
    for root, _, files in os.walk(a.web):
        for f in sorted(files):
            if f.endswith(".wasm"):
                mods.append(os.path.join(root, f))
    out = {"wabt": ver, "modules": []}
    floor = 0
    for p in sorted(mods):
        rel = os.path.relpath(p, a.web).replace(os.sep, "/")
        m = {"file": rel, "bytes": os.path.getsize(p), "features": [], "notes": []}
        ok, msg = validate(p, [])
        extra = []
        if not ok:                                     # needs a default-off feature: find which one(s)
            for f in DEFAULT_OFF:
                if validate(p, ["--enable-" + f])[0]:
                    extra.append(f)
            if not extra and validate(p, ["--enable-all"])[0]:
                extra.append("all (more than one default-off feature)")
            if not extra:
                m["notes"].append("does not validate even with every feature on: %s" % msg)
        base = ["--enable-" + f for f in extra if f in DEFAULT_OFF]
        for f in extra:
            if f in DEFAULT_OFF:
                v, src = bcd_version(bcd, *DEFAULT_OFF[f])
                m["features"].append({"feature": f, "minWebView": v, "source": src})
        ref_used = False
        for f, spec in DEFAULT_ON.items():
            if f == "bulk-memory":
                if ref_used:
                    continue                           # reference types imply bulk memory: already counted higher
                flags = base + ["--disable-reference-types", "--disable-bulk-memory"]
            else:
                flags = base + ["--disable-" + f]
            used = not validate(p, flags)[0]
            if f == "reference-types":
                ref_used = used
            if used:
                v, src = bcd_version(bcd, *spec)
                m["features"].append({"feature": f, "minWebView": v, "source": src})
        bi = boundary_i64(p)
        m["jsBoundaryI64"] = bi
        if bi and (bi["imports"] or bi["exports"]):
            v, src = bcd_version(bcd, *BIGINT)
            m["features"].append({"feature": "i64 at the JS boundary (BigInt integration)", "minWebView": v,
                                  "source": src, "where": bi})
        m["floor"] = max([x["minWebView"] for x in m["features"]] + [0])
        floor = max(floor, m["floor"])
        out["modules"].append(m)
    out["floor"] = floor
    json.dump(out, open(a.out, "w"), indent=1)
    md = ["## WebAssembly modules (%s)" % ver, "", "| Module | MB | Post-MVP features used (WebView) | Floor |",
          "|---|---|---|---|"]
    for m in out["modules"]:
        feats = ", ".join("%s (%g)" % (x["feature"], x["minWebView"]) for x in m["features"]) or "MVP only"
        md.append("| %s | %.1f | %s%s | %g |" % (m["file"], m["bytes"] / 1048576, feats,
                                                  (" - " + "; ".join(m["notes"])) if m["notes"] else "", m["floor"]))
    md.append("")
    md.append("WebAssembly floor: **%g**" % floor)
    open(a.md, "w").write("\n".join(md) + "\n")
    print("\n".join(md))


if __name__ == "__main__":
    main()
