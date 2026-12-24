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

/**
 * How likely each kind of slip turns one English word into another, in nats: `thr` for `the`, `amd` for `and`, `form`
 * for `from`. Every such word is right as a word, so the question is not which word was meant but whether another one
 * was, and [ListedSlips] answers it from a sum: what is here, and how much better the other word fits its place.
 *
 * **Rates, not opinions.** What a slip costs is how often people make it, per letter they type: counted in 2.6 million
 * words that 46,755 people typed on their own phones (the ITE study, Zenodo 12528163). A letter left out is as common
 * as a key hit in the row above or below; two letters swapped are four times as rare as either.
 *
 * **Where the finger landed** replaces the rate for a neighbouring key when there is a tap to ask. The key a tap falls
 * on is decided by its place alone, so the odds of the one key against the other are how densely the taps meant for
 * each land there ([tapOdds]): about even on the border between them, a thousand to one against the neighbour for a key
 * hit squarely. Were every slip to hit the wrong key squarely, fewer than half as many would be put right.
 *
 * Pure functions over the word list and a layout, so that the tests and the replay run what the keyboard runs.
 */
internal object SlipOdds {

    /**
     * A word the typed one may be a slip of: ln P(typed so | [word] meant) − ln P(typed so | meant as typed), and
     * whether that is [byTap], what the places of the taps say of a key beside the one hit, and no rate.
     */
    class Reading(val word: String, val slip: Double, val byTap: Boolean = false)

    /** What the readings ask of the word list, all in its folded spelling. */
    interface Words {
        /** The letters its words are written with. */
        val letters: Set<Char>

        /** Whether a typed word may be read as [word] at all: listed, and nothing that is never put in unasked. */
        fun mayBeMeant(word: String): Boolean

        /**
         * The contraction it lists that is written with these [letters] alone: `I'd` for `id`, and nothing for `dogs`.
         */
        fun contractionOf(letters: String): String?

        /** Whether one slip in [typed] may have made it of a contraction's letters. */
        fun isNearContraction(typed: String): Boolean = true
    }

    /**
     * The letter keys of [layout], measured in key pitches, from the middle of one key to the middle of the next: the
     * layout's own unit is the visible key, a tenth less, and would make every tap look that much farther off.
     *
     * The pitch is that of a phone held upright. Held sideways, or on a tablet, the keys are twice as wide and their
     * rows no farther apart, and a finger scatters no more for it ([KeyProximityInfo.Layout.timesUpright]). Measured in
     * the wide key, a tap in the middle of `h` would leave it in doubt whether `b` was meant.
     */
    class Keys(private val layout: KeyProximityInfo.Layout) {
        private val sqPitch: Double

        init {
            val pitch = layout.pitchX / layout.timesUpright
            sqPitch = (pitch * pitch).toDouble()
        }

        private val letters: List<Char> = (0 until layout.size)
            .filter { Character.isLetter(layout.codeAt(it)) }.map { layout.codeAt(it).toChar().lowercaseChar() }

        /**
         * The letters whose keys are near enough to [letter]'s to be hit in its place
         * ([CorrectionReaders.NEAR_KEY_SQ]).
         */
        fun near(letter: Char): List<Char> = nearLetters[letter] ?: nearTo(letter)

        private val nearLetters: Map<Char, List<Char>> = letters.associateWith(::nearTo)

        private fun nearTo(letter: Char): List<Char> = letters.filter { it != letter && isNear(it, letter) }

        fun isNear(a: Char, b: Char): Boolean = sqBetween(a, b) <= CorrectionReaders.NEAR_KEY_SQ

        fun isInRow(a: Char, b: Char): Boolean = sqBetween(a, b) < IN_ROW_SQ

        // With the rows as far apart as upright, so that the same keys are neighbours however the phone is held.
        private fun sqBetween(a: Char, b: Char): Float = layout.heldUpright.sqDistanceBetween(a, b) ?: Float.MAX_VALUE

        /** Squared distance in key pitches from ([x], [y]) to where taps on [letter] are expected. */
        fun sqPitches(letter: Char, x: Float, y: Float): Double =
            layout.sqDistance(layout.indexOf(letter), x, y) / sqPitch
    }

