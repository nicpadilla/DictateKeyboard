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

/** "Call me if you need help" and "some of you need help" depend on words on both sides. */
internal object IfOrOf {
    private val subjects = setOf("i", "we", "he", "she", "they")
    private val either = setOf("you", "it", "that", "this", "there")
    private val contracted = setOf(
        "i'm", "i'd", "i'll", "i've", "you're", "you've", "you'd", "you'll", "he's", "she's", "he'd", "she'd",
        "they're", "they'd", "we'd", "we're", "there's", "it's", "it'll", "they'll", "we'll",
    )
    private val singular = setOf(
        "is", "was", "has", "wasn't", "does", "doesn't", "comes", "goes", "knows", "says", "wants",
        "rains", "likes", "gets", "needs", "happens", "works", "makes", "helps", "means",
    )
    private val verbs = singular + setOf(
        "am", "could", "can", "want", "need", "get", "have", "had", "do", "did", "didn't", "don't",
        "like", "think", "feel", "know", "see", "go", "come", "buy", "find", "ask", "call", "try", "take", "ever",
        "decide", "work", "mean", "say", "would", "were", "will", "are", "aren't", "opened", "took", "went",
        "should", "may", "might", "let", "believe", "agree", "become", "give", "change", "look", "keep",
        "tell", "wait", "hadn't", "can't", "couldn't", "wouldn't", "still", "really", "just", "only",
    )
    private val beforeIf = setOf(
        "even", "only", "wondering", "wonder", "wondered", "see", "ask", "check", "unsure", "told", "mind",
        "surprised", "know", "happy", "great", "okay", "ok", "what", "especially", "important",
    )
    private val contact = setOf("call", "text", "tell", "send", "email", "contact", "ask", "let", "remind")
    private val objects = setOf("me", "us", "him", "them")
    private val people = objects + setOf("her", "you")
    private val amounts = setOf("some", "most", "all", "both", "each", "any", "none", "many", "two", "three")
    private val articles = setOf("the", "this", "my", "your", "our", "his", "her", "their", "a", "an")
    private val parts = setOf(
        "end", "rest", "middle", "start", "beginning", "top", "bottom", "side", "front", "back", "head",
        "name", "cause", "owner", "member", "price", "cost", "number", "amount", "result", "part", "type",
        "half", "point", "center", "centre", "edge", "status", "president", "sound", "value",
    )
    private val drinks = setOf("coffee", "tea", "water", "milk", "wine", "beer", "juice")
    private val be = setOf("is", "are", "was", "were")
    private val beforeOne = setOf("this", "it", "that", "there", "he", "she")
    private val time = setOf("now", "today", "tomorrow", "soon")

    // Only restore a typed "if" the keyboard just changed to "of". "Bring a cup if tea is available."
    fun restoreIf(before: List<String>, middle: String, next: String): Boolean =
        (next in be || next == "will") && before.size > 2 && when (before.last()) {
            "cup", "glass", "bottle" -> middle in drinks
            "piece" -> middle == "cake" || middle == "bread" || middle == "pie"
            else -> false
        }

    fun choose(
        typed: String, before: List<String>, next: String, last: String?, pairs: NgramCounts, triples: NgramCounts,
    ): String? {
        fun otherCapital(token: String): Boolean =
            token != "I" && token.any { it.isUpperCase() } &&
                !(token.startsWith("I'") && token.lowercase() in contracted && token.drop(1).none { it.isUpperCase() })
        if (otherCapital(next) || last != null && otherCapital(last)) return null
        val word = next.lowercase()
        val previous = before.lastOrNull()
        val earlier = before.getOrNull(before.lastIndex - 1)
        val start = before == WordChance.SENTENCE_START
        if (typed == "of") {
            val request = previous in people && earlier in contact
            val clause = start || previous in beforeIf || request
            val useIf = when {
                word in contracted -> clause
                last == null && (word == "possible" || word == "necessary") -> start || previous in time || request
                last !in verbs -> false
                // "All I ask of you is ..." and "the value of i is ..." can both be right.
                word == "you" && (last in singular || last == "am") -> false
                word in subjects -> clause || previous != null && previous !in amounts && (word != "i" ||
                    last == "were" || pairs.countOf("$previous if") > 5 * (1 + pairs.countOf("$previous of")))
                word !in either -> false
                previous == "what" && word == "it" -> last == "rains" || last == "happens" || last == "works"
                previous == "know" && word != "you" -> earlier in people || earlier == "don't" || earlier == "to"
                else -> clause
            }
            return "if".takeIf { useIf }
        }
        if (typed != "if") return null
        if (word == "course") {
            // Wait for the difference between "of course I ..." and "if course fees ...".
            return "of".takeIf { start && (last == "not" || last?.lowercase() in subjects ||
                last?.lowercase() in contracted || last in either || last == "the" || last == "so") }
        }
        if (previous == null || start) return null
        if (last != null) {
            val ofThe = when (last) {
                "most", "best", "worst", "few", "first", "last", "biggest" ->
                    previous == "one" && (earlier == null || earlier in be && before.first() in beforeOne)
                "way" -> previous == "out" && (earlier == "get" || earlier == "got" || earlier == "stay")
                "office" -> previous == "out" && (earlier in be || earlier == "i'm" || earlier == "he's")
                else -> false
            }
            return "of".takeIf { word == "the" && ofThe }
        }
        val useOf = when {
            previous in amounts && word in objects -> true
            // Require the start of a phrase. Leave "I'll pay the price if the quality is right" alone.
            previous in parts && word in articles && (before.size == 2 && earlier in articles ||
                earlier in be || earlier == "it's" || earlier == "he's" || earlier == "she's") -> true
            previous == "one" && earlier in be && (word in objects || word == "those" || word == "these") -> true
            previous == "none" && word in articles && (earlier in be || earlier == "it's" || earlier == null) -> true
            previous == "out" && earlier == "ran" && (word == "time" || word == "money" || word == "gas") -> true
            previous == "kind" && earlier == "a" && pairs.countOf("of $word") >= 20 &&
                pairs.countOf("if $word") == 0L -> true
            previous == "bit" && earlier == "a" && word == "advice" -> true
            previous == "care" && (earlier == "take" || earlier == "took") && word in objects -> true
            word == "you" || word == "her" -> false
            word in objects && pairs.countOf("$previous of") >= 100 && pairs.countOf("$previous if") == 0L -> true
            else -> pairs.countOf("$previous of") >= 80 && pairs.countOf("$previous if") == 0L &&
                pairs.countOf("of $word") >= 4 && pairs.countOf("if $word") == 0L &&
                triples.countOf("$previous of $word") > 0
        }
        return "of".takeIf { useOf }
    }
}
