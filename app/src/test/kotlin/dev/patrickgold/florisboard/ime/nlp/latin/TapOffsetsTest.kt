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

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Where this user's taps land on the keys, learned and applied ([TapOffsets], keyboards project, phase 8). */
class TapOffsetsTest {
    private val tuning = CorrectionReaders.Tuning()

    /** QWERTY as [EvalKeyboard] lays it out, with a space bar, at a key width of [unitPx] pixels. */
    private fun qwerty(
        unitPx: Float = 100f,
        landscape: Boolean = false,
        adaptable: Boolean = true,
    ): KeyProximityInfo.Layout {
        val codes = ArrayList<Int>()
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        EvalKeyboard.ROWS.forEachIndexed { r, (row, offset) ->
            row.forEachIndexed { i, ch ->
                codes.add(ch.code)
                xs.add(offset + i)
                ys.add(r * EvalKeyboard.ROW_HEIGHT)
            }
        }
        codes.add(' '.code)
        xs.add(4.5f)
        ys.add(3 * EvalKeyboard.ROW_HEIGHT)
        // Its box, as `KeyProximityInfo.update` captures one (keyboards project, phase 7): five keys wide, a row high.
        val bar = floatArrayOf(2f, 2.5f * EvalKeyboard.ROW_HEIGHT, 7f, 3.5f * EvalKeyboard.ROW_HEIGHT)
        return KeyProximityInfo.Layout(
            codes.toIntArray(), xs.toFloatArray(), ys.toFloatArray(),
            unitPx = unitPx, landscape = landscape, adaptable = adaptable, spaceBars = listOf(bar),
        )
    }

    /** [times] taps on each of [letters], [dx] and [dy] key pitches from the key's centre. */
    private fun TapOffsets.taps(
        layout: KeyProximityInfo.Layout,
        letters: String,
        dx: Float,
        dy: Float,
        times: Int,
        with: CorrectionReaders.Tuning = tuning,
    ) {
        val keys = TapOffsets.keysOfLayout(layout)
        repeat(times) {
            for (ch in letters) {
                val i = layout.indexOf(ch)
                val point = floatArrayOf(layout.centreX(i) + dx * keys.pitchX, layout.centreY(i) + dy * keys.pitchY)
                learn(ch.toString(), point, layout, with)
            }
        }
    }

    /** One tap on [ch], [dx] and [dy] key pitches from its centre. */
    private fun TapOffsets.tap(layout: KeyProximityInfo.Layout, ch: Char, dx: Float, dy: Float) {
        val keys = TapOffsets.keysOfLayout(layout)
        val i = layout.indexOf(ch)
        val point = floatArrayOf(layout.centreX(i) + dx * keys.pitchX, layout.centreY(i) + dy * keys.pitchY)
        learn(ch.toString(), point, layout, tuning)
    }

    /** Where taps on [ch] are expected on [layout], across and down, in key pitches from its centre. */
    private fun aim(layout: KeyProximityInfo.Layout, ch: Char): Pair<Double, Double> {
        val keys = TapOffsets.keysOfLayout(layout)
        val i = layout.indexOf(ch)
        // The aim is the point at no distance: found by asking the distance at the centre and one key pitch off it.
        val atCentre = layout.sqDistance(i, layout.centreX(i), layout.centreY(i)).toDouble()
        val right = layout.sqDistance(i, layout.centreX(i) + keys.pitchX, layout.centreY(i)).toDouble()
        val down = layout.sqDistance(i, layout.centreX(i), layout.centreY(i) + keys.pitchY).toDouble()
        // |a - c|² - |a - c - p|² = 2·p·(a - c) - p², so (a - c) = (atCentre - right + p²) / 2p, in pitches over p.
        val px = keys.pitchX.toDouble()
        val py = keys.pitchY.toDouble()
        return (atCentre - right + px * px) / (2 * px) / px to (atCentre - down + py * py) / (2 * py) / py
    }

    private fun assertNear(expected: Double, actual: Double, message: String) =
        assertTrue(abs(expected - actual) < 1e-3, "$message: expected $expected, was $actual")

