"""check_graphics.py - gate for the Google Play store graphics of Xrero Office for Android.

Single sources (upstream.py): the banned-word rows, the Arabic folding, the Arabic brand / digit / waw / tanween rules,
the Play image specs, the release-build + 7-day screenshot rule and the claim map are the release gate's own
(tools/release/textfold.py + check_listing.py, feat/qa); the control keys are docs/qa/controls.json (feat/qa); the
launcher icon is app/src/main/res/mipmap-xxxhdpi/ic_launcher_* (feat/ui). This file adds only what is specific to
pictures, and none of its rows repeats a check_listing.py row.

1. Words (copy.json: every string drawn into a graphic), English and Arabic:
   - check_listing.run_rules() + check_arabic() on each string; for pictures a check_listing WARN is a failure;
   - graphics-only rows (GFX_ANY / GFX_AR): price and promotion words ("free", "no ads"), superlatives, cloud / sync,
     platform names, calls to action, unlimited-format claims, font names, and offline phrasings the listing rows do
     not catch yet («بدون حاجة للإنترنت», "no Wi-Fi needed"; proposed upstream, see the README);
   - layout typography: no double / edge spaces, U+00A0 (no-break space) only between two words, Latin "Xrero" never
     inside Arabic text, no Arabic letters in an English string;
   - a self-test runs first: known-bad probes must hit and known-good phrases must not.
2. Claims: every screen lists requires_controls (control keys that must exist in docs/qa/controls.json);
   verified_by = '<https://github.com/xrero01/xrero-office-android/actions/runs/N> key,key,...' must name all of them.
   In-app text: every screen's in_app_text names the app strings visible in its capture (string resource names,
   resolved from the app's strings.xml, EN and AR) and describes any other visible text; the resolved strings go
   through the claim rows (check_listing.run_rules + the graphics claim rows, not the caption typography rows), so a
   capture that shows an in-app line the captions may not say (e.g. a Data safety contradiction) fails.
3. Images (an output folder of build.py):
   - listing-images.json must equal what outputs.listing_images() derives from manifest.json + copy.json, and passes
     check_listing.check_images(): Play sizes / alpha / aspect / counts, the word gates on every image's caption,
     and for screenshots build "release" + captured at most 7 days ago (placeholders: reported, not failed, unless
     --release);
   - graphics-only: the exact composer canvas per device, screenshots <= 8 MB, feature graphic <= 1 MB, the icon is a
     fully opaque full square, one screenshot per copy.json screen, manifest.json SHA-256 of every file and the inputs
     digest (stale outputs fail);
   - placeholders: tEXt xrero-placeholder=1 AND the red PLACEHOLDER stamp found by its pixels (so a placeholder whose
     metadata was stripped by an optimiser or a JPEG conversion is still caught);
   - every composed screenshot's tEXt Source record (written by compose_screens.py) names the raw whose SHA-256
     manifest.json gives for it;
   - the 512 icon and the launcher icon layers show the same artwork (pixel comparison at the same framing).
4. --release, in addition (plan M8): the inputs are consistency-checked against GitHub's own record of the runs.
   - no placeholder, every claim verified (2.);
   - screenshot provenance: manifest.json carries the capture job's captures.json (record_captures.py; copied to
     out/captures.json, SHA-256 linked); it names a CI run of this repository at a 40-hex commit from an allowed
     capture workflow, build type "release"; every screenshot was composed from a raw whose SHA-256 is on that list;
     --raw DIR is required and the raws themselves must match; --run-facts DIR holds GitHub's own record of each run
     (`gh api repos/xrero01/xrero-office-android/actions/runs/<id>` saved as <id>.json): the capture run must be this
     repository's, at that commit and run attempt, from that workflow file, concluded "success"; the recorded
     captured_at must lie inside GitHub's run_started_at .. updated_at of that run, and the 7-day age (plan M8) is
     also counted from GitHub's run_started_at, not only from the self-reported captured_at;
   - claims: --matrix-report is required (tools/qa/matrix_report.py JSON of the verified_by run); every
     requires_controls key must be PASS in it; every verified_by cites the same run, which must be this repository's
     control-test workflow (CLAIM_WORKFLOWS) and concluded "success";
   - the in-app strings and the launcher icon layers must be present (in-app text and icon comparison).
   What this does NOT prove on its own: a person who controls every input file can edit all of them so that they
   agree (e.g. compose any picture and write a matching Source record). Proof comes from where the inputs are
   fetched: the store-graphics.yml "release" job (release.sh) downloads the capture run's store-raw artifact and the
   verified_by run's control-matrix-report artifact through the GitHub API, checks each zip against GitHub's artifact
   digest (fetch_release_inputs.py), re-renders the screenshots from those raws (build.py --raw) and runs this gate
   on that render. Only that job's output (artifact store-graphics-release) is meant for upload.

Usage:
    python check_graphics.py                       words + store/graphics/out
    python check_graphics.py --copy-only           words only
    python check_graphics.py --out DIR --release --raw DIR --run-facts DIR --matrix-report FILE
    python check_graphics.py --out out --compare FRESH_DIR    committed outputs = a fresh render (CI)
    python check_graphics.py --out DIR --list-runs  the run ids whose GitHub records --release needs
Exit code 1 on any error.
"""
import argparse, datetime, json, pathlib, re, sys, types

import numpy as np
from PIL import Image

import common
import outputs
import upstream
from common import (OUT_DEFAULT, PLAY, CANVAS, DEVICES, LANGS, KIND, PLACEHOLDER_KEY, STAMP_RGB, load_copy, sha256,
                    stamp_regions)

sys.stdout.reconfigure(encoding="utf-8")

TF, L = upstream.release_tools()          # tools/release/textfold.py, tools/release/check_listing.py
fold, fold_rx = TF.fold, TF.fold_rx

