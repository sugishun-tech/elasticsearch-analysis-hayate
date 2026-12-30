#!/usr/bin/env python3
"""Score exact UTF-16 spans per sentence, pooling TP, predictions and gold across sentences.

raw: segmentation only. base: literal lemma. reading: KWDLC surface reading.
standard/search: POS-selected content lemmas, a proxy and not retrieval relevance.
Labels for these last two profiles use the same normalization on both sides.
"""
import argparse
from contextlib import ExitStack
import csv
import json
from pathlib import Path
import re
import unicodedata

from corpora import KATAKANA


ENGINES = ("hayate", "kuromoji")
CONTENT = ("standard", "search")
HEADER = ("dataset", "profile", "engine", "gold", "predicted", "correct", "precision", "recall", "f1")


def excluded(text):
    return all(c.isspace() or unicodedata.category(c)[0] in "PS" for c in text)


def key(profile, start, end, term):
    if profile == "raw":
        return start, end
    if profile == "reading":
        term = term.translate(KATAKANA)
    elif profile in CONTENT:
        term = unicodedata.normalize("NFKC", term).lower()
        if re.fullmatch("[\u30a0-\u30ff]{3,}ー", term):
            term = term[:-1]
    return start, end, term


def records(line, size):
    row = json.loads(line)
    if not isinstance(row, list):
        raise ValueError("expected a token array")
    for token in row:
        if not isinstance(token, list) or len(token) != size:
            raise ValueError(f"expected a {size}-field token")
        start, end, term = token[:3]
        if type(start) is not int or type(end) is not int or not 0 <= start < end:
            raise ValueError("invalid token offsets")
        if not isinstance(term, str) or not term:
            raise ValueError("expected a nonempty token string")
    return row


def reference(line, text, profiles):
    """Validate the offsets against the original text, keeping real inter-token whitespace."""
    tokens = records(line, 6)
    if not tokens:
        raise ValueError("empty gold sentence")
    original = text.encode("utf-16-le")
    expected = {p: set() for p in profiles}
    readable = set()
    previous = 0
    for start, end, surface, lemma, reading, content in tokens:
        if start < previous or end * 2 > len(original):
            raise ValueError("overlapping or out-of-range gold token")
        if original[2 * previous:2 * start].decode("utf-16-le").strip():
            raise ValueError("unlabelled non-whitespace text")
        if original[2 * start:2 * end] != surface.encode("utf-16-le"):
            raise ValueError("gold surface does not match original text")
        if type(content) is not bool or any(v is not None and (not isinstance(v, str) or not v)
                                           for v in (lemma, reading)):
            raise ValueError("invalid gold label")
        previous = end
        if excluded(surface):
            continue
        expected["raw"].add(key("raw", start, end, surface))
        if lemma is not None:
            expected["base"].add(key("base", start, end, lemma))
            if content:
                for profile in CONTENT:
                    expected[profile].add(key(profile, start, end, lemma))
        if reading is not None and "reading" in profiles:
            expected["reading"].add(key("reading", start, end, reading))
            readable.update(range(start, end))
    if original[2 * previous:].decode("utf-16-le").strip():
        raise ValueError("truncated gold sentence")
    return original, expected, readable


def predictions(line, profile, original, readable):
    result = set()
    spans = []
    last_start = last_pos = 0
    for start, end, term, position, length in records(line, 5):
        if type(position) is not int or position < last_pos or type(length) is not int or length < 1:
            raise ValueError("invalid position or position length")
        if start < last_start or 2 * end > len(original):
            raise ValueError("decreasing or out-of-range predicted offsets")
        last_start, last_pos = start, position
        # Strict decoding rejects offsets inside surrogate pairs.
        surface = original[2 * start:2 * end].decode("utf-16-le")
        if profile == "raw" and term != surface:
            raise ValueError("raw term does not match original text")
        spans.append((start, end))
        if excluded(surface):
            continue
        # Ignore only predictions wholly outside the readable region. A merge
        # spanning an unknown and a known reading still counts as a prediction.
        if profile == "reading" and readable.isdisjoint(range(start, end)):
            continue
        # Keep output on function words: failing to filter them is a false
        # positive on the content task, even when their own segmentation is right.
        result.add(key(profile, start, end, term))
    return spans, result


