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
     * Whether [folded] is a spelling of chat ([ChatSpellings]): never read as a slip of another word ([SlipOdds]), nor
     * (keyboards project, phase 7) as two words typed as one (`tryna`, `shoulda`).
     */
    fun isChatSpelling(folded: String): Boolean = folded in ChatSpellings
}
