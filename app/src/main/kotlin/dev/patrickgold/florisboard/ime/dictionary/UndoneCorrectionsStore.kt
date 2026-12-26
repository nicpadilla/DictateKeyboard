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
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import dev.patrickgold.florisboard.ime.nlp.UndoneCorrections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val UNDONE_CORRECTIONS_TABLE = "undone_corrections"

/**
 * A silent correction the user took back — the word as typed and what it had been changed into — so that it is not
 * made again in later sessions (keyboards phase 4b). Only ever written where a word could be learned: learning on,
 * never from an incognito field, and never for a change of case alone.
 */
@Entity(
    tableName = UNDONE_CORRECTIONS_TABLE,
    indices = [
        Index(value = ["lang", "typed", "corrected"], unique = true),
    ],
)
data class UndoneCorrectionEntry(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    /** The word exactly as it was typed. */
    val typed: String,
    /** What the correction had written instead. */
    val corrected: String,
    val lang: String,
    /** Epoch seconds of the latest time it was taken back. */
    val lastUsed: Long,
)

@Dao
abstract class UndoneCorrectionsDao {
    @Query("SELECT * FROM $UNDONE_CORRECTIONS_TABLE")
    abstract fun allAsFlow(): Flow<List<UndoneCorrectionEntry>>

    @Query("SELECT * FROM $UNDONE_CORRECTIONS_TABLE WHERE lang = :lang")
    abstract suspend fun allFor(lang: String): List<UndoneCorrectionEntry>

    @Query(
        "SELECT * FROM $UNDONE_CORRECTIONS_TABLE WHERE lang = :lang AND typed = :typed AND corrected = :corrected LIMIT 1",
    )
    abstract suspend fun find(lang: String, typed: String, corrected: String): UndoneCorrectionEntry?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(entry: UndoneCorrectionEntry): Long

    @Query("UPDATE $UNDONE_CORRECTIONS_TABLE SET lastUsed = :now WHERE id = :id")
    abstract suspend fun touch(id: Long, now: Long)

    @Query("DELETE FROM $UNDONE_CORRECTIONS_TABLE WHERE id IN (:ids)")
    protected abstract suspend fun deleteBatch(ids: List<Long>)

    @Transaction
    open suspend fun delete(ids: List<Long>) {
        ids.chunked(DELETED_AT_ONCE).forEach { deleteBatch(it) }
    }

    @Query("DELETE FROM $UNDONE_CORRECTIONS_TABLE")
    abstract suspend fun deleteAll()

    /** Keeps the [keep] most recently taken back of [lang]'s pairs and drops the rest. */
    @Query(
        "DELETE FROM $UNDONE_CORRECTIONS_TABLE WHERE lang = :lang AND id NOT IN " +
            "(SELECT id FROM $UNDONE_CORRECTIONS_TABLE WHERE lang = :lang ORDER BY lastUsed DESC, id DESC LIMIT :keep)",
    )
    abstract suspend fun prune(lang: String, keep: Int): Int

    /** Records that [typed]→[corrected] was taken back, again or for the first time, and keeps the store to size. */
    @Transaction
    open suspend fun note(typed: String, corrected: String, lang: String, now: Long, keep: Int) {
        val existing = find(lang, typed, corrected)
        if (existing != null) {
            touch(existing.id, now)
        } else {
            insert(UndoneCorrectionEntry(typed = typed, corrected = corrected, lang = lang, lastUsed = now))
        }
        prune(lang, keep)
    }
}

/**
 * A database of its own rather than a table in [LearnedWordsDatabase], so that the learned words' schema stays as
 * it was: a version a build before this one does not know would have it start that store again from nothing, and
 * the learned words with it. If this one is ever opened by a build that does not know its version, what is lost is
 * only a list of corrections taken back.
 */
@Database(
    entities = [UndoneCorrectionEntry::class],
    version = 1,
    exportSchema = true,
)
abstract class UndoneCorrectionsDatabase : RoomDatabase() {
    abstract fun dao(): UndoneCorrectionsDao

