#!/usr/bin/env python3
# Makes the small "guesser part" of a Qwen 3.5 model, as KoLib does on the phone: the one layer a model was trained
# with to guess its next tokens (its multi-token prediction layer), taken out of a GGUF file that has it (one made with
# it, on Hugging Face) without downloading the rest, and written as a small GGUF file of its own. llama.cpp reads it
# beside a model file of the same size made without that layer, as if it were part of it.
#
#   guesser-part.py <url or file of a GGUF with the layer> [<part to write>]
#
# Without a part to write, it only says what the file is and what its last layer holds.
# The layer's own copies of the words' table and of the last step to words (as big as the model's own, which it uses
# in their place) are left out.
# Prints what kind of model it is, its layers and width, the tensors taken, their size, and the SHA-256 of their bytes
# one after another (in the order they lie in the file): KoLib checks that once it has downloaded them.
# Only the Python standard library is used.
import hashlib
import struct
import sys
import urllib.request

ALIGN = 32
# Each kind of ggml tensor's block: how many numbers, and how many bytes.
BLOCKS = {
    0: (1, 4), 1: (1, 2), 2: (32, 18), 3: (32, 20), 6: (32, 22), 7: (32, 24), 8: (32, 34), 9: (32, 36),
    10: (256, 84), 11: (256, 110), 12: (256, 144), 13: (256, 176), 14: (256, 210), 15: (256, 292),
    24: (1, 1), 25: (1, 2), 26: (1, 4), 27: (1, 8), 28: (1, 8), 30: (1, 2),
}


class Source:
    """A file, or a URL read a range at a time."""

    def __init__(self, where):
        self.where = where
        self.local = not where.startswith("http")
        self.cache = b""
        self.cache_from = 0

    def read(self, at, n):
        if self.local:
            with open(self.where, "rb") as f:
                f.seek(at)
                return f.read(n)
        req = urllib.request.Request(self.where, headers={"Range": "bytes=%d-%d" % (at, at + n - 1),
                                                          "User-Agent": "kolib-guesser-part"})
        with urllib.request.urlopen(req, timeout=120) as r:
            data = r.read()
        if len(data) != n:
            raise IOError("asked for %d bytes at %d, got %d" % (n, at, len(data)))
        return data


class Reader:
    """Reads a GGUF header from the start of a source, fetching more as it needs it."""

    def __init__(self, src):
        self.src = src
        self.buf = b""
        self.pos = 0

    def need(self, n):
        while self.pos + n > len(self.buf):
            more = max(1 << 20, self.pos + n - len(self.buf))
            self.buf += self.src.read(len(self.buf), more)

    def take(self, fmt):
        size = struct.calcsize(fmt)
        self.need(size)
        v = struct.unpack_from(fmt, self.buf, self.pos)
        self.pos += size
        return v[0] if len(v) == 1 else v

    def string(self):
        n = self.take("<Q")
        self.need(n)
        s = self.buf[self.pos:self.pos + n].decode("utf-8")
        self.pos += n
        return s

    def value(self, t):
        simple = {0: "<B", 1: "<b", 2: "<H", 3: "<h", 4: "<I", 5: "<i", 6: "<f", 7: "<?", 10: "<Q", 11: "<q", 12: "<d"}
        if t in simple:
            return self.take(simple[t])
        if t == 8:
            return self.string()
        if t == 9:
            it = self.take("<I")
            n = self.take("<Q")
            return [self.value(it) for _ in range(n)]
        raise ValueError("unknown value type %d" % t)


def header(src):
    r = Reader(src)
    if r.take("<4s") != b"GGUF":
        raise ValueError("not a GGUF file")
    version = r.take("<I")
    n_tensors = r.take("<Q")
    n_kv = r.take("<Q")
    kv = {}
    for _ in range(n_kv):
        k = r.string()
        kv[k] = r.value(r.take("<I"))
    tensors = []
    for _ in range(n_tensors):
        name = r.string()
        dims = [r.take("<Q") for _ in range(r.take("<I"))]
        kind = r.take("<I")
        offset = r.take("<Q")
        tensors.append((name, dims, kind, offset))
    align = kv.get("general.alignment", ALIGN)
    data = (r.pos + align - 1) // align * align
    return version, kv, tensors, data


