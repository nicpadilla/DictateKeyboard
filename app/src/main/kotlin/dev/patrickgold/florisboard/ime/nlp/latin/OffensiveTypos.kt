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

import kotlin.math.abs

/**
 * What the keyboard makes of a slip in an [OffensiveWords] word. Where the slip is clear it writes the word: `fuvk`.
 * Where it is not, the strip may still offer a swear word, `shkt`, `whire`, and only a tap writes it.
 *
 * Whoever swears and slips wants it put right like any other slip. But one innocent word that becomes a swear word does
 * more harm than a hundred slips left standing, and a slur more than a thousand. So to be written, such a word has to
 * lead by far more than others, and against two things apart. Against the ordinary words the typed one may stand for,
 * the odds of the decision say how often a slip was one of them. The bars leave room for what they cannot know: just
 * above them one slip in 400 was an ordinary word, and one in thousands for slurs. Against its being meant as it stands
 * they say too little, as they count every unlisted string alike: what people write beside these words are names, words
 * of other languages, abbreviations and milder words (`jsps`, `sehit`, `bullshirt`).
 *
 * Of the slips thumbs make in a million words, 93 in swear words end up as no word of the list, and this puts 45 of
 * them right; of 11 in slurs it is 2, and of 20 in coarse words 7. One ordinary word in fifty million becomes one of
 * these, nearly always by two slips at once.
 *
 * An offer changes nothing by itself, so it need not lead: it only has to be one of the likely things. Slurs and porn
 * are never offered so, and the coarse words that are ordinary enough to complete have their place in the strip anyway.
 */
internal object OffensiveTypos {

    /** Three letters are an abbreviation too often: `SSS`, `SEZ`, `AAS`. */
    private const val SHORTEST = 4

    /** How far such a word has to lead the typed one, and how far a slur. */
    private const val OVER_AS_TYPED = 2.0
    private const val SLUR_OVER_AS_TYPED = 3.0

    /** How far it has to lead all ordinary words together, and a slur the other words here as well. */
    private const val OVER_WORDS = 3.5
    private const val SLUR_OVER_WORDS = 4.0

    /**
     * And less where the words before ask for it: the tables of pairs hold none of these words, so the odds do not know
     * that "holy" and "piece of" are followed by one more often than by all ordinary words an unlisted one may be.
     */
    private const val OVER_WORDS_WHERE_ASKED = 2.0

    /** Minimum log odds against the other readings and keeping the spelling, about a 1 in 13 chance. */
    private const val OFFERED = -2.5

    /**
     * How frequent the words are that the list leaves out, on its scale, as it has words the subtitles hold as often
     * (tools/glide-dict/offensive_frequencies.py); the others are as rare as its rarest.
     */
    val UNLISTED: Map<String, Int> = """
        cocksucker 183 cocksuckers 148 dago 138 dyke 164 dykes 130 fag 184 faggot 190 faggots 158 fags 162
        fuckface 136 gook 152 gooks 142 jap 162 japs 171 jizz 136 kike 132 motherfuckin 169 nigga 200 niggas 175
        nigger 202 niggers 183 paki 132 shitter 141 spaz 144 spic 143 squaw 144 tranny 141 wop 148
        """.split(' ', '\n').filter { it.isNotEmpty() }.chunked(2).associate { (word, freq) -> word to freq.toInt() }
    private const val UNLISTED_LEAST = 128

    /**
     * One of these words that a slip was made in: clearly, so that it may be written, or perhaps, and then the strip
     * may offer it, but [behind] the one word that is likelier, if there is one.
     */
    class Meant(val reading: Reading, val isClear: Boolean, val behind: Reading? = null)

