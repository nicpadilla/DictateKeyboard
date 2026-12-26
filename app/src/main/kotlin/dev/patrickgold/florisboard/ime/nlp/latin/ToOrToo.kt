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

/** "I want too go" needs an infinitive. "It is to hot" needs a word of degree. */
internal object ToOrToo {
    private val links = setOf(
        "it's", "that's", "i'm", "we're", "they're", "you're", "he's", "she's", "am", "be", "being",
        "seems", "seemed", "looks", "looked", "look", "getting", "felt", "feels", "not", "far", "sounds",
    )
    private val takesAmount = setOf(
        "have", "has", "had", "ate", "eat", "eats", "drink", "drinks", "drank", "buy", "bought", "spent",
        "spend", "spends", "worry", "worries", "want", "wants", "wanted", "need", "needs", "needed", "way",
    )
    private val intentions = setOf(
        "plan", "idea", "aim", "goal", "key", "task", "job", "point", "purpose", "intention", "decision", "way",
    )
    private val beforeAlso = setOf(
        "i", "you", "he", "she", "we", "they", "it", "us", "me", "myself", "them", "him", "her",
        "way", "so", "then", "seem", "sound", "time", "get", "got", "been", "and", "or", "but", "some", "another",
    )
    private val ambiguous = setOf(
        "it", "one", "no", "set", "certain", "direct", "perfect", "correct", "right", "now", "close", "still", "mean",
    )
    private val takesObject = setOf(
        "want", "wanted", "wants", "need", "needs", "needed", "ask", "asked", "told", "tell", "expect", "expects",
        "expected", "for", "allow", "allowed", "like", "invite", "invited", "help", "get", "got", "force", "forced",
    )
    private val objects = setOf("you", "us", "me", "them", "him", "her", "it")
    private val determiners = setOf("a", "an", "the", "his", "her", "my", "our", "their", "your")
    private val modifiers = setOf(
        "young", "old", "shy", "drunk", "sick", "noisy", "weak", "hungry", "soon", "often", "bad", "difficult",
        "strong", "sweet", "tight", "fat", "lazy", "nervous", "rude", "scary", "risky", "good", "high", "low",
    )
    private val adverbs = setOf("hard", "long", "fast", "soon", "often", "quickly", "slowly")
    private val acts = setOf(
        "speak", "speaks", "talk", "talks", "run", "runs", "running", "work", "working", "waited", "stayed",
        "typing", "type", "read", "reads", "reading", "talking", "writing",
    )

    fun choose(typed: String, before: String, next: String, last: String?, pairs: NgramCounts): String? {
        if (next.firstOrNull()?.isLowerCase() != true) return null
        if (last != null) {
            if (typed == "too" && next == "and" && last == "fro") return "to"
            if (typed == "too" && next != "close" || typed == "to" && last != "to" && last != "for") return null
        }
        val left = before.substringAfterLast('\n').trimEnd()
        val previous = left.substringAfterLast(' ').lowercase()
        val prior = left.substringBeforeLast(' ', "").substringAfterLast(' ').lowercase()
        return when {
            typed == "to" -> "too".takeIf { needsDegree(prior, previous, next, last, pairs) }
            last != null -> "to".takeIf { last in determiners && pairs.countOf("$previous to") >= 50 }
            else -> "to".takeIf { needsTo(prior, previous, next, pairs) }
        }
    }

    private fun linking(word: String) = word in links || word in PhraseContext.formsOfBe

    private fun needsDegree(prior: String, previous: String, next: String, last: String?, pairs: NgramCounts): Boolean {
        if (previous in PhraseContext.formsOfBe && prior in intentions) return false
        if (previous == "not" && prior.isNotEmpty() && !linking(prior)) return false
        if (next == "fast" && previous in PhraseContext.formsOfBe &&
            (prior == "he" || prior == "she" || prior == "we" || prior == "you")
        ) return false
        // "We're to close the shop" and "we're too close to the edge".
        if (last != null) return linking(previous) &&
            (next == "close" || adjectiveEnding(next) && pairs.countOf("to $next") == 0L)
        if (previous in takesAmount && (next == "many" || next == "much")) return true
        if (previous in acts && next in adverbs) return true
        val emphasis = previous == "already" || previous == "still" || previous == "bit" ||
            previous == "little" && prior == "a" || previous == "way" && (prior.isEmpty() || linking(prior))
        if (!linking(previous) && !emphasis || next == "close" || next == "clear" || next == "first") return false
        if ((next == "soon" || next == "many") && (previous == "seems" || previous == "seemed")) return false
        if (next in PhraseContext.degrees || next in modifiers) return true
        return pairs.countOf("too $next") + pairs.countOf("very $next") > pairs.countOf("to $next")
    }

    private fun adjectiveEnding(word: String): Boolean = word.endsWith("ed") || word.endsWith("ous") ||
        word.endsWith("able") || word.endsWith("ful") || word.endsWith("ive") || word.endsWith("less")

    /** Require both neighbours. A strong verb also works after an object, as in "I want you to go". */
    private fun needsTo(prior: String, previous: String, next: String, pairs: NgramCounts): Boolean {
        if (previous.isEmpty() || next in ambiguous || next in PhraseContext.degrees || next in modifiers ||
            next.endsWith("ly") || pairs.countOf("very $next") > 0
        ) return false
        val toNext = pairs.countOf("to $next")
        val tooNext = pairs.countOf("too $next")
        val infinitive = previous in objects && prior in takesObject || previous in links ||
            previous == "time" || previous == "way" || previous == "get" || previous == "got" || previous == "seem"
        if (infinitive && next !in determiners && toNext >= 500 && tooNext == 0L) return true
        if (linking(previous) || previous in beforeAlso || previous in determiners) return false
        // "To red" occurs in directions. It is weak evidence for changing "too red".
        if (toNext < 100 && pairs.countOf("the $next") + pairs.countOf("a $next") > 4 * toNext) return false
        // "To" is much more frequent overall. Even a lead on both sides can be misleading unless
        // the word after it strongly favours "to" and each pair occurs often enough to count.
        val leftMinimum = if (previous.endsWith("ly")) 500L else 12L
        return pairs.countOf("$previous to") >= maxOf(leftMinimum, 12 * pairs.countOf("$previous too")) &&
            toNext >= maxOf(30L, 40 * tooNext)
    }

    /** A third word can show that "slow" is a verb, or that "good" qualifies a noun. */
    fun restoreTo(middle: String, last: String): Boolean = when (middle) {
        "slow", "quiet" -> last == "down" || last in determiners
        "good", "bad", "little" -> last == "use" || last == "purpose"
        else -> false
    }
}
