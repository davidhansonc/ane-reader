"""Catalogue entries for the Greek manuscripts from the Judean Desert.

No openly licensed transcription of these fragments exists (the editions are in Discoveries in the
Judaean Desert 3, 8 and 9, under copyright), so each fragment gets a short description, a link to
its photographs, and, for biblical ones, the Septuagint text of the passages it preserves.
Run after the Bible step (it reads the Septuagint from the database being built).
"""
from __future__ import annotations

import bible
from db import ANCIENT, ENGLISH, Writer

PHOTOS = "https://www.deadseascrolls.org.il/explore-the-archive/manuscript/{}-1"
GROUP = ("Dead Sea Scrolls", "Greek manuscripts (catalogue)")

# id, siglum, name, description, photo id or None, [(USFM book, chapter, first verse, last verse)]
FRAGMENTS = [
    ("4Q119", "4QLXXLevᵃ", "Leviticus",
     "Parchment, late 2nd or 1st century BCE. One fragment with parts of Leviticus 26:2–16; its text differs from "
     "the main Septuagint manuscripts in several readings. Edition: P. W. Skehan, E. Ulrich, J. E. Sanderson, DJD 9 (1992), 161–165.",
     "4Q119", [("LEV", 26, 2, 16)]),
    ("4Q120", "4QpapLXXLevᵇ", "Leviticus",
     "Papyrus, 1st century BCE. About 100 small fragments from Leviticus 1–6 (1:11 to 6:5). It writes the divine "
     "name as ΙΑΩ (Lev 3:12; 4:27), not κύριος. Edition: DJD 9 (1992), 167–186.",
     "4Q120", [("LEV", 1, 11, 17), ("LEV", 2, 1, 16), ("LEV", 3, 1, 17), ("LEV", 4, 1, 35), ("LEV", 5, 1, 26)]),
    ("4Q121", "4QLXXNum", "Numbers",
     "Parchment, 1st century BCE or CE. Parts of Numbers 3:30–4:14. Edition: DJD 9 (1992), 187–194.",
     "4Q121", [("NUM", 3, 30, 51), ("NUM", 4, 1, 14)]),
    ("4Q122", "4QLXXDeut", "Deuteronomy",
     "Parchment, 2nd century BCE, among the oldest Septuagint manuscripts. A few letters of Deuteronomy 11:4. "
     "Edition: DJD 9 (1992), 195–197.",
     "4Q122", [("DEU", 11, 1, 7)]),
    ("4Q126", "4QUnidentified gr", "Unidentified text",
     "Parchment, 1st century BCE or CE. Small fragments of an unidentified Greek text. Edition: DJD 9 (1992), 219–221.",
     "4Q126", []),
    ("4Q127", "4QpapParaExod gr", "Paraphrase of Exodus",
     "Papyrus, 1st century BCE or CE. A Greek text retelling Exodus, perhaps a paraphrase or a work like Artapanus. "
     "Edition: DJD 9 (1992), 223–242.",
     "4Q127", []),
    ("7Q1", "7QpapLXXExod", "Exodus",
     "Papyrus, about 100 BCE. Parts of Exodus 28:4–7. Cave 7 held only Greek papyri. Edition: M. Baillet, DJD 3 (1962), 142–143.",
     None, [("EXO", 28, 1, 8)]),
    ("7Q2", "7QpapEpJer gr", "Letter of Jeremiah",
     "Papyrus, about 100 BCE. Letter of Jeremiah (Baruch 6) 43–44. Edition: DJD 3 (1962), 143.",
     None, [("LJE", 1, 40, 46)]),
    ("7Q3–19", "7Qpap gr", "Unidentified papyri",
     "Papyri 7Q3–7Q19, mostly very small fragments. 7Q4, 7Q8 and 7Q12 have been identified as 1 Enoch 103 and 105 "
     "(Greek); 7Q5 was claimed for Mark 6:52–53, a reading most scholars reject. Edition: DJD 3 (1962), 143–146.",
     None, []),
    ("8ḤevXIIgr", "8ḤevXIIgr", "Greek Minor Prophets Scroll",
     "Leather scroll from the Cave of Horror, Naḥal Ḥever, late 1st century BCE. Parts of Jonah, Micah, Nahum, "
     "Habakkuk, Zephaniah and Zechariah in a Jewish revision of the Septuagint toward the Hebrew (the kaige "
     "recension); the divine name is written in paleo-Hebrew letters. Edition: E. Tov, DJD 8 (1990).",
     None, [("JON", c, 1, 99) for c in (1, 2, 3, 4)] + [("MIC", c, 1, 99) for c in (1, 2, 3, 4, 5)] +
     [("NAM", c, 1, 99) for c in (1, 2, 3)] + [("HAB", c, 1, 99) for c in (1, 2, 3)] +
     [("ZEP", c, 1, 99) for c in (1, 2, 3)] + [("ZEC", c, 1, 99) for c in (1, 2, 3, 8, 9)]),
    ("Mur108–112", "Mur 108–112", "Greek literary papyri (Murabbaʿat)",
     "Greek literary papyri from Wadi Murabbaʿat, 1st–2nd century CE, including a philosophical text and poetry. "
     "Edition: P. Benoit, J. T. Milik, R. de Vaux, DJD 2 (1961).",
     None, []),
]


def lxx(w: Writer, book: str, ch: int, a: int, b: int) -> list[tuple[str, str]]:
    rows = w.con.execute(
        """SELECT p.ref, p.text FROM passages p JOIN books bk ON bk.id = p.book_id JOIN works wk ON wk.id = bk.work_id
           JOIN versions v ON v.id = p.version_id
           WHERE wk.key = ? AND v.key = 'lxx' AND bk.ref = ? ORDER BY p.ord""",
        (bible.work_key(book), str(ch))).fetchall()
    out = []
    for ref, text in rows:
        try:
            n = int("".join(c for c in ref if c.isdigit()) or 0)
        except ValueError:
            continue
        if a <= n <= b:
            out.append((ref, text))
    return out


def load(w: Writer):
    gid = w.group(GROUP, info={GROUP[1]: "Greek manuscripts from Qumran and the Judean Desert. No open transcription "
                                         "exists, so each entry describes the fragment and shows the Septuagint of the "
                                         "passages it preserves."})
    for fid, siglum, name, desc, photo, passages in FRAGMENTS:
        title = f"{fid} · {siglum} · {name}" if siglum != fid else f"{fid} · {name}"
        work = w.work(gid, f"dss.gr.{fid}", title, citation="chapter.verse", info=desc)
        nv = w.version(work, "note", "English · Catalogue note", "en", ENGLISH)
        note = desc
        if photo:
            note += f" Photographs: {PHOTOS.format(photo)}"
        if passages:
            note += (" The following chapters give the Septuagint (Rahlfs) text of the passages the manuscript "
                     "preserves, for comparison; it is not the text of the fragment itself.")
        w.passage(work, nv, "about", "About this manuscript", "1", note, "dss-greek")
        for book, ch, a, b in passages:
            rows = lxx(w, book, ch, a, b)
            if not rows:
                continue
            bv = w.version(work, "lxx", "Greek · Septuagint (Rahlfs 1935)", "grc", ANCIENT, license="Public Domain",
                           source="eBible.org")
            label = f"{bible.NAMES.get(book, book)} {ch}"
            for ref, text in rows:
                w.passage(work, bv, f"{book}.{ch}", label, ref, text, "dss-greek")
