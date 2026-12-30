"""Fit paired cells, tune on development only and run the Lucene scoring worker."""
from functools import lru_cache
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import time

from build import HERE, cp, PACKAGE
import inputs
import ktrain
import trainh
import fasttags
sys.path.insert(0, str(HERE.parent.parent))
import accuracy

QUERIES = 32
ALPHAS = (0.1, 1.0)
VM = ["-Xms128m", "-Xmx384m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1"]
PROFILES = ("raw", "search")
ENGINES = ("h", "k")


@lru_cache(maxsize=4)
def reference(base, part):
    rows = []
    with (base / f"{part}.gold").open() as gold, (base / f"{part}.txt").open() as source:
        for line, text in zip(gold, source, strict=True):
            original, expected, _ = accuracy.reference(line, text.rstrip("\n"),
                                                       ("raw", "base", "standard", "search"))
            rows.append((original, expected["raw"], expected["search"]))
    return rows


@lru_cache(maxsize=1)
def vocabulary(path):
    with path.open("rb") as f:
        return {line.split(b",", 1)[0].decode() for line in f}


def grade(root, size, dataset, part, model):
    ref = reference(root / dataset, part)
    vocab = vocabulary(root / f"dict-{size}.csv")
    if len(vocab) != size:
        raise ValueError("incorrect dictionary size")
    out = {}
    for idx, profile in enumerate(("raw",) if part == "dev" else PROFILES):
        total = [0] * 6
        with (model / (profile + ".jsonl")).open() as pred:
            for line, row in zip(pred, ref, strict=True):
                original, gold = row[0], row[1+idx]
                _, got = accuracy.predictions(line, profile, original, None)
                hits = got & gold
                def novel(keys):
                    return sum(original[2*x[0]:2*x[1]].decode("utf-16-le") not in vocab for x in keys)
                for i, group in enumerate((gold, got, hits)):
                    total[i] += len(group)
                    total[i+3] += novel(group)
        for key, (g, n, t) in ((profile, total[:3]), (profile + "_oov", total[3:])):
            out[key] = dict(gold=g, pred=n, hit=t, f1=2*t/(g+n) if g+n else None)
    return out


def record(path, data):
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, sort_keys=True) + "\n")
    tmp.replace(path)


def flags(queries):
    return ["-Xmx2g" if x == "-Xmx384m" and queries > 128 else x for x in VM]


def signature(model, engine):
    files = sorted(model.rglob("*.bin" if engine == "h" else "*.dat"))
    if len(files) != (2 if engine == "h" else 8):
        raise ValueError("Incomplete model")
    return {"model_bytes": sum(p.stat().st_size for p in files),
            "sha256": sha256("".join(inputs.digest(p) for p in files).encode()).hexdigest()}