REPO_SLUG = "xrero01/xrero-office-android"
RUN_URL = re.compile(r"^https://github\.com/xrero01/xrero-office-android/actions/runs/(\d+)$")
# workflows whose jobs may record store captures (record_captures.py): the store capture workflow (plan 7.4) and the
# emulator test workflows (screenshot tests, control matrix). The capture must still say build "release".
CAPTURE_WORKFLOWS = {".github/workflows/store-shots.yml", ".github/workflows/ui.yml",
                     ".github/workflows/qa-gates-selftest.yml"}
# workflows whose runs execute the control-matrix tests (feat/ui ui.yml, feat/qa qa-gates-selftest.yml androidtest):
# a verified_by run must be one of them (a store-graphics.yml run passes no control test)
CLAIM_WORKFLOWS = {".github/workflows/ui.yml", ".github/workflows/qa-gates-selftest.yml"}
CAPTURES_SCHEMA = "xrero-store-captures/1"
# captured_at (the runner's clock) vs GitHub's run_started_at / updated_at: both are NTP time; this only absorbs
# seconds of skew and the 1 s resolution, it does not let a capture date move by days
CLOCK_SKEW = datetime.timedelta(minutes=2)
MAX_AGE_DAYS = 7                          # plan M8
STAMP_MIN_PIXELS = 150                    # a real stamp has > 1000 stamp-red pixels; real backgrounds have none
# feat/ui scripts/ui/make_icons.py (at upstream.PIN_UI): the 108 dp launcher layer is the square of AppIcon-1024
# centred at (x, y) with this side, in source pixels (measured by running its layer_square()). The store icon is the
# full 1024 square of the same artwork, so the launcher layers are cut to that square and compared.
LAUNCHER_FRAME = (499.0, 506.0, 1324.7230304626007)
ICON_PARITY_MAX = (3.0, 20.0)             # mean |diff| and 99th percentile of the per-pixel max |diff| (0-255)

# ---------------------------------------------------------------------------------------------------------------------
# Graphics-only rows (all run on folded text with folded patterns). Pictures carry no price, promotion, platform,
# font or call-to-action words, even where the listing text may (e.g. "A free Xrero account is required").
GFX_ANY = [
    ("G-OFFLINE", r"(?i)\bwi-?fi\b|no network|without (a )?network", "no offline claims"),
    ("G-PRICE", r"(?i)\bfree\b|no ads|ad-free|without ads|\bads?\b|\bsale\b|discount|\boffer\b|\$|\bAED\b|price",
     "no price / promotional wording in store graphics"),
    ("G-SUPERLATIVE", r"(?i)\b(best|fastest|#\s?1|number one|perfect(ly)?|leading|ultimate|top-rated|award\w*|"
                      r"editors'? choice)\b|#1", "no ranking or superlatives"),
    ("G-CLOUD", r"(?i)cloud|\bsync|real-time", "no cloud / sync"),
    ("G-PRODUCT", r"(?i)Keynote|iWork", "no other product names (extensions only)"),
    ("G-PRODUCT", r"\bDocs\b|\bSheets\b|\bSlides\b", "no capitalised product words (Docs / Sheets / Slides)"),
    ("G-PLATFORM", r"(?i)iPhone|iPad|\biOS\b|macOS|\bMac\b|Windows|Apple|App Store|Google Play|Play Store",
     "no other platforms or store programmes"),
    ("G-CTA", r"(?i)download now|install now|get it now|try it now|tap here|click here", "no calls to action"),
    ("G-UNLIMITED", r"(?i)every (format|file)|all (formats|file types|your files)|any (file|format|PDF)",
     "no unlimited format claims"),
    ("G-FONT", r"(?i)\b(Cairo|Tajawal|Amiri|Noto)\b", "font names are not promised in graphics"),
    # plan 11.3 Data safety: name, email address AND user IDs are collected. No picture may say the account is only
    # name + email, or that no data is collected.
    ("G-DATASAFETY", r"(?i)only (your )?name,? and (e-?mail|email)( address)?|(account|it) is only (your )?name|"
                     r"(we )?(do not|don't|never) collect|no (personal |user )?data (is )?(collected|stored)|"
                     r"collects? no (personal |user )?data",
     "contradicts the Data safety answers (plan 11.3: name, email and user ID are collected)"),
]
GFX_AR = [
    ("G-OFFLINE", r"(دون|بدون|بلا|من غير) (ال)?حاجة (إلى (ال)?|لل|ل)(إنترنت|اتصال|شبكة)|(دون|بدون|بلا) الإنترنت|"
                  r"(دون|بدون|بلا) (ال)?شبكة|أوف ?لاين|واي ?فاي", "no offline claims"),
    ("G-NOACCOUNT", r"(لا|ولا) (يحتاج|يتطلب|تحتاج|تتطلب) (إلى )?حساب", "a Xrero account is required"),
    ("G-OCR", r"التعرف الضوئي|استخراج (النص|النصوص)|تمييز (النص|النصوص|الحروف)", "no OCR"),
    ("G-PRICE", r"مجاني|مجانا|بالمجان|إعلان|خصم|عرض خاص|\bدرهم|\bسعر|أسعار", "no price / promotional wording"),
    ("G-SUPERLATIVE", r"الأفضل|الأسرع|الأقوى|رقم ?1|الأول عالميا|الأول في|مثالي|جائزة", "no superlatives"),
    ("G-CLOUD", r"مزامنة|تعاون|السحابة|سحابي", "no sync / cloud"),
    ("G-PLATFORM", r"ويندوز|آيفون|ايفون|آيباد|ايباد|\bماك\b|\bآبل\b|\bأبل\b|بوربوينت|جوجل|غوغل|قوقل|متجر بلاي|آب ستور",
     "no other product / platform names"),
    ("G-CTA", r"حمل الآن|نزل الآن|ثبت الآن|جربه الآن|اضغط هنا", "no calls to action"),
    ("G-UNLIMITED", r"كل الصيغ|جميع الصيغ|أي ملف|جميع ملفاتك|كل ملفاتك", "no unlimited format claims"),
    ("G-FONT", r"القاهرة|تجوّل|أميري|نوتو", "font names are not promised in graphics"),
    ("G-DATASAFETY", r"اسمك وبريدك (ال)?إلكتروني فقط|(الحساب|حسابك)( في [^ .،]+( [^ .،]+)?)? (هو|هي) (فقط )?اسمك|"
                     r"لا (نجمع|نحتفظ|نخزن)|لا (يتم )?جمع (أي )?(بيانات|معلومات)",
     "contradicts the Data safety answers (plan 11.3: name, email and user ID are collected)"),
]
NBSP_RULE = (r"\s\u00a0|\u00a0\s", "U+00A0 (no-break space) only between two words")
# A file extension in Arabic text: its leading "." is a neutral character, so in a right-to-left line it takes the
# Arabic direction and is drawn on the far side of the Latin letters ("docx." instead of ".docx"). Each extension token
# needs U+200E (LEFT-TO-RIGHT MARK) right before it, or must sit inside an isolate (U+2066 / U+2067 / U+2068 ...
# U+2069). A dot after a Latin letter or digit (xrero.com, v1.2) is not an extension token.
AR_EXTENSION_RULE = (r"(?<![A-Za-z0-9\u200e])\.[a-z]{3,4}\b(?![^\u2066-\u2069]*\u2069)",
                     "a file extension in Arabic text needs U+200E (LRM) right before it, or an isolate "
                     "U+2066..U+2069 around it (else its dot is drawn on the wrong side)")
