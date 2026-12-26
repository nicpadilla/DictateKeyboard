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
 * The contractions of English by their letters alone: `don't` for `dont`, `I'm` for `im`.
 *
 * One contraction in four is typed that way, so it is a form like any other word: a key can be missed in it (`dknt`,
 * `cabt`) and a letter left out (`didn`), and what comes of it may be a word of its own (`font`, `hea`). [SlipOdds]
 * reads it as one.
 *
 * A closed list, because the word list's own forms with an apostrophe are possessives and scraps as well (`don'ts`,
 * `wan't`). Folded, as the list's keys are.
 */
internal object Contractions {
    private val byLetters: Map<String, String> = listOf(
        "i'm", "i've", "i'll", "i'd", "you're", "you've", "you'll", "you'd", "he's", "he'll", "he'd", "she's", "she'll",
        "she'd", "it's", "it'll", "it'd", "we're", "we've", "we'll", "we'd", "they're", "they've", "they'll", "they'd",
        "that's", "that'll", "that'd", "there's", "there'll", "here's", "what's", "who's", "where's", "how's", "when's",
        "let's", "don't", "doesn't", "didn't", "can't", "couldn't", "won't", "wouldn't", "shouldn't", "mustn't",
        "isn't", "aren't", "wasn't", "weren't", "ain't", "haven't", "hasn't", "hadn't",
        "could've", "would've", "should've", "mightn't",
    ).associateBy { it.replace("'", "") }

    // Restore only missing apostrophes. Dropping part of the word can change its meaning:
    // "mightn'tve" used to become "might've", and "couldn'tve" became "couldn't".
    private val combined = buildSet {
        for (first in listOf(
            "wouldn't", "couldn't", "shouldn't", "mightn't", "mustn't", "needn't", "oughtn't", "can't", "won't",
            "i'd", "you'd", "he'd", "she'd", "it'd", "we'd", "they'd", "that'd", "there'd", "who'd", "what'd", "where'd",
        )) add("$first've")
        addAll(listOf("y'all'd", "y'all're", "y'all've", "y'all'd've"))
    }

    private val missingMarks = buildMap {
        // At most three marks. Build the variants once, including "couldnt've" and "couldn'tve".
        fun omit(word: String, spelling: String, from: Int) {
            for (at in from until spelling.length) {
                if (spelling[at] != '\'') continue
                val shorter = spelling.removeRange(at, at + 1)
                put(shorter, word)
                omit(word, shorter, at)
            }
        }
        for (word in combined) omit(word, word, 0)
    }

    /** Spellings the dictionary lacks, including the keyboard's own corrections. */
    fun isUnlistedForm(word: String): Boolean = word in combined || word in unlisted

    private val unlisted = setOf("mightn't", "o'er", "g'day", "'em", "'cause", "'til", "'tis", "'twas", "'twill")

    // Only for suggestions. Some have an ordinary reading without the mark, e.g. "who're".
    private val moreSpellings = buildList {
        addAll(listOf(
            "daren't", "needn't", "oughtn't", "mayn't", "shan't", "must've", "might've", "there'd", "there're",
            "ma'am", "o'clock", "c'mon", "y'all", "d'you",
        ))
        for (stem in listOf("how", "what", "when", "where", "who", "why")) {
            for (ending in listOf("d", "ll", "ve", "re", "s")) add("$stem'$ending")
        }
    }.associateBy { it.replace("'", "") }

    fun spellingFor(letters: String): String? = byLetters[letters] ?: moreSpellings[letters]

    /** Offer both readings until more words settle the spelling. */
    fun questionOffer(letters: String): String? = when (letters) {
        "whore", "whereve", "whenve" -> spellingFor(letters)
        "whove" -> "whoever"
        "whatve" -> "whatever"
        "howve" -> "however"
        else -> null
    }

    // A participle like "been" needs "have". "Put", "sent" and "left" also work without it.
    private val afterHave = setOf(
        "been", "gone", "seen", "taken", "gotten", "hidden", "written", "given", "eaten",
        "ridden", "driven", "spoken", "thrown", "fallen", "grown", "shown", "flown", "broken",
        "known", "chosen", "done", "worn", "forgotten", "drawn",
    )

