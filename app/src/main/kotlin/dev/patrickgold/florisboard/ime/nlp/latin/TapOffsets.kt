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

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.pow

/**
 * Where this user's taps land on the keys, learned from the words they keep (keyboards project, phase 8).
 *
 * Every finger misses the centre of a key in its own way, and in much the same way each time. On Google's TSI tap
 * data (16 people), a mean offset per person and group of keys takes away about a quarter of the scatter of their taps.
 * The touch decoder ([TouchBeamDecoder]) and the evidence of a slip ([SlipEvidence]) measure each tap against where
 * a tap on a key is expected: its centre, or, once enough of this user's taps have been learned, its centre moved by
 * the mean offset of its group ([applyTo]). A slip then reads as the key the finger habitually aims at that way. That
 * is the idea of Gboard's personalised touch model, in its simplest form.
 *
 *  - **Groups:** each row of letters split into thirds, left, middle and right: nine on QWERTY. So a rare key
 *    is moved with its neighbours, long before its own taps would show anything. A key's own mean, shrunk towards its
 *    group's, is [CorrectionReaders.Tuning.tapOffsetKeyPrior]'s to try; so far it has gained nothing.
 *  - **Learned from words the user kept:** a word that stood as typed and was not undone, restored or deleted before
 *    the next word ended (`LearningTracker`). Each tap is measured from the centre of the key it produced, which in a
 *    word kept as typed is the key that was meant.
 *  - **Recent taps count more:** each new tap of a profile weighs every earlier one down by a factor that leaves a tap
 *    [CorrectionReaders.Tuning.tapOffsetMemory] taps back with 1/e of its weight.
 *  - **Applied with care:** a group moves its keys once [CorrectionReaders.Tuning.tapOffsetMinTaps] taps' worth of
 *    weight stands behind it, and by at most [CorrectionReaders.Tuning.tapOffsetCap] of a key pitch across and down.
 *  - **One profile per way of holding the phone, arrangement of letters and size of keys,** in key pitches. Keys more
 *    than a tenth larger or smaller (another keyboard height, one-handed mode) get a profile of their own, so going
 *    back finds the old one; [PROFILES_KEPT] are kept, the least recently learned going first. A floating or split
 *    keyboard neither learns nor uses them ([KeyProximityInfo.Layout.adaptable]).
 *
 * Kept on the device beside the learned words (`TapOffsetsStore`), never sent anywhere, and forgotten with them.
 */
internal class TapOffsets {

    /** One way of holding the phone and arrangement of letters, the size its keys had, and what was learned on it. */
    private class Profile(
        val landscape: Boolean,
        val letters: String,
        val pitchX: Float,
        val pitchY: Float,
        /** How many taps it has learned: the clock its weights decay by. */
        var clock: Long,
        val keys: HashMap<Int, Sums>,
        var lastUse: Long,
    )

    /**
     * One key's taps: their offsets from its centre summed, across and down in key pitches, and their weight, each
     * decayed as of the profile's clock reading [at].
     */
    private class Sums(var x: Double, var y: Double, var weight: Double, var at: Long)

    /**
     * The letter keys of one layout: the group of each key, -1 for one that is no letter; how many groups there are;
     * the letters row by row, the name a profile goes by; and the key pitch across and down, in the layout's units.
     */
    class Keys(val groupOf: IntArray, val groups: Int, val letters: String, val pitchX: Float, val pitchY: Float)

    /** What one group of keys has learned, for reports: its letters, its weight, and its mean offset in key pitches. */
    class Group(val letters: String, val weight: Double, val x: Double, val y: Double)

    private val profiles = ArrayList<Profile>()
    private var uses = 0L

    /** Counts every change, so that what was worked out from these offsets can be kept until they change. */
    @Volatile
    var version: Int = 0
        private set

    val isEmpty: Boolean
        @Synchronized get() = profiles.all { it.keys.isEmpty() }

    @Volatile
    private var lastKeys: Pair<KeyProximityInfo.Layout, Keys>? = null

    private class Applied(
        val source: KeyProximityInfo.Layout,
        val tuning: CorrectionReaders.Tuning,
        val version: Int,
        val result: KeyProximityInfo.Layout,
    )

    private var lastApplied: Applied? = null

