package dev.patrickgold.florisboard.ime.nlp.latin

/** Cues for a name that the English dictionary lacks. */
internal object NameContext {
    // Romanized given names often join two short syllables, as in "Min-gyu" and "Hye-won".
    // Require a pair: "gyu" on its own can still be a transposition of "guy".
    private val syllables = setOf(
        "ae", "ah", "an", "bae", "baek", "bak", "beom", "bin", "chae", "chan", "chang", "cheol", "chi", "chil",
        "cho", "choi", "chul", "da", "dae", "do", "dong", "duk", "eun", "gae", "geun", "gun", "gwang", "gyeong",
        "gyu", "gyun", "ha", "hae", "haeng", "han", "hee", "heon", "ho", "hong", "hoon", "hsi", "hsin", "hua",
        "huan", "hui", "hwa", "hwan", "hye", "hyeon", "hyo", "hyuk", "hyun", "il", "im", "in", "ja", "jae",
        "jeong", "ji", "jin", "jo", "jong", "joo", "joon", "joong", "ju", "jun", "jung", "kang", "keun", "ki",
        "kil", "kim", "kook", "kwan", "kyu", "kyun", "kyung", "lee", "ling", "mei", "men", "mi", "min", "myung",
        "na", "nam", "oh", "park", "ri", "rin", "rong", "sang", "seo", "seok", "seon", "seong", "seung", "shi",
        "shin", "sik", "soo", "sook", "su", "suh", "suk", "sun", "sung", "tae", "taek", "tung", "won", "woo",
        "woon", "yau", "ye", "yee", "yeo", "yeon", "yeong", "yi", "yong", "yoo", "yoon", "young", "yu", "yun",
    )
    private val suffixTitles = setOf("chan", "kun", "san", "sama", "sensei")

    fun hyphenated(left: String, right: String): Boolean =
        left.length >= 2 && (left in syllables && right in syllables ||
            right in suffixTitles && left.last() in "aeioun" && left.all { it in 'a'..'z' })

    fun startsName(left: String): Boolean = left in syllables

    fun endsName(right: String): Boolean = right in syllables || right in suffixTitles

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
