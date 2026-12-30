"""Build a standalone .kyhw file. Python 3.13, Pillow 13, numpy 2.5.4, fonttools 4.68.
Use --fetch to populate build/rare-ink/src, --catalog to update the paired APK pin.
Publish the exact file separately at the printed digest-specific release URL.
No Android build or user text is required. Derivatives are attributed in NOTICE.txt.
"""
import argparse
from collections import defaultdict
from hashlib import sha256
import io
import json
from pathlib import Path
import struct
import urllib.request
import zipfile

from fontTools.ttLib import TTFont
import numpy as np
from PIL import ImageFont

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
OUT = ROOT / "build/rare-ink"
SRC = OUT / "src"
CNS = "https://data.cns11643.gov.tw/opendata/"
RIME = "https://raw.githubusercontent.com/rime/rime-stroke/master/"
ORDER = "https://raw.githubusercontent.com/takushun-wu/han-ideographs-stroke-order/main/"
FONT = "Jigmo-20250912.zip"
SOURCES = {
    "Properties.zip": (CNS + "Properties.zip", "2a98f200e72ce7b95bf1c9fa4837c588f01954888733e786603b479fbbf6a111"),
    "MapingTables.zip": (CNS + "MapingTables.zip", "605cadc2074cb5399bf03a268ab1f66a52384f08acb27021178c13d041cb87d2"),
    "order.tsv": (ORDER + "order.tsv", "6fd0eb71a25d9e5387702a523df2e14312fd8f853d8a321ed7dc0f1db2c9e169"),
    "license-cc0.txt": (ORDER + "LICENSE", "a2010f343487d3f7618affe54f789f5487602331c0a8d03f49e9a7c547cf0499"),
    "stroke.dict.yaml": (RIME + "stroke.dict.yaml", "b3e93dce89c185f45c3d6e189b86b3a8626913352cc85e1094c786579a665791"),
    "AUTHORS": (RIME + "AUTHORS", "f0cbba217e049471ccb40751b7d2e1c98144bb2ad4ec15b9f5af057121ec99d6"),
    "LICENSE": (RIME + "LICENSE", "da7eabb7bafdf7d3ae5e9f223aa5bdc1eece45ac569dc21b3b037520b4464768"),
    FONT: ("https://kamichikoichi.github.io/jigmo/" + FONT, "5744c7386d129475d87607ca66d043c8793c65448adeaedc921b6931890e5d0b"),
}
NOTICE = """空叶键盘 生僻字手写增强包 v1
數位發展部，2026，CNS11643中文標準交換碼全字庫，依政府資料開放授權條款第1版釋出。
此開放資料依政府資料開放授權條款第1版之規定釋出，使用者遵守本條款規定，得為利用。
https://data.gov.tw/dataset/5961   https://data.gov.tw/license
使用 Properties 20261228、MapingTables 20261028。筛选统一汉字，转换笔顺和注音，补入缺少的汉语拼音。
Rime 五筆畫 https://github.com/rime/rime-stroke LGPL-3.0，作者见 source/AUTHORS。
将五笔画映射为 0–4 并按长度建索引。随附原始码表、许可和生成脚本。
汉字笔顺 https://github.com/takushun-wu/han-ideographs-stroke-order CC0，合并大陆笔顺及备选写法。
字雲 Jigmo 20250912 https://kamichikoichi.github.io/jigmo/ CC0，提取单色字形和分区密度特征。
mozillazg/pinyin-data https://github.com/mozillazg/pinyin-data MIT，保留空叶已有带调读音。
各来源保留原许可。索引和生成工具按 GPL-3.0-only 提供。详见 manifest.json、licenses 和 source。
"""


def verify(fetch):
    SRC.mkdir(parents=True, exist_ok=True)
    for name, (url, digest) in SOURCES.items():
        path = SRC / name
        if fetch and not path.exists():
            with urllib.request.urlopen(url, timeout=120) as response:
                data = response.read()
            if sha256(data).hexdigest() != digest:
                raise ValueError("Upstream snapshot has changed: " + name)
            path.write_bytes(data)
        if sha256(path.read_bytes()).hexdigest() != digest:
            raise ValueError("Mismatched source: " + name)


