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

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import kotlin.math.ln
import kotlin.math.ln1p

/**
 * Missing apostrophes that leave a real word (keyboards project, apostrophe pairs): `were` in "Hello, were going to the
 * store", where `we're` was meant. The word is right as a word, so neither the corrector nor the slips that spell
 * another word ([ListedSlips]) look at it, and the word list cannot settle it: `were` is far commoner than `we're`. Ten
 * pairs, a plain word and its contraction ([PAIRS]), and only ever an apostrophe added.
 *
 * Settled as checkers with few false alarms settle confusable words (Word 2007, LanguageTool): from counts of the words
 * around the word, with a threshold per pair. Two kinds of count, added:
 *  - **the window table** ([Tables.windows]): how often each form stands with the word before it, the words before and
 *    after it, and the word after it, in Leipzig's news and web text. A sentence start, a clause start after a mark
 *    and a start after a greeting each stand in for the word before, so "Hello, were going" reads `<g> were going`:
 *    a missing subject at a clause start is the strongest sign of `we're`. A form scores ln(count + 1) summed over the
 *    windows the words around it allow (Bergsma et al. 2009);
 *  - **the conversational n-grams** ([Tables.ngrams]): ln P of the form after the two words before it, and of the next
 *    word after the form, by Vertanen and Kristensson's 3-gram model of conversational text. Without them the window
 *    table changed "your running shoes" and "your going away party", and put back 3 of 12 `were` instead of 6.
 *
 * The contraction's lead is its score less the plain word's ([leads]). Measured offline (reports/
 * apostrophe-offline-check.md, whose script `benchmark/lm/apostrophe_check.py` this ports, its arithmetic included):
 *  - **at Space**, from the words before alone, keeping the false alarms on held-out web text within each pair's
 *    budget cost most of `were`, so there the lead only ranks the strip, but for three pairs ([AT_SPACE]);
 *  - **once the next word is typed**, as the word before is revised, each pair's two limits ([Limits],
 *    [CorrectionReaders.Tuning.apostropheThreshold]), tuned where the revision acts, put back 99 of 112 development
 *    apostrophes and changed none of the 109 words meant as typed.
 *
 * Pure functions over the tables, so that the replay and the tests run exactly what the keyboard runs.
 */
internal object ApostrophePairs {
    /** Each plain word and its contraction, as the word list writes it. */
    val PAIRS: Map<String, String> = mapOf(
        "were" to "we're", "its" to "it's", "your" to "you're", "well" to "we'll", "lets" to "let's",
        "cant" to "can't", "wont" to "won't", "ill" to "i'll", "hell" to "he'll", "wed" to "we'd",
    )

    /**
     * The plain words Space already puts right, and what the contraction must lead by there ([Leads.atSpace]). Nobody
     * writes `cant` or `wont` in earnest, and at the end of a message no next word comes to tell. `lets` only where a
     * sentence starts: elsewhere somebody may let somebody do something ("my dad lets me", "but lets you choose"). The
     * other seven are common words, `ill` among them ("I was so ill", "old and ill"). As contractions they need a word
     * after them, so little is lost by waiting for it.
     */
    private val AT_SPACE: Map<String, Double> = mapOf("cant" to 0.0, "wont" to 0.0, "lets" to 1.0)

    /**
     * What the contraction of [plain] must lead by for Space to write it with the words of [context] before it, or null
     * where the next word is waited for ([AT_SPACE]).
     */
    fun limitAtSpace(plain: String, context: Context): Double? =
        AT_SPACE[plain].takeIf { plain != "lets" || context.l1 == SENTENCE_START || context.l1 == AFTER_GREETING }

    /**
     * What a pair's contraction must lead by, once the next word is typed, to be put in the plain word's place
     * ([exceeds]): [seen] where the next word was counted beside either form ([Leads.nextSeen]), [unseen] where it was
     * not, or is a number or a symbol, and the words before speak almost alone.
     */
    data class Limits(val seen: Double, val unseen: Double)

    /** The bundled tables: the window counts, and the conversational n-grams as an ARPA model. */
    class Tables(val windows: NgramCounts, val ngrams: BackoffModel) {
        internal val sentenceStart = ngrams.idOf("<s>")
        internal val sentenceEnd = ngrams.idOf("</s>")
        internal val unknown = ngrams.idOf("<unk>")

