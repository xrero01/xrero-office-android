#!/usr/bin/env python3
"""make_rtl_direction_corpus.py <corpus dir> - adds the F-005 direction file to a web round-trip corpus.

rtl_table_direction_mix.docx is the shipped Arabic template web/templates/ar/gallery/minutes.docx (its default table
style "Normal Table" is right-to-left, <w:bidiVisual/>, by design: scripts/make_blank_templates.py) with its two tables
changed so that each one takes its direction a different way:
  table 1 - its own <w:bidiVisual/> removed: right-to-left THROUGH THE STYLE (inherits "Normal Table");
  table 2 - <w:bidiVisual w:val="0"/>: explicitly LEFT-to-right, overriding the right-to-left style.
Word shows table 1 right-to-left and table 2 left-to-right. A save must keep both (scripts/engine/table_direction.py
--kept). x2t alone cannot write w:val="0" (core BinaryReaderD.cpp writes <w:bidiVisual/> for true and nothing for
false), so a save that keeps the style's flag turns table 2 right-to-left; one that drops it turns table 1
left-to-right. Neither shows in a count of direct <w:bidiVisual/> tables.

The entry is appended to <corpus dir>/manifest.json (created when missing) in the format of
scripts/roundtrip/make_corpus.py: opened in Arabic, the corpus's Arabic then English sentence typed at the end.
Run after make_corpus.py. Deterministic: same input, same bytes (the zip entries keep their order and compression)."""
import io, json, os, sys, zipfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
NAME = "rtl_table_direction_mix.docx"
SOURCE = "web/templates/ar/gallery/minutes.docx"
TYPE_EN = "The quick brown fox jumps over the lazy dog."
TYPE_AR = "مرحبا بالعالم ٢٠٢٦"


def derive(data):
    """minutes.docx bytes -> the mix (table 1 inherits right-to-left, table 2 explicitly left-to-right)"""
    zin = zipfile.ZipFile(io.BytesIO(data))
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as zout:
        for info in zin.infolist():
            b = zin.read(info.filename)
            if info.filename == "word/document.xml":
                s = b.decode("utf-8")
                tag = "<w:bidiVisual/>"
                if s.count(tag) != 2:
                    raise SystemExit("%s: expected 2 tables with %s, found %d" % (SOURCE, tag, s.count(tag)))
                first = s.index(tag)
                s = s[:first] + s[first + len(tag):]                               # table 1: inherit
                s = s.replace(tag, '<w:bidiVisual w:val="0"/>', 1)                  # table 2: explicit LTR
                b = s.encode("utf-8")
            zi = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            zi.compress_type, zi.external_attr = info.compress_type, info.external_attr
            zout.writestr(zi, b)
    return out.getvalue()


def main(argv):
    if len(argv) != 1:
        raise SystemExit(__doc__)
    out = os.path.abspath(argv[0])
    os.makedirs(out, exist_ok=True)
    data = derive(open(os.path.join(ROOT, SOURCE), "rb").read())
    with open(os.path.join(out, NAME), "wb") as f:
        f.write(data)
    mpath = os.path.join(out, "manifest.json")
    m = json.load(open(mpath, encoding="utf-8")) if os.path.exists(mpath) else {"type_en": TYPE_EN, "type_ar": TYPE_AR, "files": []}
    m["files"] = [e for e in m["files"] if e["name"] != NAME]
    m["files"].append({"name": NAME, "doctype": "word", "lang": "ar", "plan": {"kind": "end"},
                       "typed": [m.get("type_ar", TYPE_AR), m.get("type_en", TYPE_EN)], "transport": "arraybuffer",
                       "source": SOURCE + " (derived: scripts/engine/make_rtl_direction_corpus.py)",
                       "note": "F-005: table 1 right-to-left through the default table style, table 2 <w:bidiVisual w:val=\"0\"/>"})
    with open(mpath, "w", encoding="utf-8") as f:
        json.dump(m, f, ensure_ascii=False, indent=1)
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import table_direction as TD
    d = [x["direction"] + " (" + x["from"] + ")" for x in TD.directions(os.path.join(out, NAME))]
    print("%s: %d bytes, tables %s, added to %s (%d files)" % (NAME, len(data), d, mpath, len(m["files"])))
    if [x.split()[0] for x in d] != ["rtl", "ltr"]:
        raise SystemExit("unexpected directions in the derived file: %s" % d)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
