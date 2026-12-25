"""Exercise the build command with disposable wrapper and SDK inputs."""

from contextlib import redirect_stdout
from io import StringIO
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile

import check_apk_manifests


ROOT = Path(__file__).resolve().parents[1]


@unittest.skipIf(os.name == "nt", "The fixture uses a POSIX wrapper stub.")
class BuildPreflightTest(unittest.TestCase):
    def setUp(self):
        fixture = tempfile.TemporaryDirectory()
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        (self.root / "tools").mkdir()
        shutil.copy2(ROOT / "tools/build.py", self.root / "tools/build.py")
        shutil.copytree(ROOT / "gradle/wrapper", self.root / "gradle/wrapper")
        wrapper = self.root / "gradlew"
        wrapper.write_text("#!/bin/sh\nprintf 'wrapper invoked: %s\\n' \"$@\"\n")
        wrapper.chmod(0o755)
        self.sdk = self.root / "sdk"
        self.platform_jar = self.sdk / "platforms/android-37.0/android.jar"
        self.platform_jar.parent.mkdir(parents=True)
        with zipfile.ZipFile(self.platform_jar, "w") as jar:
            jar.writestr("AndroidManifest.xml", "synthetic SDK fixture")
        aapt2 = self.sdk / "build-tools/37.0.0/aapt2"
        aapt2.parent.mkdir(parents=True)
        aapt2.touch(mode=0o755)

    def build(self):
        return subprocess.run(
            [sys.executable, "tools/build.py", "--offline", ":app:assembleDebug"],
            cwd=self.root,
            env={**os.environ, "ANDROID_HOME": str(self.sdk)},
            capture_output=True,
            text=True,
        )

    def test_verified_inputs_report_before_wrapper_and_forward_arguments(self):
        result = self.build()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.splitlines(), [
            "Verified Gradle 9.4.1 wrapper and Android API 37 SDK (Build Tools 37.0.0).",
            "wrapper invoked: --offline",
            "wrapper invoked: :app:assembleDebug",
        ])

    def test_corrupt_wrapper_is_refused_before_execution(self):
        (self.root / "gradle/wrapper/gradle-wrapper.jar").write_bytes(b"not the pinned jar")
        result = self.build()
        self.assertEqual(result.returncode, 1)
        self.assertIn("checksum or distribution pin does not match", result.stderr)
        self.assertEqual(result.stdout, "")

    def test_changed_distribution_pin_is_refused_before_execution(self):
        properties = self.root / "gradle/wrapper/gradle-wrapper.properties"
        properties.write_text(properties.read_text().replace("9.4.1-bin", "9.4.0-bin"))
        result = self.build()
        self.assertEqual(result.returncode, 1)
        self.assertIn("checksum or distribution pin does not match", result.stderr)
        self.assertEqual(result.stdout, "")

    def test_missing_sdk_is_refused_before_execution(self):
        self.platform_jar.unlink()
        result = self.build()
        self.assertEqual(result.returncode, 1)
        self.assertIn("install \"platforms;android-37.0\"", result.stderr)
        self.assertEqual(result.stdout, "")


class PackagedManifestTest(unittest.TestCase):
    def verify_manifest(self, components="", debug=False):
        package = "com.kladde.app.debug" if debug else "com.kladde.app"
        manifest = ET.fromstring(f"""
            <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                      package="{package}" android:compileSdkVersion="37">
                <uses-sdk android:minSdkVersion="37" android:targetSdkVersion="37" />
                <application android:allowBackup="false" android:debuggable="{str(debug).lower()}">
                    <activity android:name="com.kladde.app.MainActivity" android:exported="true">
                        <intent-filter>
                            <action android:name="android.intent.action.MAIN" />
                            <category android:name="android.intent.category.LAUNCHER" />
                        </intent-filter>
                    </activity>
                    {components}
                </application>
            </manifest>
        """)
        with redirect_stdout(StringIO()):
            check_apk_manifests.verify(manifest, package, debuggable=debug)

    def test_release_rejects_debug_fixtures_even_when_not_launchers(self):
        for component in (
            '<activity android:name=".design.DesignCatalogActivity" android:exported="true" />',
            '<activity android:name="com.kladde.app.vault.VaultFixtureActivity" android:exported="false" />',
            '<activity-alias android:name=".FixtureAlias" android:targetActivity=".vault.VaultFixtureActivity" />',
        ):
            with self.subTest(component=component):
                with self.assertRaisesRegex(SystemExit, "no debug fixtures in release"):
                    self.verify_manifest(component)

    def test_release_retains_allowed_components(self):
        self.verify_manifest('<service android:name=".OrdinaryService" android:exported="false" />')

    def test_debug_manifest_can_contain_its_own_fixtures(self):
        self.verify_manifest(
            '<activity android:name="com.kladde.app.design.DesignCatalogActivity" android:exported="true" />'
            '<activity android:name="com.kladde.app.vault.VaultFixtureActivity" android:exported="false" />',
            debug=True,
        )

    def test_resolve_release_apk_prefers_signed_and_falls_back_to_unsigned(self):
        with tempfile.TemporaryDirectory() as tmp:
            release_dir = Path(tmp)
            signed = release_dir / "app-release.apk"
            unsigned = release_dir / "app-release-unsigned.apk"

            self.assertEqual(check_apk_manifests.resolve_release_apk(release_dir), unsigned)

            unsigned.write_bytes(b"unsigned")
            self.assertEqual(check_apk_manifests.resolve_release_apk(release_dir), unsigned)

            signed.write_bytes(b"signed")
            self.assertEqual(check_apk_manifests.resolve_release_apk(release_dir), signed)

            unsigned.unlink()
            self.assertEqual(check_apk_manifests.resolve_release_apk(release_dir), signed)

    def test_select_targets_supports_all_debug_and_release_variants(self):
        self.assertEqual(
            [v for v, _, _ in check_apk_manifests.select_targets("all")],
            ["debug", "release"],
        )
        self.assertEqual(
            [v for v, _, _ in check_apk_manifests.select_targets("debug")],
            ["debug"],
        )
        self.assertEqual(
            [v for v, _, _ in check_apk_manifests.select_targets("release")],
            ["release"],
        )

    def test_parse_args_defaults_to_all_and_accepts_variant_flag(self):
        default_args = check_apk_manifests.parse_args(["/usr/bin/apkanalyzer"])
        self.assertEqual(default_args.variant, "all")
        self.assertEqual(default_args.apkanalyzer, "/usr/bin/apkanalyzer")

        debug_args = check_apk_manifests.parse_args(["--variant", "debug", "/usr/bin/apkanalyzer"])
        self.assertEqual(debug_args.variant, "debug")
        self.assertEqual(debug_args.apkanalyzer, "/usr/bin/apkanalyzer")