        /** Whether both were read, with the marks the n-grams are asked about. */
        val isUsable: Boolean
            get() = !windows.isEmpty && !ngrams.isEmpty && sentenceStart >= 0 && sentenceEnd >= 0 && unknown >= 0
    }

    // ── The words around a word ──────────────────────────────────────────────────────────────────────────────────

    /** A clause mark in place of the word before: a sentence start, a start after a mark, a start after a greeting. */
    const val SENTENCE_START = "<s>"
    const val CLAUSE_START = "<c>"
    const val AFTER_GREETING = "<g>"

    /** A clause end in place of the word after. */
    const val CLAUSE_END = "<ce>"

    private val STARTS = setOf(SENTENCE_START, CLAUSE_START, AFTER_GREETING)
    private val GREETINGS = setOf("hello", "hi", "hey", "hiya", "heya", "howdy")

    /**
     * The words around a plain word as the tables count them: [l2] and [l1] the two before it, [r1] the one after,
     * each a word in lower case, a clause mark in its place ([SENTENCE_START], [CLAUSE_START], [AFTER_GREETING] before,
     * [CLAUSE_END] after), or null where nothing can be counted (a number, a symbol, nothing typed yet).
     *
     * [eligible]: whether the word was typed as the keyboard treats a typed word, so that the pairs may weigh it at all —
     * in lower case, or capitalised where a sentence starts, as the keyboard's own capital. A word in capitals and a
     * capital in mid-sentence (a name, "Wed" for Wednesday) are left alone.
     *
     * [subjectBefore]: whether the word before closes a list of people, "Sami and Layla", "my brother and I", so that a
     * verb follows. [nameAfter]: whether the word after is a name, one capital and the rest small.
     */
    class Context(
        val l2: String?,
        val l1: String?,
        val r1: String?,
        val eligible: Boolean,
        val subjectBefore: Boolean = false,
        val nameAfter: Boolean = false,
    )

    /** A word of the text with what surrounds it, as the offline check's `tokens` reads it. */
    class Token(val start: Int, val core: String, val word: String?, val opens: Boolean) {
        var endsClause = false
        var endsSentence = false
    }

    /**
     * The words around [word], typed after [before] and followed by [after] (the spaces and the next word, or nothing
     * at Space), or null where [word] does not stand as a word of its own there. Read as the offline check reads a
     * sentence, so that the windows asked for are the ones the table counted, with two additions it never met in its
     * one-line sentences: a line break ends a sentence, as Android capitalises after one; and a title's full stop
     * (`Mr.`, `Dr.`) leaves a capital after it a name (phase 4a's rule 6).
     */
    fun contextOf(before: String, word: String, after: String): Context? {
        val pre = normalise(before)
        val toks = tokens(pre + normalise(word + after))
        val k = toks.indexOfFirst { it.start >= pre.length }
        if (k < 0) return null
        val token = toks[k]
        if (token.word == null || token.start != pre.length) return null
        val prev = toks.getOrNull(k - 1)
        val afterTitle = prev != null && prev.endsSentence && prev.core in TITLES
        val sentenceStart = (prev == null || prev.endsSentence || token.opens) && !afterTitle
        val l1 = clauseStart(toks, k) ?: prev?.word
        val l2 = if (l1 == null || l1 in STARTS) null else clauseStart(toks, k - 1) ?: toks.getOrNull(k - 2)?.word
        val r1 = if (clauseEnd(toks, k)) CLAUSE_END else toks[k + 1].word
        return Context(
            l2, l1, r1, isEligible(token, sentenceStart),
            subjectBefore = l1 !in STARTS && closesSubject(toks, k - 1),
            nameAfter = r1 != CLAUSE_END && toks.getOrNull(k + 1)?.core?.let(::isName) == true,
        )
    }

    /** Whether token [i] is a name or `I` with an `and` before it in the same clause, at most [SUBJECT_REACH] words back. */
    private fun closesSubject(toks: List<Token>, i: Int): Boolean {
        val last = toks.getOrNull(i)?.core ?: return false
        if (last != "I" && !isName(last)) return false
        return (i - 1 downTo maxOf(0, i - SUBJECT_REACH)).asSequence()
            .takeWhile { !toks[it].endsClause && !toks[it + 1].opens }
            .any { toks[it].word == "and" }
    }

