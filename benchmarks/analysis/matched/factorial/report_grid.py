"""Verify every paired trial and regenerate all tables using only the standard library."""
import csv
from itertools import product
import json
from math import isclose, isfinite
from pathlib import Path
import platform
import random
from statistics import mean, median
import sys

import inputs

HERE = Path(__file__).resolve().parent
NAMES = {"kwdlc": "KWDLC", "gsd": "UD Japanese GSD", "kyoto": "京都大学テキストコーパス"}
ENGINES = ("h", "k")
SCORES = ("raw", "raw_oov", "search", "search_oov")
METRICS = (*SCORES, "ndcg", "MB_s", "cpu_MB_s", "bytes_allocated_per_input_byte", "model_MiB")


def check(ok, reason):
    if not ok:
        raise ValueError(reason)


def dump(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n")


def read(path):
    return json.loads(path.read_text())


def validate(row, meta):
    c, n, p, seed = [row[key] for key in ("corpus", "size", "pct", "seed")]
    subset = meta["datasets"][c]["subsets"][f"p{p}-s{seed}"]
    check(row["train"] == subset["sha256"], "Different training data")
    check(row["lexicon"] == meta["dictionaries"][str(n)], "Different dictionary")
    seq = (inputs.SEEDS.index(seed) + inputs.RATES.index(p) + inputs.SIZES.index(n) + (c == "gsd")) % 2
    check(row["order"] == ("hk", "kh")[seq], "Wrong order")
    for profile in SCORES:
        check(row["h"][profile]["gold"] == row["k"][profile]["gold"], "Different gold")
    for e in ENGINES:
        d = row[e]
        tuned = meta["datasets"][c]["tune"][e]
        opts = tuned["candidates"]
        check(len(opts) == 2 and tuned["selected"] == max(opts, key=lambda opt: opt["f1"])["value"]
              == d["param"], "Parameters changed")
        for group in (*opts, *(d[key] for key in SCORES)):
            g, count, tp = [group[k] for k in ("gold", "pred", "hit")]
            check(0 <= tp <= min(g, count) and g > 0 and isclose(group["f1"], 2*tp/(g+count)),
                  "Inconsistent F1")
        for profile in ("raw", "search"):
            known, unknown = d[profile], d[profile+"_oov"]
            check(all(unknown[j] <= known[j] for j in ("gold", "pred", "hit")), "Invalid OOV counts")
        for k in ("ns", "cpu_ns", "alloc"):
            check(len(d[k]) == 3 and min(d[k]) > 0, "Incomplete performance sample")
        check(d["model_bytes"] > 0 and len(d["sha256"]) == 64 and d["tokens"] > 0, "Missing model")
        check(len(d["ndcg"]) == meta["queries"] and all(0 <= x <= 1 and isfinite(x) for x in d["ndcg"])
              and d["docs"] == meta["documents"], "Invalid JQaRA scores")


def summary(row, size):
    return [*(row[key]["f1"] for key in SCORES), mean(row["ndcg"]),
            size * 1000 / median(row["ns"]), size * 1000 / median(row["cpu_ns"]),
            median(row["alloc"]) / size, row["model_bytes"] / 2**20]


def tsv(path, header, rows):
    with path.open("w", newline="") as out:
        writer = csv.writer(out, delimiter="\t", lineterminator="\n")
        writer.writerow(header)
        writer.writerows(rows)


def ranking(pairs, dest):
    # First average over the five seeds of one setting. The 32 queries, not
    # the 160 (query, seed) pairs, are the sampling units.
    n = len(next(iter(pairs.values()))[0])
    rng = random.Random(20261230)
    # Fixed draws for all settings, for a percentile interval per setting.
    draws = [rng.choices(range(n), k=n) for _ in range(2000)]
    rows = []
    for (c, d, p), values in sorted(pairs.items()):
        diff = [mean(samples) for samples in zip(*values, strict=True)]
        means = sorted(sum(diff[i] for i in ids)/n for ids in draws)
        rows.append([c,d,p,n,mean(diff),means[49],means[1949],sum(x>0 for x in diff),
                     sum(x==0 for x in diff),sum(x<0 for x in diff)])
    tsv(dest/"ranking.tsv", ["corpus","surfaces","train_pct","queries","mean_delta","lo","hi",
                             "positive","zero","negative"], rows)


def isolated(dest, meta):
    """Cross-check rebuilt models, throughput inputs and the complete stream digest."""
    data = read(dest/"isolated.json")
    pairs = {(r["corpus"], r["size"]): r for r in
             map(json.loads, (dest/"pairs.jsonl").read_text().splitlines()) if r["pct"] == 100 and r["seed"] == 317}
    sizes = (10000, 100000, 700000)
    names = list(meta["datasets"])
    check(data["vm"] == [*meta["vm"], "-Xbatch"], "Isolation flags changed")
    rows = {}
    for row in data["rows"]:
        key = c, d, e, f = tuple(row[k] for k in ("corpus","size","engine","fork"))
        check(key not in rows and row["pct"] == 100 and row["seed"] == 317, "Invalid isolated run")
        ref = pairs[c,d][e]
        check(all(row[k] == ref[k] for k in ("sha256","tokens","hash")), "Model or token stream mismatch")
        check(row["bytes"] == meta["datasets"][c]["split"]["splits"]["test"]["utf8_bytes"]
              and row["copies"] == (524287 + row["bytes"]) // row["bytes"], "Wrong throughput input")
        for k in ("ns","cpu_ns"):
            check(len(row[k]) == 5 and min(row[k]) > 0, "Missing isolated timings")
        check(row["peak_kib"] > 0, "Missing process peak")
        rows[key] = row
    check(len({r["cpu"] for r in rows.values()}) == 1, "Not on a common CPU")
    check(set(rows) == set(product(names, sizes, ENGINES, range(2))), "Incomplete isolation measurements")
    out = ["## 別 JVM での再測定", "",
           "train 100%、seed 317。左は Hayate、右は Kuromoji。各 JVM で5回の中央値を取り、"
           "起動順を入れ替えた2回の値を平均した。ピーク RSS は JVM 全体を含む。"
           "いずれも検索フィルターを通した解析だけを計測。"
           "[全試行](isolated.json)", "",
           "| コーパス | 見出し数 | 実時間 MB/s | CPU MB/s | ピーク RSS MiB |",
           "|---|---:|---:|---:|---:|"]
    for c, d in product(names, sizes):
        metrics = []
        for e in ENGINES:
            forks = [rows[c,d,e,j] for j in range(2)]
            metrics.append([*(mean(r["bytes"]*r["copies"]*1000/median(r[k]) for r in forks)
                              for k in ("ns","cpu_ns")), mean(r["peak_kib"]/1024 for r in forks)])
        cols = [f"{h:.2f} / {k:.2f}" for h,k in zip(*metrics)]
        out.append(f"| {NAMES[c]} | {d:,} | " + " | ".join(cols) + " |")
    return out + [""]


def full_search(dest, meta):
    """Paired percentile intervals with one independent resampling unit per query."""
    refs = {r["corpus"]: r for r in map(json.loads, (dest/"pairs.jsonl").read_text().splitlines())
            if r["size"] == 700000 and r["pct"] == 100 and r["seed"] == 317}
    data = read(dest/"full-search.json")
    check(set(data) == set(meta["datasets"]), "Missing corpus in full search")
    out = ["## 全1,667問での補足測定", "",
           "train 100%、70万見出し、seed 317。144,372文書で索引を作り、各問の100候補を再順位付けした。"
           "差は Hayate − Kuromoji。95%区間は質問を対応付きで2,000回復元抽出したもの。"
           "[質問別 nDCG@10](full-search.json)", "",
           "| コーパス | Hayate | Kuromoji | 差 | 95%区間 | 高い / 同じ / 低い（問） |",
           "|---|---:|---:|---:|---:|---:|"]
    for c in meta["datasets"]:
        for e in ENGINES:
            row = data[c][e]
            check(all(row[k] == refs[c][e][k] for k in ("sha256", "hash")), "Model mismatch in full search")
            check(row["docs"] == 144372 and len(row["ndcg"]) == 1667 and
                  all(0 <= x <= 1 for x in row["ndcg"]), "Invalid full search scores")
        h, k = [data[c][e]["ndcg"] for e in ENGINES]
        delta = [a-b for a,b in zip(h,k,strict=True)]
        rng = random.Random(20261230)
        boot = sorted(sum(rng.choices(delta, k=len(delta)))/len(delta) for _ in range(2000))
        counts = [sum(x>0 for x in delta), delta.count(0), sum(x<0 for x in delta)]
        out.append(f"| {NAMES[c]} | {mean(h):.5f} | {mean(k):.5f} | {mean(delta):+.5f} | "
                   f"[{boot[49]:+.5f}, {boot[1949]:+.5f}] | " + " / ".join(map(str,counts)) + " |")
    return out + [""]


def render(dest):
    meta = read(dest / "experiment.json")
    data, trials, pairs, gold = {}, [], {}, {}
    for line in (dest / "pairs.jsonl").read_text().splitlines():
        row = json.loads(line)
        validate(row, meta)
        key = c, n, p, s = tuple(row[k] for k in ("corpus", "size", "pct", "seed"))
        check(key not in data, "Duplicate trial")
        totals = {k:row["h"][k]["gold"] for k in SCORES}
        check(gold.setdefault((c,n), totals) == totals, "Gold changed between seeds or percentages")
        size = meta["datasets"][c]["split"]["splits"]["test"]["utf8_bytes"]
        pairs.setdefault((c,n,p), []).append([a-b for a,b in zip(row["h"]["ndcg"], row["k"]["ndcg"], strict=True)])
        data[key] = [summary(row[e], size) for e in ENGINES]
        for values, e in zip(data[key], ENGINES):
            trials.append((*key, e, row["cpu"], row["order"], *values))
    names = list(meta["datasets"])
    check(set(data) == set(product(names, inputs.SIZES, inputs.RATES, inputs.SEEDS)), "Incomplete grid")
    ranking(pairs, dest)
    tsv(dest/"trials.tsv", ["corpus", "surfaces", "train_pct", "seed", "engine", "cpu", "order", *METRICS], trials)
    details = []
    out = ["# 共通辞書と訓練量を変えた比較", "",
           "[実験条件](../README.md) ・ [シード別](trials.tsv) ・ [集計](summary.tsv) ・ [検索順位の差](ranking.tsv) ・ [生データ](pairs.jsonl)", "",
           f"{len(data)} 組の実測。各組の左は Hayate、右は Kuromoji。各条件5シードを使用した。"
           "F1 はシード別の値の平均（%）、速度は各シードで3回測った中央値のさらに中央値。"
           f"nDCG@10 は JQaRA の固定 {meta['queries']} 問、{meta['documents']:,} 文書での平均。", "",
           "search は検索フィルター後の内容語の区間・正規化原形、raw は分割。"
           "辞書外 F1 は正解と予測の双方から原文の表層が基礎辞書にあるものを除いて求めた。", ""]
    out.extend(["## どの条件で差が出たか", "",
                "各欄は5シード平均で Hayate が高い / 同じ / 低い条件数。"
                "コーパスごとに6辞書 × 6訓練量。勝敗の数は差の大きさや統計的な有意性を表さない。", "",
                "| コーパス | raw F1 | 辞書外 raw F1 | search F1 | 辞書外 search F1 | nDCG@10 |",
                "|---|---:|---:|---:|---:|---:|"])
    for c in names:
        columns = []
        for index in range(5):
            values = [mean(data[c,n,p,s][0][index] - data[c,n,p,s][1][index] for s in inputs.SEEDS)
                      for n,p in product(inputs.SIZES, inputs.RATES)]
            counts = (sum(x>0 for x in values), values.count(0), sum(x<0 for x in values))
            columns.append(" / ".join(map(str, counts)))
        out.append(f"| {NAMES[c]} | " + " | ".join(columns) + " |")
    out.append("")
    if meta.get("full_search"):
        out.extend(full_search(dest, meta))
    if meta.get("isolated"):
        out.extend(isolated(dest, meta))
    for c in names:
        out.extend([f"## {NAMES[c]}", "", "### test の辞書外の正解数", "",
                    "辞書外の正解数 / 全正解数。括弧内は辞書外の割合。", "",
                    "| 見出し数 | raw | search |", "|---:|---:|---:|"])
        for n in inputs.SIZES:
            ref = gold[c,n]
            cols = []
            for profile in ("raw","search"):
                oov, total = ref[profile+"_oov"], ref[profile]
                cols.append(f"{oov:,} / {total:,} ({oov/total:.1%})")
            out.append(f"| {n:,} | " + " | ".join(cols) + " |")
        out.append("")
        for p in reversed(inputs.RATES):
            out.extend([f"### train {p}%", "",
                        "| 見出し数 | raw F1 | 辞書外 raw F1 | search F1 | 辞書外 search F1 | nDCG@10 | 実時間 MB/s | CPU MB/s |",
                        "|---:|---:|---:|---:|---:|---:|---:|---:|"])
            for n in inputs.SIZES:
                samples = [data[c,n,p,s] for s in inputs.SEEDS]
                cols = []
                for i, name in enumerate(METRICS):
                    agg = median if name in ("MB_s", "cpu_MB_s") else mean
                    h, k = [[pair[j][i] for pair in samples] for j in (0,1)]
                    a, b = agg(h), agg(k)
                    diffs = [x-y for x,y in zip(h,k)]
                    details.append([c,n,p,name,a,b,a-b,min(diffs),max(diffs),sum(delta>0 for delta in diffs)])
                    factor, places = (100,2) if i < 4 else (1,4 if i == 4 else 2)
                    cols.append(f"{a*factor:.{places}f} / {b*factor:.{places}f}")
                out.append(f"| {n:,} | " + " | ".join(cols[:7]) + " |")
            out.append("")
        out.extend(["### train 100% のメモリ関連指標", "",
                    "モデルの合計 MiB と、入力1バイトあたりの解析スレッドのヒープ割当バイト数。"
                    "どちらもプロセスの常駐メモリ量とは異なる。", "",
                    "| 見出し数 | モデル MiB | 割当 B/B |", "|---:|---:|---:|"])
        for n in inputs.SIZES:
            groups = [[data[c,n,100,s][j] for s in inputs.SEEDS] for j in (0,1)]
            cols = [" / ".join(f"{mean(v[i] for v in g):.2f}" for g in groups) for i in (-1,-2)]
            out.append(f"| {n:,} | " + " | ".join(cols) + " |")
        out.append("")
    tsv(dest/"summary.tsv", ["corpus","surfaces","train_pct","metric","hayate","kuromoji","difference",
                            "min_paired_delta","max_paired_delta","hayate_higher_count"], details)
    (dest / "REPORT.md").write_text("\n".join(out).rstrip() + "\n")


def export(root, names, queries):
    import trial
    import numpy
    import pyarrow
    import subprocess
    from build import BASE, JAR, REPO
    from benchmark import TRAINER
    import run as common
    dest = root / "results"
    dest.mkdir(exist_ok=True)
    data = {}
    for c in names:
        data[c] = {k: read(root/c/(k+".json")) for k in ("split", "subsets", "tune")}
    rows = [read(root/c/f"p{p}-s{s}"/f"result-{n}.json")
            for c,n,p,s in product(names, inputs.SIZES, inputs.RATES, inputs.SEEDS)]
    cpu = next(x.split(":",1)[1].strip() for x in Path("/proc/cpuinfo").read_text().splitlines()
               if x.startswith("model name"))
    meta = dict(datasets=data, dictionaries=read(root/"dictionaries.json"), juman_sha256=inputs.JHASH,
                queries=queries, documents=rows[0]["h"]["docs"], retrieval=read(BASE/"results/retrieval.json")["files"],
                lucene_ja=inputs.digest(root/JAR), threads=1, vm=trial.flags(queries), cpu=cpu,
                host=platform.system()+" "+platform.release()+" "+platform.machine(), python=platform.python_version())
    meta.update(trainer=TRAINER, numpy=numpy.__version__, pyarrow=pyarrow.__version__,
                cc=subprocess.check_output(["cc", "--version"], text=True).splitlines()[0],
                distribution=common.SERVER, lucene="10.5.2", plugin_sha512=common.KURO_SHA,
                full_search=(dest/"full-search.json").is_file(), isolated=(dest/"isolated.json").is_file())
    meta["analyzer_sources"] = {
        str(p.relative_to(REPO)): inputs.digest(p) for p in sorted((REPO/"src/main/java").rglob("*.java"))
    }
    meta["lexicon_note"] = "The split.lexicon statistics describe the unused train-only baseline."
    if (root/"runtime.json").exists():
        meta["runtime"] = read(root/"runtime.json")
    dump(dest/"experiment.json", meta)
    with (dest/"pairs.jsonl").open("w") as f:
        for row in rows:
            f.write(json.dumps(row, separators=(",",":"), sort_keys=True)+"\n")
    render(dest)
    print(dest/"REPORT.md")


if __name__ == "__main__":
    render(Path(sys.argv[1]) if len(sys.argv) > 1 else HERE / "results")