    /**
     * Everything [typed], a folded word of letters alone, may be a slip of, each word once with its likeliest way: one
     * slip away, or two or three letters away that each missed their key by a tap that leaves it in doubt (`toy` for
     * `you`). A contraction is read by its letters alone as well, so the slip may be its apostrophe, or come on top of
     * that (`dint` for `don't`). [taps] as [TouchTrace.pointsFor] gives them; without them, or without [keys], what is
     * typed has to do. Only slips likelier than [over] are looked for: a common word has few that matter, and most of
     * the work is looking up words that do not exist.
     *
     * A single letter is written for its own sake more often than any count of words tells: a size, a group, a
     * variable, a vitamin. So it takes a tap in doubt to read another letter in it, and more from the words around it
     * to read a longer word ([LEFT_OUT_OF_TWO]), which Space does not do at all ([ListedSlips.atSpace]).
     */
    fun readings(
        typed: String,
        taps: FloatArray?,
        keys: Keys?,
        words: Words,
        over: Double = Double.NEGATIVE_INFINITY,
    ): List<Reading> {
        val best = LinkedHashMap<String, Reading>()
        fun put(word: String, slip: Double, byTap: Boolean) {
            val known = best[word]
            if (known == null || slip > known.slip) best[word] = Reading(word, slip, byTap)
        }
        // Asked once, as each of the hundreds of spellings below would be looked up for nothing.
        var mayBeContraction = words.isNearContraction(typed)
        fun read(word: String, slip: Double, byTap: Boolean = false) {
            if (word != typed && words.mayBeMeant(word)) put(word, slip, byTap)
            if (mayBeContraction) words.contractionOf(word)?.let { put(it, slip + APOSTROPHE, byTap) }
        }
        read(typed, 0.0)
        val leftOut = if (typed.length == 1) LEFT_OUT_OF_TWO else LEFT_OUT
        val letters = if (leftOut > over) words.letters.filter { it.isLetter() } else emptyList()
        val missed = if (keys == null) emptyList() else missedKeys(typed, taps, keys)
        for (i in 0..typed.length) {
            val head = typed.substring(0, i)
            val tail = typed.substring(i)
            for (letter in letters) read(head + letter + tail, leftOut)
            if (tail.isEmpty()) break
            val rest = tail.substring(1)
            extraLetter(typed, i, keys)?.takeIf { it > over }?.let { read(head + rest, it) }
            if (rest.isNotEmpty() && SWAPPED > over) read(head + rest[0] + tail[0] + rest.substring(1), SWAPPED)
            for (key in missed.getOrNull(i).orEmpty()) {
                if (key.odds > over) read(head + key.letter + rest, key.odds, byTap = taps != null)
            }
            if (typed[i] in CorrectionReaders.VOWELS && VOWEL > over) {
                for (vowel in CorrectionReaders.VOWELS) read(head + vowel + rest, VOWEL)
            }
        }
        mayBeContraction = true
        if (taps != null) readSeveral(typed, missed) { word, slip -> read(word, slip, byTap = true) }
        return best.values.toList()
    }

    /**
     * ln of how much likelier a tap at ([x], [y]) was aimed at [meant]'s key than at [typed]'s, which it landed on,
     * over the scatter of real taps around their aim.
     */
    fun tapOdds(x: Float, y: Float, typed: Char, meant: Char, keys: Keys): Double =
        density(keys.sqPitches(meant, x, y)) - density(keys.sqPitches(typed, x, y))

    /** ln of the density of taps at the squared distance [sq], in key pitches, from the point they are aimed at. */
    private fun density(sq: Double): Double {
        val near = sq / (2 * SCATTER * SCATTER)
        return ln((1 - STRAYS) * exp(-near) + STRAYS / STRAY_SQ * exp(-near / STRAY_SQ) + FARTHEST)
    }

    /** A key [letter] that was meant where another was hit, with the odds of that. */
    private class Missed(val letter: Char, val odds: Double)

    /**
     * For each letter of [typed], the keys beside it that may have been meant, by its tap or, without one, by the rate.
     */
    private fun missedKeys(typed: String, taps: FloatArray?, keys: Keys): List<List<Missed>> =
        typed.mapIndexed { i, hit ->
            keys.near(hit).filterNot { isBritish(typed, i, it) }.mapNotNull { meant ->
                when {
                    taps == null && typed.length == 1 -> null
                    taps == null -> Missed(meant, if (keys.isInRow(hit, meant)) BESIDE else ROW_OFF)
                    // Picked from a key's popup, so meant.
                    taps[2 * i].isNaN() -> null
                    else -> Missed(meant, tapOdds(taps[2 * i], taps[2 * i + 1], hit, meant, keys))
                        .takeIf { typed.length > 1 || it.odds > IN_DOUBT }
                }
            }
        }

