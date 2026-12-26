package dev.patrickgold.florisboard.ime.editor

/*
 * What a field asks of the keyboard: whether a finished word may be changed there without being asked. The strip
 * offers its suggestions either way, one tap away; only the silent change is decided here.
 *
 * Every rule takes the field as the app describes it and nothing else, so each can be tested with the input types
 * real apps send.
 */

/** How far back [looksLikeCode] reads, which is as far as the keyboard keeps the text in front of the cursor. */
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
 * Links and e-mail addresses, which hold most of the marks below and say nothing about the text around them: a link
 * shared from an app ends in `?s=46&t=...` or `?utm_source=...&utm_medium=...`. Known by a scheme, by `www.`, or by a
 * host with a path behind it (`youtu.be/...`). No address where a shell's prompt goes on behind it (`me@box.net:~$`).
 */
private val ADDRESS = Regex(
    "(?:(?<![A-Za-z0-9+.-])[A-Za-z][A-Za-z0-9+.-]*://|(?<![$WORD])www\\.)\\S+" +
        "|(?<![$WORD/.~@-])(?:[A-Za-z0-9-]+\\.)+[a-z]{2,}/\\S*" +
        "|(?<![$WORD.+-])[$WORD.+-]+@(?:[A-Za-z0-9-]+\\.)+[A-Za-z]{2,}(?![$WORD.:-])",
)

/** What stands for an address once it is taken out: a word like any other. */
private const val ADDRESS_WORD = "x"

/**
 * Marks hardly any prose holds, so that one is enough: a line that starts as a comment, a tag, a script or a command
 * does, or an operator, a call without arguments, a closing tag. No command in `$ 20 for gas`.
 */
private val STRONG_CODE_MARK = Regex(
    "^[ \\t]*(?:#!/|#include\\b|//\\s|/\\*|<!|<\\?|sudo\\s|" +
        "(?:[$WORD.-]+@[$WORD.-]+[$WORD:~/ .-]*)?\\$\\s(?!\\d))" +
        "|!=|::|\\$\\{|\\$\\(|</[A-Za-z]|/>|[$WORD]\\(\\)|\\);[ \\t]*$",
    RegexOption.MULTILINE,
)

/**
 * The marks of [WEAK_CODE_MARK] that count once however often they stand there, since people write whole notes with
 * them: arrows, a list whose lines end in `;`, a list of words with their meaning (`leche = milk`), `me && you`.
 */
private val MARKS_COUNTED_ONCE = setOf("->", "=>", ";", "=", "&&")

/** The endings people put in brackets behind a word: `laptop(s)`, `Kolleg(inn)en`. Everything else is a call. */
private const val BRACKETED_ENDING = "(?:s|es|ies|e|en|n|nen|r|er|in|inn|innen|a|as|os|ne|ed|ing|ly|al)\\)"

/** The kinds of file people name in a message (`report_final_v2.pdf`), and that code is not made of. */
private const val DOCUMENT_ENDING =
    "\\.(?:pdf|jpe?g|png|gif|heic|webp|docx?|xlsx?|pptx?|odt|txt|csv|zip|mp[34]|m4a|wav|mov)(?![$WORD])"

/**
 * Marks that prose holds now and then, so that it takes two: `x(y`, a line that ends in `;` or an opening bracket,
 * `==`, `->`, `=>`, `&&`, `--option`, `-x`, `snake_case`, ` = `, `x="`, a path, `"key":`. A `=` before a quote or a
 * bracket is told from the one between two words by the space it takes with it. No `snake_case` in a word that starts
 * with `@` or `#`, as two handles do not make a message code, nor in the name of a document or in `o_O`. And no `==` in
 * a line drawn with it.
 */
private val WEAK_CODE_MARK = Regex(
    "[$WORD]\\((?=\\S)(?!$BRACKETED_ENDING)" +
        "|;(?=[ \\t]*$)|[\\{\\}\\[][ \\t]*$" +
        "|(?<!=)==(?!=)|<=|>=|[-=]>|&&|\\+=|-=|:=" +
        "|(?<=\\s)--[a-z][$WORD-]*|(?<=\\s)-[A-Za-z](?=\\s)" +
        "|(?<![@#$WORD])(?![$WORD]_[$WORD](?![$WORD]))" +
        "[$WORD]*[A-Za-z0-9]_[A-Za-z0-9][$WORD]*(?![$WORD]|$DOCUMENT_ENDING)" +
        "|(?<=\\s)=\\s(?=[\"'\\[\\{])|(?<=\\s)=(?=\\s)|[$WORD]=[\"'$WORD]" +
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
 *  - And nowhere behind text that reads as code ([looksLikeCode]), nor inside an address, a path or a handle
 *    ([isInsideAddress]).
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
    return fieldAllows && mayChangeUnasked(textBefore)
}

/** The part of that which the text says of itself: all of it in the translate bar, which is no field of the app's. */
internal fun mayChangeUnasked(textBefore: CharSequence): Boolean =
    !isInsideAddress(textBefore) && !looksLikeCode(textBefore)

private val PROSE_BEFORE_SLASH = setOf("and", "or", "either", "this", "that", "yes", "no", "he", "she", "him", "her")