    /**
     * The offensive word that [typed] is a clear slip of, or a swear word near enough to offer, or null. [readings] are
     * the words it may stand for, weighed, [asTyped] is what speaks for leaving it as it is, and [chance] how probable
     * the words before make a word. [before] are those words themselves, the last two.
     */
    fun meantBy(
        typed: UnlistedWord,
        readings: List<Reading>,
        asTyped: Double,
        words: CorrectionDecision.Words,
        sqDistance: (Char, Char) -> Float?,
        chance: (String) -> Double,
        rules: Rules,
        before: List<String> = emptyList(),
        checkCancelled: () -> Unit = {},
    ): Meant? {
        if (typed.folded.length < SHORTEST || typed.folded.any { it !in 'a'..'z' } || mayBeMeant(typed)) return null
        // Before any word is weighed: it settles most letters of most words.
        val asked = askedForAfter(before)
        val beginsAnother = beginsAnotherWord(typed.folded, words.index)
        if (beginsAnother && asked.isEmpty()) return null
        val evidence = SlipEvidence(typed.folded, typed.points, typed.layout, sqDistance)
        fun weighed(word: String, freq: Int, chance: Double, meant: String = word): Reading? {
            val slips = evidence.of(meant) ?: return null
            return Reading(word, freq, slips).apply { weighFor(typed, rules, chance) }.takeIf { it.isRival }
        }

        val (offensive, ordinary) = readings.filter { it.isRival }.partition { it.isOffensive }
        val all = offensive + unlisted(typed, words, ::weighed)
        // The words it may be that nobody has weighed yet, looked for only once one of these leads the others.
        val further by lazy(LazyThreadSafetyMode.NONE) {
            furtherOff(typed, readings, words, chance, ::weighed, checkCancelled)
        }

        fun isClear(lead: Reading): Boolean {
            val isSlur = OffensiveWords.isSlur(lead.text)
            val isAsked = lead.text in asked
            if (beginsAnother && !isAsked) return false
            if (lead.odds - asTyped < (if (isSlur) SLUR_OVER_AS_TYPED else OVER_AS_TYPED)) return false
            if (isWrittenSo(typed.folded, lead) || isMilderForm(typed.folded, lead.text, words)) return false
            val bar = if (isSlur) SLUR_OVER_WORDS else if (isAsked) OVER_WORDS_WHERE_ASKED else OVER_WORDS
            fun leads(others: List<Reading>) = CorrectionOdds.confidence(lead.odds, others.map { it.odds }) >= bar
            if (!leads(ordinary)) return false
            val others = ordinary + further
            // Of `reyarded` the odds are a matter of where one tap landed, and no tap is as sure as a slur has to be.
            if (isSlur && others.any { it.split == null && it.slips.edits < 2 }) return false
            return leads(if (isSlur) others + (all - lead) else others)
        }

        fun offerOf(swearWord: Reading): Meant? {
            if (beginsAnother || words.own.anyLongerThan(typed.folded) || isWrittenSo(typed.folded, swearWord)) return null
            // `whori` goes on to "whoring", and none of these words is completed.
            if (WORDS.any { it.text.startsWith(typed.folded) }) return null
            fun isLikely(others: List<Reading>) =
                CorrectionOdds.confidence(swearWord.odds, others.map { it.odds } + asTyped) >= OFFERED
            // Which other swear word it may be makes this one no less fit to stand there.
            var others = ordinary + all.filterNot { OffensiveWords.isSwearWord(it.text) }
            if (!isLikely(others) || isMilderForm(typed.folded, swearWord.text, words)) return null
            others = others + further + begun(typed, words, chance, ::weighed)
            val likelier = others.filter { it.odds > swearWord.odds }.distinctBy { it.text }
            if (!isLikely(others) || likelier.size > 1) return null
            return Meant(swearWord, isClear = false, behind = likelier.firstOrNull())
        }

        val whole = all.filter { it.split == null }
        val lead = whole.maxByOrNull { it.odds } ?: return null
        if (isClear(lead)) return Meant(lead, isClear = true)
        return whole.filter { OffensiveWords.isSwearWord(it.text) }.maxByOrNull { it.odds }?.let(::offerOf)
    }

    /** The words that [before], what stands before the typed one, calls for: "holy shti", "a piece of ahit". */
    private fun askedForAfter(before: List<String>): Set<String> = when (before.lastOrNull()) {
        "holy" -> SHOUTED
        "of" -> if (before.getOrNull(before.size - 2) in HEAPS) FILTH else emptySet()
        else -> emptySet()
    }