    /**
     * The words two or three missed keys away, by nothing but taps that leave their key in doubt: a right word would
     * have needed that many bad taps at once, each towards the right neighbour. Read this way they gave 1.8 of 100
     * slips back and changed 3 right words in 1.2 million.
     */
    private fun readSeveral(typed: String, missed: List<List<Missed>>, read: (String, Double) -> Unit) {
        val inDoubt = missed.map { keys -> keys.filter { it.odds > IN_DOUBT } }
        val word = typed.toCharArray()
        fun miss(from: Int, count: Int, odds: Double) {
            if (count >= 2) read(String(word), odds)
            if (count == MOST_MISSED) return
            for (i in from until inDoubt.size) {
                for (key in inDoubt[i]) {
                    word[i] = key.letter
                    miss(i + 1, count + 1, odds + key.odds)
                }
                word[i] = typed[i]
            }
        }
        miss(0, 0, 0.0)
    }

    /**
     * What the letter at [i] of [typed] costs as one too many: typed twice, or brushed beside the letter before or
     * after.
     */
    private fun extraLetter(typed: String, i: Int, keys: Keys?): Double? {
        val around = listOfNotNull(typed.getOrNull(i - 1), typed.getOrNull(i + 1))
        return when {
            typed[i] in around -> DOUBLED
            keys != null && around.any { keys.isNear(typed[i], it) } -> EXTRA
            else -> null
        }
    }

    /** Whether [meant] at [i] only turns a British spelling into an American one or back: `realise` and `realize`. */
    private fun isBritish(typed: String, i: Int, meant: Char): Boolean =
        i > 0 && typed[i] in "sz" && meant in "sz" &&
            typed.getOrNull(i + 1)?.let { it in CorrectionReaders.VOWELS } == true

    /**
     * Whether [word], folded, is never put in for a slip: a swear word, since a keyboard that turns `sec` into `sex` is
     * not forgiven, or a spelling of chat ([ChatSpellings]) so short that many a slip hits one (`ur`,
     * `np`, `r`). Longer ones people miss a key in like in any word: `lok` is `lol`, `img` is `omg`.
     */
    fun isNeverPutIn(word: String): Boolean =
        word.length <= SHORT_CHAT_SPELLING && word in ChatSpellings || AutoCommitGate.isTaboo(word)

    /**
     * Whether [word], folded, is never changed as a slip: a spelling of chat or a swear word, written so on purpose. A
     * keyboard that turns `shit` into `shut` is laughed at for years. But `hoe` was "how" 56 times of 60 that people
     * typed it.
     */
    fun isLeftAlone(word: String): Boolean =
        word != "hoe" && (word in ChatSpellings || AutoCommitGate.isTaboo(word))

    private const val SHORT_CHAT_SPELLING = 2

    // How often each slip is made, per letter typed.
    /** The key beside the right one, in the same row, where no tap says how close it was. */
    private val BESIDE = ln(0.0079 / 2)

    /** The key in the row above or below. */
    private val ROW_OFF = ln(0.0021 / 3)
    private val LEFT_OUT = ln(0.0022)

    /**
     * The same where only one letter is left: two nats less, so that a variable stays one. Of 1,037 letters that stand
     * for themselves ("let t be", "where h is", "and w are") two are changed, where it would be 21. Of 949 typed for a
     * word of two the words around still put 56 right, where it would be 110.
     */
    private val LEFT_OUT_OF_TWO = LEFT_OUT - 2
    private val SWAPPED = ln(0.0005)
    private val DOUBLED = ln(0.0001)
    private val EXTRA = ln(0.0002)
    private val VOWEL = ln(0.0002)

    /** An apostrophe left out, as in one contraction out of four. */
    private val APOSTROPHE = ln(0.26 / 0.74)

    /** What several missed keys at once cost where no tap is there to ask: the rate of two. */
    val SEVERAL_WITHOUT_TAPS = 2 * BESIDE

    /** Two keys closer than this, squared and in visible key widths, are neighbours in one row. */
    private const val IN_ROW_SQ = 1.6f

    // The scatter of taps, fitted on 37,022 taps of 16 people typing on a phone (Google's TSI data): a bell of a
    // quarter of a key pitch, the same across and down, and a few strays that land twice as wide. What it says of the
    // odds between the key hit and the one beside it is what those people had meant, within a fifth of a nat down to 1
    // in 400.
    private const val SCATTER = 0.25
    private const val STRAYS = 0.03
    private const val STRAY_SQ = 2.5 * 2.5

    /** Keeps a tap nowhere near either key from saying anything about them. */
    private const val FARTHEST = 1e-6

    /** A tap leaves its key in doubt while the neighbour is likelier than 1 in 150. */
    private const val IN_DOUBT = -5.0
    private const val MOST_MISSED = 3
}
