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

import java.util.BitSet

/**
 * Folded view of a language's dictionary for spell checking / correction: [freq] maps a folded word to
 * its frequency, [canonical] to the spelling to commit, and [alphabet] holds every letter the language
 * uses (for generating edit candidates).
 *
 * "Folded" was "lowercased" until issue #265; for Arabic script it also unifies the letter forms writers
 * use interchangeably, which is what lets a word be found however it was spelled. See [DictFold].
 */
internal class LowerIndex(
    val lang: String,
    val freq: Map<String, Int>,
    val canonical: Map<String, String>,
    val alphabet: Set<Char>,
    /**
     * Fold key → every dictionary spelling sharing it, most frequent first; only the keys with more
     * than one. Empty for languages whose fold merges nothing, which is all of them but Arabic script.
     *
     * أن، إن and آن all fold to ان, and all three belong in the strip — picking one and hiding the
     * others would turn a choice the writer can make into a guess the keyboard makes for them.
     */
    val variants: Map<String, List<String>> = emptyMap(),
    /** Counts the words the list starts with a capital, where that takes no string made of each of them. */
    private val capitals: (() -> Int)? = null,
    /** A word's place in the list, or -1, where it is known ([placeOf]). */
    private val rankOf: (key: String) -> Int = { -1 },
) {
    /** The key [word] is looked up under. */
    fun fold(word: String): String = DictFold.foldKey(lang, word)

    /** Every dictionary spelling that folds to [key], most frequent first. */
    fun formsOf(key: String): List<String> = variants[key] ?: listOfNotNull(canonical[key])

    /**
     * The place of the word [key] in the list, the most frequent one at 0, or -1 for a word the list lacks. It says how
     * common a word is far more finely than its frequency does, which has 128 steps for all of them.
     */
    fun placeOf(key: String): Int = rankOf(key)

    /**
     * Whether this dictionary writes words with a capital where they take one, i.e. whether a word it
     * stores small is small for a reason ([listKnowsCase]). The bundled English list stored everything
     * small, `tuesday` included, until tools/glide-dict/recase.py gave it its capitals (#476);
     * generate.py still writes a language without a Hunspell dictionary all in lowercase.
     */
    val knowsCase: Boolean by lazy {
        capitals?.let { listKnowsCase(capitals = it(), words = canonical.size) } ?: listKnowsCase(canonical.values)
    }

    /**
     * How to show [key] when a context table says the corpus wrote it [written] there (issue #451):
     * the dictionary's own form of that spelling, so a noun keeps its capital; the corpus spelling
     * itself when the dictionary has no such form; and the most frequent spelling without one. Showing
     * the most frequent spelling regardless is what predicted `à` after French "il".
     */
    fun spell(key: String, written: String?): String {
        if (written == null) return canonical[key] ?: key
        return formsOf(key).firstOrNull { it.equals(written, ignoreCase = true) } ?: written
    }

    companion object {
        /** For a subtype whose language has no dictionary at all. */
        val EMPTY = LowerIndex("", emptyMap(), emptyMap(), emptySet())

        /** The index of [lang]'s word list [data], word → frequency. */
        fun of(lang: String, data: Map<String, Int>): LowerIndex {
            val freq = HashMap<String, Int>(data.size)
            val canonical = HashMap<String, String>(data.size)
            val alphabet = HashSet<Char>()
            // Each letter is looked at once, not each of the half a million times the list writes one.
            val seen = BitSet()
            // Only collected where the fold actually merges spellings, so nothing is paid for the
            // languages where every key has exactly one form anyway. Both folding languages need it:
            // it is what lets a typed ان or hote reach أن and hôte as a suggestion at all.
            val forms = if (DictFold.hasNonTrivialFold(lang)) HashMap<String, MutableList<String>>() else null
            for ((word, f) in data) {
                val key = DictFold.foldKey(lang, word)
                if ((freq[key] ?: -1) < f) {
                    freq[key] = f
                    canonical[key] = word
                }
                forms?.getOrPut(key) { ArrayList(1) }?.add(word)
                // Combining marks count: Devanagari, Bengali and Tamil write their vowels that way, and
                // an alphabet without them cannot generate a correction that inserts or fixes one.
                for (ch in key) {
                    if (seen[ch.code]) continue
                    seen.set(ch.code)
                    if (DictFold.isWordChar(ch)) alphabet.add(ch)
                }
            }
            // Include the apostrophe so a missing-apostrophe typo of an unknown word can be corrected;
            // dictionary words like "what's"/"don't" carry it but isWordChar() drops it above. (The
            // common case — the apostrophe-less form is itself a known word, e.g. "whats" — is handled
            // by the contraction-restoration block in suggest(), issue #212.)
            alphabet.add('\'')
            val variants = forms.orEmpty().asSequence()
                .filter { it.value.size > 1 }
                .associate { (key, spellings) -> key to spellings.sortedByDescending { data[it] ?: 0 } }
            // Built when it is first asked for: few languages are ever asked.
            val ranks by lazy {
                HashMap<String, Int>(data.size * 4 / 3 + 1).also { ranks ->
                    data.entries.sortedByDescending { it.value }.forEachIndexed { rank, (word, _) ->
                        ranks.putIfAbsent(DictFold.foldKey(lang, word), rank)
                    }
                }
            }
            return LowerIndex(lang, freq, canonical, alphabet, variants) { key -> ranks[key] ?: -1 }
        }
    }
}