    private val SHOUTED = setOf("shit", "shite", "fuck", "crap", "hell")
    private val FILTH = setOf("shit", "shite", "crap", "bullshit")
    private val HEAPS = setOf("piece", "pieces", "full", "load", "loads", "pile", "crock", "sack", "bag", "bunch")

    /**
     * The ordinary words the corrector weighs for no other word, as they are meant too seldom to matter there: those
     * two slips from letters so few or that begin a word (`dcik` for "sick", `cunr` for "count"). They take too long to
     * find for more than the few words that get here.
     */
    private fun furtherOff(
        typed: UnlistedWord,
        readings: List<Reading>,
        words: CorrectionDecision.Words,
        chance: (String) -> Double,
        weighed: (word: String, freq: Int, chance: Double) -> Reading?,
        checkCancelled: () -> Unit,
    ): List<Reading> {
        val known = readings.mapTo(HashSet()) { it.text }
        return CorrectionReaders.distance2(typed.folded, words.alphabet, words.index, checkCancelled)
            .filter { it !in known && it !in OffensiveWords.ALL }
            .mapNotNull { word -> words.freq[word]?.let { weighed(word, it, chance(word)) } }
    }

    /**
     * Whether [typed] is how people write [meant] for a filter or for the sound (`fcking`, `btch`, `shiit`, `bitchz`),
     * or only its beginning. A letter too many is a slip where a key was hit together with the one beside it, inside
     * the word; one in eighty of its slips is another one, and words like `ifucking` and `sehit` are none.
     */
    private fun isWrittenSo(typed: String, meant: Reading): Boolean {
        val word = meant.text
        val slips = meant.slips
        if (word.startsWith(typed) || slips.typedTwice > 0 || slips.stray > 0) return true
        if (slips.strayBeside > 0 && (typed.first() != word.first() || typed.last() != word.last())) return true
        val vowel = word.indexOfFirst { it in CorrectionReaders.VOWELS }
        return slips.leftOut > 0 && vowel >= 0 && typed.getOrNull(vowel) == word.getOrNull(vowel + 1)
    }

    /**
     * Whether [typed] is as far as somebody has got with an ordinary word, or where Space cut it short: `shir`, `sexu`,
     * `shti` ("shtick"). The strip is not to show one of these words on the way there.
     */
    private fun beginsAnotherWord(typed: String, index: TouchBeamDecoder.PrefixIndex): Boolean {
        val range = index.rangeOf(typed)
        return range >= 0 && ((range ushr 32).toInt() until (range and 0xFFFFFFFFL).toInt())
            .any { index.words.wordAt(it) !in OffensiveWords.ALL }
    }

    /**
     * What [typed] may be the beginning of, right so far or with one slip: from each such beginning on the commonest
     * longer word. The decision leaves them out, as Space ends the word, but the strip is read while it is typed.
     */
    private fun begun(
        typed: UnlistedWord,
        words: CorrectionDecision.Words,
        chance: (String) -> Double,
        weighed: (word: String, freq: Int, chance: Double, start: String) -> Reading?,
    ): List<Reading> {
        val index = words.index
        val starts = CorrectionReaders.startsWithinOneEdit(typed.folded, words.alphabet, index)
        return starts.filter { it.length >= SHORTEST - 1 }.mapNotNull { start ->
            val range = index.rangeOf(start)
            if (range < 0) return@mapNotNull null
            val at = ((range ushr 32).toInt() until (range and 0xFFFFFFFFL).toInt()).asSequence()
                .filter { index.words.lengthOf(it) > start.length && index.words.wordAt(it) !in OffensiveWords.ALL }
                .maxByOrNull { index.freqs.getOrNull(it) ?: 0 } ?: return@mapNotNull null
            val word = index.words.wordAt(at)
            weighed(word, index.freqs.getOrNull(at) ?: 0, chance(word), start)
        }
    }

