#!/usr/bin/env python3
"""
Reading a Leipzig package and counting word n-grams in it (issue #334).

Shared by eval_ngrams.py (which measures what a table is worth) and generate_ngrams.py (which writes
the table that ships), for the same reason wordfilter.py is shared by generate.py and
generate_bigrams.py: the two must never disagree about what a word is, where a run of words ends, or
how an n-gram is counted. Measuring one thing and shipping another is exactly the failure that made
the #242 numbers impossible to reproduce.

The corpora are the Leipzig Corpora Collection (downloads.wortschatz-leipzig.de), CC BY — © Universität
Leipzig / Sächsische Akademie der Wissenschaften / InfAI; Goldhahn, Eckart & Quasthoff, LREC 2012.

Everything here reads the package's `*-sentences.txt`, not the `*-co_n.txt` that generate_bigrams.py
used: that file holds pre-computed adjacent *pairs* and can say nothing about triples. Bigrams are
therefore recounted from the sentences too, so that a bigram and the trigram backing off to it are
counted the same way and their scores stay comparable.
"""
import sys, os, io, tarfile, urllib.request, heapq
from collections import Counter

from wordfilter import is_word, strip_arabic_marks

LEIPZIG = "https://downloads.wortschatz-leipzig.de/corpora"

# Which sentences are held back from counting, so a measurement has text the tables have never seen.
# Leipzig sorts its sentence file ALPHABETICALLY, so "the last tenth" would be every sentence starting
# with a late letter — a test set with a different vocabulary from its training set. Every tenth id
# keeps the two halves drawn from the same distribution. The generator uses the whole corpus.
HOLDOUT_EVERY = 10

# How many hash shards the corpus is counted in — see [count_ngrams]. Peak memory is one shard's
# worth, so this trades wall clock (one pass over the tokenised runs each) for RAM.
SHARDS = 8

# Stripped from both ends of a token before it is judged. The joiners are in here on purpose: `'` and
# `-` belong inside a word ("don't", "well-known") and is_word refuses them at either edge, so a
# quoted word would otherwise be thrown away along with the pair it stands in.
EDGE_PUNCT = "\"'’‘“”()[]{}<>«»„.,;:!?…—–-"


def package_path(pkg: str, cache: str) -> str:
    """The package tarball, downloaded into [cache] on first use. They are ~230-290 MB each."""
    os.makedirs(cache, exist_ok=True)
    path = os.path.join(cache, f"{pkg}.tar.gz")
    if os.path.isfile(path) and os.path.getsize(path) > 0:
        return path
    url = f"{LEIPZIG}/{pkg}.tar.gz"
    sys.stderr.write(f"  GET {url}\n")
    req = urllib.request.Request(url, headers={"User-Agent": "dictate-ngram-tools"})
    tmp = path + ".tmp"
    with urllib.request.urlopen(req) as r, open(tmp, "wb") as f:
        total = int(r.headers.get("Content-Length") or 0)
        done = 0
        while True:
            chunk = r.read(1 << 20)
            if not chunk:
                break
            f.write(chunk)
            done += len(chunk)
            if total:
                sys.stderr.write(f"\r  {done * 100 // total}%")
    sys.stderr.write("\r  done\n")
    os.replace(tmp, path)
    return path


def sentences(pkg: str, cache: str):
    """Yield `(id, text)` from the package's `*-sentences.txt` (tab-separated, id first)."""
    tar = tarfile.open(package_path(pkg, cache), mode="r:gz")
    name = next((m for m in tar.getnames() if m.endswith("-sentences.txt")), None)
    if name is None:
        sys.exit(f"error: no -sentences.txt in {pkg}")
    for line in io.TextIOWrapper(tar.extractfile(name), encoding="utf-8", errors="replace"):
        sid, tab, text = line.partition("\t")
        if tab and sid.isdigit():
            yield int(sid), text.rstrip("\n")