def score(work, dataset):
    profiles = ("raw", "base") + (("reading",) if dataset == "kwdlc" else ()) + CONTENT
    totals = {(p, e): [0, 0, 0] for p in profiles for e in ENGINES}
    files = [work / "input" / f"{dataset}.{ext}" for ext in ("txt", "jsonl")]
    files += [work / "raw" / f"{dataset}.{e}.{p}.jsonl" for p, e in totals]
    rows = 0
    with ExitStack() as stack:
        readers = [stack.enter_context(f.open(encoding="utf-8")) for f in files]
        for lines in zip(*readers, strict=True):
            rows += 1
            source = files[1]
            try:
                original, expected, readable = reference(lines[1], lines[0].rstrip("\n"), profiles)
                split = {}
                for source, (p, e), line in zip(files[2:], totals, lines[2:], strict=True):
                    spans, predicted = predictions(line, p, original, readable)
                    if p == "raw":
                        split[e] = spans
                    elif p in ("base", "reading") and split[e] != spans:
                        raise ValueError("label filter changed raw token spans")
                    gold, count, correct = totals[p, e]
                    totals[p, e] = [gold + len(expected[p]), count + len(predicted),
                                    correct + len(expected[p] & predicted)]
            except ValueError as exc:
                raise ValueError(f"{source.name}:{rows}: {exc}") from exc
    if not rows:
        raise ValueError(f"no input data for {dataset}")
    for (profile, engine), (gold, predicted, correct) in totals.items():
        yield (dataset, profile, engine, gold, predicted, correct,
               correct / predicted if predicted else 0, correct / gold if gold else 0,
               2 * correct / (gold + predicted) if gold + predicted else 0)


def diagnostics(work):
    """Keep agreement distinct from accuracy, and separate label errors from boundary errors."""
    agreement, shared = [], []
    for dataset in ("kwdlc", "gsd"):
        for profile in ("raw", "base", "reading", "standard", "search"):
            counts = {name: [0, 0, 0] for name in ("all", "changed")}
            total = same_terms = same_graph = 0
            gold = work / "input" / f"{dataset}.jsonl"
            streams = [work / "raw" / f"{dataset}.{e}.{profile}.jsonl" for e in ENGINES]
            with ExitStack() as stack:
                readers = [stack.enter_context(f.open(encoding="utf-8")) for f in [gold, *streams]]
                for row, left, right in zip(*readers, strict=True):
                    h, k = records(left, 5), records(right, 5)
                    total += 1
                    same_graph += h == k
                    same_terms += [t[2] for t in h] == [t[2] for t in k]
                    if profile not in ("base", "reading"):
                        continue
                    # Both profiles preserve the single-path raw segmentation.
                    lookup = [{(a, b): key(profile, a, b, value) for a, b, value, _, _ in tokens}
                              for tokens in (h, k)]
                    for a, b, surface, lemma, reading, _ in records(row, 6):
                        label = lemma if profile == "base" else reading
                        if label is None or excluded(surface) or not all((a, b) in x for x in lookup):
                            continue
                        wanted = key(profile, a, b, label)
                        for subset in (("all", "changed") if profile == "base" and surface != lemma else ("all",)):
                            counts[subset][0] += 1
                            for i, labels in enumerate(lookup, 1):
                                counts[subset][i] += labels[a, b] == wanted
            agreement.append((dataset, profile, total, same_terms, same_graph))
            for name, group in counts.items():
                if group[0]:
                    shared.append((dataset, profile, name, *group))
    for filename, columns, data in (
            ("agreement.tsv", ("dataset", "profile", "sentences", "same_terms", "same_graph"), agreement),
            ("shared.tsv", ("dataset", "profile", "subset", "gold_spans", "hayate_correct", "kuromoji_correct"), shared)):
        with (work / "results" / filename).open("w", encoding="utf-8", newline="") as out:
            writer = csv.writer(out, delimiter="\t", lineterminator="\n")
            writer.writerow(columns)
            writer.writerows(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("work_dir", type=Path)
    work = parser.parse_args().work_dir
    results = [row for dataset in ("kwdlc", "gsd") for row in score(work, dataset)]
    output = work / "results" / "morphology.tsv"
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("w", encoding="utf-8", newline="") as out:
        writer = csv.writer(out, delimiter="\t", lineterminator="\n")
        writer.writerow(HEADER)
        writer.writerows(results)
    diagnostics(work)


if __name__ == "__main__":
    main()
