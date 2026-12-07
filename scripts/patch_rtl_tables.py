#!/usr/bin/env python3
"""patch_rtl_tables.py <editors dir>            - applies the fix (scripts/assemble_web.sh runs it)
   patch_rtl_tables.py --verify <editors dir>   - the CI gate: every edit is in the packaged word/sdk-all.js

F-005 PART 1 (the file): right-to-left Word tables (<w:tblPr><w:bidiVisual/>) lost their direction on every save,
the Arabic gallery templates included (web/templates/ar/gallery/minutes.docx and cv.docx: 2 such tables each).
F-005 PART 2 (the screen) is NOT fixed here and stays open: the editor still DRAWS a right-to-left table
left-to-right (first column on the left). sdkjs 9.4 has no right-to-left table layout (no BidiVisual / IsRtl in
word/Editor/Table*); that needs the CTable layout to mirror the grid columns and swap left/right borders and margins,
in the sdkjs source, and a rebuilt editors package (scripts/editors.lock).

Root cause (ONLYOFFICE sdkjs 9.4.0 = the editors of ios-editors-21.0.zip; source v20/sdkjs 72b0421c0b):
  * x2t carries the flag: docx -> Editor.bin writes tblPr item c_oSerProp_tblPrType::bidiVisual = 22 (a 1-byte bool,
    core OOXML/Binary/Document/BinWriter/BinaryWriterD.cpp Binary_tblPrWriter, enum in BinReaderWriterDefines.h), and
    Editor.bin -> docx turns item 22 back into <w:bidiVisual/> (BinReader/BinaryReaderD.cpp Binary_tblPrReader).
  * sdkjs does not: its c_oSerProp_tblPrType stops at tblOverlap = 21 (word/Editor/Serialize2.js), so
    Binary_tblPrReader.Read_tblPr skips item 22 as ReadUnknown, CTablePr (word/Editor/Styles.js) has no field for it
    and Binary_tblPrWriter.WriteTblPr never writes it. The saved Editor.bin has no item 22 -> x2t writes no
    <w:bidiVisual/>: the table comes back left-to-right in Word.
  * x2t's way back has a limit the fix must respect: BinaryReaderD.cpp writes <w:bidiVisual/> for item 22 = true and
    NOTHING for false (it never writes w:val="0"). So the saved file cannot say "this table is left-to-right although
    its table style is right-to-left". Keeping a right-to-left table STYLE (the Arabic templates' default
    "Normal Table" is one, scripts/make_blank_templates.py) would flip every table that switches it off with
    <w:bidiVisual w:val="0"/> to right-to-left in Word.

The fix (this script; the same change a source fix in sdkjs would make, applied to the bundled word/sdk-all.js):
  * c_oSerProp_tblPrType gets bidiVisual: 22;
  * Read_tblPr reads item 22 into CTablePr.BidiVisual (direct table properties, table styles and tblPrChange), so the
    engine knows each table's effective direction (Word's rule: the table's own flag, else its style chain);
  * WriteTblPr writes, for a TABLE, its effective direction as its own flag (item 22 = true when right-to-left by
    its own flag or through its table style; nothing when left-to-right); for a TABLE STYLE never (the flag moves
    from the style onto each table that uses it: x2t could not switch it off again); for tblPrChange the recorded
    old value when true. The four WriteTblPr call sites are checked (CALLS): the table is passed for a table, null
    for a style and a conditional style, nothing for tblPrChange;
  * CTablePr carries BidiVisual through its constructor, Copy (table copy / split / paste / track changes), Merge,
    Is_Equal, Set_FromObject and Write_ToBinary / Read_FromBinary (flag 2097152, the next free bit; the change
    history's binary form);
  * a table the user CREATES (Insert table: CTable.SetParagraphPrOnAdd, both document and nested-content paths;
    Convert text to table) gets an explicit direction by NEW_TABLES below - OWNER DECISION PENDING (F-005 ledger):
      "ltr"   (the interim default) - left-to-right, as Xrero draws it and as every save made it before this fix,
              even where the document's table style is right-to-left (the Arabic blanks and templates): the file
              shows the table as the user saw it;
      "style" - it follows its table style (Word's rule): in an Arabic document it is right-to-left in Word while
              Xrero still draws it left-to-right until part 2.
    Tables pasted from outside or created by other paths follow their style in both settings;
  * window.__xrRtlTables = "1" and window.__xrRtlNewTables = NEW_TABLES in the editor frame: the running editors say
    the fix is in and which decision they carry (the emulator test checks both).

The editors package itself (scripts/editors.lock, SHA-256 pinned) is not modified: the edits are made to the unpacked
copy, like scripts/patch_field_ap_ios.py. Each edit is an exact text replacement whose anchor must occur exactly once;
anything else fails loudly. Idempotent (a second run finds every marker and changes nothing); a file with only some of
the markers (e.g. the round-1 fix) is refused. Reproducible: for the pinned package the patched file's SHA-256 is
recorded below (KNOWN) and checked by --verify. Platform-neutral: the iOS app ships the same sdk-all.js
(docs/ios/RTL-TABLES-FIX-FOR-IOS.md).
"""
import hashlib, os, sys

