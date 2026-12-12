package app.anereader.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

enum class AiAction(val label: String) {
    Translate("Translate"),
    Parse("Parse"),
    Define("Define"),
    Explain("Explain"),
}

/** Target languages for passage and chapter translations. */
enum class Target(val code: String, val label: String, val short: String) {
    English("en", "English", "EN"),
    Koine("grc", "Koine Greek", "Κοινή"),
    ;

    companion object {
        fun of(code: String): Target? = entries.firstOrNull { it.code == code }
    }
}

/** What the reader selected, plus enough of the text around it to read it in context. */
data class AiRequest(
    val action: AiAction,
    val selection: String,
    val context: String,    // nearby passages, with refs
    val source: String,     // e.g. "Genesis, Chapter 1"
    val language: String,   // e.g. "Hebrew"
)

/** A run of passages to translate, with optional existing translations to help (e.g. German for Egyptian). */
data class TranslateRequest(
    val source: String,                 // work and book
    val language: String,               // source language name
    val versionLabel: String,
    val passages: List<Pair<String, String>>,   // ref -> text
    val aids: List<Pair<String, Map<String, String>>> = emptyList(),  // version label -> ref -> text
    val target: Target,
    val divineName: String,
)

/** API key, model and translation options. Stored in app-private prefs that are excluded from backups. */
class AiSettings(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(v) = prefs.edit().putString("api_key", v.trim()).apply()

    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(v) = prefs.edit().putString("model", v.trim()).apply()

    /** How Koine translations render the divine name YHWH. */
    var divineName: String
        get() = prefs.getString("divine_name", DEFAULT_DIVINE_NAME)?.takeIf { it.isNotBlank() } ?: DEFAULT_DIVINE_NAME
        set(v) = prefs.edit().putString("divine_name", v.trim()).apply()

    val hasKey: Boolean get() = apiKey.isNotBlank()

    companion object {
        const val PREFS = "ai"   // keep in sync with res/xml backup rules
        const val DEFAULT_MODEL = "claude-opus-5-5"
        const val DEFAULT_DIVINE_NAME = "Ιαυε"
        val MODELS = listOf(
            "claude-opus-5-5" to "Opus 5.5: best translations (default)",
            "claude-sonnet-5-5" to "Sonnet 5.5: faster, about half the cost",
            "claude-haiku-5-5" to "Haiku 5.5: fastest and cheapest",
        )
    }
}

class AiException(message: String) : IOException(message)

/** Minimal client for the Anthropic Messages API. */
class AiClient(private val apiKey: String, private val model: String) {

    suspend fun run(req: AiRequest): String =
        complete(system(req.language), selectionPrompt(req), maxTokens = 4000).text

