#!/usr/bin/env python3
"""
Which words of the English list get a capital: the rules of generate_capitals.py at their limits, on made-up counts, what
the finished table must and must not hold, and that add_words.py's two tables go into the list and out again.

    python -m unittest test_generate_capitals      (from tools/glide-dict; standard library only)
"""
import os, tempfile, unittest

import add_words
from app_words import CHAT_SPELLINGS, NEVER_OFFERED, read_chat
from generate_capitals import (EVERYDAY, HIT_COST, ONLY_A_NAME, ORDINARY, SEEN_COST, SPOKEN_LEAST, WEB_ALONE_LEAST,
                               WEB_LEAST, Witness, as_often_a_name, choose, hit_too_often, read_reviewed, spelling_of,
                               with_big_letter)
from word_evidence import Evidence

SMALL = frozenset({"small", "word"})
NAME = frozenset({"name"})


def seen(capital: str, times: int, small: float = 0.0) -> Witness:
    """A source that has the word [times] times, that share of them small and the others as [capital]."""
    word = capital.lower()
    return Witness(word, {capital: round(times * (1 - small)), word: round(times * small)})


NOTHING = Witness("", {})


def spelt(spoken: Witness, web: Witness, word: str = "", **known) -> str:
    return spelling_of(word or (web.capital or spoken.capital).lower(), spoken, web, Evidence(**known))[0]


class Rules(unittest.TestCase):

    def test_both_sources_and_the_web_decides_on_the_letters(self):
        self.assertEqual("SEO", spelt(seen("Seo", 1000), seen("SEO", 100)))
        self.assertEqual("", spelt(seen("Seo", 1000), NOTHING), "the web has never seen it, and nobody knows it as a name")

    def test_a_word_of_its_own_in_small_letters_is_held_to_more(self):
        spoken, web = seen("Carol", 1000, ORDINARY.spoken), seen("Carol", 1000, ORDINARY.web)
        self.assertEqual("Carol", spelt(spoken, web, kinds=SMALL))
        self.assertEqual("", spelt(seen("Carol", 1000, ORDINARY.spoken + .01), web, kinds=SMALL))
        self.assertEqual("", spelt(spoken, seen("Carol", 1000, ORDINARY.web + .01), kinds=SMALL))

    def test_a_name_written_small_in_a_hurry_is_still_one(self):
        spoken, web = seen("iPhone", 1000, ONLY_A_NAME.spoken), seen("iPhone", 600, ONLY_A_NAME.web)
        self.assertEqual("iPhone", spelt(spoken, web, kinds=NAME))
        self.assertEqual("", spelt(spoken, seen("iPhone", 600, ONLY_A_NAME.web + .01), kinds=NAME))

    def test_the_web_alone_needs_more_and_is_not_believed_against_speech(self):
        self.assertEqual("LinkedIn", spelt(NOTHING, seen("LinkedIn", WEB_ALONE_LEAST)))
        self.assertEqual("", spelt(NOTHING, seen("LinkedIn", WEB_ALONE_LEAST - 1)))
        self.assertEqual("", spelt(seen("DEV", 1000, EVERYDAY + .01), seen("DEV", 1000)))
        self.assertEqual("DEV", spelt(seen("DEV", SPOKEN_LEAST - 1, .9), seen("DEV", 1000)), "too few to speak against it")

    def test_subtitles_alone_have_to_know_it_as_a_name(self):
        for web in (NOTHING, seen("Zoey", WEB_LEAST - 1)):
            self.assertEqual("Zoey", spelt(seen("Zoey", SPOKEN_LEAST), web, kinds=NAME))
        self.assertEqual("", spelt(seen("Aargh", 1000), NOTHING))
        self.assertEqual("", spelt(seen("Zoey", SPOKEN_LEAST - 1), NOTHING, kinds=NAME))

    def test_a_shouted_name_is_no_abbreviation(self):
        self.assertEqual("Waithe", spelt(seen("WAITHE", 1000), NOTHING, kinds=NAME))
        self.assertEqual("LGBTQ", spelt(seen("LGBTQ", 1000), NOTHING, kinds=NAME | {"abbreviation"}))
        self.assertEqual("NRA", spelt(seen("NRA", 1000), NOTHING, kinds=NAME))

    def test_chat_and_swear_words_stay_small(self):
        for word in ("omg", "idk", "dick"):
            self.assertEqual("", spelt(seen(word.upper(), 1000), seen(word.upper(), 1000)), word)

    def test_what_thumbs_hit_for_another_word_stays_small(self):
        self.assertTrue(hit_too_often(Evidence(web=4e-6, pages=9, hits=5e-6)), "amd, for and")
        self.assertFalse(hit_too_often(Evidence(web=4e-6, pages=9, hits=4e-6 / HIT_COST)))
        self.assertTrue(hit_too_often(Evidence(web=4e-6, pages=9, joined=4e-6)), "or for two words")
        self.assertTrue(hit_too_often(Evidence(web=4e-6, pages=9, seen=2, seen_share=5e-6 / SEEN_COST)))
        self.assertFalse(hit_too_often(Evidence(web=4e-6, pages=9, seen=1, seen_share=5e-6 / SEEN_COST)))


