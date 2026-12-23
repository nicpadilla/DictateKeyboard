#!/usr/bin/env python3
"""
Generate `en_added_capitals.tsv`: the words the English list writes small although people write them with a capital (`jess`,
`nasa`, `ipad`), or with the wrong ones (`Wikileaks`), and how they are written. Puts them into en.json as well
(add_words.py).

    python web_counts.py                 # once; needs pyarrow
    python generate_added_words.py
    python generate_capitals.py [--explain WORD ...]

The keyboard writes a word as the list spells it when it is typed all small, or with only the big first letter the
keyboard may have set itself, so a wrong capital here is a wrong capital in everything people type. A word that is a name
and something else too (`frank`, `bill`, `may`) stays small: there the word before decides (en_capitals.txt).

Two witnesses, both counted by word_evidence.py: subtitles (many words, few brands, the start of a sentence counted like
the rest) and web pages of today (only inside sentences). How often they may write a word small depends on whether
Wiktionary has a word of its own in small letters: `bob` is a haircut and `carol` a song (ORDINARY), while whoever writes
`iphone` or `javascript` was in a hurry (ONLY_A_NAME).
  * Both write it with a capital: in, as the web writes it (`SEO`, `IoT`, where subtitles have `Seo`).
  * The web alone, seen often enough (`LinkedIn`, `Xbox`): in, unless subtitles write it small more often than EVERYDAY:
    `iso` and `dev` are capitals on the web and words in speech.
  * Subtitles alone, where the web has it too seldom: in, if a list of names has it (`Zoey`).
Never in, whatever they say:
  * a spelling of chat (`omg`, `idk`), which people write small, and a swear word;
  * what phone typists hit by mistake often enough, or that two words make with the space missed: with `AMD` in the list,
    "you amd me" would be written with it, and nothing would put `and` in its place. People have to use the word HIT_COST
    times as often as that, and SEEN_COST times as often as the phone study saw it as a slip.

  * other capitals than a big first letter, where the word is a name written with that alone as often: `ira` is a savings
    plan and somebody's name, `lan` a network and a family's. Which one is meant nobody can tell, so it stays as it was.

And some words of the list that have other capitals are as right with a big first letter alone, if that is how they are typed
(with_big_letter): `Dupont`, `Isis`, `Nato`. generate_left_as_typed.py puts those into its table.

en_capitals_reviewed.txt overrides all of it: a spelling a line, small for a word that stays small, with the reason.
A possessive goes with its name (`nasa's`), also with one the list writes right or generate_added_words.py added (`eu's`).
"""
import argparse, collections, os, sys
from typing import NamedTuple

from add_words import CAPITALS, list_before, read_words, rewrite
from app_words import CHAT_SPELLINGS, NEVER_WRITTEN
from word_evidence import SPELLING, Evidence, Sources

HERE = os.path.dirname(os.path.abspath(__file__))
REVIEWED = os.path.join(HERE, "en_capitals_reviewed.txt")

# How often each source has to hold a word before it says anything; the web more often where it is the only one.
SPOKEN_LEAST, WEB_LEAST, WEB_ALONE_LEAST = 100, 20, 40


class Small(NamedTuple):
    """The share of a word's uses that may be small in each source."""
    spoken: float
    web: float
    web_alone: float


ORDINARY = Small(spoken=0.03, web=0.05, web_alone=0.03)
# A capital nobody wants annoys about five times as much as one left out: one small in six is the most that can be borne.
ONLY_A_NAME = Small(spoken=0.10, web=1 / 6, web_alone=1 / 6)
EVERYDAY = 0.30

HIT_COST, SEEN_COST = 3, 4
# Subtitles shout: a name of this many letters that they have in capitals only is written like any other.
SHOUTED = 5

# A word with other capitals is as right with a big first letter alone (with_big_letter) where that is how so many of its
# uses with a capital look: at the start of a sentence, where the keyboard set that letter, and inside one, where the user
# did. Newspapers write `Nato`, one page in twenty. Fewer do where it is also a name that subtitles write so (`Hud`), but
# whoever writes `Ai` means `AI`, for all the people of that name.
AS_RIGHT, ALSO_RIGHT, ALSO_RIGHT_LEAST = 0.15, 0.04, 3
NAME_ALSO_RIGHT = 0.01
# With a capital inside, only a name may be spelt both ways (`DuPont`, `McKenzie`), and that often. `Youtube` is no name.
SPELT_BOTH_WAYS = 0.12
# So many children, or bearers of a surname, make it a name people write; two letters (`TJ`) are more often initials.
CHILDREN, BEARERS = 100, 100


