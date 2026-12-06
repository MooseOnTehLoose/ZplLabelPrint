#!/usr/bin/env python3
"""Decodes the ^GFA labels in a ZPL job to PNGs (one per ^XA...^XZ label).

Images are shown as the bitmap was sent (before the printer's ^POI flip).

    python3 tools/zpl2png.py job-001.zpl [OUTDIR] [DPI]
"""
import os
import re
import sys

from PIL import Image


def count_of(c):
    if "G" <= c <= "Y":
        return ord(c) - ord("F")
    if "g" <= c <= "y":
        return (ord(c) - ord("f")) * 20
    if c == "z":
        return 400
    return 0


def decode_gfa(total, bpr, payload):
    """Expands ZPL ASCII-compressed hex into rows of bytes."""
    hexw = bpr * 2
    rows = []
    row = []
    n = 0

    def end_row(fill):
        nonlocal row
        row += [fill] * (hexw - len(row))
        rows.append("".join(row))
        row = []

    for c in payload:
        if c in "\r\n ":
            continue
        k = count_of(c)
        if k:
            n += k
            continue
        if c == ",":
            end_row("0")
        elif c == "!":
            end_row("F")
        elif c == ":":
            if row:
                end_row("0")
            rows.append(rows[-1] if rows else "0" * hexw)
        elif c in "0123456789ABCDEFabcdef":
            row += [c.upper()] * (n or 1)
            n = 0
            if len(row) >= hexw:
                rows.append("".join(row[:hexw]))
                row = row[hexw:]
        else:
            raise ValueError(f"unexpected character {c!r}")
    if row:
        end_row("0")
    height = total // bpr
    if len(rows) != height:
        print(f"  warning: decoded {len(rows)} rows, header says {height}", file=sys.stderr)
    return [bytes.fromhex(r) for r in rows]


def main():
    path = sys.argv[1]
    outdir = sys.argv[2] if len(sys.argv) > 2 else os.path.dirname(path) or "."
    dpi = int(sys.argv[3]) if len(sys.argv) > 3 else 203
    text = open(path, "rb").read().decode("ascii", "replace")
    base = os.path.splitext(os.path.basename(path))[0]
    header = text.split("^XA", 1)[0].strip().replace("\n", " ")
    print(f"{path}: job header: {header}")
    for i, label in enumerate(re.findall(r"\^XA(.*?)\^XZ", text, re.S), 1):
        cmds = " ".join(re.findall(r"\^(?:PO|PW|MN|MT|PQ|LH|LT|LL)[^\^\n]*", label))
        m = re.search(r"\^GFA,(\d+),(\d+),(\d+),(.*?)\^FS", label, re.S)
        if not m:
            print(f"  label {i}: no ^GFA ({cmds})")
            continue
        total, bpr = int(m.group(1)), int(m.group(3))
        rows = decode_gfa(total, bpr, m.group(4))
        w, h = bpr * 8, len(rows)
        img = Image.frombytes("1", (w, h), b"".join(rows))
        img = Image.eval(img.convert("L"), lambda v: 255 - v)  # set bit = black
        out = os.path.join(outdir, f"{base}-label{i}.png")
        img.save(out)
        ink = sum(bin(b).count("1") for r in rows for b in r) / (w * h)
        bbox = Image.eval(img, lambda v: 255 - v).getbbox()
        print(f"  label {i}: {w}x{h} ({w/dpi:.2f}x{h/dpi:.2f} in at {dpi} dpi), ink {ink:.1%}, "
              f"content box {bbox} -> {out}\n    {cmds}")


if __name__ == "__main__":
    main()
