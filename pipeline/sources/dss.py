"""Dead Sea Scrolls from ETCBC/dss (Martin Abegg's transcriptions in Text-Fabric, CC BY-NC 4.0)."""
from __future__ import annotations

import re
from pathlib import Path

import bible
from sources import dss_names
from db import ANCIENT, ORIGINAL, Writer

LICENSE = "CC BY-NC 4.0"
SOURCE = "https://github.com/ETCBC/dss"
HEBREW = re.compile(r"[א-ת]")

# DSS biblical book names -> USFM ids
DSS_BOOKS = {
    "Gen": "GEN", "Exod": "EXO", "Lev": "LEV", "Num": "NUM", "Deut": "DEU", "Josh": "JOS", "Judg": "JDG",
    "1Sam": "1SA", "2Sam": "2SA", "1Kgs": "1KI", "2Kgs": "2KI", "Isa": "ISA", "Jer": "JER", "Ezek": "EZK",
    "Hos": "HOS", "Joel": "JOL", "Amos": "AMO", "Obad": "OBA", "Jonah": "JON", "Mic": "MIC", "Nah": "NAM",
    "Hab": "HAB", "Zeph": "ZEP", "Hag": "HAG", "Zech": "ZEC", "Mal": "MAL", "Ps": "PSA", "Prov": "PRO",
    "Job": "JOB", "Song": "SNG", "Ruth": "RUT", "Lam": "LAM", "Qoh": "ECC", "Eccl": "ECC", "Esth": "EST",
    "Dan": "DAN", "Ezra": "EZR", "Neh": "NEH", "1Chr": "1CH", "2Chr": "2CH", "Sam": "1SA",
}


def load(w: Writer, corpora: Path):
    from tf.fabric import Fabric

    root = corpora / "dss" / "tf"
    if not root.exists():
        print("  missing dss")
        return
    version = sorted((p for p in root.iterdir() if p.is_dir()), key=lambda p: [int(x) if x.isdigit() else x for x in re.split(r"[.]", p.name)])[-1]
    TF = Fabric(locations=str(version), silent="deep")
    api = TF.loadAll(silent="deep")
    F, L, T, Fs = api.F, api.L, api.T, api.Fs

    def has(name):
        try:
            return Fs(name) is not None
        except Exception:  # noqa: BLE001
            return False

    # Pick the format that renders the text in Hebrew letters only: text-orig-full where it exists,
    # else the "text-" format whose sample has Hebrew and the fewest Latin letters (never "lex-",
    # which renders lexeme codes).
    sample_lines = list(F.otype.s("line"))[:200:20]
    formats = sorted(T.formats)
    print(f"  dss formats: {formats}")
    fmt = None
    best = None
    for f in formats:
        if not f.startswith("text-"):
            continue
        try:
            sample = " ".join(T.text(ln, fmt=f) for ln in sample_lines)
        except Exception:  # noqa: BLE001
            continue
        if not HEBREW.search(sample):
            continue
        score = (len(re.findall(r"[A-Za-z]", sample)), f != "text-orig-full", f)
        if best is None or score < best:
            best, fmt = score, f
    print(f"  dss: {version.name}, format {fmt}")

    def tidy(t: str) -> str:
        # ׳ marks a morpheme (suffix) boundary in the ETCBC encoding and ╱ the end of a line:
        # neither is written in the scroll.
        return re.sub(r"\s+", " ", t.replace("׳", "").replace("╱", "")).strip()

    def line_text(ln):
        return tidy(T.text(ln, fmt=fmt) if fmt else T.text(ln))

    for scroll in F.otype.s("scroll"):
        name = F.scroll.v(scroll)
        biblical = has("biblical") and any(F.biblical.v(wd) for wd in L.d(scroll, "word")[:50])
        group = ("Dead Sea Scrolls", "Biblical manuscripts" if biblical else "Non-biblical scrolls")
        gid = w.group(group)
        books: list[str] = []
        chapters: dict[str, list[int]] = {}
        if biblical and has("book"):
            for wd in L.d(scroll, "word"):
                b = DSS_BOOKS.get(F.book.v(wd) or "")
                nm = bible.NAMES.get(b) if b else None
                if nm and nm not in books:
                    books.append(nm)
                if nm and has("chapter"):
                    try:
                        chapters.setdefault(nm, []).append(int(F.chapter.v(wd)))
                    except (TypeError, ValueError):
                        pass
        ranges = []
        for nm in books:
            cs = chapters.get(nm) or []
            ranges.append(nm if not cs else f"{nm} {min(cs)}" if min(cs) == max(cs) else f"{nm} {min(cs)}–{max(cs)}")
        work = w.work(gid, f"dss.{name}", dss_names.title(name, books), citation="fragment.line",
                      info=dss_names.info(name, ranges))
        vid = w.version(work, "dss", "Hebrew/Aramaic · Abegg transcription", "hbo", ORIGINAL,
                        license=LICENSE, source=SOURCE)
        for frag in L.d(scroll, "fragment"):
            fname = F.fragment.v(frag) or "?"
            for ln in L.d(frag, "line"):
                t = line_text(ln)
                if t:
                    w.passage(work, vid, fname, f"Fragment {fname}", str(F.line.v(ln) or "?"), t, "dss")

        # Biblical scrolls also become a parallel version of the Bible book, verse by verse.
        if biblical and has("book") and has("chapter") and has("verse"):
            verses: dict[tuple, list[str]] = {}
            order: list[tuple] = []
            for wd in L.d(scroll, "word"):
                b, c, v = F.book.v(wd), F.chapter.v(wd), F.verse.v(wd)
                if not (b and c and v):
                    continue
                key = (b, str(c), str(v))
                if key not in verses:
                    verses[key] = []
                    order.append(key)
                verses[key].append(T.text(wd, fmt=fmt) if fmt else T.text(wd))
            for (b, c, v) in order:
                book_id = DSS_BOOKS.get(b)
                if not book_id:
                    continue
                bgid = w.group(bible.group_path(book_id), native=bible.SECTION_NATIVE)
                native = next((x[2] for x in bible.TANAKH if x[0] == book_id), None)
                bwork = w.work(bgid, bible.work_key(book_id), bible.NAMES[book_id], title_native=native)
                bvid = w.version(bwork, f"dss.{name}", f"Hebrew · {name} (Dead Sea Scroll)", "hbo", ANCIENT,
                                 license=LICENSE, source=SOURCE)
                w.passage(bwork, bvid, c, f"Chapter {c}", v, tidy("".join(verses[(b, c, v)])), "dss-bible")
