"""Check source XML parity; also run Android lint and the separate native K46 acceptance."""

import os
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET


FORMAT = re.compile(
    r"%(?:(?P<index>\d+)\$)?(?P<flags>[-#+ 0,(<]*)(?:\d+)?(?:\.\d+)?"
    r"(?P<code>[bBhHsScCdoxXeEfgGaA%n]|[tT][HIklMSLNpzZsQBbhAaCYyjmdeRTrDFc])"
)
QUANTITIES = frozenset(("zero", "one", "two", "few", "many", "other"))
KINDS = ("string", "string-array", "plurals")
LOCALES = {"en": "values", "de": "values-de", "es": "values-es"}


def argument_types(element, formatted=True):
    if not formatted or element.get("formatted") == "false":
        return {}
    arguments = {}
    previous = None
    implicit = 0
    for match in FORMAT.finditer("".join(element.itertext())):
        code, index, flags = match["code"], match["index"], match["flags"]
        if code in ("%", "n"):  # Java Formatter literal percent and line break, no argument.
            continue
        if "<" in flags:
            if previous is None or index is not None:
                raise ValueError("relative formatter has no valid previous argument")
            position = previous
        elif index is not None:
            position = int(index)
            if position == 0:
                raise ValueError("formatter argument index must be positive")
        else:
            implicit += 1
            position = implicit
        previous = position
        code = code.lower()
        value_type = (
            "date/time" if len(code) == 2 else
            "integer" if code in "dox" else
            "floating point" if code in "aefg" else code
        )
        arguments.setdefault(position, set()).add(value_type)
    return arguments


def table(documents):
    entries = {}
    for document in documents:
        for element in ET.fromstring(document):
            kind = element.get("type") if element.tag == "item" else element.tag
            if kind not in KINDS:
                continue
            key = kind, element.attrib["name"]
            if key in entries:
                raise ValueError(f"duplicate resource {'/'.join(key)}")
            formatted = element.get("formatted") != "false"
            if kind == "plurals":
                forms = {}
                for item in element.findall("item"):
                    quantity = item.get("quantity")
                    if quantity not in QUANTITIES or quantity in forms:
                        raise ValueError(f"{key[1]}: invalid/duplicate quantity {quantity}")
                    forms[quantity] = argument_types(item, formatted)
                if "other" not in forms:
                    raise ValueError(f"{key[1]}: missing other quantity")
            elif kind == "string-array":
                forms = tuple(argument_types(item, formatted) for item in element.findall("item"))
            else:
                forms = argument_types(element, formatted)
            entries[key] = element.get("translatable") != "false", forms
    return entries


def differences(default, localized, required_quantities=()):
    source = {key: value for key, (translate, value) in default.items() if translate}
    problems = [f"missing {'/'.join(key)}" for key in sorted(source.keys() - localized.keys())]
    problems += [f"unexpected {'/'.join(key)}" for key in sorted(localized.keys() - source.keys())]
    for key in sorted(source.keys() & localized.keys()):
        _, target = localized[key]
        original = source[key]
        label = "/".join(key)
        if key[0] != "plurals":
            if target != original:
                detail = "incompatible format arguments or array items" if key[0] == "string-array" else "incompatible format arguments"
                problems.append(f"{label}: {detail}")
            continue
        for category in sorted((set(required_quantities) & original.keys()) - target.keys()):
            problems.append(f"{label}: missing {category} quantity")
        # Android may select locale-specific categories absent in English (e.g. Spanish many).
        # A translated category without the English counterpart inherits the English other contract.
        for category, arguments in sorted(target.items()):
            if arguments != original.get(category, original["other"]):
                problems.append(f"{label}[{category}]: incompatible format arguments")
    return problems


def values_at(resources, directory):
    return table(file.read_text(encoding="utf-8") for file in sorted((resources / directory).glob("*.xml")))


class ResourceLocaleParityTest(unittest.TestCase):
    def test_app_resource_parity(self):
        root = Path(os.environ.get("K46_RES_ROOT", Path(__file__).resolve().parents[1] / "app/src/main/res"))
        namespace = "{http://schemas.android.com/apk/res/android}"
        config = ET.parse(root / "xml" / "locale_config.xml")
        self.assertCountEqual(list(LOCALES), [item.attrib[namespace + "name"] for item in config.findall("locale")])
        default = values_at(root, "values")
        self.assertTrue(default)
        for locale in ("de", "es"):
            with self.subTest(locale=locale):
                localized = values_at(root, LOCALES[locale])
                # All shipped locales use 'one'; do not otherwise require equal category sets.
                self.assertEqual([], differences(default, localized, required_quantities=("one",)))

    @staticmethod
    def parse(*values):
        return table(["<resources>" + "".join(values) + "</resources>"])

    def test_reordered_arguments_escaped_literals_and_intentional_formats(self):
        model = self.parse(
            '<string name="title">%1$s: %2$04d%%; %3$tY %3$tm%n</string>',
            '<string name="literal" formatted="false">100% discount</string>',
            '<string name="constant" translatable="false">K46</string>',
        )
        localized = self.parse(
            '<string name="title">%3$tm/%&lt;tY: %2$,d%%, %1$s</string>',
            '<string name="literal" formatted="false">100% de descuento</string>',
        )
        self.assertEqual([], differences(model, localized))

    def test_plural_categories_can_differ(self):
        model = self.parse('<plurals name="items"><item quantity="one">%d item</item>'
                           '<item quantity="other">%d items</item></plurals>')
        localized = self.parse('<plurals name="items"><item quantity="one">%1$d elemento</item>'
                               '<item quantity="many">%1$d elementos</item>'
                               '<item quantity="other">%1$d elementos</item></plurals>')
        self.assertEqual([], differences(model, localized, ("one",)))
        wrong_many = self.parse('<plurals name="items"><item quantity="one">%d elemento</item>'
                                '<item quantity="many">%s elementos</item>'
                                '<item quantity="other">%d elementos</item></plurals>')
        self.assertEqual(["plurals/items[many]: incompatible format arguments"], differences(model, wrong_many))

    def test_missing_key_and_wrong_placeholder_are_reported(self):
        model = self.parse('<string name="year">%1$s</string>', '<string name="done">Done</string>')
        localized = self.parse('<string name="year">%1$d</string>')
        self.assertEqual(["missing string/done", "string/year: incompatible format arguments"],
                         differences(model, localized))

    def test_missing_required_singular_and_missing_other_are_reported(self):
        model = self.parse('<plurals name="items"><item quantity="one">%d item</item>'
                           '<item quantity="other">%d items</item></plurals>')
        localized = self.parse('<plurals name="items"><item quantity="other">%d elementos</item></plurals>')
        self.assertEqual(["plurals/items: missing one quantity"], differences(model, localized, ("one",)))
        with self.assertRaisesRegex(ValueError, "missing other quantity"):
            self.parse('<plurals name="items"><item quantity="one">%d</item></plurals>')


if __name__ == "__main__":
    unittest.main()
