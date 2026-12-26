package dev.patrickgold.florisboard.ime.nlp.latin

import java.util.Locale

/**
 * Common English typing errors: a few chosen by hand, over the bundled table of common misspellings
 * ([PackedFixes.corrections]), built by tools/glide-dict/generate_corrections.py so that no misspelling in it is a word
 * and every correction is.
 */
internal object EnglishTypingCorrections {
    // Keep ambiguous words (its, were, well, ill, hell, shell, shed, wed, cant, wont, lets) out.
    // Frequency alone cannot decide whether those words need an apostrophe.
    private val apostrophesAndSlips = mapOf(
        "teh" to "the", "hte" to "the", "thsi" to "this", "tihs" to "this",
        "wiht" to "with", "wih" to "with", "becuase" to "because", "beacuse" to "because",
        "recieve" to "receive", "seperate" to "separate", "definately" to "definitely",
        "im" to "i'm", "ive" to "i've", "youre" to "you're", "theyre" to "they're",
        "youve" to "you've", "weve" to "we've", "theyve" to "they've",
        "dont" to "don't", "doesnt" to "doesn't", "didnt" to "didn't",
        "isnt" to "isn't", "arent" to "aren't", "wasnt" to "wasn't", "werent" to "weren't",
        "hasnt" to "hasn't", "havent" to "haven't", "hadnt" to "hadn't",
        "couldnt" to "couldn't", "wouldnt" to "wouldn't", "shouldnt" to "shouldn't",
        "mustnt" to "mustn't", "neednt" to "needn't", "mightnt" to "mightn't",
        "wherell" to "where'll", "whend" to "when'd", "whenre" to "when're",
        "whyve" to "why've", "whyll" to "why'll", "whichll" to "which'll",
    )

    /**
     * Two words that no dictionary has as one. The word list and the table of what is left as typed took these from web
     * addresses and tags, so nothing read the missed space in them.
     */
    private val writtenApart = listOf(
        "ad hoc", "air force", "all day", "all good", "all over", "best friend", "best friends", "board games",
        "by the way", "coffee shop", "de facto", "dim sum", "every night", "every time", "fast food",
        "for real", "for sure", "full time", "gift card", "good enough", "good friend", "good luck", "good time",
        "hard drive", "heart attack", "heart rate", "high school", "Hong Kong", "ice cream", "in between", "in charge",
        "in depth", "just saying", "late night", "let's go", "love life", "much needed", "nail polish", "net worth",
        "of course", "old school", "on sale", "part time", "per se", "phone call", "real estate", "red wine",
        "road trip", "San Diego", "screen time", "shut up", "sit down", "sold out", "thank you", "too good",
        "weight loss", "well done", "zip code",
    ).associateBy { apart -> apart.filter { it.isLetter() }.lowercase(Locale.ROOT) }

    private val replacements = apostrophesAndSlips + writtenApart

    /** How [word], one of the word list, is written if it is two that belong apart: `ice cream` for `icecream`. */
    fun apart(word: String): String? = writtenApart[word]

    /**
     * The table as the provider keeps it: [withTable]'s merged fixes, and the misspellings of the table that are also a
     * name's spelling (`carmel`, `cleary`). Those are answered only when typed in lower case (keyboards project, phase
     * 4a): capitalised they are most likely the name, at the start of a sentence as anywhere else.
     */
    class Table(val fixes: Map<String, String>, val lowerCaseOnly: Set<String>)

    /** The entries above on their own, for when the table could not be read. */
    val HAND_PICKED = Table(replacements, emptySet())

    /**
     * [table] with the entries above laid over it. They win a clash because each was chosen by hand for this keyboard.
     * Asked one after the other and not merged into a third map, since the table is tens of thousands of entries that
     * are packed.
     */
    fun withTable(table: Map<String, String>): Map<String, String> = object : AbstractMap<String, String>() {
        override fun containsKey(key: String): Boolean = key in replacements || table.containsKey(key)

        override fun get(key: String): String? = replacements[key] ?: table[key]

        // Only for whoever wants to see them all; no key press does.
        override val entries: Set<Map.Entry<String, String>> get() = (table + replacements).entries
    }

    /**
     * Whether [word], in small letters, is one of the slips of the commonest words above. Not two words written as one:
     * a Goodluck or a Hongkong of the user's own is meant as often as those are.
     */
    fun isCommonSlip(word: String): Boolean = word in apostrophesAndSlips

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
        val replacement = Contractions.apostropheSlip(lower) ?: (corrections ?: replacements)[lower] ?: return null
        return when {
            autoCapitalize && replacement.startsWith("i'") -> replacement.replaceFirstChar { 'I' }
            else -> withFirstCapital(replacement, capitalized = word.first().isUpperCase())
        }
    }
}