    /**
     * Learns where the taps of [word] landed: [points] as [TouchTrace.pointsFor] gives them, one per character, on
     * [layout]'s keys. Taps with no position (a character chosen deliberately) and characters that are no letter of
     * the layout are passed over. Returns how many taps were learned.
     */
    @Synchronized
    fun learn(
        word: String,
        points: FloatArray,
        layout: KeyProximityInfo.Layout,
        tuning: CorrectionReaders.Tuning,
    ): Int {
        if (!layout.adaptable || points.size != 2 * word.length) return 0
        val keys = keysOf(layout)
        if (keys.groups == 0) return 0
        val profile = profileFor(layout, keys, learning = true) ?: return 0
        val keep = keepFactor(tuning)
        var learned = 0
        for (i in word.indices) {
            val x = points[2 * i]
            val y = points[2 * i + 1]
            if (x.isNaN() || y.isNaN()) continue
            val key = layout.indexOf(word[i])
            if (key < 0 || keys.groupOf[key] < 0) continue
            val dx = (x - layout.centreX(key)) / keys.pitchX
            val dy = (y - layout.centreY(key)) / keys.pitchY
            // A tap this far from the key it produced is not aiming at it: the layout changed under the word.
            if (abs(dx) > MAX_TAP_OFFSET || abs(dy) > MAX_TAP_OFFSET) continue
            val code = Character.toLowerCase(layout.codeAt(key))
            val sums = profile.keys.getOrPut(code) { Sums(0.0, 0.0, 0.0, profile.clock) }
            val decay = keep.pow((profile.clock - sums.at).toDouble())
            sums.x = sums.x * decay + dx
            sums.y = sums.y * decay + dy
            sums.weight = sums.weight * decay + 1.0
            sums.at = profile.clock
            profile.clock++
            learned++
        }
        if (learned > 0) {
            profile.lastUse = ++uses
            version++
        }
        return learned
    }

    /**
     * [layout] with the taps on each letter key expected where this user's taps on its group land
     * ([KeyProximityInfo.Layout.aimedAt]), or [layout] itself where nothing learned may move a key yet: its profile has
     * not enough taps, or none at all.
     */
    @Synchronized
    fun applyTo(layout: KeyProximityInfo.Layout, tuning: CorrectionReaders.Tuning): KeyProximityInfo.Layout {
        lastApplied?.let { if (it.source === layout && it.tuning === tuning && it.version == version) return it.result }
        val result = aimed(layout, tuning) ?: layout
        lastApplied = Applied(layout, tuning, version, result)
        return result
    }

    private fun aimed(layout: KeyProximityInfo.Layout, tuning: CorrectionReaders.Tuning): KeyProximityInfo.Layout? {
        if (!layout.adaptable) return null
        val keys = keysOf(layout)
        if (keys.groups == 0) return null
        val profile = profileFor(layout, keys, learning = false) ?: return null
        val means = means(profile, layout, keys, tuning)
        val aimXs = FloatArray(layout.size) { layout.centreX(it) }
        val aimYs = FloatArray(layout.size) { layout.centreY(it) }
        var moved = false
        for (index in 0 until layout.size) {
            val mean = means[index] ?: continue
            val dx = (mean.first * tuning.tapOffsetScale).coerceIn(-tuning.tapOffsetCap, tuning.tapOffsetCap)
            val dy = (mean.second * tuning.tapOffsetScale).coerceIn(-tuning.tapOffsetCap, tuning.tapOffsetCap)
            if (dx == 0.0 && dy == 0.0) continue
            aimXs[index] = layout.centreX(index) + (dx * keys.pitchX).toFloat()
            aimYs[index] = layout.centreY(index) + (dy * keys.pitchY).toFloat()
            moved = true
        }
        return if (moved) layout.aimedAt(aimXs, aimYs) else null
    }

