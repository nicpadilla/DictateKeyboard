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

import androidx.core.content.FileProvider

/**
 * Hands the phone trial's typing log to the share sheet (keyboards project, phase 11), from the folder
 * `res/xml/trial_log_paths.xml` names and no other. A class of its own, so that its manifest entry cannot merge with
 * another provider's; declared by the benchmark build alone.
 */
class TrialLogFileProvider : FileProvider()
