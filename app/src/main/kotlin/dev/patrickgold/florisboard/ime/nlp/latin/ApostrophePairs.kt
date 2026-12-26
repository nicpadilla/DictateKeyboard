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

import java.text.Normalizer
import kotlin.math.ln1p

/**
 * Missing apostrophes that leave a real word (keyboards project, apostrophe pairs): `were` in "Hello, were going to the
 * store", where `we're` was meant. The word is right as a word, so neither the corrector nor the slips that spell
 * another word ([ListedSlips]) look at it, and the word list cannot settle it: `were` is far commoner than `we're`. Each
 * pair matches a plain word to its contraction ([PAIRS]).
 *
 * Settled as checkers with few false alarms settle confusable words (Word 2007, LanguageTool): from counts of the words
 * around the word, with a threshold per pair. The counts are how often each form stands with the word before it, the
 * words before and after it, and the word after it, in Leipzig's news and web text. A sentence start, a clause start
 * after a mark and a start after a greeting each stand in for the word before, so "Hello, were going" reads
 * `<g> were going`: a missing subject at a clause start is the strongest sign of `we're`. A form scores ln(count + 1)
 * summed over the windows the words around it allow (Bergsma et al. 2009), and the contraction's lead is its score less
 * the plain word's ([leads]).
 *  - **At Space**, from the word before alone, the lead settles the three pairs whose plain word hardly anybody means
 *    ([changesAtSpace]); for the others it only ranks the strip ([STRIP_LIMIT]).
 *  - **Once the next word is typed**, as the word before is revised, it settles the ten pairs in the table,
 *    each by its own two limits ([Limits]). The two forms of `she` use the verb after them instead.
 *
 * Pure functions over the table, so that the replay and the tests run exactly what the keyboard runs.
 */
internal object ApostrophePairs {
    /** Each plain word and its contraction, as the word list writes it. */
    val PAIRS: Map<String, String> = mapOf(
        "shed" to "she'd", "shell" to "she'll",
        "were" to "we're", "its" to "it's", "your" to "you're", "well" to "we'll", "lets" to "let's",
        "cant" to "can't", "wont" to "won't", "ill" to "i'll", "hell" to "he'll", "wed" to "we'd",
    )

    /**
     * What a pair's contraction must lead by, once the next word is typed, to be put in the plain word's place: [seen]
     * where the next word was counted beside either form ([Leads.nextSeen]), [unseen] where it was not, or is a number
     * or a symbol, and the word before speaks almost alone.
     */
    data class Limits(val seen: Double, val unseen: Double)

    /**
     * Each plain word's limits. Set on 7,300 places where people wrote one of the twenty forms, in posts and messages
     * and in Tatoeba's sentences a hundred thousand more, with the apostrophes the writers had left out themselves put
     * back by hand first. Of the posts' 4,834 contractions, typed without their apostrophe, 90 in 100 come back, and of
     * 2,482 plain words 14 are changed, each half judged with the limits the other half gave.
     *
     *  - `your` is left as typed before a number, a symbol and a word never counted there: "your 2 orders" is commoner
     *    than "you're 2 minutes away".
     *  - `cant` and `wont` are words almost nobody means, and the word before tells where one is meant: "are wont to"
     *    leads by -2.1, "is wont to" by -1.8.
     */
    private val LIMITS: Map<String, Limits> = mapOf(
        "were" to Limits(seen = 1.2, unseen = 2.2),
        "its" to Limits(seen = 1.2, unseen = 2.7),
        "your" to Limits(seen = 0.3, unseen = Double.POSITIVE_INFINITY),
        "well" to Limits(seen = 2.8, unseen = 1.2),
        "lets" to Limits(seen = 0.2, unseen = 2.9),
        "cant" to Limits(seen = -1.0, unseen = -1.0),
        "wont" to Limits(seen = -1.0, unseen = -1.0),
        "ill" to Limits(seen = 1.0, unseen = 1.0),
        "hell" to Limits(seen = 1.6, unseen = 1.7),
        "wed" to Limits(seen = 0.6, unseen = 3.2),
    )

    /** What the contraction must lead by at Space for [changesAtSpace]: `cant` and `wont`'s limit with a next word. */
    private const val SPACE_LIMIT = -1.0

