#!/usr/bin/env python3
"""Compare named read-only checkpoints from the ordinary synthetic K43 Android journey."""

import argparse
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re
import stat
import sys
from xml.etree import ElementTree


APP = "com.kladde.app.debug"
PICKERS = {"com.android.documentsui", "com.google.android.documentsui"}
TARGET = "K43_ACTIVE_SENTINEL_7D3"
SOURCE = "K43_ARCHIVE_SENTINEL_7D3"
VERIFIED = "Backup verified. Nothing was replaced."
READING = "Verifying and checking the backup…"
AGGREGATES = ("1 entry", "1 journal draft", "1 private profile", "1 private note", "1 tag", "1 attached original")
BANNED_PROMOTION = re.compile(r"(?i)^(replace|install|commit|switch)\b")


class EvidenceError(ValueError):
    pass


def check(ok, message):
    if not ok:
        raise EvidenceError(message)


def named_file(run):
    check(re.fullmatch(r"[A-Z0-9]{6,12}", run), "Expected a fresh 6–12 character fixture run ID.")
    return f"K43-SAF-{run}.pgp"


def regular_file(path, max_size):
    info = path.lstat()
    check(stat.S_ISREG(info.st_mode) and 0 < info.st_size <= max_size,
          "Expected an ordinary, nonempty bounded fixture file.")
    return path.read_bytes()



DEVICE_FIELDS = {
    "avdConfig", "userdataIdentity", "bootUtc", "stopUtc", "authorizedLease",
    "api", "abi", "pageSize", "buildCommit", "apkSha256", "appPackage",
}


def digest(value, size):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{%s}" % size, value) is not None


def utc(value):
    check(isinstance(value, str) and re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", value),
          "Expected UTC timestamps with seconds from the sequential verifier lease.")
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def provenance(evidence, run, source_sha, target_head):
    facts = json.loads(regular_file(evidence / "portable-provenance.json", 16 * 1024))
    check(isinstance(facts, dict) and set(facts) == {"run", "archiveSha256", "sourceReceipt", "source", "target"},
          "Stage the exact two-device positive-fixture provenance record.")
    check(facts["run"] == run and facts["archiveSha256"] == source_sha
          and isinstance(facts["sourceReceipt"], str) and re.fullmatch(r"[A-Za-z0-9_-]{6,80}", facts["sourceReceipt"]),
          "The separate K42 Verify Backup receipt must identify this exact synthetic portable file.")
    source, target = facts["source"], facts["target"]
    for guest in (source, target):
        check(isinstance(guest, dict) and set(guest) == DEVICE_FIELDS, "Expected only redacted synthetic device fields.")
        check(all(digest(guest[key], size) for key, size in (
            ("avdConfig", 64), ("userdataIdentity", 64), ("buildCommit", 40), ("apkSha256", 64),
        )), "Expected independent configuration, userdata-allocation, source and APK fingerprints.")
        check(isinstance(guest["authorizedLease"], str) and re.fullmatch(r"[A-Za-z0-9_-]{6,80}", guest["authorizedLease"])
              and guest["api"] == 37 and guest["abi"] == "arm64-v8a" and guest["pageSize"] == 16384,
              "Expected an authorized synthetic API 37 ARM64 16 KB verifier lease.")
    check(source["avdConfig"] != target["avdConfig"] and source["userdataIdentity"] != target["userdataIdentity"]
          and source["authorizedLease"] != target["authorizedLease"],
          "Using a different user or serial on the same emulator/data allocation does not qualify.")
    check(utc(source["bootUtc"]) < utc(source["stopUtc"]) <= utc(target["bootUtc"]) < utc(target["stopUtc"]),
          "Source and target emulator launches must be separate and non-overlapping.")
    check(digest(target_head, 40) and target["buildCommit"] == target_head,
          "Installed target source must match the exact K43 candidate.")
    check(target["appPackage"] == APP and isinstance(source["appPackage"], str)
          and re.fullmatch(r"com\.kladde\.app\.debug(?:\.[a-z0-9]+)?", source["appPackage"]),
          "Use the ordinary debug K43 APK and the documented synthetic K42 source package.")

