package dev.patrickgold.florisboard.ime.nlp.latin

/** The next word can settle a phrase even when both spellings are common words. */
internal object PhraseContext {
    private val afterRight = setOf(
        "arm", "ear", "elbow", "eye", "foot", "hand", "knee", "leg", "shoulder", "shoe", "sock", "wrist",
    )
    private val afterWelcome = setOf("bag", "email", "gift", "letter", "message", "pack", "packet", "speech")

    fun possessive(middle: String, next: String): Boolean = when (middle) {
        "right" -> next in afterRight
        "welcome" -> next in afterWelcome
        else -> false
    }

    // "It's to hot" but "go to Hot Springs" and "the key is to work".
    private val degrees = setOf(
        "hot", "cold", "expensive", "cheap", "loud", "quiet", "small", "big", "heavy", "early", "late",
        "slow", "fast", "dark", "bright", "tall", "short", "far", "hard", "easy", "busy", "tired",
    )
    private val links = setOf("it's", "that's", "i'm", "we're", "they're", "you're", "he's", "she's", "was", "were")

    fun too(before: String, next: String): Boolean {
        val last = before.trimEnd(' ').substringAfterLast(' ').substringAfterLast('\n').lowercase()
        return next in degrees && last in links
    }
}