REL = os.path.join("sdkjs", "word", "sdk-all.js")
TAG = "XR-RTL-TABLES"
LF, CRLF = chr(10), chr(13) + chr(10)

# OWNER DECISION PENDING (F-005 ledger, "tables the user creates in an Arabic document"): "ltr" or "style", see above.
# app/src/androidTest/.../RtlTablesTest.kt NEW_TABLE_DIRECTION must say the same (scripts/test_patch_rtl_tables.py).
NEW_TABLES = "ltr"
assert NEW_TABLES in ("ltr", "style")

# (name, anchor, replacement). Every replacement carries /*XR-RTL-TABLES:<name>*/ exactly once.
EDITS = [
    ("enum",
     "\ttblCaption: 17,\n\ttblDescription: 18,\n\tTableIndTwips: 19,\n\tTableCellSpacingTwips: 20,\n\ttblOverlap: 21\n};\n",
     "\ttblCaption: 17,\n\ttblDescription: 18,\n\tTableIndTwips: 19,\n\tTableCellSpacingTwips: 20,\n\ttblOverlap: 21,\n"
     "\tbidiVisual: 22 /*XR-RTL-TABLES:enum - x2t's c_oSerProp_tblPrType::bidiVisual (w:bidiVisual)*/\n};\n"
     "window[\"__xrRtlTables\"] = \"1\"; /*XR-RTL-TABLES:marker - the running editor says the fix is in*/\n"
     "window[\"__xrRtlNewTables\"] = \"" + NEW_TABLES + "\"; /*XR-RTL-TABLES:decision - tables the user creates: "
     "ltr = left-to-right as drawn, style = follow the table style (owner decision, scripts/patch_rtl_tables.py)*/\n"),

    ("read",
     "\t\telse if (c_oSerProp_tblPrType.tblOverlap === type && table)\n",
     "\t\telse if (c_oSerProp_tblPrType.bidiVisual === type) /*XR-RTL-TABLES:read*/\n"
     "\t\t{\n"
     "\t\t\tPr.BidiVisual = this.stream.GetBool();\n"
     "\t\t}\n"
     "\t\telse if (c_oSerProp_tblPrType.tblOverlap === type && table)\n"),

    ("write",
     "\t\tif (table && false === table.Get_AllowOverlap())\n"
     "\t\t{\n"
     "\t\t\tthis.bs.WriteItem(c_oSerProp_tblPrType.tblOverlap, function(){oThis.memory.WriteByte(ETblOverlapType.tbloverlapNever);});\n"
     "\t\t}\n",
     "\t\tif (table && false === table.Get_AllowOverlap())\n"
     "\t\t{\n"
     "\t\t\tthis.bs.WriteItem(c_oSerProp_tblPrType.tblOverlap, function(){oThis.memory.WriteByte(ETblOverlapType.tbloverlapNever);});\n"
     "\t\t}\n"
     "\t\t// XR-RTL-TABLES (F-005): x2t writes item 22 = true as <w:bidiVisual/> and DROPS item 22 = false (it never writes\n"
     "\t\t// w:val=\"0\"), so a right-to-left table style cannot be switched off per table in the saved file. A table gets\n"
     "\t\t// its effective direction (its own flag, else its table style chain) as its own flag; a table style\n"
     "\t\t// (table === null) never carries it; tblPrChange (no table argument) keeps the recorded value.\n"
     "\t\tvar xrBidi = (null === table) ? undefined : tblPr.BidiVisual;\n"
     "\t\tif (table && undefined === xrBidi)\n"
     "\t\t{\n"
     "\t\t\ttry { var xrPr = table.Get_CompiledPr(false); xrBidi = (xrPr && xrPr.TablePr) ? xrPr.TablePr.BidiVisual : undefined; }\n"
     "\t\t\tcatch (xrErr) { xrBidi = undefined; }\n"
     "\t\t}\n"
     "\t\tif (true === xrBidi) /*XR-RTL-TABLES:write*/\n"
     "\t\t{\n"
     "\t\t\tthis.bs.WriteItem(c_oSerProp_tblPrType.bidiVisual, function(){oThis.memory.WriteBool(true);});\n"
     "\t\t}\n"),

    ("ctor",
     "    this.ReviewInfo            = undefined;\n}\n\nCTablePr.prototype.Copy = function(bCopyPrChange)\n",
     "    this.ReviewInfo            = undefined;\n"
     "    this.BidiVisual            = undefined; /*XR-RTL-TABLES:ctor - w:bidiVisual (true = right-to-left table)*/\n"
     "}\n\nCTablePr.prototype.Copy = function(bCopyPrChange)\n"),

    ("copy",
     "\tTablePr.TableDescription = this.TableDescription;\n\tTablePr.TableCaption     = this.TableCaption;\n"
     "\n\tif (true === bCopyPrChange && undefined !== this.PrChange)\n",
     "\tTablePr.TableDescription = this.TableDescription;\n\tTablePr.TableCaption     = this.TableCaption;\n"
     "\tTablePr.BidiVisual       = this.BidiVisual; /*XR-RTL-TABLES:copy*/\n"
     "\n\tif (true === bCopyPrChange && undefined !== this.PrChange)\n"),

    ("merge",
     "\tif (undefined !== TablePr.TableCaption)\n\t\tthis.TableCaption = TablePr.TableCaption;\n};\n"
     "CTablePr.prototype.Is_Equal = function(TablePr)\n",
     "\tif (undefined !== TablePr.TableCaption)\n\t\tthis.TableCaption = TablePr.TableCaption;\n"
     "\n\tif (undefined !== TablePr.BidiVisual) /*XR-RTL-TABLES:merge*/\n\t\tthis.BidiVisual = TablePr.BidiVisual;\n};\n"
     "CTablePr.prototype.Is_Equal = function(TablePr)\n"),

    ("equal",
     "\t\t|| true !== IsEqualStyleObjects(this.TableW, TablePr.TableW)\n"
     "\t\t|| this.TableLayout !== TablePr.TableLayout)\n\t\treturn false;\n",
     "\t\t|| true !== IsEqualStyleObjects(this.TableW, TablePr.TableW)\n"
     "\t\t|| this.TableLayout !== TablePr.TableLayout\n"
     "\t\t|| this.BidiVisual !== TablePr.BidiVisual) /*XR-RTL-TABLES:equal*/\n\t\treturn false;\n"),

    ("fromobject",
     "\tthis.TableDescription = TablePr.TableDescription;\n\tthis.TableCaption     = TablePr.TableCaption;\n};\n"
     "CTablePr.prototype.Check_PresentationPr = function(Theme)\n",
     "\tthis.TableDescription = TablePr.TableDescription;\n\tthis.TableCaption     = TablePr.TableCaption;\n"
     "\tthis.BidiVisual       = TablePr.BidiVisual; /*XR-RTL-TABLES:fromobject*/\n};\n"
     "CTablePr.prototype.Check_PresentationPr = function(Theme)\n"),

    ("tobinary",
     "\t\tWriter.WriteString2(this.TableCaption);\n\t\tFlags |= 524288;\n\t}\n\n"
     "\tif (undefined !== this.PrChange && undefined !== this.ReviewInfo)\n\t{\n"
     "\t\tthis.PrChange.WriteToBinary(Writer);\n\t\tthis.ReviewInfo.WriteToBinary(Writer);\n\t\tFlags |= 1048576;\n\t}\n",
     "\t\tWriter.WriteString2(this.TableCaption);\n\t\tFlags |= 524288;\n\t}\n\n"
     "\tif (undefined !== this.PrChange && undefined !== this.ReviewInfo)\n\t{\n"
     "\t\tthis.PrChange.WriteToBinary(Writer);\n\t\tthis.ReviewInfo.WriteToBinary(Writer);\n\t\tFlags |= 1048576;\n\t}\n"
     "\n\tif (undefined !== this.BidiVisual) /*XR-RTL-TABLES:tobinary*/\n\t{\n"
     "\t\tWriter.WriteBool(this.BidiVisual);\n\t\tFlags |= 2097152;\n\t}\n"),

    ("frombinary",
     "\t\tthis.TableCaption = Reader.GetString2();\n\n\tif (1048576 & Flags)\n\t{\n"
     "\t\tthis.PrChange   = new CTablePr();\n\t\tthis.ReviewInfo = new AscWord.ReviewInfo();\n\n"
     "\t\tthis.PrChange.ReadFromBinary(Reader);\n\t\tthis.ReviewInfo.ReadFromBinary(Reader);\n\t}\n};\n",
     "\t\tthis.TableCaption = Reader.GetString2();\n\n\tif (1048576 & Flags)\n\t{\n"
     "\t\tthis.PrChange   = new CTablePr();\n\t\tthis.ReviewInfo = new AscWord.ReviewInfo();\n\n"
     "\t\tthis.PrChange.ReadFromBinary(Reader);\n\t\tthis.ReviewInfo.ReadFromBinary(Reader);\n\t}\n"
     "\n\tif (2097152 & Flags) /*XR-RTL-TABLES:frombinary*/\n\t\tthis.BidiVisual = Reader.GetBool();\n};\n"),

    ("newtable",
     "CTable.prototype.SetParagraphPrOnAdd = function(oPara)\n{\n\tthis.SetApplyToAll(true);\n",
     "CTable.prototype.XrSetNewTableDirection = function()\n"
     "{\n"
     "\t// XR-RTL-TABLES (F-005): a table the user creates - OWNER DECISION PENDING, window.__xrRtlNewTables: \"ltr\" =\n"
     "\t// explicitly left-to-right, as Xrero draws it, even where the document's table style is right-to-left;\n"
     "\t// \"style\" = it follows its table style (Word's rule)\n"
     "\tif (\"ltr\" === window[\"__xrRtlNewTables\"] && this.Pr && undefined === this.Pr.BidiVisual) /*XR-RTL-TABLES:newtable*/\n"
     "\t{\n"
     "\t\tthis.Pr.BidiVisual = false;\n"
     "\t\tthis.Recalc_CompiledPr();\n"
     "\t}\n"
     "};\n"
     "CTable.prototype.SetParagraphPrOnAdd = function(oPara)\n{\n\tthis.XrSetNewTableDirection();\n\tthis.SetApplyToAll(true);\n"),

    ("convert",
     "\tvar oTable = new CTable(this.DrawingDocument, this, true, nRows, nCols, Grid);\n"
     "\tfor (var nCurRow = 0, nRowsCount = arrRows.length; nCurRow < nRowsCount; ++nCurRow)\n",
     "\tvar oTable = new CTable(this.DrawingDocument, this, true, nRows, nCols, Grid);\n"
     "\toTable.XrSetNewTableDirection(); /*XR-RTL-TABLES:convert - Convert text to table: a table the user creates*/\n"
     "\tfor (var nCurRow = 0, nRowsCount = arrRows.length; nCurRow < nRowsCount; ++nCurRow)\n"),
]


