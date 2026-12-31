#!/usr/bin/env python3
"""Install and exercise analysis-hayate on a disposable, freshly unpacked Elasticsearch tarball."""

import argparse
from collections import deque
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
from tempfile import TemporaryDirectory
import time
from urllib.error import HTTPError
from urllib.request import build_opener, ProxyHandler, Request
from zipfile import ZipFile

PLUGIN = "analysis-hayate"
TOKENIZER = "hayate_tokenizer"
RULE = "求人検索エンジン\t求人検索エンジン\t名詞\tキュウジンケンサクエンジン\t*\t*\t-5000"
HTTP = build_opener(ProxyHandler({}))  # Never send the node's loopback URL via a proxy.


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def check_inputs(home, archive):
    require(os.geteuid() != 0, "Elasticsearch must run as a non-root user")
    require(not os.environ.get("ES_PATH_CONF"), "Unset ES_PATH_CONF and use a fresh extraction")
    for name in ("bin", "plugins", "config", "lib"):
        path = home / name
        require(path.is_dir() and not path.is_symlink(), f"Expected a fresh tar distribution at {home} ({name})")
    for name in ("elasticsearch", "elasticsearch-plugin"):
        require(os.access(home / "bin" / name, os.X_OK), f"Missing executable bin/{name}")
    for name in ("plugins", "data", "logs", "config/jvm.options.d"):
        path = home / name
        require(not path.is_symlink() and (not path.exists() or not any(path.iterdir())),
                f"Refusing to use an existing installation ({path})")
    config = home / "config"
    require(not (config / "elasticsearch.keystore").exists(), "Found an existing keystore")
    require(not any(path.is_symlink() for path in config.rglob("*")), "Expected an unmodified config directory")
    for line in (config / "elasticsearch.yml").read_text(encoding="utf-8").splitlines():
        require(not line.partition("#")[0].strip(), "Expected elasticsearch.yml without active settings")
    require(not archive.is_relative_to(home), "Put the plugin ZIP outside the Elasticsearch directory")
    with ZipFile(archive) as plugin:
        descriptor = plugin.read("stable-plugin-descriptor.properties").decode("utf-8")
        require(re.search(r"(?m)^name\s*=\s*analysis-hayate\s*$", descriptor), "Unexpected plugin name")


def request(base, path, data=None, method=None, timeout=30):
    body = None if data is None else json.dumps(data, ensure_ascii=False).encode("utf-8")
    req = Request(base + path, data=body, method=method, headers={"Content-Type": "application/json"})
    try:
        with HTTP.open(req, timeout=timeout) as response:
            return json.load(response)
    except HTTPError as error:
        detail = error.read(8192).decode("utf-8", errors="replace")
        raise RuntimeError(f"{req.get_method()} {path}: HTTP {error.code} {detail}") from error


def wait_for_node(process, logs):
    ports = logs / "http.ports"
    deadline = time.monotonic() + 180
    last = "no HTTP port file"
    while time.monotonic() < deadline:
        require(process.poll() is None, f"Elasticsearch exited during startup ({process.returncode})")
        if ports.is_file():
            bound = ports.read_text(encoding="utf-8").splitlines()
            require(len(bound) == 1 and re.fullmatch(r"127\.0\.0\.1:\d+", bound[0]),
                    f"Unexpected HTTP address {bound!r}")
            base = "http://" + bound[0]
            try:
                status = request(base, "/_cluster/health?master_timeout=3s", timeout=6)
                if status.get("status") in ("green", "yellow"):
                    return base
                last = status.get("status")
            except (OSError, RuntimeError) as error:
                if isinstance(error, RuntimeError) and not (
                    isinstance(error.__cause__, HTTPError) and error.__cause__.code in (408, 503)
                ):
                    raise
                last = str(error)
        time.sleep(0.5)
    raise RuntimeError(f"Elasticsearch did not become ready within 180 seconds ({last})")


