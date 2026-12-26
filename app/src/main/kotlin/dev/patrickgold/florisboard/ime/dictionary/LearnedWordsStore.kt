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

import android.content.Context
import android.util.AtomicFile
import androidx.room.withTransaction
import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import dev.patrickgold.florisboard.ime.nlp.latin.EnglishTypingCorrections
import dev.patrickgold.florisboard.ime.nlp.latin.PackedTables
import dev.patrickgold.florisboard.ime.nlp.latin.StripChoices
import dev.patrickgold.florisboard.ime.nlp.latin.WordLearningGate
import kotlinx.coroutines.flow.Flow
import java.io.File
import org.florisboard.lib.kotlin.guardedByLock

/**
 * The one read/write path for the learned vocabulary (issue #318), owning the database and the caches
 * the typing path reads.
 *
 * Split from [LearnedWords] so this file holds no policy: *whether* a word may be learned is
 * [WordLearningGate], *when* that question is asked is the keyboard, and this only stores the answer.
 * The one piece of judgement that does live here is the pruning, because it is about the size of a file
 * rather than about vocabulary.
 *
 * ### Caching
 *
 * Two caches, both keyed by language:
 *
 *  - [snapshot] — the words, sorted and decayed, for the suggestion strip.
 *  - [bigrams] — `"prev word" → count`, shaped exactly like the static bigram tables so next-word
 *    prediction can consult both without knowing they came from different places.
 *
 * A word end can change the vocabulary without changing a single pair. Check whether the set of
 * hidden slips changed before reloading the pairs. A new pair updates both lookup directions in place.
 */
object LearnedWordsStore {
    private var tables: PackedTables? = null

    @Synchronized
    internal fun englishTables(context: Context): PackedTables =
        tables ?: PackedTables(context.applicationContext.assets::open).also { tables = it }

    private var savedChoices: StripChoices? = null

    @Synchronized
    internal fun choices(context: Context): StripChoices {
        savedChoices?.let { return it }
        val prefs = context.applicationContext.getSharedPreferences("english_choices", Context.MODE_PRIVATE)
        val saved = prefs.getString("pairs", null).orEmpty().lineSequence().mapNotNull { row ->
            val parts = row.split(' ')
            if (parts.size == 2) parts[0] to parts[1] else null
        }.toMap()
        val automatic = prefs.getStringSet("automatic", emptySet()).orEmpty()
        val manual = prefs.getStringSet("suggestion_only", emptySet()).orEmpty()
        return StripChoices(saved, automatic, manual) { pairs, keys, blocked ->
            prefs.edit()
                .putStringSet("automatic", keys)
                .putStringSet("suggestion_only", blocked)
                .putString("pairs", pairs.entries.joinToString("\n") { it.key + " " + it.value })
                .apply()
        }.also { savedChoices = it }
    }

    /**
     * Words kept per language before the least-valuable are dropped.
     *
     * Not a memory limit — ten thousand short strings is nothing. It is a limit on how far a store can
     * drift from being a *personal vocabulary*: past this point it is a log of everything ever typed,
     * and the words that matter are buried among one-off noise the decay has not caught up with yet.
     */
    const val MAX_WORDS_PER_LANG = 10_000

    /** Pairs kept per language. Higher than the word cap because pairs are inherently sparser. */
    const val MAX_BIGRAMS_PER_LANG = 20_000

    /** Below this decayed score a word is only kept if it is recent; see [prune]. */
    private const val PRUNE_MIN_SCORE = 0.5

    /** …and "recent" is this many days. */
    private const val PRUNE_MAX_AGE_DAYS = 90

    /**
     * How long a word seen exactly **once** is kept (issue #375).
     *
     * Stated as its own rule rather than left to emerge from the decay: with a 60-day half-life and a
     * 90-day staleness cutoff, the honest answer to "how long does a one-off word live?" was a quarter of
     * a year and could only be worked out with a calculator. A single sighting is the weakest evidence
     * this store has — invisible in the strip by design — so it is also the cheapest thing to drop.
     *
     * Two sightings keep the old rule: that is a word the user came back to, and provisional is not the
     * same as noise. Promoted rows are never pruned at all.
     */
    const val UNPROMOTED_TTL_DAYS = 30

    @Volatile
    private var instance: LearnedWordsDatabase? = null

    private class Vocabulary(val visible: LearnedSnapshot, val hidden: Set<String>)
    private val snapshots = guardedByLock { mutableMapOf<String, Vocabulary>() }
    private class CachedPairs(lang: String, rows: List<LearnedBigramEntry>, val hidden: Set<String>) {
        val index = LearnedPairs(lang, rows, hidden)
        var checkWords = false
    }
    private val bigramCache = guardedByLock { mutableMapOf<String, CachedPairs>() }

