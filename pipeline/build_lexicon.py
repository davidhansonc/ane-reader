#!/usr/bin/env python3
"""
Build lexicon.db, the open lexicons the app's Reference screen looks words up in.

    bash pipeline/fetch_lexica.sh
    python pipeline/build_lexicon.py --out dist/lexicon.db

Schema (lexicon_schema 1):
    lexicons(id, key, name, languages, license, source, info, entries, ord)
        languages: space-separated codes as in ane.db (hbo arc syc grc lat cop sux akk ...)
    entries(id, lexicon_id, headword, gloss, body)
        body: the entry as light HTML (<b>, <i>, <br> only; everything else escaped)
    forms(key, entry_id)
        key: fold(word) for the headword and, where the lexicon lists them, attested forms.
        fold() must match Lexicon.fold() in the app: NFD, drop marks, lowercase, Hebrew final
        letters to medial, final sigma to sigma, subscript digits to digits, keep letters and digits.
    meta(key, value)
"""
from __future__ import annotations

import argparse
import csv
import datetime as dt
import html
import json
import re
import sqlite3
import sys
import unicodedata
import zipfile
from collections import defaultdict
from pathlib import Path

from lxml import etree

HERE = Path(__file__).resolve().parent
SCHEMA_VERSION = 1

FINALS = str.maketrans("ךםןףץς", "כמנפצσ")
SUBDIGITS = str.maketrans("₀₁₂₃₄₅₆₇₈₉ₓ", "0123456789x")


def fold(s: str) -> str:
    s = unicodedata.normalize("NFD", s or "").translate(SUBDIGITS).lower().translate(FINALS)
    return "".join(c for c in s if unicodedata.category(c)[0] == "L" or unicodedata.category(c) == "Nd")


def esc(s: str) -> str:
    return html.escape(s or "", quote=False)


def squash(s: str) -> str:
    return re.sub(r"[ \t\r\n]+", " ", s or "").strip()


# ---------------------------------------------------------------- Beta Code (Perseus Greek)

_BETA_LETTERS = {
    "a": "α", "b": "β", "g": "γ", "d": "δ", "e": "ε", "z": "ζ", "h": "η", "q": "θ", "i": "ι", "k": "κ",
    "l": "λ", "m": "μ", "n": "ν", "c": "ξ", "o": "ο", "p": "π", "r": "ρ", "s": "σ", "t": "τ", "u": "υ",
    "f": "φ", "x": "χ", "y": "ψ", "w": "ω", "v": "ϝ",
}
_BETA_MARKS = {")": "̓", "(": "̔", "/": "́", "\\": "̀", "=": "͂", "+": "̈", "|": "ͅ"}
_BETA_PUNCT = {":": "·", ";": ";", "'": "’", "-": "-", "_": "—", "#": "ʹ"}


def beta(s: str) -> str:
    """Perseus Beta Code (lowercase letters, *capitals, diacritics after the letter or after * for capitals)."""
    out: list[str] = []
    i, n = 0, len(s)
    while i < n:
        ch = s[i]
        lo = ch.lower()
        if ch == "*":                       # capital: *)/a -> Ἄ (marks come before the letter)
            j = i + 1
            marks = ""
            while j < n and s[j] in _BETA_MARKS:
                marks += _BETA_MARKS[s[j]]
                j += 1
            if j < n and s[j].lower() in _BETA_LETTERS:
                out.append(_BETA_LETTERS[s[j].lower()].upper() + marks)
                i = j + 1
                continue
            i += 1
            continue
        if lo in _BETA_LETTERS:
            letter = _BETA_LETTERS[lo]
            j = i + 1
            marks = ""
            while j < n and s[j] in _BETA_MARKS:
                marks += _BETA_MARKS[s[j]]
                j += 1
            if lo == "s":
                if j < n and s[j] in "123":
                    letter = "σ" if s[j] == "1" else "ς" if s[j] == "2" else "ϲ"
                    j += 1
                elif j >= n or not (s[j].isalpha() or s[j] in "*"):
                    letter = "ς"
            out.append(letter + marks)
            i = j
            continue
        if ch in _BETA_MARKS:               # stray mark
            out.append(_BETA_MARKS[ch])
        elif ch in _BETA_PUNCT:
            out.append(_BETA_PUNCT[ch])
        elif ch in "^":
            pass
        else:
            out.append(ch)
        i += 1
    return unicodedata.normalize("NFC", "".join(out))