def model_test(base):
    index = "/hayate-models"
    expected = {
        "juman": ["東京", "で", "働いた", "。", "C++"],
        "ipadic": ["東京", "で", "働い", "た", "。", "C++"],
        "unidic": ["東京", "で", "働い", "た", "。", "C", "+", "+"],
    }
    names = list(expected)
    request(base, index, {
        "settings": {
            "number_of_shards": 1, "number_of_replicas": 0,
            "analysis": {
                "tokenizer": {name: {"type": TOKENIZER, "model": name, "mode": "raw"} for name in names},
                "analyzer": {name: {"type": "custom", "tokenizer": name} for name in names},
            },
        },
        "mappings": {"properties": {name: {"type": "text", "analyzer": name} for name in names}},
    }, method="PUT")
    text = "東京で働いた。C++"
    for name in names + names[::-1]:
        tokens = request(base, index + "/_analyze", {"field": name, "text": text})["tokens"]
        require([t["token"] for t in tokens] == expected[name], f"Wrong model {name}: {tokens}")
    request(base, index + "/_doc/1?refresh=true", dict.fromkeys(names, text), method="PUT")
    for name in names:
        for term in ("働いた", "働い", "C++", "C"):
            hits = request(base, index + "/_count", {"query": {"term": {name: term}}})["count"]
            require(hits == int(term in expected[name]), f"Unexpected posting {name} {term}: {hits}")
    print("All three models passed per-field analysis and posting checks", flush=True)


def exercise(base):
    info = request(base, "/")
    print(f"Testing Elasticsearch {info['version']['number']} on {base}", flush=True)
    nodes = request(base, "/_nodes/plugins")["nodes"]
    require(len(nodes) == 1, "Expected a single node")
    plugins = next(iter(nodes.values()))["plugins"]
    require(any(p["name"] == PLUGIN for p in plugins), f"{PLUGIN} missing from _nodes/plugins: {plugins}")

    def analyze(text, **settings):
        tokens = request(base, "/_analyze", {"text": text, **settings})["tokens"]
        return [t["token"] for t in tokens], [(t["start_offset"], t["end_offset"]) for t in tokens]

    terms, offsets = analyze("すもももももももものうち。", tokenizer=TOKENIZER)
    require(terms == "すもも も もも も もも の うち".split(), f"Unexpected surfaces: {terms}")
    require(offsets == [(0, 3), (3, 4), (4, 6), (6, 7), (7, 9), (9, 10), (10, 12)],
            f"Unexpected offsets: {offsets}")
    terms, offsets = analyze("　関西国際空港\u202fﾊﾟﾝ工場 。", tokenizer={
        "type": TOKENIZER, "mode": "raw",
        "user_dictionary_rules": ["パン工場\t*\t名詞\tパンコウジョウ\t*\t*\t0"],
    })
    require(terms == ["関西", "国際", "空港", "ﾊﾟﾝ工場", "。"] and
            offsets == [(1, 3), (3, 5), (5, 7), (8, 13), (14, 15)], f"Raw: {terms}, {offsets}")
    terms, offsets = analyze("東京で働いた。", analyzer="hayate")
    require("働く" in terms and offsets[terms.index("働く")] == (3, 6), f"Analyzer: {terms}, {offsets}")
    terms, _ = analyze("東京で働いた。", tokenizer=TOKENIZER,
                       filter=[{"type": "hayate_part_of_speech", "stoptags": ["助詞"]}, "hayate_baseform"])
    require(terms == ["東京", "働く"], f"Part-of-speech and base form filters: {terms}")
    terms, offsets = analyze("Ｃ＋＋ ｱﾙﾊﾞｲﾄ", tokenizer=TOKENIZER, filter=["hayate_key"])
    require(terms == ["c++", "アルバイト"] and offsets == [(0, 3), (4, 10)], f"Key filter: {terms}, {offsets}")
    tokenizer = {"type": TOKENIZER, "user_dictionary_rules": [RULE]}
    terms, offsets = analyze("求人検索エンジン", tokenizer=tokenizer, filter=["hayate_readingform"])
    require(terms == ["キュウジンケンサクエンジン"] and offsets == [(0, 8)], f"User rule: {terms}, {offsets}")

    terms, offsets = analyze("東京大学", tokenizer={"type": TOKENIZER, "user_dictionary": "hayate.csv"},
                             filter=[{"type": "hayate_readingform", "use_romaji": True}])
    require(terms == ["tōkyō", "daigaku"] and offsets == [(0, 2), (2, 4)], f"CSV: {terms}, {offsets}")
    terms, _ = analyze("東京の大学", tokenizer=TOKENIZER, filter=["ja_stop"])
    require(terms == ["東京", "大学"], f"Stop: {terms}")
    terms, _ = analyze("三万二千円", tokenizer=TOKENIZER, filter=["hayate_number"])
    require(terms == ["32000", "円"], f"Number: {terms}")
    terms, _ = analyze("時々いすゞ", tokenizer="keyword", char_filter=["hayate_iteration_mark"])
    require(terms == ["時時いすず"], f"Iteration marks: {terms}")
    terms, _ = analyze("東京", analyzer="hayate_completion")
    require(terms == ["東京", "toukyou"], f"Completion: {terms}")
    terms, _ = analyze("コンピューター", tokenizer=TOKENIZER, filter=["hayate_stemmer"])
    require(terms == ["コンピュータ"], f"Stemmer: {terms}")
    detail = request(base, "/_analyze", {"text": "東京で働いた。", "explain": True, "tokenizer": TOKENIZER})
    verb = detail["detail"]["tokenizer"]["tokens"][2]
    require(verb["baseForm"] == "働く" and verb["reading"] == "はたらいた" and verb["partOfSpeech"] == "動詞",
            f"Morphology: {verb}")

    model_test(base)
    index = "/hayate-smoke"
    request(base, index, {
        "settings": {"number_of_shards": 1, "number_of_replicas": 0},
        "mappings": {"properties": {"body": {"type": "text", "analyzer": "hayate"}}},
    }, method="PUT")
    request(base, index + "/_doc/1?refresh=true", {"body": "東京で働いた。"}, method="PUT")
    result = request(base, index + "/_search", {"query": {"match": {"body": "働く"}}})
    require([hit["_id"] for hit in result["hits"]["hits"]] == ["1"], f"Match query failed: {result}")
    print("Plugin discovery, analysis, offsets, user dictionary, indexing and search passed", flush=True)


