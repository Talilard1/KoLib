package dev.kolib.app.reader

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A font found on Fontsource: its [id] there, its name, its kind ("serif", "sans-serif"...), and what it comes in. */
data class FoundFont(
    val id: String,
    val family: String,
    val category: String,
    val subsets: List<String>,
    val weights: List<Int>,
    val styles: List<String>,
) {
    val hasItalic: Boolean get() = "italic" in styles
    val hasBold: Boolean get() = weights.any { it >= 600 }
}

/** One file of a font to download: the letters it has ([subset], and [range] for the page), its weight and slant. */
data class FontFile(val url: String, val weight: Int, val italic: Boolean, val subset: String, val range: String?) {
    /** What the file is: "ttf", "woff2" or "woff". */
    val kind: String get() = url.substringAfterLast('.').substringBefore('?').lowercase()
}

/** A font's files, as Fontsource lists them: by weight, then style, then subset. */
class FontDetails(val font: FoundFont, val files: List<FontFile>, val defaultSubset: String) {

    /** The files to download to read in: its regular, bold, italic and bold italic (as it has them), for its letters. */
    fun toDownload(): List<FontFile> {
        val weights = files.map { it.weight }.distinct()
        if (weights.isEmpty()) return emptyList()
        val regular = weights.minBy { kotlin.math.abs(it - 400) * 2 + (if (it < 400) 1 else 0) }
        val bold = weights.filter { it >= 600 && it > regular }.minByOrNull { kotlin.math.abs(it - 700) }
        val subsets = subsetsToTake()
        return files.filter { f ->
            (f.weight == regular || f.weight == bold) && f.subset in subsets
        }.sortedWith(compareBy({ it.weight }, { it.italic }, { it.subset }))
    }

    /**
     * The letters to take: every named set it has (Latin, Cyrillic, Greek...). A font for Chinese, Japanese or Korean
     * comes in numbered pieces instead, all of them needed.
     */
    private fun subsetsToTake(): Set<String> {
        val all = files.map { it.subset }.toSet()
        val named = all.filterNot { it.startsWith("[") }.toSet()
        return named.ifEmpty { all }
    }

    /** The one file to show the font with before it's downloaded: its regular Latin (or first) letters, as TrueType if it can be. */
    fun preview(): FontFile? {
        val regular = toDownload().filter { !it.italic }.minByOrNull { kotlin.math.abs(it.weight - 400) } ?: return null
        val ofThat = files.filter { it.weight == regular.weight && !it.italic }
        return ofThat.firstOrNull { it.subset == "latin" } ?: ofThat.firstOrNull { it.subset == defaultSubset } ?: ofThat.firstOrNull()
    }
}

/**
 * Finding fonts to read in on Fontsource (fontsource.org), a collection of open-source fonts: free to use, and made
 * to be shared, so any of them can be downloaded here. Its whole list comes at once; it's searched here.
 */
object FontSearch {
    private const val API = "https://api.fontsource.org/v1/fonts"

    /** Reads a web address's text. (Tests put their own in.) */
    @Volatile
    var fetcher: (String) -> String = ::get

    /** Fonts made for reading long passages, to start with. */
    val forReading = listOf(
        "literata", "merriweather", "lora", "source-serif-4", "eb-garamond", "crimson-pro", "libre-baskerville",
        "noto-serif", "pt-serif", "alegreya", "spectral", "gentium-book-plus", "atkinson-hyperlegible", "lexend",
        "open-sans", "noto-sans", "inter", "andika",
    )

    @Volatile
    private var list: List<FoundFont>? = null

    /** Every font Fontsource has (fetched once). */
    fun all(): List<FoundFont> = list ?: parseList(fetcher(API)).also { list = it }

    /** The font's files. */
    fun details(font: FoundFont): FontDetails = parseDetails(font, fetcher("$API/${font.id}"))

    /**
     * The fonts whose names have [query]'s words, of [category] ("serif"...; null for any), the closest first. With no
     * words, the ones made for reading (of that kind), then the rest.
     */
    fun matching(all: List<FoundFont>, query: String, category: String?): List<FoundFont> {
        val ofKind = if (category == null) all else all.filter { it.category == category }
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) {
            val first = forReading.withIndex().associate { (i, id) -> id to i }
            return ofKind.sortedWith(compareBy({ first[it.id] ?: Int.MAX_VALUE }, { it.family.lowercase() }))
        }
        val whole = query.trim().lowercase()
        return ofKind.filter { f -> val name = f.family.lowercase(); words.all { it in name } }
            .sortedWith(compareBy({ !it.family.lowercase().startsWith(whole) }, { it.family.length }, { it.family.lowercase() }))
    }

    fun parseList(json: String): List<FoundFont> {
        val a = JSONArray(json)
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(::parseFont) }
    }

    private fun parseFont(o: JSONObject): FoundFont? {
        val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
        val family = o.optString("family").takeIf { it.isNotEmpty() } ?: return null
        return FoundFont(
            id = id,
            family = family,
            category = o.optString("category"),
            subsets = o.optJSONArray("subsets").strings(),
            weights = o.optJSONArray("weights")?.let { w -> (0 until w.length()).map { w.optInt(it) }.filter { it > 0 } } ?: emptyList(),
            styles = o.optJSONArray("styles").strings(),
        )
    }

    fun parseDetails(font: FoundFont, json: String): FontDetails {
        val o = JSONObject(json)
        val ranges = o.optJSONObject("unicodeRange")
        val variants = o.optJSONObject("variants") ?: JSONObject()
        val files = mutableListOf<FontFile>()
        for (w in variants.keys()) {
            val weight = w.toIntOrNull() ?: continue
            val styles = variants.optJSONObject(w) ?: continue
            for (style in styles.keys()) {
                val subsets = styles.optJSONObject(style) ?: continue
                for (subset in subsets.keys()) {
                    val urls = subsets.optJSONObject(subset)?.optJSONObject("url") ?: continue
                    // TrueType where it's there: Android can show it as well as the reader, and read its name.
                    val url = listOf("ttf", "woff2", "woff").firstNotNullOfOrNull { k -> urls.optString(k).takeIf { it.startsWith("https://") } } ?: continue
                    files += FontFile(url, weight, style == "italic", subset, ranges?.optString(subset)?.takeIf { it.isNotBlank() })
                }
            }
        }
        val updated = parseFont(o)?.let { it.copy(family = font.family) } ?: font
        return FontDetails(updated, files, o.optString("defSubset").ifEmpty { "latin" })
    }

    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotEmpty() }

    private fun get(url: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "KoLib")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
