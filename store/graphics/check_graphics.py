"""check_graphics.py - gate for the Google Play store graphics of Xrero Office for Android.

1. Words (copy.json, every string that is drawn into a graphic), English and Arabic:
   - banned claims (owner rules + ANDROID-PLAN-2026-12-05 sections 11.1 / 11.2): open source / AGPL (owner decision
     D), offline, "no account", PDF to spreadsheet, OCR, print / PDF export, price and promotion ("free", "no ads"),
     superlatives, AI / cloud / co-authoring, other product and platform names, calls to action, font names;
   - Arabic is matched FOLDED (fold() / fold_rx() are copies of v20/office-pages-2009/golive-21.0/tools/
     check_pages.py round 11: no diacritics, tatweel, hamza forms, ta marbuta, invisible format characters), so
     «مفتوحُ المصدرِ», «مفتـوح المصدر» or «بدون الإنترنت» cannot slip through;
   - Arabic typography: Western digits only, tanween before the alif («أولًا», not «أولاً»), no «و» glued to a Latin
     word, the brand spelled «إكسريرو أوفيس» (no Latin "Xrero" in Arabic text);
   - a self-test runs first: known-bad probes must hit and known-good phrases must not.
2. Images (an output folder of build.py):
   - feature graphic: 1024 x 500, PNG or JPEG, no alpha channel, <= 1 MB, EN + AR;
   - hi-res icon: 512 x 512, 32-bit PNG, fully opaque full square, <= 1 MB;
   - screenshots per device and language: one per copy.json screen, PNG / JPEG without alpha, exactly 9:16 or 16:9,
     <= 8 MB, sides within Play's limits (phone and 7" tablet 320-3840, 10" tablet 1080-7680; phone >= 1080 for
     promotion);
   - manifest.json matches the files (SHA-256) and the current inputs (copy.json, scripts, fonts, icon source):
     stale outputs fail.
   - placeholders (tEXt xrero-placeholder=1) are reported; --release fails on any placeholder and on any screen whose
     claim is not yet verified (copy.json screens[].verified_by empty).

Usage:
    python check_graphics.py                       words + store/graphics/out
    python check_graphics.py --copy-only           words only
    python check_graphics.py --out DIR [--release]
    python check_graphics.py --out out --compare FRESH_DIR    committed outputs = a fresh render (CI)
Exit code 1 on any error.
"""
import argparse, json, pathlib, re, sys, unicodedata

from PIL import Image

from common import (HERE, OUT_DEFAULT, PLAY, DEVICES, LANGS, KIND, PLACEHOLDER_KEY, load_copy, sha256)

sys.stdout.reconfigure(encoding="utf-8")

# ---------------------------------------------------------------------------------------------------------------------
# fold() / fold_rx(): copied from check_pages.py (round 11) so Arabic variants match one folded pattern.
_FOLD_LETTERS = str.maketrans({
    'ٱ': 'ا', 'ٲ': 'ا', 'ٳ': 'ا', 'ٵ': 'ا',
    'ى': 'ي', 'ی': 'ي',
    'ة': 'ه', 'ە': 'ه', 'ہ': 'ه', 'ھ': 'ه',
    'ک': 'ك', 'ڪ': 'ك', 'گ': 'ك',
    'پ': 'ب', 'ڤ': 'ف', 'چ': 'ج', 'ژ': 'ز',
})
_FOLD_DROP = frozenset((0x0640, 0x0674))   # tatweel, high hamza


def _fold_chars(s):
    s = unicodedata.normalize('NFKD', s)
    s = ''.join(c for c in s if ord(c) not in _FOLD_DROP and unicodedata.category(c)[0] != 'M'
                and unicodedata.category(c) != 'Cf')
    return s.translate(_FOLD_LETTERS)


def fold(s):
    s = ''.join('-' if c == '−' or unicodedata.category(c) in ('Pd', 'Pc') else c for c in _fold_chars(s))
    return re.sub(r' ?-[ -]*', '-', re.sub(r'\s+', ' ', s))


