/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp.latin

/**
 * English words written for one another because they sound or look alike, not because a finger slipped: "bigger then
 * the", "when their is no", "could of been", "a letter form my". Nothing about the taps speaks for them, and their
 * letters say too little: `form` is typed for one `from` in ninety, twenty times as often as two letters are swapped
 * elsewhere.
 *
 * All of them are common words, so [ListedSlips] weighs them only once the next word is typed, and the words around
 * must bring most of what the limit asks. In 2.4 million words of comments, everyday sentences, tweets and text
 * messages that changed 11 words, nine of them rightly; written for one another on purpose, one in nine to two in three
 * are found. `of` for `have` is the one mix-up that needs a certain word before it: only `could`, `must` and their like
 * are ever followed by it ([AUXILIARIES]), and two of nine changes elsewhere were wrong ("still of the belief", "a new
 * version").
 *
 * Not every pair, nor both ways: the words around tell too badly whether `too` was written for `to`, `quite` for
 * `quiet`, or `whose` for `who's`, and `they're` is hardly ever found.
 */
internal object MixUps {
    /** The words each may have been written for. */
    private val MEANT: Map<String, List<String>> = mapOf(
        "form" to listOf("from"), "from" to listOf("form"),
        "then" to listOf("than"), "than" to listOf("then"),
        "there" to listOf("their"), "their" to listOf("there"),
        "weather" to listOf("whether"), "whether" to listOf("weather"),
        "past" to listOf("passed"), "passed" to listOf("past"),
        "where" to listOf("were"), "of" to listOf("have"), "to" to listOf("too"), "quiet" to listOf("quite"),
        "loose" to listOf("lose"), "chose" to listOf("choose"), "advise" to listOf("advice"),
    )

    /**
     * Words the strip alone offers for one another: here it costs nothing that the words around tell too little, and
     * the one who mixes them up looks for the other one there. No word that begins many commoner ones (`no` for
     * `know`): they would lose their place to it at every start.
     */
    private val OFFERED: Map<String, List<String>> = listOf(
        listOf("their", "there", "they're"), listOf("to", "too"), listOf("were", "where"), listOf("whose", "who's"),
        listOf("lose", "loose"), listOf("quite", "quiet"), listOf("choose", "chose"), listOf("advice", "advise"),
        listOf("affect", "effect"), listOf("accept", "except"), listOf("breath", "breathe"), listOf("bare", "bear"),
        listOf("brake", "break"), listOf("peace", "piece"), listOf("hear", "here"), listOf("weak", "week"),
        listOf("principal", "principle"), listOf("stationary", "stationery"), listOf("complement", "compliment"),
    ).flatMap { group -> group.map { word -> word to group - word } }.toMap() + ("payed" to listOf("paid"))

    /**
     * What a mix-up costs, in the nats of [SlipOdds]: less than mix-ups are rare, since only seventeen words are ever
     * asked about. The words around must still favour the other one four hundred to one.
     */
    const val COST = -2.0

    /**
     * The words after which `have` is heard as `of`, `not` between them or not: "could of been", "I'd of", "must not
     * of".
     */
    private val AUXILIARIES = setOf("could", "should", "would", "must", "might", "may")

    /**
     * What "to much" costs as a "too much". Where the words before leave the one twenty times rarer than the other
     * ("it's to much", "eat to much"), it is hardly ever written but by mistake. Behind "led", "due" or "amounts" it
     * is not that rare.
     */
    private const val COST_BEFORE_MUCH = 1.0

    /** What a mix-up costs that the words on both sides leave no other reading: "id prefer that", "half passed two". */
    private const val COST_WHERE_SURE = 3.5

