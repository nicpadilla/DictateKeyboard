package dev.patrickgold.florisboard.ime.editor

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LooksLikeCodeTest {
    private fun assertCode(vararg texts: String) {
        for (text in texts) assertTrue(looksLikeCode(text), text)
    }

    private fun assertProse(vararg texts: String) {
        for (text in texts) assertFalse(looksLikeCode(text), text)
    }

    @Test
    fun `one mark that hardly any prose holds is enough`() {
        assertCode(
            "#!/bin/sh\n", "// the ", "  // the ", "/* the ", "<!-- the ", "<?php ", "#include ",
            "sudo ", "$ ", "nic@home:~/src $ ", "cd src && ", "if (a != ", "x => ", "std::", "echo \${", "echo $(",
            "<b>hello</b> ", "<br/> ", "main() ", "print(x);\n", "print(x);",
        )
    }

    @Test
    fun `of the others it takes two`() {
        assertCode(
            "git commit -m --amend ", "ls -l /usr/lib/", "my_file = ", "class=\"title\" id=\"", "{\n  \"name\": ",
            "int size;\nint count;\n", "a == b -> ", "tar -x -f ", "x := y >= ",
        )
        assertProse("ls -l ", "my_file is ", "a -> ", "x = ", "it cost {", "see /usr/lib/ for ", "f(x) is ")
    }

    @Test
    fun `an open backtick is code until it closes`() {
        assertCode("run `", "run `git ", "see (`", "```\nfoo ", "```kotlin\nval ")
        assertProse("run `git status` and ", "```\nfoo\n```\nand then ", "```\n`\n```\n")
        // Written for an apostrophe, as some phones and people do.
        assertProse("I don`t ", "I can`t and won`t say it`s ")
        // Only the line it stands on.
        assertProse("the ` key\nis ")
    }

    @Test
    fun `everyday writing is no code`() {
        assertProse(
            "", "   ", "I went to the ", "yes and/or ", "about 50% of ", "that was fun :-) ", "e.g. this = that ",
            "Dinner at 8; bring wine ", "Day=No and ", "love you <3 ", "*sighs* ", "- milk\n- bread\n- ",
            "call me @ 5 ", "#throwback to ", "thanks @some_name and @other_name for ", "#my_day #your_day ",
            "(Fast); How to ", "A -> B -> C -> ", "https://example.com/a/b is ", "it's 5 > 3 ", "$20 for ",
            "Mum & Dad ", "R&D is ",
        )
    }

    @Test
    fun `only the last stretch of the text is read`() {
        val prose = "and then we went on to the next town ".repeat(8)
        assertCode("sudo rm\n")
        assertProse("sudo rm\n$prose")
    }
}
