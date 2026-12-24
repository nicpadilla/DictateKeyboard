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

import kotlin.test.Test
import kotlin.test.assertEquals

/** The version by which the keyboard knows that its copy of the user's words is out of date. */
class DictionaryManagerTest {
    @Test
    fun `a write and a dictionary switched off or on each give another version`() {
        val switches = listOf(true, false)
        val versions = (0..20).flatMap { writes ->
            switches.flatMap { floris -> switches.map { DictionaryManager.versionWith(writes, floris, it) } }
        }
        assertEquals(21 * 4, versions.toSet().size)
    }
}
