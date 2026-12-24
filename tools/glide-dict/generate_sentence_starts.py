#!/usr/bin/env python3
"""
Generate bundled/en_sentence_starts.txt: how often a message or a sentence begins with each word, where people talk to
each other.

    python3 tools/glide-dict/generate_sentence_starts.py --arpa lm_mix_top3_3gram_abs-0.3.arpa.gz
    python3 tools/glide-dict/pack_tables.py

The corpus behind the other context tables cannot tell: its sentences are web pages, where nobody says "Hey". The
Imagine AAC language models are of conversation and hold the start of a sentence as a word before the first. Kept are
the words that begin one sentence in a million at least.

What that text lacks is how chat begins: with laughs, sighs, a short yes or no and abbreviations. One text message in
seven, one chat in 25 and one post in 75 begin with one of OPENERS, where the model lacks them or says one in 270. They
were chosen by that alone, each beginning at least one message in 4,000 on the average of the three kinds, and count as
what begins one message in 770, which with the word's own share (WordChance.kt) is one in 1,100, as the middle one of
them has it.

The lines are `<s> word<TAB>count`, sorted, and `<s><TAB>count` for all sentences (NgramIndex's format).

Source: the Imagine AAC language models, CC BY 4.0 - Keith Vertanen and Per Ola Kristensson, "The Imagination of
Crowds: Conversational AAC Language Modeling using Crowdsourcing and Large Data Sources", EMNLP 2011
(https://aactext.org/imagine/). Standard library only.
"""
import argparse, gzip, os

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "bundled", "en_sentence_starts.txt")

START = "<s>"
SENTENCES = 10_000_000
FEWEST = 10
OPENERS = """ah ahh aww btw dunno eh haha hahaha hehe hm hmm hmmm idk lmao lol nah nope omg ooh oops pls plz thx ugh whoa
woah wow yay yea yep yup""".split()
OPENER = 13_000

HEADER = """# How many of ten million sentences of conversation begin with a word (keyboards project). Of the Imagine AAC 3-gram
# model lm_mix_top3_3gram_abs-0.3, the 2-grams that hold the start of a sentence, as counts; a few words that chats
# begin with were raised to 13,000. Licensed CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/); Keith Vertanen
# and Per Ola Kristensson, "The Imagination of Crowds: Conversational AAC Language Modeling using Crowdsourcing and
# Large Data Sources", EMNLP 2011, https://aactext.org/imagine/. Written by
# tools/glide-dict/generate_sentence_starts.py.
"""


def starts(lines):
    """How many of SENTENCES begin with each word, by the 2-grams of an ARPA file."""
    counts, reading = {}, False
    for line in lines:
        line = line.rstrip("\n")
        if line.startswith("\\"):
            reading = line == "\\2-grams:"
        elif reading and line:
            log10, words = line.split("\t")[:2]
            first, second = words.split(" ")
            # Neither a word the model does not know nor the end of a sentence is one to type.
            if first == START and not second.startswith("<"):
                counts[second] = round(10 ** float(log10) * SENTENCES)
    counts = {word: count for word, count in counts.items() if count >= FEWEST}
    for word in OPENERS:
        counts[word] = max(counts.get(word, 0), OPENER)
    return counts


def table(counts):
    lines = [f"{START}\t{SENTENCES}"] + [f"{START} {word}\t{count}" for word, count in sorted(counts.items())]
    return HEADER + "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--arpa", required=True, help="the model, as downloaded")
    args = parser.parse_args()
    opened = gzip.open if args.arpa.endswith(".gz") else open
    with opened(args.arpa, "rt", encoding="utf-8") as f:
        counts = starts(f)
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write(table(counts))
    print(f"{len(counts):,} words begin a sentence")


if __name__ == "__main__":
    main()