TYPO_AR = [
    (r"(?i)xrero", "the brand is «إكسريرو أوفيس» in Arabic text (no Latin Xrero)"),
    (r"  |^\s|\s$", "double or edge spaces"),
    NBSP_RULE,
    AR_EXTENSION_RULE,
]
TYPO_EN = [
    (r"\b(?!Xrero\b)[Xx][Rr][Ee][Rr][Oo]", 'brand casing is "Xrero"'),
    (r"  |^\s|\s$", "double or edge spaces"),
    NBSP_RULE,
    (r"[؀-ۿ]", "Arabic letters in an English string"),
]

PROBES_HIT = {
    "en": ["Works offline", "Free and open source", "Open-Source", "AGPLv3", "No account needed", "PDF to Excel",
           "Convert PDFs to spreadsheets", "Arabic OCR", "Print your files", "Export to PDF", "The best office app",
           "#1 editor", "AI writing", "Microsoft Word files", "Google Sheets", "Download now", "100% free",
           "Edit Word documents", "Works on iPhone", "Cairo font", "No Wi-Fi needed", "Works without WiFi",
           "Scan to PDF", "Cloud sync", "The account is only your name and email on xrero.com.",
           "Your Xrero account is only your name and email", "We don't collect any data"],
    "ar": ["يعمل دون إنترنت", "بدون الإنترنت", "مجاني ومفتوح المصدر", "مفتوحُ المصدرِ", "مفتـوح المصدر",
           "مفتوح‌المصدر", "بلا حساب", "تحويل PDF إلى جداول", "التعرّف الضوئي على الحروف", "اطبع مستنداتك",
           "الأفضل للمستندات", "ملفات مايكروسوفت وورد", "بلا إعلانات", "حمّل الآن", "٣ قوالب", "عاماً", "وPDF",
           "Xrero أوفيس", "اوبن سورس", "مزامنة سحابية", "اكسريرو أوفيس", "إكسريرو اوفيس", "دون الحاجة إلى الإنترنت",
           "بدون حاجة للإنترنت", "بلا حاجة إلى اتصال", "يعمل من غير حاجة للاتصال", "لا يحتاج إلى واي فاي",
           "من\u00a0 اليمين", "لا يتطلب حسابا", "حسابك في إكسريرو هو اسمك وبريدك الإلكتروني فقط",
           "الحساب هو اسمك وبريدك الإلكتروني فقط", "لا نجمع أي بيانات",
           "افتح مستندات .docx وعدّلها واحفظها", "في ملفات .xlsx", "افتح ملفات\u00a0.pptx واعرضها"],
}
PROBES_OK = {
    "en": ["Edit cells, formulas and sheets in .xlsx files", "Edit slides, then present", "word count",
           "excellent layout", "Signing up needs only your\u00a0name, email and a\u00a0password",
           "Your documents stay on this device", "Search recent files by\u00a0name and open them",
           "Fill in PDF\u00a0forms and sign", "Start from a\u00a0template",
           "5 templates in English and Arabic: letter, tax invoice, CV, meeting minutes, budget", "Aa"],
    "ar": ["المنطقة الحرة", "قابلة للتعديل", "مصمَّم للعربية أولًا، من\u00a0اليمين إلى اليسار", "جداول ومعادلات",
           "املأ نماذج\u00a0PDF ووقّعها",
           "مقابل", "أماكن", "لإنشاء حسابك نطلب اسمك وبريدك\u00a0الإلكتروني وكلمة\u00a0مرور فقط",
           "مستنداتك تبقى على جهازك", "ابحث في\u00a0ملفاتك\u00a0الأخيرة بالاسم وافتحها",
           "مستندات وجداول وعروض\u00a0تقديمية وملفات PDF", "إكسريرو أوفيس",
           "افتح مستندات \u200e.docx وعدّلها واحفظها", "في ملفات \u2066.xlsx\u2069", "ملف report.docx",
           "5 قوالب بالعربية والإنجليزية: خطاب وفاتورة\u00a0ضريبية وسيرة\u00a0ذاتية ومحضر\u00a0اجتماع وميزانية"],
}


def claim_hits(text, lang):
    """[(rule id, message)] of the claim rows only: check_listing.run_rules (FAIL and WARN) + the graphics rows.
    Used for in-app text shown in a capture, whose typography is the app's own gate (check_strings.py)."""
    rep = L.Report()
    L.run_rules(rep, text, "", False, False)            # scan_ships=False (Scan is off in this build), ocr_ships=False
    hits = [(i["id"], i["msg"]) for i in rep.items]
    f = fold(text)
    for cid, pat, why in GFX_ANY + (GFX_AR if lang == "ar" else []):
        m = re.search(fold_rx(pat), f)
        if m:
            hits.append((cid, f"{why}: {m.group(0)!r}"))
    return hits