# ---------------------------------------------------------------- XML to light HTML

def local(tag) -> str:
    return tag.rsplit("}", 1)[-1] if isinstance(tag, str) else ""


def render(el, rules: dict, greek_beta: bool = False, in_greek: bool = False) -> str:
    """rules: tag -> 'b' | 'i' | 'skip' | 'br' (line break before) | 'brb' (line break, bold number n=) | 'text'."""
    tag = local(el.tag)
    rule = rules.get(tag, "text")
    if rule == "skip":
        return esc(el.tail or "") if False else ""
    lang = el.get("lang") or el.get("{http://www.w3.org/XML/1998/namespace}lang") or ""
    g = in_greek or (greek_beta and lang in ("greek", "grc"))
    conv = beta if g else (lambda t: t)
    parts = [esc(conv(el.text or ""))]
    for ch in el:
        if not isinstance(ch.tag, str):          # comment / PI
            parts.append(esc(conv(ch.tail or "")))
            continue
        parts.append(render(ch, rules, greek_beta, g))
        parts.append(esc(conv(ch.tail or "")))
    inner = "".join(parts)
    if rule == "b":
        return f"<b>{inner}</b>" if inner.strip() else inner
    if rule == "i":
        return f"<i>{inner}</i>" if inner.strip() else inner
    if rule == "br":
        return "<br>" + inner
    if rule == "brb":
        n = (el.get("n") or "").rstrip(".")
        return "<br>" + (f"<b>{esc(n)}.</b> " if n and n != "0" else "") + inner
    return inner


def tidy(h: str) -> str:
    h = re.sub(r"[ \t\r\n]+", " ", h)
    h = re.sub(r"\s*<br>\s*", "<br>", h)
    h = re.sub(r"(<br>){2,}", "<br>", h)
    h = re.sub(r"^(<br>)+|(<br>)+$", "", h.strip())
    return h.strip()


def plain(el) -> str:
    return squash("".join(el.itertext())) if el is not None else ""


# ---------------------------------------------------------------- writer

class LexWriter:
    def __init__(self, path: Path):
        self.con = sqlite3.connect(path)
        self.con.executescript("""
            PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF;
            CREATE TABLE lexicons (id INTEGER PRIMARY KEY, key TEXT NOT NULL UNIQUE, name TEXT NOT NULL,
                languages TEXT NOT NULL, license TEXT NOT NULL, source TEXT, info TEXT,
                entries INTEGER NOT NULL DEFAULT 0, ord INTEGER NOT NULL);
            CREATE TABLE entries (id INTEGER PRIMARY KEY, lexicon_id INTEGER NOT NULL, headword TEXT NOT NULL,
                gloss TEXT, body TEXT NOT NULL);
            CREATE TABLE forms (key TEXT NOT NULL, entry_id INTEGER NOT NULL);
            CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT);
        """)
        self.counts: dict[str, int] = {}
        self.keys: dict[int, str] = {}

    def lexicon(self, key, name, languages, license, source, info=None) -> int:
        ord_ = self.con.execute("SELECT COUNT(*) FROM lexicons").fetchone()[0]
        cur = self.con.execute(
            "INSERT INTO lexicons (key, name, languages, license, source, info, ord) VALUES (?,?,?,?,?,?,?)",
            (key, name, languages, license, source, info, ord_))
        self.counts[key] = 0
        self.keys[cur.lastrowid] = key
        return cur.lastrowid

    def entry(self, lex_id: int, headword: str, gloss: str | None, body: str, forms=()) -> int | None:
        headword = squash(headword)
        body = tidy(body)
        if not headword or not body:
            return None
        cur = self.con.execute("INSERT INTO entries (lexicon_id, headword, gloss, body) VALUES (?,?,?,?)",
                               (lex_id, headword, squash(gloss or "")[:200] or None, body))
        eid = cur.lastrowid
        keys = {fold(headword)}
        for f in forms:
            keys.add(fold(f))
        keys.discard("")
        self.con.executemany("INSERT INTO forms (key, entry_id) VALUES (?,?)", [(k, eid) for k in keys])
        self.counts[self.keys[lex_id]] += 1
        return eid

    def finish(self, meta: dict):
        for key, n in self.counts.items():
            self.con.execute("UPDATE lexicons SET entries = ? WHERE key = ?", (n, key))
        self.con.executescript("""
            CREATE INDEX forms_key ON forms(key);
            CREATE INDEX entries_lexicon ON entries(lexicon_id);
        """)
        meta = {"lexicon_schema": str(SCHEMA_VERSION), **meta}
        self.con.executemany("INSERT INTO meta VALUES (?,?)", list(meta.items()))
        self.con.commit()
        self.con.execute("VACUUM")
        self.con.close()


