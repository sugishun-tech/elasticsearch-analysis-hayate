"""Fit supervised costs and lexical labels on Lucene's compiled common vocabulary.

Lucene 10.5.2 builds the FST once per dictionary size. Each fit retains its
one-entry-per-surface ordinal mapping. Adapted entries and the connection
matrix are encoded directly in Lucene's v1 dictionary formats. Pass the model
directory before the original Japanese analysis JAR on the class path.
"""
from collections import Counter, defaultdict
from functools import lru_cache
from hashlib import sha256
import json
from pathlib import Path
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

import numpy as np

PARENT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(PARENT))
from fit_k import JAR, PREFIX, PACKAGE, KATA, NOUN, NUMBER, SPACE, SYMBOL, UNKNOWN, line, rows, state

TOKEN = "TokenInfoDictionary$"
UNK = "UnknownDictionary$"
BUFFER = "buffer.dat"
MAP = "targetMap.dat"
POS = "posDict.dat"
FST = TOKEN + "fst.dat"
RESERVED = [None, NOUN, NUMBER, SPACE, ("助詞", "*", "*"), SYMBOL]


def kana(word, reading):
    return (word if reading == "*" else reading).translate(KATA)


def dictionary(path):
    last = ""
    with path.open(encoding="utf-8") as f:
        for row in f:
            word, _, _, _, pos, sub, kind, form, base, reading, _ = row.rstrip("\n").split(",")
            if word <= last:
                raise ValueError("Expected unique sorted surfaces")
            last = word
            yield word, pos, sub, kind, form, base, reading


def setup(root, size, es, archive):
    base = root / f"kbase-{size}"
    base.mkdir(exist_ok=True)
    source = root / f"dict-{size}.csv"
    ids = dict(zip(RESERVED, range(len(RESERVED))))
    with TemporaryDirectory(dir=base) as d:
        tmp = Path(d)
        jar = tmp / JAR
        with ZipFile(archive) as z:
            jar.write_bytes(z.read(JAR))
        with (tmp / "terms.csv").open("w", encoding="utf-8") as out, (base / "words").open("w", encoding="utf-8") as terms:
            total = 0
            for item in dictionary(source):
                word, *_, lemma, reading = item
                tag = state(item)
                out.write(line(word, tag, ids.setdefault(tag, len(ids)), 0, lemma, kana(word, reading)))
                terms.write(word + "\n")
                total += 1
            if total != size:
                raise ValueError("Wrong external dictionary size")
        with (tmp / "unk.def").open("w", encoding="utf-8") as out:
            for category, tag in UNKNOWN.items():
                out.write(line(category, tag, ids[tag], 0, "*", "*").rsplit(",", 2)[0] + "\n")
        (tmp / "char.def").write_bytes(b"")
        # Only the FST, static attributes and offsets are reused in a fitted model.
        (tmp / "matrix.def").write_text("1 1\n0 0 0\n")
        cp = f"{base}:{tmp}:{jar}:{es}/lib/*"
        java = [es / "jdk/bin/java", "-XX:ActiveProcessorCount=1", "-XX:+UseSerialGC",
                "-Xmx600m", "-cp", cp, PACKAGE + ".DictionaryBuilder"]
        subprocess.run([*java, "IPADIC", tmp, base, "UTF-8", "false"], check=True)
        (base / PREFIX / "CharacterDefinition.dat").unlink()
        verify(es, cp, tmp)
        meta = dict(sha256=sha256(source.read_bytes()).hexdigest(), tags=list(ids))
        (base / "meta.json").write_text(json.dumps(meta) + "\n")
        print("Compiled", size, len(ids), "states", flush=True)


def verify(es, cp, tmp):
    subprocess.run([es / "jdk/bin/javac", "-J-XX:TieredStopAtLevel=1", "-proc:none",
                    "-encoding", "UTF-8", "-d", tmp, "-cp", cp, PARENT / "KuroCheck.java"], check=True)
    subprocess.run([es / "jdk/bin/java", "-XX:ActiveProcessorCount=1", "-Xmx240m",
                    "-cp", cp, PACKAGE + ".KuroCheck", tmp], check=True)


