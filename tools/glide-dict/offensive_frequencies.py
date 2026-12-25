#!/usr/bin/env python3
"""
How frequent the swear words and slurs are that the English word list leaves out, on the list's scale: what
OffensiveTypos.kt weighs a slip in one of them by. The list lacks them on purpose, so they have no frequency there.

    python web_counts.py                 # once; needs pyarrow
    python offensive_frequencies.py      # downloads the OPUS counts, 10 MB

The list is made from subtitles and the web together, but its web text holds next to none of these words. So each gets
what the list gives to words the subtitles hold as often and the web as seldom: the middle one of their values. On the
swear words the list does have that is 3 too low on average, and within 6 for four in five. One the subtitles hold fewer
than LEAST_SEEN times is as rare as the rarest of the list.

It prints the lines of the table in OffensiveTypos.kt, which is written by hand from them.
"""
import gzip, statistics, sys, textwrap

import generate
from add_words import read_words
from app_words import NEVER_WRITTEN
from word_evidence import load_list, web_counts

RAREST = 128
LEAST_SEEN = 15
# How far the subtitles' share of another word may be from this one's, and how much of it the web may have.
AS_OFTEN = 1.18
SELDOM_ON_THE_WEB = 0.15


def value_of(share: float, others: list) -> int:
    """What the list gives to words like one with [share] of the subtitles; [others]: (share, value, web share) each."""
    alike = [value for theirs, value, web in others
             if share / AS_OFTEN <= theirs <= share * AS_OFTEN and web <= SELDOM_ON_THE_WEB * theirs]
    return round(statistics.median(alike)) if alike else RAREST


def subtitle_counts() -> dict:
    """Word in lower case to how often the subtitles hold it."""
    counts = {}
    for line in gzip.decompress(generate.get(f"{generate.OPUS}/en.freq.gz")).decode("utf-8", "replace").splitlines():
        count, _, word = line.strip().partition(" ")
        if count.isdigit():
            counts[word.lower()] = counts.get(word.lower(), 0) + int(count)
    return counts


def main():
    listed, counts, (web, web_total) = load_list(), subtitle_counts(), web_counts()
    total = sum(counts.values())
    added = {word.lower() for word in read_words()}  # their values are not from these counts
    others = [(counts[word] / total, value, web.get(word, (0,))[0] / web_total)
              for word, value in listed.items() if word.isalpha() and word not in added and counts.get(word)]
    values = {word: value_of(counts[word] / total, others)
              for word in sorted(NEVER_WRITTEN - listed.keys()) if counts.get(word, 0) >= LEAST_SEEN}
    print(textwrap.fill(" ".join(f"{word} {value}" for word, value in values.items() if value > RAREST), 112))
    checked = [value_of(counts[word] / total, others) - listed[word]
               for word in NEVER_WRITTEN & listed.keys() if counts.get(word)]
    sys.stderr.write(f"  {len(checked)} of the list, by the same count: {statistics.mean(checked):+.1f} on average, "
                     f"{sum(abs(off) <= 6 for off in checked)} within 6\n")


if __name__ == "__main__":
    main()