    private const val SUBJECT_REACH = 3

    private fun isName(core: String): Boolean =
        core.length > 1 && core[0].isUpperCase() && core.drop(1).let { it == it.lowercase() && '\'' !in it }

    /** Titles, as written, whose full stop ends the abbreviation and not the sentence ([LatinLanguageProvider.startsSentence]). */
    private val TITLES = setOf("Mr", "Ms", "Mrs", "Dr", "St")

    /** The clause mark in place of the word before token [i], or null where a word stands there. */
    private fun clauseStart(toks: List<Token>, i: Int): String? {
        val prev = toks.getOrNull(i - 1)
        var mark = if (prev == null || prev.endsSentence) SENTENCE_START else null
        if (prev != null && prev.word in GREETINGS) {
            mark = AFTER_GREETING
        } else if (mark == null && (prev!!.endsClause || toks[i].opens)) {
            mark = CLAUSE_START
        }
        return mark
    }

    /** Whether a clause ends after token [i]: the text ends, a mark ends it, or the next word opens a quote. */
    private fun clauseEnd(toks: List<Token>, i: Int): Boolean =
        i + 1 >= toks.size || toks[i].endsClause || toks[i + 1].opens

    /**
     * Whether [token] was typed as the keyboard treats a typed word: in lower case, or capitalised at a sentence start
     * ([sentenceStart]), where the capital is the keyboard's own; or `I'll` and `Ill`, whose capital is the pronoun's.
     */
    private fun isEligible(token: Token, sentenceStart: Boolean): Boolean {
        val core = token.core
        if (core == core.lowercase()) return true
        if (core == "I'll" || core == "Ill") return true
        val rest = core.substring(1)
        return sentenceStart && core[0].isUpperCase() && rest == rest.lowercase()
    }

    private const val APOSTROPHES = "’‘ʼ＇´"

    /** NFC, with every apostrophe read as `'` (and a `’` lost as U+FFFD between two letters, as Leipzig has some). */
    fun normalise(text: String): String {
        val nfc = if (Normalizer.isNormalized(text, Normalizer.Form.NFC)) {
            text
        } else {
            Normalizer.normalize(text, Normalizer.Form.NFC)
        }
        fun isAsciiLetter(c: Char?) = c != null && (c in 'a'..'z' || c in 'A'..'Z')
        val out = StringBuilder(nfc.length)
        for (i in nfc.indices) {
            val c = nfc[i]
            val lost = c == '�' && isAsciiLetter(nfc.getOrNull(i - 1)) && isAsciiLetter(nfc.getOrNull(i + 1))
            out.append(if (lost || c in APOSTROPHES) '\'' else c)
        }
        return out.toString()
    }

    private const val OPENERS = "\"“„«([{<'"
    private const val CLOSERS = "\"”»)]}>"
    private const val CLAUSE_MARKS = ",;:.!?…"
    private const val SENTENCE_MARKS = ".!?…"
    private const val DASHES = "-—–―"
    private const val EMPHASIS = "*_~"

