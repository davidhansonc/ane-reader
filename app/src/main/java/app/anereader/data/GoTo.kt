package app.anereader.data

import java.text.Normalizer

/** One place a typed reference can open. [version] is a version key to show beside the main text. */
data class GoToHit(
    val label: String,
    val detail: String,
    val workKey: String,
    val bookRef: String?,
    val ref: String?,
    val version: String? = null,
    val score: Int = 0,
)

/**
 * Turns a typed reference into places in the library, with no AI:
 * Bible verses (English, abbreviated or Greek book names; Hebrew numbering by default, "LXX", "Vulg" or "KJV"
 * after the reference for those numberings, and LXX numbering for Greek book names), Mishnah/Tosefta/Talmud refs
 * ("m. Ber 1:1", "Berakhot 2a", "y. Peah 1:1"), ORACC/CDLI P-, Q- and X-numbers, ETCSL numbers (c.1.8.1.5 10),
 * Dead Sea Scroll sigla (4Q174, 1QS 3:13) and any title followed by chapter, tablet or line numbers.
 */
class GoTo(private val lib: Library) {

    private val booksCache = HashMap<Long, List<Book>>()
    private val refsCache = HashMap<Long, List<String>>()
    private val sefaria: List<Work> by lazy { lib.worksWithKeyPrefix("sefaria.") }

