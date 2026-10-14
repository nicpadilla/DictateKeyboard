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
     * sources and their licences — and a line without both halves is skipped rather than guessed at.
     */
    fun parseTable(text: String): Map<String, String> {
        val out = HashMap<String, String>(text.length / 16) // lines average about 20 bytes
        for (line in text.lineSequence()) {
            if (line.startsWith("#")) continue
            val tab = line.indexOf('\t')
            if (tab <= 0 || tab == line.length - 1) continue
            out[line.substring(0, tab).lowercase(Locale.ROOT)] = line.substring(tab + 1)
        }
        return out
    }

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

    /** [corrections] is the merged map from [withTable]; without one, only the entries above apply. */
    fun correctionFor(
        word: String,
        language: String,
        autoCapitalize: Boolean,
        corrections: Map<String, String>? = null,
    ): String? {
        if (!language.equals("en", ignoreCase = true)) return null
        val lower = word.lowercase(Locale.ROOT)
        // Preserve acronyms and mixed-case identifiers. Title case is answered here; the caller leaves a
        // capitalised word alone in mid-sentence, where it is most likely a name (keyboards phase 4a, rule 2).
        if (word != lower && word != lower.replaceFirstChar { it.titlecase(Locale.ROOT) }) return null
        val replacement = (corrections ?: replacements)[lower] ?: return null
        return when {
            autoCapitalize && replacement.startsWith("i'") -> replacement.replaceFirstChar { 'I' }
            word.first().isUpperCase() -> replacement.replaceFirstChar { it.titlecase(Locale.ROOT) }
            else -> replacement
        }
    }
}