    @Test
    fun `the letter keys fall into nine groups, each row split in thirds`() {
        val layout = qwerty()
        val keys = TapOffsets.keysOfLayout(layout)
        assertEquals(9, keys.groups)
        assertEquals("qwertyuiop|asdfghjkl|zxcvbnm", keys.letters)
        val groups = listOf("qwer", "tyu", "iop", "asd", "fgh", "jkl", "zxc", "vb", "nm")
        for ((g, letters) in groups.withIndex()) {
            for (ch in letters) assertEquals(g, keys.groupOf[layout.indexOf(ch)], "the group of `$ch`")
        }
        assertEquals(-1, keys.groupOf[layout.indexOf(' ')], "the space bar is in no group")
        assertNear(1.0, keys.pitchX.toDouble(), "the pitch across")
        assertNear(EvalKeyboard.ROW_HEIGHT.toDouble(), keys.pitchY.toDouble(), "the pitch down")
    }

    @Test
    fun `nothing learned moves no key`() {
        val layout = qwerty()
        val offsets = TapOffsets()
        assertTrue(offsets.isEmpty)
        assertSame(layout, offsets.applyTo(layout, tuning))
        // Learned on one group only: the others stay where they were.
        offsets.taps(layout, "qwer", 0f, 0.2f, times = 60)
        val aimed = offsets.applyTo(layout, tuning)
        assertNotSame(layout, aimed)
        assertNear(0.0, aim(aimed, 'a').second, "a key of a group with no taps")
    }

    @Test
    fun `a group moves its keys once enough taps stand behind it, by their mean`() {
        val layout = qwerty()
        val offsets = TapOffsets()
        // Six taps on each of four keys: 24, one below what a group needs.
        offsets.taps(layout, "qwer", 0.1f, 0.2f, times = 6)
        assertSame(layout, offsets.applyTo(layout, tuning))
        offsets.taps(layout, "qwer", 0.1f, 0.2f, times = 1)
        val aimed = offsets.applyTo(layout, tuning)
        for (ch in "qwer") {
            assertNear(0.1, aim(aimed, ch).first, "across, `$ch`")
            assertNear(0.2, aim(aimed, ch).second, "down, `$ch`")
        }
        assertNear(0.0, aim(aimed, 't').second, "the next group has no taps")
        assertSame(aimed, offsets.applyTo(layout, tuning), "worked out once while nothing changes")
    }

    @Test
    fun `a group moves its keys at most a cap's worth, across and down`() {
        val layout = qwerty()
        val offsets = TapOffsets()
        offsets.taps(layout, "asd", -0.5f, 0.45f, times = 50)
        val aimed = offsets.applyTo(layout, tuning)
        assertNear(-tuning.tapOffsetCap, aim(aimed, 's').first, "across")
        assertNear(tuning.tapOffsetCap, aim(aimed, 's').second, "down")
        val scaled = offsets.applyTo(layout, tuning.copy(tapOffsetCap = 1.0, tapOffsetScale = 0.5))
        assertNear(-0.25, aim(scaled, 's').first, "half the mean, under a wider cap")
    }

    @Test
    fun `recent taps count more`() {
        val layout = qwerty()
        val offsets = TapOffsets()
        val short = tuning.copy(tapOffsetMemory = 100, tapOffsetMinTaps = 10)
        offsets.taps(layout, "q", 0.2f, 0f, times = 300, with = short)
        offsets.taps(layout, "q", -0.2f, 0f, times = 100, with = short)
        // Unweighted, the mean would be +0.1; the last hundred taps weigh almost twice the three hundred before them.
        val across = aim(offsets.applyTo(layout, short), 'q').first
        assertTrue(across < -0.03 && across > -0.1, "the recent taps lead: $across")
    }

    @Test
    fun `only the distance from a tap to a key moves, not the distance between two keys`() {
        val layout = qwerty()
        val offsets = TapOffsets()
        offsets.taps(layout, "qwertyuiopasdfghjklzxcvbnm", 0.2f, 0.25f, times = 60)
        val aimed = offsets.applyTo(layout, tuning)
        val (q, w, a) = listOf('q', 'w', 'a').map(layout::indexOf)
        assertEquals(layout.sqDistanceBetween(q, w), aimed.sqDistanceBetween(q, w))
        assertEquals(layout.sqDistanceBetween(q, a), aimed.sqDistanceBetween(q, a))
        assertTrue(aimed.sqDistance(q, layout.centreX(q), layout.centreY(q)) > 0f, "a tap on the centre is off the aim")
        assertEquals(layout.centreX(q), aimed.centreX(q))
    }

