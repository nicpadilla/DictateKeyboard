package dev.patrickgold.florisboard.ime.nlp.latin

/** The next word can settle a phrase even when both spellings are common words. */
internal object PhraseContext {
    private val afterRight = setOf(
        "arm", "ear", "elbow", "eye", "foot", "hand", "knee", "leg", "shoulder", "shoe", "sock", "wrist",
        "side", "thumb", "finger", "ankle", "hip", "heel", "pocket", "taillight",
    )
    private val afterWelcome = setOf("bag", "email", "gift", "letter", "message", "pack", "packet", "speech")

    private val descriptions = setOf(
        "right", "left", "great", "new", "true", "official", "real", "big", "little", "long", "small", "old",
        "best", "cold", "warm", "sweet", "high", "younger", "older", "heavy", "happy", "thick", "light",
        "wonderful", "unfair", "loud", "beautiful", "terrible", "perfect", "important", "hard", "deep", "free",
        "entire", "full", "strong", "wide", "famous", "blue", "hot", "amazing", "simple", "dark", "busy",
        "sharp", "young", "horrible", "huge",
    )
    private val peopleDescriptions = setOf(
        "sick", "wrong", "safe", "late", "smart", "lost", "good", "fine", "rich",
    )
    private val afterOnly = setOf("chance", "choice", "friend", "source", "purpose", "problem", "option", "question")
    private val afterTrue = setOf("colors", "colours", "worth", "intentions", "purpose", "warmth", "significance")
    private val afterGoodOrBad = setOf("name", "points", "side", "habits", "habit", "ones", "reputation")
    private val standAlone = setOf(
        "money", "love", "way", "news", "time", "work", "weather", "practice", "purpose", "use", "fun", "luck",
        "quality", "wine", "life", "today", "school", "business", "outside", "inside", "wonder", "improvement",
        "people", "things", "stuff", "exercise",
    )

    /** "It's true that" can stand. In "its true value" the last word usually follows an article or an owner. */
    fun possessive(first: String, before: String, middle: String, last: String, pairs: NgramCounts): Boolean {
        // "Its bark is loud" has its own verb. Keep "what it's doing is odd" and "it's weird isn't it".
        val verb = last in formsOfBe || last == "has" || last == "will" || last == "does"
        if (first == "it's" && verb && middle != "one" && middle != "only") {
            if (likelyNoun(middle, pairs)) return true
            if (middle != "what" && middle != "who" && '\'' !in last &&
                (before.isBlank() || before.trimEnd().last() in ".!?")
            ) return true
        }
        when (middle) {
            "true" -> if (last in afterTrue) return true
            "only" -> return last in afterOnly
            "good", "bad" -> if (last in afterGoodOrBad) return true
            "working" -> return last == "hours" || last == "conditions"
            "helping" -> return last == "hand"
            "sitting" -> return last == "room"
            "sleeping" -> return last == "bag" || last == "bags"
            "living" -> return last == "room"
            "left", "right" -> if (last in afterRight) return true
            "welcome" -> return last in afterWelcome
            "very" -> return last == "own" || last == "first" || last == "best" || last == "last"
            "running" -> return last == "shoes" || last == "shoe" || last == "shorts" || last == "club" ||
                last == "costs" || last == "form"
            "driving" -> return last == "test" || last == "license" || last == "licence" || last == "lessons"
            "writing" -> return last == "style" || last == "skills" || last == "desk" || last == "rules"
            "typing" -> return last == "speed" || last == "skills"
            "half", "younger", "older" -> if (last == "sister" || last == "brother") return true
        }
        if (middle !in descriptions && !(first == "you're" && middle in peopleDescriptions)) return false
        if (last in standAlone && !(first == "you're" && (last == "work" || last == "school"))) return false
        return likelyNoun(last, pairs)
    }

    private val determiners = setOf(
        "the", "this", "that", "these", "those", "a", "an", "my", "his", "her", "your", "its", "our", "their",
    )

