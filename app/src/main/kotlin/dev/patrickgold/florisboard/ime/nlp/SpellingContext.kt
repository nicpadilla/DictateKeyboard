package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.PackageCommand
import dev.patrickgold.florisboard.ime.editor.isLongOption
import dev.patrickgold.florisboard.ime.nlp.latin.WordRun

// The English language detector can use up to eight preceding words.
private const val HISTORY = 8
private const val ENDINGS = ".!?…。！？\r\n"

/** Only use neighboring words when Android sent them in order in the same request. */
internal fun precedingSpellingWords(words: List<String>, at: Int, sequential: Boolean): List<String> {
    if (!sequential || at == 0) return emptyList()
    var start = at
    while (start > 0 && at - start < HISTORY) {
        val word = words[start - 1]
        if (word.length !in 1..WordRun.MAX_LENGTH || isLongOption(word) ||
            word.any { it.isWhitespace() || it in ENDINGS }
        ) break
        start--
    }
    return words.subList(start, at)
}

/** Read the original text between Android's word boundaries, in order, for one sentence request. */
internal class SpellingSentence(
    private val text: String,
    private val knownCompound: suspend (String) -> Boolean,
) {
    private val history = ArrayDeque<String>(HISTORY)
    private var lastEnd = 0
    private var inCode = false
    private var tokenEnd = 0
    private var verbatim = false

    /** Return null to leave a word in a link, handle or code span alone. */
    suspend fun before(start: Int, end: Int): List<String>? {
        for (i in lastEnd until start) {
            val c = text[i]
            if (c in ENDINGS) history.clear()
            if (c == '\n' || c == '\r') inCode = false
            if (c == '`') inCode = !inCode
        }
        lastEnd = end

        // The word iterator can split a single URL into several words. Inspect it once,
        // including the punctuation Android omits from each word.
        if (start >= tokenEnd) {
            var from = start
            while (from > 0 && !text[from - 1].isWhitespace()) from--
            tokenEnd = end
            while (tokenEnd < text.length && !text[tokenEnd].isWhitespace()) tokenEnd++
            val token = text.substring(from, tokenEnd).trim { it in "\"'()[]{}<>“”‘’,.!?…" }
            verbatim = token.any { it in "@#_/\\=" } || isLongOption(token) ||
                WordRun.isWebPrefixed(token) || WordRun.isDottedName(token) || PackageCommand.takesName(text, from)
            // Android sends "hander" by itself in "right-hander". Check the whole token once.
            if (!inCode && !verbatim && token.length > end - start && token.length in 3..WordRun.MAX_LENGTH &&
                '-' in token && "--" !in token && token.first().isLetter() && token.last().isLetter() &&
                token.all { it.isLetter() || it == '-' }
            ) verbatim = knownCompound(token)
        }
        if (inCode || verbatim || end - start > WordRun.MAX_LENGTH) {
            history.clear()
            return null
        }
        val before = history.toList()
        if (history.size == HISTORY) history.removeFirst()
        history.addLast(text.substring(start, end))
        return before
    }
}
