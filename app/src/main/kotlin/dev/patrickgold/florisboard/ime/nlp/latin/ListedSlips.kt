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

import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate

/**
 * Whether a word of the English list was a slip of another one: `thr` in "I just thr", `hone` in "just got hone from".
 *
 * Asked twice: at Space, where most slips are plain already, and of what Space left once more when the next word is
 * finished. One sum decides, in nats, for the typed word against each word it may be a slip of ([SlipOdds.readings])
 * or, once the next word is there, mixed up with ([MixUps]):
 *
 *     how likely the slip + ln P(word | the two words before) + ln P(next word | the word before, word)
 *
 * each less the same of the word as typed ([WordChance]). Nothing else is asked: no least frequency for either word, no
 * least agreement of one side, no rule for first letters or endings. Each of those was tried beside the sum, and gave
 * up as many slips as it saved right words; a rare typed word, an unlikely slip or a next word that fits as well
 * already count against the change in the sum. Only of what the words around say a part is left out where they speak
 * very loudly for a key beside the one that was hit ([Lead]).
 *
 * Of a hundred changes in what people really type about 97 are right, and in text without slips it changes one word in
 * 10,000. Two questions the sum cannot answer are asked only of a change about to be made, so that typing costs nothing
 * more: whether the words before are English at all ([unknownShare]) and whether this user means the word ([isMeant]).
 *
 * A word the list lacks can be asked about too, at the price of a word seen once in nine million. That is how a
 * contraction with a slip in it is found (`dknt`), which the corrector for such words does not see through.
 *
 * Pure over the list, the tables and the keys it is given, so that the tests and the replay run what the keyboard runs.
 */
