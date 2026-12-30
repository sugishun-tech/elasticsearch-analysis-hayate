"""Audit paired counts and timings, then regenerate the tables without any corpus or JDK."""
from collections import defaultdict
import csv
import json
from pathlib import Path
from statistics import median
import sys
import numpy as np

from measure import HERE, DATA, ENGINES, VARIANTS, FORKS, ROUNDS, TARGET
from score import HEADER, SYSTEMS, profiles

TIMED = ("raw", "base", "reading", "standard", "search", "completion")
NAMES = {"kwdlc": "KWDLC", "gsd": "UD Japanese GSD", "release": "配布版", "refit": "共通辞書・再学習"}
SEED, DRAWS = 20261230, 10000


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    with path.open(encoding="utf-8") as f:
        yield from csv.DictReader(f, delimiter="\t")


def write(path, fields, rows):
    with path.open("w", encoding="utf-8", newline="") as stream:
        w = csv.writer(stream, delimiter="\t", lineterminator="\n")
        w.writerow(fields.split())
        w.writerows(rows)


def metadata(results):
    previous = json.loads((HERE.parent / "results/corpora.json").read_text())
    splits = {}
    for c in DATA:
        meta, h, k = [json.loads((results / c / (file + ".json")).read_text())
                      for file in ("split", "fit-h", "fit-k")]
        splits[c] = meta["splits"]
        lex = meta["lexicon"]
        train, dev, test = [splits[c][s] for s in ("train", "dev", "test")]
        require(lex["source"] == "train" and lex["sha256"] == h["sha256"]["lexicon.jsonl"]
                == k["lexicon_sha256"] and lex["surfaces"] == h["surfaces"] == k["surfaces"]
                and lex["rows"] == k["entries"] and k["verified_fst"]
                and lex["occurrences"] == k["token_frequency"]
                and lex["occurrences"] + sum(lex["excluded_occurrences"].values()) == train["tokens"]
                and train["tokens"] == k["train_tokens"] and train["sentences"] == k["train_sentences"]
                and train["sha256"]["train.jsonl"] == h["sha256"]["train.jsonl"] == k["train_sha256"]
                and dev["sha256"]["dev.jsonl"] == h["sha256"]["dev.jsonl"], f"{c} training mismatch")
        require(test["sha256"]["test.txt"] == previous[c]["txt_sha256"]
                and test["sha256"]["test.gold"] == previous[c]["jsonl_sha256"], f"{c} test mismatch")
    return splits


