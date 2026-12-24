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

    private val SPELLINGS = setOf(
        "b", "bae", "bc", "bout", "brb", "btw", "c", "cos", "coulda", "cuz", "dat", "dis", "dunno", "em", "fr",
        "goin", "gonna", "gotta", "idk", "ie", "im", "imo", "ive", "jk", "k", "kinda", "kk", "lmao", "lol",
        "lotta", "merica", "n", "nah", "ngl", "np", "nvm", "omg", "omw", "outta", "pls", "plz", "ppl", "r", "rn",
        "shoulda", "sorta", "tbh", "tho", "thru", "thx", "til", "tryna", "ttyl", "ty", "u", "ur", "wan", "wanna",
        "wat", "woulda", "xo", "y", "ya", "yea", "yr",
    )
}
