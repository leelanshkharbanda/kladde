"""Validate captured stock Android benchmark receipts offline; never operates a device."""

import argparse
import csv
from hashlib import sha256
import json
from pathlib import Path
import re
import statistics
import subprocess
import sys
import xml.etree.ElementTree as ET


ANDROID = "{http://schemas.android.com/apk/res/android}"
RECIPE_SHA = "9f3322f2c10b70498b7cc4a754e8e835d6430043e07c9d1ee149ced2656886df"
ROLES = ("trunk", "head")
SCREEN = "k48-fixed-feed-fling-v1"
MAX_RAW_BYTES = 1024 * 1024


class Rejected(ValueError):
    pass


def require(ok, reason):
    if not ok:
        raise Rejected(reason)


def field(value, pattern, label):
    require(isinstance(value, str) and re.fullmatch(pattern, value), f"invalid {label}")
    return value


def number(value, low, high, label):
    require(type(value) is int and low <= value <= high, f"invalid {label}")
    return value


def artifact(root, name, max_bytes):
    require(isinstance(name, str), "artifact name required")
    relative = Path(name)
    path = (root / relative).resolve()
    require(not relative.is_absolute() and path.is_relative_to(root) and path.is_file(),
            "artifact missing or outside receipt directory")
    require(0 < path.stat().st_size <= max_bytes, "artifact outside permitted size")
    return path


def hash_file(path):
    digest = sha256()
    with path.open("rb") as stream:
        for data in iter(lambda: stream.read(64 * 1024), b""):
            digest.update(data)
    return digest.hexdigest()


def manifest_package(xml, package):
    manifest = ET.fromstring(xml)
    app = manifest.find("application")
    require(manifest.tag == "manifest" and manifest.get("package") == package and app is not None,
            "APK package does not match the dedicated target")
    require(app.get(ANDROID + "debuggable", "false") == "false", "debuggable APK is not a target")
    profile = app.find("profileable")
    require(profile is not None and profile.get(ANDROID + "shell") == "true" and
            profile.get(ANDROID + "enabled", "true") == "true", "APK is not shell-profileable")


def launch_time(output, package, state):
    def matches(label):
        return re.findall(rf"^{label}:\s*([^\r\n]+)$", output, re.MULTILINE)

    require(matches("Status") == ["ok"] and matches("LaunchState") == [state], f"no observed {state} launch")
    component = matches("Activity")
    require(component == [package + "/com.kladde.app.MainActivity"], "wrong launched app")
    value = matches("TotalTime")
    require(len(value) == 1, "missing exact Android launch time")
    return number(int(value[0]), 1, 120_000, "Android launch milliseconds")


def frame_stats(output, package, period_ns):
    owners = re.findall(r"\*\* Graphics info for pid \d+ \[([^\]]+)\] \*\*", output)
    require(owners == [package], "no uniquely attributable app gfxinfo")
    sections = output.split("---PROFILEDATA---")
    require(len(sections) == 3, "expected one selected app window's frame history")
    reader = csv.DictReader(sections[1].strip().splitlines())
    required = {"Flags", "IntendedVsync", "FrameDeadline", "FrameInterval", "FrameCompleted"}
    require(reader.fieldnames and required <= set(reader.fieldnames), "required Android frame fields missing")
    records = list(reader)
    require(8 <= len(records) < 120, "missing, insufficient or possibly truncated frame history")
    durations = []
    deadlines = 0
    previous = 0
    for row in records:
        if int(row["Flags"]) != 0:
            continue
        intended = int(row["IntendedVsync"])
        deadline = int(row["FrameDeadline"])
        duration = int(row["FrameCompleted"]) - intended
        interval = int(row["FrameInterval"])
        require(intended > previous and intended < deadline < (1 << 62) and 0 < duration <= 2_000_000_000,
                "invalid or mixed frame window")
        require(abs(interval - period_ns) <= period_ns * 0.03, "unstable or wrong frame interval")
        previous = intended
        durations.append(duration)
        deadlines += int(intended + duration > deadline)
    require(len(durations) >= 8, "insufficient ordinary rendered frames")
    return {"hwui_frames": len(durations), "hwui_completion_past_deadline": deadlines,
            "hwui_flags_excluded": len(records) - len(durations),
            "hwui_median_completion_ms": statistics.median(durations) / 1_000_000}


def environment(sample, plan):
    require(sample["refresh_millihz"] == plan["refresh_millihz"] and
            sample["thermal_status"] == plan["thermal_status"] and
            sample["power"] == plan["power"], "changed refresh, thermal state or mains power")
    lo, hi = plan["battery_temp_tenths_c"]
    temperature = number(sample["battery_temp_tenths_c"], lo, hi, "sample battery temperature")
    return {"refresh_millihz": plan["refresh_millihz"], "thermal_status": plan["thermal_status"],
            "power": plan["power"], "battery_temp_tenths_c": temperature}


