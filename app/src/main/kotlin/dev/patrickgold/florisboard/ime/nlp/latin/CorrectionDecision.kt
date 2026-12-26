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

/** An English word the list does not hold, with everything but its letters that says whether it was meant. */
internal class UnlistedWord(
    val word: String,
    /** [word] as the list's keys are written. */
    val folded: String,
    /** Where its taps landed ([TouchTrace.pointsFor]), and the keys they are measured against. */
    val points: FloatArray? = null,
    val layout: KeyProximityInfo.Layout? = null,
    /** Hunspell accepts it although the list leaves it out. */
    val isRareForm: Boolean = false,
    /**
     * Known to be meant although the list leaves it out, and so never changed: the plural of a word the list holds, a
     * form of one of the user's own.
     */
    val isMeant: Boolean = false,
    /**
     * A spelling vouched for by [LeftAsTyped], chat or a dictionary. Only a word of the user's own
     * can take its place, and less readily than it could replace an unknown word.
     */
    val isKnown: Boolean = false,
    /** Meant so in slang, by some or in another language, and more often a slip ([LeftAsTyped.amongOddWords]). */
    val isHalfKnown: Boolean = false,
    /** The possessive of a word the list holds: only ever a slip of a contraction ([Rules.isContractionInS]). */
    val isPossessive: Boolean = false,
    /** Everyday words set together with capitals, as code names things: `getValue`. */
    val isMadeOfWords: Boolean = false,
    /** Capitalised in mid-sentence, and so most likely a name. */
    val isName: Boolean = false,
    /** There are words before it that the context tables know. */
    val hasContext: Boolean = false,
    /** The share of unknown words among those before it ([dev.patrickgold.florisboard.ime.nlp.latin.unknownShare]). */
    val unknownBefore: Double = 0.0,
    /** It stands in the text before the cursor, or is remembered from another ([WordLearningGate]). */
    val isWrittenBefore: Boolean = false,
    /** It follows a mark that holds a path or an address together: `u/fuvk`, `?q=fuvk`. */
    val isInAddress: Boolean = false,
)

/** What the capitals and the kind of the typed word have to say about what it may become. */
internal class Rules(
    /**
     * Whether a reading may take the typed word's place at all. What it may not become is no rival either, so that it
     * cannot stand in the right word's way.
     */
    val mayBecome: (Reading) -> Boolean = { true },
    /**
     * Whether a reading is one that a capitalised word in mid-sentence is most likely to be: written with a capital.
     */
    val isNamesSpelling: (Reading) -> Boolean = { true },
    /**
     * Whether a reading is a contraction with `'s`. A noun beside one hardly ever stands in the possessive (`tat's`,
     * `le's`), where any other two nouns are as good as each other (`neighbour's`, `neighbor's`).
     */
    val isContractionInS: (Reading) -> Boolean = { false },
)