def fold_rx(rx):
    return _fold_chars(rx).replace(' ', '[ -]?')


# ---------------------------------------------------------------------------------------------------------------------
# Banned claims. ANY runs on English AND Arabic strings (Arabic copy carries Latin terms too); AR only on Arabic.
# All rows run on folded text with folded patterns.
D_ANY = r'(?i)AGPL|Affero|\bL?GPL(?:v?\d|\b)|open[\s-]?source|source[\s-]code|free software|/office/source'
# owner decision D, Arabic part: the same list as check_pages.py D_AR
D_AR = r'مفتوح المصدر|مفتوحة المصدر|المصدر المفتوح|مصدر مفتوح|الشيفرة المصدرية|الكود المصدري|شيفرة المصدر|الشفرة المصدرية|شفرة المصدر|كود مصدري|التعليمات البرمجية المصدر|البرمجيات الحرة|برمجيات حرة|شيفرة مصدرية|شفرة مصدرية|مصادر مفتوحة|المصادر المفتوحة|مفتوحة المصادر|مفتوح المصادر|البرمجيات الحرّة|برمجيات حرّة|للمصدر المفتوح|للمصادر المفتوحة|للكود المصدري|للبرمجيات الحرة|للبرمجيات الحرّة|مصدره مفتوح|مصدرها مفتوح|شيفرته المصدرية|شيفرتها المصدرية|شفرته المصدرية|شفرتها المصدرية|كوده المصدري|كودها المصدري|البرامج الحرة|برامج حرة|البرامج الحرّة|برامج حرّة|كود المصدر|أكواد مصدرية|الأكواد المصدرية|شيفرات المصدر|الشيفرات المصدرية|شفرات المصدر|الشفرات المصدرية|أوبن سورس|اوبن سورس|سورس كود|\b[وفبلك]?[جغ]نو\b|(?i:\bGNU\b)|AGPL'