def visible(evidence, checkpoint, allowed):
    raw = regular_file(evidence / f"{checkpoint}.xml", 2 * 1024 * 1024)
    first, last = raw.find(b"<hierarchy"), raw.rfind(b"</hierarchy>")
    check(first >= 0 and last >= first, f"{checkpoint}: no Android hierarchy.")
    root = ElementTree.fromstring(raw[first:last + len(b"</hierarchy>")])
    labels = set()
    for node in root.iter("node"):
        if node.get("package") not in allowed:
            continue
        check(node.get("password") != "true", f"{checkpoint}: do not retain password or credential screen dumps.")
        for attribute in ("text", "content-desc"):
            if value := node.get(attribute):
                labels.add(value)
                labels.update(value.splitlines())
    check(labels, f"{checkpoint}: expected synthetic app or stock document labels absent.")
    return labels


def marker(labels, expected):
    return any(expected in label for label in labels)


def inspect(evidence, run, source_sha, target_head):
    check(re.fullmatch(r"[a-f0-9]{64}", source_sha), "Expected the verified synthetic source archive SHA-256.")
    filename = named_file(run)
    provenance(evidence, run, source_sha, target_head)
    actual = hashlib.sha256(regular_file(evidence / filename, 32 * 1024 * 1024)).hexdigest()
    check(actual == source_sha, "The selected synthetic portable file does not match the source receipt.")
    picker = visible(evidence, "stock-picker", PICKERS)
    check(marker(picker, "Downloads") and marker(picker, filename),
          "Expected the exact generated filename in stock Android local Downloads.")

    locked = visible(evidence, "locked-return", {APP})
    check("Unlock" in locked and not any(marker(locked, token) for token in (TARGET, SOURCE, VERIFIED)),
          "The returning app must cover the journal and not show a preview before normal unlock.")

    preview = visible(evidence, "complete-preview", {APP})
    check(VERIFIED in preview and set(AGGREGATES) <= preview and "Close" in preview,
          "Expected the fully verified six-count preview and ordinary Close action.")
    check(not any(marker(preview, token) for token in (TARGET, SOURCE))
          and not any(BANNED_PROMOTION.search(label) for label in preview),
          "K43 must show aggregate facts only, with no active journal text or promotion control.")

    canceled = visible(evidence, "canceled-picker-return", {APP})
    check("Choose a backup file" in canceled and VERIFIED not in canceled
          and not marker(canceled, SOURCE), "A canceled picker must return without a document or preview.")

    reading = visible(evidence, "interruptible-check", {APP})
    check(READING in reading and "Cancel" in reading and VERIFIED not in reading,
          "Interrupt only a real ongoing validation, not an already completed preview.")

    for phase in ("target-before", "target-after-close", "target-after-cancel", "target-after-interruption"):
        active = visible(evidence, phase, {APP})
        check(marker(active, TARGET) and not marker(active, SOURCE) and VERIFIED not in active,
              f"{phase}: the existing synthetic journal entry must remain readable in its normal route.")
    return actual


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("evidence", type=Path)
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--source-sha", required=True)
    parser.add_argument("--target-head", required=True)
    args = parser.parse_args()
    try:
        digest = inspect(args.evidence, args.run_id, args.source_sha, args.target_head)
    except EvidenceError as error:
        sys.exit(f"FAIL: {error}")
    except (OSError, ValueError, ElementTree.ParseError) as error:
        sys.exit(f"FAIL: checkpoint could not be read ({type(error).__name__})")
    print(f"PASS evidence shape for the two-device synthetic archive and nine scoped Android UI checkpoints: {digest}")
    print("The separate Android staging-directory witness and operator-observed auth/restart are still required.")


if __name__ == "__main__":
    main()
