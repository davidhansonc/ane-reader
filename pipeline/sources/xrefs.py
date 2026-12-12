"""Cross-references and versification maps.

- versemap: STEPBible TVTMS (CC BY, STEPBible.org). Maps English (KJV), Septuagint (Rahlfs) and
  Vulgate verse numbers to the Hebrew (Masoretic) numbers the library uses, so the app's Go to box
  can take a reference in any of those numberings. Only verses whose number differs are stored.
- xrefs: OpenBible.info cross-references (CC BY, about 340,000 links between Bible verses), with
  their English numbering converted to Hebrew numbering through TVTMS. New Testament verses point
  to the Coptic New Testament, the only New Testament in the library.
- xrefs: Sefaria's links between the Bible and the Mishnah, Talmuds, Midrash and other texts in the
  library, when the Sefaria export on Hugging Face offers its links files.
"""
from __future__ import annotations

import csv
import json
import io
import re
import sys
import urllib.parse
import zipfile
from pathlib import Path

import bible
from db import Writer
from net import fetch, fetch_json

TVTMS_URL = ("https://raw.githubusercontent.com/STEPBible/STEPBible-Data/master/Versification/" + urllib.parse.quote(
    "TVTMS - Translators Versification Traditions with Methodology for Standardisation for "
    "Eng+Heb+Lat+Grk+Others - STEPBible.org CC BY.txt"))
OPENBIBLE_URL = "https://a.openbible.info/data/cross-references.zip"
HF_TREE = "https://huggingface.co/api/models/Sefaria/database_export/tree/main/"
HF_FILE = "https://huggingface.co/Sefaria/database_export/resolve/main/"

SCHEMA = """
CREATE TABLE IF NOT EXISTS versemap (
    scheme TEXT NOT NULL,        -- eng | lxx | vul
    book TEXT NOT NULL,          -- USFM id
    ch INTEGER NOT NULL,
    v INTEGER NOT NULL,          -- 0 = a psalm title that is not a verse in that numbering
    to_ch INTEGER NOT NULL,      -- Hebrew (Masoretic) chapter and verse
    to_v INTEGER NOT NULL,
    PRIMARY KEY (scheme, book, ch, v)
) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS xrefs (
    book_id INTEGER NOT NULL,    -- the passage the link is from (books.id + passage ref)
    ref TEXT NOT NULL,
    to_book INTEGER NOT NULL,    -- where it points
    to_ref TEXT,
    to_end TEXT,                 -- end of a range: a ref in the same book, or "chapter:verse"
    votes INTEGER NOT NULL DEFAULT 0,
    source TEXT NOT NULL         -- openbible | sefaria
);
"""

# TVTMS columns -> scheme
COLS = {"eng": ("English KJV", "English", "English-KJV", "English KJV (+NIV etc)"),
        "heb": ("Hebrew",), "lat": ("Latin",), "grc": ("Greek",)}
SCHEMES = {"eng": "eng", "grc": "lxx", "lat": "vul"}
ROW_TYPES = re.compile(r"^(OneToOne|SubdividedVerse|Merged\w*|TextMayBeMissing|LongVerse\w*|EngTitle\w*|\w*Verse\w*)$")
CELL = re.compile(r"^([1-4]?[A-Za-z]{2,3})\.(\d+):(Title|\d+)(?:\.\d+)?(?:-(\d+)(?:\.\d+)?)?$")

# OpenBible's book names -> USFM
OSIS = {
    "Gen": "GEN", "Exod": "EXO", "Lev": "LEV", "Num": "NUM", "Deut": "DEU", "Josh": "JOS", "Judg": "JDG",
    "Ruth": "RUT", "1Sam": "1SA", "2Sam": "2SA", "1Kgs": "1KI", "2Kgs": "2KI", "1Chr": "1CH", "2Chr": "2CH",
    "Ezra": "EZR", "Neh": "NEH", "Esth": "EST", "Job": "JOB", "Ps": "PSA", "Prov": "PRO", "Eccl": "ECC",
    "Song": "SNG", "Isa": "ISA", "Jer": "JER", "Lam": "LAM", "Ezek": "EZK", "Dan": "DAN", "Hos": "HOS",
    "Joel": "JOL", "Amos": "AMO", "Obad": "OBA", "Jonah": "JON", "Mic": "MIC", "Nah": "NAM", "Hab": "HAB",
    "Zeph": "ZEP", "Hag": "HAG", "Zech": "ZEC", "Mal": "MAL", "Matt": "MAT", "Mark": "MRK", "Luke": "LUK",
    "John": "JHN", "Acts": "ACT", "Rom": "ROM", "1Cor": "1CO", "2Cor": "2CO", "Gal": "GAL", "Eph": "EPH",
    "Phil": "PHP", "Col": "COL", "1Thess": "1TH", "2Thess": "2TH", "1Tim": "1TI", "2Tim": "2TI", "Titus": "TIT",
    "Phlm": "PHM", "Heb": "HEB", "Jas": "JAS", "1Pet": "1PE", "2Pet": "2PE", "1John": "1JN", "2John": "2JN",
    "3John": "3JN", "Jude": "JUD", "Rev": "REV",
}


