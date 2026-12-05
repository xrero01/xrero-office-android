"""Self-tests of the store-graphics gate (check_graphics.py), without Chrome.

Each test builds an output folder the way build.py does (build.finish() writes manifest.json + listing-images.json)
from small synthetic images, then runs the gate. The committed placeholder screenshots in store/graphics/out are
used where a real render matters (the red PLACEHOLDER stamp). Needs XR_RELEASE_TOOLS / XR_CONTROLS / XR_UI_ROOT like
the gate itself (store-graphics.yml sets them while feat/qa and feat/ui are separate branches).

    python -m unittest discover -s store/graphics/tests -v
"""
import datetime, io, json, os, pathlib, shutil, sys, tempfile, unittest

HERE = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))

from PIL import Image, ImageDraw, PngImagePlugin  # noqa: E402

import build, build_icon, common, outputs, record_captures, upstream  # noqa: E402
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


def facts(run_id, sha=COMMIT, path=".github/workflows/store-shots.yml", conclusion="success", repo=REPO):
    return {"id": run_id, "head_sha": sha, "path": path, "conclusion": conclusion, "repository": {"full_name": repo}}


_PNG = {}


def synthetic(dst, size, bg, box, fill):
    """a flat PNG (encoded once per look, then copied)"""
    key = (size, bg, box, fill)
    if key not in _PNG:
        im = Image.new("RGB", size, bg)
        ImageDraw.Draw(im).rectangle(box, fill=fill)
        b = io.BytesIO()
        im.save(b, "PNG")
        _PNG[key] = b.getvalue()
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(_PNG[key])


class Fixture:
    """an output folder + raw folder + run facts + a copy.json whose claims are verified"""

    _icon = None

    def __init__(self, root, verified=True, captures=True, placeholder_from=None):
        self.root = pathlib.Path(root)
        self.out, self.raw, self.facts = self.root / "out", self.root / "raw", self.root / "facts"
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
                    else:
                        synthetic(dst, (W, H), "#E6F0F2", (W // 6, H // 3, W - W // 6, H - 60), "#0C1416")
                    entries.append({"path": dst.relative_to(self.out).as_posix(), "type": device, "lang": lang,
                                    "screen": s["id"], "size": [W, H], "orientation": orient, "placeholder": False,
                                    "raw_sha256": common.sha256(raw), "lines": {}})
        prov = None
        if self.captures:
            caps = record_captures.record(self.raw, build_type, 2100001, "21.0", env=capture_env)
            caps["captured_at"] = captured_at + "T09:00:00Z"
            (self.raw / "captures.json").write_text(json.dumps(caps, indent=1), encoding="utf-8")
            prov = build.capture_provenance(self.raw, entries, self.out)
        build.finish(self.out, entries, prov)
        (self.facts / f"{CAPTURE_RUN}.json").write_text(json.dumps(facts(CAPTURE_RUN)), encoding="utf-8")
        (self.facts / f"{CLAIM_RUN}.json").write_text(
            json.dumps(facts(CLAIM_RUN, sha="f" * 40, path=".github/workflows/qa-gates-selftest.yml")), encoding="utf-8")
        return self

    def gate(self, release=True, today=TODAY, raw=True, facts_dir=True):
        errs, warns, _ = G.run(self.out, common.load_copy(), release=release, today=today,
                               raw_dir=self.raw if raw else None, facts_dir=self.facts if facts_dir else None,
                               controls=CONTROLS)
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

    def test_account_caption_agrees_with_data_safety(self):
        s = next(s for s in common.load_copy()["screens"] if s["id"] == "06-account")
        s = {lang: {k: v.replace("\u00a0", " ") for k, v in s[lang].items()} for lang in common.LANGS}
        # plan 11.3 declares name, email AND user IDs: no caption may say the account is only name + email
        self.assertNotIn("only your name and email", s["en"]["subline"])
        self.assertNotIn("اسمك وبريدك الإلكتروني فقط", s["ar"]["subline"])
        self.assertIn("password", s["en"]["subline"])
        self.assertIn("كلمة مرور", s["ar"]["subline"])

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

    def test_stripped_placeholder_is_still_a_placeholder(self):
        committed = HERE / "out"
        if not (committed / "manifest.json").exists():
            self.skipTest("no committed outputs")
        f = Fixture(self.tmp, placeholder_from=committed).build()             # every screen: stamp, no tEXt flag
        errs, _ = f.gate()
        self.assertFailsWith(errs, "carries the red PLACEHOLDER stamp", "it is NOT a real screenshot")
        errs, _ = f.gate(release=False)
        self.assertFailsWith(errs, "carries the red PLACEHOLDER stamp")

    def test_placeholders_pass_only_outside_release(self):
        committed = HERE / "out"
        man = json.loads((committed / "manifest.json").read_text(encoding="utf-8")) if (committed / "manifest.json").exists() else None
        if not man or not man.get("provenance", {}) or not (committed / "listing-images.json").exists():
            self.skipTest("committed outputs predate listing-images.json")
        errs, warns, _ = G.run(committed, common.load_copy(), release=False, today=TODAY, controls=CONTROLS)
        self.assertEqual(errs, [])
        errs, _, _ = G.run(committed, common.load_copy(), release=True, today=TODAY, controls=CONTROLS)
        self.assertFailsWith(errs, "PLACEHOLDER", "claim not yet verified")

    def test_provenance_recorded_in_this_github_actions_run(self):
        """In CI (push runs): record_captures.py fills captures.json from the real GITHUB_* environment, and every
        field the gate compares with GitHub's own record of the run (gh api .../actions/runs/<id>) agrees. The only
        failures left are the two this run cannot meet: store-graphics.yml is not a capture workflow, and the run has
        not finished. Proves the recorder and the gate against a real run; it does not prove a real capture job."""
        fx = os.environ.get("XR_THIS_RUN_FACTS")
        if os.environ.get("GITHUB_ACTIONS") != "true" or not fx:
            self.skipTest("only in a GitHub Actions push run (XR_THIS_RUN_FACTS)")
        real = json.loads(pathlib.Path(fx).read_text(encoding="utf-8"))
        today = datetime.datetime.now(datetime.timezone.utc).date().isoformat()
        f = Fixture(self.tmp).build(capture_env=dict(os.environ), captured_at=today)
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