BAN_ANY = [
    (D_ANY, 'owner decision D: no open-source / AGPL wording'),
    (r'(?i)off-?line|without (an )?internet|no internet|no connection|no network', 'no offline claims'),
    (r'(?i)no account|without (an )?account|account (is )?(not required|not needed|optional)|no sign-?(in|up)|'
     r'no log-?in|no registration|without sign', 'a Xrero account is required (iOS 21.0.1 parity)'),
    (r'(?i)PDF\s*(to|→|->|into)\s*(an? )?(editable )?(Excel|spreadsheets?|sheets?|\.?xlsx)|'
     r'convert\w* (a )?PDFs? (in)?to (an? )?(Excel|spreadsheet)', 'no PDF to spreadsheet'),
    (r'(?i)\bOCR\b|text recognition|optical character|recogni[sz]e text|scan(ned)? to text', 'no OCR in the Android app'),
    (r'(?i)\bprint(s|ing|ed)?\b|export(s|ing)? (to |as )?PDF|save (it |them )?as (a )?PDF|PDF export',
     'Print and PDF export are not offered (plan 9.5 E)'),
    (r'(?i)\bfree\b|no ads|ad-free|without ads|\bads?\b|\bsale\b|discount|\boffer\b|\$|\bAED\b|price',
     'no price / promotional wording in store graphics'),
    (r"(?i)\b(best|fastest|#\s?1|number one|perfect(ly)?|leading|ultimate|top-rated|award\w*|editors'? choice)\b|#1",
     'no ranking or superlatives'),
    (r'(?i)\bAI\b|artificial intelligence|co-?author|collaborat|real-time|cloud|\bsync', 'no AI / co-authoring / cloud'),
    (r'(?i)Microsoft|\bExcel\b|PowerPoint|Office 365|LibreOffice|OnlyOffice|\bWPS\b|Google (Docs|Sheets|Slides|Drive)|'
     r'Keynote|iWork', 'no other product names (extensions only)'),
    (r'\bWord\b|\bDocs\b|\bSheets\b|\bSlides\b', 'no product words (capitalised Word / Docs / Sheets / Slides)'),
    (r'(?i)iPhone|iPad|\biOS\b|macOS|\bMac\b|Windows|Apple|App Store|Google Play|Play Store',
     'no other platforms or store programmes'),
    (r'(?i)download now|install now|get it now|try it now|tap here|click here', 'no calls to action'),
    (r'(?i)every (format|file)|all (formats|file types|your files)|any (file|format|PDF)', 'no unlimited format claims'),
    (r'(?i)\b(Cairo|Tajawal|Amiri|Noto)\b', 'font names are not promised in graphics'),
]
BAN_AR = [
    (D_AR, 'owner decision D: no open-source / AGPL wording'),
    (r'دون (ال)?إنترنت|بدون (ال)?إنترنت|بلا (ال)?إنترنت|دون اتصال|بدون اتصال|بلا اتصال|غير متصل|أوف ?لاين|'
     r'دون شبكة|بدون شبكة', 'no offline claims'),
    (r'بدون حساب|بلا حساب|دون حساب|(لا|ولا) (يحتاج|يتطلب|تحتاج|تتطلب) (إلى )?حساب|دون تسجيل|بدون تسجيل|بلا تسجيل',
     'a Xrero account is required'),
    (r'(PDF|ملفات PDF|ملف PDF)\s*(إلى|←|->)\s*(Excel|جدول|جداول|إكسل)|تحويل (ملفات |ملف )?PDF (إلى|ل) ?(جدول|جداول|إكسل)',
     'no PDF to spreadsheet'),
    (r'التعرف الضوئي|التعرف على (النصوص|النص|الحروف)|استخراج (النص|النصوص)|تمييز (النص|النصوص|الحروف)', 'no OCR'),
    (r'طباعة|اطبع|تصدير (إلى |ك|بصيغة )?PDF|حفظ (ك|بصيغة )PDF', 'no print / PDF export'),
    (r'مجاني|مجانا|بالمجان|إعلان|خصم|عرض خاص|\bدرهم|\bسعر|أسعار', 'no price / promotional wording'),
    (r'الأفضل|الأسرع|الأقوى|رقم ?1|الأول عالميا|الأول في|مثالي|جائزة', 'no superlatives'),
    (r'الذكاء الاصطناعي|مزامنة|التحرير المشترك|تعاون|السحابة|سحابي', 'no AI / sync / cloud'),
    (r'ويندوز|مايكروسوفت|آيفون|ايفون|آيباد|ايباد|\bماك\b|\bآبل\b|\bأبل\b|\bوورد\b|إكسل|اكسل|باوربوينت|بوربوينت|أوفيس ?365|'
     r'جوجل|غوغل|قوقل|ليبر ?أوفيس|أونلي ?أوفيس|متجر بلاي|آب ستور', 'no other product / platform names'),
    (r'حمل الآن|نزل الآن|ثبت الآن|جربه الآن|اضغط هنا', 'no calls to action'),
    (r'كل الصيغ|جميع الصيغ|أي ملف|جميع ملفاتك|كل ملفاتك', 'no unlimited format claims'),
    (r'القاهرة|تجوّل|أميري|نوتو', 'font names are not promised in graphics'),
]
# typography rules on the raw (unfolded) Arabic text
TYPO_AR = [
    (r'[٠-٩۰-۹]', 'Western digits only (ar-AE-u-nu-latn)'),
    (r'اً', 'tanween goes on the letter before the alif («أولًا», not «أولاً»)'),
    (r'(?:^|[\s(«])و\s?[A-Za-z.]', 'no «و» directly before a Latin word («وملفات PDF», not «وPDF»)'),
    (r'(?i)xrero', 'the brand is «إكسريرو أوفيس» in Arabic text'),
    (r'اكسريروا|إكسريروا', 'old brand spelling'),
    (r'  |^\s|\s$', 'double or edge spaces'),
]
TYPO_EN = [
    (r'\b(?!Xrero\b)[Xx][Rr][Ee][Rr][Oo]', 'brand casing is "Xrero"'),
    (r'  |^\s|\s$', 'double or edge spaces'),
    (r'[\u0600-\u06FF]', 'Arabic letters in an English string'),
]