    private fun db(context: Context): LearnedWordsDatabase =
        instance ?: synchronized(this) {
            instance ?: LearnedWordsDatabase.new(context.applicationContext).also { instance = it }
        }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000L

    private const val META_PREFS = "dictate_learned_words_meta"
    private const val FOLD_REVISION_KEY = "fold_revision"

    /** Averages of where the user's taps landed, which the keyboard once kept: nothing reads them now, so they go. */
    private const val OLD_TAP_OFFSETS = "dictate_tap_offsets.json"

    @Volatile
    private var foldChecked = false

    /**
     * Runs a one-time sweep named [sweep] over [lang]'s learned words: forgets every one [pick] selects
     * and returns them, or returns null when that sweep already ran. Remembered in the same preference
     * file as the fold revision, so it runs once per installation, not once per start.
     */
    suspend fun forgetOnce(
        context: Context,
        lang: String,
        sweep: String,
        pick: (LearnedWordEntry) -> Boolean,
    ): List<LearnedWordEntry>? {
        val meta = context.applicationContext.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
        val marker = "${sweep}_$lang"
        if (meta.getBoolean(marker, false)) return null
        ensureFolded(context)
        val dao = db(context).dao()
        val picked = dao.wordsFor(lang).filter(pick)
        if (picked.isNotEmpty()) {
            dao.deleteRows(picked.map { it.id }, emptyList())
            invalidate(lang)
        }
        meta.edit().putBoolean(marker, true).apply()
        return picked
    }

    /**
     * Rebuilds the stored keys once after [DictFold.REVISION] moved (issue #451) — see [LearnedRefold].
     * Remembered in a preference rather than redone per launch: it is a pass over every row, and it would
     * otherwise sit in front of the first suggestion after each start.
     */
    private suspend fun ensureFolded(context: Context) {
        if (foldChecked) return
        val meta = context.applicationContext.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
        if (meta.getInt(FOLD_REVISION_KEY, 0) < DictFold.REVISION) {
            db(context).dao().refold { lang, word -> DictFold.foldKey(lang, word) }
            meta.edit().putInt(FOLD_REVISION_KEY, DictFold.REVISION).apply()
            invalidate()
        }
        foldChecked = true
    }

    /**
     * Deletes what an older version kept of the user's taps. At a start and with everything else that is forgotten:
     * who switched learning off never has the learned words read.
     */
    private fun deleteOldTapOffsets(context: Context) =
        AtomicFile(File(context.applicationContext.noBackupFilesDir, OLD_TAP_OFFSETS)).delete()

    /** A word was learned, promoted or kept after undo. Only English hides suspected slips in pairs. */
    internal suspend fun vocabularyChanged(lang: String) {
        snapshots.withLock { it.remove(lang) }
        if (lang == "en") bigramCache.withLock { it[lang]?.checkWords = true }
    }

    /** A deletion or import may have changed both the words and the pairs. */
    private suspend fun invalidate(lang: String? = null) {
        snapshots.withLock { cache -> if (lang == null) cache.clear() else cache.remove(lang) }
        bigramCache.withLock { cache -> if (lang == null) cache.clear() else cache.remove(lang) }
    }

    // ── Reading (the typing path) ────────────────────────────────────────────────────────────────

    /** Hide probable slips from both suggestions and predictions. Keep the rows available for review. */
    internal suspend fun suspects(context: Context, entries: List<LearnedWordEntry>): Map<String, String> {
        if (entries.none { it.lang == "en" && !it.promoted }) return emptyMap()
        val table = englishTables(context).fixes?.corrections ?: EnglishTypingCorrections.HAND_PICKED
        val possible = entries.mapNotNull { entry ->
            likelySlip(entry, table)?.let { entry.word to it }
        }.toMap()
        if (possible.isEmpty()) return emptyMap()
        val kept = UndoneCorrectionsStore.keptEnglish(context)
        return possible.filterKeys { it !in kept && !UndoneCorrectionsStore.memory.tookBack("en", it, withStored = true) }
    }

    internal fun likelySlip(entry: LearnedWordEntry, table: EnglishTypingCorrections.Table): String? {
        val word = entry.word
        if (entry.lang != "en" || entry.promoted || word.length < 4 || word.any { it !in 'a'..'z' } ||
            word in table.lowerCaseOnly
        ) return null
        return table.fixes[word]?.takeIf { it != word && it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }
    }

    private suspend fun vocabulary(context: Context, lang: String): Vocabulary {
        return snapshots.withLock { cache ->
            cache.getOrPut(lang) {
                val rows = db(context).dao().wordsFor(lang)
                val hidden = suspects(context, rows).keys
                Vocabulary(LearnedSnapshot.of(lang, rows.filterNot { it.word in hidden }, nowSeconds()), hidden)
            }
        }
    }

