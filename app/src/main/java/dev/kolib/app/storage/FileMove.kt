package dev.kolib.app.storage

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Moving KoLib's files ([parts] of [from]: the library, the AI models and so on) to [to], another place for them.
 *
 * It's done in steps, so that nothing is lost if it's cut short. They're copied first ([copy]) into a folder beside
 * where they're going, which is marked as whole once every file is there; while that's going on, nothing of KoLib's
 * is changed. Then ([settle]) the copies are put in place, and once KoLib is using them, the old ones are cleared
 * away ([clearOld]).
 */
class FileMove(private val from: File, private val to: File, private val parts: List<String> = FilePlaces.PARTS) {

    /** How much there is to move, and how many files. */
    class Size(val bytes: Long, val files: Int)

    fun size(): Size {
        var bytes = 0L
        var files = 0
        parts.forEach { p -> File(from, p).walkTopDown().filter { it.isFile }.forEach { bytes += it.length(); files++ } }
        return Size(bytes, files)
    }

    /** Whether there are files where they're going already (of KoLib's, from before), which a move won't go over. */
    fun filesThere(): Boolean = parts.any { p -> File(to, p).walkTopDown().any { it.isFile } }

    /**
     * Copies the files to a folder beside where they're going: [progress] is told how much is done of how much, and
     * [active] is asked as it goes (false: it stops, with a [CancellationException], and what was copied is cleared
     * away). When it's done, the copies are marked as whole, for [settle] to put in place.
     */
    fun copy(progress: (Long, Long) -> Unit = { _, _ -> }, active: () -> Boolean = { true }) {
        val staging = File(to, STAGING)
        staging.deleteRecursively()
        if (!staging.mkdirs() && !staging.isDirectory) throw IOException("Couldn't make a folder in $to")
        val total = size().bytes
        var done = 0L
        val buffer = ByteArray(BUFFER)
        try {
            for (p in parts) {
                val top = File(from, p)
                if (!top.exists()) continue
                top.walkTopDown().forEach { f ->
                    if (!active()) throw CancellationException("Stopped")
                    val target = File(staging, f.relativeTo(from).path)
                    if (f.isDirectory) {
                        if (!target.mkdirs() && !target.isDirectory) throw IOException("Couldn't make ${target.name}")
                        return@forEach
                    }
                    target.parentFile?.mkdirs()
                    FileInputStream(f).use { input ->
                        FileOutputStream(target).use { out ->
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                done += n
                                progress(done, total)
                                if (!active()) throw CancellationException("Stopped")
                            }
                            out.fd.sync()
                        }
                    }
                    if (target.length() != f.length()) throw IOException("${f.name} wasn't copied whole")
                    target.setLastModified(f.lastModified())
                }
            }
            File(staging, READY).writeText("ready")
        } catch (e: Throwable) {
            staging.deleteRecursively()
            throw e
        }
    }

    /** Clears away the files where they were, once KoLib is using the copies. */
    fun clearOld() = clear(from, parts)

    companion object {
        /** The folder the files are copied into, beside where they're going. */
        const val STAGING = ".kolib-moving"
        private const val READY = "ready"
        private const val BUFFER = 1 shl 20

        /** Whether copies are waiting in [to], whole, to be put in place. */
        fun waiting(to: File): Boolean = File(File(to, STAGING), READY).isFile

        /**
         * Puts whole copies waiting in [to] in place of anything there of the same name, all at once; a part cut short
         * by KoLib being stopped is carried on with the next time. Returns whether there were any.
         */
        fun settle(to: File): Boolean {
            val staging = File(to, STAGING)
            if (!staging.isDirectory) return false
            if (!File(staging, READY).isFile) {
                // Copying was cut short: nothing of it is used.
                staging.deleteRecursively()
                return false
            }
            staging.listFiles()?.filter { it.isDirectory }?.forEach { part ->
                val live = File(to, part.name)
                if (live.exists()) live.deleteRecursively()
                if (!part.renameTo(live)) throw IOException("Couldn't put ${part.name} in place")
            }
            staging.deleteRecursively()
            return true
        }

        /** Clears away [parts] of [root], and anything left of a move into it; the folder too, if nothing else is in it. */
        fun clear(root: File, parts: List<String> = FilePlaces.PARTS) {
            parts.forEach { File(root, it).deleteRecursively() }
            File(root, STAGING).deleteRecursively()
            if (root.name == FilePlaces.FOLDER_NAME) {
                File(root, FilePlaces.NO_MEDIA).delete()
                root.delete()
            }
        }
    }
}
