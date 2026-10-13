#!/usr/bin/env python3
"""
Finish generate.py's English word list: drop the subtitle junk it lets through, put back the informal words
and the British spellings Hunspell en_US takes out, put in the words with an apostrophe that OPUS cannot
count and take their counts off the stems OPUS counted them as, let the corpus decide which words keep a
capital, keep `i` lower case, and keep the values on the scale the engine's thresholds were measured on.

    python3 generate.py en --dict en --top 50000 --out dist/en-v3          # needs the hunspell binary
    python english_words.py dist/en-v3/en.json --hold-out misspellings-split.tsv --list 5000,10000,20000
    python english_words.py dist/en-v3/en.json --hold-out misspellings-split.tsv --top-k K --drop-junk \\
        --british --apostrophes eng-com_web-public_2018_1M --corpus-case eng-com_web-public_2018_1M \\
        --deflate-stems --keep-scale --out ../../app/src/main/assets/ime/dict/en.json

--hold-out is required: the benchmark's held-out misspellings must neither shape the list nor be guessed at.

Junk (--drop-junk). Subtitles spell out stammering — `y-you`, `w-what`, `i--i` — and Hunspell takes it,
because it checks a hyphenated word part by part; and generate.py turns a lone `ß` into `SS`. See junk().

Informal words (--top-k). Hunspell is in the English build for the misspellings: the OPUS subtitle counts
are full of `thier`, `untill` and `goverment`, and a word list that holds them can never correct them. But
a spelling dictionary also rejects what people type on purpose — `ok`, chat abbreviations, spoken forms —
and whatever the keyboard does not know, it corrects into something it does. A word Hunspell rejected
comes back, at its own OPUS frequency, when
  * it is among the K most frequent words of the OPUS list, as generate.py ranks it;
  * it is lower-case letters, with at most one apostrophe inside it;
  * it is not the misspelling in any pair generate_corrections.py reads, once the pairs the benchmark holds
    out are left out — whatever that pair's fate in the table. Those lists exist to say the word is wrong.
K is a judgement, made by reading what each cut-off would add (--list): the largest one whose words are
still deliberate (interjections, slang, chat abbreviations, spoken forms) rather than misspellings or junk.
0 adds none.

British spellings (--british). One English list serves every English keyboard — en-GB, en-AU and en-IN as
well as en-US — and an en_US filter takes out `colour`, `centre` and `organisation`, which would then be
corrected for everyone who writes them. Every word of the OPUS top N that en_US rejected but en_GB (also from
SCOWL, by wooorm) accepts comes back at its OPUS frequency, cased the same way.

Words with an apostrophe (--apostrophes). The OPUS lists are tokenised with every contraction split at its
apostrophe — `don't` is counted as `don` and `'t`, `I'm` as `i` and `'m` — so generate.py's English list
holds no `don't`, `it's` or `I'm` at all, nor any possessive. A keyboard without them underlines every one
and, worse, corrects them: `it's` is one deletion from `its`, `can't` from `cant`, `we're` from `were`.
The Leipzig package the context tables are counted from keeps them whole, so they are taken from its word
counts (`’` read as `'`): every one Hunspell accepts, cased the way generate.py's oracle cases a word,
at its share of the Leipzig text times the OPUS total — the relative-frequency rule of generate.py's
merge_counts — and kept only if that reaches the list's lowest frequency.

Capitals (--corpus-case). Hunspell takes some words only capitalised — `Rn`, `Ur`, `Cd` — and generate.py
stored them so, and the noun capitalisation in LatinLanguageProvider then capitalised them wherever they
were typed: "busy rn" became "busy Rn". So the corpus decides, counted mid-sentence by generate.py's own
load_mid_sentence_forms. Sightings in all capitals (`MIA`, `BART`) say nothing about a name, so they are
left out: a capital stays where the other sightings are capitalised at least CAPITAL_SHARE of the time, the
word is stored lower case where they are lower case at least LOWER_SHARE of the time, and otherwise it
keeps its capital (`Zeus`, against `ZeuS`). A word written in all capitals most of the time is an acronym the
list cannot hold (`CD`, `OS`, `EU's`) and is dropped, unless the corpus writes it lower case at least
LOWER_SHARE of all the time even so, when it is stored lower case (`rn`, beside `RN`). A word the corpus has
seen fewer than --corpus-case-min times keeps Hunspell's capital, as generate.py's own corpus casing leaves
a word alone that its corpus has seen too rarely.

Contraction stems (--deflate-stems). The same split counted each n't contraction once more for its stem,
so a stem that is a word of its own came out far too common: `don` as common as `the`, `haven` and `won`
near the top. OPUS counted the `'t` it split off as a token of its own, so that count is shared among the n't
contractions in the proportions the Leipzig text writes them, and each share is taken off its stem. (The
`it` of it's needs nothing: it is the word it.) A stem never falls below the list's lowest count, and no word
is dropped.

Scale (--keep-scale). Every word keeps its place in the order the counts give, but takes the value found at
the same percentile of the list it replaces (OLD_SCALE), because the thresholds in the correction code are
positions in that list.

`i` stays lower case whatever Hunspell says, and at the frequency it was given: see standaloneCapitalization
in LatinLanguageProvider for why the dictionary must not spell it `I`.

The OPUS list is read with generate.py's own code, and the input must reproduce exactly from it before
anything is changed, so every count used here is the one generate.py ranked the word by.
"""
import argparse, collections, functools, gzip, hashlib, io, json, os, re, sys, tarfile

