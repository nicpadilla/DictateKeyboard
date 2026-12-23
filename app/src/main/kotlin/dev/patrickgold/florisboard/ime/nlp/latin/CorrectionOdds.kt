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

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * What the evidence about an English word the list does not hold is worth, in nats: for each word it may stand for, and
 * for leaving it as it was typed.
 *
 * All of them compete at once. The chance of a possibility is its evidence over the sum of all (a softmax), and the
 * [confidence] of a correction is how much likelier it is than everything else together. So a second word just as
 * good, a name's look or two unknown words before it all lower the same number, and one bar for each strength decides.
 *
 * The weights are fitted, not chosen: `tools/autocorrect` replays real and simulated typing through this very code
 * and writes the block below. A positive weight speaks for the possibility it stands under.
 */
internal object CorrectionOdds {

    // tools/autocorrect/fit.py writes everything from here to the end mark.

    // Leaving the word as typed.
    private const val AS_TYPED = 10.49
    /** For every four letters: the longer a string, the less likely it is a word nobody listed. */
    private const val AS_TYPED_LENGTH = -3.57
    /** A rare form Hunspell accepts and the list leaves out, and more from [LONG_RARE_FORM] letters on. */
    private const val AS_TYPED_RARE_FORM = 1.96
    private const val AS_TYPED_LONG_RARE_FORM = 1.68
    /** With no words before to say what was meant. */
    private const val AS_TYPED_NO_CONTEXT = 2.47
    /** For how well its letters follow each other ([LetterModel]), a negative number. */
    private const val AS_TYPED_LETTERS = 1.42
    /** For the share of unknown words among those before ([unknownShare]). */
    private const val AS_TYPED_AMONG_UNKNOWN = 2.26

    // A word it may stand for.
    /** For its frequency, on the scale of [TouchScoring.lmPrior], and more where there is nothing else to go by. */
    private const val FREQUENCY = 1.69
    private const val FREQUENCY_NO_CONTEXT = 0.61
    /** For what the two words before say ([CorrectionReaders.Tuning.context]). */
    private const val CONTEXT = 0.74
    /** The typed word is this one with an `s`: most often a plural. */
    private const val LOSES_ITS_S = -4.42
    private const val TAPS_AGREE = 1.34
    private const val MIS_HIT = 1.56
    private const val TAP_COST = -0.99
    private const val MISSPELT = -2.77
    private const val FAR_OFF = -4.31
    private const val LEFT_SINGLE = -0.17
    private const val LEFT_OUT = -0.60
    /** An apostrophe or an accent left out: alone, as people do on purpose, or on top of a slip. */
    private const val UNMARKED = 2.27
    private const val UNMARKED_TOO = -1.45
    private const val TYPED_TWICE = -1.31
    private const val STRAY_BESIDE = -2.62
    private const val STRAY = -3.48
    private const val SWAPPED = -0.12
    private const val AT_START = -0.96
    /** For every slip after the first, and less so for every four letters: a long word has room for two. */
    private const val FURTHER_SLIP = -4.57
    private const val FURTHER_SLIP_LENGTH = 1.50
    /** Two words typed as one, and where the space came out as a letter. */
    private const val TWO_WORDS = -3.50
    private const val SPACE_AS_LETTER = 0.22
    /** The same where the tap was seen: for how high above the space bar it landed, and for a pair not expected. */
    private const val SPACE_MISSED = 1.77
    private const val SPACE_MISSED_HEIGHT = -3.57
    private const val SPACE_MISSED_UNPAIRED = -0.98

    // How much likelier than everything else together a correction must be before Space takes it.
    private const val CAUTIOUS_BAR = 1.6
    private const val BALANCED_BAR = 0.5
    private const val AGGRESSIVE_BAR = -0.2

    // End of what fit.py writes.

    /**
     * The user has written it before, once or more often ([UnlistedWord.timesBefore]). Set by hand, as the sentences
     * the rest is fitted to have nothing before them. Of the unlisted words of 24 people, in 1,500 words of each, 20 in
     * 100 right ones were there once before and 15 twice, but 1.6 and 0.4 in 100 slips: the logarithms of 12 and 40.
     */
    private const val AS_TYPED_BEFORE = 2.5
    private const val AS_TYPED_OFTEN_BEFORE = 3.5

