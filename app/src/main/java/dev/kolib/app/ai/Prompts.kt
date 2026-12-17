package dev.kolib.app.ai

import java.util.Locale

/** What the model is told and asked, for each thing KoLib uses it for. Written in English; the answers come in the reader's language. */
object Prompts {
    private val SPACES = Regex("\\s+")

    /** A language's English name, from its code: "fr" → "French". */
    fun languageName(code: String?): String {
        val c = code?.substringBefore('-')?.substringBefore('_')?.lowercase().orEmpty()
        if (c.isEmpty()) return "English"
        return Locale.forLanguageTag(c).getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotBlank() && !it.equals(c, ignoreCase = true) } ?: "English"
    }

    private fun book(title: String, author: String?) = if (author.isNullOrBlank()) "“$title”" else "“$title” by $author"

    /**
     * What [word] means: in general first, then where it's used, in [sentence], with what the sentence is saying. Its
     * answer is two lines, "Meaning: …" and "Here: …", so the meaning can be shown as soon as it's written while what it
     * means here is still coming.
     */
    fun lookUp(word: String, sentence: String, title: String, author: String?, answerIn: String, known: String = ""): List<AiMessage> =
        // What's the same for every word looked up comes first, all of it, so the model has it read already from the
        // last one: only the sentence and the word are new to it.
        if (known.isNotBlank()) listOf(
            // A name Lore has told of already: told as the story has it, not guessed from one sentence.
            AiMessage.system(lookUpRole(answerIn) + LOOK_UP_STORY),
            AiMessage.user(
                "From ${book(title, author)}:\n\"$sentence\"\n\n" +
                    "In the story so far, \"$word\" is $known\n\nSay what \"$word\" is in the story, then what it means in this sentence."
            ),
        ) else listOf(
            AiMessage.system(lookUpRole(answerIn) + LOOK_UP_WORD),
            AiMessage.user(
                "From ${book(title, author)}:\n\"$sentence\"\n\n" +
                    "Define \"$word\". Then explain it in this sentence: what it means there, and what the sentence is saying."
            ),
        )

    private fun lookUpRole(answerIn: String) =
        "You are the dictionary inside an e-book reader. A reader has tapped a word or phrase in a book and wants to know what it " +
            "means, and what the sentence it's in is saying. Answer in $answerIn. Be accurate, plain and brief."

    private val LOOK_UP_WORD get() = " Say what it means in its sentence, then what the sentence is saying, in plain words, so the reader " +
        "understands it. Do not use the word itself to explain it. If it's a name (of someone, a place or a thing in the story), say so, and " +
        "what it is where the sentence shows that. Reply in exactly this form, two lines and nothing else:\n" +
        "$MEANING <its part of speech>, <its general dictionary meaning in a few words, as a dictionary gives it, not about this book>\n" +
        "$HERE \"<the word>\" means <the sense it has here>. <What the sentence is saying, in one plain sentence.>"

    private val LOOK_UP_STORY get() = " Use only what you're given: nothing else you know of the book, which could give away what happens " +
        "later. Reply in exactly this form, two lines and nothing else:\n" +
        "$MEANING <its part of speech>, <what it is in the story, in a few words>\n" +
        "$HERE \"<the word>\" here means <what it refers to in this sentence>. <What the sentence is saying, in one plain sentence.>"

    /**
     * Carrying on from a look-up whose answer left out what [word] means in its sentence: the model has read the rest
     * already, so it's only asked for that.
     */
    fun lookUpHere(word: String): AiMessage = AiMessage.user(
        "Now say what \"$word\" means as it's used in that sentence, starting with \"$word\" means. Then explain what the sentence is " +
            "saying, in one or two plain sentences, so the reader understands it. Do not use the word itself to explain it."
    )

    const val MEANING = "Meaning:"
    const val HERE = "Here:"

    /** A look-up's answer in its two parts: what the word means, and what it means here. */
    data class LookedUp(val meaning: String, val here: String)

    /** A line's label, if it has one (“Meaning:”, “**Here:**” and the like), and which part it says the line is. */
    private val LABEL = Regex(
        "^\\s*[*_]*\\s*(meaning|usually|definition|defined|dictionary|general|here|in this sentence|in context|in the sentence|context|sentence)\\s*[*_]*\\s*[:：]\\s*[*_]*\\s*",
        RegexOption.IGNORE_CASE,
    )
    private val HERE_LABELS = setOf("here", "in this sentence", "in context", "in the sentence", "context", "sentence")
    private val ALL_LABELS = listOf("meaning", "usually", "definition", "here", "in this sentence", "in context", "context")

    /**
     * A look-up's answer, read in its two parts, a line each (either may be empty, or still being written). Models
     * don't always keep to the form: a line labelled for what it means here is that, whatever order it comes in; the
     * first line without a label is the meaning, and the next is what it means here.
     */
    fun readLookUp(answer: String): LookedUp {
        // Both on one line: split where the second part starts.
        val text = cleanAnswer(answer).replace(Regex("\\s+[*_]*Here\\s*[*_]*:"), "\n$HERE")
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        // A label still being written, at the end of what's come so far (“Her”, “**Mean”), isn't a line yet.
        lines.lastOrNull()?.let { last ->
            val bare = last.trim('*', '_', ' ').lowercase()
            if (bare.isNotEmpty() && !last.contains(':') && ALL_LABELS.any { it.startsWith(bare) }) lines.removeAt(lines.size - 1)
        }
        var meaning = ""
        var here = ""
        for (line in lines) {
            val label = LABEL.find(line)
            val text = if (label != null) line.substring(label.range.last + 1).trim() else line
            if (text.isEmpty()) continue
            val isHere = label != null && label.groupValues[1].lowercase() in HERE_LABELS
            when {
                isHere -> here = if (here.isEmpty()) text else "$here $text"
                label != null && meaning.isEmpty() -> meaning = text
                meaning.isEmpty() -> meaning = text
                else -> here = if (here.isEmpty()) text else "$here $text"
            }
        }
        return LookedUp(meaning, here)
    }

    /**
     * Whether a look-up's answer is whole: its meaning, then what it means here, written to the end of that line.
     * What a model writes after that wasn't asked for (a model can go on, writing what's never shown).
     */
    fun lookUpWhole(answer: String): Boolean {
        val l = readLookUp(answer)
        return l.meaning.isNotEmpty() && l.here.length >= 20 && lineEnded(answer, HERE_LINE)
    }

    /** Whether a lore answer is whole: its last line, the names that go with it, written to the end. */
    fun loreWhole(answer: String): Boolean = readLore(answer).related.isNotEmpty() && lineEnded(answer, RELATED_LINE)

    /** Whether, in [answer], the last line starting with [label] has something on it and has ended. */
    private fun lineEnded(answer: String, label: Regex): Boolean {
        val at = label.findAll(answer).lastOrNull() ?: return false
        val end = answer.indexOf('\n', at.range.last + 1)
        return end >= 0 && answer.substring(at.range.last + 1, end).isNotBlank()
    }

    private val HERE_LINE = Regex("(?im)^\\s*[*_]*\\s*(here|in this sentence|in the sentence|in context)\\s*[*_]*\\s*[:：]")
    private val RELATED_LINE = Regex("(?im)^\\s*[*_]*\\s*(related( names)?|see also|connected( to)?|linked)\\s*[*_]*\\s*[:：]")

    /**
     * What [word] means where it's used, in [sentence], and what the sentence is saying: when an answer to [lookUp] (or
     * to [lore]) left that out. [known]: what it is in the story so far, where that's been said.
     */
    fun inSentence(word: String, sentence: String, title: String, author: String?, answerIn: String, known: String = ""): List<AiMessage> = listOf(
        AiMessage.system(
            "You are the dictionary inside an e-book reader. Answer in $answerIn. Be accurate, plain and brief. No preamble, no markdown."
        ),
        AiMessage.user(
            "From ${book(title, author)}:\n\"$sentence\"\n\n" +
                (if (known.isNotBlank()) "In the story so far: $known\n\n" else "") +
                "Say what \"$word\" means as it's used in this sentence, starting with \"$word\" means. Then explain what the sentence " +
                "is saying, in one or two plain sentences, so the reader understands it. Do not use the word itself to explain it."
        ),
    )

    private const val LORE_SYSTEM = "You are the reader's guide to the story inside an e-book reader. You are given passages from the part of " +
        "the book the reader has read so far. Use only those: not anything else you know about this book, the books after it or any film " +
        "of it, which could give away what happens later."

    /**
     * Who or what [term] is in the story so far: from [passages] where it comes up and [notes] on the chapters read
     * before that mention it, as far as the reader has read ([where]). The answer is a line on what it is, a few points
     * about it and the names that go with it. [world] is where the story's set, for when the book hasn't named a land yet.
     */
    fun lore(
        term: String, passages: String, notes: String, title: String, author: String?, world: String, where: String, answerIn: String,
    ): List<AiMessage> = listOf(
        AiMessage.system("$LORE_SYSTEM Answer in $answerIn. Plain words, no markdown headings."),
        AiMessage.user(
            "From ${book(title, author)}. The reader is $where.\n\n" +
                (if (notes.isNotBlank()) "Notes on chapters read before:\n$notes\n\n" else "") +
                (if (passages.isNotBlank()) "Passages where \"$term\" comes up, in the book's order:\n$passages\n\n" else "") +
                "Who or what is \"$term\" in the story so far? Reply in this form:\n" + loreForm(world)
        ),
    )

    /** How a lore answer's to be written: what it is, points, and the names with it. */
    private fun loreForm(world: String) =
        "$WHAT <who or what it is, and where, in one sentence>\n" +
            "- <something the passages show about it>\n" +
            "- <more of these, 2 to 5 in all, the most important first>\n" +
            "$RELATED <up to 4 names from the passages most tied to it, separated by commas>\n" +
            "Never call where it is \"the story\" or \"the world of the story\": name the land, continent or world it's in, as the passages " +
            "name it (\"a nation in the Westlands\", say). If they haven't named one yet, say it's in $world. If the passages say little " +
            "about it, keep to what they show, in fewer points. If it isn't a name or anything particular to the story, say in one sentence " +
            "what it means in the story, with no points."

    /**
     * Carrying on from a lore answer just written, about another name the reader tapped: [term]. The model has read
     * what it was given already, so it's only given what's new about [term] ([passages] and [notes] not given yet).
     */
    fun loreMore(term: String, passages: String, notes: String, world: String): AiMessage = AiMessage.user(
        (if (notes.isNotBlank()) "More notes on chapters read before:\n$notes\n\n" else "") +
            (if (passages.isNotBlank()) "More passages where \"$term\" comes up, in the book's order:\n$passages\n\n" else "") +
            "Now, from all the passages and notes above: who or what is \"$term\" in the story so far? Reply in the same form:\n" +
            loreForm(world)
    )

    const val WHAT = "What it is:"
    const val RELATED = "Related:"

    /**
     * A lore answer in its parts: what it is, the points about it and the names that go with it. [here]: what it means
     * where it was found, which answers kept from before 3.6 preview 14 have (and a model may add unasked): kept apart, not shown.
     */
    data class LoreSaid(val what: String, val facts: List<String>, val related: List<String>, val here: String)

    private val LORE_WHAT = Regex("^\\s*[*_]*\\s*(what it is|who it is|what|who|it is)\\s*[*_]*\\s*[:：]\\s*[*_]*\\s*", RegexOption.IGNORE_CASE)
    private val LORE_HERE = Regex("^\\s*[*_]*\\s*(here|in this sentence|in the sentence|in context)\\s*[*_]*\\s*[:：]\\s*[*_]*\\s*", RegexOption.IGNORE_CASE)
    private val LORE_RELATED = Regex("^\\s*[*_]*\\s*(related( names)?|see also|connected( to)?|linked)\\s*[*_]*\\s*[:：]\\s*[*_]*\\s*", RegexOption.IGNORE_CASE)
    private val LORE_POINT = Regex("^\\s*([-*•·–]|\\d{1,2}[.)])\\s+")
    private val LORE_LABELS = listOf("what it is", "who it is", "related", "see also", "here", "in this sentence")
    private val NOT_NAMES = setOf("none", "nothing", "n/a", "na", "-", "—", "unknown", "no one", "nobody")

    private enum class LorePart { NONE, WHAT, FACT, HERE }

    /**
     * A lore answer (or one still being written), read in its parts. Models don't always keep to the form: the first
     * line without a label is what it is, and a line that isn't a point goes on from the one before it. A label only
     * part written at the end ("Rel") isn't a line yet.
     */
    fun readLore(answer: String): LoreSaid {
        val lines = cleanAnswer(answer).lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        lines.lastOrNull()?.let { last ->
            val bare = last.trim('*', '_', ' ').lowercase()
            if (bare.isNotEmpty() && !last.contains(':') && LORE_LABELS.any { it.startsWith(bare) }) lines.removeAt(lines.size - 1)
        }
        var what = ""
        var here = ""
        val facts = ArrayList<String>()
        var related = emptyList<String>()
        var part = LorePart.NONE
        for (line in lines) {
            val rel = LORE_RELATED.find(line)
            val isWhat = LORE_WHAT.find(line)
            val isHere = LORE_HERE.find(line)
            val point = LORE_POINT.find(line)
            when {
                rel != null -> {
                    related = line.substring(rel.range.last + 1).split(',', ';', '、', '，', '/')
                        .map { it.trim().trim('*', '_', '.', ' ', '"', '“', '”', '\'', '‘', '’') }
                        .filter { it.isNotEmpty() && it.length <= 40 && it.lowercase() !in NOT_NAMES }
                        .distinctBy { it.lowercase() }.take(4)
                    part = LorePart.NONE
                }
                isHere != null -> {
                    here = (here + " " + line.substring(isHere.range.last + 1)).trim()
                    part = LorePart.HERE
                }
                isWhat != null -> {
                    what = (what + " " + line.substring(isWhat.range.last + 1)).trim()
                    part = LorePart.WHAT
                }
                point != null -> {
                    line.substring(point.range.last + 1).trim().trim('*', '_').takeIf { it.isNotEmpty() }?.let { facts += it }
                    part = LorePart.FACT
                }
                what.isEmpty() && facts.isEmpty() && here.isEmpty() -> {
                    what = line.trim('*', '_')
                    part = LorePart.WHAT
                }
                part == LorePart.HERE -> here = "$here $line"
                part == LorePart.FACT && facts.isNotEmpty() -> facts[facts.lastIndex] = facts.last() + " " + line
                part != LorePart.NONE -> what = "$what $line"
            }
        }
        return LoreSaid(what.trim(), facts, related, here.trim())
    }

    /** A passage put in plain words. */
    fun passage(passage: String, title: String, author: String?, answerIn: String): List<AiMessage> = listOf(
        AiMessage.system(
            "You help a reader understand a book they're reading in an e-book reader. Answer in $answerIn. Be accurate, plain and brief. " +
                "No preamble, no markdown."
        ),
        AiMessage.user("From ${book(title, author)}:\n\"$passage\"\n\nSay what this passage means in plain words, in two or three sentences. Explain any unusual word in it."),
    )

    private const val SUMMARY_RULES =
        "Use only what the text says; add nothing from outside it and nothing that happens later in the book. No preamble, no markdown headings."

    /** Notes on one piece of a chapter too long to read in one go: piece [part] of [parts]. */
    fun chapterPart(text: String, chapter: String, title: String, part: Int, parts: Int, answerIn: String): List<AiMessage> = listOf(
        AiMessage.system("You help a reader keep track of a book. Answer in $answerIn. $SUMMARY_RULES"),
        AiMessage.user(
            "This is part $part of $parts of ${chapterName(chapter)} of “$title”:\n\n$text\n\n" +
                "List what happens in this part as 3 to 6 short bullet points, in order: who does or says what, and anything a reader should remember. Start each with \"- \"."
        ),
    )

    /** The chapter's summary, from its whole [text] or from the notes on its parts ([fromNotes]). [soFar]: only up to where the reader is. */
    fun chapter(text: String, chapter: String, title: String, fromNotes: Boolean, soFar: Boolean, answerIn: String): List<AiMessage> = listOf(
        AiMessage.system("You help a reader keep track of a book. Answer in $answerIn. $SUMMARY_RULES"),
        AiMessage.user(
            (if (fromNotes) "These are notes on the parts of ${chapterName(chapter)} of “$title”, in order" else "This is ${chapterName(chapter)} of “$title”") +
                (if (soFar) ", up to where the reader has read" else "") + ":\n\n$text\n\n" +
                "Summarise it for the reader: first two or three sentences on what happens overall, then 3 to 6 short bullet points of the main events in order, each starting with \"- \"."
        ),
    )

    private fun chapterName(chapter: String) = if (chapter.isBlank()) "a chapter" else "the chapter “$chapter”"

    /**
     * How the chat behaves, unless the user has written instructions of their own: these are what they see
     * and can change. What the reader is reading and where they are in it is told to the model after them.
     */
    const val CHAT_DEFAULT = "You are a reading companion in an e-book app, like a well-read friend. " +
        "You may be given what the reader has read of a book " +
            "so far (the page on their screen, the pages before it, notes on earlier chapters) or a list of the books in their library. " +
            "Treat it as what you remember and can see, and never mention notes, passages or text you were given. When the reader says " +
            "\"this page\", \"here\" or \"this\", they mean the page on their screen. You may also use what you know of a book in general: " +
            "what kind of book it is and what it sets out to do. Never reveal anything that happens later in a book than where the reader " +
            "is, unless they ask you to. If you don't know, say so. Keep answers short: a few sentences, plain words, no markdown."

    private fun instructions(custom: String) = custom.trim().ifEmpty { CHAT_DEFAULT }

    /** What every reading companion keeps to, whoever it is: the usual instructions after who it is. */
    private val CHAT_RULES = CHAT_DEFAULT.substringAfter("like a well-read friend. ")

    /**
     * The instructions of one of the app's characters, or one of the user's: who they are ([name], and how they are and
     * talk, [personality]), then what every reading companion keeps to.
     */
    fun asCharacter(name: String, personality: String): String {
        val who = personality.trim().let { if (it.isEmpty()) "" else if (it.endsWith('.')) "$it " else "$it. " }
        return "You are $name, a reading companion in an e-book app. $who$CHAT_RULES"
    }

    /**
     * The chat's instructions for a question about the book being read: the reader's own or the usual ones, where
     * they are in it, and what they've read: [notes] on earlier chapters, the pages just [before] the one on their
     * screen, and that page ([screen]). It stays the same while the reader stays on the page, so the model keeps
     * it read from one question to the next.
     */
    fun chatSystem(
        title: String, author: String?, chapter: String, percent: Int, answerIn: String, about: String? = null, custom: String = "",
        notes: String = "", before: String = "", screen: String = "", online: Boolean = false,
    ): AiMessage = AiMessage.system(
        buildString {
            // What stays the same for longest comes first (the instructions, the book, the notes on earlier chapters),
            // and where the reader is after it: the model keeps what it has read up to the first change, so turning a
            // page only has it read the pages again, not the notes.
            append(instructions(custom)).append("\n\n")
            append("The reader is reading ${book(title, author)}.")
            about?.replace(SPACES, " ")?.trim()?.takeIf { it.length > 40 }?.let { append(" Its description: ").append(if (it.length > 900) it.take(900) + "…" else it) }
            if (notes.isNotBlank()) append("\n\nYour notes on the chapters before this one:\n").append(notes.trim())
            append("\n\nThe reader is now $percent% of the way through").append(if (chapter.isBlank()) "" else ", in “$chapter”").append(".")
            if (screen.isNotBlank()) {
                if (before.isNotBlank()) append("\n\nWhat the reader read just before this page:\n").append(before.trim())
                append("\n\nThe page on the reader's screen now:\n").append(screen.trim())
            } else if (before.isNotBlank()) {
                append("\n\nThe pages the reader is on now:\n").append(before.trim())
            }
            if (online) append("\n\n").append(ONLINE).append(" ").append(SPOILERS_ONLINE)
            append("\n\nAnswer in $answerIn.")
        }
    )

    /**
     * For questions asked from the library rather than from inside a book: what's on the reader's [screen] there,
     * and the [list] of the library's books (and how many more there wasn't room for). Like a book's, it stays the
     * same from one question to the next while the screen does. Not [listed], the model isn't shown the list: it
     * looks through it with its tool where it [canLook], and otherwise has only the books a question names.
     */
    fun librarySystem(
        books: Int, answerIn: String, custom: String = "", screen: String = "", list: String = "", left: Int = 0,
        listed: Boolean = true, canLook: Boolean = false, online: Boolean = false,
    ): AiMessage = AiMessage.system(
        buildString {
            append(instructions(custom)).append("\n\n")
            append("The reader is in their library, which has $books ").append(if (books == 1) "book" else "books").append(". ")
            if (!listed) {
                append("Each book has a title, author, series, tags, and how far they've read where that's known. ")
                if (canLook) append("You haven't been shown the list: use the find_books tool to look through it whenever a question is about their books, and never guess what they have. For more about one of them (its description, collections, rating, length), use book_details.")
                else append("You haven't been shown the list: the books a question names are given with it. Don't guess at the rest.")
            } else {
                append("The list below has each book's title, ")
                append("author, series, tags, and how far they've read where that's known. For questions about what they have, go by that list and don't add ")
                append("books that aren't on it.")
            }
            if (screen.isNotBlank()) append("\n\nOn the reader's screen now: ").append(screen.trim())
            if (list.isNotBlank()) {
                append("\n\nBooks in the library:\n").append(list.trim())
                if (left > 0) append("\n(and ").append(left).append(" more not listed)")
            }
            if (online) append("\n\n").append(ONLINE)
            append("\n\nKeep to the instructions at the top. What's here about their books is for when the reader asks: don't steer them to their books or reading.")
            append("\n\nAnswer in $answerIn.")
        }
    )

    /**
     * For a question about a picture: [what] it is (a picture in a book, a comic's page), shown with the question
     * at the picture's mark.
     */
    fun pictureSystem(what: String, answerIn: String, custom: String = ""): AiMessage = AiMessage.system(
        instructions(custom) + "\n\n" +
            "The reader is asking about $what, shown with their question. Say what you can see in it; where you can't tell, say so, " +
            "and don't make things up. Answer in $answerIn."
    )

    /** For a question asked in a book with the reading of it turned off: the model answers from what it knows. */
    fun plainSystem(title: String, author: String?, answerIn: String, custom: String = "", online: Boolean = false): AiMessage = AiMessage.system(
        instructions(custom) + "\n\n" +
            "The reader is reading ${book(title, author)}. You have not been shown any of it this time: answer from what you know. " +
            (if (online) "$ONLINE $SPOILERS_ONLINE " else "") + "Answer in $answerIn."
    )

    /** Told to a model that may look things up online (see WebLookup). */
    private const val ONLINE = "You can look things up online with your tools: do so when the reader asks you to, or when a question needs " +
        "facts you don't have or that may have changed. Say where what you found came from."

    /** And where it's reading a book with the reader. */
    private const val SPOILERS_ONLINE = "What you find about the book may tell what happens later in it: never pass that on unless the reader asks."

    /** A question about the library, with any books that bear on it that the list left out ([more]). */
    fun libraryQuestion(question: String, more: String = ""): AiMessage = AiMessage.user(
        buildString {
            if (more.isNotBlank()) append("More books in the library that may bear on this:\n").append(more.trim()).append("\n\n")
            append("Question: ").append(question.trim())
        }
    )

    /**
     * A question about the book, with what else of it bears on the question ([passages]) and, when the reader has
     * picked out some words on the page to ask about, those ([selected]).
     */
    fun chatQuestion(question: String, passages: String, selected: String = ""): AiMessage = AiMessage.user(
        buildString {
            if (passages.isNotBlank()) append("What you remember of the book so far:\n").append(passages.trim()).append("\n\n")
            if (selected.isNotBlank()) append("The reader has picked out these words on the page:\n“").append(selected.trim()).append("”\n\n")
            append("Question: ").append(question.trim())
        }
    )

    /**
     * Notes for the model's own memory on a chapter the reader has finished, from its [text] or from the notes on
     * its parts ([fromNotes]). Written in English, whatever the book's language: they're for the model to read.
     */
    fun chapterNote(text: String, chapter: String, title: String, fromNotes: Boolean): List<AiMessage> = listOf(
        AiMessage.system("You keep brief notes on a book for someone reading it, to remind them of it later. Use only what the text says. No preamble, no markdown. Write in English."),
        AiMessage.user(
            (if (fromNotes) "These are notes on the parts of ${chapterName(chapter)} of “$title”, in order" else "This is ${chapterName(chapter)} of “$title”") + ":\n\n$text\n\n" +
                "Write a note on it of at most 90 words: who appears (with a few words on each, by name), what happens, and anything that changes. Plain sentences."
        ),
    )
    private const val AHEAD_RULES = "Use only what the text says. No preamble, no markdown headings. Write in English."

    /** Notes on a piece from the start of a book, for what it's about: who's in it, where, and the situation. */
    fun aheadOpening(text: String, title: String, author: String?, percent: Int): List<AiMessage> = listOf(
        AiMessage.system("You take brief notes on a book to tell a reader what it's about. $AHEAD_RULES"),
        AiMessage.user(
            "This is from the start of ${book(title, author)}" + (if (percent > 0) ", about $percent% of the way in" else "") + ":\n\n$text\n\n" +
                "Note, in 3 to 6 short bullet points each starting with \"- \": who the main characters are (by name), where and when it's set, " +
                "the situation at the start, and what they want or face."
        ),
    )

    /**
     * Notes on a piece from further into a book, kept to what may be told: with no spoilers, only what kind of story it
     * is and what it deals with; with minor ones, what's going on in general terms, never a surprise or an ending.
     */
    fun aheadFurther(text: String, title: String, author: String?, percent: Int, spoilers: ReadAhead.Spoilers): List<AiMessage> = listOf(
        AiMessage.system("You take brief notes on a book to tell a reader what it's about without spoiling it. $AHEAD_RULES"),
        AiMessage.user(
            "This is a passage from about $percent% of the way through ${book(title, author)}. The reader hasn't read it.\n\n$text\n\n" +
                when (spoilers) {
                    ReadAhead.Spoilers.NONE ->
                        "Note, in 2 to 4 short bullet points each starting with \"- \", only what kind of story this is, its mood and tone, and the themes it deals with. " +
                            "Don't say what happens or who does what, and name no one."
                    ReadAhead.Spoilers.MINOR ->
                        "Note, in 2 to 4 short bullet points each starting with \"- \", what's going on in the story at this point in general terms, the way a back cover " +
                            "might hint at it, and the themes it deals with. Leave out any surprise or twist, any death, any betrayal, any secret revealed, " +
                            "who turns out to be what, and how anything ends."
                }
        ),
    )

    /** What's given beside the notes, when there is something: the book's own description, and what's said online. */
    private fun aheadSources(notes: String, title: String, author: String?, about: String?, online: String?, aboutIs: String) = buildString {
        append("Notes on ").append(book(title, author)).append(", from its opening and from passages further in (never its ending):\n\n").append(notes)
        about?.let { append("\n\n").append(aboutIs).append(":\n").append(it) }
        online?.let { append("\n\nWhat's said about it online (it may give away more than it should: use only what the rules below allow):\n").append(it) }
    }

    /** What a book is really about, from notes on it (see aheadOpening and aheadFurther), told as [spoilers] allows. */
    fun aheadGist(
        notes: String, title: String, author: String?, about: String?, online: String?, spoilers: ReadAhead.Spoilers, answerIn: String,
    ): List<AiMessage> = listOf(
        AiMessage.system("You tell a reader what a book is really about, without spoiling it. Answer in $answerIn. Use only what you're given. No preamble, no markdown headings."),
        AiMessage.user(
            aheadSources(notes, title, author, about, online, "The book's own description") + "\n\n" +
                when (spoilers) {
                    ReadAhead.Spoilers.NONE ->
                        "Tell the reader what the story is really about, in two short paragraphs: first its premise and the people at its centre, as far as " +
                            "the opening goes; then what kind of story it is, its mood, and what it's about underneath. No spoilers at all: nothing that " +
                            "happens after the opening, no twists, no deaths, no secrets, nothing about how it turns out."
                    ReadAhead.Spoilers.MINOR ->
                        "Tell the reader what the story is really about, in two or three short paragraphs: its premise and the people at its centre; the " +
                            "broad shape of where the story goes, only hinted at in general terms; and what it's about underneath. Small hints are fine, " +
                            "but never a twist, a death, a betrayal, a secret revealed, who turns out to be what, or how it ends."
                } + " Write in $answerIn."
        ),
    )

    /** A description of a book for its details, written [style], from notes on it read with no spoilers. */
    fun describe(
        notes: String, title: String, author: String?, about: String?, online: String?, style: ReadAhead.Style, answerIn: String,
        firstPerson: Boolean = false, voice: String? = null,
    ): List<AiMessage> = listOf(
        AiMessage.system(
            "You write descriptions of books for a reader's library. They never spoil the story. Answer in $answerIn. Use only what you're given. " +
                "No preamble, no title line, no markdown headings."
        ),
        AiMessage.user(
            aheadSources(notes, title, author, about, online, "The description it has now (use what it says if it helps, but write your own)") + "\n\n" +
                "Write a description of the book for its page in the library, ${style.asked} It must not spoil the story: give its premise and set up the main " +
                "characters and what they face, only as far as the opening goes; nothing that happens later, no twists, no deaths, no secrets, nothing about " +
                "how it ends. Write it as plain paragraphs, with *italics* only for the titles of books. " +
                (if (firstPerson) (voice?.trim()?.takeIf { it.isNotEmpty() }?.let { voiceOf(it) } ?: FIRST_PERSON) + " " else "") + "Write in $answerIn."
        ),
    )

    /** What a description is told to be, when it's told by the book's main character. */
    const val FIRST_PERSON = "Write it in the first person, in the voice of the main character (the one the story follows most), as if they're " +
        "telling the reader about their own story: \"I\", \"me\", \"my\". They know only what they know at the start of the story, so they give " +
        "nothing away either. Keep the way of writing asked for above. If the book has no main character, such as a book of fact, its author " +
        "speaks in the first person instead."

    /**
     * What a description is told to be, when it's told by [name], one of the book's characters, in the way they speak
     * in the book.
     */
    fun voiceOf(name: String): String = "Write it in the first person, in the voice of $name, one of the book's characters, as if they're telling " +
        "the reader about the story themselves: \"I\", \"me\", \"my\". Write it the way $name speaks and thinks in the book: their own words, " +
        "manner and turn of phrase, and how they see the others. They know only what they know at the start of the story, so they give nothing " +
        "away either. Keep the way of writing asked for above."

    /** Asks for the main characters of [title]'s story, from [notes] on its start, for one of them to tell its description. */
    fun characters(notes: String, title: String, author: String?): List<AiMessage> = listOf(
        AiMessage.system("You list the characters of a story for a reader. Use only what you're given. No preamble."),
        AiMessage.user(
            "Notes on the start of ${book(title, author)}:\n$notes\n\n" +
                "List the story's main characters, the ones who matter most, the most important first, at most eight. One per line, each " +
                "just the name the book calls them by, nothing else. If it isn't a story with characters, such as a book of fact, answer only: none"
        ),
    )
}