# ---------------------------------------------------------------- Hebrew and Aramaic

OSHB = "{http://openscriptures.github.com/morphhb/namespace}"
XMLLANG = "{http://www.w3.org/XML/1998/namespace}lang"


def load_bdb(w: LexWriter, root: Path):
    f = root / "hebrew" / "BrownDriverBriggs.xml"
    if not f.exists():
        return print("  missing BDB")
    lid = w.lexicon("bdb", "Brown-Driver-Briggs Hebrew and English Lexicon", "hbo arc",
                    "Public domain (1906). Digital edition: Open Scriptures Hebrew Bible project, CC BY 4.0.",
                    "github.com/openscriptures/HebrewLexicon",
                    "Biblical Hebrew and Biblical Aramaic. Entries follow BDB's root order.")
    rules = {"w": "b", "def": "i", "pos": "i", "stem": "b", "asp": "i", "status": "skip", "page": "skip",
             "sense": "brb", "em": "i"}
    tree = etree.parse(str(f))
    for part in tree.iter(OSHB + "part"):
        aramaic = part.get(XMLLANG) == "arc"
        for e in part.iter(OSHB + "entry"):
            ws = e.findall(OSHB + "w")
            head = plain(ws[0]) if ws else ""
            if not head:
                continue
            d = e.find(".//" + OSHB + "def")
            body = render(e, rules)
            if aramaic:
                body = "<i>Aramaic.</i> " + body
            w.entry(lid, head, plain(d), body)


def load_strong_hebrew(w: LexWriter, root: Path):
    f = root / "hebrew" / "HebrewStrong.xml"
    if not f.exists():
        return print("  missing Strong's Hebrew")
    lid = w.lexicon("strong-heb", "Strong's Hebrew Dictionary", "hbo arc",
                    "Public domain (1890). Digital edition: Open Scriptures Hebrew Bible project, CC BY 4.0.",
                    "github.com/openscriptures/HebrewLexicon")
    rules = {"w": "b", "def": "i", "source": "text", "meaning": "br", "usage": "br", "note": "br"}
    for e in etree.parse(str(f)).iter(OSHB + "entry"):
        wd = e.find(OSHB + "w")
        if wd is None:
            continue
        head = plain(wd)
        meta = " · ".join(x for x in (e.get("id"), wd.get("xlit"), wd.get("pos")) if x)
        parts = []
        for ch in e:
            if ch is wd:
                continue
            r = render(ch, rules)
            if local(ch.tag) == "usage":
                r = "<br>KJV: " + r[4:]
            parts.append(r)
        d = e.find(".//" + OSHB + "def")
        u = e.find(OSHB + "usage")
        w.entry(lid, head, plain(d) or plain(u), f"<i>{esc(meta)}</i><br>" + " ".join(parts))