def han(code):
    return (code == 0x3007 or 0x3400 <= code <= 0x4DBF or 0x4E00 <= code <= 0x9FFF
            or 0x20000 <= code <= 0x2EE5D or 0x30000 <= code <= 0x33479)


def rows(z, name):
    for line in z.read(name).decode("utf-8-sig").splitlines():
        if line.strip():
            yield line.split("\t")


def tables():
    strokes = defaultdict(set)
    readings = dict(row.split("\t", 1) for row in (ASSETS / "handwriting-readings.tsv").read_text("utf-8").splitlines())
    original = set(readings)
    extra = defaultdict(dict)
    with zipfile.ZipFile(SRC / "MapingTables.zip") as m, zipfile.ZipFile(SRC / "Properties.zip") as p:
        chars = {key: chr(int(cp, 16)) for name in m.namelist()
                 if name.startswith("Unicode/CNS2") and " 15" not in name
                 for key, cp, *_ in rows(m, name) if han(int(cp, 16))}
        pinyin = {zhu: py for zhu, py, *_ in rows(p, "CNS_pinyin_2.txt")}
        for key, phon, *_ in rows(p, "CNS_phonetic.txt"):
            # Thousands of consecutive unrelated CNS entries share this one
            # suspicious reading. Do not present it as a verified pronunciation.
            if key in chars and chars[key] not in original and phon != "ㄇㄡˇ":
                extra[chars[key]][pinyin[phon]] = None
        readings.update({c: " / ".join(values) for c, values in extra.items()})
        for key, order, *_ in rows(p, "CNS_strokes_sequence.txt"):
            if key in chars:
                strokes[chars[key]].add(order)
    for line in (SRC / "order.tsv").read_text("utf-8-sig").splitlines():
        fields = line.split("\t")
        if len(fields) >= 5 and len(fields[1]) == 1 and han(ord(fields[1])):
            strokes[fields[1]].update(x for x in fields[4:6] if x and set(x) <= set("12345"))
    to_digits = str.maketrans("hspnz", "12345")
    for line in (SRC / "stroke.dict.yaml").read_text("utf-8-sig").splitlines():
        fields = line.split("\t")
        if len(fields) >= 2 and len(fields[0]) == 1 and han(ord(fields[0])) and fields[1] and set(fields[1]) <= set("hspnz"):
            strokes[fields[0]].add(fields[1].translate(to_digits))
    return strokes, readings, original


def fonts(z):
    result = {}
    for name in ("Jigmo.ttf", "Jigmo2.ttf", "Jigmo3.ttf"):
        data = z.read(name)
        font = ImageFont.truetype(io.BytesIO(data), 64, layout_engine=ImageFont.Layout.BASIC)
        with TTFont(io.BytesIO(data)) as ttf:
            result.update({chr(cp): font for cp in ttf.getBestCmap() if han(cp)})
    return result


def glyph(font, c):
    mask = font.getmask(c, mode="L")
    a = np.frombuffer(bytes(mask), np.uint8).reshape(mask.size[1], mask.size[0])
    top, left = np.nonzero(a)
    a = a[top.min():top.max()+1, left.min():left.max()+1]
    h, w = a.shape
    grid = np.arange(h)[:, None] * 8 // h * 8 + np.arange(w)[None, :] * 8 // w
    bins = np.bincount(grid.ravel(), weights=a.ravel(), minlength=64)
    signature = np.rint(255 * np.sqrt(bins / bins.sum())).astype(np.uint8)
    canvas = np.zeros((64, 64), np.uint8)
    y, x = (64-h)//2, (64-w)//2
    canvas[max(y, 0):min(64, y+h), max(x, 0):min(64, x+w)] = a[max(-y, 0):min(h, 64-y), max(-x, 0):min(w, 64-x)]
    return signature.tobytes(), np.packbits(canvas >= 80).tobytes()


def ints(values):
    return np.asarray(values, dtype=">i4").tobytes()


