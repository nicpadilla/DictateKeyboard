#!/usr/bin/env python3
"""
Which spellings are left as typed: the two questions of generate_left_as_typed.py at their limits, on made-up counts, and
what the finished table must and must not hold.

    python -m unittest test_generate_left_as_typed      (from tools/glide-dict; standard library only)
"""
import tempfile, unittest

from generate_corrections import ASSETS
from generate_left_as_typed import (BORNE_LEAST, COST, IS_WORD, LARGEST, MAY_BE_WORD, RARELY_HIT, Listed, choose, read_reviewed,
                                    read_table, verdict, write)
from app_words import NEVER_OFFERED, NEVER_WRITTEN, read_sets
from word_evidence import Evidence, load_list

WORDS = {"have": 240, "world": 220, "they'll": 200, "didn't": 215, "the": 255, "best": 230, "chilling": 160, "bigger": 200,
         "tonight": 215, "alarm": 200, "daddy": 180, "lucky": 200, "grieve": 175, "robyn": 175, "tally": 160}
LISTED = Listed(WORDS, {("the", "best"), ("have", "i")}, rare=frozenset({"wold", "modulo"}), capitals=frozenset({"robyn"}))


def where(word: str, fix: str = "", **known) -> str:
    return verdict(word, Evidence(**known), LISTED, fix)[0]


class Questions(unittest.TestCase):

    def test_a_word_is_used_far_more_often_than_slips_explain(self):
        self.assertEqual("always", where("tryna", tweets=3e-5, slips=3e-5 / IS_WORD))
        self.assertEqual("odd", where("tryna", tweets=3e-5, slips=3e-5 / (IS_WORD - 1)))
        self.assertEqual("", where("brithday", tweets=3e-6, slips=3e-6 / (MAY_BE_WORD - 1)))

    def test_and_more_often_than_thumbs_hit_it_by_mistake(self):
        self.assertEqual("always", where("tryna", tweets=3e-5, hits=3e-5 / COST))
        self.assertEqual("odd", where("habe", tweets=3e-5, hits=3e-5 / (COST - 1)))
        self.assertEqual("odd", where("habe", tweets=3e-5, seen=3, seen_share=2e-5), "seen as a slip in the phone study")

    def test_a_foreign_word_counts_with_its_use_in_english(self):
        self.assertEqual("odd", where("habe", tweets=3e-5, written=1e-7, abroad=1e-3, hits=1e-6))

    def test_a_rare_name_or_slang_word_gets_in_where_nobody_hits_it_by_mistake(self):
        self.assertEqual("always", where("khadija", given=300, written=3e-8, hits=RARELY_HIT))
        self.assertEqual("", where("khadija", given=300, written=3e-8, hits=2 * RARELY_HIT))
        self.assertEqual("", where("khadija", written=3e-8), "nothing vouches for it")
        self.assertEqual("always", where("alarn", kinds=frozenset({"slang"})), "beside a word it could be turned into")
        self.assertEqual("", where("rizz", kinds=frozenset({"slang"})), "nothing would change it")

    def test_a_rare_name_that_is_a_common_word_misspelt(self):
        for word in ("luckey", "greive", "luccky", "alarme"):
            self.assertEqual("odd", where(word, surname=300, written=3e-8), word)
            self.assertEqual("odd", where(word, surname=300, tweets=3e-6), word)
        self.assertEqual("always", where("robynn", surname=300, written=3e-8), "beside another name")
        self.assertEqual("always", where("talley", surname=300, written=3e-8), "beside a rare word")
        self.assertEqual("always", where("luccky", kinds=frozenset({"slang"}), surname=300, tweets=3e-6), "a word as well")
        self.assertEqual("always", where("alarme", surname=300, tweets=3e-6, abroad=1e-4), "one of another language as well")

    def test_a_name_many_bear_is_a_word_whatever_texts_say(self):
        self.assertEqual("always", where("seren", borne=BORNE_LEAST, hits=BORNE_LEAST / COST))
        self.assertEqual("odd", where("neve", borne=BORNE_LEAST, hits=BORNE_LEAST / (COST - 1)), "a slip of `never`")
        self.assertEqual("", where("seren", borne=0.9 * BORNE_LEAST, hits=BORNE_LEAST / COST), "of a few it is not known")
        self.assertEqual("odd", where("luckey", borne=1e-6, surname=9000), "a common word misspelt")
        self.assertEqual("odd", where("cristian", "Christian", borne=1e-6, given=800, misspelling=True))
        self.assertEqual("", verdict("seren", Evidence(borne=1e-6), LISTED, names=False)[0], "asked for without names")

    def test_a_misspelling_stays_one_unless_people_choose_it(self):
        used = {"tweets": 3e-5, "misspelling": True}
        self.assertEqual("", where("recieve", "receive", **used))
        self.assertEqual("always", where("chillin", "chilling", **used))
        self.assertEqual("always", where("gud", "good", kinds=frozenset({"slang"}), **used))
        self.assertEqual("odd", where("oktober", "October", written=1e-7, abroad=1e-4, misspelling=True))

    def test_what_the_counts_cannot_tell_from_a_word(self):
        for word in ("theyll", "didn", "didnt", "thebest", "havei", "nnhave", "tonights", "daddys"):
            self.assertEqual("", where(word, tweets=1e-3), word)
        self.assertEqual("always", where("daddys", tweets=1e-3, surname=500), "a name for all that")
        self.assertEqual("always", where("thebest", tweets=1e-3, kinds=frozenset({"name"})))
        self.assertEqual("", where("heyyy", tweets=1e-3), "left alone without the table")

    def test_a_word_that_is_far_more_often_two_with_the_space_missed(self):
        slang = {"kinds": frozenset({"slang"}), "written": 5e-7}
        self.assertEqual("always", where("itis", joined=5e-7 / COST, **slang))
        self.assertEqual("", where("itis", joined=5e-7 / (COST - 1), **slang))
        self.assertEqual("odd", where("isso", joined=5e-7, abroad=1e-3, written=1e-7, tweets=1e-4), "Portuguese")

    def test_a_rare_form_is_listed_only_where_thumbs_hit_it(self):
        self.assertEqual("", where("modulo", written=1e-7, hits=1e-9))
        self.assertEqual("odd", where("wold", written=1e-7, hits=1e-6))

    def test_the_reviewed_file_has_the_last_word(self):
        class Known:
            def spellings(self): return ["tryna", "hav", "arvo"]
            def of(self, word): return Evidence(tweets=3e-5)

        always, odd, _ = choose(Known(), LISTED, {"hav": "never", "arvo": "odd", "yeet": "always", "have": "always"}, {})
        self.assertLessEqual({"tryna", "yeet"}, always)
        self.assertEqual({"arvo"}, odd)
        self.assertFalse({"hav", "have"} & always, "taken out, or in the list already")
        self.assertIn("cumshot", always, "never offered, so never taken away either")

    def test_written_and_read_back(self):
        with tempfile.NamedTemporaryFile() as f:
            self.assertGreater(write({"tryna", "arvo", "habe"}, {"habe", "jus"}, f.name), 0)
            self.assertEqual(({"arvo", "habe", "tryna"}, {"jus"}), read_table(f.name))


