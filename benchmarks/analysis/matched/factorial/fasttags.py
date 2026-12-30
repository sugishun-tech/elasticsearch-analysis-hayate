"""Build the pinned HTAG0001 model with the same bytes as trainh.tags.

All observed dictionary entries and all possible stem templates still run
through Hayate's own Python learner. Only the final, unobserved dictionary
suffix is packed in bulk. These entries can have neither a learned tree nor
a contextual reference from a training example.
"""
import argparse
import array
import ctypes
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import sys
import numpy as np

from trainh import module, sentences

SHA = '588cf5a61241511a046f6ba7dd1f1e3b8962c6fe8a4ed0070b2b3f12098c0b44'
ROW = np.dtype([('word', 'S24'), ('fields', '<u4', 6)])


def build(root, src, size):
    """Assign stable IDs only inside this cache. The final IDs are learned per run."""
    folder = root / f'tagcache-{size}'
    folder.mkdir(exist_ok=True)
    path = root / f'dict-{size}.csv'
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    meta = folder / 'meta.json'
    if meta.exists() and json.loads(meta.read_text())['sha256'] == digest:
        return
    meta.unlink(missing_ok=True)
    t = module(src / 'tags/train.py')
    groups = {}
    ids = {}
    offsets = array.array('I')
    pool = bytearray()
    stems = []
    non_direct = 0

    def intern(value):
        idx = ids.get(value)
        if idx is None:
            idx = len(ids)
            ids[value] = idx
            offsets.append(len(pool))
            pool.extend(value.encode() + b'\0')
        return idx

    record = struct.Struct('<24s6I')
    previous = b''
    with path.open(encoding='utf-8') as data, (folder / 'rows').open('wb') as rows:
        for i, line in enumerate(data):
            word, _, _, _, pos, sub, kind, form, lemma, reading, _ = line.rstrip('\n').split(',')
            key = word.encode()
            if key <= previous or len(key) > 24:
                raise ValueError('Expected sorted unique surfaces of at most 24 bytes')
            previous = key
            group = groups.setdefault((pos, sub, kind, form), len(groups))
            direct = ord(word) if len(word) == 1 and len(key) == 3 else 0
            if (pos, form) in (('動詞', '基本連用形'), ('形容詞', '語幹')):
                stems.append(i)
            if direct == 0:
                non_direct += 1
            rows.write(record.pack(key, intern(word), group, intern(lemma),
                                   intern(t.normalize_yomi(word, reading)), t.hashword(key), direct))
    if i + 1 != size or offsets.itemsize != 4 or sys.byteorder != 'little':
        raise ValueError('Invalid dictionary size or unsupported host')
    names = [[intern(s) for s in group] for group in groups]
    (folder / 'pool').write_bytes(pool)
    (folder / 'offsets').write_bytes(offsets)
    meta.write_text(json.dumps(dict(sha256=digest, non_direct=non_direct, groups=list(groups),
                                    names=names, stems=stems), ensure_ascii=False))


# The cold path performs only interning, group registration and linear probing.
# Preserve string insertion order (surface, any new group fields, lemma, reading).
PACKER = r"""
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
typedef uint32_t U;
typedef struct { char key[24]; U word, group, lemma, reading, hash, direct; } Row;
typedef struct { U tree, group, word, lemma, reading; } Entry;
typedef struct { U index, names[4]; } Group;
typedef struct { U hash, id; } Slot;
typedef struct {
    const char *source;
    const U *offset;
    U *mapped, *hot;
    char *pool;
    U length, mask;
} Pool;
static U find(const char *s, Pool *p) {
    U h = 0;
    while (*s) h = h * 31 + (unsigned char)*s++;
    return h & p->mask;
}
static U intern(Pool *p, U id) {
    if (p->mapped[id]) return p->mapped[id]-1;
    const char *s = p->source + p->offset[id];
    for (U j = find(s,p); p->hot[j]; j = (j+1)&p->mask) {
        if (!strcmp(s,p->pool + p->hot[j]-1)) {
            p->mapped[id] = p->hot[j];
            return p->mapped[id]-1;
        }
    }
    U start = p->length, len = strlen(s)+1;
    memcpy(p->pool + start, s, len);
    p->length += len;
    p->mapped[id] = start+1;
    return start;
}
U pack(U n, U first, U nstrings, U nhot, U length, U coldsize,
       const Row *rows, const unsigned char *skip, const char *source, const U *offset,
       const U *hotstrings, Group *groups, U *tags, U *direct, Slot *cold,
       Entry *entries, char *pool) {
    U capacity = 2;
    while (capacity < nhot*2) capacity <<= 1;
    Pool p = {source,offset,calloc(nstrings,sizeof(U)),calloc(capacity,sizeof(U)),
              pool,length,capacity-1};
    if (!p.mapped || !p.hot) { free(p.mapped); free(p.hot); return 0; }
    for (U i=0; i<nhot; i++) {
        U j = find(pool+hotstrings[i],&p);
        while (p.hot[j]) j = (j+1)&p.mask;
        p.hot[j] = hotstrings[i]+1;
    }
    U id = first;
    for (U i=0; i<n; i++) {
        if (skip[i]) continue;
        const Row *r = rows+i;
        Entry *e = entries+id;
        e->word = intern(&p,r->word);
        Group *g = groups+r->group;
        if (g->index & 0x80000000u) {
            g->index &= 0x7fffffffu;
            for (U k=0; k<4; k++) tags[8*g->index+k] = intern(&p,g->names[k]);
        }
        e->group = g->index;
        e->lemma = intern(&p,r->lemma);
        e->reading = intern(&p,r->reading);
        if (r->direct) direct[r->direct] = id;
        else {
            U j = r->hash & (coldsize-1);
            while (cold[j].id) j = (j+1)&(coldsize-1);
            cold[j] = (Slot){r->hash,id};
        }
        id++;
    }
    free(p.mapped);
    free(p.hot);
    return id==n+3 ? p.length : 0;
}
"""


