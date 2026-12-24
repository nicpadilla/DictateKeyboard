#!/usr/bin/env python3
"""
What pack_tables.py writes of small tables, byte by byte, and what it refuses. That the packs of the real tables answer
as the tables do, read by the keyboard's own reader, is PackedTablesTest's to say.

    python -m unittest test_pack_tables      (from tools/glide-dict; standard library only)
"""
import contextlib
import io
import os
import struct
import tempfile
import unittest

import pack_tables
from pack_tables import (EDGE, NEVER_CODE, SYMBOLS, Refused, arpa, corrections, counted, letter_costs, listed,
                         pack_apostrophes, pack_context, pack_fixes, pack_words, thousandths)


class Sections:
    """Reads a pack back, section by section."""

    def __init__(self, data):
        self.data, self.at = bytes(data), 5

    def take(self, code, n):
        values = struct.unpack_from(f"<{n}{code}", self.data, self.at)
        self.at += struct.calcsize(f"<{n}{code}")
        return list(values)

    def strings(self):
        n, = self.take("i", 1)
        lengths = self.take("B", n)
        return [b"".join(self.take("c", length)).decode("latin-1") for length in lengths]

    def rows(self, n):
        lengths = self.take("H", n)
        return [self.take("H", length) for length in lengths]


class Words(unittest.TestCase):
    LIST = {"the": 255, "Paris": 200, "an": 200, "iPhone": 200, "été": 7}

    def test_layout(self):
        data = pack_words("xx.json", self.LIST)
        self.assertEqual(b"KBT1W", bytes(data[:5]))
        pack = Sections(data)
        self.assertEqual(["an", "iphone", "paris", "the", "été"], pack.strings())
        self.assertEqual([200, 200, 200, 255, 7], pack.take("B", 5))
        self.assertEqual([1, 2, 0, 0, 0], pack.take("H", 5), "the place among the words of the same frequency")
        self.assertEqual([0, 2, 1, 0, 0], pack.take("B", 5))
        self.assertEqual(["iPhone"], pack.strings())
        self.assertEqual(["theparisnoé"], pack.strings(), "the letters, in the order they are met in")
        self.assertEqual(letter_costs(["an", "iphone", "paris", "the"]), pack.take("B", SYMBOLS ** 3))
        self.assertEqual(len(data), pack.at)

    def test_letters_that_often_follow_each_other_cost_less(self):
        costs = letter_costs(["the", "then", "them", "tea", "l'été", ""])
        t, h, e, z = (ord(c) - ord("a") for c in "thez")
        after = lambda one, two, three: costs[(one * SYMBOLS + two) * SYMBOLS + three]
        self.assertLess(after(EDGE, EDGE, t), after(EDGE, EDGE, h), "how words begin")
        self.assertLess(after(EDGE, t, h), after(EDGE, t, e))
        self.assertLess(after(t, h, e), after(t, h, z))
        self.assertLess(after(z, h, e), after(z, h, z), "a pair never seen counts as the shorter one")
        # Nothing counted: every letter is as likely as any other, ln 27 in twelfths.
        self.assertEqual([40] * SYMBOLS ** 3, letter_costs([]))

    def test_refused(self):
        for words, why in (
            ({"an": 1, "the": 2}, "order of its frequencies"),
            ({"may": 9, "May": 8}, "listed twice"),
            ({"œuvre": 9}, "outside latin-1"),
            ({"µ": 9}, "micro sign"),
            ({"the": 256}, "does not fit"),
            ({"a" * 256: 9}, "does not fit"),
        ):
            with self.subTest(why), self.assertRaisesRegex(Refused, why):
                pack_words("xx.json", words)


class Context(unittest.TestCase):
    PAIRS = "b a\t3\na b\t5\na a\t7\n"
    TOTALS = "a\t70000\na b\t9\nb a\t4\n"

    def test_layout_whatever_the_order_of_the_lines(self):
        data = pack_context(counted(self.PAIRS), counted("a b é\t2\na b a\t6\n"), counted(self.TOTALS))
        self.assertEqual(b"KBT1C", bytes(data[:5]))
        pack = Sections(data)
        self.assertEqual(["a", "b", "é".encode().decode("latin-1")], pack.strings())
        self.assertEqual([70000, 0, 0], pack.take("i", 3))
        self.assertEqual([[0, 1], [0], []], pack.rows(3), "what follows a word")
        self.assertEqual([7, 5, 3], pack.take("i", 3))
        self.assertEqual([[1], [0], []], pack.rows(3), "the histories of two words")
        self.assertEqual([9, 4], pack.take("i", 2))
        self.assertEqual([[0, 2], []], pack.rows(2), "what follows a history")
        self.assertEqual([6, 2], pack.take("i", 2))
        self.assertEqual(len(data), pack.at)

    def test_three_words_without_the_total_of_their_first_two_are_refused(self):
        with self.assertRaisesRegex(Refused, "does not say how often 'b' 'b'"):
            pack_context(counted(self.PAIRS), counted("b b a\t2\n"), counted(self.TOTALS))

    def test_a_key_counted_twice_is_refused(self):
        with self.assertRaisesRegex(Refused, "counted twice"):
            counted("a b\t2\na b\t3\n")

    def test_more_words_than_sixteen_bits_number_are_refused(self):
        with self.assertRaisesRegex(Refused, "16 bits"):
            pack_context(counted("".join(f"a w{i}\t1\n" for i in range(0x10000))), {}, {})