# The WriteTblPr call sites the "write" edit relies on (table / null / no argument), each exactly once, and no other:
# a new call site would need its own decision (a table or a style?) before the fix can be applied.
CALLS = [
    "options.btw.WriteTblPr(options.tblPr);",                   # tblPrChange: no table argument
    "oThis.btblPrs.WriteTblPr(compilePr.TablePr, null);",       # a table style
    "oThis.btblPrs.WriteTblPr(val.TablePr, null);",             # a table style's conditional formatting (tblStylePr)
    "this.WriteTblPr(table.Pr, table);",                        # a table
]
DEFINITION = "WriteTblPr: function(tblPr, table)"


def check_calls(s, p):
    bad = {c: s.count(c) for c in CALLS + [DEFINITION] if s.count(c) != 1}
    if bad or s.count("WriteTblPr(") != len(CALLS):
        raise SystemExit("patch_rtl_tables: the WriteTblPr call sites in %s changed (%s, %d calls 'WriteTblPr(', "
                         "expected %d): re-check which ones write a table and which a style before changing this script"
                         % (p, bad or "each once", s.count("WriteTblPr("), len(CALLS)))

# word/sdk-all.js of the pinned package (scripts/editors.lock: ios-editors-21.0.zip, SHA-256 38be0a1e...):
# SHA-256 before -> after this script, for each NEW_TABLES value (the decision marker is part of the output). Both
# orders are recorded: straight from the zip, and after scripts/patch_field_ap_ios.py (assemble_web.sh runs that first).
KNOWN_BY_DECISION = {
    "ltr": {
        # word/sdk-all.js straight from ios-editors-21.0.zip (29763487 bytes, CRLF line ends)
        "5a9d36b03a1b288c19ca231947602cd75b6f6ea8612daa9d29e0d4c8e2d87604":
            "d9d2ff4015a9316977b9257d87a055402aa6a83fc7a161ad4dd913612837533a",
        # ... after scripts/patch_field_ap_ios.py (the order of scripts/assemble_web.sh, iOS and Android)
        "29849877f54416f162966cdc52af8ae5e973d1b897098dcb570aeb8503e5bd7d":
            "df197a8939c9346d395530a3ec36fb18c34a93a0f14dd24f7c4529488961a46a",
    },
    "style": {
        "5a9d36b03a1b288c19ca231947602cd75b6f6ea8612daa9d29e0d4c8e2d87604":
            "9d327bbafbea94bde030a6603aa145a803f488b9af66a29ec71c7f072e8749d5",
        "29849877f54416f162966cdc52af8ae5e973d1b897098dcb570aeb8503e5bd7d":
            "de96d73ab0ef18c035df57cadcaff010b19de5d328d47b3c740431ad33ecca56",
    },
}
KNOWN = KNOWN_BY_DECISION[NEW_TABLES]


