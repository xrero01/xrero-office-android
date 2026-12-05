#!/usr/bin/env python3
"""Android App Bundle gate for Xrero Office for Android (release gates G-size, G-native, G-perms, G-testsession,
G-sdk, G-version, G-debuggable; plan §4, §5, §7.2).

Reads the .aab directly (it is a zip; the manifests inside are aapt2 protobuf XML, decoded here with a small
protobuf reader, no third-party code) and checks:

  A-STRUCT       the file is an app bundle: BundleConfig.pb + base/manifest/AndroidManifest.xml
  A-PACKAGE      package == com.xrero.office
  A-SDK          minSdkVersion == 29 (plan §1), targetSdkVersion == 36 (Play rule for new apps since 31 Aug 2026)
  A-VERSION      versionName "21.0" family and versionCode in the plan's scheme (2100001, 2100002, ...:
                 major*100000 + minor*1000 + build), optional exact / greater-than checks
  A-DEBUGGABLE   no android:debuggable="true", no android:testOnly="true"
  A-CLEARTEXT    no android:usesCleartextTraffic="true" (plan §4: cleartext off)
  A-PERMS        uses-permission names inside the allow-list {INTERNET, ACCESS_NETWORK_STATE} (plus AndroidX's
                 own signature permission <package>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION); AD_ID named
  A-NATIVE       no native code of Xrero's own: a *.so passes only if a dependency brings it, its file name is on the
                 allow-list (today libandroidx.graphics.path.so from Compose, as in scripts/gates/apk_report.py) and,
                 on arm64-v8a / x86_64, every ELF LOAD segment is aligned to >= 16 KB (Play's 16 KB page-size rule)
  A-TESTSESSION  the debug-only CI test session is not in the release build: none of the marker strings
                 (default XR_TEST_SESSION, ...) in any dex string table or in the shipped xr-*.js / *.html assets.
                 --canary inverts it for the ciTest build: the markers MUST be found (proves the grep still sees them)
  A-SIZE         download size <= 190 MB (from `bundletool get-size total` CSV, MAX column; without it the .aab
                 size is used as a conservative proxy); on-device (sum of uncompressed entries) > 450 MB is a warning
  A-ASSETPACK    optional: each --expect-asset-pack NAME=DELIVERY exists with that delivery type
  A-SIGNING      --expect-signing signed|unsigned|any, and with --cert-sha256 the jar-signature certificate's SHA-256
                 must equal the upload certificate fingerprint published in docs/SIGNING.md (G-signing)
--dex-only runs A-NATIVE, A-TESTSESSION and A-SIGNING on any zip (e.g. the debug APK for the --canary check).

Exit code: 0 = PASS (warnings allowed unless --strict), 1 = FAIL, 2 = unreadable input.
"""
import argparse
import fnmatch
import hashlib
import json
import os
import re
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile

ANDROID_NS = 'http://schemas.android.com/apk/res/android'
DIST_NS = 'http://schemas.android.com/apk/distribution'
PACKAGE = 'com.xrero.office'
MIN_SDK = 29
TARGET_SDK = 36
DOWNLOAD_LIMIT = 190 * 1000 * 1000          # decimal MB, the stricter reading of "190 MB"
ON_DEVICE_WARN = 450 * 1000 * 1000
ALLOWED_PERMISSIONS = ('android.permission.INTERNET', 'android.permission.ACCESS_NETWORK_STATE')
DEFAULT_MARKERS = ('XR_TEST_SESSION', 'XreroTestSession', 'xr-test-session', '__xrTestSession')
ASSET_TEXT_GLOBS = ('xr-*.js', '*.html', 'xr-*.json')
ASSET_TEXT_MAX = 8 * 1024 * 1024
# Native libraries a dependency may bring (same allow-list as scripts/gates/apk_report.py). Xrero has none of its own.
ALLOWED_NATIVE = {
    'libandroidx.graphics.path.so': 'androidx.graphics:graphics-path (Compose UI: Path iteration below API 34)',
}
ABI_64 = ('arm64-v8a', 'x86_64')
PAGE_16K = 16384


# ------------------------------------------------------------------ protobuf wire format (just enough for aapt2 XML)