    /** What the contraction must lead by at Space to stand first in the strip, ahead of the word typed. */
    private const val STRIP_LIMIT = 1.0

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
     * The words around a plain word as the table counts them: [l1] the one before it, [r1] the one after, each a word
     * in lower case, a clause mark in its place ([SENTENCE_START], [CLAUSE_START], [AFTER_GREETING] before,
     * [CLAUSE_END] after), or null where nothing can be counted (a number, a symbol, nothing typed yet). [l2] is what
     * stands before [l1] in the same way, where that is a word, and [r2] the word behind [r1] as it is written, once it
     * is there. No window asks for either: they tell a question ([opensQuestion], [mayBeQuestion]).
     *
     * [eligible]: whether the word was typed as the keyboard treats a typed word, so that the pairs may weigh it at
     * all — in lower case, or capitalised where a sentence starts, as the keyboard's own capital. A word in capitals
     * and a capital in mid-sentence (a name, "Wed" for Wednesday) are left alone.
     */
    class Context(
        val l1: String?,
        val r1: String?,
        val eligible: Boolean,
        val l2: String? = null,
        val r2: String? = null,
        val followsHave: Boolean = false,
    )

    /** A word of the text with what surrounds it, as [tokens] reads it. */
    class Token(val start: Int, val core: String, val word: String?, val opens: Boolean) {
        var endsClause = false
        var endsSentence = false
    }

    /**
     * The words around [word], typed after [before] and followed by [after] (the spaces and the next word, or nothing
     * at Space), or null where [word] does not stand as a word of its own there. Read as `generate_apostrophes.py`
     * reads a sentence, so that the windows asked for are the ones the table counted, with two additions it never met
     * in its one-line sentences: a line break ends a sentence, as Android capitalises after one; and a title's full
     * stop (`Mr.`, `Dr.`) leaves a capital after it a name (phase 4a's rule 6).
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
        val start = clauseStart(toks, k)
        val l2 = if (start == null) clauseStart(toks, k - 1) ?: toks.getOrNull(k - 2)?.word else null
        val r1 = if (clauseEnd(toks, k)) CLAUSE_END else toks[k + 1].word
        val r2 = if (r1 == CLAUSE_END || clauseEnd(toks, k + 1)) null else toks[k + 2].core
        // "Has the garden shed been moved?" keeps its subject even when a description
        // separates "has" and "shed". Look only in the same clause.
        val followsHave = token.word == "shed" && r1 == "been" && (k - 1 downTo maxOf(0, k - 6))
            .takeWhile { !clauseEnd(toks, it) && toks[it].word !in CLAUSE_LINKS }
            .any { toks[it].word in HAVE_FORMS }
        return Context(start ?: prev?.word, r1, isEligible(token, sentenceStart), l2, r2, followsHave)
    }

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
     * The words of [text] (already [normalise]d) with what surrounds them, as `tokens` in `generate_apostrophes.py`
     * reads them: a run of characters between spaces, split at a dash, which ends the clause before it and opens the
     * one after; opening quotes and brackets taken off the front, marks, closing quotes and brackets off the end. A
     * run of marks alone is a boundary. And, beyond the script, a line break ends a sentence.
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
            // Split at the dashes the script splits at: an em, en or horizontal dash, or two hyphens or more.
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
     * Whether [s] is a word as the script's `WORD` reads one: letters, or runs of letters joined by single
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
     * Whether the words around leave no doubt that [plain] is itself, which the counts, too few of it, do not show: the
     * day and the wedding ("wed or thu", "wed in june"), as `we'd` needs a verb; and questions, where "we're" cannot
     * stand: "were your parents there", "what were u doing", "since when were they", and "where were all the others",
     * also behind a mark. "Well look at that" speaks to somebody, where "we'll look at it" is the rarer beginning.
     */
    private fun isPlainBefore(plain: String, context: Context): Boolean = when (plain) {
        "its" -> context.r1 == "time" && (context.l1 == "before" || context.l1 == "overstays") ||
            context.r1 == "worth" && context.l1 in BEFORE_WORTH ||
            context.r1 == "due" && context.l2 == "give"
        "your" -> context.r1?.endsWith("ing") == true &&
            (context.l1 in BEFORE_GERUND || context.l1 == "like" && context.l2 in BEFORE_LIKE)
        "wed" -> context.r1 in NO_VERBS
        "ill" -> context.r1 in AFTER_ILL
        "were" -> if (context.r1 == "u") true else when (context.l1) {
            in STARTS -> context.r1 == "your"
            "when" -> context.l2 == "since"
            in ASKING -> context.r1 == "all" && (context.l2 in STARTS || opensQuestion(context))
            else -> false
        }
        "well" -> context.l1 in STARTS && context.r1 == "look"
        else -> false
    }