    suspend fun snapshot(context: Context, lang: String): LearnedSnapshot {
        ensureFolded(context)
        return vocabulary(context, lang).visible
    }

    internal suspend fun bigrams(context: Context, lang: String): LearnedPairs {
        ensureFolded(context)
        return bigramCache.withLock { cache ->
            val cached = cache[lang]
            if (cached != null && !cached.checkWords) return@withLock cached.index
            val hidden = if (lang == "en") vocabulary(context, lang).hidden else emptySet()
            if (cached != null && cached.hidden == hidden) {
                cached.checkWords = false
                return@withLock cached.index
            }
            val pairs = CachedPairs(lang, db(context).dao().bigramsFor(lang), hidden)
            cache[lang] = pairs
            pairs.index
        }
    }

    // ── Writing ──────────────────────────────────────────────────────────────────────────────────

    /**
     * Records one sighting of [word] and returns the row as it now stands, or null if nothing was
     * written. [key] is the caller's folded lookup form; [weight] is normally 1 and
     * [WordLearningGate.REJECTION_WEIGHT] when the user took an auto-correction back.
     */
    suspend fun note(
        context: Context,
        word: String,
        key: String,
        lang: String,
        weight: Int = 1,
    ): LearnedWordEntry? {
        val entry = db(context).dao().noteWord(word, key, lang, weight, nowSeconds())
        vocabularyChanged(lang)
        return entry
    }

    /** [prev] is folded. Keep the spelling of [word] for display. */
    suspend fun noteBigram(context: Context, prev: String, word: String, lang: String) {
        bigramCache.withLock { cache ->
            // Keep reads and writes in the same order. If a write fails or gets cancelled,
            // the next read will reload the database instead of keeping a stale count.
            val pairs = cache.remove(lang)
            db(context).dao().noteBigram(prev, word, lang, nowSeconds())
            if (pairs != null) {
                pairs.index.note(prev, word)
                cache[lang] = pairs
            }
        }
    }

    /** Marks [id] as living in the personal dictionary from now on (or no longer). */
    suspend fun setPromoted(context: Context, id: Long, promoted: Boolean, lang: String) {
        db(context).dao().setPromoted(id, promoted)
        vocabularyChanged(lang)
    }

    // ── The settings screen ──────────────────────────────────────────────────────────────────────

    /** Every learned word, promoted first then by weight — the list the user inspects and edits. */
    fun flow(context: Context): Flow<List<LearnedWordEntry>> = db(context).dao().allAsFlow()

    /**
     * Forgets [word], filed under [key], and says what there was of it ([LearnedWordsDao.forgetWord]). The corrections
     * of it that were taken back go with it.
     *
     * Where it was promoted, the caller has one more thing to do: the copy in the personal dictionary has to go too
     * ([PersonalDictionaryWriter.removeWord]), or the word stays "learned" from the user's point of view while this
     * store insists it has forgotten it.
     */
    suspend fun forgetWord(
        context: Context,
        word: String,
        lang: String,
        key: String = DictFold.foldKey(lang, word),
    ): ForgetOutcome {
        if (lang == "en") choices(context).forgetWord(word)
        val outcome = db(context).dao().forgetWord(lang, key)
        if (outcome != ForgetOutcome.NOTHING) {
            invalidate(lang)
            // Or a slip that was kept once would stand from then on, though the keyboard says it has forgotten it.
            // Should that store fail, the caller must still learn that the word is gone, and take it out of the
            // dictionary.
            runCatching { UndoneCorrectionsStore.forgetTyped(context, word, lang) }
        }
        return outcome
    }

    /** The same in every language it was learned in. */
    suspend fun forgetWordEverywhere(context: Context, word: String) {
        choices(context).forgetWord(word)
        for (lang in db(context).dao().languages()) forgetWord(context, word, lang)
    }

    /**
     * Clears the observations — every un-promoted word and every learned pair — and leaves the words the
     * user ended up with alone (issue #375).
     *
     * It used to delete promoted rows too. The personal-dictionary entry survived that (it lives in the
     * other database), so the word kept working while the row explaining it was gone: no provenance, no
     * usage count, and therefore no order among the user's own words in the strip. A button that says
     * "forget what you picked up" should not reach into what it was told.
     *
     * Deleting a *specific* promoted word is a different instruction and still does exactly what it
     * says — see [forgetWord] and the settings screen's per-row delete.
     */
    suspend fun forgetAll(context: Context) {
        db(context).dao().deleteUnpromotedWords()
        choices(context).clear()
        db(context).dao().deleteAllBigrams()
        invalidate()
        deleteOldTapOffsets(context)
        // The corrections the user took back are observations too, kept beside these (keyboards phase 4b).
        UndoneCorrectionsStore.forgetAll(context)
    }