def _varint(buf, i):
    shift = result = 0
    while True:
        if i >= len(buf):
            raise ValueError('truncated varint')
        b = buf[i]
        i += 1
        result |= (b & 0x7F) << shift
        if not b & 0x80:
            return result, i
        shift += 7
        if shift > 70:
            raise ValueError('varint too long')


def pb_fields(buf):
    """{field_number: [value, ...]}; varints as int, length-delimited as bytes, fixed32/64 as bytes."""
    out = {}
    i = 0
    while i < len(buf):
        key, i = _varint(buf, i)
        fn, wt = key >> 3, key & 7
        if wt == 0:
            v, i = _varint(buf, i)
        elif wt == 1:
            v, i = buf[i:i + 8], i + 8
        elif wt == 2:
            ln, i = _varint(buf, i)
            v, i = buf[i:i + ln], i + ln
            if i > len(buf):
                raise ValueError('truncated field %d' % fn)
        elif wt == 5:
            v, i = buf[i:i + 4], i + 4
        else:
            raise ValueError('unsupported wire type %d' % wt)
        out.setdefault(fn, []).append(v)
    return out


def _s(fields, n):
    v = fields.get(n)
    return v[0].decode('utf-8', 'replace') if v else ''


def _attr_value(fa):
    """XmlAttribute: 1 namespace_uri, 2 name, 3 value, 5 resource_id, 6 compiled_item (Item)."""
    val = _s(fa, 3)
    if val:
        return val
    item = pb_fields(fa[6][0]) if fa.get(6) else {}
    if item.get(7):                       # Primitive
        prim = pb_fields(item[7][0])
        if prim.get(6):                   # int_decimal_value (int32)
            v = prim[6][0]
            return str(v - (1 << 64) if v >= 1 << 63 else (v - (1 << 32) if v >= 1 << 31 else v))
        if prim.get(7):                   # int_hexadecimal_value
            return '0x%x' % prim[7][0]
        if prim.get(8):                   # boolean_value
            return 'true' if prim[8][0] else 'false'
        if 8 in prim:
            return 'false'
    if item.get(2):                       # String
        return _s(pb_fields(item[2][0]), 1)
    if item.get(3):                       # RawString
        return _s(pb_fields(item[3][0]), 1)
    if item.get(1):                       # Reference: 2 id, 3 name
        ref = pb_fields(item[1][0])
        return '@' + (_s(ref, 3) or '0x%08x' % (ref.get(2, [0])[0]))
    return ''


class Elem:
    def __init__(self, ns, name, attrs, children):
        self.ns, self.name, self.attrs, self.children = ns, name, attrs, children

    def get(self, name, ns=ANDROID_NS):
        return self.attrs.get((ns, name))

    def iter(self, name=None):
        if name is None or self.name == name:
            yield self
        for c in self.children:
            yield from c.iter(name)


def parse_proto_xml(buf):
    """aapt2 Resources.proto XmlNode -> Elem tree."""
    node = pb_fields(buf)
    if not node.get(1):
        raise ValueError('not an XmlNode with an element')
    return _elem(pb_fields(node[1][0]))


def _elem(f):
    attrs = {}
    for a in f.get(4, []):
        fa = pb_fields(a)
        attrs[(_s(fa, 1), _s(fa, 2))] = _attr_value(fa)
    kids = []
    for c in f.get(5, []):
        cn = pb_fields(c)
        if cn.get(1):
            kids.append(_elem(pb_fields(cn[1][0])))
    return Elem(_s(f, 2), _s(f, 3), attrs, kids)


def parse_plain_xml(text):
    """`bundletool dump manifest` output (plain XML) -> Elem tree, for the cross-check."""
    def conv(e):
        attrs = {}
        for k, v in e.attrib.items():
            m = re.match(r'\{(.*)\}(.*)', k)
            attrs[(m.group(1), m.group(2)) if m else ('', k)] = v
        m = re.match(r'\{(.*)\}(.*)', e.tag)
        return Elem(m.group(1) if m else '', m.group(2) if m else e.tag, attrs, [conv(c) for c in e])
    return conv(ET.fromstring(text))