import generate
from generate_corrections import accepts, load_hunspell, sightings, source_pairs
from ngramcount import package_path
from wordfilter import is_word

HERE = os.path.dirname(os.path.abspath(__file__))

# generate.py downloads a file every time it is asked for one, and the OPUS list is read twice here: for its
# words, and for the clitics its tokeniser split off them (see opus_clitics).
generate.get = functools.lru_cache(maxsize=None)(generate.get)

# Capitals by the corpus (--corpus-case): a word Hunspell takes only capitalised keeps its capital when the
# corpus writes it so at least this often mid-sentence, and becomes lower case when the corpus writes it so
# at least this often — both counted without the sightings in all capitals (`MIA`, `BART`), which say
# nothing about a name. A word mostly written in all capitals (`CD`, `OS`) is dropped, unless the corpus
# writes it lower case at least LOWER_SHARE of all the time even so (`rn`). Judged only on
# --corpus-case-min sightings or more.
CAPITAL_SHARE = 0.8
LOWER_SHARE = 0.2

# Lower-case letters with at most one apostrophe inside: `yeah`, `gonna`, `y'all`.
INFORMAL = re.compile(r"[a-z]+(?:'[a-z]+)?")

# The clitics --deflate-stems shares out: `'t`, which OPUS's tokeniser split off every n't contraction,
# leaving `don`, `won`, `haven` and `can` counted once for each don't, won't, haven't and can't.
DEFLATED_CLITICS = {"t"}

# How many words of the English list this one replaced had each value, 128 first and 255 last (49,981
# words, the upstream FlorisBoard list). The engine's thresholds were measured on that list —
# AutoCommitGate.MIN_FREQ, the 212 a personal word ranks at ("its 90th percentile"), the 187 of a learned one
# ("the 75th") — while generate.py's log scale puts OPUS's steep subtitle counts somewhere else entirely: the
# median word falls from 175 to 147, and only 11 % of the list reaches MIN_FREQ instead of 41 %. --keep-scale
# gives each word the value at its own percentile of this distribution. Only its shape is kept, no word of it.
OLD_SCALE = [
    412, 607, 1136, 564, 1167, 1098, 490, 1035, 1025, 491, 982, 925, 484, 953, 915, 422,
    861, 859, 850, 415, 848, 832, 413, 770, 792, 757, 737, 340, 748, 679, 677, 655,
    633, 323, 582, 597, 584, 606, 559, 572, 579, 510, 532, 536, 477, 249, 423, 717,
    468, 437, 446, 411, 401, 418, 439, 407, 374, 403, 545, 358, 353, 339, 324, 478,
    359, 299, 286, 450, 294, 387, 261, 247, 403, 253, 321, 232, 326, 212, 314, 209,
    269, 291, 186, 266, 240, 233, 229, 166, 219, 187, 202, 198, 209, 166, 156, 221,
    138, 142, 192, 123, 123, 159, 141, 98, 142, 126, 106, 96, 98, 111, 93, 69,
    95, 79, 66, 62, 62, 45, 59, 36, 24, 25, 24, 26, 28, 32, 50, 1,
]


