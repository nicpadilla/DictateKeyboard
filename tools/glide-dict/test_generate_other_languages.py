#!/usr/bin/env python3
"""
The table of the commonest words of other languages (generate_other_languages.py): how a word is written in it, and the
table as it ships.

    python -m unittest test_generate_other_languages      (from tools/glide-dict; standard library only)
"""
import json, os, unittest

from generate_corrections import TABLES
from generate_other_languages import ENGLISH, HEAD, PAIR_WORDS, WORDS, WORDS_THERE, commonest, names_in


class Commonest(unittest.TestCase):
    def test_as_written_on_an_english_keyboard_in_order_and_once(self):
        self.assertEqual(["des", "deja", "ou"], commonest(["des", "à", "déjà", "où", "ou", "3", "l'eau"], 9))
        self.assertEqual(["cok", "hayir"], commonest(["çok", "hayır", "güzel"], 2))

    def test_what_has_no_letter_of_ours_is_left_out(self):
        self.assertEqual(["und"], commonest(["и", "daß", "und", "x"], 9))

    def test_what_english_has_as_a_name_is_left_out(self):
        self.assertEqual({"tom", "rio"}, names_in(["the", "Tom", "Rio", "Will", "will"]))
        self.assertEqual(["de", "will"], commonest(["rio", "de", "will"], 9, {"tom", "rio"}))

    def test_but_what_is_an_everyday_word_there_has_a_capital_and_does_not_count(self):
        self.assertEqual(["Dan", "yang", "di"], commonest(["dan", "yang", "dan", "tom", "di", "ini"], 2, {"tom", "dan"}))
        self.assertEqual(["dan", "yang"], commonest(["dan", "yang", "di"], 2))


class Shipped(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with open(os.path.join(TABLES, "en_other_languages.txt"), encoding="ascii") as f:
            cls.text = f.read()
        cls.languages = dict(line.split("\t", 1) for line in cls.text.removeprefix(HEAD).splitlines())

    def test_english_comes_first_with_the_words_of_the_list(self):
        self.assertEqual("en", next(iter(self.languages)))
        with open(os.path.join(TABLES, "en.json"), encoding="utf-8") as f:
            self.assertEqual(commonest(json.load(f), ENGLISH), self.languages["en"].split(" "))

    def test_every_language_has_its_words_once(self):
        self.assertEqual(28, len(self.languages))
        for language, line in self.languages.items():
            frequent, _, extra = line.partition("\t")
            words = frequent.split(" ")
            self.assertEqual(len(words), len(set(words)), language)
            self.assertTrue(all(w.isalpha() and w[1:].islower() for w in words), language)
            self.assertEqual(set(), {w for w in words if not w.islower()} - {w.capitalize() for w in WORDS_THERE}, language)
            if language not in ("en", "hi"):
                self.assertEqual(WORDS, sum(w.islower() for w in words), language)
                more = extra.split()
                self.assertEqual(PAIR_WORDS - WORDS, len(more), language)
                self.assertEqual(sorted(set(more)), more, language)
                self.assertTrue(all(w.isalpha() and w.islower() for w in more), language)
                self.assertFalse(set(more).intersection(w.lower() for w in words), language)
            else:
                self.assertEqual("", extra, language)
        self.assertEqual("Dan", self.languages["id"].split(" ")[1])
        self.assertTrue(self.languages["en"].islower())


if __name__ == "__main__":
    unittest.main()
