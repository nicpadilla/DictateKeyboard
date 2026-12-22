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

/**
 * How much evidence autocorrect wants before it replaces a word **without being asked** (issue #295).
 *
 * Every level offers the same suggestions in the strip; they differ only in when one is swapped in
 * silently, and a stricter level swaps in only part of what a looser one does. The evidence depends on the
 * language. In English it is how far the correction leads every other reading of the word, its frequency,
 * the words before it and the taps weighed together ([CorrectionReaders.Tuning.threshold], keyboards project,
 * phase 3). In every other language, and for the user's own words in English, it is how close the fingers
 * landed to the correction's keys ([AutoCommitGate.allows]). See both for the measured trade-offs.
 */
enum class AutoCorrectStrength {
    /** Only a correction that is plainly the word meant. */
    CAUTIOUS,

    /** The default: everyday typos are fixed, deliberate unusual spellings are left alone. */
    BALANCED,

    /** Also corrections that are less certain, at the price of occasionally rewriting a word that was meant. */
    AGGRESSIVE;
}
