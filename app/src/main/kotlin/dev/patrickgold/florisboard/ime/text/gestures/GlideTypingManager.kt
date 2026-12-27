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
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.dictate.field.FieldText
import dev.patrickgold.florisboard.editorInstance
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.keyboard.KeyboardManager
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.keyboardManager
import dev.patrickgold.florisboard.nlpManager
import dev.patrickgold.florisboard.subtypeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.florisboard.lib.kotlin.collectLatestIn

/** The place where a swipe may finish. Only a successful swipe can advance it for the next word. */
internal class GlidePosition(
    private val session: Long,
    val field: KeyboardManager.InternalField? = null,
    private val query: FieldText? = null,
    private val app: EditorContent? = null,
) {
    fun matches(current: GlidePosition, variation: KeyVariation): Boolean {
        if (variation == KeyVariation.PASSWORD || session != current.session || field != current.field) return false
        if (field != null) return query != null && query == current.query
        val before = app ?: return false
        val now = current.app ?: return false
        // The app may have acknowledged our composition without changing the text or cursor.
        return before.selection == now.selection && before.offset == now.offset && before.text == now.text
    }
}

/** Collects points on the main thread and scores copies of each trace on worker threads. */
class GlideTypingManager(context: Context) : GlideTypingGesture.Listener {
    companion object {
        private const val MAX_SUGGESTION_COUNT = 8
    }

    private val prefs by FlorisPreferenceStore
    private val editorInstance by context.editorInstance()
    private val keyboardManager by context.keyboardManager()
    private val nlpManager by context.nlpManager()
    private val subtypeManager by context.subtypeManager()

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var glideTypingClassifier = StatisticalGlideTypingClassifier(context)
    private var lastTime = System.currentTimeMillis()

    init {
        // Turning a personal dictionary on or off also changes which words can be swiped.
        prefs.dictionary.enableFlorisUserDictionary.asFlow().collectLatestIn(scope) { invalidateWordData() }
        prefs.dictionary.enableSystemUserDictionary.asFlow().collectLatestIn(scope) { invalidateWordData() }
    }

    // The next finger can be down before the previous word comes back. Consecutive swipes
    // share their next insertion point. Ordinary typing or a change of field ends the sequence.
    private var writing: Target? = null
    private var stroke: Target? = null
    private var preview: Job? = null

    private fun position(): GlidePosition {
        val session = keyboardManager.glideSession
        val field = keyboardManager.activeInternalField()
        return if (field == null) {
            GlidePosition(session, app = editorInstance.activeContent)
        } else {
            GlidePosition(session, field, keyboardManager.fieldText(field))
        }
    }

    private inner class Target {
        private val info = editorInstance.activeInfo
        private val session = nlpManager.privacyChanges.value
        val subtype = subtypeManager.activeSubtype
        val privateMode = keyboardManager.activeState.isIncognitoMode
        var at = position()
        var tail: Job? = null

        fun matches(): Boolean =
            !info.isRawInputEditor && info === editorInstance.activeInfo &&
                session == nlpManager.privacyChanges.value && subtype == subtypeManager.activeSubtype &&
                privateMode == keyboardManager.activeState.isIncognitoMode &&
                at.matches(position(), keyboardManager.activeState.keyVariation)
    }

    override fun onGlideStart() {
        onGlideCancelled()
    }

    override fun onGlideComplete(data: GlideTypingGesture.Detector.PointerData) {
        stroke?.let { recognize(it, commit = true) }
        stroke = null
        // The worker owns its copy. Start the next stroke with no points from this one.
        glideTypingClassifier.clear()
    }

    override fun onGlideCancelled() {
        stopPreview()
        stroke = null
        glideTypingClassifier.clear()
    }

    private fun stopPreview() {
        preview?.cancel() ?: return
        preview = null
        nlpManager.showGlidePreview(null)
    }

    override fun onGlideAddPoint(point: GlideTypingGesture.Detector.Position) {
        val target = stroke ?: (writing?.takeIf { it.matches() } ?: Target()).also { stroke = it }
        glideTypingClassifier.addGesturePoint(point)

        val time = System.currentTimeMillis()
        if (prefs.glide.showPreview.get() && time - lastTime > prefs.glide.previewRefreshDelay.get()) {
            recognize(target, commit = false)
            lastTime = time
        }
    }

    /** Save the key positions now and build the word index on a worker. */
    fun setLayout(keys: List<TextKey>) {
        if (glideTypingClassifier.updateLayout(keys, subtypeManager.activeSubtype)) {
            warmUp()
        }
    }

    /**
     * Tell the classifier that the vocabulary changed — a personal word was added, edited or removed
     * (issue #263). Without this the index and its pruner are built once per subtype and keep answering from
     * the vocabulary as it was, so a word added without leaving the keyboard could not be swiped.
     *
     * Rebuild off the main thread. Results from the previous dictionary expire with it.
     */
    fun invalidateWordData() {
        glideTypingClassifier.invalidateWordData(subtypeManager.activeSubtype)
        if (glideTypingClassifier.ready) warmUp()
    }

    private fun warmUp() {
        val privateMode = keyboardManager.activeState.isIncognitoMode
        scope.launch { glideTypingClassifier.warmUp(privateMode) }
    }

    /** Score each trace independently but write completed words in the order the user swiped them. */
    private fun recognize(target: Target, commit: Boolean) {
        if (commit) stopPreview() else preview?.cancel()
        if (!glideTypingClassifier.ready || !target.matches()) {
            stopPreview()
            return
        }
        val swipe = glideTypingClassifier.Swipe(MAX_SUGGESTION_COUNT, target.privateMode)
        val previous = target.tail
        val job = scope.launch(Dispatchers.Main) {
            try {
                val words = withContext(Dispatchers.Default) {
                    val results = swipe.suggestions()
                    if (target.privateMode) nlpManager.privateGlideSuggestions(target.subtype, results) else results
                }
                previous?.join()
                if (!swipe.isCurrent || !target.matches()) return@launch

                fun candidate(word: String) = WordSuggestionCandidate(keyboardManager.fixCase(word), confidence = 1.0)
                if (!commit) {
                    nlpManager.showGlidePreview(words.firstOrNull()?.let(::candidate))
                    return@launch
                }
                val word = words.firstOrNull() ?: return@launch
                val alternatives = words.drop(1).map(::candidate)
                if (!keyboardManager.commitGesture(word)) return@launch
                target.at = position()
                nlpManager.showGlideSuggestions(alternatives, inField = target.at.field != null)
            } finally {
                if (commit && target.tail === coroutineContext[Job]) {
                    target.tail = null
                    if (writing === target) writing = null
                }
            }
        }
        if (commit) {
            target.tail = job
            writing = target
        } else {
            preview = job
        }
    }
}
