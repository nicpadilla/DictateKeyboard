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
    private const val AS_TYPED = 2.26
    /** For every four letters: the longer a string, the less likely it is a word nobody listed. */
    private const val AS_TYPED_LENGTH = -4.5
    /** A rare form Hunspell accepts and the list leaves out, and more from [LONG_RARE_FORM] letters on. */
    private const val AS_TYPED_RARE_FORM = 2.85
    private const val AS_TYPED_LONG_RARE_FORM = 3.06
    /** With no words before to say what was meant. */
    private const val AS_TYPED_NO_CONTEXT = 1.57
    /** For how well its letters follow each other ([LetterModel]), a negative number. */
    private const val AS_TYPED_LETTERS = 1.23
    /** For the share of unknown words among those before ([unknownShare]). */
    private const val AS_TYPED_AMONG_UNKNOWN = 1.46

    // A word it may stand for.
    /** For its frequency, on the scale of [TouchScoring.lmPrior]. */
    private const val FREQUENCY = 0.79
    /** For how probable the words before make it ([WordChance]), the logarithm and so a negative number. */
    private const val CHANCE = 0.62
    /** The typed word is this one with an `s`: most often a plural. */
    private const val LOSES_ITS_S = -5.56
    private const val TAPS_AGREE = 0.65
    /** A tap that missed its key. Every slip after the first, of whatever kind, takes as much off again. */
    private const val MIS_HIT = 2.8
    private const val TAP_COST = -1.26
    /** A letter typed for another, or one too many, that fingers or ears explain, and one that nothing explains. */
    private const val MISSPELT = -2.07
    private const val FAR_OFF = -3.19
    /** Left out, or two the wrong way round. */
    private const val LEFT_OUT = 0.18
    /** An apostrophe or an accent left out: alone, as people do on purpose, or on top of a slip. */
    private const val UNMARKED = 0.86
    private const val UNMARKED_TOO = -1.59
    private const val TYPED_TWICE = -0.61
    /** Two words typed as one, and where the space came out as a letter: for how high above the bar the tap landed. */
    private const val TWO_WORDS = -0.24
    private const val SPACE_MISSED = 0.68
    private const val SPACE_MISSED_HEIGHT = -3.27

    // End of what fit.py writes.

    /**
     * How much likelier than everything else together a correction must be before Space takes it. Set by hand, since
     * right words nobody lists come in more kinds than the fit knows. In some 300,000 words people typed or wrote, the
     * last step down to Balanced puts six slips right for every right word it changes, where one is worth five, and the
     * next would put three. Down to Cautious it is about nine, and beyond Aggressive one.
     */
    private const val CAUTIOUS_BAR = 1.4
    private const val BALANCED_BAR = 0.4
    private const val AGGRESSIVE_BAR = -0.1

    /**
     * The user has written it before ([UnlistedWord.isWrittenBefore]). Set by hand, as the sentences the rest is
     * fitted to have nothing before them. Of the unlisted words of 24 people, in 1,500 words of each, 35 in 100 right
     * ones were there before, but 2 in 100 slips, which would be 2.9. This is a little more, since a word put back
     * after a correction counts here too, and costs none of the slips they made.
     */
    private const val AS_TYPED_BEFORE = 3.5

    /**
     * Two or three letters. Set by hand, as the sentences the rest is fitted to hold few of the abbreviations people
     * write to each other: among the unlisted words of messages that are right, such short ones are four times as many.
     * With an apostrophe among them they are no abbreviation, but most often "I'm" (`u'm`).
     */
    private const val AS_TYPED_FEW_LETTERS = 1.4

    /**
     * Capitalised in mid-sentence: most often the name of somebody the list has never heard of. Set by hand, as
     * messages are full of them, and a wrong name is worse than a wrong word. Anywhere from 0.8 to 1.6 the slips put
     * right and the right words changed balance in what people write; of 3,000 names the list lacks, those two change
     * 65 and 38, and this 53.
     */
    private const val AS_TYPED_NAME = 1.2

    /**
     * Slang, a name or a spelling of chat, against the user's own words ([UnlistedWord.isKnown]). Set by hand: of 3,000
     * strangers' names beside a contacts book, this changes none more than keeping every such word, and puts six of
     * the 848 slips in the book's names right that spell somebody else's. One less changes four names for eight slips.
     */
    private const val AS_TYPED_KNOWN = 2.5

    /**
     * Meant by some, and more often a slip ([UnlistedWord.isHalfKnown]): `hse`, `tomo`. Set by hand, as the sentences
     * the rest is fitted to hold few of them. In real typing it spares 14 right words and leaves 52 slips; twice as
     * much would spare 23 and leave 131.
     */
    private const val AS_TYPED_HALF_KNOWN = 0.7

    /**
     * Everyday words set together with capitals inside. Set by hand, as nothing the rest is fitted to has any: the
     * capitals say already which of the user's own words was meant, but one name in code often stands a slip from
     * another (`getDate`, `getData`). Of 132 such right ones that would become the other, this keeps 128, for 23 of
     * 1,020 slips in names, brands and code left standing. Less common words are no such parts: `Jsva` of `JsvaScript`.
     */
    private const val AS_TYPED_MADE_OF_WORDS = 4.5
    const val EVERYDAY = 190

    /**
     * A word the list writes small where the typed one looks like a name: a title, or a noun somebody gives a capital
     * (`the Offixe`). Set by hand for the same reason: with no price at all ten more of 3,000 names are changed, and
     * with twice this one four fewer, but 57 more of 21,000 slips people made stay.
     */
    private const val SMALL_FOR_NAME = -1.5

    /**
     * How probable one of the user's own words is at least, as a logarithm: one in 36,000, like word 2,900 of the list.
     * The list lacks most of them, or knows of a contact called `Hera` only how often everybody writes that, and with
     * nothing but its word a third of the slips in contacts' names would stay, where a seventh does. One more here, and
     * the names of strangers become those of contacts three times as often.
     */
    const val OWN_CHANCE = -10.5

    /**
     * One of the user's own words typed right but for its accents or an apostrophe. Set by hand: the accents are on no
     * key, so that whoever has a contact called `Kovář` writes `Kovar`, a name others have, too ([AS_TYPED_KNOWN]).
     */
    private const val OWN_UNMARKED = 3.0

    /**
     * Two words with nothing typed for the space, and a slip in one of them (`iathat`), or in each (`kmowwhst`). Set by
     * hand, as the sentences the rest is fitted to hold hardly any. Of 9,000 pairs with a slip in one, drawn from
     * sentences not used to choose these, 61 in 100 are put right and 3 in 1,000 become other words. Of 3,000 with a
     * slip in each it is 33 in 100, and 4 in 100. Of 36,000 right words the list lacks, three are changed.
     */
    private const val JOINED_WITH_SLIP = -1.0
    private const val JOINED_WITH_SLIPS = -3.0

    /** From this many letters on, a word Hunspell accepts is hardly ever a slip of another. */
    const val LONG_RARE_FORM = 7

    /** Beyond this length a word gets no more suspicious. */
    private const val LONGEST = 12

    /**
     * How much surer than Space Enter has to be of a word alone on its line. There are no words before it to weigh, and
     * in a list it is as often a name: this keeps nine in ten of the slips put right there, and saves a third of the
     * right words that would be changed.
     */
    const val LONE_WORD_LEAD = 0.9

    /**
     * What a nat of the next word is worth, once that is finished: less than one, as the taps, the letters and the
     * words before were weighed without it.
     */
    const val NEXT_WORD = 0.8

    /** How much surer than at Space a word has to be to be changed then, while the user is a word further on. */
    const val NEXT_WORD_LEAD = 0.2

    /** Replacing an earlier correction takes at least twice the odds that put it there. */
    val SECOND_CHOICE_LEAD = ln(2.0)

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
        if (n in 2..3 && '\'' !in typed.folded) sum += AS_TYPED_FEW_LETTERS
        if (typed.isName) sum += AS_TYPED_NAME
        if (typed.isKnown) sum += AS_TYPED_KNOWN
        if (typed.isHalfKnown) sum += AS_TYPED_HALF_KNOWN
        if (typed.isMadeOfWords) sum += AS_TYPED_MADE_OF_WORDS
        if (typed.isRareForm) sum += AS_TYPED_RARE_FORM
        if (typed.isRareForm && n >= LONG_RARE_FORM) sum += AS_TYPED_LONG_RARE_FORM
        sum += caution(typed)
        if (typed.isWrittenBefore) sum += AS_TYPED_BEFORE
        return sum
    }

    /** The part of [asTyped] that is no evidence for [typed], but for the want of any. */
    fun caution(typed: UnlistedWord): Double = if (typed.hasContext) 0.0 else AS_TYPED_NO_CONTEXT

    /** What speaks for [reading] being what was meant. */
    fun reading(reading: Reading): Double {
        var sum = FREQUENCY * TouchScoring.lmPrior(reading.freq) + CHANCE * reading.chance
        val slips = reading.slips
        var mistakes = slips.mistakes
        if (reading.split != null) {
            sum += TWO_WORDS
            if (reading.spaceHeight != null) sum += SPACE_MISSED + SPACE_MISSED_HEIGHT * reading.spaceHeight
            if (mistakes == 0) return sum
            if (reading.isJoinedWithSlips) sum += if (mistakes == 1) JOINED_WITH_SLIP else JOINED_WITH_SLIPS
            // The missed space is a slip of its own.
            mistakes++
        }
        if (reading.isSmallForName) sum += SMALL_FOR_NAME
        sum += MIS_HIT * (slips.misHit - max(mistakes - 1, 0)) + TAP_COST * slips.tapCost +
            MISSPELT * (slips.misspelt + slips.strayBeside) + FAR_OFF * (slips.farOff + slips.stray) +
            LEFT_OUT * (slips.leftSingle + slips.leftOut + slips.swapped) + TYPED_TWICE * slips.typedTwice +
            (if (mistakes == 0) UNMARKED else UNMARKED_TOO) * slips.unmarked
        if (reading.own != null && slips.unmarked > 0 && mistakes == 0) sum += OWN_UNMARKED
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