    /** Check a second choice against the words on both sides of a typo that Space already corrected. */
    fun supportsChange(previous: String?, written: String, other: String, next: String, pairs: NgramCounts): Boolean {
        // "this beach" and "the beach" both work, even when only one pair has a count.
        if (written in determiners && other in determiners) return false
        // "you were hesitant" need not become "you are hesitant" just because it is less common.
        if (written in formsOfBe && other in formsOfBe || written in perfect && other in perfect) return false
        // A common pair like "forgive me" must not break "have forgiven me".
        if ((previous in perfect || previous?.endsWith("'ve") == true) &&
            Contractions.isParticiple(written) && !Contractions.isParticiple(other)
        ) return false
        if (pairs.countOf("$other $next") == 0L) return false
        // "every patient" is common, but it breaks "being very patient".
        return previous == null || pairs.countOf("$previous $written") == 0L || pairs.countOf("$previous $other") > 0L
    }

    private val beforeDescription = setOf(
        "am", "be", "been", "being", "i'm", "it's", "you're", "they're", "we're", "he's", "she's",
        "feel", "felt", "feels", "look", "looks", "looked", "seem", "seemed", "seems",
    )
    private val beforeWell = setOf("it", "them", "him", "her", "me", "us", "you", "did", "doing", "does", "not")
    private val adjectiveEndings = listOf("ous", "able", "ible", "ful", "less", "ive", "ish", "ent", "ant", "ic")

    /** Both "evry" and "veery" are one slip away from either word. */
    fun veryOrEvery(previous: String?, written: String, next: String, pairs: NgramCounts): String? {
        val very = pairs.countOf("very $next")
        val every = pairs.countOf("every $next")
        val beforeVery = previous?.let { pairs.countOf("$it very") } ?: 0
        val beforeEvery = previous?.let { pairs.countOf("$it every") } ?: 0
        if (written == "very") {
            // Keep "the very first" and "is very user-friendly".
            if (previous in determiners || beforeVery > beforeEvery) return null
            if (every >= 20 && every >= 16 * very) return "every"
            // "Every dog" can begin a sentence even if the exact pair has no count.
            if (previous == null && very == 0L && likelyNoun(next, pairs) &&
                pairs.countOf("a $next") + pairs.countOf("an $next") >= 20 &&
                pairs.countOf("your $next") + pairs.countOf("their $next") + pairs.countOf("this $next") > 0
            ) return "every"
            return null
        }
        if (written != "every" || previous == null) return null
        // "Very quickly" has "very quick" too. Leave "every early spring" alone.
        if (next == "often" || next == "much" ||
            next.endsWith("ly") && very >= 10 && every == 0L && pairs.countOf("very ${next.dropLast(2)}") > 0
        ) return "very"
        if (next == "well" && (previous in beforeWell || pairs.countOf("$previous well") > 0L)) return "very"
        if ((previous == "the" || previous == "a") && every == 0L) return "very"
        // "Every good deed" is fine. "I am very good" has support on both sides.
        if (previous in formsOfBe || previous in beforeDescription) {
            if (very > 16 * every || every == 0L && describes(previous, next, pairs)) return "very"
            return null
        }
        if (beforeVery <= beforeEvery) return null
        if (every == 0L && very >= 12 && !likelyNoun(next, pairs)) return "very"
        if (beforeEvery == 0L && very >= 20 && very >= 16 * every) return "very"
        return null
    }

    private fun describes(previous: String, word: String, pairs: NgramCounts): Boolean {
        if (word in predicates || word in descriptions || word in degrees) return true
        if (likelyNoun(word, pairs)) return false
        return pairs.countOf("$previous $word") > 0L || pairs.countOf("is $word") + pairs.countOf("are $word") > 0L ||
            word.length > 4 && adjectiveEndings.any { word.endsWith(it) }
    }

    private fun likelyNoun(word: String, pairs: NgramCounts): Boolean {
        val count = pairs.countOf("the $word")
        if (count < 7 * (pairs.countOf("is $word") + pairs.countOf("are $word") + pairs.countOf("very $word"))) {
            return false
        }
        val indefinite = pairs.countOf("a $word") + pairs.countOf("an $word")
        if (count < 20) return indefinite >= 100
        return indefinite + pairs.countOf("your $word") + pairs.countOf("their $word") > 0
    }

