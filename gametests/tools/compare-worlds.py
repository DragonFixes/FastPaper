"""Compares the chunks of two worlds generated from the same seed.

usage: python compare-worlds.py <region folder A> <region folder B> [--show N]

Every chunk that is full in both worlds is compared by content: blocks, biomes, light, heightmaps, block
entities, structures, scheduled ticks and post-processing marks. Palette order and unused palette entries do not
matter. Values that depend on when a chunk was saved are left out. Exit code: 0 same, 1 different, 2 nothing compared.
"""
import argparse, gzip, os, struct, sys, zlib
from collections import Counter

IGNORED = {"LastUpdate", "InhabitedTime"}


class Reader:
    def __init__(self, data):
        self.d, self.i = data, 0

    def num(self, fmt, size):
        v = struct.unpack_from(fmt, self.d, self.i)[0]
        self.i += size
        return v

    def text(self):
        n = self.num(">H", 2)
        v = self.d[self.i:self.i + n]
        self.i += n
        return v.decode("utf-8", "surrogatepass") if b"\xc0\x80" not in v else repr(v)

    def array(self, code, size):
        n = self.num(">i", 4)
        v = struct.unpack_from(">%d%s" % (n, code), self.d, self.i)
        self.i += n * size
        return v

    def value(self, t):
        if t == 1: return self.num(">b", 1)
        if t == 2: return self.num(">h", 2)
        if t == 3: return self.num(">i", 4)
        if t == 4: return self.num(">q", 8)
        if t == 5: return self.num(">f", 4)
        if t == 6: return self.num(">d", 8)
        if t == 7: return self.array("b", 1)
        if t == 8: return self.text()
        if t == 9:
            e, n = self.num(">b", 1), self.num(">i", 4)
            return [self.value(e) for _ in range(n)]
        if t == 10:
            o = {}
            while True:
                e = self.num(">b", 1)
                if e == 0:
                    return o
                k = self.text()
                o[k] = self.value(e)
        if t == 11: return self.array("i", 4)
        if t == 12: return self.array("q", 8)
        raise ValueError("tag %d" % t)


def freeze(v):
    if isinstance(v, dict): return tuple(sorted((k, freeze(x)) for k, x in v.items()))
    if isinstance(v, (list, tuple)): return tuple(freeze(x) for x in v)
    return v


def unpack(container, size, min_bits):
    palette = [freeze(p) for p in container["palette"]]
    data = container.get("data")
    if not data:
        return (palette[0],) * size
    bits = max(min_bits, (len(palette) - 1).bit_length())
    per, mask, out = 64 // bits, (1 << bits) - 1, []
    for word in data:
        word &= (1 << 64) - 1
        for _ in range(per):
            out.append(palette[word & mask])
            word >>= bits
    return tuple(out[:size])


def normal(chunk):
    out = {}
    for k, v in chunk.items():
        if k in IGNORED: continue
        if k == "sections":
            for s in v:
                y = s["Y"]
                for name, x in s.items():
                    if name == "block_states": x = unpack(x, 4096, 4)
                    elif name == "biomes": x = unpack(x, 64, 1)
                    else: x = freeze(x)
                    out["%s@%d" % (name, y)] = x
        elif k in ("block_entities", "block_ticks", "fluid_ticks"):
            out[k] = tuple(sorted((freeze(x) for x in v), key=repr))
        elif k == "PostProcessing":
            out[k] = tuple(tuple(sorted(x)) for x in v)
        else:
            out[k] = freeze(v)
    return out


def chunks(path):
    with open(path, "rb") as f:
        raw = f.read()
    for i in range(1024 if len(raw) >= 8192 else 0):
        loc = struct.unpack_from(">I", raw, i * 4)[0]
        if not loc: continue
        at = (loc >> 8) * 4096
        n, kind = struct.unpack_from(">IB", raw, at)
        body = raw[at + 5:at + 4 + n]
        body = {1: gzip.decompress, 2: zlib.decompress, 3: bytes}[kind](body)
        r = Reader(body)
        r.num(">b", 1); r.text()
        yield i, r.value(10)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("a"); p.add_argument("b"); p.add_argument("--show", type=int, default=15)
    o = p.parse_args()
    same = diff = skipped = 0
    kinds, shown = Counter(), 0
    for name in sorted(set(os.listdir(o.a)) & set(os.listdir(o.b))):
        if not name.endswith(".mca"): continue
        left = dict(chunks(os.path.join(o.a, name)))
        for i, cb in chunks(os.path.join(o.b, name)):
            ca = left.get(i)
            if ca is None or any(not c.get("Status", "").endswith("full") for c in (ca, cb)):
                skipped += 1; continue
            na, nb = normal(ca), normal(cb)
            bad = [k for k in sorted(set(na) | set(nb)) if na.get(k) != nb.get(k)]
            if not bad:
                same += 1; continue
            diff += 1
            kinds.update(k.split("@")[0] for k in bad)
            if shown < o.show:
                shown += 1
                print("chunk %d %d: %s" % (cb["xPos"], cb["zPos"], ", ".join(bad[:8])))
                for k in bad:
                    if k.startswith("block_states") and k in na and k in nb:
                        j = next(j for j in range(4096) if na[k][j] != nb[k][j])
                        print("   %s index %d: %s -> %s" % (k, j, na[k][j], nb[k][j])); break
    print("same %d, different %d, skipped %d" % (same, diff, skipped))
    if kinds: print("differences by kind:", dict(kinds))
    return 1 if diff else 0 if same else 2


if __name__ == "__main__":
    sys.exit(main())
