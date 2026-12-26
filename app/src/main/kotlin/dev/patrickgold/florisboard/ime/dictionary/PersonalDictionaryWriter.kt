/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.dictionary

import dev.patrickgold.florisboard.ime.nlp.latin.LatinLanguageProvider
import dev.patrickgold.florisboard.lib.FlorisLocale

/**
 * Adding words to the personal dictionary in bulk, from wherever they came.
 *
 * Extracted out of [ContactNameImport] when the custom-words importer (issue #389) needed the same
 * three lines: a dictate settings screen reaching for something called `ContactNameImport` would have
 * read as a mistake every time somebody came across it, and the rule being applied — no language, case
 * ignored, already-known words skipped — has nothing to do with where the words came from.
 */
object PersonalDictionaryWriter {
    /**
     * Writes [words] to [dao] and returns those that were actually new, in order.
     *
     * `locale = null` is what the dictionary calls "all languages", which is right for a name or a
     * piece of jargon: it belongs to the user rather than to the language the keyboard happens to be
     * set to. The comparison is case-insensitive because "Bondur" and "bondur" are the same word to
     * everything downstream, and a second row would only clutter the list.
     */
    fun addWords(dao: UserDictionaryDao, words: List<String>): List<String> {
        val added = mutableListOf<String>()
        for (word in words) {
            val known = runCatching {
                dao.query(word).any { it.word.equals(word, ignoreCase = true) }
            }.getOrDefault(true)
            if (known) continue
            runCatching {
                dao.insert(
                    UserDictionaryEntry(
                        id = 0,
                        word = word,
                        freq = FREQUENCY_MAX,
                        locale = null,
                        shortcut = null,
                    ),
                )
            }.onSuccess { added.add(word) }
        }
        return added
    }

    /**
     * Whether [one] and [other] are the same word but for their capitals and the kind of apostrophe, as the corrector
     * compares what is typed with the words of the user's dictionaries.
     */
    fun isSameWord(one: String, other: String): Boolean =
        spelling(one).equals(spelling(other), ignoreCase = true)

    private fun spelling(word: String) = word.trim().replace('’', '\'')

    /** The language [entry] is saved for, as the learned words name languages, or null where it is for all of them. */
    fun langOf(entry: UserDictionaryEntry): String? =
        entry.locale?.takeIf { it.isNotBlank() }
            ?.let { LatinLanguageProvider.normalizeLang(FlorisLocale.fromTag(it).language) }

    /**
     * The entries of [dao] that hold [word] while typing in [lang], in any language where that is null. A word learned
     * on an `en-US` keyboard is one of English, whichever English the phone itself is set to.
     */
    fun entriesOf(dao: UserDictionaryDao, word: String, lang: String?): List<UserDictionaryEntry> =
        dao.queryAll().filter { isSameWord(it.word, word) && (lang == null || langOf(it) in listOf(null, lang)) }

    /** Takes [word], in whatever capitals it stands there, out of [dao] for [lang]. */
    fun removeWord(dao: UserDictionaryDao, word: String, lang: String) =
        entriesOf(dao, word, lang).forEach { dao.delete(it) }

    /** Read the dictionary once when a whole group of promoted words goes away. */
    internal fun removeWords(dao: UserDictionaryDao, promoted: List<LearnedWordEntry>) {
        val languages = sortedMapOf<String, MutableSet<String>>(String.CASE_INSENSITIVE_ORDER)
        for (word in promoted) {
            languages.getOrPut(spelling(word.word)) { mutableSetOf() }.add(word.lang)
        }
        val removed = dao.queryAll().filter { entry ->
            val matching = languages[spelling(entry.word)] ?: return@filter false
            val lang = langOf(entry)
            lang == null || lang in matching
        }
        if (removed.isNotEmpty()) dao.deleteEntries(removed)
    }
}
