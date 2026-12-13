"""Self-test of the matrix test module's own-process components (matrix/module).

    python3 -m unittest discover -s matrix -p "test_*.py" -v      (build.yml, checks)

A component of the test package declared with android:process runs in that package's OWN process, where only the
test APK's classes are on the class path. The test APK carries no Kotlin standard library (the app under test provides
it to the instrumentation, which runs in the app's process), so such a component must be Java. The Kotlin AnrProbe died
in onReceive with NoClassDefFoundError kotlin/jvm/internal/Intrinsics before it could block, and the scripted
"isn't responding" dialog never came up (matrix run 47928705571, api34-phone, 54df740).
"""
import pathlib
import re
import unittest
import xml.etree.ElementTree as ET

HERE = pathlib.Path(__file__).resolve().parent
MODULE = HERE / "module"
ANDROID = "{http://schemas.android.com/apk/res/android}"
KINDS = ("activity", "service", "receiver", "provider")


def namespace():
    m = re.search(r'namespace\s*=\s*"([\w.]+)"', (MODULE / "build.gradle.kts").read_text(encoding="utf-8"))
    return m.group(1)


def own_process_components():
    """(class name, process) of every component of the test module's manifest that runs in its own process"""
    app = ET.parse(MODULE / "src" / "main" / "AndroidManifest.xml").getroot().find("application")
    out = []
    for kind in KINDS:
        for c in app.findall(kind) if app is not None else []:
            proc = c.get(ANDROID + "process")
            if proc:
                name = c.get(ANDROID + "name")
                out.append((namespace() + name if name.startswith(".") else name, proc))
    return out


class OwnProcessComponents(unittest.TestCase):
    def test_the_scripted_anr_probe_runs_in_its_own_process(self):
        self.assertIn(("com.xrero.office.matrix.AnrProbe", ":anrprobe"), own_process_components())

    def test_own_process_components_are_java_without_kotlin(self):
        src = MODULE / "src" / "main" / "java"
        for cls, proc in own_process_components():
            rel = cls.replace(".", "/")
            kt, java = src / (rel + ".kt"), src / (rel + ".java")
            with self.subTest(component=cls, process=proc):
                self.assertFalse(kt.exists(), f"{kt.relative_to(HERE)}: a Kotlin component in its own process "
                                 f"({proc}) has no Kotlin standard library there (NoClassDefFoundError "
                                 f"kotlin/jvm/internal/Intrinsics, matrix run 47928705571) - write it in Java")
                self.assertTrue(java.exists(), f"no Java source for {cls} ({java.relative_to(HERE)})")
                self.assertNotRegex(java.read_text(encoding="utf-8"), r"(?m)^import\s+kotlin",
                                    f"{java.relative_to(HERE)} imports kotlin.*, which is not in its process")


if __name__ == "__main__":
    unittest.main()