def manifest_facts(root):
    sdk = next(root.iter('uses-sdk'), None)
    app = next(root.iter('application'), None)
    perms = sorted({p.get('name') or '' for tag in ('uses-permission', 'uses-permission-sdk-23')
                    for p in root.iter(tag)})
    return {
        'package': root.attrs.get(('', 'package'), ''),
        'versionCode': root.get('versionCode') or '',
        'versionName': root.get('versionName') or '',
        'minSdk': (sdk.get('minSdkVersion') if sdk else '') or '',
        'targetSdk': (sdk.get('targetSdkVersion') if sdk else '') or '',
        'debuggable': (app.get('debuggable') if app else '') or '',
        'testOnly': (app.get('testOnly') if app else '') or '',
        'usesCleartextTraffic': (app.get('usesCleartextTraffic') if app else '') or '',
        'permissions': perms,
    }


# ------------------------------------------------------------------ dex strings

def _uleb(buf, i):
    result = shift = 0
    while True:
        b = buf[i]
        i += 1
        result |= (b & 0x7F) << shift
        if not b & 0x80:
            return result, i
        shift += 7


def dex_strings(data):
    """All entries of the dex string table (MUTF-8 decoded leniently)."""
    if data[:4] != b'dex\n' or len(data) < 0x70:
        raise ValueError('not a dex file')
    size, off = struct.unpack_from('<II', data, 0x38)
    out = []
    for k in range(size):
        (soff,) = struct.unpack_from('<I', data, off + 4 * k)
        _n, j = _uleb(data, soff)
        end = data.index(b'\x00', j)
        out.append(data[j:end].decode('utf-8', 'replace'))
    return out


# ------------------------------------------------------------------ checks

class Result:
    def __init__(self):
        self.items = []

    def add(self, level, cid, msg):
        self.items.append({'level': level, 'id': cid, 'msg': msg})

    def ok(self, cid, msg):
        self.add('PASS', cid, msg)

    def fail(self, cid, msg):
        self.add('FAIL', cid, msg)

    def warn(self, cid, msg):
        self.add('WARN', cid, msg)

    def has_fail(self):
        return any(i['level'] == 'FAIL' for i in self.items)


def parse_size_csv(path):
    with open(path, encoding='utf-8') as fh:
        rows = [r.strip() for r in fh.read().splitlines() if r.strip()]
    if len(rows) < 2:
        raise ValueError('size CSV needs a header and a row')
    head = [h.strip().upper() for h in rows[0].split(',')]
    best = 0
    for r in rows[1:]:
        cells = [c.strip() for c in r.split(',')]
        if 'MAX' in head:
            best = max(best, int(cells[head.index('MAX')]))
        else:
            best = max(best, max(int(c) for c in cells if c.isdigit()))
    return best


def load_aligns(elf):
    """p_align of every PT_LOAD segment of an ELF file (32- or 64-bit, either byte order)."""
    if elf[:4] != b'\x7fELF':
        raise ValueError('not an ELF file')
    bits64 = elf[4] == 2
    end = '<' if elf[5] == 1 else '>'
    if bits64:
        (phoff,) = struct.unpack_from(end + 'Q', elf, 0x20)
        phentsize, phnum = struct.unpack_from(end + 'HH', elf, 0x36)
    else:
        (phoff,) = struct.unpack_from(end + 'I', elf, 0x1C)
        phentsize, phnum = struct.unpack_from(end + 'HH', elf, 0x2A)
    out = []
    for k in range(phnum):
        o = phoff + k * phentsize
        (p_type,) = struct.unpack_from(end + 'I', elf, o)
        if p_type == 1:  # PT_LOAD
            (align,) = struct.unpack_from(end + 'Q', elf, o + 48) if bits64 else struct.unpack_from(end + 'I', elf, o + 28)
            out.append(align)
    return out


