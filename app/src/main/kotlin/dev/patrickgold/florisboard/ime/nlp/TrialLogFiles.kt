/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.ZoneId
import java.util.concurrent.Callable
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The typing log's files (keyboards project, phase 11): one a day, `typing-<day>.jsonl` in [dir], each starting with
 * the [header] for its day, and [maxBytes] in all at most: the oldest day goes first. A day whose file alone grows to
 * [maxBytes] takes no more lines. Used from one thread ([TrialLogThread]); a file that cannot be written loses its line.
 */
internal class TrialLogFiles(
    private val dir: File,
    private val maxBytes: Long = MAX_BYTES,
    private val header: (day: String) -> String,
) {
    /** What the files hold, as the settings show it: [events] lines and the time of the first, or null for none. */
    class Stats(val events: Int, val since: String?)

    private var day: String? = null
    private var out: OutputStream? = null

    /** The bytes the files hold, the lines still buffered included, counted when the first file opens. */
    private var kept = -1L

    /** The day whose file alone reached [maxBytes]: it takes no more lines. */
    private var fullDay: String? = null

    /** Writes [line] to the file of [day], opening it and starting it with its header as needed. */
    fun append(day: String, line: String) {
        if (day == fullDay) return
        try {
            val out = if (day == this.day) out ?: open(day) else open(day)
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            out.write(bytes)
            kept += bytes.size
            if (kept > maxBytes) trim(day)
        } catch (e: Exception) {
            close()
        }
    }

    fun flush() {
        try {
            out?.flush()
        } catch (e: Exception) {
            close()
        }
    }

    fun close() {
        runCatching { out?.close() }
        out = null
        day = null
    }

    /** The day files, oldest first. */
    fun files(): List<File> =
        dir.listFiles()?.filter { FILE_NAME.matches(it.name) }?.sortedBy { it.name }.orEmpty()

    fun deleteAll() {
        close()
        for (file in files()) file.delete()
        kept = 0L
        fullDay = null
    }

    /** Counts the events the files hold, and finds the time of the first. */
    fun stats(): Stats {
        flush()
        var events = 0
        var since: String? = null
        for (file in files()) {
            runCatching {
                file.useLines(Charsets.UTF_8) { lines ->
                    for (line in lines) {
                        if (line.isBlank() || line.startsWith(TrialEvents.HEADER_START)) continue
                        events++
                        if (since == null) since = TIME_FIELD.find(line)?.groupValues?.get(1)
                    }
                }
            }
        }
        return Stats(events, since)
    }

    private fun open(day: String): OutputStream {
        close()
        dir.mkdirs()
        if (kept < 0) kept = files().sumOf { it.length() }
        val file = File(dir, nameOf(day))
        val isNew = file.length() == 0L
        val out = BufferedOutputStream(FileOutputStream(file, true), BUFFER_BYTES)
        this.out = out
        this.day = day
        if (isNew) {
            val bytes = (header(day) + "\n").toByteArray(Charsets.UTF_8)
            out.write(bytes)
            kept += bytes.size
        }
        return out
    }

    /** Deletes the oldest days until the files fit; when only [day]'s own is left and too large, it takes no more. */
    private fun trim(day: String) {
        val current = nameOf(day)
        for (file in files()) {
            if (kept <= maxBytes) return
            if (file.name == current) continue
            val length = file.length()
            if (file.delete()) kept -= length
        }
        if (kept > maxBytes) {
            fullDay = day
            close()
        }
    }

    companion object {
        /** 20 MB in all, as the spec asks: a day of typing makes well under a megabyte. */
        const val MAX_BYTES = 20L * 1024 * 1024

        private const val BUFFER_BYTES = 16 * 1024

        private val FILE_NAME = Regex("""typing-\d{4}-\d{2}-\d{2}\.jsonl""")

        private val TIME_FIELD = Regex(""""t":"([^"]+)"""")

        fun nameOf(day: String) = "typing-$day.jsonl"
    }
}

/**
 * The typing log's own thread (keyboards project, phase 11): the keyboard hands it each event as a function that makes
 * the line, and the line is made and written there, in order, at the lowest priority, and flushed whenever the thread
 * runs out of work. All the keyboard's thread does per event is hand one over. [open] makes the files on this thread,
 * or gives null while they cannot be kept yet (before the phone is first unlocked), and is asked again then; [on] is
 * read here before each line, so that the log switched off writes nothing that was still waiting.
 */
internal class TrialLogThread(private val open: () -> TrialLogFiles?) {
    @Volatile
    var on = true

    private var files: TrialLogFiles? = null

    private val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "TrialLog").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    /** Makes the line [build] makes for an event at [time] and writes it to the file of that day, unless switched off. */
    fun post(time: Long, build: (ZoneId) -> String) {
        executor.execute {
            // A failure here costs the line; an exception thrown out of the thread would end the keyboard's process.
            runCatching {
                if (!on) return@runCatching
                val files = files() ?: return@runCatching
                val zone = ZoneId.systemDefault()
                files.append(TrialEvents.day(time, zone), build(zone))
                if (executor.queue.isEmpty()) files.flush()
            }
        }
    }

    /** Runs [task] on this thread, after everything handed over before it, without waiting for it. */
    fun execute(task: () -> Unit) {
        executor.execute { runCatching(task) }
    }

    /** Runs [task] with the files on this thread, after everything handed over before it, and waits for its answer. */
    fun <T> call(task: (TrialLogFiles?) -> T): T = executor.submit(Callable { task(files()) }).get()

    private fun files(): TrialLogFiles? = files ?: runCatching(open).getOrNull()?.also { files = it }
}
