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

/** "I told them to go", but "I was told then to go". */
internal object ThenOrThem {
    private val subject = setOf("i", "you", "he", "she", "we", "they", "it")
    private val commands = setOf("tell", "ask", "give", "let", "put", "take", "send")
    private val requests = setOf("can", "could", "may", "might", "will", "would", "should", "must")
    private val wordsAfterTell = subject + setOf(
        "what", "why", "where", "when", "how", "if", "whether", "about", "not", "to", "that",
    )
    private val give = setOf("give", "gave", "send", "sent", "show", "showed", "offer", "offered")
    private val afterGive = setOf("a", "an", "the", "some", "your", "my", "our", "their", "his", "another")
    private val afterLet = setOf(
        "know", "down", "go", "out", "sleep", "stay", "use", "work", "in", "see", "leave", "take", "do",
        "play", "eat", "have", "get", "decide",
    )
    private val afterPut = setOf("in", "on", "under", "into", "at", "over", "away", "back", "together", "aside")
    private val waysToGoOn = setOf(
        "be", "make", "find", "need", "go", "take", "have", "do", "get", "see", "use", "send", "call",
        "look", "say", "start", "choose", "know", "give", "remove", "run", "pay", "ask", "decide",
    )
    private val verbs = setOf(
        "am", "is", "are", "was", "were", "had", "has", "have", "did", "could", "should", "can", "will",
        "would", "got", "went", "came", "took", "left", "saw", "said", "asked", "started", "found", "met",
    )
    private val past = setOf(
        "went", "came", "walked", "sat", "got", "took", "left", "ran", "turned", "said", "asked", "looked",
        "started", "called", "made", "drove", "woke", "fell", "found", "handed", "gave", "opened", "ate",
        "moved", "bought", "stood", "smiled", "wrote",
    )
    private val instructions = waysToGoOn + setOf("read", "write", "edit", "check", "save", "open", "close", "try")
    private val objects = setOf("me", "us", "you", "him", "her")

    fun choose(typed: String, before: List<String>, next: String, last: String?, pairs: NgramCounts): String? {
        if ((next != "I" && next.any { it.isUpperCase() }) || last?.any { it.isUpperCase() } == true) return null
        val word = next.lowercase()
        val previous = before.lastOrNull() ?: return null
        val earlier = before.getOrNull(before.lastIndex - 1)
        if (typed == "them") {
            val useThen = when {
                previous in requests -> word in waysToGoOn
                // An action can end in "it" before the next instruction. Leave "me and them" alone.
                previous == "and" && earlier == "it" ->
                    word in subject && last in verbs || word in instructions && last == "it"
                previous == "and" && earlier in objects -> false
                previous == "and" && word in past -> pairs.countOf("then $word") > 5 * (1 + pairs.countOf("them $word"))
                word !in subject && word != "there" || last !in verbs -> false
                previous == "and" || previous == "since" || previous == "until" || previous == "back" -> true
                else -> before == WordChance.SENTENCE_START
            }
            return "then".takeIf { useThen }
        }
        if (typed != "then" || last != null) return null
        val active = earlier in subject || previous in commands &&
            (earlier == null || earlier == "please" || earlier in requests || earlier == "to" || earlier == "don't")
        if (!active) return null
        val useThem = when (previous) {
            "tell", "told" -> word in wordsAfterTell
            "asked", "wanted", "want" -> word == "to"
            "ask" -> word == "to" || word == "if" || word == "whether"
            "let", "letting" -> word in afterLet
            "put" -> word in afterPut
            "left", "leave" -> word == "alone"
            "saw", "see" -> word == "together"
            "take", "took", "send", "sent" -> word == "home" || word == "back" || previous in give && word in afterGive
            else -> previous in give && word in afterGive
        }
        return "them".takeIf { useThem }
    }
}
