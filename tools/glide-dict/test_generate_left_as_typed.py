#!/usr/bin/env python3
"""
Which spellings are left as typed: the two questions of generate_left_as_typed.py at their limits, on made-up counts, and
what the finished table must and must not hold.

    python -m unittest test_generate_left_as_typed      (from tools/glide-dict; standard library only)
"""
import tempfile, unittest

from add_words import read_list, read_words
from generate_corrections import ASSETS
from generate_left_as_typed import (BORNE_LEAST, COST, IS_WORD, LARGEST, MAY_BE_WORD, RARELY_HIT, WELL_KNOWN, WORD_USED_LEAST, Listed, big_letters,
                                    choose, first_names, read_reviewed, read_table, verdict, write)
from app_words import NEVER_OFFERED, NEVER_WRITTEN, read_sets
from word_evidence import Evidence, load_list

WORDS = {"have": 240, "world": 220, "they'll": 200, "didn't": 215, "the": 255, "best": 230, "chilling": 160, "bigger": 200,
         "tonight": 215, "alarm": 200, "daddy": 180, "lucky": 200, "grieve": 175, "robyn": 175, "tally": 160, "guitar": 190,
         "like": 230, "look": 225, "looking": 220, "yet": 220, "yeet": 140}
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

    def test_a_rare_name_that_is_a_common_word_with_the_wrong_vowel(self):
        self.assertEqual("odd", where("guiter", surname=150, written=3e-8))
        self.assertEqual("always", where("guiter", surname=WELL_KNOWN, written=3e-8), "a name many know")
        self.assertEqual("always", where("tilly", surname=150, written=3e-8), "beside a rare word")

    def test_a_word_of_a_dictionary_gets_in_where_nobody_hits_it_by_mistake(self):
        known = {"kinds": frozenset({"word", "small"}), "hits": RARELY_HIT}
        self.assertEqual("always", where("alarn", written=WORD_USED_LEAST, **known))
        self.assertEqual("", where("alarn", written=0.9 * WORD_USED_LEAST, **known))
        self.assertEqual("", where("alarn", tweets=WORD_USED_LEAST, **known), "tweets alone say too little")
        self.assertEqual("", where("zorb", written=WORD_USED_LEAST, **known), "nothing would change it")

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
        self.assertEqual("always", where("lookin", **used), "the list has several corrections: `looking`, `look in`")
        self.assertEqual("", where("lookin", "look in", **used))
        self.assertEqual("always", where("gud", "good", kinds=frozenset({"slang"}), **used))
        self.assertEqual("odd", where("oktober", "October", written=1e-7, abroad=1e-4, misspelling=True))

    def test_what_the_counts_cannot_tell_from_a_word(self):
        for word in ("theyll", "didn", "didnt", "thebest", "havei", "nnhave", "tonights", "daddys"):
            self.assertEqual("", where(word, tweets=1e-3), word)
        self.assertEqual("always", where("daddys", tweets=1e-3, surname=500), "a name for all that")
        plural = {"tweets": 1e-3, "kinds": frozenset({"name"})}
        self.assertEqual("", where("daddys", **plural), "Wiktionary has the plural of any surname as a name")
        self.assertEqual("always", where("tallys", **plural), "of no ordinary word")
        self.assertEqual("always", where("thebest", tweets=1e-3, kinds=frozenset({"name"})))
        self.assertEqual("", where("heyyy", tweets=1e-3), "left alone without the table")
        self.assertEqual("", where("nthe", tweets=1e-3), "a line break and a word")
        self.assertEqual("always", where("nthe", tweets=1e-3, pages=9, web=1e-6), "the web has it too")
        self.assertEqual("", where("iike", spoken=1e-5), "read off the screen with an i for an l")
        self.assertEqual("", where("worldn", tweets=1e-3), "a word and a line break")
        self.assertEqual("", where("worldnn", tweets=1e-3), "or two")
        self.assertEqual("always", where("lookn", tweets=1e-3), "behind a verb a dropped `ing`")
        self.assertEqual("always", where("worldn", tweets=1e-3, surname=500), "a name")
        self.assertEqual("always", where("iike", spoken=1e-5, tweets=1e-5))

    def test_a_word_that_is_far_more_often_two_with_the_space_missed(self):
        slang = {"kinds": frozenset({"slang"}), "written": 5e-7}
        self.assertEqual("always", where("itis", joined=5e-7 / COST, **slang))
        self.assertEqual("", where("itis", joined=5e-7 / (COST - 1), **slang))
        self.assertEqual("odd", where("isso", joined=5e-7, abroad=1e-3, written=1e-7, tweets=1e-4), "Portuguese")

    def test_a_rare_form_is_listed_only_where_thumbs_hit_it(self):
        self.assertEqual("", where("modulo", written=1e-7, hits=1e-9))
        self.assertEqual("odd", where("wold", written=1e-7, hits=1e-6))

    def test_an_uncommon_form_needs_a_relative_and_evidence_of_its_own(self):
        words = ("initializer", "backstabbing", "shadowbanned", "tachycardia", "micrograms")
        listed = Listed(dict.fromkeys(words, 130), {}, rare={"uncountable"})

        def accepted(word, **changes):
            evidence = Evidence(kinds=frozenset({"small", "word"}), written=2e-8)._replace(**changes)
            return verdict(word, evidence, listed)[0] == "always"

        for word in ("initializers", "backstabbed", "shadowbanning", "tachycardic", "microgram", "uncountably"):
            self.assertTrue(accepted(word), word)
        self.assertFalse(accepted("unknowns"))
        self.assertFalse(accepted("initializers", kinds=frozenset()))
        self.assertFalse(accepted("initializers", seen=1))
        self.assertFalse(accepted("initializers", hits=6e-9))
        self.assertFalse(accepted("initializers", slips=1e-9))
        self.assertFalse(accepted("initializers", written=0, tweets=2e-8))
        self.assertFalse(accepted("initializers", misspelling=True))

    def test_missing_a_letter_is_not_enough_to_make_a_singular_or_plural(self):
        words = ("chairman", "chairmen", "housewife", "housewives", "publishes", "societies", "naked")
        listed = Listed(dict.fromkeys(words, 130), {})
        for word in ("chairmans", "housewifes", "publishe", "societie", "naking"):
            self.assertFalse(listed.related_form(word), word)

    def test_the_reviewed_file_has_the_last_word(self):
        class Known:
            def spellings(self): return ["tryna", "hav", "arvo"]
            def of(self, word): return Evidence(tweets=3e-5)

        always, odd, _ = choose(Known(), LISTED, {"hav": "never", "arvo": "odd", "yoink": "always", "have": "always"}, {})
        self.assertLessEqual({"tryna", "yoink"}, always)
        self.assertEqual({"arvo"}, odd)
        self.assertFalse({"hav", "have"} & always, "taken out, or in the list already")
        self.assertIn("cumshot", always, "never offered, so never taken away either")

    def test_a_swear_word_that_is_nearly_always_a_slip_is_no_exception(self):
        class Known:
            def spellings(self): return []
            def of(self, word): return Evidence(tweets=1e-6, hits=9e-6 if word == "kike" else 9e-7)

        always, odd, _ = choose(Known(), LISTED, {}, {})
        self.assertTrue("kike" in odd and "cumshot" not in odd)
        self.assertTrue("cumshot" in always and "kike" not in always)

    def test_a_word_put_into_the_list_stays_beside_a_common_one(self):
        class Known:
            def spellings(self): return []
            def of(self, word): return Evidence()

        always, _, _ = choose(Known(), LISTED, {}, {}, added={"yeet", "rizz", "Yett"})
        self.assertEqual({"yeet"}, always & {"yeet", "rizz", "yett"})

    def test_only_first_names_that_need_protection_and_have_support(self):
        class Register:
            given = {"timo": 100, "tima": 99, "tim": 500, "timmy": 200, "time": 300, "timme": 200,
                     "dont": 200, "tome": 200, "timee": 400, "timi": 100}

            def of(self, word):
                return Evidence(misspelling=word == "timme")

        listed = Listed({"time": 200, "done": 220, "don't": 210}, {}, rare={"tome"})
        self.assertEqual({"timo"}, first_names(Register(), listed, {"timi": "never"}, {"timee"}))

    def test_a_big_first_letter(self):
        class Known:
            spoken = {}
            web = {"dupont": (90, 9, {"DuPont": 60, "Dupont": 30}), "nato": (90, 9, {"NATO": 85, "Nato": 5}), "nasa": (90, 9, {"NASA": 90})}
            def of(self, word): return Evidence(surname=900 if word == "dupont" else 0)

        self.assertEqual(({"dupont"}, {"nato"}), big_letters(["DuPont", "NATO", "NASA", "Berlin", "the", "O'Brien"], Known()))

    def test_written_and_read_back(self):
        classes = [{"tryna", "arvo", "habe"}, {"jus", "carlie"}, {"dupont"}, {"nato", "gb"}, {"carlie", "timo"}]
        with tempfile.NamedTemporaryFile() as f:
            self.assertGreater(write(classes, f.name), 0)
            self.assertEqual(classes, read_table(f.name))