    /** Remove a selection from settings. Return the words whose personal dictionary copies must also go. */
    internal suspend fun forgetWords(context: Context, selected: List<LearnedWordEntry>): List<LearnedWordEntry> {
        val promoted = mutableListOf<LearnedWordEntry>()
        for ((lang, entries) in selected.groupBy { it.lang }) {
            val removed = db(context).dao().forgetWords(lang, entries)
            if (removed.isEmpty()) continue
            invalidate(lang)
            removed.filterTo(promoted) { it.promoted }
            val words = removed.map { it.word }
            if (lang == "en") choices(context).forgetWords(words)
            // As in forgetWord, a failed undo cleanup must not strand a promoted dictionary entry.
            runCatching { UndoneCorrectionsStore.forgetWords(context, words, lang) }
        }
        return promoted
    }

    /**
     * Empties the store completely, promoted rows included — for a restore that was asked to *replace*
     * rather than merge.
     *
     * Separate from [forgetAll] since issue #375, and the distinction matters: "forget what you picked
     * up" is a request about observations, while "replace everything with this backup" is a request
     * about the whole store. Sparing promoted rows here would leave a restored device holding two
     * vocabularies at once.
     */
    suspend fun wipeAll(context: Context) {
        db(context).dao().deleteAllWords()
        choices(context).clear()
        db(context).dao().deleteAllBigrams()
        invalidate()
        deleteOldTapOffsets(context)
        // Not in the backup, so a store replaced from one starts without them (keyboards phase 4b).
        UndoneCorrectionsStore.forgetAll(context)
    }

    // ── Housekeeping ─────────────────────────────────────────────────────────────────────────────

    /**
     * Drops what is no longer worth keeping for [lang]: un-promoted words whose decayed score has fallen
     * away and that have not been seen in months, then whatever still exceeds [MAX_WORDS_PER_LANG],
     * weakest first. Promoted words are never dropped — those are personal-dictionary entries.
     *
     * Called when a language is preloaded, so it costs nothing during typing.
     */
    suspend fun prune(context: Context, lang: String) {
        deleteOldTapOffsets(context)
        val database = db(context)
        // A word can become promoted while the keyboard tidies up. Choose and delete rows together.
        val changed = database.withTransaction {
            val dao = database.dao()
            val wordIds = wordsToPrune(dao.wordsFor(lang), nowSeconds())
            val excess = dao.bigramCount(lang) - MAX_BIGRAMS_PER_LANG
            val pairIds = if (excess > 0) dao.leastUsedPairIds(lang, excess) else emptyList()
            if (wordIds.isEmpty() && pairIds.isEmpty()) return@withTransaction false
            dao.deleteRows(wordIds, pairIds)
            true
        }
        if (changed) invalidate(lang)
    }

    internal fun wordsToPrune(words: List<LearnedWordEntry>, now: Long): List<Long> {
        val cutoff = now - PRUNE_MAX_AGE_DAYS * 86_400L
        val onceCutoff = now - UNPROMOTED_TTL_DAYS * 86_400L
        val scored = words.filterNot { it.promoted }
            .map { it to WordLearningGate.decayedScore(it.count, it.lastUsed, now) }
        /** A single sighting this old is noise; anything else waits for the decay. */
        fun expired(entry: LearnedWordEntry, score: Double): Boolean =
            (entry.count <= 1 && entry.lastUsed < onceCutoff) ||
                (score < PRUNE_MIN_SCORE && entry.lastUsed < cutoff)
        val (stale, survivors) = scored.partition { (entry, score) -> expired(entry, score) }
        val wordIds = stale.mapTo(mutableListOf()) { it.first.id }
        val excess = survivors.size - MAX_WORDS_PER_LANG
        if (excess > 0) {
            survivors.sortedBy { it.second }.take(excess).mapTo(wordIds) { it.first.id }
        }
        return wordIds
    }

    // ── Backup ───────────────────────────────────────────────────────────────────────────────────

    suspend fun exportWords(context: Context): List<LearnedWordEntry> = db(context).dao().allWords()

    suspend fun exportBigrams(context: Context): List<LearnedBigramEntry> = db(context).dao().allBigrams()

    /**
     * Merges a backup back in: an entry already present keeps the higher count and the more recent
     * sighting rather than being overwritten.
     *
     * Merging rather than replacing because a restore is usually *adding a second device's history to a
     * vocabulary that has meanwhile grown*, and flattening that would be a silent loss the user only
     * notices weeks later when a word they had taught stops being offered.
     */
    suspend fun importAll(
        context: Context,
        words: List<LearnedWordEntry>,
        bigrams: List<LearnedBigramEntry>,
    ) {
        db(context).dao().merge(words, bigrams) { lang, word -> DictFold.foldKey(lang, word) }
        invalidate()
    }
}
