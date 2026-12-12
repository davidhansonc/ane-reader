package app.anereader.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A result brought into a chat from Translate / Parse / Define / Explain or the Reference screen. */
data class ChatSeed(
    val label: String,     // "Explain", "Reference lookup", ...
    val text: String,      // the selection or the word looked up
    val context: String,   // the passages around it
    val ref: String,       // where it is, e.g. "Genesis · Chapter 1"
    val result: String,    // what the tool answered
    val language: String = "",
)

data class ChatTurn(
    val role: String,                  // user | assistant
    val text: String,
    val seed: ChatSeed? = null,
    val steps: List<String> = emptyList(),
    val error: String? = null,
)

data class Chat(val id: String, val title: String, val time: Long, val turns: List<ChatTurn>)

/** Where the reader is, for the chat's system prompt. */
data class ReadingSpot(val workKey: String, val workTitle: String, val bookRef: String?, val bookLabel: String, val ref: String?)

/**
 * The AI chats, kept in chats.json (newest first, at most 50 chats of 60 turns), and the
 * conversation loop: the model can read the library's texts and look words up in the lexicons.
 */
class ChatStore(
    context: Context,
    private val scope: CoroutineScope,
    private val settings: AiSettings,
    private val tools: ChatTools,
) {
    private val file = File(context.filesDir, "chats.json")

    var chats: List<Chat> by mutableStateOf(emptyList())
        private set
    var currentId: String? by mutableStateOf(null)
    /** Chats waiting for an answer. */
    val busy = mutableStateMapOf<String, String>()   // chat id -> what it is doing
    private val jobs = HashMap<String, Job>()

    val current: Chat? get() = chats.firstOrNull { it.id == currentId }

    init {
        chats = runCatching { read() }.getOrDefault(emptyList())
        currentId = chats.firstOrNull()?.id
    }

    fun newChat() {
        currentId = null      // the chat is made when its first message is sent
    }

    fun select(id: String) {
        currentId = id
    }

    fun delete(id: String) {
        jobs.remove(id)?.cancel()
        busy.remove(id)
        chats = chats.filterNot { it.id == id }
        if (currentId == id) currentId = chats.firstOrNull()?.id
        save()
    }

    /** A new chat that starts from a result: the seed, then the result as the assistant's first turn. */
    fun startSeeded(seed: ChatSeed) {
        val c = Chat(newId(), title(seed.label + ": " + seed.text), System.currentTimeMillis(), listOf(
            ChatTurn("user", "", seed = seed),
            ChatTurn("assistant", seed.result),
        ))
        chats = listOf(c) + chats
        currentId = c.id
        save()
    }

    fun send(text: String, spot: ReadingSpot?) {
        val q = text.trim()
        if (q.isEmpty()) return
        var c = current
        if (c == null) {
            c = Chat(newId(), title(q), System.currentTimeMillis(), emptyList())
            chats = listOf(c) + chats
            currentId = c.id
        }
        if (busy.containsKey(c.id)) return
        val id = c.id
        update(id) { it.copy(turns = it.turns + ChatTurn("user", q)) }
        run(id, spot)
    }

    /** Ask again after an error: drops the failed answer. */
    fun retry(spot: ReadingSpot?) {
        val c = current ?: return
        if (busy.containsKey(c.id)) return
        if (c.turns.lastOrNull()?.error != null) update(c.id) { it.copy(turns = it.turns.dropLast(1)) }
        if (c.turns.lastOrNull { it.error == null }?.role == "user") run(c.id, spot)
    }

    fun stop() {
        val id = currentId ?: return
        jobs.remove(id)?.cancel()
        busy.remove(id)
    }

    private fun run(id: String, spot: ReadingSpot?) {
        busy[id] = "Thinking…"
        jobs[id] = scope.launch {
            val steps = ArrayList<String>()
            try {
                if (!settings.hasKey) throw AiException("The chat needs your Anthropic API key. Add it in Settings.")
                val client = AiClient(settings.apiKey, settings.model)
                val chat = chats.first { it.id == id }
                val msgs = JSONArray()
                chat.turns.filter { it.error == null }.takeLast(24).forEach { t ->
                    val content = t.seed?.let { seedText(it) } ?: t.text.ifBlank { "(no reply)" }
                    msgs.put(JSONObject().put("role", t.role).put("content", content))
                }
                while (msgs.length() > 0 && msgs.getJSONObject(0).optString("role") != "user") msgs.remove(0)
                val system = tools.system(spot, settings.divineName)
                var answer = ""
                for (round in 0 until 12) {
                    val resp = client.chat(system, msgs, tools.definitions())
                    val content = resp.optJSONArray("content") ?: JSONArray()
                    msgs.put(JSONObject().put("role", "assistant").put("content", content))
                    val texts = ArrayList<String>()
                    val uses = ArrayList<JSONObject>()
                    for (i in 0 until content.length()) {
                        val b = content.getJSONObject(i)
                        when (b.optString("type")) {
                            "text" -> texts.add(b.optString("text"))
                            "tool_use" -> uses.add(b)
                        }
                    }
                    answer = texts.joinToString("\n\n").trim()
                    if (uses.isEmpty() || resp.optString("stop_reason") != "tool_use") break
                    val results = JSONArray()
                    for (u in uses) {
                        val input = u.optJSONObject("input") ?: JSONObject()
                        val (step, out) = withContext(Dispatchers.IO) {
                            runCatching { tools.run(u.optString("name"), input) }
                                .getOrElse { "Error in ${u.optString("name")}" to "Error: ${it.message}" }
                        }
                        steps.add(step)
                        busy[id] = step
                        results.put(JSONObject().put("type", "tool_result").put("tool_use_id", u.optString("id")).put("content", out))
                    }
                    msgs.put(JSONObject().put("role", "user").put("content", results))
                }
                update(id) { it.copy(turns = it.turns + ChatTurn("assistant", answer.ifBlank { "(no reply)" }, steps = steps)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                update(id) { it.copy(turns = it.turns + ChatTurn("assistant", "", steps = steps, error = "Stopped.")) }
                throw e
            } catch (e: Exception) {
                update(id) { it.copy(turns = it.turns + ChatTurn("assistant", "", steps = steps, error = e.message ?: e.toString())) }
            } finally {
                busy.remove(id)
                jobs.remove(id)
            }
        }
    }

    private fun update(id: String, f: (Chat) -> Chat) {
        chats = chats.map { c -> if (c.id == id) f(c).let { n -> n.copy(time = System.currentTimeMillis(), turns = n.turns.takeLast(60)) } else c }
            .sortedByDescending { it.time }
            .take(50)
        save()
    }

    private fun save() {
        val snapshot = chats
        scope.launch(Dispatchers.IO) {
            runCatching {
                val tmp = File(file.path + ".tmp")
                tmp.writeText(toJson(snapshot).toString())
                tmp.renameTo(file)
            }
        }
    }

    private fun read(): List<Chat> {
        if (!file.exists()) return emptyList()
        val arr = JSONArray(file.readText())
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val ts = o.optJSONArray("turns") ?: JSONArray()
            Chat(o.getString("id"), o.optString("title"), o.optLong("time"), (0 until ts.length()).map { j ->
                val t = ts.getJSONObject(j)
                val sd = t.optJSONObject("seed")
                ChatTurn(
                    role = t.optString("role"),
                    text = t.optString("text"),
                    seed = sd?.let { ChatSeed(it.optString("label"), it.optString("text"), it.optString("context"),
                        it.optString("ref"), it.optString("result"), it.optString("language")) },
                    steps = t.optJSONArray("steps")?.let { s -> (0 until s.length()).map { s.optString(it) } } ?: emptyList(),
                    error = t.optString("error").ifBlank { null },
                )
            })
        }
    }

    private fun toJson(list: List<Chat>) = JSONArray().apply {
        list.forEach { c ->
            put(JSONObject().put("id", c.id).put("title", c.title).put("time", c.time).put("turns", JSONArray().apply {
                c.turns.forEach { t ->
                    val o = JSONObject().put("role", t.role).put("text", t.text)
                    t.seed?.let { s ->
                        o.put("seed", JSONObject().put("label", s.label).put("text", s.text).put("context", s.context)
                            .put("ref", s.ref).put("result", s.result).put("language", s.language))
                    }
                    if (t.steps.isNotEmpty()) o.put("steps", JSONArray(t.steps))
                    t.error?.let { o.put("error", it) }
                    put(o)
                }
            }))
        }
    }

    companion object {
        private fun newId() = java.lang.Long.toString(System.currentTimeMillis(), 36) + (1000..9999).random()
        private fun title(s: String) = s.replace(Regex("\\s+"), " ").trim().take(60)

        fun seedText(s: ChatSeed) = buildString {
            append("${s.label} of a selection")
            if (s.ref.isNotBlank()) append(" in ${s.ref}")
            if (s.language.isNotBlank()) append(" (${s.language})")
            append(".\n\nSelection: ${s.text}")
            if (s.context.isNotBlank()) append("\n\nContext:\n${s.context}")
            append("\n\nResult:\n${s.result}\n\n(The reader may ask about this next.)")
        }
    }
}