    /**
     * The words of [text] (already [normalise]d) with what surrounds them, as the offline check's `tokens` reads them:
     * a run of characters between spaces, split at a dash, which ends the clause before it and opens the one after;
     * opening quotes and brackets taken off the front, marks, closing quotes and brackets off the end. A run of marks
     * alone is a boundary. And, beyond the offline check, a line break ends a sentence.
     */
    fun tokens(text: String): List<Token> {
        val out = ArrayList<Token>()
        var pendingOpen = false

        fun piece(from: Int, to: Int) {
            if ((from until to).all { text[it] in DASHES }) {
                out.lastOrNull()?.endsClause = true
                pendingOpen = true
                return
            }
            var start = from
            var end = to
            var opens = pendingOpen
            pendingOpen = false
            while (start < end && (text[start] in OPENERS || text[start] in EMPHASIS)) {
                opens = opens || text[start] in OPENERS
                start++
            }
            var endsClause = false
            var endsSentence = false
            while (start < end) {
                val c = text[end - 1]
                when {
                    c in CLAUSE_MARKS -> {
                        endsClause = true
                        endsSentence = endsSentence || c in SENTENCE_MARKS
                    }
                    c in CLOSERS -> endsClause = true
                    // A closing ' is a plural's possessive as often as a quote: no boundary.
                    c != '\'' && c !in EMPHASIS -> break
                }
                end--
            }
            if (start == end) {
                val last = out.lastOrNull()
                if (last != null && (endsClause || opens)) {
                    last.endsClause = true
                    last.endsSentence = last.endsSentence || endsSentence
                }
                pendingOpen = opens || endsClause
                return
            }
            val core = text.substring(start, end)
            val lower = core.lowercase()
            out.add(
                Token(start, core, lower.takeIf(::isWord), opens).also {
                    it.endsClause = endsClause
                    it.endsSentence = endsSentence
                },
            )
        }

        var i = 0
        while (i < text.length) {
            var lineBreak = false
            while (i < text.length && isSpace(text[i])) {
                lineBreak = lineBreak || text[i] == '\n' || text[i] == '\r'
                i++
            }
            if (i >= text.length) break
            if (lineBreak) {
                out.lastOrNull()?.let {
                    it.endsClause = true
                    it.endsSentence = true
                }
            }
            val runEnd = (i until text.length).firstOrNull { isSpace(text[it]) } ?: text.length
            // Split at the dashes the offline check splits at: an em, en or horizontal dash, or two hyphens or more.
            var pieceStart = i
            var at = i
            while (at < runEnd) {
                val c = text[at]
                val dash = when {
                    c == '—' || c == '–' || c == '―' -> 1
                    c == '-' && at + 1 < runEnd && text[at + 1] == '-' -> {
                        var stop = at
                        while (stop < runEnd && text[stop] == '-') stop++
                        stop - at
                    }
                    else -> 0
                }
                if (dash > 0) {
                    if (pieceStart < at) piece(pieceStart, at)
                    piece(at, at + dash)
                    at += dash
                    pieceStart = at
                } else {
                    at++
                }
            }
            if (pieceStart < runEnd) piece(pieceStart, runEnd)
            i = runEnd
        }
        return out
    }

    /** White space as Python's `\s` reads it: Kotlin's, and the next-line character. */
    private fun isSpace(c: Char) = c.isWhitespace() || c == '\u0085'

