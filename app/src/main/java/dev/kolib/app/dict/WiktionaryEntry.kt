package dev.kolib.app.dict

import dev.kolib.app.epub.HtmlText

/**
 * Reads an entry of one of the offline Wiktionary dictionaries (see Dictionaries): a piece of HTML for one kind of word
 * ("Noun"), with its meanings. Each Wiktionary lays its entries out its own way: most list the meanings, others (the
 * German one) number them under a heading, or (the Spanish one) one after another under their numbers.
 */
object WiktionaryEntry {

    /** An entry as read: its meanings, and the word it's only a form of, if that's all it is ("brooded" → "brood"). */
    class Read(
        val entry: DictEntry,
        /** The word it's a form of, when every meaning only says that it is one ("plural of house"). */
        val formOf: String?,
        /** The words linked to before its meanings: its own forms, as the entry for a word lists them ("brooded"). */
        val forms: Set<String>,
    )

    private const val MOST_SENSES = 4
    private const val LONGEST_SENSE = 400

    /** Headings that aren't the kind of word, though they come first. */
    private val notAKind = listOf("Морфологические", "Тип и синтаксические", "釋義", "释义", "Bedeutungen")

    fun read(html: String): Read? {
        val root = parse(html)
        val senseNodes = senses(root)
        val senses = ArrayList<String>()
        var forms = 0
        var formOf: String? = null
        for (n in senseNodes) {
            val text = clean(textOf(n, skipLists = true)).replace(Regex("^\\[[0-9a-z ,.–-]{1,12}]\\s*"), "")
            if (text.isEmpty()) continue
            val link = formLink(n)
            if (link != null) {
                forms++
                if (formOf == null) formOf = link
            }
            if (senses.size < MOST_SENSES) senses += if (text.length > LONGEST_SENSE) text.take(LONGEST_SENSE).trimEnd() + "…" else text
        }
        if (senses.isEmpty()) return null
        val first = senseNodes.firstOrNull()
        return Read(
            DictEntry(kind(root), senses),
            formOf = formOf?.takeIf { forms == senseNodes.count { clean(textOf(it, skipLists = true)).isNotEmpty() } },
            forms = linksBefore(root, first),
        )
    }

    // ---- what it says ---------------------------------------------------------------------------------------------

    /** The kind of word: its first heading, or for the Russian Wiktionary, the first word of what it says of it. */
    private fun kind(root: El): String {
        val heading = root.find { it.tag == "h4" } ?: return ""
        val text = clean(textOf(heading)).trimEnd(':', ' ').replace(Regex("\\s*[0-9]+$"), "")
        if (notAKind.none { text.startsWith(it) }) return text
        // "Существительное, неодушевлённое, мужской род…": the first of what's said, when it's a word or three.
        val section = heading.parent ?: return ""
        for (p in section.children.filterIsInstance<El>().filter { it.tag == "p" }) {
            val said = clean(textOf(p))
            val first = said.split(',', '.', ';').first().trim()
            if (first.isNotEmpty() && first.length <= 40 && ':' !in first && first.count { it == ' ' } < 3 && first[0].isUpperCase()) return first
        }
        return ""
    }

    /** Where its meanings are, each one. */
    private fun senses(root: El): List<El> {
        // German: under the heading "Bedeutungen", one to a line ("[1] …").
        root.find { it.tag == "h4" && clean(textOf(it)).startsWith("Bedeutungen") }?.let { h ->
            val after = h.parent?.children?.dropWhile { it !== h }.orEmpty()
            val dd = after.filterIsInstance<El>().filter { it.tag == "dl" }.flatMap { dl -> dl.children.filterIsInstance<El>().filter { it.tag == "dd" } }
            if (dd.isNotEmpty()) return dd
        }
        // Most: listed.
        root.find { it.tag == "ol" && !it.inside("table") }?.let { ol ->
            return ol.children.filterIsInstance<El>().filter { it.tag == "li" }
        }
        // Spanish: each under its number.
        val out = ArrayList<El>()
        root.walk { e ->
            if (e.tag == "dl" && !e.inside("table")) {
                var numbered = false
                for (c in e.children.filterIsInstance<El>()) {
                    if (c.tag == "dt") numbered = clean(textOf(c)).firstOrNull()?.isDigit() == true
                    else if (c.tag == "dd" && numbered) out += c
                }
            }
        }
        return out
    }

    /** The word a meaning says the entry is a form of ("simple past of brood"), as the English Wiktionary marks it. */
    private fun formLink(sense: El): String? {
        val form = sense.find { it.has("form-of-definition") && !it.has("form-of-definition-link") } ?: return null
        val link = form.find { it.tag == "a" && it.href() != null } ?: return null
        return link.href()
    }

    /** The words linked to before the meanings ([first]): in the line that starts the entry, its forms. */
    private fun linksBefore(root: El, first: El?): Set<String> {
        val out = HashSet<String>()
        var done = false
        fun go(e: El) {
            for (c in e.children) {
                if (done) return
                if (c !is El) continue
                if (first != null && (c === first || first.inside(c))) {
                    if (c === first) {
                        done = true
                        return
                    }
                    if (c.tag == "ol" || c.tag == "dl") {
                        done = true
                        return
                    }
                    go(c)
                    continue
                }
                if (c.tag == "a") c.href()?.let { out += it }
                go(c)
            }
        }
        go(root)
        return out
    }

    private fun clean(text: String): String = text.replace(Regex("\\s+"), " ")
        .replace(Regex(" ([,.;:!?)」』）。、])"), "$1").replace("( ", "(").trim()

