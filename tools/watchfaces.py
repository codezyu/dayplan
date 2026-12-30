"""Regenerate the independent Band 8 catalogue from the published HWT packages."""
import hashlib
import json
from pathlib import Path
import re
import sys
from xml.etree import ElementTree
from zipfile import ZipFile

folder = Path(__file__).resolve().parents[1] / "watchfaces"
index = folder / "catalog.json"
checking = "--check" in sys.argv


def output(path, data):
    if checking:
        if not path.is_file() or path.read_bytes() != data:
            raise SystemExit(f"Regenerate {path.name} with python tools/watchfaces.py")
    else:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def publish(item):
    key = item["id"]
    if not re.fullmatch(r"[A-Za-z0-9_-]+", key):
        raise ValueError(key)
    if "url" in item:
        # External files stay on the original author's release page.
        if not item["url"].startswith("https://") or not re.fullmatch("[a-f0-9]{64}", item["sha256"]):
            raise ValueError(key)
        return
    file = folder / f"Band-{key}.hwt"
    with ZipFile(file) as package:
        xml = ElementTree.fromstring(package.read("description.xml"))
        if xml.findtext("screen") != "HWHD07" or not package.read("com.huawei.watchface"):
            raise ValueError(f"{file.name} needs a Band 8 payload")
        icon = package.read("preview/icon_small.jpg")
        output(folder / "covers" / f"{key}.jpg", icon)
    item.update(title=xml.findtext("title-cn") or xml.findtext("title"),
                version=xml.findtext("version"), bytes=file.stat().st_size,
                sha256=digest(file.read_bytes()), cover=digest(icon))
    extras = [f"{i}.webp" for i in range(len(item.get("stages", [])))]
    if item.get("feature") == "photo":
        extras += ["overlay.png", "sample.png"]
    item["extras"] = {name: digest((folder / f"{file.stem}-{name}").read_bytes()) for name in extras}


entries = json.loads(index.read_text(encoding="utf-8"))
known = {item["id"] for item in entries}
if len(known) != len(entries):
    raise ValueError("Duplicate face ID")
for hwt in sorted(folder.glob("Band-*.hwt")):
    name = hwt.stem[len("Band-"):]
    # Retain the public file for phones with the old index. Offer only the
    # configurable Frostworks template when a user refreshes the catalogue.
    if name not in known and name != "Frost500":
        entries.append({"id": name})
for entry in entries:
    publish(entry)
output(index, (json.dumps(entries, indent=2, ensure_ascii=False) + "\n").encode())
print(f"{len(entries)} watch faces checked")