/** One thing an [UnlistedWord] may have been meant to be, and what speaks for and against it. */
internal class Reading(
    /** A word of the list or one of the user's own, folded, or two of the list with a space between. */
    val text: String,
    /** Its frequency; of two words, the first one's. */
    val freq: Int,
    val slips: Slips = Slips(),
    /** Set where this is two words typed as one. */
    val split: CorrectionReaders.Split? = null,
    /** Where the tap for their space landed that typed a letter ([KeyProximityInfo.Layout.heightAboveSpaceBar]). */
    val spaceHeight: Float? = null,
    /** What the words before say about it ([LatinLanguageProvider.contextScore]), for the rough choice alone. */
    val context: Double = 0.0,
    /** Set where this is one of the user's own words, and whether the list holds it too. */
    val own: OwnWords.Entry? = null,
    private val isListed: Boolean = true,
) {
    /** Whether the typed word is this one with an `s` at its end, a second one aside: `thiss` is no plural. */
    var losesItsS: Boolean = false
        private set

    /** Whether a name in mid-sentence would lose its capital to it, but for the typed one: `office` for `Offixe`. */
    var isSmallForName: Boolean = false
        private set

    /** How probable the words before make it, or both of its words together ([WordChance]). */
    var chance: Double = 0.0
        private set

    /** What [CorrectionOdds.reading] makes of it. */
    var odds: Double = 0.0
        private set

    private val isOnlyTheirs: Boolean get() = own != null && !isListed

    private val isTaboo: Boolean get() = text.split(' ').any(AutoCommitGate::isTaboo)

    /**
     * Set where it is written as the user writes it: the list lacks it, has it without its capitals (`iPhone`), or has
     * a word the keyboard keeps to itself, which can only be theirs (`Dick`).
     */
    val asUserWrites: OwnWords.Entry? get() = own?.takeIf { isOnlyTheirs || it.isMixedCase || isTaboo }

    /** Whether it is a word the keyboard is careful with ([OffensiveWords]), and not one the user is known to use. */
    val isOffensive: Boolean get() = isTaboo && isBarred

    /** Whether the typed word may be a slip of this one at all. */
    var isPossible: Boolean = false
        private set

    /** Whether it may take the typed word's place, as far as the rules that protect a word go. */
    var isRival: Boolean = false
        private set

    /**
     * Whether Space must not write it, taboo as it is, but for a clear slip of it ([OffensiveTypos]). It leads all the
     * same where the evidence says so, and the typed word stays: the next best is one the evidence speaks against. A
     * word the user has is wanted, whatever it is, once it is more than a slip made twice.
     */
    val isBarred: Boolean
        get() = if (own == null) isTaboo else (isOnlyTheirs || isTaboo) && !own.isProven

    /** Weighs it, [chance] as probable as the words before make it, as what [typed] may have been meant to be. */
    fun weighFor(typed: UnlistedWord, rules: Rules, chance: Double, mayCommit: Boolean = true) {
        this.chance = if (own == null) chance else maxOf(chance, CorrectionOdds.OWN_CHANCE)
        losesItsS = typed.folded.length == text.length + 1 && typed.folded == text + "s" && !text.endsWith('s')
        isSmallForName = typed.isName && !rules.isNamesSpelling(this)
        odds = CorrectionOdds.reading(this)
        // Two edits take a word drawn out on purpose back to the plain one, which is not what was meant.
        isPossible = isWithinReach(typed) && !(slips.edits > 1 && CorrectionReaders.isElongated(typed.folded)) &&
            !typed.isMeant && (!typed.isKnown || own?.isProven == true) &&
            (!typed.isPossessive || rules.isContractionInS(this)) &&
            (own == null || !OwnWords.areOtherNames(typed.word, own.spelled))
        isRival = mayCommit && isPossible && rules.mayBecome(this)
    }

    /**
     * Whether so many slips may have led to [typed]: two of any kind, three in a long word that is more than the
     * beginning of this one (`inveskgaged`), and more only where the taps bear out every one of them, on half of the
     * letters at most. Three keys missed by a little make `ronirrow` of "tomorrow"; three letters wrong in a word of
     * four leave nothing to tell which it was.
     */
    private fun isWithinReach(typed: UnlistedWord): Boolean = slips.edits <= 2 ||
        slips.edits == 3 && typed.folded.length >= CorrectionDecision.THREE_EDITS_FROM &&
        !text.startsWith(typed.folded) ||
        typed.points != null && slips.edits == slips.misHit && 2 * slips.edits <= typed.folded.length

    companion object {
        /** More than this [isWithinReach] never allows in [typed]. */
        fun mostSlips(typed: String): Int =
            maxOf(if (typed.length >= CorrectionDecision.THREE_EDITS_FROM) 3 else 2, typed.length / 2)
    }
}

