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

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.os.UserManagerCompat
import dev.patrickgold.florisboard.BuildConfig
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.ime.nlp.latin.KeyProximityInfo
import java.io.File
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * The phone trial's typing log (keyboards project, phase 11): what the user typed and what the keyboard did with it,
 * over weeks of use on the phone, so that the corrections that were right, the ones that were wrong and the typos that
 * were missed can be read back afterwards. [TrialEvents] says what each line holds, and where nothing is recorded;
 * `TrialRecorder` gathers it from the keyboard.
 *
 * In the benchmark build alone, which the trial installs: every call to it stands behind `BuildConfig.TRIAL_LOG`, false
 * in every other build. It is not proposed upstream.
 *
 * Each call takes what it needs and hands the rest to the log's own thread ([TrialLogThread]), where the line is made
 * and written. The files are in the app's private no_backup folder, which no backup or device transfer includes, one a
 * day and 20 MB in all ([TrialLogFiles]). Nothing is sent anywhere: they leave the phone only by the user's own hand,
 * saved to the downloads or shared from the settings.
 */
internal object TrialLog {
    /** The file provider's authority, after the package name: declared by the benchmark build alone. */
    const val PROVIDER_SUFFIX = ".provider.triallog"

    private const val DIR = "trial-log"
    private const val PREFS = "trial_log"
    private const val KEY_ON = "on"

    /** What the settings show: whether the log is [on], the [events] it keeps, the time of the first and their size. */
    class State(val on: Boolean, val events: Int, val since: String?, val bytes: Long)

    private val prefs by FlorisPreferenceStore

    @Volatile
    private var thread: TrialLogThread? = null

    /** Whether the user has the log on, as far as is known; the log's thread asks again before it writes. */
    fun isOn(context: Context): Boolean = thread(context).on

    fun word(here: TrialEvents.Here, word: TrialEvents.WordEnd) {
        thread?.post(here.time) { files, day, zone ->
            files.describe(day, "settings", settings(word.lang)) {
                TrialEvents.settingsLine(here.time, zone, settings(word.lang))
            }
            if (word.layout != null) describeLayout(here.time, word.layout, files, day, zone)
            files.append(day, TrialEvents.word(here, zone, word))
        }
    }

    /** Writes the line [make] makes; with [isLast], as where the user leaves the field, all of them reach the disk. */
    fun event(here: TrialEvents.Here, isLast: Boolean = false, make: (zone: ZoneId) -> String) {
        thread?.post(here.time, flush = isLast) { files, day, zone -> files.append(day, make(zone)) }
    }

    /** The layout described last and what was made of it, so that it is not made again for every word. */
    private var lastLayout: Pair<KeyProximityInfo.Layout, JsonObject>? = null

    private fun describeLayout(
        time: Long,
        layout: KeyProximityInfo.Layout,
        files: TrialLogFiles,
        day: String,
        zone: ZoneId,
    ) {
        val keys = lastLayout?.takeIf { it.first === layout }?.second
            ?: TrialEvents.layout(layout).also { lastLayout = layout to it }
        files.describe(day, "layout", keys) { TrialEvents.layoutLine(time, zone, keys) }
    }

    /** What the user has set that decides what the keyboard changes and offers. */
    private fun settings(lang: String): Map<String, String> = mapOf(
        "lang" to lang,
        "strength" to prefs.correction.autoCorrectStrength.get().name,
        "autoCorrect" to prefs.suggestion.autoCorrect.get().toString(),
        "suggestions" to prefs.suggestion.enabled.get().toString(),
        "revise" to prefs.suggestion.reviseEarlierWords.get().toString(),
        "learning" to prefs.wordLearningIsOn.toString(),
        "multilingual" to prefs.suggestion.multilingualTyping.get().toString(),
        "nextWord" to prefs.suggestion.nextWordPrediction.get().toString(),
        "autoCapitals" to prefs.correction.autoCapitalization.get().toString(),
        "autoSpace" to prefs.correction.autoSpacePunctuation.get().toString(),
        "tightenSpace" to prefs.correction.tightenPunctuationSpacing.get().toString(),
        "doubleSpace" to prefs.correction.doubleSpacePeriod.get().toString(),
        "personalWords" to prefs.dictionary.enableFlorisUserDictionary.get().toString(),
        "ignoreAppBlock" to prefs.suggestion.ignoreAppSuggestionBlock.get().toString(),
        "emoji" to prefs.emoji.suggestionEnabled.get().toString(),
    )

    suspend fun state(context: Context): State = withContext(Dispatchers.IO) {
        val thread = thread(context)
        val stats = thread.call { files -> files?.stats() }
        State(thread.on, stats?.events ?: 0, stats?.since, stats?.bytes ?: 0L)
    }

    suspend fun setOn(context: Context, on: Boolean) = withContext(Dispatchers.IO) {
        val thread = thread(context)
        thread.call { files ->
            thread.on = on
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ON, on).apply()
            files?.flush()
        }
    }

    /** Saves every day's file to the phone's downloads as one archive; its name, or null where that failed. */
    @RequiresApi(Build.VERSION_CODES.Q)
    suspend fun saveToDownloads(context: Context): String? = withContext(Dispatchers.IO) {
        runCatching {
            val name = archiveName()
            val resolver = context.contentResolver
            val entry = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, ARCHIVE_TYPE)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, entry) ?: return@runCatching null
            try {
                val out = checkNotNull(resolver.openOutputStream(uri))
                thread(context).call { files -> checkNotNull(files).zipTo(out) }
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            name
        }.getOrNull()
    }

    /** Every day's file in one archive for the share sheet, in place of the one made before; null where that failed. */
    suspend fun archiveToShare(context: Context): File? = withContext(Dispatchers.IO) {
        runCatching {
            val dir = shareDir(context)
            dir.deleteRecursively()
            dir.mkdirs()
            val archive = File(dir, archiveName())
            thread(context).call { files -> checkNotNull(files).zipTo(archive.outputStream()) }
            archive
        }.getOrNull()
    }

    suspend fun delete(context: Context) = withContext(Dispatchers.IO) {
        thread(context).call { files -> files?.deleteAll() }
        shareDir(context).deleteRecursively()
        Unit
    }

    const val ARCHIVE_TYPE = "application/zip"

    private fun archiveName() =
        "dictate-typing-log-${SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(Date())}.zip"

    /** Where the archive for the share sheet lies, the one folder the file provider serves. */
    private fun shareDir(context: Context) = File(context.applicationContext.cacheDir, DIR)

    private fun thread(context: Context): TrialLogThread = thread ?: synchronized(this) {
        thread ?: start(context.applicationContext ?: context).also { thread = it }
    }

    private fun start(app: Context): TrialLogThread {
        val thread = TrialLogThread {
            // The no_backup folder lies in the storage the phone opens at its first unlock; until then nothing is kept.
            if (UserManagerCompat.isUserUnlocked(app)) {
                TrialLogFiles(File(app.noBackupFilesDir, DIR), header = ::header)
            } else {
                null
            }
        }
        // Read on the log's thread before any line is written there: on unless the user switched it off.
        thread.execute { thread.on = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, true) }
        return thread
    }

    private fun header(day: String) = TrialEvents.header(
        day = day,
        version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        commit = BuildConfig.BUILD_COMMIT_HASH,
        device = "${Build.MANUFACTURER} ${Build.MODEL}",
        android = Build.VERSION.SDK_INT,
    )
}
