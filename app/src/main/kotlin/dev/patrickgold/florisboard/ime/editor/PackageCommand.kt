package dev.patrickgold.florisboard.ime.editor

/** The first package after an explicit command. A sentence can go on after the name. */
internal object PackageCommand {
    private val tools = setOf(
        "apt", "apt-get", "apk", "dnf", "yum", "zypper", "brew", "snap", "flatpak",
        "cargo", "gem", "conda", "pip", "pip3", "pipx", "pipenv", "poetry", "uv",
        "npm", "pnpm", "yarn", "bun", "composer",
    )
    private val actions = setOf("install", "uninstall", "reinstall", "add", "remove", "update")
    private val shortInstall = setOf("npm", "pnpm", "bun")

    /** `npm i` means `npm install`. */
    fun isShortInstall(before: String): Boolean =
        before.trimEnd(' ', '\t').takeLastWhile { !it.isWhitespace() } in shortInstall

    // Read past switches in commands like `pip install --user pexpect`.
    private inline fun takesName(previous: () -> String): Boolean {
        var action = previous()
        while (action.startsWith('-')) action = previous()
        if (action == "i") return previous() in shortInstall
        return action in actions && previous() in tools
    }

    /** Android can supply the words one by one, in order. */
    fun takesName(words: List<String>, at: Int): Boolean {
        var i = at
        return takesName {
            if (i == 0 || at - i >= 8) return false
            words[--i]
        }
    }

    /** Stay on one line and bound the work even for a long paste into the spell checker. */
    fun takesName(text: CharSequence, start: Int): Boolean {
        if (start < 6) return false
        var i = start
        val limit = maxOf(0, start - 128)
        return takesName {
            if (i <= limit || text[i - 1] !in " \t") return false
            while (i > limit && text[i - 1] in " \t") i--
            val end = i
            while (i > limit && !text[i - 1].isWhitespace()) i--
            if (i == end || i == limit && i > 0 && !text[i - 1].isWhitespace()) return false
            text.substring(i, end)
        }
    }
}