    /**
     * What [typed], folded, may have been written for after [before], the words before it, and in front of [next], the
     * next word or number, folded.
     */
    fun readings(typed: String, before: List<String>, next: String): List<SlipOdds.Reading> {
        fun sure(meant: String) = listOf(SlipOdds.Reading(meant, COST_WHERE_SURE))
        val last = before.lastOrNull()
        return when {
            typed == "to" && next == "much" -> listOf(SlipOdds.Reading("too", COST_BEFORE_MUCH))
            typed == "id" && next in AFTER_I_WOULD && mayStandBeforeI(before) -> sure("i'd")
            typed == "passed" && last in WENT -> sure("past")
            // Somebody "passed two years ago" or "passed three exams", which the counts, that know "past two" so much
            // better, would change.
            typed == "passed" && isCounted(next) ->
                if (last != null && (last in BEFORE_PAST || isCounted(last))) sure("past") else emptyList()
            else -> meantBy(typed, before).map { SlipOdds.Reading(it, COST) }
        }
    }

    /**
     * [typed], folded, a plural after [before], as the one who owns what comes [next], where no plural can stand:
     * "this mornings news", "my mums car". Else null.
     */
    fun ownerOf(typed: String, before: List<String>, next: String): String? =
        if (isOwner(typed, before) && next !in NO_THING && !(typed in TIMES && next in NO_THING_OF_A_TIME)) {
            typed.dropLast(1) + "'s"
        } else {
            null
        }

    /**
     * How far such an owner leads its plural, whatever the list has more of. Most plurals are far commoner than their
     * possessive (`months` fifteen times, `mums` twice), but in other places than behind "this" and "my mum", and of
     * neither do the tables know what follows. Only the next word may still speak for the plural.
     */
    const val OWNER_LEADS = 6.0

    /**
     * Whether only the next word tells what [typed] is: "o well" begins as "I think" does, "id say" as "is that", "the
     * project id is" as "the project is due", and "who ate my" as "who are my".
     */
    fun waitsForNextWord(typed: String): Boolean = typed in WAIT_FOR_NEXT

    private val WAIT_FOR_NEXT = setOf("o", "id", "ate", "thus", "kn")

    /** A tap near the edge can favour a much more common neighbour even in ordinary prose. */
    fun keepTyped(typed: String, replacement: String, before: List<String>, next: String?): Boolean {
        val last = before.lastOrNull()
        return when (typed) {
            // Keep "account id required". Bare "this" and "that" also precede "is" and "I'd".
            "id" -> last in LatinLanguageProvider.ARTICLES_AND_POSSESSIVES || last in ID_KINDS ||
                next in ID_LABELS && (before == WordChance.SENTENCE_START || !mayStandBeforeI(before))
            "their" -> replacement == "there" && PhraseContext.waitForThird(before, next)
            "there" -> replacement == "their" && last == "by" && (next == "last" || next == "next")
            "ate" -> replacement == "are" && next in AFTER_ATE
            "thus" -> replacement == "this" && next in SUBJECTS
            "tight" -> replacement == "right" && next in AFTER_TIGHT
            "threw" -> replacement == "three" && (last in SUBJECTS || last == "nearly" || last == "almost")
            "tram" -> replacement == "team" && (last in DETERMINERS || last in TRANSIT)
            "hob" -> replacement == "job" && (last in DETERMINERS || last in COOKING)
            "nut" -> replacement == "but" && (last in DETERMINERS || last == "something" || next in AFTER_NUT)
            else -> false
        }
    }

    private val ID_KINDS = setOf(
        "user", "account", "type", "login", "member", "student", "employee", "device", "client", "customer", "project",
        "transaction", "order", "product", "photo", "ticket", "message", "session", "request", "group",
    )
    private val ID_LABELS = setOf("card", "number", "code", "required", "key", "name", "field", "format")

    private val AFTER_ATE = setOf("already", "earlier", "yesterday", "breakfast", "lunch", "dinner", "together")
    private val SUBJECTS = setOf("i", "you", "he", "she", "we", "they", "it")
    private val DETERMINERS = setOf("a", "the", "my", "your", "this", "that", "our", "their")
    private val TRANSIT = setOf("catch", "caught", "take", "took", "by", "ride", "rode")
    private val COOKING = setOf("gas", "electric", "induction", "ceramic", "kitchen")
    private val AFTER_TIGHT = setOf("corner", "budget", "deadline", "grip", "schedule", "squeeze", "fit")
    private val AFTER_NUT = setOf("free", "allergy", "allergies", "butter", "milk")