def stop(process):
    # The distribution launcher starts the server JVM as a child in the same session.
    if process.poll() is None:
        process.terminate()
    try:
        process.wait(timeout=45)
    except subprocess.TimeoutExpired:
        os.killpg(process.pid, signal.SIGKILL)
        process.wait()
        raise RuntimeError("Elasticsearch did not stop within 45 seconds")
    finally:
        process.stdin.close()


def run(home, archive, work):
    config = shutil.copytree(home / "config", work / "config")
    (config / "hayate.csv").write_text("東京大学,東京 大学,トウキョウ ダイガク,カスタム名詞\n", encoding="utf-8")
    logs = work / "logs"
    logs.mkdir()
    env = {key: value for key, value in os.environ.items() if not key.startswith(("ES_", "CLI_JAVA_OPTS"))}
    if os.environ.get("ES_JAVA_HOME"):
        env["ES_JAVA_HOME"] = os.environ["ES_JAVA_HOME"]
    env.update(ES_PATH_CONF=str(config), ES_JAVA_OPTS="-Xms512m -Xmx512m -XX:ActiveProcessorCount=2")
    tool = str(home / "bin/elasticsearch-plugin")
    server = [
        str(home / "bin/elasticsearch"),
        "-Enetwork.host=127.0.0.1", "-Ehttp.port=0", "-Etransport.port=0", "-Enode.portsfile=true",
        "-Ediscovery.type=single-node", "-Ecluster.name=hayate-smoke",
        "-Expack.security.enabled=false", "-Expack.ml.enabled=false", "-Eingest.geoip.downloader.enabled=false",
        f"-Epath.data={work / 'data'}", f"-Epath.logs={logs}",
    ]
    subprocess.run([tool, "install", "--batch", archive.as_uri()], env=env, check=True, timeout=120)
    try:
        with (work / "console.log").open("wb") as console:
            process = subprocess.Popen(server, env=env, stdin=subprocess.PIPE, stdout=console,
                                       stderr=subprocess.STDOUT, start_new_session=True)
            try:
                exercise(wait_for_node(process, logs))
            finally:
                stop(process)
    finally:
        subprocess.run([tool, "remove", PLUGIN], env=env, check=True, timeout=120)
    require(not (home / "plugins" / PLUGIN).exists(), "The plugin was not removed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("home", type=Path, help="fresh, disposable Elasticsearch tar installation")
    parser.add_argument("archive", type=Path, help="installable analysis-hayate ZIP, outside the installation")
    args = parser.parse_args()
    home, archive = args.home.resolve(), args.archive.resolve()
    check_inputs(home, archive)
    with TemporaryDirectory(prefix="hayate-smoke-") as tmp:
        work = Path(tmp).resolve()
        try:
            run(home, archive, work)
        except BaseException:
            for log in (work / "console.log", work / "logs/hayate-smoke.log"):
                if log.is_file():
                    with log.open(encoding="utf-8", errors="replace") as stream:
                        print(f"--- last lines of {log.name} ---", file=sys.stderr)
                        sys.stderr.writelines(deque(stream, maxlen=80))
            raise


if __name__ == "__main__":
    main()