def check_native(res, names, zf=None, allowed=ALLOWED_NATIVE):
    """Xrero has no native code of its own (plan §2.1). A dependency's library passes only by name (allow-list, the
    same one as scripts/gates/apk_report.py) and, on the 64-bit ABIs, only with every ELF LOAD segment aligned to
    >= 16 KB (Play's 16 KB page-size rule)."""
    so = [n for n in names if n.endswith('.so') or re.match(r'^([^/]+/)?lib/[^/]+/', n)]
    bad, ok = [], []
    for n in so:
        base = n.rsplit('/', 1)[-1]
        if base not in allowed:
            bad.append('%s (not in the native allow-list)' % n)
            continue
        m = re.search(r'(?:^|/)lib/([^/]+)/', n)
        abi = m.group(1) if m else ''
        if abi in ABI_64 and zf is not None:
            try:
                aligns = load_aligns(zf.read(n))
            except (ValueError, struct.error) as e:
                bad.append('%s (unreadable ELF: %s)' % (n, e))
                continue
            if not aligns or min(aligns) < PAGE_16K:
                bad.append('%s (LOAD alignment %s < 16 KB)' % (n, min(aligns) if aligns else 'none'))
                continue
        ok.append(n)
    if bad:
        res.fail('A-NATIVE', 'native files (plan §2.1: none of our own; dependencies only by allow-list + 16 KB): %s%s'
                 % ('; '.join(bad[:5]), ' …' if len(bad) > 5 else ''))
    elif ok:
        res.ok('A-NATIVE', 'only allow-listed dependency libraries, 16 KB-aligned on 64-bit: %s'
               % ', '.join(sorted({n.rsplit('/', 1)[-1] for n in ok})))
    else:
        res.ok('A-NATIVE', 'no native libraries')


DEX_RX = re.compile(r'^([^/]+/dex/[^/]+|classes\d*)\.dex$')


def check_testsession(res, zf, names, opts):
    markers = opts.marker or list(DEFAULT_MARKERS)
    hits, scanned_dex, scanned_txt = [], 0, 0
    for n in names:
        if DEX_RX.match(n):
            data = zf.read(n)
            scanned_dex += 1
            try:
                pool = dex_strings(data)
                hits += ['%s: "%s"' % (n, s[:60]) for s in pool for mk in markers if mk in s]
            except (ValueError, IndexError, struct.error):
                hits += ['%s (raw bytes): %s' % (n, mk) for mk in markers if mk.encode() in data]
        elif ('/assets/' in n or n.startswith('assets/')) and \
                any(fnmatch.fnmatch(n.rsplit('/', 1)[-1], g) for g in ASSET_TEXT_GLOBS):
            if zf.getinfo(n).file_size <= ASSET_TEXT_MAX:
                data = zf.read(n)
                scanned_txt += 1
                hits += ['%s: %s' % (n, mk) for mk in markers if mk.encode() in data]
    if scanned_dex == 0:
        res.fail('A-TESTSESSION', 'no dex files found, cannot prove the test session is absent')
    elif opts.canary:
        if hits:
            res.ok('A-TESTSESSION', 'canary: markers found as expected in the test-session build (%d hits)' % len(hits))
        else:
            res.fail('A-TESTSESSION', 'canary: markers %s NOT found in the test-session (debug) build: the grep would '
                                      'miss a leak; fix the marker list' % ', '.join(markers))
    elif hits:
        res.fail('A-TESTSESSION', 'test-session code in the release build: %s' % '; '.join(hits[:5]))
    else:
        res.ok('A-TESTSESSION', 'no test-session markers in %d dex / %d text assets' % (scanned_dex, scanned_txt))


def _der(buf, i):
    """One DER TLV at i: (tag, value_start, value_end)."""
    tag = buf[i]
    ln = buf[i + 1]
    j = i + 2
    if ln & 0x80:
        n = ln & 0x7F
        if n == 0 or n > 4:
            raise ValueError('unsupported DER length')
        ln = int.from_bytes(buf[j:j + n], 'big')
        j += n
    if j + ln > len(buf):
        raise ValueError('truncated DER')
    return tag, j, j + ln


def pkcs7_first_cert(buf):
    """DER bytes of the first certificate in a PKCS#7 SignedData block (META-INF/*.RSA|*.EC|*.DSA of a jar-signed
    bundle). SHA-256 of these bytes is the fingerprint keytool -printcert shows."""
    tag, s, e = _der(buf, 0)                       # ContentInfo SEQUENCE
    if tag != 0x30:
        raise ValueError('not a PKCS#7 ContentInfo')
    tag, s2, e2 = _der(buf, s)                     # contentType OID
    tag, s3, e3 = _der(buf, e2)                    # [0] EXPLICIT
    if tag != 0xA0:
        raise ValueError('no SignedData content')
    tag, s4, e4 = _der(buf, s3)                    # SignedData SEQUENCE
    i = s4
    while i < e4:
        tag, vs, ve = _der(buf, i)
        if tag == 0xA0:                            # certificates [0] IMPLICIT SET OF Certificate
            ctag, cs, ce = _der(buf, vs)
            return buf[vs:ce]
        i = ve
    raise ValueError('no certificate in the signature block')