def _cell(s: str):
    s = s.strip().rstrip("*")
    m = CELL.match(s)
    if not m:
        return None
    book, ch, v1, v2 = m.groups()
    a = 0 if v1 == "Title" else int(v1)
    b = int(v2) if v2 else a
    return book.upper(), int(ch), list(range(a, b + 1))


def parse_tvtms(text: str) -> dict[str, dict[tuple[str, int, int], tuple[int, int]]]:
    """scheme -> {(book, ch, v): (heb_ch, heb_v)}, from the condensed table."""
    out: dict[str, dict] = {s: {} for s in SCHEMES.values()}
    start = text.find("#DataStart(Condensed)")
    end = text.find("#DataEnd(Condensed)")
    cols: dict[str, int] | None = None
    for line in text[start:end].splitlines():
        f = line.split("\t")
        t = f[0].strip()
        if t.startswith("$") or t == "BIBLES":
            names = [c.strip().rstrip("*").strip() for c in f[1:]]
            found = {k: next((i for i, n in enumerate(names) if n in alts), None) for k, alts in COLS.items()}
            cols = {k: i + 1 for k, i in found.items() if i is not None} if any(names) else None
            continue
        if not cols or "heb" not in cols or not ROW_TYPES.match(t):
            continue
        heb = _cell(f[cols["heb"]]) if cols["heb"] < len(f) else None
        if not heb:
            continue
        for col, scheme in SCHEMES.items():
            i = cols.get(col)
            src = _cell(f[i]) if i is not None and i < len(f) else None
            if not src or src[0] != heb[0]:
                continue
            vs, hv = src[2], heb[2]
            if len(vs) == len(hv):
                pairs = zip(vs, hv)
            elif len(vs) == 1:
                pairs = [(vs[0], hv[0])]
            elif len(hv) == 1:
                pairs = [(v, hv[0]) for v in vs]
            else:
                continue
            for v, h in pairs:
                k = (src[0], src[1], v)
                if (src[1], v) != (heb[1], h) and k not in out[scheme]:
                    out[scheme][k] = (heb[1], h)
    return out


def _text(url: str, corpora: Path, name: str) -> bytes | None:
    p = corpora / "xrefs" / name
    if p.exists() and p.stat().st_size:
        return p.read_bytes()
    return fetch(url, timeout=300)


def load(w: Writer, corpora: Path):
    con = w.con
    con.executescript(SCHEMA)
    stats: dict[str, int] = {}

    raw = _text(TVTMS_URL, corpora, "tvtms.txt")
    maps = parse_tvtms(raw.decode("utf-8", "replace")) if raw else {}
    for scheme, m in maps.items():
        con.executemany("INSERT OR IGNORE INTO versemap VALUES (?,?,?,?,?,?)",
                        [(scheme, b, c, v, c2, v2) for (b, c, v), (c2, v2) in m.items()])
        stats[f"versemap-{scheme}"] = len(m)
        print(f"  versemap {scheme}: {len(m)}", file=sys.stderr)
    eng = maps.get("eng", {})

    def bible_book(usfm: str):
        h = w.works.get(bible.work_key(usfm)) or w.works.get(f"coptic.nt.{usfm}")
        return h

    def to_mt(usfm: str, ch: int, v: int) -> tuple[int, int]:
        return eng.get((usfm, ch, v), (ch, v))

    # OpenBible.info
    n = 0
    data = _text(OPENBIBLE_URL, corpora, "cross-references.zip")
    try:
        n = _openbible(w, data, bible_book, to_mt) if data else 0
    except Exception as ex:
        print(f"  openbible failed: {ex}", file=sys.stderr)
    stats["xrefs-openbible"] = n
    print(f"  openbible cross-references: {n}", file=sys.stderr)

    try:
        stats["xrefs-sefaria"] = _sefaria_links(w)
    except Exception as ex:  # the links files are optional
        print(f"  sefaria links skipped: {ex}", file=sys.stderr)
        stats["xrefs-sefaria"] = 0
    con.execute("CREATE INDEX IF NOT EXISTS xrefs_from ON xrefs(book_id, ref)")
    con.execute("INSERT OR REPLACE INTO meta VALUES ('xrefs', ?)", (
        "Cross-references: OpenBible.info (CC BY). Sefaria links (CC BY-SA/CC0 per text). "
        "Versification: STEPBible TVTMS (CC BY, STEPBible.org).",))
    con.execute("INSERT OR REPLACE INTO meta VALUES ('xrefs_counts', ?)", (json.dumps(stats),))
    return stats