    /** Translate passages; returns ref -> translation. Refs the model skipped are absent. */
    suspend fun translate(req: TranslateRequest): Map<String, String> {
        val schema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("required", JSONArray().put("translations"))
            .put("properties", JSONObject().put("translations", JSONObject()
                .put("type", "array")
                .put("items", JSONObject()
                    .put("type", "object")
                    .put("additionalProperties", false)
                    .put("required", JSONArray().put("ref").put("text"))
                    .put("properties", JSONObject()
                        .put("ref", JSONObject().put("type", "string"))
                        .put("text", JSONObject().put("type", "string"))))))
        val result = complete(system(req.language), translatePrompt(req), maxTokens = 16000, schema = schema)
        val body = result.text.let { t -> t.substring(t.indexOf('{').coerceAtLeast(0), t.lastIndexOf('}') + 1) }
        val arr = try {
            JSONObject(body).getJSONArray("translations")
        } catch (e: Exception) {
            throw AiException("Could not read the translation the model returned.")
        }
        val got = ArrayList<Pair<String, String>>()   // (ref as the model wrote it, text)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("text").trim()
            if (text.isNotEmpty()) got.add(o.optString("ref").trim() to text)
        }
        if (result.truncated && got.isNotEmpty()) got.removeAt(got.lastIndex)   // last one may be cut off
        return matchRefs(req.passages.map { it.first }, got)
    }

    /**
     * Key the model's translations by the refs we asked for. The model may write a ref as "[3]",
     * "v. 3", "Genesis 1:3" or "obv. 3" for "o 3", so match loosely: exactly, then by the ref with
     * brackets and spacing removed, then by its trailing number; if nothing matches but the counts
     * agree, take them in order.
     */
    internal fun matchRefs(wanted: List<String>, got: List<Pair<String, String>>): Map<String, String> {
        fun norm(r: String) = r.lowercase().replace(Regex("[\\[\\]()\\s.:,]"), "")
        fun tail(r: String) = Regex("(\\d+[a-z]?)'?\\W*$").find(r.lowercase())?.groupValues?.get(1)
        val out = LinkedHashMap<String, String>()
        val left = got.toMutableList()
        for (strategy in 0..2) {
            for (ref in wanted) {
                if (ref in out) continue
                val i = left.indexOfFirst { (r, _) ->
                    when (strategy) {
                        0 -> r == ref
                        1 -> norm(r) == norm(ref)
                        else -> tail(r) != null && tail(r) == tail(ref) && wanted.count { tail(it) == tail(ref) } == 1
                    }
                }
                if (i >= 0) out[ref] = left.removeAt(i).second
            }
        }
        if (out.isEmpty() && got.size == wanted.size) wanted.zip(got).forEach { (ref, g) -> out[ref] = g.second }
        return out
    }

    /** Cheap request used by the Settings screen's "Test key" button. */
    suspend fun test(): String = complete("Reply with the single word: ok", "Test", maxTokens = 2000).text

    private data class Result(val text: String, val truncated: Boolean)

    private suspend fun complete(system: String, user: String, maxTokens: Int, schema: JSONObject? = null): Result {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", maxTokens)
            .put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
        if (schema != null) {
            body.put("output_config", JSONObject().put("format",
                JSONObject().put("type", "json_schema").put("schema", schema)))
        }
        val json = post(body)
        val stop = json.optString("stop_reason")
        if (stop == "refusal") throw AiException("The model declined this request.")
        val out = textOf(json)
        if (out.isEmpty()) throw AiException("The model returned no text ($stop).")
        val truncated = stop == "max_tokens"
        return Result(if (truncated && schema == null) "$out\n\n[Answer cut off: try a shorter selection.]" else out, truncated)
    }

    /**
     * One turn of a chat with tools. [messages] is the whole conversation in API form; the answer's
     * content (text, tool_use and, for Opus and Sonnet, thinking blocks) is returned as the API gave it,
     * so the caller can append it unchanged and run the tools.
     */
    suspend fun chat(system: String, messages: JSONArray, tools: JSONArray, maxTokens: Int = 16000): JSONObject {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", maxTokens)
            .put("system", system)
            .put("messages", messages)
        if (tools.length() > 0) body.put("tools", tools)
        if (model in FALLBACK_MODELS) body.put("thinking", JSONObject().put("type", "adaptive"))
        val json = post(body)
        if (json.optString("stop_reason") == "refusal") throw AiException("The model declined this request.")
        return json
    }

    /** The dictionary forms of the words in [words], for looking them up in the lexicons. */
    suspend fun lemmas(words: String, language: String, context: String): List<String> {
        val schema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("required", JSONArray().put("lemmas"))
            .put("properties", JSONObject().put("lemmas", JSONObject()
                .put("type", "array")
                .put("items", JSONObject().put("type", "string"))))
        val prompt = buildString {
            appendLine("Language: $language")
            if (context.isNotBlank()) appendLine("Context: ${context.take(1500)}")
            appendLine("Words: ${words.take(400)}")
            appendLine()
            append(
                "Give the dictionary headword (lemma) of each content word, in the form standard lexicons list it, in the " +
                    "word's own script: for Hebrew and Aramaic the vocalized form as in BDB or Jastrow (verbs as the 3ms perfect " +
                    "of the root), for Syriac the form in Payne Smith, for Greek the lexical form as in LSJ, for Latin the " +
                    "first principal part as in Lewis & Short, for Coptic the Sahidic form as in Crum, for Sumerian and Akkadian " +
                    "the ORACC citation form in transliteration (e.g. šarru, alāku, lugal). For cuneiform signs, first read them. " +
                    "When a form has two plausible lemmas, give both. At most 8 lemmas, in the order of the words.",
            )
        }
        val r = AiClient(apiKey, LEMMA_MODEL).complete(system(language), prompt, maxTokens = 2000, schema = schema)
        val body = r.text.let { t -> t.substring(t.indexOf('{').coerceAtLeast(0), t.lastIndexOf('}') + 1) }
        val arr = runCatching { JSONObject(body).getJSONArray("lemmas") }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).map { arr.optString(it).trim() }.filter { it.isNotEmpty() }.distinct()
    }

    private fun textOf(json: JSONObject): String {
        val content = json.optJSONArray("content") ?: JSONArray()
        return buildString {
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.optString("type") == "text") append(block.optString("text"))
            }
        }.trim()
    }

    private suspend fun post(body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val fallback = body.optString("model") in FALLBACK_MODELS
        if (fallback) body.put("fallbacks", "default")
        val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 300_000
            conn.doOutput = true
            conn.setRequestProperty("x-api-key", apiKey)
            conn.setRequestProperty("anthropic-version", API_VERSION)
            if (fallback) conn.setRequestProperty("anthropic-beta", FALLBACK_BETA)
            conn.setRequestProperty("content-type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw AiException(errorMessage(code, text))
            JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(code: Int, body: String): String {
        val apiMsg = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrNull()
        val hint = when (code) {
            401 -> "The API key was rejected. Check it in Settings."
            403 -> "This API key isn't allowed to use that model."
            404 -> "Model not found. Check the model in Settings."
            429 -> "Rate limit reached. Wait a moment and try again."
            529, 503 -> "The AI service is busy. Try again shortly."
            else -> "Request failed (HTTP $code)."
        }
        return if (apiMsg != null) "$hint\n$apiMsg" else hint
    }

    private fun selectionPrompt(r: AiRequest) = """
        |Text: ${r.source}
        |Language: ${r.language}
        |
        |Surrounding passage:
        |${r.context}
        |
        |Selected: ${r.selection}
        |
        |Task: ${task(r.action, r.language)}
    """.trimMargin()

    private fun task(a: AiAction, lang: String) = when (a) {
        AiAction.Translate ->
            "Translate the selected $lang into clear English as it is used in this passage. " +
                "For a phrase or sentence, give a natural translation, then a more literal one if it differs noticeably. " +
                "For a single word, give its meaning here in a few words. " + ALTERNATES_EN
        AiAction.Parse ->
            "Parse each word of the selection in order, one line per word: the form as written, then the lemma " +
                "(with its usual citation form and, for a transliteration, its normalized form), part of speech and full " +
                "morphology (for verbs: stem or binyan, tense or aspect, person, gender, number; for nouns and adjectives: " +
                "gender, number, state or case). Choose the analysis that fits this passage and note real ambiguities briefly. " +
                "If the selection has more than 15 words, parse only the first 15 and say so."
        AiAction.Define ->
            "For each distinct content word in the selection, give the lemma, a concise dictionary definition in the " +
                "manner of the standard lexicon for $lang (for example HALOT or BDB for Hebrew, CAD for Akkadian, " +
                "Payne Smith for Syriac), and say which sense applies here. One short paragraph per lemma."
        AiAction.Explain ->
            "Explain the selected $lang words in their context for a careful reader of the original text: what they say, " +
                "how the grammar and the key words shape the meaning here (word order, verb forms, particles, idiom), and any " +
                "historical, cultural, literary or textual background that clarifies it (for cuneiform texts, the genre, period " +
                "and conventions; for biblical and rabbinic texts, the ancient versions and parallels). Point out a notable " +
                "textual or interpretive question only if it matters. Two or three short paragraphs."
    }

    private fun translatePrompt(r: TranslateRequest): String = buildString {
        appendLine("Text: ${r.source}")
        appendLine("Source: ${r.versionLabel} (${r.language})")
        appendLine()
        appendLine("Passages to translate (ref, then text):")
        r.passages.forEach { (ref, text) -> appendLine("[$ref] $text") }
        r.aids.forEach { (label, byRef) ->
            val lines = r.passages.mapNotNull { (ref, _) -> byRef[ref]?.let { "[$ref] $it" } }
            if (lines.isNotEmpty()) {
                appendLine()
                appendLine("For reference only, an existing translation ($label):")
                lines.forEach { appendLine(it) }
            }
        }
        appendLine()
        appendLine(
            when (r.target) {
                Target.English ->
                    "Translate each passage from the ${r.language} into accurate, readable modern English. " +
                        "Follow the original closely, sentence by sentence; keep proper names in their customary English forms. " +
                        "Where the text is broken or uncertain, show gaps as […] and mark doubtful words with (?). " + ALTERNATES_EN
                Target.Koine ->
                    "Translate each passage from the ${r.language} into first-century Koine Greek, the Greek of the Septuagint, " +
                        "the New Testament and the documentary papyri of that time. Write polytonic Unicode with correct accents and " +
                        "breathings. Use vocabulary, syntax and idiom attested in Koine of that period, not Attic-only or later forms. " +
                        "Make a fresh translation from the ${r.language}; do not copy an existing Greek version. " +
                        "Render the divine name YHWH (and a word for 'the LORD' that stands for it) as ${r.divineName}. " +
                        "Where the text is broken or uncertain, show gaps as […]. " + ALTERNATES_GRC
            },
        )
        append("Return every passage, using exactly the refs given, in the same order.")
    }

    companion object {
        private const val ENDPOINT = "https://api.anthropic.com/v1/messages"
        private const val API_VERSION = "2026-10-21"
        private const val FALLBACK_BETA = "server-side-fallback-2026-07-01"
        private val FALLBACK_MODELS = setOf("claude-opus-5-5", "claude-sonnet-5-5")
        private const val LEMMA_MODEL = "claude-sonnet-5-5"

        /** Plausible alternative renderings go in square brackets right after the word or phrase. */
        private const val ALTERNATES_EN =
            "Where a word or phrase can plausibly be read or rendered another way (an ambiguous word, form or construction, " +
                "an uncertain reading, a disputed sense), give your preferred rendering and put the plausible alternatives " +
                "in square brackets right after it, like this: \"he cut [or: made] a covenant\". Only real alternatives, " +
                "not mere synonyms; most sentences need none."
        private const val ALTERNATES_GRC =
            "Where a word or phrase can plausibly be read or rendered another way (an ambiguous word, form or construction, " +
                "an uncertain reading, a disputed sense), give your preferred Greek rendering and put the plausible alternative " +
                "Greek renderings in square brackets right after it, like this: \"διέθετο [ἢ ἔκοψεν] διαθήκην\". Only real " +
                "alternatives, not mere synonyms; most sentences need none."

        fun system(language: String) = """
            You are an expert philologist and translator of the languages of the ancient Near East: Biblical Hebrew and
            Aramaic, Syriac, rabbinic Hebrew, Sumerian, Akkadian, Elamite, Hittite, Ugaritic, Egyptian and Coptic, and
            the ancient Greek and Latin versions of these texts. You also write excellent first-century Koine Greek.
            Cuneiform texts are given in standard Assyriological transliteration: {d} and other braces mark determinatives,
            [...] marks broken text, # damaged signs, ? uncertain readings, and line refs like "obv. ii 3" give the
            surface, column and line. The current text is in $language.
            Answer accurately and concisely. Use plain text only: no Markdown, asterisks, bullets or headings.
            If the text looks cut off, corrupt, or is not in the language expected, say so briefly and do what you can.
        """.trimIndent().replace("\n", " ")
    }
}
