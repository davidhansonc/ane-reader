"""SQLite writer for ane.db. See README for the schema.

Everything the app saves (reading position, saved translations) is keyed by
work key + book ref + passage ref, never by row ids, which change on every build.
"""
from __future__ import annotations

import sqlite3
import unicodedata
from dataclasses import dataclass, field

SCHEMA_VERSION = 1

SCHEMA = """
CREATE TABLE groups (
    id INTEGER PRIMARY KEY,
    parent_id INTEGER REFERENCES groups(id),
    key TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL,
    name_native TEXT,
    info TEXT,
    sort_key INTEGER NOT NULL,
    work_count INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE works (
    id INTEGER PRIMARY KEY,
    group_id INTEGER NOT NULL REFERENCES groups(id),
    key TEXT NOT NULL UNIQUE,
    title TEXT NOT NULL,
    title_native TEXT,
    info TEXT,
    citation TEXT NOT NULL,
    sort_key INTEGER NOT NULL,
    search TEXT NOT NULL
);
CREATE TABLE versions (
    id INTEGER PRIMARY KEY,
    work_id INTEGER NOT NULL REFERENCES works(id),
    key TEXT NOT NULL,
    label TEXT NOT NULL,
    language TEXT NOT NULL,
    kind TEXT NOT NULL,
    rtl INTEGER NOT NULL DEFAULT 0,
    license TEXT,
    source TEXT,
    ord INTEGER NOT NULL,
    UNIQUE (work_id, key)
);
CREATE TABLE books (
    id INTEGER PRIMARY KEY,
    work_id INTEGER NOT NULL REFERENCES works(id),
    ref TEXT,
    label TEXT NOT NULL,
    ord INTEGER NOT NULL
);
CREATE TABLE passages (
    id INTEGER PRIMARY KEY,
    book_id INTEGER NOT NULL REFERENCES books(id),
    version_id INTEGER NOT NULL REFERENCES versions(id),
    ref TEXT NOT NULL,
    ord INTEGER NOT NULL,
    text TEXT NOT NULL
);
CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT);
"""

INDEXES = """
CREATE INDEX groups_parent ON groups(parent_id, sort_key);
CREATE INDEX works_group ON works(group_id, sort_key);
CREATE INDEX versions_work ON versions(work_id, ord);
CREATE INDEX books_work ON books(work_id, ord);
CREATE INDEX passages_book ON passages(book_id, version_id, ord);
"""

# Version kinds, in the order the app lists them.
ORIGINAL, ANCIENT, ENGLISH, MODERN = "original", "ancient", "english", "modern"
KIND_ORDER = {ORIGINAL: 0, ANCIENT: 1, ENGLISH: 2, MODERN: 3}

RTL_LANGS = {"hbo", "arc", "syc", "he", "ar"}

# Display names for language codes.
LANGUAGES = {
    "hbo": "Hebrew", "arc": "Aramaic", "syc": "Syriac", "grc": "Greek", "lat": "Latin",
    "cop": "Coptic", "egy": "Egyptian", "sux": "Sumerian", "akk": "Akkadian", "elx": "Elamite",
    "xhu": "Hurrian", "xur": "Urartian", "uga": "Ugaritic", "hit": "Hittite", "peo": "Old Persian",
    "en": "English", "de": "German", "fr": "French", "it": "Italian", "es": "Spanish",
    "he": "Hebrew",
}


def fold(s: str) -> str:
    """Lowercase without diacritics, for title search in the app (same as foldForSearch)."""
    s = unicodedata.normalize("NFD", s)
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    return s.lower().replace("ς", "σ")


@dataclass
class WorkHandle:
    id: int
    key: str
    books: dict = field(default_factory=dict)     # ref -> (book_id, ord)
    versions: dict = field(default_factory=dict)  # key -> version_id
    ord: dict = field(default_factory=dict)       # version_id -> next passage ord


