#!/usr/bin/env python3
"""Reproduce the in-process analysis benchmark without installing anything into a node."""
import argparse
from hashlib import sha256, sha512
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile
from urllib.request import urlopen
from zipfile import ZipFile

import numpy
import pyarrow

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
ELASTIC = "https://artifacts.elastic.co/downloads"
SERVER = "elasticsearch-9.6.0"
ES_ARCHIVE = SERVER + "-linux-x86_64.tar.gz"
ES_SHA = "7a8f2dc3e808ec3846da9cec21a5ddcba8cbac570d5180e35efe1dc990eef2399be25edebb21362524ad40b0cf8fdc7a956dffe95c99901dd15f4df1a54e255e"
KURO = "analysis-kuromoji-9.6.0.zip"
KURO_SHA = "1fd8a11196611afdce3934ec2371f086678c62e6848b3607a6702769a3e16b0fdf96aaa9335998fab9765f10a094489aff58f2d420dfd8872e123d8bbcb12dbf"
TEXT = "https://raw.githubusercontent.com/sugishun-tech/hayate/af1e50c1064272171cc37998bf6f328e123002e5/bench/data/"
TEXT_SHA = {"jobs.txt": "752100273cf865e911e9d0ba7935b5b73c32c2129d5b2eb7dd8bc77982399798",
            "query.txt": "4a2647ddff5121ec8f125cea2990611f0a5f419a1bd7f51afc147182a944f12d"}
VM = ["-Xms768m", "-Xmx768m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1", "-Xbatch"]
FORKS, ROUNDS, TARGET = 4, 5, 262144


def digest(path, algorithm=sha256):
    h = algorithm()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch(cache, filename, url, wanted):
    def verify(path):
        if digest(path, sha512 if len(wanted) == 128 else sha256) != wanted:
            raise ValueError(f"Invalid checksum for {filename}")

    target = cache / filename
    if target.exists():
        verify(target)
    else:
        print("Fetching", url, flush=True)
        with tempfile.TemporaryDirectory(dir=cache) as stage:
            temp = Path(stage) / filename
            with urlopen(url, timeout=180) as src, temp.open("wb") as dest:
                shutil.copyfileobj(src, dest, 1 << 20)
            verify(temp)
            temp.replace(target)
    return target


def run(*args, cwd=REPO):
    subprocess.run([str(a) for a in args], cwd=cwd, check=True)


def prepare(work, cache, es, plugin):
    for name in ["classes", "input", "results", "raw"]:
        (work / name).mkdir()
    if not es:
        archive = fetch(cache, ES_ARCHIVE, f"{ELASTIC}/elasticsearch/{ES_ARCHIVE}", ES_SHA)
        run("tar", "-xzf", archive, "-C", work, SERVER + "/lib", SERVER + "/jdk")
        es = work / SERVER
    if not (es / "lib" / (SERVER + ".jar")).is_file():
        raise ValueError("Supply the Linux x86_64 Elasticsearch 9.6.0 distribution")
    if not plugin:
        run(sys.executable, "tools/build.py", "--es", "9", "--test")
        version = (REPO / "VERSION").read_text().strip()
        plugin = REPO / "build/distributions" / f"analysis-hayate-{version}-es9.zip"
    kuro = fetch(cache, KURO, f"{ELASTIC}/elasticsearch-plugins/analysis-kuromoji/{KURO}", KURO_SHA)
    for engine, archive in [("hayate", plugin), ("kuromoji", kuro)]:
        (work / engine / "config").mkdir(parents=True)
        with ZipFile(archive) as z:
            if engine == "hayate":
                jars = [name for name in z.namelist() if name.endswith(".jar")]
                if len(jars) != 1 or not jars[0].startswith("analysis-hayate-"):
                    raise ValueError("A standalone single-JAR Hayate plugin is required")
                component = json.loads(z.read("named_components.json"))
                if "ja_stop" not in component["org.elasticsearch.plugin.analysis.TokenFilterFactory"]:
                    raise ValueError("Use the standalone ZIP, not the coexist build")
            z.extractall(work / engine / "plugins" / ("analysis-" + engine))
    for name, checksum in TEXT_SHA.items():
        shutil.copyfile(fetch(cache, name, TEXT + name, checksum), work / "input" / name)
    shutil.copyfile(HERE / "cases.tsv", work / "input/cases.tsv")
    # Preserve the report's relative links outside the versioned results directory.
    for name in ("cases.tsv", "README.md"):
        shutil.copyfile(HERE / name, work / name)
    for script in ("corpora.py", "retrieval.py"):
        run(sys.executable, HERE / script, cache, work / "input")
    for name in ("corpora.json", "retrieval.json"):
        shutil.copyfile(work / "input" / name, work / "results" / name)
    run(es / "jdk/bin/javac", "-J-XX:TieredStopAtLevel=1", "-proc:none", "-encoding", "UTF-8",
        "-d", work / "classes", "-cp", es / "lib/*", HERE / "AnalysisBench.java", HERE / "Evaluate.java")
    return es, plugin, kuro