/**
 * Decides what becomes of an English word the list does not hold: every word it may stand for is found, and weighed by
 * [CorrectionOdds] against the others and against leaving it as it was typed.
 *
 * The readings come from the taps ([TouchBeamDecoder]), from the letters one and two edits away, from the words the
 * letters begin, and from the user's own ([OwnWords]). How one was found does not matter afterwards: [SlipEvidence]
 * says what would have had to go wrong, and that is what it is weighed by.
 *
 * Pure but for the callbacks, so that the tests and the tool that fits the weights run what the keyboard runs.
 */
internal object CorrectionDecision {
    private val ARTICLES = setOf("a", "an", "one")
    private val PLURAL_COUNTS = setOf("few", "dozen", "hundred", "thousand", "million", "of")

    /**
     * How many readings are weighed, the likeliest by a rough count. Part of the scale: the confidence compares the
     * best with the sum of the rest.
     */
    const val WEIGHED = 16

    /** Shorter words have more words two edits away than two slips ever explain. */
    const val TWO_EDITS_FROM = 5

    /** And a word has to be this long for three slips to leave enough of it. */
    const val THREE_EDITS_FROM = 8

    /** How strongly frequency counts in the rough choice, beside the slips' own cost ([Slips.cost]) and the context. */
    private const val ROUGH_FREQUENCY = 1.2

    /** The words the readings are looked for in: the list, and the user's own. */
    class Words(
        val freq: Map<String, Int>,
        val alphabet: Set<Char>,
        val index: TouchBeamDecoder.PrefixIndex,
        /** How well letters follow each other in the language. */
        val letters: LetterModel = index.letters,
        val own: OwnWords = OwnWords.NONE,
        /** Whether a word the list lacks is meant as it stands ([LeftAsTyped.always]). */
        val isMeant: (String) -> Boolean = { false },
    )

    /**
     * What was found: all [readings], likeliest first, for the strip; what speaks for the word [asTyped]; and what
     * Space may do, null where nothing may take the word's place. [clearTypoOf] is the swear word or slur among the
     * readings that the word is a clear slip of ([OffensiveTypos]), and that the keyboard may show and write for it.
     * [offered] is a swear word that it is a slip of only perhaps: the strip may have it, [behind] the word that is
     * likelier, if one is, and nothing but a tap writes it.
     */
    class Outcome(
        val typed: UnlistedWord,
        val readings: List<Reading>,
        val asTyped: Double,
        val decision: AutoCommitGate.Decision?,
        val clearTypoOf: Reading? = null,
        val offered: Reading? = null,
        val behind: Reading? = null,
    ) {
        /**
         * How much likelier it is that some other word was meant, whichever, than the one typed, in nats: what word
         * learning asks before it remembers one. Not whether Space may change it: a name in mid-sentence, a
         * contraction still without its end and a slip at the start, where nothing before it helps to tell, all stay,
         * and are slips all the same.
         */
        val slipOdds: Double
            get() = -CorrectionOdds.confidence(
                asTyped - CorrectionOdds.caution(typed), readings.filter { it.isPossible }.map { it.odds },
            )

        /**
         * What becomes of the word once the next one is finished, too, by how probable [nextAfter] makes that one after
         * each word it may be, and null where nothing could take its place before either.
         */
        fun withNextWord(nextAfter: (List<String>) -> Double): AutoCommitGate.Decision? {
            if (decision == null) return null
            return leadOf(typed, readings, asTyped + CorrectionOdds.NEXT_WORD * nextAfter(listOf(typed.folded))) {
                it.odds + CorrectionOdds.NEXT_WORD * nextAfter(it.text.split(' '))
            }
        }
    }