    // "It's to hot" but "go to Hot Springs" and "the key is to work".
    val degrees = setOf(
        "hot", "cold", "expensive", "cheap", "loud", "quiet", "small", "big", "heavy", "early", "late",
        "slow", "fast", "dark", "bright", "tall", "short", "far", "hard", "easy", "busy", "tired",
    )

    private val owners = setOf(
        "house", "car", "dog", "cat", "family", "phone", "address", "money", "job", "team", "school",
        "website", "decision", "idea", "opinion", "apartment",
    )
    private val pluralOwners = setOf("parents", "kids", "children", "friends", "names", "cars", "dogs", "cats")
    private val takesObject = setOf(
        "saw", "see", "visit", "visited", "met", "like", "love", "lost", "sold", "bought", "found", "forgot",
        "borrowed", "called", "know", "remember", "took", "left", "read", "checked", "stole",
    )
    private val takesClause = setOf(
        "think", "thinks", "thought", "said", "say", "says", "sure", "hope", "guess", "because", "if", "maybe",
        "that", "know", "knew", "knows", "when", "while", "though", "whether", "believe", "believes", "why",
        "what", "where", "how", "unless", "wish", "suppose", "wonder", "seems", "but", "until", "since",
        "mean", "means", "admit", "admitted",
    )
    private val predicates = setOf("ready", "late", "busy", "happy", "tired", "sorry", "wrong", "hungry", "asleep")
    val formsOfBe = setOf("is", "are", "was", "were", "isn't", "aren't", "wasn't", "weren't")
    private val amounts = setOf(
        "a", "an", "any", "anything", "anyone", "anybody", "anywhere", "something", "someone", "somebody",
        "nothing", "nobody", "no", "enough", "many", "much",
    )
    private val modals = setOf("will", "would", "may", "must", "could", "might", "should", "can", "won't", "can't")
    private val perfect = setOf("has", "have", "had", "hasn't", "haven't", "hadn't")
    private val singular = setOf("is", "was", "has", "looks", "seems", "isn't", "wasn't", "does", "doesn't")
    private val plural = setOf("are", "were", "have", "look", "seem", "aren't", "weren't", "do", "don't")
    private val actions = setOf(
        "going", "trying", "planning", "starting", "looking", "waiting", "working", "talking", "coming",
        "doing", "having", "getting", "making", "taking", "leaving", "living", "thinking", "playing", "running",
        "saying", "asking", "supposed", "allowed", "expected", "able", "likely", "about", "willing", "afraid",
        "glad", "sure", "interested", "excited", "hoping", "traveling", "moving", "staying",
    )
    private val complements = setOf(
        "to", "for", "with", "of", "on", "in", "at", "about", "from", "a", "an", "the", "their", "this", "that",
        "my", "your", "me", "you", "him", "her", "us", "them", "it", "now", "again", "together", "here", "there",
        "well", "fine",
    )

    private val times = setOf(
        "last", "next", "every", "first", "long", "many", "only", "very", "most", "two", "three", "time", "days",
    )

    private val singularSubjects = setOf("he", "she", "it")
    private val haveSubjects = setOf("you", "i", "we", "they")
    private val pastOnly = setOf("did", "didn't", "saw", "stole", "went", "wrote", "knew", "took", "gave", "spoke")
    private val bareVerbs = setOf(
        "do", "like", "want", "wish", "need", "say", "think", "decide", "tell", "choose", "go", "get",
        "see", "feel", "prefer", "take", "find", "pick", "ask", "use", "intend", "believe", "act",
        "look", "vote", "love", "call", "mean", "try", "hear", "eat", "wear", "buy", "make", "meet",
    )

