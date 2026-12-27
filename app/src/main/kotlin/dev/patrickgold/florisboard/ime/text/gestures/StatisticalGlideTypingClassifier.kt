/*
 * Copyright (C) 2025 The FlorisBoard Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.ime.text.gestures

import android.content.Context
import androidx.collection.LruCache
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.nlp.GlideVocabulary
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.nlpManager
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Classifies gestures by comparing them with an "ideal gesture".
 *
 * Check out Étienne Desticourt's excellent write up at https://github.com/AnySoftKeyboard/AnySoftKeyboard/pull/1870
 */
class StatisticalGlideTypingClassifier internal constructor(
    private val loadVocabulary: (Subtype, Boolean) -> GlideVocabulary,
) : GlideTypingClassifier {
    constructor(context: Context) : this({ subtype, privateMode ->
        context.nlpManager().value.glideVocabulary(subtype, privateMode)
    })

    internal constructor(vocabulary: Vocabulary) : this({ subtype, _ ->
        GlideVocabulary(vocabulary.words(subtype)) { word -> vocabulary.frequency(subtype, word) }
    })

    /**
     * Where the words to match a gesture against come from, and how common each one is. The app asks the
     * NLP manager; a test hands in a fixed dictionary, so the classifier can be measured without a device.
     */
    interface Vocabulary {
        fun words(subtype: Subtype): List<String>
        fun frequency(subtype: Subtype, word: String): Double
    }

    private val gesture = Gesture()

    // The Compose keyboard can move a key in place. Keep the geometry and popups the word index
    // actually used, so a worker never reads half the old layout and half the new one.
    private class Layout(val subtype: Subtype, views: List<TextKey>) {
        val keys = views.map { view ->
            TextKey(view.data).apply {
                visibleBounds.applyFrom(view.visibleBounds)
                computedPopups.main = view.computedPopups.main
                computedPopups.relevant.addAll(view.computedPopups.relevant)
            }
        }
        val keyMap = GlideKeyMap(keys, subtype.primaryLocale.base)
        val distanceThresholdSquared = (keys.first().visibleBounds.width / 4).toInt().let { it * it }

        fun matches(views: List<TextKey>, language: Subtype): Boolean {
            if (language != subtype || keys.size != views.size) return false
            return keys.indices.all { i ->
                val key = keys[i]
                val view = views[i]
                val old = key.visibleBounds
                val now = view.visibleBounds
                key.glideCode() == view.glideCode() && old.left == now.left && old.top == now.top &&
                    old.right == now.right && old.bottom == now.bottom &&
                    keyMap.samePopupLetters(key, view)
            }
        }
    }

    // Keep the two word lists separate from the start. Filtering after ranking lets personal
    // words push public ones off the list, even if the personal spellings themselves never show.
    private class Dictionaries(load: (Boolean) -> GlideVocabulary) {
        val ordinary by lazy { load(false) }
        val incognito by lazy { load(true) }
    }

    private class Index(val vocabulary: GlideVocabulary, layout: Layout) {
        val pruner = Pruner(PRUNING_LENGTH_THRESHOLD, vocabulary.words, layout.keyMap)
    }

    private class Model(val layout: Layout, val dictionaries: Dictionaries) {
        private val ordinary by lazy { Index(dictionaries.ordinary, layout) }
        private val incognito by lazy { Index(dictionaries.incognito, layout) }
        val results = LruCache<Pair<Gesture, Int>, List<String>>(SUGGESTION_CACHE_SIZE)
        fun index(privateMode: Boolean) = if (privateMode) incognito else ordinary
    }

    private var layout: Layout? = null
    private val models = LruCache<Subtype, Model>(PRUNER_CACHE_SIZE)

    @Volatile
    private var active: Model? = null
    val ready: Boolean get() = active != null

    companion object {
        /**
         * Describes the allowed length variance in a gesture. If a gesture is too long or too short, it is immediately
         * discarded to save cycles.
         */
        private const val PRUNING_LENGTH_THRESHOLD = 8.42

        /**
         * describes the number of points to sample a gesture at, i.e the resolution.
         */
        private const val SAMPLING_POINTS: Int = 200

        /**
         * Standard deviation of the distribution of distances between the shapes of two gestures
         * representing the same word. It's expressed for normalized gestures and is therefore
         * independent of the keyboard or key size.
         */
        private const val SHAPE_STD = 22.08f

        /**
         * Standard deviation of the distribution of distances between the locations of two gestures
         * representing the same word. It's expressed as a factor of key radius as it's applied to
         * un-normalized gestures and is therefore dependent on the size of the keys/keyboard.
         */
        private const val LOCATION_STD = 0.5109f

        /**
         * This is a very small cache that caches suggestions, so that they aren't recalculated e.g when releasing
         * a pointer when the suggestions were already calculated. Avoids a lot of micro pauses.
         */
        private const val SUGGESTION_CACHE_SIZE = 5

        /**
         * For multiple subtypes, the pruner is cached.
         */
        private const val PRUNER_CACHE_SIZE = 5
    }

    override fun addGesturePoint(position: GlideTypingGesture.Detector.Position) {
        if (!gesture.isEmpty) {
            val dx = gesture.getLastX() - position.x
            val dy = gesture.getLastY() - position.y

            if (dx * dx + dy * dy > (active?.layout?.distanceThresholdSquared ?: 0)) {
                gesture.addPoint(position.x, position.y)
            }
        } else {
            gesture.addPoint(position.x, position.y)
        }
    }

    override fun setLayout(keyViews: List<TextKey>, subtype: Subtype) {
        updateLayout(keyViews, subtype)
    }

    /** Capture the keys on the UI thread. Reading words and indexing them can wait for a worker. */
    internal fun updateLayout(keyViews: List<TextKey>, subtype: Subtype): Boolean {
        if (keyViews.isEmpty() || active?.layout?.matches(keyViews, subtype) == true) return false
        synchronized(this) {
            val cached = models.get(subtype)?.layout
            layout = if (cached != null && cached.matches(keyViews, subtype)) cached else Layout(subtype, keyViews)
            setWordData(subtype)
        }
        return true
    }

    @Synchronized
    override fun setWordData(subtype: Subtype) {
        val current = layout
        active = if (current == null || current.subtype != subtype) null else {
            val cached = models.get(subtype)
            if (cached != null && cached.layout === current) cached else {
                val words = cached?.dictionaries ?: Dictionaries { privateMode -> loadVocabulary(subtype, privateMode) }
                Model(current, words).also { models.put(subtype, it) }
            }
        }
    }

    @Synchronized
    override fun invalidateWordData(subtype: Subtype) {
        models.evictAll()
        setWordData(subtype)
    }

    /** A swipe arriving during warmup shares the same index. Neither operation holds the layout lock. */
    internal fun warmUp(privateMode: Boolean) {
        active?.index(privateMode)
    }

    override fun initGestureFromPointerData(pointerData: GlideTypingGesture.Detector.PointerData) {
        for (position in pointerData.positions) {
            addGesturePoint(position)
        }
    }

    /** Capture points before a preview goes to a worker or the next swipe starts. */
    internal inner class Swipe(private val limit: Int, private val privateMode: Boolean = false) {
        private val model = active
        private val trace = gesture.clone()
        val isCurrent get() = model != null && model === active

        fun suggestions(): List<String> {
            val captured = model ?: return emptyList()
            if (trace.isEmpty || limit <= 0) return emptyList()
            // Never save a private trace in the results cache, or look it up among earlier swipes.
            if (privateMode) return score(captured, trace, limit, privateMode = true)
            val key = trace to limit
            return captured.results.get(key) ?: score(captured, trace, limit, privateMode = false).also {
                captured.results.put(key, it)
            }
        }
    }

    override fun getSuggestions(maxSuggestionCount: Int, gestureCompleted: Boolean): List<String> =
        Swipe(maxSuggestionCount).suggestions()

    private fun score(model: Model, gesture: Gesture, maxSuggestionCount: Int, privateMode: Boolean): List<String> {
        val keys = model.layout.keys
        val keyMap = model.layout.keyMap
        val index = model.index(privateMode)
        val pruner = index.pruner
        val vocabulary = index.vocabulary
        val candidates = arrayListOf<String>()
        val candidateWeights = arrayListOf<Float>()
        val key = keys.firstOrNull() ?: return listOf()
        val radius = min(key.visibleBounds.height, key.visibleBounds.width)
        var remainingWords = pruner.pruneByExtremities(gesture, keys)
        val userGesture = gesture.resample(SAMPLING_POINTS)
        val normalizedUserGesture: Gesture = userGesture.normalizeByBoxSide()
        remainingWords = pruner.pruneByLength(gesture, remainingWords, keyMap, keys)

        for (word in remainingWords) {
            // A word has one ideal path per way of swiping it (a doubled letter with or without its loop, a
            // long-press letter through each key that offers it); it is as good as the best of them, and is
            // ranked once — ranking every path separately let a worse path of a word stay in the list below
            // its better one.
            var bestMatch = 0.0f
            for (idealGesture in Gesture.generateIdealGestures(word, keyMap)) {
                val wordGesture = idealGesture.resample(SAMPLING_POINTS)
                val normalizedGesture: Gesture = wordGesture.normalizeByBoxSide()
                val shapeDistance = calcShapeDistance(normalizedGesture, normalizedUserGesture)
                val locationDistance = calcLocationDistance(wordGesture, userGesture)
                val shapeProbability = calcGaussianProbability(shapeDistance, 0.0f, SHAPE_STD)
                val locationProbability = calcGaussianProbability(locationDistance, 0.0f, LOCATION_STD * radius)
                bestMatch = max(bestMatch, shapeProbability * locationProbability)
            }
            val frequency = 255f * vocabulary.frequency(word).toFloat()
            val confidence = 1.0f / (bestMatch * frequency)

            var candidateDistanceSortedIndex = 0
            while (candidateDistanceSortedIndex < candidateWeights.size
                && candidateWeights[candidateDistanceSortedIndex] <= confidence
            ) {
                candidateDistanceSortedIndex++
            }
            if (candidateDistanceSortedIndex < maxSuggestionCount) {
                candidateWeights.add(candidateDistanceSortedIndex, confidence)
                candidates.add(candidateDistanceSortedIndex, word)
                if (candidateWeights.size > maxSuggestionCount) {
                    candidateWeights.removeAt(maxSuggestionCount)
                    candidates.removeAt(maxSuggestionCount)
                }
            }
        }

        return candidates
    }

    override fun clear() {
        gesture.clear()
    }

    private fun calcLocationDistance(gesture1: Gesture, gesture2: Gesture): Float {
        var totalDistance = 0.0f
        for (i in 0 until SAMPLING_POINTS) {
            val x1 = gesture1.getX(i)
            val x2 = gesture2.getX(i)
            val y1 = gesture1.getY(i)
            val y2 = gesture2.getY(i)
            val distance = abs(x1 - x2) + abs(y1 - y2)
            totalDistance += distance
        }
        return totalDistance / SAMPLING_POINTS / 2
    }

    private fun calcGaussianProbability(value: Float, mean: Float, standardDeviation: Float): Float {
        val factor = 1.0 / (standardDeviation * sqrt(2 * PI))
        val exponent = ((value - mean) / standardDeviation).toDouble().pow(2.0)
        val probability = factor * exp(-1.0 / 2 * exponent)
        return probability.toFloat()
    }

    private fun calcShapeDistance(gesture1: Gesture, gesture2: Gesture): Float {
        var distance: Float
        var totalDistance = 0.0f
        for (i in 0 until SAMPLING_POINTS) {
            val x1 = gesture1.getX(i)
            val x2 = gesture2.getX(i)
            val y1 = gesture1.getY(i)
            val y2 = gesture2.getY(i)
            distance = Gesture.distance(x1, y1, x2, y2)
            totalDistance += distance
        }
        return totalDistance
    }

    class Pruner(
        /**
         * The length difference between a user gesture and a word gesture above which a word will
         * be pruned.
         */
        private val lengthThreshold: Double,
        words: List<String>,
        keyMap: GlideKeyMap,
    ) {

        /** A tree that provides fast access to words based on their first and last letter.  */
        private val wordTree = Collections.synchronizedMap(HashMap<Pair<Int, Int>, ArrayList<String>>())

        /**
         * Finds the words whose start and end letter are closest to the start and end points of the
         * user gesture.
         *
         * @param userGesture The current user gesture.
         * @param keys The keys on the keyboard.
         * @return A list of likely words.
         */
        fun pruneByExtremities(
            userGesture: Gesture,
            keys: Iterable<TextKey>,
        ): ArrayList<String> {
            // A word whose first or last letter has more than one key is filed under each of them, and two of
            // those keys can both be among the closest — it is still one candidate.
            val remainingWords = LinkedHashSet<String>()
            val startX = userGesture.getFirstX()
            val startY = userGesture.getFirstY()
            val endX = userGesture.getLastX()
            val endY = userGesture.getLastY()
            val startKeys = findNClosestKeys(startX, startY, 2, keys)
            val endKeys = findNClosestKeys(endX, endY, 2, keys)
            for (startKey in startKeys) {
                for (endKey in endKeys) {
                    val keyPair = Pair(startKey, endKey)
                    val wordsForKeys = synchronized(wordTree) { wordTree[keyPair] }
                    if (wordsForKeys != null) {
                        remainingWords.addAll(wordsForKeys)
                    }
                }
            }
            return ArrayList(remainingWords)
        }

        /**
         * Finds the words whose ideal gesture length is within a certain threshold of the user
         * gesture's length.
         *
         * @param userGesture The current user gesture.
         * @param words A list of words to consider.
         * @return A list of words that remained after pruning the input list by length.
         */
        fun pruneByLength(
            userGesture: Gesture,
            words: ArrayList<String>,
            keyMap: GlideKeyMap,
            keys: List<TextKey>,
        ): ArrayList<String> {
            val remainingWords = ArrayList<String>()

            val key = keys.firstOrNull() ?: return arrayListOf()
            val radius = min(key.visibleBounds.height, key.visibleBounds.width)
            val userLength = userGesture.getLength()
            for (word in words) {
                // Kept once if any way of swiping it is about as long as the swipe. It used to be added once per
                // path that passed, and measured against the length of the first path only.
                if (idealLengths(word, keyMap).any { abs(userLength - it) < lengthThreshold * radius }) {
                    remainingWords.add(word)
                }
            }
            return remainingWords
        }

        private val cachedIdealLengths = ConcurrentHashMap<String, FloatArray>()
        private fun idealLengths(word: String, keyMap: GlideKeyMap): FloatArray {
            return cachedIdealLengths.getOrPut(word) {
                Gesture.generateIdealGestures(word, keyMap).map { it.getLength() }.toFloatArray()
            }
        }

        companion object {
            /**
             * Finds a chosen number of keys closest to a given point on the keyboard.
             *
             * @param x X coordinate of the point.
             * @param y Y coordinate of the point.
             * @param n The number of keys to return.
             * @param keys The keys of the keyboard.
             * @return A list of the n closest keys.
             */
            private fun findNClosestKeys(
                x: Float, y: Float, n: Int, keys: Iterable<TextKey>
            ): Iterable<Int> {
                val keyDistances = HashMap<TextKey, Float>()
                for (key in keys) {
                    val visibleBoundsCenter = key.visibleBounds.center
                    val distance = Gesture.distance(
                        visibleBoundsCenter.x,
                        visibleBoundsCenter.y,
                        x,
                        y
                    )
                    keyDistances[key] = distance
                }

                return keyDistances.entries.sortedWith { c1, c2 -> c1.value.compareTo(c2.value) }.take(n)
                    .map { it.key.glideCode() }
            }
        }

        init {
            synchronized(wordTree) {
                for (word in words) {
                    if (word.isEmpty()) continue
                    // Under every key its first and last letter can be swiped from — the same keys its ideal path
                    // starts and ends on (issue #426). This used to strip the accent instead, so `állatkert` sat
                    // under `a` while its swipe starts on `á`, and a word ending in `ß` or `ł` sat nowhere.
                    // [GlideKeyMap] lower-cases, so a capitalised noun is filed like any other word (issue #127).
                    for (first in keyMap.keysFor(word.first())) {
                        for (last in keyMap.keysFor(word.last())) {
                            wordTree.getOrPut(first.glideCode() to last.glideCode()) { arrayListOf() }.add(word)
                        }
                    }
                }
            }
        }
    }

    class Gesture(
        private val xs: FloatArray = FloatArray(MAX_SIZE),
        private val ys: FloatArray = FloatArray(MAX_SIZE),
        private var size: Int = 0,
    ) {
        companion object {
            // TODO: Find out optimal max size
            private const val MAX_SIZE = 500

            /**
             * At most this many ways of swiping one word are scored. Only a letter offered by more than one key
             * multiplies them — Hungarian `ő` through `o` or `ö` (issue #426) — so this bounds the rare word with
             * four of them; such a word is then tried with each letter through its first key, and through its
             * second, rather than every mixture.
             */
            private const val MAX_KEY_PATHS = 8

            fun generateIdealGestures(word: String, keyMap: GlideKeyMap): List<Gesture> {
                // A letter this layout cannot type is left out of the path, as the finger leaves it out.
                val letters = ArrayList<Char>(word.length)
                val options = ArrayList<List<TextKey>>(word.length)
                for (c in word) {
                    val keys = keyMap.keysFor(c)
                    if (keys.isEmpty()) continue
                    letters.add(Character.toLowerCase(c))
                    options.add(keys)
                }
                if (options.all { it.size == 1 }) {
                    return idealGesturesAlong(letters, options.map { it[0] })
                }
                val combinations = options.fold(1) { n, keys -> (n * keys.size).coerceAtMost(MAX_KEY_PATHS + 1) }
                val paths = if (combinations <= MAX_KEY_PATHS) {
                    options.fold(listOf(emptyList<TextKey>())) { paths, keys ->
                        paths.flatMap { path -> keys.map { path + it } }
                    }
                } else {
                    (0 until options.maxOf { it.size }).map { j -> options.map { it[min(j, it.size - 1)] } }
                }
                return paths.flatMap { idealGesturesAlong(letters, it) }
            }

            /**
             * The path through [keys], the key for each of [letters]; and a second one with a loop on every doubled
             * letter, if the word has any.
             */
            private fun idealGesturesAlong(letters: List<Char>, keys: List<TextKey>): List<Gesture> {
                val idealGesture = Gesture()
                val idealGestureWithLoops = Gesture()
                var previousLetter = '\u0000'
                var hasLoops = false

                // Add points for each key
                for (i in letters.indices) {
                    val lc = letters[i]
                    val key = keys[i]
                    val visibleBoundsCenter = key.visibleBounds.center

                    // We adda little loop on  the key for duplicate letters
                    // so that we can differentiate words like pool and poll, lull and lul, etc...
                    if (previousLetter == lc) {
                        // bottom right
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x + key.visibleBounds.width / 4.0f,
                            visibleBoundsCenter.y + key.visibleBounds.height / 4.0f
                        )
                        // top right
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x + key.visibleBounds.width / 4.0f,
                            visibleBoundsCenter.y - key.visibleBounds.height / 4.0f
                        )
                        // top left
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x - key.visibleBounds.width / 4.0f,
                            visibleBoundsCenter.y - key.visibleBounds.height / 4.0f
                        )
                        // bottom left
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x - key.visibleBounds.width / 4.0f,
                            visibleBoundsCenter.y + key.visibleBounds.height / 4.0f
                        )
                        hasLoops = true

                        idealGesture.addPoint(
                            visibleBoundsCenter.x,
                            visibleBoundsCenter.y
                        )
                    } else {
                        idealGesture.addPoint(
                            visibleBoundsCenter.x,
                            visibleBoundsCenter.y
                        )
                        idealGestureWithLoops.addPoint(
                            visibleBoundsCenter.x,
                            visibleBoundsCenter.y
                        )
                    }
                    previousLetter = lc
                }
                return when (hasLoops) {
                    true -> listOf(idealGesture, idealGestureWithLoops)
                    false -> listOf(idealGesture)
                }
            }

            fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float {
                return sqrt((x1 - x2).pow(2) + (y1 - y2).pow(2))
            }
        }

        val isEmpty: Boolean
            get() = size == 0

        fun addPoint(x: Float, y: Float) {
            if (size >= MAX_SIZE) {
                return
            }
            xs[size] = x
            ys[size] = y
            size += 1
        }

        /**
         * Resamples the gesture into a new gesture with the chosen number of points by oversampling
         * it.
         *
         * @param numPoints The number of points that the new gesture will have. Must be superior to
         * the number of points in the current gesture.
         * @return An oversampled copy of the gesture.
         */
        fun resample(numPoints: Int): Gesture {
            val interpointDistance = (getLength() / numPoints)
            val resampledGesture = Gesture()
            resampledGesture.addPoint(xs[0], ys[0])
            var lastX = xs[0]
            var lastY = ys[0]
            var newX: Float
            var newY: Float
            var cumulativeError = 0.0f

            // otherwise nothing happens if size is only 1:
            if (this.size == 1) {
                for (i in 0 until SAMPLING_POINTS) {
                    resampledGesture.addPoint(xs[0], ys[0])
                }
            }

            for (i in 0 until size - 1) {
                // We calculate the unit vector from the two points we're between in the actual
                // gesture
                var dx = xs[i + 1] - xs[i]
                var dy = ys[i + 1] - ys[i]
                val norm = sqrt(dx.pow(2.0f) + dy.pow(2.0f))
                dx /= norm
                dy /= norm

                // The number of evenly sampled points that fit between the two actual points
                var numNewPoints = norm / interpointDistance

                // The number of point that'd fit between the two actual points is often not round,
                // which means we'll get an increasingly large error as we resample the gesture
                // and round down that number. To compensate for this we keep track of the error
                // and add additional points when it gets too large.
                cumulativeError += numNewPoints - numNewPoints.toInt()
                if (cumulativeError > 1) {
                    numNewPoints = (numNewPoints.toInt() + cumulativeError.toInt()).toFloat()
                    cumulativeError %= 1
                }
                for (j in 0 until numNewPoints.toInt()) {
                    newX = lastX + dx * interpointDistance
                    newY = lastY + dy * interpointDistance
                    lastX = newX
                    lastY = newY
                    resampledGesture.addPoint(newX, newY)
                }
            }
            return resampledGesture
        }

        fun normalizeByBoxSide(): Gesture {
            val normalizedGesture = Gesture()

            var maxX = -1.0f
            var maxY = -1.0f
            var minX = 10000.0f
            var minY = 10000.0f

            for (i in 0 until size) {
                maxX = max(xs[i], maxX)
                maxY = max(ys[i], maxY)
                minX = min(xs[i], minX)
                minY = min(ys[i], minY)
            }

            val width = maxX - minX
            val height = maxY - minY
            val longestSide = max(max(width, height), 0.00001f)

            val centroidX = (width / 2 + minX) / longestSide
            val centroidY = (height / 2 + minY) / longestSide

            for (i in 0 until size) {
                val x = xs[i] / longestSide - centroidX
                val y = ys[i] / longestSide - centroidY
                normalizedGesture.addPoint(x, y)
            }

            return normalizedGesture
        }

        fun getFirstX(): Float = xs.getOrElse(0) { 0f }
        fun getFirstY(): Float = ys.getOrElse(0) { 0f }
        fun getLastX(): Float = xs.getOrElse(size - 1) { 0f }
        fun getLastY(): Float = ys.getOrElse(size - 1) { 0f }

        fun getLength(): Float {
            var length = 0f
            for (i in 1 until size) {
                val previousX = xs[i - 1]
                val previousY = ys[i - 1]
                val currentX = xs[i]
                val currentY = ys[i]
                length += distance(previousX, previousY, currentX, currentY)
            }

            return length
        }

        fun clear() {
            this.size = 0
        }

        fun getX(i: Int): Float = xs.getOrElse(i) { 0f }
        fun getY(i: Int): Float = ys.getOrElse(i) { 0f }

        fun clone(): Gesture {
            return Gesture(xs.clone(), ys.clone(), size)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Gesture

            if (this.size != other.size) return false

            for (i in 0 until size) {
                if (xs[i] != other.xs[i] || ys[i] != other.ys[i]) return false
            }

            return true
        }

        override fun hashCode(): Int {
            // Equal gestures may reuse different buffers. Include only active points and treat -0f as 0f.
            var result = size
            for (i in 0 until size) {
                result = 31 * result + (xs[i] + 0f).hashCode()
                result = 31 * result + (ys[i] + 0f).hashCode()
            }
            return result
        }
    }
}
