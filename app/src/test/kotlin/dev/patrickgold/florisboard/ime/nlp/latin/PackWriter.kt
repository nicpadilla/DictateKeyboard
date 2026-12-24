/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp.latin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Writes a small pack for a test, section by section, as `tools/glide-dict/pack_tables.py` writes those that ship. */
internal class PackWriter(kind: Char) {
    private val out = ByteArrayOutputStream().apply { write("KBT1$kind".toByteArray()) }

    private fun numbers(count: Int, bytesEach: Int, put: ByteBuffer.(Int) -> Unit) = apply {
        val buffer = ByteBuffer.allocate(count * bytesEach).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) buffer.put(i)
        out.write(buffer.array())
    }

    fun ints(vararg values: Int) = numbers(values.size, 4) { putInt(values[it]) }
    fun shorts(vararg values: Int) = numbers(values.size, 2) { putShort(values[it].toShort()) }
    fun bytes(vararg values: Int) = numbers(values.size, 1) { put(values[it].toByte()) }

    fun strings(vararg strings: String) = apply {
        val encoded = strings.map { it.toByteArray() }
        ints(encoded.size)
        bytes(*encoded.map { it.size }.toIntArray())
        encoded.forEach { out.write(it) }
    }

    fun rows(vararg rows: List<Int>) = apply {
        shorts(*rows.map { it.size }.toIntArray())
        shorts(*rows.asList().flatten().toIntArray())
    }

    fun open(): InputStream = ByteArrayInputStream(out.toByteArray())
}
