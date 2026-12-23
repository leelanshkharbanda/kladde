"""Parser/eligibility tests only; fabricated samples are never benchmark evidence."""

from hashlib import sha256
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from k48_stock_receipts import analyze, frame_stats, launch_time, manifest_package, Rejected


def manifest(package, profile=True, debug=False):
    child = '<profileable android:shell="true"/>' if profile else ""
    return (f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">'
            f'<application android:debuggable="{str(debug).lower()}">{child}</application></manifest>')


def launch(package, state, duration):
    return (f"Status: ok\nLaunchState: {state}\n"
            f"Activity: {package}/com.kladde.app.MainActivity\nTotalTime: {duration}\n")


def frames(package, frame_interval=16_666_667):
    lines = [f"** Graphics info for pid 123 [{package}] **", "---PROFILEDATA---",
             "Flags,IntendedVsync,FrameDeadline,FrameInterval,FrameCompleted,"]
    for i in range(10):
        start = 240_000_000 + i * frame_interval
        end = start + (18_000_000 if i in (1, 8) else 10_000_000)
        lines.append(f"0,{start},{start + 15_000_000},{frame_interval},{end},")
    return "\n".join(lines + ["---PROFILEDATA---"])


class StockReceiptTests(unittest.TestCase):
    def test_requires_profileable_nondebuggable_exact_package(self):
        manifest_package(manifest("fixture"), "fixture")
        for xml in (manifest("fixture", profile=False), manifest("fixture", debug=True), manifest("other")):
            with self.assertRaises(Rejected):
                manifest_package(xml, "fixture")

    def test_warm_is_not_hot_wrong_target_is_not_launch_evidence(self):
        self.assertEqual(421, launch_time(launch("fixture", "WARM", 421), "fixture", "WARM"))
        with self.assertRaises(Rejected):
            launch_time(launch("fixture", "HOT", 42), "fixture", "WARM")
        with self.assertRaises(Rejected):
            launch_time(launch("other", "COLD", 421), "fixture", "COLD")

    def test_hwui_counts_and_rejects_another_app_or_refresh(self):
        value = frame_stats(frames("fixture"), "fixture", 16_666_667)
        self.assertEqual(10, value["hwui_frames"])
        self.assertEqual(2, value["hwui_completion_past_deadline"])
        with self.assertRaises(Rejected):
            frame_stats(frames("other"), "fixture", 16_666_667)
        with self.assertRaises(Rejected):
            frame_stats(frames("fixture", 8_333_333), "fixture", 16_666_667)

    def test_full_pairing_only_reports_medians_after_all_raw_inputs(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            fixture = root / "K48-SYNTH-TST123.pgp"
            fixture.write_bytes(b"synthetic parser bytes, not a real archive")
            fixture_sha = sha256(fixture.read_bytes()).hexdigest()
            environment = {"refresh_millihz": 60_000, "thermal_status": 0, "power": "USB",
                           "battery_temp_tenths_c": 320}
            targets, samples = {}, []
            for index, role in enumerate(("trunk", "head")):
                apk = root / (role + ".apk")
                apk.write_bytes(bytes([index]))
                targets[role] = {"package": f"com.kladde.app.k48bench.{role}", "apk": apk.name,
                                 "sha256": sha256(apk.read_bytes()).hexdigest(),
                                 "revision": str(index + 1) * 40, "build_kind": "release-like-benchmark"}
            for index in range(22):
                role = ("trunk", "head")[index % 2]
                target = targets[role]
                entry = {"before": environment.copy(), "after": environment.copy(), "pair": index // 2,
                         "warmup": index < 2, "role": role, "installed_apk_before": target["sha256"],
                         "installed_apk_after": target["sha256"], "fixture_sha256": fixture_sha,
                         "feed_anchor_confirmed": True}
                for key, text in (("cold", launch(target["package"], "COLD", 1 if index < 2 else 400)),
                                  ("warm", launch(target["package"], "WARM", 200)),
                                  ("frames", frames(target["package"]))):
                    name = f"{index}-{key}.txt"
                    (root / name).write_text(text, encoding="utf-8")
                    entry[key] = name
                samples.append(entry)
            data = {"environment": {**environment, "battery_temp_tenths_c": [310, 330], "api": 37,
                                    "synthetic_isolated_emulator": True, "avd": "kladde-k48-fixture",
                                    "android_build": "synthetic/test/build-1"},
                    "targets": targets, "samples": samples, "scenario": "k48-fixed-feed-fling-v1",
                    "fixture": {"file": fixture.name, "sha256": fixture_sha,
                                "recipe_sha256": "9f3322f2c10b70498b7cc4a754e8e835d6430043e07c9d1ee149ced2656886df"}}

            def mock_apk(args, **_):
                role = args[-1].stem
                return subprocess.CompletedProcess(args, 0, manifest(targets[role]["package"]))

            with patch("k48_stock_receipts.subprocess.run", side_effect=mock_apk):
                value = analyze(root, data, Path("apkanalyzer"))
                self.assertEqual("stock-android-supplemental-receipts-not-k48-acceptance", value["type"])
                self.assertEqual(400, value["descriptive_medians"]["head"]["android_reported_cold_activity_ms"])
                self.assertEqual(100, value["descriptive_medians"]["trunk"]["hwui_frames"])
                samples.pop()
                with self.assertRaises(Rejected):
                    analyze(root, data, Path("apkanalyzer"))


if __name__ == "__main__":
    unittest.main()