    /** "Whatve" can be short for "whatever" as well as "what've". Only revisit the keyboard's own guess. */
    fun endsInEver(first: String, second: String, last: String?, pairs: NgramCounts): Boolean {
        if (last != null) {
            if (second in haveSubjects) {
                // "what've you done" but "whatever you do". Avoid verbs like "put" that work both ways.
                return last in bareVerbs || last in modals || last in formsOfBe || last == "have" || last == "haven't" ||
                    last == "don't" || last in pastOnly
            }
            return first == "how've" && (last in haveSubjects || last in singularSubjects) &&
                (second in degrees || second in states || second in descriptions || second == "often" || second == "many" ||
                    pairs.countOf("very $second") >= 100)
        }
        if (second in singularSubjects || second in modals || second in formsOfBe) return true
        if (second == "has" || second == "does" || second == "doesn't") return true
        if (second in pastOnly || first == "how've" && second == "much") return true
        if (second == "i'm" || second == "you're" || second == "they're" || second == "we're") return true
        // "Whoever wants" and "whatever happens", but "what've changes cost" and "how've shows changed".
        if (first == "how've" || second.length < 3 || !second.endsWith('s')) return false
        if (pairs.countOf("the $second") > 0 || pairs.countOf("my $second") > 0) return false
        val singularUse = pairs.countOf("he $second") + pairs.countOf("she $second") + pairs.countOf("it $second")
        return singularUse >= 12 && singularUse > 8 * pairs.countOf("have $second")
    }

    // A change to "there" after the middle word would prevent "they're too short" or "their will to live".
    fun waitForThird(before: List<String>, next: String?): Boolean = next in modals ||
        (before == WordChance.SENTENCE_START || before.lastOrNull() in takesClause) && when (next) {
            "too", "in", "on", "at", "with", "a", "an", "from" -> true
            else -> false
        }

    private val beforePlace = setOf(
        "be", "been", "being", "live", "lives", "lived", "stay", "stayed", "stand", "stood", "sit", "sat",
        "go", "goes", "going", "went", "gone", "get", "gets", "got", "getting", "come", "came", "back", "over",
    )
    private val directions = setOf(
        "by", "for", "in", "at", "on", "with", "to", "before", "after", "until", "from", "since",
    )
    private val whenOrHow = setOf(
        "again", "now", "then", "early", "late", "soon", "alone", "anyway", "anymore", "today", "tomorrow", "yesterday",
    )
    private val timeUnits = setOf("night", "morning", "evening", "week", "weekend", "month", "year", "summer", "winter")

    // Require evidence on both sides. A noun absent after "their" can still follow "the" and "your",
    // as "keys" does. Skip times and actions: "by there last night", "the book they're reading".
    private fun takesPossessive(previous: String, noun: String, pairs: NgramCounts): Boolean {
        if (previous.isEmpty() || noun in times || noun in whenOrHow || noun == "need" || noun.endsWith("ing")) {
            return false
        }
        val owned = pairs.countOf("$previous their")
        if (owned == 0L || owned < 4 * maxOf(pairs.countOf("$previous there"), pairs.countOf("$previous they"))) {
            return false
        }
        if (pairs.countOf("there $noun") > 0 || pairs.countOf("they're $noun") > 0) return false
        return pairs.countOf("their $noun") > 0 || pairs.countOf("the $noun") > 0 &&
            (pairs.countOf("your $noun") > 0 || pairs.countOf("my $noun") > 0 || pairs.countOf("our $noun") > 0)
    }

    private val motion = setOf(
        "going", "coming", "heading", "leaving", "driving", "flying", "walking", "traveling", "moving", "returning",
    )
    private val destinations = setOf(
        "home", "back", "out", "away", "over", "abroad", "outside", "off", "soon", "tonight", "tomorrow", "today",
    )
    private val toInfinitive = setOf(
        "told", "asked", "tempted", "determined", "forced", "required", "prepared", "hesitant", "eager", "invited",
    )
    private val states = setOf(
        "alive", "dead", "awake", "late", "afraid", "angry", "asleep", "bored", "hungry", "nervous", "scared",
        "married", "sick", "tired", "upset", "happy", "sad", "sorry", "busy", "better", "worse", "lonely",
    )
    private val inAState = setOf("danger", "love", "trouble", "pain", "charge", "custody", "quarantine")
    private val transitive = setOf(
        "telling", "helping", "watching", "wearing", "using", "eating", "reading", "selling", "sending",
        "bringing", "paying", "showing", "buying", "playing", "fixing", "holding", "giving", "calling", "doing",
    )
    private val objects = setOf(
        "a", "an", "the", "my", "our", "their", "his", "your", "its", "it", "them", "us", "me", "him", "her",
        "you", "something", "anything", "everything", "nothing", "themselves", "this", "that",
    )