def record(work, cpu, es, plugin, kuro):
    model = next((s.partition(":")[2].strip() for s in Path("/proc/cpuinfo").read_text().splitlines()
                  if s.startswith("model name")), "unknown")
    java = subprocess.check_output([es / "jdk/bin/java", "-version"], stderr=subprocess.STDOUT, text=True)
    meta = {
        "host": f"{platform.system()} {platform.release()} {platform.machine()}",
        "cpu": model, "logical_cpu": cpu, "java": java.strip().splitlines(),
        "python": platform.python_version(), "numpy": numpy.__version__, "pyarrow": pyarrow.__version__,
        "es": SERVER, "lucene": "10.5.2", "vm": VM, "forks_per_engine": FORKS,
        "warmup_rounds": 2, "rounds": ROUNDS, "minimum_bytes_per_sample": TARGET,
        "sha256": {p.name: digest(p) for p in [plugin, kuro, *sorted(work.glob("*/plugins/*/*.jar")),
                    *sorted((work / "input").glob("*.txt")), work / "input/cases.tsv",
                    HERE / "AnalysisBench.java", HERE / "Evaluate.java"]},
    }
    (work / "results/environment.json").write_text(json.dumps(meta, indent=2) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=REPO / "build/bench-cache")
    parser.add_argument("--es-home", type=Path, help="Existing Elasticsearch 9.6.0 tree (lib and jdk only)")
    parser.add_argument("--plugin", type=Path, help="Existing trusted standalone ES9 Hayate ZIP")
    parser.add_argument("--cpu", type=int, default=min(os.sched_getaffinity(0)))
    parser.add_argument("--prepare-only", action="store_true")
    args = parser.parse_args()
    if args.cpu not in os.sched_getaffinity(0):
        parser.error("--cpu is outside this process's CPU set")
    for key in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"):
        os.environ.pop(key, None)
    cache = args.cache.resolve()
    cache.mkdir(parents=True, exist_ok=True)
    (REPO / "build").mkdir(exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix="analysis-", dir=REPO / "build")).resolve()
    print("Benchmark directory", work, flush=True)
    es, plugin, kuro = prepare(work, cache, args.es_home and args.es_home.resolve(),
                               args.plugin and args.plugin.resolve())
    record(work, args.cpu, es, plugin, kuro)
    if args.prepare_only:
        return
    java = ["taskset", "-c", args.cpu, es / "jdk/bin/java", *VM, "--module-path", es / "lib",
            "--add-modules", "ALL-MODULE-PATH", "-cp", "classes"]
    engines = ["hayate", "kuromoji"]
    for fork in range(1, FORKS + 1):
        for engine in (engines if fork % 2 else engines[::-1]):
            run(*java, "AnalysisBench", engine, "time", fork, ROUNDS, TARGET, cwd=work)
    for engine in engines:
        run(*java, "Evaluate", engine, cwd=work)
    run(sys.executable, HERE / "accuracy.py", work)
    run(sys.executable, HERE / "summarize.py", work / "results")
    print("Results", work / "results")


if __name__ == "__main__":
    main()