def both_ways(spelling: str, big_letter: int, other: int = 100) -> Witness:
    """A source that has the word [other] times as [spelling], and [big_letter] times with that letter alone."""
    return Witness(spelling.lower(), {spelling: other, spelling.capitalize(): big_letter})


class TwoSpellings(unittest.TestCase):

    def test_an_abbreviation_that_is_as_often_a_name(self):
        spoken = both_ways("LIV", 900)
        self.assertTrue(as_often_a_name("LIV", spoken, NOTHING, Evidence(given=400)))
        self.assertFalse(as_often_a_name("LIV", both_ways("LIV", 90), NOTHING, Evidence(given=400)), "seldom, where people speak")
        self.assertFalse(as_often_a_name("TJ", both_ways("TJ", 900), NOTHING, Evidence(given=400)), "initials")
        self.assertTrue(as_often_a_name("LAN", spoken := both_ways("LAN", 900), both_ways("LAN", 30), Evidence(surname=2000)))
        self.assertFalse(as_often_a_name("SEO", spoken, both_ways("SEO", 1), Evidence(surname=2000)), "hardly ever on the web")
        self.assertFalse(as_often_a_name("DuPont", both_ways("DuPont", 900), both_ways("DuPont", 90), Evidence(surname=2000)),
                         "one name either way")

    def test_a_big_first_letter_alone_may_be_as_right(self):
        self.assertEqual("anywhere", with_big_letter("IKEA", NOTHING, both_ways("IKEA", 20), Evidence()))
        self.assertEqual("in a sentence", with_big_letter("NATO", NOTHING, both_ways("NATO", 5), Evidence()))
        self.assertEqual("", with_big_letter("NASA", NOTHING, both_ways("NASA", 2), Evidence()))
        self.assertEqual("", with_big_letter("NASA", NOTHING, both_ways("NASA", 2, other=8), Evidence()), "too few to tell")
        self.assertEqual("in a sentence", with_big_letter("HUD", both_ways("HUD", 900), both_ways("HUD", 3), Evidence(surname=200)))
        self.assertEqual("", with_big_letter("AI", both_ways("AI", 900), both_ways("AI", 5, other=900), Evidence(surname=200)))

    def test_with_a_capital_inside_only_a_name_is_spelt_both_ways(self):
        web = both_ways("DuPont", 30)
        self.assertEqual("anywhere", with_big_letter("DuPont", NOTHING, web, Evidence(surname=900)))
        self.assertEqual("", with_big_letter("BuzzFeed", NOTHING, both_ways("BuzzFeed", 30), Evidence()))
        self.assertEqual("anywhere", with_big_letter("McKenzie", NOTHING, both_ways("McKenzie", 4), Evidence(given=5000)))
        self.assertEqual("", with_big_letter("McCarthy", NOTHING, both_ways("McCarthy", 4), Evidence(surname=5000)))


class FakeSources:
    spoken = {"zoey": {"Zoey": 500}, "wikileaks": {"WikiLeaks": 500}, "ada": {"Ada": 500}, "nick": {"Nick": 500}}
    web = {"nasa": (90, 9, {"NASA": 90}), "wikileaks": (90, 9, {"WikiLeaks": 90}), "ada": (90, 9, {"ADA": 90}),
           "amd": (90, 9, {"AMD": 90})}

    def of(self, word: str) -> Evidence:
        return Evidence(written=1e-5, kinds=NAME, hits=1e-4 if word == "amd" else 0.0)