    private fun describingPeople(typed: String, middle: String, last: String, pairs: NgramCounts): Boolean = when {
        // Keep noun phrases such as "their going away party" and "their coming of age".
        typed == "their" && middle == "going" && last == "away" -> false
        typed == "their" && middle == "coming" && last == "out" -> false
        last == "of" && (middle == "coming" || middle == "taking") -> false
        middle in motion && last in destinations -> true
        last == "to" && middle in toInfinitive -> true
        middle in transitive && last in objects -> true
        (middle == "getting" || middle == "feeling" || middle == "still") && last in states -> true
        middle == "running" && last == "out" -> true
        middle == "doing" && (last == "ok" || last == "okay") -> true
        typed == "their" && middle == "in" && last in inAState -> true
        else -> when (middle) {
            "very", "too", "so", "really", "still", "both", "all", "just", "already" ->
                (typed != "their" || middle != "very") && last != "own" && last != "best" && last !in times &&
                    (last in actions || last in predicates || last in degrees || pairs.countOf("very $last") > 0)
            "in", "on", "at", "with", "from" -> typed == "their" && (last == "a" || last == "the" || last == "their")
            "a" -> typed == "their" && (last == "team" || last == "couple" || last == "family" || last == "group")
            else -> (middle in actions || middle in predicates) && last in complements
        }
    }

    private val sentencePredicates = setOf(
        "innocent", "sleepy", "rich", "exhausted", "lost", "safe", "depressed", "excited", "drunk",
        "pleased", "cute", "smart", "unhappy", "gone", "shy", "crazy", "confused", "fine", "stupid",
        "good", "bad", "great", "here", "together", "away", "serious", "incorrect", "mistaken",
    )
    private val modifiers = setOf("very", "really", "so", "too", "still", "both", "all", "quite", "always", "already")
    private val likeAfter = setOf(
        "look", "looks", "looked", "seem", "seems", "seemed", "sound", "sounds", "sounded", "feel", "felt",
    )
    private val tell = setOf("tell", "tells", "told")
    private val listeners = setOf("me", "us", "him", "her", "you", "them")

    private val personal = setOf(
        "funny", "kind", "nice", "mean", "clever", "lucky", "gorgeous", "awesome", "talented", "brilliant",
        "ugly", "lying", "single", "correct", "lovely", "handsome", "sweet", "pretty", "welcome", "ill",
        "guilty", "joking", "jealous", "poor", "honest",
    )
    private val descriptionsAtEnd = setOf(
        "old", "young", "weak", "strong", "reliable", "weird", "famous", "perfect", "strange", "adorable",
        "amazing", "beautiful", "new", "awful", "boring", "wonderful", "excellent",
    )
    private val moreClauses = setOf(
        "glad", "afraid", "hopefully", "perhaps", "convinced", "assume", "hear", "heard", "claim", "suspect",
    )

    private fun followsClauseOpener(previous: String?, prior: String?) = previous in takesClause ||
        previous == "like" && prior in likeAfter || prior in tell && previous in listeners

    private fun predicate(word: String, previous: String?, be: String, pairs: NgramCounts): Boolean {
        if (previous == "know" && (word == "planning" || word == "thinking")) return false
        if (word in states || word in predicates || word in sentencePredicates || word in degrees) return true
        if (word in actions && pairs.countOf("their $word") == 0L) return true
        return pairs.countOf("very $word") > 0 && pairs.countOf("$be $word") > 0 &&
            pairs.countOf("their $word") == 0L && pairs.countOf("your $word") == 0L
    }

    /** "Their busy." has a predicate. "Their busy schedule" has an owner. */
    fun atSentenceEnd(typed: String, before: String, next: String, last: String?, pairs: NgramCounts): String? {
        if (typed != "their" && typed != "there" || last != null && next !in modifiers) return null
        val left = before.substringAfterLast('\n').trimEnd()
        val previous = left.substringAfterLast(' ').lowercase()
        if (left.isNotEmpty() && left.last() !in ".!?" &&
            !followsClauseOpener(previous, left.substringBeforeLast(' ', "").substringAfterLast(' ').lowercase())
        ) return null
        return "they're".takeIf { predicate(last ?: next, previous, "are", pairs) }
    }