internal class ListedSlips(
    private val words: SlipOdds.Words,
    private val placeOf: (String) -> Int,
    private val chance: WordChance,
    private val keys: SlipOdds.Keys?,
) {
    /**
     * A word the typed one was more likely, or less, than itself: how far it leads the typed word, in nats.
     *
     * That is the [sum] of what speaks for it, less a part of what the words around say beyond [PLAINLY_SAID].
     * [around] is what they say, that is how much better the word goes with them than the typed one does, over how much
     * commoner it is anyway; and minus infinity where they are taken at their word. A tap on the border between two
     * keys says nothing, so they decide alone there, and the louder they speak the more they exaggerate: a pair the
     * tables left out for being rare counts as next to impossible. "The last rays" became "days", "lick up" "pick up"
     * and "have you dug into" "dig".
     */
    class Lead(val word: String, private val sum: Double, private val around: Double = Double.NEGATIVE_INFINITY) {
        val nats: Double = sum - EXAGGERATED * maxOf(0.0, around - PLAINLY_SAID)

        /** The same once the next word is there and says [next] for it. */
        fun with(next: Double) = Lead(word, sum + next, around + next)
    }

    /**
     * How far each reading of [typed] leads it by the slip and by [before], the words before it. The same for every
     * letter of the next word, which only [afterNextWord] weighs. Readings that cannot lead by more than [over] may be
     * missing.
     */
    fun leads(
        typed: String,
        taps: FloatArray?,
        before: List<String>,
        over: Double = Double.NEGATIVE_INFINITY,
    ): List<Lead> {
        // Even a word that is certain here leads by no more than the typed one lacks, less what the slip costs.
        val slipOver = over + chance.after(before)(typed)
        return leads(typed, before, SlipOdds.readings(typed, taps, keys, words, slipOver))
    }

    /**
     * The same for the words [typed] is mixed up with ([MixUps]), in front of [next]: for [afterNextWord] alone, never
     * at Space.
     */
    fun mixUps(typed: String, before: List<String>, next: String): List<Lead> =
        when {
            // At a clause start a plural after "thee" usually follows a doubled e. Keep "I love thee".
            typed == "thee" && before == WordChance.SENTENCE_START && next.length > 3 &&
                next.endsWith('s') && !next.endsWith("ss") && placeOf(next.dropLast(1)) >= 0 ->
                listOf(Lead("the", LAST_LETTER_TWICE * 2))
            else -> MixUps.ownerOf(typed, before, next)?.let { listOf(Lead(it, MixUps.OWNER_LEADS)) }
                ?: leads(typed, before, MixUps.readings(typed, before, next))
        }

    /** The same for every word the strip offers beside [typed] for being mixed up with it ([MixUps.offeredFor]). */
    fun offeredMixUps(typed: String, before: List<String>): List<Lead> =
        leads(typed, before, MixUps.offeredFor(typed, before).map { SlipOdds.Reading(it, MixUps.COST) })

    private fun leads(typed: String, before: List<String>, readings: List<SlipOdds.Reading>): List<Lead> {
        if (readings.isEmpty()) return emptyList()
        val here = chance.after(before)
        val asTyped = here(typed)
        return readings.map {
            val lead = here(it.word) - asTyped
            if (it.byTap && typed.length > SHORT) {
                Lead(it.word, it.slip + lead, around = lead - chance.alone(it.word) + chance.alone(typed))
            } else {
                Lead(it.word, it.slip + lead)
            }
        }
    }

    /** How far [word] leads [typed] after [before] if no slip was made and [typed] is only its beginning. */
    fun leadOfLonger(typed: String, word: String, before: List<String>): Double {
        val here = chance.after(before)
        return here(word) - here(typed)
    }

    /**
     * The reading that leads [typed] most once [next] is finished, of the [leads] it had after [before], or null when
     * none leads by more than [limit]. [next] is null where it is no word, a number or a symbol: then what was
     * known before it stands. An `o` that calls out ("o well") stays.
     */
    fun afterNextWord(typed: String, leads: List<Lead>, before: List<String>, next: String?, limit: Double): Lead? =
        if (typed == "o" && next in AFTER_O) null else byNextWord(typed, leads, before, next, limit).firstOrNull()

    /** The same for every reading that leads by more than [limit], the likeliest first. */
    fun byNextWord(
        typed: String,
        leads: List<Lead>,
        before: List<String>,
        next: String?,
        limit: Double,
    ): List<Lead> {
        fun nextAfter(word: String): Double = if (next == null) 0.0 else chance.after((before + word).takeLast(2))(next)
        // A next word says a dozen nats at the most, so most readings need not be looked up.
        val near = leads.filter { it.nats > limit - MOST_A_NEXT_WORD_SAYS }
        if (near.isEmpty()) return emptyList()
        val asTyped = nextAfter(typed)
        return near.map { lead ->
            val twice = if (next != null && isLastLetterTwice(typed, lead.word)) LAST_LETTER_TWICE else 0.0
            lead.with(next = nextAfter(lead.word) - asTyped + twice)
        }.filter { it.nats > limit }.sortedByDescending { it.nats }
    }

    /**
     * Whether [typed] is [word], one of the commonest, with its last letter hit twice, and a rare word besides: `thee`,
     * `inn`, `bee`, `wee`. `soo` is drawn out on purpose.
     */
    private fun isLastLetterTwice(typed: String, word: String): Boolean =
        typed.length == word.length + 1 && typed.startsWith(word) && typed.last() == word.last() &&
            placeOf(word) in 0 until VERY_COMMON && placeOf(typed) >= RARE && typed != "soo"

    /**
     * The reading that leads [typed] most at Space, of the [leads] it had, or null when none leads by more than
     * [limit]. A single letter is read as another one there, and never as a word: "size f" and "part f" would end in
     * `of`.
     */
    fun atSpace(typed: String, leads: List<Lead>, limit: Double): Lead? =
        most(if (typed.length > 1) leads else leads.filter { it.word.length == 1 }, limit)

    private fun most(leads: List<Lead>, limit: Double): Lead? =
        leads.maxByOrNull { it.nats }?.takeIf { it.nats > limit }

    /**
     * Whether this user has written [typed] before and meant it, so that it is not changed into [change] now: earlier
     * in this field ([earlier], the words before each place it stands at), or [LEARNED_TIMES] times or more in what the
     * keyboard learned ([learned], each word it followed and how often).
     *
     * Having written it is not enough. People repeat their slips: of the rarer words that stood in the same person's
     * text before, those that the words around them spoke against there were the same slip every time, 607 of 607, and
     * those nothing spoke against were meant in 784 of 830. So a place counts only where the same sum, without the taps
     * nobody kept, does not speak for [change] ([SPOKEN_AGAINST]).
     *
     * Never for one of the commonest words: that `if` was meant a line above says nothing about this one.
     */
    fun isMeant(typed: String, change: String, earlier: Sequence<List<String>>, learned: Map<String, Int>): Boolean {
        if (placeOf(typed) in 0 until COMMONEST) return false
        val slip = when {
            MixUps.isMixUp(typed, change) -> MixUps.COST
            else -> SlipOdds.readings(typed, taps = null, keys, words).firstOrNull { it.word == change }?.slip
                ?: SlipOdds.SEVERAL_WITHOUT_TAPS
        }
        fun isMeantAfter(before: List<String>): Boolean {
            val here = chance.after(before)
            return slip + here(change) - here(typed) < SPOKEN_AGAINST
        }
        return earlier.any(::isMeantAfter) ||
            learned.entries.sumOf { (previous, times) -> if (isMeantAfter(listOf(previous))) times else 0 } >=
            LEARNED_TIMES
    }

    companion object {
        /**
         * What a change of [typed] must lead by, at Space and once the next word is finished. In 256,000 words people
         * typed or wrote, the last half a nat down to Balanced puts nine slips right for every right word it changes,
         * and the next would put fewer than five, where a wrong change annoys five times as much as a slip left.
         *
         * Two letters or one ask for half a nat more ([FEW_LETTERS]), or it would be only three: people write more of
         * them than the list knows of ("the og set up", "gb s"), and all are a key away from the commonest words.
         *
         * And for [UNDERRATED] more than that.
         */
        fun limit(strength: AutoCorrectStrength, typed: String): Double =
            limit(strength) + if (typed.length > SHORT) UNDERRATED[typed.lowercase()] ?: 0.0 else FEW_LETTERS

        private fun limit(strength: AutoCorrectStrength): Double = when (strength) {
            AutoCorrectStrength.CAUTIOUS -> 5.5
            AutoCorrectStrength.BALANCED -> 3.5
            AutoCorrectStrength.AGGRESSIVE -> 2.5
        }

        private const val FEW_LETTERS = 0.5

        /**
         * The most letters of a short word. Those are taken for slips as readily as the words around say, as most are:
         * leaving out a part of that as well would leave nine more standing for each right one kept.
         */
        private const val SHORT = 2

        /**
         * What the words around say for another word is taken for what it is up to [PLAINLY_SAID] nats, and half of
         * what they say beyond that ([EXAGGERATED]) is left out ([Lead]). Of the last changes made, those the words
         * around say little for are right ten times for each right word they change, and those they are eight nats
         * sure of not even once. In 800,000 words of posts and messages with the taps of 16 people this keeps one in
         * thirteen of the right words that were changed, and leaves one slip more standing in four hundred. Beyond
         * five nats it would keep one in nine for one slip in 160, which pays only for people who make few.
         */
        private const val PLAINLY_SAID = 6.0
        private const val EXAGGERATED = 0.5

        /**
         * Words that are far more common in what people say to one another than in the news and web pages the words
         * around are counted in, each a key from one that is common there, and by how much more that one must lead:
         * "please pet me" was "please let me", "you nerd" was "you need". Three nats for those that are hit by mistake
         * less than a tenth as often as they are meant. Of 53 slips among all of them it leaves 7 standing.
         */
        private val UNDERRATED = mapOf(
            "dove" to 3.0, "gif" to 3.0, "mmo" to 3.0, "oath" to 3.0, "onto" to 3.0, "pet" to 3.0, "rebase" to 3.0,
            "sued" to 3.0, "tears" to 3.0, "tuned" to 3.0, "bot" to 1.5, "fist" to 1.5, "goof" to 1.5, "gpt" to 1.5,
            "nerd" to 1.5, "nut" to 1.5, "sew" to 1.5, "vase" to 1.5,
        )

        /**
         * How much likelier typed letters that are a word already are all of it than the beginning of a longer one,
         * for what stands third in the strip. At 2 nats the word meant is among the first three in 404 of the 471
         * slips Space leaves, where it was in 316, and words typed right take 6 letters more, of 5,036, until they
         * stand there. At 3 it is 409 and 12.
         */
        const val FINISHED = 2.0

        /** How far behind the typed word another one is still offered in the strip: once in some 20,000 times. */
        const val LEAST_OFFERED = -10.0

        /**
         * What the lead must be higher by where the list knows none of the last three words, and a share of it where it
         * knows some ([unknownShare]).
         */
        const val UNKNOWN_BEFORE = 3.6

        /**
         * What the other word must lead by for Enter to write it in place of a word alone on its line, where nothing
         * else speaks for it: an entry of a list is often a name or a brand.
         */
        const val ALONE_ON_ITS_LINE = 6.0

        /**
         * Whether [word] stays before a full stop: an initial or another single letter, an abbreviation that ends with
         * one, and two plain words of the apostrophe pairs, whose contraction ends no sentence ("She is old and ill.").
         */
        fun staysAtFullStop(word: String): Boolean = word.length == 1 || word in STAY_AT_FULL_STOP

        /**
         * Whether [word], after [before], is what is counted there, an age, a graphics card or a unit that is a key
         * away from a common word: "55 yo", "a 1050 ti", "in 2 hr", which a loose tap would make "he", "8 pm" and "on".
         */
        fun isAfterItsNumber(word: String, before: CharSequence): Boolean =
            word in COUNTED && before.endsWith(' ') && before.trimEnd().lastOrNull()?.isDigit() == true

        private val AFTER_O = setOf(
            "well", "i", "no", "yes", "yeah", "yea", "my", "god", "lord", "man", "boy", "dear", "wow", "hello", "hi",
            "hey", "gosh", "shit", "damn", "please", "ye",
        )

        private val COUNTED = setOf(
            "yo", "ti", "am", "pm", "sec", "secs", "min", "mins", "hr", "hrs", "yr", "yrs",
            "mi", "km", "ft", "cm", "mm", "nm", "px", "pt", "mph", "rpm", "hz",
            "oz", "lb", "lbs", "kg", "mg", "ml", "cc", "hp", "kw", "gb", "tb",
        )

        private val STAY_AT_FULL_STOP = setOf(
            "mr", "ms", "mrs", "dr", "jr", "sr", "mt", "st", "id", "hwy", "ref", "mins", "mo", "cit", "ill", "lets",
        )

        private const val MOST_A_NEXT_WORD_SAYS = 12.0

        /**
         * How much less has to speak for one of the commonest words whose last letter was hit twice, once the next word
         * is there ([isLastLetterTwice]). Such a slip is seldom, and so much has to speak for it that two in ten were
         * put right; with this it is nearly seven. Of 270 places where people meant the rare word two are changed by
         * it, both of them "thee". The same at Space already would change over thirty.
         */
        private const val LAST_LETTER_TWICE = 3.0

        /** How far down the list the commonest words go here, and from where on a word is rare. */
        private const val VERY_COMMON = 100
        private const val RARE = 5000

        /** The lead of the other word from which on a place speaks for a slip there. */
        private const val SPOKEN_AGAINST = 1.0
        private const val LEARNED_TIMES = 3
        private const val COMMONEST = 3000
    }
}

