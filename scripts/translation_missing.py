#!/usr/bin/env python3
"""The texts a translation does not have yet: python3 scripts/translation_missing.py fr   (docs/TRANSLATING.md)

They show in English, so this is a to-do list, not an error. What must be right is checked by TranslationsTest."""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if len(sys.argv) != 2:
    sys.exit(__doc__)
total = missing = 0
for res in ("app/src/main/res", "carlink-core/src/main/res"):
    for file in sorted((ROOT / res / "values").glob("carlink_*.xml")):
        texts = [e for e in ET.parse(file).getroot() if e.tag in ("string", "plurals") and e.get("translatable") != "false"]
        other = ROOT / res / f"values-{sys.argv[1]}" / file.name
        done = {e.get("name") for e in ET.parse(other).getroot()} if other.exists() else set()
        for e in texts:
            total += 1
            if e.get("name") not in done:
                missing += 1
                text = e.text if e.tag == "string" else " / ".join(i.text or "" for i in e)
                print(f"{file.name}\t{e.get('name')}\t{text}")
print(f"{missing} of {total} texts are missing in values-{sys.argv[1]}", file=sys.stderr)