    /**
     * Whether [typed] is [meant] with another word in the place of the offensive one in it, or with that one spelled on
     * purpose: `bullshirt`, `motherducker`, `ducker`, `clusterfuk`. Whoever does not want to write [meant] writes that.
     * Of the list's words of three letters too many are a slip here (`bullsit`), and so is most beside one of three.
     */
    private fun isMilderForm(typed: String, meant: String, words: CorrectionDecision.Words): Boolean {
        val same = typed.commonPrefixWith(meant).length
        val sameAfter = minOf(typed.commonSuffixWith(meant).length, minOf(typed.length, meant.length) - same)
        val longer = meant.length - typed.length
        fun isPart(part: String) =
            part.length >= PART_OF_COMPOUND && (part in words.freq || part in OffensiveWords.ALL)
        for (from in 0..same) {
            if (from > 0 && !isPart(typed.take(from))) continue
            for (to in typed.length - sameAfter..typed.length) {
                if (to + longer - from < WORD_INSTEAD) continue
                if (meant.substring(from, to + longer) !in OffensiveWords.ALL) continue
                val instead = typed.substring(from, to)
                val rest = typed.substring(to)
                val isWord = instead.length >= WORD_INSTEAD && instead in words.freq
                // What the table has is mostly names, and `gucking` no form of one.
                val isCompound = from > 0 || rest !in ENDINGS
                val isMeant =
                    if (isCompound) isWord || words.isMeant(instead) else isWord && instead !in OffensiveWords.ALL
                if (isMeant && (rest in ENDINGS || isPart(rest))) return true
            }
        }
        return false
    }

    private const val PART_OF_COMPOUND = 3
    private const val WORD_INSTEAD = 4
    private val ENDINGS = setOf("", "s", "es", "er", "ers", "ed", "in", "ing", "y")

    private fun mayBeMeant(typed: UnlistedWord): Boolean = typed.isRareForm || typed.isMeant || typed.isKnown ||
        typed.isPossessive || typed.isMadeOfWords || typed.isName || typed.isWrittenBefore || typed.isInAddress

    /** Whether [typed] is close enough to one of these words for the corrector to read it so, going by its letters. */
    fun isNear(typed: String, sqDistance: (Char, Char) -> Float?): Boolean {
        val evidence = SlipEvidence(typed, points = null, layout = null, sqDistance)
        val most = if (typed.length < CorrectionDecision.TWO_EDITS_FROM) 1 else 2
        return within(most, typed).any { word -> evidence.of(word)?.let { it.edits <= most } == true }
    }

    /**
     * The words that [most] slips may make [typed] of, by their length and by the letters only one of the two has: a
     * glance at each, where to weigh one takes a hundred times as long.
     */
    private fun within(most: Int, typed: String): List<String> {
        val letters = lettersOf(typed)
        return WORDS.filter {
            abs(it.text.length - typed.length) <= 1 && (letters and it.letters.inv()).countOneBits() <= most &&
                (it.letters and letters.inv()).countOneBits() <= most
        }.map { it.text }
    }

    private class Word(val text: String) {
        val letters = lettersOf(text)
    }

    private val WORDS = OffensiveWords.ALL.map(::Word)

    /** Which letters [word] has, one bit each. */
    private fun lettersOf(word: String): Int =
        word.fold(0) { letters, c -> if (c in 'a'..'z') letters or (1 shl (c - 'a')) else letters }

    /**
     * The words the list leaves out, as readings of [typed]. Only here: among the ordinary readings they would keep
     * others from being taken.
     */
    private fun unlisted(
        typed: UnlistedWord,
        words: CorrectionDecision.Words,
        weighed: (word: String, freq: Int, chance: Double) -> Reading?,
    ): List<Reading> = within(Reading.mostSlips(typed.folded), typed.folded)
        .filter { it !in words.freq && words.own[it] == null }
        .mapNotNull { word ->
            val freq = UNLISTED[word] ?: UNLISTED_LEAST
            weighed(word, freq, CHANCE_OF_RAREST + CHANCE_STEP * (freq - UNLISTED_LEAST))
        }

    /**
     * [WordChance] of a listed word by its frequency, within a tenth: it knows no places for these words, and the
     * tables of pairs hold none of them.
     */
    private const val CHANCE_OF_RAREST = -13.8
    private const val CHANCE_STEP = 0.031
}
