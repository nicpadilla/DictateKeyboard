#!/usr/bin/env python3
"""
Generate `en_left_as_typed.txt`: spellings the English word list lacks that people mean, so that nothing changes them at
Space, no missed space is read into them and the spell checker does not underline them. Protection only: none of them is
ever offered, completed or corrected to.

    python web_counts.py                 # once; needs pyarrow
    python generate_left_as_typed.py [--explain WORD ...]

In real text this is where most harm was left: slang (`tryna`, `finna`), a dropped g (`chillin`), names (`Davido`),
foreign words and jargon, which are in no word list a keyboard can afford and are one slip from a word that is. The trap
is a frequent slip, since `teh` is frequent too. Two questions decide, both from word_evidence.py's counts:

  1. Is it a word? Some text holds it IS_WORD times as often as slips of listed words would put it there. Between 5 and 30
     times most are slips (`brithday`, `favorit`).
  2. What does leaving it alone cost? People writing English use it COST times as often as phone typists hit it by mistake.
     A key hit beside the one meant is twenty times as frequent at the keyboard as in finished text, a word cut short is a
     slip too (`promot`, `conc`), and so are two words with the space between them missed (`itis`). A spelling the phone
     study saw as a slip SEEN_LEAST times or more has to be used three times as often as that.

**Always left as typed** is what passes both and is used at least five times in ten million words, or stands on five pages
or more of the web of today. Beside those, by an easier way in, what a list of names or a dictionary of slang vouches for
and hardly anybody ever hits by mistake (RARELY_HIT): too new or too rare to be counted (`rizz`, `Khadija`), but leaving it
alone costs nothing. And names many people bear (BORNE_LEAST), however seldom texts hold them, where they pass the second
question (`Kaiden`, `Hodnett`): the registers count people, and that says how often a name is written.

Hunspell's rare forms (en_rare_forms.txt) are words by a dictionary, and the keyboard always leaves them as typed without
this table naming them, but for those that fail the second question: `wold` and `sere` are `world` and `were` far more
often. Those are listed among odd words here.

**Among odd words** is what passes only the first question, or only at five times (`habe`, `jus`), what a list of
misspellings holds that is a common word of another language (`oktober`), and a name that fails the second question
(`Neve`) or is a common word misspelt (`luckey`, `greive`, `Cristian`): left alone with a capital in mid-sentence, where it
is a name, and where the words before are no plain English, as in a German sentence or a message full of slang. Elsewhere
they are slips more often.

Never in either, whatever the counts say: what a list of misspellings holds, but for the two kinds people write on purpose
(on_purpose); contractions without their apostrophe, and the stems a tokeniser leaves of them (`theyll`, `doesn`); two
listed words typed as one (`thebest`, `itis`), which would switch off the split of a missed space; `nn` before a word, which
is what the source made of line breaks; and the possessive of a word that takes no plural, or spells it another way
(`tonights`, `daddys`).

en_left_reviewed.txt overrides all of it, a line a word with the reason: what people write today and no count shows, and
what passes and should not. And the swear words and slurs the list leaves out (OffensiveWords.kt) are always left: the
keyboard never brings one up, nor turns one into something else.

The table must stay under LARGEST once packed. --without-names leaves out what only a list of names vouches for: 100 KB less.

It is shared under CC BY-SA 4.0, because it is chosen with wordfreq's and Wiktionary's data.
"""
import argparse, collections, os, re, sys, zlib

from add_words import with_capitals
from generate_corrections import ASSETS
from app_words import NEVER_WRITTEN
from slips import NEAR
from word_evidence import Evidence, Sources, load_list, read_pairs

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(ASSETS, "en_left_as_typed.txt")
REVIEWED = os.path.join(HERE, "en_left_reviewed.txt")
ODD_MARK = "# among odd words"

IS_WORD, MAY_BE_WORD = 30, 5
COST = 4
SEEN_LEAST, SEEN_COST = 2, 3
USED_LEAST = 5e-7
RARELY_HIT = 1e-8
NAME_USED_LEAST, NAME_PAGES = 2e-8, 2
BORNE_LEAST = 2e-8  # 120 children, or 1,600 grown-ups
LARGEST = 400_000

# A listed word at least this frequent draws slips that matter: what is one slip from it needs a place in the table.
SLIPPED_LEAST = 150
COMMON_LEAST = 205
# An ordinary word at least this frequent is misspelt often enough to be put right where nobody but a namesake is lost.
MISSPELT_LEAST = 170