def _openbible(w: Writer, data: bytes, bible_book, to_mt) -> int:
    con = w.con
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        name = next(x for x in z.namelist() if x.endswith(".txt"))
        lines = z.read(name).decode("utf-8", "replace").splitlines()
    rows = []
    for line in lines[1:]:
        f = line.split("\t")
        if len(f) < 3:
            continue
        try:
            votes = int(f[2])
        except ValueError:
            continue
        if votes < 0:
            continue
        a = _osis(f[0])
        b0, _, b1 = f[1].partition("-")
        b = _osis(b0)
        e = _osis(b1) if b1 else None
        if not a or not b:
            continue
        ha, hb = bible_book(a[0]), bible_book(b[0])
        if not ha or not hb:
            continue
        ac, av = to_mt(*a)
        bc, bv = to_mt(*b)
        ba = ha.books.get(str(ac))
        bb = hb.books.get(str(bc))
        if not ba or not bb:
            continue
        end = None
        if e and e[0] == b[0]:
            ec, ev = to_mt(*e)
            end = str(ev) if ec == bc else f"{ec}:{ev}"
        rows.append((ba[0], str(av), bb[0], str(bv), end, votes, "openbible"))
    con.executemany("INSERT INTO xrefs VALUES (?,?,?,?,?,?,?)", rows)
    return len(rows)


def _osis(s: str):
    p = s.strip().split(".")
    if len(p) != 3 or p[0] not in OSIS:
        return None
    try:
        return OSIS[p[0]], int(p[1]), int(p[2])
    except ValueError:
        return None


# --- Sefaria links -------------------------------------------------------------

def _hf_files(path: str, depth: int = 0) -> list[dict]:
    page = fetch_json(HF_TREE + urllib.parse.quote(path), delay=0.3)
    out = []
    for item in page if isinstance(page, list) else []:
        if item.get("type") == "directory" and depth < 3:
            out.extend(_hf_files(item["path"], depth + 1))
        elif item.get("path", "").endswith(".csv"):
            out.append(item)
    return out


def _sefaria_links(w: Writer) -> int:
    files = []
    for root in ("links", "export/links", "csv/links"):
        files = _hf_files(root)
        if files:
            break
    print(f"  sefaria links files: {[f.get('path') for f in files][:20]}", file=sys.stderr)
    if not files:
        return 0
    titles: dict[str, object] = {}
    for key, h in w.works.items():
        if key.startswith("sefaria."):
            titles[key[8:]] = h
    for sef, usfm in bible.SEFARIA_TO_ID.items():
        h = w.works.get(bible.work_key(usfm))
        if h:
            titles[sef] = h
    refs_cache: dict[int, set[str]] = {}

    def refs(book_id: int) -> set[str]:
        s = refs_cache.get(book_id)
        if s is None:
            s = {r for (r,) in w.con.execute("SELECT DISTINCT ref FROM passages WHERE book_id = ?", (book_id,))}
            refs_cache[book_id] = s
        return s

    def resolve(cit: str):
        title, _, loc = cit.strip().rpartition(" ")
        h = titles.get(title)
        if not h or not loc:
            return None
        start, _, end = loc.partition("-")
        sec = start.split(":")
        if sec[0] in h.books:
            bid, ref = h.books[sec[0]][0], ".".join(sec[1:]) or None
        elif "" in h.books or None in h.books:
            bid, ref = (h.books.get("") or h.books.get(None))[0], ".".join(sec)
        else:
            return None
        if ref is not None and ref not in refs(bid):
            ref = None
        end_ref = None
        if end and ref is not None:
            esec = end.split(":")
            end_ref = esec[-1] if len(esec) == 1 else ":".join(esec)
        return bid, ref, end_ref

    n = 0
    seen = set()
    for f in files:
        if f.get("size", 0) > 600_000_000:
            continue
        data = fetch(HF_FILE + urllib.parse.quote(f["path"]), timeout=600, cache=False)
        if not data:
            continue
        rd = csv.reader(io.StringIO(data.decode("utf-8", "replace")))
        head = next(rd, [])
        lower = [h.strip().lower() for h in head]
        try:
            i1, i2 = lower.index("citation 1"), lower.index("citation 2")
        except ValueError:
            i1, i2 = 0, 1
        it = lower.index("conection type") if "conection type" in lower else (
            lower.index("connection type") if "connection type" in lower else None)
        rows = []
        for r in rd:
            if len(r) <= max(i1, i2):
                continue
            kind = r[it].strip().lower() if it is not None and it < len(r) else ""
            if kind == "commentary":
                continue
            a, b = resolve(r[i1]), resolve(r[i2])
            if not a or not b or a[0] == b[0]:
                continue
            for x, y in ((a, b), (b, a)):
                if x[1] is None:
                    continue
                k = (x[0], x[1], y[0], y[1])
                if k in seen:
                    continue
                seen.add(k)
                rows.append((x[0], x[1], y[0], y[1], y[2], 0, "sefaria"))
        w.con.executemany("INSERT INTO xrefs VALUES (?,?,?,?,?,?,?)", rows)
        n += len(rows)
        print(f"  {f['path']}: {len(rows)} links", file=sys.stderr)
    return n
