"""Read the object tree of a v3 Z-machine story file (e.g. Zork I r88/840726).

  python3 dev/ztree.py ZORK1.DAT "Kitchen" "Living Room"   # print those subtrees
  python3 dev/ztree.py ZORK1.DAT --all                     # JSON [name, parent, sibling-index]

Children print in ZIL FIRST?/NEXT? order. This is the source of :order in
resources/1dungeon.edn.
"""
import sys

data = open(sys.argv[1], 'rb').read()
w = lambda a: (data[a] << 8) | data[a + 1]
assert data[0] == 3, "v3 only"
OBJ, ABBR = w(0x0A), w(0x18)
A = ["abcdefghijklmnopqrstuvwxyz", "ABCDEFGHIJKLMNOPQRSTUVWXYZ", " \n0123456789.,!?_#'\"/\\-:()"]

def zstr(addr, abbrev=True):
    zs = []
    while True:
        word = w(addr); addr += 2
        zs += [(word >> 10) & 31, (word >> 5) & 31, word & 31]
        if word & 0x8000:
            break
    out, alpha, i = [], 0, 0
    while i < len(zs):
        c = zs[i]
        if c == 0:
            out.append(' ')
        elif c in (1, 2, 3) and abbrev:
            i += 1
            out.append(zstr(w(ABBR + 2 * (32 * (c - 1) + zs[i])) * 2, False))
        elif c in (4, 5):
            alpha = c - 3; i += 1; continue
        elif alpha == 2 and c == 6:
            out.append(chr((zs[i + 1] << 5) | zs[i + 2])); i += 2
        else:
            out.append(A[alpha][c - 6])
        alpha = 0; i += 1
    return ''.join(out)

def obj(n):
    e = OBJ + 62 + 9 * (n - 1)
    return data[e + 4], data[e + 5], data[e + 6], w(e + 7)

def name(n):
    p = obj(n)[3]
    return zstr(p + 1) if data[p] else f"#{n}"

def children(n):
    c = obj(n)[2]
    while c:
        yield c
        c = obj(c)[1]

def show(n, depth=0):
    print("  " * depth + f"[{n}] {name(n)}")
    for c in children(n):
        show(c, depth + 1)

def count():
    """Object table ends where the lowest property table begins."""
    first_props = min(obj(n)[3] for n in range(1, 30))
    return (first_props - (OBJ + 62)) // 9

if sys.argv[2:] == ["--all"]:
    import json
    rows = []
    for n in range(1, count() + 1):
        parent = obj(n)[0]
        if parent:
            rows.append([name(n), name(parent), list(children(parent)).index(n)])
    print(json.dumps(rows))
else:
    for n in range(1, count() + 1):
        if name(n) in sys.argv[2:]:
            show(n)
