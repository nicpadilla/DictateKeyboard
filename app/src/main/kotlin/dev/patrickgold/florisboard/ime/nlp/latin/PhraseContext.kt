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

    private val owners = setOf(
        "house", "car", "dog", "cat", "family", "phone", "address", "money", "job", "team", "school",
        "website", "decision", "idea", "opinion", "apartment",
    )
    private val pluralOwners = setOf("parents", "kids", "children", "friends", "names", "cars", "dogs", "cats")
    private val takesObject = setOf(
        "saw", "see", "visit", "visited", "met", "like", "love", "lost", "sold", "bought", "found", "forgot",
        "borrowed", "called", "know", "remember", "took", "left", "read", "checked", "stole",
    )
    private val takesClause = setOf("think", "said", "says", "sure", "hope", "guess", "because", "if", "maybe")
    private val predicates = setOf("ready", "late", "busy", "happy", "tired", "sorry", "wrong", "hungry", "asleep")
    private val formsOfBe = setOf("is", "are", "was", "were")
    private val singular = setOf("is", "was", "has", "looks", "seems")
    private val plural = setOf("are", "were", "have", "look", "seem")

    /** Wait for the second word where the first alone is ambiguous, as in "their going away party". */
    fun theirForm(typed: String, before: String, next: String, last: String? = null): String? {
        if (typed != "there" && typed != "their" && typed != "they're") return null
        val left = before.substringAfterLast('\n').trimEnd()
        val previous = left.substringAfterLast(' ').lowercase()
        val clause = left.isEmpty() || left.last() in ".!?" || previous in takesClause
        val wanted = when {
            last == null && typed == "there" && (next in owners || next in pluralOwners) &&
                previous in takesObject -> "their"
            !clause -> return null
            last == null && next in formsOfBe -> "there"
            last == null && next in predicates && typed == "there" -> "they're"
            last == "to" && next == "going" -> "they're"
            last == "on" && next == "working" -> "they're"
            last == "for" && next == "waiting" -> "they're"
            next in owners && last in singular || next in pluralOwners && last in plural -> "their"
            else -> return null
        }
        return wanted.takeUnless { it == typed }
    }
}