LETTERS = "abcdefghijklmnopqrstuvwxyz"
DRAWN_OUT = re.compile(r"(.)\1\1")  # the keyboard leaves three equal letters alone by itself

# Nouns without a plural in `s`: with one, a possessive that lost its apostrophe.
NO_PLURAL = frozenset("""
    he she it that what who where when why how there here let someone everyone anyone somebody everybody anybody nobody
    something everything nothing anything men women children people else another today tonight tomorrow yesterday child
    wife life knife wolf thief half calf shelf loaf leaf mouse goose foot tooth public alzheimer parkinson
    """.split())


class Listed:
    """What the word list and the pair table say about a spelling they lack."""

    def __init__(self, words: dict, pairs, rare=frozenset(), capitals=frozenset()):
        """[words]: word in lower case to value. [pairs]: (first, second) that stand together in text. [rare]: the forms
        of en_rare_forms.txt. [capitals]: which of [words] the list writes with a capital."""
        self.words, self.pairs, self.rare = words, pairs, rare
        self.ordinary = {w for w, value in words.items() if value >= MISSPELT_LEAST and w not in capitals}
        self.strong = {w for w, value in words.items() if value >= SLIPPED_LEAST and w.isalpha()}
        self.common = {w for w, value in words.items() if value >= COMMON_LEAST and w.isalpha() and len(w) >= 3}
        with_mark = [w for w in words if "'" in w]
        self.contractions = {w.replace("'", "") for w in with_mark if not w.endswith("'s")}
        self.contractions |= {w[:-2] for w in with_mark if w.endswith("n't")}

    def beside(self, word: str) -> bool:
        """Whether one edit makes [word] a word common enough to be put in its place."""
        strong = self.strong
        for i in range(len(word) + 1):
            head, tail = word[:i], word[i:]
            if tail and (head + tail[1:] in strong or len(tail) > 1 and head + tail[1] + tail[0] + tail[2:] in strong):
                return True
            if any(head + c + tail in strong or tail and head + c + tail[1:] in strong for c in LETTERS):
                return True
        return False

    def mis_hit(self, word: str) -> bool:
        """Whether [word] is one of the commonest words with a key hit beside, or with two letters swapped."""
        return any(word[:i] + key + word[i + 1:] in self.common for i, c in enumerate(word) for key in NEAR[c]) or \
            any(word[:i] + word[i + 1] + word[i] + word[i + 2:] in self.common for i in range(len(word) - 1))

    def misspelt(self, word: str) -> bool:
        """Whether [word] is how people who know no better write an ordinary word: a letter doubled, or one of a double left
        out (`faithfull`), two letters swapped (`greive`), `ey` for `y` (`luckey`) or an `e` at the end (`tale`, `teale`)."""
        meant = {word[:i] + word[i + 1:] for i in range(1, len(word)) if word[i] == word[i - 1]}
        meant |= {word[:i] + word[i] + word[i:] for i in range(len(word))}
        meant |= {word[:i] + word[i + 1] + word[i] + word[i + 2:] for i in range(len(word) - 1)}
        meant |= {word.removesuffix("e"), word + "e"} | ({word[:-2] + "y"} if word.endswith("ey") else set())
        return not self.ordinary.isdisjoint(meant)

    def rubbish(self, word: str, evidence: Evidence) -> str:
        """Which kind of non-word [word] is that the counts cannot tell from one, or ""."""
        if word in self.contractions:
            return "a contraction without its apostrophe, or its stem"
        if word.startswith("nn") and word[2:] in self.words:
            return "a line break and a word"
        noun = word[:-1] if word.endswith("s") else ""
        if noun in NO_PLURAL or noun in self.words and noun[-1] == "y" and noun[-2:-1] not in "aeiou" and not evidence.is_name:
            return "a possessive without its apostrophe"
        known = evidence.kinds & {"word", "name", "slang"} or evidence.is_name or evidence.abroad >= 3e-7
        dropped_g = word.endswith("in") and word + "g" in self.words
        if not known and not dropped_g and any((word[:i], word[i:]) in self.pairs for i in range(1, len(word))):
            return "two words typed as one"
        return ""


def worth_leaving(e: Evidence) -> bool:
    """The second question: people use it COST times as often as phones hit it, and SEEN_COST times as often as the phone
    study saw it as a slip."""
    return e.used >= COST * (e.hits + e.joined) and not often_a_slip(e)