def setup(root, src, sizes):
    subprocess.run(['cc', '-O3', '-std=c17', '-fPIC', '-shared', '-x', 'c', '-',
                    '-o', root / 'fasttags.so'], input=PACKER.encode(), check=True)
    for size in sizes:
        build(root, src, size)


class Suffix:
    def __init__(self, root, size):
        directory = root / f'tagcache-{size}'
        self.meta = json.loads((directory / 'meta.json').read_text())
        self.rows = np.memmap(directory / 'rows', mode='r', dtype=ROW, shape=(size,))
        self.pool = np.memmap(directory / 'pool', mode='r', dtype='u1')
        self.offsets = np.memmap(directory / 'offsets', mode='r', dtype='<u4')
        self.pack = ctypes.CDLL(str((root / 'fasttags.so').resolve())).pack
        self.pack.argtypes = [ctypes.c_uint32]*6 + [ctypes.c_void_p]*11
        self.pack.restype = ctypes.c_uint32

    def dictionary(self, docs):
        # Every surface used for a context feature is present in train.
        wanted = np.array([s.encode() for s in {s for doc in docs for s, _ in doc}
                           if len(s.encode()) <= 24], dtype='S24')
        words = self.rows['word']
        ix = np.searchsorted(words, wanted).clip(max=len(words)-1)
        self.skip = np.zeros(len(words), dtype='u1')
        self.skip[ix[words[ix] == wanted]] = 1
        stem_ids = set(self.meta['stems'])
        self.skip[self.meta['stems']] = 1
        vocab, stems = {}, {}
        pool = memoryview(self.pool)
        offsets = memoryview(self.offsets)

        def text(i):
            start = offsets[i]
            end = offsets[i+1] if i+1 < len(offsets) else len(pool)
            return bytes(pool[start:end-1]).decode()

        ix = np.flatnonzero(self.skip)
        fields = self.rows['fields'][ix].tolist()
        for i, (word, g, lemma, yomi, _, _) in zip(ix, fields, strict=True):
            key = text(word)
            vocab[key] = (*self.meta['groups'][g], text(lemma), text(yomi))
            if i in stem_ids:
                stems[key] = vocab[key]
        return vocab, stems

    def emit(self, first, groups, groupbuf, parts, direct, cold, features, pool, offsets):
        # Discover the first appearance of each cold group, after all hot groups.
        if first != 3 + int(self.skip.sum()):
            raise ValueError('Unexpected hot dictionary size')
        names = self.meta['names']
        mapping = np.zeros((len(names), 5), dtype='<u4')
        mapping[:, 1:] = names
        order = np.full(len(names)+1, len(self.rows), dtype='<u4')
        gids = self.rows['fields'][:, 1].copy()
        gids[self.skip != 0] = len(names)
        np.minimum.at(order, gids, np.arange(len(self.rows), dtype='<u4'))
        for i in np.argsort(order[:-1]):
            if order[i] == len(self.rows):
                break
            group = tuple(self.meta['groups'][i])
            if group in groups:
                mapping[i, 0] = groups[group]
            else:
                mapping[i, 0] = len(groups) | 0x80000000
                groups[group] = len(groups)
                groupbuf.extend(struct.pack('<8I', 0, 0, 0, 0, *parts(group)))
        start = len(pool)
        pool.extend(bytes(len(self.pool)))
        hot = np.fromiter(offsets.values(), dtype='<u4')
        buffers = (self.rows, self.skip, self.pool, self.offsets, hot, mapping,
                   *(np.frombuffer(b, dtype='u1') for b in (groupbuf, direct, cold, features, pool)))
        size = self.pack(len(self.rows), first, len(self.offsets), len(hot), start, len(cold)//8,
                         *(a.ctypes.data for a in buffers))
        del buffers
        if not start <= size <= len(pool):
            raise ValueError('Cold serialization failed')
        del pool[size:]


def tags(root, src, size, train, dest):
    path = src / 'tags/train.py'
    source = path.read_bytes()
    if hashlib.sha256(source).hexdigest() != SHA:
        raise ValueError('Unexpected HTAG trainer')
    suffix = Suffix(root, size)
    # Retain the full base count for alternate tree leaves and formatted line offsets.
    # Word IDs used by training are all in the hot prefix and do not change.
    code = source.decode().split("if __name__==")[0]
    code = code.replace('vocab,stems=read_dictionary(args.dict)', 'vocab,stems=suffix.dictionary(train)')
    code = code.replace('len(keys)+3', 'args.total+3')
    code = code.replace('coldcount=sum(not (len(s)==1 and len(s.encode())==3) for s in keys)-freqcount',
                        'coldcount=suffix.meta["non_direct"]-freqcount')
    code = code.replace('    info=(len(features)', '''    suffix.emit(first_cold,groups,groupbuf,parts,direct,cold,features,pool,offsets)
    info=(len(features)''')
    ns = {'suffix': suffix}
    exec(compile(code, str(path), 'exec'), ns)
    ns.update(corpus=sentences, trace=lambda *args: None)
    try:
        ns['compile_model'](argparse.Namespace(train=train, total=size, out=dest / 'tags.bin',
                                              gain=0.9, depth=16))
    finally:
        ns.clear()
