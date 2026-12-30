#!/usr/bin/env python3
"""Prepare, measure and audit paired experiments. See README.md for the frozen protocol."""
import argparse
from concurrent.futures import ProcessPoolExecutor
import itertools
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

from build import HERE, BASE, REPO, build
import inputs
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(BASE))
import run as common
import kyoto
from benchmark import TRAINER, TRAINER_SHA, TRAINER_URL, ARCHIVE
from inputs import RATES, SEEDS, SIZES, digest
from trial import Worker, QUERIES, record, all_questions
import fasttags
import ktrain
import trainh


def hayate(root, cache, src):
    if src:
        return src.resolve()
    src = root / ("hayate-" + TRAINER)
    archive = common.fetch(cache, ARCHIVE, TRAINER_URL, TRAINER_SHA)
    common.run("tar", "-xzf", archive, "-C", root, src.name + "/precision", src.name + "/tags/train.py",
               src.name + "/src/pages.h", src.name + "/vendor/ipadic")
    return src


def prepare(root, cache, source, extra, retrieval):
    common.run(sys.executable, "-B", HERE.parent / "prepare.py", cache, root)
    corpora = ["kwdlc", "gsd"]
    if extra:
        kyoto.prepare_kyoto(extra, root)
        corpora.append("kyoto")
    for name in corpora:
        inputs.subset(root, name)
    archive = common.fetch(cache, "mecab-jumandic-7.0-20130310.tar.gz", inputs.JUMAN, inputs.JHASH)
    shutil.copyfile(archive, root / "juman.tar.gz")
    inputs.dictionary(root, source)
    if retrieval:
        common.run(sys.executable, "-B", BASE / "retrieval.py", cache, root / "input")


def verify(root, corpora):
    hashes = json.loads((root / "dictionaries.json").read_text())
    for size in SIZES:
        if hashes[str(size)] != digest(root / f"dict-{size}.csv"):
            raise ValueError("Dictionary changed")
    for name in corpora:
        split = json.loads((root / name / "split.json").read_text())["splits"]
        for f in ("train.jsonl", "dev.txt", "dev.gold", "test.txt", "test.gold"):
            if digest(root / name / f) != split[f.split(".")[0]]["sha256"][f]:
                raise ValueError(f"Changed {name}/{f}")
    for f, spec in json.loads((BASE / "results/retrieval.json").read_text())["files"].items():
        if digest(root / "input" / f) != spec["sha256"]:
            raise ValueError("Different retrieval data")


def compile_runner(root, cache, es):
    if not es:
        es = root / common.SERVER
        tar = common.fetch(cache, common.ES_ARCHIVE, f"{common.ELASTIC}/elasticsearch/{common.ES_ARCHIVE}", common.ES_SHA)
        common.run("tar", "-xzf", tar, "-C", root, common.SERVER + "/jdk", common.SERVER + "/lib")
    if not (es / "lib" / (common.SERVER + ".jar")).exists():
        raise ValueError("Use the Elasticsearch 9.6.0 distribution")
    name = common.KURO
    official = common.fetch(cache, name, f"{common.ELASTIC}/elasticsearch-plugins/analysis-kuromoji/{name}", common.KURO_SHA)
    build(root, es, official)
    runtime = dict(es_sha256=digest(es / "lib" / (common.SERVER + ".jar")),
                   lucene_sha256=digest(es / "lib/lucene-core-10.5.2.jar"),
                   jdk=subprocess.check_output([es / "jdk/bin/java", "-version"],
                                               stderr=subprocess.STDOUT, text=True).splitlines())
    record(root/"runtime.json", runtime)
    return es, official


def compile_trainers(root, src, es, official):
    trainh.setup(root, src, SIZES)
    fasttags.setup(root, src, SIZES[3:])
    for size in SIZES:
        ktrain.setup(root, size, es, official)


def worker(args):
    root, es, src, cpu, jobs, resume, queries = args
    os.sched_setaffinity(0, {cpu})
    w = Worker(root, es, src, cpu, queries)
    try:
        for c, d, p, seed in jobs:
            fn = root / c / f"p{p}-s{seed}" / f"result-{d}.json"
            if resume and fn.exists():
                continue
            w.cell(c, d, p, seed)
    finally:
        w.close()