def windows(text: str):
    """Split a sentence into runs of words.

    A token that is not a word, a digit or a symbol, ends the run rather than being skipped over: joining
    across one would build a table of context the engine can never look up. Punctuation at either end of a
    token does not end the run, though, so a pair across a comma or a full stop inside a sentence is
    counted, while the keyboard's `previousWordsOf` stops at both and never looks one up. Measured as
    they are; counting them apart would mean new tables.
    """
    run = []
    for raw in text.split():
        # Quotes, brackets and sentence punctuation come off both ends; the apostrophe and hyphen go
        # too, because they are joiners only *inside* a word and is_word rejects them at either edge.
        tok = strip_arabic_marks(raw.lower().strip(EDGE_PUNCT))
        if tok and is_word(tok):
            run.append(tok)
        else:
            if len(run) >= 2:
                yield run
            run = []
    if len(run) >= 2:
        yield run


def runs_path(pkg: str, cache: str, slice_: str) -> str:
    """Tokenise the package once into a plain file of word runs, one run per line.

    Counting reads this file [SHARDS] times, and re-running the tokeniser (and gzip) for each of
    those passes is most of the wall clock. `slice_` is `train` (everything but the held-out
    sentences), `holdout` (only those), or `all` (the whole corpus — what the generator ships from).
    """
    out = os.path.join(cache, f"{pkg}-{slice_}.runs")
    if os.path.isfile(out) and os.path.getsize(out) > 0:
        return out
    # dist/ is gitignored and gets cleared to free space, so the cache directory cannot be assumed.
    os.makedirs(cache, exist_ok=True)
    sys.stderr.write(f"  tokenising {pkg} [{slice_}]\n")
    tmp = out + ".tmp"
    n = 0
    with open(tmp, "w", encoding="utf-8") as f:
        for sid, text in sentences(pkg, cache):
            held = sid % HOLDOUT_EVERY == 0
            if (slice_ == "train" and held) or (slice_ == "holdout" and not held):
                continue
            for run in windows(text):
                f.write(" ".join(run) + "\n")
                n += 1
    os.replace(tmp, out)
    sys.stderr.write(f"  {n} runs\n")
    return out


def runs(path: str):
    with open(path, encoding="utf-8") as f:
        for line in f:
            yield line.split()


def count_ngrams(path: str, keep_bi: int, keep_tri: int, want_uni: bool = False):
    """Count bigrams and trigrams over a runs file, exactly. Returns `(uni, bi, tri, n_runs)`.

    A 1M-sentence package yields ~13M distinct trigrams, and a Python dict of those does not fit in
    an ordinary machine's memory. The obvious fix — drop the singletons whenever the table gets too
    big — is the wrong one here: **Leipzig sorts its sentence file alphabetically**, so a prune
    part-way through the corpus falls entirely on the letters not yet reached, and the table would
    systematically under-count n-grams starting late in the alphabet. That is a bias in exactly the
    thing being counted, and it would ship.

    So the file is read [SHARDS] times instead, each pass counting only the n-grams whose hash falls
    in that shard. Every count is exact and nothing is ever dropped mid-corpus. (`hash` is salted per
    process, which is fine — the shards only have to be consistent within one run.)

    Only the head of each shard is kept, which loses nothing that could reach a table of `keep_*`
    entries: the shards partition the keys, so an n-gram in the global top-N lies in exactly one
    shard and is in that shard's top-N too.
    """
    uni = Counter()
    bi_top, tri_top = {}, {}
    n = 0
    for shard in range(SHARDS):
        bi, tri = Counter(), Counter()
        for run in runs(path):
            if shard == 0:
                n += 1
            for i, w in enumerate(run):
                if shard == 0 and want_uni:
                    uni[w] += 1
                if i >= 1:
                    k = f"{run[i - 1]} {w}"
                    if hash(k) % SHARDS == shard:
                        bi[k] += 1
                if i >= 2:
                    k = f"{run[i - 2]} {run[i - 1]} {w}"
                    if hash(k) % SHARDS == shard:
                        tri[k] += 1
        bi_top.update(heapq.nlargest(keep_bi, bi.items(), key=lambda kv: kv[1]))
        tri_top.update(heapq.nlargest(keep_tri, tri.items(), key=lambda kv: kv[1]))
        del bi, tri
        sys.stderr.write(f"  shard {shard + 1}/{SHARDS} · "
                         f"{len(bi_top)} bi kept · {len(tri_top)} tri kept\n")
    return uni, bi_top, tri_top, n


