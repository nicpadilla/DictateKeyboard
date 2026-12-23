package dev.patrickgold.florisboard.ime.editor

/*
 * What a field asks of the keyboard: whether a finished word may be changed there without being asked. The strip
 * offers its suggestions either way, one tap away; only the silent change is decided here.
 *
 * Every rule takes the field as the app describes it and nothing else, so each can be tested with the input types
 * real apps send.
 */

/** How far back [looksLikeCode] reads. */
private const val CODE_WINDOW = 256

/** The longest hint that is read as the name of a field; a longer one is a sentence. */
private const val FIELD_NAME_MAX_LENGTH = 40

/**
 * Terminals and code editors whose text box looks like any other to the keyboard: a plain multi-line field, or the
 * text line some terminals offer beside the terminal itself. The text gives code away once some stands there
 * ([looksLikeCode]), but a first command (`umount`) carries no sign at all.
 *
 * A short fixed list and no setting: an app on it only ever has the keyboard do less.
 */
private val CODE_APPS = setOf(
    "com.aide.ui",
    "com.blacksquircle.ui",
    "com.foxdebug.acode",
    "com.foxdebug.acodefree",
    "com.itsaky.androidide",
    "com.rhmsoft.code",
    "com.rk.xededitor",
    "com.server.auditor.ssh.client", // Termius
    "com.sonelli.juicessh",
    "com.termux",
    "io.spck",
    "io.spck.editor.node",
    "jackpal.androidterm",
    "org.connectbot",
    "org.qpython.qpy",
    "org.qpython.qpy3",
    "ru.iiec.cxxdroid",
    "ru.iiec.jvdroid",
    "ru.iiec.pydroid3",
)

/** What a field for a name the keyboard cannot know is called, in English and German, as whole words of its hint. */
private val IDENTIFIER_HINT = Regex(
    "(?<![\\p{L}\\p{N}])(?:" +
        "user ?name|user id|login|nickname|e-?mail|url|website|host|hostname|server|promo code|coupon|voucher|" +
        "iban|license plate|serial number|" +
        "benutzername|nutzername|anmeldename|webseite|gutscheincode|kennzeichen" +
        ")(?![\\p{L}\\p{N}])",
    RegexOption.IGNORE_CASE,
)

// The patterns below are read by ICU on a phone and by Java's own engine in a test. Both agree on them because every
// brace is escaped, no character class starts with a colon and a word's characters are spelled out: `\w` holds the
// letters of every script for one of them and only ASCII for the other.
private const val WORD = "A-Za-z0-9_"

/**
 * Marks hardly any prose holds, so that one is enough: a line that starts as a comment, a tag, a script or a command
 * does, or an operator, a call without arguments, a closing tag.
 */
private val STRONG_CODE_MARK = Regex(
    "^[ \\t]*(?:#!/|#include\\b|//\\s|/\\*|<!|<\\?|sudo\\s|(?:[$WORD.-]+@[$WORD.-]+[$WORD:~/ .-]*)?\\$\\s)" +
        "|&&|!=|=>|::|\\$\\{|\\$\\(|</[A-Za-z]|/>|[$WORD]\\(\\)|\\);[ \\t]*$",
    RegexOption.MULTILINE,
)

/** The arrow, a mark of [WEAK_CODE_MARK] that counts once however often it stands there: people draw with it. */
private const val ARROW = "->"

/**
 * Marks that prose holds now and then, so that it takes two: `x(y`, a line that ends in `;` or an opening bracket,
 * `==`, `->`, `--option`, `-x`, `snake_case`, ` = `, `x="`, a path, `"key":`. No `snake_case` in a word that starts
 * with `@` or `#`: two handles do not make a message code.
 */
private val WEAK_CODE_MARK = Regex(
    "[$WORD]\\((?=\\S)" +
        "|[;\\{\\}\\[][ \\t]*$" +
        "|==|<=|>=|$ARROW|\\+=|-=|:=" +
        "|(?<=\\s)--[a-z][$WORD-]*|(?<=\\s)-[A-Za-z](?=\\s)" +
        "|(?<![@#$WORD])[$WORD]*[A-Za-z0-9]_[A-Za-z0-9][$WORD]*" +
        "|(?<=\\s)=(?=\\s)|[$WORD]=[\"'$WORD]" +
        "|(?<!\\S)(?:~|\\.{1,2})?/[$WORD.]+/" +
        "|\"[$WORD-]+\"\\s*:",
    RegexOption.MULTILINE,
)

/** A backtick that opens or closes something, and not one written for an apostrophe inside a word (`don`t`). */
private val QUOTING_BACKTICK = Regex("^`|(?<=[\\s(\\[\\{\"])`|`(?![A-Za-z])")

/**
 * Whether this is a field of a web page. A browser says so with the web variation, except released versions of
 * Firefox and its forks, which only set IME_MULTI_LINE (HeliBoard's `AppWorkarounds`), a flag next to no app of its
 * own sets.
 */
