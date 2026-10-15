"""Reference points for the foot versions of the SPCS 83 zones (EPSG "(ftUS)" / "(ft)" CRSs).

Usage: python3 tools/gen_feet_reference.py > core-survey/src/test/resources/feet_reference.csv
Needs pyproj. Reuses the latitudes/longitudes of core-geodesy's proj_reference.csv.
"""
import csv, re, sys, collections
from pyproj import Transformer
from pyproj.database import query_crs_info

names = {i.name: int(i.code) for i in query_crs_info(auth_name="EPSG", pj_types=["PROJECTED_CRS"]) if not i.deprecated}
base = {n[8:]: c for n, c in names.items() if n.startswith("NAD83 / ") and "(" not in n}
ident = lambda n: re.sub(r"[^A-Za-z0-9]+", "_", n).strip("_").upper()
src = collections.defaultdict(list)
for r in csv.reader(open("core-geodesy/src/test/resources/proj_reference.csv")):
    if r[0].startswith("SPCS83_"):
        src[r[0]].append(r)
out = csv.writer(sys.stdout, lineterminator="\n")
out.writerow(["id", "unit", "lat", "lon", "easting", "northing"])
for n, c in sorted(names.items()):
    m = re.match(r"NAD83 / (.+) \((ftUS|ft)\)$", n)
    if not m or m.group(1) not in base:
        continue
    zid = "SPCS83_" + ident(m.group(1))
    t = Transformer.from_crs(4269, c, always_xy=True)
    for r in src.get(zid, [])[:3]:
        x, y = t.transform(float(r[2]), float(r[1]))
        out.writerow([zid, "US_SURVEY_FOOT" if m.group(2) == "ftUS" else "INTERNATIONAL_FOOT", r[1], r[2], f"{x:.6f}", f"{y:.6f}"])