    /**
     * Each letter key's learned offset in key pitches, null where its group has fewer than
     * [CorrectionReaders.Tuning.tapOffsetMinTaps] taps' worth of weight: its group's mean, or with a finite
     * [CorrectionReaders.Tuning.tapOffsetKeyPrior], its own taps' mean shrunk towards it by that many taps of the
     * group's.
     */
    private fun means(
        profile: Profile,
        layout: KeyProximityInfo.Layout,
        keys: Keys,
        tuning: CorrectionReaders.Tuning,
    ): Array<Pair<Double, Double>?> {
        val keep = keepFactor(tuning)
        val own = arrayOfNulls<DoubleArray>(layout.size)
        val groupX = DoubleArray(keys.groups)
        val groupY = DoubleArray(keys.groups)
        val groupWeight = DoubleArray(keys.groups)
        for (index in 0 until layout.size) {
            val group = keys.groupOf[index]
            if (group < 0) continue
            val sums = profile.keys[Character.toLowerCase(layout.codeAt(index))] ?: continue
            val decay = keep.pow((profile.clock - sums.at).toDouble())
            val decayed = doubleArrayOf(sums.x * decay, sums.y * decay, sums.weight * decay)
            own[index] = decayed
            groupX[group] += decayed[0]
            groupY[group] += decayed[1]
            groupWeight[group] += decayed[2]
        }
        val prior = tuning.tapOffsetKeyPrior
        return Array(layout.size) { index ->
            val group = keys.groupOf[index]
            if (group < 0 || groupWeight[group] < tuning.tapOffsetMinTaps) return@Array null
            val meanX = groupX[group] / groupWeight[group]
            val meanY = groupY[group] / groupWeight[group]
            val sums = own[index]
            if (prior.isInfinite() || sums == null) {
                meanX to meanY
            } else {
                (sums[0] + prior * meanX) / (sums[2] + prior) to (sums[1] + prior * meanY) / (sums[2] + prior)
            }
        }
    }

    /**
     * The profile for [layout]: the one for its way of holding the phone, its letters and its keys' size, within a
     * tenth, the closest where two are; when [learning], a new one otherwise. Keys of another size — one-handed mode,
     * another keyboard height — get a profile of their own, so going back finds the old one as it was; the least
     * recently learned goes once there are more than [PROFILES_KEPT]. Null when not [learning] and there is none to
     * apply.
     */
    private fun profileFor(layout: KeyProximityInfo.Layout, keys: Keys, learning: Boolean): Profile? {
        val unit = if (layout.unitPx > 0f) layout.unitPx else 1f
        val pitchX = keys.pitchX * unit
        val pitchY = keys.pitchY * unit
        val found = profiles
            .filter {
                it.landscape == layout.landscape && it.letters == keys.letters &&
                    sameSize(it.pitchX, pitchX) && sameSize(it.pitchY, pitchY)
            }
            .minByOrNull { abs(pitchX / it.pitchX - 1f) + abs(pitchY / it.pitchY - 1f) }
        if (found != null || !learning) return found
        val profile = Profile(layout.landscape, keys.letters, pitchX, pitchY, 0L, HashMap(), ++uses)
        profiles.add(profile)
        while (profiles.size > PROFILES_KEPT) profiles.remove(profiles.minBy { it.lastUse })
        return profile
    }

    private fun sameSize(was: Float, now: Float): Boolean = was > 0f && abs(now / was - 1f) <= SIZE_TOLERANCE

    private fun keepFactor(tuning: CorrectionReaders.Tuning): Double =
        1.0 - 1.0 / tuning.tapOffsetMemory.coerceAtLeast(1)

    private fun keysOf(layout: KeyProximityInfo.Layout): Keys {
        lastKeys?.let { (source, keys) -> if (source === layout) return keys }
        return keysOfLayout(layout).also { lastKeys = layout to it }
    }

    /** What each group of [layout]'s letter keys has learned (for reports), in group order. */
    @Synchronized
    fun groups(layout: KeyProximityInfo.Layout, tuning: CorrectionReaders.Tuning): List<Group> {
        val keys = keysOf(layout)
        val profile = profileFor(layout, keys, learning = false) ?: return emptyList()
        val keep = keepFactor(tuning)
        val letters = Array(keys.groups) { StringBuilder() }
        val sums = Array(keys.groups) { DoubleArray(3) }
        for (index in 0 until layout.size) {
            val group = keys.groupOf[index]
            if (group < 0) continue
            val code = Character.toLowerCase(layout.codeAt(index))
            letters[group].appendCodePoint(code)
            val key = profile.keys[code] ?: continue
            val decay = keep.pow((profile.clock - key.at).toDouble())
            sums[group][0] += key.x * decay
            sums[group][1] += key.y * decay
            sums[group][2] += key.weight * decay
        }
        return List(keys.groups) { g ->
            val w = sums[g][2]
            Group(letters[g].toString(), w, if (w > 0.0) sums[g][0] / w else 0.0, if (w > 0.0) sums[g][1] / w else 0.0)
        }
    }

