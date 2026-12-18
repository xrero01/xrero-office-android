"""Self-tests of the store-shots capture helpers (no emulator): the raw collector and the committed demo documents.

Run: python -m unittest discover -s store/shots/tests -v   (store-shots.yml runs it before any emulator starts)
"""
import pathlib, re, sys, tempfile, unittest, zipfile

HERE = pathlib.Path(__file__).resolve().parent
SHOTS = HERE.parent
ROOT = SHOTS.parents[1]
sys.path.insert(0, str(SHOTS))
sys.path.insert(0, str(ROOT / "store" / "graphics"))

from PIL import Image, PngImagePlugin  # noqa: E402

import collect_raws  # noqa: E402
import make_samples  # noqa: E402
from common import DEVICES, LANGS, PLACEHOLDER_KEY, load_copy  # noqa: E402

SCREENS = [s["id"] for s in load_copy()["screens"]]
SIZES = {"phone": (1080, 2400), "tablet7": (1200, 1920), "tablet10": (2560, 1600)}


def png(path, size, placeholder=False):
    path.parent.mkdir(parents=True, exist_ok=True)
    info = PngImagePlugin.PngInfo()
    if placeholder:
        info.add_text(PLACEHOLDER_KEY, "1")
    Image.new("RGB", size, (30, 120, 140)).save(path, pnginfo=info)


def jobs_tree(root, skip=(), placeholder=(), resize=()):
    """the three device artifacts as the record job downloads them: <root>/store-shots-<device>/<device>/raw/..."""
    for device in DEVICES:
        for lang in LANGS:
            for sid in SCREENS:
                key = f"{device}/{lang}/{sid}"
                if key in skip:
                    continue
                size = SIZES[device] if key not in resize else (100, 100)
                png(root / f"store-shots-{device}" / device / "raw" / lang / f"{sid}.png", size, key in placeholder)


class CollectRaws(unittest.TestCase):
    def test_complete_set_is_collected(self):
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            jobs_tree(t / "jobs")
            problems, sizes = collect_raws.collect(t / "jobs", t / "raw")
            self.assertEqual(problems, [])
            self.assertEqual(len(list((t / "raw").glob("*/*/*.png"))), len(DEVICES) * len(LANGS) * len(SCREENS))
            self.assertEqual(sizes, SIZES)
            self.assertTrue((t / "raw" / "tablet7" / "ar" / "06-dark-home.png").is_file())

    def test_missing_placeholder_and_mixed_sizes_fail(self):
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            jobs_tree(t / "jobs", skip={"phone/ar/04-pdf-forms"}, placeholder={"tablet10/en/01-arabic-document"},
                      resize={"tablet7/en/05-templates"})
            problems, _ = collect_raws.collect(t / "jobs", t / "raw")
            text = "\n".join(problems)
            self.assertIn("phone/ar/04-pdf-forms.png: missing", text)
            self.assertIn("tablet10/en/01-arabic-document.png: a PLACEHOLDER", text)
            self.assertIn("tablet7: raws of different sizes", text)

    def test_a_missing_device_job_fails(self):
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            jobs_tree(t / "jobs")
            import shutil
            shutil.rmtree(t / "jobs" / "store-shots-tablet10")
            problems, _ = collect_raws.collect(t / "jobs", t / "raw")
            self.assertIn("tablet10: no raw folder", "\n".join(problems))

    def test_not_a_png_fails(self):
        with tempfile.TemporaryDirectory() as t:
            t = pathlib.Path(t)
            jobs_tree(t / "jobs")
            (t / "jobs" / "store-shots-phone" / "phone" / "raw" / "en" / "02-spreadsheet.png").write_bytes(b"GIF89a....")
            problems, _ = collect_raws.collect(t / "jobs", t / "raw")
            self.assertIn("phone/en/02-spreadsheet.png: not a PNG", "\n".join(problems))


def xml(path, member):
    with zipfile.ZipFile(path) as z:
        return z.read(member).decode("utf-8")


