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
import dev.patrickgold.florisboard.ime.nlp.latin.CorrectionReaders
import dev.patrickgold.florisboard.ime.nlp.latin.KeyProximityInfo
import dev.patrickgold.florisboard.ime.nlp.latin.TapOffsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where this user's taps land on the keys ([TapOffsets], keyboards phase 8): the memory the keyboard reads, and its
 * file.
 *
 * One per process, beside the learned words, so that "Forget everything" in the settings — the same process — reaches
 * the keyboard that is running, not only the file. The file is a few kilobytes in the app's no-backup folder: it
 * describes this device's keys and this user's fingers, so it is never part of a backup or a device transfer, and it
 * never leaves the phone. It is written every [WRITE_EVERY] kept words and when a field ends ([save]), not after
 * every word: what a process killed in between loses is a few words' taps.
 */
internal object TapOffsetsStore {

    private const val FILE_NAME = "dictate_tap_offsets.json"

    /** Kept words learned between two writes of the file. */
    private const val WRITE_EVERY = 20

    /** What the keyboard reads, filled from the file the first time it is asked for ([offsets]). */
    val memory = TapOffsets()

    @Volatile
    private var loaded = false

    /** Kept words learned since the file was last written. */
    private val unsaved = AtomicInteger(0)

    private val writes = Mutex()

    private fun file(context: Context): File = File(context.applicationContext.noBackupFilesDir, FILE_NAME)

    /** [memory], read from the file the first time. A file that cannot be read starts it from nothing. */
    fun offsets(context: Context): TapOffsets {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    runCatching { memory.read(AtomicFile(file(context)).readFully().decodeToString()) }
                    loaded = true
                }
            }
        }
        return memory
    }

    /**
     * Learns where the taps of [word], a word the user kept, landed on [layout]'s keys, and writes the file once
     * [WRITE_EVERY] kept words have been learned since it was last written.
     */
    suspend fun note(
        context: Context,
        word: String,
        points: FloatArray,
        layout: KeyProximityInfo.Layout,
        tuning: CorrectionReaders.Tuning,
    ) {
        if (offsets(context).learn(word, points, layout, tuning) == 0) return
        if (unsaved.incrementAndGet() >= WRITE_EVERY) save(context)
    }

    /** Writes what was learned since the file was last written, if anything: every few words, and as a field ends. */
    suspend fun save(context: Context) {
        if (unsaved.get() == 0) return
        withContext(Dispatchers.IO) {
            writes.withLock {
                if (unsaved.getAndSet(0) == 0) return@withLock
                val atomic = AtomicFile(file(context))
                // A file that cannot be opened or written leaves the last one as it was; the keyboard goes on.
                runCatching {
                    val out = atomic.startWrite()
                    runCatching {
                        out.write(memory.write().encodeToByteArray())
                        atomic.finishWrite(out)
                    }.onFailure { atomic.failWrite(out) }
                }
            }
        }
    }

    /** Forgets every offset, in memory and on file: "Forget everything" (`LearnedWordsStore.forgetAll`). */
    suspend fun forgetAll(context: Context) {
        synchronized(this) {
            memory.clear()
            unsaved.set(0)
            // Nothing is read back from the file once it is being deleted.
            loaded = true
        }
        withContext(Dispatchers.IO) {
            writes.withLock { AtomicFile(file(context)).delete() }
        }
    }
}
