#!/usr/bin/env python3
"""A fake ZPL printer on port 9100, for testing the app in the emulator.

Each connection is saved to OUTDIR/job-NNN.zpl. A ~HI query gets a
WHTP203e-like reply. The emulator reaches this PC at 10.0.2.2.

    python3 tools/fake_printer.py [OUTDIR] [PORT] [DOTS_PER_MM]

DOTS_PER_MM is what ~HI reports: 8 (203 dpi, the default), 12 (300 dpi)
or 24 (600 dpi).
"""
import os
import socket
import sys
import threading

OUTDIR = sys.argv[1] if len(sys.argv) > 1 else "captured"
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 9100
DPMM = int(sys.argv[3]) if len(sys.argv) > 3 else 8
HI_REPLY = f"\x02WHTP203e-FAKE,V1.0,{DPMM},8192KB\x03".encode("ascii")

os.makedirs(OUTDIR, exist_ok=True)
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
            if not answered and b"~HI" in data:
                conn.sendall(HI_REPLY)
                answered = True
    except socket.timeout:
        pass
    finally:
        conn.close()
    if not data:
        print(f"{addr[0]}: connected and closed (reachability probe)", flush=True)
        return
    if data.strip() == b"~HI":
        print(f"{addr[0]}: ~HI query answered", flush=True)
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
