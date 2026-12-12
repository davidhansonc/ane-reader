package app.anereader.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** The tools the AI chat can use: the library's titles and texts, and the lexicons. */
class ChatTools(
    private val library: () -> Library?,
    private val lexicon: () -> Lexicon?,
) {
    fun system(spot: ReadingSpot?, divineName: String): String = buildString {
        append(
            "You are a study companion inside ANE Reader, an Android app with texts of the ancient Near East in their " +
                "original languages, the ancient translations and modern English: the Hebrew Bible, Septuagint, Vulgate, " +
                "Peshitta, Targums, Dead Sea Scrolls, Mishnah, Talmuds, Midrash, Coptic texts, and Sumerian, Akkadian and " +
                "other cuneiform texts from ORACC, ETCSL and CDLI (in transliteration, with generated cuneiform signs). " +
                "Talk with the reader about these texts and their languages. Use the tools to look things up in the app's own " +
                "texts and lexicons: do not rely on memory for what a passage or a lexicon entry says, read it. ",
        )
        val lex = lexicon()?.lexicons
        if (lex.isNullOrEmpty()) {
            append("The lexicons are not downloaded on this phone, so lookup_lexicon will not work; say so if it matters. ")
        } else {
            append("Lexicons in the app: ${lex.joinToString("; ") { it.name }}. ")
        }
        if (spot != null) {
            append("The reader has open: ${spot.workTitle}")
            if (spot.bookRef != null) append(", ${spot.bookLabel}")
            append(" (work key ${spot.workKey}${spot.bookRef?.let { ", book ref $it" } ?: ""}")
            spot.ref?.let { append(", near ref $it") }
            append("). \"This passage\" or \"here\" means that, unless they say otherwise. ")
        }
        append(
            "Link the reader to passages in the app: write [label](open:WORK_KEY|BOOK_REF|REF) or, to show one version " +
                "beside the main text, [label](open:WORK_KEY|BOOK_REF|REF|VERSION_KEY), with the keys exactly as the tools " +
                "give them (BOOK_REF empty for a work with a single book). Tapping the link opens the reader there. Link every " +
                "passage you point to; use go_to to turn any reference (Bible, rabbinic, cuneiform, ETCSL, Dead Sea Scrolls) into links, and for a Bible verse to see every version and manuscript that has it. ",
        )
        append(
            "When you translate, put plausible alternative renderings in square brackets after your preferred one. " +
                "When you write Koine Greek, write first-century Koine (Septuagint and New Testament usage) and render the " +
                "divine name YHWH as $divineName. " +
                "Reply concisely in plain text: paragraphs separated by blank lines, *italic* and **bold** allowed, no headings or tables. " +
                "Cite passages by work title and ref.",
        )
    }

    fun definitions(): JSONArray = JSONArray()
        .put(tool("go_to", "Resolve any reference the way the app's Go to box does, with no guessing: Bible verses " +
            "(English, abbreviated, Greek or Hebrew book names; Hebrew numbering by default, add 'LXX', 'Vulg' or 'KJV' for " +
            "those numberings), Mishnah/Tosefta/Talmud refs ('m. Ber 1:1', 'Berakhot 2a:3', 'y. Peah 1:1'), ORACC/CDLI " +
            "P-, Q- and X-numbers ('P456183 o 5'), ETCSL numbers ('c.1.8.1.5 10'), Dead Sea Scroll sigla ('4Q174 f1_2i 3', " +
            "'1QS 3:13') and any title followed by chapter, tablet or line. For a Bible verse it lists every version and " +
            "manuscript in the app that has it, Dead Sea Scrolls included. Returns ready-made links. Prefer this to find_verse.",
            props = JSONObject().put("reference", str("The reference, e.g. 'Gen 12:6', 'Ps 22:1 LXX', 'm. Avot 1:1', 'Q002575'")),
            required = listOf("reference")))
        .put(tool("search_titles", "Search the titles of the works in the library (all collections). Matching ignores accents and case. " +
            "Returns up to 30 works with their work key, title and collection.",
            props = JSONObject().put("query", str("Words from the title, e.g. 'Gilgamesh', 'Isaiah', 'Berakhot', 'Inanna'")),
            required = listOf("query")))
        .put(tool("get_work", "A work's versions (key, language, label) and its books or chapters (book ref and label).",
            props = JSONObject().put("work_key", str("The work key")),
            required = listOf("work_key")))
        .put(tool("find_verse", "Find a Bible verse (Hebrew Bible or Deuterocanon) and every version in the app that " +
            "has it: Masoretic text, Septuagint, Vulgate, Peshitta, Targums, Dead Sea Scroll manuscripts, English. " +
            "Returns the work key, book ref, verse ref, each version's key, label and text, and ready-made links.",
            props = JSONObject()
                .put("book", str("English book name, e.g. 'Genesis', '1 Samuel', 'Psalms', 'Song of Songs', or a USFM id like 'GEN'"))
                .put("chapter", JSONObject().put("type", "integer"))
                .put("verse", JSONObject().put("type", "integer")),
            required = listOf("book", "chapter", "verse")))
        .put(tool("read_passages", "Read passages of one book (chapter or tablet) of a work, in the versions asked for " +
            "(default: every version). Give from_ref/to_ref (passage refs as in the work, e.g. '3', 'o 5', '1:3') to read a " +
            "range. At most 120 passages and about 30,000 characters per call.",
            props = JSONObject()
                .put("work_key", str("The work key"))
                .put("book_ref", str("The book ref from get_work; leave out for a work with a single book"))
                .put("from_ref", str("First passage ref (optional)"))
                .put("to_ref", str("Last passage ref (optional)"))
                .put("versions", JSONObject().put("type", "array").put("items", str("Version key")).put("description", "Version keys (optional)")),
            required = listOf("work_key")))
        .put(tool("lookup_lexicon", "Look words up in the app's open lexicons (BDB, Strong's, Jastrow, Payne Smith, Jennings, " +
            "Lewis & Short, LSJ, Middle Liddell, Abbott-Smith, Dodson, the Coptic Dictionary Online, and the ORACC Sumerian, " +
            "Akkadian and other glossaries). Give dictionary forms (lemmas) in the word's own script; for cuneiform languages " +
            "use the transliterated citation form or an attested form (e.g. 'šarru', 'lugal', 'šar-ru-um'). Matching ignores " +
            "vowel points, accents and case. Returns the entries' full text.",
            props = JSONObject()
                .put("words", JSONObject().put("type", "array").put("items", str("A word or lemma")))
                .put("language", str("Optional language code to limit the lexicons: hbo arc syc grc lat cop sux akk elx hit uga")),
            required = listOf("words")))
        .put(tool("search_lexicon_english", "Find lexicon entries whose short English gloss contains a word or phrase, " +
            "e.g. to find the Akkadian or Hebrew words for 'king'.",
            props = JSONObject()
                .put("english", str("English word or phrase"))
                .put("language", str("Optional language code: hbo arc syc grc lat cop sux akk ...")),
            required = listOf("english")))

    /** Runs a tool; returns (a short line for the reader, the result for the model). */
    fun run(name: String, x: JSONObject): Pair<String, String> = when (name) {
        "search_titles" -> {
            val q = x.optString("query")
            val lib = library() ?: return "Library not ready" to "The library is not open."
            val works = lib.searchWorks(fold(q), 30)
            "Searched titles for “$q”" to if (works.isEmpty()) "No titles match." else works.joinToString("\n") { w ->
                val g = lib.groupPath(w.groupId).joinToString(" / ") { it.name }
                "${w.key} | ${w.title} | $g | ${w.bookCount} book(s)"
            }
        }
        "get_work" -> {
            val key = x.optString("work_key")
            val lib = library() ?: return "Library not ready" to "The library is not open."
            val w = lib.workByKey(key) ?: return "No work $key" to "No work with key $key. Use search_titles."
            val vs = lib.versions(w.id)
            val bs = lib.books(w.id)
            "Opened ${w.title}" to buildString {
                appendLine("${w.title} (${w.key}); refs are ${w.citation}")
                w.info?.let { appendLine(it.take(600)) }
                appendLine("Versions:")
                vs.forEach { appendLine("  ${it.key}: ${it.label} [${it.languageName}, ${it.kind}]") }
                appendLine("Books (${bs.size}):")
                bs.take(400).forEach { appendLine("  ${it.ref ?: "(single book)"}: ${it.label}") }
                if (bs.size > 400) appendLine("  …")
            }
        }
        "go_to" -> {
            val q = x.optString("reference")
            val lib = library() ?: return "Library not ready" to "The library is not open."
            val hits = GoTo(lib).resolve(q, 60)
            "Looked up “$q”" to if (hits.isEmpty()) "Nothing in the library matches $q. Try search_titles." else hits.joinToString("\n") { h ->
                val link = listOfNotNull(h.workKey, h.bookRef.orEmpty(), h.ref.orEmpty(), h.version).joinToString("|")
                "- [${h.label}](open:$link) — ${h.detail}"
            }
        }
        "read_passages" -> readPassages(x)
        "find_verse" -> findVerse(x)
        "lookup_lexicon" -> {
            val lx = lexicon() ?: return "Lexicons not downloaded" to "The lexicons are not downloaded on this phone (Reference screen → Download)."
            val words = x.optJSONArray("words")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                .ifEmpty { listOf(x.optString("word")) }.filter { it.isNotBlank() }.take(8)
            val lang = x.optString("language").trim()
            val found = lx.lookup(words, if (lang.isEmpty()) emptySet() else langSet(lang), limit = 16)
            "Looked up ${words.joinToString(", ")}" to entriesText(found, 14_000)
        }
        "search_lexicon_english" -> {
            val lx = lexicon() ?: return "Lexicons not downloaded" to "The lexicons are not downloaded on this phone."
            val q = x.optString("english")
            val lang = x.optString("language").trim()
            val found = lx.searchEnglish(q, if (lang.isEmpty()) emptySet() else langSet(lang), limit = 40)
            "Searched glosses for “$q”" to if (found.isEmpty()) "Nothing found." else found.joinToString("\n") {
                "${it.headword} (${it.lexicon.name}): ${it.gloss.orEmpty()}"
            }
        }
        else -> "Unknown tool $name" to "Unknown tool."
    }

    private fun findVerse(x: JSONObject): Pair<String, String> {
        val lib = library() ?: return "Library not ready" to "The library is not open."
        val name = x.optString("book").trim()
        val ch = x.optInt("chapter")
        val vs = x.optInt("verse")
        val work = lib.workByKey("bible.${name.uppercase()}")
            ?: lib.searchWorks(fold(name), 50).filter { it.key.startsWith("bible.") }
                .minByOrNull { if (fold(it.title) == fold(name)) 0 else it.title.length }
            ?: return "No book $name" to "No Bible book called $name. Try the English name, e.g. 'Genesis'."
        val label = "${work.title} $ch:$vs"
        val bookId = lib.findBook(work.key, ch.toString())
            ?: return "No chapter $label" to "${work.title} has no chapter $ch in the app."
        val found = lib.versionsAt(bookId, vs.toString())
        if (found.isEmpty()) return "Found no $label" to "No version in the app has $label (the versification may differ)."
        return "Found $label in ${found.size} versions" to buildString {
            appendLine("$label: work key ${work.key}, book ref $ch, ref $vs. Link: [$label](open:${work.key}|$ch|$vs)")
            found.forEach { (v, t) ->
                appendLine("- ${v.key} = ${v.label} [${v.kind}] link: (open:${work.key}|$ch|$vs|${v.key})")
                appendLine("  ${t.take(600)}")
            }
            append("Dead Sea Scroll manuscripts appear as versions whose key starts with dss.; the whole scroll is work dss.<id> (book refs are fragments).")
        }
    }

    private fun readPassages(x: JSONObject): Pair<String, String> {
        val lib = library() ?: return "Library not ready" to "The library is not open."
        val key = x.optString("work_key")
        val bookRef = x.optString("book_ref").ifBlank { null }
        val w = lib.workByKey(key) ?: return "No work $key" to "No work with key $key. Use search_titles."
        val bookId = lib.findBook(key, bookRef)
            ?: (if (bookRef == null) w.firstBookId.takeIf { w.bookCount == 1 } else null)
            ?: return "No book $bookRef in ${w.title}" to "No book ${bookRef ?: "(none given)"} in ${w.title}. Use get_work for the book refs."
        val book = lib.bookContext(bookId) ?: return "No book" to "Book not found."
        val wanted = x.optJSONArray("versions")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty()
        val vs = book.versions.filter { wanted.isEmpty() || it.key in wanted }.ifEmpty { book.versions }
        val byV = lib.passages(bookId, vs.map { it.id })
        val rows = align(vs.map { it.id }, byV)
        val from = x.optString("from_ref").ifBlank { null }
        val to = x.optString("to_ref").ifBlank { null }
        val a = from?.let { f -> rows.indexOfFirst { it.ref == f } }?.takeIf { it >= 0 } ?: 0
        var b = to?.let { t -> rows.indexOfLast { it.ref == t } }?.takeIf { it >= 0 } ?: (rows.size - 1)
        if (b < a) b = a
        if (b - a >= 120) b = a + 119
        val label = book.work.title + if (book.work.bookCount > 1) ", ${book.book.label}" else ""
        val sb = StringBuilder("$label (work key ${book.work.key}, book ref ${book.book.ref ?: "(none)"}). " +
            "Versions: ${vs.joinToString("; ") { "${it.key} = ${it.label}" }}\n")
        var last = a
        for (i in a..b.coerceAtMost(rows.size - 1)) {
            val r = rows[i]
            val line = buildString {
                append("[${r.ref}]")
                vs.forEach { v -> r.cells[v.id]?.let { append("\n  ${v.key}: ${it.text}") } }
            }
            if (sb.length + line.length > 30_000) break
            sb.append(line).append('\n')
            last = i
        }
        if (last < rows.size - 1) sb.append("(more: continue from ref ${rows.getOrNull(last + 1)?.ref})")
        val span = if (rows.isEmpty()) "" else " ${rows[a].ref}–${rows[last].ref}"
        return "Read $label$span" to sb.toString()
    }

    companion object {
        fun fold(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFD)
            .filterNot { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
            .lowercase().replace('ς', 'σ')

        /** Language codes a lookup in [code] should search (Hebrew and Aramaic lexicons overlap). */
        fun langSet(code: String): Set<String> = when (code) {
            "hbo", "he", "arc" -> setOf("hbo", "arc")
            "nlc", "akk" -> setOf("akk")
            "syc", "syr" -> setOf("syc")
            else -> setOf(code)
        }

        fun entriesText(found: List<LexEntry>, max: Int): String {
            if (found.isEmpty()) return "No entries found. Try the dictionary form (lemma), or another spelling."
            val sb = StringBuilder()
            for (e in found) {
                val t = "== ${e.lexicon.name}: ${e.headword}\n${e.plainBody.take(2500)}\n"
                if (sb.length + t.length > max) break
                sb.append(t)
            }
            return sb.toString()
        }
    }
}

private fun tool(name: String, description: String, props: JSONObject, required: List<String>) = JSONObject()
    .put("name", name)
    .put("description", description)
    .put("input_schema", JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required)))

private fun str(description: String) = JSONObject().put("type", "string").put("description", description)
