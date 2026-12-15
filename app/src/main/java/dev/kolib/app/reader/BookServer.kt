package dev.kolib.app.reader

import android.content.res.AssetManager
import android.webkit.WebResourceResponse
import dev.kolib.app.epub.BookFiles
import dev.kolib.app.epub.EpubFile
import dev.kolib.app.epub.HtmlEntities
import dev.kolib.app.epub.XDocument
import dev.kolib.app.epub.Xml
import dev.kolib.app.epub.XmlCheck
import dev.kolib.app.epub.XmlException
import java.io.ByteArrayInputStream
import java.net.URLDecoder

/**
 * Hands a book's files to a WebView, from a made-up web address that never reaches the network.
 * Chapters get the reader's (or editor's) style sheet and script added; nothing else is changed.
 */
class BookServer(private val assets: AssetManager, @Volatile var files: BookFiles) {

    /** What's added to every chapter's head. */
    @Volatile
    var inject: String = READER_HEAD

    /** Changes a chapter's text before it's served (the reader puts a chapter's opening page in front of it); null leaves it. */
    @Volatile
    var transform: ((path: String, text: String) -> String?)? = null

    /** Changes a picture before it's served (the reader turns one printed on its side); null leaves it. */
    @Volatile
    var picture: ((path: String, bytes: ByteArray) -> ByteArray?)? = null

    /** Scripts only from the app: a book's own scripts don't run. */
    var scriptPolicy: String = "script-src $APP; object-src 'none'"

    fun urlFor(path: String, fragment: String? = null): String =
        BOOK + path.split('/').joinToString("/") { encode(it) } + (fragment?.let { "#" + encode(it) } ?: "")

    fun respond(url: String): WebResourceResponse? {
        val clean = url.substringBefore('#').substringBefore('?')
        return try {
            when {
                clean.startsWith(BOOK) -> book(decode(clean.removePrefix(BOOK)))
                clean.startsWith(APP) -> asset(clean.removePrefix(APP))
                // Nothing in a book goes to the internet from here.
                else -> notFound()
            }
        } catch (e: Exception) {
            // The book may have been closed while a page was still asking for it.
            notFound()
        }
    }

    private fun book(path: String): WebResourceResponse {
        val bytes = files.bytes(path) ?: return notFound()
        val type = mediaType(path)
        if (type == "application/xhtml+xml" || type == "text/html") {
            val decoded = EpubFile.decodeText(bytes)
            val source = transform?.let { t -> runCatching { t(path, decoded) }.getOrNull() } ?: decoded
            val (mime, text) = prepare(source, inject)
            return WebResourceResponse(mime, "utf-8", 200, "OK", headers(mime) + ("Content-Security-Policy" to scriptPolicy), text.toByteArray(Charsets.UTF_8).inputStream())
        }
        if (type.startsWith("image/")) picture?.let { p -> runCatching { p(path, bytes) }.getOrNull() }?.let { turned ->
            val turnedType = PictureTurns.mediaType(turned) ?: type
            return WebResourceResponse(turnedType, null, 200, "OK", headers(turnedType), ByteArrayInputStream(turned))
        }
        return WebResourceResponse(type, null, 200, "OK", headers(type), ByteArrayInputStream(bytes))
    }

    private fun asset(path: String): WebResourceResponse = try {
        val fonts = UserFonts.shared
        val bytes = when {
            // The user's own fonts: their list (as a style sheet the reader's own asks for) and their files.
            path == "reader/userfonts.css" -> (fonts?.css(APP + USER_FONT) ?: "").toByteArray(Charsets.UTF_8)
            path.startsWith(USER_FONT) -> fonts?.bytes(decode(path.removePrefix(USER_FONT))) ?: return notFound()
            else -> assets.open(path).use { it.readBytes() }
        }
        val type = mediaType(path)
        WebResourceResponse(type, if (type.startsWith("text/") || type.endsWith("javascript")) "utf-8" else null, 200, "OK", headers(type), ByteArrayInputStream(bytes))
    } catch (e: Exception) {
        notFound()
    }

    private fun headers(type: String) = mapOf("Cache-Control" to "no-store", "Content-Type" to type)