def load_jastrow(w: LexWriter, root: Path):
    f = root / "jastrow" / "Jastrow" / "data" / "01-Merged XML" / "Jastrow-full.xml"
    if not f.exists():
        return print("  missing Jastrow")
    lid = w.lexicon("jastrow", "Jastrow, Dictionary of the Targumim, Talmud and Midrashic Literature", "arc hbo",
                    "Public domain (1903). Digital text from Sefaria.",
                    "github.com/BraydenKO/Jastrow-Klein-Dicts (Sefaria's digitization)",
                    "Rabbinic Hebrew and Jewish Aramaic: Targums, Mishnah, Talmuds, Midrash.")
    rules = {"head-word": "b", "pos": "i", "italic": "i", "bold": "b", "binyan": "brb", "sense": "br",
             "number": "b", "sup": "skip", "pgbrk": "skip"}
    parser = etree.XMLParser(load_dtd=False, no_network=True, recover=True, resolve_entities=False)
    tree = etree.parse(str(f), parser)
    for e in tree.iter("entry"):
        heads = [plain(h).rstrip(", ") for h in e.findall("head-word")]
        heads = [h for h in heads if h]
        if not heads:
            continue
        d = next((plain(x) for x in e.iter("definition") if plain(x)), "")
        w.entry(lid, ", ".join(heads), d, render(e, rules), forms=heads)


# ---------------------------------------------------------------- Syriac

def load_syriac(w: LexWriter, root: Path):
    for name, key, title, info in (
        ("payne-smith-1903.tsv", "payne-smith", "Payne Smith, A Compendious Syriac Dictionary",
         "Syriac-English (1903). Text from OCR: check unclear spots against the printed page given."),
        ("jennings-1926.tsv", "jennings", "Jennings, Lexicon to the Syriac New Testament",
         "Syriac-English, Peshitta New Testament (1926). Text from OCR."),
    ):
        f = root / "syriac" / "data" / "lexicon" / "syriac" / name
        if not f.exists():
            print(f"  missing {name}")
            continue
        lid = w.lexicon(key, title, "syc", "Public domain. Digital text: andcross-studio/open-library, CC0.",
                        "github.com/andcross-studio/open-library", info)
        lines = [ln for ln in f.read_text(encoding="utf-8").splitlines() if ln and not ln.startswith("#")]
        for row in csv.DictReader(lines, delimiter="\t", quoting=csv.QUOTE_NONE):
            head = (row.get("lemma") or "").strip()
            if not head:
                continue
            pos = (row.get("pos") or "").strip()
            gloss = (row.get("short_gloss") or "").strip()
            defn = (row.get("definition") or row.get("gloss") or gloss).strip()
            page = (row.get("page") or "").strip()
            body = (f"<i>{esc(pos)}</i> " if pos else "") + esc(defn) + (f"<br><i>p. {esc(page)}</i>" if page else "")
            forms = [row.get("consonantal_key") or ""]
            w.entry(lid, head, gloss or defn[:120], body, forms=forms)


# ---------------------------------------------------------------- Latin and Greek (Perseus TEI, Beta Code)

PERSEUS_RULES = {"orth": "b", "hi": "i", "tr": "i", "pos": "i", "gen": "i", "itype": "i", "sense": "brb",
                 "trans": "text", "usg": "text", "etym": "text", "bibl": "text", "author": "text", "lbl": "text"}


def _perseus(w: LexWriter, lid: int, files: list[Path], tag: str, greek_beta: bool, head_greek: bool):
    for f in files:
        for _, e in etree.iterparse(str(f), tag=tag, recover=True, huge_tree=True):
            orths = e.findall(".//orth")
            if not orths:
                e.clear()
                continue
            heads = [plain(o) for o in orths if o.get("type") != "alt"]
            heads = [beta(h) if head_greek else h.replace("^", "") for h in heads if h]
            if not heads:
                e.clear()
                continue
            tr = e.find(".//tr")
            if tr is None:
                tr = e.find(".//sense//hi")
            gloss = plain(tr).rstrip(",:;") if tr is not None else ""
            body = render(e, PERSEUS_RULES, greek_beta=greek_beta)
            w.entry(lid, heads[0], gloss, body, forms=heads)
            e.clear()