def word_hits(text, lang):
    """[(rule id, message)] for one string drawn by the composer: the claim rows, check_listing's Arabic checks and
    the caption typography rows"""
    hits = claim_hits(text, lang)
    if lang == "ar":
        rep = L.Report()
        L.check_arabic(rep, text, "", "caption")
        hits += [(i["id"], i["msg"]) for i in rep.items]
    for pat, why in (TYPO_AR if lang == "ar" else TYPO_EN):
        m = re.search(pat, text)
        if m:
            hits.append(("G-TYPO", f"{why}: {m.group(0)!r}"))
    return hits


def self_test():
    errs = []
    for lang, probes in PROBES_HIT.items():
        for p in probes:
            if not word_hits(p, lang):
                errs.append(f"self-test: probe not caught [{lang}] {p!r}")
    for lang, probes in PROBES_OK.items():
        for p in probes:
            h = word_hits(p, lang)
            if h:
                errs.append(f"self-test: false hit [{lang}] {p!r}: {h}")
    return errs


def visible_strings(copy):
    """(where, lang, text) for every string drawn into a graphic"""
    out = []
    for lang in LANGS:
        fg = copy["feature_graphic"][lang]
        for k in ("brand", "headline", "subline"):
            out.append((f"feature_graphic.{lang}.{k}", lang, fg[k]))
    for s in copy["screens"]:
        for lang in LANGS:
            for k in ("headline", "subline"):
                out.append((f"screens[{s['id']}].{lang}.{k}", lang, s[lang][k]))
    return out


def accent_problems(copy):
    """each headline's `accent` (the one word drawn in the accent colour, italic in English) must be a whole word or
    term of that headline, at most 2 words, and never empty"""
    probs = []
    heads = [(f"feature_graphic.{lang}", copy["feature_graphic"][lang]) for lang in LANGS]
    heads += [(f"screens[{s['id']}].{lang}", s[lang]) for s in copy["screens"] for lang in LANGS]
    for where, c in heads:
        acc, head = c.get("accent", ""), c.get("headline", "")
        if not acc:
            probs.append(f"{where}.accent: empty (one word of the headline is drawn in the accent colour)")
        elif not re.search(r"(?<![\w\u0600-\u06FF])" + re.escape(acc) + r"(?![\w\u0600-\u06FF])", head):
            probs.append(f"{where}.accent {acc!r} is not a whole word of the headline {head!r}")
        elif len(re.split(r"[ \u00a0]+", acc)) > 2:
            probs.append(f"{where}.accent {acc!r}: one word (at most a two-word term)")
    return probs


LIMITS = {"headline": 48, "subline": 90, "brand": 24}


def control_keys(path):
    if not path or not pathlib.Path(path).exists():
        return None
    doc = json.loads(pathlib.Path(path).read_text(encoding="utf-8"))
    return {c["key"] for c in doc.get("controls", [])} | {g["key"] for g in doc.get("dynamic_groups", [])}


def check_in_app_text(screens, release, app_strings):
    """the in-app text each capture shows (copy.json screens[].in_app_text = {"strings": [string resource names],
    "other": "what else is visible"}): every named string, EN and AR as the app resolves it, through the claim rows"""
    errs, warns = [], []
    strict = errs if release else warns
    if app_strings is None:
        strict.append("the app's strings.xml not found (merge feat/ui or set XR_UI_ROOT): the in-app text of the "
                      "captures is not checked")
    for s in screens:
        sid, t = s.get("id"), s.get("in_app_text")
        if not isinstance(t, dict) or not isinstance(t.get("strings"), list) or not isinstance(t.get("other"), str):
            errs.append(f"copy.json: {sid}: in_app_text must be {{\"strings\": [string names visible in the capture], "
                        f"\"other\": \"any other visible text\"}}")
            continue
        if not t["strings"] and not t["other"].strip():
            errs.append(f"copy.json: {sid}: in_app_text names no string and describes no other text")
        for name in t["strings"]:
            if not isinstance(name, str) or not re.fullmatch(r"[a-z][a-z0-9_]*", name):
                errs.append(f"copy.json: {sid}: in_app_text string {name!r} is not a string resource name")
                continue
            if app_strings is None:
                continue
            for lang in LANGS:
                text = app_strings[lang].get(name)
                if text is None:
                    errs.append(f"copy.json: {sid}: in_app_text string {name!r} is not in the app's strings.xml")
                    break
                for cid, why in claim_hits(text, lang):
                    errs.append(f"screens[{sid}].{lang}.in_app {name}: [{cid}] {why} in {text!r} (the capture shows "
                                f"this app string: change the capture, or the string on feat/ui)")
    return errs, warns