def analyze(root, index, apkanalyzer):
    root = root.resolve()
    plan = index["environment"]
    require(plan["api"] == 37 and plan["synthetic_isolated_emulator"] is True,
            "requires authorized isolated synthetic API 37 captures")
    avd = field(plan["avd"], r"kladde-k48-[a-z0-9][a-z0-9-]{2,40}", "AVD identity")
    hz = number(plan["refresh_millihz"], 30_000, 240_000, "locked refresh")
    number(plan["thermal_status"], 0, 2, "thermal range")
    require(plan["power"] in ("AC", "USB", "BATTERY"), "unrecorded power condition")
    low, high = plan["battery_temp_tenths_c"]
    number(low, 100, 500, "temperature lower bound")
    number(high, low, min(500, low + 30), "temperature upper bound")
    build = field(plan["android_build"], r"[A-Za-z0-9._:/+-]{12,200}", "Android build")
    require(index["scenario"] == SCREEN, "fixed captured feed scenario required")
    fixture = index["fixture"]
    require(fixture["recipe_sha256"] == RECIPE_SHA, "not the verified K48 synthetic recipe")
    path = artifact(root, fixture["file"], 96 * 1024 * 1024)
    field(path.name, r"K48-SYNTH-[A-Z0-9]{6,12}\.pgp", "synthetic archive name")
    fixture_hash = hash_file(path)
    require(fixture_hash == fixture["sha256"], "fixture bytes do not match")

    targets = {}
    for role in ROLES:
        target = index["targets"][role]
        package = f"com.kladde.app.k48bench.{role}"
        require(target["package"] == package and target["build_kind"] == "release-like-benchmark",
                "not a named dedicated release-like target")
        revision = field(target["revision"], r"[a-f0-9]{40}", "source revision")
        apk = artifact(root, target["apk"], 256 * 1024 * 1024)
        digest = hash_file(apk)
        require(digest == target["sha256"], "target APK digest mismatch")
        result = subprocess.run([apkanalyzer, "manifest", "print", apk], check=True, text=True,
                                capture_output=True, timeout=30)
        manifest_package(result.stdout, package)
        targets[role] = {"package": package, "revision": revision, "apk_sha256": digest}
    for key in ("revision", "apk_sha256"):
        require(targets["trunk"][key] != targets["head"][key], "both targets identify the same build")

    samples = index["samples"]
    require(len(samples) == 22, "requires one warmup pair and ten interleaved measured pairs")
    raw_seen = set()
    rows = []
    for position, sample in enumerate(samples):
        role = ROLES[position % 2]
        pair = position // 2
        require((sample["pair"], sample["role"], sample["warmup"]) == (pair, role, pair == 0),
                "samples must alternate trunk/head and mark exactly pair zero as warmup")
        target = targets[role]
        require(sample["fixture_sha256"] == fixture_hash and
                sample["installed_apk_before"] == sample["installed_apk_after"] == target["apk_sha256"] and
                sample["feed_anchor_confirmed"] is True, "different installed app/fixture or unconfirmed feed")
        before = environment(sample["before"], plan)
        after = environment(sample["after"], plan)
        captures, hashes = {}, {}
        for name in ("cold", "warm", "frames"):
            source = artifact(root, sample[name], MAX_RAW_BYTES)
            require(source not in raw_seen, "a raw capture was reused")
            raw_seen.add(source)
            payload = source.read_bytes()
            require(0 < len(payload) <= MAX_RAW_BYTES, "raw capture changed or too large")
            captures[name] = payload.decode("utf-8")
            hashes[name] = sha256(payload).hexdigest()
        package = target["package"]
        rows.append({"pair": pair, "role": role, "warmup": pair == 0,
                     "evidence_sha256": hashes, "before": before, "after": after,
                     "android_reported_cold_activity_ms": launch_time(captures["cold"], package, "COLD"),
                     "android_reported_warm_activity_ms": launch_time(captures["warm"], package, "WARM"),
                     **frame_stats(captures["frames"], package, 1_000_000_000_000 / hz)})

    summary = {}
    for role in ROLES:
        measured = [row for row in rows if row["role"] == role and not row["warmup"]]
        count = sum(row["hwui_frames"] for row in measured)
        misses = sum(row["hwui_completion_past_deadline"] for row in measured)
        summary[role] = {name: statistics.median(row[name] for row in measured) for name in (
            "android_reported_cold_activity_ms", "android_reported_warm_activity_ms",
            "hwui_median_completion_ms",
        )}
        summary[role]["hwui_completion_past_deadline_fraction"] = misses / count
        summary[role]["hwui_frames"] = count

    regression_flags = [name for name in ("android_reported_cold_activity_ms",
                                          "android_reported_warm_activity_ms", "hwui_median_completion_ms")
                        if summary["head"][name] > 1.10 * summary["trunk"][name]]
    return {"type": "stock-android-supplemental-receipts-not-k48-acceptance",
            "fixture_sha256": fixture_hash, "targets": targets, "avd": avd, "android_build": build,
            "scenario": SCREEN, "environment": {"api": 37, "refresh_millihz": hz,
                "thermal_status": plan["thermal_status"], "power": plan["power"],
                "battery_temp_tenths_c": [low, high]}, "samples": rows, "descriptive_medians": summary,
            "comparable_median_regression_flags_over_10_percent": regression_flags}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("receipt", type=Path)
    parser.add_argument("--apkanalyzer", required=True, type=Path)
    args = parser.parse_args()
    try:
        index = args.receipt.resolve(strict=True)
        require(0 < index.stat().st_size <= MAX_RAW_BYTES, "receipt index outside permitted size")
        data = json.loads(index.read_text(encoding="utf-8"))
        tool = args.apkanalyzer.resolve(strict=True)
        report = analyze(index.parent, data, tool)
    except Rejected as error:
        print(f"Receipt rejected: {error}", file=sys.stderr)
        return 1
    except (OSError, ValueError, KeyError, TypeError, AttributeError, ET.ParseError, subprocess.SubprocessError):
        print("Receipt rejected: missing or invalid input, or the APK inspector did not succeed", file=sys.stderr)
        return 1
    print(json.dumps(report, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
