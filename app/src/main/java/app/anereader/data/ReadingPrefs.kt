package app.anereader.data

import android.content.Context

/** Reading position, last book read, chosen versions and display settings. Keyed by work key and refs. */
class ReadingPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)

    var fontSize: Float
        get() = prefs.getFloat("font_size", 20f)
        set(v) = prefs.edit().putFloat("font_size", v.coerceIn(12f, 40f)).apply()

    var installedVersion: Long
        get() = prefs.getLong("installed_version", 0L)
        set(v) = prefs.edit().putLong("installed_version", v).apply()

    var lexiconVersion: Long
        get() = prefs.getLong("lexicon_version", 0L)
        set(v) = prefs.edit().putLong("lexicon_version", v).apply()

    /** GitHub token, only needed while the library's repository is private. */
    var githubToken: String
        get() = prefs.getString("github_token", "") ?: ""
        set(v) = prefs.edit().putString("github_token", v.trim()).apply()

    data class LastRead(val workKey: String, val bookRef: String?, val label: String)

    fun savePosition(workKey: String, bookRef: String?, ref: String) {
        prefs.edit().putString(posKey(workKey, bookRef), ref).apply()
    }

    fun position(workKey: String, bookRef: String?): String? = prefs.getString(posKey(workKey, bookRef), null)

    fun saveLastRead(workKey: String, bookRef: String?, label: String) {
        prefs.edit()
            .putString("last_work", workKey)
            .putString("last_book", bookRef ?: "")
            .putString("last_label", label)
            .apply()
    }

    fun lastRead(): LastRead? {
        val key = prefs.getString("last_work", null) ?: return null
        val ref = prefs.getString("last_book", "")?.takeIf { it.isNotEmpty() }
        return LastRead(key, ref, prefs.getString("last_label", "") ?: "")
    }

    /**
     * Which versions to show: the main one and the parallel ones, by version key.
     * Saved per collection (e.g. all Bible books share a choice), so a choice made in
     * Genesis carries over to Exodus.
     */
    data class Layers(val primary: String, val parallel: List<String>, val showMine: Boolean)

    fun layers(scope: String): Layers? {
        val v = prefs.getString("layers|$scope", null) ?: return null
        val parts = v.split("|")
        if (parts.size < 3) return null
        return Layers(parts[0], parts[1].split(",").filter { it.isNotEmpty() }, parts[2] == "1")
    }

    fun saveLayers(scope: String, l: Layers) {
        prefs.edit().putString("layers|$scope", "${l.primary}|${l.parallel.joinToString(",")}|${if (l.showMine) 1 else 0}").apply()
    }

    private fun posKey(workKey: String, bookRef: String?) = "pos|$workKey|${bookRef ?: ""}"
}