    // Some common noun phrases and descriptions of illness are too rare in the table.
    private val AFTER_ILL = setOf(
        "luck", "health", "will", "intent", "intention", "intentions", "effect", "effects", "feeling", "feelings",
        "wind", "treatment", "advice", "company", "temper", "manners", "humor", "humour", "people", "patients",
        "children", "child", "parent", "parents", "mother", "father", "sister", "brother", "today", "yesterday",
        "advised", "prepared", "conceived", "informed", "gotten", "gained", "equipped", "timed", "fitted", "mannered",
        "from", "at", "in", "with", "of", "to", "for", "since", "that", "and", "or", "when", "but", "during",
    )

    private val NO_VERBS = setOf("in", "at", "on", "and", "or", "the", "this", "next", "last", "morning", "night")

    /**
     * The words a question begins with. The counts know how often `were` follows them, and not that it does so where
     * they open a question ("why were so many people there"), while inside a sentence "we're" follows ("that's why
     * we're so late"): in comments, chats, films and Tatoeba's sentences the one held `were` 971 times in 1,103, the
     * other 36 times in 1,179.
     */
    private val ASKING = setOf("where", "why", "when", "how", "what")

    /** What may stand in front of a question. */
    private val BEFORE_QUESTION = setOf("and", "but", "so", "then", "since", "or", "because", "cause", "cuz", "cos")

    private fun opensQuestion(context: Context): Boolean =
        context.l2 == SENTENCE_START || context.l2 == AFTER_GREETING || context.l2 in BEFORE_QUESTION

    /**
     * The limits of `were` behind one of [ASKING] that opens a question. What is left above it are clauses that begin
     * so, "when we're done" and "what we're doing".
     */
    private val OPENING_A_QUESTION = Limits(seen = 2.2, unseen = Double.POSITIVE_INFINITY)

    /** And behind one inside a sentence: "I know why were here". */
    private val ASKED_INSIDE = Limits(seen = -0.5, unseen = 0.5)

    private fun limitsOf(plain: String, context: Context): Limits = when {
        plain != "were" || context.l1 !in ASKING || context.l2 == null || context.l2 == CLAUSE_START ->
            LIMITS.getValue(plain)
        opensQuestion(context) -> OPENING_A_QUESTION
        else -> ASKED_INSIDE
    }

    private val BEFORE_WORTH = setOf(
        "prove", "proved", "proves", "proving", "show", "shows", "showed", "estimate", "estimated", "underestimated",
        "overestimated", "demonstrate", "demonstrates", "demonstrated", "measure", "measured",
    )
    private val BEFORE_GERUND = setOf(
        "of", "on", "with", "without", "by", "about", "appreciate", "mind", "love", "hate", "prevented", "enjoyed",
        "hated", "opposed", "endure", "appreciated", "enjoy", "enjoys", "dislike", "resent", "resented",
    )
    private val BEFORE_LIKE = setOf("i", "we", "they", "don't", "didn't", "doesn't")
    private val WEATHER = setOf("rainy", "cloudy", "sunny", "snowy", "foggy", "windy", "chilly", "warm", "cold", "hot")
    private val AFTER_VERY = setOf(
        "welcome", "kind", "good", "nice", "smart", "busy", "sweet", "funny", "lucky", "beautiful", "pretty",
        "late", "tired", "happy", "generous", "helpful", "wrong", "strong", "right", "clever",
    )

    private val AFTER_ACTION = setOf(
        "to", "a", "the", "my", "your", "their", "an", "her", "it", "you", "us", "me", "him", "them", "this", "that",
    )
    private val AFTER_VERY_PLAIN = setOf("first", "last", "own", "best", "worst", "next", "same", "small", "young")
    private val INTENSIFIERS = setOf("very", "really", "quite", "too", "so", "pretty", "incredibly")
    private val BEFORE_VERB = setOf(
        "because", "know", "said", "think", "thought", "when", "if", "while", "that", "believe", "sure", "what",
        "hear", "heard", "say", "unless", "hope", "see", "since", "guess", "though", "maybe", "where",
    )