def native_allow(opts):
    allowed = dict(ALLOWED_NATIVE)
    for n in opts.allow_native or []:
        allowed[n] = 'allowed on the command line'
    return allowed


def check_signing(res, zf, names, opts):
    blocks = [n for n in names if re.match(r'^META-INF/[^/]+\.(RSA|DSA|EC)$', n, re.I)]
    signed = bool(blocks) and 'META-INF/MANIFEST.MF' in names
    if opts.expect_signing == 'signed' and not signed:
        res.fail('A-SIGNING', 'expected a signed bundle (upload key), found no META-INF signature block')
        return
    if opts.expect_signing == 'unsigned' and signed:
        res.fail('A-SIGNING', 'expected an unsigned bundle, found %s' % ', '.join(blocks))
        return
    if opts.cert_sha256:
        if not signed:
            res.fail('A-SIGNING', 'no signature block to compare with the expected certificate')
            return
        want = re.sub(r'[^0-9a-f]', '', opts.cert_sha256.lower())
        try:
            got = hashlib.sha256(pkcs7_first_cert(zf.read(blocks[0]))).hexdigest()
        except (ValueError, IndexError) as e:
            res.fail('A-SIGNING', 'unreadable signature block %s: %s' % (blocks[0], e))
            return
        if got != want:
            res.fail('A-SIGNING', 'upload certificate SHA-256 %s does not match docs/SIGNING.md %s' % (got, want))
            return
        res.ok('A-SIGNING', 'upload certificate SHA-256 matches (%s…)' % got[:16])
        return
    res.ok('A-SIGNING', 'signed (%s)' % ', '.join(blocks) if signed else 'unsigned')


def version_scheme(code, name):
    m = re.match(r'^(\d+)\.(\d+)(?:\.\d+)?$', name or '')
    if not m:
        return 'versionName %r is not MAJOR.MINOR[.PATCH]' % name
    major, minor = int(m.group(1)), int(m.group(2))
    try:
        c = int(code)
    except ValueError:
        return 'versionCode %r is not an integer' % code
    if c // 1000 != major * 100 + minor or c % 1000 == 0:
        return ('versionCode %d does not follow the plan scheme for %s (%d%02d001..%d%02d999)'
                % (c, name, major, minor, major, minor))
    return None


def check(opts):
    res = Result()
    try:
        zf = zipfile.ZipFile(opts.aab)
    except (OSError, zipfile.BadZipFile) as e:
        res.fail('A-STRUCT', 'cannot open %s as a zip: %s' % (opts.aab, e))
        return res, {}
    with zf:
        return _check_zip(opts, res, zf)