    private fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    companion object {
        const val ORIGIN = "https://kolib.invalid"
        const val BOOK = "$ORIGIN/book/"
        const val APP = "$ORIGIN/app/"
        private const val USER_FONT = "userfont/"
        const val XHTML_NS = "http://www.w3.org/1999/xhtml"

        const val READER_HEAD =
            "<meta name=\"viewport\" content=\"width=device-width, height=device-height, initial-scale=1, maximum-scale=1, user-scalable=no\"/>" +
                "<link rel=\"stylesheet\" type=\"text/css\" href=\"${APP}reader/reader.css\"/>" +
                "<script type=\"text/javascript\" src=\"${APP}reader/reader.js\"></script>"

        fun encode(s: String): String = buildString {
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xFF
                if ((c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code) || c.toChar() in "-._~!$&'()*+,;=:@") {
                    append(c.toChar())
                } else append('%').append("%02X".format(c))
            }
        }

        fun decode(s: String): String = try {
            URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            s
        }

        /** The book path a reader address points at, with its fragment. */
        fun pathOf(url: String): Pair<String, String?>? {
            if (!url.startsWith(BOOK)) return null
            val path = decode(url.removePrefix(BOOK).substringBefore('#').substringBefore('?'))
            val fragment = url.substringAfter('#', "").takeIf { it.isNotEmpty() }?.let { decode(it) }
            return path to fragment
        }

        fun mediaType(path: String): String = when (path.substringAfterLast('.').lowercase()) {
            "js" -> "application/javascript"
            "woff2" -> "font/woff2"
            "woff" -> "font/woff"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "ncx" -> "application/x-dtbncx+xml"
            "xml", "opf" -> "application/xml"
            "svg" -> "image/svg+xml"
            "mp3" -> "audio/mpeg"
            "mp4", "m4v" -> "video/mp4"
            else -> EpubFile.mediaTypeFor(path)
        }

        /**
         * A chapter ready for a WebView: well-formed XHTML is served as XHTML (as e-readers do), with
         * HTML's named characters written as numbers so the XML reader knows them; anything else is
         * served as HTML in standards mode. [inject] goes at the end of the head.
         */
        fun prepare(source: String, inject: String): Pair<String, String> {
            // Only XHTML proper: elements outside the XHTML namespace aren't HTML to an XML reader.
            val doc = if (XmlCheck.check(source, htmlEntities = true) == null) runCatching { Xml.parse(source) }.getOrNull() else null
            if (doc != null && runCatching { doc.root.namespaceUri() == XHTML_NS }.getOrDefault(false)) {
                // Read once: [inject] goes in where that reading found the head, and the named characters around it
                // become numbers.
                return "application/xhtml+xml" to injectHead(source, doc, inject, HtmlEntities::toNumeric)
            }
            // Without a doctype a browser lays the page out in "quirks mode".
            var text = source.replaceFirst(XML_DECLARATION, "").replaceFirst(DOCTYPE, "")
            text = "<!DOCTYPE html>\n$text"
            return "text/html" to injectHead(text, inject)
        }

        private val XML_DECLARATION = Regex("^\\uFEFF?\\s*<\\?xml[^>]*\\?>\\s*")
        private val DOCTYPE = Regex("^\\s*<!DOCTYPE[^>\\[]*(\\[[^\\]]*\\])?\\s*>\\s*", RegexOption.IGNORE_CASE)

        fun injectHead(text: String, inject: String): String {
            val doc = try {
                Xml.parse(text)
            } catch (e: XmlException) {
                null
            }
            return injectHead(text, doc, inject) { it }
        }

        /** [text], read as [doc], with [inject] at the end of its head; the rest of it as [convert] makes it. */
        private fun injectHead(text: String, doc: XDocument?, inject: String, convert: (String) -> String): String {
            val head = doc?.root?.descendants()?.firstOrNull { it.localName.equals("head", true) }
            return when {
                head != null && !head.selfClosing -> convert(text.substring(0, head.endTagStart)) + inject + convert(text.substring(head.endTagStart))
                head != null -> convert(text.substring(0, head.start)) + "<head>" + inject + "</head>" + convert(text.substring(head.end))
                doc != null && doc.root.localName.equals("html", true) ->
                    convert(text.substring(0, doc.root.startTagEnd)) + "<head>" + inject + "</head>" + convert(text.substring(doc.root.startTagEnd))
                else -> inject + convert(text)
            }
        }
    }
}