/**
 * Whether the word after [before] stands in a code span: after an odd number of backticks on its line (keyboards
 * project, phase 7), as in "call `sizeof".
 */
internal fun inCodeSpan(before: CharSequence): Boolean =
    before.subSequence(before.lastIndexOf('\n') + 1, before.length).count { it == '`' } % 2 == 1

/**
 * Whether the word after [before] begins its token, at a space or behind an opening quote or bracket: the second half
 * of `log-on` and what follows a slash are no words of their own.
 */
internal fun standsAlone(before: CharSequence): Boolean = before.lastOrNull().let {
    it == null || it.isWhitespace() || it == '"' || it.category == CharCategory.START_PUNCTUATION ||
        it.category == CharCategory.INITIAL_QUOTE_PUNCTUATION
}

/** Whether the word before the cursor goes on in [after], the text behind it: the cursor stands inside a word. */
internal fun goesOnBehind(after: CharSequence): Boolean =
    after.firstOrNull()?.let { DictFold.isWordChar(it) || it.isDigit() || it == '\'' || it == '’' } == true

/** The word that follows the cursor on its line, with nothing but spaces between, in [after], the text behind it. */
internal fun wordBehind(after: CharSequence): String? =
    after.dropWhile { it == ' ' }.takeWhile { DictFold.isWordChar(it) || it == '\'' }.toString().ifEmpty { null }

