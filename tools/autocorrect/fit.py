#!/usr/bin/env python3
"""
Fit the weights of the English corrector's decision (CorrectionOdds.kt) to typing whose meaning is known.

    python3 -I fit.py evidence.jsonl            shows the new weights and what they do beside the old ones
    python3 -I fit.py evidence.jsonl --write    puts them into CorrectionOdds.kt as well

The evidence is what the keyboard's own code found and weighed for the cases of cases.py; README.md has the commands.
The model is a softmax over everything an unlisted word may be: itself as typed, and each reading. This script knows
only how the evidence of one of them adds up (as_typed() and reading(), the same sums as in CorrectionOdds.kt), and
refuses to go on when that no longer gives the confidence the keyboard came to.

Four fifths of the cases are fitted. The table shows the other fifth, so what it says is not learned by heart.

How sure Space has to be follows from what a mistake costs: PRICE says how many slips have to be put right for one
right word changed, and the bar that gains most at its price is shown for each strength. It is only shown: these cases
hold fewer kinds of right words than people write, and the bars in CorrectionOdds.kt are set by hand, over whole texts.

Standard library only. A minute or two, and about 1 GB for 80,000 cases.
"""
import argparse
import collections
import json
import math
import re
import sys
import zlib
from pathlib import Path

ODDS = Path(__file__).resolve().parents[2] / \
    "app/src/main/kotlin/dev/patrickgold/florisboard/ime/nlp/latin/CorrectionOdds.kt"
START, END = "tools/autocorrect/fit.py writes everything from here", "End of what fit.py writes."
CONSTANT = re.compile(r"(const val (\w+) = )(-?[\d.]+)(?=\s)")

# What each set of cases counts for. Slips and right words weigh the same in the fit; within each, real typing weighs
# most, and the made slips by about how often each kind happens. A set that is not here is only looked at.
SLIPS = {
    "ite": 0.42, "tweet": 0.03, "human": 0.08, "ite-joined": 0.013, "slip-joined": 0.019,
    "ite-space": 0.007, "slip-space": 0.011,
    "slip-beside": 0.09, "slip-around": 0.11, "slip-left-out": 0.08, "slip-twice": 0.03, "slip-extra": 0.04,
    "slip-swapped": 0.04, "slip-far": 0.005, "slip-two": 0.025,
}
RIGHT = {
    "ite-right": 0.20, "tweet-right": 0.25, "text-right": 0.25, "foreign-right": 0.08, "rare-right": 0.06,
    "plural-right": 0.05, "name-right": 0.04, "name-start-right": 0.03, "name-small-right": 0.04,
}

# Of 1,000 words typed on a phone about 60 have a slip, 40 of them such that no word of the list came out, and about 13
# are right although the list lacks them. Only their ratio matters, and only for the bars.
SLIPS_PER_1000, RIGHT_PER_1000 = 40, 13
# A right word changed is about five times as bad as a slip left alone. Balanced asks for more than that: the gain
# hardly moves between 5 and 8, and the names, abbreviations and foreign words people write come in more kinds than are
# fitted.
PRICE = {"CAUTIOUS_BAR": 30, "BALANCED_BAR": 8, "AGGRESSIVE_BAR": 2}

# As TouchScoring.kt has it.
LM_SPAN = 4.0
# In the order in which the evidence lists them.
SLIP_KINDS = [
    "MIS_HIT", "TAP_COST", "MISSPELT", "FAR_OFF", "LEFT_SINGLE", "LEFT_OUT", "UNMARKED", "TYPED_TWICE", "STRAY_BESIDE",
    "STRAY", "SWAPPED",
]

# Readings this many nats behind the likeliest have no say; leaving them out saves most of the work.
WITHIN = 14.0


def as_typed(word, fixed):
    """The evidence for a word being meant as it stands, by the name of its weight."""
    n = word["letters"]
    return {
        "AS_TYPED": 1,
        "AS_TYPED_LENGTH": min(n, fixed["LONGEST"]) / 4,
        "AS_TYPED_TWO_LETTERS": n == 2,
        "AS_TYPED_THREE_LETTERS": n == 3 and not word["apostrophe"],
        "AS_TYPED_RARE_FORM": word["rare"],
        "AS_TYPED_LONG_RARE_FORM": word["rare"] and n >= fixed["LONG_RARE_FORM"],
        "AS_TYPED_NO_CONTEXT": not word["context"],
        "AS_TYPED_NAME": word["name"],
        "AS_TYPED_MADE_OF_WORDS": word["made_of_words"],
        "AS_TYPED_LETTERS": word["look"],
        "AS_TYPED_AMONG_UNKNOWN": word["unknown_before"],
        "AS_TYPED_BEFORE": word["times_before"] == 1,
        "AS_TYPED_OFTEN_BEFORE": word["times_before"] > 1,
    }


