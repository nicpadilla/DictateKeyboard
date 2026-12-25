#!/usr/bin/env python3
"""
Which words are added to the English list, how they are spelt and what they are worth: generate_added_words.py on made-up
counts, and what the finished table must and must not hold.

    python -m unittest test_generate_added_words      (from tools/glide-dict; standard library only)
"""
import os, tempfile, unittest

import add_words
from app_words import CHAT_SPELLINGS, NEVER_WRITTEN
from generate_added_words import (NEWS_VIEWS, OFFERED, ORDINARY, USED_LEAST, WEB_PAGES, Scale, choose, read_by_hand,
                                  used_enough, usual_spelling)
from generate_capitals import Witness
from generate_left_as_typed import Listed
from word_evidence import Evidence, words_of_title

WORD, NAME = frozenset({"word", "small"}), frozenset({"name"})
OFTEN = {"written": 2e-6, "tweets": 2e-6}
SCALE = Scale([(1e-3, 220), (1e-4, 200), (1e-5, 170), (1e-6, 145), (1e-7, 120)])


class Sources:
    """Made-up evidence for a few words, each spelt one way on the web."""

    def __init__(self, known: dict, spelt=(), fixes=None):
        self.known, self.fixes, self.spoken = known, fixes or {}, {}
        self.web = {s.lower(): (50, 20, {s: 50}) for s in spelt}

    def spellings(self):
        return sorted(self.known)

    def of(self, word: str) -> Evidence:
        return self.known.get(word, Evidence())


def added(sources: Sources, listed=None, reviewed=None, news=None, **by_hand) -> dict:
    rows, _ = choose(Listed(listed or {}, {}), sources, {"known": [], "offered": [], "out": [], **by_hand}, reviewed or {},
                     news or {}, SCALE)
    return {word: value for word, value, _ in rows}


class Choosing(unittest.TestCase):

    def test_a_word_in_use_that_a_dictionary_knows(self):
        self.assertEqual({"biosecurity": ORDINARY}, added(Sources({"biosecurity": Evidence(kinds=WORD, **OFTEN)}, ["biosecurity"])))
        self.assertEqual({}, added(Sources({"mostbet": Evidence(**OFTEN)}, ["mostbet"])), "no dictionary has it")

    def test_how_much_use_is_enough(self):
        self.assertTrue(used_enough(Evidence(written=USED_LEAST, kinds=WORD)))
        self.assertTrue(used_enough(Evidence(web=USED_LEAST, pages=WEB_PAGES, kinds=WORD)))
        self.assertFalse(used_enough(Evidence(web=USED_LEAST, pages=WEB_PAGES - 1, kinds=WORD)))
        self.assertFalse(used_enough(Evidence(written=USED_LEAST, kinds=frozenset({"misspelling"}))))
        self.assertFalse(used_enough(Evidence(written=USED_LEAST, abroad=1e-3, kinds=WORD)), "another language's")
        self.assertTrue(used_enough(Evidence(written=USED_LEAST, abroad=1e-3, kinds=NAME, given=500)))

    def test_nothing_that_would_swallow_a_slip(self):
        hit = Evidence(kinds=WORD, hits=1e-6, **OFTEN)
        self.assertEqual({}, added(Sources({"thats": hit}, ["thats"])))
        self.assertEqual({}, added(Sources({"thats": hit}, ["thats"]), offered=["thats"]), "by hand neither")
        self.assertEqual({}, added(Sources({}), reviewed={"arre": "odd"}, offered=["arre"]), "one read as such before")

    def test_by_hand_and_the_values(self):
        sources = Sources({"tiktok": Evidence(**{"written": 1e-4}), "yeet": Evidence(tweets=1e-7)})
        self.assertEqual({"TikTok": 200, "yeet": ORDINARY, "rizz": ORDINARY}, added(sources, known=["TikTok", "yeet", "rizz"]))
        self.assertEqual({"TikTok": OFFERED, "Priya": OFFERED}, added(sources, offered=["TikTok", "Priya"]))

    def test_never_listed_words_swear_words_and_what_was_read_out(self):
        sources = Sources({w: Evidence(kinds=WORD, **OFTEN) for w in ("biosecurity", "tion", "cock", "idgaf")},
                          ["biosecurity", "tion", "cock", "idgaf"])
        self.assertEqual({}, added(sources, listed={"biosecurity": 150}, out=["tion", "idgaf"], offered=["cock"]))

    def test_names_in_the_news(self):
        news = {"Mamdani": NEWS_VIEWS, "Yamal": NEWS_VIEWS - 1, "Teh": 9 * NEWS_VIEWS}
        sources = Sources({"teh": Evidence(misspelling=True), "backrooms": Evidence(kinds=WORD)}, ["backrooms"])
        self.assertEqual({"Mamdani": ORDINARY}, added(sources, news={**news, "Backrooms": NEWS_VIEWS}))


