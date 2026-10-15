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
import org.florisboard.lib.compose.stringRes

/**
 * The phone trial's typing log in the settings (keyboards project, phase 11): on or off, how much it keeps and since
 * when, and its files shared or deleted. Shown in the benchmark build alone, which the trial installs, and in English
 * alone: the trial is the user's own.
 */
@Composable
internal fun TrialLogPreferences() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<TrialLog.State?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { state = TrialLog.state(context) }

    val on = state?.on ?: true
    Preference(
        title = "Keep a typing log",
        summary = "What you type and what the keyboard changes, kept on this phone only. Never in password or " +
            "private fields or in incognito, and of voice input only the text it writes.",
        trailing = { Switch(checked = on, onCheckedChange = null) },
        onClick = {
            scope.launch {
                TrialLog.setOn(context, !on)
                state = TrialLog.state(context)
            }
        },
    )
    Preference(
        title = "Share log",
        summary = state?.let(::describe) ?: "…",
        enabledIf = { (state?.events ?: 0) > 0 },
        onClick = { scope.launch { share(context) } },
    )
    Preference(
        title = "Delete log",
        onClick = { confirmDelete = true },
    )
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the typing log?") },
            text = { Text("Every day's file is deleted from this phone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            TrialLog.delete(context)
                            state = TrialLog.state(context)
                        }
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringRes(R.string.action__cancel)) }
            },
        )
    }
}

/** How much the log keeps, and since when: "1,234 events since 2026-10-15 09:12". */
private fun describe(state: TrialLog.State): String {
    if (state.events == 0) return "Nothing kept yet"
    val since = state.since?.take(16)?.replace('T', ' ') ?: "?"
    return "%,d events since %s".format(state.events, since)
}

/** Hands the log's day files to the share sheet, through the file provider the benchmark build declares. */
private suspend fun share(context: Context) {
    val files = TrialLog.filesToShare(context)
    if (files.isEmpty()) return
    val authority = context.packageName + TrialLog.PROVIDER_SUFFIX
    val uris = ArrayList(files.map { FileProvider.getUriForFile(context, authority, it) })
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    }
    send.type = "text/plain"
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share typing log"))
}