    /**
     * @param contextScore what the words before say about a word ([LatinLanguageProvider.contextScore])
     * @param chance how probable a word is after [before], the words before that the tables pair
     * @param splitContext for two words typed as one, what the first says about the second; null where the word is not
     * to be split
     */
    fun decide(
        typed: UnlistedWord,
        words: Words,
        sqDistance: (Char, Char) -> Float?,
        contextScore: (String) -> Double,
        chance: WordChance,
        before: List<String> = emptyList(),
        rules: Rules = Rules(),
        splitContext: ((first: String) -> (second: String) -> Double)? = null,
        tuning: CorrectionReaders.Tuning = CorrectionReaders.Tuning(),
        checkCancelled: () -> Unit = {},
    ): Outcome {
        val folded = typed.folded
        val chanceHere = chance.after(before)
        // A common plural in a pair ("ear infections") can drown out the article in "an ear infection".
        // When the singular needs only one edit, don't give the extra, untyped s a frequency advantage.
        val singular = before.size >= 2 && before[before.lastIndex - 1] in ARTICLES &&
            before.last() !in PLURAL_COUNTS && folded.length >= 6 && !folded.endsWith('s')
        fun chanceOfWord(word: String): Double {
            val score = chanceHere(word)
            if (!singular || word.length != folded.length + 1 || !word.endsWith('s')) return score
            val stem = word.dropLast(1)
            if (stem !in words.freq || stem.indices.count { stem[it] != folded[it] } != 1) return score
            return minOf(score, chanceHere(stem))
        }
        val asTyped = CorrectionOdds.asTyped(typed, words.letters)
        var readings =
            readingsOf(typed, words, sqDistance, contextScore, ::chanceOfWord, rules, tuning, asTyped, checkCancelled)
        // Not while the letters begin a word, most often one cut short: `butto` is no "but to". But few words begin
        // with a capital I, and the pronoun always does: `Ican` is not the start of `ICANN`.
        val beginsWord = words.index.rangeOf(folded) >= 0
        val mayBeginWithPronoun = typed.word.length > 2 && typed.word[0] == 'I' && typed.word[1].isLowerCase()
        if (splitContext != null && (!beginsWord || mayBeginWithPronoun)) {
            fun chanceOf(split: CorrectionReaders.Split) =
                chanceHere(split.first) + chance.after(before + split.first)(split.second)
            val splits = splitsOf(typed, words, ::chanceOf, rules, splitContext, sqDistance, tuning)
                .filter { !beginsWord || it.split?.first == "i" }
            readings = (readings + splits).sortedByDescending { it.odds }
        }
        // The apostrophe typed next ends the composing word, and the rest of the contraction would follow the fix.
        if (CorrectionReaders.beginsContraction(folded, words.index)) return Outcome(typed, readings, asTyped, null)
        val meant = OffensiveTypos.meantBy(
            typed, readings, asTyped, words, sqDistance, chanceHere, rules, before, checkCancelled,
        )
        val offensive = meant?.reading?.takeIf { meant.isClear }
        // One the list leaves out is among them only now.
        if (offensive != null && offensive !in readings) {
            readings = (readings + offensive).sortedByDescending { it.odds }
        }
        return Outcome(
            typed, readings, asTyped, leadOf(typed, readings, asTyped, offensive), offensive,
            offered = meant?.reading?.takeUnless { meant.isClear }, behind = meant?.behind,
        )
    }

