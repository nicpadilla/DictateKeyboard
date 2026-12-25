#!/usr/bin/env python3
"""
Generate `en_added_words.tsv`: words people write that english_words.py's corpora, of 2018 and older, hold too seldom or
not at all. Puts them into en.json as well (add_words.py), where they complete, can be swiped and are offered for a slip.

    python web_counts.py                       # once; needs pyarrow
    python generate_added_words.py
    python generate_capitals.py                # and what depends on which words are listed
    python generate_rare_forms.py
    python generate_left_as_typed.py
    python generate_corrections.py --refit
    python pack_tables.py

Three ways in:
  * en_words_of_today.txt: slang, brands, names and words of other Englishes, chosen by hand. The words of the last few
    years have no other source: in 91 million words of web pages `rizz` and `delulu` do not occur.
  * Text (word_evidence.py): what people writing English use at least USED_LEAST of the time, in wordfreq or on WEB_PAGES
    pages of today, and a dictionary or a list of names knows. No other language's words, but for common names.
  * The most read articles of the English Wikipedia: names read about NEWS_VIEWS times in two years (`Mamdani`, `Yamal`).
None gets in that generate_left_as_typed.py would not always leave as typed: a listed word is never taken for a slip, so
one that phones hit by mistake would swallow the slip. By hand it needs only the second of that generator's two questions,
since nobody has to be told that it is a word. No swear word (OffensiveWords.kt), and nothing under [out] in the hand list.

Capitals are decided as generate_capitals.py does, or as the hand list spells the word. A word both ways, or of which
nobody knows, stays out: a wrong capital is worse than no completion.

Values are the list's own scale: the median value of the listed words that are as frequent, and never less than ORDINARY.
Below that the keyboard has to be much surer of a word before it puts a slip in it right at Space (CorrectionOdds.RARE_BELOW),
which is meant for words more people meet in a list than in a text. These are words of today, most of them counted in texts
older than they are. Of simulated slips in them 73 in 100 are put right with it and 34 without; of 10,018 names one letter
from one of them, 7 more are taken for it. Only [offered] in the hand list stays below.
"""
import argparse, bisect, collections, math, os, re, statistics, sys

from add_words import WORDS, list_before, rewrite, with_capitals
from app_words import CHAT_SPELLINGS, NEVER_WRITTEN
from generate_capitals import ONLY_A_NAME, Witness, as_often_a_name, spelling_of
from generate_left_as_typed import Listed, rarely_hit, read_rare, read_reviewed, verdict, worth_leaving
from word_evidence import SPELLING, Evidence, Sources, names_in_the_news, read_pairs

HERE = os.path.dirname(os.path.abspath(__file__))
BY_HAND = os.path.join(HERE, "en_words_of_today.txt")

# By hand a contraction may come in as well: `what'd`.
BY_HAND_SPELLING = re.compile(SPELLING.pattern + r"|[a-z]+'[a-z]+")

USED_LEAST = 5e-7
WRITTEN_LEAST, WEB_PAGES = 3e-7, 10
NEWS_VIEWS = 1_500_000
# Above these a word of another language is a name in English too.
GIVEN_LEAST, SURNAME_LEAST = 100, 5000

ORDINARY, OFFERED = 150, 149


def read_by_hand(path: str = BY_HAND) -> dict:
    """Section ("known", "offered", "out") to its words, as spelt."""
    out = {"known": [], "offered": [], "out": []}
    section, seen = None, {}
    with open(path, encoding="utf-8") as f:
        for number, line in enumerate(f, 1):
            line = line.strip()
            if line.startswith("["):
                section = out[line.strip("[]")]
            elif line and not line.startswith("#"):
                for word in line.split():
                    if not BY_HAND_SPELLING.fullmatch(word.lower()) or word.lower() in seen:
                        raise SystemExit(f"error: {os.path.basename(path)}, line {number}: {word}, "
                                         f"{'also in line %d' % seen[word.lower()] if word.lower() in seen else 'no word'}")
                    seen[word.lower()] = number
                    section.append(word)
    return out


class Scale:
    """The value of a word of the list by how frequent it is: the median of the listed words around that frequency."""

    STEP = 0.1  # powers of ten

    def __init__(self, words):
        """[words]: (share of the text, value) of listed words."""
        groups = collections.defaultdict(list)
        for share, value in words:
            groups[self._step(share)].append(value)
        self.steps, self.values = [], []
        for step in sorted(groups):
            median = round(statistics.median(groups[step]))
            self.steps.append(step)
            # More frequent is never worth less.
            self.values.append(max(median, self.values[-1]) if self.values else median)

    def _step(self, share: float) -> int:
        return math.floor(math.log10(share) / self.STEP)

    def value(self, share: float) -> int:
        at = bisect.bisect_right(self.steps, self._step(share)) - 1
        return self.values[max(at, 0)]


def used_enough(e: Evidence) -> bool:
    """Whether text alone is reason enough to list a word a dictionary knows."""
    return e.english >= USED_LEAST and (e.written >= WRITTEN_LEAST or e.pages >= WEB_PAGES) and \
        bool(e.kinds - {"misspelling"}) and (not e.foreign or e.given >= GIVEN_LEAST or e.surname >= SURNAME_LEAST)