class Witness:
    """How one source spells one word: how often it has it, which share of that small, and its commonest other spelling."""

    def __init__(self, word: str, forms: dict):
        self.word, self.forms = word, forms
        self.seen = sum(forms.values())
        self.small = forms.get(word, 0) / self.seen if self.seen else 0.0
        self.capital = max((s for s in forms if s != word), key=lambda s: (forms[s], s), default="")

    def with_big_letter(self, least: int) -> float:
        """Which share of the uses with a capital have a big first letter and no other, if there are [least] or more of it."""
        times = self.forms.get(self.word.capitalize(), 0)
        return times / (self.seen - self.forms.get(self.word, 0)) if times >= least else 0.0

    def says(self, least: int, small: float) -> str:
        """The spelling with a capital, if this source is sure enough of it, or ""."""
        return self.capital if self.seen >= least and self.small <= small else ""


def spelling_of(word: str, spoken: Witness, web: Witness, e: Evidence) -> tuple[str, str]:
    """(the spelling with its capitals or "", why) for [word], which the list writes small."""
    if word in CHAT_SPELLINGS or word in NEVER_WRITTEN:
        return "", "chat or a swear word"
    may = ORDINARY if "small" in e.kinds else ONLY_A_NAME
    said = spoken.says(SPOKEN_LEAST, may.spoken)
    if said and web.says(WEB_LEAST, may.web):
        return web.capital, "subtitles and web"
    if said and web.seen < WEB_LEAST:
        if not e.is_name:
            return "", "subtitles alone, no name"
        shouted = said.isupper() and len(word) >= SHOUTED and "abbreviation" not in e.kinds
        return said.capitalize() if shouted else said, "subtitles, a name"
    if web.says(WEB_ALONE_LEAST, may.web_alone):
        if spoken.seen >= SPOKEN_LEAST and spoken.small > EVERYDAY:
            return "", "small in subtitles"
        return web.capital, "web"
    return "", "small on the web" if said else "small, or too rare to tell"


def has_more_capitals(spelling: str) -> bool:
    """Whether there is more to [spelling] than a big first letter: `NASA`, `iPad`, `McCarthy`."""
    return spelling[1:] != spelling[1:].lower()


def is_first_name(word: str, e: Evidence) -> bool:
    return e.given >= CHILDREN and len(word) > 2


def as_often_a_name(spelling: str, spoken: Witness, web: Witness, e: Evidence) -> bool:
    """Whether [spelling], other capitals than a big first letter, stands for something else than a name of the same letters
    that people write as often: `IRA`, `LIV`, `LAN`. Not `DuPont`: however it is written, it is one name."""
    if not has_more_capitals(spelling) or spoken.with_big_letter(SPOKEN_LEAST) < 0.5:
        return False
    return is_first_name(spelling, e) or \
        spelling.isupper() and e.surname >= BEARERS and web.with_big_letter(ALSO_RIGHT_LEAST) >= AS_RIGHT


def with_big_letter(spelling: str, spoken: Witness, web: Witness, e: Evidence) -> str:
    """Where [spelling], which has other capitals, is as right with a big first letter alone: "anywhere", "in a sentence",
    that is where the user typed the capital themselves, or ""."""
    said, on_web = spoken.with_big_letter(SPOKEN_LEAST), web.with_big_letter(ALSO_RIGHT_LEAST)
    is_name = e.given > 0 or e.surname >= BEARERS
    if not spelling.isupper():
        return "anywhere" if is_first_name(spelling, e) or is_name and max(said, on_web) >= SPELT_BOTH_WAYS else ""
    if on_web >= AS_RIGHT or is_first_name(spelling, e) and said >= 0.5:
        return "anywhere"
    return "in a sentence" if on_web >= (NAME_ALSO_RIGHT if is_name and said >= 0.5 else ALSO_RIGHT) else ""


def hit_too_often(e: Evidence) -> bool:
    """Whether phone typists hit the word by mistake too often for a capital: see the module's docstring."""
    return e.used < HIT_COST * (e.hits + e.joined) or e.seen >= 2 and e.used < SEEN_COST * e.seen_share