class Choosing(unittest.TestCase):

    def test_rows_of_the_table(self):
        words = {"nasa": 200, "Wikileaks": 190, "Ada": 180, "zoey": 170, "nasa's": 160, "amd": 150, "nick": 145, "the": 140,
                 "Berlin": 130, "o'zoey": 129}
        rows, refused = choose(words, FakeSources(), {"nick": "nick"})
        self.assertEqual([("nasa", "NASA"), ("Wikileaks", "WikiLeaks"), ("zoey", "Zoey"), ("nasa's", "NASA's")],
                         [(before, now) for before, now, _ in rows])
        self.assertEqual(["amd"], refused["hit by mistake"])

    def test_a_possessive_follows_its_name(self):
        words = {"Berlin": 200, "berlin's": 190, "eu's": 180, "may": 170, "May's": 160, "Wikileaks": 150, "Wikileaks's": 140}
        rows, _ = choose(words, FakeSources(), {}, added=["EU"])
        self.assertEqual([("berlin's", "Berlin's"), ("eu's", "EU's"), ("Wikileaks", "WikiLeaks"), ("Wikileaks's", "WikiLeaks's")],
                         [(before, now) for before, now, _ in rows])

    def test_a_word_read_by_hand_goes_before_every_count(self):
        rows, _ = choose({"nasa": 200, "Berlin": 190}, FakeSources(), {"nasa": "nasa", "berlin": "berlin"})
        self.assertEqual([("Berlin", "berlin")], [(before, now) for before, now, _ in rows])


class InTheList(unittest.TestCase):

    WORDS = {"the": 255, "nasa": 200, "cat": 140, "Wikileaks": 140, "dog": 130}
    ADDED = {"ChatGPT": 150, "tryna": 140, "NASA": 135}
    CAPITALS = {"nasa": "NASA", "Wikileaks": "WikiLeaks"}

    def test_both_tables_go_in(self):
        out = add_words.applied(self.WORDS, {"ChatGPT": 150, "tryna": 140}, self.CAPITALS)
        self.assertEqual([("the", 255), ("NASA", 200), ("ChatGPT", 150), ("cat", 140), ("WikiLeaks", 140), ("tryna", 140),
                          ("dog", 130)], list(out.items()))

    def test_twice_is_once_and_undone_is_as_before(self):
        added = {"ChatGPT": 150, "tryna": 140}
        once = add_words.applied(self.WORDS, added, self.CAPITALS)
        self.assertEqual(list(once.items()), list(add_words.applied(once, added, self.CAPITALS).items()))
        self.assertEqual(list(self.WORDS.items()), list(add_words.undone(once, added, self.CAPITALS).items()))

    def test_a_listed_word_is_not_added_again(self):
        self.assertEqual(200, add_words.applied(self.WORDS, self.ADDED, self.CAPITALS)["NASA"])

    def test_a_broken_line_stops_it(self):
        with tempfile.TemporaryDirectory() as folder:
            path = os.path.join(folder, "t.tsv")
            add_words.write_table(path, "A header.\n\nTwo lines.", [("a", 1, "x")])
            self.assertEqual([["a", "1", "x"]], add_words.read_table(path))
            with open(path, "a", encoding="utf-8") as f:
                f.write("b\t2\n")
            with self.assertRaises(SystemExit):
                add_words.read_table(path)


class Finished(unittest.TestCase):
    """The shipped list, with what is in the two tables."""

    @classmethod
    def setUpClass(cls):
        cls.words = add_words.read_list()
        cls.lower = {w.lower(): w for w in cls.words}
        cls.capitals = add_words.read_capitals()

    def test_the_tables_are_in_the_list(self):
        self.assertEqual(list(self.words.items()), list(add_words.applied(
            add_words.list_before(), add_words.read_words(), self.capitals).items()))
        for before, now in self.capitals.items():
            self.assertEqual(before.lower(), now.lower())
            self.assertNotEqual(before, now)

    def test_names_brands_and_abbreviations(self):
        for word in """iPhone iPad iOS YouTube LinkedIn WhatsApp PayPal JavaScript GitHub NASA FBI TV AI DNA USB McCarthy McDonald
                McDonald's NASA's MacDonald DuPont NATO COVID ISIS Jess Zoey Kumar Google Twitter Gmail WordPress eBay LeBron WikiLeaks UNESCO SpongeBob kWh""".split():
            self.assertEqual(word, self.lower.get(word.lower()))

    def test_what_stays_small(self):
        for word in """amd ip ny jt bt yu dk ben irs may will mark bill frank god st iv id ok it us so am pm omg idk idc lol btw
                atm irl dm tx cx mac jo rose hope grace liv lan vin ira emi robin bob viking ocs asf pmo cpl medusa cls""".split():
            self.assertEqual(word, self.lower.get(word, word))

    def test_chat_and_swear_words(self):
        for word in CHAT_SPELLINGS | NEVER_OFFERED:
            self.assertEqual(word, self.lower.get(word, word))

    def test_what_was_read_by_hand(self):
        for word, spelling in read_reviewed().items():
            self.assertEqual(spelling, self.lower.get(word, spelling))


class AppWords(unittest.TestCase):

    def test_the_spellings_of_chat_are_read_from_the_code(self):
        self.assertEqual({"b", "bae"}, read_chat('x = setOf("no")\n private val SPELLINGS = setOf(\n "b", "bae",\n)'))


if __name__ == "__main__":
    unittest.main()