def reading(candidate, word):
    """The evidence for a reading, and how many slips it has after the first."""
    prior = max(candidate["freq"] - 128, 0) / 127 * LM_SPAN
    evidence = {
        "FREQUENCY": prior,
        "FREQUENCY_NO_CONTEXT": 0 if word["context"] else prior,
        "CONTEXT": candidate["context"],
        "CHANCE": candidate["chance"],
    }
    if "split" in candidate:
        evidence["TWO_WORDS"] = 1
        if "missed_space" in candidate:
            evidence["SPACE_MISSED"] = 1
            evidence["SPACE_MISSED_HEIGHT"], evidence["SPACE_MISSED_UNPAIRED"] = candidate["missed_space"]
        else:
            evidence["SPACE_AS_LETTER"] = candidate["split"] == "letter"
        return evidence, 0
    *kinds, edits, at_start, taps_agree = candidate["slips"]
    evidence.update(zip(SLIP_KINDS, kinds))
    evidence["AT_START"] = at_start
    evidence["TAPS_AGREE"] = taps_agree
    evidence["LOSES_ITS_S"] = candidate["loses_s"]
    evidence["SMALL_FOR_NAME"] = candidate["small_for_name"]
    # An apostrophe left out on purpose is no slip, but on top of one it says less.
    mistakes = edits - evidence["UNMARKED"]
    if mistakes:
        evidence["UNMARKED_TOO"] = evidence.pop("UNMARKED")
    return evidence, max(mistakes - 1, 0)


class Model:
    """The weights in a fixed order, and the odds of an option under them. Those in [fixed] stay as they are."""

    def __init__(self, weights, fixed):
        self.names = list(weights) + list(fixed)
        self.values = list(weights.values()) + list(fixed.values())
        self.at = {name: i for i, name in enumerate(self.names)}
        self.fitted = len(weights)
        self.fixed = fixed
        self.further, self.further_length, self.mis_hit = (
            self.at[name] for name in ("FURTHER_SLIP", "FURTHER_SLIP_LENGTH", "MIS_HIT")
        )

    def option(self, evidence, further=0, letters=0):
        """What can be weighed: the evidence as pairs of a weight's place and its amount, and the further slips."""
        pairs = []
        for name, amount in evidence.items():
            if amount:
                if name not in self.at:
                    raise KeyError(f"CorrectionOdds.kt has no weight {name}")
                pairs.append((self.at[name], float(amount)))
        return tuple(pairs), further, min(letters, self.fixed["LONGEST"]) / 4

    def slopes(self, option, values):
        """The option's evidence with the slips after the first put under the weights that price them here."""
        pairs, further, length = option
        if not further:
            return pairs
        if values[self.further] + values[self.further_length] * length > -values[self.mis_hit]:
            # However long the word, another slip is no good news: a tap that missed its key is what it costs at least.
            return pairs + ((self.mis_hit, -float(further)),)
        return pairs + ((self.further, float(further)), (self.further_length, further * length))

    def odds(self, option, values):
        return sum(values[i] * amount for i, amount in self.slopes(option, values))


def confidence(odds, lead):
    """How much likelier [lead] is than all the others together, in nats. The first is the word as typed."""
    others = [o for i, o in enumerate(odds) if i != lead]
    most = max(others)
    return odds[lead] - most - math.log(sum(math.exp(o - most) for o in others))


class Case:
    __slots__ = ("id", "set", "options", "meant", "barred", "asks_more", "edits", "no_context", "weight")