    /** Whether [next] leaves open what [plain] is, at the start of a clause, until the word behind it is there. */
    fun isLeftOpen(plain: String, next: String): Boolean = when (plain) {
        "its" -> next in WEATHER || next in HOURS
        "your" -> next in INTENSIFIERS || next in PREDICATES || next == "only" || next == "better" ||
            next == "free" || next.length > 4 && (next.endsWith("ing") || next.endsWith("ed"))
        "were" -> next == "all" || next == "both"
        "well" -> next == "do" || next == "have" || next == "let" || next == "give" || next == "tell"
        "shed" -> next == "better" || next == "even"
        "shell" -> next == "help" || next == "return"
        else -> false
    }

    // Wait for "well do you" / "we'll do it", "shed better light" / "she'd better go",
    // and "shell help page" / "she'll help you".
    private fun withThirdWord(plain: String, context: Context, windows: NgramCounts? = null): Boolean? {
        val middle = context.r1 ?: return null
        if (plain == "your" || plain == "its") {
            if (!startsClause(context) && context.l1 !in BEFORE_VERB) return null
            val last = context.r2?.lowercase() ?: return null
            return when {
                plain == "its" && middle in WEATHER -> last == "today" || last == "outside" || last == "again"
                plain == "its" && middle in HOURS -> last == "o'clock" || last == "thirty" || last == "fifteen"
                middle in INTENSIFIERS -> last in AFTER_VERY || last !in AFTER_VERY_PLAIN && windows != null &&
                    windows.countOf("R you're $last") > 2 * windows.countOf("R your $last")
                middle.endsWith("ing") && middle != "thing" -> last in AFTER_ACTION
                middle.endsWith("ed") -> last == "to" || last == "in" || last == "about" || last == "with"
                middle == "good" -> last == "at" || last == "enough" || last == "to" || last == "for"
                middle == "only" -> last == "human"
                middle == "better" -> last == "than"
                middle == "free" -> last == "to"
                middle in PREDICATES -> last == "to" || last == "for" || last == "about" || last == "enough"
                else -> null
            }
        }
        if (plain == "were" || !startsClause(context) || !isLeftOpen(plain, middle)) return null
        val last = context.r2?.lowercase() ?: return null
        return when (middle) {
            "do" -> when {
                last in AFTER_WE_DO -> true
                last in SUBJECTS || last == "your" -> false
                else -> null
            }
            "have" -> last !in SUBJECTS
            "let", "tell", "give" -> last != "me" && last != "us"
            "better" -> last != "light" && last != "more"
            "even" -> last != "more" && last != "less"
            "help" -> last != "page" && last != "text" && last != "command" && last != "file"
            "return" -> last != "code" && last != "value" && last != "status"
            else -> null
        }
    }

    /**
     * A third word can refute a previous revision ("we'll have you" as "well have you").
     * RevisionTracker only restores a word if it actually changed the user's original spelling.
     */
    fun plainAgain(contraction: String, before: String, middle: String, last: String): String? {
        val plain = when (contraction) {
            "we'll" -> "well"
            "she'd" -> "shed"
            "she'll" -> "shell"
            else -> return null
        }
        if (!isLeftOpen(plain, middle)) return null
        val context = contextOf(before, plain, " $middle $last") ?: return null
        return plain.takeIf { withThirdWord(it, context) == false }
    }

    /**
     * Whether "were all" or "were both" at the start of a clause is a question, or may still become one: "were all the
     * kids there", "were both of them late", "were both Tom and Mary there", but "we're all going" and "we're both
     * tired". Many more messages begin with "we're all" than with "were all", so it cannot stay for good either.
     */
    private fun mayBeQuestion(plain: String, context: Context): Boolean {
        if (plain != "were" || !startsClause(context) || context.r1 == null || !isLeftOpen(plain, context.r1)) return false
        val second = context.r2 ?: return true
        val word = second.lowercase()
        return word in BEFORE_THEM || word in COUNTS || word.all { it.isDigit() } ||
            context.r1 == "both" && (second.first().isUpperCase() || word.endsWith('s') && word !in PREDICATES)
    }

