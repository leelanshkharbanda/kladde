"""Compare each synthetic benchmark APK's packaged manifest with its own release."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

from k48_stock_receipts import Rejected, ROLES, hash_file, manifest_package, require

ANDROID = "{http://schemas.android.com/apk/res/android}"
APP = "com.kladde.app"
SHORTCUTS = f"meta-data[@{ANDROID}name='android.app.shortcuts']"


def description(node, package):
    def value(attr, text):
        if attr == "package":
            return "<applicationId>" if text == package else text
        if attr == ANDROID + "authorities":
            return ";".join("<applicationId>" + value[len(package):] if value.startswith(package + ".")
                            else value for value in text.split(";"))
        suffix = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        if node.tag in ("permission", "uses-permission") and attr == ANDROID + "name" and text == package + suffix:
            return "<applicationId>" + suffix
        return text

    attrs = tuple(sorted((attr, value(attr, text)) for attr, text in node.attrib.items()))
    children = tuple(sorted(description(child, package) for child in node))
    return node.tag, attrs, children


def verify_release_parity(base_xml, benchmark_xml, role):
    release = ET.fromstring(base_xml)
    benchmark = ET.fromstring(benchmark_xml)
    package = f"{APP}.k48bench.{role}"
    manifest_package(benchmark_xml, package)
    require(release.get("package") == APP, "release reference is not the production package")
    real_app = release.find("application")
    bench_app = benchmark.find("application")
    require(real_app is not None and bench_app is not None and real_app.find("profileable") is None,
            "release is missing or unexpectedly profileable")
    for app in (real_app, bench_app):
        require(app.get(ANDROID + "debuggable", "false") == "false" and
                app.get(ANDROID + "allowBackup") == "false",
                "debuggable or backup-enabled app")
        app.attrib.pop(ANDROID + "debuggable", None)  # explicitly false and absent are equivalent
    profiles = bench_app.findall("profileable")
    require(len(profiles) == 1, "expected one benchmark profile declaration")
    profile = profiles[0]
    require(profile.attrib == {ANDROID + "shell": "true"} and len(profile) == 0,
            "expected only shell profileability on the benchmark application")
    bench_app.remove(profile)
    for app, verdict in ((real_app, True), (bench_app, False)):
        main = [activity for activity in app.findall("activity")
                if activity.get(ANDROID + "name") in (APP + ".MainActivity", ".MainActivity")]
        require(len(main) == 1 and bool(main[0].findall(SHORTCUTS)) == verdict,
                "benchmark launcher shortcuts must not target the production app")
        for shortcut in main[0].findall(SHORTCUTS):
            main[0].remove(shortcut)
    require(description(release, APP) == description(benchmark, package),
            "benchmark modifies more than package identity, profileability and the launcher shortcut exclusion")
    return package


def manifest(compiler, apk):
    return subprocess.run([str(compiler), "manifest", "print", str(apk)], check=True,
                          capture_output=True, text=True, timeout=40).stdout


def signer(apksigner, apk):
    result = subprocess.run([str(apksigner), "verify", "--print-certs", str(apk)], check=True,
                            capture_output=True, text=True, timeout=40).stdout
    prefix = r"(Signer #\d+|V[234] Signer:)"
    names = re.findall(rf"^{prefix} certificate DN: (.+)$", result, re.M)
    digests = re.findall(rf"^{prefix} certificate SHA-256 digest: ([a-fA-F0-9]{{64}})$", result, re.M)
    require(len(names) == len(digests) == 1 and names[0][0] == digests[0][0] and
            "CN=Android Debug" in (part.strip() for part in names[0][1].split(",")),
            "benchmark APK must use the ordinary synthetic debug certificate")
    return digests[0][1].lower()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apkanalyzer", required=True, type=Path)
    parser.add_argument("--apksigner", required=True, type=Path)
    for role in ROLES:
        parser.add_argument(f"--{role}-release", required=True, type=Path)
        parser.add_argument(f"--{role}-benchmark", required=True, type=Path)
    args = parser.parse_args()
    try:
        targets = {}
        for role in ROLES:
            release = getattr(args, f"{role}_release")
            apk = getattr(args, f"{role}_benchmark")
            package = verify_release_parity(manifest(args.apkanalyzer, release),
                                            manifest(args.apkanalyzer, apk), role)
            targets[role] = {"package": package, "sha256": hash_file(apk),
                             "release_reference_sha256": hash_file(release),
                             "debug_certificate_sha256": signer(args.apksigner, apk)}
        require(targets["trunk"]["debug_certificate_sha256"] ==
                targets["head"]["debug_certificate_sha256"], "different synthetic signing identities")
        print(json.dumps({"type": "k48-local-artifact-preflight-not-device-evidence",
                          "targets": targets}, indent=2))
        return 0
    except (Rejected, ValueError, ET.ParseError, OSError, subprocess.SubprocessError) as failure:
        print(f"Target preflight failed: {failure}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