    /**
     * Two or three letters. Set by hand, as the sentences the rest is fitted to hold few of the abbreviations people
     * write to each other: among the unlisted words of messages that are right, such short ones are four times as many.
     * With an apostrophe among them they are no abbreviation, but most often "I'm" (`u'm`).
     */
    private const val AS_TYPED_TWO_LETTERS = 2.5
    private const val AS_TYPED_THREE_LETTERS = 1.6

    /**
     * Capitalised in mid-sentence: most often the name of somebody the list has never heard of. Set by hand, as
     * messages are full of them, and a wrong name is worse than a wrong word. The fit alone comes to 0.4, and puts
     * hardly more slips right with it. A quarter less changes 11 more of 3,000 names, a quarter more saves 3.
     */
    private const val AS_TYPED_NAME = 1.75

    /**
     * Slang, a name or a spelling of chat, against the user's own words ([UnlistedWord.isKnown]). Set by hand: of 3,000
     * strangers' names beside a contacts book, this changes none more than keeping every such word, and puts five of
     * the 849 slips in the book's names right that spell somebody else's. One less changes one name for six slips.
     */
    private const val AS_TYPED_KNOWN = 2.5

    /**
     * Everyday words set together with capitals inside. Set by hand, as nothing the rest is fitted to has any: the
     * capitals say already which of the user's own words was meant, but one name in code often stands a slip from
     * another (`getDate`, `getData`). Of 87 such right ones that would become the other, this keeps 84, for 17 of 949
     * slips in names, brands and code left standing. Less common words are no such parts: `Jsva` of `JsvaScript`.
     */
    private const val AS_TYPED_MADE_OF_WORDS = 3.5
    const val EVERYDAY = 190

    /**
     * A word the list writes small where the typed one looks like a name: a title, or a noun somebody gives a capital
     * (`the Offixe`). Set by hand for the same reason: of 2,000 names right as typed, a price of 1 changes fourteen,
     * this one a single one, and it still puts more than half as many of those slips right.
     */
    private const val SMALL_FOR_NAME = -3.0

    /**
     * One of the user's own words where the typed one looks like a name. Set by hand: the typing the rest is fitted to
     * has no contacts. A name is pulled to one of the list only against all of [AS_TYPED_NAME], and to somebody the
     * user is known to write to a little sooner.
     */
    private const val OWN_FOR_NAME = 1.25

    /** From this many letters on, a word Hunspell accepts is hardly ever a slip of another. */
    private const val LONG_RARE_FORM = 7

    /**
     * However long the word, another slip in it is never good news: the cheapest of them, a tap on the edge between two
     * keys, says as much for one as for the other.
     */
    private const val FURTHER_SLIP_AT_LEAST = -MIS_HIT

    /** Beyond this length a word gets no more suspicious. */
    private const val LONGEST = 12

    /**
     * How much surer than of others Space has to be of a word less frequent than [RARE_BELOW] on the dictionary's
     * 128..255 scale. Below lie words more people meet in a list than in a text, and the evidence knows too little of
     * them to tell one from the name or the foreign word next to it.
     */
    const val RARE_BAR = 2.5
    const val RARE_BELOW = 150

    /**
     * How much surer than Space Enter has to be of a word alone on its line. There are no words before it to weigh, and
     * in a list it is as often a name: this keeps nine in ten of the slips put right there, and saves a third of the
     * right words that would be changed.
     */
    const val LONE_WORD_LEAD = 0.6

    /**
     * Word learning remembers a word only while the odds that another was meant are below this
     * ([CorrectionDecision.Outcome.slipOdds]): while it is likelier to be meant than not. Asking for more loses the own
     * words that have a neighbour in the list (`agentic`, `rebar`), whose slips are then left standing.
     */
    const val LEARNED_BELOW = 0.0