def check_copy(copy, release, keys, app_strings=None):
    """keys: the control keys of docs/qa/controls.json, or None when that file is not available. app_strings:
    {"en": {name: text}, "ar": {...}} of the app (default: upstream.app_strings(), None when not available)"""
    if app_strings is None:
        app_strings = upstream.app_strings()
    errs, warns = [], []
    strict = errs if release else warns
    screens = copy.get("screens", [])
    ids = [s.get("id") for s in screens]
    if len(screens) != 6:
        errs.append(f"copy.json: {len(screens)} screens, the plan asks for 6 (11.2)")
    if len(set(ids)) != len(ids):
        errs.append("copy.json: duplicate screen ids")
    if keys is None:
        strict.append("docs/qa/controls.json not found (merge feat/qa or set XR_CONTROLS): claim keys not checked")
    for s in screens:
        sid = s.get("id")
        if not re.fullmatch(r"\d\d-[a-z0-9-]+", sid or ""):
            errs.append(f"copy.json: bad screen id {sid!r}")
        if s.get("kind") not in KIND:
            errs.append(f"copy.json: {sid}: kind must be one of {sorted(KIND)}")
        if s.get("theme") not in ("light", "dark"):
            errs.append(f"copy.json: {sid}: theme must be light or dark")
        need = s.get("requires_controls") or []
        if not need:
            errs.append(f"copy.json: {sid}: requires_controls is empty (the control keys that prove this claim)")
        if keys is not None:
            for k in need:
                if k not in keys:
                    errs.append(f"copy.json: {sid}: requires_controls {k!r} is not a key of docs/qa/controls.json")
        parsed = outputs.parse_verified_by(s.get("verified_by"))
        if parsed is None:
            errs.append(f"copy.json: {sid}: verified_by {s.get('verified_by')!r} is not '<https://github.com/"
                        f"xrero01/xrero-office-android/actions/runs/N> key,key,...'")
        elif not parsed[0]:
            strict.append(f"claim not yet verified: {sid} needs {need} ({s.get('requires')})")
        else:
            cited = set(parsed[1])
            if keys is not None:
                for k in sorted(cited - keys):
                    errs.append(f"copy.json: {sid}: verified_by cites {k!r}, not a key of docs/qa/controls.json")
            missing = [k for k in need if k not in cited]
            if missing:
                errs.append(f"copy.json: {sid}: verified_by does not cover requires_controls {missing}")
    e, w = check_in_app_text(screens, release, app_strings)
    errs += e
    warns += w
    errs += accent_problems(copy)
    for where, lang, text in visible_strings(copy):
        if not text or not text.strip():
            errs.append(f"{where}: empty")
            continue
        key = where.rsplit(".", 1)[-1]
        if key in LIMITS and len(text) > LIMITS[key]:
            errs.append(f"{where}: {len(text)} characters (limit {LIMITS[key]})")
        for cid, why in word_hits(text, lang):
            errs.append(f"{where}: [{cid}] {why} in {text!r}")
    return errs, warns


# ---------------------------------------------------------------------------------------------------------------------
def stamp_pixels(path):
    """the number of PLACEHOLDER-stamp red pixels in the busier top corner of a composed screenshot"""
    best = 0
    with Image.open(path) as im:
        for box in stamp_regions(*im.size):
            r = np.asarray(im.crop(box).convert("RGB")).astype(np.int16)
            best = max(best, int((np.abs(r - np.array(STAMP_RGB, dtype=np.int16)).max(axis=2) <= 40).sum()))
    return best


def icon_parity(icon_path):
    """(mean, p99) |difference| between icon-512.png and the launcher icon layers cut to the same square of the
    artwork, or None when the layers are not available"""
    layers = upstream.launcher_layers()
    if not layers:
        return None
    bg, fg = (Image.open(p).convert("RGBA") for p in layers)
    launcher = Image.alpha_composite(bg, fg).convert("RGB")
    cx, cy, side = LAUNCHER_FRAME
    k = launcher.width / side
    x0, y0 = (side / 2 - cx - 0.5) * k, (side / 2 - cy - 0.5) * k   # make_icons samples pixel centres: +0.5
    n = round(1024 * k)
    a = np.asarray(launcher.resize((n, n), Image.LANCZOS, box=(x0, y0, x0 + 1024 * k, y0 + 1024 * k))).astype(float)
    b = np.asarray(Image.open(icon_path).convert("RGB").resize((n, n), Image.LANCZOS)).astype(float)
    d = np.abs(a - b)
    return float(d.mean()), float(np.percentile(d.max(axis=2), 99))


def load_facts(facts_dir, run_id):
    if not facts_dir or run_id is None:
        return None
    p = pathlib.Path(facts_dir) / f"{run_id}.json"
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else None


def iso_time(s):
    """an ISO 8601 time ('2026-12-06T09:00:00Z') as an aware UTC datetime, or None"""
    try:
        t = datetime.datetime.fromisoformat(str(s).replace("Z", "+00:00"))
    except ValueError:
        return None
    return t if t.tzinfo else t.replace(tzinfo=datetime.timezone.utc)


