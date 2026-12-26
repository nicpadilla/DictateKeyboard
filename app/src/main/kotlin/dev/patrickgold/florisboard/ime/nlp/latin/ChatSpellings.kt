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
 * Spellings of chat, written that way on purpose (`ur` for "your", `thx`, `idk`), listed or not: never read as a slip
 * of the word one key away (`ur` → `our`), nor as two words typed as one (`tryna`, `shoulda`), nor given a capital.
 *
 * Short and obvious on purpose, and each held against how often phone typists hit it by mistake: `yo`, `tat`, `dun`,
 * `wit`, `ne`, `tot`, `fro` and `hoe` are slips of `you`, `that`, `done`, `with`, `me`, `to`, `for` and `how` more
 * often than they are meant, or nearly so. They are left to the words around them. The unlisted spellings people use, a
 * table's worth, are in [LeftAsTyped].
 */
internal object ChatSpellings {

    /** Whether [folded] is a spelling of chat. */
    operator fun contains(folded: String): Boolean = folded in SPELLINGS

    /**
     * Whether [folded], a key away from one of the commonest words and mostly a slip of it, is meant after [before]:
     * the `js` of programmers behind what is written with it or beside it ("a node js server", "html css js"), the day
     * behind another one or what is said of days ("wed or thu", "see you thu"), or "to and fro" even while
     * the keyboard is deciding whether to change an extra o in "too". Also keeps plurals in fixed
     * phrases, such as "sweet nothings" or "no ifs, ands or buts".
     */
    fun isMeantAfter(before: CharSequence, folded: String): Boolean {
        if (folded !in CONTEXTUAL) return false
        val recent = before.takeLast(WORDS_BEFORE)
        // A new clause can start a question. "That was sweet. Nothing's wrong."
        val text = when {
            folded == "somethings" || folded == "nothings" -> recent.takeLastWhile { it !in ",.!?:;\n\r" }
            folded in PLURALS -> recent.takeLastWhile { it !in ".!?:;\n\r" }
            else -> recent
        }
        val words = text.split(BETWEEN_WORDS).filter { it.isNotEmpty() }.map { it.lowercase() }
        val last = words.lastOrNull()
        val oneBefore = words.getOrNull(words.size - 2)
        return when {
            folded == "ands" -> last == "ifs"
            folded == "nothings" -> last == "sweet"
            folded == "somethings" -> last in AGES
            folded in QUESTIONS -> last in BEFORE_QUESTIONS || last in QUESTIONS ||
                (last == "and" || last == "or") && oneBefore in QUESTIONS
            folded == "fro" -> last == "and" && (oneBefore == "to" || oneBefore == "too")
            folded == "js" -> last in BEFORE_JS
            folded == "noe" -> last in BEFORE_KNOW
            folded == "hw" -> last == null || last in BEFORE_HOMEWORK
            folded == "hr" -> last == null || last in BEFORE_HR
            folded == "ot" -> last in BEFORE_OVERTIME
            folded == "og" -> last == null || last in BEFORE_OG
            folded == "ig" -> last == null || last in BEFORE_IG
            last == "and" || last == "or" -> oneBefore in DAYS
            last == "you" || last == "ya" || last == "u" -> oneBefore == "see"
            else -> last in DAYS || last in BEFORE_DAYS
        }
    }

    private const val WORDS_BEFORE = 24
    private val BETWEEN_WORDS = Regex("[^\\p{L}\\d]+")

    // Plurals in "the hows and whys", "sweet nothings", "no ifs, ands or buts".
    // Keep "the who's who" and "tell her what's new" as contractions.
    private val QUESTIONS = setOf("whats", "whens", "wheres", "whys", "hows")
    private val PLURALS = QUESTIONS + setOf("ands", "nothings", "somethings")
    private val BEFORE_QUESTIONS = setOf("the", "these", "those", "many", "several", "few")
    private val AGES = setOf(
        "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
        "20", "30", "40", "50", "60", "70", "80", "90",
    )

    private val CONTEXTUAL = PLURALS + setOf("fro", "js", "thu", "noe", "hw", "hr", "ot", "og", "ig")
    private val BEFORE_KNOW = setOf("i", "u", "you", "we", "they", "dun", "don", "dont", "didnt", "t", "wanna")
    private val BEFORE_HOMEWORK = setOf("my", "your", "the", "our", "math", "do", "finish", "doing", "finished")
    private val BEFORE_HR = setOf("to", "from", "ask", "contact", "our", "the", "in")
    private val BEFORE_OVERTIME = setOf("in", "into", "work", "working", "worked", "paid", "extra")
    private val BEFORE_OG = setOf("the", "an", "my", "our", "that", "real")
    private val BEFORE_IG = setOf("on", "my", "your", "his", "her", "their", "check", "do")

    private val BEFORE_JS = setOf(
        "react", "node", "vue", "next", "nuxt", "html", "css", "ts", "vanilla", "three", "express", "angular",
        "ember", "electron", "alpine", "d3", "discord", "in", "with", "using",
    )

    private val DAYS = setOf("mon", "tue", "tues", "wed", "fri", "monday", "tuesday", "wednesday", "friday")
    private val BEFORE_DAYS = setOf("this", "next", "last", "every", "free")

    private val SPELLINGS = setOf(
        "b", "bae", "bc", "bout", "brb", "btw", "c", "cos", "coulda", "cuz", "dat", "dis", "dunno", "em", "fr",
        "goin", "gonna", "gotta", "idk", "ie", "im", "imo", "ive", "jk", "k", "kinda", "kk", "lmao", "lol",
        "lotta", "merica", "n", "nah", "ngl", "np", "nvm", "ofc", "omg", "omw", "outta", "pls", "plz", "ppl", "r", "rn",
        "shoulda", "sorta", "tbh", "tho", "thru", "thx", "til", "tryna", "ttyl", "ty", "u", "ur", "wan", "wanna",
        "wat", "woulda", "xo", "y", "ya", "yea", "yr",
    )
}
