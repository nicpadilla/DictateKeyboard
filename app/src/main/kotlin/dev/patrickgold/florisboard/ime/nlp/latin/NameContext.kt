package dev.patrickgold.florisboard.ime.nlp.latin

/** Cues for a name that the English dictionary lacks. */
internal object NameContext {
    // Lowercase typing gives less evidence. Require letters that tend to occur together.
    const val MIN_LETTER_SCORE = -3.5

    private val greetings = setOf(
        "hi", "hello", "hey", "dear", "thanks", "welcome", "congrats", "congratulations", "bye", "goodbye",
    )
    private val titles = setOf("uncle", "aunt", "professor", "coach", "mr", "ms", "mrs", "dr")
    private val introductions = setOf("am called", "goes by", "meet you", "spoke to")
    private val relations = setOf(
        "brother", "sister", "cousin", "friend", "wife", "husband", "daughter", "son", "teacher", "roommate",
        "dad", "mom", "grandpa", "grandma", "boss", "neighbor", "colleague",
    )
    private val possessives = setOf("my", "his", "her", "their", "our", "your")
    private val twoWordGreetings = setOf(
        "thank you", "happy birthday", "happy anniversary", "good morning", "good afternoon",
        "good evening", "good night", "good luck", "welcome back", "thanks again", "take care", "many thanks",
    )

    /** Outside greetings and introductions, require a capital or two competing names. */
    fun fits(word: String, before: List<String>, bothNames: Boolean = false): Boolean {
        if (before.isEmpty() || word.length !in 4..22 || !word[0].isLetter() ||
            (1 until word.length).any { !word[it].isLowerCase() }
        ) return false
        val last = before.last().removeSuffix(",").lowercase()
        val previous = before.getOrNull(before.lastIndex - 1)?.lowercase()
        if (last == "named" || last == "is" && previous == "name") return true
        if (before.size == 1 && last in greetings) return true
        if (before.size == 2 && "$previous $last" in twoWordGreetings) return true
        if (!bothNames && !word[0].isUpperCase()) return false
        return last.removeSuffix(".") in titles ||
            last in relations && previous in possessives ||
            "$previous $last" in introductions
    }
}
