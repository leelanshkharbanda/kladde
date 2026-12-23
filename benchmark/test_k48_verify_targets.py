from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from k48_verify_targets import Rejected, signer, verify_release_parity


def app_xml(package, application="", profile="", permission="android.permission.CAMERA", provider=None,
            shortcut=None):
    authority = provider or package + ".share"
    if shortcut is None:
        shortcut = package == "com.kladde.app"
    metadata = '<meta-data android:name="android.app.shortcuts" />' if shortcut else ""
    return f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
    <uses-permission android:name="{permission}" />
    <permission android:name="{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" android:protectionLevel="signature" />
    <uses-permission android:name="{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
    <application android:allowBackup="false" {application}>
        {profile}
        <activity android:name="com.kladde.app.MainActivity" android:exported="true">{metadata}</activity>
        <provider android:authorities="{authority}" android:exported="false" />
    </application>
    </manifest>'''


class K48TargetVerificationTest(unittest.TestCase):
    def test_expected_only_overlay_and_role_package(self):
        release = app_xml("com.kladde.app")
        for role in ("trunk", "head"):
            package = f"com.kladde.app.k48bench.{role}"
            bench = app_xml(package, 'android:debuggable="false"', '<profileable android:shell="true" />')
            self.assertEqual(verify_release_parity(release, bench, role), package)

    def test_production_or_benchmark_manifest_changes_refuse(self):
        release = app_xml("com.kladde.app")
        proof = '<profileable android:shell="true" />'
        pkg = "com.kladde.app.k48bench.trunk"
        for wrong in (
            app_xml(pkg),
            app_xml(pkg, 'android:debuggable="true"', proof),
            app_xml(pkg, profile=proof, permission="android.permission.DUMP"),
            app_xml(pkg, profile=proof, provider="other.package.share"),
            app_xml(pkg, profile=proof, provider="com.kladde.app.share"),
            app_xml(pkg, profile=proof).replace(pkg + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
                                                "com.kladde.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"),
            app_xml(pkg, profile=proof, shortcut=True),
            app_xml(pkg, profile='<profileable android:shell="true" android:enabled="false" />'),
            app_xml("com.kladde.app", profile=proof),
        ):
            with self.subTest(wrong=wrong), self.assertRaises(Rejected):
                verify_release_parity(release, wrong, "trunk")
        with self.assertRaises(Rejected):
            verify_release_parity(app_xml("com.kladde.app", profile=proof), app_xml(pkg, profile=proof), "trunk")

    def test_ordinary_debug_signer_and_not_any_arbitrary_cert(self):
        digest = "f" * 64
        fmt = f"Signer #1 certificate DN: CN=Android Debug, O=Android, C=US\nSigner #1 certificate SHA-256 digest: {digest}"
        v37 = fmt.replace("Signer #1", "V2 Signer:")
        for actual in (fmt, v37):
            with patch("k48_verify_targets.subprocess.run", return_value=SimpleNamespace(stdout=actual)) as cmd:
                self.assertEqual(signer(Path("apksigner"), Path("head.apk")), digest)
                self.assertEqual(cmd.call_args.args[0], ["apksigner", "verify", "--print-certs", "head.apk"])
        for wrong in (fmt.replace("Android Debug", "Other"), v37 + "\n" + fmt,
                      v37.replace("V2 Signer: certificate SHA", "V3 Signer: certificate SHA")):
            with patch("k48_verify_targets.subprocess.run", return_value=SimpleNamespace(stdout=wrong)):
                with self.assertRaises(Rejected):
                    signer(Path("apksigner"), Path("head.apk"))