    /** The words [typed], folded, may have been written for after [before], the words before it. */
    fun meantBy(typed: String, before: List<String>): List<String> =
        if (typed == "of" && !endsInAuxiliary(before)) emptyList() else MEANT[typed].orEmpty()

    /** The words to offer beside [typed], folded, after [before]: the same and those of [OFFERED]. */
    fun offeredFor(typed: String, before: List<String>): List<String> =
        (OFFERED[typed].orEmpty() + meantBy(typed, before)).distinct()

    // A noun in "the might of a country", "a must of the season", or a month in "May of last year".
    private val BEFORE_NOUN = setOf(
        "a", "the", "his", "her", "my", "your", "our", "their", "its", "full", "military", "great", "sheer",
    )
    private val NEGATIONS = setOf("not", "never")
    private val ADVERBS = setOf("just", "already", "probably", "also", "only", "really", "still", "surely", "easily")
    private val SHORT_FORMS = setOf(
        "can't", "needn't", "won't", "i'd", "you'd", "we'd", "he'd", "she'd", "it'd", "they'd",
        "that'd", "there'd", "who'd", "what'd",
    )

    private fun endsInAuxiliary(before: List<String>, withVerb: Boolean = false): Boolean {
        val last = before.lastOrNull() ?: return false
        val previous = before.getOrNull(before.size - 2)
        if (last == "may" && (previous == "of" || previous == "in" || previous == "last")) return false
        if ((last == "might" || last == "must") && previous in BEFORE_NOUN) return false
        val verb = if (last in NEGATIONS || withVerb && last in ADVERBS) previous ?: return false else last
        if (verb.removeSuffix("n't") in AUXILIARIES) return true
        return if (withVerb) verb in SHORT_FORMS else verb.endsWith("'d")
    }

    /** An extra word can settle "wouldn't of known" or "they'd of asked". */
    fun needsHave(before: List<String>, next: String): Boolean =
        (next == "to" || Contractions.isParticiple(next)) && endsInAuxiliary(before, withVerb = true)

    // "Id of known users" may be a label. Wait for a clause like "if only" and a verb.
    fun missedWould(first: String, before: List<String>, next: String): String? {
        if (!afterIfOnly(before) && before.lastOrNull() !in BEFORE_WOULD) return null
        if (!Contractions.isParticiple(next)) return null
        return when (first) {
            "id" -> "i'd"
            "shed" -> "she'd"
            "wed" -> "we'd"
            else -> null
        }
    }

    private val BEFORE_WOULD = setOf("wish", "wished", "thought", "hoped", "knew", "bet", "guessed", "suppose")
    private fun afterIfOnly(before: List<String>) = before.size == 2 && before[0] == "if" && before[1] == "only"

    private fun mayStandBeforeI(before: List<String>): Boolean =
        before == WordChance.SENTENCE_START || mayPrecedePronoun(before.lastOrNull()) || afterIfOnly(before)

    fun mayPrecedePronoun(last: String?): Boolean = last in BEFORE_I

    private val BEFORE_I = setOf(
        "and", "but", "so", "if", "think", "because", "cause", "cuz", "bc", "yeah", "yes", "no", "well", "honestly",
        "that", "when", "then", "or", "guess", "hope", "maybe", "personally", "tbh", "lol", "ok", "okay", "sure",
        "though", "wish", "said", "oh", "actually", "where", "what", "which", "thought", "knew", "say", "sorry",
        "man", "otherwise", "know", "believe", "promised", "afraid", "suppose", "told", "bet", "perhaps",
    )

    /** Verbs and what stands before them after `I'd`, none of which follows an `id`. */
    private val AFTER_I_WOULD = setOf(
        "better", "really", "done", "had", "heard", "seen", "help", "buy", "told", "thought", "only",
        "love", "like", "say", "rather", "be", "been", "prefer", "have", "go", "never", "still", "probably",
        "definitely", "hate", "want", "appreciate", "recommend", "suggest", "guess", "bet", "argue", "known", "assume",
        "imagine", "kill", "die", "get", "take", "give", "try", "do", "make", "gladly", "happily",
    )