PROBES_HIT = {
    "en": ["Works offline", "Free and open source", "Open-Source", "AGPLv3", "No account needed", "PDF to Excel",
           "Convert PDFs to spreadsheets", "Arabic OCR", "Print your files", "Export to PDF", "The best office app",
           "#1 editor", "AI writing", "Microsoft Word files", "Google Sheets", "Download now", "100% free",
           "Edit Word documents", "Works on iPhone", "Cairo font"],
    "ar": ["يعمل دون إنترنت", "بدون الإنترنت", "مجاني ومفتوح المصدر", "مفتوحُ المصدرِ", "مفتـوح المصدر",
           "مفتوح\u200cالمصدر", "بلا حساب", "تحويل PDF إلى جداول", "التعرّف الضوئي على الحروف", "اطبع مستنداتك",
           "الأفضل للمستندات", "ملفات مايكروسوفت وورد", "بلا إعلانات", "حمّل الآن", "٣ قوالب", "عاماً", "وPDF",
           "Xrero أوفيس", "اوبن سورس", "مزامنة سحابية"],
}
PROBES_OK = {
    "en": ["Edit cells, formulas and sheets in .xlsx files", "Edit slides, then present", "word count",
           "excellent layout", "Your Xrero account is only your name and email", "Fill in PDF forms and sign"],
    "ar": ["المنطقة الحرة", "قابلة للتعديل", "مصمَّم للعربية أولًا", "جداول بمعادلات حقيقية", "مقابل", "أماكن",
           "حسابك في إكسريرو هو اسمك وبريدك الإلكتروني فقط", "مستندات وجداول وعروض تقديمية وملفات PDF"],
}


def word_hits(text, lang):
    """list of (rule, why, matched text) for one visible string"""
    hits = []
    f = fold(text)
    rows = BAN_ANY + (BAN_AR if lang == "ar" else [])
    for pat, why in rows:
        m = re.search(fold_rx(pat), f)
        if m:
            hits.append(("banned", why, m.group(0)))
    for pat, why in (TYPO_AR if lang == "ar" else TYPO_EN):
        m = re.search(pat, text)
        if m:
            hits.append(("typography", why, m.group(0)))
    if lang == "ar":
        n_fold = len(re.findall("اكسريرو", f))
        if n_fold != text.count("إكسريرو"):
            hits.append(("typography", "brand spelled «إكسريرو» with hamza", text))
        if len(re.findall("اكسريرو[ -]?اوفيس", f)) != text.count("إكسريرو أوفيس"):
            hits.append(("typography", "brand spelled «إكسريرو أوفيس»", text))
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
        for i, ch in enumerate(fg["chips"]):
            out.append((f"feature_graphic.{lang}.chips[{i}]", "en", ch))   # file extensions: Latin by design
    for k, v in copy["illustration"]["ar"].items():
        out.append((f"illustration.ar.{k}", "ar", v))
    for s in copy["screens"]:
        for lang in LANGS:
            for k in ("eyebrow", "headline", "subline"):
                out.append((f"screens[{s['id']}].{lang}.{k}", lang, s[lang][k]))
    return out


LIMITS = {"headline": 48, "subline": 90, "eyebrow": 24, "brand": 24}


def check_copy(copy, release):
    errs, warns = [], []
    screens = copy.get("screens", [])
    ids = [s.get("id") for s in screens]
    if len(screens) != 6:
        errs.append(f"copy.json: {len(screens)} screens, the plan asks for 6 (11.2)")
    if len(set(ids)) != len(ids):
        errs.append("copy.json: duplicate screen ids")
    for s in screens:
        if not re.fullmatch(r"\d\d-[a-z0-9-]+", s.get("id", "")):
            errs.append(f"copy.json: bad screen id {s.get('id')!r}")
        if s.get("kind") not in KIND:
            errs.append(f"copy.json: {s.get('id')}: kind must be one of {sorted(KIND)}")
        if s.get("theme") not in ("light", "dark"):
            errs.append(f"copy.json: {s.get('id')}: theme must be light or dark")
        if not s.get("verified_by"):
            (errs if release else warns).append(f"claim not yet verified: {s['id']} needs {s.get('requires')}")
    for where, lang, text in visible_strings(copy):
        if not text or not text.strip():
            errs.append(f"{where}: empty")
            continue
        key = where.rsplit(".", 1)[-1]
        if key in LIMITS and len(text) > LIMITS[key]:
            errs.append(f"{where}: {len(text)} characters (limit {LIMITS[key]})")
        for kind, why, hit in word_hits(text, lang):
            errs.append(f"{where}: {kind}: {why}: {hit!r} in {text!r}")
    return errs, warns