/**
 * [strip] with [fix], what Space writes in place of the word [typed], and [typed] itself among its first three, the
 * ones every strip shows: what is about to happen can be seen there, and keeping the word is one tap away. The first
 * place stays as it is. While a word is typed it changes with every letter as it is, and most words that read like a
 * slip are only half typed.
 */
internal fun withSlipAtSpace(
    strip: List<SuggestionCandidate>,
    typed: String,
    fix: SuggestionCandidate,
): List<SuggestionCandidate> {
    fun isTyped(candidate: SuggestionCandidate) = candidate.text.toString() == typed
    fun isFix(candidate: SuggestionCandidate) = candidate.text.toString() == fix.text.toString()
    val asTyped = strip.firstOrNull(::isTyped)
        ?: WordSuggestionCandidate(text = typed, confidence = 1.0, sourceProvider = fix.sourceProvider)
    val first = strip.firstOrNull()
    val front = when {
        first == null || isTyped(first) -> listOf(asTyped, fix)
        isFix(first) -> listOf(fix, asTyped)
        else -> listOf(first, fix, asTyped)
    }
    return front + strip.filterNot { it === first || isTyped(it) || isFix(it) }
}

/**
 * [strip] with [offers], other words than [typed] that Space does not take, from the third place on. What the first
 * three hold already stays where it is, and [typed] stays among them.
 */
