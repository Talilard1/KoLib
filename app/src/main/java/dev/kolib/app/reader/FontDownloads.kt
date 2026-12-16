package dev.kolib.app.reader

import dev.kolib.app.ai.AiDownload
import dev.kolib.app.ai.DownloadSpeed
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** Fetching a font's files from the web. (Tests put their own in.) */
interface FontHttp {
    /** How big the file at [url] is, in bytes; 0 if that isn't said. */
    fun size(url: String): Long

    /** The file at [url]; [onRead] is told of each piece as it comes in. */
    fun bytes(url: String, onRead: (Int) -> Unit = {}): ByteArray

    companion object {
        val Default = object : FontHttp {
            private fun open(url: String, method: String = "GET") = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "KoLib")
            }

            override fun size(url: String): Long {
                val c = open(url, "HEAD")
                try {
                    return if (c.responseCode == 200) c.contentLengthLong.coerceAtLeast(0) else 0
                } finally {
                    c.disconnect()
                }
            }

            override fun bytes(url: String, onRead: (Int) -> Unit): ByteArray {
                val c = open(url)
                try {
                    if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                    val out = ByteArrayOutputStream()
                    c.inputStream.use { input ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            if (out.size() > 60 * 1024 * 1024) throw IOException("Too big for a font")
                            onRead(n)
                        }
                    }
                    return out.toByteArray()
                } finally {
                    c.disconnect()
                }
            }
        }
    }
}

/** A font with no files to download. */
private class NothingToDownload : IOException(tr("There's nothing of this font to download."))

/**
 * Downloading fonts found online into the reader's own fonts, with how far each has got, its speed and the time it
 * has left (as models' downloads show them), and a look at each before it's downloaded.
 */
class FontDownloads(
    private val fonts: UserFonts,
    private val scope: CoroutineScope,
    private val previews: File,
    private val http: FontHttp = FontHttp.Default,
    private val details: (FoundFont) -> FontDetails = FontSearch::details,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _downloads = MutableStateFlow<Map<String, AiDownload>>(emptyMap())

    /** The fonts being downloaded (or that couldn't be), by their id. */
    val downloads: StateFlow<Map<String, AiDownload>> = _downloads.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val known = ConcurrentHashMap<String, FontDetails>()

    private fun detailsOf(font: FoundFont): FontDetails = known[font.id] ?: details(font).also { known[font.id] = it }

    private fun set(id: String, d: AiDownload?) = _downloads.update { if (d == null) it - id else it + (id to d) }

    /** Downloads [font]'s regular, bold and italic files, for all its letters, and adds them to the reader's fonts. */
    fun download(font: FoundFont) {
        if (jobs[font.id]?.isActive == true) return
        set(font.id, AiDownload(0, 0, checking = true))
        jobs[font.id] = scope.launch(Dispatchers.IO) {
            val job = coroutineContext.job
            try {
                val d = detailsOf(font)
                val files = d.toDownload()
                if (files.isEmpty()) throw NothingToDownload()
                val total = files.sumOf { runCatching { http.size(it.url) }.getOrDefault(0L) }
                val speed = DownloadSpeed()
                var done = 0L
                var shown = 0L
                set(font.id, AiDownload(0, total))
                val got = files.map { f ->
                    f to http.bytes(f.url) { n ->
                        if (!job.isActive) throw CancellationException()
                        done += n
                        val now = clock()
                        val s = speed.add(now, done)
                        if (now - shown >= 150) {
                            shown = now
                            set(font.id, AiDownload(done, maxOf(total, done), speed = s))
                        }
                    }
                }
                if (!job.isActive) throw CancellationException()
                fonts.addDownloaded(d.font.family, got.map { (f, bytes) -> UserFonts.Face("", f.weight, f.italic, f.range) to bytes })
                AppLog.i("Fonts", "Downloaded ${d.font.family}: ${got.size} file(s), ${got.sumOf { it.second.size }} bytes.")
                set(font.id, null)
            } catch (e: CancellationException) {
                set(font.id, null)
            } catch (e: Exception) {
                AppLog.w("Fonts", "Couldn't download ${font.family}: ${e.message}")
                set(font.id, AiDownload(0, 0, error = (e as? NothingToDownload)?.message ?: tr("Couldn't download it. Check the internet connection.")))
            } finally {
                jobs.remove(font.id)
            }
        }
    }

    /** Stops downloading [font]; nothing of it is kept. */
    fun stop(font: FoundFont) {
        jobs.remove(font.id)?.cancel()
        set(font.id, null)
    }

    /**
     * A file of [font] to show it with before it's downloaded (its regular Latin letters), kept for a while; null if
     * it can't be had, or Android can't show it.
     */
    fun preview(font: FoundFont): File? {
        val file = File(previews, font.id + ".ttf")
        if (file.isFile && file.length() > 0) return file
        val f = detailsOf(font).preview()?.takeIf { it.kind == "ttf" } ?: return null
        val bytes = http.bytes(f.url)
        if (UserFonts.kindOf(bytes) != "ttf") return null
        previews.mkdirs()
        val temp = File(previews, font.id + ".part")
        temp.writeBytes(bytes)
        return if (temp.renameTo(file)) file else null
    }
}
