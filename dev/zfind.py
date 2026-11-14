"""Find text in a story file, e.g. to check exact whitespace that dfrotz trims.

  python3 dev/zfind.py ZORK1.DAT " is: "

Decodes a z-string at every address and prints each distinct one that contains
the substring, as a Python repr.
"""
import sys, runpy
sys.argv = [sys.argv[0], sys.argv[1], "--none", *sys.argv[2:]]
needle = sys.argv[3]
import os
g = runpy.run_path(os.path.join(os.path.dirname(os.path.abspath(__file__)), "ztree.py"), run_name="ztree")
data, zstr = g["data"], g["zstr"]
seen = set()
for a in range(0x40, len(data) - 2):
    try:
        s = zstr(a)
    except Exception:
        continue
    if needle in s and s not in seen:
        seen.add(s); print(hex(a), repr(s))