def often_a_slip(e: Evidence) -> bool:
    return e.seen >= SEEN_LEAST and e.used < SEEN_COST * e.seen_share


def rarely_hit(e: Evidence) -> bool:
    return e.hits + e.joined <= RARELY_HIT and not often_a_slip(e)


def on_purpose(word: str, e: Evidence, fix: str) -> bool:
    """Whether a spelling on a list of misspellings ([fix] its correction there, or "") is one people choose: a dropped g
    (`gettin`), or what Wiktionary calls slang (`gud`)."""
    return word.endswith("in") and fix == word + "g" or "slang" in e.kinds


def verdict(word: str, e: Evidence, listed: Listed, fix: str = "", names: bool = True) -> tuple[str, str]:
    """("always", "odd" or "", why) for [word], a spelling the list lacks."""
    where, why = by_the_counts(word, e, listed, fix, names)
    if where == "always" and e.is_name and not e.kinds & {"word", "slang"} and not e.foreign and listed.misspelt(word):
        return "odd", "a name, and a common word misspelt"
    return where, why


def by_the_counts(word: str, e: Evidence, listed: Listed, fix: str, names: bool) -> tuple[str, str]:
    """[verdict] but for the names that are a word misspelt: the counts know slips of the thumbs, not of the mind."""
    if DRAWN_OUT.search(word):
        return "", "drawn out: left alone without the table"
    if word in listed.rare:
        if worth_leaving(e) or rarely_hit(e):
            return "", "a rare form, left alone without the table"
        return "odd", "a rare form phones hit by mistake"
    if why := listed.rubbish(word, e):
        return "", why
    if e.english < COST * e.joined:  # tweets say nothing here: they are full of `#newyork`
        return "odd" if e.foreign else "", "two words with the space missed, more often than a word"
    sure = e.is_word(IS_WORD) and (e.most >= USED_LEAST or e.pages >= 5)
    many_bear_it = names and e.borne >= BORNE_LEAST
    if e.misspelling and not (sure and worth_leaving(e) and on_purpose(word, e, fix)):
        if many_bear_it:
            return "odd", "a misspelling, but a name many bear"
        return ("odd", "a misspelling, but a word abroad") if e.foreign and e.is_word(IS_WORD) else ("", "a misspelling")
    if sure and worth_leaving(e):
        if only_old_tweets(e) and listed.mis_hit(word):
            return "odd", "only tweets of 2013 know it, one slip from a common word"
        return "always", "used, and seldom hit by mistake"
    if many_bear_it:
        return ("always", "a name many bear") if worth_leaving(e) else ("odd", "a name many bear, but phones hit it too")
    if rarely_hit(e):
        if names and e.is_name and (e.used >= NAME_USED_LEAST or e.pages >= NAME_PAGES):
            return "always", "a name nobody hits by mistake"
        if "slang" in e.kinds and listed.beside(word):
            return "always", "slang nobody hits by mistake"
    if e.is_word(MAY_BE_WORD) and e.most >= USED_LEAST:
        return "odd", "a word, but not surely, or one phones hit by mistake"
    return "", "too rare to tell from a slip"


def only_old_tweets(e: Evidence) -> bool:
    return not e.kinds and not e.is_name and e.abroad < 3e-7 and e.pages < 2 and e.english < e.tweets


def read_reviewed(path: str = REVIEWED) -> dict:
    """Word to "always", "odd" or "never", from en_left_reviewed.txt: `word<TAB>class<TAB>reason`."""
    out = {}
    with open(path, encoding="utf-8") as f:
        for number, line in enumerate(f, 1):
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            cells = line.split("\t")
            if len(cells) != 3 or cells[1] not in ("always", "odd", "never") or cells[0] in out:
                raise SystemExit(f"error: {os.path.basename(path)}, line {number}: {line!r}")
            out[cells[0]] = cells[1]
    return out


def choose(sources, listed: Listed, reviewed: dict, fixes: dict, names: bool = True) -> tuple[set, set, dict]:
    """(always, among odd words, why to how many) over everything [sources] knows. [fixes]: misspelling to correction."""
    always, odd, reasons = set(), set(), collections.Counter()
    for word in sorted(set(sources.spellings()) | listed.rare):
        if len(word) < 3 or word in listed.words or word in reviewed:
            continue
        where, why = verdict(word, sources.of(word), listed, fixes.get(word, ""), names)
        reasons[where or "neither", why] += 1
        if where:
            (always if where == "always" else odd).add(word)
    for word, where in reviewed.items():
        if where != "never" and word not in listed.words:
            (always if where == "always" else odd).add(word)
    # What the keyboard never offers it never takes away either (OffensiveWords.kt).
    always |= {w for w in NEVER_WRITTEN if w not in listed.words and w not in reviewed}
    return always, odd, reasons