    fun startsClause(context: Context) = context.l1 in STARTS ||
        context.l2 == SENTENCE_START && context.l1 in CONNECTORS

    private val CONNECTORS = setOf("and", "but", "so")
    private val COUNTS = setOf(
        "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
    )
    private val HOURS = COUNTS + "one"

    fun isWeather(word: String) = word in WEATHER || word == "raining" || word == "snowing" ||
        word == "stormy" || word == "freezing" || word == "wet" || word == "dry" || word == "icy"

    fun isPredicate(word: String): Boolean = word in PREDICATES

    private val PREDICATES = setOf(
        "going", "coming", "here", "there", "ready", "fine", "tired", "busy", "late", "happy", "sorry",
        "safe", "home", "done", "good", "ok", "okay", "serious", "nervous", "anxious", "curious",
    )

    private val BEFORE_THEM = setOf(
        "the", "of", "these", "those", "this", "that", "my", "your", "his", "her", "its", "our", "their", "you", "they",
        "it",
    )

    private val SHED_KINDS = setOf("garden", "storage", "bike", "tool", "potting", "old", "wooden")
    private val CLAUSE_LINKS = setOf("if", "when", "while", "because", "since", "unless", "and", "but", "or", "then")
    private val HAVE_FORMS = setOf("has", "had", "have", "hasn't", "hadn't", "haven't")
    private val REPORTED = setOf("told", "tell", "tells", "assured", "promised", "asked", "informed")
    private val AFTER_WE_DO = setOf(
        "it", "that", "this", "our", "better", "more", "less", "something", "anything", "everything", "fine", "what",
    )

    private val FUTURE_VERBS = setOf(
        "be", "become", "never", "probably", "soon", "definitely", "meet", "miss", "arrive", "need", "find",
        "eat", "agree", "forgive", "bring", "leave", "understand", "deal", "succeed", "send", "call", "talk",
    )
    private val BEFORE_SHE = setOf(
        "says", "knows", "thinks", "hopes", "asks", "figured", "whether", "me", "us", "him", "assuming",
        "why", "how", "before", "after", "wonder", "like", "admitted", "convinced", "decided", "wrote", "explained",
        "realized", "realised", "guessed", "worried",
    )
    private val SUBJECTS = setOf("i", "you", "he", "she", "we", "they", "it", "there", "this", "that", "who")
    private val SHELL_TERMS = setOf(
        "check", "script", "command", "open", "run", "test", "read", "write", "sort", "set", "type", "game", "support",
    )

    // The table has no counts for "she'll" or "she'd". Check for a place where a subject can stand
    // and a word seen after the same auxiliary. Keep "shed light", "shed tears" and "shell script".
    private fun sheBefore(
        plain: String, context: Context, windows: NgramCounts, pairs: NgramCounts?,
    ): Boolean {
        val next = context.r1 ?: return false
        val last = context.l1
        if (plain == "shed") {
            if (last == "that" && context.l2 in HAVE_FORMS) return false
            if (last == "only" && context.l2 == "if" && next == "have") return true
            if (next == "been") return !context.followsHave && last != "this" && last !in SHED_KINDS
        }
        if (last !in STARTS && last !in BEFORE_SHE && !MixUps.mayPrecedePronoun(last) && context.l2 !in REPORTED) {
            return false
        }
        if (next == "all" || next in SUBJECTS || next in LatinLanguageProvider.ARTICLES_AND_POSSESSIVES) return false
        if (plain == "shed") {
            if (next == "light" || next == "blood" || next == "tears") return false
            if (windows.countOf("R we'd $next") >= 2L) return true
            if (pairs == null) return false
            if (next.endsWith("ed") && pairs.countOf("had $next") > 0) return true
        } else {
            if (next == "out" || (last in STARTS && next in SHELL_TERMS)) return false
            if (windows.countOf("R he'll $next") >= 2L ||
                windows.countOf("R i'll $next") + windows.countOf("R we'll $next") >= 8L
            ) return true
        }
        if (pairs == null) return false
        val verbs = pairs.countOf("will $next") + pairs.countOf("would $next")
        return verbs >= 3 && verbs > pairs.countOf("the $next")
    }