    // These also work without "have". They settle "would of left" but not "whereve you left".
    private val otherParticiples = setOf(
        "had", "made", "said", "thought", "heard", "stood", "felt", "found", "kept", "sent", "brought", "read",
        "told", "left", "come", "lost", "run", "won", "met", "understood", "bought", "caught", "built", "used",
        "spent", "slept", "paid", "woken", "got", "put", "hurt", "let", "set", "cut", "become", "sat",
        "begun", "sworn", "held", "sold", "cost", "meant", "stolen", "led", "hit",
        "hung", "forgiven", "misunderstood", "taught", "drunk", "wound", "risen", "lent", "mistaken", "sought", "stuck",
        "struck", "lain", "fought", "beaten", "shut", "spread", "fed", "dug",
    )

    fun isParticiple(word: String) = word in afterHave || word in otherParticiples ||
        word.length >= 5 && word.endsWith("ed") && word.all { it in 'a'..'z' }

    fun questionWithHave(first: String, subject: String, verb: String): String? {
        if (subject != "you" && subject != "we" && subject != "they" && subject != "i") return null
        if (verb !in afterHave) return null
        return when (first) {
            "wherever" -> "where've"
            "whenever" -> "when've"
            else -> null
        }
    }

    private val subjects = setOf(
        "he", "she", "it", "there", "that", "this", "everyone", "someone", "anyone", "nobody", "everything", "everybody",
    )

    fun whyIs(before: String, next: String): String? {
        // Keep "the whys he gave", "the hows and whys" and "5 whys".
        if (next !in subjects || before.trimEnd().lastOrNull()?.isDigit() == true) return null
        return "why's".takeUnless { ChatSpellings.isMeantAfter(before, "whys") }
    }

    private val repeated = buildMap {
        for ((letters, contraction) in byLetters) {
            val suffix = contraction.substring(contraction.indexOf('\''))
            put(letters + suffix, contraction) // dont't
            put(contraction + suffix, contraction) // don't't
            put(contraction.replace("'", "''"), contraction) // don''t
        }
    }

    /** "don;t", "we 're". The mark or space may be deliberate, so only offer this for a tap. */
    fun offerForBreak(word: String): String? {
        if (word.length !in 3..14) return null
        val at = word.indexOfFirst { it == ',' || it == ';' || it == ' ' }
        if (at <= 0 || at == word.lastIndex || word.drop(1).any { it.isUpperCase() }) return null
        val fixed = when {
            word[at] != ' ' -> word.replaceRange(at, at + 1, "'")
            word[at - 1] == '\'' || word[at + 1] == '\'' -> word.removeRange(at, at + 1)
            else -> return null
        }.lowercase()
        // Space or the comma itself may already have turned "didn" into "didn't".
        return repeated[fixed] ?: byLetters[fixed.replace("'", "")]?.takeIf { it == fixed }
    }

    /** Missing marks in a combined contraction, a repeated ending, or an apostrophe typed late. */
    fun apostropheSlip(word: String): String? {
        missingMarks[word]?.let { return it }
        if ('\'' !in word) return null
        repeated[word]?.let { return it }
        if (!word.endsWith('\'')) return null
        val letters = word.dropLast(1)
        return byLetters[letters]?.takeIf { EnglishTypingCorrections.isCommonSlip(letters) }
    }

    private fun Char.isApostrophe() = this == '\'' || this == '’'

    /** Keep the closing quote in "say 'dont'" and ignore apostrophes inside words. */
    private fun inQuotes(text: CharSequence, start: Int): Boolean {
        for (i in start - 1 downTo 0) {
            val c = text[i]
            if (c == '\n' || c == '\r') break
            if (c == '‘') return true
            if (!c.isApostrophe()) continue
            if (i == 0 || !text[i - 1].isLetterOrDigit()) return true
            if (text.getOrNull(i + 1)?.isLetterOrDigit() != true) return false
        }
        return false
    }

