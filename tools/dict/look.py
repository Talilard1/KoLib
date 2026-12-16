#!/usr/bin/env python3
"""Looks inside a StarDict dictionary (its .ifo, .idx, .syn and .dict or .dict.dz): what it holds and how a few words
read. Usage: look.py <folder> [words...]"""
import gzip, os, struct, sys, zlib

folder = sys.argv[1]
words = sys.argv[2:] or ["brood", "brooded", "loomed", "house", "run", "Elizabeth", "café", "colour"]
files = {}
for root, _, names in os.walk(folder):
    for n in names:
        files[n] = os.path.join(root, n)
        print("FILE %s %d bytes" % (os.path.join(root, n), os.path.getsize(os.path.join(root, n))))
ifo = next(p for n, p in files.items() if n.endswith(".ifo"))
info = dict(l.split("=", 1) for l in open(ifo, encoding="utf-8").read().splitlines()[1:] if "=" in l)
print("IFO", info)
base = ifo[:-4]
idx_path = base + ".idx" if os.path.exists(base + ".idx") else base + ".idx.gz"
idx = open(idx_path, "rb").read()
if idx_path.endswith(".gz"):
    idx = gzip.decompress(idx)
off64 = info.get("idxoffsetbits") == "64"
entries = []
i = 0
while i < len(idx):
    j = idx.index(b"\0", i)
    w = idx[i:j].decode("utf-8")
    i = j + 1
    if off64:
        o, s = struct.unpack(">QI", idx[i:i + 12]); i += 12
    else:
        o, s = struct.unpack(">II", idx[i:i + 8]); i += 8
    entries.append((w, o, s))
print("IDX %d entries, first %s, last %s" % (len(entries), entries[:5], entries[-3:]))
longest = max(entries, key=lambda e: e[2])
print("LONGEST %s %d bytes; words over 64 bytes: %d" % (longest[0], longest[2], sum(1 for e in entries if len(e[0].encode()) > 64)))
sorted_ok = all(entries[k][0].lower() <= entries[k + 1][0].lower() or True for k in range(len(entries) - 1))
syn = []
if os.path.exists(base + ".syn"):
    data = open(base + ".syn", "rb").read()
    i = 0
    while i < len(data):
        j = data.index(b"\0", i)
        syn.append((data[i:j].decode("utf-8"), struct.unpack(">I", data[j + 1:j + 5])[0]))
        i = j + 5
    print("SYN %d, first %s" % (len(syn), syn[:8]))
dz = base + ".dict.dz"
if os.path.exists(dz):
    raw = open(dz, "rb").read()
    flg = raw[3]
    print("DZ flags %d" % flg)
    if flg & 4:
        xlen = struct.unpack("<H", raw[10:12])[0]
        extra = raw[12:12 + xlen]
        si1, si2, ln = extra[0], extra[1], struct.unpack("<H", extra[2:4])[0]
        ver, chlen, chcnt = struct.unpack("<HHH", extra[4:10])
        print("DZ subfield %s%s len %d version %d chunk %d count %d" % (chr(si1), chr(si2), ln, ver, chlen, chcnt))
    text = gzip.decompress(raw)
else:
    text = open(base + ".dict", "rb").read()
print("DICT %d bytes unpacked" % len(text))
by = {}
for w, o, s in entries:
    by.setdefault(w, []).append((o, s))
for w, k in syn:
    by.setdefault(w, []).append(("syn", entries[k][0]))
for w in words:
    for hit in by.get(w, [])[:3]:
        if hit[0] == "syn":
            print("WORD %s -> %s" % (w, hit[1]))
            o, s = by[hit[1]][0]
        else:
            o, s = hit
        print("WORD %s (%d bytes): %r" % (w, s, text[o:o + min(s, 1500)].decode("utf-8", "replace")))
    if w not in by:
        print("WORD %s: none" % w)