class Fixes(unittest.TestCase):
    def test_layout(self):
        fixes, lower = corrections("# a header\nteh\tthe\nadn\tand\ncarmel\tcaramel\tlower\nhte\tthe\n")
        data = pack_fixes(fixes, lower, listed("# a header\nzloty\naalii\n"))
        self.assertEqual(b"KBT1F", bytes(data[:5]))
        pack = Sections(data)
        self.assertEqual(["adn", "carmel", "hte", "teh"], pack.strings())
        self.assertEqual([0, 1, 2, 2], pack.take("H", 4))
        self.assertEqual([0, 1, 0, 0], pack.take("B", 4))
        self.assertEqual(["and", "caramel", "the"], pack.strings())
        self.assertEqual(["aalii", "zloty"], pack.strings())
        self.assertEqual(len(data), pack.at)

    def test_lines_that_would_be_lost_are_refused(self):
        for text in ("Teh\tthe\n", "teh\tthe\nteh\tten\n", "teh\tthe\tupper\n"):
            with self.subTest(text), self.assertRaises(Refused):
                corrections(text)


class Apostrophes(unittest.TestCase):
    ARPA = ("\\data\\\nngram 1=2\n\n\\1-grams:\n-99\tb\t-0.5\n-1.25\ta\t-0.301\n\n"
            "\\2-grams:\n-0.7\tb a\t0.1\n-0.003\ta b\n\n\\3-grams:\n-2\tb a b\n\n\\end\\\n")
    WINDOWS = "L we its\t4\nR its we\t5\nS we its a\t6\nS we its we\t7\n"

    def test_layout(self):
        data = pack_apostrophes(counted(self.WINDOWS), *arpa(self.ARPA))
        self.assertEqual(b"KBT1A", bytes(data[:5]))
        pack = Sections(data)
        self.assertEqual(["its"], pack.strings())
        self.assertEqual(["a", "its", "we"], pack.strings())
        self.assertEqual(([[2]], [4]), (pack.rows(1), pack.take("i", 1)), "before a form")
        self.assertEqual(([[2]], [5]), (pack.rows(1), pack.take("i", 1)), "behind a form")
        self.assertEqual([[2]], pack.rows(1), "before a form that has a word behind it, too")
        self.assertEqual(([[0, 2]], [6, 7]), (pack.rows(1), pack.take("i", 2)))
        self.assertEqual(["a", "b"], pack.strings())
        self.assertEqual([-1250, NEVER_CODE], pack.take("h", 2))
        self.assertEqual([-301, -500], pack.take("h", 2))
        self.assertEqual([[1], [0]], pack.rows(2))
        self.assertEqual(([-3, -700], [0, 100]), (pack.take("h", 2), pack.take("h", 2)))
        self.assertEqual(([[], [1]], [-2000]), (pack.rows(2), pack.take("h", 1)))
        self.assertEqual(len(data), pack.at)

    def test_values_are_whole_thousandths(self):
        for text, number in (("0", 0), ("-0", 0), ("-0.5", -500), ("-1.25", -1250), ("-0.003", -3), ("2.75", 2750),
                             ("-99", NEVER_CODE), ("-99.000", NEVER_CODE), ("-0.029", -29), ("-1.005", -1005)):
            self.assertEqual(number, thousandths(text), text)
        for text in ("-1.2345", "-33", "1e-05", "-32.768"):
            with self.subTest(text), self.assertRaises(Refused):
                thousandths(text)

    def test_three_words_without_their_first_two_are_refused(self):
        with self.assertRaisesRegex(Refused, "but not 'b' 'b'"):
            pack_apostrophes(counted(self.WINDOWS), *arpa(self.ARPA.replace("b a b", "b b a")))


class Command(unittest.TestCase):
    SOURCES = {
        "en.json": '{"the": 255}', "de.json": '{"der": 255}', "en_bigrams.txt": "of the\t9\n", "en_trigrams.txt": "",
        "en_history_totals.txt": "of\t12\n", "en_corrections.txt": "teh\tthe\n", "en_rare_forms.txt": "aalii\n",
        "en_apostrophe_windows.txt": Apostrophes.WINDOWS, "en_apostrophe_ngrams.txt": Apostrophes.ARPA,
    }

    def run_on(self, **changed):
        """What the command writes, by file name, or the message it stops with."""
        with tempfile.TemporaryDirectory() as folder:
            sources, written = os.path.join(folder, "from"), os.path.join(folder, "to")
            os.mkdir(sources), os.mkdir(written)
            for name, text in {**self.SOURCES, **changed}.items():
                with open(os.path.join(sources, name), "w", encoding="utf-8", newline="\n") as f:
                    f.write(text)
            before = pack_tables.SOURCES, pack_tables.PACKS
            pack_tables.SOURCES, pack_tables.PACKS = sources, written
            message = None
            try:
                with contextlib.redirect_stdout(io.StringIO()):
                    pack_tables.main()
            except SystemExit as stopped:
                message = stopped.code
            finally:
                pack_tables.SOURCES, pack_tables.PACKS = before
            packs = {}
            for name in os.listdir(written):
                with open(os.path.join(written, name), "rb") as f:
                    packs[name] = f.read()
            return packs, message

    def test_the_same_tables_make_the_same_bytes(self):
        packs, message = self.run_on()
        self.assertIsNone(message)
        self.assertEqual({"en_words.bin", "de_words.bin", "en_context.bin", "en_fixes.bin", "en_apostrophes.bin"},
                         set(packs))
        self.assertEqual(packs, self.run_on()[0])

    def test_one_table_that_is_refused_leaves_every_pack_as_it_was(self):
        packs, message = self.run_on(**{"en_apostrophe_ngrams.txt": Apostrophes.ARPA.replace("-0.7", "-0.71234")})
        self.assertEqual({}, packs)
        self.assertIn("-0.71234", message)
        self.assertIn("Nothing was written", message)


if __name__ == "__main__":
    unittest.main()