def check_provenance(out, man, raw_dir, facts_dir, today=None, release=False):
    """problems with the capture provenance of the screenshots (empty list = consistent with GitHub's record)"""
    prov = man.get("provenance")
    if prov is None or prov.get("placeholder"):
        return ["no capture provenance: the screenshots are not built from a CI capture job's raws "
                "(record_captures.py -> captures.json -> build.py --raw)"]
    probs = []
    cap_path = out / "captures.json"
    if not cap_path.exists():
        return [f"{cap_path.name} missing next to manifest.json"]
    if sha256(cap_path) != prov.get("captures_sha256"):
        probs.append("captures.json is not the one these graphics were built from (SHA-256 differs from manifest.json)")
    caps = json.loads(cap_path.read_text(encoding="utf-8"))
    if {k: v for k, v in caps.items() if k != "files"} != {k: v for k, v in prov.items() if k != "captures_sha256"}:
        probs.append("manifest.json provenance differs from captures.json")
    run_id, commit, workflow = caps.get("run_id"), caps.get("commit") or "", caps.get("workflow")
    if caps.get("schema") != CAPTURES_SCHEMA:
        probs.append(f"captures.json schema {caps.get('schema')!r}, expected {CAPTURES_SCHEMA!r}")
    if caps.get("ci") is not True:
        probs.append("captures were not recorded in GitHub Actions (ci != true)")
    if caps.get("repo") != REPO_SLUG:
        probs.append(f"captures come from {caps.get('repo')!r}, not {REPO_SLUG}")
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        probs.append(f"captures name no commit (got {commit!r})")
    m = RUN_URL.match(caps.get("run_url") or "")
    if not isinstance(run_id, int) or not m or int(m.group(1)) != run_id:
        probs.append(f"run_url {caps.get('run_url')!r} is not this repository's run {run_id}")
    if workflow not in CAPTURE_WORKFLOWS:
        probs.append(f"workflow {workflow!r} is not a capture workflow ({sorted(CAPTURE_WORKFLOWS)})")
    if caps.get("build_type") != "release":
        probs.append(f"build type {caps.get('build_type')!r}: plan M8 needs captures from the release-config build")
    if not isinstance(caps.get("version_code"), int) or caps["version_code"] <= 0:
        probs.append(f"version_code {caps.get('version_code')!r} is not a positive integer")
    captured = iso_time(caps.get("captured_at"))
    if captured is None:
        probs.append(f"captured_at {caps.get('captured_at')!r} is not an ISO time")
    recorded = {f["path"]: f["sha256"] for f in caps.get("files", [])}
    for e in man["files"]:
        if e["type"] in DEVICES:
            key = f"{e['type']}/{e['lang']}/{e['screen']}.png"
            if recorded.get(key) != e.get("raw_sha256"):
                probs.append(f"{e['path']}: composed from raw {str(e.get('raw_sha256'))[:12]}, the capture list has "
                             f"{(recorded.get(key) or 'nothing')[:12]} for {key}")
    if raw_dir:
        for key, h in recorded.items():
            p = pathlib.Path(raw_dir) / key
            if not p.exists() or sha256(p) != h:
                probs.append(f"{p}: missing or not the recorded capture")
    elif release:
        probs.append("--raw DIR is required in --release (the capture run's store-raw artifact): every raw must be "
                     "the one captures.json lists")
    facts = load_facts(facts_dir, run_id)
    if facts is None:
        probs.append(f"no GitHub record of capture run {run_id} (--run-facts DIR with {run_id}.json from "
                     f"`gh api repos/{REPO_SLUG}/actions/runs/{run_id}`)")
        return probs
    if facts.get("id") != run_id or (facts.get("repository") or {}).get("full_name") != REPO_SLUG:
        probs.append(f"GitHub run record {facts.get('id')} is not run {run_id} of {REPO_SLUG}")
    if facts.get("head_sha") != commit:
        probs.append(f"capture run {run_id} ran at {str(facts.get('head_sha'))[:12]}, captures.json says {commit[:12]}")
    if facts.get("path") != workflow:
        probs.append(f"capture run {run_id} is {facts.get('path')!r}, captures.json says {workflow!r}")
    if facts.get("conclusion") != "success":
        probs.append(f"capture run {run_id} concluded {facts.get('conclusion')!r}, not success")
    if facts.get("run_attempt") != caps.get("run_attempt"):
        probs.append(f"captures.json was recorded in attempt {caps.get('run_attempt')!r} of run {run_id}; GitHub's "
                     f"record is attempt {facts.get('run_attempt')!r} (re-run the whole capture workflow, not only "
                     f"its failed jobs)")
    # the capture time is self-reported by the runner: it must fall inside GitHub's own record of that run (attempt),
    # and the 7-day age is also counted from GitHub's run_started_at
    started, updated = iso_time(facts.get("run_started_at")), iso_time(facts.get("updated_at"))
    if started is None:
        probs.append(f"GitHub's record of capture run {run_id} has no run_started_at")
    else:
        if captured is not None and captured < started - CLOCK_SKEW:
            probs.append(f"captured_at {caps.get('captured_at')} is before capture run {run_id} started "
                         f"({facts.get('run_started_at')} in GitHub's record)")
        day = datetime.date.fromisoformat(today) if today else datetime.datetime.now(datetime.timezone.utc).date()
        age = (day - started.date()).days
        if age > MAX_AGE_DAYS or age < 0:
            probs.append(f"capture run {run_id} started on {started.date()} (GitHub's record), {age} days before "
                         f"{day}: plan M8 needs captures at most {MAX_AGE_DAYS} days old")
    if facts.get("status") == "completed":      # an unfinished run already fails on its conclusion above
        if updated is None:
            probs.append(f"GitHub's record of capture run {run_id} has no updated_at")
        elif captured is not None and captured > updated + CLOCK_SKEW:
            probs.append(f"captured_at {caps.get('captured_at')} is after capture run {run_id} ended "
                         f"({facts.get('updated_at')} in GitHub's record)")
    return probs


def claim_runs(copy):
    runs = set()
    for s in copy["screens"]:
        parsed = outputs.parse_verified_by(s.get("verified_by"))
        if parsed and parsed[0]:
            runs.add(int(RUN_URL.match(parsed[0]).group(1)))
    return sorted(runs)