def read(path, model):
    """The cases in which something was decided, and how many there were of each set."""
    cases, total = [], collections.Counter()
    with open(path, encoding="utf-8") as lines:
        for line in lines:
            row = json.loads(line)
            total[row["set"]] += 1
            if "decision" not in row:
                continue
            word, rivals = row["word"], [r for r in row["readings"] if r["rival"]]
            options = [model.option(as_typed(word, model.fixed))]
            for r in rivals:
                evidence, further = reading(r, word)
                options.append(model.option(evidence, further, word["letters"]))
            odds = [model.odds(o, model.values) for o in options]
            lead = max(range(1, len(odds)), key=odds.__getitem__)
            if abs(confidence(odds, lead) - row["decision"]["confidence"]) > 1e-4:
                sys.exit(f"{row['id']}: the keyboard was {row['decision']['confidence']:.4f} sure, this script would "
                         f"be {confidence(odds, lead):.4f}. CorrectionOdds.kt has changed since the evidence was written "
                         f"down, or its sums have and as_typed() or reading() have not.")
            meant = row["meant"].lower().replace("’", "'")
            texts = [None] + [r["text"] for r in rivals]
            keep = [i for i, o in enumerate(odds) if i in (0, lead) or texts[i] == meant or o > max(odds) - WITHIN]
            texts = [texts[i] for i in keep]
            case = Case()
            case.id, case.set = row["id"], row["set"]
            case.options = [options[i] for i in keep]
            # A right word is meant as typed, and a slip whose word was not found is best left alone.
            case.meant = texts.index(meant) if meant in texts else 0
            case.barred = [True] + [rivals[i - 1]["barred"] for i in keep[1:]]
            case.asks_more = [0] + [model.fixed["RARE_BAR"] if rivals[i - 1]["rare"] else 0 for i in keep[1:]]
            case.edits = [0] + [rivals[i - 1]["slips"][-3] for i in keep[1:]]
            case.no_context = not word["context"]
            cases.append(case)
    return cases, total


def weigh(cases, total):
    """Gives each case its weight: its set's share, spread over the set. Their mean is one."""
    share = {**SLIPS, **RIGHT}
    for case in cases:
        case.weight = share.get(case.set, 0) / total[case.set]
    mean = sum(case.weight for case in cases) / len(cases)
    for case in cases:
        case.weight /= mean


def fit(model, cases, ridge=1.0, rounds=40):
    """
    The weights under which what was meant is likeliest, by Newton's method. [ridge] holds back a weight that few cases
    speak about.
    """
    cases = [case for case in cases if case.weight > 0]
    values = model.values[:]
    size = len(values)

    def loss(at):
        total = sum(0.5 * ridge * v * v for v in at[:model.fitted])
        for case in cases:
            odds = [model.odds(o, at) for o in case.options]
            most = max(odds)
            total += case.weight * (most + math.log(sum(math.exp(o - most) for o in odds)) - odds[case.meant])
        return total

    now = loss(values)
    for _ in range(rounds):
        slope = [-ridge * v for v in values]
        bend = [[0.0] * size for _ in range(size)]
        for i in range(size):
            bend[i][i] = ridge
        for case in cases:
            slopes = [model.slopes(o, values) for o in case.options]
            odds = [sum(values[i] * amount for i, amount in s) for s in slopes]
            most = max(odds)
            chances = [math.exp(o - most) for o in odds]
            whole = sum(chances)
            mean = collections.defaultdict(float)
            for i, amount in slopes[case.meant]:
                slope[i] += case.weight * amount
            for pairs, chance in zip(slopes, chances):
                chance /= whole
                if chance < 1e-7:
                    continue
                for i, amount in pairs:
                    mean[i] += chance * amount
                    row, amount = bend[i], amount * chance * case.weight
                    for j, other in pairs:
                        row[j] += amount * other
            for i, amount in mean.items():
                slope[i] -= case.weight * amount
                row, amount = bend[i], amount * case.weight
                for j, other in mean.items():
                    row[j] -= amount * other
        few = model.fitted
        step = solve([row[:few] for row in bend[:few]], slope[:few]) + [0.0] * (size - few)
        length = 1.0
        while True:
            new = [v + length * s for v, s in zip(values, step)]
            then = loss(new)
            if then <= now or length < 1e-3:
                break
            length /= 2
        gained, values, now = now - then, new, then
        print(f"  {now / len(cases):.5f} a case", file=sys.stderr)
        if gained < 1e-6 * now:
            break
    # Two decimals say all there is to say.
    return [round(v, 2) for v in values]


def solve(matrix, right):
    """Solves a system of linear equations by elimination."""
    n = len(right)
    rows = [row[:] + [r] for row, r in zip(matrix, right)]
    for i in range(n):
        pivot = max(range(i, n), key=lambda k: abs(rows[k][i]))
        rows[i], rows[pivot] = rows[pivot], rows[i]
        for k in range(i + 1, n):
            factor = rows[k][i] / rows[i][i]
            if factor:
                rows[k] = [a - factor * b for a, b in zip(rows[k], rows[i])]
    out = [0.0] * n
    for i in reversed(range(n)):
        out[i] = (rows[i][n] - sum(rows[i][j] * out[j] for j in range(i + 1, n))) / rows[i][i]
    return out


