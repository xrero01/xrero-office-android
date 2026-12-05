"""Builds small synthetic .aab files for the check_aab.py self-tests.

The manifest is written in the aapt2 protobuf XML format (Resources.proto XmlNode / XmlElement / XmlAttribute /
Item / Primitive), the dex files carry a real dex string table, so check_aab.py reads them exactly as it reads a
Gradle-built bundle. The CI job `aab-real-format` additionally checks the reader against aapt2 + d8 + bundletool
output (see .github/workflows/qa-gates-selftest.yml).
"""
import io
import struct
import zipfile

ANDROID_NS = 'http://schemas.android.com/apk/res/android'
DIST_NS = 'http://schemas.android.com/apk/distribution'


def varint(n):
    if n < 0:
        n += 1 << 64
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def f_varint(fn, v):
    return varint(fn << 3) + varint(v)


def f_bytes(fn, b):
    if isinstance(b, str):
        b = b.encode('utf-8')
    return varint((fn << 3) | 2) + varint(len(b)) + b


def attr(name, value, ns=ANDROID_NS, prim=None, with_value=True):
    """prim: ('int', n) | ('bool', b) | None. with_value=False leaves the string value empty (compiled only)."""
    out = b''
    if ns:
        out += f_bytes(1, ns)
    out += f_bytes(2, name)
    if with_value and value is not None:
        out += f_bytes(3, str(value))
    if prim:
        kind, v = prim
        p = f_varint(6, v) if kind == 'int' else f_varint(8, 1 if v else 0)
        out += f_bytes(6, f_bytes(7, p))
    return out


def elem(name, attrs=(), children=(), ns=''):
    out = b''
    if ns:
        out += f_bytes(2, ns)
    out += f_bytes(3, name)
    for a in attrs:
        out += f_bytes(4, a)
    for c in children:
        out += f_bytes(5, f_bytes(1, c))      # child XmlNode{element}
    return out


def node(e):
    return f_bytes(1, e)


def manifest(package='com.xrero.office', version_code=2100001, version_name='21.0', min_sdk=29, target_sdk=36,
             permissions=('android.permission.INTERNET', 'android.permission.ACCESS_NETWORK_STATE'),
             debuggable=None, test_only=None, cleartext=None, compiled_only=False):
    wv = not compiled_only
    sdk = elem('uses-sdk', [attr('minSdkVersion', min_sdk, prim=('int', min_sdk), with_value=wv),
                            attr('targetSdkVersion', target_sdk, prim=('int', target_sdk), with_value=wv)])
    perms = [elem('uses-permission', [attr('name', p)]) for p in permissions]
    app_attrs = [attr('label', 'Xrero Office')]
    if debuggable is not None:
        app_attrs.append(attr('debuggable', 'true' if debuggable else 'false', prim=('bool', debuggable), with_value=wv))
    if test_only is not None:
        app_attrs.append(attr('testOnly', 'true' if test_only else 'false', prim=('bool', test_only), with_value=wv))
    if cleartext is not None:
        app_attrs.append(attr('usesCleartextTraffic', 'true' if cleartext else 'false', prim=('bool', cleartext),
                              with_value=wv))
    app = elem('application', app_attrs)
    root = elem('manifest', [attr('package', package, ns=''),
                             attr('versionCode', version_code, prim=('int', version_code), with_value=wv),
                             attr('versionName', version_name)],
                [sdk] + perms + [app])
    return node(root)


def asset_pack_manifest(name='editors', delivery='install-time', package='com.xrero.office'):
    deliv = elem('delivery', [], [elem(delivery, [], [], ns=DIST_NS)], ns=DIST_NS)
    mod = elem('module', [attr('type', 'asset-pack', ns=DIST_NS)], [deliv], ns=DIST_NS)
    root = elem('manifest', [attr('package', package, ns=''), attr('split', name, ns='')], [mod])
    return node(root)


def uleb(n):
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def dex(strings):
    """A minimal dex: header (0x70 bytes) + string_ids + string data. Enough for a string-table reader."""
    strings = sorted(set(strings))
    ids_off = 0x70
    data_off = ids_off + 4 * len(strings)
    data, offs = bytearray(), []
    for s in strings:
        offs.append(data_off + len(data))
        b = s.encode('utf-8')
        data += uleb(len(s)) + b + b'\x00'
    header = bytearray(0x70)
    header[0:8] = b'dex\n035\x00'
    struct.pack_into('<I', header, 0x20, 0x70 + 4 * len(strings) + len(data))   # file_size
    struct.pack_into('<I', header, 0x24, 0x70)                                   # header_size
    struct.pack_into('<I', header, 0x28, 0x12345678)                             # endian_tag
    struct.pack_into('<II', header, 0x38, len(strings), ids_off)
    return bytes(header) + b''.join(struct.pack('<I', o) for o in offs) + bytes(data)