    /** The words [typed] may stand for, the [WEIGHED] likeliest, weighed and in their order. */
    private fun readingsOf(
        typed: UnlistedWord,
        words: Words,
        sqDistance: (Char, Char) -> Float?,
        contextScore: (String) -> Double,
        chance: (String) -> Double,
        rules: Rules,
        tuning: CorrectionReaders.Tuning,
        asTyped: Double,
        checkCancelled: () -> Unit,
    ): List<Reading> {
        val folded = typed.folded
        val evidence = SlipEvidence(folded, typed.points, typed.layout, sqDistance)
        val found = HashMap<String, Reading>()
        fun offer(word: String) {
            if (word == folded || word in found) return
            val listed = words.freq[word]
            val own = words.own[word]
            val freq = maxOf(listed ?: own?.freq ?: return, own?.freq ?: 0)
            if (CorrectionReaders.losesAWord(folded, word, words.freq, tuning.splitMinFreq)) return
            val slips = evidence.of(word) ?: return
            found[word] =
                Reading(word, freq, slips, context = contextScore(word), own = own, isListed = listed != null)
        }
        if (typed.points != null && typed.layout != null) {
            TouchBeamDecoder
                .decode(typed.points, typed.word, words.index, typed.layout, CorrectionReaders.BEAM_CANDIDATES)
                .forEach { offer(it.word) }
        }
        // When we already need two edits, that search also finds every one-edit dictionary word.
        val needsTwo = folded.length in TWO_EDITS_FROM..CorrectionReaders.MAX_DISTANCE2_LEN &&
            words.index.rangeOf(folded) < 0
        val personal = words.own.near(folded)
        if (!needsTwo) {
            // A saved word can settle this before a wider search. Short words need the unlisted
            // spellings too, so "dknt" can reach "don't" through "dont".
            val short = folded.length < TWO_EDITS_FROM
            val edits = if (short || personal.isNotEmpty()) {
                EditDistance.edits1(folded, words.alphabet)
            } else {
                CorrectionReaders.distance1(folded, words.alphabet, words.index)
            }
            edits.forEach(::offer)
            if (short) edits.forEach { CorrectionReaders.withItsApostrophe(it)?.let(::offer) }
        }
        CorrectionReaders.cutShort(folded, words.index, CorrectionReaders.CUT_SHORT_MAX).forEach { offer(it.first) }
        if (needsTwo || folded.length <= CorrectionReaders.MAX_DISTANCE2_LEN && found.isEmpty()) {
            checkCancelled()
            CorrectionReaders.distance2(folded, words.alphabet, words.index, checkCancelled).forEach(::offer)
        }
        personal.forEach { offer(it.key) }
        fun weighed() = found.values.sortedByDescending(::roughOrder).take(WEIGHED)
            .onEach { it.weighFor(typed, rules, chance(it.text)) }
            .sortedByDescending { it.odds }
        val readings = weighed()
        // Three slips in a long word (`tommorqo`): a search as wide only where nothing nearer is likelier than the word
        // as typed, and that is not meant.
        if (folded.length < THREE_EDITS_FROM || typed.isMeant || typed.isKnown || words.index.rangeOf(folded) >= 0 ||
            readings.any { it.isPossible && it.odds > asTyped }
        ) {
            return readings
        }
        checkCancelled()
        CorrectionReaders.distance3(folded, words.alphabet, words.index, checkCancelled).forEach(::offer)
        return weighed()
    }

    private fun roughOrder(reading: Reading): Double =
        ROUGH_FREQUENCY * TouchScoring.lmPrior(reading.freq) + reading.context - reading.slips.cost