def matrix_status(path):
    """{control or dynamic-group key: status} of a tools/qa/matrix_report.py JSON report, or None if unreadable"""
    try:
        rpt = json.loads(pathlib.Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    return {c.get("key"): c.get("status") for c in rpt.get("controls", []) + rpt.get("dynamic_groups", [])}


def check_claim_runs(copy, facts_dir, matrix=None):
    """--release: the claims are verified by one control-test run of this repository that succeeded, and its matrix
    report shows every requires_controls key PASS"""
    probs = []
    runs = claim_runs(copy)
    if len(runs) > 1:
        probs.append(f"verified_by cites {len(runs)} runs {runs}: one control-matrix run must verify every claim "
                     f"(its report is --matrix-report)")
    for run_id in runs:
        facts = load_facts(facts_dir, run_id)
        if facts is None:
            probs.append(f"no GitHub record of verified_by run {run_id} (--run-facts)")
            continue
        if facts.get("id") != run_id or (facts.get("repository") or {}).get("full_name") != REPO_SLUG:
            probs.append(f"verified_by run {run_id}: GitHub's record is run {facts.get('id')} of "
                         f"{(facts.get('repository') or {}).get('full_name')}, not of {REPO_SLUG}")
        if facts.get("path") not in CLAIM_WORKFLOWS:
            probs.append(f"verified_by run {run_id} is {facts.get('path')!r}, not a control-test workflow "
                         f"({sorted(CLAIM_WORKFLOWS)})")
        if facts.get("conclusion") != "success":
            probs.append(f"verified_by run {run_id} concluded {facts.get('conclusion')!r}, not success")
    if not matrix:
        probs.append("--matrix-report is required in --release: the control-matrix report (artifact "
                     "control-matrix-report) of the verified_by run, with every requires_controls key PASS")
        return probs
    status = matrix_status(matrix)
    if status is None:
        probs.append(f"--matrix-report {matrix}: not a readable matrix_report.py JSON report")
        return probs
    for s in copy["screens"]:
        bad = [f"{k} {status.get(k) or 'not in the report'}" for k in s.get("requires_controls") or []
               if status.get(k) != "PASS"]
        if bad:
            probs.append(f"{s['id']}: requires_controls not PASS in the matrix report: {', '.join(bad)}")
    return probs


def check_listing_images(out, copy, man, release, today, controls, matrix):
    """listing-images.json is derived again and must match; then check_listing.check_images (+ check_claims)"""
    errs, warns = [], []
    want = outputs.listing_images(copy, man)
    p = out / "listing-images.json"
    if not p.exists():
        return ["listing-images.json missing (run build.py)"], warns
    if json.loads(p.read_text(encoding="utf-8")) != want:
        errs.append("listing-images.json differs from what manifest.json + copy.json + captures.json give "
                    "(edited by hand, or copy.json changed: run build.py)")
    opts = types.SimpleNamespace(today=today, require_images=True, scan_ships=False, ocr_ships=False,
                                 require_claims=release, controls=controls,
                                 matrix_report=matrix if matrix and pathlib.Path(matrix).is_file() else None)
    rep = L.Report()
    L.check_images(rep, want, str(out), opts, list(outputs.LOCALE.values()))
    if release:
        L.check_claims(rep, want, opts)
    unproven = {i["path"] for i in want["images"] if i.get("build") in ("placeholder", "unrecorded")}
    deferred = 0
    for i in rep.items:
        path = i["where"].split(" ")[-1]
        if not release and i["id"] in ("L-IMG-BUILD", "L-IMG-AGE") and path in unproven:
            deferred += 1
            continue
        errs.append(f"check_listing [{i['id']}] {i['where']}: {i['msg']}")
    if deferred:
        warns.append(f"check_listing: {deferred} release-build / capture-date failures on placeholder or unrecorded "
                     f"screenshots (--release fails them)")
    return errs, warns


def check_images(out, copy, release, today=None, raw_dir=None, facts_dir=None, controls=None, matrix=None):
    errs, warns, rows = [], [], []
    strict = errs if release else warns
    out = pathlib.Path(out)
    if not out.exists():
        return [f"{out}: no such folder (run build.py)"], warns, rows
    man_path = out / "manifest.json"
    if not man_path.exists():
        return ["manifest.json missing (run build.py)"], warns, rows
    man = json.loads(man_path.read_text(encoding="utf-8"))
    if man.get("inputs_sha256") != outputs.inputs_digest():
        errs.append("outputs are stale: copy.json / scripts / fonts / icon changed since build.py ran")
    listed = set()
    for e in man.get("files", []):
        p = out / e["path"]
        listed.add(e["path"])
        if not p.exists():
            errs.append(f"manifest lists a missing file: {e['path']}")
        elif sha256(p) != e["sha256"]:
            errs.append(f"{e['path']}: SHA-256 differs from manifest.json (edited after the build?)")
    on_disk = {p.relative_to(out).as_posix() for p in out.rglob("*") if p.is_file() and p.suffix in (".png", ".jpg")
               and not p.name.startswith("preview-")}
    for extra in sorted(on_disk - listed):
        errs.append(f"{extra}: not in manifest.json")
    if errs:
        return errs, warns, rows

    # graphics-only image rules (the Play rules themselves run in check_listing.check_images below)
    for lang in LANGS:
        p = out / f"feature-graphic-{lang}.png"
        if p.stat().st_size > PLAY["feature"]["max_bytes"]:
            errs.append(f"{p.name}: {p.stat().st_size} bytes > 1 MB")
    icon = out / "icon-512.png"
    with Image.open(icon) as im:
        if im.mode != "RGBA" or im.getchannel("A").getextrema() != (255, 255):
            errs.append(f"{icon.name}: {im.mode}, not a fully opaque full square (Play applies its own mask)")
    par = icon_parity(icon)
    if par is None:
        strict.append("launcher icon layers not found (merge feat/ui or set XR_UI_ROOT): icon parity not checked")
    else:
        rows.append(("icon-512.png vs launcher layers", f"mean {par[0]:.2f}", f"p99 {par[1]:.0f}", ""))
        if par[0] > ICON_PARITY_MAX[0] or par[1] > ICON_PARITY_MAX[1]:
            errs.append(f"icon-512.png and the launcher icon (ic_launcher_* layers) show different artwork: mean "
                        f"{par[0]:.2f} / p99 {par[1]:.0f} > {ICON_PARITY_MAX} (rebuild one from the other's change)")
    ids = [s["id"] for s in copy["screens"]]
    entry = {e["path"]: e for e in man["files"]}
    flagged = stamped = 0
    for device in DEVICES:
        for lang in LANGS:
            d = out / "screens" / device / lang
            files = sorted(d.glob("*.png")) + sorted(d.glob("*.jpg"))
            names = [f.stem for f in files]
            if names != ids:
                errs.append(f"screens/{device}/{lang}: {names} != copy.json screens {ids}")
            for f in files:
                rel = f.relative_to(out).as_posix()
                with Image.open(f) as im:
                    w, h = im.size
                    ph = getattr(im, "text", {}).get(PLACEHOLDER_KEY) == "1"
                    source = getattr(im, "text", {}).get("Source")
                # compose_screens.py writes tEXt Source = '<screen id>.png sha256 <raw SHA-256>' into every screenshot
                e = entry.get(rel, {})
                want = f"{e.get('screen')}.png sha256 {e.get('raw_sha256')}"
                if source is None:
                    strict.append(f"{rel}: no Source record (tEXt) naming the raw it was composed from")
                elif source != want:
                    errs.append(f"{rel}: its Source record says {source!r}, manifest.json says it was composed from "
                                f"raw {str(e.get('raw_sha256'))[:12]}")
                st = stamp_pixels(f)
                flagged += ph
                stamped += st >= STAMP_MIN_PIXELS
                if st >= STAMP_MIN_PIXELS and not ph:
                    errs.append(f"{f.relative_to(out).as_posix()}: carries the red PLACEHOLDER stamp ({st} px) but no "
                                f"placeholder flag: its metadata was stripped; it is NOT a real screenshot")
                if (w, h) not in (CANVAS[(device, "portrait")], CANVAS[(device, "landscape")]):
                    errs.append(f"{f}: {w}x{h} is not the composer canvas for {device}")
                if f.stat().st_size > PLAY[device]["max_bytes"]:
                    errs.append(f"{f}: {f.stat().st_size} bytes > 8 MB")
                rows.append((f.relative_to(out).as_posix(), f"{w}x{h}", f.stat().st_size,
                             "PLACEHOLDER" if ph or st >= STAMP_MIN_PIXELS else ""))
    if flagged or stamped:
        strict.append(f"{max(flagged, stamped)} screenshots are built from PLACEHOLDER raws (not for upload)")
    e, w = check_listing_images(out, copy, man, release, today, controls, matrix)
    errs += e
    warns += w
    if not (flagged or stamped) or release:
        for p in check_provenance(out, man, raw_dir, facts_dir, today, release):
            strict.append(f"provenance: {p}")
    if release:
        for p in check_claim_runs(copy, facts_dir, matrix):
            errs.append(f"claims: {p}")
    return errs, warns, rows


def compare(out, fresh, tol_mean=1.0, tol_share=0.03):
    """the committed outputs must show the same pixels as a fresh render (mean |diff| <= tol_mean levels and at most
    tol_share of the pixels off by more than 8 levels), so nobody commits graphics that the scripts no longer make.
    The tolerance absorbs text anti-aliasing drift between Chrome builds (measured 5 Dec 2026: Windows Chrome vs the
    CI's Linux Chrome 158 = worst mean 0.68, worst share 2.2 %); the same runner image gives 0. The inputs digest in
    manifest.json is the primary staleness check."""
    errs = []
    out, fresh = pathlib.Path(out), pathlib.Path(fresh)
    m = json.loads((out / "manifest.json").read_text(encoding="utf-8"))
    worst = 0.0
    for e in m["files"]:
        a, b = out / e["path"], fresh / e["path"]
        if not b.exists():
            errs.append(f"{e['path']}: not in the fresh render")
            continue
        x, y = Image.open(a), Image.open(b)
        if x.size != y.size or x.mode != y.mode:
            errs.append(f"{e['path']}: {x.size} {x.mode} committed vs {y.size} {y.mode} fresh")
            continue
        d = np.abs(np.asarray(x, dtype=np.int16) - np.asarray(y, dtype=np.int16))
        mean, share = float(d.mean()), float((d.max(axis=-1) > 8).mean()) if d.ndim == 3 else float((d > 8).mean())
        worst = max(worst, mean)
        if mean > tol_mean or share > tol_share:
            errs.append(f"{e['path']}: differs from a fresh render (mean {mean:.2f} levels, {share:.2%} of pixels > 8)")
    print(f"compare: {len(m['files'])} committed graphics vs fresh render in {fresh}: worst mean diff {worst:.3f}")
    return errs


def run(out, copy, release=False, copy_only=False, today=None, raw_dir=None, facts_dir=None, controls=None,
        matrix=None):
    """the whole gate; returns (errors, warnings, rows)"""
    errs = self_test()
    e, warns = check_copy(copy, release, control_keys(controls))
    errs += e
    rows = []
    if not copy_only:
        e, w, rows = check_images(out, copy, release, today, raw_dir, facts_dir, controls, matrix)
        errs += e
        warns += w
    return errs, warns, rows


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--out", default=str(OUT_DEFAULT))
    ap.add_argument("--copy", default=None, help="another copy.json (gate self-tests)")
    ap.add_argument("--copy-only", action="store_true")
    ap.add_argument("--release", action="store_true", help="placeholders, unverified claims, unproven captures fail")
    ap.add_argument("--compare", metavar="FRESH_DIR", help="also require the same pixels as a fresh build.py output")
    ap.add_argument("--raw", default=None,
                    help="the raw captures (artifact store-raw): must match captures.json (required with --release)")
    ap.add_argument("--run-facts", default=None, help="folder of <run id>.json = gh api .../actions/runs/<id>")
    ap.add_argument("--controls", default=None, help="docs/qa/controls.json (default: repo, or XR_CONTROLS)")
    ap.add_argument("--matrix-report", default=None,
                    help="tools/qa/matrix_report.py JSON of the verified_by run (artifact control-matrix-report): "
                         "every requires_controls key must be PASS (required with --release)")
    ap.add_argument("--today", default=None, help="ISO date for the 7-day capture rule (default: today, UTC)")
    ap.add_argument("--list-runs", action="store_true", help="print the run ids --run-facts must cover, then exit")
    a = ap.parse_args()
    if a.copy:
        common.set_copy(a.copy)
    copy = load_copy()
    out = pathlib.Path(a.out)
    if a.list_runs:
        runs = set(claim_runs(copy))
        cap = out / "captures.json"
        if cap.exists():
            rid = json.loads(cap.read_text(encoding="utf-8")).get("run_id")
            if isinstance(rid, int):
                runs.add(rid)
        print("\n".join(str(r) for r in sorted(runs)))
        return
    today = a.today or datetime.datetime.now(datetime.timezone.utc).date().isoformat()
    controls = a.controls or upstream.controls_path()
    errs, warns, rows = run(out, copy, a.release, a.copy_only, today, a.raw, a.run_facts, controls, a.matrix_report)
    print(f"words: {len(visible_strings(copy))} strings checked (EN + AR, folded; rules: {upstream.release_tools_dir()} "
          f"+ graphics rows), {sum(len(v) for v in PROBES_HIT.values())} bad probes caught")
    if not a.copy_only:
        for r in rows:
            print(f"  {r[0]:<52} {r[1]:>10} {r[2]:>9}  {r[3]}")
        print(f"images: {out}: {sum(1 for r in rows if r[0].startswith('screens/'))} screenshots + 2 feature graphics + icon")
        if a.compare and (out / "manifest.json").exists():
            errs += compare(out, a.compare)
    for w in warns:
        print("WARN ", w)
    for e in errs:
        print("FAIL ", e)
    print("RESULT:", "FAIL" if errs else ("PASS (release)" if a.release else "PASS"))
    sys.exit(1 if errs else 0)


if __name__ == "__main__":
    main()