DEFAULT_DEX_STRINGS = ('Lcom/xrero/office/MainActivity;', 'onCreate', 'https://xrero.com/office/api/login',
                       'Xrero Office')


def build(path=None, manifest_bytes=None, dex_strings=DEFAULT_DEX_STRINGS, extra=None, omit=(),
          asset_packs=None):
    """Write (or return the bytes of) a synthetic bundle. extra: {zip path: bytes}. asset_packs: {name: delivery}."""
    entries = {
        'BundleConfig.pb': f_bytes(1, f_bytes(1, '1.17.2')),
        'base/manifest/AndroidManifest.xml': manifest_bytes if manifest_bytes is not None else manifest(),
        'base/dex/classes.dex': dex(dex_strings),
        'base/resources.pb': b'',
        'base/assets/web-android/xr-bridge-android.js': b'window.XreroHost = window.XreroHost || {};\n',
    }
    for name, delivery in (asset_packs or {}).items():
        entries['%s/manifest/AndroidManifest.xml' % name] = asset_pack_manifest(name, delivery)
        entries['%s/assets/web/xr-host.js' % name] = b'/* xr-host */\n'
    entries.update(extra or {})
    for o in omit:
        entries.pop(o, None)
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, 'w', zipfile.ZIP_DEFLATED) as zf:
        for k, v in entries.items():
            zf.writestr(k, v)
    if path:
        with open(path, 'wb') as fh:
            fh.write(buf.getvalue())
    return buf.getvalue()


def der(tag, content):
    n = len(content)
    if n < 0x80:
        ln = bytes([n])
    else:
        b = n.to_bytes((n.bit_length() + 7) // 8, 'big')
        ln = bytes([0x80 | len(b)]) + b
    return bytes([tag]) + ln + content


def fake_certificate(seed=b'xrero-office-upload'):
    """A DER SEQUENCE standing in for an X.509 certificate (check_aab only hashes its bytes)."""
    return der(0x30, der(0x30, der(0x02, b'\x01') + der(0x04, seed * 8)) + der(0x30, der(0x06, b'\x2a\x86\x48')))


def pkcs7(cert):
    """PKCS#7 ContentInfo(SignedData) with one certificate, like META-INF/*.RSA written by jarsigner."""
    signed_data = der(0x30, der(0x02, b'\x01') + der(0x31, b'') +
                      der(0x30, der(0x06, bytes.fromhex('2a864886f70d010701'))) +
                      der(0xA0, cert) + der(0x31, b''))
    return der(0x30, der(0x06, bytes.fromhex('2a864886f70d010702')) + der(0xA0, signed_data))


def signed_entries(cert):
    return {'META-INF/MANIFEST.MF': b'Manifest-Version: 1.0\r\n\r\n',
            'META-INF/XREROUPL.SF': b'Signature-Version: 1.0\r\n\r\n',
            'META-INF/XREROUPL.RSA': pkcs7(cert)}


def apk(path, dex_strings=DEFAULT_DEX_STRINGS, extra=None):
    """An APK-shaped zip (root classes.dex), for --dex-only."""
    entries = {'AndroidManifest.xml': b'\x03\x00\x08\x00', 'classes.dex': dex(dex_strings), 'resources.arsc': b''}
    entries.update(extra or {})
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as zf:
        for k, v in entries.items():
            zf.writestr(k, v)


def elf64(aligns):
    """A little-endian ELF64 header with one PT_LOAD program header per alignment value."""
    phoff, phentsize = 64, 56
    head = bytearray(64)
    head[0:7] = b'\x7fELF\x02\x01\x01'
    struct.pack_into('<HHI', head, 16, 3, 183, 1)            # ET_DYN, EM_AARCH64, EV_CURRENT
    struct.pack_into('<Q', head, 0x20, phoff)
    struct.pack_into('<HHH', head, 0x34, 64, phentsize, len(aligns))
    ph = b''.join(struct.pack('<IIQQQQQQ', 1, 5, 0, 0, 0, 0, 0, a) for a in aligns)
    return bytes(head) + ph
