package dev.kolib.app.ai

import dev.kolib.app.log.AppLog
import org.json.JSONObject
import java.io.File

/**
 * The Lore answers kept for a book, so a name looked up again shows at once. Each is kept with how far through the
 * book the reader was when it was written, and how many times the name had come up by then. So one written further on
 * (which could give away what's ahead) is never shown earlier on, and the card can say when the name has come up
 * since. Kept in [file], beside the book's notes; only while the book's open where there's no file.
 */
class LoreMemory(private val file: File?) {

    /**
     * An answer about a name, as the model wrote it, with the [times] it had come up and how far ([progress]) the reader
     * was; and the [sentence] it was found in, which what it means "here" was about.
     */
    data class Kept(val answer: String, val times: Int, val progress: Float, val sentence: String = "", val written: Long = System.currentTimeMillis())

    private val kept = LinkedHashMap<String, Kept>()
    private var loaded = false

    /** What's kept for [term], if anything. */
    @Synchronized
    fun get(term: String): Kept? {
        load()
        return kept[key(term)]
    }

    /**
     * What's kept for [term] that the reader can be shown now they're [progress] of the way through the book (and, where
     * it's known, have seen it come up [times] times): nothing written further on.
     */
    @Synchronized
    fun usable(term: String, progress: Float, times: Int? = null): Kept? =
        get(term)?.takeIf { it.progress <= progress + AHEAD && (times == null || it.times <= times) }

    @Synchronized
    fun put(term: String, answer: Kept) {
        if (term.isBlank() || answer.answer.isBlank()) return
        load()
        kept.remove(key(term))
        kept[key(term)] = answer
        // The oldest go first, past a few hundred.
        while (kept.size > MOST) kept.remove(kept.keys.first())
        save()
    }

    private fun key(term: String) = Lore.term(term).lowercase()

    private fun load() {
        if (loaded) return
        loaded = true
        val f = file ?: return
        if (!f.isFile) return
        try {
            val all = JSONObject(f.readText()).optJSONObject("names") ?: return
            for (name in all.keys()) {
                val o = all.optJSONObject(name) ?: continue
                val answer = o.optString("answer")
                if (answer.isNotBlank()) kept[name] = Kept(answer, o.optInt("times"), o.optDouble("progress", 0.0).toFloat(), o.optString("sentence"), o.optLong("written"))
            }
        } catch (e: Exception) {
            AppLog.w("Lore", "The book's kept lore couldn't be read", e)
        }
    }

    private fun save() {
        val f = file ?: return
        try {
            f.parentFile?.mkdirs()
            val names = JSONObject()
            kept.forEach { (name, k) ->
                names.put(
                    name,
                    JSONObject().put("answer", k.answer).put("times", k.times).put("progress", k.progress.toDouble()).put("sentence", k.sentence).put("written", k.written),
                )
            }
            val part = File(f.parentFile, f.name + ".part")
            part.writeText(JSONObject().put("names", names).toString())
            if (!part.renameTo(f)) {
                f.delete()
                part.renameTo(f)
            }
        } catch (e: Exception) {
            AppLog.w("Lore", "The book's lore couldn't be kept", e)
        }
    }

    private companion object {
        /** How much further on than the reader an answer can have been written and still be shown: the same page, near enough. */
        const val AHEAD = 0.005f
        const val MOST = 400
    }
}
