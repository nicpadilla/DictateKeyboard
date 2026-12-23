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
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * [SuggestionStart] on the test scheduler's clock, with the settings read when a test says so: what is read before that
 * is read for nobody.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SuggestionStartTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private val standIn = Subtype.DEFAULT
    private val german = Subtype.DEFAULT.copy(id = 1_758_000_000_000, primaryLocale = FlorisLocale.from("de", "DE"))
    private val chinese = german.copy(id = 1_758_000_000_001, primaryLocale = FlorisLocale.from("zh", "CN"))

    private val settingsRead = MutableStateFlow(false)
    private val active = MutableStateFlow(standIn)
    private val start = SuggestionStart(prefs, settingsRead, active, forcesSuggestionOn = { it == chinese })

    /** Everything that was wanted, in order. */
    private val wanted = ArrayList<Wanted?>()

    @AfterTest
    fun forgetSettings() = runBlocking {
        prefs.localization.subtypes.reset()
        prefs.suggestion.enabled.reset()
        prefs.glide.enabled.reset()
        prefs.emoji.suggestionEnabled.reset()
        prefs.suggestion.multilingualTyping.reset()
        Unit
    }

    private fun TestScope.follow() {
        backgroundScope.launch { start.wanted.collect { wanted.add(it) } }
        runCurrent()
    }

    @Test
    fun `the stand-in is told from a language somebody types`() {
        val stored = """[{"id":1758000000000}]"""
        val cases = listOf(
            Triple(standIn, false, "") to null,
            Triple(german, false, stored) to null,
            Triple(standIn, true, stored) to null,
            Triple(standIn, true, "") to standIn,
            Triple(standIn, true, "[]") to standIn,
            Triple(german, true, stored) to german,
        )
        for ((given, known) in cases) {
            val (subtype, settingsRead, storedSubtypes) = given
            assertEquals(known, knownSubtype(subtype, settingsRead, storedSubtypes), "$settingsRead $storedSubtypes")
        }
    }

    @Test
    fun `whoever types German never has English wanted`() = runTest {
        start.keyboardStarted()
        follow()
        prefs.localization.subtypes.set("""[{"id":1758000000000}]""")
        settingsRead.value = true
        runCurrent()
        assertEquals(listOf<Wanted?>(null), wanted, "the stand-in is still active")
        active.value = german
        runCurrent()
        assertEquals(listOf(null, german), wanted.map { it?.subtype })
    }

    @Test
    fun `whoever never chose a language has English wanted once the settings are read`() = runTest {
        start.keyboardStarted()
        follow()
        assertEquals(listOf<Wanted?>(null), wanted)
        settingsRead.value = true
        runCurrent()
        assertEquals(standIn, wanted.last()?.subtype)
    }

    @Test
    fun `without a keyboard nothing is wanted`() = runTest {
        settingsRead.value = true
        active.value = german
        follow()
        prefs.glide.enabled.set(true)
        runCurrent()
        assertEquals(listOf<Wanted?>(null), wanted)
        start.keyboardStarted()
        runCurrent()
        assertEquals(german, wanted.last()?.subtype)
    }

    @Test
    fun `what is switched off is not wanted, and is as soon as it is switched on`() = runTest {
        prefs.suggestion.enabled.set(false)
        prefs.emoji.suggestionEnabled.set(false)
        settingsRead.value = true
        active.value = german
        start.keyboardStarted()
        follow()
        val nothing = Wanted(german, typing = false, gliding = false, emoji = false, multilingual = false)
        assertEquals(listOf<Wanted?>(nothing), wanted)

        prefs.suggestion.enabled.set(true)
        runCurrent()
        assertEquals(nothing.copy(typing = true), wanted.last())
        prefs.glide.enabled.set(true)
        runCurrent()
        assertEquals(nothing.copy(typing = true, gliding = true), wanted.last())
        prefs.suggestion.multilingualTyping.set(true)
        prefs.emoji.suggestionEnabled.set(true)
        runCurrent()
        assertEquals(Wanted(german, typing = true, gliding = true, emoji = true, multilingual = true), wanted.last())
    }

    @Test
    fun `where the candidates are what is typed, the switch does not count`() = runTest {
        prefs.suggestion.enabled.set(false)
        settingsRead.value = true
        active.value = chinese
        start.keyboardStarted()
        follow()
        assertEquals(true, wanted.last()?.typing)
        assertNull(wanted.find { it?.typing == false })
    }
}