def history_totals(path: str, histories: set) -> Counter:
    """How often each of [histories] is followed by a word anywhere in the runs file at [path], all of them
    counted rather than only the ones a table keeps (keyboards project, phase 3).

    A history is a key without its last word: one word for a pair table, two for a triple table. The keyboard
    weighs a pair by its share of everything that follows its history, and summing the rows a pruned table
    kept would make that share up to 64 times too large for a history whose other continuations were pruned
    (2.8 times at the median of the English pair table).
    """
    totals = Counter()
    for run in runs(path):
        for i in range(len(run) - 1):
            if run[i] in histories:
                totals[run[i]] += 1
            if i < len(run) - 2:
                pair = f"{run[i]} {run[i + 1]}"
                if pair in histories:
                    totals[pair] += 1
    return totals


def table_histories(path: str) -> set:
    """Every history of the `<key>\\t<count>` table at [path]: each key without its last word."""
    out = set()
    with open(path, encoding="utf-8") as f:
        for line in f:
            key, tab, _ = line.rstrip("\n").partition("\t")
            if tab and " " in key:
                out.add(key.rsplit(" ", 1)[0])
    return out


def is_headline(text: str) -> bool:
    """Whether most words of a sentence of three or more start with a capital: a title or a heading, whose
    capitals are its style rather than what its words mean (keyboards project, phase 3)."""
    words = [w for w in (t.lstrip(EDGE_PUNCT) for t in text.split()) if w[:1].isalpha()]
    return len(words) >= 3 and 2 * sum(w[:1].isupper() for w in words) > len(words)


def cased_pairs(text: str, before_as_written: bool = True):
    """Yield `(word before, word as written)` for each word of a sentence that has a word right before it, as
    the keyboard reads one (keyboards project, phase 3): only a space between them, the earlier ending in a
    letter and the later starting with one. The keyboard's `previousWordsOf` stops at anything that is not a
    letter or an apostrophe, so a word after a full stop, a comma, a quote or a bracket has no word before
    it, and its capital says nothing about meaning. The word keeps the case it was written in.

    With [before_as_written], the word before must be written in lower case, and is: after a capital, the next
    word's capital belongs as often to a name of several words ("Wall Street", "New York") as to what the word
    means. Without it, the word before is lowercased whatever its case, as the keyboard folds it.
    """
    toks = text.split()
    for i in range(1, len(toks)):
        prev_raw, raw = toks[i - 1], toks[i]
        if not prev_raw[-1].isalpha() or not raw[0].isalpha():
            continue
        prev = strip_arabic_marks(prev_raw.lstrip(EDGE_PUNCT))
        if before_as_written and prev != prev.lower():
            continue
        prev = prev.lower()
        word = strip_arabic_marks(raw.rstrip(EDGE_PUNCT))
        if is_word(prev) and is_word(word):
            yield prev, word


def is_title_case(word: str) -> bool:
    """`May`, not `may` or `MAY`."""
    return word[:1].isupper() and word[1:] == word[1:].lower()


def in_slice(sid: int, slice_: str) -> bool:
    """Whether sentence [sid] belongs to [slice_]: `train`, `holdout` or `all`, as in [runs_path]."""
    held = sid % HOLDOUT_EVERY == 0
    return slice_ == "all" or (slice_ == "holdout") == held


