package dev.patrickgold.florisboard.ime.editor

/**
 * Whether Enter does nothing here but break the line, so that the word before it may be corrected: the change is on
 * the screen, and one backspace takes it back. Where Enter sends, searches or runs something, the word would be
 * changed in the instant it leaves.
 *
 * [asksForBreak]: Shift is held, or the line break was picked from Enter's long press. [asKeyPress]: Enter is sent as a
 * key ("Enter as a key press"), which runs a line in a terminal.
 *
 *  - Only in a field that says it holds several lines. Some of one line send when a line break arrives.
 *  - Not on a web page, whatever it declares: a browser turns the line break into a press of the Enter key, and a chat
 *    on the web sends with it.
 *  - Not where the action is to search or go, even beside a flag that says Enter does not run it: the search bar of the
 *    Pixel launcher declares both, and searches (HeliBoard's `AppWorkarounds`). To send beside that flag is the usual
 *    message field, where Enter breaks the line.
 *
 * What an app does with a line break it asked for it does not say; that is for [LineBreakSends] to notice.
 */
internal fun enterOnlyBreaksLine(
    attributes: InputAttributes,
    imeOptions: ImeOptions,
    asksForBreak: Boolean,
    asKeyPress: Boolean,
): Boolean {
    if (asKeyPress || !attributes.flagTextMultiLine || isWebField(attributes)) return false
    return when (imeOptions.action) {
        ImeOptions.Action.SEARCH, ImeOptions.Action.GO -> false
        ImeOptions.Action.NONE, ImeOptions.Action.UNSPECIFIED -> true
        ImeOptions.Action.SEND, ImeOptions.Action.DONE, ImeOptions.Action.NEXT, ImeOptions.Action.PREVIOUS ->
            imeOptions.flagNoEnterAction || asksForBreak
    }
}

/**
 * The apps seen to send on a line break without saying so, as a messenger does whose own setting makes Enter send:
 * its field declares no action, so the keyboard types a line break, and the app takes the text away.
 *
 * That is what gives it away. A field that held at least the line break and reads empty a moment later, before any
 * other key, was sent. The app is remembered for as long as the keyboard's process lives, and the last word is not
 * corrected at Enter there ([enterOnlyBreaksLine]). One message goes out before that is known.
 *
 * An app taken for one wrongly, a checklist that empties one and the same field for each new line, loses only that
 * correction.
 */
internal class LineBreakSends {
    private val apps = HashSet<String>()

    /** The app a line break was just typed in, until the next key or field, and when. */
    private var watched: String? = null
    private var brokenAt = 0L

    /** The keyboard typed a line break into a field of [app] at [now], in milliseconds. */
    fun lineBroken(app: String?, now: Long) {
        watched = app
        brokenAt = now
    }

    /** Another key, or another field: that nothing stands before the cursor is no sign of sending from here on. */
    fun movedOn() {
        watched = null
    }

    /**
     * The field of [app] reported a new state at [now]: started again, or its cursor moved to the start. [readsEmpty]
     * asks the editor, and only while a line break is being watched.
     */
    fun fieldChanged(app: String?, now: Long, readsEmpty: () -> Boolean) {
        val broken = watched ?: return
        if (broken != app || now - brokenAt > WATCH_MS) {
            watched = null
        } else if (readsEmpty()) {
            apps.add(broken)
            watched = null
        }
    }

    /** Whether [app] was seen to send on a line break. */
    fun sendsIn(app: String?): Boolean = app in apps

    private companion object {
        /** An app that sends clears its field at once; what comes later is the user's or the app's own doing. */
        const val WATCH_MS = 1_000L
    }
}