def keep_scale(ranked: list) -> dict:
    """[ranked] — (form, count), most frequent first — as form → the value at its percentile of OLD_SCALE.

    The order is the counts' own; only the values come from the old list's shape. A word's percentile is
    the share of words counted strictly more often, so words counted alike get one value, as they do in
    generate.py.
    """
    total, n = sum(OLD_SCALE), len(ranked)
    value, seen = 255, OLD_SCALE[-1]  # seen: the old list's words valued at `value` or more
    out, above = {}, 0
    for i, (form, count) in enumerate(ranked):
        if i and count < ranked[i - 1][1]:
            above = i
        while seen / total <= above / n and value > 128:
            value -= 1
            seen += OLD_SCALE[value - 128]
        out[form] = value
    return out


def leipzig_apostrophe_counts(pkg: str) -> tuple[dict, int]:
    """(word → count for the words with an apostrophe, total count of all words) from a Leipzig package's
    `*-words.txt`, lower-cased with `’` read as `'` — read like generate.load_leipzig_counts, but from the
    copy the n-gram tools keep in dist/corpora rather than a fresh download."""
    tar = tarfile.open(package_path(pkg, os.path.join(HERE, "dist", "corpora")), mode="r:gz")
    name = next((m for m in tar.getnames() if m.endswith("-words.txt")), None)
    if name is None:
        raise SystemExit(f"error: -words.txt not found in {pkg}")
    counts, total = {}, 0
    for line in io.TextIOWrapper(tar.extractfile(name), encoding="utf-8", errors="replace"):
        parts = line.rstrip("\n").split("\t")
        if len(parts) < 3 or not parts[0].isdigit() or not parts[2].isdigit():
            continue
        word = parts[1].strip().lower().replace("’", "'")
        if not is_word(word):
            continue
        total += int(parts[2])
        if "'" in word:
            counts[word] = counts.get(word, 0) + int(parts[2])
    return counts, total


def opus_clitics() -> dict:
    """clitic → count: what OPUS's tokeniser split off a contraction (`'t` of don't, `'clock` of o'clock),
    counted on its own. generate.py's word counts leave these out, since no word starts with an apostrophe."""
    raw = gzip.decompress(generate.get(f"{generate.OPUS}/en.freq.gz")).decode("utf-8", "replace")
    out = collections.Counter()
    for line in raw.splitlines():
        parts = line.split(None, 1)
        if len(parts) == 2 and parts[0].isdigit() and parts[1].startswith("'") and parts[1][1:].strip().isalpha():
            out[parts[1][1:].strip().lower()] += int(parts[0])
    return out


def junk(word: str, form: str) -> str:
    """Why [form], kept for the OPUS word [word], does not belong in the list, or "" when it does.

    Subtitles spell out stammering, and Hunspell accepts it because it checks a hyphenated word part by part:
    `y-you`, `w-what` and `i-i` — every part before a hyphen starts the part after it — and `i--i`. And
    generate.py capitalises a word by upper-casing its first letter, which Python turns from a lone `ß` into
    `SS`: a spelling of no word in the list.
    """
    if "--" in form:
        return "double hyphen"
    parts = form.lower().split("-")
    if any(a and b.startswith(a) for a, b in zip(parts, parts[1:])):
        return "stutter"
    if form.lower() != word:
        return "case artefact"
    return ""


