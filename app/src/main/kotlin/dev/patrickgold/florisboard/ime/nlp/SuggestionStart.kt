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

import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.UndoneCorrectionEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/**
 * The first moments of the keyboard's process, as far as words are concerned: what has to be read, and from when on
 * words may be suggested.
 *
 * The settings are read from a file while the keyboard is already starting, and until that is done every one of them
 * has its default and the language is a stand-in, English. Acting on those would read the English tables for somebody
 * who writes German, or for somebody who has suggestions switched off.
 */
internal class SuggestionStart(
    private val prefs: FlorisPreferenceModel,
    private val settingsRead: StateFlow<Boolean>,
    private val activeSubtype: StateFlow<Subtype>,
    private val forcesSuggestionOn: (Subtype) -> Boolean,
) {
    private val hasKeyboard = MutableStateFlow(false)

    /**
     * The keyboard's service is starting: from now on what typing needs is read ahead. Not before, because this is
     * there as well where only the spell checker runs, for another keyboard, or only the settings are open; neither has
     * a use for tables that take tens of megabytes. Called as early as the service can, which is some time before the
     * keyboard is on the screen: that is the head start the first word gets.
     */
    fun keyboardStarted() {
        hasKeyboard.value = true
    }

    /**
     * What is to be read, again whenever that changes: a switch of language, a feature switched on or off. Null while
     * there is no keyboard to type on, and until the language is known.
     */
    val wanted: Flow<Wanted?> = combine(
        listOf<Flow<Any>>(
            hasKeyboard, settingsRead, activeSubtype,
            prefs.suggestion.enabled.asFlow(), prefs.glide.enabled.asFlow(),
            prefs.emoji.suggestionEnabled.asFlow(), prefs.suggestion.multilingualTyping.asFlow(),
            // Whether the stand-in is a language somebody types hangs on these ([known]): whoever removes the last one
            // types it from then on, and it may be active before the settings say that none is left.
            prefs.localization.subtypes.asFlow(),
        ),
    ) { wantedNow() }.distinctUntilChanged()

    /**
     * Asks the settings themselves: the flow that brings one of them may still be on its way while another says that
     * they are read, and what it held before would be taken for what the user chose.
     */
    private fun wantedNow(): Wanted? {
        if (!hasKeyboard.value) return null
        val subtype = known(activeSubtype.value) ?: return null
        return Wanted(
            subtype = subtype,
            typing = wantsWordSuggestions(prefs.suggestion.enabled.get(), forcesSuggestionOn(subtype)),
            gliding = prefs.glide.enabled.get(),
            emoji = prefs.emoji.suggestionEnabled.get(),
            multilingual = prefs.suggestion.multilingualTyping.get(),
        )
    }

    /** Completed once what the user took back in earlier sessions is in memory, or turned out not to be had. */
    private val undoneCorrectionsKnown = CompletableDeferred<Unit>()

    /**
     * Keeps in [memory] what the user took back in earlier sessions (keyboards phase 4b): what the store holds
     * ([stored]) while learning is on, like the learned words, and again whenever it changes. Goes on for as long as
     * the keyboard runs. The store is not opened before the settings are read: they say whether it is wanted, and
     * before the first unlock after a restart, when they cannot be, neither can it.
     */
    suspend fun followUndoneCorrections(
        memory: UndoneCorrections,
        stored: () -> Flow<List<UndoneCorrectionEntry>>,
    ) {
        settingsRead.first { it }
        prefs.suggestion.learnTypedWords.asFlow().collectLatest { learning ->
            val pairs = if (learning) flow { emitAll(stored()) } else flowOf(emptyList())
            pairs
                // A store that cannot be read remembers nothing from before; this session's undos still count.
                .catch { emit(emptyList()) }
                .collect { rows ->
                    memory.replaceStored(rows.map { Triple(it.lang, it.typed, it.corrected) })
                    undoneCorrectionsKnown.complete(Unit)
                }
        }
    }

    /**
     * Waits until a word may be suggested or corrected in [subtype]: the settings have to be read, and so has what the
     * user took back, or the first correction after a start could be one that was refused before. After the first
     * moments both are, and this costs nothing.
     *
     * False when [subtype] was only the stand-in. Nothing is worked out for that one; the keyboard asks again by itself
     * as soon as the user's language is active.
     */
    suspend fun settled(subtype: Subtype): Boolean {
        settingsRead.first { it }
        undoneCorrectionsKnown.await()
        return known(subtype) != null
    }

    private fun known(subtype: Subtype): Subtype? =
        knownSubtype(subtype, settingsRead.value, prefs.localization.subtypes.get())
}

/**
 * [active] when it is the language the user types, null while it is only the stand-in from before the settings were
 * read. [Subtype.DEFAULT] is both that stand-in and the language of whoever never chose one, so it counts where the
 * settings hold no language ([storedSubtypes]); one the user added has the time it was added as its id.
 */
internal fun knownSubtype(active: Subtype, settingsRead: Boolean, storedSubtypes: String): Subtype? =
    active.takeIf {
        settingsRead && (it.id != Subtype.DEFAULT.id || storedSubtypes.isBlank() || storedSubtypes.trim() == "[]")
    }