def nbytes(dims, kind):
    count = 1
    for d in dims:
        count *= d
    block, size = BLOCKS[kind]
    return count // block * size


def pad(n):
    return (n + ALIGN - 1) // ALIGN * ALIGN


def gguf_string(s):
    b = s.encode("utf-8")
    return struct.pack("<Q", len(b)) + b


LEFT_OUT = ("nextn.embed_tokens.", "nextn.shared_head_head.")


def main():
    src = Source(sys.argv[1])
    out = sys.argv[2] if len(sys.argv) > 2 else None
    _, kv, tensors, data_at = header(src)
    arch = kv["general.architecture"]
    blocks = kv.get("%s.block_count" % arch, 0)
    guess_layers = kv.get("%s.nextn_predict_layers" % arch, 0)
    width = kv.get("%s.embedding_length" % arch, 0)
    layer = blocks - guess_layers  # the guessing layer comes after the model's own
    last = "blk.%d." % (blocks - 1)
    has = any(t[0] == "blk.%d.nextn.eh_proj.weight" % layer for t in tensors)
    print("FACTS arch %s, %d layers with %d guessing, width %d, %d tensors, guessing layer in it: %s"
          % (arch, blocks, guess_layers, width, len(tensors), "yes" if has else "no"))
    for name, dims, kind, _ in tensors:
        if name.startswith(last):
            print("  last layer: %s %s type %d, %d bytes" % (name, dims, kind, nbytes(dims, kind)))
    if out is None:
        return
    if guess_layers != 1 or not has:
        raise SystemExit("this file has no single guessing layer")
    prefix = "blk.%d." % layer
    taken = sorted((t for t in tensors if t[0].startswith(prefix)
                    and not any(t[0][len(prefix):].startswith(x) for x in LEFT_OUT)), key=lambda t: t[3])
    # The part's header: what it is, and its tensors at their new places.
    kvs = [
        ("general.architecture", 8, gguf_string(arch)),
        ("general.name", 8, gguf_string("KoLib guesser part")),
        ("%s.block_count" % arch, 4, struct.pack("<I", layer + 1)),
        ("%s.nextn_predict_layers" % arch, 4, struct.pack("<I", 1)),
        ("%s.embedding_length" % arch, 4, struct.pack("<I", width)),
        ("general.alignment", 4, struct.pack("<I", ALIGN)),
    ]
    head = b"GGUF" + struct.pack("<IQQ", 3, len(taken), len(kvs))
    for k, t, v in kvs:
        head += gguf_string(k) + struct.pack("<I", t) + v
    at = 0
    for name, dims, kind, _ in taken:
        head += gguf_string(name) + struct.pack("<I", len(dims)) + b"".join(struct.pack("<Q", d) for d in dims)
        head += struct.pack("<IQ", kind, at)
        at = pad(at + nbytes(dims, kind))
    head += b"\0" * (pad(len(head)) - len(head))
    sha = hashlib.sha256()
    total = 0
    with open(out, "wb") as f:
        f.write(head)
        written = 0
        for name, dims, kind, offset in taken:
            n = nbytes(dims, kind)
            print("  %s %s type %d, %d bytes" % (name, dims, kind, n))
            got = b""
            while len(got) < n:
                step = min(64 << 20, n - len(got))
                got += src.read(data_at + offset + len(got), step)
            sha.update(got)
            total += n
            f.write(got)
            written += n
            f.write(b"\0" * (pad(written) - written))
            written = pad(written)
    size = len(head) + written
    print("PART %s: %d tensors, %d bytes of tensors, file %d bytes, tensors sha256 %s"
          % (out, len(taken), total, size, sha.hexdigest()))
    with open(out, "rb") as f:
        print("PART FILE sha256 %s" % hashlib.sha256(f.read()).hexdigest())


if __name__ == "__main__":
    main()
