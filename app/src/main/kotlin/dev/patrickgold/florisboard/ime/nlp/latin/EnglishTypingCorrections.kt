package dev.patrickgold.florisboard.ime.nlp.latin

import java.util.Locale

/**
 * Common English typing errors: a few chosen by hand, over the bundled table of common misspellings (see
 * [parseTable]).
 */
internal object EnglishTypingCorrections {
    // Keep ambiguous words (its, were, well, ill, hell, shell, shed, wed, cant, wont, lets) out.
    // Frequency alone cannot decide whether those words need an apostrophe.
    private val replacements = mapOf(
        "teh" to "the", "hte" to "the", "thsi" to "this", "tihs" to "this",
        "wiht" to "with", "wih" to "with", "becuase" to "because", "beacuse" to "because",
        "recieve" to "receive", "seperate" to "separate", "definately" to "definitely",
        "im" to "i'm", "ive" to "i've", "youre" to "you're", "theyre" to "they're",
        "youve" to "you've", "weve" to "we've", "theyve" to "they've",
        "dont" to "don't", "doesnt" to "doesn't", "didnt" to "didn't",
        "isnt" to "isn't", "arent" to "aren't", "wasnt" to "wasn't", "werent" to "weren't",
        "hasnt" to "hasn't", "havent" to "haven't", "hadnt" to "hadn't",
        "couldnt" to "couldn't", "wouldnt" to "wouldn't", "shouldnt" to "shouldn't",
        "mustnt" to "mustn't", "neednt" to "needn't",
    )

    /**
     * Reads the bundled table of common misspellings, `ime/dict/en_corrections.txt`: one
     * `misspelling<TAB>correction` per line, built by tools/glide-dict/generate_corrections.py so that no
     * misspelling in it is a word and every correction is. Lines starting with `#` are its header — the
     * sources and their licences — and a line without both halves is skipped rather than guessed at. A third
     * field, [LOWER_CASE_ONLY], is read by [lowerCaseOnly].
     */
    fun parseTable(text: String): Map<String, String> {
        val out = HashMap<String, String>(text.length / 16) // lines average about 20 bytes
        for (line in text.lineSequence()) {
            if (line.startsWith("#")) continue
            val tab = line.indexOf('\t')
            val end = line.indexOf('\t', tab + 1).let { if (it < 0) line.length else it }
            if (tab <= 0 || end == tab + 1) continue
            out[line.substring(0, tab).lowercase(Locale.ROOT)] = line.substring(tab + 1, end)
        }
        return out
    }

    /**
     * The misspellings of the table that are also a name's spelling (`carmel`, `cleary`), marked
     * `misspelling<TAB>correction<TAB>lower`: they are answered only when typed in lower case (keyboards project,
     * phase 4a). Capitalised they are most likely the name, at the start of a sentence as anywhere else.
     */
    fun lowerCaseOnly(text: String): Set<String> {
        val out = HashSet<String>()
        for (line in text.lineSequence()) {
            if (line.startsWith("#") || !line.endsWith("\t$LOWER_CASE_ONLY")) continue
            val tab = line.indexOf('\t')
            // Skipped as [parseTable] skips it when the line has no correction.
            if (tab > 0 && line.indexOf('\t', tab + 1) > tab + 1) out.add(line.substring(0, tab).lowercase(Locale.ROOT))
        }
        return out
    }

    /** The third field of a table line whose misspelling is answered only in lower case ([lowerCaseOnly]). */
    const val LOWER_CASE_ONLY = "lower"

    /** The table as the provider keeps it: [withTable]'s merged fixes, and [lowerCaseOnly]'s misspellings. */
    class Table(val fixes: Map<String, String>, val lowerCaseOnly: Set<String>)

    /**
     * [table] with the entries above laid over it. They win a clash because each was chosen by hand for
     * this keyboard, and merging the two once, when the table is read, keeps a key press to one lookup.
     */
    fun withTable(table: Map<String, String>): Map<String, String> =
        if (table.isEmpty()) {
            replacements
        } else {
            HashMap<String, String>(table.size + replacements.size).apply {
                putAll(table)
                putAll(replacements)
            }
        }

    /**
     * [corrections] is the merged map from [withTable]; without one, only the entries above apply. A misspelling in
     * [lowerCaseOnly] is answered only when typed in lower case.
     */
    fun correctionFor(
        word: String,
        language: String,
        autoCapitalize: Boolean,
        corrections: Map<String, String>? = null,
        lowerCaseOnly: Set<String> = emptySet(),
    ): String? {
        if (!language.equals("en", ignoreCase = true)) return null
        val lower = word.lowercase(Locale.ROOT)
        // Preserve acronyms and mixed-case identifiers. Title case is answered here; in mid-sentence the caller
        // takes it only when the fix is no name's spelling (keyboards phase 4a, rule 2).
        if (word != lower && word != lower.replaceFirstChar { it.titlecase(Locale.ROOT) }) return null
        if (word != lower && lower in lowerCaseOnly) return null
        val replacement = (corrections ?: replacements)[lower] ?: return null
        return when {
            autoCapitalize && replacement.startsWith("i'") -> replacement.replaceFirstChar { 'I' }
            word.first().isUpperCase() -> replacement.replaceFirstChar { it.titlecase(Locale.ROOT) }
            else -> replacement
        }
    }
}