def markers(s):
    return {name: s.count("/*%s:%s" % (TAG, name)) for name, _, _ in EDITS}


def sha(s):
    return hashlib.sha256(s.encode("utf-8", "surrogateescape")).hexdigest()


def read(path):
    with open(path, encoding="utf-8", errors="surrogateescape", newline="") as f:
        return f.read()


def newline(s):
    """the file's line ending: the packaged sdk-all.js uses CRLF throughout"""
    return CRLF if s.count(CRLF) * 2 > s.count(LF) else LF


def apply(editors):
    p = os.path.join(editors, REL)
    s = read(p)
    nl = newline(s)
    m = markers(s)
    if all(n == 1 for n in m.values()):
        print("patch_rtl_tables: already applied (%d edits present) in %s" % (len(m), p))
        return 0
    if any(m.values()):
        raise SystemExit("patch_rtl_tables: %s holds only some of the edits %s - refusing (start from the unpacked "
                         "editors package)" % (p, m))
    check_calls(s, p)
    before = sha(s)
    for name, anchor, repl in EDITS:
        anchor, repl = anchor.replace(LF, nl), repl.replace(LF, nl)
        n = s.count(anchor)
        if n != 1:
            raise SystemExit("patch_rtl_tables: anchor '%s' found %d times in %s (expected exactly 1): the editors "
                             "package changed - re-check F-005 in its sdkjs before changing this script" % (name, n, p))
        s = s.replace(anchor, repl)
    m = markers(s)
    assert all(n == 1 for n in m.values()), m
    after = sha(s)
    with open(p, "w", encoding="utf-8", errors="surrogateescape", newline="") as f:
        f.write(s)
    want = KNOWN.get(before)
    if want is not None and want != after:
        raise SystemExit("patch_rtl_tables: %s -> %s, expected %s for this input (not reproducible)" % (before, after, want))
    print("patch_rtl_tables: F-005 part 1, right-to-left tables (w:bidiVisual) keep their direction through open -> "
          "save: %d edits in word/sdk-all.js, new tables %r (SHA-256 %s -> %s%s)"
          % (len(EDITS), NEW_TABLES, before[:16], after[:16], ", as recorded" if want else ", input not in KNOWN"))
    return 0