class Spelling(unittest.TestCase):

    def test_what_most_sightings_show(self):
        def usual(kinds, spoken, web, word="aldridge"):
            return usual_spelling(word, Witness(word, spoken), Witness(word, web), Evidence(kinds=kinds))
        self.assertEqual("Aldridge", usual(NAME, {}, {"Aldridge": 9, "aldridge": 1}))
        self.assertEqual("", usual(NAME, {}, {"Aldridge": 7, "aldridge": 3}))
        self.assertEqual("", usual(NAME, {"Aldridge": 4}, {}), "too seldom to tell")
        self.assertEqual("aldridge", usual(WORD, {"Aldridge": 9}, {"aldridge": 6, "Aldridge": 4}), "small inside sentences")
        self.assertEqual("", usual(WORD, {}, {"aldridge": 4, "Aldridge": 6}))


class Values(unittest.TestCase):

    def test_the_median_of_the_words_as_frequent(self):
        self.assertEqual(170, SCALE.value(1.1e-5))
        self.assertEqual(145, SCALE.value(9e-6), "the step below")
        self.assertEqual(120, SCALE.value(1e-12), "the lowest step")
        self.assertEqual(220, SCALE.value(0.5))

    def test_more_frequent_is_never_worth_less(self):
        self.assertEqual(150, Scale([(1e-6, 150), (1e-5, 140)]).value(2e-5))


class Files(unittest.TestCase):

    def test_a_word_twice_or_a_broken_word_stops_it(self):
        with tempfile.TemporaryDirectory() as folder:
            path = os.path.join(folder, "words.txt")
            for text in ("[known]\nrizz\n[out]\nRizz\n", "[offered]\nvibe-coding\n"):
                with open(path, "w", encoding="utf-8") as f:
                    f.write(text)
                with self.assertRaises(SystemExit):
                    read_by_hand(path)

    def test_the_words_of_a_title(self):
        self.assertEqual({"Zohran", "Mamdani"}, words_of_title("Zohran_Mamdani"))
        self.assertEqual({"Alien", "Romulus"}, words_of_title("Alien:_Romulus_(film)"))
        self.assertEqual(set(), words_of_title("Special:Search"))
        self.assertEqual({"Deaths"}, words_of_title("Deaths_in_2026"))


class Finished(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.added = add_words.read_words()
        cls.lower = {w.lower(): v for w, v in cls.added.items()}
        cls.listed = {w.lower() for w in add_words.list_before()}
        cls.by_hand = read_by_hand()

    def test_words_of_today(self):
        for word in "ChatGPT Mamdani delulu Ozempic Bluesky Saoirse rizz gyatt Zelensky iPhones DVDs influencers Yamal".split():
            self.assertIn(word, self.added)

    def test_contractions_only_by_hand(self):
        self.assertLessEqual({"what'd", "d'you", "shan't"}, set(self.added))
        self.assertLessEqual({w for w in self.added if "'" in w}, set(self.by_hand["known"]))

    def test_none_that_people_write_by_mistake(self):
        for word in """youll weve theyve theyll heres aint yall cmon ain doesn wouldn didn everyones alzheimers wifes elses publics
                teh adn alot thats dont im iknow thebest nnwhat hongkong goodluck""".split():
            self.assertNotIn(word, self.lower)

    def test_no_swear_word_no_chat_and_none_the_list_has(self):
        self.assertEqual(set(), set(self.lower) & NEVER_WRITTEN)
        self.assertEqual(set(), set(self.lower) & CHAT_SPELLINGS)
        self.assertEqual(set(), set(self.lower) & self.listed)
        self.assertEqual(set(), set(self.lower) & {w.lower() for w in self.by_hand["out"]})
        self.assertEqual(len(self.added), len(self.lower), "one spelling a word")

    def test_space_asks_more_only_of_those_kept_back_by_hand(self):
        offered = set(self.by_hand["offered"])
        for word, value in self.added.items():
            self.assertEqual(word in offered, value < ORDINARY, (word, value))


if __name__ == "__main__":
    unittest.main()