def load_latin(w: LexWriter, root: Path):
    f = root / "perseus" / "CTS_XML_TEI" / "perseus" / "pdllex" / "lat" / "ls" / "lat.ls.perseus-eng2.xml"
    if not f.exists():
        return print("  missing Lewis & Short")
    lid = w.lexicon("lewis-short", "Lewis & Short, A Latin Dictionary", "lat",
                    "Public domain (1879). Digital edition: Perseus Digital Library (perseus.tufts.edu), CC BY-SA 4.0.",
                    "github.com/PerseusDL/lexica")
    _perseus(w, lid, [f], "entryFree", greek_beta=False, head_greek=False)


def load_greek(w: LexWriter, root: Path):
    d = root / "perseus" / "CTS_XML_TEI" / "perseus" / "pdllex" / "grc" / "lsj"
    files = sorted(d.glob("grc.lsj.perseus-eng*.xml"), key=lambda p: int(re.sub(r"\D", "", p.stem.split("eng")[-1]) or 0))
    if files:
        lid = w.lexicon("lsj", "Liddell-Scott-Jones, A Greek-English Lexicon", "grc",
                        "Public domain text (1940). Digital edition: Perseus Digital Library (perseus.tufts.edu), CC BY-SA 4.0.",
                        "github.com/PerseusDL/lexica")
        _perseus(w, lid, files, "entryFree", greek_beta=True, head_greek=True)
    else:
        print("  missing LSJ")
    f = root / "middle-liddell" / "Perseus_text_1999.04.0058.xml"
    if f.exists():
        lid = w.lexicon("middle-liddell", "Liddell & Scott, An Intermediate Greek-English Lexicon", "grc",
                        "Public domain (1889). Digital edition: Perseus Digital Library (perseus.tufts.edu), "
                        "CC BY-SA 3.0 US; corrections by B. Linskey.",
                        "github.com/blinskey/middle-liddell", "The \"Middle Liddell\".")
        _perseus(w, lid, [f], "entry", greek_beta=True, head_greek=True)
    else:
        print("  missing Middle Liddell")


def load_abbott_smith(w: LexWriter, root: Path):
    f = root / "abbott-smith" / "abbott-smith.tei.xml"
    if not f.exists():
        return print("  missing Abbott-Smith")
    lid = w.lexicon("abbott-smith", "Abbott-Smith, A Manual Greek Lexicon of the New Testament", "grc",
                    "Public domain (1922), including the digital edition.",
                    "github.com/translatable-exegetical-tools/Abbott-Smith",
                    "New Testament Greek, with the Hebrew words each renders in the Septuagint.")
    rules = {"orth": "b", "gloss": "i", "emph": "i", "sense": "brb", "note": "skip", "etym": "br", "form": "text"}
    for _, e in etree.iterparse(str(f), recover=True, huge_tree=True):
        if local(e.tag) != "entry":
            continue
        o = next((x for x in e.iter() if local(x.tag) == "orth"), None)
        head = plain(o) if o is not None else (e.get("n") or "").split("|")[0]
        g = next((x for x in e.iter() if local(x.tag) == "gloss"), None)
        w.entry(lid, head, plain(g), render(e, rules))
        e.clear()


def load_dodson(w: LexWriter, root: Path):
    f = root / "dodson" / "dodson.xml"
    if not f.exists():
        return print("  missing Dodson")
    lid = w.lexicon("dodson", "Dodson, Greek Lexicon of the New Testament", "grc",
                    "Public domain.", "github.com/biblicalhumanities/Dodson-Greek-Lexicon")
    for e in etree.parse(str(f)).iter():
        if local(e.tag) != "entry":
            continue
        o = next((x for x in e if local(x.tag) == "orth"), None)
        defs = {x.get("role"): plain(x) for x in e if local(x.tag) == "def"}
        if o is None:
            continue
        orth = plain(o)
        w.entry(lid, orth, defs.get("brief"), f"<b>{esc(orth)}</b>: {esc(defs.get('full') or defs.get('brief') or '')}",
                forms=[orth.split(",")[0]])


