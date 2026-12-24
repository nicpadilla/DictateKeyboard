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
 * How likely the last few words the English corrector weighed were slips ([CorrectionDecision.Outcome.slipOdds]), for
 * word learning, which asks after the word has ended: by then the next letters may have been weighed already.
 *
 * In memory only, and of no more words than can be under way at once.
 */
internal class RecentSlipOdds {
    private val oddsOf = object : LinkedHashMap<String, Double>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Double>): Boolean = size > KEPT
    }

    /** Keeps what the corrector made of [word], folded, just now. */
    @Synchronized
    fun note(word: String, odds: Double) {
        oddsOf.remove(word)
        oddsOf[word] = odds
    }

    /** What it last made of [word], folded, or null where it did not weigh it, or too long ago. */
    @Synchronized
    fun of(word: String): Double? = oddsOf[word]

    companion object {
        /** For a word that Space would change by a rule that weighs nothing, such as the table of misspellings. */
        const val CERTAIN = Double.POSITIVE_INFINITY

        private const val KEPT = 16
    }
}