    /** Forgets everything learned: "Forget everything" (`LearnedWordsStore.forgetAll`). */
    @Synchronized
    fun clear() {
        profiles.clear()
        lastApplied = null
        version++
    }

    /** Everything learned, as text for the store's file. */
    @Synchronized
    fun write(): String = Json.encodeToString(
        Stored.serializer(),
        Stored(
            profiles = profiles.map { p ->
                StoredProfile(
                    landscape = p.landscape,
                    letters = p.letters,
                    pitchX = p.pitchX,
                    pitchY = p.pitchY,
                    clock = p.clock,
                    keys = p.keys.map { (code, s) ->
                        StoredKey(String(Character.toChars(code)), s.x, s.y, s.weight, s.at)
                    },
                )
            },
        ),
    )

    /** Replaces everything learned with what [text], written by [write], holds. */
    @Synchronized
    fun read(text: String) {
        val stored = JSON.decodeFromString(Stored.serializer(), text)
        profiles.clear()
        for (p in stored.profiles) {
            val keys = HashMap<Int, Sums>()
            for (k in p.keys) if (k.key.isNotEmpty()) keys[k.key.codePointAt(0)] = Sums(k.x, k.y, k.weight, k.at)
            profiles.add(Profile(p.landscape, p.letters, p.pitchX, p.pitchY, p.clock, keys, ++uses))
        }
        lastApplied = null
        version++
    }

    @Serializable
    private class Stored(val version: Int = 1, val profiles: List<StoredProfile>)

    @Serializable
    private class StoredProfile(
        val landscape: Boolean,
        val letters: String,
        val pitchX: Float,
        val pitchY: Float,
        val clock: Long,
        val keys: List<StoredKey>,
    )

    @Serializable
    private class StoredKey(val key: String, val x: Double, val y: Double, val weight: Double, val at: Long)

    companion object {
        /** Profiles kept, the least recently learned dropped first: the phone held two ways, one-handed, a layout. */
        const val PROFILES_KEPT = 4

        /** How much the keys may change size and still be the same profile's. */
        const val SIZE_TOLERANCE = 0.1f

        /** A tap further than this from the key it produced, across or down, in key pitches, is not learned. */
        const val MAX_TAP_OFFSET = 1.0

        /** Keys whose centres lie closer than this, in key widths, sit in one row. */
        private const val ROW_TOLERANCE = 0.25f

        private val JSON = Json { ignoreUnknownKeys = true }

        /**
         * [layout]'s letter keys in rows, top to bottom, each split into thirds by position, and its key pitch: the
         * commonest distance between neighbours in a row, and between rows.
         */
        fun keysOfLayout(layout: KeyProximityInfo.Layout): Keys {
            val letters = (0 until layout.size).filter { Character.isLetter(layout.codeAt(it)) }
            val groupOf = IntArray(layout.size) { -1 }
            if (letters.isEmpty()) return Keys(groupOf, 0, "", 1f, 1f)
            val rows = ArrayList<MutableList<Int>>()
            for (index in letters.sortedBy { layout.centreY(it) }) {
                val row = rows.lastOrNull()
                if (row != null && abs(layout.centreY(index) - layout.centreY(row.first())) < ROW_TOLERANCE) {
                    row.add(index)
                } else {
                    rows.add(mutableListOf(index))
                }
            }
            val across = ArrayList<Float>()
            for ((r, row) in rows.withIndex()) {
                row.sortBy { layout.centreX(it) }
                for ((k, index) in row.withIndex()) groupOf[index] = r * 3 + 3 * k / row.size
                for (k in 1 until row.size) across.add(layout.centreX(row[k]) - layout.centreX(row[k - 1]))
            }
            val down = (1 until rows.size).map { r ->
                layout.centreY(rows[r].first()) - layout.centreY(rows[r - 1].first())
            }
            val pitchX = median(across) ?: 1f
            val pitchY = median(down) ?: pitchX
            val name = rows.joinToString("|") { row ->
                buildString { for (index in row) appendCodePoint(Character.toLowerCase(layout.codeAt(index))) }
            }
            return Keys(groupOf, rows.size * 3, name, pitchX, pitchY)
        }

        private fun median(values: List<Float>): Float? =
            values.filter { it > 0f }.sorted().takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }
    }
}
