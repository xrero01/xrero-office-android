"""Self-tests of the store-graphics gate (check_graphics.py), without Chrome.

Each test builds an output folder the way build.py does (build.finish() writes manifest.json + listing-images.json)
from small synthetic images, then runs the gate. The committed placeholder screenshots in store/graphics/out are
used where a real render matters (the red PLACEHOLDER stamp). Needs XR_RELEASE_TOOLS / XR_CONTROLS / XR_UI_ROOT like
the gate itself (store-graphics.yml sets them while feat/qa and feat/ui are separate branches).

    python -m unittest discover -s store/graphics/tests -v
"""
import datetime, hashlib, io, json, os, pathlib, shutil, struct, sys, tempfile, unittest, zipfile, zlib

HERE = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))

from PIL import Image, ImageDraw, PngImagePlugin  # noqa: E402

import build, build_icon, common, fetch_release_inputs, outputs, record_captures, upstream  # noqa: E402
import check_graphics as G  # noqa: E402

REPO = "xrero01/xrero-office-android"
COMMIT = "0123456789abcdef0123456789abcdef01234567"
CAPTURE_RUN, CLAIM_RUN = 47600000001, 47600000002
CAPTURED, TODAY = "2026-12-06", "2026-12-08"
RAW_SIZE = {"phone": (1080, 2400), "tablet7": (1200, 1920), "tablet10": (2560, 1600)}
CONTROLS = upstream.controls_path()
ENV = {"GITHUB_ACTIONS": "true", "GITHUB_REPOSITORY": REPO, "GITHUB_SHA": COMMIT, "GITHUB_RUN_ID": str(CAPTURE_RUN),
       "GITHUB_RUN_ATTEMPT": "1", "GITHUB_SERVER_URL": "https://github.com", "GITHUB_JOB": "capture",
       "GITHUB_WORKFLOW_REF": f"{REPO}/.github/workflows/store-shots.yml@refs/heads/main"}


def facts(run_id, sha=COMMIT, path=".github/workflows/store-shots.yml", conclusion="success", repo=REPO,
          started=CAPTURED + "T08:50:00Z", updated=CAPTURED + "T09:30:00Z", attempt=1, status="completed"):
    """the fields of GitHub's run record (gh api repos/<repo>/actions/runs/<id>) that the gate reads"""
    return {"id": run_id, "head_sha": sha, "path": path, "conclusion": conclusion, "repository": {"full_name": repo},
            "run_started_at": started, "updated_at": updated, "run_attempt": attempt, "status": status}


def shift(iso, minutes):
    t = datetime.datetime.fromisoformat(iso.replace("Z", "+00:00")) + datetime.timedelta(minutes=minutes)
    return t.strftime("%Y-%m-%dT%H:%M:%SZ")


def with_text(png, text):
    """PNG bytes with tEXt chunks added after IHDR (what compose_screens.py's render writes: Source, placeholder)"""
    chunks = b""
    for k, v in text.items():
        d = k.encode("latin-1") + b"\0" + v.encode("latin-1")
        chunks += struct.pack(">I", len(d)) + b"tEXt" + d + struct.pack(">I", zlib.crc32(b"tEXt" + d) & 0xFFFFFFFF)
    return png[:33] + chunks + png[33:]


_PNG = {}


def synthetic(dst, size, bg, box, fill, text=None):
    """a flat PNG (encoded once per look, then copied), optionally with tEXt chunks"""
    key = (size, bg, box, fill)
    if key not in _PNG:
        im = Image.new("RGB", size, bg)
        ImageDraw.Draw(im).rectangle(box, fill=fill)
        b = io.BytesIO()
        im.save(b, "PNG")
        _PNG[key] = b.getvalue()
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(with_text(_PNG[key], text) if text else _PNG[key])