# ---------------------------------------------------------------- Coptic

TEI = "{http://www.tei-c.org/ns/1.0}"


def load_coptic(w: LexWriter, root: Path):
    f = root / "coptic.xml"
    if not f.exists():
        return print("  missing Coptic")
    lid = w.lexicon("coptic", "Comprehensive Coptic Lexicon (Coptic Dictionary Online)", "cop",
                    "CC BY-SA 4.0: BBAW Lexicon of Coptic Egyptian and DDGLC Lexicon of Greek Loanwords in Coptic, "
                    "via Coptic SCRIPTORIUM.", "coptic-dictionary.org (github.com/KELLIA/dictionary)",
                    "Dialects: S Sahidic, B Bohairic, A Akhmimic, L Lycopolitan, F Fayyumic, M Mesokemic.")
    for _, e in etree.iterparse(str(f), tag=TEI + "entry", recover=True, huge_tree=True):
        forms = e.findall(TEI + "form")
        orths = []
        lines = []
        for fm in forms:
            o = fm.find(TEI + "orth")
            if o is None or not plain(o):
                continue
            orths.append(plain(o))
            dia = plain(fm.find(TEI + "usg"))
            gram = plain(fm.find(TEI + "gramGrp"))
            lines.append(f"<b>{esc(plain(o))}</b>" + (f" <i>{esc(dia)}</i>" if dia else "") + (f" {esc(gram)}" if gram and fm.get("type") == "lemma" else ""))
        if not orths:
            e.clear()
            continue
        gg = e.find(TEI + "gramGrp")
        out = []
        seen = set()
        uniq = [x for x in lines if not (x in seen or seen.add(x))]
        out.append(", ".join(uniq[:12]))
        if gg is not None:
            out.append(f"<i>{esc(plain(gg))}</i>")
        et = e.find(TEI + "etym")
        if et is not None and plain(et):
            out.append("From " + esc(plain(et)))
        first = ""
        for n, s in enumerate(e.findall(TEI + "sense"), 1):
            en = [plain(q) for q in s.iter(TEI + "quote") if q.get(XMLLANG) == "en"]
            de = [plain(q) for q in s.iter(TEI + "quote") if q.get(XMLLANG) == "de"]
            gr = [plain(r) for r in s.findall(TEI + "ref") if r.get("type") == "Greek"]
            bib = [plain(b) for b in s.iter(TEI + "bibl")]
            txt = "; ".join(en or de)
            first = first or txt
            line = f"<b>{n}.</b> {esc(txt)}"
            if gr:
                line += f" (Greek {esc(', '.join(gr))})"
            if bib:
                line += f" <i>{esc('; '.join(bib))}</i>"
            out.append(line)
        w.entry(lid, orths[0], first, "<br>".join(out), forms=orths)
        e.clear()


# ---------------------------------------------------------------- ORACC glossaries

ORACC_LANGS = {"sux": ("oracc-sux", "ORACC Sumerian glossary (ePSD2 and project glossaries)", "sux"),
               "akk": ("oracc-akk", "ORACC Akkadian glossary (project glossaries)", "akk"),
               "elx": ("oracc-other", "ORACC glossaries: Elamite, Hittite, Hurrian, Urartian, Ugaritic and others", "elx hit xhu xur uga qeb peo"),
               "hit": ("oracc-other", "", ""), "xhu": ("oracc-other", "", ""), "xur": ("oracc-other", "", ""),
               "uga": ("oracc-other", "", ""), "qeb": ("oracc-other", "", ""), "peo": ("oracc-other", "", ""),
               "arc": ("oracc-other", "", ""), "grc": ("oracc-other", "", "")}
