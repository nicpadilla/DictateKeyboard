#!/usr/bin/env python3
"""
Generate a language's context tables — `<lang>_bigrams.txt` and `<lang>_trigrams.txt` (issue #334).

Replaces generate_bigrams.py, which read the Leipzig package's pre-computed `*-co_n.txt`. That file
holds adjacent *pairs* and can say nothing about triples, so the trigram table has to be counted from
the package's sentences — and once it is, the bigram table is counted from the sentences too. Not for
tidiness: a trigram and the bigram it backs off to are compared against each other at prediction time,
and two tables counted from two different notions of adjacency are not comparable.

    python3 generate_ngrams.py de --pkg deu_news_2022_1M

Sizes default to what the measurement chose (see eval_ngrams.py and the numbers in the commit that
added it): 150k bigrams and 100k trigrams. Both halves earn their bytes on different ground — more
bigram rows are worth *exactly zero* after a function word, where only the trigram helps, and the
trigram tier barely moves the band where the bigram table is empty, where only more rows help. The
trigram gain saturates early, which is why 100k rather than the 250k the issue suggests: T50 already
buys 4.0 of the 5.3 points available after a function word, T100 buys 4.6, and T250's last 0.7 costs
two and a half times the bytes.

Source is the Leipzig Corpora Collection (wortschatz-leipzig.de), CC BY — cite Goldhahn, Eckart &
Quasthoff, LREC 2012, and "© Universität Leipzig / Sächsische Akademie der Wissenschaften / InfAI".
What counts as a word comes from wordfilter.py, shared with generate.py, so a language's word list and
its context tables never disagree about their own vocabulary.

Prints the two catalog lines on success, for pasting into BigramCatalog.kt / TrigramCatalog.kt. Also writes
`<lang>_history_totals.txt` beside the tables (keyboards project, phase 3): for each of their histories, how
often the whole corpus follows it with a word, so the keyboard can weigh a pair as a share of everything that
follows its history rather than of the rows the table kept. For tables already built:

    python3 generate_ngrams.py en --totals dist/en_bigrams_150k.txt dist/en_trigrams_100k.txt

The three English tables ship in the APK: copied to bundled/ as en_bigrams.txt, en_trigrams.txt and
en_history_totals.txt, always all three of one run, and packed by pack_tables.py.
"""
import os, sys, argparse

from ngramcount import count_ngrams, history_totals, runs_path, table_histories, write_table

# Which Leipzig package each language is built from. generate_bigrams.py had this table too and it
# only ever held nine of the forty-one shipped languages, so the record of what most files were built
# from existed nowhere. Fill a row in whenever a language is (re)generated.
KNOWN_PACKAGES = {
    "af": "afr_mixed_2019_1M",
    "ar": "ara_news_2022_1M",
    "bn": "ben_wikipedia_2021_1M",
    "de": "deu_news_2022_1M",
    # v3: the .com web package rather than eng_news_2024_1M — blogs, Q&A and forums write the way people
    # type. Of the keyboard benchmark's 673 development contexts, its pairs hold 62.4 % and its triples
    # 18.1 %, against 51.1 % and 13.1 % from the news package.
    "en": "eng-com_web-public_2018_1M",
    "fi": "fin_news_2022_1M",
    "hi": "hin_news_2022_1M",
    "id": "ind_news_2022_1M",
    "nl": "nld_news_2023_1M",
    "ta": "tam_wikipedia_2021_1M",
    "ur": "urd_newscrawl_2016_1M",
}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("lang", help="output language code, e.g. de")
    ap.add_argument("--pkg", help="Leipzig package basename; defaults to the recorded one")
    ap.add_argument("--bigrams", type=int, default=150_000)
    ap.add_argument("--trigrams", type=int, default=100_000)
    ap.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "dist"))
    ap.add_argument("--cache", default=os.path.join(os.path.dirname(__file__), "dist", "corpora"))
    ap.add_argument("--totals", nargs="+", metavar="TABLE",
                    help="write <lang>_history_totals.txt for these existing tables instead of building tables")
    a = ap.parse_args()

    pkg = a.pkg or KNOWN_PACKAGES.get(a.lang)
    if not pkg:
        sys.exit(f"error: no package recorded for {a.lang} — pass --pkg")

    if a.totals:
        write_totals(a, pkg, a.totals)
        return

    sys.stderr.write(f"counting {pkg} for {a.lang}\n")
    # The whole corpus, not the training slice: the held-out tenth exists so a measurement has text
    # its tables have never seen, and there is nothing to hold out from a table that ships.
    _, bi, tri, n = count_ngrams(runs_path(pkg, a.cache, "all"), a.bigrams, a.trigrams)
    sys.stderr.write(f"  {n} runs · {len(bi)} bi · {len(tri)} tri\n")

    written = []
    for kind, counts, top, cls in (("bigrams", bi, a.bigrams, "BigramDict"),
                                   ("trigrams", tri, a.trigrams, "TrigramDict")):
        # The prune size is part of the file name, so a regenerated table is always a *new* asset
        # rather than a replacement for one. Replacing an asset in place breaks every device still
        # running the previous app version: its catalog knows the old byte size, the download's size
        # check fails against the new file, and because ensureDownloaded runs on every subtype
        # activation it re-fetches and discards those megabytes over and over.
        name = f"{a.lang}_{kind}_{top // 1000}k.txt"
        path = os.path.join(a.out, name)
        size, entries, sha = write_table(counts, top, path)
        sys.stderr.write(f"  wrote {path} ({size} bytes, {entries} entries)\n")
        print(f'{cls}("{a.lang}", "$REL/{name}", {size}, "{sha}"),')
        written.append(path)
    write_totals(a, pkg, written)


def write_totals(a, pkg: str, tables: list):
    """`<lang>_history_totals.txt`: every history of [tables] with how often the whole corpus follows it with a
    word, counted from the same runs the tables were (keyboards project, phase 3)."""
    histories = set().union(*(table_histories(t) for t in tables))
    totals = history_totals(runs_path(pkg, a.cache, "all"), histories)
    path = os.path.join(a.out, f"{a.lang}_history_totals.txt")
    size, entries, sha = write_table(totals, len(totals), path, min_count=1)
    sys.stderr.write(f"  wrote {path} ({size} bytes, {entries} histories, sha256 {sha})\n")


if __name__ == "__main__":
    main()
