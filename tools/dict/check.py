#!/usr/bin/env python3
"""Checks a StarDict dictionary the way KoLib reads it: its words in order (stardict's order: letters A to Z as small
ones first, then byte by byte), the forms that point at them, and entries read straight out of the .dict.dz by its
chunks, without unpacking the whole of it. Prints a SUMMARY line, then how a few words read.
Usage: check.py <folder> <label> [words...]"""
import os, random, re, struct, sys, zlib

folder, label, words = sys.argv[1], sys.argv[2], sys.argv[3:]


def folded(b):
    return bytes(c + 32 if 65 <= c <= 90 else c for c in b)


def order(a, b):
    fa, fb = folded(a), folded(b)
    if fa != fb:
        return -1 if fa < fb else 1
    return 0 if a == b else (-1 if a < b else 1)


files = {}
for root, _, names in os.walk(folder):
    for n in names:
        files[n] = os.path.join(root, n)
ifo = next(p for n, p in files.items() if n.endswith(".ifo"))
base = ifo[:-4]
info = dict(l.split("=", 1) for l in open(ifo, encoding="utf-8").read().splitlines()[1:] if "=" in l)
bits = 64 if info.get("idxoffsetbits") == "64" else 32
idx = open(base + ".idx", "rb").read()
entries = []
i = 0
while i < len(idx):
    j = idx.index(b"\0", i)
    w = idx[i:j]
    i = j + 1
    if bits == 64:
        o, s = struct.unpack(">QI", idx[i:i + 12]); i += 12
    else:
        o, s = struct.unpack(">II", idx[i:i + 8]); i += 8
    entries.append((w, o, s))
syn = []
if os.path.exists(base + ".syn"):
    data = open(base + ".syn", "rb").read()
    i = 0
    while i < len(data):
        j = data.index(b"\0", i)
        syn.append((data[i:j], struct.unpack(">I", data[j + 1:j + 5])[0]))
        i = j + 5
idx_out = sum(1 for k in range(len(entries) - 1) if order(entries[k][0], entries[k + 1][0]) > 0)
idx_bytes_out = sum(1 for k in range(len(entries) - 1) if entries[k][0] > entries[k + 1][0])
syn_out = sum(1 for k in range(len(syn) - 1) if order(syn[k][0], syn[k + 1][0]) > 0)
syn_bad = sum(1 for _, t in syn if t >= len(entries))
longest_word = max(len(e[0]) for e in entries)
longest = max(e[2] for e in entries)

# The .dict.dz: its chunks, each unpacked by itself.
dz = base + ".dict.dz"
raw = open(dz, "rb").read() if os.path.exists(dz) else None
plain = None if raw else open(base + ".dict", "rb").read()
chunk, sizes, start = 0, [], 0
if raw:
    flg = raw[3]
    pos = 10
    assert flg & 4, "no extra field"
    xlen = struct.unpack("<H", raw[pos:pos + 2])[0]
    extra = raw[pos + 2:pos + 2 + xlen]
    pos += 2 + xlen
    k = 0
    while k < len(extra):
        si, ln = extra[k:k + 2], struct.unpack("<H", extra[k + 2:k + 4])[0]
        if si == b"RA":
            ver, chunk, count = struct.unpack("<HHH", extra[k + 4:k + 10])
            sizes = list(struct.unpack("<%dH" % count, extra[k + 10:k + 10 + 2 * count]))
        k += 4 + ln
    if flg & 8:
        pos = raw.index(b"\0", pos) + 1
    if flg & 16:
        pos = raw.index(b"\0", pos) + 1
    if flg & 2:
        pos += 2
    start = pos
    starts = [start]
    for s in sizes:
        starts.append(starts[-1] + s)
cache = {}


def chunk_at(n):
    if n not in cache:
        cache[n] = zlib.decompressobj(-15).decompress(raw[starts[n]:starts[n + 1]])
    return cache[n]


def read(o, s):
    if plain is not None:
        return plain[o:o + s]
    out = b""
    for n in range(o // chunk, (o + s - 1) // chunk + 1):
        out += chunk_at(n)
    first = (o // chunk) * chunk
    return out[o - first:o - first + s]


def find(word):
    w = word.encode()
    lo, hi = 0, len(entries)
    while lo < hi:
        mid = (lo + hi) // 2
        if order(entries[mid][0], w) < 0:
            lo = mid + 1
        else:
            hi = mid
    got = []
    while lo < len(entries) and entries[lo][0] == w:
        got.append(lo)
        lo += 1
    return got


def find_syn(word):
    w = word.encode()
    lo, hi = 0, len(syn)
    while lo < hi:
        mid = (lo + hi) // 2
        if order(syn[mid][0], w) < 0:
            lo = mid + 1
        else:
            hi = mid
    got = []
    while lo < len(syn) and syn[lo][0] == w:
        got.append(syn[lo][1])
        lo += 1
    return got


# How entries are laid out, from some at random.
random.seed(1)
sample = random.sample(range(len(entries)), min(300, len(entries)))
shapes = {"h4": 0, "ol": 0, "li": 0, "headword": 0, "section": 0}
heads = {}
for n in sample:
    html = read(entries[n][1], entries[n][2]).decode("utf-8", "replace")
    for key, pat in (("h4", "<h4"), ("ol", "<ol"), ("li", "<li"), ("headword", "headword-line"), ("section", "<section")):
        if pat in html:
            shapes[key] += 1
    m = re.search(r"<h4[^>]*>(.*?)</h4>", html)
    if m:
        heads[m.group(1)] = heads.get(m.group(1), 0) + 1
top = sorted(heads.items(), key=lambda kv: -kv[1])[:12]
print("SUMMARY %s words=%s syn=%s bits=%d idx=%d syn=%d idx_out=%d idx_bytes_out=%d syn_out=%d syn_bad=%d longest_word=%d longest=%d chunk=%d chunks=%d type=%s shapes=%s" % (
    label, info.get("wordcount"), info.get("synwordcount"), bits, len(entries), len(syn), idx_out, idx_bytes_out, syn_out, syn_bad,
    longest_word, longest, chunk, len(sizes), info.get("sametypesequence"), shapes))
print("HEADS %s %s" % (label, top))
print("IFO %s %s" % (label, {k: v for k, v in info.items() if k in ("bookname", "description", "date", "lang", "author")}))
for word in words:
    own = find(word)
    forms = find_syn(word)
    print("WORD %s %r own=%s syn=%s" % (label, word, [entries[n][0].decode() for n in own], [entries[t][0].decode() for t in forms]))
    for n in (own + forms)[:2]:
        html = read(entries[n][1], entries[n][2]).decode("utf-8", "replace")
        print("  HTML %s" % html[:700].replace("\n", " "))