# ---------------------------------------------------------------------------------------------------------------------
def has_alpha(im):
    return im.mode in ("RGBA", "LA", "PA") or (im.mode == "P" and "transparency" in im.info) or "transparency" in im.info


def image_facts(p):
    im = Image.open(p)
    return im, im.format, im.size, p.stat().st_size


def check_feature(p, errs):
    if not p.exists():
        errs.append(f"missing {p.name}")
        return
    im, fmt, (w, h), n = image_facts(p)
    rule = PLAY["feature"]
    if (w, h) != rule["size"]:
        errs.append(f"{p.name}: {w}x{h}, Play needs 1024x500")
    if fmt not in ("PNG", "JPEG"):
        errs.append(f"{p.name}: format {fmt}, Play needs PNG or JPEG")
    if has_alpha(im) or im.mode != "RGB":
        errs.append(f"{p.name}: mode {im.mode}{' with transparency' if 'transparency' in im.info else ''}, "
                    f"Play needs 24-bit without alpha")
    if n > rule["max_bytes"]:
        errs.append(f"{p.name}: {n} bytes > 1 MB")


def check_icon(p, errs):
    if not p.exists():
        errs.append(f"missing {p.name}")
        return
    im, fmt, (w, h), n = image_facts(p)
    if (w, h) != PLAY["icon"]["size"]:
        errs.append(f"{p.name}: {w}x{h}, Play needs 512x512")
    if fmt != "PNG" or im.mode != "RGBA":
        errs.append(f"{p.name}: {fmt} {im.mode}, Play needs a 32-bit PNG")
    elif im.getchannel("A").getextrema() != (255, 255):
        errs.append(f"{p.name}: not fully opaque; the Play icon is a full square (Play applies its own mask)")
    if n > PLAY["icon"]["max_bytes"]:
        errs.append(f"{p.name}: {n} bytes > 1 MB")


def check_screen(p, device, errs):
    im, fmt, (w, h), n = image_facts(p)
    rule = PLAY[device]
    lo, hi = min(w, h), max(w, h)
    if fmt not in ("PNG", "JPEG"):
        errs.append(f"{p}: format {fmt}")
    if has_alpha(im) or im.mode != "RGB":
        errs.append(f"{p}: mode {im.mode}, Play screenshots are 24-bit without alpha")
    if lo < rule["min_side"] or hi > rule["max_side"]:
        errs.append(f"{p}: {w}x{h} outside {rule['min_side']}-{rule['max_side']} px")
    if hi > 2 * lo:
        errs.append(f"{p}: {w}x{h} longer side more than twice the shorter")
    if not (w * 16 == h * 9 or w * 9 == h * 16):
        errs.append(f"{p}: {w}x{h} is not exactly 9:16 or 16:9")
    if device == "phone" and lo < rule["promo_min_side"]:
        errs.append(f"{p}: {w}x{h} below 1080 px (not eligible for promotion)")
    if n > rule["max_bytes"]:
        errs.append(f"{p}: {n} bytes > 8 MB")
    return im.text.get(PLACEHOLDER_KEY) == "1" if hasattr(im, "text") else False