    /** How sure a correction must be at [strength] before Space takes it. */
    fun bar(strength: AutoCorrectStrength): Double = when (strength) {
        AutoCorrectStrength.CAUTIOUS -> CAUTIOUS_BAR
        AutoCorrectStrength.BALANCED -> BALANCED_BAR
        AutoCorrectStrength.AGGRESSIVE -> AGGRESSIVE_BAR
    }

    /** What speaks for [typed] being meant as it stands, its letters' look given by [letters]. */
    fun asTyped(typed: UnlistedWord, letters: LetterModel): Double {
        val n = typed.folded.length
        var sum = AS_TYPED + AS_TYPED_LENGTH * fours(n) + AS_TYPED_LETTERS * letters.meanLog(typed.folded) +
            AS_TYPED_AMONG_UNKNOWN * typed.unknownBefore
        if (n == 2) sum += AS_TYPED_TWO_LETTERS
        if (n == 3 && '\'' !in typed.folded) sum += AS_TYPED_THREE_LETTERS
        if (typed.isName) sum += AS_TYPED_NAME
        if (typed.isKnown) sum += AS_TYPED_KNOWN
        if (typed.isMadeOfWords) sum += AS_TYPED_MADE_OF_WORDS
        if (typed.isRareForm) sum += AS_TYPED_RARE_FORM
        if (typed.isRareForm && n >= LONG_RARE_FORM) sum += AS_TYPED_LONG_RARE_FORM
        sum += caution(typed)
        if (typed.timesBefore > 0) sum += if (typed.timesBefore > 1) AS_TYPED_OFTEN_BEFORE else AS_TYPED_BEFORE
        return sum
    }

    /** The part of [asTyped] that is no evidence for [typed], but for the want of any. */
    fun caution(typed: UnlistedWord): Double = if (typed.hasContext) 0.0 else AS_TYPED_NO_CONTEXT

    /** What speaks for [reading] being what [typed] was meant to be. */
    fun reading(reading: Reading, typed: UnlistedWord): Double {
        val frequency = if (typed.hasContext) FREQUENCY else FREQUENCY + FREQUENCY_NO_CONTEXT
        var sum = frequency * TouchScoring.lmPrior(reading.freq) + CONTEXT * reading.context
        if (reading.split != null) {
            val missed = reading.missedSpace
            when {
                missed != null -> sum += SPACE_MISSED + SPACE_MISSED_HEIGHT * missed.height +
                    SPACE_MISSED_UNPAIRED * missed.unpaired
                reading.split.spaceTypedAs != null -> sum += SPACE_AS_LETTER
            }
            return sum + TWO_WORDS
        }
        if (reading.own != null && typed.isName) sum += OWN_FOR_NAME
        if (reading.isSmallForName) sum += SMALL_FOR_NAME
        val slips = reading.slips
        sum += MIS_HIT * slips.misHit + TAP_COST * slips.tapCost + MISSPELT * slips.misspelt + FAR_OFF * slips.farOff +
            LEFT_SINGLE * slips.leftSingle + LEFT_OUT * slips.leftOut +
            TYPED_TWICE * slips.typedTwice + STRAY_BESIDE * slips.strayBeside + STRAY * slips.stray +
            SWAPPED * slips.swapped + (if (slips.mistakes == 0) UNMARKED else UNMARKED_TOO) * slips.unmarked
        if (slips.mistakes > 1) {
            val each = FURTHER_SLIP + FURTHER_SLIP_LENGTH * fours(typed.folded.length)
            sum += (slips.mistakes - 1) * min(each, FURTHER_SLIP_AT_LEAST)
        }
        if (slips.atStart) sum += AT_START
        if (slips.tapsAgree) sum += TAPS_AGREE
        if (reading.losesItsS) sum += LOSES_ITS_S
        return sum
    }

    /** By how many nats [lead] is likelier than all of [others] together. */
    fun confidence(lead: Double, others: List<Double>): Double {
        val most = others.maxOrNull() ?: return Double.POSITIVE_INFINITY
        return lead - most - ln(others.sumOf { exp(max(it - most, -LOST)) })
    }

    private fun fours(letters: Int): Double = min(letters, LONGEST) / 4.0

    /** What lies this far behind counts for nothing. */
    private const val LOST = 50.0
}
