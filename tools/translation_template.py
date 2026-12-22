#!/usr/bin/env python3
"""Create an Android translation file, leaving protected resources in English."""

import argparse
import re
import xml.etree.ElementTree as ET
from pathlib import Path

RES = Path(__file__).resolve().parents[1] / "app/src/main/res"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("locale", help="Android locale qualifier, e.g. es, pt-rBR or b+zh+Hant")
    locale = parser.parse_args().locale
    if not re.fullmatch(r"[a-z]{2}(?:-r[A-Z]{2})?|b\+[a-z]{2,3}(?:\+[A-Za-z0-9]{2,8})*", locale):
        parser.error("Use an Android locale qualifier such as es, pt-rBR or b+zh+Hant")

    tree = ET.parse(RES / "values/strings.xml", parser=ET.XMLParser(target=ET.TreeBuilder(insert_comments=True)))
    root = tree.getroot()
    for item in list(root):
        if item.get("translatable") == "false":
            root.remove(item)

    target = RES / f"values-{locale}" / "strings.xml"
    target.parent.mkdir(exist_ok=True)
    try:
        with target.open("xb") as output:
            tree.write(output, encoding="utf-8", xml_declaration=True)
            output.write(b"\n")
    except FileExistsError:
        parser.error(f"{target} already exists. Update it in place to preserve previous translations.")
    print(f"Translate the English text in {target}")


if __name__ == "__main__":
    main()
