"""common.py - shared helpers for the Google Play store graphics of Xrero Office for Android.

Paths, brand tokens (ANDROID-PLAN-2026-12-05 section 9.2), Play image rules (section 11.2), and the headless-Chrome
renderer used by feature_graphic.py, make_placeholders.py and compose_screens.py.

Rendering is two Chrome runs per image:
  1. --dump-dom: the page loads every @font-face, measures its text blocks and writes a JSON report into the DOM
     (fonts loaded? any text block over its line budget or outside its box?). Any problem stops the build, so a
     missing Arabic font or a caption that does not fit can never reach a PNG silently.
  2. --screenshot at the exact Play size; Pillow then checks the size and writes a 24-bit PNG (no alpha channel).
No extra packages are needed beyond Pillow and numpy; Chrome is the one already on the machine / GitHub runner.
"""
import hashlib, html, json, os, pathlib, re, shutil, subprocess, sys, tempfile

from PIL import Image, PngImagePlugin

HERE = pathlib.Path(__file__).resolve().parent
FONTS = HERE / "fonts"
SRC = HERE / "src"
COPY = HERE / "copy.json"
OUT_DEFAULT = HERE / "out"

# --- brand tokens (plan 9.2; light / dark) -------------------------------------------------------------------------
TEAL = "#1F7A8C"            # primary, light
TEAL_DARK = "#5CB8C9"       # primary, dark
TEAL_TEXT = "#046879"       # small teal text on light containers (5.55:1)
ON_SURFACE = "#191C1D"
ON_SURFACE_VARIANT = "#41484A"
SURFACE = "#F6FAFB"
SURFACE_DARK = "#101415"
ON_SURFACE_DARK = "#DFE3E4"
ON_SURFACE_VARIANT_DARK = "#C0C8CA"
KIND = {"document": "#3B6BD9", "spreadsheet": "#1F9665", "presentation": "#DC5E30", "pdf": "#D13C3C"}

# --- Google Play graphic rules (plan 11.2 + Play Console help) ------------------------------------------------------
PLAY = {
    "icon": {"size": (512, 512), "max_bytes": 1024 * 1024, "mode": "RGBA"},
    "feature": {"size": (1024, 500), "max_bytes": 1024 * 1024, "mode": "RGB"},
    # screenshots: 24-bit PNG or JPEG, <= 8 MB; we produce exact 9:16 / 16:9 (the promotion-eligible shapes)
    "phone": {"min_side": 320, "max_side": 3840, "promo_min_side": 1080, "max_bytes": 8 * 1024 * 1024},
    "tablet7": {"min_side": 320, "max_side": 3840, "max_bytes": 8 * 1024 * 1024},
    "tablet10": {"min_side": 1080, "max_side": 7680, "max_bytes": 8 * 1024 * 1024},
}
# output canvas per device and orientation (exact 9:16 or 16:9)
CANVAS = {
    ("phone", "portrait"): (1080, 1920), ("phone", "landscape"): (1920, 1080),
    ("tablet7", "portrait"): (1440, 2560), ("tablet7", "landscape"): (2560, 1440),
    ("tablet10", "portrait"): (1620, 2880), ("tablet10", "landscape"): (2880, 1620),
}
DEVICES = ("phone", "tablet7", "tablet10")
LANGS = ("en", "ar")
PLACEHOLDER_KEY = "xrero-placeholder"


def load_copy():
    return json.loads(COPY.read_text(encoding="utf-8"))


def sha256(path):
    return hashlib.sha256(pathlib.Path(path).read_bytes()).hexdigest()


def esc(s):
    return html.escape(s, quote=True)


# Latin runs inside Arabic text (".docx", "PDF", "xlsx") are wrapped in <bdi dir=ltr> so a full stop or extension never
# jumps to the wrong side (the ".pptxSlides" isolate bug seen on the website; plan 9.6).
_LATIN_RUN = re.compile(r"\.?[A-Za-z][A-Za-z0-9.&+\-]*")


def rich(s, rtl):
    out, last = [], 0
    if rtl:
        for m in _LATIN_RUN.finditer(s):
            out.append(esc(s[last:m.start()]))
            out.append(f'<bdi dir="ltr">{esc(m.group(0))}</bdi>')
            last = m.end()
    out.append(esc(s[last:]))
    return "".join(out)


def font_css():
    reg = (FONTS / "Cairo-Regular.ttf").as_uri()
    bold = (FONTS / "Cairo-Bold.ttf").as_uri()
    return (f"@font-face{{font-family:XCairo;src:url('{reg}') format('truetype');font-weight:400;font-display:block}}"
            f"@font-face{{font-family:XCairo;src:url('{bold}') format('truetype');font-weight:700;font-display:block}}")


