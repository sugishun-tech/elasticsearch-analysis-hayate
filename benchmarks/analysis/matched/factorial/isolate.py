"""Run one fresh pinned JVM per engine and fork, matching the 100%, seed 317 grid models."""
import json
import os
from pathlib import Path
import subprocess
import tempfile

from build import PACKAGE, cp
import fasttags
import inputs
import ktrain
import trainh
from trial import VM, record, signature

SIZES = (10000, 100000, 700000)


def run(root, source, es, cpu, names):
    os.sched_setaffinity(0, {cpu})
    out = root / "results"
    out.mkdir(exist_ok=True)
    rows = []
    for size in SIZES:
        for name in names:
            base = root/name
            folder = base/"p100-s317"
            pair = json.loads((folder/f"result-{size}.json").read_text())
            train = folder/"train.jsonl"
            if inputs.digest(train) != pair["train"]:
                raise ValueError("Wrong training subset")
            with tempfile.TemporaryDirectory(dir=folder) as tmp:
                path = Path(tmp)
                trainh.boundary(root, size, train, path/"h", pair["h"]["param"], 317)
                tags = trainh if size < 100000 else fasttags
                tags.tags(root, source, size, train, path/"h")
                ktrain.fit(root, size, train, path/"k", pair["k"]["param"])
                for e in "hk":
                    if signature(path/e, e)["sha256"] != pair[e]["sha256"]:
                        raise ValueError(f"Different fitted model: {name} {size} {e}")
                for fork, order in enumerate(("hk", "kh")):
                    for e in order:
                        model = path/e
                        cmd = [es/"jdk/bin/java", *VM, "-Xbatch", "-cp", cp(root, es),
                               PACKAGE+".Sweep", "--isolate", e, model, base/"test.txt"]
                        subprocess.run(cmd, check=True)
                        row = json.loads((model/"perf.json").read_text())
                        if any(row[k] != pair[e][k] for k in ("hash","tokens")):
                            raise ValueError("Token stream changed")
                        row.update(corpus=name, size=size, pct=100, seed=317, cpu=cpu,
                                   engine=e, fork=fork, sha256=pair[e]["sha256"])
                        rows.append(row)
                        print("isolated", name, size, fork, e, row["peak_kib"], flush=True)
    record(out/"isolated.json", {"vm": [*VM, "-Xbatch"], "rows": rows})