class Choice:
    """What the decision puts forward for a case, and from which bar down Space takes it."""

    __slots__ = ("case", "lead", "sure")

    def __init__(self, model, case, values):
        odds = [model.odds(o, values) for o in case.options]
        self.case = case
        self.lead = max(range(1, len(odds)), key=odds.__getitem__)
        self.sure = -math.inf if case.barred[self.lead] else confidence(odds, self.lead) - case.asks_more[self.lead]

    @property
    def is_meant(self):
        return self.lead == self.case.meant


def bars(choices, total):
    """For each strength the bar at which slips put right, less those made worse and right words changed, gain most."""
    out = {}
    for name, price in PRICE.items():
        steps = []
        for choice in choices:
            kind = choice.case.set
            if kind in SLIPS:
                gain = (1 if choice.is_meant else -1) * SLIPS_PER_1000 * SLIPS[kind] / total[kind]
            elif kind in RIGHT:
                gain = -price * RIGHT_PER_1000 * RIGHT[kind] / total[kind]
            else:
                continue
            steps.append((choice.sure, gain))
        steps.sort(reverse=True)
        best, gained, bar = 0.0, 0.0, math.inf
        for sure, gain in steps:
            gained += gain
            if gained > best and sure > -math.inf:
                best, bar = gained, sure
        out[name] = round(bar, 1)
    return out


def table(choices, bar):
    """For each set how many of its cases are put right, made worse or, being right, changed."""
    counts = collections.defaultdict(collections.Counter)
    for choice in choices:
        case = choice.case
        rows = [case.set]
        is_right = case.set in RIGHT
        if case.no_context and case.set != "half-typed":
            rows.append("first word, " + ("right" if is_right else "slips"))
        if choice.sure >= bar:
            what = "changed" if is_right else "right" if choice.is_meant else "worse"
            if case.edits[choice.lead] > 2:
                rows.append("three edits and more")
            for row in rows:
                counts[row][what] += 1
        for row in rows:
            counts[row]["n"] += 1
    return counts


def show(old, new):
    print(f"{'':24s}{'cases':>7s}   {'put right':>13s}   {'made worse':>13s}   {'changed':>13s}")
    order = [*SLIPS, *RIGHT]
    for name in sorted(new.keys() | old.keys(), key=lambda s: (order.index(s) if s in order else len(order), s)):
        cells = "   ".join(
            f"{old[name][what]:5d} > {new[name][what]:5d}" for what in ("right", "worse", "changed")
        )
        print(f"{name:24s}{new[name]['n']:7d}   {cells}")


def constants(text):
    """The numbers this script fits, and the others the file holds."""
    start, end = text.index(START), text.index(END)
    return tuple(
        {name: float(value) for _, name, value in CONSTANT.findall(part)}
        for part in (text[start:end], text[:start] + text[end:])
    )


def with_constants(text, values):
    """[text] with the block's numbers replaced."""
    start, end = text.index(START), text.index(END)
    block = CONSTANT.sub(lambda m: m[1] + str(values.get(m[2], m[3])), text[start:end])
    return text[:start] + block + text[end:]


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("evidence", type=Path)
    parser.add_argument("--write", action="store_true", help="put the numbers into CorrectionOdds.kt")
    parser.add_argument("--odds", type=Path, default=ODDS)
    args = parser.parse_args()
    source = args.odds.read_text("utf-8")
    old, fixed = constants(source)
    bar = fixed["BALANCED_BAR"]
    model = Model(old, fixed)
    cases, total = read(args.evidence, model)
    weigh(cases, total)
    shown = [case for case in cases if zlib.crc32(case.id.encode()) % 5 == 0]
    values = fit(model, [case for case in cases if zlib.crc32(case.id.encode()) % 5])
    print("Space at Balanced, old > new, in the fifth of the cases that was not fitted\n")
    show(table([Choice(model, case, model.values) for case in shown], bar),
         table([Choice(model, case, values) for case in shown], bar))
    print()
    for name, was, now in zip(list(old), model.values, values):
        print(f"{name:26s}{was:8.2f} > {now:6.2f}")
    print("\nThe bars as they are set, and what these cases alone would make of them")
    for name, best in bars([Choice(model, case, values) for case in cases], total).items():
        print(f"{name:26s}{fixed[name]:8.1f}   {best:6.1f}")
    if args.write:
        args.odds.write_text(with_constants(source, dict(zip(old, values))), "utf-8")


if __name__ == "__main__":
    main()