    @Test
    fun `an aimed layout keeps every field but where taps are expected`() {
        val layout = qwerty(123f, landscape = true)
        val offsets = TapOffsets()
        offsets.taps(layout, "qwertyuiopasdfghjklzxcvbnm", 0.2f, 0.25f, times = 60)
        val aimed = offsets.applyTo(layout, tuning)
        assertNotSame(layout, aimed)
        // Read field by field, so that a field another change adds to the layout is checked too. What a layout works
        // out for itself on first use (a `by lazy`, such as the letters beside the space bar) is its own, not a field
        // carried over.
        val moved = setOf("aimXs", "aimYs")
        val fields = KeyProximityInfo.Layout::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.name.endsWith("\$delegate") }
            .onEach { it.isAccessible = true }
        val known = setOf(
            "codes", "xs", "ys", "tapStretch", "rowStretch", "unitPx", "unitDp", "landscape", "adaptable", "spaceBars",
        )
        assertTrue(fields.map { it.name }.containsAll(moved + known), "the fields read: ${fields.map { it.name }}")
        assertTrue(layout.besideSpaceBar.isNotEmpty(), "the layout has a space bar, and letters above it")
        assertEquals(layout.besideSpaceBar, aimed.besideSpaceBar)
        for (field in fields) {
            val was = field.get(layout)
            val now = field.get(aimed)
            if (field.name in moved) {
                assertNotSame(was, now, "`${field.name}` moves")
            } else if (field.type.isPrimitive) {
                assertEquals(was, now, "`${field.name}` stays")
            } else {
                assertSame(was, now, "`${field.name}` stays")
            }
        }
    }

    @Test
    fun `keys of another size keep a profile of their own, and going back finds the old one`() {
        val offsets = TapOffsets()
        offsets.taps(qwerty(100f), "fgh", 0f, 0.2f, times = 40)
        assertNear(0.2, aim(offsets.applyTo(qwerty(108f), tuning), 'g').second, "within a tenth: the same keys")
        val larger = qwerty(115f)
        assertSame(larger, offsets.applyTo(larger, tuning), "a sixth larger: nothing learned for keys this size")
        // One-handed mode and back: keys a fifth smaller learn a profile of their own, and the full-size keys keep
        // theirs.
        offsets.taps(qwerty(80f), "fgh", 0f, 0.1f, times = 40)
        assertNear(0.1, aim(offsets.applyTo(qwerty(80f), tuning), 'g').second, "one-handed")
        assertNear(0.2, aim(offsets.applyTo(qwerty(100f), tuning), 'g').second, "back to full size")
        // Held sideways, a profile of its own too.
        offsets.taps(qwerty(160f, landscape = true), "fgh", 0f, -0.2f, times = 40)
        assertNear(-0.2, aim(offsets.applyTo(qwerty(160f, landscape = true), tuning), 'g').second, "sideways")
        assertNear(0.2, aim(offsets.applyTo(qwerty(100f), tuning), 'g').second, "upright")
        // Where two profiles are within a tenth, the closer one answers.
        offsets.taps(qwerty(89f), "fgh", 0f, -0.1f, times = 40)
        assertNear(-0.1, aim(offsets.applyTo(qwerty(90f), tuning), 'g').second, "closer to 89 than to 100 or 80")
        // Past [TapOffsets.PROFILES_KEPT], the least recently learned goes: here the full-size keys, which learned
        // before every other.
        offsets.taps(qwerty(140f), "fgh", 0f, 0.15f, times = 40)
        val full = qwerty(100f)
        assertSame(full, offsets.applyTo(full, tuning), "dropped")
        assertNear(0.1, aim(offsets.applyTo(qwerty(80f), tuning), 'g').second, "one-handed stays")
    }

    @Test
    fun `a floating or split keyboard neither learns nor uses them`() {
        val offsets = TapOffsets()
        val docked = qwerty()
        offsets.taps(docked, "jkl", 0.2f, 0f, times = 40)
        val floating = qwerty(adaptable = false)
        assertSame(floating, offsets.applyTo(floating, tuning))
        val learnedBefore = offsets.version
        offsets.taps(floating, "jkl", -0.3f, 0f, times = 40)
        assertEquals(learnedBefore, offsets.version, "nothing learned")
        assertNear(0.2, aim(offsets.applyTo(docked, tuning), 'k').first, "the docked keys keep theirs")
    }

    @Test
    fun `taps with no position, and characters that are no letter of the keys, are passed over`() {
        val layout = qwerty()
        val offsets = TapOffsets()
        val q = layout.indexOf('q')
        val x = layout.centreX(q)
        val y = layout.centreY(q)
        assertEquals(1, offsets.learn("q1", floatArrayOf(x, y, Float.NaN, Float.NaN), layout, tuning), "a digit chosen")
        assertEquals(1, offsets.learn("q'", floatArrayOf(x, y, 3f, 3f), layout, tuning), "a mark not on the letters")
        assertEquals(0, offsets.learn("qq", floatArrayOf(x, y), layout, tuning), "one tap short")
        assertEquals(0, offsets.learn("q", floatArrayOf(x + 1.5f, y), layout, tuning), "a key away")
        assertEquals(1, offsets.learn("Q", floatArrayOf(x, y), layout, tuning), "Shift is no other key")
    }

    @Test
    fun `a key's own taps count against its group's with a finite prior`() {
        val layout = qwerty()
        val offsets = TapOffsets()
        repeat(100) {
            offsets.tap(layout, 'z', 0.3f, 0f)
            offsets.tap(layout, 'x', -0.1f, 0f)
        }
        assertNear(0.1, aim(offsets.applyTo(layout, tuning), 'z').first, "the group's mean alone")
        val perKey = offsets.applyTo(layout, tuning.copy(tapOffsetKeyPrior = 10.0, tapOffsetCap = 1.0))
        val z = aim(perKey, 'z').first
        val x = aim(perKey, 'x').first
        assertTrue(z > 0.25 && z < 0.3, "`z` mostly its own: $z")
        assertTrue(x < -0.05 && x > -0.1, "`x` mostly its own: $x")
        assertNear(0.1, aim(perKey, 'c').first, "`c`, with no taps of its own, the group's")
    }

    @Test
    fun `what is learned survives the file, and forgetting clears it`() {
        val layout = qwerty()
        val offsets = TapOffsets()
        offsets.taps(layout, "vb", -0.2f, 0.1f, times = 60)
        offsets.taps(qwerty(150f, landscape = true), "nm", 0.1f, 0f, times = 60)
        val copy = TapOffsets().apply { read(offsets.write()) }
        for (ch in "vbnm") assertEquals(aim(offsets.applyTo(layout, tuning), ch), aim(copy.applyTo(layout, tuning), ch))
        assertEquals(
            aim(offsets.applyTo(qwerty(150f, landscape = true), tuning), 'n'),
            aim(copy.applyTo(qwerty(150f, landscape = true), tuning), 'n'),
        )
        copy.clear()
        assertTrue(copy.isEmpty)
        assertSame(layout, copy.applyTo(layout, tuning))
    }

    @Test
    fun `the decoder reads a habitual slip as the key it was meant for`() {
        val layout = qwerty()
        val offsets = TapOffsets()
        // Every tap a quarter of a row low, and nothing to trim it.
        val loose = tuning.copy(tapOffsetMinTaps = 20, tapOffsetCap = 1.0)
        offsets.taps(layout, "qwertyuiopasdfghjklzxcvbnm", 0f, 0.25f, times = 20, with = loose)
        val aimed = offsets.applyTo(layout, loose)
        val index = TouchBeamDecoder.PrefixIndex(arrayOf("thd", "the", "ths"))
        // `the`, its `e` tapped a little right and 0.7 rows low, past the row's edge: nearer the centre of `d`.
        val keys = TapOffsets.keysOfLayout(layout)
        val points = "the".flatMap { ch ->
            val i = layout.indexOf(ch)
            val (across, down) = if (ch == 'e') 0.3f to 0.7f else 0f to 0.25f
            listOf(layout.centreX(i) + across * keys.pitchX, layout.centreY(i) + down * keys.pitchY)
        }.toFloatArray()
        fun cost(of: KeyProximityInfo.Layout, word: String) =
            TouchBeamDecoder.decode(points, "thd", index, of, 5).first { it.word == word }.cost
        assertTrue(cost(layout, "the") > cost(layout, "thd"), "at the key centres, the taps read `thd`")
        assertTrue(cost(aimed, "the") < cost(aimed, "thd"), "where this user aims, they read `the`")
    }
}