def count_capitals(pkg: str, cache: str, lowercase_words: set, min_seen: int, low: float, high: float,
                   min_pair: int, slice_: str = "all"):
    """The words a corpus writes with a capital mid-sentence some of the time, and their pairs.

    Returns `(chosen, pairs)`. [chosen] maps each word of [lowercase_words] that has a word before it written in
    lower case at least [min_seen] times, and is written title-case there between [low] and [high] of the
    time, to `(capitalised, seen)`. [pairs] counts `"word-before Word"` and `"word-before word"` for the chosen
    words, for every word before that is followed by the capital at least [min_pair] times and at least as
    often as by the lowercase form: anywhere else the keyboard leaves the word as typed, and an absent pair says
    the same thing. Headlines are left out ([is_headline]), and so are the sentences outside [slice_]. Two
    passes over the sentences: the first chooses, the second counts.
    """
    def texts():
        for sid, text in sentences(pkg, cache):
            if in_slice(sid, slice_) and not is_headline(text):
                yield text

    seen, capital = Counter(), Counter()
    for text in texts():
        for _, word in cased_pairs(text):
            key = word.lower()
            if key in lowercase_words:
                seen[key] += 1
                if is_title_case(word):
                    capital[key] += 1
    chosen = {w: (capital[w], n) for w, n in seen.items() if n >= min_seen and low <= capital[w] / n <= high}
    pairs = Counter()
    for text in texts():
        for prev, word in cased_pairs(text):
            key = word.lower()
            if key in chosen and (word == key or is_title_case(word)):
                pairs[f"{prev} {word}"] += 1
    kept = {}
    for key, capital_count in pairs.items():
        prev, word = key.rsplit(" ", 1)
        if word == word.lower() or capital_count < min_pair:
            continue
        lower_count = pairs.get(f"{prev} {word.lower()}", 0)
        if capital_count >= lower_count:
            kept[key] = capital_count
            if lower_count:
                kept[f"{prev} {word.lower()}"] = lower_count
    return chosen, kept


def capital_sightings(table: dict, texts) -> list:
    """Every word of [table] in [texts], one sentence each, that has a word before it as the keyboard reads one
    (keyboards project, phase 3): `(word, capital count, lowercase count, written with the capital)`, the counts
    being what [table] holds after that word before. Headlines are left out, as in the counting, since their
    capitals are style; so are words written in capitals throughout. The word before is lowercased whatever
    its case, as the keyboard folds it."""
    words = {key.rsplit(" ", 1)[1].lower() for key in table}
    out = []
    for text in texts:
        if is_headline(text):
            continue
        for prev, word in cased_pairs(text, before_as_written=False):
            key = word.lower()
            if key in words and (word == key or is_title_case(word)):
                capital = table.get(f"{prev} {key[:1].upper()}{key[1:]}", 0)
                out.append((key, capital, table.get(f"{prev} {key}", 0), word != key))
    return out


def capital_outcomes(sightings: list, min_count: int, ratio: float) -> dict:
    """What the keyboard's capitals rule (`LatinLanguageProvider.capitalByContext`, with [min_count] and
    [ratio]) does with each of [sightings] had the word been typed in lower case, as a Counter per word:
    `right` where it writes the capital the text has, `wrong` where it writes one on a word the text has in
    lower case, `missed` where the text has a capital it leaves out, `kept` where both leave it lower case."""
    out = {}
    for key, capital, lower, written in sightings:
        fires = capital >= min_count and capital >= ratio * lower
        outcome = ("right" if fires else "missed") if written else ("wrong" if fires else "kept")
        out.setdefault(key, Counter())[outcome] += 1
    return out


def write_table(counts: dict, top: int, path: str, min_count: int = 3) -> tuple:
    """Write the top [top] n-grams as `<key>\\t<count>`, **sorted by key**. Returns `(bytes, entries,
    sha256)`.

    Which n-grams are kept is decided by count; the order they are written in is not. The app holds
    these tables as a flat blob it binary-searches, so a file that arrives in key order can be loaded
    by a linear scan, while the count-descending order the old bigram files used would make it sort a
    quarter of a million keys on first use of every language. It costs the ability to `head` the file
    and see the commonest phrases; `sort -t$'\\t' -k2 -rn` gives that back.

    [min_count] drops anything seen fewer times than that. It changes nothing for a 1M-sentence corpus
    — English cuts at 11 occurrences and German at 7 long before the floor is reached — and exists for
    the languages Leipzig only has a small corpus for. Nynorsk has 300,000 sentences, where filling a
    100,000-entry table means writing down phrases seen twice; a table of coincidences is worse than a
    short table, because every row of it is a suggestion offered to somebody.
    """
    import hashlib
    counts = {k: c for k, c in counts.items() if c >= min_count}
    ranked = heapq.nlargest(top, counts.items(), key=lambda kv: kv[1])
    ranked.sort(key=lambda kv: kv[0])
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    # LF on every system, so a table built on Windows is byte for byte the one built on Linux.
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for key, c in ranked:
            f.write(f"{key}\t{c}\n")
    data = open(path, "rb").read()
    return len(data), len(ranked), hashlib.sha256(data).hexdigest()