    /** Only when a sentence ends. "I think your late." no longer has room for "your late flight". */
    fun endsWithContraction(
        plain: String, context: ApostrophePairs.Context, pairs: NgramCounts, index: LowerIndex,
    ): Boolean {
        val previous = context.l1
        if (!ApostrophePairs.startsClause(context) && previous !in moreClauses &&
            !followsClauseOpener(previous, context.l2)
        ) return false
        if (context.r2 != null && context.r1 !in modifiers) return false
        val word = context.r2 ?: context.r1 ?: return false
        if (word == "home" || word == "back" || word == "fine" || word == "right") {
            return word != "home" && previous != "know" && previous != "knew" && previous != "knows"
        }
        if (word in descriptionsAtEnd || plain == "your" && word in personal ||
            plain == "its" && (ApostrophePairs.isWeather(word) || word == "true")
        ) return true
        val be = if (plain == "its") "is" else "are"
        if (predicate(word, previous, be, pairs)) return true
        // An ending alone can also belong to a name or a noun ("your speed", "your bloodshed").
        if (word.length < 6 || index.canonical[word] != word || pairs.countOf("the $word") > 0 ||
            pairs.countOf("$plain $word") > 0
        ) return false
        if (word.endsWith("ous") || word.endsWith("less")) return true
        if (!word.endsWith("ed") || word.endsWith("eed")) return false
        val stem = word.dropLast(2)
        return stem in index.freq || word.dropLast(1) in index.freq ||
            stem.endsWith('i') && stem.dropLast(1) + "y" in index.freq ||
            stem.last() == stem[stem.lastIndex - 1] && stem.dropLast(1) in index.freq
    }

    /** Read "their going to" as a clause after "I think", but keep it after "I remember". */
    fun theirForm(typed: String, before: String, next: String, last: String?, pairs: NgramCounts): String? {
        val left = before.substringAfterLast('\n').trimEnd()
        val previous = left.substringAfterLast(' ').lowercase()
        val clause = left.isEmpty() || left.last() in ".!?" || previous in takesClause
        val strongNoun = next in owners || next in pluralOwners
        val wanted = when {
            // "What they’re doing" is a clause. "I remember their doing it" can be a noun phrase.
            last == null && previous == "what" && (next == "doing" || next == "saying") -> "they're"
            last == null && previous == "how" && (next == "doing" || next == "feeling") -> "they're"
            last == null && previous == "where" && (next == "going" || next == "staying") -> "they're"
            // "Are there any", but "are their parents". Wait for "be" in "there will be".
            last == null && previous in formsOfBe && (next in amounts || next == "not") -> "there"
            last == null && next in formsOfBe -> "there"
            (last == "be" || last == "come") && next in modals || last == "been" && next in perfect -> "there"
            last == "to" && (next == "seems" || next == "appears") -> "there"
            last == null && (previous in beforePlace || previous in formsOfBe) && next in directions -> "there"
            last == null && previous in beforePlace && next in whenOrHow -> "there"
            previous in beforePlace && (next == "last" || next == "next") && last in timeUnits -> "there"
            clause && last == null && (next == "not" || next == "asleep" || typed == "there" && next in predicates) ->
                "they're"
            clause && last != null && describingPeople(typed, next, last, pairs) -> "they're"
            // A noun may also describe people ("they're friends"). Require an object or its own verb.
            typed == "their" -> return null
            last == null && next == "own" -> "their"
            last == null && typed == "there" && previous in takesObject && strongNoun -> "their"
            last == null && takesPossessive(previous, next, pairs) -> "their"
            clause && (next in owners && last in singular || next in pluralOwners && last in plural) -> "their"
            clause && (last in singular || last in plural) && pairs.countOf("their $next") > 0 &&
                pairs.countOf("there $next") == 0L -> "their"
            else -> return null
        }
        return wanted.takeUnless { it == typed }
    }
}
