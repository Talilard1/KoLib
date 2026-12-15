package dev.kolib.app.ui.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.kolib.app.ui.components.StreamingText

/**
 * A model's answer as it reads best. Models are asked for plain words, but many write marks anyway: bold in
 * asterisks, lists, headings, code. Those show as what they mean rather than as asterisks and hashes. An answer
 * with no marks shows exactly as written.
 */
object AnswerMarks {
    sealed interface Block
    /** Lines of ordinary text (a line break in it is the model's own). */
    data class Words(val text: AnnotatedString) : Block
    /** A heading, shown as a bold line. */
    data class Heading(val text: AnnotatedString) : Block
    /** A list's item: its [mark] (a bullet, or its number) and what it says. */
    data class Item(val mark: String, val text: AnnotatedString, val depth: Int) : Block
    /** Code, or anything else in a fenced block, as written. */
    data class Code(val text: String) : Block

    private val HEADING = Regex("^\\s{0,3}#{1,6}\\s+")
    private val BULLET = Regex("^(\\s*)[-*•+]\\s+")
    private val NUMBERED = Regex("^(\\s*)(\\d{1,3})[.)]\\s+")
    private val RULE = Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$")
    private val FENCE = Regex("^\\s{0,3}(```|~~~)")

    /** [text] as blocks to show one under the other. */
    fun blocks(text: String): List<Block> {
        val out = ArrayList<Block>()
        val words = StringBuilder()
        fun flush() {
            if (words.isNotEmpty()) out += Words(inline(words.toString()))
            words.setLength(0)
        }
        val lines = text.split('\n')
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trimEnd('\r')
            val fence = FENCE.find(line)
            when {
                fence != null -> {
                    flush()
                    val close = fence.groupValues[1]
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trimStart().startsWith(close)) {
                        if (code.isNotEmpty()) code.append('\n')
                        code.append(lines[i].trimEnd('\r'))
                        i++
                    }
                    if (code.isNotBlank()) out += Code(code.toString())
                }
                line.isBlank() || RULE.matches(line) -> flush()
                HEADING.containsMatchIn(line) -> {
                    flush()
                    out += Heading(inline(line.replaceFirst(HEADING, "").trimEnd('#', ' ')))
                }
                else -> {
                    val bullet = BULLET.find(line)
                    val number = if (bullet == null) NUMBERED.find(line) else null
                    val item = bullet ?: number
                    if (item != null) {
                        flush()
                        val depth = (item.groupValues[1].replace("\t", "    ").length / 2).coerceAtMost(3)
                        val mark = if (bullet != null) (if (depth == 0) "•" else "◦") else number!!.groupValues[2] + "."
                        out += Item(mark, inline(line.substring(item.range.last + 1)), depth)
                    } else {
                        if (words.isNotEmpty()) words.append('\n')
                        words.append(line)
                    }
                }
            }
            i++
        }
        flush()
        return out
    }

    /**
     * [text] with its bold, italics and code shown as such. A mark left open (while the answer is still being
     * written, say) runs to the end; asterisks inside a word, and underscores inside one, are left as they are.
     */
    fun inline(text: String): AnnotatedString = buildAnnotatedString {
        var bold = false
        var italic = false
        var code = false
        fun styled(s: String) {
            if (s.isEmpty()) return
            val style = SpanStyle(
                fontWeight = if (bold) FontWeight.Bold else null,
                fontStyle = if (italic) FontStyle.Italic else null,
                fontFamily = if (code) FontFamily.Monospace else null,
            )
            if (bold || italic || code) withStyle(style) { append(s) } else append(s)
        }
        val run = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '`') {
                styled(run.toString()); run.setLength(0)
                code = !code
                i++
                continue
            }
            if (!code && (c == '*' || c == '_')) {
                val double = i + 1 < text.length && text[i + 1] == c
                val before = text.getOrNull(i - 1)
                val after = text.getOrNull(i + if (double) 2 else 1)
                val opens = after != null && !after.isWhitespace() && (before == null || !before.isLetterOrDigit() || c == '*')
                val closes = before != null && !before.isWhitespace() && (after == null || !after.isLetterOrDigit() || c == '*')
                val on = if (double) bold else italic
                // An underscore inside a word (a file_name) is just an underscore; so is a lone asterisk between spaces.
                if ((on && closes) || (!on && opens && hasClose(text, i + if (double) 2 else 1, c, double))) {
                    styled(run.toString()); run.setLength(0)
                    if (double) bold = !bold else italic = !italic
                    i += if (double) 2 else 1
                    continue
                }
                // While it's being written, a mark not yet closed is still a mark: don't show its asterisks.
                if (double && c == '*' && opens) {
                    styled(run.toString()); run.setLength(0)
                    bold = true
                    i += 2
                    continue
                }
            }
            run.append(c)
            i++
        }
        styled(run.toString())
    }

    /** Whether the mark opened just before [from] is closed later in [text]. */
    private fun hasClose(text: String, from: Int, c: Char, double: Boolean): Boolean {
        val mark = if (double) "$c$c" else "$c"
        var j = text.indexOf(mark, from)
        while (j >= 0) {
            val before = text.getOrNull(j - 1)
            val after = text.getOrNull(j + mark.length)
            val isDouble = !double && after == c
            if (!isDouble && before != null && !before.isWhitespace() && (c == '*' || after == null || !after.isLetterOrDigit())) return true
            j = text.indexOf(mark, j + if (isDouble) 2 else 1)
        }
        return false
    }
}

/**
 * A model's answer, with its marks shown as what they mean (see [AnswerMarks]); while it's still being
 * [writing], a cursor blinks at its end. An answer with no marks is one block of text, as [StreamingText] shows it.
 */
@Composable
fun AnswerText(text: String, writing: Boolean, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, color: Color = Color.Unspecified) {
    val blocks = remember(text) { AnswerMarks.blocks(text) }
    if (blocks.size <= 1 && blocks.firstOrNull().let { it == null || (it is AnswerMarks.Words && it.text.spanStyles.isEmpty() && it.text.text == text.trim()) }) {
        StreamingText(text, writing, modifier, style = style, color = color)
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEachIndexed { n, block ->
            val last = n == blocks.lastIndex
            when (block) {
                is AnswerMarks.Words -> StreamingText(block.text, writing && last, style = style, color = color)
                is AnswerMarks.Heading -> StreamingText(block.text, writing && last, style = style.copy(fontWeight = FontWeight.Bold), color = color)
                is AnswerMarks.Item -> Row(Modifier.fillMaxWidth().padding(start = (16 * block.depth).dp)) {
                    Text(block.mark, Modifier.widthIn(min = 22.dp).padding(end = 6.dp), style = style, color = MaterialTheme.colorScheme.primary)
                    StreamingText(block.text, writing && last, Modifier.weight(1f), style = style, color = color)
                }
                is AnswerMarks.Code -> Text(
                    block.text,
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(10.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = color,
                    softWrap = false,
                )
            }
        }
    }
}
