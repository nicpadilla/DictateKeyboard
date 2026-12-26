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

/** Only switch in a set phrase. Both "in time" and "on time" work, as do "in my way" and "on my way". */
internal object InOrOn {
    private val activities = setOf(
        "going", "doing", "starting", "staying", "seeing", "buying", "selling", "working", "getting", "moving",
        "coming", "using", "paying", "leaving", "taking", "making", "trying", "learning", "helping", "having",
        "playing", "reading", "keeping", "spending", "giving", "looking", "bringing", "asking", "traveling",
        "travelling", "visiting", "meeting", "watching", "writing", "finding", "finishing", "joining", "running",
    )
    private val beforePurpose = setOf("did", "do", "does", "doing", "done", "was", "is")
    private val beforeEarth = setOf("what", "where", "who", "why", "how", "when")
    private val beforeOn = setOf("depend", "depends", "depending", "depended", "rely", "relies", "count", "counts")
    private val beforeIn = setOf("interested", "involved", "engaged", "succeeded", "succeed", "believe", "believes")
    private val beforeRow = setOf(
        "twice", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "times", "days", "nights", "weeks", "months", "years", "wins", "losses", "games", "matches",
    )
    // These words can introduce a topic ("a talk on ...") or a surface ("printed on ...").
    private val takesOn = setOf(
        "click", "clicked", "tap", "tapped", "press", "pressed", "print", "printed", "based", "drawn",
        "focus", "focuses", "focused", "focusing", "work", "working", "worked", "agreed", "agree", "decide",
        "speak", "spoke", "talk", "talked", "comment", "comments", "commented", "limits", "research",
        "report", "reported", "information", "book", "books", "chapter", "class", "classes", "course", "lesson",
        "study", "lecture", "article", "statement", "discussion", "advice", "tips", "debate", "decision",
    )
    private val beforeFront = setOf(
        "stand", "stands", "standing", "stood", "sit", "sits", "sat", "sitting", "stop", "stopped", "stopping",
        "met", "meet", "waiting", "wait", "waited", "park", "parked", "parking", "right", "directly", "just",
        "ran", "walked", "walk", "walking", "fell", "jumped", "drove", "down", "off", "up", "him", "me", "it",
        "her", "them", "us", "yourself", "himself", "herself", "myself", "people", "car", "cars",
    )
    private val orders = setOf("have", "has", "had", "placed", "put", "got")

    private val links = PhraseContext.formsOfBe + setOf(
        "am", "be", "been", "being", "i'm", "it's", "you're", "they're", "we're", "he's", "she's",
    )
    private val possessives = setOf("my", "his", "her", "your", "our", "their", "its")
    private val objects = setOf("me", "you", "us", "him", "them")
    private val subjects = setOf("i", "you", "he", "she", "we", "they", "it")

    // "I plan on writing" and "our plan in writing" use different senses of "plan".
    private fun plansAnActivity(earlier: String?, word: String?): Boolean = when (word) {
        "plan", "plans" -> earlier in subjects || earlier == "don't" || earlier == "didn't" || earlier == "still"
        "planning" -> earlier in subjects || earlier in links || earlier == "still" || earlier == "not"
        "planned", "insist", "insists", "insisted" -> true
        else -> false
    }

    fun choose(typed: String, before: List<String>, next: String, last: String?): String? {
        if (next.any { !it.isLowerCase() } || last?.any { !it.isLowerCase() } == true) return null
        val previous = before.lastOrNull()
        val earlier = before.getOrNull(before.lastIndex - 1)
        if (typed == "in") {
            val on = when (last) {
                null -> next in activities && plansAnActivity(earlier, previous) ||
                    previous in beforeEarth && next == "earth" ||
                    previous in beforeOn && next in objects ||
                    next == "purpose" && earlier in beforePurpose &&
                    (previous == "it" || previous == "that" || previous == "this")
                "of" -> next == "account"
                "verge", "brink" -> next == "the"
                "nerves" -> next in possessives &&
                    (previous == "get" || previous == "getting" || previous == "gets" || previous == "got")
                "diet" -> next == "a" && (previous == "went" || previous == "going" || previous == "go")
                else -> false
            }
            return "on".takeIf { on }
        }
        if (typed != "on" || previous in beforeOn || previous in takesOn ||
            previous in links && earlier in takesOn
        ) return null
        val useIn = when (last) {
            null -> previous in beforeIn && next in activities ||
                when (next) {
                    "mind" -> previous == "keep" || previous == "bear"
                    "touch" -> previous == "keep" || previous == "stay" || previous == "get" || previous == "got"
                    "love" -> previous == "fall" || previous == "fell" || previous == "fallen" || previous == "falling"
                    "advance" -> previous == "thanks"
                    else -> false
                }
            "of" -> when (next) {
                // Keep literal instructions like "Sign on front of card".
                "front" -> before == WordChance.SENTENCE_START || previous in beforeFront ||
                    previous in links && (earlier in subjects || earlier == "will")
                "spite", "need", "favor", "favour", "danger", "case", "lieu", "honor", "honour" -> true
                "charge", "search", "control" -> previous in links ||
                    before == WordChance.SENTENCE_START || previous == "put" || previous == "went" || previous == "go"
                "terms" -> before == WordChance.SENTENCE_START || previous == "think" || previous == "thinking"
                else -> false
            }
            // "We have it on order to replace the old one."
            "to" -> next == "addition" || next == "contrast" ||
                next == "order" && previous !in links && before.none { it in orders }
            "for" -> next == "return" || next == "exchange" && before == WordChance.SENTENCE_START
            "with" -> next == "love" || next == "accordance" ||
                next == "touch" && previous != "turn" && previous != "switch"
            "hurry" -> next == "a"
            "row" -> next == "a" && previous in beforeRow
            "meantime" -> next == "the"
            else -> false
        }
        return "in".takeIf { useIn }
    }
}
