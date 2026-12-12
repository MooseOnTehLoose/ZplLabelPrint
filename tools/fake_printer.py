#!/usr/bin/env python3
"""A fake ZPL printer on port 9100, for testing the app in the emulator.

Each connection is saved to OUTDIR/job-NNN.zpl. A ~HI query gets a
WHTP203e-like reply. The emulator reaches this PC at 10.0.2.2.

    python3 tools/fake_printer.py [OUTDIR] [PORT] [DOTS_PER_MM] [TSPL_MODEL]

DOTS_PER_MM is what ~HI reports: 8 (203 dpi, the default), 12 (300 dpi)
or 24 (600 dpi).

With TSPL_MODEL it plays a TSPL printer instead, as the Phomemo D530 Pro
does: ~HI gets "Cmd error:~HI", ~HS no answer, and TSPL's model query ~!T
gets TSPL_MODEL (such as "D530 PRO"), or "Cmd error:~!T" if it's "-".

~HS gets the real WHTP203e's status reply. To make the printer report a
problem, write any of these words to OUTDIR/status.txt (read on each query):
paper_out, paused, head_open, too_hot.
"""
import os
import socket
import sys
import threading

OUTDIR = sys.argv[1] if len(sys.argv) > 1 else "captured"
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 9100
DPMM = int(sys.argv[3]) if len(sys.argv) > 3 else 8
TSPL_MODEL = sys.argv[4] if len(sys.argv) > 4 else None
HI_REPLY = f"\x02WHTP203e-FAKE,V1.0,{DPMM},8192KB\x03".encode("ascii")

os.makedirs(OUTDIR, exist_ok=True)
STATUS_FILE = os.path.join(OUTDIR, "status.txt")


def hs_reply():
    """The WHTP203e's ~HS reply, with flags set from status.txt."""
    try:
        words = open(STATUS_FILE).read().split()
    except OSError:
        words = []
    a = "150,0,0,1215,000,0,0,0,000,0,0,0".split(",")
    b = "000,0,0,0,0,2,0,0,00000000,1,000".split(",")
    if "paper_out" in words: a[1] = "1"
    if "paused" in words: a[2] = "1"
    if "too_hot" in words: a[11] = "1"
    if "head_open" in words: b[2] = "1"
    return (f"\x02{','.join(a)}\x03\r\n\x02{','.join(b)}\x03\r\n\x028888,0\x03\r\n").encode("ascii")
lock = threading.Lock()
counter = [0]


def handle(conn, addr):
    data = bytearray()
    conn.settimeout(15)
    answered = False
    try:
        while True:
            chunk = conn.recv(65536)
            if not chunk:
                break
            data += chunk
            if TSPL_MODEL is not None:
                if not answered and b"~HI" in data:
                    conn.sendall(b"Cmd error:~HI\r\n")
                    answered = True
                if not answered and b"~!T" in data:
                    reply = "Cmd error:~!T" if TSPL_MODEL == "-" else TSPL_MODEL
                    conn.sendall(reply.encode("ascii") + b"\r\n")
                    answered = True
                continue
            if not answered and b"~HI" in data:
                conn.sendall(HI_REPLY)
                answered = True
            if not answered and b"~HS" in data:
                conn.sendall(hs_reply())
                answered = True
    except socket.timeout:
        pass
    finally:
        conn.close()
    if not data:
        print(f"{addr[0]}: connected and closed (reachability probe)", flush=True)
        return
    if data.strip() in (b"~HI", b"~HS", b"~!T"):
        print(f"{addr[0]}: {data.strip().decode()} query answered", flush=True)
        return
    with lock:
        counter[0] += 1
        path = os.path.join(OUTDIR, f"job-{counter[0]:03d}.zpl")
    with open(path, "wb") as f:
        f.write(data)
    print(f"{addr[0]}: {len(data)} bytes -> {path}", flush=True)


def main():
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", PORT))
    srv.listen()
    print(f"Fake printer listening on port {PORT}, saving to {OUTDIR}/", flush=True)
    while True:
        conn, addr = srv.accept()
        threading.Thread(target=handle, args=(conn, addr), daemon=True).start()


if __name__ == "__main__":
    main()
