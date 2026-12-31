#!/usr/bin/env python3
"""Package stable API plugins with javac, Python 3.10+ and pinned Maven Central artifacts."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from urllib.request import urlopen
from io import BytesIO
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile, ZipInfo

import model_bundle

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build"
SRC = ROOT / "src/main"
VERSION = (ROOT / "VERSION").read_text().strip()
TARGETS = {"8": ("8.19.0", "9.12.2", 17), "9": ("9.0.0", "10.1.0", 21)}
PACKAGE = "tech.sugishun.hayate"
NAME = "analysis-hayate"
if not re.fullmatch(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", VERSION):
    sys.exit("Expected VERSION in the form 0.0.1")


def hashes(file):
    return {name: sha for sha, name in (line.split() for line in file.read_text().splitlines())}


def dependencies(es, lucene, offline):
    expected = hashes(ROOT / "tools/dependencies.sha256")
    for group, artifact, version in [
        ("org/elasticsearch/plugin", "elasticsearch-plugin-api", es),
        ("org/elasticsearch/plugin", "elasticsearch-plugin-analysis-api", es),
        ("org/apache/lucene", "lucene-core", lucene),
        ("org/apache/lucene", "lucene-analysis-common", lucene),
    ]:
        filename = f"{artifact}-{version}.jar"
        dest = BUILD / "deps" / filename
        dest.parent.mkdir(parents=True, exist_ok=True)
        if not dest.exists():
            if offline:
                sys.exit(f"Missing cached dependency {dest}")
            url = f"https://repo.maven.apache.org/maven2/{group}/{artifact}/{version}/{filename}"
            print(f"Downloading {filename}", flush=True)
            with urlopen(url, timeout=90) as response:
                data = response.read()
            if hashlib.sha256(data).hexdigest() != expected[filename]:
                sys.exit(f"Checksum mismatch for {url}")
            dest.write_bytes(data)
        if hashlib.sha256(dest.read_bytes()).hexdigest() != expected[filename]:
            sys.exit(f"Checksum mismatch for {dest}")
        yield dest


def put(archive, name, data, method=ZIP_DEFLATED):
    entry = ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
    entry.external_attr = 0o100644 << 16
    entry.create_system = 3
    archive.writestr(entry, data, compress_type=method, compresslevel=6)


def compile_java(root, output, classpath, release):
    if output.exists():
        shutil.rmtree(output)
    output.mkdir(parents=True)
    subprocess.run(["javac", "--release", str(release), "-Xlint:all", "-Werror", "-proc:none",
                    "-encoding", "UTF-8", "-cp", classpath, "-d", output,
                    *sorted(root.rglob("*.java"))], check=True)


def verify_archive(dest, jar_name):
    """Enforce the single-JAR distribution and reject external Japanese analyzer references."""
    package = PACKAGE.replace(".", "/") + "/"
    with ZipFile(dest) as plugin:
        if [n for n in plugin.namelist() if n.endswith(".jar")] != [jar_name]:
            sys.exit("Unexpected runtime dependency in plugin ZIP")
        with ZipFile(BytesIO(plugin.read(jar_name))) as jar:
            resources = {package + prefix + name
                         for prefix in ("", *(m + "/" for m in model_bundle.EXTRA_MODELS))
                         for name in (*model_bundle.MODELS, model_bundle.MANIFEST)}
            if not resources.issubset(jar.namelist()):
                sys.exit("Missing Hayate models or manifest")
            for name in jar.namelist():
                if name == "META-INF/MANIFEST.MF" or name in resources:
                    continue
                if not name.startswith(package) or not name.endswith(".class"):
                    sys.exit(f"Unexpected class or resource: {name}")
                data = jar.read(name).replace(b".", b"/").lower()
                if b"org/apache/lucene/analysis/ja/" in data or b"kuromoji" in data:
                    sys.exit(f"Forbidden analyzer dependency in {name}")


def build(major, args, models):
    es, lucene, java = TARGETS[major]
    cp = os.pathsep.join(map(str, dependencies(es, lucene, args.offline)))
    output = BUILD / "custom" if args.models else BUILD
    work = output / f"es{major}"
    classes = work / "classes"
    compile_java(SRC / "java", classes, cp, java)
    jar = work / f"{NAME}-{VERSION}.jar"
    with ZipFile(jar, "w") as z:
        put(z, "META-INF/MANIFEST.MF", f"Manifest-Version: 1.0\r\nImplementation-Version: {VERSION}\r\n\r\n".encode())
        for f in sorted(classes.rglob("*.class")):
            put(z, f.relative_to(classes).as_posix(), f.read_bytes())
        for filename, content in models.items():
            put(z, PACKAGE.replace(".", "/") + "/" + filename, content)
    dist = output / "distributions"
    dist.mkdir(parents=True, exist_ok=True)
    dest = dist / f"{NAME}-{VERSION}-es{major}.zip"
    descriptor = "stable-plugin-descriptor.properties"
    template = (SRC / descriptor).read_text()
    named = (SRC / "named_components.json").read_bytes()
    if args.coexist:
        # Allow another installed plugin to own the unprefixed aliases.
        components = json.loads(named)
        filters = components["org.elasticsearch.plugin.analysis.TokenFilterFactory"]
        for alias in ("ja_stop", "hiragana_uppercase", "katakana_uppercase"):
            del filters[alias]
        named = json.dumps(components, sort_keys=True).encode()
        dest = dest.with_name(dest.name.replace("-es", "-coexist-es"))
    with ZipFile(dest, "w") as z:
        put(z, descriptor, template.format(version=VERSION, java=java, es=es).encode("ascii"))
        put(z, "named_components.json", named)
        put(z, jar.name, jar.read_bytes(), ZIP_STORED)
        for f in ["LICENSE", "NOTICE.txt", "licenses/HAYATE-LICENSE", "licenses/JUMAN-COPYING"]:
            put(z, f, (ROOT / f).read_bytes())
        for filename in ("MODELS.txt", "IPADIC-COPYING", "UNIDIC-BSD", "UD-GSD-README.md", "UD-LICENSE.txt"):
            path = "licenses/extra/" + filename
            put(z, path, (ROOT / path).read_bytes())
    verify_archive(dest, jar.name)
    checksum = hashlib.sha512(dest.read_bytes()).hexdigest()
    dest.with_suffix(".zip.sha512").write_text(f"{checksum}  {dest.name}\n", encoding="ascii")
    print(f"Built {dest.name} against Elasticsearch {es}, Lucene {lucene}", flush=True)
    if args.test or args.hayate:
        tests = work / "tests"
        cp = os.pathsep.join((str(jar), cp))
        compile_java(ROOT / "src/test/java", tests, cp, java)
        cp = os.pathsep.join((str(tests), cp))
        if args.test:
            components = [f"{api}={name}={impl}" for api, items in json.loads(named).items()
                          for name, impl in items.items()]
            subprocess.run(["java", "-ea", "-cp", cp, PACKAGE + ".Tests", *components], check=True)
        if args.hayate:
            command = [sys.executable, ROOT / "tools/parity.py", "--classpath", cp, "--hayate", args.hayate]
            for option in ("corpus", "models", "dictionary"):
                if path := getattr(args, option):
                    command.extend(["--" + option, path])
            subprocess.run(command, check=True)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--es", choices=TARGETS, help="one major only (default: both)")
    p.add_argument("--test", action="store_true", help="run Java tests against the packaged JAR")
    p.add_argument("--coexist", action="store_true", help="omit the three unprefixed filter aliases")
    p.add_argument("--offline", action="store_true", help="use verified local build/deps only")
    p.add_argument("--hayate", type=Path, help="built hayate checkout for C parity")
    p.add_argument("--models", type=Path, help="replace the default juman pair with a directory containing both files and SHA256SUMS")
    p.add_argument("--dictionary", type=Path, help="compare a shared seven-column TSV with --hayate")
    p.add_argument("--corpus", type=Path, help="optional alternate input file for --hayate")
    args = p.parse_args()
    if (args.corpus or args.dictionary) and not args.hayate:
        p.error("--corpus and --dictionary require --hayate")
    try:
        models = model_bundle.bundled(ROOT / "models", args.models)
    except (ValueError, OSError) as error:
        p.error(str(error))
    for major in [args.es] if args.es else TARGETS:
        build(major, args, models)


if __name__ == "__main__":
    main()