def vint(n):
    return bytes([n]) if n < 128 else bytes([128 | (n & 127)]) + vint(n >> 7)


def packed(values):
    """Nonnegative VInts up to 21 bits, for target map offsets and zigzag deltas."""
    if values.max() < 128:
        return values.astype("u1").tobytes()
    if values.max() >= 1 << 21:
        raise ValueError("integer out of range")
    mask = values >= 128
    pos = np.arange(len(values), dtype="i4")
    pos[1:] += (mask[:-1].astype("i4") + (values[:-1] >= 16384)).cumsum(dtype="i4")
    out = np.empty(int(pos[-1]) + 1 + int(mask[-1]) + int(values[-1] >= 16384), dtype="u1")
    out[pos] = (values & 127) | (mask.astype("u1") << 7)
    pos, rest = pos[mask] + 1, values[mask] >> 7
    mask = rest >= 128
    out[pos] = (rest & 127) | (mask.astype("u1") << 7)
    out[pos[mask] + 1] = rest[mask] >> 7
    return out.tobytes()


def header(codec):
    return b"\x3f\xd7\x6c\x17" + vint(len(codec)) + codec.encode() + b"\0\0\0\1"


def integer(blob, offset):
    value, shift = 0, 0
    while True:
        part = blob[offset]
        value |= (part & 127) << shift
        offset += 1
        if part < 128:
            return value, offset
        shift += 7


def template(directory, family, n):
    data = (directory / (family + BUFFER)).read_bytes()
    length, p = integer(data, len(header("kuromoji_dict")))
    if length + p != len(data):
        raise ValueError("Unexpected word buffer")
    data = data[p:]
    table = (directory / (family + MAP)).read_bytes()
    count, p = integer(table, len(header("kuromoji_dict_map")))
    ordinal, p = integer(table, p)
    if count != n or ordinal != n + 1:
        raise ValueError("Expected one external entry per surface")
    steps = np.frombuffer(table, "u1", offset=p)
    if steps.size != n:
        values = []
        for _ in range(n):
            u, p = integer(table, p)
            values.append(u)
        steps = np.array(values, dtype="i4")
    if not (steps & 1).all():
        raise ValueError("Unexpected ordinal map")
    offsets = (steps >> 1).cumsum(dtype="i4")
    view = np.frombuffer(data, "u1")
    states = (view[offsets].astype("i4") << 5) | (view[offsets+1] >> 3)
    return data, offsets, states


@lru_cache(maxsize=1)
def load(base, size):
    meta = json.loads((base / "meta.json").read_text())
    manifest = base.parent / "dictionaries.json"
    if manifest.exists() and json.loads(manifest.read_text())[str(size)] != meta["sha256"]:
        raise ValueError("Lucene vocabulary differs from the selected external dictionary")
    tags = {tuple(t) if t else None: i for i, t in enumerate(meta["tags"])}
    words = np.array((base / "words").read_bytes().splitlines(), dtype="S24")
    if len(words) != size or not (words[1:] > words[:-1]).all():
        raise ValueError("Expected sorted dictionary")
    return words, tags, template(base / PREFIX, TOKEN, size), template(base / PREFIX, UNK, 12)


@lru_cache(maxsize=1)
def statistics(train, digest):
    """Only a matching surface may contribute new lexical analyses."""
    observations, transitions = defaultdict(Counter), Counter()
    tags = {}
    seen, sentences = 0, 0
    for sentence in rows(train):
        old = None
        for word, pos, sub, kind, form, lemma, reading in sentence:
            key = (pos, sub, kind, form)
            tag = tags.get(key)
            if tag is None:
                tags[key] = tag = state((word, *key))
            transitions[old, tag] += 1
            old = tag
            observations[word][tag, lemma, reading] += 1
            seen += 1
        transitions[old, None] += 1
        sentences += 1
    return observations, transitions, list(dict.fromkeys(tags.values())), seen, sentences


