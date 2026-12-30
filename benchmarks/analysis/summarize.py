#!/usr/bin/env python3
"""Regenerate summaries from the saved measurements; no Elasticsearch or corpus download."""
import argparse
import csv
from collections import defaultdict
from hashlib import sha256
from itertools import groupby
import json
from pathlib import Path
from statistics import median

import ranking

HERE = Path(__file__).resolve().parent
ENGINES = ("hayate", "kuromoji")
DATASETS = ("kwdlc", "gsd", "jobs", "query")
PROFILES = ("raw", "standard", "search", "reading", "completion")
NAMES = {"kwdlc": "KWDLC", "gsd": "UD GSD", "jobs": "求人原稿", "query": "検索語",
         "raw": "分割のみ", "standard": "標準", "search": "共通検索", "reading": "読み",
         "completion": "補完 index", "typing": "補完 query", "base": "原形"}


def read(path):
    with path.open(encoding="utf-8", newline="") as src:
        yield from csv.DictReader(src, delimiter="\t", quoting=csv.QUOTE_NONE)


def write(path, rows):
    with path.open("w", encoding="utf-8", newline="") as dst:
        writer = csv.DictWriter(dst, fieldnames=rows[0].keys(), delimiter="\t", lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def speed(directory, meta):
    tasks = [(d, p) for d in DATASETS for p in PROFILES] + [("query", "typing")]
    forks = range(1, meta["forks_per_engine"] + 1)
    rounds = range(meta["rounds"])
    samples, inputs, output, order = {}, {}, {}, {}
    for f in forks:
        for engine in ENGINES:
            for row in read(directory / f"times-{f}-{engine}.tsv"):
                task = row["dataset"], row["profile"]
                r, i = int(row["round"]), int(row["order"])
                wall, cpu = int(row["wall_ns"]), int(row["cpu_ns"])
                size, lines, copies = int(row["bytes"]), int(row["lines"]), int(row["copies"])
                stream = int(row["tokens"]), int(row["checksum"])
                k = engine, task, f, r
                if (int(row["fork"]) != f or row["engine"] != engine or task not in tasks or r not in rounds
                        or not 0 <= i < len(tasks) or k in samples or min(wall, cpu, size, lines, copies) < 1
                        or not (copies - 1) * size < meta["minimum_bytes_per_sample"] <= copies * size
                        or inputs.setdefault(task[0], (size, lines)) != (size, lines)
                        or output.setdefault((engine, task), stream) != stream
                        or order.setdefault((f, r, i), task) != task):
                    raise ValueError(f"Invalid or inconsistent timing record {row}")
                samples[k] = size * copies * 1000 / wall, wall / (lines * copies * 1000), size * copies * 1000 / cpu
    if len(samples) != len(ENGINES) * len(tasks) * len(forks) * len(rounds):
        raise ValueError("Incomplete timing data")
    table = []
    for task in tasks:
        size, lines = inputs[task[0]]
        row = dict(dataset=task[0], profile=task[1], bytes=size, lines=lines)
        medians = {}
        for engine in ENGINES:
            def by_fork(index):
                return [median(samples[engine, task, f, r][index] for r in rounds) for f in forks]
            speed = medians[engine] = by_fork(0)
            row[engine + "_tokens"] = output[engine, task][0]
            for suffix, value in (("MBps", median(speed)), ("min_MBps", min(speed)), ("max_MBps", max(speed)),
                                  ("us_per_line", median(by_fork(1))), ("cpu_MBps", median(by_fork(2)))):
                row[engine + "_" + suffix] = f"{value:.6f}"
        h, k = (medians[e] for e in ENGINES)
        row["ratio"] = f"{median(h) / median(k):.6f}"
        row["hayate_wins"] = sum(a > b for a, b in zip(h, k))
        table.append(row)
    write(directory / "speed.tsv", table)
    return table


def cases(directory, meta):
    path = HERE / "cases.tsv"
    if sha256(path.read_bytes()).hexdigest() != meta["sha256"]["cases.tsv"]:
        raise ValueError("Test cases differ from those used for this run")
    gold = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        key, profile, _, expected = line.split("\t")
        if key in gold:
            raise ValueError(f"Repeated case {key}")
        terms = json.loads(expected)
        # Completion fixtures expect a surface and one spelling stacked at each position.
        gold[key] = (profile, [sorted(terms[i:i+2]) for i in range(0, len(terms), 2)]
                     if profile == "completion" else terms)
    matches = defaultdict(lambda: defaultdict(int))
    for engine in ENGINES:
        seen = set()
        for row in read(directory / ("cases-" + engine + ".tsv")):
            key = row["id"]
            if key in seen:
                raise ValueError(f"Repeated prediction {key}")
            seen.add(key)
            profile, expected = gold[key]
            out = json.loads(row["output"])
            if profile == "completion":
                terms = [sorted(t[2] for t in group) for _, group in groupby(out, key=lambda t: t[3])]
            else:
                terms = [t[2] for t in out]
            matches[profile][engine] += int(terms == expected)
        if seen != gold.keys():
            raise ValueError(f"Incomplete predictions for {engine}")
    rows = [dict(profile=p, total=sum(name == p for name, _ in gold.values()), **v) for p, v in matches.items()]
    write(directory / "cases.tsv", rows)
    return rows


def tables(directory, times, checks):
    lines = ["# 計測結果", "", "[条件・解釈・再現手順](../README.md)", "",
             "## 解析速度", "",
             "単位は入力 MB/s。各 JVM の5回の中央値を取り、さらに4 JVM の中央値を使った。"
             "勝数は同番号の JVM 同士で Hayate が速かった回数。出力数は入力全体を1回処理したときのトークン数。", "",
             "| 入力 | 設定 | Hayate | Kuromoji | 倍率 | 勝数 | 出力数 H / K |",
             "|---|---|---:|---:|---:|---:|---:|"]
    for r in times:
        lines.append(f"| {NAMES[r['dataset']]} | {NAMES[r['profile']]} | {float(r['hayate_MBps']):.2f} | "
                     f"{float(r['kuromoji_MBps']):.2f} | {float(r['ratio']):.2f} | {r['hayate_wins']}/4 | "
                     f"{r['hayate_tokens']:,} / {r['kuromoji_tokens']:,} |")
    lines.extend(["", "[各 JVM の中央値の範囲、1入力あたりの平均時間、CPU 時間での集計](speed.tsv)", "",
                  "## JQaRA の候補順位", "", "全1,667問の平均。差は Hayate − Kuromoji。区間は質問単位の対応ありブートストラップ95%区間。", "",
                  "| 設定 | 指標 | Hayate | Kuromoji | 差 | 差の95%区間 | H勝 / 同 / K勝 |",
                  "|---|---|---:|---:|---:|---:|---:|"])
    for r in read(directory / "ranking.tsv"):
        lines.append(f"| {NAMES[r['profile']]} | {r['metric']} | {float(r['hayate']):.4f} | "
                     f"{float(r['kuromoji']):.4f} | {float(r['delta']):+.4f} | "
                     f"[{float(r['delta_ci_low']):+.4f}, {float(r['delta_ci_high']):+.4f}] | "
                     f"{r['wins']} / {r['ties']} / {r['losses']} |")
    lines.extend(["", "### 分割のみを基準にした nDCG@10 の変化", "",
                  "| エンジン | 設定 | 差 | 差の95%区間 |", "|---|---|---:|---:|"])
    for r in read(directory / "filter-effect.tsv"):
        lines.append(f"| {r['engine']} | {NAMES[r['profile']]} | {float(r['delta']):+.4f} | "
                     f"[{float(r['delta_ci_low']):+.4f}, {float(r['delta_ci_high']):+.4f}] |")
    lines.extend(["", "## 形態素と内容語の区間一致", "",
                  "標準・共通検索の正解は品詞から選んだ内容語の原形。各セルは適合率 / 再現率 / F1（%）。", "",
                  "| 入力 | 正解 | 正解語数 | Hayate | Kuromoji |", "|---|---|---:|---:|---:|"])
    morph = {(r["dataset"], r["profile"], r["engine"]): r for r in read(directory / "morphology.tsv")}
    for d in ("kwdlc", "gsd"):
        for p in ("raw", "base", "reading", "standard", "search"):
            if p == "reading" and d == "gsd":
                continue
            h, k = (morph[d, p, e] for e in ENGINES)
            if h["gold"] != k["gold"]:
                raise ValueError("Inconsistent labels")
            cells = [" / ".join(f"{100 * float(r[m]):.2f}" for m in ("precision", "recall", "f1")) for r in (h, k)]
            lines.append(f"| {NAMES[d]} | {NAMES[p]} | {int(h['gold']):,} | {cells[0]} | {cells[1]} |")
    lines.extend(["", "### 両方とも区間が正しい語に限定した正解率", "",
                  "「変化あり」は表層と正解の原形が異なる語。表記の正規化も含む。", "",
                  "| 入力 | 対象 | 正解区間 | Hayate | Kuromoji |", "|---|---|---:|---:|---:|"])
    for r in read(directory / "shared.tsv"):
        n = int(r["gold_spans"])
        label = NAMES[r["profile"]] + ("・変化あり" if r["subset"] == "changed" else "・全体")
        lines.append(f"| {NAMES[r['dataset']]} | {label} | {n:,} | {int(r['hayate_correct']) / n:.2%} | "
                     f"{int(r['kuromoji_correct']) / n:.2%} |")
    lines.extend(["", "## 両システムの出力が完全に一致した文の割合", "",
                  "正解データを使わずに比較。位置には開始・終了オフセット、絶対位置、位置長を含む。", "",
                  "| 入力 | 設定 | 文数 | 語列 | 語列と位置 |", "|---|---|---:|---:|---:|"])
    for r in read(directory / "agreement.tsv"):
        n = int(r["sentences"])
        label = "原形" if r["profile"] == "base" else NAMES[r["profile"]]
        lines.append(f"| {NAMES[r['dataset']]} | {label} | {n:,} | {int(r['same_terms']) / n:.2%} | "
                     f"{int(r['same_graph']) / n:.2%} |")
    lines.extend(["", "## 固定例に対する出力一致数", "",
                  "[期待値](../cases.tsv) ・ [Hayate の出力](cases-hayate.tsv) ・ [Kuromoji の出力](cases-kuromoji.tsv)", "",
                  "| 機能 | 例数 | Hayate | Kuromoji |", "|---|---:|---:|---:|"])
    for r in checks:
        lines.append(f"| {r['profile']} | {r['total']} | {r['hayate']} | {r['kuromoji']} |")
    lines.append("| 合計 | " + " | ".join(str(sum(row[key] for row in checks)) for key in ("total", *ENGINES)) + " |")
    (directory / "REPORT.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    directory = parser.parse_args().directory
    meta = json.loads((directory / "environment.json").read_text(encoding="utf-8"))
    times = speed(directory, meta)
    checks = cases(directory, meta)
    scores = ranking.load(directory)
    ranking.write_reports(directory, scores, ranking.bootstrap(scores))
    tables(directory, times, checks)


if __name__ == "__main__":
    main()