def _check_zip(opts, res, zf):
    names = zf.namelist()
    if opts.dex_only:
        res.ok('A-STRUCT', 'dex-only mode (APK or bundle): native-library and test-session checks only')
        check_native(res, names, zf, native_allow(opts))
        check_testsession(res, zf, names, opts)
        check_signing(res, zf, names, opts)
        return res, {}
    if 'BundleConfig.pb' not in names or 'base/manifest/AndroidManifest.xml' not in names:
        res.fail('A-STRUCT', 'not an app bundle (needs BundleConfig.pb and base/manifest/AndroidManifest.xml); '
                             'for an APK use --dex-only')
        return res, {}
    res.ok('A-STRUCT', 'app bundle with modules: %s' % ', '.join(sorted({n.split('/')[0] for n in names if '/' in n})))
    try:
        root = parse_proto_xml(zf.read('base/manifest/AndroidManifest.xml'))
        facts = manifest_facts(root)
    except (ValueError, IndexError, KeyError) as e:
        res.fail('A-STRUCT', 'base manifest is not aapt2 protobuf XML: %s' % e)
        return res, {}

    if opts.bundletool_manifest:
        with open(opts.bundletool_manifest, encoding='utf-8') as fh:
            other = manifest_facts(parse_plain_xml(fh.read()))
        diff = {k: (facts[k], other[k]) for k in facts if facts[k] != other[k]}
        if diff:
            res.fail('A-PARSER', 'proto reader and bundletool disagree: %s' % diff)
        else:
            res.ok('A-PARSER', 'proto reader agrees with bundletool dump manifest on %d fields' % len(facts))

    # package / sdk / version
    if facts['package'] != opts.package:
        res.fail('A-PACKAGE', 'package %r, expected %s' % (facts['package'], opts.package))
    else:
        res.ok('A-PACKAGE', facts['package'])
    if facts['minSdk'] != str(opts.min_sdk):
        res.fail('A-SDK', 'minSdkVersion %r, plan says %d' % (facts['minSdk'], opts.min_sdk))
    else:
        res.ok('A-SDK', 'minSdkVersion %s' % facts['minSdk'])
    if facts['targetSdk'] != str(opts.target_sdk):
        res.fail('A-SDK', 'targetSdkVersion %r, Play requires %d' % (facts['targetSdk'], opts.target_sdk))
    else:
        res.ok('A-SDK', 'targetSdkVersion %s' % facts['targetSdk'])
    err = version_scheme(facts['versionCode'], facts['versionName'])
    if not err and opts.version_name and facts['versionName'] != opts.version_name:
        err = 'versionName %r, expected %r' % (facts['versionName'], opts.version_name)
    if not err and opts.version_code and facts['versionCode'] != str(opts.version_code):
        err = 'versionCode %s, expected %s' % (facts['versionCode'], opts.version_code)
    if not err and opts.greater_than and int(facts['versionCode']) <= opts.greater_than:
        err = 'versionCode %s must be greater than the last upload %d' % (facts['versionCode'], opts.greater_than)
    if err:
        res.fail('A-VERSION', err)
    else:
        res.ok('A-VERSION', '%s (%s)' % (facts['versionName'], facts['versionCode']))

    # debuggable / testOnly / cleartext
    bad = [k for k in ('debuggable', 'testOnly') if facts[k].lower() == 'true']
    if bad:
        res.fail('A-DEBUGGABLE', 'application has %s="true"' % '", "'.join(bad))
    else:
        res.ok('A-DEBUGGABLE', 'not debuggable, not testOnly')
    if facts['usesCleartextTraffic'].lower() == 'true':
        res.fail('A-CLEARTEXT', 'android:usesCleartextTraffic="true" (plan §4: cleartext off)')
    else:
        res.ok('A-CLEARTEXT', 'no cleartext flag')

    # permissions
    allowed = set(opts.allow_permission or ALLOWED_PERMISSIONS)
    allowed.add('%s.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION' % opts.package)
    extra = [p for p in facts['permissions'] if p not in allowed]
    if extra:
        why = ' (AD_ID: no advertising ID, plan §11.3)' if any(p.endswith('.AD_ID') for p in extra) else ''
        res.fail('A-PERMS', 'permissions outside the allow-list: %s%s' % (', '.join(extra), why))
    else:
        res.ok('A-PERMS', 'permissions: %s' % (', '.join(facts['permissions']) or 'none'))

    check_native(res, names, zf, native_allow(opts))
    check_testsession(res, zf, names, opts)
    check_signing(res, zf, names, opts)

    # size
    aab_size = os.path.getsize(opts.aab)
    on_device = sum(i.file_size for i in zf.infolist())
    if opts.size_csv:
        try:
            dl = parse_size_csv(opts.size_csv)
            src = 'bundletool get-size total MAX'
        except (OSError, ValueError) as e:
            res.fail('A-SIZE', 'unreadable size CSV: %s' % e)
            dl, src = None, ''
    else:
        dl, src = aab_size, '.aab size as proxy (pass --size-csv for the real download size)'
        res.warn('A-SIZE', 'no bundletool size CSV; using the .aab file size as a conservative proxy')
    if dl is not None:
        if dl > opts.download_limit:
            res.fail('A-SIZE', 'download %.1f MB > %.1f MB (%s)' % (dl / 1e6, opts.download_limit / 1e6, src))
        else:
            res.ok('A-SIZE', 'download %.1f MB <= %.1f MB (%s)' % (dl / 1e6, opts.download_limit / 1e6, src))
    if on_device > ON_DEVICE_WARN:
        res.warn('A-SIZE', 'on-device estimate %.1f MB > %.0f MB' % (on_device / 1e6, ON_DEVICE_WARN / 1e6))

    # asset packs
    packs = {}
    for n in names:
        m = re.match(r'^([^/]+)/manifest/AndroidManifest\.xml$', n)
        if m and m.group(1) != 'base':
            try:
                mr = parse_proto_xml(zf.read(n))
            except (ValueError, IndexError):
                continue
            mod = next(mr.iter('module'), None)
            dtype = mod.attrs.get((DIST_NS, 'type'), '') if mod else ''
            deliv = next(mr.iter('delivery'), None)
            kinds = [c.name for c in deliv.children] if deliv else []
            packs[m.group(1)] = {'type': dtype, 'delivery': kinds[0] if kinds else ''}
    for spec in opts.expect_asset_pack or []:
        name, _, want = spec.partition('=')
        got = packs.get(name)
        if not got:
            res.fail('A-ASSETPACK', 'asset pack %s missing (modules with manifests: %s)' % (name, ', '.join(packs) or 'none'))
        elif got['type'] != 'asset-pack' or (want and got['delivery'] != want):
            res.fail('A-ASSETPACK', 'module %s is type=%s delivery=%s, expected asset-pack %s'
                     % (name, got['type'], got['delivery'], want))
        else:
            res.ok('A-ASSETPACK', '%s: %s' % (name, got['delivery']))
    facts.update({'aab_bytes': aab_size, 'on_device_bytes': on_device, 'download_bytes': dl, 'asset_packs': packs})
    return res, facts


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    ap.add_argument('aab')
    ap.add_argument('--package', default=PACKAGE)
    ap.add_argument('--min-sdk', type=int, default=MIN_SDK)
    ap.add_argument('--target-sdk', type=int, default=TARGET_SDK)
    ap.add_argument('--version-name', help='exact versionName expected (e.g. 21.0)')
    ap.add_argument('--version-code', type=int, help='exact versionCode expected')
    ap.add_argument('--greater-than', type=int, help='versionCode must be greater than this (last upload)')
    ap.add_argument('--allow-permission', action='append', help='replace the permission allow-list (repeat)')
    ap.add_argument('--allow-native', action='append', metavar='LIBNAME.so',
                    help='add a dependency native library to the allow-list (reviewed change)')
    ap.add_argument('--marker', action='append', help='test-session marker string (repeat; replaces defaults)')
    ap.add_argument('--canary', action='store_true', help='ciTest build: markers MUST be present')
    ap.add_argument('--size-csv', help='output of `bundletool get-size total` (CSV with a MAX column)')
    ap.add_argument('--download-limit', type=int, default=DOWNLOAD_LIMIT, help='bytes (default 190e6)')
    ap.add_argument('--expect-asset-pack', action='append', metavar='NAME=DELIVERY',
                    help='e.g. editors=install-time')
    ap.add_argument('--bundletool-manifest', help='`bundletool dump manifest` output to cross-check the reader')
    ap.add_argument('--expect-signing', choices=('any', 'signed', 'unsigned'), default='any',
                    help='signed = upload-key signed bundle, unsigned = CI build before the owner signs it')
    ap.add_argument('--cert-sha256', help='expected SHA-256 of the upload certificate (docs/SIGNING.md)')
    ap.add_argument('--dex-only', action='store_true',
                    help='APK or bundle: only the native-library, test-session and signing checks')
    ap.add_argument('--strict', action='store_true', help='warnings fail too')
    ap.add_argument('--json', help='write the result as JSON here')
    opts = ap.parse_args(argv)
    if not os.path.isfile(opts.aab):
        print('ERROR: no such file %s' % opts.aab)
        return 2
    res, facts = check(opts)
    for i in res.items:
        print('%-4s [%s] %s' % (i['level'], i['id'], i['msg']))
    failed = res.has_fail() or (opts.strict and any(i['level'] == 'WARN' for i in res.items))
    print('check_aab: %s' % ('FAIL' if failed else 'PASS'))
    if opts.json:
        with open(opts.json, 'w', encoding='utf-8') as fh:
            json.dump({'pass': not failed, 'items': res.items, 'facts': facts}, fh, indent=1)
    return 1 if failed else 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