    /**
     * Whether [s] is a word as the offline check's `WORD` reads one: letters, or runs of letters joined by single
     * apostrophes or hyphens. A letter is what Python's `[^\W\d_]` matches: a letter or a numeral that is no digit.
     */
    private fun isWord(s: String): Boolean {
        var afterLetter = false
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            when {
                isLetter(cp) -> afterLetter = true
                (cp == '\''.code || cp == '-'.code) && afterLetter -> afterLetter = false
                else -> return false
            }
            i += Character.charCount(cp)
        }
        return afterLetter
    }

    private fun isLetter(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.UPPERCASE_LETTER.toInt(), Character.LOWERCASE_LETTER.toInt(), Character.TITLECASE_LETTER.toInt(),
        Character.MODIFIER_LETTER.toInt(), Character.OTHER_LETTER.toInt(), Character.LETTER_NUMBER.toInt(),
        Character.OTHER_NUMBER.toInt(),
        -> true
        else -> false
    }

    // ── The guard ────────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * Whether no contraction may follow [l1], the word before: phase 4a's rule 3 — after an article or a possessive
     * ("his wont", "the ill"), except one in `'s` ("tell her it's fine") — extended to any word ending in `'s`, as a
     * possessive noun ("the old farmer's wont"). On held-out web text the extension blocked 6 of 33,501 contractions
     * ("PC's can't").
     */
    fun isGuarded(contraction: String, l1: String?): Boolean {
        if (l1 == null || l1 in STARTS) return false
        if (l1 in LatinLanguageProvider.ARTICLES_AND_POSSESSIVES && !contraction.endsWith("'s")) return true
        return l1.endsWith("'s")
    }

    /**
     * The guard above, and two places where `were` is the verb whatever the tables say, which know no names: after a
     * list of people ("Sami and Layla were trying"), and opening a question about someone ("Were Tom and Mary there?").
     * They were 16 of the 19 correct uses the revision changed of 2,266 in Tatoeba's English sentences, and none of the
     * 50 apostrophes it put back there.
     */
    fun isGuarded(contraction: String, context: Context): Boolean =
        isGuarded(contraction, context.l1) || contraction == "we're" &&
            (context.subjectBefore || context.l1 in STARTS && context.nameAfter)

    // ── The scores ───────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * How far the contraction leads the plain word, in nats: [atSpace] from the words before, [withNext] with the next
     * word too. [nextSeen]: whether the next word was counted beside either form (a window of the word after), so that
     * it speaks in [withNext]; otherwise the words before speak almost alone, and [Limits.unseen] applies.
     */
    class Leads(val atSpace: Double, val withNext: Double, val nextSeen: Boolean)

    /** ln 10, for the n-grams' log10 probabilities, as Python's `math.log(10.0)`. */
    private val LN10 = ln(10.0)

    /** What a word outside the n-grams' vocabulary pays: their `<unk>` shared evenly over 100,000 words. */
    private val OOV_PENALTY = ln(100_000.0)

    /**
     * The contraction of [plain]'s lead over it in [context], by both tables: the window table's and the conversational
     * n-grams' leads added, each moment apart. In the offline check's order of operations, so that a lead it printed
     * is the lead computed here, to the last digit but one.
     */
    fun leads(plain: String, context: Context, tables: Tables): Leads {
        val contraction = PAIRS.getValue(plain)
        val l1 = context.l1
        val r1 = context.r1
        fun window(contracted: Long, typed: Long): Double = ln1p(contracted.toDouble()) - ln1p(typed.toDouble())
        fun window(key: (String) -> String): Double =
            window(tables.windows.countOf(key(contraction)), tables.windows.countOf(key(plain)))
        val before = if (l1 != null) window { "L $l1 $it" } else 0.0
        val across = if (l1 != null && r1 != null) window { "S $l1 $it $r1" } else 0.0
        val afterContracted = if (r1 != null) tables.windows.countOf("R $contraction $r1") else 0L
        val afterTyped = if (r1 != null) tables.windows.countOf("R $plain $r1") else 0L
        val after = if (r1 != null) window(afterContracted, afterTyped) else 0.0
        val windowsAtSpace = 0.0 + before
        val windowsWithNext = 0.0 + before + across + after
        val contracted = conversational(contraction, context, tables)
        val typed = conversational(plain, context, tables)
        return Leads(
            atSpace = windowsAtSpace + (contracted[0] - typed[0]),
            withNext = windowsWithNext + (contracted[1] - typed[1]),
            // A clause end is no word: the revision meets one only where the next word opens a quote.
            nextSeen = r1 != null && r1 != CLAUSE_END && (afterContracted > 0L || afterTyped > 0L),
        )
    }

    /**
     * ln P of [form] after the words before it, and with the next word after it too, by the conversational n-grams: a
     * clause mark before reads as their sentence start, one after as their sentence end, and a word they do not know as
     * their `<unk>`.
     */
    private fun conversational(form: String, context: Context, tables: Tables): DoubleArray {
        val model = tables.ngrams
        fun token(word: String?): Int = when (word) {
            null -> tables.unknown
            in STARTS -> tables.sentenceStart
            CLAUSE_END -> tables.sentenceEnd
            else -> model.idOf(word).let { if (it >= 0) it else tables.unknown }
        }
        fun logProb(word: String, h1: Int, h2: Int): Double {
            val id = model.idOf(word)
            if (id < 0) return model.lp10(tables.unknown, h1, h2) * LN10 - OOV_PENALTY
            return model.lp10(id, h1, h2) * LN10 - 0.0
        }
        val l1 = context.l1
        // The two words before, the nearer last; one where a clause starts or nothing can be counted.
        val h1 = if (l1 == null || l1 in STARTS) -1 else token(context.l2)
        val h2 = token(l1)
        var total = logProb(form, h1, h2)
        val atSpace = total
        val r1 = context.r1 ?: return doubleArrayOf(atSpace, atSpace)
        val next = when (r1) {
            CLAUSE_END -> "</s>"
            else -> r1
        }
        total += logProb(next, h2, model.idOf(form))
        return doubleArrayOf(atSpace, total)
    }

    /**
     * Whether [lead] is above [threshold] once rounded to four places, half to even, as the offline check rounded its
     * leads before it compared them: its limits are such rounded leads, or a floor set by the development cases, and
     * "above" is what they were tuned as.
     */
    fun exceeds(lead: Double, threshold: Double): Boolean =
        lead.isFinite() && BigDecimal(lead).setScale(4, RoundingMode.HALF_EVEN) > BigDecimal.valueOf(threshold)
}
