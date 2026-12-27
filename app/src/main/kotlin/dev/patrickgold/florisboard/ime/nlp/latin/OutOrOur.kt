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

/** Wait for both sides of "find out what" and "find our way". */
internal object OutOrOur {
    private val ask = setOf("what", "how", "why", "when", "where", "who", "which", "whether", "if")
    private val learn = setOf(
        "find", "finds", "finding", "found", "figure", "figures", "figuring", "figured", "work", "worked", "working",
    )
    private val afterOut = setOf(
        "with", "at", "on", "into", "about", "from", "for", "by", "to", "the", "a", "an", "my", "your", "their",
        "his", "her", "its", "this", "that", "those", "these", "there", "here", "it",
    )
    private val beforeOur = setOf(
        "without", "about", "at", "for", "by", "of", "into", "in", "within", "despite", "under", "during",
        "join", "have", "had", "need", "visit", "follow", "enjoy", "protect", "love", "support",
    )
    private val keepOut = setOf(
        "front", "back", "here", "there", "last", "next", "early", "today", "late", "now", "soon", "too", "all",
        "every", "of", "in", "on", "at", "about", "before", "after", "for", "from", "to", "and", "this", "one",
        "more", "most", "only", "right", "well", "tonight", "tomorrow", "yesterday",
    )
    private val comesFirst = setOf("visit", "time", "year", "day", "trip", "meeting", "date", "choice", "game")
    private val afterAnd = setOf("play", "meet", "see", "get", "enjoy", "have", "join", "eat", "help")
    private val verbs = setOf("is", "are", "was", "were", "have", "has", "had", "will", "can", "does", "do", "did")
    private val best = setOf("player", "friend", "chance", "option", "hope", "choice", "bet", "team", "work", "year")

    fun choose(typed: String, before: List<String>, next: String, last: String?, pairs: NgramCounts): String? {
        if (next.any { it.isUpperCase() } || last?.any { it.isUpperCase() } == true) return null
        val previous = before.lastOrNull() ?: return null
        if (typed == "our") {
            if (last != null) {
                return "out".takeIf { next == "and" && last in afterAnd &&
                    (previous == "come" || previous == "go" || previous == "went") }
            }
            val out = when {
                next == "of" -> true
                next in ask -> previous in learn
                next == "the" && (previous == "fill" || previous == "check" || previous == "take" || previous == "took") -> true
                next == "for" && (previous == "watch" || previous == "look") -> true
                next in afterOut -> pairs.countOf("$previous out") >= 8 * (1 + pairs.countOf("$previous our"))
                else -> false
            }
            return "out".takeIf { out }
        }
        if (typed != "out" || next in keepOut) return null
        if (last != null) {
            val our = when {
                before == WordChance.SENTENCE_START && last in verbs ->
                    pairs.countOf("our $next") > 8 * pairs.countOf("out $next") ||
                        (last == "are" || last == "have") && next.endsWith('s') && pairs.countOf("out $next") == 0L &&
                            pairs.countOf("the $next") >= 60
                next == "first" && last in comesFirst -> previous in PhraseContext.formsOfBe
                next == "best" && last in best -> previous in PhraseContext.formsOfBe
                else -> false
            }
            return "our".takeIf { our }
        }
        if (before == WordChance.SENTENCE_START || previous == "with" || next == "first") return null
        val our = when {
            previous == "without" && (next == "consent" || next == "permission") -> true
            previous in beforeOur -> pairs.countOf("our $next") >= 3 &&
                pairs.countOf("our $next") >= 8 * pairs.countOf("out $next")
            else -> pairs.countOf("$previous our") > 15 * (1 + pairs.countOf("$previous out")) &&
                pairs.countOf("our $next") >= 4 && pairs.countOf("out $next") == 0L
        }
        return "our".takeIf { our }
    }
}