class Worker:
    def __init__(self, root, es, src, cpu, queries=QUERIES):
        self.root, self.src, self.cpu = root, src, cpu
        self.process = subprocess.Popen(["taskset", "-c", str(cpu), es / "jdk/bin/java", *flags(queries),
                                         "-cp", cp(root, es), PACKAGE + ".Sweep", root / "input", str(queries)],
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)

    def close(self):
        self.process.stdin.close()
        if self.process.wait():
            raise RuntimeError("JVM exited abnormally")

    def run(self, engine, model, size, corpus, part):
        path = self.root / corpus / (part + ".txt")
        print(engine, model, path, part, sep="\t", file=self.process.stdin, flush=True)
        for line in self.process.stdout:
            if line.strip() == "ok":
                break
            print("JVM", line.strip(), file=sys.stderr)
        else:
            raise RuntimeError(f"Worker failed: {engine} {model}, code {self.process.wait()}")
        scores = grade(self.root, size, corpus, part, model)
        if part == "test":
            scores.update(json.loads((model / "measured.json").read_text()))
            scores.update(signature(model, engine))
        return scores

    def tune(self, corpus):
        size, seed = 10000, 317
        base = self.root / corpus
        train = base / "p100-s317/train.jsonl"
        table = {}
        with tempfile.TemporaryDirectory(dir=base) as tmp:
            for engine, candidates in [("h", trainh.COSTS), ("k", ALPHAS)]:
                models = []
                for value in candidates:
                    d = Path(tmp) / engine
                    if engine == "h":
                        trainh.boundary(self.root, size, train, d, value, seed)
                        # The raw tokenizer still needs the tag table.
                        if not (d / "tags.bin").exists():
                            trainh.tags(self.root, self.src, size, train, d)
                    else:
                        ktrain.fit(self.root, size, train, d, value)
                    result = self.run(engine, d, size, corpus, "dev")
                    models.append(dict(value=value, **result["raw"]))
                table[engine] = {"candidates": models, "selected": max(models, key=lambda m: m["f1"])["value"]}
        record(base / "tune.json", table)
        print("dev", corpus, table, flush=True)

    def cell(self, corpus, size, rate, seed, *, save=True):
        base = self.root / corpus
        tune = json.loads((base / "tune.json").read_text())
        folder = base / f"p{rate}-s{seed}"
        train = folder / "train.jsonl"
        src_hash = inputs.digest(train)
        if src_hash != json.loads((base / "subsets.json").read_text())[folder.name]["sha256"]:
            raise ValueError("Training subset changed")
        seq = (inputs.SEEDS.index(seed) + inputs.RATES.index(rate) + inputs.SIZES.index(size)
               + int(corpus == "gsd")) % 2
        order = "hk" if seq == 0 else "kh"
        result = dict(corpus=corpus, size=size, pct=rate, seed=seed, cpu=self.cpu, order=order,
                      train=src_hash, lexicon=json.loads((self.root / "dictionaries.json").read_text())[str(size)])
        with tempfile.TemporaryDirectory(dir=folder) as tmp:
            for engine in order:
                value = tune[engine]["selected"]
                dest = Path(tmp) / engine
                if engine == "h":
                    trainh.boundary(self.root, size, train, dest, value, seed)
                    compiler = fasttags if size >= 100000 else trainh
                    compiler.tags(self.root, self.src, size, train, dest)
                else:
                    stats = ktrain.fit(self.root, size, train, dest, value)
                    if stats["train_sha256"] != src_hash or stats["surfaces"] != size:
                        raise ValueError("Model training mismatch")
                result[engine] = self.run(engine, dest, size, corpus, "test")
                result[engine]["param"] = value
        if save:
            record(folder / f"result-{size}.json", result)
        print(time.strftime("%T"), corpus, size, rate, seed, *(round(result[e]["search"]["f1"], 4)
                                                            for e in ENGINES), flush=True)
        return result


def all_questions(root, es, src, cpu, names):
    """Keep the full-pool check separate from every small-pool cell and timer."""
    import os
    os.sched_setaffinity(0, {cpu})
    worker = Worker(root, es, src, cpu, 1667)
    output = {}
    try:
        for name in names:
            original = json.loads((root/name/"p100-s317/result-700000.json").read_text())
            extra = worker.cell(name, 700000, 100, 317, save=False)
            data = {}
            for e in ENGINES:
                if any(original[e][key] != extra[e][key] for key in ("sha256", "hash", "raw", "search")):
                    raise ValueError("Full-pool check used a different model or output")
                data[e] = {k: extra[e][k] for k in ("sha256", "hash", "docs", "ndcg")}
            output[name] = data
    finally:
        worker.close()
    (root/"results").mkdir(exist_ok=True)
    record(root/"results/full-search.json", output)


if __name__ == "__main__":
    root, es, src = map(Path, sys.argv[1:4])
    worker = Worker(root, es, src, int(sys.argv[4]))
    for c in sys.argv[5:]:
        worker.tune(c)
    worker.close()