def recased(spelling: str, spoken: Witness, web: Witness) -> str:
    """The spelling both sources have for a word the list writes with a big first letter only (`Wikileaks`), or ""."""
    said = spoken.says(SPOKEN_LEAST, ONLY_A_NAME.spoken)
    return said if said == web.says(WEB_LEAST, ONLY_A_NAME.web) and has_more_capitals(said) and not has_more_capitals(spelling) else ""


def read_reviewed(path: str = REVIEWED) -> dict:
    """Word in lower case to the spelling it is to have, from en_capitals_reviewed.txt: `spelling<TAB>reason`."""
    out = {}
    with open(path, encoding="utf-8") as f:
        for number, line in enumerate(f, 1):
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            spelling, _, reason = line.partition("\t")
            if not reason or spelling.lower() in out:
                raise SystemExit(f"error: {os.path.basename(path)}, line {number}: {line!r}")
            out[spelling.lower()] = spelling
    return out


def choose(words: dict, sources, reviewed: dict, added=()) -> tuple[list, dict]:
    """(rows of (spelling before, spelling now, why) in the list's order, why not to the words) for the list [words], which
    [added] will join as they are spelt."""
    now, refused = {}, collections.defaultdict(list)
    for before in words:
        word = before.lower()
        if word in reviewed:
            if reviewed[word] != before:
                now[before] = reviewed[word], "read by hand"
            continue
        if not SPELLING.fullmatch(word):
            continue
        spoken = Witness(word, sources.spoken.get(word, {}))
        web = Witness(word, sources.web.get(word, (0, 0, {}))[2])
        if before != word:
            spelling = recased(before, spoken, web)
            if spelling and not as_often_a_name(spelling, spoken, web, sources.of(word)):
                now[before] = spelling, "subtitles and web"
            continue
        spelling, why = spelling_of(word, spoken, web, sources.of(word))
        if spelling and as_often_a_name(spelling, spoken, web, sources.of(word)):
            spelling, why = "", f"as often a name: {spelling}"
        if spelling and hit_too_often(sources.of(word)):
            spelling, why = "", f"hit by mistake: {spelling}"
        if spelling:
            now[before] = spelling, why
        else:
            refused[why.partition(":")[0]].append(word)
    names = {word.lower(): now[word][0] if word in now else word for word in words} | {word.lower(): word for word in added}
    for before in words:  # a possessive follows its name
        name = names.get(before[:-2].lower(), "") if before.endswith("'s") and before not in now else ""
        if name != name.lower() and (before == before.lower() or before[:-2] in now):
            now[before] = name + "'s", "like " + name
    return [(before, *now[before]) for before in words if before in now], refused


HEADER = """\
Capitals of words of the English list: spelling before, spelling now, which source says so. Written by
generate_capitals.py; edit that, or en_capitals_reviewed.txt, not this file. add_words.py puts them into en.json.
Counted in OpenSubtitles 2024 (OPUS) and FineWeb (ODC-BY 1.0); names by Wiktionary (CC BY-SA 4.0), the Office for
National Statistics (Open Government Licence v3.0) and the US census. See ATTRIBUTION.md."""


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--explain", nargs="+", default=[], help="say what the sources have for these words, write nothing")
    ap.add_argument("--refused", action="store_true", help="also print what stays small although a source has a capital")
    a = ap.parse_args()
    words = list_before()
    sources = Sources({w.lower(): value for w, value in words.items()}, more=(w.lower() for w in words))
    rows, refused = choose(words, sources, read_reviewed(), read_words())
    if a.explain:
        now = {before.lower(): (spelling, why) for before, spelling, why in rows}
        because = {word: why for why, group in refused.items() for word in group}
        for word in map(str.lower, a.explain):
            said = [f"{name} {w.capital or '-'}, small {w.small:.0%} of {w.seen}" for name, w in
                    (("subtitles", Witness(word, sources.spoken.get(word, {}))),
                     ("web", Witness(word, sources.web.get(word, (0, 0, {}))[2])))]
            print(f"{word}: {' '.join(now.get(word, ('stays', because.get(word, 'as it is'))))}; {'; '.join(said)}")
        return
    rewrite(CAPITALS, HEADER, rows)
    for why, n in collections.Counter(why.partition(" ")[0] if why.startswith("like") else why for *_, why in rows).most_common():
        sys.stderr.write(f"  {n:>6}  {why}\n")
    for why, group in sorted(refused.items()):
        sys.stderr.write(f"  {len(group):>6}  not: {why}\n")
        if a.refused and why not in ("small, or too rare to tell",):
            print(f"{why}: {' '.join(group)}")


if __name__ == "__main__":
    main()
