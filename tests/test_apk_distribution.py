"""Check the built bridge APK without a device or third-party Python packages.

Set APK_PATH to inspect a specific variant; defaults to the release APK if present,
otherwise falls back to the debug APK.
"""

import os
from pathlib import Path
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[1]
RELEASE_APK = ROOT / "bridge/build/outputs/apk/release/bridge-release.apk"
DEBUG_APK = ROOT / "bridge/build/outputs/apk/debug/bridge-debug.apk"
APK = Path(os.environ.get("APK_PATH", RELEASE_APK if RELEASE_APK.is_file() else DEBUG_APK))


class ApkDistributionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.apk = zipfile.ZipFile(APK)
        cls.addClassCleanup(cls.apk.close)

    def test_project_mit_license_is_bundled(self):
        self.assertIn("assets/LICENSE", self.apk.namelist())
        expected = (ROOT / "LICENSE").read_bytes()
        self.assertIn(b"MIT License", expected)
        self.assertEqual(self.apk.read("assets/LICENSE"), expected)

    def test_upstream_attribution_is_bundled(self):
        self.assertIn("assets/THIRD_PARTY_NOTICES.md", self.apk.namelist())
        expected = (ROOT / "THIRD_PARTY_NOTICES.md").read_bytes()
        self.assertIn(b"Copyright (c) 2026 thoricelli", expected)
        self.assertEqual(
            self.apk.read("assets/THIRD_PARTY_NOTICES.md"), expected
        )

    def test_only_our_arm64_native_library_is_bundled(self):
        libraries = sorted(name for name in self.apk.namelist() if name.endswith(".so"))
        self.assertEqual(libraries, ["lib/arm64-v8a/libpico_probe.so"])

    def test_no_keys_or_private_evidence_are_bundled(self):
        for name in self.apk.namelist():
            with self.subTest(name=name):
                self.assertFalse(name.endswith((".keystore", ".jks", ".pem", ".p12")))
                self.assertFalse(name.startswith(("assets/evidence/", "assets/reference/")))


class WorkflowDistributionTest(unittest.TestCase):
    def test_release_workflow_builds_and_verifies_signed_non_debuggable_apk(self):
        workflow = (ROOT / ".github/workflows/android.yml").read_text(encoding="utf-8")
        self.assertIn(":bridge:assembleRelease", workflow)
        self.assertIn(":bridge:lintRelease", workflow)
        self.assertIn("BRIDGE_KEYSTORE_BASE64", workflow)
        self.assertIn("BRIDGE_KEYSTORE_PASSWORD", workflow)
        self.assertIn("application-debuggable", workflow)
        self.assertIn("PicoFacialBridge-${RELEASE_TAG}-arm64-v8a-release.apk", workflow)
        self.assertIn('rm -f "$RUNNER_TEMP/bridge-release.jks"', workflow)


if __name__ == "__main__":
    unittest.main()
