package app.anereader.data

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.text.Normalizer

/** One of the lexicons in lexicon.db (built by pipeline/build_lexicon.py). */
data class LexiconInfo(
    val id: Long,
    val key: String,
    val name: String,
    val languages: List<String>,   // language codes, as in ane.db
    val license: String,
    val source: String?,
    val info: String?,
    val entries: Int,
)

data class LexEntry(
    val id: Long,
    val lexicon: LexiconInfo,
    val headword: String,
    val gloss: String?,
    val body: String,              // light HTML: <b>, <i>, <br>
) {
    /** The body as plain text, for the AI and for copying. */
    val plainBody: String
        get() = body.replace("<br>", "\n").replace(Regex("<[^>]+>"), "")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}

/** Read-only access to lexicon.db. */
class Lexicon private constructor(private val db: SQLiteDatabase) {

    val lexicons: List<LexiconInfo> = db.rawQuery(
        "SELECT id, key, name, languages, license, source, info, entries FROM lexicons ORDER BY ord", null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(LexiconInfo(
                c.getLong(0), c.getString(1), c.getString(2), c.getString(3).split(' ').filter { it.isNotBlank() },
                c.getString(4), c.getString(5), c.getString(6), c.getInt(7),
            ))
        }
    }
    private val byId = lexicons.associateBy { it.id }

    fun close() = db.close()

    /**
     * Entries whose headword or a listed form folds to the same key as one of [words]; then, if
     * nothing matched, entries whose key starts with it. Semitic words are also tried without their
     * prefixed particles (ו ה ב כ ל מ ש, ܘ ܕ ܒ ܠ). [languages] (codes) limits the lexicons, empty = all.
     */
    fun lookup(words: List<String>, languages: Set<String> = emptySet(), limit: Int = 60): List<LexEntry> {
        val lex = lexicons.filter { languages.isEmpty() || it.languages.any { l -> l in languages } }
        if (lex.isEmpty()) return emptyList()
        val lexIds = lex.joinToString(",") { it.id.toString() }
        val out = LinkedHashMap<Long, LexEntry>()
        fun exact(key: String) {
            if (key.isEmpty()) return
            query("SELECT e.id, e.lexicon_id, e.headword, e.gloss, e.body FROM forms f JOIN entries e ON e.id = f.entry_id " +
                "WHERE f.key = ? AND e.lexicon_id IN ($lexIds) LIMIT ?", arrayOf(key, limit.toString())).forEach { out.putIfAbsent(it.id, it) }
        }
        val keys = words.map { fold(it) }.filter { it.isNotEmpty() }.distinct()
        keys.forEach { exact(it) }
        if (out.isEmpty()) {
            keys.forEach { k -> withoutPrefixes(k).forEach { exact(it) } }
        }
        if (out.isEmpty()) {
            keys.filter { it.length >= 2 }.forEach { k ->
                query("SELECT e.id, e.lexicon_id, e.headword, e.gloss, e.body FROM forms f JOIN entries e ON e.id = f.entry_id " +
                    "WHERE f.key >= ? AND f.key < ? AND e.lexicon_id IN ($lexIds) LIMIT ?",
                    arrayOf(k, k + "￿", limit.toString())).forEach { out.putIfAbsent(it.id, it) }
            }
        }
        return out.values.sortedBy { e -> lexicons.indexOf(e.lexicon) }.take(limit)
    }

    /** Entries whose short gloss contains an English word or phrase. */
    fun searchEnglish(q: String, languages: Set<String> = emptySet(), limit: Int = 80): List<LexEntry> {
        val t = q.trim().lowercase()
        if (t.length < 2) return emptyList()
        val lex = lexicons.filter { languages.isEmpty() || it.languages.any { l -> l in languages } }
        if (lex.isEmpty()) return emptyList()
        val like = "%" + t.replace("%", "").replace("_", "") + "%"
        return query("SELECT id, lexicon_id, headword, gloss, body FROM entries WHERE lexicon_id IN (${lex.joinToString(",") { it.id.toString() }}) " +
            "AND lower(gloss) LIKE ? ORDER BY length(gloss) LIMIT ?", arrayOf(like, limit.toString()))
            .sortedBy { e -> lexicons.indexOf(e.lexicon) }
    }

    private fun query(sql: String, args: Array<String>): List<LexEntry> = db.rawQuery(sql, args).use { c ->
        buildList {
            while (c.moveToNext()) {
                val lex = byId[c.getLong(1)] ?: continue
                add(LexEntry(c.getLong(0), lex, c.getString(2), if (c.isNull(3)) null else c.getString(3), c.getString(4)))
            }
        }
    }

    companion object {
        const val DB_NAME = "lexicon.db"

        fun open(file: File): Lexicon =
            Lexicon(SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS))

        private val FINALS = mapOf('ך' to 'כ', 'ם' to 'מ', 'ן' to 'נ', 'ף' to 'פ', 'ץ' to 'צ', 'ς' to 'σ')
        private const val SUBSCRIPTS = "₀₁₂₃₄₅₆₇₈₉"

        /** Same as fold() in pipeline/build_lexicon.py. */
        fun fold(s: String): String {
            val n = Normalizer.normalize(s, Normalizer.Form.NFD).lowercase()
            val sb = StringBuilder()
            var i = 0
            while (i < n.length) {
                var cp = n.codePointAt(i)
                i += Character.charCount(cp)
                val sub = SUBSCRIPTS.indexOf(cp.toChar())
                if (cp < 0x10000 && sub >= 0) cp = '0'.code + sub
                if (cp == 'ₓ'.code) cp = 'x'.code
                if (cp < 0x10000) FINALS[cp.toChar()]?.let { cp = it.code }
                if (Character.isLetter(cp) || Character.getType(cp) == Character.DECIMAL_DIGIT_NUMBER.toInt()) sb.appendCodePoint(cp)
            }
            return sb.toString()
        }

        private val HEB_PREFIX = setOf('ו', 'ה', 'ב', 'כ', 'ל', 'מ', 'ש', 'ܘ', 'ܕ', 'ܒ', 'ܠ', 'ܡ')

        private fun withoutPrefixes(key: String): List<String> {
            if (key.isEmpty() || key[0] !in HEB_PREFIX) return emptyList()
            val out = ArrayList<String>()
            var k = key
            while (k.length > 2 && k[0] in HEB_PREFIX && out.size < 3) {
                k = k.substring(1)
                out.add(k)
            }
            return out
        }
    }
}