    /**
     * The ways to read [typed] as two words typed as one. The tables have to expect the two side by side, but for a
     * space that came out as a letter while its tap is there to say so.
     */
    private fun splitsOf(
        typed: UnlistedWord,
        words: Words,
        chance: (CorrectionReaders.Split) -> Double,
        rules: Rules,
        splitContext: (first: String) -> (second: String) -> Double,
        sqDistance: (Char, Char) -> Float?,
        tuning: CorrectionReaders.Tuning,
    ): List<Reading> {
        val folded = typed.folded
        val besideSpace = typed.layout?.besideSpaceBar.orEmpty()
        fun tapAt(i: Int) = typed.points?.getOrNull(2 * i + 1)
        fun isNearSpace(i: Int): Boolean {
            if (folded[i] !in besideSpace) return false
            val height = tapAt(i)?.let { typed.layout?.heightAboveSpaceBar(folded[i], it) } ?: return false
            return height < NEAR_SPACE
        }
        fun supportsRareWord(pair: CorrectionReaders.Split): Boolean {
            if (!pair.hasFunctionWord && splitContext(pair.first)(pair.second) < tuning.splitMinPair) return false
            // A one-letter slip can span distant keys. Keep "abboreal" available for "arboreal".
            return CorrectionReaders.distance1(folded, words.alphabet, words.index).isEmpty() &&
                words.own.near(folded).none { spellingDistance(folded, it.key) <= 1 }
        }
        val exact = CorrectionReaders.splits(folded, words.freq, besideSpace, tuning.splitMinFreq, ::isNearSpace)
            .filter { !it.hasRareWord || supportsRareWord(it) }
        // Keep both e's in "the levee" when the alternative ends five or more key widths away.
        fun movesRepeatedEnd(part: String, fix: String): Boolean {
            val at = part.lastIndex
            return at >= 3 && part[at] == part[at - 1] && fix.length == part.length && part[at] != fix[at] &&
                part.regionMatches(0, fix, 0, at) && (sqDistance(part[at], fix[at]) ?: 0f) >= 5f * 5f
        }
        val slipped = slippedSplits(typed, words, sqDistance, tuning.splitMinFreq, ::isNearSpace)
            .filterNot { (other, _) ->
                exact.any { pair ->
                    pair.hasRareWord && pair.at == other.at &&
                        (movesRepeatedEnd(pair.first, other.first) || movesRepeatedEnd(pair.second, other.second))
                }
            }
        val splits = exact.map { it to Slips() } + slipped
        fun isWord(word: String) = word in words.freq || words.own[word] != null
        return splits.mapNotNull { (split, slips) ->
            val tap = if (split.spaceTypedAs == null) null else tapAt(split.at)
            // Picked from the popup, the letter was meant.
            if (tap?.isNaN() == true) return@mapNotNull null
            val height = tap?.let { typed.layout?.heightAboveSpaceBar(split.spaceTypedAs!!, it) }
            // N is both a frequent miss for the space bar and the end of "in", "an" and "non-".
            // With no low tap, prefer keeping the letter if the pair is at least as likely or
            // already common ("in love"). Never change "nonaggressive" to "no aggressive".
            val commonPair = tuning.contextCap / 2
            if (split.spaceTypedAs == 'n' && (height == null || height >= NEAR_SPACE)) {
                if (split.first == "no") return@mapNotNull null
                if (split.first == "i" || split.first == "a") {
                    val intact = splitContext(split.first + "n")(split.second)
                    if (intact >= commonPair || intact >= splitContext(split.first)(split.second)) return@mapNotNull null
                }
            }
            var mayCommit = true
            if (split.hasRareWord) {
                // Don't drop the b of "brooks" in "thebrooks". A function word alone also
                // can't rule out a slip in the other half ("youbthunk" for "you think").
                val letter = split.spaceTypedAs ?: return@mapNotNull null
                mayCommit = !isWord(split.first + letter) && !isWord(letter + split.second) &&
                    (!split.hasFunctionWord || slipped.none { it.first.at == split.at })
            } else if (split.first == "in" && split.spaceTypedAs == null) {
                val afterIn = splitContext("in")(split.second)
                if (afterIn < commonPair) {
                    if (afterIn < splitContext("i")(split.second)) return@mapNotNull null
                    // Offer "in bottles" even if the table lacks the pair. Avoid automatically splitting "ingroup".
                    mayCommit = split.hasFunctionWord
                }
            } else if (height == null && !split.hasFunctionWord &&
                splitContext(split.first)(split.second) < tuning.splitMinPair
            ) {
                return@mapNotNull null
            }
            Reading(split.text, words.freq[split.first] ?: 0, slips, split = split, spaceHeight = height)
                .apply { weighFor(typed, rules, chance(split), mayCommit) }
        }
    }