def generate(path):
    strokes, readings, base = tables()
    with zipfile.ZipFile(SRC / FONT) as z, zipfile.ZipFile(path, "w") as pack:
        def put(name, data):
            entry = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            entry.create_system = 3
            pack.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=6)

        faces = fonts(z)
        chars = sorted((strokes.keys() | readings.keys()) & faces.keys())
        covered = set(chars) & strokes.keys()
        tones = set(chars) & readings.keys()
        groups = defaultdict(list)
        offsets, labels, features = [0], bytearray(), bytearray()
        print("Generating", len(chars), "glyphs", flush=True)
        block = bytearray()
        for row, c in enumerate(chars):
            labels.extend(readings.get(c, "").encode("utf-8"))
            offsets.append(len(labels))
            for order in sorted(strokes.get(c, ())):
                digits = bytes(int(d) - 1 for d in order)
                assert 1 <= len(digits) <= 96 and max(digits) < 5
                groups[len(digits)].append((row, digits))
            descriptor, bits = glyph(faces[c], c)
            features.extend(descriptor)
            block.extend(bits)
            if row % 64 == 63 or row == len(chars)-1:
                put(f"glyphs/{row//64}.bin", block)
                block.clear()
        index = io.BytesIO()
        index.write(struct.pack(">4si", b"KYH1", len(chars)))
        index.write(ints([ord(c) for c in chars]))
        index.write(ints(offsets))
        index.write(labels)
        index.write(features)
        index.write(ints([max(groups)]))
        for length in range(1, max(groups)+1):
            group = groups[length]
            index.write(ints([len(group)]))
            index.write(ints([row for row, _ in group]))
            index.write(b"".join(digits for _, digits in group))
        put("index.bin", index.getvalue())
        stats = dict(format="KYH1", glyphs=len(chars), withStrokes=len(covered), withReading=len(tones),
                     withBoth=len(covered & tones), supplementaryPlane=len([c for c in covered if ord(c) > 65535]),
                     apkReadings=len(base), additionalReadings=len(tones-base), combinedReadings=len(tones | base),
                     orders=sum(map(len, groups.values())), maxStrokes=max(groups))
        assert len(covered) > 95000 and len(tones) > 76000
        assert readings["𠮷"] == "jí" and "àn" in readings["闇"] and "㐂" not in readings
        put("manifest.json", json.dumps(dict(stats, sources=SOURCES), indent=2))
        put("NOTICE.txt", NOTICE)
        for name in ("LICENSE", "AUTHORS", "stroke.dict.yaml"):
            put("source/" + name, (SRC / name).read_bytes())
        put("source/build_rare_handwriting.py", Path(__file__).read_text("utf-8"))
        put("source/handwriting-readings.tsv", (ASSETS / "handwriting-readings.tsv").read_text("utf-8"))
        put("licenses/GPL-3.0.txt", (ROOT / "LICENSE").read_text("utf-8"))
        put("licenses/pinyin-data-MIT.txt", (ASSETS / "licenses/pinyin-data-MIT.txt").read_text("utf-8"))
        put("licenses/order-CC0.txt", (SRC / "license-cc0.txt").read_bytes())
        for name in ("LICENSE.txt", "README.txt", "THANKS.txt"):
            put("licenses/Jigmo/" + name, z.read(name))
    print(json.dumps(stats, indent=2))


def catalog_part(target):
    digest = sha256(target.read_bytes()).hexdigest()
    url = f"https://github.com/Mayleaves/KongyeKeyboard/releases/download/rare-handwriting-{digest[:12]}/{target.name}"
    return dict(name=target.name, url=url, path="private:resources/rare-handwriting/" + target.name,
                bytes=target.stat().st_size, sha256=digest)


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--fetch", action="store_true")
    args.add_argument("--catalog", action="store_true")
    options = args.parse_args()
    verify(options.fetch)
    target = OUT / "rare-handwriting.kyhw"
    tmp = target.with_suffix(".kyhw.tmp")
    generate(tmp)
    tmp.replace(target)
    part = catalog_part(target)
    print(part)
    if options.catalog:
        catalog = ASSETS / "resource-packs.json"
        doc = json.loads(catalog.read_text("utf-8"))
        pack = dict(id="rare-handwriting", title="生僻字手写增强包",
                    summary="按笔顺和字形补充手写候选，离线查看生僻字读音。", files=[part])
        doc["packs"] = [pack] + [p for p in doc["packs"] if p["id"] != pack["id"]]
        catalog.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