class Writer:
    def __init__(self, path: str):
        self.con = sqlite3.connect(path)
        self.con.executescript("PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF;")
        self.con.executescript(SCHEMA)
        self.groups: dict[str, int] = {}
        self.group_sort: dict[int | None, int] = {}
        self.work_sort: dict[int, int] = {}
        self.works: dict[str, WorkHandle] = {}
        self.counts: dict[str, int] = {}

    # --- groups -------------------------------------------------------------
    def group(self, path: tuple[str, ...] | list[str], native: dict | None = None,
              info: dict | None = None) -> int:
        """Get or create a nested group, e.g. ("Hebrew Bible", "Torah").
        native/info map a path element to its native name / description."""
        parent = None
        key = ""
        for name in path:
            key = f"{key}/{name}" if key else name
            gid = self.groups.get(key)
            if gid is None:
                n = self.group_sort.get(parent, 0)
                self.group_sort[parent] = n + 1
                cur = self.con.execute(
                    "INSERT INTO groups (parent_id, key, name, name_native, info, sort_key) VALUES (?,?,?,?,?,?)",
                    (parent, key, name, (native or {}).get(name), (info or {}).get(name), n),
                )
                gid = cur.lastrowid
                self.groups[key] = gid
            parent = gid
        return parent

    def set_group_info(self, path: tuple[str, ...], info: str):
        gid = self.group(path)
        self.con.execute("UPDATE groups SET info = ? WHERE id = ?", (info, gid))

    # --- works --------------------------------------------------------------
    def work(self, group_id: int, key: str, title: str, *, title_native: str | None = None,
             info: str | None = None, citation: str = "chapter.verse") -> WorkHandle:
        w = self.works.get(key)
        if w:
            return w
        n = self.work_sort.get(group_id, 0)
        self.work_sort[group_id] = n + 1
        search = fold(" ".join(x for x in (title, title_native, key) if x))
        cur = self.con.execute(
            "INSERT INTO works (group_id, key, title, title_native, info, citation, sort_key, search) "
            "VALUES (?,?,?,?,?,?,?,?)",
            (group_id, key, title, title_native, info, citation, n, search),
        )
        w = WorkHandle(cur.lastrowid, key)
        self.works[key] = w
        return w

    def version(self, w: WorkHandle, key: str, label: str, language: str, kind: str, *,
                license: str | None = None, source: str | None = None, rtl: bool | None = None) -> int:
        vid = w.versions.get(key)
        if vid:
            return vid
        if rtl is None:
            rtl = language in RTL_LANGS
        cur = self.con.execute(
            "INSERT INTO versions (work_id, key, label, language, kind, rtl, license, source, ord) "
            "VALUES (?,?,?,?,?,?,?,?,?)",
            (w.id, key, label, language, kind, int(rtl), license, source, 0),
        )
        vid = cur.lastrowid
        w.versions[key] = vid
        w.ord[vid] = 0
        return vid

    def book(self, w: WorkHandle, ref: str | None, label: str) -> int:
        b = w.books.get(ref)
        if b:
            return b[0]
        cur = self.con.execute(
            "INSERT INTO books (work_id, ref, label, ord) VALUES (?,?,?,?)",
            (w.id, ref, label, len(w.books)),
        )
        w.books[ref] = (cur.lastrowid, len(w.books))
        return cur.lastrowid

    def passage(self, w: WorkHandle, version_id: int, book_ref: str | None, book_label: str,
                ref: str, text: str, source_name: str):
        text = clean(text)
        if not text:
            return
        bid = self.book(w, book_ref, book_label)
        n = w.ord[version_id]
        w.ord[version_id] = n + 1
        self.con.execute(
            "INSERT INTO passages (book_id, version_id, ref, ord, text) VALUES (?,?,?,?,?)",
            (bid, version_id, ref, n, text),
        )
        self.counts[source_name] = self.counts.get(source_name, 0) + 1

    # --- finish -------------------------------------------------------------
    def finish(self, meta: dict[str, str]):
        con = self.con
        # Drop versions, books and works that ended up empty.
        con.execute("DELETE FROM versions WHERE id NOT IN (SELECT DISTINCT version_id FROM passages)")
        con.execute("DELETE FROM books WHERE id NOT IN (SELECT DISTINCT book_id FROM passages)")
        con.execute("DELETE FROM works WHERE id NOT IN (SELECT DISTINCT work_id FROM books)")
        if con.execute("SELECT 1 FROM sqlite_master WHERE name = 'xrefs'").fetchone():
            con.execute("DELETE FROM xrefs WHERE book_id NOT IN (SELECT id FROM books) OR to_book NOT IN (SELECT id FROM books)")
        # Version order: original, ancient, English, other modern; then insertion order.
        rows = con.execute("SELECT id, work_id, kind FROM versions ORDER BY work_id, id").fetchall()
        rows.sort(key=lambda r: (r[1], KIND_ORDER.get(r[2], 9), r[0]))
        for i, (vid, _, _) in enumerate(rows):
            con.execute("UPDATE versions SET ord = ? WHERE id = ?", (i, vid))
        # Renumber book order within each work after deletions.
        for (wid,) in con.execute("SELECT id FROM works").fetchall():
            ids = [r[0] for r in con.execute("SELECT id FROM books WHERE work_id = ? ORDER BY ord", (wid,))]
            for i, bid in enumerate(ids):
                con.execute("UPDATE books SET ord = ? WHERE id = ?", (i, bid))
        # Recursive work counts; drop empty groups.
        con.execute("UPDATE groups SET work_count = 0")
        direct = dict(con.execute("SELECT group_id, COUNT(*) FROM works GROUP BY group_id").fetchall())
        parent = dict(con.execute("SELECT id, parent_id FROM groups").fetchall())
        total: dict[int, int] = {}
        for gid, n in direct.items():
            g = gid
            while g is not None:
                total[g] = total.get(g, 0) + n
                g = parent.get(g)
        for gid, n in total.items():
            con.execute("UPDATE groups SET work_count = ? WHERE id = ?", (n, gid))
        con.execute("DELETE FROM groups WHERE work_count = 0")
        meta = {"schema_version": str(SCHEMA_VERSION), **meta}
        con.executemany("INSERT OR REPLACE INTO meta (key, value) VALUES (?, ?)", meta.items())
        con.executescript(INDEXES)
        con.commit()
        con.execute("VACUUM")
        con.close()


def clean(text: str) -> str:
    """NFC, collapse runs of spaces (keep single newlines), trim."""
    import re
    text = unicodedata.normalize("NFC", text)
    text = text.replace("\r", "")
    text = re.sub(r"[ \t ]+", " ", text)
    text = re.sub(r" *\n *", "\n", text)
    text = re.sub(r"\n{2,}", "\n", text)
    return text.strip()