def record(word, state_id, lemma, yomi):
    # v1: upper 13 bits for POS, low bits for base, reading and pronunciation.
    # Store UTF-16 forms without prefix or kana compression. Cost is filled later.
    base = lemma if lemma not in ("*", word) else ""
    reading = kana(word, yomi)
    if len(base) > 15 or len(reading) > 63 or max(base + reading) > "\uffff":
        raise ValueError("Attribute outside common dictionary limits")
    info = (state_id << 3) | 2 | bool(base)
    row = struct.pack(">HH", info, 0)
    if base:
        row += bytes([len(base)]) + base.encode("utf-16-be")
    return row + bytes([len(reading) << 1]) + reading.encode("utf-16-be")


def adapt(words, static, ids, observations):
    """Splice train labels into Lucene's buffer while retaining unseen entries."""
    data, offsets, states = static
    candidates = np.array([w.encode() for w in observations])
    positions = words.searchsorted(candidates)
    hits = sorted((int(i), w) for w, i in zip(observations, positions)
                  if i < len(words) and words[i] == w.encode())
    extra = sum(len(observations[w]) - 1 for i, w in hits)
    count = len(words) + extra
    lengths = np.empty(count, "i4")
    tags = np.empty(count, "i4")
    freq = np.zeros(count, "i4")
    starts = np.ones(count, "i4")
    static_lengths = np.diff(offsets, append=len(data))
    output = bytearray()
    left, j = 0, 0
    for i, word in hits:
        stop = j + i - left
        output.extend(data[offsets[left]:offsets[i]])
        lengths[j:stop] = static_lengths[left:i]
        tags[j:stop] = states[left:i]
        left, j = i + 1, stop
        for k, ((tag, lemma, reading), n) in enumerate(observations[word].items()):
            row = record(word, ids[tag], lemma, reading)
            output.extend(row)
            lengths[j], tags[j], freq[j], starts[j] = len(row), ids[tag], n, int(k == 0)
            j += 1
    if left < len(words):
        output.extend(data[offsets[left]:])
        lengths[j:] = static_lengths[left:]
        tags[j:] = states[left:]
    offsets = np.zeros(count, "i4")
    offsets[1:] = lengths[:-1].cumsum(dtype="i4")
    starts[1:] += lengths[:-1] * 2
    table = header("kuromoji_dict_map") + vint(count) + vint(len(words)+1) + packed(starts)
    return output, offsets, tags, freq, table


def set_costs(blob, offsets, costs):
    if costs.min() < 0 or costs.max() > 32767:
        raise ValueError("Emission overflow")
    view = np.frombuffer(blob, dtype="u1")
    view[offsets+2] = costs >> 8
    view[offsets+3] = costs & 255
    return header("kuromoji_dict") + vint(len(blob)) + blob


def connection(ids, transitions, alpha):
    n = len(ids)
    counts = np.full((n, n), alpha, dtype="f8")
    for (left, right), count in transitions.items():
        counts[ids[left], ids[right]] += count
    # Lucene stores the forward (previous right id) dimension contiguously.
    matrix = np.rint(1000 * np.log(counts.sum(axis=1)[:, None] / counts)).astype("i4")
    if matrix.max() > 32767:
        raise ValueError("Transition overflow")
    delta = np.diff(matrix.T.ravel(), prepend=np.int32(0))
    encoded = packed((delta << 1) ^ (delta >> 31))
    return header("kuromoji_cc") + vint(n) + vint(n) + encoded, matrix


