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

    python3 generate_ngrams.py en --capitals bundled/en.json

writes `<lang>_capitals.txt` instead (keyboards project, phase 3): for the words a language writes with a
capital only in some meanings (`may` and `May`, `bill` and `Bill`), how often each word before is followed by
the capital and by the lowercase form, so the keyboard can tell "in may" from "you may". The words are chosen by
rule, not by hand: every word the word list stores lowercase, and Hunspell en_US lists both lowercase and
capitalised as entries of their own (`may` and `May`; not `windows`, which it makes from `window`), that the
corpus writes title-case between `--capital-low` and `--capital-high` of the time after a word written in
lower case, at least `--capital-min-seen` times. Headlines are left out. Same corpus, licence and credit as the
pair tables; Hunspell en_US is wooorm's, from SCOWL, at the commit generate_corrections.py pins. Prints the
chosen words with their share. `--capital-slice train` counts the table from all but the held-out tenth.

    python3 generate_ngrams.py en --capital-precision dist/en_capitals.txt \
        --heldout eng-ca_web_2020_1M clean-text-en-US.txt --exclude-package eng-com_web-public_2018_1M

measures what the keyboard's capitals rule does with a table on text it was not counted from: a Leipzig
package (`NAME:holdout` for only its held-out tenth) or a file of one sentence a line, leaving out any sentence
that is also in the `--exclude-package`. For each `--min-count` and `--ratio`, how often the rule writes the
capital the text has (right), writes one on a word the text has in lower case (wrong), or leaves out one the
text has (missed); then the words it was wrong on, at the first of each.
"""
import os, sys, argparse, json

from ngramcount import (capital_outcomes, capital_sightings, count_capitals, count_ngrams, history_totals, in_slice,
                        runs_path, sentences, table_histories, write_table)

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
    ap.add_argument("--capitals", metavar="WORDLIST_JSON",
                    help="write <lang>_capitals.txt for the word list's lowercase words instead of the pair tables")
    ap.add_argument("--capital-min-seen", type=int, default=100)
    ap.add_argument("--capital-low", type=float, default=0.05)
    ap.add_argument("--capital-high", type=float, default=0.90)
    ap.add_argument("--capital-min-pair", type=int, default=3)
    ap.add_argument("--capital-slice", choices=("all", "train"), default="all")
    ap.add_argument("--capital-precision", metavar="TABLE", help="measure the capitals rule with TABLE instead")
    ap.add_argument("--heldout", nargs="+", default=[], metavar="SOURCE")
    ap.add_argument("--exclude-package", metavar="PKG")
    ap.add_argument("--min-count", default="10", help="comma-separated")
    ap.add_argument("--ratio", default="10", help="comma-separated")
    a = ap.parse_args()

    pkg = a.pkg or KNOWN_PACKAGES.get(a.lang)
    if not pkg:
        sys.exit(f"error: no package recorded for {a.lang} — pass --pkg")

    if a.capitals:
        write_capitals(a, pkg)
        return
    if a.capital_precision:
        measure_capitals(a)
        return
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


def write_capitals(a, pkg: str):
    """The `--capitals` table: `<word before> <Word>\\t<count>` beside `<word before> <word>\\t<count>`, sorted
    by key like the pair tables, so the app reads it with the same index."""
    with open(a.capitals, encoding="utf-8") as f:
        words = json.load(f)
    # A capital that only some meanings take is a name the dictionary lists beside the word itself. A name made
    # from a word's plural or another of its forms (`Windows`, `States`) is left out: people type that form for
    # the common meaning far more often than the web writes about the name. So is a single letter, which the
    # keyboard never capitalises this way.
    stems = hunspell_stems()
    lowercase = {w for w in words if w == w.lower() and w.isalpha() and len(w) >= 2 and w in stems and
                 w[:1].upper() + w[1:] in stems}
    sys.stderr.write(f"counting capitals in {pkg} [{a.capital_slice}] for {len(lowercase)} lowercase words of "
                     f"{a.capitals} that Hunspell en_US also lists capitalised\n")
    chosen, pairs = count_capitals(pkg, a.cache, lowercase, a.capital_min_seen, a.capital_low, a.capital_high,
                                   a.capital_min_pair, a.capital_slice)
    for w, (cap, seen) in sorted(chosen.items(), key=lambda kv: -kv[1][1]):
        sys.stderr.write(f"  {w}: {cap}/{seen} ({cap * 100 // seen} %) title-case after a word\n")
    path = os.path.join(a.out, f"{a.lang}_capitals.txt")
    # Every kept pair, the lowercase counts below the floor included: they are what the capital is weighed
    # against.
    size, entries, sha = write_table(pairs, len(pairs), path, min_count=1)
    sys.stderr.write(f"  {len(chosen)} words · wrote {path} ({size} bytes, {entries} entries, sha256 {sha})\n")


def hunspell_stems(name: str = "en") -> set:
    """The entries of wooorm's Hunspell [name] dictionary as its .dic writes them, before any affix: `May` and
    `may`, `window` but not `windows`. The file generate_corrections.py pins and caches."""
    from generate_corrections import HUNSPELL_SHA256, WOOORM_COMMIT, WOOORM_URL, fetch
    dic = fetch(f"{WOOORM_URL}/{name}/index.dic", HUNSPELL_SHA256[name]["dic"],
                f"hunspell-{name}-{WOOORM_COMMIT[:12]}.dic").decode("utf-8")
    return {line.split("/", 1)[0] for line in dic.splitlines()[1:] if line}


def heldout_texts(source: str, cache: str, exclude: set):
    """The sentences of [source]: a file of one sentence a line, or a Leipzig package, `NAME:holdout` for only
    its held-out tenth. Any sentence in [exclude] is left out."""
    if os.path.isfile(source):
        with open(source, encoding="utf-8") as f:
            texts = [line.strip() for line in f]
    else:
        pkg, _, slice_ = source.partition(":")
        texts = (text for sid, text in sentences(pkg, cache) if in_slice(sid, slice_ or "all"))
    for text in texts:
        if text and hash(text) not in exclude:
            yield text


def measure_capitals(a):
    """The `--capital-precision` measurement: see the module's docstring."""
    table = {}
    with open(a.capital_precision, encoding="utf-8") as f:
        for line in f:
            key, _, count = line.rstrip("\n").partition("\t")
            table[key] = int(count)
    exclude = set()
    if a.exclude_package:
        sys.stderr.write(f"reading {a.exclude_package} to leave out the sentences it also has\n")
        exclude = {hash(text) for _, text in sentences(a.exclude_package, a.cache)}
    min_counts = [int(x) for x in a.min_count.split(",")]
    ratios = [float(x) for x in a.ratio.split(",")]
    for source in a.heldout:
        texts = list(heldout_texts(source, a.cache, exclude))
        sightings = capital_sightings(table, texts)
        print(f"\n{source}: {len(texts)} sentences, {len(sightings)} words the table holds after a word")
        print("  min count  ratio   right  wrong  missed  precision  recall")
        first = None
        for m in min_counts:
            for r in ratios:
                outcomes = capital_outcomes(sightings, m, r)
                t = {k: sum(o[k] for o in outcomes.values()) for k in ("right", "wrong", "missed")}
                fired = t["right"] + t["wrong"]
                precision = t["right"] / fired if fired else float("nan")
                recall = t["right"] / (t["right"] + t["missed"]) if t["right"] + t["missed"] else float("nan")
                print(f"  {m:9d}  {r:5g}  {t['right']:6d} {t['wrong']:6d}  {t['missed']:6d}  {precision:9.1%}  "
                      f"{recall:6.1%}")
                first = first or outcomes
        wrong = sorted(((o["wrong"], o["right"], w) for w, o in first.items() if o["wrong"]), reverse=True)
        print(f"  wrong at min count {min_counts[0]}, ratio {ratios[0]:g}: " +
              ", ".join(f"{w} {n}/{n + right}" for n, right, w in wrong[:40]))


if __name__ == "__main__":
    main()
