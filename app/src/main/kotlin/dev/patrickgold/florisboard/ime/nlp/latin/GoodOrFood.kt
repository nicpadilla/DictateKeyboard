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

/** Use the whole phrase to distinguish "have a good weekend" from "have a food allergy". */
internal object GoodOrFood {
    private val needs = setOf(
        "need", "bring", "some", "enough", "more", "any", "for", "have", "of", "had", "buy", "bought",
        "provide", "provides", "got", "give", "get", "no", "find", "free",
    )
    private val basics = setOf("water", "shelter", "clothing", "drink", "drinks")
    private val times = setOf("weekend", "day", "time", "evening", "night", "morning", "year")
    private val people = setOf("i", "you", "we", "they", "she", "he")
    private val be = setOf("is", "was", "are", "were", "am", "been")
    private val human = setOf("i'm", "he's", "she's", "they're", "you're", "we're")
    private val degree = setOf("very", "pretty", "so", "really", "quite", "too")
    private val talking = setOf("talking", "seeing", "meeting", "hearing", "working", "playing")

    fun choose(typed: String, before: List<String>, next: String, last: String?, pairs: NgramCounts): String? {
        if (next.any { it.isUpperCase() } || last?.any { it.isUpperCase() } == true) return null
        val previous = before.lastOrNull() ?: return null
        val earlier = before.getOrNull(before.lastIndex - 1)
        if (typed == "good") {
            val useFood = when (next) {
                "poisoning" -> previous in needs || previous == "from" || previous == "with" || previous == "bad"
                "and" -> previous in needs && last in basics
                "restaurant", "restaurants", "chain" -> previous == "fast"
                else -> false
            }
            return "food".takeIf { useFood }
        }
        if (typed != "food") return null
        val useGood = when {
            previous == "a" && next in times -> earlier == "have" || earlier == "had" || earlier == "having"
            previous == "a" && next == "job" -> earlier == "did" || earlier == "doing" || earlier == "done"
            previous == "a" && (next == "friend" || next == "reason") -> pairs.countOf("food $next") == 0L
            next == "care" && last == "of" -> previous == "take" || previous == "took" || previous == "taking"
            previous == "as" && next == "as" -> earlier in be || earlier == "just" || earlier == "almost"
            next in talking && (last == "you" || last == "to" || last == "with" || last == "from") ->
                previous in be || previous == "it's" || previous in degree
            next == "at" || next == "with" || next == "enough" ->
                previous in be && earlier in people || previous in human || previous in degree
            previous == "feel" || previous == "feels" || previous == "felt" -> next == "about" || next == "to"
            previous == "looks" || previous == "looked" -> next == "in" || next == "on"
            previous == "too" && next == "to" -> last == "be"
            else -> false
        }
        return "good".takeIf { useGood }
    }
}
