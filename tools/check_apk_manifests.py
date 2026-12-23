#!/usr/bin/env python3
"""Check the manifests packaged in the debug and release APKs."""

import subprocess
import sys
import xml.etree.ElementTree as ET


ANDROID = "{http://schemas.android.com/apk/res/android}"
APP_ID = "com.kladde.app"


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


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: check_apk_manifests.py <apkanalyzer>")

    apkanalyzer = sys.argv[1]
    for variant, filename, suffix in (
        ("debug", "app-debug.apk", ".debug"),
        ("release", "app-release-unsigned.apk", ""),
    ):
        apk = f"app/build/outputs/apk/{variant}/{filename}"
        manifest = ET.fromstring(subprocess.check_output([apkanalyzer, "manifest", "print", apk]))
        verify(manifest, APP_ID + suffix, debuggable=(variant == "debug"))
