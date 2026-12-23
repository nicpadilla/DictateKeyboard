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
 * Words that look like a slip of another one and are none: spellings of chat, written that way on purpose. Which words
 * of the list *are* slips of another one [ListedSlips] decides, from the evidence.
 */
internal object RealWords {
    /**
     * Whether [folded] is a spelling of chat ([CHAT_SPELLINGS]): never read as a slip of another word ([SlipOdds]), nor
     * (keyboards project, phase 7) as two words typed as one (`tryna`, `shoulda`).
     */
    fun isChatSpelling(folded: String): Boolean = folded in CHAT_SPELLINGS

    /** `ur` for "your", `thx`, `idk`: never read as a slip of the word one key away (`ur` → `our`). */
    private val CHAT_SPELLINGS = setOf(
        "b", "bc", "bout", "brb", "btw", "c", "cos", "coulda", "cuz", "dat", "dis", "dunno", "em", "fr", "gonna",
        "gotta", "idk", "im", "imo", "ive", "jk", "k", "kinda", "kk", "lmao", "lol", "lotta", "n", "nah", "ngl", "np",
        "nvm", "omg", "omw", "outta", "pls", "plz", "ppl", "r", "rn", "shoulda", "sorta", "tbh", "til", "tho", "thru",
        "thx", "tryna", "ttyl", "ty", "u", "ur", "wanna", "wat", "woulda", "y", "ya", "yea", "yr",
    )
}