    companion object {
        const val DB_FILE_NAME = "dictate_undone_corrections"

        fun new(context: Context): UndoneCorrectionsDatabase =
            Room.databaseBuilder(context, UndoneCorrectionsDatabase::class.java, DB_FILE_NAME)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}

/**
 * The corrections the user took back (keyboards phase 4b): the memory Space consults, and its stored half.
 *
 * One per process, beside the learned words, so that "Forget everything" in the settings — the same process —
 * reaches the keyboard that is running, not only the file. Not part of a backup: a restore that replaces the
 * learned words clears these as well and brings none back.
 */
object UndoneCorrectionsStore {

    /** Pairs kept per language. Someone takes back a handful of corrections, not thousands. */
    const val MAX_PER_LANG = 1_000

    /** What Space checks. Filled by the keyboard as corrections are taken back, and from the file while learning is on. */
    internal val memory = UndoneCorrections()
    private val privateField = UndoneCorrections()

    /** A pick in a private field can change its own undo history only. */
    internal fun forSession(incognito: Boolean) = if (incognito) privateField else memory

    internal fun endField() {
        memory.endField()
        privateField.clear()
    }

    @Volatile
    private var instance: UndoneCorrectionsDatabase? = null

    private fun db(context: Context): UndoneCorrectionsDatabase =
        instance ?: synchronized(this) {
            instance ?: UndoneCorrectionsDatabase.new(context.applicationContext).also { instance = it }
        }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000L

    // Join the queue in key order before leaving the input thread. A pick can arrive while the
    // preceding undo is still being saved. It must read the result of that write before deleting it.
    private val writes = Mutex()

    private suspend fun write(block: suspend () -> Unit) {
        writes.withLock { withContext(Dispatchers.IO) { block() } }
    }

    /** Records that the user took back the change of [typed] into [corrected] in [lang]. */
    suspend fun note(context: Context, typed: String, corrected: String, lang: String) = write {
        db(context).dao().note(typed, corrected, lang, nowSeconds(), MAX_PER_LANG)
        if (lang == "en") LearnedWordsStore.vocabularyChanged(lang)
    }

    internal suspend fun keptEnglish(context: Context): Set<String> =
        db(context).dao().allFor("en").mapTo(mutableSetOf()) { it.typed.lowercase() }

    /** Every stored pair, in every language, and again after any change to them. */
    fun all(context: Context): Flow<List<UndoneCorrectionEntry>> = db(context).dao().allAsFlow()

    /** Removes the stored pair [typed]→[corrected] of [lang], in whatever case it was stored. */
    suspend fun delete(context: Context, typed: String, corrected: String, lang: String) {
        val key = UndoneCorrections.keyOf(lang, typed, corrected) ?: return
        write {
            val dao = db(context).dao()
            val ids = dao.allFor(lang).filter { UndoneCorrections.keyOf(it.lang, it.typed, it.corrected) == key }
            if (ids.isNotEmpty()) dao.delete(ids.map { it.id })
            if (lang == "en") LearnedWordsStore.vocabularyChanged(lang)
        }
    }

    /** Forgets every pair of the word [typed] in [lang], with what else was learned of it. */
    suspend fun forgetTyped(context: Context, typed: String, lang: String) =
        forgetWords(context, listOf(typed), lang)

    internal suspend fun forgetWords(context: Context, words: Collection<String>, lang: String) {
        val keys = words.mapTo(HashSet()) { UndoneCorrections.typedKey(lang, it) }
        memory.forgetKeys(lang, keys)
        write {
            val dao = db(context).dao()
            val ids = dao.allFor(lang).mapNotNull { row ->
                row.id.takeIf { UndoneCorrections.typedKey(lang, row.typed) in keys }
            }
            if (ids.isNotEmpty()) dao.delete(ids)
        }
    }

    /** Forgets every pair, the ones in memory included — "Forget everything", and a restore that replaces. */
    suspend fun forgetAll(context: Context) {
        memory.clear()
        privateField.clear()
        write { db(context).dao().deleteAll() }
    }
}
