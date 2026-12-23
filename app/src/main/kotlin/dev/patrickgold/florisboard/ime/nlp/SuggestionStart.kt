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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The first moments of the keyboard's process, as far as words are concerned: what has to be read, and from when on.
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
