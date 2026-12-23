"""Capture three stock Android anchors on an already-authorized synthetic K48 guest.

Never provisions, signs, installs, unlocks, changes settings or reads a journal.
Input, when explicitly enabled, is only an ordinary app launch or one feed swipe.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time

from k48_stock_receipts import (
    MAX_RAW_BYTES, RECIPE_SHA, ROLES, SCREEN, Rejected, analyze, artifact, environment, field,
    frame_stats, hash_file, launch_time, manifest_package, number, require,
)

PHASES = ("cold", "warm", "frames")
SEED_COUNTS = {
    "posts": "10000", "photos": "1000", "sourceThumbs": "1000", "sharedPhotos": "250",
    "people": "50", "clips": "125", "portableCompletedTranscripts": "63",
}


def read_json(root, name):
    return json.loads(artifact(root, name, MAX_RAW_BYTES).read_text())


def write_json(path, value):
    with path.open("x", encoding="utf-8") as out:
        json.dump(value, out, indent=2)
        out.write("\n")


def fixture_pin(root, plan):
    f = plan["fixture"]
    require(f["recipe_sha256"] == RECIPE_SHA, "wrong K48 recipe")
    src = artifact(root, f["file"], 96 * 1024 * 1024)
    seed = artifact(root, f["seed_log"], MAX_RAW_BYTES).read_text()
    field(src.name, r"K48-SYNTH-[A-Z0-9]{6,12}\.pgp", "synthetic archive filename")
    markers = re.findall(r"^K48_SEED ([^\r\n]+)$", seed, re.M)
    require(len(markers) == 1 and re.search(r"^OK \(1 test\)\s*$", seed, re.M),
            "need one successfully completed real K48 seed witness")
    pairs = [x.split("=", 1) for x in markers[0].split()]
    require(all(len(x) == 2 for x in pairs) and len(dict(pairs)) == len(pairs), "ambiguous seed witness")
    measured = dict(pairs)
    require(measured.get("recipe") == "k48-disposable-v1" and
            all(measured.get(k) == v for k, v in SEED_COUNTS.items()), "seed recipe/counts mismatch")
    run = field(measured.get("run"), r"[A-Z0-9]{6,12}", "seed run ID")
    digest = hash_file(src)
    require(src.name == f"K48-SYNTH-{run}.pgp" and
            f["sha256"] == measured.get("archiveSha256") == digest and
            measured.get("bytes") == str(src.stat().st_size), "archive/witness mismatch")
    return digest


def target_pin(root, plan, role, fixture_hash, apkanalyzer, runner=subprocess.run):
    t = plan["targets"][role]
    package = f"com.kladde.app.k48bench.{role}"
    require(t["package"] == package and t["build_kind"] == "release-like-benchmark",
            "not an independently provisioned dedicated target")
    field(t["revision"], r"[a-f0-9]{40}", "commit")
    apk = artifact(root, t["apk"], 256 * 1024 * 1024)
    digest = hash_file(apk)
    require(t["sha256"] == digest, "local target APK mismatch")
    result = runner([str(apkanalyzer), "manifest", "print", str(apk)], check=True,
                    text=True, capture_output=True, timeout=30)
    manifest_package(result.stdout, package)
    proof_name = t["restore_receipt"]
    proof = read_json(root, proof_name)
    require(proof["normal_restore_verified"] is True and
            proof["observed_published_posts"] == 10_000 and
            (proof["package"], proof["archive_sha256"], proof["app_sha256"]) ==
            (package, fixture_hash, digest), "missing or different ordinary restore proof")
    field(proof["cache_regime"], r"[a-z0-9-]{3,50}", "verified cache regime")
    field(proof["profile_id"], r"kladde-k48-[a-z0-9][a-z0-9-]{2,40}", "verified AVD")
    return package, digest, proof


def stock_environment(display, thermal, battery):
    rates = set()
    for line in display.splitlines():
        if re.search(r"DisplayInfo\{.*\bdisplayId 0\b", line):
            match = re.search(r"\brenderFrameRate ([0-9]+(?:\.[0-9]+)?)\b", line)
            if match:
                rates.add(round(float(match[1]) * 1000))
    require(len(rates) == 1, "no unique stock default-display render rate")
    statuses = re.findall(r"^\s*Thermal Status:\s*(\d+)\s*$", thermal, re.M)
    temps = re.findall(r"^\s*temperature:\s*(\d+)\s*$", battery, re.M)
    power = re.findall(r"^\s*(AC|USB|Wireless|Dock) powered:\s*(true|false)\s*$", battery, re.M)
    require(len(statuses) == len(temps) == 1 and len(dict(power)) == len(power) and
            {"AC", "USB", "Wireless"} <= dict(power).keys(), "missing stock thermal/battery state")
    powered = [name for name, on in power if on == "true"]
    require(powered in ([], ["AC"], ["USB"]), "ambiguous or unsupported power source")
    return {"refresh_millihz": next(iter(rates)), "thermal_status": int(statuses[0]),
            "power": powered[0] if powered else "BATTERY", "battery_temp_tenths_c": int(temps[0])}


class Stock:
    def __init__(self, adb, lease, runner=subprocess.run):
        self.adb = str(adb)
        self.serial = field(lease["serial"], r"emulator-[0-9]{4,5}", "isolated emulator serial")
        self.socket = field(lease["adb_socket"], r"tcp:127\.0\.0\.1:[0-9]{4,5}", "private loopback ADB socket")
        self.user = number(lease["user_id"], 1, 9999, "disposable secondary user")
        require(lease["exclusive_synthetic_guest"] is True, "exclusive synthetic guest not attested")
        self.runner = runner

    def call(self, *args, absent=False):
        result = self.runner([self.adb, "-s", self.serial, *args],
                             env={**os.environ, "ADB_SERVER_SOCKET": self.socket},
                             text=True, capture_output=True, timeout=45)
        require(result.returncode == 0 or absent and result.returncode == 1 and
                not result.stdout and not result.stderr, "stock command failed")
        return result.stdout

    def verify_guest(self, expected):
        require(expected["api"] == 37 and expected["synthetic_isolated_emulator"] is True,
                "not the approved API 37 guest")
        props = tuple(self.call("shell", "getprop", p).strip() for p in
                      ("ro.hardware", "ro.build.version.sdk", "sys.boot_completed", "ro.build.fingerprint"))
        require(props == ("ranchu", "37", "1", expected["android_build"]), "stock emulator/build not ready or mismatched")
        require(self.call("emu", "avd", "name").splitlines()[:1] == [expected["avd"]],
                "the emulator is not the named benchmark guest")
        require(self.call("shell", "am", "get-current-user").strip() == str(self.user), "wrong active user")
        require(self.call("shell", "settings", "get", "global", "airplane_mode_on").strip() == "1" and
                re.search(r"^\s*Active default network: none\s*$", self.call("shell", "dumpsys", "connectivity"), re.M),
                "the verified guest is not offline; refusing, not changing settings")

    def installed(self, package):
        result = self.call("shell", "pm", "path", "--user", str(self.user), package).splitlines()
        require(len(result) == 1 and result[0].startswith("package:"), "no unique installed benchmark APK")
        path = field(result[0][8:], r"/data/app/[A-Za-z0-9._~+/=-]+/base\.apk", "benchmark APK path")
        answer = self.call("shell", "sha256sum", path).strip().split()
        require(len(answer) == 2 and answer[1] == path, "unexpected stock installed hash output")
        return field(answer[0], r"[a-f0-9]{64}", "installed APK hash")

    def foreground(self, package):
        data = self.call("shell", "dumpsys", "activity", "top-resumed")
        return re.search(rf"\b{re.escape(package)}/com\.kladde\.app\.MainActivity\b", data) is not None

    def conditions(self):
        return stock_environment(*(self.call("shell", "dumpsys", name)
                                   for name in ("display", "thermalservice", "battery")))


def capture(stock, package, phase, plan, anchor, raw):
    if phase in ("cold", "warm"):
        require(anchor is None and not stock.foreground(package), "launch starts from the normal launcher")
        pids = stock.call("shell", "pidof", package, absent=True).strip()
        require((phase == "cold" and not pids) or
                (phase == "warm" and re.fullmatch(r"[1-9]\d*", pids) is not None),
                "wrong prior process state; prepare using ordinary approved fixture steps")
        output = stock.call("shell", "am", "start", "-W", "--user", str(stock.user),
                            "-n", package + "/com.kladde.app.MainActivity")
        raw(output)
        return {"android_reported_activity_ms": launch_time(output, package, phase.upper())}
    expected = plan["feed"]
    require(anchor == expected["anchor_id"] and stock.foreground(package),
            "need the ordinary, visibly verified synthetic feed anchor")
    width = number(expected["width_px"], 320, 4000, "display width")
    height = number(expected["height_px"], 480, 5000, "display height")
    require(stock.call("shell", "wm", "size").splitlines() == [f"Physical size: {width}x{height}"],
            "unexpected display geometry or override")
    x, y0, y1, duration = expected["swipe"]
    number(x, width // 5, width * 4 // 5, "swipe x")
    number(y0, height // 2, height * 4 // 5, "swipe start")
    number(y1, height // 5, y0 - height // 5, "swipe end")
    number(duration, 80, 350, "swipe duration")
    stock.call("shell", "dumpsys", "gfxinfo", package, "reset")
    require(stock.foreground(package), "benchmark app is no longer foreground")
    stock.call("shell", "input", "swipe", *map(str, (x, y0, x, y1, duration)))
    time.sleep(0.45)
    output = stock.call("shell", "dumpsys", "gfxinfo", package, "framestats")
    raw(output)
    require(stock.foreground(package), "gesture left the benchmark app")
    return frame_stats(output, package, 1_000_000_000_000 / plan["environment"]["refresh_millihz"])


def trial_order():
    for pair in range(11):
        for role in ROLES:
            for phase in PHASES:
                yield pair, role, phase


def stem_of(pair, role, phase):
    return f"{pair:02}-{role}-{phase}"


def next_trial(root):
    for pair, role, phase in trial_order():
        result = root / "captures" / (stem_of(pair, role, phase) + ".json")
        if not result.is_file():
            return pair, role, phase
    return None


def assemble_capture_index(root, plan, apkanalyzer):
    """Use actual per-phase results only; revalidate with the checked-in analyzer."""
    require(next_trial(root) is None, "need all 66 ordered phase receipts")
    fixture_hash = fixture_pin(root, plan)
    samples, prior_finish = [], -1
    for pair in range(11):
        for role in ROLES:
            expected_digest = plan["targets"][role]["sha256"]
            rows = {}
            for phase in PHASES:
                stem = stem_of(pair, role, phase)
                row = read_json(root, f"captures/{stem}.json")
                require((row["pair"], row["role"], row["phase"], row["warmup"]) ==
                        (pair, role, phase, pair == 0), "phase receipt does not match trial")
                require(row["type"] == "stock-anchor-only-not-k48-acceptance" and
                        row["fixture_sha256"] == fixture_hash and
                        row["installed_apk_before"] == row["installed_apk_after"] == expected_digest,
                        "different target or fixture in phase receipt")
                require(prior_finish < row["started_utc_ns"] <= row["finished_utc_ns"],
                        "phase ordering was not observed")
                prior_finish = row["finished_utc_ns"]
                expected_path = f"captures/{stem}.txt"
                require(row["raw"] == expected_path and
                        row["raw_sha256"] == hash_file(artifact(root, expected_path, MAX_RAW_BYTES)),
                        "changed or reused measured stock receipt")
                environment(row["before"], plan["environment"])
                environment(row["after"], plan["environment"])
                rows[phase] = row
            require(rows["frames"]["feed_anchor_confirmed"] is True, "missing real feed anchor")
            samples.append({"pair": pair, "role": role, "warmup": pair == 0,
                            "fixture_sha256": fixture_hash, "installed_apk_before": expected_digest,
                            "installed_apk_after": expected_digest, "feed_anchor_confirmed": True,
                            "before": rows["cold"]["before"], "after": rows["frames"]["after"],
                            **{phase: rows[phase]["raw"] for phase in PHASES}})
    index = {k: plan[k] for k in ("scenario", "environment", "fixture", "targets")}
    index["samples"] = samples
    report = analyze(root, index, apkanalyzer)
    write_json(root / "stock-index.json", index)
    return report


def run_capture(root, config, role, phase, pair, args):
    app = config["environment"]
    avd = field(app["avd"], r"kladde-k48-[a-z0-9][a-z0-9-]{2,40}", "AVD")
    target_fingerprint = fixture_pin(root, config)
    t_package, t_hash, t_proof = target_pin(root, config, role, target_fingerprint, args.apkanalyzer)
    other = ROLES[1 - ROLES.index(role)]
    _, other_hash, other_proof = target_pin(root, config, other, target_fingerprint, args.apkanalyzer)
    require(t_hash != other_hash and t_proof["cache_regime"] == other_proof["cache_regime"] and
            t_proof["profile_id"] == other_proof["profile_id"] == avd, "paired source restore regimes differ")
    field(config["feed"]["anchor_id"], r"[a-z0-9-]{5,45}", "nonsecret feed control ID")
    if args.check:
        return {"type": "configuration-only-no-measurement", "fixture_sha256": target_fingerprint}
    require(args.leased and args.adb is not None, "capture requires the explicitly leased guest")
    stock = Stock(args.adb.resolve(strict=True), config["lease"])
    bucket = root / "captures"
    bucket.mkdir(exist_ok=True)
    require(bucket.resolve() == bucket, "captures must not redirect to another directory")
    require(next_trial(root) == (pair, role, phase),
            "wrong phase order; start trunk/0/cold and alternate roles per pair")
    stem = stem_of(pair, role, phase)
    raw_file, result_file = (bucket / (stem + ext) for ext in (".txt", ".json"))
    require(not raw_file.exists() and not result_file.exists(), "never overwrite a prior sample")
    stock.verify_guest(app)
    before_hash = stock.installed(t_package)
    require(before_hash == t_hash, "unexpected installed target")
    before = environment(stock.conditions(), app)

    def preserve_raw(text):
        require(0 < len(text.encode()) <= MAX_RAW_BYTES, "raw stock output outside permitted size")
        with raw_file.open("x", encoding="utf-8") as out:
            out.write(text)
    started = time.time_ns()
    metrics = capture(stock, t_package, phase, config, args.anchor_verified, preserve_raw)
    finished = time.time_ns()
    after = environment(stock.conditions(), app)
    stock.verify_guest(app)
    after_hash = stock.installed(t_package)
    require(after_hash == t_hash, "installed target changed during the capture")
    result = {"type": "stock-anchor-only-not-k48-acceptance", "pair": pair, "role": role,
              "warmup": pair == 0, "phase": phase, "fixture_sha256": target_fingerprint,
              "installed_apk_before": before_hash, "installed_apk_after": after_hash,
              "feed_anchor_confirmed": phase == "frames", "before": before, "after": after,
              "started_utc_ns": started, "finished_utc_ns": finished,
              "raw": str(raw_file.relative_to(root)), "raw_sha256": hash_file(raw_file), **metrics}
    write_json(result_file, result)
    return result


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("plan", type=Path)
    p.add_argument("--adb", type=Path)
    p.add_argument("--apkanalyzer", required=True, type=Path)
    p.add_argument("--role", choices=ROLES)
    p.add_argument("--phase", choices=PHASES)
    p.add_argument("--pair", type=int)
    p.add_argument("--anchor-verified")
    p.add_argument("--assemble", action="store_true", help="offline: validate all captures and emit stock index")
    p.add_argument("--check", action="store_true", help="verify files only, never connect to a guest")
    p.add_argument("--leased", action="store_true", help="confirm explicit approval of the exact synthetic guest")
    a = p.parse_args()
    try:
        plan = a.plan.resolve(strict=True)
        config = read_json(plan.parent, plan.name)
        require(config["scenario"] == SCREEN, "wrong capture scenario")
        if a.assemble:
            require(not a.check and not a.leased and a.adb is None and a.role is None and
                    a.phase is None and a.pair is None, "assemble is offline and does not capture")
            result = assemble_capture_index(plan.parent, config, a.apkanalyzer.resolve(strict=True))
        else:
            require(a.role in ROLES and a.phase in PHASES, "capture role and phase required")
            result = run_capture(plan.parent, config, a.role, a.phase, number(a.pair, 0, 10, "pair"), a)
    except Rejected as error:
        print(f"Not measured: {error}", file=sys.stderr)
        return 1
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError):
        print("Not measured: input invalid, unavailable device/tool, or stock capture failed", file=sys.stderr)
        return 1
    print(json.dumps(result, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
