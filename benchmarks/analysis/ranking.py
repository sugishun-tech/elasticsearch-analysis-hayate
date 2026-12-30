#!/usr/bin/env python3
"""Summarize the two full JQaRA test runs using paired query-level bootstrap CIs.

All 100 candidates are ranked, including zero-score documents. Metrics use the
binary labels in rank order; recall and ideal DCG use all positives for the query.
"""
import argparse
import csv
from math import fsum, log2
from pathlib import Path
import re

import numpy as np


ENGINES = ("hayate", "kuromoji")
PROFILES = ("raw", "standard", "search")
METRICS = ("nDCG@10", "MRR@10", "Recall@10", "Hit@1", "Hit@10")
QUERIES = 1667
RESAMPLES = 10_000
SEED = 20261230
DISCOUNT = tuple(1 / log2(i + 2) for i in range(10))


def metrics(top10, positive):
    hits = [i for i, label in enumerate(top10) if label == "1"]
    ideal = fsum(DISCOUNT[:positive])
    ndcg = fsum(DISCOUNT[i] for i in hits) / ideal
    reciprocal = 1 / (hits[0] + 1) if hits else 0
    return ndcg, reciprocal, len(hits) / positive, int(0 in hits), int(bool(hits))


def load(directory):
    values = np.empty((QUERIES, len(ENGINES), len(PROFILES), len(METRICS)))
    positives = {}
    for engine, name in enumerate(ENGINES):
        path = directory / f"ranks-{name}.tsv"
        matches = np.full((QUERIES, len(PROFILES)), -1)
        with path.open(encoding="utf-8", newline="") as stream:
            rows = csv.reader(stream, delimiter="\t")
            if next(rows, []) != ["profile", "query", "positive", "matches", "top10"]:
                raise ValueError(f"Unexpected columns in {path}")
            for profile, query, positive, count, top10 in rows:
                q, n, k = int(query), int(positive), int(count)
                p = PROFILES.index(profile)
                if not (0 <= q < QUERIES and 1 <= n <= 28 and 0 <= k <= 100
                        and re.fullmatch("[01]{10}", top10) and top10.count("1") <= n):
                    raise ValueError(f"Invalid rank data at {path}:{rows.line_num}")
                if matches[q, p] != -1 or positives.setdefault(q, n) != n:
                    raise ValueError(f"Duplicate row or inconsistent positives at {path}:{rows.line_num}")
                matches[q, p] = k
                values[q, engine, p] = metrics(top10, n)
        if (matches < 0).any():
            raise ValueError(f"Missing queries in {path}")
        for p, profile in enumerate(PROFILES):
            empty = np.count_nonzero(matches[:, p] == 0)
            print(f"{name}/{profile}: {empty}/{QUERIES} queries with no positive BM25 score")
    return values


def bootstrap(values):
    """Use the same sampled query indices for every estimator in a replicate."""
    rng = np.random.Generator(np.random.PCG64(SEED))
    n = len(values)
    means = np.empty((RESAMPLES, *values.shape[1:]))
    # Count each query's multiplicity per replicate to avoid copying all five
    # metrics for each engine and profile for every resampled observation.
    batch = 200
    for start in range(0, RESAMPLES, batch):
        size = min(batch, RESAMPLES - start)
        draws = rng.integers(n, size=(size, n), dtype=np.int32)
        draws += np.arange(size, dtype=np.int32)[:, None] * n
        weights = np.bincount(draws.ravel(), minlength=size * n).reshape(size, n)
        means[start:start + size] = np.einsum("bq,q...->b...", weights, values) / n
    return means


def estimate(values, samples):
    low, high = np.quantile(samples, [0.025, 0.975], method="linear")
    return [f"{value:.9f}" for value in (values.mean(), low, high)]


def difference(left, right, left_samples, right_samples):
    delta = left - right
    return [*estimate(delta, left_samples - right_samples),
            np.count_nonzero(delta > 0), np.count_nonzero(delta == 0), np.count_nonzero(delta < 0)]


def write_reports(directory, values, samples):
    comparisons = ["delta", "delta_ci_low", "delta_ci_high", "wins", "ties", "losses"]
    with (directory / "ranking.tsv").open("w", encoding="utf-8", newline="") as output:
        writer = csv.writer(output, delimiter="\t", lineterminator="\n")
        writer.writerow(["profile", "metric", "queries", "hayate", "hayate_ci_low", "hayate_ci_high",
                         "kuromoji", "kuromoji_ci_low", "kuromoji_ci_high", *comparisons])
        for p, profile in enumerate(PROFILES):
            for m, metric in enumerate(METRICS):
                h, k = values[:, :, p, m].T
                hs, ks = samples[:, :, p, m].T
                writer.writerow([profile, metric, len(h), *estimate(h, hs), *estimate(k, ks),
                                 *difference(h, k, hs, ks)])

    with (directory / "filter-effect.tsv").open("w", encoding="utf-8", newline="") as output:
        writer = csv.writer(output, delimiter="\t", lineterminator="\n")
        writer.writerow(["engine", "profile", "queries", "raw_ndcg10", "profile_ndcg10", *comparisons])
        for e, engine in enumerate(ENGINES):
            scores = values[:, e, :, METRICS.index("nDCG@10")]
            draws = samples[:, e, :, METRICS.index("nDCG@10")]
            for p, profile in enumerate(PROFILES[1:], start=1):
                raw, current = scores[:, 0], scores[:, p]
                writer.writerow([engine, profile, len(raw), f"{raw.mean():.9f}", f"{current.mean():.9f}",
                                 *difference(current, raw, draws[:, p], draws[:, 0])])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("results_dir", type=Path)
    args = parser.parse_args()
    values = load(args.results_dir)
    write_reports(args.results_dir, values, bootstrap(values))


if __name__ == "__main__":
    main()