def run_block(root, es, src, cpus, names, sizes, resume, queries):
    bases = list(itertools.product(SEEDS, RATES, names))
    with ProcessPoolExecutor(len(cpus)) as executor:
        jobs = []
        for i, cpu in enumerate(cpus):
            cells = [(c, d, p, seed) for seed, p, c in bases[i::len(cpus)] for d in sizes]
            jobs.append(executor.submit(worker, (root, es, src, cpu, cells, resume, queries)))
        for job in jobs:
            job.result()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage", choices=["prepare", "all", "measure", "isolate", "full-search", "report"])
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--cache", type=Path, default=REPO / "build/bench-cache")
    parser.add_argument("--hayate", type=Path, help="local clean Hayate 0.5.0 tree")
    parser.add_argument("--kyoto", type=Path, help="converted KyotoCorpus root")
    parser.add_argument("--es-home", type=Path)
    parser.add_argument("--cpus", help="comma separated CPU IDs, default one")
    parser.add_argument("--retrieval", action="store_true", help="include JQaRA in prepare (always used by all)")
    parser.add_argument("--queries", type=int, default=QUERIES, choices=range(1, 1668), metavar="N")
    parser.add_argument("--resume", action="store_true", help="keep finished cells of the same experiment")
    args = parser.parse_args()
    root, cache = args.work.resolve(), args.cache.resolve()
    names = ["kwdlc", "gsd"] + (["kyoto"] if args.kyoto else [])
    previous = root / "protocol.json"
    if args.stage in ("report", "isolate", "full-search") and previous.exists():
        saved = json.loads(previous.read_text())
        names, args.queries = saved["corpora"], saved["queries"]
    if args.stage == "report":
        import report_grid
        return report_grid.export(root, names, args.queries)
    for p in (root, cache):
        p.mkdir(exist_ok=True, parents=True)
    if args.stage in ("all", "measure", "prepare") and not args.resume and any(root.glob("*/p*-s*/result-*.json")):
        raise ValueError("Use a new work directory or --resume")
    src = hayate(root, cache, args.hayate)
    if args.stage in ("prepare", "all"):
        prepare(root, cache, src, args.kyoto, args.retrieval or args.stage == "all")
        if args.stage == "prepare":
            return
    if not (root/"input/qrels.tsv").exists():
        common.run(sys.executable, "-B", BASE / "retrieval.py", cache, root / "input")
    verify(root, names)
    allowed = os.sched_getaffinity(0)
    cpus = list(map(int, args.cpus.split(","))) if args.cpus else [min(allowed)]
    if len(cpus) != len(set(cpus)) or not set(cpus) <= allowed:
        parser.error("Select distinct available CPUs")
    es, official = compile_runner(root, cache, args.es_home.resolve() if args.es_home else None)
    import isolate
    import report_grid
    if args.stage == "full-search":
        all_questions(root, es, src, cpus[0], names)
        return report_grid.export(root, names, args.queries)
    if args.stage == "isolate":
        isolate.run(root, src, es, cpus[0], names)
        return report_grid.export(root, names, args.queries)
    files = [*HERE.glob("*.py"), *HERE.glob("*.java"), *HERE.parent.glob("*.py"),
             *BASE.glob("*.py"), BASE/"AnalysisBench.java", BASE/"Evaluate.java",
             *(REPO/"src/main/java").rglob("*.java")]
    native = [src/"tags/train.py", src/"src/pages.h", src/"precision/lex.py",
              *(src/"precision").glob("*.c"), *(src/"precision").glob("*.h")]
    signature = dict(queries=args.queries, corpora=names, inputs={
        str(p.relative_to(root)): digest(p) for p in [root/"dictionaries.json", root/"runtime.json",
            *(root/c/k for c in names for k in ("split.json", "subsets.json"))]},
        code={str(p.relative_to(REPO)): digest(p) for p in files},
        native={str(p.relative_to(src)): digest(p) for p in native})
    if args.resume:
        if not previous.exists() or json.loads(previous.read_text()) != signature:
            raise ValueError("Resume requires the original code, data and query count")
    else:
        record(previous, signature)
    compile_trainers(root, src, es, official)
    w = Worker(root, es, src, cpus[0], args.queries)
    try:
        for c in names:
            w.tune(c)
    finally:
        w.close()
    for block in (SIZES[:3], SIZES[3:]):
        run_block(root, es, src, cpus, names, block, args.resume, args.queries)
    isolate.run(root, src, es, cpus[0], names)
    if args.queries < 1667:
        all_questions(root, es, src, cpus[0], names)
    report_grid.export(root, names, args.queries)


if __name__ == "__main__":
    main()
