"""Convert the four analyzers' output into paired, text-free document counts."""
from contextlib import ExitStack
import csv
import json
from pathlib import Path
import sys

from measure import DATA, ENGINES, VARIANTS
from accuracy import CONTENT, predictions, reference

SYSTEMS = [(v, e) for v in VARIANTS for e in ENGINES]
HEADER = ["gold", "oov"] + [f"{v}_{e}_{suffix}" for v, e in SYSTEMS
                            for suffix in ("predicted", "correct", "oov_correct")]


def profiles(corpus):
    return ("raw", "base") + (("reading",) if corpus == "kwdlc" else ()) + CONTENT


def documents(base, split, vocabulary):
    names = profiles(base.name)
    files = [base / (split + ext) for ext in (".txt", ".gold", ".groups")]
    jobs = [(p, pair) for p in names for pair in SYSTEMS]
    files += [base / v / e / f"{split}.{p}.jsonl" for p, (v, e) in jobs]
    counts = {}
    with ExitStack() as stack:
        inputs = [stack.enter_context(f.open(encoding="utf-8")) for f in files]
        for i, lines in enumerate(zip(*inputs, strict=True), 1):
            original, expected, readable = reference(lines[1], lines[0].rstrip("\n"), names)
            group = int(lines[2])
            raw = {}
            for profile_id, p in enumerate(names):
                gold = expected[p]
                unseen = {k for k in gold
                          if original[2*k[0]:2*k[1]].decode("utf-16-le") not in vocabulary}
                row = counts.setdefault((group, p), [0] * (len(HEADER) + 1))
                row[0] += 1
                row[1] += len(gold)
                row[2] += len(unseen)
                for j, system in enumerate(SYSTEMS):
                    idx = 3 + profile_id * len(SYSTEMS) + j
                    try:
                        spans, pred = predictions(lines[idx], p, original, readable)
                        if p == "raw":
                            raw[system] = spans
                        elif p in ("base", "reading") and spans != raw[system]:
                            raise ValueError("Label filter changed token spans")
                    except ValueError as exc:
                        raise ValueError(f"{files[idx]}:{i}: {exc}") from exc
                    row[3 + 3*j] += len(pred)
                    row[4 + 3*j] += len(pred & gold)
                    row[5 + 3*j] += len(pred & unseen)
    for (group, p), row in counts.items():
        yield (base.name, split, group, p, *row)


def score(work):
    with (work / "results/counts.tsv").open("w", newline="") as out:
        writer = csv.writer(out, delimiter="\t", lineterminator="\n")
        writer.writerow(["corpus", "split", "document", "profile", "sentences", *HEADER])
        for corpus in DATA:
            with (work / corpus / "lexicon.jsonl").open(encoding="utf-8") as f:
                vocabulary = {json.loads(line)[0] for line in f}
            for split in ("dev", "test"):
                writer.writerows(documents(work / corpus, split, vocabulary))


if __name__ == "__main__":
    score(Path(sys.argv[1]))