def verify(editors):
    p = os.path.join(editors, REL)
    if not os.path.isfile(p):
        print("error: patch_rtl_tables --verify: %s is missing" % p)
        return 1
    s = read(p)
    m = markers(s)
    bad = {k: v for k, v in m.items() if v != 1}
    if s.count('window["__xrRtlTables"] = "1";') != 1:
        bad["marker"] = s.count('window["__xrRtlTables"] = "1";')
    if s.count('window["__xrRtlNewTables"] = "%s";' % NEW_TABLES) != 1:
        bad["decision"] = "window.__xrRtlNewTables is not %r" % NEW_TABLES
    after = sha(s)
    if bad:
        print("error: F-005 fix NOT installed in %s: edits missing or repeated %s (scripts/assemble_web.sh must run "
              "scripts/patch_rtl_tables.py)" % (p, bad))
        return 1
    if KNOWN and after not in KNOWN.values():
        print("note: patched word/sdk-all.js SHA-256 %s is not one of the recorded results (editors package changed?)"
              % after)
    try:
        check_calls(s, p)
    except SystemExit as e:
        print("error: %s" % e)
        return 1
    print("patch_rtl_tables --verify: F-005 part 1 installed (%d/%d edits, new tables %r, word/sdk-all.js SHA-256 %s)"
          % (len(m), len(EDITS), NEW_TABLES, after))
    return 0


if __name__ == "__main__":
    a = sys.argv[1:]
    if len(a) == 2 and a[0] == "--verify":
        sys.exit(verify(a[1]))
    if len(a) == 1 and not a[0].startswith("-"):
        sys.exit(apply(a[0]))
    raise SystemExit(__doc__)
