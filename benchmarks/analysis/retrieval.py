#!/usr/bin/env python3
"""Prepare the full JQaRA test split for reranking. Requires pyarrow for Parquet.

Source: Yuichi Tateno, JQaRA (https://huggingface.co/datasets/hotchpotch/JQaRA).
Questions: JAQKET, CC BY-SA 4.0. Title/text: Japanese Wikipedia contributors,
CC BY-SA 4.0 or GFDL. See the pinned dataset card for attribution and terms.
No data files are bundled. Only the question and title + passage enter analysis.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile
from urllib.request import urlopen

import pyarrow.parquet as parquet


SOURCE = "https://huggingface.co/datasets/hotchpotch/JQaRA"
REVISION = "e8016f8cf40f2fd51145be618ebc5a0963831d42"
URL = f"{SOURCE}/resolve/{REVISION}/data/test-00000-of-00001.parquet"
SHA256 = "866366b268f94451b34c14a453cfbe81c57499b0bc052e9bf1e02c5363012cfe"


def verify(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            digest.update(chunk)
    if digest.hexdigest() != SHA256:
        raise ValueError(f"SHA-256 mismatch for {path}")


def download(cache):
    cache.mkdir(parents=True, exist_ok=True)
    target = cache / "jqara-test.parquet"
    if target.exists():
        verify(target)
    else:
        with tempfile.TemporaryDirectory(dir=cache) as temp:
            partial = Path(temp) / target.name
            with urlopen(URL, timeout=120) as response, partial.open("wb") as out:
                shutil.copyfileobj(response, out)
            verify(partial)
            partial.replace(target)
    return target


def load(path):
    queries, docs, qrels = {}, {}, {}
    columns = ["q_id", "passage_row_id", "question", "title", "text", "label"]
    with parquet.ParquetFile(path) as data:
        for batch in data.iter_batches(batch_size=4096, columns=columns):
            for row in batch.to_pylist():
                qid, did, label = row["q_id"], row["passage_row_id"], row["label"]
                if label not in (0, 1) or not all(row[key] and row[key].strip() for key in columns[:-1]):
                    raise ValueError(f"Invalid JQaRA entry for {qid} / {did}")
                doc = row["title"], row["text"]
                if docs.setdefault(did, doc) != doc or queries.setdefault(qid, row["question"]) != row["question"]:
                    raise ValueError(f"Inconsistent JQaRA IDs for {qid} / {did}")
                candidates = qrels.setdefault(qid, {})
                if did in candidates:
                    raise ValueError(f"Duplicate passage {did} for {qid}")
                candidates[did] = label
    if len(queries) != 1667 or len(docs) != 144372:
        raise ValueError("Unexpected JQaRA test set size")
    for qid, candidates in qrels.items():
        if len(candidates) != 100 or not any(candidates.values()):
            raise ValueError(f"Incomplete candidate set or no positive passage for {qid}")
    return queries, docs, qrels


def order(identifier):
    # The source order may reflect relevance. Break ties independently of both
    # the original row order and the lexical or numeric order of passage IDs.
    return hashlib.sha256(identifier.encode("utf-8")).digest(), identifier


def write_lines(path, lines):
    digest = hashlib.sha256()
    with path.open("wb") as out:
        for line in lines:
            record = (" ".join(line.splitlines()) + "\n").encode("utf-8")
            digest.update(record)
            out.write(record)
    return {"sha256": digest.hexdigest(), "bytes": path.stat().st_size}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache_dir", type=Path)
    parser.add_argument("input_dir", type=Path)
    args = parser.parse_args()
    path = download(args.cache_dir)
    queries, docs, qrels = load(path)
    out = args.input_dir
    out.mkdir(parents=True, exist_ok=True)
    qids = sorted(queries, key=order)
    dids = sorted(docs, key=order)
    index = {did: i for i, did in enumerate(dids)}
    judgments = (f"{i}\t{index[did]}\t{qrels[qid][did]}"
                 for i, qid in enumerate(qids) for did in sorted(qrels[qid], key=index.__getitem__))
    files = {
        "docs.txt": write_lines(out / "docs.txt", (" ".join(docs[k]) for k in dids)),
        "queries.txt": write_lines(out / "queries.txt", (queries[k] for k in qids)),
        "qrels.tsv": write_lines(out / "qrels.tsv", judgments),
    }
    positives = [sum(group.values()) for group in qrels.values()]
    info = {
        "dataset": "hotchpotch/JQaRA", "author": "Yuichi Tateno", "split": "test",
        "source": SOURCE, "card": f"{SOURCE}/blob/{REVISION}/README.md",
        "revision": REVISION, "url": URL, "sha256": SHA256, "bytes": path.stat().st_size,
        "license": {
            "question": "JAQKET (AI王), CC BY-SA 4.0",
            "title,text": "Japanese Wikipedia contributors, CC BY-SA 4.0 or GFDL",
            "terms": "https://creativecommons.org/licenses/by-sa/4.0/",
        },
        "queries": len(queries), "documents": len(docs), "candidates_per_query": 100,
        "judgments": sum(map(len, qrels.values())), "positives": sum(positives),
        "positives_per_query": {"min": min(positives), "max": max(positives)},
        "task": "Rerank only the 100 judged candidates per query, including zero-score hits.",
        "document": "title + ASCII space + text, deduplicated globally by passage_row_id",
        "query": "question only",
        "encoding": "UTF-8, LF, embedded line breaks replaced with ASCII spaces",
        "qrels": "zero-based queryIndex TAB docIndex TAB binary label (includes 0), no header",
        "order": "SHA-256 of UTF-8 q_id and passage_row_id respectively, ascending. Tie by docIndex.",
        "files": files,
    }
    (out / "retrieval.json").write_text(json.dumps(info, indent=2, ensure_ascii=False) + "\n",
                                        encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