internal fun withOffers(
    strip: List<SuggestionCandidate>,
    typed: String,
    offers: List<SuggestionCandidate>,
): List<SuggestionCandidate> {
    fun List<SuggestionCandidate>.holds(text: CharSequence) = any { it.text.toString() == text.toString() }
    val shown = strip.take(3)
    val new = offers.filterNot { shown.holds(it.text) }
    if (new.isEmpty()) return strip
    val front = if (shown.size == 3 && shown[2].text.toString() == typed) listOf(shown[0], shown[2]) else shown.take(2)
    return front + new + strip.filterNot { front.holds(it.text) || new.holds(it.text) }
}

/**
 * [strip] with [offer] in the last of the three places every strip shows, for a word nobody should have in front of
 * them who did not mean it. It stands behind those of the three that matter more: the word [typed], what Space writes
 * and [likelier], the word more probable than it. The first place it never has, not even where the strip was empty.
 */
internal fun withLastOffer(
    strip: List<SuggestionCandidate>,
    typed: String,
    offer: SuggestionCandidate,
    likelier: String?,
): List<SuggestionCandidate> {
    if (strip.any { it.text.toString().equals(offer.text.toString(), ignoreCase = true) }) return strip
    val words = strip.ifEmpty {
        listOf(WordSuggestionCandidate(text = typed, confidence = 1.0, sourceProvider = offer.sourceProvider))
    }
    val third = words.getOrNull(2)
    val staysThird = third != null && (third.isEligibleForAutoCommit || third.text.toString() == typed ||
        third.text.toString().equals(likelier, ignoreCase = true))
    val place = minOf(if (staysThird) 3 else 2, words.size)
    return words.take(place) + offer + words.drop(place)
}

/** [text] up to each place [word] stands at as a word of its own, in any case, in its last [FIELD_ASKED] characters. */
internal fun earlierPlaces(word: String, text: String): Sequence<String> {
    fun inWord(c: Char?) = c != null && (DictFold.isWordChar(c) || c.isDigit() || c == '\'' || c == '’')
    return generateSequence(text.indexOf(word, maxOf(0, text.length - FIELD_ASKED), ignoreCase = true)) {
        text.indexOf(word, it + 1, ignoreCase = true)
    }.takeWhile { it >= 0 }
        .filter { !inWord(text.getOrNull(it - 1)) && !inWord(text.getOrNull(it + word.length)) }
        .map { text.substring(0, it) }
}

/** How far back in the field a word counts as written before. */
private const val FIELD_ASKED = 1000
