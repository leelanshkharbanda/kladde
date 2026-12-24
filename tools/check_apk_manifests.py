#!/usr/bin/env python3
"""Check the manifests packaged in the debug and release APKs."""

import argparse
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


ANDROID = "{http://schemas.android.com/apk/res/android}"
APP_ID = "com.kladde.app"
VARIANT_CHOICES = ("all", "debug", "release")


def resolve_release_apk(release_dir=Path("app/build/outputs/apk/release")):
    release_dir = Path(release_dir)
    signed = release_dir / "app-release.apk"
    if signed.is_file():
        return signed
    return release_dir / "app-release-unsigned.apk"


def verify(manifest, package, debuggable):
    app = manifest.find("application")
    sdk = manifest.find("uses-sdk")
    if app is None or sdk is None:
        raise SystemExit(f"{package}: FAIL: missing application or SDK declaration")
    launchers = [
        activity.get(ANDROID + "name")
        for activity in app if activity.tag in ("activity", "activity-alias")
        if any(
            intent.find(f"action[@{ANDROID}name='android.intent.action.MAIN']") is not None
            and intent.find(f"category[@{ANDROID}name='android.intent.category.LAUNCHER']") is not None
            for intent in activity.findall("intent-filter")
        )
    ]
    permissions = {
        node.get(ANDROID + "name")
        for node in manifest
        if node.tag.startswith("uses-permission")
    }
    release_debug_permissions = {
        "android.permission.DUMP",
        "android.permission.READ_LOGS",
        "android.permission.SET_DEBUG_APP",
        "android.permission.WRITE_SECURE_SETTINGS",
    } & permissions

    checks = {
        "package ID": manifest.get("package") == package,
        "compile/min/target SDK": (
            manifest.get(ANDROID + "compileSdkVersion") == "37"
            and sdk.get(ANDROID + "minSdkVersion") == "37"
            and sdk.get(ANDROID + "targetSdkVersion") == "37"
        ),
        "debuggable flag": (app.get(ANDROID + "debuggable") == "true") == debuggable,
        "backup disabled": app.get(ANDROID + "allowBackup") == "false",
        "one launch activity": launchers == [f"{APP_ID}.MainActivity"],
    }
    if not debuggable:
        checks["no debug permissions in release"] = not release_debug_permissions
        debug_fixtures = {
            f"{APP_ID}.design.DesignCatalogActivity",
            f"{APP_ID}.vault.VaultFixtureActivity",
        }
        component_names = {
            package + name if name.startswith(".") else name
            for node in app
            if node.tag in ("activity", "activity-alias", "service", "provider", "receiver")
            for name in (node.get(ANDROID + "name"), node.get(ANDROID + "targetActivity"))
            if name is not None
        }
        checks["no debug fixtures in release"] = not (debug_fixtures & component_names)
    failures = [name for name, passed in checks.items() if not passed]
    if failures:
        raise SystemExit(f"{package}: FAIL: {', '.join(failures)}")
    print(f"{package}: PASS: {', '.join(checks)}")


def parse_args(argv=None):
    parser = argparse.ArgumentParser(
        description="Check the manifests packaged in the debug and/or release APKs.",
    )
    parser.add_argument("apkanalyzer", help="Path to the Android SDK apkanalyzer binary.")
    parser.add_argument(
        "--variant",
        choices=VARIANT_CHOICES,
        default="all",
        help="APK variant(s) to validate (default: all).",
    )
    return parser.parse_args(argv)


def select_targets(variant="all", apk_root=Path("app/build/outputs/apk")):
    apk_root = Path(apk_root)
    targets = {
        "debug": ("debug", apk_root / "debug" / "app-debug.apk", ".debug"),
        "release": ("release", resolve_release_apk(apk_root / "release"), ""),
    }
    if variant == "all":
        return (targets["debug"], targets["release"])
    if variant in targets:
        return (targets[variant],)
    raise ValueError(f"Unsupported variant: {variant}")


select_variants = select_targets


def main(argv=None):
    args = parse_args(argv)
    for variant, apk, suffix in select_targets(args.variant):
        manifest = ET.fromstring(
            subprocess.check_output([args.apkanalyzer, "manifest", "print", str(apk)])
        )
        verify(manifest, APP_ID + suffix, debuggable=(variant == "debug"))


if __name__ == "__main__":
    main()
