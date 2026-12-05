"""Self-tests for tools/release/check_aab.py: one positive bundle, then one negative bundle per gate."""
import contextlib
import io
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
sys.path.insert(0, HERE)

import aabfixture as fx  # noqa: E402
import check_aab  # noqa: E402


def write(path, text):
    with open(path, 'w', encoding='utf-8') as fh:
        fh.write(text)


class CheckAabTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.tmp.cleanup()

    def path(self, name):
        return os.path.join(self.tmp.name, name)

    def run_check(self, aab_bytes=None, args=(), **build_kw):
        p = self.path('app.aab')
        if aab_bytes is None:
            fx.build(p, **build_kw)
        else:
            with open(p, 'wb') as fh:
                fh.write(aab_bytes)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = check_aab.main([p, '--json', self.path('r.json')] + list(args))
        return code, out.getvalue()

    def assertFails(self, gate, code, out):
        self.assertEqual(code, 1, out)
        self.assertRegex(out, r'FAIL \[%s\]' % gate, out)

    # ---------------------------------------------------------------- positive

    def test_good_bundle_passes(self):
        code, out = self.run_check(asset_packs={'editors': 'install-time'},
                                   args=['--expect-asset-pack', 'editors=install-time', '--version-name', '21.0',
                                         '--version-code', '2100001', '--greater-than', '2100000'])
        self.assertEqual(code, 0, out)
        for gate in ('A-STRUCT', 'A-PACKAGE', 'A-SDK', 'A-VERSION', 'A-DEBUGGABLE', 'A-CLEARTEXT', 'A-PERMS',
                     'A-NATIVE', 'A-TESTSESSION', 'A-SIZE', 'A-ASSETPACK'):
            self.assertIn('PASS [%s]' % gate, out)
        self.assertIn('check_aab: PASS', out)

    def test_compiled_only_values_are_read(self):
        """aapt2 may leave the string value empty and keep only the compiled Primitive."""
        m = fx.manifest(compiled_only=True, debuggable=False)
        code, out = self.run_check(manifest_bytes=m)
        self.assertEqual(code, 0, out)
        self.assertIn('minSdkVersion 29', out)
        self.assertIn('21.0 (2100001)', out)

    def test_androidx_receiver_permission_is_allowed(self):
        perms = ('android.permission.INTERNET', 'com.xrero.office.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION')
        code, out = self.run_check(manifest_bytes=fx.manifest(permissions=perms))
        self.assertEqual(code, 0, out)

    def test_size_csv_under_limit(self):
        csv = self.path('size.csv')
        open(csv, 'w').write('MIN,MAX\n150000000,155000000\n')
        code, out = self.run_check(args=['--size-csv', csv])
        self.assertEqual(code, 0, out)
        self.assertIn('download 155.0 MB', out)

    def test_canary_finds_markers_in_citest_build(self):
        code, out = self.run_check(dex_strings=fx.DEFAULT_DEX_STRINGS + ('XR_TEST_SESSION',), args=['--canary'])
        self.assertEqual(code, 0, out)

    def test_bundletool_manifest_agreement(self):
        xml = ('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.xrero.office" '
               'android:versionCode="2100001" android:versionName="21.0"><uses-sdk android:minSdkVersion="29" '
               'android:targetSdkVersion="36"/><uses-permission android:name="android.permission.INTERNET"/>'
               '<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>'
               '<application android:label="Xrero Office"/></manifest>')
        p = self.path('dump.xml')
        write(p, xml)
        code, out = self.run_check(args=['--bundletool-manifest', p])
        self.assertEqual(code, 0, out)
        self.assertIn('PASS [A-PARSER]', out)

    # ---------------------------------------------------------------- negatives

    def test_not_a_zip(self):
        self.assertFails('A-STRUCT', *self.run_check(aab_bytes=b'not a zip'))

    def test_missing_bundle_config(self):
        self.assertFails('A-STRUCT', *self.run_check(omit=('BundleConfig.pb',)))

    def test_wrong_package(self):
        self.assertFails('A-PACKAGE', *self.run_check(manifest_bytes=fx.manifest(package='com.xrero.app')))

    def test_target_sdk_35(self):
        self.assertFails('A-SDK', *self.run_check(manifest_bytes=fx.manifest(target_sdk=35)))

    def test_min_sdk_26(self):
        self.assertFails('A-SDK', *self.run_check(manifest_bytes=fx.manifest(min_sdk=26)))

    def test_version_code_scheme(self):
        self.assertFails('A-VERSION', *self.run_check(manifest_bytes=fx.manifest(version_code=1)))

    def test_version_code_build_zero(self):
        self.assertFails('A-VERSION', *self.run_check(manifest_bytes=fx.manifest(version_code=2100000)))

    def test_version_name_mismatch(self):
        self.assertFails('A-VERSION', *self.run_check(manifest_bytes=fx.manifest(version_name='21.1'),
                                                      args=['--version-name', '21.0']))

    def test_version_not_greater_than_last_upload(self):
        self.assertFails('A-VERSION', *self.run_check(args=['--greater-than', '2100001']))

    def test_debuggable(self):
        self.assertFails('A-DEBUGGABLE', *self.run_check(manifest_bytes=fx.manifest(debuggable=True)))

    def test_debuggable_compiled_only(self):
        self.assertFails('A-DEBUGGABLE', *self.run_check(manifest_bytes=fx.manifest(debuggable=True,
                                                                                   compiled_only=True)))

    def test_test_only(self):
        self.assertFails('A-DEBUGGABLE', *self.run_check(manifest_bytes=fx.manifest(test_only=True)))

    def test_cleartext(self):
        self.assertFails('A-CLEARTEXT', *self.run_check(manifest_bytes=fx.manifest(cleartext=True)))

    def test_camera_permission(self):
        perms = ('android.permission.INTERNET', 'android.permission.CAMERA')
        self.assertFails('A-PERMS', *self.run_check(manifest_bytes=fx.manifest(permissions=perms)))

    def test_ad_id_permission(self):
        perms = ('android.permission.INTERNET', 'com.google.android.gms.permission.AD_ID')
        code, out = self.run_check(manifest_bytes=fx.manifest(permissions=perms))
        self.assertFails('A-PERMS', code, out)
        self.assertIn('AD_ID', out)

    def test_native_library(self):
        self.assertFails('A-NATIVE', *self.run_check(extra={'base/lib/arm64-v8a/libx2t.so': b'\x7fELF'}))

    def test_native_library_in_asset_pack(self):
        self.assertFails('A-NATIVE', *self.run_check(extra={'editors/assets/web/libfoo.so': b'\x7fELF'}))

    def test_test_session_in_dex(self):
        code, out = self.run_check(dex_strings=fx.DEFAULT_DEX_STRINGS + ('XR_TEST_SESSION',))
        self.assertFails('A-TESTSESSION', code, out)

    def test_test_session_in_secondary_dex(self):
        self.assertFails('A-TESTSESSION', *self.run_check(
            extra={'base/dex/classes2.dex': fx.dex(['Lcom/xrero/office/ci/XreroTestSession;'])}))

    def test_test_session_in_bridge_js(self):
        self.assertFails('A-TESTSESSION', *self.run_check(
            extra={'base/assets/web-android/xr-bridge-android.js': b'if (window.__xrTestSession) {}\n'}))

    def test_canary_without_markers_fails(self):
        self.assertFails('A-TESTSESSION', *self.run_check(args=['--canary']))

    def test_no_dex_cannot_prove_absence(self):
        self.assertFails('A-TESTSESSION', *self.run_check(omit=('base/dex/classes.dex',)))

    def test_size_over_limit(self):
        csv = self.path('size.csv')
        open(csv, 'w').write('MIN,MAX\n180000000,195000000\n')
        self.assertFails('A-SIZE', *self.run_check(args=['--size-csv', csv]))

    def test_size_proxy_over_limit(self):
        code, out = self.run_check(args=['--download-limit', '100'])
        self.assertFails('A-SIZE', code, out)
        self.assertIn('proxy', out)

    def test_asset_pack_missing(self):
        self.assertFails('A-ASSETPACK', *self.run_check(args=['--expect-asset-pack', 'editors=install-time']))

    def test_asset_pack_wrong_delivery(self):
        self.assertFails('A-ASSETPACK', *self.run_check(asset_packs={'editors': 'fast-follow'},
                                                        args=['--expect-asset-pack', 'editors=install-time']))

    def test_bundletool_manifest_disagreement(self):
        xml = ('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.xrero.office" '
               'android:versionCode="2100002" android:versionName="21.0"><uses-sdk android:minSdkVersion="29" '
               'android:targetSdkVersion="36"/><application/></manifest>')
        p = self.path('dump.xml')
        write(p, xml)
        self.assertFails('A-PARSER', *self.run_check(args=['--bundletool-manifest', p]))

    def test_proto_reader_negative_int(self):
        """int32 values are sign-extended to 10-byte varints on the wire."""
        m = fx.manifest(min_sdk=-1, compiled_only=True)
        root = check_aab.parse_proto_xml(m)
        self.assertEqual(check_aab.manifest_facts(root)['minSdk'], '-1')

    # ---------------------------------------------------------------- dependency native libraries (16 KB)

    GP = 'libandroidx.graphics.path.so'

    def test_allowed_dependency_library_16k_passes(self):
        code, out = self.run_check(extra={'base/lib/arm64-v8a/' + self.GP: fx.elf64([16384, 16384]),
                                          'base/lib/x86_64/' + self.GP: fx.elf64([65536])})
        self.assertEqual(code, 0, out)
        self.assertIn('PASS [A-NATIVE] only allow-listed dependency libraries', out)

    def test_allowed_dependency_library_4k_fails(self):
        code, out = self.run_check(extra={'base/lib/arm64-v8a/' + self.GP: fx.elf64([4096, 16384])})
        self.assertFails('A-NATIVE', code, out)
        self.assertIn('4096 < 16 KB', out)

    def test_32bit_abi_is_not_page_checked(self):
        code, out = self.run_check(extra={'base/lib/armeabi-v7a/' + self.GP: fx.elf64([4096])})
        self.assertEqual(code, 0, out)

    def test_allow_native_option(self):
        lib = {'base/lib/arm64-v8a/libnew.so': fx.elf64([16384])}
        self.assertFails('A-NATIVE', *self.run_check(extra=lib))
        code, out = self.run_check(extra=lib, args=['--allow-native', 'libnew.so'])
        self.assertEqual(code, 0, out)

    # ---------------------------------------------------------------- signing (G-signing)

    def test_signed_with_matching_certificate(self):
        import hashlib
        cert = fx.fake_certificate()
        fp = hashlib.sha256(cert).hexdigest()
        colons = ':'.join(fp[i:i + 2] for i in range(0, 64, 2)).upper()   # keytool style is accepted too
        code, out = self.run_check(extra=fx.signed_entries(cert),
                                   args=['--expect-signing', 'signed', '--cert-sha256', colons])
        self.assertEqual(code, 0, out)
        self.assertIn('PASS [A-SIGNING] upload certificate SHA-256 matches', out)

    def test_signed_with_other_certificate(self):
        import hashlib
        want = hashlib.sha256(fx.fake_certificate(b'the-real-upload-key')).hexdigest()
        self.assertFails('A-SIGNING', *self.run_check(extra=fx.signed_entries(fx.fake_certificate(b'someone-else')),
                                                      args=['--cert-sha256', want]))

    def test_expected_signed_but_unsigned(self):
        self.assertFails('A-SIGNING', *self.run_check(args=['--expect-signing', 'signed']))

    def test_expected_unsigned_but_signed(self):
        self.assertFails('A-SIGNING', *self.run_check(extra=fx.signed_entries(fx.fake_certificate()),
                                                      args=['--expect-signing', 'unsigned']))

    def test_unsigned_ci_bundle_passes(self):
        code, out = self.run_check(args=['--expect-signing', 'unsigned'])
        self.assertEqual(code, 0, out)

    # ---------------------------------------------------------------- --dex-only (APK canary)

    def run_apk(self, args=(), **kw):
        p = self.path('app-debug.apk')
        fx.apk(p, **kw)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = check_aab.main([p, '--dex-only'] + list(args))
        return code, out.getvalue()

    def test_debug_apk_canary_finds_marker(self):
        code, out = self.run_apk(['--canary'], dex_strings=fx.DEFAULT_DEX_STRINGS + ('XR_TEST_SESSION',))
        self.assertEqual(code, 0, out)

    def test_debug_apk_canary_without_marker_fails(self):
        self.assertFails('A-TESTSESSION', *self.run_apk(['--canary']))

    def test_release_apk_with_marker_fails(self):
        self.assertFails('A-TESTSESSION', *self.run_apk(dex_strings=fx.DEFAULT_DEX_STRINGS + ('XR_TEST_SESSION-local-token',)))

    def test_apk_native_library_fails(self):
        self.assertFails('A-NATIVE', *self.run_apk(extra={'lib/arm64-v8a/libfoo.so': b'\x7fELF'}))

    def test_apk_without_dex_only_is_not_a_bundle(self):
        p = self.path('app.apk')
        fx.apk(p)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = check_aab.main([p])
        self.assertEqual(code, 1)
        self.assertIn('--dex-only', out.getvalue())


if __name__ == '__main__':
    unittest.main()
