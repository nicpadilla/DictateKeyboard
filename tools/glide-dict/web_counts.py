#!/usr/bin/env python3
"""
Count the words of recent English web pages into dist/web_counts.tsv, for word_evidence.py: how often each stands there,
on how many pages, and how it is spelled inside sentences.

    pip install pyarrow              # for this script only
    python web_counts.py             # 160,000 pages of December 2024 to June 2025, some 400 MB read, five minutes

The other counts end in 2021 or before, and a list built from them knows the words of ten years ago: `openai`,
`semaglutide`, `pickleball` and `zelensky` are in none of them. The source is FineWeb (Hugging Face, ODC-BY 1.0), English
web pages by the month they were crawled. Its files can be read in parts, so ten groups of rows out of four files a month are
fetched and nothing is kept but the counts. The dataset's revision is pinned: the same input, the same counts.

One line a word: the word in lower case, its uses, the pages it stands on, and its commonest spellings inside sentences
with their uses, `iPhone:812 iphone:40`. A spelling counts as inside a sentence after a letter, a digit or a comma and a
space, so that the capital of a first word says nothing. Words on a single page are left out: they prove nothing.

What it does not know: slang (`rizz` and `yeet` stand on next to no page), and it holds a good deal of advertising for
gambling. Fit to say that a spelling is used, not that it belongs into a word list.
"""
import collections, os, re, sys

from phone_slips import Remote

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "dist", "web_counts.tsv")
REVISION = "9bb295ddab0e05d785b879661af7260fed5140fc"
BASE = f"https://huggingface.co/datasets/HuggingFaceFW/fineweb/resolve/{REVISION}/data"
MONTHS = ("CC-MAIN-2025-26", "CC-MAIN-2025-18", "CC-MAIN-2025-08", "CC-MAIN-2024-51")
FILES = (0, 7, 20, 33)
GROUPS = range(3, 13)

WORD = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)?")
LONGEST = 24
LEAST_PAGES = 2
SPELLINGS = 4


class Counts:
    """Words by their lower-case form: uses and pages; and by their spelling: uses inside sentences."""

    def __init__(self):
        self.uses, self.pages, self.inside = collections.Counter(), collections.Counter(), collections.Counter()
        self.words = self.texts = 0

    def add(self, text: str):
        here = set()
        for m in WORD.finditer(text):
            spelling = m[0]
            if len(spelling) > LONGEST:
                continue
            word = spelling.lower()
            self.uses[word] += 1
            self.words += 1
            here.add(word)
            before = text[max(0, m.start() - 2):m.start()]
            if len(before) == 2 and before[1] == " " and (before[0].isalnum() or before[0] == ","):
                self.inside[spelling] += 1
        self.pages.update(here)
        self.texts += 1

    def lines(self) -> list:
        spelled = collections.defaultdict(list)
        for spelling, n in self.inside.items():
            spelled[spelling.lower()].append((-n, spelling))
        out = [f"#\t{self.words}\t{self.texts}"]
        for word, n in sorted(self.uses.items(), key=lambda kv: (-kv[1], kv[0])):
            if self.pages[word] >= LEAST_PAGES:
                spellings = " ".join(f"{s}:{-k}" for k, s in sorted(spelled.get(word, []))[:SPELLINGS])
                out.append(f"{word}\t{n}\t{self.pages[word]}\t{spellings}")
        return out


def main():
    import pyarrow
    import pyarrow.parquet as parquet

    counts, read = Counts(), 0
    for number in FILES:
        for month in MONTHS:
            remote = Remote(f"{BASE}/{month}/000_{number:05d}.parquet")
            pages = parquet.ParquetFile(pyarrow.PythonFile(remote, mode="r"))
            for group in GROUPS:
                # Spread over the file: rows that follow one another come from the same sites.
                rows = pages.read_row_group(group * 60 % pages.metadata.num_row_groups, columns=["text"])
                for text in rows.column(0):
                    counts.add(text.as_py())
            read += remote.received
            sys.stderr.write(f"  {month} {number}: {counts.texts} pages, {counts.words / 1e6:.0f} million words, "
                             f"{read / 1e6:.0f} MB read\n")
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(counts.lines()) + "\n")
    sys.stderr.write(f"  wrote {OUT}\n")


if __name__ == "__main__":
    main()
