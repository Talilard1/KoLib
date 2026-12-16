package dev.kolib.app.ai

import dev.kolib.app.dict.Dictionaries
import dev.kolib.app.log.AppLog
import org.json.JSONObject
import java.io.File

/**
 * The Lore answers kept for a book, so a name looked up again shows at once. Each is kept with how far through the
 * book the reader was when it was written, and how many times the name had come up by then. So one written further on
 * (which could give away what's ahead) is never shown earlier on, and the card can say when the name has come up
 * since. Each is kept in the language it was written in, and shown only while the AI answers in that language: in
 * another, the name's asked about again. Answers kept before that are taken to be in [olderIn]. Kept in [file], beside
 * the book's notes; only while the book's open where there's no file.
 */
class LoreMemory(private val file: File?, olderIn: String = "en") {
    private val older = Dictionaries.code(olderIn)

    /**
     * An answer about a name, as the model wrote it, with the [times] it had come up and how far ([progress]) the reader
     * was; the [sentence] it was found in, which what it means "here" was about; and the [language] it's in (blank for
     * the one older answers are in).
     */
    data class Kept(
        val answer: String, val times: Int, val progress: Float, val sentence: String = "",
        val written: Long = System.currentTimeMillis(), val language: String = "",
    )

    private val kept = LinkedHashMap<String, Kept>()
    private var loaded = false

    /** What's kept for [term] in [language] (blank: the one older answers are in), if anything. */
    @Synchronized
    fun get(term: String, language: String = ""): Kept? {
        load()
        return kept[key(term, code(language))]
    }

    /**
     * What's kept for [term] that the reader can be shown now they're [progress] of the way through the book (and, where
     * it's known, have seen it come up [times] times): nothing written further on, and only in [language].
     */
    @Synchronized
    fun usable(term: String, progress: Float, times: Int? = null, language: String = ""): Kept? =
        get(term, language)?.takeIf { it.progress <= progress + AHEAD && (times == null || it.times <= times) }

    @Synchronized
    fun put(term: String, answer: Kept) {
        if (term.isBlank() || answer.answer.isBlank()) return
        load()
        val language = code(answer.language)
        val key = key(term, language)
        kept.remove(key)
        kept[key] = answer.copy(language = language)
        // The oldest go first, past a few hundred.
        while (kept.size > MOST) kept.remove(kept.keys.first())
        save()
    }

    private fun code(language: String) = if (language.isBlank()) older else Dictionaries.code(language)

    private fun key(term: String, language: String) = language + SEP + Lore.term(term).lowercase()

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
                // Kept before answers had a language: in the one they're taken to be in.
                val language = code(o.optString("language"))
                if (answer.isNotBlank()) {
                    kept[language + SEP + name.substringAfter(SEP)] =
                        Kept(answer, o.optInt("times"), o.optDouble("progress", 0.0).toFloat(), o.optString("sentence"), o.optLong("written"), language)
                }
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
                    JSONObject().put("answer", k.answer).put("times", k.times).put("progress", k.progress.toDouble()).put("sentence", k.sentence).put("written", k.written)
                        .put("language", k.language),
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
        /** Between the language and the name, in what an answer's kept under. */
        const val SEP = '\u001F'
    }
}
