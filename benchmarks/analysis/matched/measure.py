"""Partition the two benchmarks by corpus, one fixed logical CPU per corpus."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from zipfile import ZipFile
import csv
import subprocess
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from run import VM, KURO, REPO, run, digest

DATA = ("kwdlc", "gsd")
ENGINES = ("hayate", "kuromoji")
VARIANTS = ("release", "refit")
FORKS, ROUNDS, TARGET = 4, 5, 262144
HAYATE = REPO / "build/distributions/analysis-hayate-0.2.0-es9.zip"


def compile_bench(work, es):
    classes = work / "classes"
    classes.mkdir(exist_ok=True)
    run(es / "jdk/bin/javac", "-J-XX:TieredStopAtLevel=1", "-proc:none", "-encoding", "UTF-8",
        "-d", classes, "-cp", es / "lib/*", HERE.parent / "AnalysisBench.java",
        HERE.parent / "Evaluate.java", HERE / "Matched.java")


def plugin(work, cache, corpus, variant, engine):
    if variant == "refit":
        return work / corpus / (engine + ".zip")
    return HAYATE if engine == "hayate" else cache / KURO


def install(work, cache, corpus, variant, engine):
    dest = work / corpus / variant / engine / engine
    archive = plugin(work, cache, corpus, variant, engine)
    (dest / "config").mkdir(parents=True)
    with ZipFile(archive) as z:
        z.extractall(dest / "plugins" / ("analysis-" + engine))
    (dest.parent / "source.sha256").write_text(digest(archive) + "\n")


def command(es, cpu, work, timed):
    flags = VM if timed else [v for v in VM if v != "-Xbatch"] + ["-XX:TieredStopAtLevel=1"]
    return ["taskset", "-c", str(cpu), str(es / "jdk/bin/java"), *flags,
            "--module-path", str(es / "lib"), "--add-modules", "ALL-MODULE-PATH",
            "-cp", str(work / "classes")]


def execute(work, es, cpu, corpus, variant, engine, mode, fork=None):
    dest = work / corpus / variant / engine
    args = command(es, cpu, work, mode == "time")
    args.extend(["Matched", engine, str(work / corpus), mode])
    if mode == "time":
        args.extend(map(str, (fork, ROUNDS, TARGET)))
    print(corpus, variant, engine, mode, fork or "", flush=True)
    subprocess.run(args, cwd=dest, check=True)


def stage(work, cache, es, cpus, variant, mode):
    # Both corpus lanes finish a pair before the next engine starts. No
    # competing engine is pinned to the same CPU within a timing block.
    with ThreadPoolExecutor(max_workers=len(cpus)) as pool:
        for fork in (range(1, FORKS + 1) if mode == "time" else (1,)):
            for step in range(2):
                jobs = []
                for idx, corpus in enumerate(DATA):
                    engine = ENGINES[(idx + step + fork - 1) % 2]
                    if mode == "install":
                        install(work, cache, corpus, variant, engine)
                    else:
                        jobs.append(pool.submit(execute, work, es, cpus[idx % len(cpus)],
                                                corpus, variant, engine, mode, fork))
                for job in jobs:
                    job.result()


def collect(work):
    out = work / "results/times.tsv"
    with out.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream, delimiter="\t", lineterminator="\n")
        header = None
        for variant in VARIANTS:
            for corpus in DATA:
                for engine in ENGINES:
                    dest = work / corpus / variant / engine
                    for fork in range(1, FORKS + 1):
                        with (dest / f"time-{fork}.tsv").open(encoding="utf-8") as f:
                            rows = csv.reader(f, delimiter="\t")
                            fields = next(rows)
                            if header is None:
                                header = fields
                                writer.writerow(["variant", "corpus", "engine", *header])
                            if fields != header:
                                raise ValueError("Invalid timing header")
                            for row in rows:
                                writer.writerow([variant, corpus, engine, *row])