class Samples(unittest.TestCase):
    """the committed demo documents are the ones make_samples.py describes (each screen opens one of them)"""
    S = SHOTS / "samples"

    def test_every_sample_is_there(self):
        want = {"letter_ar.docx"} | {f"{k}_{l}.{e}" for l in LANGS
                                     for k, e in (("sales", "xlsx"), ("deck", "pptx"), ("form", "pdf"), ("report", "docx"))}
        self.assertEqual({p.name for p in self.S.iterdir()}, want)

    def test_arabic_letter_is_right_to_left(self):
        doc = xml(self.S / "letter_ar.docx", "word/document.xml")
        self.assertIn("<w:bidi/>", doc)
        self.assertIn("وتفضلوا بقبول فائق الاحترام", doc)
        self.assertNotRegex(doc, "[٠-٩]")              # Western digits only
        # every bidi paragraph starts at the right: jc "left" (logical start), never "right" (= the left edge)
        paras = re.findall(r"<w:p>.*?</w:p>|<w:p .*?</w:p>", doc, re.S)
        bidi = [q for q in paras if "<w:bidi/>" in q]
        self.assertGreaterEqual(len(bidi), 10)
        for q in bidi:
            self.assertNotIn('w:val="right"', re.search(r"<w:pPr>.*?</w:pPr>", q, re.S).group(0))

    def test_sales_sheet_has_sum_formulas(self):
        for lang in LANGS:
            sheet = xml(self.S / f"sales_{lang}.xlsx", "xl/worksheets/sheet1.xml")
            self.assertIn("<f>SUM(B4:D4)</f>", sheet)        # each month's total
            for col in "BCD":                                   # the branch totals the capture selects (B10:D10)
                self.assertIn(f"<f>SUM({col}4:{col}9)</f>", sheet)
            self.assertEqual('rightToLeft="1"' in sheet, lang == "ar", lang)

    def test_arabic_form_fields_start_right(self):
        import pymupdf
        with pymupdf.open(self.S / "form_ar.pdf") as doc:
            q = {w.field_name: doc.xref_get_key(w.xref, "Q")[1] for w in doc[0].widgets()}
        self.assertEqual(q["name"], "2")
        self.assertEqual(q["service"], "2")
        with pymupdf.open(self.S / "form_en.pdf") as doc:
            self.assertTrue(all(doc.xref_get_key(w.xref, "Q")[1] in ("null", "0") for w in doc[0].widgets()))

    def test_deck_has_slides(self):
        for lang in LANGS:
            with zipfile.ZipFile(self.S / f"deck_{lang}.pptx") as z:
                self.assertEqual(len([n for n in z.namelist() if re.fullmatch(r"ppt/slides/slide\d+\.xml", n)]), 3)

    def test_form_fields_match_the_capture(self):
        import pymupdf
        for lang in LANGS:
            page = pymupdf.open(self.S / f"form_{lang}.pdf")[0]
            names = sorted(w.field_name for w in page.widgets())
            self.assertEqual(names, sorted(make_samples.FIELD_RECTS))
            self.assertTrue(all(not w.field_value for w in page.widgets()), "fields are typed in the app, not prefilled")
        # the capture taps the signature box centre (StoreShotsTest.signature): 180 / 415.28, 610 in page points
        x0, y0, x1, y1 = make_samples.SIGN_BOX
        self.assertEqual(((x0 + x1) / 2, (y0 + y1) / 2), (180, 610))
        mx0, _, mx1, _ = make_samples.mirror(make_samples.SIGN_BOX, True)
        self.assertAlmostEqual((mx0 + mx1) / 2, 415.28, places=2)

    def test_capture_test_names_the_samples_and_screens(self):
        kt = (ROOT / "app/src/androidTest/java/com/xrero/office/store/StoreShotsTest.kt").read_text(encoding="utf-8")
        for sid in SCREENS:
            self.assertIn(f'"{sid}"', kt)
        for name in ("letter_ar.docx", "sales_$lang.xlsx", "deck_$lang.pptx", "form_$lang.pdf"):
            self.assertIn(name, kt)
        sh = (ROOT / "scripts/store/capture.sh").read_text(encoding="utf-8")
        self.assertIn("IDS=\"" + " ".join(SCREENS) + "\"", sh)


if __name__ == "__main__":
    unittest.main()
