"""upstream.py - where the store-graphics gate finds the files it shares with other parts of the repo.

One source for each rule, no copies here:
  * banned words, Arabic folding, Play image specs, the 7-day / release-build screenshot rule and the claim map:
    tools/release/{textfold,check_listing}.py (the release gates, feat/qa);
  * the control keys a claim may cite: docs/qa/controls.json (feat/qa);
  * the launcher icon the 512 store icon is compared with: app/src/main/res/mipmap-xxxhdpi/ic_launcher_{background,
    foreground}.webp (feat/ui, made by scripts/ui/make_icons.py).
In the merged repo these are found at their normal paths. While the branches are separate, CI checks them out at the
pinned commits below and points to them with XR_RELEASE_TOOLS / XR_CONTROLS / XR_UI_ROOT
(.github/workflows/store-graphics.yml); nothing is copied into store/graphics.
"""
import importlib, os, pathlib, sys

REPO = pathlib.Path(__file__).resolve().parents[2]
# the commits CI uses while feat/qa and feat/ui are not merged yet (same values as in store-graphics.yml)
PIN_QA = "cbf2115167bcca0b4b94e8eb64444bed7a4dd712"
PIN_UI = "e2ae72a5e6eaf1b7a035cc00f93661e9262a1212"


def release_tools_dir():
    d = pathlib.Path(os.environ.get("XR_RELEASE_TOOLS") or REPO / "tools" / "release")
    if not (d / "check_listing.py").exists() or not (d / "textfold.py").exists():
        raise SystemExit(f"{d}: tools/release (check_listing.py, textfold.py) not found. The store-graphics gate takes "
                         f"its word rules and Play image rules from there. Merge feat/qa, or set XR_RELEASE_TOOLS to "
                         f"a checkout of feat/qa {PIN_QA[:7]}/tools/release.")
    return d


def release_tools():
    """(textfold, check_listing) modules from tools/release"""
    d = str(release_tools_dir())
    if d not in sys.path:
        sys.path.insert(0, d)
    return importlib.import_module("textfold"), importlib.import_module("check_listing")


def controls_path():
    p = os.environ.get("XR_CONTROLS")
    p = pathlib.Path(p) if p else REPO / "docs" / "qa" / "controls.json"
    return p if p.exists() else None


def launcher_layers():
    """(background, foreground) xxxhdpi webp paths of the adaptive launcher icon, or None if not present"""
    root = pathlib.Path(os.environ.get("XR_UI_ROOT") or REPO)
    d = root / "app" / "src" / "main" / "res" / "mipmap-xxxhdpi"
    bg, fg = d / "ic_launcher_background.webp", d / "ic_launcher_foreground.webp"
    return (bg, fg) if bg.exists() and fg.exists() else None