internal fun isWebField(attributes: InputAttributes): Boolean {
    if (attributes.type != InputAttributes.Type.TEXT) return false
    return when (attributes.variation) {
        InputAttributes.Variation.WEB_EDIT_TEXT -> true
        InputAttributes.Variation.NORMAL -> attributes.flagTextImeMultiLine && !attributes.flagTextMultiLine
        else -> false
    }
}

/** Whether the app [packageName] is a terminal or a code editor that does not tell the keyboard so ([CODE_APPS]). */
internal fun isCodeApp(packageName: String?): Boolean = packageName in CODE_APPS

/**
 * Whether this field is for code or other exact text: a code editor, or a field of a web page that switched
 * autocorrect off, as the terminals and code editors on the web do. Nothing is added there that was not typed, the
 * space after a mark included. (Chrome leaves the flag out for search boxes as well, which costs a search nothing.)
 */
internal fun takesExactText(attributes: InputAttributes, packageName: String?): Boolean =
    isCodeApp(packageName) || isWebField(attributes) && !attributes.flagTextAutoCorrect

/**
 * Whether the keyboard may change a finished word unasked in this field. [textBefore] is the text in front of that
 * word, [hint] what the empty field says it is for.
 *
 *  - Never where the app asked for no text (a terminal), in an e-mail address, a person's name, a postal address or a
 *    filter, nor in a code editor. The autocorrect flag proves nothing for names and addresses: Flutter sets it on
 *    them by default.
 *  - A web page decides itself: browsers pass on a page's `autocorrect=off` by leaving the flag out.
 *  - An address bar is a search from the first space on, and is corrected from there on.
 *  - A native field without the flag is corrected all the same, because many a field for prose forgets it. Except on
 *    one line where the app completes the text from a list of its own (recipients, stations, tags), or where its hint
 *    names something no word list knows (a user name, a voucher).
 *  - And nowhere behind text that reads as code ([looksLikeCode]).
 */
internal fun mayChangeUnasked(
    attributes: InputAttributes,
    packageName: String?,
    hint: CharSequence?,
    textBefore: CharSequence,
): Boolean {
    if (attributes.type != InputAttributes.Type.TEXT || isCodeApp(packageName)) return false
    val fieldAllows = when (attributes.variation) {
        InputAttributes.Variation.EMAIL_ADDRESS,
        InputAttributes.Variation.WEB_EMAIL_ADDRESS,
        InputAttributes.Variation.PERSON_NAME,
        InputAttributes.Variation.POSTAL_ADDRESS,
        InputAttributes.Variation.PHONETIC,
        InputAttributes.Variation.FILTER,
        InputAttributes.Variation.PASSWORD,
        InputAttributes.Variation.VISIBLE_PASSWORD,
        InputAttributes.Variation.WEB_PASSWORD,
        -> false
        InputAttributes.Variation.URI -> textBefore.any { it.isWhitespace() }
        else -> when {
            attributes.flagTextAutoCorrect -> true
            isWebField(attributes) -> false
            attributes.variation != InputAttributes.Variation.NORMAL || attributes.flagTextMultiLine -> true
            else -> !attributes.flagTextAutoComplete && !namesIdentifier(hint)
        }
    }
    return fieldAllows && !looksLikeCode(textBefore)
}

/** Whether a field's [hint] says that a name the keyboard cannot know goes there ([IDENTIFIER_HINT]). */
private fun namesIdentifier(hint: CharSequence?): Boolean =
    hint != null && hint.length <= FIELD_NAME_MAX_LENGTH && IDENTIFIER_HINT.containsMatchIn(hint)

/**
 * Whether the text in front of a word reads as code: one mark hardly any prose holds, two that prose holds now and
 * then, or a backtick still open. Read from the last [CODE_WINDOW] characters, so that code quoted further up does
 * not count for what is written after it.
 *
 * Which marks count was settled on real text. True for about 0.1 % of the words of SMS and tweets and 0.7 % of those
 * of a programmers' forum, which do quote code; for nearly 80 % of the words of Python and shell scripts and 95 % of
 * JavaScript. `||` and camel case gave more false alarms than they found.
 */
internal fun looksLikeCode(textBefore: CharSequence): Boolean {
    val text = textBefore.takeLast(CODE_WINDOW).toString()
    if (text.isBlank()) return false
    if (STRONG_CODE_MARK.containsMatchIn(text) || opensCodeSpan(text)) return true
    var marks = 0
    var arrowCounted = false
    for (mark in WEAK_CODE_MARK.findAll(text)) {
        if (mark.value == ARROW) {
            if (arrowCounted) continue
            arrowCounted = true
        }
        marks++
        if (marks == 2) return true
    }
    return false
}

/** Whether [text] ends inside backticks: three that opened a block of code, or one on its last line. */
private fun opensCodeSpan(text: String): Boolean {
    if ('`' !in text) return false
    val blockMarks = text.split("```").size - 1
    val spanMarks = QUOTING_BACKTICK.findAll(text.substringAfterLast('\n')).count()
    return blockMarks % 2 != 0 || spanMarks % 2 != 0
}
