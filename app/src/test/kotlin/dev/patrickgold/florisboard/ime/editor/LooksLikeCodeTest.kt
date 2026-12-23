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
            "sudo ", "$ ", "nic@home:~/src $ ", "nic@box.example.org:~/src$ ", "if (a != ", "std::", "echo \${", "echo $(",
            "<b>hello</b> ", "<br/> ", "main() ", "print(x);\n", "print(x);",
        )
    }

    @Test
    fun `of the others it takes two`() {
        assertCode(
            "git commit -m --amend ", "ls -l /usr/lib/", "my_file = ", "class=\"title\" id=\"", "{\n  \"name\": ",
            "int size;\nint my_count;\n", "a == b -> ", "tar -x -f ", "x := y >= ", "cd src && ls -l ", "(x) => {\n",
            "[server]\nhost = \"a\"\nname = \"b\"\n", "f(x) + g(y) ",
        )
        assertProse(
            "ls -l ", "my_file is ", "a -> ", "x = ", "it cost {", "see /usr/lib/ for ", "f(x) is ", "cd src && ", "x => ",
        )
    }

    @Test
    fun `a pasted link says nothing about the text around it`() {
        for (link in listOf(
            "https://x.com/someone/status/1801234567890123456?s=46&t=AbCdEfGhIjKlMnOpQrStUv",
            "https://www.reddit.com/r/AskReddit/comments/1abcde/what_is_the_best_thing/?utm_source=share&utm_medium=web2x",
            "https://www.instagram.com/reel/C8abcDEfGhI/?igsh=MXZ4eGw5bnB6aw==",
            "https://www.instagram.com/p/C8abcDEfGhI/?utm_source=ig_web_copy_link&igsh=MzRlODBiNWFlZA==",
            "https://youtu.be/dQw_w9WgXcQ?si=Zk3hYb8cWq1rT5uE&t=42",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s",
            "https://www.google.com/search?q=best+pizza+near+me&oq=best+pizza",
            "https://www.tiktok.com/@user/video/7300000000000000000?is_from_webapp=1&sender_device=pc",
            "https://docs.google.com/document/d/1abc_DEF/edit?usp=sharing",
            "https://www.airbnb.com/rooms/12345678?check_in=2024-07-01&check_out=2024-07-05",
            "www.ebay.com/itm/123456789012?mkcid=16&mkevt=1",
            "youtu.be/dQw_w9WgXcQ?si=Zk3hYb8c&t=42",
        )) {
            assertProse("$link ", "$link\n", "look at this ($link) ", "$link have you seen ")
            assertCode("$link\nsudo ", "my_file = $link\nmy_other ")
        }
        // The keyboard keeps no more than the last 256 characters, which may begin in the middle of a link.
        val cut = "x".repeat(170) + "&utm_source=share&utm_medium=android_app&utm_name=androidcss "
        assertProse((cut + "have you seen what they did to the old house ").takeLast(256))
        assertProse("mail jake_smith@example.com or mia_k@example.org about ")
    }

    @Test
    fun `endings in brackets, lists and names of documents are prose`() {
        assertProse(
            "Please bring your laptop(s) and charger(s) to the ", "Der/die Teilnehmer(in) und die Kolleg(inn)en kommen ",
            "Shopping\n=====\nmilk\n=====\n", "eggs;\nmilk;\nbread and ", "a) the house;\nb) the garden;\nc) ",
            "1 = yes, 2 = no, 3 = ", "perro = dog\ngato = cat\nleche = ", "flour = 200g\nsugar = 100g\nadd ",
            "rent = 1200, food = 300, ", "me && you && the ", "$ 20 for the ", "$ 50 for gas\n$ 20 for ",
            "report_final_v2.pdf and photo_1.jpg for ", "o_O what was that O_o ", "home => work => home then ",
        )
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
