#!/usr/bin/env python3
"""Build the two release baselines and two independent refits per corpus, then measure."""
import argparse
import json
import os
from pathlib import Path
import platform
import shlex
import shutil
import subprocess
import sys
import tempfile

import numpy as np

import measure
from measure import HERE, REPO, DATA, VARIANTS, ENGINES, HAYATE, KURO, digest, run
import run as common
import report
import score

TRAINER = "af1e50c1064272171cc37998bf6f328e123002e5"
ARCHIVE = "hayate.tar.gz"
TRAINER_SHA = "b47e82b05c56ffbd82286f5fff25d4dcbe946d4946427776a96e70c85dfcd3f8"
TRAINER_URL = "https://codeload.github.com/sugishun-tech/hayate/tar.gz/" + TRAINER


def prepare(work, cache, es, offline):
    def get(filename, url, checksum):
        if offline and not (cache / filename).is_file():
            raise FileNotFoundError(cache / filename)
        return common.fetch(cache, filename, url, checksum)

    if not es:
        server = get(common.ES_ARCHIVE, f"{common.ELASTIC}/elasticsearch/{common.ES_ARCHIVE}", common.ES_SHA)
        run("tar", "-xzf", server, "-C", work, common.SERVER + "/lib", common.SERVER + "/jdk")
        es = work / common.SERVER
    if not (es / "lib" / (common.SERVER + ".jar")).is_file():
        raise ValueError("Elasticsearch 9.6.0 required, including bundled JDK")
    if (REPO / "VERSION").read_text().strip() != "0.2.0":
        raise ValueError("Run on the analysis-hayate 0.2.0 benchmark revision")
    flags = ["--offline"] if offline else []
    run(sys.executable, "tools/build.py", "--es", "9", "--test", *flags)
    kuro = get(KURO, f"{common.ELASTIC}/elasticsearch-plugins/analysis-kuromoji/{KURO}", common.KURO_SHA)
    src = get(ARCHIVE, TRAINER_URL, TRAINER_SHA)
    folder = "hayate-" + TRAINER
    run("tar", "-xzf", src, "-C", work, folder + "/precision", folder + "/tags/train.py", folder + "/src/pages.h")
    run(sys.executable, "-B", HERE / "prepare.py", cache, work, *flags)
    for c in DATA:
        run(sys.executable, "-B", HERE / "fit_h.py", work / c, work / folder)
        run(sys.executable, "-B", HERE / "fit_k.py", work / c, es, kuro)
    measure.compile_bench(work, es)
    return es


def version(*args):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, text=True).splitlines()[0]


def manifest(work, cache, es, cpus):
    out = work / "results"
    out.mkdir(exist_ok=True)
    shutil.copyfile(HERE / "README.md", work / "README.md")
    for c in DATA:
        (out / c).mkdir(exist_ok=True)
        for name in ("split.json", "fit-h.json", "fit-k.json"):
            shutil.copyfile(work / c / name, out / c / name)
        split = json.loads((out / c / "split.json").read_text())
        for part in split["splits"].values():
            for name, value in part["sha256"].items():
                report.require(digest(work / c / name) == value, f"Changed input {c}/{name}")
        report.require(digest(work / c / "lexicon.jsonl") == split["lexicon"]["sha256"], "Changed dictionary")
    report.metadata(out)
    cpu = next(line.split(":", 1)[1].strip() for line in Path("/proc/cpuinfo").read_text().splitlines()
               if line.startswith("model name"))
    hashes = {p.name: digest(p) for p in (HAYATE, cache / KURO, cache / ARCHIVE,
                                         es / "lib" / (common.SERVER + ".jar"), es / "lib/lucene-core-10.5.2.jar")}
    env = dict(host=f"{platform.system()} {platform.release()} {platform.machine()}", cpu=cpu,
               logical_cpu={c: cpus[i % len(cpus)] for i, c in enumerate(DATA)},
               python=platform.python_version(), numpy=np.__version__, cc=version(*shlex.split(os.getenv("CC", "cc")), "--version"),
               javac=version("javac", "-version"), java=version(es / "jdk/bin/java", "-version"),
               es=common.SERVER, lucene="10.5.2", trainer_url=TRAINER_URL, vm=common.VM,
               forks=measure.FORKS, warmup_rounds=3, rounds=measure.ROUNDS, minimum_bytes=measure.TARGET,
               paired_document_bootstrap=dict(seed=report.SEED, samples=report.DRAWS), sha256=hashes)
    (out / "environment.json").write_text(json.dumps(env, indent=2) + "\n")


def finish(work, cache):
    release = json.loads((work / "results/environment.json").read_text())["sha256"]
    for c in DATA:
        meta = work / "results" / c
        h = json.loads((meta / "fit-h.json").read_text())["sha256"]
        k = json.loads((meta / "fit-k.json").read_text())
        report.require(h[HAYATE.name] == release[HAYATE.name], "Hayate build changed")
        models = {"hayate": h["hayate.zip"], "kuromoji": k["plugin_sha256"]}
        for v in VARIANTS:
            for e in ENGINES:
                archive = measure.plugin(work, cache, c, v, e)
                expected = models[e] if v == "refit" else release[archive.name]
                saved = (work / c / v / e / "source.sha256").read_text().strip()
                report.require(digest(archive) == saved == expected, f"Source ZIP changed {c} {v} {e}")
    measure.collect(work)
    score.score(work)
    report.render(work / "results")
    print("Results", work / "results/REPORT.md", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--es-home", type=Path, help="existing Elasticsearch 9.6.0 directory (lib and jdk only)")
    parser.add_argument("--cache", type=Path, default=REPO / "build/bench-cache")
    parser.add_argument("--cpus", help="one logical CPU, or two separated by a comma (KWDLC,GSD)")
    parser.add_argument("--offline", action="store_true", help="require all downloads in cache and build/deps")
    parser.add_argument("--prepare-only", action="store_true", help="stop after building and verifying both models")
    args = parser.parse_args()
    allowed = sorted(os.sched_getaffinity(0))
    cpus = [int(x) for x in args.cpus.split(",")] if args.cpus else allowed[:2]
    if not 1 <= len(cpus) <= 2 or len(set(cpus)) != len(cpus) or not set(cpus) <= set(allowed):
        parser.error(f"Select one or two different CPUs from {allowed}")
    cache = args.cache.resolve()
    cache.mkdir(parents=True, exist_ok=True)
    (REPO / "build").mkdir(exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix="matched-", dir=REPO / "build")).resolve()
    print("Work directory", work, flush=True)
    es = prepare(work, cache, args.es_home.resolve() if args.es_home else None, args.offline)
    manifest(work, cache, es, cpus)
    if not args.prepare_only:
        for variant in VARIANTS:
            for mode in ("install", "time", "predict"):
                measure.stage(work, cache, es, cpus, variant, mode)
        finish(work, cache)


if __name__ == "__main__":
    main()
