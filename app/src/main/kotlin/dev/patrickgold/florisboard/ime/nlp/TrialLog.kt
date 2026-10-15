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

import android.content.Context
import android.os.Build
import androidx.core.os.UserManagerCompat
import dev.patrickgold.florisboard.BuildConfig
import dev.patrickgold.florisboard.ime.editor.FlorisEditorInfo
import dev.patrickgold.florisboard.ime.nlp.latin.AutoCommitGate
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The phone trial's typing log (keyboards project, phase 11): what the user typed and what the keyboard did with it,
 * over a day of use on the phone, so that the corrections that were right, the ones that were wrong and the typos that
 * were missed can be read back afterwards. [TrialEvents] says what each line holds, and where nothing is recorded.
 *
 * In the benchmark build alone, which the trial installs: every call to it stands behind `BuildConfig.TRIAL_LOG`, false
 * in every other build, so that R8 leaves it, and all that only it reaches, out of them. It is not proposed upstream.
 *
 * The keyboard calls it where it already decides something: a word's end, a take-back by the backspace or the restore
 * chip, a revision one word back, a strip pick, a capital at Space, and the field left. Each call takes what it needs
 * and hands the rest to the log's own thread ([TrialLogThread]), where the line is made and written. The files are in
 * the app's private no_backup folder, which no backup or device transfer includes, one a day and 20 MB in all
 * ([TrialLogFiles]); nothing is sent anywhere, and they leave the phone only through the share sheet in the settings.
 */
internal object TrialLog {
    /** The file provider's authority, after the package name: declared by the benchmark build alone. */
    const val PROVIDER_SUFFIX = ".provider.triallog"

    private const val DIR = "trial-log"
    private const val PREFS = "trial_log"
    private const val KEY_ON = "on"

    /** What the settings show: whether the log is [on], the [events] it keeps, and the time of the first, or null. */
    class State(val on: Boolean, val events: Int, val since: String?)

    @Volatile
    private var thread: TrialLogThread? = null

    private val field = TrialField()

    /**
     * Where an event may be recorded now, or null: the log is off, the field ([info]) is one never recorded
     * ([TrialEvents.excludes]), or Dictate's incognito mode is on ([incognito]) or has been in this field.
     */
    fun at(context: Context, info: FlorisEditorInfo, incognito: Boolean): TrialEvents.Here? {
        val thread = thread(context)
        val excluded = TrialEvents.excludes(info.inputAttributes.raw, info.imeOptions.raw, incognito)
        if (!field.allows(excluded, incognito) || !thread.on) return null
        return TrialEvents.Here(System.currentTimeMillis(), info.packageName, info.inputAttributes.raw)
    }

    /** The keyboard left the field: whether incognito was on in it goes with it ([TrialField.finished]). */
    fun fieldFinished() = field.finished()

    /** Incognito was switched on: nothing more of this field is recorded, its text included. */
    fun incognitoOn() = field.incognitoOn()

    fun word(
        here: TrialEvents.Here,
        lang: String,
        typed: String,
        wrote: String,
        end: String,
        before: String,
        decision: AutoCommitGate.Decision?,
        tableFix: String?,
        personal: Boolean,
        candidates: List<SuggestionCandidate>,
        slot: Int,
    ) {
        field.wordRecorded()
        post(here) { zone ->
            TrialEvents.word(here, zone, lang, typed, wrote, end, before, decision, tableFix, personal, candidates, slot)
        }
    }

    fun capital(here: TrialEvents.Here, typed: String, wrote: String) =
        post(here) { zone -> TrialEvents.capital(here, zone, typed, wrote) }

    fun undo(here: TrialEvents.Here, by: String, kind: String, restored: String, removed: String) =
        post(here) { zone -> TrialEvents.undo(here, zone, by, kind, restored, removed) }

    fun undoKept(here: TrialEvents.Here, restored: String, removed: String) =
        post(here) { zone -> TrialEvents.undoKept(here, zone, restored, removed) }

    fun revision(here: TrialEvents.Here, typed: String, wrote: String, next: String, before: String) =
        post(here) { zone -> TrialEvents.revision(here, zone, typed, wrote, next, before) }

    /**
     * The user leaves the field, for [reason]: its text before the cursor is recorded, as the editor gives it ([fresh])
     * or, where it gives nothing, as the keyboard last saw it ([cached]); once ([TrialField.textToRecord]).
     */
    fun fieldLeft(here: TrialEvents.Here, reason: String, fresh: String?, cached: String) {
        val text = field.textToRecord(fresh, cached) ?: return
        post(here) { zone -> TrialEvents.field(here, zone, reason, text) }
    }

    suspend fun state(context: Context): State = withContext(Dispatchers.IO) {
        val thread = thread(context)
        val stats = thread.call { files -> files?.stats() }
        State(thread.on, stats?.events ?: 0, stats?.since)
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

    /** The day files, flushed, for the share sheet. */
    suspend fun filesToShare(context: Context): List<File> = withContext(Dispatchers.IO) {
        thread(context).call { files ->
            files?.flush()
            files?.files().orEmpty()
        }
    }

    suspend fun delete(context: Context) = withContext(Dispatchers.IO) {
        thread(context).call { files -> files?.deleteAll() }
    }

    private fun post(here: TrialEvents.Here, build: (ZoneId) -> String) {
        thread?.post(here.time, build)
    }

    private fun thread(context: Context): TrialLogThread = thread ?: synchronized(this) {
        thread ?: start(context.applicationContext ?: context).also { thread = it }
    }

    private fun start(app: Context): TrialLogThread {
        val thread = TrialLogThread {
            // The no_backup folder lies in the storage the phone opens at its first unlock; until then, nothing is kept.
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