/** The marks that make an address, a path, a handle or a tag of the characters they stand between. */
private const val ADDRESS_MARKS = "/@#_\\=~"

/**
 * A word can be part of a command option, address, path or handle. Look back to the last space
 * for an option, one of [ADDRESS_MARKS] or a leading `www.` (`github.com/meis`, `r/legaladvice`,
 * `@ashanti`, `anna@web-`).
 */
internal fun isInsideAddress(textBefore: CharSequence): Boolean {
    // Common alternatives in prose, but never a path with the same last component.
    if (textBefore.endsWith('/')) {
        val left = textBefore.takeLast(8).dropLast(1).takeLastWhile { !it.isWhitespace() }
        if (left.toString().lowercase() in PROSE_BEFORE_SLASH) return false
    }
    var start = textBefore.length
    while (start > 0 && !textBefore[start - 1].isWhitespace()) {
        start--
        if (textBefore[start] in ADDRESS_MARKS) return true
    }
    return textBefore.startsWith("www.", start, ignoreCase = true) || isLongOption(textBefore, start) ||
        PackageCommand.takesName(textBefore, start)
}

/** A command option such as `--oneline` or `"--no-ff"`, including the part before the word being typed. */
internal fun isLongOption(text: CharSequence, start: Int = 0): Boolean {
    var i = start
    while (i < text.length && text[i] in "\"'([{<“‘") i++
    if (!text.startsWith("--", i)) return false
    // A lone hyphen, a rule of dashes and the break in "wait--what" are ordinary punctuation.
    return i + 2 == text.length || text[i + 2].isLetterOrDigit()
}

/**
 * Whether two taps of Space may write what the user has set them to, with [textBefore] in front of the cursor. The user
 * chose that, so it is no change unasked, and a name or an address of a house takes it like any text. Only what is
 * spelled exactly does not: an e-mail address, a password, a terminal, code. An address bar holds a search by then.
 */
internal fun mayActOnDoubleSpace(
    attributes: InputAttributes,
    packageName: String?,
    textBefore: CharSequence,
): Boolean {
    if (attributes.type != InputAttributes.Type.TEXT || takesExactText(attributes, packageName)) return false
    return when (attributes.variation) {
        InputAttributes.Variation.EMAIL_ADDRESS,
        InputAttributes.Variation.WEB_EMAIL_ADDRESS,
        InputAttributes.Variation.PASSWORD,
        InputAttributes.Variation.VISIBLE_PASSWORD,
        InputAttributes.Variation.WEB_PASSWORD,
        -> false
        else -> !looksLikeCode(textBefore)
    }
}

/** Whether a field's [hint] says that a name the keyboard cannot know goes there ([IDENTIFIER_HINT]). */
private fun namesIdentifier(hint: CharSequence?): Boolean =
    hint != null && hint.length <= FIELD_NAME_MAX_LENGTH && IDENTIFIER_HINT.containsMatchIn(hint)

/**
 * Whether the text in front of a word reads as code: one mark hardly any prose holds, two that prose holds now and
 * then, or a backtick still open. Read from the last [CODE_WINDOW] characters, so that code quoted further up does
 * not count for what is written after it, and with the addresses taken out ([ADDRESS]).
 *
 * Which marks count was settled on real text. True for about 0.1 % of the words of SMS and 0.7 % of those of a
 * programmers' forum, which do quote code, whether links stand between them or not; for 95 % of the words of
 * JavaScript, 80 % of shell scripts and, with its long comments, half of Python. `||` and camel case gave more false
 * alarms than they found.
 */
internal fun looksLikeCode(textBefore: CharSequence): Boolean {
    val text = withoutAddresses(textBefore.takeLast(CODE_WINDOW).toString())
    if (text.isBlank()) return false
    if (STRONG_CODE_MARK.containsMatchIn(text) || opensCodeSpan(text)) return true
    val countedOnce = HashSet<String>()
    var marks = 0
    for (mark in WEAK_CODE_MARK.findAll(text)) {
        if (mark.value in MARKS_COUNTED_ONCE && !countedOnce.add(mark.value)) continue
        marks++
        if (marks == 2) return true
    }
    return false
}

/**
 * [text] with a word in place of each address. As long as [CODE_WINDOW], it may begin in the middle of one, whose end
 * no longer shows what it is, so its first word is left out as well.
 */
private fun withoutAddresses(text: String): String {
    val firstSpace = if (text.length < CODE_WINDOW) -1 else text.indexOfFirst { it.isWhitespace() }
    val whole = if (firstSpace < 0) text else ADDRESS_WORD + text.substring(firstSpace)
    return ADDRESS.replace(whole, ADDRESS_WORD)
}

/** Whether [text] ends inside backticks: three that opened a block of code, or one on its last line. */
private fun opensCodeSpan(text: String): Boolean {
    if ('`' !in text) return false
    val blockMarks = text.split("```").size - 1
    val spanMarks = QUOTING_BACKTICK.findAll(text.substringAfterLast('\n')).count()
    return blockMarks % 2 != 0 || spanMarks % 2 != 0
}
