"""Exercise the build command with disposable wrapper and SDK inputs."""

from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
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
    def manifest_xml(self, components="", debug=False):
        package = "com.kladde.app.debug" if debug else "com.kladde.app"
        return f"""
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
        """

    def verify_manifest(self, components="", debug=False):
        package = "com.kladde.app.debug" if debug else "com.kladde.app"
        manifest = ET.fromstring(self.manifest_xml(components=components, debug=debug))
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

    def test_main_variant_selection_defaults_to_all_and_supports_debug_and_release(self):
        debug_xml = self.manifest_xml(debug=True).encode("utf-8")
        release_xml = self.manifest_xml(debug=False).encode("utf-8")
        debug_apk = Path("app/build/outputs/apk/debug/app-debug.apk")
        release_apk = Path("app/build/outputs/apk/release/app-release.apk")

        cases = (
            ("default", ["/fake/apkanalyzer"], [debug_apk, release_apk], True),
            ("all", ["--variant", "all", "/fake/apkanalyzer"], [debug_apk, release_apk], True),
            ("debug", ["--variant", "debug", "/fake/apkanalyzer"], [debug_apk], False),
            ("release", ["--variant", "release", "/fake/apkanalyzer"], [release_apk], True),
        )

        for label, argv, expected_apks, expects_release_lookup in cases:
            with self.subTest(mode=label):
                called_apks = []

                def fake_check_output(cmd):
                    self.assertEqual(cmd[:3], ["/fake/apkanalyzer", "manifest", "print"])
                    apk_path = Path(cmd[3])
                    called_apks.append(apk_path)
                    if apk_path == debug_apk:
                        return debug_xml
                    if apk_path == release_apk:
                        return release_xml
                    raise AssertionError(f"Unexpected APK path: {apk_path}")

                stdout = StringIO()
                with (
                    mock.patch.object(
                        check_apk_manifests,
                        "resolve_release_apk",
                        return_value=release_apk,
                    ) as resolve_mock,
                    mock.patch.object(
                        check_apk_manifests.subprocess,
                        "check_output",
                        side_effect=fake_check_output,
                    ),
                    redirect_stdout(stdout),
                ):
                    check_apk_manifests.main(argv)

                self.assertEqual(called_apks, expected_apks)
                if expects_release_lookup:
                    resolve_mock.assert_called_once_with()
                else:
                    resolve_mock.assert_not_called()

                output = stdout.getvalue()
                if debug_apk in expected_apks:
                    self.assertIn("com.kladde.app.debug: PASS:", output)
                else:
                    self.assertNotIn("com.kladde.app.debug:", output)
                if release_apk in expected_apks:
                    self.assertIn("com.kladde.app: PASS:", output)
                else:
                    self.assertNotIn("com.kladde.app: PASS:", output)

    def test_parse_args_rejects_unknown_variant(self):
        stderr = StringIO()
        with redirect_stderr(stderr), self.assertRaises(SystemExit) as ctx:
            check_apk_manifests.parse_args(["--variant", "staging", "/fake/apkanalyzer"])
        self.assertNotEqual(ctx.exception.code, 0)
        self.assertIn("invalid choice: 'staging'", stderr.getvalue())

