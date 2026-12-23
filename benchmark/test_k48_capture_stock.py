import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from types import SimpleNamespace

from test_k48_stock_receipts import frames, launch, manifest

from k48_capture_stock import (
    RECIPE_SHA, Rejected, SEED_COUNTS, Stock, assemble_capture_index, capture, fixture_pin, next_trial,
    stem_of, stock_environment, trial_order, write_json,
)

PACKAGE = "com.kladde.app.k48bench.trunk"
COMPONENT = PACKAGE + "/com.kladde.app.MainActivity"
CONFIG = {
    "environment": {"refresh_millihz": 60000},
    "feed": {"anchor_id": "equal-feed-anchor", "width_px": 1080, "height_px": 2400,
             "swipe": [530, 1850, 600, 180]},
}


class StockCaptureTest(unittest.TestCase):
    def test_seed_is_exact_and_complete(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            archive = root / "K48-SYNTH-CASE123.pgp"
            archive.write_bytes(b"fabricated fixture bytes, never a measurement")
            digest = hashlib.sha256(archive.read_bytes()).hexdigest()
            marker = "K48_SEED recipe=k48-disposable-v1 run=CASE123 bytes=" + str(archive.stat().st_size)
            marker += " archiveSha256=" + digest + " " + " ".join(f"{k}={v}" for k, v in SEED_COUNTS.items())
            log = root / "seed.log"
            plan = {"fixture": {"file": archive.name, "sha256": digest,
                                "recipe_sha256": RECIPE_SHA, "seed_log": log.name}}
            for bad in (marker, marker.replace("posts=10000", "posts=9999") + "\nOK (1 test)\n"):
                log.write_text(bad)
                with self.assertRaises(Rejected):
                    fixture_pin(root, plan)
            log.write_text(marker + "\nOK (1 test)\n")
            self.assertEqual(fixture_pin(root, plan), digest)
            archive.write_bytes(b"unrelated")
            with self.assertRaises(Rejected):
                fixture_pin(root, plan)

    def test_order_covers_one_warmup_and_ten_alternating_pairs(self):
        order = list(trial_order())
        self.assertEqual(len(order), 66)
        self.assertEqual(order[0], (0, "trunk", "cold"))
        self.assertEqual(order[3], (0, "head", "cold"))
        self.assertEqual(order[-1], (10, "head", "frames"))
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            (root / "captures").mkdir()
            self.assertEqual(next_trial(root), order[0])
            write_json(root / "captures" / "00-trunk-cold.json", {})
            self.assertEqual(next_trial(root), order[1])
            with self.assertRaises(FileExistsError):
                write_json(root / "captures" / "00-trunk-cold.json", {})
            with self.assertRaisesRegex(Rejected, "need all 66"):
                assemble_capture_index(root, {}, None)

    def test_full_assembly_delegates_to_real_canonical_analyzer(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            (root / "captures").mkdir()
            fixture = root / "K48-SYNTH-BENCH01.pgp"
            fixture.write_bytes(b"fabricated fixture; never an Android result")
            fhash = hashlib.sha256(fixture.read_bytes()).hexdigest()
            seed = root / "seed.log"
            seed.write_text(f"K48_SEED recipe=k48-disposable-v1 run=BENCH01 bytes={fixture.stat().st_size} "
                            f"archiveSha256={fhash} " +
                            " ".join(f"{key}={value}" for key, value in SEED_COUNTS.items()) + "\nOK (1 test)\n")
            limits = {"api": 37, "synthetic_isolated_emulator": True, "avd": "kladde-k48-authorized",
                      "android_build": "synthetic/host/test", "refresh_millihz": 60_000,
                      "thermal_status": 0, "power": "USB", "battery_temp_tenths_c": [310, 330]}
            observed = {**limits, "battery_temp_tenths_c": 320}
            targets = {}
            for which, role in enumerate(("trunk", "head"), 1):
                apk = root / f"{role}.apk"
                apk.write_bytes(bytes([which]))
                targets[role] = {"apk": apk.name, "package": f"com.kladde.app.k48bench.{role}",
                                 "sha256": hashlib.sha256(apk.read_bytes()).hexdigest(),
                                 "revision": str(which) * 40, "build_kind": "release-like-benchmark"}
            for ordinal, (pair, role, phase) in enumerate(trial_order(), 1):
                t = targets[role]
                raw = (root / "captures" / (stem_of(pair, role, phase) + ".txt"))
                raw.write_text(frames(t["package"]) if phase == "frames" else
                               launch(t["package"], phase.upper(), 700 if pair else 9999))
                write_json(raw.with_suffix(".json"), {
                    "type": "stock-anchor-only-not-k48-acceptance", "pair": pair, "role": role,
                    "warmup": pair == 0, "phase": phase, "fixture_sha256": fhash,
                    "installed_apk_before": t["sha256"], "installed_apk_after": t["sha256"],
                    "before": observed, "after": observed, "feed_anchor_confirmed": phase == "frames",
                    "started_utc_ns": ordinal * 100, "finished_utc_ns": ordinal * 100 + 1,
                    "raw": str(raw.relative_to(root)), "raw_sha256": hashlib.sha256(raw.read_bytes()).hexdigest(),
                })
            plan = {"scenario": "k48-fixed-feed-fling-v1", "targets": targets, "environment": limits,
                    "fixture": {"file": fixture.name, "sha256": fhash, "recipe_sha256": RECIPE_SHA,
                                "seed_log": seed.name}}
            with patch("k48_stock_receipts.subprocess.run") as p:
                p.side_effect = lambda args, **_: SimpleNamespace(stdout=manifest(targets[args[-1].stem]["package"]))
                result = assemble_capture_index(root, plan, Path("apkanalyzer"))
            self.assertEqual(result["type"], "stock-android-supplemental-receipts-not-k48-acceptance")
            self.assertEqual(result["descriptive_medians"]["head"]["android_reported_cold_activity_ms"], 700)
            self.assertTrue((root / "stock-index.json").is_file())
            raw.write_text("tampered raw")
            with self.assertRaisesRegex(Rejected, "changed or reused"):
                assemble_capture_index(root, plan, Path("apkanalyzer"))

    def test_conservative_stock_condition_parse(self):
        display = 'mBaseDisplayInfo=DisplayInfo{"x", displayId 0, renderFrameRate 60.000000, state ON}'
        battery = "USB powered: true\nAC powered: false\nWireless powered: false\ntemperature: 318\n"
        self.assertEqual(stock_environment(display, "Thermal Status: 1", battery),
                         dict(refresh_millihz=60000, thermal_status=1, power="USB", battery_temp_tenths_c=318))
        with self.assertRaises(Rejected):
            stock_environment(display + "\n" + display.replace("60.000000", "120.000000"),
                              "Thermal Status: 1", battery)
        with self.assertRaises(Rejected):
            stock_environment(display, "Thermal Status: 1", battery.replace("AC powered: false", "AC powered: true"))

    def test_disposable_scope_and_only_target_serial(self):
        def runner(command, **kwargs):
            self.assertEqual(command, ["adb", "-s", "emulator-5554", "shell", "getprop", "ro.hardware"])
            self.assertEqual(kwargs["env"]["ADB_SERVER_SOCKET"], "tcp:127.0.0.1:15000")
            return SimpleNamespace(returncode=0, stdout="ranchu\n", stderr="")
        base = dict(serial="emulator-5554", adb_socket="tcp:127.0.0.1:15000",
                    user_id=10, exclusive_synthetic_guest=True)
        for unsafe in (dict(serial="physical-X"), dict(user_id=0), dict(exclusive_synthetic_guest=False),
                       dict(adb_socket="tcp:example.test:15000")):
            with self.assertRaises(Rejected):
                Stock("adb", {**base, **unsafe}, runner)
        self.assertEqual(Stock("adb", base, runner).call("shell", "getprop", "ro.hardware"), "ranchu\n")

    def test_launch_uses_measured_android_state_not_shell_duration(self):
        class Device:
            user=10
            state="COLD"
            running=False
            def foreground(self, _): return False
            def call(self, *args, absent=False):
                if args == ("shell", "pidof", PACKAGE): return "314\n" if self.running else ""
                assert args == ("shell", "am", "start", "-W", "--user", "10", "-n", COMPONENT)
                return f"Status: ok\nLaunchState: {self.state}\nActivity: {COMPONENT}\nTotalTime: 511\n"
        d, saved = Device(), []
        self.assertEqual(capture(d, PACKAGE, "cold", CONFIG, None, saved.append),
                         {"android_reported_activity_ms": 511})
        d.running, d.state = True, "HOT"
        with self.assertRaisesRegex(Rejected, "no observed WARM"):
            capture(d, PACKAGE, "warm", CONFIG, None, saved.append)
        self.assertIn("HOT", saved[-1])

    def test_fling_requires_attestation_and_rechecks_foreground(self):
        class Device:
            calls = []
            def foreground(self, _): return True
            def call(self, *args):
                self.calls.append(args)
                if args == ("shell", "wm", "size"): return "Physical size: 1080x2400"
                if args[-1] == "framestats": return "fabricated validated HWUI frame example"
                return ""
        d = Device()
        with self.assertRaises(Rejected):
            capture(d, PACKAGE, "frames", CONFIG, None, lambda x: None)
        self.assertEqual(d.calls, [])
        with patch("k48_capture_stock.time.sleep"), patch("k48_capture_stock.frame_stats", return_value={"frames": 8}):
            self.assertEqual(capture(d, PACKAGE, "frames", CONFIG, "equal-feed-anchor", lambda x: None), {"frames": 8})
        self.assertEqual(d.calls, [
            ("shell","wm","size"), ("shell","dumpsys","gfxinfo",PACKAGE,"reset"),
            ("shell","input","swipe","530","1850","530","600","180"),
            ("shell","dumpsys","gfxinfo",PACKAGE,"framestats"),
        ])


if __name__ == "__main__":
    unittest.main()