def usual_spelling(word: str, spoken: Witness, web: Witness, e: Evidence) -> str:
    """How [word] is written, by the rules for capitals or, where they have too little to go by, by what most of the few
    sightings show. "" if they show both, or two things that are written otherwise (`IRA` and `Ira`)."""
    spelling = spelling_of(word, spoken, web, e)[0]
    if spelling:
        return "" if as_often_a_name(spelling, spoken, web, e) else spelling
    seen = spoken.seen + web.seen
    small = (spoken.small * spoken.seen + web.small * web.seen) / seen if seen else 0.0
    if "small" in e.kinds:
        return word if (web.small if web.seen >= 5 else small) >= 0.5 else ""
    return (web.capital or spoken.capital) if seen >= 5 and small <= ONLY_A_NAME.web else ""


def choose(listed: Listed, sources, by_hand: dict, reviewed: dict, news: dict, scale: Scale) -> tuple[list, dict]:
    """(rows of (word as spelt, value, why), why not to the words)."""
    rows, refused, done = {}, collections.defaultdict(list), {w.lower() for w in by_hand["out"]}

    def wanted(word: str) -> bool:
        return len(word) > 1 and word not in listed.words and word not in done and word not in NEVER_WRITTEN

    def worth(e: Evidence) -> int:
        return max(scale.value(e.english), ORDINARY) if e.english else ORDINARY

    for section in ("known", "offered"):
        for spelling in by_hand[section]:
            word = spelling.lower()
            if not wanted(word):
                if word not in listed.words:
                    refused["by hand, and a swear word"].append(word)
                continue
            done.add(word)
            e = sources.of(word)
            if reviewed.get(word, "always") != "always" or not (worth_leaving(e) or rarely_hit(e)):
                refused["by hand, but phones hit it by mistake"].append(word)
                continue
            rows[spelling] = worth(e) if section == "known" else OFFERED, "by hand"

    def always(word: str, e: Evidence) -> bool:
        return (reviewed.get(word) or verdict(word, e, listed, sources.fixes.get(word, ""))[0]) == "always"

    def spelt(word: str, e: Evidence) -> str:
        return usual_spelling(word, Witness(word, sources.spoken.get(word, {})),
                              Witness(word, sources.web.get(word, (0, 0, {}))[2]), e)

    for word in sources.spellings():
        if not wanted(word) or len(word) < 3 or word in CHAT_SPELLINGS:
            continue
        e = sources.of(word)
        if not used_enough(e) or not always(word, e):
            continue
        done.add(word)
        spelling = spelt(word, e)
        if spelling:
            rows[spelling] = worth(e), "in use"
        else:
            refused["written with a capital and without"].append(word)
    for spelling, views in sorted(news.items(), key=lambda kv: (-kv[1], kv[0])):
        word = spelling.lower()
        if views < NEWS_VIEWS or not wanted(word) or len(word) < 3:
            continue
        done.add(word)
        e = sources.of(word)
        if spelt(word, e) == word:
            refused["in the news, and a word people write small"].append(word)
        elif always(word, e) or rarely_hit(e) and not e.misspelling and not listed.rubbish(word, e):
            rows[spelling] = worth(e), "in the news"
        else:
            refused["in the news, but no safe word"].append(word)
    return [(w, *rows[w]) for w in sorted(rows, key=lambda w: (-rows[w][0], w.lower(), w))], refused


HEADER = """\
Words added to the English list: spelling, value, where from. Written by generate_added_words.py; edit that, or
en_words_of_today.txt, not this file. add_words.py puts them into en.json.
"in use" is chosen with wordfreq (CC BY-SA 4.0), FineWeb (ODC-BY 1.0), OpenSubtitles 2024 (OPUS), Wiktionary (CC BY-SA 4.0)
and lists of names, "in the news" with Wikimedia's page views (CC0). See ATTRIBUTION.md. This file is shared under CC BY-SA
4.0, https://creativecommons.org/licenses/by-sa/4.0/ ."""


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--refused", action="store_true", help="also print what did not get in, and why")
    a = ap.parse_args()
    before = {w.lower(): value for w, value in list_before().items()}
    by_hand, news = read_by_hand(), names_in_the_news()
    pairs = read_pairs()
    listed = Listed(before, pairs, read_rare(), with_capitals())
    more = [w.lower() for words in by_hand.values() for w in words] + [w.lower() for w in news]
    sources = Sources(before, more=more, pairs=pairs)
    scale = Scale((e.english, value) for e, value in ((sources.of(w), v) for w, v in before.items() if SPELLING.fullmatch(w))
                  if e.english > 0)
    rows, refused = choose(listed, sources, by_hand, read_reviewed(), news, scale)
    words = rewrite(WORDS, HEADER, rows)
    for why, n in collections.Counter(why for *_, why in rows).most_common():
        sys.stderr.write(f"  {n:>6}  {why}\n")
    for why, group in refused.items():
        sys.stderr.write(f"  {len(group):>6}  not: {why}\n")
        if a.refused:
            print(f"{why}: {' '.join(sorted(group))}")
    sys.stderr.write(f"  {len(words)} words in the list\n")


if __name__ == "__main__":
    main()