class FinishedTable(unittest.TestCase):
    """en_left_as_typed.txt as it ships."""

    @classmethod
    def setUpClass(cls):
        cls.always, cls.odd = read_table()
        cls.words = load_list()

    def test_sorted_small_letters_no_word_twice_and_none_of_the_list(self):
        with open(ASSETS + "/en_left_as_typed.txt", encoding="ascii") as f:
            lines = [line.rstrip("\n") for line in f if not line.startswith("#")]
        always, odd = lines[:len(self.always)], lines[len(self.always):]
        self.assertEqual((sorted(self.always), sorted(self.odd)), (always, odd))
        self.assertTrue(all(w.isalpha() and w.islower() for w in lines))
        self.assertFalse(self.always & self.odd)
        self.assertEqual(set(), (self.always | self.odd) & self.words.keys())

    def test_frequent_slips_are_corrected(self):
        slips = """teh adn recieve wierd hte thier taht jsut becuase definately seperate alot untill wich waht whta
            hav yuo youu lovee tge tje uou yiu ahve hace wouls coulf promot proj conc toge confi brithday coffe favorit
            tommorow tomorow freind beleive accidently eachother noone nigger iwas sucha""".split()
        self.assertEqual([], [w for w in slips if w in self.always])

    def test_what_people_mean_stays(self):
        meant = """tryna finna chillin gettin nothin lil thot davido khadija yeet yeeting gatekeep wya heyy yayy arvo feck
            openai semaglutide pickleball neurodivergent zelensky tiktok nollywood""".split()
        self.assertEqual([], [w for w in meant if w not in self.always and w not in self.words])
        names = "kaiden fynn zoya remi yeung saad hodnett".split()
        self.assertEqual([], [w for w in names if w not in self.always and w not in self.words])
        self.assertEqual([], [w for w in ("neve", "seren", "cristian", "pease") if w not in self.odd])
        self.assertEqual([], [w for w in ("habe", "gane", "jus", "becoz", "sm") if w not in self.odd and w not in self.words])

    def test_no_contraction_no_two_words_and_no_line_break(self):
        rubbish = """iknow thebest ithink idont nnwhat nnandroid didn wouldn hasn isn youll theyll theyve aint yall cmon thats
            dont everyones tonights somebodys daddys companys partys itis thati dueto tomy andi newyork""".split()
        self.assertEqual([], [w for w in rubbish if w in self.always | self.odd])

    def test_the_reviewed_file_is_followed(self):
        for word, said in read_reviewed().items():
            if word not in self.words:
                self.assertEqual((said == "always", said == "odd"), (word in self.always, word in self.odd), word)

    def test_a_swear_word_is_listed_or_left_alone(self):
        reviewed = read_reviewed()
        self.assertEqual([], sorted(w for w in NEVER_WRITTEN if w not in self.words and w not in self.always and w not in reviewed))


class Offensive(unittest.TestCase):

    def test_both_sets_are_read_out_of_the_code(self):
        self.assertIn("fucking", NEVER_OFFERED)
        self.assertIn("sex", NEVER_WRITTEN - NEVER_OFFERED)
        self.assertEqual((frozenset({"a", "b"}), frozenset({"c"})), read_sets(
            'val NEVER_OFFERED = words(\n"""\n a\n b\n""",)\n val NEVER_WRITTEN = words(\n"""c""")'))


if __name__ == "__main__":
    unittest.main()