class FinishedTable(unittest.TestCase):
    """en_left_as_typed.txt as it ships."""

    @classmethod
    def setUpClass(cls):
        cls.always, cls.odd, cls.anywhere, cls.in_sentence, cls.given = read_table()
        cls.words = load_list()

    def test_sorted_small_letters_and_no_word_twice_in_the_spelling_classes(self):
        with open(ASSETS + "/en_left_as_typed.txt", encoding="ascii") as f:
            lines = [line.rstrip("\n") for line in f if not line.startswith("#")]
        spellings = [w for words in (self.always, self.odd, self.anywhere, self.in_sentence) for w in sorted(words)]
        self.assertEqual(spellings + sorted(self.given), lines)
        self.assertTrue(all(w.isalpha() and w.islower() for w in lines))
        self.assertEqual(len(spellings), len(set(spellings)))

    def test_first_names_may_also_be_among_odd_words(self):
        self.assertFalse(self.given & (self.always | self.anywhere | self.in_sentence | self.words.keys()))
        self.assertLessEqual({"carlie", "cristian"}, self.odd & self.given)
        self.assertIn("timo", self.given - self.odd)

    def test_of_the_list_only_words_of_today_and_other_capitals(self):
        self.assertEqual(set(), self.odd & self.words.keys())
        self.assertLessEqual(self.always & self.words.keys(), {w for w in read_words() if w.islower()})
        self.assertLessEqual({"yeet", "movin", "talkin", "comin"}, self.always)
        spelt = {w.lower(): w for w in read_list()}
        self.assertEqual([], [w for w in self.anywhere | self.in_sentence if spelt[w][1:] == spelt[w][1:].lower()])

    def test_names_that_are_as_right_with_a_big_first_letter(self):
        self.assertLessEqual(set("isis macdonald dupont demarco maclean lacroix leblanc mckenzie covid ikea".split()), self.anywhere)
        self.assertLessEqual(set("nato ngo unesco".split()), self.in_sentence)
        self.assertFalse(set("nasa ipad mccarthy youtube usb tv uk ai seo ceo".split()) & (self.anywhere | self.in_sentence))

    def test_frequent_slips_are_corrected(self):
        slips = """teh adn recieve wierd hte thier taht jsut becuase definately seperate alot untill wich waht whta
            hav yuo youu lovee tge tje uou yiu ahve hace wouls coulf promot proj conc toge confi brithday coffe favorit
            tommorow tomorow freind beleive accidently eachother noone nigger iwas sucha kike kikes nmy ncan nthe nget dowh wouid iike
            iove wasent betther trailor guiter docters cheak samual morring todai beeter fransisco thf thg dhis deffinately
            colledge hankerchief umberella rideing plateform nowdays goodmoring goodmorningg""".split()
        self.assertEqual([], [w for w in slips if w in self.always])

    def test_what_people_mean_stays(self):
        meant = """tryna finna chillin gettin nothin lil thot davido khadija yeet yeeting gatekeep wya heyy yayy arvo feck
            openai semaglutide pickleball neurodivergent zelensky tiktok nollywood lookin playin thinkin workin tryin sleepin
            makin havin drivin livin grifting photogs doomer forgor carrd whoopin lookn""".split()
        self.assertEqual([], [w for w in meant if w not in self.always and w not in self.words])
        names = "kaiden fynn zoya remi yeung saad hodnett".split()
        self.assertEqual([], [w for w in names if w not in self.always and w not in self.words])
        self.assertEqual([], [w for w in ("neve", "seren", "cristian", "pease") if w not in self.odd])
        self.assertEqual([], [w for w in ("habe", "gane", "jus", "becoz", "sm") if w not in self.odd and w not in self.words])

    def test_no_contraction_no_two_words_and_no_line_break(self):
        rubbish = """iknow thebest ithink idont nnwhat nnandroid didn wouldn hasn isn youll theyll theyve aint yall cmon thats
            dont everyones tonights somebodys daddys companys partys babys flys itis thati dueto tomy andi newyork peoplen
            todayn friendsn worldnn""".split()
        self.assertEqual([], [w for w in rubbish if w in self.always | self.odd])

    def test_the_reviewed_file_is_followed(self):
        for word, said in read_reviewed().items():
            if word not in self.words:
                self.assertEqual((said == "always", said == "odd"), (word in self.always, word in self.odd), word)

    def test_a_swear_word_is_listed_or_left_alone(self):
        reviewed = read_reviewed()
        known = self.words.keys() | self.always | reviewed.keys()
        self.assertLess(len(NEVER_WRITTEN - known), 5, "and those are nearly always slips")
        self.assertLessEqual(NEVER_WRITTEN - known, self.odd)


class Offensive(unittest.TestCase):

    def test_both_sets_are_read_out_of_the_code(self):
        self.assertIn("fucking", NEVER_OFFERED)
        self.assertIn("sex", NEVER_WRITTEN - NEVER_OFFERED)
        self.assertLessEqual({"faggot", "porn"}, NEVER_OFFERED, "a slur and porn, in lists of their own there")
        self.assertEqual((frozenset({"a", "b", "d", "e"}), frozenset({"c"})), read_sets(
            'val SLURS = words(\n"""d""")\n val SWEAR_WORDS = words(\n"""\n a\n b\n""",)\n'
            ' val PORN = words("""e""")\n val NEVER_OFFERED = SWEAR_WORDS + PORN + SLURS\n'
            ' val NEVER_WRITTEN = words(\n"""c""")'))


if __name__ == "__main__":
    unittest.main()
