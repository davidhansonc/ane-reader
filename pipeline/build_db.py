"""Build ane.db from the corpora (see fetch.sh) and the online sources (Sefaria, ETCSL).

    python pipeline/build_db.py                          # everything
    python pipeline/build_db.py --only bible peshitta     # some sources
    python pipeline/build_db.py --books GEN RUT --limit 50 --out dev.db   # quick dev build
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import net  # noqa: E402
from db import Writer  # noqa: E402

SOURCES = ["bible", "peshitta", "targums", "dss", "rabbinic", "coptic", "oracc", "etcsl", "cdli", "xrefs"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(HERE.parent / "app/src/main/assets/ane.db"))
    ap.add_argument("--corpora", default=str(HERE.parent / "corpora"))
    ap.add_argument("--only", nargs="*", choices=SOURCES)
    ap.add_argument("--books", nargs="*", help="Bible books to include (USFM ids), for dev builds")
    ap.add_argument("--limit", type=int, help="max texts per source/project, for dev builds")
    ap.add_argument("--report", default=str(HERE / "build_report.json"))
    a = ap.parse_args()

    corpora = Path(a.corpora)
    net.CACHE = corpora / "cache"
    out = Path(a.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(".tmp")
    if tmp.exists():
        tmp.unlink()
    w = Writer(str(tmp))
    only = set(a.only or SOURCES)
    books = set(a.books) if a.books else None
    timings = {}

    def step(name, fn):
        if name not in only:
            return None
        t = time.time()
        print(f"== {name}", flush=True)
        try:
            return fn()
        finally:
            timings[name] = round(time.time() - t)
            print(f"   {name}: {timings[name]}s, {sum(w.counts.values())} passages so far", flush=True)

    from sources import cdli, coptic, dss, dss_greek, etcsl, oracc, peshitta, sefaria, usfm, xrefs

    step("bible", lambda: usfm.load(w, corpora, books))
    step("peshitta", lambda: peshitta.load(w, corpora, books))
    step("targums", lambda: sefaria.load_targums(w, books))
    step("dss", lambda: (dss.load(w, corpora), dss_greek.load(w)))
    step("rabbinic", lambda: sefaria.load_rabbinic(w, None))
    step("coptic", lambda: coptic.load(w, corpora, a.limit))
    seen = step("oracc", lambda: oracc.load(w, corpora, a.limit)) or set()
    step("etcsl", lambda: etcsl.load(w, a.limit, corpora))
    step("cdli", lambda: cdli.load(w, corpora, seen, a.limit))
    links = step("xrefs", lambda: xrefs.load(w, corpora)) or {}

    con = w.con
    totals = {
        "groups": con.execute("SELECT COUNT(*) FROM groups").fetchone()[0],
        "works": con.execute("SELECT COUNT(*) FROM works").fetchone()[0],
        "versions": con.execute("SELECT COUNT(*) FROM versions").fetchone()[0],
        "passages": con.execute("SELECT COUNT(*) FROM passages").fetchone()[0],
    }
    by_top = {}
    for name, n in con.execute(
        """SELECT g.name, COUNT(w.id) FROM works w JOIN groups g0 ON g0.id = w.group_id
           JOIN groups g ON g.key = substr(g0.key, 1, CASE WHEN instr(g0.key, '/') > 0 THEN instr(g0.key, '/') - 1 ELSE length(g0.key) END)
           GROUP BY g.name"""):
        by_top[name] = n
    built = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
    sources_line = ", ".join(f"{k}: {v}" for k, v in sorted(w.counts.items()))
    w.finish({"built_at": built, "corpus_versions": sources_line})
    os.replace(tmp, out)
    report = {"built_at": built, "totals": totals, "works_by_collection": by_top,
              "passages_by_source": w.counts, "links": links, "seconds": timings}
    Path(a.report).write_text(json.dumps(report, indent=1, ensure_ascii=False))
    print(json.dumps(report, indent=1, ensure_ascii=False))
    print(f"wrote {out} ({out.stat().st_size / 1e6:.1f} MB)")


if __name__ == "__main__":
    main()