    /** The text in [e], as it reads: without its lists of examples and other meanings under it, when [skipLists]. */
    private fun textOf(e: El, skipLists: Boolean = false): String {
        val sb = StringBuilder()
        fun go(n: Node) {
            when (n) {
                is Text -> sb.append(n.text)
                is El -> {
                    if (n.tag == "br") sb.append(' ')
                    if (n !== e && skipLists && n.tag in lists) return
                    if (n.has("example-fullblock") || n.has("h-usage-example")) return
                    for (c in n.children) go(c)
                    if (n.tag in blocks) sb.append(' ')
                }
            }
        }
        go(e)
        return sb.toString()
    }

    private val lists = setOf("ul", "ol", "dl", "table")
    private val blocks = setOf("p", "div", "li", "dd", "dt", "h4", "tr", "td", "th")

    // ---- reading HTML ---------------------------------------------------------------------------------------------

    private sealed interface Node
    private class Text(val text: String) : Node
    private class El(val tag: String, val attrs: String, val parent: El?) : Node {
        val children = ArrayList<Node>(4)

        fun has(cls: String): Boolean {
            if (!attrs.contains(cls)) return false
            val value = classAttr.find(attrs)?.groupValues?.get(1) ?: return false
            return value.split(' ').any { it == cls }
        }

        fun href(): String? {
            val h = hrefAttr.find(attrs)?.groupValues?.get(1) ?: return null
            if (!h.startsWith("bword://")) return null
            return HtmlText.decodeEntities(h.removePrefix("bword://").substringBefore('#')).takeIf { it.isNotBlank() }
        }

        fun inside(tag: String): Boolean {
            var p = parent
            while (p != null) {
                if (p.tag == tag) return true
                p = p.parent
            }
            return false
        }

        fun inside(e: El): Boolean {
            var p = parent
            while (p != null) {
                if (p === e) return true
                p = p.parent
            }
            return false
        }

        fun find(test: (El) -> Boolean): El? {
            for (c in children) if (c is El) {
                if (test(c)) return c
                c.find(test)?.let { return it }
            }
            return null
        }

        fun walk(each: (El) -> Unit) {
            for (c in children) if (c is El) {
                each(c)
                c.walk(each)
            }
        }
    }

    private val classAttr = Regex("""class\s*=\s*"([^"]*)"""")
    private val hrefAttr = Regex("""href\s*=\s*"([^"]*)"""")
    private val tagPattern = Regex("""<(/?)([A-Za-z][A-Za-z0-9-]*)((?:\s+[^>]*?)?)\s*(/?)>""")
    private val voidTags = setOf("br", "img", "hr", "input", "meta", "link", "wbr", "col", "area", "base", "source")
    private val dropWithContent = setOf("style", "script", "svg", "math", "template", "audio", "video")

    private fun parse(html: String): El {
        val root = El("#root", "", null)
        var current = root
        var i = 0
        val s = html
        fun addText(t: String) {
            if (t.isNotEmpty()) current.children += Text(HtmlText.decodeEntities(t))
        }
        while (i < s.length) {
            val lt = s.indexOf('<', i)
            if (lt < 0) {
                addText(s.substring(i))
                break
            }
            addText(s.substring(i, lt))
            if (s.startsWith("<!--", lt)) {
                val end = s.indexOf("-->", lt + 4)
                i = if (end < 0) s.length else end + 3
                continue
            }
            if (s.startsWith("<!", lt) || s.startsWith("<?", lt)) {
                val end = s.indexOf('>', lt)
                i = if (end < 0) s.length else end + 1
                continue
            }
            val m = tagPattern.matchAt(s, lt)
            if (m == null) {
                addText("<")
                i = lt + 1
                continue
            }
            i = m.range.last + 1
            val closing = m.groupValues[1] == "/"
            val tag = m.groupValues[2].lowercase()
            if (tag in dropWithContent) {
                if (!closing && m.groupValues[4] != "/") {
                    val end = Regex("</\\s*$tag\\s*>", RegexOption.IGNORE_CASE).find(s, i)
                    i = end?.range?.last?.plus(1) ?: s.length
                }
                continue
            }
            if (closing) {
                var e: El? = current
                while (e != null && e !== root && e.tag != tag) e = e.parent
                if (e != null && e !== root) current = e.parent ?: root
                continue
            }
            if (tag == "li") closeOpen(current, "li", setOf("ul", "ol"))?.let { current = it }
            if (tag == "dd" || tag == "dt") closeOpen(current, setOf("dd", "dt"), setOf("dl"))?.let { current = it }
            if (tag == "p" || tag in blocks && tag != "li") closeOpen(current, "p", setOf("li", "dd", "td", "th"))?.let { current = it }
            val el = El(tag, m.groupValues[3], current)
            current.children += el
            if (tag !in voidTags && m.groupValues[4] != "/") current = el
        }
        return root
    }

    /** Where to carry on from when a [tag] still open is ended by a new one, as browsers do it; null if there's none open. */
    private fun closeOpen(current: El, tag: String, stopAt: Set<String>): El? = closeOpen(current, setOf(tag), stopAt)

    private fun closeOpen(current: El, tags: Set<String>, stopAt: Set<String>): El? {
        var e: El? = current
        while (e != null && e.parent != null) {
            if (e.tag in tags) return e.parent
            if (e.tag in stopAt) return null
            e = e.parent
        }
        return null
    }
}