    fun resolve(input: String, limit: Int = 40): List<GoToHit> {
        var s = input.trim().replace(Regex("\\s+"), " ").trimEnd('.', ',', ';')
        if (s.length < 2) return emptyList()
        var scheme: String? = null
        SCHEME_RE.find(s)?.let { m ->
            scheme = when (m.groupValues[1].lowercase()) {
                "lxx", "septuagint", "g", "gr", "greek" -> "lxx"
                "vulg", "vulgate", "vg", "vul", "latin" -> "vul"
                "kjv", "eng", "english", "en" -> "eng"
                else -> "mt"
            }
            s = s.substring(0, m.range.first).trim()
        }
        val hits = ArrayList<GoToHit>()

        // ORACC / CDLI numbers
        ID_RE.matchEntire(s)?.let { m ->
            val id = m.groupValues[1].uppercase() + m.groupValues[2].padStart(6, '0')
            val line = m.groupValues[3].trim().ifEmpty { null }
            for (prefix in listOf("oracc.", "cdli.")) {
                val w = lib.workByKey(prefix + id) ?: continue
                locate(w, line?.let { listOf(it) }.orEmpty(), 100)?.let { hits += it }
            }
        }
        // ETCSL numbers
        ETCSL_RE.matchEntire(s)?.let { m ->
            val parts = m.groupValues[1].split('.')
            val line = m.groupValues[2].ifEmpty { null }
            for (n in parts.size downTo 3) {
                val w = lib.workByKey("etcsl." + parts.take(n).joinToString(".")) ?: continue
                locate(w, line?.let { listOf(it) }.orEmpty(), 100)?.let { hits += it }
                break
            }
        }

        // A name followed by numbers, or the whole input as a name
        val splits = ArrayList<Pair<String, List<String>>>()
        for (i in s.indices) {
            if (!s[i].isDigit() || (i > 0 && s[i - 1].isDigit())) continue
            val name = s.substring(0, i).trim().trimEnd('.', ',', ':').trim()
            if (name.isEmpty()) continue
            val m = LOC_RE.matchEntire(s.substring(i)) ?: continue
            splits += name to listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3]).filter { it.isNotEmpty() }
        }
        // Fragment or column names that are not plain numbers: "4Q174 f1_2i 3"
        val toks = s.split(' ')
        for (k in 1..2) {
            if (toks.size <= k) break
            val tail = toks.takeLast(k)
            if (tail.all { t -> t.any { it.isDigit() } && t.all { it.isLetterOrDigit() || it == '_' || it == '\'' } }) {
                splits += toks.dropLast(k).joinToString(" ") to tail
            }
        }
        splits += s to emptyList()
        for ((name, parts) in splits) hits += resolveName(name, parts, scheme)

        return hits
            .sortedByDescending { it.score }
            .distinctBy { listOf(it.workKey, it.bookRef, it.ref, it.version) }
            .take(limit)
    }

    private fun resolveName(name: String, parts: List<String>, scheme: String?): List<GoToHit> {
        val out = ArrayList<GoToHit>()
        // Bible book names
        bibleBook(name)?.let { (usfm, greek) ->
            val w = lib.workByKey("bible.$usfm") ?: lib.workByKey("coptic.nt.$usfm")
            if (w != null) out += bibleHits(w, usfm, parts, scheme ?: if (greek) "lxx" else "mt")
        }
        // Mishnah, Tosefta, Talmuds with a prefix: m. t. y. b.
        RABBINIC_RE.matchEntire(name)?.let { m ->
            val fam = when ((m.groupValues[1] + m.groupValues[2]).lowercase()) {
                "m", "mishnah", "mishna", "mish" -> "Mishnah "
                "t", "tos", "tosefta", "tosephta" -> "Tosefta "
                "y", "j", "yt", "pt", "jt", "yer", "yerushalmi", "jerusalem talmud", "jerusalem" -> "Jerusalem Talmud "
                else -> ""
            }
            val key = letters(m.groupValues[3])
            val cands = sefaria.filter { w ->
                val t = w.title
                val base = if (fam.isEmpty()) {
                    if (FAMILIES.any { t.startsWith(it) }) return@filter false else t
                } else if (t.startsWith(fam)) t.removePrefix(fam) else return@filter false
                key.length >= 2 && letters(base).startsWith(key)
            }.sortedBy { it.title.length }.take(4)
            cands.forEach { w -> locate(w, parts, 90)?.let { out += it } }
        }
        // Titles (and Dead Sea Scroll sigla, Hebrew titles)
        val f = fold(name)
        val strong = out.isNotEmpty()
        if (f.length >= 2 && f.any { it.isLetter() }) {
            for (w in lib.searchWorks(f, 60)) {
                val t = fold(w.title)
                val segs = t.split(" · ").map { it.trim() }
                val keyTail = w.key.substringAfter('.').lowercase()
                val score = when {
                    t == f || keyTail == f -> 80
                    segs.any { it == f } -> 78
                    segs.any { it.startsWith("$f ") || it.startsWith("$f(") } -> 60
                    t.startsWith(f) -> 50
                    else -> 30
                }
                if (score < 50 && (parts.isEmpty() || strong)) continue
                if (w.key.startsWith("bible.") && parts.isNotEmpty()) {
                    out += bibleHits(w, w.key.removePrefix("bible."), parts, scheme ?: "mt").map { it.copy(score = score) }
                } else {
                    locate(w, parts, score)?.let { out += it }
                }
            }
        }
        return out
    }

    /** A Bible chapter or verse: the passage itself, then every version and manuscript that has it. */
    private fun bibleHits(w: Work, usfm: String, parts: List<String>, scheme: String): List<GoToHit> {
        val ch0 = parts.getOrNull(0)?.toIntOrNull() ?: return listOfNotNull(locate(w, emptyList(), 95))
        val v0 = parts.getOrNull(1)?.toIntOrNull()
        var ch = ch0
        var v = v0
        var note = ""
        if (scheme != "mt" && w.key.startsWith("bible.")) {
            val mapped = lib.mapVerse(scheme, usfm, ch0, v0 ?: 1)
            if (mapped != null) {
                ch = mapped.first
                if (v0 != null) v = mapped.second
                val name = SCHEME_NAMES[scheme]
                note = "$name $ch0${v0?.let { ":$it" }.orEmpty()} = Hebrew numbering $ch${v?.let { ":$it" }.orEmpty()}"
            }
        }
        val bookId = lib.findBook(w.key, ch.toString()) ?: return emptyList()
        val label = "${w.title} $ch${v?.let { ":$it" }.orEmpty()}"
        val out = ArrayList<GoToHit>()
        out += GoToHit(label, note.ifEmpty { "Open the chapter with your versions" }, w.key, ch.toString(), v?.toString(), score = 100)
        if (v != null) {
            lib.versionsAt(bookId, v.toString()).forEach { (ver, _) ->
                out += GoToHit("$label · ${versionName(ver)}", ver.label, w.key, ch.toString(), v.toString(), ver.key, 99)
            }
            if (scheme == "mt" && w.key.startsWith("bible.")) {
                lib.mapVerse("eng", usfm, ch0, v0 ?: 1)?.let { (c2, v2) ->
                    out += GoToHit("${w.title} $c2:$v2", "$ch0:$v0 in English Bibles is $c2:$v2 in the Hebrew numbering",
                        w.key, c2.toString(), v2.toString(), score = 97)
                }
            }
        }
        return out
    }

    private fun versionName(v: Version): String =
        if (v.key.startsWith("dss.")) v.label.substringAfter(" · ").substringBefore(" (") else v.shortLabel.substringBefore(" (")

    /** Opens [parts] (book, then passage) inside a work; null when the numbers don't fit it. */
    private fun locate(w: Work, parts: List<String>, score: Int): GoToHit? {
        val books = booksCache.getOrPut(w.id) { lib.books(w.id) }
        if (books.isEmpty()) return null
        val group = lib.group(w.groupId)?.name.orEmpty()
        if (parts.isEmpty()) return GoToHit(w.title, group, w.key, books.first().ref, null, score = score)
        val single = books.size == 1 && books[0].ref.isNullOrEmpty()
        if (single) {
            val ref = findRef(books[0].id, parts) ?: return null
            return GoToHit("${w.title}, $ref", group, w.key, books[0].ref, ref, score = score + 5)
        }
        val first = parts[0]
        val book = books.firstOrNull { it.ref.equals(first, ignoreCase = true) }
            ?: books.firstOrNull { fold(it.label) == fold(first) || fold(it.label).endsWith(" " + fold(first)) }
            ?: books.firstOrNull { it.ref.isNullOrEmpty() }?.takeIf { findRef(it.id, parts) != null }
            ?: return null
        val rest = if (book.ref.isNullOrEmpty()) parts else parts.drop(1)
        val ref = if (rest.isEmpty()) null else findRef(book.id, rest)
        val label = when {
            book.ref.isNullOrEmpty() -> w.title + ref?.let { ", $it" }.orEmpty()
            NUMERIC_BOOK.matches(book.ref) -> "${w.title} ${book.ref}${ref?.let { ":$it" }.orEmpty()}"
            else -> "${w.title}, ${book.label}${ref?.let { ", line $it" }.orEmpty()}"
        }
        return GoToHit(
            label,
            if (rest.isNotEmpty() && ref == null) "$group · ${rest.joinToString(":")} not found; opens the start" else group,
            w.key, book.ref, ref, score = score + if (rest.isEmpty() || ref != null) 5 else 0,
        )
    }

    private fun findRef(bookId: Long, parts: List<String>): String? {
        val refs = refsCache.getOrPut(bookId) { lib.passageRefs(bookId) }
        fun norm(x: String) = x.lowercase().replace(':', '.').filter { it.isLetterOrDigit() || it == '.' || it == '-' }
        val wanted = listOf(parts.joinToString("."), parts.joinToString(":"), parts.joinToString(" ")).map(::norm)
        refs.firstOrNull { norm(it) in wanted }?.let { return it }
        refs.firstOrNull { r -> wanted.any { norm(r).startsWith("$it.") } }?.let { return it }
        val n = parts.last().toIntOrNull() ?: return null
        if (parts.size == 1) {
            refs.firstOrNull { r ->
                RANGE_RE.matchEntire(r)?.let { m -> n in m.groupValues[1].toInt()..m.groupValues[2].toInt() } == true
            }?.let { return it }
            refs.firstOrNull { r -> TRAIL_RE.find(r)?.groupValues?.get(1)?.toIntOrNull() == n }?.let { return it }
        }
        return null
    }

    companion object {
        private val SCHEME_RE = Regex("\\s*[(\\[]?\\b(lxx|septuagint|vulg|vulgate|vg|vul|kjv|eng|english|mt|hebrew|masoretic)[)\\]]?$", RegexOption.IGNORE_CASE)
        private val ID_RE = Regex("^([PQXpqx])\\s?(\\d{1,6})(?:[\\s,:]+(.+))?$")
        private val ETCSL_RE = Regex("^(?:etcsl\\s*)?(?:c\\s?\\.?\\s?)?(\\d\\.\\d{1,2}\\.\\d{1,2}(?:\\.\\d{1,2}){0,3})(?:[\\s,:]+(\\d+))?$", RegexOption.IGNORE_CASE)
        private val LOC_RE = Regex("^(\\d+[ab]?)(?:\\s*[:.,\\s]\\s*(\\d+[a-z]?))?(?:\\s*[:.,]\\s*(\\d+))?(?:\\s*[-–—]\\s*[\\d:.,ab]*)?$")
        private val RABBINIC_RE = Regex("^(?:(m|t|y|j|b|bt|pt|yt|jt)(?:\\.\\s*|\\s+)|(mishnah|mishna|tosefta|bavli|yerushalmi|jerusalem talmud)\\s+)(.+)$", RegexOption.IGNORE_CASE)
        private val RANGE_RE = Regex("^(\\d+)\\D*-\\s*(\\d+)\\D*$")
        private val TRAIL_RE = Regex("(\\d+)'*$")
        private val NUMERIC_BOOK = Regex("^\\d+[ab]?$")
        private val FAMILIES = listOf("Mishnah ", "Tosefta ", "Jerusalem Talmud ", "Tractate ")
        private val SCHEME_NAMES = mapOf("lxx" to "Septuagint", "vul" to "Vulgate", "eng" to "English")

        fun fold(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFD)
            .filterNot { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
            .lowercase().replace('ς', 'σ')

        private fun letters(s: String) = fold(s).filter { it.isLetterOrDigit() }

        private fun bookKey(s: String): String {
            var f = fold(s).replace(".", " ").trim()
            f = f.replace(Regex("^(iv|iii|ii|i|first|second|third|fourth|1st|2nd|3rd|4th)\\s+")) { m ->
                when (m.groupValues[1]) {
                    "i", "first", "1st" -> "1"; "ii", "second", "2nd" -> "2"; "iii", "third", "3rd" -> "3"; else -> "4"
                }
            }
            return f.filter { it.isLetterOrDigit() }
        }

        /** Book name -> (USFM id, is a Greek name). */
        private val ALIASES: Map<String, Pair<String, Boolean>> by lazy {
            val m = HashMap<String, Pair<String, Boolean>>()
            for ((id, names) in BOOKS) for (n in names.split('|')) {
                val greek = n.any { it in 'Ͱ'..'Ͽ' || it in 'ἀ'..'῾' }
                m.putIfAbsent(bookKey(n), id to greek)
            }
            m
        }
        private val FULL: List<Pair<String, String>> by lazy {
            BOOKS.map { (id, names) -> bookKey(names.substringBefore('|')) to id }
        }

        fun bibleBook(name: String): Pair<String, Boolean>? {
            val k = bookKey(name)
            if (k.isEmpty()) return null
            ALIASES[k]?.let { return it }
            if (k.length >= 3 && k.any { it.isLetter() }) FULL.firstOrNull { it.first.startsWith(k) }?.let { return it.second to false }
            return null
        }

        private val BOOKS = listOf(
            "GEN" to "Genesis|Gen|Ge|Gn|Γένεσις|Γεν|בראשית",
            "EXO" to "Exodus|Exod|Exo|Ex|Ἔξοδος|Εξ|שמות",
            "LEV" to "Leviticus|Lev|Lv|Λευιτικόν|Λευ|ויקרא",
            "NUM" to "Numbers|Num|Nm|Nu|Ἀριθμοί|Αρ|במדבר",
            "DEU" to "Deuteronomy|Deut|Deu|Dt|Δευτερονόμιον|Δευτ|Δτ|דברים",
            "JOS" to "Joshua|Josh|Jos|Ἰησοῦς|Ιησ|יהושע",
            "JDG" to "Judges|Judg|Jdg|Jg|Κριταί|Κρ|שופטים",
            "RUT" to "Ruth|Ru|Rth|Ῥούθ|Ρθ|רות",
            "1SA" to "1 Samuel|1 Sam|1Sa|1 Sm|1 Kingdoms|1 Reigns|Βασιλειῶν Α|1 Βασ|Α Βασ|שמואל א",
            "2SA" to "2 Samuel|2 Sam|2Sa|2 Sm|2 Kingdoms|2 Reigns|Βασιλειῶν Β|2 Βασ|Β Βασ|שמואל ב",
            "1KI" to "1 Kings|1 Kgs|1Ki|1 Kg|3 Kingdoms|3 Reigns|Βασιλειῶν Γ|3 Βασ|Γ Βασ|מלכים א",
            "2KI" to "2 Kings|2 Kgs|2Ki|2 Kg|4 Kingdoms|4 Reigns|Βασιλειῶν Δ|4 Βασ|Δ Βασ|מלכים ב",
            "1CH" to "1 Chronicles|1 Chron|1 Chr|1Ch|Παραλειπομένων Α|1 Παρ|Α Παρ|דברי הימים א",
            "2CH" to "2 Chronicles|2 Chron|2 Chr|2Ch|Παραλειπομένων Β|2 Παρ|Β Παρ|דברי הימים ב",
            "EZR" to "Ezra|Ezr|Ἔσδρας Β|2 Εσδ|Β Εσδ|עזרא",
            "NEH" to "Nehemiah|Neh|Ne|נחמיה",
            "EST" to "Esther|Esth|Est|Es|Ἐσθήρ|Εσθ|אסתר",
            "JOB" to "Job|Jb|Ἰώβ|Ιωβ|איוב",
            "PSA" to "Psalms|Psalm|Ps|Pss|Psa|Psm|Ψαλμοί|Ψαλμός|Ψαλ|Ψλ|תהלים|תהילים",
            "PRO" to "Proverbs|Prov|Pro|Prv|Pr|Παροιμίαι|Παρ|משלי",
            "ECC" to "Ecclesiastes|Eccl|Eccles|Ecc|Qoh|Qoheleth|Kohelet|Ἐκκλησιαστής|Εκκλ|קהלת",
            "SNG" to "Song of Songs|Song of Solomon|Song|Sg|Cant|Canticles|Canticle of Canticles|Ἆσμα|Ασμα Ασματων|Ασμ|שיר השירים",
            "ISA" to "Isaiah|Isa|Is|Ἠσαΐας|Ησ|ישעיהו|ישעיה",
            "JER" to "Jeremiah|Jer|Je|Jr|Ἰερεμίας|Ιερ|ירמיהו|ירמיה",
            "LAM" to "Lamentations|Lam|La|Θρῆνοι|Θρ|איכה",
            "EZK" to "Ezekiel|Ezek|Ezk|Eze|Ἰεζεκιήλ|Ιεζ|יחזקאל",
            "DAN" to "Daniel|Dan|Dn|Da|Δανιήλ|Δαν|דניאל",
            "HOS" to "Hosea|Hos|Ho|Ὡσηέ|Ωσ|הושע",
            "JOL" to "Joel|Jl|Ἰωήλ|Ιωηλ|יואל",
            "AMO" to "Amos|Am|Ἀμώς|Αμ|עמוס",
            "OBA" to "Obadiah|Obad|Ob|Ἀβδιού|Αβδ|עובדיה|עבדיה",
            "JON" to "Jonah|Jon|Jnh|Ἰωνᾶς|Ιων|יונה",
            "MIC" to "Micah|Mic|Mi|Μιχαίας|Μιχ|מיכה",
            "NAM" to "Nahum|Nah|Na|Ναούμ|Ναουμ|נחום",
            "HAB" to "Habakkuk|Hab|Ἀμβακούμ|Αμβ|חבקוק",
            "ZEP" to "Zephaniah|Zeph|Zep|Σοφονίας|Σοφ|צפניה",
            "HAG" to "Haggai|Hag|Hg|Ἀγγαῖος|Αγγ|חגי",
            "ZEC" to "Zechariah|Zech|Zec|Zc|Ζαχαρίας|Ζαχ|זכריה",
            "MAL" to "Malachi|Mal|Ml|Μαλαχίας|Μαλ|מלאכי",
            "TOB" to "Tobit|Tob|Tb|Τωβίτ|Τωβ",
            "JDT" to "Judith|Jdt|Jdth|Ἰουδίθ|Ιουδ",
            "WIS" to "Wisdom of Solomon|Wisdom|Wis|Ws|Σοφία Σαλωμῶνος|Σοφ Σαλ",
            "SIR" to "Sirach|Sir|Ecclesiasticus|Ecclus|Σοφία Σιράχ|Σιρ",
            "BAR" to "Baruch|Bar|Βαρούχ|Βαρ",
            "LJE" to "Letter of Jeremiah|Ep Jer|EpJer|LJe|Ἐπιστολὴ Ἰερεμίου",
            "S3Y" to "Prayer of Azariah|Song of the Three|Pr Azar",
            "SUS" to "Susanna|Sus|Σουσάννα",
            "BEL" to "Bel and the Dragon|Bel|Βηλ",
            "1MA" to "1 Maccabees|1 Macc|1 Mac|1Ma|Μακκαβαίων Α|1 Μακ|Α Μακ",
            "2MA" to "2 Maccabees|2 Macc|2 Mac|2Ma|Μακκαβαίων Β|2 Μακ|Β Μακ",
            "3MA" to "3 Maccabees|3 Macc|3 Mac|3Ma|Μακκαβαίων Γ|3 Μακ|Γ Μακ",
            "4MA" to "4 Maccabees|4 Macc|4 Mac|4Ma|Μακκαβαίων Δ|4 Μακ|Δ Μακ",
            "1ES" to "1 Esdras|1 Esd|1Es|Ἔσδρας Α|1 Εσδ|Α Εσδ",
            "MAN" to "Prayer of Manasseh|Pr Man|Man",
            "MAT" to "Matthew|Matt|Mat|Mt|Κατὰ Ματθαῖον|Ματθαῖον|Ματθ|Μτ",
            "MRK" to "Mark|Mrk|Mk|Mar|Κατὰ Μᾶρκον|Μᾶρκον|Μαρκ|Μκ",
            "LUK" to "Luke|Luk|Lk|Κατὰ Λουκᾶν|Λουκᾶν|Λουκ|Λκ",
            "JHN" to "John|Jhn|Jn|Joh|Κατὰ Ἰωάννην|Ἰωάννην|Ιωαν|Ιω",
            "ACT" to "Acts|Act|Ac|Πράξεις|Πραξ",
            "ROM" to "Romans|Rom|Ro|Rm|Πρὸς Ῥωμαίους|Ῥωμαίους|Ρωμ",
            "1CO" to "1 Corinthians|1 Cor|1Co|Πρὸς Κορινθίους Α|1 Κορ|Α Κορ",
            "2CO" to "2 Corinthians|2 Cor|2Co|Πρὸς Κορινθίους Β|2 Κορ|Β Κορ",
            "GAL" to "Galatians|Gal|Ga|Πρὸς Γαλάτας|Γαλ",
            "EPH" to "Ephesians|Eph|Πρὸς Ἐφεσίους|Εφ",
            "PHP" to "Philippians|Phil|Php|Πρὸς Φιλιππησίους|Φιλιπ|Φπ",
            "COL" to "Colossians|Col|Πρὸς Κολοσσαεῖς|Κολ",
            "1TH" to "1 Thessalonians|1 Thess|1 Th|1Th|Πρὸς Θεσσαλονικεῖς Α|1 Θεσ|Α Θεσ",
            "2TH" to "2 Thessalonians|2 Thess|2 Th|2Th|Πρὸς Θεσσαλονικεῖς Β|2 Θεσ|Β Θεσ",
            "1TI" to "1 Timothy|1 Tim|1Ti|Πρὸς Τιμόθεον Α|1 Τιμ|Α Τιμ",
            "2TI" to "2 Timothy|2 Tim|2Ti|Πρὸς Τιμόθεον Β|2 Τιμ|Β Τιμ",
            "TIT" to "Titus|Tit|Πρὸς Τίτον|Τιτ",
            "PHM" to "Philemon|Phlm|Phm|Πρὸς Φιλήμονα|Φλμ",
            "HEB" to "Hebrews|Heb|Πρὸς Ἑβραίους|Εβρ",
            "JAS" to "James|Jas|Jm|Ἰακώβου|Ιακ",
            "1PE" to "1 Peter|1 Pet|1 Pt|1Pe|Πέτρου Α|1 Πετ|Α Πετ",
            "2PE" to "2 Peter|2 Pet|2 Pt|2Pe|Πέτρου Β|2 Πετ|Β Πετ",
            "1JN" to "1 John|1 Jn|1Jn|1 Jo|Ἰωάννου Α|1 Ιω|Α Ιω",
            "2JN" to "2 John|2 Jn|2Jn|Ἰωάννου Β|2 Ιω|Β Ιω",
            "3JN" to "3 John|3 Jn|3Jn|Ἰωάννου Γ|3 Ιω|Γ Ιω",
            "JUD" to "Jude|Jud|Jd|Ἰούδα|Ιουδα",
            "REV" to "Revelation|Rev|Re|Apocalypse|Apoc|Ἀποκάλυψις|Αποκ",
        )
    }
}