LANG_NAMES = {"sux": "Sumerian", "akk": "Akkadian", "elx": "Elamite", "hit": "Hittite", "xhu": "Hurrian",
              "xur": "Urartian", "uga": "Ugaritic", "qeb": "Eblaite", "peo": "Old Persian", "arc": "Aramaic", "grc": "Greek"}


def _txt(v) -> str:
    if isinstance(v, str):
        return v
    if isinstance(v, (int, float)):
        return str(v)
    return ""


def load_oracc(w: LexWriter, root: Path, sample: bool = True):
    zroot = root / "oracc" / "jsonzip"
    zips = sorted(zroot.glob("*.zip")) if zroot.exists() else []
    if (root / "epsd2.zip").exists():
        zips = [root / "epsd2.zip"] + [z for z in zips if not z.stem.startswith("epsd2")]
    if not zips:
        return print("  missing ORACC glossaries")
    # (lexicon key, base lang, cf, gw, pos) -> merged entry
    merged: dict[tuple, dict] = {}
    files: dict[str, list[str]] = defaultdict(list)
    shown = 0
    for z in zips:
        try:
            zf = zipfile.ZipFile(z)
        except zipfile.BadZipFile:
            continue
        with zf:
            for m in zf.namelist():
                mm = re.search(r"gloss-([a-z]{3})([-\w]*)\.json$", m)
                if not mm or mm.group(1) not in ORACC_LANGS:
                    continue
                try:
                    data = json.loads(zf.read(m).decode("utf-8", errors="replace") or "{}")
                except ValueError:
                    continue
                entries = data.get("entries") if isinstance(data, dict) else None
                if not isinstance(entries, list):
                    continue
                if sample and shown < 2 and entries:
                    print("  sample", z.name, m, json.dumps(entries[0], ensure_ascii=False)[:1500])
                    shown += 1
                base = mm.group(1)
                files[base].append(f"{m.split('/gloss-')[0]}:{len(entries)}")
                lexkey = ORACC_LANGS[base][0]
                project = m.split("/gloss-")[0] if "/gloss-" in m else z.stem.replace("-", "/")
                for e in entries:
                    if not isinstance(e, dict):
                        continue
                    cf, gw, pos = _txt(e.get("cf")), _txt(e.get("gw")), _txt(e.get("pos"))
                    if not cf:
                        hw = _txt(e.get("headword"))
                        mh = re.match(r"(.+?)\[(.*?)\](\S*)", hw)
                        if not mh:
                            continue
                        cf, gw, pos = mh.group(1), mh.group(2), mh.group(3)
                    k = (lexkey, base, cf, gw, pos)
                    d = merged.setdefault(k, {"senses": {}, "forms": {}, "norms": set(), "projects": set(), "count": 0})
                    d["projects"].add(project)
                    try:
                        d["count"] += int(e.get("icount") or 0)
                    except (TypeError, ValueError):
                        pass
                    for s in e.get("senses") or []:
                        if isinstance(s, dict):
                            mng = _txt(s.get("mng")) or _txt(s.get("n"))
                            if mng:
                                d["senses"].setdefault(mng, _txt(s.get("pos")))
                    for f in e.get("forms") or []:
                        if isinstance(f, dict):
                            n = _txt(f.get("n")) or _txt(f.get("form"))
                            if n:
                                try:
                                    c = int(f.get("icount") or 0)
                                except (TypeError, ValueError):
                                    c = 0
                                d["forms"][n] = d["forms"].get(n, 0) + c
                    for nm in e.get("norms") or []:
                        if isinstance(nm, dict):
                            n = _txt(nm.get("n")) or _txt(nm.get("norm"))
                            if n:
                                d["norms"].add(n)
    for lang, fl in sorted(files.items()):
        print(f"  {lang}: {len(fl)} glossaries, {sum(int(x.rsplit(':', 1)[1]) for x in fl)} entries: {' '.join(fl[:40])}")
    lids = {}
    for key, name, langs, info in (
        ("oracc-sux", "ORACC Sumerian glossary" + (" (ePSD2 and project glossaries)" if any("epsd2" in x for x in files.get("sux", []))
                                                   else " (project glossaries)"), "sux",
         "Merged from the glossaries of the ORACC projects. Citation form [guide word] part of speech."),
        ("oracc-akk", "ORACC Akkadian glossary (project glossaries)", "akk",
         "Merged from the glossaries of the ORACC projects. Citation form [guide word] part of speech."),
        ("oracc-other", "ORACC glossaries: other languages of the cuneiform world", "elx hit xhu xur uga qeb peo arc grc",
         "Elamite, Hittite, Hurrian, Urartian, Ugaritic, Eblaite, Old Persian and others, from ORACC project glossaries."),
    ):
        if any(k[0] == key for k in merged):
            lids[key] = w.lexicon(key, name, langs,
                                  "CC BY-SA 3.0: Open Richly Annotated Cuneiform Corpus (ORACC) and its projects.",
                                  "oracc.museum.upenn.edu (Zenodo snapshot, record 24336925)", info)
    for (lexkey, base, cf, gw, pos), d in sorted(merged.items(), key=lambda kv: (kv[0][0], fold(kv[0][2]), -kv[1]["count"])):
        head = f"{cf} [{gw}] {pos}".strip()
        out = []
        if lexkey == "oracc-other":
            out.append(f"<i>{esc(LANG_NAMES.get(base, base))}</i>")
        senses = list(d["senses"].items())
        for i, (mng, spos) in enumerate(senses[:20], 1):
            out.append(f"<b>{i}.</b> {esc(mng)}" + (f" <i>{esc(spos)}</i>" if spos and spos != pos else ""))
        forms = sorted(d["forms"].items(), key=lambda x: -x[1])
        if d["norms"]:
            out.append("<i>Normalized:</i> " + esc(", ".join(sorted(d["norms"])[:30])))
        if forms:
            out.append("<i>Forms:</i> " + esc(", ".join(f for f, _ in forms[:40])) + (" …" if len(forms) > 40 else ""))
        out.append(f"<i>{d['count']} attestations in {esc(', '.join(sorted(d['projects'])[:12]))}"
                   + (" …" if len(d["projects"]) > 12 else "") + "</i>")
        allforms = [cf] + [f for f, _ in forms] + list(d["norms"])
        w.entry(lids[lexkey], head, gw or (senses[0][0] if senses else ""), "<br>".join(out), forms=allforms)


