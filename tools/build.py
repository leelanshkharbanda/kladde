#!/usr/bin/env python3
"""Verify the pinned Android build inputs, then run the checked-in Gradle wrapper."""

import hashlib
import os
from pathlib import Path
import subprocess
import sys
import zipfile


GRADLE_VERSION = "9.4.1"
WRAPPER_SHA256 = "55243ef57851f12b070ad14f7f5bb8302daceeebc5bce5ece5fa6edb23e1145c"
WRAPPER_PROPERTIES_SHA256 = "032a71c92fc7f3c1cadf8880f0554b71aa6beb411f97ac253aa93932cb3784d5"
PLATFORM = "android-37.0"
BUILD_TOOLS = "37.0.0"


def main():
    root = Path(__file__).resolve().parents[1]
    wrapper_dir = root / "gradle/wrapper"
    jar = wrapper_dir / "gradle-wrapper.jar"
    properties = wrapper_dir / "gradle-wrapper.properties"
    if not jar.is_file() or not properties.is_file():
        raise SystemExit("Build preflight: restore the checked-in Gradle wrapper files.")
    if (
        hashlib.sha256(jar.read_bytes()).hexdigest() != WRAPPER_SHA256
        or hashlib.sha256(properties.read_text().encode()).hexdigest() != WRAPPER_PROPERTIES_SHA256
    ):
        raise SystemExit("Build preflight: Gradle wrapper checksum or distribution pin does not match.")

    sdk_home = os.environ.get("ANDROID_HOME")
    if not sdk_home:
        raise SystemExit("Build preflight: set ANDROID_HOME to your Android SDK directory.")
    sdk = Path(sdk_home)
    windows = os.name == "nt"
    platform_jar = sdk / "platforms" / PLATFORM / "android.jar"
    aapt2 = sdk / "build-tools" / BUILD_TOOLS / ("aapt2.exe" if windows else "aapt2")
    if not zipfile.is_zipfile(platform_jar) or not aapt2.is_file() or not os.access(aapt2, os.X_OK):
        raise SystemExit(f'Build preflight: install "platforms;{PLATFORM}" and "build-tools;{BUILD_TOOLS}" with sdkmanager.')

    print(f"Verified Gradle {GRADLE_VERSION} wrapper and Android API 37 SDK (Build Tools {BUILD_TOOLS}).", flush=True)
    wrapper = root / ("gradlew.bat" if windows else "gradlew")
    args = [str(wrapper), *sys.argv[1:]]
    os.chdir(root)
    if windows:
        return subprocess.call(args)
    os.execv(wrapper, args)


if __name__ == "__main__":
    sys.exit(main())