    /** What one goes "past" behind, whatever comes next: "he walked passed me". */
    private val WENT = setOf(
        "walked", "walking", "went", "go", "goes", "going", "gone", "drove", "driving", "ran", "running", "rode",
        "riding", "flew", "flying",
    )

    /** And what "past" may follow before a number, beside another number: "half passed six", "the passed two years". */
    private val BEFORE_PAST = setOf("half", "quarter", "minutes", "the", "these", "this")

    private fun isCounted(word: String): Boolean = word in NUMBERS || word.isNotEmpty() && word.all { it.isDigit() }

    private val NUMBERS = setOf(
        "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "fifteen",
        "twenty", "thirty", "forty", "fifty",
    )

    /**
     * Whether [typed] after [before] is one whose own the next word names, and lacks its apostrophe: "this years team",
     * "last nights game", "my moms car". The plural is said in "the last weeks" and "his last years", behind what may
     * "last months", and some say "my moms took me", of one or of two.
     */
    private fun isOwner(typed: String, before: List<String>): Boolean = when (before.lastOrNull()) {
        "this" -> typed in TIMES
        "last", "next" -> typed in TIMES && before.getOrNull(before.size - 2) !in BEFORE_LAST_TIMES
        "my", "your", "his", "her" -> typed in PARENTS
        else -> false
    }

    val TIMES: Set<String> = setOf("years", "weeks", "months", "nights", "mornings", "seasons")
    val PARENTS: Set<String> = setOf("moms", "mums", "dads")

    /** What stands before a plural, the verb of "it may last months" among it. */
    private val BEFORE_LAST_TIMES = setOf(
        "the", "my", "your", "his", "her", "its", "our", "their", "these", "those", "few", "two", "couple", "will",
        "can", "could", "may", "might", "should", "would", "must", "won't", "can't", "don't", "doesn't", "didn't",
        "batteries", "usually", "often", "easily",
    )

    /** What names nothing they could own, and stands behind the plural, or behind a slip of the singular. */
    private val NO_THING = setOf(
        "of", "and", "or", "but", "in", "at", "on", "to", "for", "with", "without", "from", "by", "about", "as", "than",
        "that", "who", "when", "where", "while", "if", "because", "until", "unless", "since", "so", "before", "after",
        "ago", "later", "earlier", "longer", "both", "just", "always", "never", "still", "really", "already",
        "instead", "depending", "i", "i'm", "i've", "i'd", "i'll", "you", "he", "she", "it", "it's", "we", "we're",
        "we've", "they", "is", "are", "was", "were", "am", "be", "have", "had", "has", "do", "does", "did", "will",
        "would", "can", "could", "should", "might", "may", "dont", "don't", "didnt", "didn't", "wont", "won't", "say",
        "said", "says", "tell", "told", "get", "got", "take", "took", "make", "made", "give", "gave", "go", "went",
        "come", "came", "want", "wanted", "love", "loved", "like", "liked", "let", "used", "seem", "seems",
    )

    /** And behind a time alone: "my mums a nurse" and "my dads old car" lack an apostrophe, "this months old" none. */
    private val NO_THING_OF_A_TIME = setOf(
        "old", "a", "an", "the", "these", "my", "our", "their", "some", "many", "more", "all", "there", "rather",
        "beyond", "past", "under", "between", "through", "during", "though", "although", "maybe", "perhaps", "given",
        "assuming",
    )

    fun isMixUp(typed: String, meant: String): Boolean =
        meant in MEANT[typed].orEmpty() || typed == "too" && meant == "to" ||
            typed == "if" && meant == "of" || typed == "of" && meant == "if" ||
            typed == "out" && meant == "our" || typed == "our" && meant == "out" ||
            typed == "them" && meant == "then" || typed == "then" && meant == "them" ||
            typed == "good" && meant == "food" || typed == "food" && meant == "good" ||
            typed == "in" && meant == "on" || typed == "on" && meant == "in" ||
            (typed == "they're" || meant == "they're") && meant in OFFERED[typed].orEmpty()
}