# ---------------------------------------------------------------- main

STEPS = {
    "bdb": load_bdb, "strong": load_strong_hebrew, "jastrow": load_jastrow, "syriac": load_syriac,
    "latin": load_latin, "greek": load_greek, "abbott-smith": load_abbott_smith, "dodson": load_dodson,
    "coptic": load_coptic, "oracc": load_oracc,
}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="dist/lexicon.db")
    ap.add_argument("--lexica", default=str(HERE.parent / "lexica"))
    ap.add_argument("--only", nargs="*", choices=list(STEPS))
    a = ap.parse_args()
    out = Path(a.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(".tmp")
    tmp.unlink(missing_ok=True)
    w = LexWriter(tmp)
    root = Path(a.lexica)
    for name, fn in STEPS.items():
        if a.only and name not in a.only:
            continue
        print(f"== {name}", flush=True)
        fn(w, root)
        print("  ", {k: v for k, v in w.counts.items()}, flush=True)
    built = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
    counts = dict(w.counts)
    w.finish({"built_at": built, "lexicons": json.dumps(counts)})
    tmp.replace(out)
    print(json.dumps(counts, indent=1))
    print(f"wrote {out} ({out.stat().st_size / 1e6:.1f} MB)")
    if not counts or min(counts.values()) == 0:
        print("a lexicon came out empty", file=sys.stderr)


if __name__ == "__main__":
    main()
