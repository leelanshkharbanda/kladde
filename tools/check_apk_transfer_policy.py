#!/usr/bin/env python3
"""Check the privacy policy XML in an existing unsigned APK; do not build or install it."""

from dataclasses import dataclass, field
import hashlib
import re
import subprocess
import sys

ANDROID = "http://schemas.android.com/apk/res/android:"
DOMAINS = {
    "root", "file", "database", "sharedpref", "external",
    "device_root", "device_file", "device_database", "device_sharedpref",
}


@dataclass
class Element:
    tag: str
    attrs: dict = field(default_factory=dict)
    children: list = field(default_factory=list)


def require(condition, message):
    if not condition:
        raise SystemExit("FAIL: " + message)


def xmltree(text):
    root = Element("")
    stack = [(-1, root)]
    for line in text.splitlines():
        content = line.lstrip()
        indent = len(line) - len(content)
        if content.startswith("E: "):
            while stack[-1][0] >= indent:
                stack.pop()
            element = Element(content.split()[1])
            stack[-1][1].children.append(element)
            stack.append((indent, element))
        elif content.startswith("A: "):
            name, value = content[3:].split("=", 1)
            quoted = re.match(r'^"([^"]*)"', value)
            stack[-1][1].attrs[name.split("(", 1)[0].removeprefix(ANDROID)] = (
                quoted[1] if quoted else value.split()[0]
            )
    require(len(root.children) == 1, "expected one packaged XML root")
    return root.children[0]


def check_exclusions(section):
    rules = section.children
    require(len(rules) == len(DOMAINS) and all(
        rule.tag == "exclude" and set(rule.attrs) == {"domain", "path"} and rule.attrs["path"] == "."
        for rule in rules
    ) and {rule.attrs["domain"] for rule in rules} == DOMAINS, section.tag + " must exclude all storage roots")


def check_transfer_rules(legacy, extraction):
    require(legacy.tag == "full-backup-content", "legacy backup XML root")
    check_exclusions(legacy)
    require(extraction.tag == "data-extraction-rules", "modern extraction XML root")
    require(sorted(section.tag for section in extraction.children) == ["cloud-backup", "device-transfer"],
            "expected only cloud-backup and device-transfer sections; cross-platform transfer stays off")
    for section in extraction.children:
        check_exclusions(section)


def sha256(apk):
    with open(apk, "rb") as source:
        digest = hashlib.sha256()
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
        return digest.hexdigest()


def verify(aapt2, apk, expected_sha):
    require(sha256(apk) == expected_sha, "APK does not match the specified SHA-256")

    def dump(*args):
        return subprocess.check_output([aapt2, "dump", *args, apk], text=True)

    manifest = xmltree(dump("xmltree", "--file", "AndroidManifest.xml"))
    require(manifest.attrs.get("package") == "com.kladde.app", "expected the Kladde release package")
    applications = [node for node in manifest.children if node.tag == "application"]
    require(len(applications) == 1, "expected one application")
    application = applications[0]
    require(application.attrs.get("usesCleartextTraffic") == "false", "cleartext traffic must be disabled")
    require("backupAgent" not in application.attrs, "must not declare a custom backup agent")
    resources = dump("resources")

    def resolve(attribute, symbol):
        resource_id = application.attrs.get(attribute, "").removeprefix("@")
        entry = re.search(
            rf"resource {re.escape(resource_id)} xml/{symbol}\s*\n[^\n]*\(file\) (\S+) type=XML", resources
        )
        require(entry is not None, attribute + " must reference packaged " + symbol)
        return xmltree(dump("xmltree", "--file", entry[1]))

    check_transfer_rules(resolve("fullBackupContent", "backup_rules"),
                         resolve("dataExtractionRules", "data_extraction_rules"))
    require(sha256(apk) == expected_sha, "APK changed during inspection")
    print("PASS: nine storage roots excluded from legacy, cloud and device transfer; "
          "no cross-platform opt-in or custom backup agent; cleartext disabled")
    print("Static package check only: no data transfer or network behavior was exercised.")


if __name__ == "__main__":
    require(len(sys.argv) == 4, "usage: check_apk_transfer_policy.py <aapt2> <APK> <expected SHA-256>")
    verify(*sys.argv[1:])