    // ── The scores ───────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * How far the contraction leads the plain word, in nats: [atSpace] from the word before, [withNext] with the next
     * word too. [nextSeen]: whether the next word was counted beside either form (a window of the word after), so that
     * it speaks in [withNext]; otherwise the word before speaks almost alone, and [Limits.unseen] applies.
     */
    class Leads(val atSpace: Double, val withNext: Double, val nextSeen: Boolean)

    /** The contraction of [plain]'s lead over it in [context], by the counts of [windows]. */
    fun leads(plain: String, context: Context, windows: NgramCounts): Leads {
        val contraction = PAIRS.getValue(plain)
        val l1 = context.l1
        val r1 = context.r1
        fun lead(contracted: Long, typed: Long): Double = ln1p(contracted.toDouble()) - ln1p(typed.toDouble())
        fun lead(key: (String) -> String): Double = lead(windows.countOf(key(contraction)), windows.countOf(key(plain)))
        val before = if (l1 != null) lead { "L $l1 $it" } else 0.0
        if (r1 == null) return Leads(before, before, nextSeen = false)
        val across = if (l1 != null) lead { "S $l1 $it $r1" } else 0.0
        val contracted = windows.countOf("R $contraction $r1")
        val typed = windows.countOf("R $plain $r1")
        return Leads(
            atSpace = before,
            withNext = before + across + lead(contracted, typed),
            // A clause end is no word: the revision meets one only where the next word opens a quote.
            nextSeen = r1 != CLAUSE_END && (contracted > 0L || typed > 0L),
        )
    }

    // ── What follows from them ───────────────────────────────────────────────────────────────────────────────────

    /** Whether the contraction of [plain] takes its place now that the next word is typed, by its pair's [Limits]. */
    fun changesWithNext(
        plain: String, context: Context, windows: NgramCounts, pairs: NgramCounts? = null,
    ): Boolean {
        if (isGuarded(PAIRS.getValue(plain), context.l1) || isPlainBefore(plain, context)) return false
        withThirdWord(plain, context, windows)?.let { return it }
        if (plain == "shell" || plain == "shed") return sheBefore(plain, context, windows, pairs)
        if (mayBeQuestion(plain, context)) return false
        // A greeting or an opening "and" leaves no subject for "were". Wait for the predicate first.
        if (plain == "were" && (context.r1 == "both" || context.r1 == "all") &&
            startsClause(context) && context.r2 in PREDICATES
        ) return true
        val limits = limitsOf(plain, context)
        val leads = leads(plain, context, windows)
        // A plural can follow the adjective ("ill patients"). Leave familiar continuations
        // like "I'll always" to the counts, and verbs such as "guess" and "focus" alone.
        val next = context.r1
        if (plain == "ill" && !leads.nextSeen && next != null && next.length >= 4 &&
            next.endsWith('s') && !next.endsWith("ss") && !next.endsWith("us")
        ) return false
        if (leads.withNext > if (leads.nextSeen) limits.seen else limits.unseen) return true
        return (plain == "well" || plain == "hell") && startsClause(context) && next in FUTURE_VERBS
    }

    /**
     * Whether Space already writes the contraction of [plain], from the word before it. Nobody writes `cant` or `wont`
     * in earnest, and at the end of a message no next word comes to tell. `lets` only where a sentence starts:
     * elsewhere somebody may let somebody do something ("my dad lets me", "but lets you choose"). The other seven are
     * common words, `ill` among them ("I was so ill", "old and ill"). As contractions they need a word after them, so
     * little is lost by waiting for it.
     */
    fun changesAtSpace(plain: String, context: Context, windows: NgramCounts): Boolean {
        val asked = when (plain) {
            "cant", "wont" -> true
            "lets" -> context.l1 == SENTENCE_START || context.l1 == AFTER_GREETING
            else -> false
        }
        return asked && leadsAtSpace(plain, context, windows, SPACE_LIMIT)
    }

    /** Whether the strip shows the contraction of [plain] ahead of it, at Space or while the word is typed. */
    fun leadsStrip(plain: String, context: Context, windows: NgramCounts): Boolean =
        leadsAtSpace(plain, context, windows, STRIP_LIMIT)

    private fun leadsAtSpace(plain: String, context: Context, windows: NgramCounts, limit: Double): Boolean =
        !isGuarded(PAIRS.getValue(plain), context.l1) && leads(plain, context, windows).atSpace > limit
}
