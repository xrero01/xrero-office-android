#!/usr/bin/env python3
"""patch_rtl_tables.py <editors dir>            - applies the fix (scripts/assemble_web.sh runs it)
   patch_rtl_tables.py --verify <editors dir>   - the CI gate: every edit is in the packaged word/sdk-all.js

F-005: right-to-left Word tables (<w:tblPr><w:bidiVisual/>) lost their direction on every save, the Arabic gallery
templates included (web/templates/ar/gallery/minutes.docx and cv.docx: 2 such tables each).

Root cause (ONLYOFFICE sdkjs 9.4.0 = the editors of ios-editors-21.0.zip; source v20/sdkjs 72b0421c0b):
  * x2t carries the flag: docx -> Editor.bin writes tblPr item c_oSerProp_tblPrType::bidiVisual = 22 (a 1-byte bool,
    core OOXML/Binary/Document/BinWriter/BinaryWriterD.cpp Binary_tblPrWriter, enum in BinReaderWriterDefines.h), and
    Editor.bin -> docx turns item 22 back into <w:bidiVisual/> (BinReader/BinaryReaderD.cpp Binary_tblPrReader).
  * sdkjs does not: its c_oSerProp_tblPrType stops at tblOverlap = 21 (word/Editor/Serialize2.js), so
    Binary_tblPrReader.Read_tblPr skips item 22 as ReadUnknown, CTablePr (word/Editor/Styles.js) has no field for it
    and Binary_tblPrWriter.WriteTblPr never writes it. The saved Editor.bin has no item 22 -> x2t writes no
    <w:bidiVisual/>: the table comes back left-to-right in Word.

The fix (this script; the same change a source fix in sdkjs would make, applied to the bundled word/sdk-all.js):
  * c_oSerProp_tblPrType gets bidiVisual: 22;
  * Read_tblPr reads item 22 into CTablePr.BidiVisual (direct table properties, table styles and tblPrChange);
  * WriteTblPr writes CTablePr.BidiVisual back as item 22 (a 1-byte bool, as x2t reads it);
  * CTablePr carries BidiVisual through its constructor, Copy (table copy / split / paste / track changes), Merge,
    Is_Equal, Set_FromObject and Write_ToBinary / Read_FromBinary (flag 2097152, the next free bit; the change
    history's binary form);
  * window.__xrRtlTables = "1" in the editor frame: the running editors say the fix is in (the emulator test checks).
Not changed (a layout feature, not this defect): the editor still DRAWS such a table left-to-right (first column on
the left); Word and every other app show it right-to-left again because the file keeps <w:bidiVisual/>.

The editors package itself (scripts/editors.lock, SHA-256 pinned) is not modified: the edits are made to the unpacked
copy, like scripts/patch_field_ap_ios.py. Each edit is an exact text replacement whose anchor must occur exactly once;
anything else fails loudly. Idempotent (a second run finds every marker and changes nothing); a file with only some of
the markers is refused. Reproducible: for the pinned package the patched file's SHA-256 is recorded below (KNOWN) and
checked by --verify. Platform-neutral: the iOS app ships the same sdk-all.js (docs/ios/RTL-TABLES-FIX-FOR-IOS.md).
"""
import hashlib, os, sys

REL = os.path.join("sdkjs", "word", "sdk-all.js")
TAG = "XR-RTL-TABLES"
LF, CRLF = chr(10), chr(13) + chr(10)

# (name, anchor, replacement). Every replacement carries /*XR-RTL-TABLES:<name>*/ exactly once.
EDITS = [
    ("enum",
     "\ttblCaption: 17,\n\ttblDescription: 18,\n\tTableIndTwips: 19,\n\tTableCellSpacingTwips: 20,\n\ttblOverlap: 21\n};\n",
     "\ttblCaption: 17,\n\ttblDescription: 18,\n\tTableIndTwips: 19,\n\tTableCellSpacingTwips: 20,\n\ttblOverlap: 21,\n"
     "\tbidiVisual: 22 /*XR-RTL-TABLES:enum - x2t's c_oSerProp_tblPrType::bidiVisual (w:bidiVisual)*/\n};\n"
     "window[\"__xrRtlTables\"] = \"1\"; /*XR-RTL-TABLES:marker - the running editor says the fix is in*/\n"),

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
     "\t\tif (null != tblPr.BidiVisual) /*XR-RTL-TABLES:write*/\n"
     "\t\t{\n"
     "\t\t\tthis.bs.WriteItem(c_oSerProp_tblPrType.bidiVisual, function(){oThis.memory.WriteBool(tblPr.BidiVisual);});\n"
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
]

# word/sdk-all.js of the pinned package (scripts/editors.lock: ios-editors-21.0.zip, SHA-256 38be0a1e...):
# SHA-256 before -> after this script. Both orders are recorded: straight from the zip, and after
# scripts/patch_field_ap_ios.py (assemble_web.sh runs that one first).
KNOWN = {
    # word/sdk-all.js straight from ios-editors-21.0.zip (29763487 bytes, CRLF line ends)
    "5a9d36b03a1b288c19ca231947602cd75b6f6ea8612daa9d29e0d4c8e2d87604":
        "fc53a9e054bc733986f6f5df8f5bc3c1870b11ee982816ce53c79ec9ae9e0226",
    # ... after scripts/patch_field_ap_ios.py (the order of scripts/assemble_web.sh, iOS and Android)
    "29849877f54416f162966cdc52af8ae5e973d1b897098dcb570aeb8503e5bd7d":
        "0b59259bb855559dc53c36fd49232a89b387f42d31ea7e3cc067be7e65d8f633",
}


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
    print("patch_rtl_tables: F-005 right-to-left tables (w:bidiVisual) kept through open -> save: %d edits in "
          "word/sdk-all.js (SHA-256 %s -> %s%s)" % (len(EDITS), before[:16], after[:16],
                                                   ", as recorded" if want else ", input not in KNOWN"))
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
    after = sha(s)
    if bad:
        print("error: F-005 fix NOT installed in %s: edits missing or repeated %s (scripts/assemble_web.sh must run "
              "scripts/patch_rtl_tables.py)" % (p, bad))
        return 1
    if KNOWN and after not in KNOWN.values():
        print("note: patched word/sdk-all.js SHA-256 %s is not one of the recorded results (editors package changed?)"
              % after)
    print("patch_rtl_tables --verify: F-005 fix installed (%d/%d edits, word/sdk-all.js SHA-256 %s)"
          % (len(m), len(EDITS), after))
    return 0


if __name__ == "__main__":
    a = sys.argv[1:]
    if len(a) == 2 and a[0] == "--verify":
        sys.exit(verify(a[1]))
    if len(a) == 1 and not a[0].startswith("-"):
        sys.exit(apply(a[0]))
    raise SystemExit(__doc__)
