package dev.patrickgold.florisboard.ime.nlp.latin

import java.util.Locale

/** Common English typing errors that the frequency dictionary also contains as words. */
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

    fun correctionFor(word: String, language: String, autoCapitalize: Boolean): String? {
        if (!language.equals("en", ignoreCase = true)) return null
        val lower = word.lowercase(Locale.ROOT)
        // Preserve acronyms and mixed-case identifiers. Title case still works at a sentence start.
        if (word != lower && word != lower.replaceFirstChar { it.titlecase(Locale.ROOT) }) return null
        val replacement = replacements[lower] ?: return null
        return when {
            autoCapitalize && replacement.startsWith("i'") -> replacement.replaceFirstChar { 'I' }
            word.first().isUpperCase() -> replacement.replaceFirstChar { it.titlecase(Locale.ROOT) }
            else -> replacement
        }
    }
}
