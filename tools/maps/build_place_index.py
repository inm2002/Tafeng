"""Rebuild the offline area index from two pinned data archives, without running their code.

Place @vant/area-data 2.2.0's npm tarball (vant-area-data.tgz) and geonamescache
2.0.0's PyPI wheel in build/map-gazetteer. See app/src/main/assets/licenses.
"""
from collections import Counter, defaultdict
from pathlib import Path
import base64
import hashlib
import json
import re
import tarfile
import zipfile

root = Path(__file__).resolve().parents[2]
inputs = root / "build/map-gazetteer"
assets = root / "app/src/main/assets"
data = assets / "map"
vant = inputs / "vant-area-data.tgz"
wheel = inputs / "geonamescache-2.0.0-py3-none-any.whl"
if base64.b64encode(hashlib.sha512(vant.read_bytes()).digest()).decode() != (
    "H1payEoXLnUqTNPdt2zftv0yoZBP8AZF69XntMqqGOn5LGtuaZ/VeRXQnJLiBPgGuHs2sXPgZ4gUVGp4Cg154w=="
) or hashlib.sha256(wheel.read_bytes()).hexdigest() != (
    "24fdaaeaf236f88786dec8c0ab55447f5f7f95ef6c094e79fa9ef74114ea1fe2"
):
    raise ValueError("Unexpected source archive")

with tarfile.open(vant) as z:
    source = z.extractfile("package/dist/index.js").read().decode()
    license_text = z.extractfile("package/LICENSE").read().decode()
provinces, cities, areas = [
    dict(re.findall(r"(\d{6}): '([^']+)'", section))
    for section in re.findall(r"_list: \{([^}]+)\}", source)
]
if (len(provinces), len(cities), len(areas)) != (34, 369, 3478):
    raise ValueError("Unexpected area data format")
catalog = (root / "app/src/main/java/cn/roadmeter/MapPackDownloads.kt").read_text("utf8")
regions = {name: slug for slug, name in re.findall(r"^([a-z-]+) (\S+) \d", catalog, re.M)}
rows = []
for code, city in cities.items():
    province = provinces[code[:2] + "0000"]
    slug, = (regions[key] for key in regions if province.startswith(key))
    if city == province or "直辖" in city or city == "县":
        city = ""
    districts = [n for k, n in areas.items() if k[:4] == code[:4] and n not in ("市辖区", city)]
    rows.append((slug, city, " ".join(districts)))

# Keep curated centres first. Only add a city when its Chinese name is unique in
# the province, the GeoNames administrative code agrees and the map contains it.
centres = data / "city-centers.tsv"
marker = "# Additional GeoNames centres"
curated = centres.read_text("utf8").split(marker)[0].rstrip() + "\n"
borders = json.loads((data / "region-coverage.json").read_text("utf8"))
with zipfile.ZipFile(wheel) as z:
    points = json.loads(z.read("geonamescache/data/cities500.json"))


def inside(ring, x, y):
    result = False
    a = ring[-1]
    for b in ring:
        if (a[1] > y) != (b[1] > y) and x < (b[0]-a[0]) * (y-a[1]) / (b[1]-a[1]) + a[0]:
            result = not result
        a = b
    return result


known = set()
used = set()
codes = defaultdict(set)
for line in curated.splitlines():
    if line.startswith("#"):
        continue
    slug, name, lat, lon, gid = line.split("\t")
    known.add((slug, name))
    used.add(gid)
    if points[gid]["countrycode"] == "CN":
        codes[slug].add(points[gid]["admin1code"])
aliases = defaultdict(list)
for gid, place in points.items():
    if place["countrycode"] == "CN" and place["population"] >= 80000 and gid not in used:
        for alias in {n.removesuffix("市") for n in place["alternatenames"]}:
            aliases[alias].append(place)
names = Counter((slug, n[:-1]) for slug, city, areas in rows
                for n in [city, *areas.split()] if n.endswith("市"))
extra = []
for (slug, name), count in sorted(names.items()):
    if (slug, name) in known or count != 1:
        continue
    candidates = [p for p in aliases[name] if p["admin1code"] in codes[slug] and
                  sum(inside(ring, p["longitude"], p["latitude"]) for ring in borders[slug]) % 2]
    if len(candidates) == 1:
        p, = candidates
        if str(p["geonameid"]) not in used:
            used.add(str(p["geonameid"]))
            extra.append(f"{slug}\t{name}\t{p['latitude']:.5f}\t{p['longitude']:.5f}\t{p['geonameid']}\n")
centres.write_text(curated + marker + "\n" + "".join(extra), encoding="utf8", newline="\n")
(data / "place-names.tsv").write_text("".join("\t".join(row) + "\n" for row in rows),
                                     encoding="utf8", newline="\n")
(assets / "licenses/VantAreaData.txt").write_text(
    "Offline city and district search names, grouped by map region.\n"
    "@vant/area-data 2.2.0\nhttps://github.com/youzan/vant/tree/main/packages/vant-area-data\n\n"
    + license_text.strip() + "\n", encoding="utf8", newline="\n")
print(len(rows), "groups,", len(extra), "additional centres")