    /** Wait for the end of "dont'" or "dont't" instead of first turning "dont" into "don't". */
    fun waitForApostrophe(text: CharSequence, typed: String, proposed: CharSequence): Boolean {
        val letters = typed.lowercase()
        // The dictionary cannot tell us that "mightn" continues with an apostrophe.
        if (letters == "mightn") return true
        val contraction = byLetters[letters] ?: return false
        return EnglishTypingCorrections.isCommonSlip(letters) && text.endsWith(typed) &&
            proposed.toString().replace('’', '\'').equals(contraction, true) && !inQuotes(text, text.length - typed.length)
    }

    /** Return the start of a known contraction only. A closing quote or a tag keeps the two sides apart. */
    private fun startAcrossMark(text: CharSequence, start: Int): Int {
        val last = text[start - 1]
        val split = when {
            last == ',' || last == ';' -> start - 1
            start < 2 -> return start
            last == ' ' && text[start - 2].isApostrophe() -> start - 2
            last.isApostrophe() && text[start - 2] == ' ' -> start - 2
            else -> return start
        }
        var left = split
        while (left > 0 && text.length - left < 14 &&
            (text[left - 1].isLetter() || text[left - 1].isApostrophe())
        ) left--
        if (left == split || left > 0 && !text[left - 1].isWhitespace()) return start
        if (offerForBreak(text.substring(left).replace('’', '\'')) == null || inQuotes(text, left)) return start
        if (inCodeSpan(text.subSequence(0, left))) return start
        return left
    }

    /** The word iterator splits "don;t", "dont'" and "don''t" at the mark. */
    fun startOfSlip(text: CharSequence, start: Int): Int {
        if (start == 0) return start
        if (text.length - start in 1..2) {
            val across = startAcrossMark(text, start)
            if (across < start) return across
        }
        val last = text[start - 1]
        if (!last.isApostrophe()) return start
        val trailing = start == text.length
        if (!trailing && (start < 2 || !text[start - 2].isApostrophe())) return start
        var left = start - if (trailing) 1 else 2
        if (left <= 0 || !text[left - 1].isLetter()) return start
        while (left > 0 && text[left - 1].isLetter() && text.length - left < 14) left--
        if (left > 0 && (text[left - 1].isLetterOrDigit() || text[left - 1] in "_/@#")) return start
        val word = text.substring(left).lowercase().replace('’', '\'')
        if (apostropheSlip(word) == null || trailing && inQuotes(text, left)) return start
        return left
    }

    /**
     * Whether [typed] reads as two contractions of which the likelier may turn a sentence into its opposite: a missed
     * key makes `dint` of `don't`, and many write `didn't` so. Typed for `didn't` in comments, two in five became
     * `don't`. So it is offered, and never put in unasked.
     */
    fun isUnclear(typed: String): Boolean = typed == "dint"

    private val stems: Set<String> = byLetters.values.mapTo(HashSet()) { it.substringBefore('\'') }

    /** Whether one of them has [letters] before its apostrophe: `don` of `don't`. */
    fun hasStem(letters: String): Boolean = letters in stems

    /** The contraction written with [letters] and an apostrophe, or null. */
    fun of(letters: String): String? = byLetters[letters]

    /**
     * Whether [typed] is a letter or two away from a contraction's letters, so that it is worth asking how likely it
     * was one. Most half-typed words are not, and they are asked about at every key.
     */
    fun isNear(typed: String): Boolean = byLetters.keys.any { letters ->
        when (typed.length - letters.length) {
            0 -> typed.indices.count { typed[it] != letters[it] } <= 2
            1 -> isWithOneMore(typed, letters)
            -1 -> isWithOneMore(letters, typed)
            else -> false
        }
    }

    /** Whether [longer] is [shorter] with one letter put in. */
    private fun isWithOneMore(longer: String, shorter: String): Boolean {
        var same = 0
        while (same < shorter.length && longer[same] == shorter[same]) same++
        return longer.regionMatches(same + 1, shorter, same, shorter.length - same)
    }
}
