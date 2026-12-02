#!/usr/bin/env python3
"""
Builds the public-domain Bible text and cross-reference files Pastor's Corner bundles
(src/main/resources/pastor/bible/*.tsv.gz). Run by hand; the output is committed.

Sources (all public domain except the cross-references, which are CC-BY and credited in the app):
  KJV  scrollmapper/bible_databases formats/json/KJV.json   (King James Version, 1769)
  ASV  scrollmapper/bible_databases formats/json/ASV.json   (American Standard Version, 1901)
  WEB  ebible.org eng-web_vpl.zip                             (World English Bible, public domain)
  XREF a.openbible.info/data/cross-references.zip             (OpenBible.info, CC-BY)

Text is copied word for word; nothing is edited. Only the 66 books of the Protestant canon are kept.
Usage: python3 tools/build-bible-data.py <workdir> <out-dir>
"""
import gzip, json, os, re, sys, urllib.request, zipfile

SCROLL = "https://raw.githubusercontent.com/scrollmapper/bible_databases/master/formats/json/{}.json"
WEB_URL = "https://ebible.org/Scriptures/eng-web_vpl.zip"
XREF_URL = "https://a.openbible.info/data/cross-references.zip"
_USFM_UNUSED = ["GEN","EXO","LEV","NUM","DEU","JOS","JDG","RUT","1SA","2SA","1KI","2KI","1CH","2CH","EZR","NEH","EST","JOB","PSA","PRO",
        "ECC","SNG","ISA","JER","LAM","EZK","DAN","HOS","JOL","AMO","OBA","JON","MIC","NAM","HAB","ZEP","HAG","ZEC","MAL",
        "MAT","MRK","LUK","JHN","ACT","ROM","1CO","2CO","GAL","EPH","PHP","COL","1TH","2TH","1TI","2TI","TIT","PHM","HEB",
        "JAS","1PE","2PE","1JN","2JN","3JN","JUD","REV"]
# Book codes used by ebible.org's eng-web_vpl.txt (older Paratext style; deuterocanon codes are skipped).
VPL = ["GEN","EXO","LEV","NUM","DEU","JOS","JDG","RUT","1SA","2SA","1KI","2KI","1CH","2CH","EZR","NEH","EST","JOB","PSA","PRO",
       "ECC","SOL","ISA","JER","LAM","EZE","DAN","HOS","JOE","AMO","OBA","JON","MIC","NAH","HAB","ZEP","HAG","ZEC","MAL",
       "MAT","MAR","LUK","JOH","ACT","ROM","1CO","2CO","GAL","EPH","PHI","COL","1TH","2TH","1TI","2TI","TIT","PHM","HEB",
       "JAM","1PE","2PE","1JO","2JO","3JO","JUD","REV"]
OSIS = ["Gen","Exod","Lev","Num","Deut","Josh","Judg","Ruth","1Sam","2Sam","1Kgs","2Kgs","1Chr","2Chr","Ezra","Neh","Esth","Job","Ps","Prov",
        "Eccl","Song","Isa","Jer","Lam","Ezek","Dan","Hos","Joel","Amos","Obad","Jonah","Mic","Nah","Hab","Zeph","Hag","Zech","Mal",
        "Matt","Mark","Luke","John","Acts","Rom","1Cor","2Cor","Gal","Eph","Phil","Col","1Thess","2Thess","1Tim","2Tim","Titus","Phlm","Heb",
        "Jas","1Pet","2Pet","1John","2John","3John","Jude","Rev"]

def fetch(url, path):
    if not os.path.exists(path):
        urllib.request.urlretrieve(url, path)
    return path

def clean(t):
    return re.sub(r"\s+", " ", t.replace("\t", " ")).strip()

def write(out, name, rows):
    with gzip.open(os.path.join(out, name), "wt", encoding="utf-8", compresslevel=9) as f:
        for r in rows:
            f.write("\t".join(str(x) for x in r) + "\n")
    print(name, len(rows))

def scroll(work, code):
    d = json.load(open(fetch(SCROLL.format(code), os.path.join(work, code + ".json")), encoding="utf-8"))
    rows = []
    for bi, book in enumerate(d["books"][:66], start=1):
        for ch in book["chapters"]:
            for v in ch["verses"]:
                rows.append((bi, ch["chapter"], v["verse"], clean(v["text"])))
    return rows

def web(work):
    z = zipfile.ZipFile(fetch(WEB_URL, os.path.join(work, "web.zip")))
    text = z.read("eng-web_vpl.txt").decode("utf-8-sig")
    rows = []
    for line in text.splitlines():
        m = re.match(r"^(\w{3}) (\d+):(\d+) (.*)$", line)
        if not m or m.group(1) not in VPL: continue
        t = clean(m.group(4))
        if t: rows.append((VPL.index(m.group(1)) + 1, int(m.group(2)), int(m.group(3)), t))
    return rows

def xrefs(work, min_votes):
    z = zipfile.ZipFile(fetch(XREF_URL, os.path.join(work, "xref.zip")))
    rows = []
    def parse(r):
        p = r.split(".")
        return OSIS.index(p[0]) + 1, int(p[1]), int(p[2])
    for line in z.read("cross_references.txt").decode("utf-8").splitlines()[1:]:
        f = line.split("\t")
        if len(f) < 3 or int(f[2]) < min_votes: continue
        try:
            a = parse(f[0]); to = f[1].split("-"); b = parse(to[0]); e = parse(to[1]) if len(to) > 1 else b
        except (ValueError, IndexError):
            continue
        if e[0] != b[0] or e[1] != b[1]: e = b          # a range crossing chapters is cut to its first verse
        rows.append((a[0], a[1], a[2], b[0], b[1], b[2], e[2], int(f[2])))
    return rows

if __name__ == "__main__":
    work, out = sys.argv[1], sys.argv[2]
    os.makedirs(work, exist_ok=True); os.makedirs(out, exist_ok=True)
    write(out, "kjv.tsv.gz", scroll(work, "KJV"))
    write(out, "asv.tsv.gz", scroll(work, "ASV"))
    write(out, "web.tsv.gz", web(work))
    write(out, "xref.tsv.gz", xrefs(work, 5))