def inputs_digest():
    """SHA-256 over everything the outputs are made from (text files with LF line ends, so a Windows checkout with
    CRLF gives the same digest as CI)"""
    import hashlib
    h = hashlib.sha256()
    files = sorted([HERE / "copy.json", *HERE.glob("*.py"), *(HERE / "fonts").glob("*"), *(HERE / "src").glob("*")])
    for f in files:
        if f.name == "check_graphics.py":
            continue                       # the gate itself does not change any pixel
        b = f.read_bytes()
        if f.suffix in (".py", ".json", ".txt", ".md"):
            b = b.replace(b"\r\n", b"\n")
        h.update(f.relative_to(HERE).as_posix().encode() + b"\0" + b + b"\0")
    return h.hexdigest()


def check_images(out, copy, release):
    errs, warns, rows = [], [], []
    out = pathlib.Path(out)
    if not out.exists():
        return [f"{out}: no such folder (run build.py)"], warns, rows
    for lang in LANGS:
        check_feature(out / f"feature-graphic-{lang}.png", errs)
    check_icon(out / "icon-512.png", errs)
    ids = [s["id"] for s in copy["screens"]]
    n_ph = 0
    for device in DEVICES:
        for lang in LANGS:
            d = out / "screens" / device / lang
            files = sorted(d.glob("*.png")) + sorted(d.glob("*.jpg"))
            names = [f.stem for f in files]
            if names != ids:
                errs.append(f"screens/{device}/{lang}: {names} != copy.json screens {ids}")
            for f in files:
                ph = check_screen(f, device, errs)
                n_ph += ph
                w, h = Image.open(f).size
                rows.append((f.relative_to(out).as_posix(), f"{w}x{h}", f.stat().st_size, "PLACEHOLDER" if ph else ""))
    if n_ph:
        (errs if release else warns).append(f"{n_ph} screenshots are built from PLACEHOLDER raws (not for upload)")
    man = out / "manifest.json"
    if not man.exists():
        errs.append("manifest.json missing (run build.py)")
    else:
        m = json.loads(man.read_text(encoding="utf-8"))
        if m.get("inputs_sha256") != inputs_digest():
            errs.append("outputs are stale: copy.json / scripts / fonts / icon changed since build.py ran")
        listed = set()
        for e in m.get("files", []):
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
    return errs, warns, rows


def compare(out, fresh, tol_mean=1.0, tol_share=0.03):
    """the committed outputs must show the same pixels as a fresh render (mean |diff| <= tol_mean levels and at most
    tol_share of the pixels off by more than 8 levels), so nobody commits graphics that the scripts no longer make.
    The tolerance absorbs text anti-aliasing drift between Chrome builds (measured 5 Dec 2026: Windows Chrome vs the
    CI's Linux Chrome 158 = worst mean 0.68, worst share 2.2 %); the same runner image gives 0. The inputs digest in
    manifest.json is the primary staleness check."""
    import numpy as np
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


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--out", default=str(OUT_DEFAULT))
    ap.add_argument("--copy-only", action="store_true")
    ap.add_argument("--release", action="store_true", help="also fail on placeholders and unverified claims")
    ap.add_argument("--compare", metavar="FRESH_DIR", help="also require the same pixels as a fresh build.py output")
    a = ap.parse_args()
    copy = load_copy()
    errs = self_test()
    e, warns = check_copy(copy, a.release)
    errs += e
    print(f"words: {len(visible_strings(copy))} strings checked (EN + AR, folded), "
          f"{sum(len(v) for v in PROBES_HIT.values())} bad probes caught" if not errs else "words: FAIL")
    if not a.copy_only:
        e, w, rows = check_images(a.out, copy, a.release)
        errs += e
        warns += w
        for r in rows:
            print(f"  {r[0]:<52} {r[1]:>10} {r[2]:>9} B  {r[3]}")
        print(f"images: {a.out}: {len(rows)} screenshots + 2 feature graphics + icon")
        if a.compare and (pathlib.Path(a.out) / "manifest.json").exists():
            errs += compare(a.out, a.compare)
    for w in warns:
        print("WARN ", w)
    for e in errs:
        print("FAIL ", e)
    print("RESULT:", "FAIL" if errs else ("PASS (release)" if a.release else "PASS"))
    sys.exit(1 if errs else 0)


if __name__ == "__main__":
    main()