    /**
     * The same with a slip in one of the two words, or one in each (`tjrbwindow`, `cerybgreasy`): only around a letter
     * whose tap landed close to the space bar ([isNearSpace]), as nearly every string holds two words with a slip.
     */
    private fun slippedSplits(
        typed: UnlistedWord,
        words: Words,
        sqDistance: (Char, Char) -> Float?,
        minFreq: Int,
        isNearSpace: (Int) -> Boolean,
    ): List<Pair<CorrectionReaders.Split, Slips>> {
        val folded = typed.folded
        fun halvesOf(from: Int, until: Int) = halves(typed, from, until, words, sqDistance, minFreq)
        return (1..folded.length - 2).filter(isNearSpace).flatMap { at ->
            val firsts = halvesOf(0, at)
            val seconds = if (firsts.isEmpty()) emptyList() else halvesOf(at + 1, folded.length)
            firsts.flatMap { (first, slip) ->
                seconds.filter { slip.edits + it.second.edits > 0 }.map { (second, other) ->
                    CorrectionReaders.Split(first, second, folded[at], at) to slip + other
                }
            }
        }
    }

    /** The likeliest words the letters of [typed] from [from] until [until] stand for, with a slip at most. */
    private fun halves(
        typed: UnlistedWord,
        from: Int,
        until: Int,
        words: Words,
        sqDistance: (Char, Char) -> Float?,
        minFreq: Int,
    ): List<Pair<String, Slips>> {
        val half = typed.folded.substring(from, until)
        fun freqOf(word: String) = words.freq[word] ?: 0
        val isWord = half == "a" || half == "i" || half.length > 1 && freqOf(half) >= minFreq
        val asTyped = if (isWord) listOf(half to Slips()) else emptyList()
        if (half.length < SLIPPED_HALF_FROM) return asTyped
        val evidence = SlipEvidence(half, typed.points?.copyOfRange(2 * from, 2 * until), typed.layout, sqDistance)
        return asTyped + CorrectionReaders.distance1(half, words.alphabet, words.index)
            .filter { it != half && it.length > 1 && freqOf(it) >= minFreq }
            .mapNotNull { word -> evidence.of(word)?.let { word to it } }
            .sortedByDescending { (word, slips) -> ROUGH_FREQUENCY * TouchScoring.lmPrior(freqOf(word)) - slips.cost }
            .take(HALVES)
    }

    /** How high above the space bar a tap is still likelier meant for it than for the letter it typed. */
    private const val NEAR_SPACE = 0.6

    /** Two letters with a slip are any two. */
    private const val SLIPPED_HALF_FROM = 3

    /** How many readings of each half are weighed with those of the other. */
    private const val HALVES = 4

    /**
     * The likeliest of [readings] that may take the word's place, or [offensive], which leads them where there is one,
     * and how much likelier it is than everything else.
     */
    private fun leadOf(
        typed: UnlistedWord,
        readings: List<Reading>,
        asTyped: Double,
        offensive: Reading? = null,
        oddsOf: (Reading) -> Double = Reading::odds,
    ): AutoCommitGate.Decision? {
        val rivals = readings.filter { it.isRival }.map { it to oddsOf(it) }
        val (lead, odds) =
            rivals.firstOrNull { it.first === offensive } ?: rivals.maxByOrNull { it.second } ?: return null
        val others = rivals.mapNotNullTo(arrayListOf(asTyped)) { (reading, its) -> its.takeIf { reading !== lead } }
        return AutoCommitGate.Decision(
            word = typed.word,
            lead = lead.text,
            path = pathOf(lead, typed.folded),
            confidence = CorrectionOdds.confidence(odds, others),
            hasContext = typed.hasContext,
            isBarred = lead.isBarred && lead !== offensive,
        )
    }

    private fun pathOf(lead: Reading, folded: String): AutoCommitGate.Path = when {
        lead.split != null -> AutoCommitGate.Path.SPLIT
        // One letter left out at the end is a slip like any other, but for a word so short that it may go on.
        lead.text.startsWith(folded) && (lead.slips.edits > 1 || folded.length < 4) -> AutoCommitGate.Path.COMPLETION
        lead.slips.edits == lead.slips.misHit -> AutoCommitGate.Path.TOUCH
        lead.slips.edits > 1 -> AutoCommitGate.Path.TWO_EDITS
        else -> AutoCommitGate.Path.SPELLING
    }
}