def throughput(results, splits):
    data, outputs, order = defaultdict(dict), {}, {}
    for r in read(results / "times.tsv"):
        v, c, e, p = (r[k] for k in ("variant", "corpus", "engine", "profile"))
        f, i, j, n, size, lines, tokens, wall, cpu, checksum = (
            int(r[k]) for k in "fork round order copies bytes lines tokens wall_ns cpu_ns checksum".split())
        key = (c, v, p, e)
        meta = splits[c]["test"]
        require(1 <= f <= FORKS and 0 <= i < ROUNDS and 0 <= j < len(TIMED)
                and (f, i) not in data[key] and v in VARIANTS and p in TIMED and e in ENGINES
                and size == meta["utf8_bytes"] and lines == meta["sentences"]
                and n == (TARGET + size - 1) // size and min(tokens, wall, cpu) > 0, f"Invalid timing {key}")
        require(order.setdefault((f, i, j), p) == p, "Unpaired profile order")
        require(outputs.setdefault(key, (tokens, checksum)) == (tokens, checksum), f"Output changed {key}")
        data[key][f, i] = (1000 * n * size / wall, 1000 * n * size / cpu)
    rows, speeds = [], {}
    for c in DATA:
        for v in VARIANTS:
            for p in TIMED:
                for e in ENGINES:
                    key = c, v, p, e
                    times = data[key]
                    require(len(times) == FORKS * ROUNDS, f"Incomplete timing series {key}")
                    def medians(column):
                        return [median(times[f, i][column] for i in range(ROUNDS)) for f in range(1, FORKS+1)]
                    forks = medians(0)
                    speeds[key] = median(forks)
                    rows.append((*key, outputs[key][0], speeds[key], median(medians(1)), *forks))
    write(results / "speed.tsv",
          "corpus variant profile engine tokens MB_s cpu_MB_s " + " ".join(f"fork{i+1}" for i in range(FORKS)), rows)
    return speeds


def intervals(docs):
    # One draw per document, shared by every system and profile. Recompute pooled
    # F1 on whole bootstrap samples rather than averaging per-document scores.
    rng = np.random.Generator(np.random.PCG64(SEED))
    n = len(next(iter(docs.values())))
    samples = {p: [] for p in docs}
    for _ in range(0, DRAWS, 200):
        indices = rng.integers(n, size=(200, n))
        weights = np.array([np.bincount(row, minlength=n) for row in indices])
        for p, counts in docs.items():
            sums = weights @ counts
            scores = 2 * sums[:, 3::3] / (sums[:, :1] + sums[:, 2::3])
            samples[p].append(scores[:, ::2] - scores[:, 1::2])
    return {p: np.quantile(np.concatenate(x), [.025, .975], axis=0).T for p, x in samples.items()}


def accuracy(results, splits):
    groups = defaultdict(dict)
    previous = {(r["dataset"], r["profile"], r["engine"]):
                tuple(int(r[k]) for k in ("gold", "predicted", "correct"))
                for r in read(HERE.parent / "results/morphology.tsv")}
    for r in read(results / "counts.tsv"):
        c, s, p = (r[k] for k in ("corpus", "split", "profile"))
        d = int(r["document"])
        values = [int(r[k]) for k in ["sentences", *HEADER]]
        block = groups[c, s, p]
        require(d not in block and min(values) >= 0 and values[0] > 0 and values[1] >= values[2], "Invalid counts")
        for j in range(3, len(values), 3):
            pred, tp, unseen = values[j:j+3]
            require(unseen <= min(tp, values[2]) and tp <= pred and tp - unseen <= values[1] - values[2],
                    "Impossible TP or OOV count")
        block[d] = values
    rows, gaps, metrics, ci = [], [], {}, {}
    for c in DATA:
        for s in ("dev", "test"):
            meta = splits[c][s]
            docs = {}
            for p in profiles(c):
                counts = groups.pop((c, s, p))
                require(set(counts) == set(range(meta["documents"])), "Missing document")
                a = np.array([counts[i] for i in range(len(counts))])
                require(a[:, 0].sum() == meta["sentences"], "Wrong sentence count")
                docs[p] = a[:, 1:]
            bounds = intervals(docs) if s == "test" else {}
            for p, values in docs.items():
                gold, oov, *systems = values.sum(axis=0).tolist()
                for j, (v, e) in enumerate(SYSTEMS):
                    pred, tp, hit = systems[3*j:3*j+3]
                    if (v, s) == ("release", "test"):
                        require(previous.pop((c, p, e)) == (gold, pred, tp), f"Baseline drift {c} {p} {e}")
                    key = c, s, v, p, e
                    f1 = 2 * tp / (pred + gold)
                    metrics[key] = f1, hit / oov, (tp-hit) / (gold-oov)
                    rows.append((*key, gold, pred, tp, oov, hit, tp / pred, tp / gold, *metrics[key]))
                if s == "test":
                    for v, band in zip(VARIANTS, bounds[p], strict=True):
                        key = c, s, v, p
                        a, b = [metrics[key + (e,)][0] for e in ENGINES]
                        ci[c, v, p] = (a-b, *band)
                        gaps.append((c, v, p, a-b, *band))
    require(not groups and not previous, "Unexpected profile or incomplete baseline comparison")
    write(results / "metrics.tsv", "corpus split variant profile engine gold predicted correct oov oov_correct "
          "precision recall f1 oov_recall known_recall", rows)
    write(results / "differences.tsv", "corpus variant profile f1_gap lo95 hi95", gaps)
    return metrics, ci


def render(results):
    splits = metadata(results)
    speeds = throughput(results, splits)
    metrics, ci = accuracy(results, splits)
    out = [
        "# 配布版と共通辞書での再学習版の比較", "",
        "[手順・解釈](../README.md) ・ [環境](environment.json) ・ [速度](speed.tsv) ・ "
        "[精度](metrics.tsv) ・ [差の区間](differences.tsv)", "",
        "各組の左が Hayate、右が Kuromoji。速度は test の入力 MB/s、倍率は Hayate ÷ Kuromoji。"
        "各 JVM の5回の中央値を求め、4 JVM の中央値を掲載した。", "",
        "F1 は %、差は Hayate − Kuromoji のポイント差。括弧内は文書をペアで復元抽出した95%区間。"
        "standard と search の正解は内容語の区間と正規化原形。検索順位は評価していない。"
        "読みの正解がない GSD と補完候補の正解がない completion の該当欄は空欄とした。", ""]
    for c in DATA:
        out.extend([f"## {NAMES[c]}", ""])
        for v in VARIANTS:
            out.extend([f"### {NAMES[v]}", "",
                        "| 構成 | MB/s | 倍率 | dev F1 | test F1 | test 差（95%区間） |",
                        "|---|---:|---:|---:|---:|---:|"])
            for p in TIMED:
                a, b = [speeds[c, v, p, e] for e in ENGINES]
                pair, gap = ["", ""], ""
                if p in profiles(c):
                    pair = [" / ".join(f"{metrics[c,s,v,p,e][0]*100:.2f}" for e in ENGINES)
                            for s in ("dev", "test")]
                    delta, lo, hi = ci[c, v, p]
                    gap = f"{100*delta:+.2f}（{100*lo:+.2f}, {100*hi:+.2f}）"
                out.append(f"| {p} | {a:.2f} / {b:.2f} | {a/b:.2f} | {pair[0]} | {pair[1]} | {gap} |")
            out.append("")
    out.extend(["## 標準・共通検索での速度のばらつき", "",
                "各 JVM 内の中央値の範囲（MB/s）。右端は起動番号をそろえた4組のうち Hayate が速かった回数。"
                "各組の実行は同じ論理 CPU で順番に行った。", "",
                "| コーパス | 条件 | 構成 | Hayate | Kuromoji | Hayate が上回った回数 |",
                "|---|---|---|---:|---:|---:|"])
    forks = {(r["corpus"], r["variant"], r["profile"], r["engine"]):
             [float(r[f"fork{i+1}"]) for i in range(FORKS)] for r in read(results / "speed.tsv")}
    for c in DATA:
        for v in VARIANTS:
            for p in ("standard", "search"):
                a, b = [forks[c, v, p, e] for e in ENGINES]
                wins = sum(x > y for x, y in zip(a, b, strict=True))
                out.append(f"| {NAMES[c]} | {NAMES[v]} | {p} | {min(a):.2f}〜{max(a):.2f} | "
                           f"{min(b):.2f}〜{max(b):.2f} | {wins} / {FORKS} |")
    out.extend(["", "## 再学習版の test 再現率", "",
                "各正解語の表層が共通辞書にあるかで区分した。表記が同じで品詞・読みが異なる場合も既知に含める。"
                "各列は一致した正解語の割合（%）。", "",
                "| コーパス | 構成 | 既知語 | 辞書外 |", "|---|---|---:|---:|"])
    for c in DATA:
        for p in profiles(c):
            cols = [" / ".join(f"{metrics[c,'test','refit',p,e][j]*100:.2f}" for e in ENGINES) for j in (2, 1)]
            out.append(f"| {NAMES[c]} | {p} | {cols[0]} | {cols[1]} |")
    (results / "REPORT.md").write_text("\n".join(out) + "\n", encoding="utf-8")


if __name__ == "__main__":
    render(Path(sys.argv[1]) if len(sys.argv) > 1 else HERE / "results")