class Fixture:
    """an output folder + raw folder + run facts + matrix report + a copy.json whose claims are verified"""

    _icon = None

    def __init__(self, root, verified=True, captures=True, placeholder_from=None):
        self.root = pathlib.Path(root)
        self.out, self.raw, self.facts = self.root / "out", self.root / "raw", self.root / "facts"
        self.matrix = self.root / "matrix-report.json"
        for d in (self.out, self.raw, self.facts):
            d.mkdir(parents=True)
        self.copy = json.loads((HERE / "copy.json").read_text(encoding="utf-8"))
        for s in self.copy["screens"]:
            s["verified_by"] = (f"https://github.com/{REPO}/actions/runs/{CLAIM_RUN} " + ",".join(s["requires_controls"])
                                if verified else "")
        self.write_copy()
        self.captures = captures
        self.placeholder_from = placeholder_from

    def write_copy(self):
        p = self.root / "copy.json"
        p.write_text(json.dumps(self.copy, ensure_ascii=False, indent=1), encoding="utf-8")
        common.set_copy(p)

    def build(self, capture_env=ENV, build_type="release", captured_at=CAPTURED):
        """captured_at: a date (the capture is recorded at 09:00 UTC that day and GitHub's record of the run says it
        ran 08:50-09:30), or None to keep the recorder's own clock (the real-Actions test)"""
        if Fixture._icon is None:
            Fixture._icon = build_icon.clean_artwork().resize((512, 512), Image.LANCZOS).convert("RGBA")
        common.save_png(Fixture._icon, self.out / "icon-512.png")
        for lang in common.LANGS:
            Image.new("RGB", (1024, 500), "#1F7A8C").save(self.out / f"feature-graphic-{lang}.png")
        entries = []
        for device in common.DEVICES:
            for lang in common.LANGS:
                for s in self.copy["screens"]:
                    raw = self.raw / device / lang / f"{s['id']}.png"
                    rw, rh = RAW_SIZE[device]
                    # a "capture" (no placeholder flag); each screen id gets its own picture so the hashes differ
                    synthetic(raw, (rw, rh), "#F6FAFB", (40, 200 + 10 * int(s["id"][:2]), rw - 40, rh // 2),
                              common.KIND[s["kind"]])
                    orient = "landscape" if rw > rh else "portrait"
                    W, H = common.CANVAS[(device, orient)]
                    dst = self.out / "screens" / device / lang / f"{s['id']}.png"
                    if self.placeholder_from:                    # a real composed placeholder, metadata stripped
                        dst.parent.mkdir(parents=True, exist_ok=True)
                        with Image.open(self.placeholder_from / "screens" / device / lang / f"{s['id']}.png") as im:
                            im.convert("RGB").save(dst)
                    else:                                       # what compose_screens.py writes into each PNG
                        synthetic(dst, (W, H), "#E6F0F2", (W // 6, H // 3, W - W // 6, H - 60), "#0C1416",
                                  {common.PLACEHOLDER_KEY: "0", "Source": f"{raw.name} sha256 {common.sha256(raw)}"})
                    entries.append({"path": dst.relative_to(self.out).as_posix(), "type": device, "lang": lang,
                                    "screen": s["id"], "size": [W, H], "orientation": orient, "placeholder": False,
                                    "raw_sha256": common.sha256(raw), "lines": {}})
        prov = None
        if self.captures:
            caps = record_captures.record(self.raw, build_type, 2100001, "21.0", env=capture_env)
            if captured_at is not None:
                caps["captured_at"] = captured_at + "T09:00:00Z"
                (self.raw / "captures.json").write_text(json.dumps(caps, indent=1), encoding="utf-8")
            prov = build.capture_provenance(self.raw, entries, self.out)
        build.finish(self.out, entries, prov)
        at = (captured_at or CAPTURED) + "T09:00:00Z"
        self.write_facts(facts(CAPTURE_RUN, started=shift(at, -10), updated=shift(at, 30)))
        self.write_facts(facts(CLAIM_RUN, sha="f" * 40, path=".github/workflows/qa-gates-selftest.yml"))
        keys = sorted({k for s in self.copy["screens"] for k in s["requires_controls"]})
        self.matrix.write_text(json.dumps({"controls": [{"key": k, "status": "PASS"} for k in keys]}), encoding="utf-8")
        return self

    def write_facts(self, fx):
        (self.facts / f"{fx['id']}.json").write_text(json.dumps(fx), encoding="utf-8")

    def gate(self, release=True, today=TODAY, raw=True, facts_dir=True, matrix=True):
        errs, warns, _ = G.run(self.out, common.load_copy(), release=release, today=today,
                               raw_dir=self.raw if raw else None, facts_dir=self.facts if facts_dir else None,
                               controls=CONTROLS, matrix=str(self.matrix) if matrix else None)
        return errs, warns


class GateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix="xr-gfx-test-"))

    def tearDown(self):
        common.set_copy(HERE / "copy.json")
        shutil.rmtree(self.tmp, ignore_errors=True)

    def assertFailsWith(self, errs, *needles):
        text = "\n".join(errs)
        for n in needles:
            self.assertIn(n, text, f"expected a failure mentioning {n!r}; got:\n{text}")

    # ---------------------------------------------------------------- words (findings 1, 3, 4)
    def test_words_self_test(self):
        self.assertEqual(G.self_test(), [])

    def test_rules_come_from_tools_release(self):
        self.assertEqual(pathlib.Path(G.L.__file__).resolve().parent, upstream.release_tools_dir().resolve())
        self.assertIs(G.fold, G.TF.fold)
        for name in ("D_ANY", "D_AR", "BAN_ANY", "BAN_AR", "_FOLD_LETTERS"):
            self.assertFalse(hasattr(G, name), f"check_graphics still carries its own {name}")

    def test_offline_phrasings_the_old_lists_missed(self):
        for lang, p in [("ar", "بدون حاجة للإنترنت"), ("ar", "دون الحاجة إلى الإنترنت"), ("ar", "بلا حاجة إلى اتصال"),
                        ("en", "No Wi-Fi needed"), ("en", "Works without WiFi")]:
            self.assertTrue([h for h in G.word_hits(p, lang) if "OFFLINE" in h[0]], p)

    def test_current_copy_passes(self):
        errs, _ = G.check_copy(common.load_copy(), False, G.control_keys(CONTROLS))
        self.assertEqual(errs, [])

    def test_screen_06_agrees_with_data_safety(self):
        """plan 11.3 declares name, email AND user IDs. Neither the caption nor the in-app text the capture shows may
        say the account is only name + email (round 1 fixed the caption; round 2: the capture showed the account
        sheet, whose line xr_acct_footer says exactly that, so 06 is now the dark-theme Home)"""
        s = next(s for s in common.load_copy()["screens"] if s["id"].startswith("06-"))
        self.assertEqual(s["theme"], "dark")
        self.assertNotIn("account", s["capture"].split("(")[0].lower(), "06 must not capture the account sheet")
        self.assertNotIn("xr_acct_footer", s["in_app_text"]["strings"])
        self.assertTrue(set(s["requires_controls"]) <= {"home.recent_row", "home.search"})
        for lang in common.LANGS:
            for k in ("headline", "subline"):
                self.assertEqual([h for h in G.word_hits(s[lang][k], lang) if h[0] == "G-DATASAFETY"], [])
        strings = upstream.app_strings()
        if strings is None:
            self.skipTest("app strings.xml not available (XR_UI_ROOT)")
        for name in s["in_app_text"]["strings"]:
            for lang in common.LANGS:
                self.assertEqual(G.claim_hits(strings[lang][name], lang), [], f"{name} [{lang}]")
        self.assertIn(strings["en"]["xr_recent_place_device"], ("On this device",))

    def test_in_app_text_is_checked(self):
        """the gate resolves the strings a capture shows and runs the claim rows on them: listing the account sheet's
        footer (the screen 06 of round 1) fails on G-DATASAFETY in EN and AR"""
        strings = upstream.app_strings()
        if strings is None:
            self.skipTest("app strings.xml not available (XR_UI_ROOT)")
        copy = json.loads(common.COPY.read_text(encoding="utf-8"))
        s06 = next(s for s in copy["screens"] if s["id"].startswith("06-"))
        s06["in_app_text"]["strings"].append("xr_acct_footer")
        # the round-1 footer text (88b8ab2); the app has since reworded it (it now names the password hash), so the
        # test pins the text that must fail instead of reading today's strings.xml for this one name
        old = {"en": "Your documents stay on this device. The account is only your name and email on xrero.com.",
               "ar": "مستنداتك تبقى على هذا الجهاز. الحساب هو اسمك وبريدك الإلكتروني فقط على xrero.com."}
        pinned = {lang: dict(strings[lang], xr_acct_footer=old[lang]) for lang in common.LANGS}
        errs, _ = G.check_copy(copy, False, G.control_keys(CONTROLS), pinned)
        self.assertFailsWith(errs, ".en.in_app xr_acct_footer: [G-DATASAFETY]", ".ar.in_app xr_acct_footer: [G-DATASAFETY]")
        s06["in_app_text"]["strings"][-1] = "xr_no_such_string"
        del copy["screens"][0]["in_app_text"]
        errs, _ = G.check_copy(copy, False, G.control_keys(CONTROLS))
        self.assertFailsWith(errs, "'xr_no_such_string' is not in the app's strings.xml",
                             "01-arabic-document: in_app_text must be")
        self.assertEqual(upstream._unescape(r'"It\'s \u2068a\u2069\n"'), "It's \u2068a\u2069\n")

    def test_live_account_footer_passes(self):
        """the positive case next to the pinned one above: today's xr_acct_footer, as the app's strings.xml has it
        (EN and AR), goes through check_in_app_text with no claim-row hit (it names the password hash and points to
        the Privacy Policy instead of saying the account is only name + email)"""
        strings = upstream.app_strings()
        if strings is None:
            self.skipTest("app strings.xml not available (XR_UI_ROOT)")
        screen = {"id": "xx-account", "in_app_text": {"strings": ["xr_acct_footer"], "other": ""}}
        errs, warns = G.check_in_app_text([screen], True, strings)
        self.assertEqual((errs, warns), ([], []))
        for lang in common.LANGS:
            self.assertEqual(G.claim_hits(strings[lang]["xr_acct_footer"], lang), [], lang)

    def test_caption_wording(self):
        c = {s["id"]: s for s in common.load_copy()["screens"]}
        self.assertNotIn("real", c["02-spreadsheet"]["en"]["headline"].lower())
        self.assertNotIn("حقيقية", c["02-spreadsheet"]["ar"]["headline"])
        self.assertTrue(c["05-templates"]["en"]["subline"].startswith("5 templates"))
        self.assertTrue(c["05-templates"]["ar"]["subline"].startswith("5 قوالب"))

    def test_weak_line_end(self):
        broken = {"headline": ["اكتب بالعربية من", "اليمين إلى اليسار"]}          # the 5 Dec render
        fixed = {"headline": ["اكتب بالعربية", "من\u00a0اليمين إلى اليسار"]}
        self.assertEqual(common.weak_line_ends(broken, "ar"), [("headline", 1, "من")])
        self.assertEqual(common.weak_line_ends(fixed, "ar"), [])
        self.assertEqual(common.weak_line_ends({"h": ["Write in Arabic, right to", "left"]}, "en"), [("h", 1, "to")])
        # the CI render of 82fee72 (run 47573232003): tablet10 EN broke "Start from a | ready template"
        self.assertEqual(common.weak_line_ends({"headline": ["Start from a", "ready template"]}, "en"),
                         [("headline", 1, "a")])
        # ... and the phone EN subline broke "Signing up asks only for your | name, email and a password"
        self.assertEqual(common.weak_line_ends({"subline": ["Signing up asks only for your", "name, email"]}, "en"),
                         [("subline", 1, "your")])
        # a no-break space must not hide a dangling word: the last word of the group counts
        self.assertEqual(common.weak_line_ends({"h": ["Start\u00a0from", "a ready template"]}, "en"), [("h", 1, "from")])
        ar = common.load_copy()["screens"][0]["ar"]["headline"]
        self.assertIn("من\u00a0اليمين", ar)

    def test_nbsp_only_between_words(self):
        self.assertTrue(G.word_hits("من\u00a0 اليمين", "ar"))
        self.assertFalse(G.word_hits("من\u00a0اليمين", "ar"))

    # ---------------------------------------------------------------- provenance (finding 2)
    def test_release_passes_with_proven_captures(self):
        f = Fixture(self.tmp).build()
        errs, _ = f.gate()
        self.assertEqual(errs, [])

    def test_release_rejects_unrecorded_screens_and_free_text_verified_by(self):
        # what the 5 Dec gate accepted: real-looking screens with no capture record, verified_by = any text
        f = Fixture(self.tmp, captures=False)
        for s in f.copy["screens"]:
            s["verified_by"] = "checked by hand"
        f.write_copy()
        f.build()
        errs, _ = f.gate()
        self.assertFailsWith(errs, "no capture provenance", "is not '<https://github.com/", "L-IMG-BUILD")

    def test_release_rejects_each_provenance_gap(self):
        cases = {
            "debug build": (dict(build_type="debug"), "build type 'debug'"),
            "not CI": (dict(capture_env={**ENV, "GITHUB_ACTIONS": ""}), "ci != true"),
            "other repo": (dict(capture_env={**ENV, "GITHUB_REPOSITORY": "someone/fork"}), "not xrero01"),
            "other workflow": (dict(capture_env={**ENV, "GITHUB_WORKFLOW_REF":
                                                 f"{REPO}/.github/workflows/store-graphics.yml@refs/heads/x"}),
                               "is not a capture workflow"),
            "too old": (dict(captured_at="2026-11-29"), "L-IMG-AGE"),
            "too old (GitHub)": (dict(captured_at="2026-11-29"), "started on 2026-11-29 (GitHub's record), 9 days"),
        }
        for name, (kw, needle) in cases.items():
            with self.subTest(name):
                f = Fixture(self.tmp / name.replace(" ", "-")).build(**kw)
                errs, _ = f.gate()
                self.assertFailsWith(errs, needle)

    def test_release_rejects_github_record_mismatch(self):
        for name, fx, needle in [("other commit", facts(CAPTURE_RUN, sha="e" * 40), "ran at eeeeeeeeeeee"),
                                 ("failed run", facts(CAPTURE_RUN, conclusion="failure"), "concluded 'failure'"),
                                 ("other file", facts(CAPTURE_RUN, path=".github/workflows/ui.yml"), "captures.json says")]:
            with self.subTest(name):
                f = Fixture(self.tmp / name.replace(" ", "-")).build()
                (f.facts / f"{CAPTURE_RUN}.json").write_text(json.dumps(fx), encoding="utf-8")
                self.assertFailsWith(f.gate()[0], needle)
        f = Fixture(self.tmp / "no-facts").build()
        self.assertFailsWith(f.gate(facts_dir=False)[0], "no GitHub record of capture run")

    def test_release_capture_time_comes_from_githubs_record(self):
        """round-2 probe (a): captured_at is self-reported; a fresh captured_at on an old run must fail, and the 7-day
        age is counted from GitHub's run_started_at"""
        f = Fixture(self.tmp / "old-run").build(captured_at="2026-12-07")
        f.write_facts(facts(CAPTURE_RUN, started="2026-09-08T10:00:00Z", updated="2026-09-08T10:40:00Z"))
        self.assertFailsWith(f.gate(today="2026-12-08")[0],
                             "captured_at 2026-12-07T09:00:00Z is after capture run 47600000001 ended",
                             "started on 2026-09-08 (GitHub's record), 91 days before 2026-12-08")
        f = Fixture(self.tmp / "before-start").build(captured_at="2026-12-07")
        f.write_facts(facts(CAPTURE_RUN, started="2026-12-07T09:30:00Z", updated="2026-12-07T10:00:00Z"))
        self.assertFailsWith(f.gate(today="2026-12-08")[0], "is before capture run 47600000001 started")
        f = Fixture(self.tmp / "attempt").build()
        f.write_facts(facts(CAPTURE_RUN, started=CAPTURED + "T08:50:00Z", attempt=2))
        self.assertFailsWith(f.gate()[0], "recorded in attempt 1 of run 47600000001; GitHub's record is attempt 2")
        f = Fixture(self.tmp / "skew").build()                       # within the 2-minute clock skew: passes
        f.write_facts(facts(CAPTURE_RUN, started=CAPTURED + "T09:01:30Z", updated=CAPTURED + "T08:59:00Z"))
        self.assertEqual(f.gate()[0], [])

    def test_release_rejects_composed_screens_not_from_their_raw(self):
        """round-2 probe (b): the Source record compose_screens.py writes into each screenshot must name the raw that
        manifest.json says it was composed from; --release needs the raws themselves (--raw)"""
        f = Fixture(self.tmp / "src").build()
        p = f.out / "screens" / "phone" / "en" / "02-spreadsheet.png"
        other = common.sha256(f.raw / "phone" / "en" / "03-presentation.png")
        synthetic(p, (1080, 1920), "#E6F0F2", (1, 2, 3, 4), "#0C1416",
                  {common.PLACEHOLDER_KEY: "0", "Source": f"03-presentation.png sha256 {other}"})
        build.finish(f.out, json.loads((f.out / "manifest.json").read_text(encoding="utf-8"))["files"][3:],
                     json.loads((f.out / "manifest.json").read_text(encoding="utf-8"))["provenance"])
        self.assertFailsWith(f.gate()[0], "screens/phone/en/02-spreadsheet.png: its Source record says "
                                          "'03-presentation.png sha256 " + other)
        self.assertFailsWith(f.gate(release=False)[0], "02-spreadsheet.png: its Source record says")
        f = Fixture(self.tmp / "nosrc").build()
        p = f.out / "screens" / "tablet7" / "ar" / "05-templates.png"
        synthetic(p, (1440, 2560), "#E6F0F2", (1, 2, 3, 4), "#0C1416")
        man = json.loads((f.out / "manifest.json").read_text(encoding="utf-8"))
        build.finish(f.out, man["files"][3:], man["provenance"])
        self.assertFailsWith(f.gate()[0], "screens/tablet7/ar/05-templates.png: no Source record")
        self.assertFailsWith(f.gate(raw=False)[0], "--raw DIR is required in --release")

    def test_release_claims_need_a_control_test_run_and_pass(self):
        """round-2 probe (c): a verified_by run must be a control-test workflow run, every verified_by cites one run,
        and the matrix report (required) shows every requires_controls key PASS"""
        f = Fixture(self.tmp / "wf").build()
        f.write_facts(facts(CLAIM_RUN, sha="f" * 40, path=".github/workflows/store-graphics.yml"))
        self.assertFailsWith(f.gate()[0], f"verified_by run {CLAIM_RUN} is '.github/workflows/store-graphics.yml', "
                                          "not a control-test workflow")
        f = Fixture(self.tmp / "nomatrix").build()
        self.assertFailsWith(f.gate(matrix=False)[0], "--matrix-report is required in --release")
        f = Fixture(self.tmp / "untested").build()
        rpt = json.loads(f.matrix.read_text(encoding="utf-8"))
        for c in rpt["controls"]:
            if c["key"] == "home.search":
                c["status"] = "UNTESTED"
        rpt["controls"] = [c for c in rpt["controls"] if c["key"] != "sheet_bar.sum"]
        f.matrix.write_text(json.dumps(rpt), encoding="utf-8")
        self.assertFailsWith(f.gate()[0], "06-dark-home: requires_controls not PASS in the matrix report: "
                                          "home.search UNTESTED",
                             "02-spreadsheet: requires_controls not PASS in the matrix report: "
                             "sheet_bar.sum not in the report")
        f = Fixture(self.tmp / "tworuns")
        f.copy["screens"][0]["verified_by"] = f.copy["screens"][0]["verified_by"].replace(str(CLAIM_RUN), "47600000003")
        f.write_copy()
        f.build()
        f.write_facts(facts(47600000003, sha="f" * 40, path=".github/workflows/ui.yml"))
        self.assertFailsWith(f.gate()[0], "verified_by cites 2 runs")

    def test_fetch_checks_githubs_artifact_digest(self):
        """fetch_release_inputs.py (the release job's only source of inputs): the artifact zip must hash to the
        digest GitHub recorded for that run's artifact; captures.json must name that run and artifact; no '..'"""
        F = fetch_release_inputs
        f = Fixture(self.tmp / "fx").build()
        copy_path = self.tmp / "fx" / "copy.json"

        def zipped(files):
            b = io.BytesIO()
            with zipfile.ZipFile(b, "w") as z:
                for name, data in files.items():
                    z.writestr(name, data)
            return b.getvalue()
        raw_zip = zipped({p.relative_to(f.raw).as_posix(): p.read_bytes() for p in f.raw.rglob("*") if p.is_file()})
        mat_zip = zipped({"matrix-report.json": f.matrix.read_bytes(), "matrix-report.md": b"# report"})
        arts = {CAPTURE_RUN: [("store-raw", 11, raw_zip)], CLAIM_RUN: [("control-matrix-report", 12, mat_zip)]}

        calls = []

        def art_record(rid, n, i, z):
            return {"id": i, "name": n, "expired": False, "workflow_run": {"id": rid},
                    "digest": "sha256:" + hashlib.sha256(z).hexdigest(), "size_in_bytes": len(z)}

        def api(path, binary=False, tamper=None, listed=True):
            calls.append(path)
            parts = path.split("?")[0].split("/")
            if parts[-1] == "zip":
                aid = int(parts[-2])
                data = next(z for v in arts.values() for _, i, z in v if i == aid)
                return data + b"x" if tamper == aid else data
            if parts[-1] == "artifacts":                              # GET .../runs/<id>/artifacts
                rid = int(parts[-2])
                return {"artifacts": [art_record(rid, n, i, z) for n, i, z in arts[rid]] if listed else []}
            if parts[-2] == "artifacts":                              # GET .../actions/artifacts/<id>
                aid = int(parts[-1])
                return next(art_record(rid, n, i, z) for rid, v in arts.items() for n, i, z in v if i == aid)
            rid = int(parts[-1])
            return facts(rid) if rid == CAPTURE_RUN else facts(rid, path=".github/workflows/qa-gates-selftest.yml")

        dest = self.tmp / "fetched"
        rec = F.fetch(CAPTURE_RUN, dest, copy_path, api=api)
        self.assertEqual([(r["name"], r["run_id"]) for r in rec], [("store-raw", CAPTURE_RUN),
                                                                  ("control-matrix-report", CLAIM_RUN)])
        self.assertEqual(json.loads((dest / "matrix-report.json").read_text(encoding="utf-8")),
                         json.loads(f.matrix.read_text(encoding="utf-8")))
        self.assertEqual(sorted((dest / "facts").iterdir()), sorted(dest / "facts" / f"{r}.json"
                                                                    for r in (CAPTURE_RUN, CLAIM_RUN)))
        self.assertEqual(common.sha256(dest / "raw" / "captures.json"), common.sha256(f.raw / "captures.json"))
        # the fetched inputs pass the gate exactly like the originals
        errs, _, _ = G.run(f.out, common.load_copy(), release=True, today=TODAY, raw_dir=dest / "raw",
                           facts_dir=dest / "facts", controls=CONTROLS, matrix=str(dest / "matrix-report.json"))
        self.assertEqual(errs, [])
        with self.assertRaises(SystemExit) as cm:                     # a zip that is not the recorded artifact
            F.fetch(CAPTURE_RUN, self.tmp / "t1", copy_path, api=lambda p, binary=False: api(p, binary, tamper=11))
        self.assertIn("GitHub's digest is sha256:", str(cm.exception))
        arts[CAPTURE_RUN].append(("store-raw", 13, raw_zip))          # two artifacts with that name
        calls.clear()
        with self.assertRaises(SystemExit) as cm:
            F.fetch(CAPTURE_RUN, self.tmp / "t2", copy_path, api=api, wait=0)
        self.assertIn("has 2 artifacts named 'store-raw'", str(cm.exception))
        self.assertEqual(sum(c.endswith("/artifacts?per_page=100") for c in calls), 1)   # no retry: it is there
        arts[CAPTURE_RUN].pop()
        # the run's listing does not show the artifact yet (CI run 47582432635, 2 s after the upload): the listing
        # is retried, then fails; read by id (the rehearsal) it is fetched with the same run, name and digest checks
        unlisted = lambda p, binary=False: api(p, binary, listed=False)  # noqa: E731
        calls.clear()
        with self.assertRaises(SystemExit) as cm:
            F.fetch(CAPTURE_RUN, self.tmp / "t5", copy_path, api=unlisted, wait=0)
        self.assertIn(f"run {CAPTURE_RUN} has 0 artifacts named 'store-raw'", str(cm.exception))
        self.assertEqual(sum(c.endswith("/artifacts?per_page=100") for c in calls), 3)
        rec = F.fetch(CAPTURE_RUN, self.tmp / "t6", copy_path, api=unlisted, raw_artifact_id=11,
                      matrix_artifact_id=12)
        self.assertEqual([(r["name"], r["id"], r["run_id"]) for r in rec],
                         [("store-raw", 11, CAPTURE_RUN), ("control-matrix-report", 12, CLAIM_RUN)])
        self.assertEqual(common.sha256(self.tmp / "t6" / "raw" / "captures.json"),
                         common.sha256(f.raw / "captures.json"))
        with self.assertRaises(SystemExit) as cm:                     # an id that is another artifact
            F.fetch(CAPTURE_RUN, self.tmp / "t7", copy_path, api=unlisted, raw_artifact_id=12)
        self.assertIn("artifact 12 is 'control-matrix-report'", str(cm.exception))
        arts[47600000008] = [("store-raw", 14, raw_zip)]              # an id of another run's store-raw
        with self.assertRaises(SystemExit) as cm:
            F.fetch(CAPTURE_RUN, self.tmp / "t8", copy_path, api=unlisted, raw_artifact_id=14)
        self.assertIn(f"belongs to run 47600000008, not {CAPTURE_RUN}", str(cm.exception))
        with self.assertRaises(SystemExit) as cm:                     # by id, the zip is still digest-checked
            F.fetch(CAPTURE_RUN, self.tmp / "t9", copy_path, raw_artifact_id=11,
                    api=lambda p, binary=False: api(p, binary, tamper=11, listed=False))
        self.assertIn("GitHub's digest is sha256:", str(cm.exception))
        del arts[47600000008]
        caps = json.loads((f.raw / "captures.json").read_text(encoding="utf-8"))
        caps["run_id"] = 47600000009                                  # captures of another run in this artifact
        arts[CAPTURE_RUN] = [("store-raw", 11, zipped({"captures.json": json.dumps(caps).encode()}))]
        with self.assertRaises(SystemExit) as cm:
            F.fetch(CAPTURE_RUN, self.tmp / "t3", copy_path, api=api)
        self.assertIn("says run 47600000009", str(cm.exception))
        with self.assertRaises(SystemExit):
            F.safe_extract(zipped({"../evil.txt": b"x"}), self.tmp / "t4")
        self.assertEqual(F.pick_artifact({"artifacts": [{"name": "store-raw", "id": 1, "workflow_run": {"id": 5},
                                                         "digest": None}]}, 5, "store-raw")[1],
                         ["artifact 'store-raw' of run 5 has no sha256 digest in GitHub's record (None)"])

    def test_fetch_by_id_waits_for_a_just_uploaded_artifact(self):
        """CI run 47597897782: GET .../actions/artifacts/<id> answered 'Not Found (HTTP 404)' seconds after the upload
        of that very artifact, and the rehearsal failed. A 404 by id is read again (tries x wait); any other error, or
        a 404 that lasts, still stops the fetch."""
        F = fetch_release_inputs
        f = Fixture(self.tmp / "fx").build()
        copy_path = self.tmp / "fx" / "copy.json"

        def zipped(files):
            b = io.BytesIO()
            with zipfile.ZipFile(b, "w") as z:
                for name, data in files.items():
                    z.writestr(name, data)
            return b.getvalue()
        raw_zip = zipped({p.relative_to(f.raw).as_posix(): p.read_bytes() for p in f.raw.rglob("*") if p.is_file()})
        mat_zip = zipped({"matrix-report.json": f.matrix.read_bytes()})
        arts = {11: (CAPTURE_RUN, "store-raw", raw_zip), 12: (CLAIM_RUN, "control-matrix-report", mat_zip)}
        misses = {"left": 0}
        calls = []

        def api(path, binary=False):
            calls.append(path)
            parts = path.split("?")[0].split("/")
            if parts[-1] == "zip":
                return arts[int(parts[-2])][2]
            if parts[-2] == "artifacts":                              # GET .../actions/artifacts/<id>
                if misses["left"] > 0:
                    misses["left"] -= 1
                    raise SystemExit(f"gh api {path}: gh: Not Found (HTTP 404)")
                rid, n, z = arts[int(parts[-1])]
                return {"id": int(parts[-1]), "name": n, "expired": False, "workflow_run": {"id": rid},
                        "digest": "sha256:" + hashlib.sha256(z).hexdigest(), "size_in_bytes": len(z)}
            rid = int(parts[-1])
            return facts(rid) if rid == CAPTURE_RUN else facts(rid, path=".github/workflows/qa-gates-selftest.yml")

        misses["left"] = 2                                            # two 404s, then GitHub has it
        rec = F.fetch(CAPTURE_RUN, self.tmp / "t1", copy_path, api=api, raw_artifact_id=11, matrix_artifact_id=12,
                      wait=0)
        self.assertEqual([(r["name"], r["id"]) for r in rec], [("store-raw", 11), ("control-matrix-report", 12)])
        self.assertEqual(sum(c.endswith("/actions/artifacts/11") for c in calls), 3)
        misses["left"] = 99                                           # still missing after every try: stop
        calls.clear()
        with self.assertRaises(SystemExit) as cm:
            F.fetch(CAPTURE_RUN, self.tmp / "t2", copy_path, api=api, raw_artifact_id=11, matrix_artifact_id=12,
                    tries=3, wait=0)
        self.assertIn("HTTP 404", str(cm.exception))
        self.assertEqual(sum(c.endswith("/actions/artifacts/11") for c in calls), 3)
        misses["left"] = 0

        def denied(path, binary=False):                               # not a 404: no retry
            if path.split("/")[-2] == "artifacts" and "?" not in path:
                calls.append(path)
                raise SystemExit(f"gh api {path}: gh: Resource not accessible by integration (HTTP 403)")
            return api(path, binary)
        calls.clear()
        with self.assertRaises(SystemExit) as cm:
            F.fetch(CAPTURE_RUN, self.tmp / "t3", copy_path, api=denied, raw_artifact_id=11, wait=0)
        self.assertIn("HTTP 403", str(cm.exception))
        self.assertEqual(sum(c.endswith("/actions/artifacts/11") for c in calls), 1)

    def test_rehearsal_log_check(self):
        """the push-run rehearsal accepts only the four failures a store-graphics.yml push run cannot avoid"""
        sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
        import rehearsal as R
        rid = 123
        ok = "\n".join([f"artifact {n} of run {rid}: 9 files, zip sha256:{'a' * 64} = GitHub's digest"
                        for n in ("store-raw-rehearsal", "control-matrix-report-rehearsal")]
                       + [f"FAIL  {w} (details)" for w in R.expected_failures(rid)] + ["RESULT: FAIL"])
        self.assertEqual(R.check_log(ok, rid), [])                    # the gate's own format: print("FAIL ", e)
        self.assertEqual(R.check_log(ok.replace("FAIL  ", "FAIL "), rid), [])
        self.assertTrue(R.check_log(ok + "\nFAIL provenance: something else", rid))
        self.assertTrue(R.check_log(ok.replace("RESULT: FAIL", "RESULT: PASS"), rid))
        self.assertTrue(R.check_log(ok.replace("= GitHub's digest", ""), rid))

    def test_release_rejects_swapped_raw_and_edited_lists(self):
        f = Fixture(self.tmp / "swap").build()
        p = f.raw / "phone" / "ar" / "01-arabic-document.png"
        Image.new("RGB", (1080, 2400), "#000000").save(p)                       # raw replaced after the capture
        self.assertFailsWith(f.gate()[0], "missing or not the recorded capture")
        f = Fixture(self.tmp / "caps").build()
        caps = json.loads((f.out / "captures.json").read_text(encoding="utf-8"))
        caps["build_type"] = "release-edited"
        (f.out / "captures.json").write_text(json.dumps(caps), encoding="utf-8")
        self.assertFailsWith(f.gate()[0], "captures.json is not the one these graphics were built from")
        f = Fixture(self.tmp / "listing").build()
        li = json.loads((f.out / "listing-images.json").read_text(encoding="utf-8"))
        li["images"][3]["captured_at"] = TODAY
        (f.out / "listing-images.json").write_text(json.dumps(li), encoding="utf-8")
        self.assertFailsWith(f.gate()[0], "listing-images.json differs")

    def test_build_refuses_a_raw_not_on_the_capture_list(self):
        f = Fixture(self.tmp).build()
        entries = json.loads((f.out / "manifest.json").read_text(encoding="utf-8"))["files"][3:]
        entries[0] = {**entries[0], "raw_sha256": "0" * 64}
        with self.assertRaises(SystemExit):
            build.capture_provenance(f.raw, entries, f.out)

    def test_record_captures_refuses_placeholders(self):
        raw = self.tmp / "raw" / "phone" / "en"
        raw.mkdir(parents=True)
        info = PngImagePlugin.PngInfo()
        info.add_text(common.PLACEHOLDER_KEY, "1")
        Image.new("RGB", (1080, 2400)).save(raw / "01-arabic-document.png", pnginfo=info)
        with self.assertRaises(SystemExit):
            record_captures.record(self.tmp / "raw", "release", 1, env=ENV)

    def test_claims_must_cover_required_controls(self):
        f = Fixture(self.tmp)
        f.copy["screens"][1]["verified_by"] = f"https://github.com/{REPO}/actions/runs/{CLAIM_RUN} sheet_bar.sum"
        f.copy["screens"][2]["verified_by"] += ",editor_bar.no_such_key"
        f.write_copy()
        f.build()
        (f.facts / f"{CLAIM_RUN}.json").write_text(json.dumps(facts(CLAIM_RUN, conclusion="failure")), encoding="utf-8")
        self.assertFailsWith(f.gate()[0], "does not cover requires_controls ['sheet_bar.formula_bar']",
                             "'editor_bar.no_such_key', not a key", f"verified_by run {CLAIM_RUN}")

    def committed_or_skip(self):
        """store/graphics/out, when it is the render of the current inputs. A stale out/ (copy.json or a drawing script
        changed and the CI render is not committed yet) is the committed-output gate's failure, not this test's."""
        committed = HERE / "out"
        if not (committed / "manifest.json").exists():
            self.skipTest("no committed outputs")
        man = json.loads((committed / "manifest.json").read_text(encoding="utf-8"))
        if man.get("inputs_sha256") != outputs.inputs_digest():
            self.skipTest("committed outputs are stale (the committed-output gate fails on that)")
        return committed, man

    def committed_placeholders_or_skip(self):
        """store/graphics/out while it is still the PLACEHOLDER render. Since F-055 (real captures of store-shots run
        50346337351, release check 50364012755) out/ holds no placeholder, so the two tests below that read placeholder
        stamps from it have nothing to read; the stamp check itself stays covered by the synthetic fixtures."""
        committed, man = self.committed_or_skip()
        if not any(e.get("placeholder") for e in man.get("files", [])):
            self.skipTest("committed outputs are real captures (no placeholder to test against)")
        return committed, man

    def test_stripped_placeholder_is_still_a_placeholder(self):
        committed, _ = self.committed_placeholders_or_skip()
        f = Fixture(self.tmp, placeholder_from=committed).build()             # every screen: stamp, no tEXt flag
        errs, _ = f.gate()
        self.assertFailsWith(errs, "carries the red PLACEHOLDER stamp", "it is NOT a real screenshot")
        errs, _ = f.gate(release=False)
        self.assertFailsWith(errs, "carries the red PLACEHOLDER stamp")

    def test_placeholders_pass_only_outside_release(self):
        committed, man = self.committed_placeholders_or_skip()
        errs, warns, _ = G.run(committed, common.load_copy(), release=False, today=TODAY, controls=CONTROLS)
        self.assertEqual(errs, [])
        errs, _, _ = G.run(committed, common.load_copy(), release=True, today=TODAY, controls=CONTROLS)
        self.assertFailsWith(errs, "PLACEHOLDER", "claim not yet verified")

    def test_provenance_recorded_in_this_github_actions_run(self):
        """In CI (push runs): record_captures.py fills captures.json from the real GITHUB_* environment, and every
        field the gate compares with GitHub's own record of the run (gh api .../actions/runs/<id>) agrees, including the
        run attempt and the recorder's own captured_at against GitHub's run_started_at. The only failures left are the
        two this run cannot meet: store-graphics.yml is not a capture workflow, and the run has not finished. Proves
        the recorder and the gate against a real run; it does not prove a real capture job."""
        fx = os.environ.get("XR_THIS_RUN_FACTS")
        if os.environ.get("GITHUB_ACTIONS") != "true" or not fx:
            self.skipTest("only in a GitHub Actions push run (XR_THIS_RUN_FACTS)")
        real = json.loads(pathlib.Path(fx).read_text(encoding="utf-8"))
        today = datetime.datetime.now(datetime.timezone.utc).date().isoformat()
        f = Fixture(self.tmp).build(capture_env=dict(os.environ), captured_at=None)
        caps = json.loads((f.out / "captures.json").read_text(encoding="utf-8"))
        self.assertEqual((caps["ci"], caps["repo"], caps["commit"], caps["run_id"]),
                         (True, os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_SHA"],
                          int(os.environ["GITHUB_RUN_ID"])))
        self.assertEqual(caps["run_url"], f"https://github.com/{REPO}/actions/runs/{caps['run_id']}")
        self.assertEqual(caps["workflow"], ".github/workflows/store-graphics.yml")
        self.assertEqual((real["id"], real["head_sha"], real["path"], real["repository"]["full_name"]),
                         (caps["run_id"], caps["commit"], caps["workflow"], REPO))
        (f.facts / f"{caps['run_id']}.json").write_text(json.dumps(real), encoding="utf-8")
        errs, _ = f.gate(today=today)
        self.assertEqual(len(errs), 2, "\n".join(errs))
        self.assertFailsWith(errs, "'.github/workflows/store-graphics.yml' is not a capture workflow",
                             f"capture run {caps['run_id']} concluded None, not success")

    # ---------------------------------------------------------------- one source for the pinned upstream commits
    def test_pins_match_the_workflow(self):
        wf = (HERE.parents[1] / ".github" / "workflows" / "store-graphics.yml").read_text(encoding="utf-8")
        self.assertIn(f"PIN_QA: {upstream.PIN_QA}", wf)
        self.assertIn(f"PIN_UI: {upstream.PIN_UI}", wf)

    # ---------------------------------------------------------------- icon (finding 3)
    def test_icon_matches_the_launcher_layers(self):
        if not upstream.launcher_layers():
            self.skipTest("launcher layers not available (XR_UI_ROOT)")
        p = self.tmp / "icon.png"
        icon = build_icon.clean_artwork().resize((512, 512), Image.LANCZOS).convert("RGBA")
        common.save_png(icon, p)
        mean, p99 = G.icon_parity(p)
        self.assertLessEqual(mean, G.ICON_PARITY_MAX[0])
        self.assertLessEqual(p99, G.ICON_PARITY_MAX[1])
        icon.resize((527, 527), Image.LANCZOS).crop((7, 7, 519, 519)).save(p)      # 3 % larger: a drifted copy
        mean, p99 = G.icon_parity(p)
        self.assertGreater(mean, G.ICON_PARITY_MAX[0])


if __name__ == "__main__":
    unittest.main()