def fit(root, size, train, dest, alpha, audit=None):
    if not np.isfinite(alpha) or alpha <= 0:
        raise ValueError("Missing smoothing")
    base, directory = root / f"kbase-{size}", dest / PREFIX
    directory.mkdir(parents=True, exist_ok=True)
    words, initial, static, unk = load(base, size)
    digest = sha256(train.read_bytes()).hexdigest()
    obs, transitions, train_tags, tokens, sentences = statistics(train, digest)
    ids = initial.copy()
    for tag in train_tags:
        ids.setdefault(tag, len(ids))
    if len(ids) > 8192:
        raise ValueError("Too many POS states")
    data, offsets, tags, freq, target = adapt(words, static, ids, obs)
    denom = np.bincount(tags, weights=freq + alpha, minlength=len(ids)) + alpha
    costs = np.rint(1000 * np.log(denom[tags] / (freq + alpha))).astype("i4")
    matrix_data, matrix = connection(ids, transitions, alpha)
    (directory / "ConnectionCosts.dat").write_bytes(matrix_data)
    (directory / (TOKEN + BUFFER)).write_bytes(set_costs(data, offsets, costs))
    (directory / (TOKEN + MAP)).write_bytes(target)
    with (directory / (TOKEN + POS)).open("wb") as f:
        f.write(header("kuromoji_dict_pos") + vint(len(ids)))
        for tag in ids:
            for attr in tag or ("*",)*3:
                attr = b"" if attr == "*" else attr.encode()
                f.write(vint(len(attr)) + attr)
    unknown, starts, types = unk
    # Preserve the builder's reserved n-gram marker at offset 0.
    refs = np.where(denom[types[1:]] > alpha, types[1:], ids[NOUN])
    oov = np.rint(1000 * np.log(denom[refs] / alpha)).astype("i4")
    (directory / (UNK + BUFFER)).write_bytes(set_costs(bytearray(unknown), starts[1:], oov))
    for name in (FST, UNK + MAP, UNK + POS):
        path = directory / name
        path.unlink(missing_ok=True)
        path.symlink_to((base / PREFIX / name).resolve())
    if audit is not None:
        write_audit(audit, root / f"dict-{size}.csv", obs, ids, costs, matrix)
    return {"train_sha256": digest, "states": len(ids), "entries": len(tags),
            "surfaces": size, "sentences": sentences, "tokens": tokens, "lexical_tokens": int(freq.sum())}


def write_audit(target, csv, obs, ids, costs, matrix):
    """Expected labels and costs for an independent Lucene readback."""
    with (target / "terms.csv").open("w", encoding="utf-8") as out:
        i = 0
        for item in dictionary(csv):
            word, *_, base, reading = item
            for tag, lemma, yomi in obs.get(word, [(state(item), base, reading)]):
                out.write(line(word, tag, ids[tag], costs[i], lemma, kana(word, yomi)))
                i += 1
        if i != len(costs):
            raise ValueError("Wrong number of entries")
    with (target / "matrix.def").open("w") as f:
        f.write(f"{len(ids)} {len(ids)}\n")
        for left, row in enumerate(matrix):
            for right, value in enumerate(row):
                f.write(f"{left} {right} {value}\n")


def main():
    import argparse
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=["setup", "verify"])
    p.add_argument("root", type=Path)
    p.add_argument("size", type=int)
    p.add_argument("es", type=Path)
    p.add_argument("archive", type=Path)
    p.add_argument("--train", type=Path)
    p.add_argument("--alpha", type=float, default=0.1)
    args = p.parse_args()
    if args.action == "setup":
        setup(args.root, args.size, args.es, args.archive)
    else:
        if not args.train:
            p.error("verify requires --train")
        with TemporaryDirectory(dir=args.root) as tmp:
            d = Path(tmp)
            print(fit(args.root, args.size, args.train, d, args.alpha, audit=d))
            jar = d / JAR
            with ZipFile(args.archive) as z:
                jar.write_bytes(z.read(JAR))
            verify(args.es, f"{d}:{jar}:{args.es}/lib/*", d)


if __name__ == "__main__":
    main()