HEADER = f"""\
Spellings the English word list lacks that people mean: left as typed, never offered. After the line "{ODD_MARK}":
left as typed only with a capital in mid-sentence, and where the words before are no plain English.
Generated by tools/glide-dict/generate_left_as_typed.py; edit that, or en_left_reviewed.txt, not this file.

Chosen with data from these sources; none of their text is in here:
  wordfreq, by Robyn Speer, https://github.com/rspeer/wordfreq . CC BY-SA 4.0
  Wiktionary, by its contributors, as extracted by wiktextract, https://kaikki.org . CC BY-SA 4.0
  FineWeb, by Hugging Face, https://huggingface.co/datasets/HuggingFaceFW/fineweb . ODC-BY 1.0, and the terms of use of
    Common Crawl, https://commoncrawl.org/terms-of-use
  GloVe's Twitter vectors, by J. Pennington, R. Socher and C. Manning, https://nlp.stanford.edu/projects/glove . PDDL 1.0
  OpenSubtitles 2024 by way of OPUS, https://opus.nlpl.eu , http://www.opensubtitles.org
  ITE Typing dataset, by Katri Leino, https://doi.org/10.5281/zenodo.12528163 . CC BY 4.0
  First names in England and Wales, Office for National Statistics. Open Government Licence v3.0
  Surnames of the 2000 census, US Census Bureau, public domain; FiveThirtyEight's copy, CC BY 4.0

This file is shared under CC BY-SA 4.0, https://creativecommons.org/licenses/by-sa/4.0/ . It is not covered by the
Apache-2.0 license of the app's code."""


def write(always: set, odd: set, path: str) -> int:
    """Writes the table, and returns how large it is packed."""
    lines = [f"# {h}".rstrip() for h in HEADER.split("\n")] + sorted(always) + [ODD_MARK] + sorted(odd - always)
    data = ("\n".join(lines) + "\n").encode("ascii")
    packed = len(zlib.compress(data, 9))
    if packed > LARGEST:
        raise SystemExit(f"error: {packed} bytes packed, more than {LARGEST}")
    with open(path, "wb") as f:
        f.write(data)
    return packed


def read_rare() -> frozenset:
    """The forms of en_rare_forms.txt that are written small, as the keyboard finds them."""
    with open(os.path.join(ASSETS, "en_rare_forms.txt"), encoding="utf-8") as f:
        return frozenset(w for w in (line.rstrip("\n") for line in f) if w.isascii() and w.isalpha() and w.islower())


def read_table(path: str = OUT) -> tuple[set, set]:
    """(always, among odd words) of the finished table."""
    always, odd = set(), set()
    here = always
    with open(path, encoding="ascii") as f:
        for line in f:
            line = line.rstrip("\n")
            if line == ODD_MARK:
                here = odd
            elif not line.startswith("#"):
                here.add(line)
    return always, odd


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--explain", nargs="+", default=[], help="say why these words are in the table or not, write nothing")
    ap.add_argument("--without-names", action="store_true")
    ap.add_argument("--out", default=OUT)
    a = ap.parse_args()
    pairs = read_pairs()
    listed = Listed(load_list(), pairs, read_rare(), with_capitals())
    reviewed = read_reviewed()
    sources = Sources(listed.words, more=[*a.explain, *listed.rare], pairs=pairs)
    if a.explain:
        for word in a.explain:
            said = ("in the list", "") if word in listed.words else (reviewed[word], "reviewed") if word in reviewed else \
                verdict(word, sources.of(word), listed, sources.fixes.get(word, ""), not a.without_names)
            print(f"{word}: {said[0] or 'neither'}: {said[1]}")
        return
    always, odd, reasons = choose(sources, listed, reviewed, sources.fixes, not a.without_names)
    for (where, why), n in sorted(reasons.items(), key=lambda kv: -kv[1]):
        sys.stderr.write(f"  {n:>8}  {where}: {why}\n")
    packed = write(always, odd, a.out)
    sys.stderr.write(f"  wrote {a.out}: {len(always)} words always, {len(odd - always)} among odd words, {packed} bytes packed\n")


if __name__ == "__main__":
    main()