def corpus_case(capital: int, lower: int, capitals: int, seen: int, minimum: int) -> tuple[str, str]:
    """What --corpus-case does with a word Hunspell takes only capitalised, from its mid-sentence sightings
    (generate_corrections.sightings): "keep" its capital, store it "lower" case or "drop" it; and why."""
    if seen < minimum:
        return "keep", "seen too rarely to judge"
    if capitals > seen / 2:
        # Mostly an acronym (`CD`, `OS`), which the list cannot hold. Kept only where the corpus writes it
        # lower case often enough all the same: `rn`, though `RN` is more common.
        if lower >= LOWER_SHARE * seen:
            return "lower", "written so, though mostly in capitals"
        return "drop", "mostly in capitals"
    rest = seen - capitals
    if capital >= CAPITAL_SHARE * rest:
        return "keep", "written capitalised"
    if lower >= LOWER_SHARE * rest:
        return "lower", "written so"
    return "keep", "written in another form"


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("words", help="generate.py's en.json")
    ap.add_argument("--top", type=int, default=50000, help="the --top generate.py was run with")
    ap.add_argument("--hold-out", required=True,
                    help="the benchmark's misspellings-split.tsv: its held-out pairs must not shape the list")
    ap.add_argument("--list", default="", help="comma-separated cut-offs: print what each would add, write nothing")
    ap.add_argument("--top-k", type=int, default=None, help="the cut-off to add informal words from; 0 adds none")
    ap.add_argument("--drop-junk", action="store_true", help="drop subtitle stutters and generate.py's `SS`")
    ap.add_argument("--british", action="store_true", help="add the words en_GB accepts and en_US rejected")
    ap.add_argument("--apostrophes", default="", help="Leipzig package to take the words with an apostrophe from")
    ap.add_argument("--corpus-case", default="",
                    help="Leipzig package whose mid-sentence spellings decide the words Hunspell takes only capitalised")
    ap.add_argument("--corpus-case-min", type=int, default=5,
                    help="sightings a word needs before --corpus-case judges it; fewer leave Hunspell's capital")
    ap.add_argument("--deflate-stems", action="store_true",
                    help="take each contraction's share of OPUS's clitic count off its stem (needs --apostrophes)")
    ap.add_argument("--keep-scale", action="store_true",
                    help="value each word at its percentile of the replaced list's distribution (OLD_SCALE)")
    ap.add_argument("--out", default="", help="where to write the result (default: over the input)")
    a = ap.parse_args()
    if a.deflate_stems and not a.apostrophes:
        raise SystemExit("error: --deflate-stems needs the estimates --apostrophes makes")

    stored = json.load(open(a.words, encoding="utf-8"))
    # What generate.py read: the same list, the same counting, the same ranking.
    counts = generate.load_opus_counts("en", a.top)
    words = generate.rank(counts, a.top)
    # Its case oracle again: each OPUS word was kept as it is or with its first letter capitalised. Not simply
    # the stored form lower-cased — a lone `ß` in the English subtitles is stored as `SS`.
    oracle = {}
    for w, _ in words:
        for form in (w, w[:1].upper() + w[1:]):
            if form in stored:
                oracle[w] = form
                break
    if generate.to_json(words, oracle) != stored:
        raise SystemExit("error: the OPUS list no longer reproduces this file; was it built with another --top?")

    pairs, _ = source_pairs(a.hold_out)
    misspellings = {p.typed.lower() for p in pairs if not p.held}

    rejected = [(rank, w) for rank, (w, _) in enumerate(words) if w not in oracle]
    sys.stderr.write(f"  {len(stored)} words; {len(rejected)} of the OPUS top {a.top} were rejected by Hunspell\n")

    def informal(k: int) -> list:
        return [w for rank, w in rejected if rank < k and INFORMAL.fullmatch(w) and w not in misspellings]

    if a.list:
        added = generate.to_json(words, {**oracle, **{w: w for w in informal(max(map(int, a.list.split(","))))}})
        for k in map(int, a.list.split(",")):
            found = informal(k)
            print(f"\n== K = {k}: {len(found)} words ==")
            print(" ".join(f"{w}({added[w]})" for w in found))
        return

    if a.top_k is None:
        raise SystemExit("error: pass --list to choose a cut-off, or --top-k to apply one")
    count = dict(words)  # every word that may end up in the list → its count, OPUS's or estimated

    if a.drop_junk:
        dropped = {w: why for w in oracle if (why := junk(w, oracle[w]))}
        for w in dropped:
            del oracle[w]
        sys.stderr.write(f"  dropped {len(dropped)} junk entries: "
                         f"{dict(collections.Counter(dropped.values()))}\n")

    for w in informal(a.top_k):
        oracle[w] = w
    sys.stderr.write(f"  {len(informal(a.top_k))} informal words added back (K = {a.top_k})\n")

    if a.british:
        gb = load_hunspell("en-GB")
        british = []
        for _, w in rejected:
            form = next((f for f in (w, w[:1].upper() + w[1:]) if accepts(gb, f)), None)
            if form is None or w in oracle or (a.drop_junk and junk(w, form)):
                continue
            oracle[w] = form
            british.append(form)
        sys.stderr.write(f"  {len(british)} words en_GB accepts and en_US rejected added back\n")

    extra, leipzig, hunspell = [], {}, set()
    if a.apostrophes:
        leipzig, leipzig_total = leipzig_apostrophe_counts(a.apostrophes)
        opus_total = sum(counts.values())
        floor = min(count[w] for w in oracle)
        hunspell = load_hunspell()
        for w, c in leipzig.items():
            form = next((f for f in (w, w[:1].upper() + w[1:]) if f in hunspell), None)
            estimate = c / leipzig_total * opus_total
            if form is None or w in oracle or estimate < floor or (a.drop_junk and junk(w, form)):
                continue
            extra.append((w, estimate))
            count[w] = estimate
            oracle[w] = form
        sys.stderr.write(f"  {len(extra)} words with an apostrophe from {a.apostrophes}\n")

    if a.corpus_case:
        # Hunspell takes `Rn` (radon), `Ur` (the city) and `Cd` (cadmium) only capitalised, so they were stored
        # so — and the noun capitalisation in LatinLanguageProvider, written for German, then turned "busy rn"
        # into "busy Rn". The corpus says how each word is really written.
        forms = generate.load_mid_sentence_forms(a.corpus_case)
        fate = collections.Counter()
        for w, form in list(oracle.items()):
            if form == form.lower():
                continue
            what, why = corpus_case(*sightings(forms, w), a.corpus_case_min)
            if what == "lower":
                oracle[w] = w
            elif what == "drop":
                del oracle[w]
            fate[f"{what}: {why}"] += 1
        sys.stderr.write(f"  capitals by {a.corpus_case} ({a.corpus_case_min}+ sightings): {dict(fate)}\n")

    before = {}  # stem → its count before deflation
    if a.deflate_stems:
        # OPUS counted every contraction as its stem and its clitic, so a stem that is a word of its own was
        # counted once more for every n't contraction: `don` for each don't, `haven` for each haven't. OPUS
        # also counted the `'t` on its own, so that count is shared among the n't contractions in the
        # proportions the Leipzig text writes them, and each share is taken off its stem.
        clitics = opus_clitics()
        groups = collections.defaultdict(dict)  # clitic → contraction → Leipzig count
        for w, c in leipzig.items():
            stem, _, clitic = w.partition("'")
            # Only real contractions (Hunspell's): web text also holds `abuse't` and the like. And only `'t`,
            # which OPUS splits off n't contractions and nothing else; `'er` and `'an` it also met on their
            # own (`give 'er one`), so sharing those out would deflate `e` and `xi` for o'er and Xi'an.
            real = w in hunspell or (w[:1].upper() + w[1:]) in hunspell
            if real and clitic in DEFLATED_CLITICS and stem.endswith("n") and clitics.get(clitic):
                groups[clitic][w] = c
        minus = collections.Counter()
        for clitic, group in groups.items():
            total = sum(group.values())
            for w, c in group.items():
                stem = w.partition("'")[0]
                if stem in oracle:
                    minus[stem] += clitics[clitic] * c / total
        floor = min(count[w] for w in oracle)
        for stem, m in minus.items():
            before[stem] = count[stem]
            count[stem] = max(count[stem] - m, floor)

    if oracle.get("i") == "I":
        oracle["i"] = "i"

    def values(counted: dict) -> dict:
        ranked = sorted(((w, counted[w]) for w in oracle), key=lambda kv: (-kv[1], kv[0]))
        if a.keep_scale:
            return keep_scale([(oracle[w], c) for w, c in ranked])
        return generate.to_json(ranked, oracle)

    data = values(count)
    if before:
        undeflated = {**count, **before}
        old_values = values(undeflated)

        def ranks(counted: dict) -> dict:
            return {w: i + 1 for i, w in enumerate(sorted(oracle, key=lambda w: (-counted[w], w)))}

        old_ranks, new_ranks = ranks(undeflated), ranks(count)
        sys.stderr.write("  stems deflated (value, rank): " + ", ".join(
            f"{oracle[s]} {old_values[oracle[s]]} #{old_ranks[s]} -> {data[oracle[s]]} #{new_ranks[s]}"
            for s in sorted(before)) + "\n")

    out = a.out or a.words
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, separators=(",", ":"))
    blob = open(out, "rb").read()
    sys.stderr.write(f"  wrote {out}: {len(data)} words, {len(blob)} bytes, sha256 {hashlib.sha256(blob).hexdigest()}\n")


if __name__ == "__main__":
    main()
