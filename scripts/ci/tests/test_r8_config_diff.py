"""Self-tests of scripts/release/r8_config_diff.py (release.yml: the smoke's ciSmoke build must run R8 with exactly
the release build's rules). python3 -m unittest discover -s scripts/ci/tests -v   (build.yml job ci-hygiene)"""
import pathlib
import sys
import unittest

HERE = pathlib.Path(__file__).resolve()
sys.path.insert(0, str(HERE.parents[2] / 'release'))
import r8_config_diff as d  # noqa: E402


def conf(variant, extra_app='', aapt='-keep class com.xrero.office.MainActivity { <init>(); }'):
    return f'''# The proguard configuration file for the following section is /w/app/build/intermediates/default_proguard_files/global/proguard-android-optimize.txt-9.5.3
-allowaccessmodification
-keepattributes *Annotation*
# End of content from /w/app/build/intermediates/default_proguard_files/global/proguard-android-optimize.txt-9.5.3
# The proguard configuration file for the following section is /w/app/proguard-release.pro
-keepclassmembers class * {{ @android.webkit.JavascriptInterface <methods>; }}
{extra_app}
# End of content from /w/app/proguard-release.pro
# The proguard configuration file for the following section is /w/app/build/intermediates/aapt_proguard_file/{variant}/process{variant.capitalize()}Resources/aapt_rules.txt
{aapt}
# End of content from /w/app/build/intermediates/aapt_proguard_file/{variant}/process{variant.capitalize()}Resources/aapt_rules.txt
# The proguard configuration file for the following section is /w/files/build/intermediates/consumer_proguard_dir/release/exportReleaseConsumerProguardFiles/lib0/proguard.txt
-keep class com.xrero.office.files.XreroDocumentsProvider
# End of content from /w/files/build/intermediates/consumer_proguard_dir/release/exportReleaseConsumerProguardFiles/lib0/proguard.txt
-printconfiguration /w/app/build/outputs/mapping/{variant}/configuration.txt
'''


class R8ConfigDiff(unittest.TestCase):
    def test_same_rules_pass_even_with_other_manifest_keeps(self):
        a = conf('release')
        b = conf('ciSmoke', aapt='-keep class com.xrero.office.cismoke.CiSmokeActivity { <init>(); }')
        self.assertEqual(d.diff(a, b), [])

    def test_an_extra_keep_fails(self):
        # what ciRelease does: proguard-ci.pro's broad keeps (here inside a section of the same file for the message)
        a = conf('release')
        b = conf('ciSmoke', extra_app='-keep class kotlin.** { *; }')
        out = d.diff(a, b)
        self.assertTrue(out)
        self.assertIn('    + -keep class kotlin.** { *; }', out)

    def test_an_extra_rule_file_fails(self):
        a = conf('release')
        b = conf('ciSmoke') + ('# The proguard configuration file for the following section is /w/app/proguard-ci.pro\n'
                               '-keep class com.xrero.office.webview.WebViewGate { *; }\n'
                               '# End of content from /w/app/proguard-ci.pro\n')
        self.assertTrue(any('proguard-ci.pro' in x for x in d.diff(a, b)))

    def test_a_release_only_rule_fails(self):
        # the proof the finding asked for: a rule only in proguard-release.pro of ONE build
        a = conf('release', extra_app='-assumenosideeffects class com.xrero.office.bridge.HostBridge { void install(...); }')
        self.assertTrue(d.diff(a, conf('ciSmoke')))


if __name__ == '__main__':
    unittest.main()