# The measuring script every page carries. Elements with data-max-lines="N" must not wrap to more than N lines;
# elements with data-fit="name" must stay inside their nearest [data-box] (or the viewport) and must not overflow.
REPORT_JS = r"""
<script>
(async () => {
  const rep = {fonts: [], lines: [], overflow: [], ok: true};
  try { await Promise.all([...document.fonts].map(f => f.load())); } catch (e) { rep.fontError = String(e); }
  await document.fonts.ready;
  rep.fonts = [...document.fonts].map(f => [f.family, String(f.weight), f.status]);
  for (const el of document.querySelectorAll('[data-max-lines]')) {
    const lh = parseFloat(getComputedStyle(el).lineHeight);
    const n = Math.round(el.getBoundingClientRect().height / lh);
    if (!(n <= +el.dataset.maxLines)) rep.lines.push([el.dataset.name || el.className, n, +el.dataset.maxLines]);
  }
  for (const el of document.querySelectorAll('[data-fit]')) {
    const r = el.getBoundingClientRect();
    const b = el.closest('[data-box]');
    const c = b ? b.getBoundingClientRect() : {left: 0, top: 0, right: innerWidth, bottom: innerHeight};
    if (el.scrollWidth > el.clientWidth + 1 || r.left < c.left - 1 || r.right > c.right + 1 ||
        r.top < c.top - 1 || r.bottom > c.bottom + 1)
      rep.overflow.push([el.dataset.fit, Math.round(r.left), Math.round(r.top), Math.round(r.right), Math.round(r.bottom)]);
  }
  rep.ok = !rep.fontError && rep.fonts.length > 0 && rep.fonts.every(f => f[2] === 'loaded') &&
           !rep.lines.length && !rep.overflow.length;
  const o = document.createElement('pre');
  o.id = 'xr-report'; o.style.display = 'none'; o.textContent = JSON.stringify(rep);
  document.body.appendChild(o);
})();
</script>"""


def find_chrome():
    env = os.environ.get("CHROME")
    if env:
        return env
    for c in ("google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "chrome"):
        p = shutil.which(c)
        if p:
            return p
    for p in (r"C:\Program Files\Google\Chrome\Application\chrome.exe",
              r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
              "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"):
        if os.path.exists(p):
            return p
    raise SystemExit("headless Chrome not found: set CHROME=<path to chrome>")


def _chrome(args, timeout=180):
    profile = tempfile.mkdtemp(prefix="xr-store-chrome-")
    cmd = [find_chrome(), "--headless=new", "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=1",
           "--allow-file-access-from-files", "--no-first-run", "--no-default-browser-check", "--disable-extensions",
           "--disable-background-networking", "--font-render-hinting=none", "--run-all-compositor-stages-before-draw",
           f"--user-data-dir={profile}"]
    if sys.platform.startswith("linux"):
        cmd.append("--no-sandbox")   # GitHub's ubuntu-24.04 restricts unprivileged user namespaces; local files only
    try:
        return subprocess.run(cmd + args, check=True, capture_output=True, timeout=timeout)
    finally:
        shutil.rmtree(profile, ignore_errors=True)


def render(page_html, out_png, size, work, mode="RGB", text=None):
    """page_html -> out_png at exactly `size`. Raises SystemExit on a font / fit problem or a wrong size."""
    W, H = size
    work = pathlib.Path(work).resolve()
    work.mkdir(parents=True, exist_ok=True)
    out_png = pathlib.Path(out_png).resolve()
    tag = "-".join(out_png.parts[-4:]).replace(".png", "")       # e.g. screens-phone-ar-01-arabic-document
    page = work / "pages" / (re.sub(r"[^A-Za-z0-9_.-]", "_", tag) + ".html")
    page.parent.mkdir(parents=True, exist_ok=True)
    page.write_text(page_html.replace("</body>", REPORT_JS + "</body>"), encoding="utf-8")
    dom = _chrome(["--virtual-time-budget=8000", f"--window-size={W},{H}", "--dump-dom", page.as_uri()]).stdout
    m = re.search(r'<pre id="xr-report"[^>]*>(.*?)</pre>', dom.decode("utf-8", "replace"), re.S)
    if not m:
        raise SystemExit(f"{out_png.name}: the page did not write its layout report (script blocked or timed out)")
    rep = json.loads(html.unescape(m.group(1)))
    if not rep.get("ok"):
        raise SystemExit(f"{out_png.name}: layout / font check failed: {json.dumps(rep, ensure_ascii=False)}")
    shot = work / (page.stem + ".shot.png")
    if shot.exists():
        shot.unlink()
    _chrome(["--virtual-time-budget=8000", f"--window-size={W},{H}", f"--screenshot={shot}", page.as_uri()])
    im = Image.open(shot)
    if im.size != (W, H):
        raise SystemExit(f"{out_png.name}: Chrome produced {im.size}, expected {(W, H)}")
    save_png(im.convert(mode), out_png, text)
    return rep


def save_png(im, path, text=None):
    path = pathlib.Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    info = PngImagePlugin.PngInfo()
    for k, v in (text or {}).items():
        info.add_text(k, str(v))
    im.save(path, "PNG", optimize=True, pnginfo=info)


def is_placeholder(path):
    try:
        return Image.open(path).text.get(PLACEHOLDER_KEY) == "1"
    except Exception:
        return False
