import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from xml.etree.ElementTree import Element, SubElement, tostring

from verify_k43_public_preview import APP, AGGREGATES, EvidenceError, READING, SOURCE, TARGET, VERIFIED, inspect, named_file


RUN = "T7D3QA"
HEAD = "d" * 40


def target(phase):
    first = phase == "source"
    return {
        "avdConfig": ("1" if first else "2") * 64,
        "userdataIdentity": ("3" if first else "4") * 64,
        "bootUtc": "2026-12-21T01:00:00Z" if first else "2026-12-21T02:00:00Z",
        "stopUtc": "2026-12-21T01:50:00Z" if first else "2026-12-21T02:30:00Z",
        "authorizedLease": "fixture-" + phase,
        "api": 37, "abi": "arm64-v8a", "pageSize": 16384, "appPackage": APP,
        "buildCommit": "b" * 40 if first else HEAD,
        "apkSha256": ("c" if first else "e") * 64,
    }


class PublicPreviewEvidenceTest(TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.evidence = Path(temp.name)
        # The witness checks identity only and never attempts cryptographic decoding.
        contents = b"synthetic test bytes for source identity"
        self.source_sha = hashlib.sha256(contents).hexdigest()
        self.file = named_file(RUN)
        (self.evidence / self.file).write_bytes(contents)
        self.provenance = {
            "run": RUN, "archiveSha256": self.source_sha, "sourceReceipt": "positive-k42-synthetic",
            "source": target("source"), "target": target("target"),
        }
        self.write_provenance()
        self.stage("stock-picker", ("Downloads", self.file), package="com.google.android.documentsui")
        self.stage("locked-return", ("Unlock",))
        self.stage("canceled-picker-return", ("Choose a backup file",))
        self.stage("complete-preview", (VERIFIED, *AGGREGATES, "Close"))
        self.stage("interruptible-check", (READING, "Cancel"))
        for phase in ("target-before", "target-after-close", "target-after-cancel", "target-after-interruption"):
            self.stage(phase, ("Synthetic journal", TARGET))

    def stage(self, name, labels, *, package=APP, password="false"):
        root = Element("hierarchy")
        for label in labels:
            SubElement(root, "node", {"package": package, "text": label, "password": password})
        (self.evidence / f"{name}.xml").write_bytes(tostring(root, encoding="utf-8"))

    def write_provenance(self):
        (self.evidence / "portable-provenance.json").write_text(json.dumps(self.provenance), encoding="utf-8")

    def verify(self):
        return inspect(self.evidence, RUN, self.source_sha, HEAD)

    def test_exact_fixture_and_scoped_public_evidence(self):
        self.assertEqual(self.source_sha, self.verify())

    def test_a_second_user_on_the_same_data_is_not_a_second_device(self):
        self.provenance["target"]["userdataIdentity"] = self.provenance["source"]["userdataIdentity"]
        self.write_provenance()
        with self.assertRaisesRegex(EvidenceError, "same emulator/data allocation"):
            self.verify()

    def test_overlapping_guest_boots_do_not_count(self):
        self.provenance["target"]["bootUtc"] = "2026-12-21T01:49:00Z"
        self.write_provenance()
        with self.assertRaisesRegex(EvidenceError, "non-overlapping"):
            self.verify()

    def test_installed_target_must_match_the_candidate(self):
        self.provenance["target"]["buildCommit"] = "f" * 40
        self.write_provenance()
        with self.assertRaisesRegex(EvidenceError, "exact K43 candidate"):
            self.verify()

    def test_target_must_record_the_ordinary_debug_package(self):
        self.provenance["target"]["appPackage"] = "com.kladde.app"
        self.write_provenance()
        with self.assertRaisesRegex(EvidenceError, "ordinary debug K43 APK"):
            self.verify()

    def test_cancel_does_not_create_a_preview(self):
        self.stage("canceled-picker-return", ("Choose a backup file", VERIFIED))
        with self.assertRaisesRegex(EvidenceError, "canceled picker"):
            self.verify()

    def test_transfer_must_retain_exact_positive_fixture(self):
        (self.evidence / self.file).write_bytes(b"not the verified source copy")
        with self.assertRaisesRegex(EvidenceError, "does not match"):
            self.verify()

    def test_own_app_or_unrelated_provider_is_not_the_stock_picker(self):
        self.stage("stock-picker", ("Downloads", self.file), package=APP)
        with self.assertRaisesRegex(EvidenceError, "stock document"):
            self.verify()

    def test_guard_rejects_private_content_before_unlock(self):
        self.stage("locked-return", ("Unlock", TARGET))
        with self.assertRaisesRegex(EvidenceError, "cover the journal"):
            self.verify()

    def test_preview_cannot_expose_either_journal_or_offer_replacement(self):
        for extra in (SOURCE, TARGET, "Replace this journal", "Replace your journal"):
            self.stage("complete-preview", (VERIFIED, *AGGREGATES, "Close", extra))
            with self.assertRaisesRegex(EvidenceError, "aggregate facts only"):
                self.verify()

    def test_do_not_accept_a_completed_screen_as_interruption(self):
        self.stage("interruptible-check", (VERIFIED, "Close"))
        with self.assertRaisesRegex(EvidenceError, "ongoing validation"):
            self.verify()

    def test_password_screen_dump_is_not_evidence(self):
        self.stage("locked-return", ("Unlock",), password="true")
        with self.assertRaisesRegex(EvidenceError, "password or credential"):
            self.verify()

    def test_active_target_must_survive_both_close_and_interruption(self):
        self.stage("target-after-interruption", (SOURCE,))
        with self.assertRaisesRegex(EvidenceError, "existing synthetic journal"):
            self.verify()
