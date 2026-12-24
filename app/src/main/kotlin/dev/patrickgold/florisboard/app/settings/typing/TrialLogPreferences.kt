/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.app.settings.typing

import android.content.Context
import android.content.Intent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.ime.nlp.TrialLog
import dev.patrickgold.jetpref.datastore.ui.Preference
import kotlinx.coroutines.launch
import org.florisboard.lib.android.AndroidVersion
import org.florisboard.lib.android.showLongToast
import org.florisboard.lib.compose.stringRes

/**
 * The phone trial's typing log in the settings (keyboards project, phase 11): on or off, how much it keeps and since
 * when, saved to the downloads or shared as one file, and deleted. Shown in the benchmark build alone, which the trial
 * installs, and in English alone: the trial is the user's own.
 */
@Composable
internal fun TrialLogPreferences() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<TrialLog.State?>(null) }
    var isAskingToDelete by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { state = TrialLog.state(context) }

    val on = state?.on ?: true
    val hasEvents = (state?.events ?: 0) > 0
    Preference(
        title = "Keep a typing log",
        summary = "The words you type, where your taps land, what the keyboard changes, and the text of a field as " +
            "you leave it. Kept on this phone only. Nothing from fields for passwords, e-mail addresses or names, " +
            "from terminals or in incognito.",
        trailing = { Switch(checked = on, onCheckedChange = null) },
        onClick = {
            scope.launch {
                TrialLog.setOn(context, !on)
                state = TrialLog.state(context)
            }
        },
    )
    if (AndroidVersion.ATLEAST_API29_Q) {
        Preference(
            title = "Save log to Downloads",
            summary = state?.let(::describe) ?: "…",
            enabledIf = { hasEvents },
            onClick = {
                scope.launch {
                    val name = TrialLog.saveToDownloads(context)
                    context.showLongToast(if (name != null) "Saved as $name" else "The log could not be saved")
                }
            },
        )
    }
    Preference(
        title = "Share log",
        summary = state?.takeIf { !AndroidVersion.ATLEAST_API29_Q }?.let(::describe),
        enabledIf = { hasEvents },
        onClick = { scope.launch { share(context) } },
    )
    Preference(
        title = "Delete log",
        summary = "\"Forget everything\" under Learned words deletes it as well.",
        onClick = { isAskingToDelete = true },
    )
    if (isAskingToDelete) {
        AlertDialog(
            onDismissRequest = { isAskingToDelete = false },
            title = { Text("Delete the typing log?") },
            text = { Text("Every day's file is deleted from this phone, but for what you have saved to Downloads.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        isAskingToDelete = false
                        scope.launch {
                            TrialLog.delete(context)
                            state = TrialLog.state(context)
                        }
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { isAskingToDelete = false }) { Text(stringRes(R.string.action__cancel)) }
            },
        )
    }
}

/** How much the log keeps, and since when: "1,234 events since 2026-10-15 09:12, 1.1 MB". */
private fun describe(state: TrialLog.State): String {
    if (state.events == 0) return "Nothing kept yet"
    val since = state.since?.take(16)?.replace('T', ' ') ?: "?"
    return "%,d events since %s, %.1f MB".format(state.events, since, state.bytes / 1e6)
}

/** Hands the log to the share sheet as one file, through the file provider the benchmark build declares. */
private suspend fun share(context: Context) {
    val archive = TrialLog.archiveToShare(context) ?: return
    val uri = FileProvider.getUriForFile(context, context.packageName + TrialLog.PROVIDER_SUFFIX, archive)
    val send = Intent(Intent.ACTION_SEND)
        .setType(TrialLog.ARCHIVE_TYPE)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share typing log"))
}
