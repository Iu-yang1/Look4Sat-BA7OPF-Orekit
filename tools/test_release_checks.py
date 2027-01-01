"""Static checks for release wiring and resources; no Gradle or device execution."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent


class ReleaseCheckContracts(unittest.TestCase):
    def test_localized_credits_and_language_picker(self):
        resources = ROOT / "core/presentation/src/main/res"
        keys = {e.attrib["name"] for e in ET.parse(resources / "values/credits.xml").getroot()}
        self.assertTrue({"credit_maintainer", "credit_projects", "credit_license", "credit_original",
                         "credit_ba7opf", "credit_bh2vsq", "credit_bg7nta", "credit_ba7ndz",
                         "language_system", "language_app"} <= keys)
        for suffix in ("", "-es", "-ru", "-si", "-tr", "-uk", "-zh", "-b+zh+Hant"):
            entries = ET.parse(resources / ("values" + suffix) / "credits.xml").getroot()
            self.assertCountEqual(keys, [e.attrib["name"] for e in entries], suffix)
            for entry in entries:
                self.assertTrue(entry.text and entry.text.strip(), suffix)
                self.assertNotRegex(entry.text, r"[，。！？、：；（）【】《》“”‘’…—·]", suffix)
            self.assertIn("IC-705", entries.find("./string[@name='credit_ba7ndz']").text)
            self.assertIsNone(entries.find("./string[@name='credit_details']"), suffix)
            self.assertIsNone(entries.find("./string[@name='credit_work']"), suffix)

    def test_required_suites_are_not_omitted(self):
        script = (ROOT / "tools/check-release.ps1").read_text(encoding="utf-8")
        for module in ("ft4", "jtty", "settings", "logbook", "backup", "map", "radar", "selfcheck"):
            self.assertIn(f":feature:{module}:testDebugUnitTest", script)
        self.assertIn("run-rust-jni-host.ps1", script)
        self.assertIn("'--locked'", script)
        self.assertIn("$summary.skipped", script)

    def test_release_checks_precede_signing(self):
        text = (ROOT / ".github/workflows/release.yml").read_text(encoding="utf-8")
        self.assertLess(text.index("./tools/check-release.ps1"), text.index("- name: Prepare release signing"))
        self.assertIn(":app:lintRelease", text)

    def test_both_production_jni_contracts_run(self):
        script = (ROOT / "core/ft4-native/src/test/host/run-rust-jni-host.ps1").read_text(encoding="utf-8")
        self.assertIn("src/main/cpp/ft4_jni.cpp", script)
        self.assertIn("src/main/cpp/jtty_jni.cpp", script)
        self.assertIn("com.rtbishop.look4sat.core.ft4.Ft4JniHostTest", script)
        self.assertIn("com.rtbishop.look4sat.core.ft4.JttyJniHostTest", script)

    def test_rotation_does_not_relaunch_audio_activity(self):
        android = "{http://schemas.android.com/apk/res/android}"
        tree = ET.parse(ROOT / "app/src/main/AndroidManifest.xml")
        activity = next(item for item in tree.findall("./application/activity")
                        if item.get(android + "name") == ".MainActivity")
        self.assertIsNone(activity.get(android + "screenOrientation"))
        self.assertTrue({"orientation", "screenSize", "smallestScreenSize", "screenLayout"}.issubset(
            set(activity.get(android + "configChanges", "").split("|"))))

    def test_audio_errors_have_complete_language_resources(self):
        resources = ROOT / "core/presentation/src/main/res"
        baseline = ET.parse(resources / "values/audio_errors.xml").getroot()
        keys = {entry.attrib["name"] for entry in baseline}
        self.assertEqual(10, len(keys))
        for locale in ("values-es", "values-ru", "values-si", "values-tr", "values-uk",
                       "values-zh", "values-b+zh+Hant", "values-zh-rTW"):
            entries = list(ET.parse(resources / locale / "audio_errors.xml").getroot())
            self.assertEqual(keys, {entry.attrib["name"] for entry in entries}, locale)
            self.assertTrue(all(entry.text and entry.text.strip() for entry in entries), locale)


if __name__ == "__main__":
    unittest.main()
