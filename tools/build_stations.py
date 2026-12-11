"""Build stations.json (CFR station code -> name, lat, lon) from the data.gov.ro
timetable XMLs and an OSM Overpass dump.  Usage:
  python -I build_stations.py <govdata_dir> <osm_json> <out_json>
"""
import sys, os, json, re, unicodedata, collections
import xml.etree.ElementTree as ET

sys.stdout.reconfigure(encoding="utf-8")
gov_dir, osm_path, out_path = sys.argv[1:4]

def norm(s: str) -> str:
    s = s.lower().replace("ş", "s").replace("ţ", "t")
    s = unicodedata.normalize("NFKD", s)
    s = "".join(ch for ch in s if not unicodedata.combining(ch))
    s = s.replace("-", " ").replace(".", " ")
    toks = [t for t in re.split(r"\s+", s) if t]
    drop = {"hm", "h", "hc", "halta", "gr", "a", "b", "c", "statia", "gara", "cf", "pod"}
    toks = [t for t in toks if t not in drop]
    return " ".join(toks)

# --- stations used in timetables
names = {}
weekday_masks = collections.Counter()
tips = collections.Counter()
wraps = 0
trains = 0
for fn in sorted(os.listdir(gov_dir)):
    if not fn.endswith(".xml"):
        continue
    root = ET.parse(os.path.join(gov_dir, fn)).getroot()
    for t in root.iter("Tren"):
        trains += 1
        prev = -1
        for e in t.iter("ElementTrasa"):
            names[e.get("CodStaOrigine")] = e.get("DenStaOrigine")
            names[e.get("CodStaDest")] = e.get("DenStaDestinatie")
            p, s = int(e.get("OraP")), int(e.get("OraS"))
            if p < prev or s < p:
                wraps += 1
                break
            prev = s
        for c in t.iter("CalendarTren"):
            weekday_masks[int(c.get("Zile")) & 127] += 1
            tips[c.get("Tip")] += 1
print(f"trains={trains} stations={len(names)} trains_with_midnight_wrap={wraps}")
print("calendar Tip:", dict(tips))
print("weekday masks (top):", weekday_masks.most_common(8))

# --- OSM
osm = json.load(open(osm_path, encoding="utf-8"))["elements"]
by_uic = {}
by_name = collections.defaultdict(list)
for el in osm:
    tags = el.get("tags", {})
    if "lat" not in el:
        continue
    for ref in str(tags.get("uic_ref", "")).split(";"):
        ref = ref.strip()
        if ref.startswith("53") and len(ref) == 7:
            by_uic.setdefault(ref[2:], (el["lat"], el["lon"]))
    for key in ("name", "name:ro", "official_name", "alt_name", "old_name"):
        if key in tags:
            for n in tags[key].split(";"):
                by_name[norm(n)].append((el["lat"], el["lon"]))

out = []
stats = collections.Counter()
for code, name in sorted(names.items()):
    pos = by_uic.get(code.zfill(5))
    how = "uic"
    if pos is None:
        cands = by_name.get(norm(name), [])
        # accept a name match only if all candidates are within ~3 km (same place)
        if cands and all(abs(a - cands[0][0]) < 0.03 and abs(b - cands[0][1]) < 0.04 for a, b in cands):
            pos, how = cands[0], "name"
    if pos is None:
        stats["missing"] += 1
        continue
    stats[how] += 1
    out.append({"c": int(code), "n": name, "la": round(pos[0], 6), "lo": round(pos[1], 6)})

print("match:", dict(stats))
json.dump(out, open(out_path, "w", encoding="utf-8"), ensure_ascii=False, separators=(",", ":"))
print("wrote", out_path, len(out))
