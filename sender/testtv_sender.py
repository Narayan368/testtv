#!/usr/bin/env python3
"""
Test TV sender (Windows). Captures the desktop with ffmpeg (gdigrab), encodes H.264,
and streams it to the Test TV Android app on the same LAN/VLAN.

Requires: Python 3.9+ and ffmpeg.exe (in PATH, or set the path in the app).

GUI:  python testtv_sender.py
CLI:  python testtv_sender.py --cli --ip 192.168.1.50 --code 1234
"""
import argparse
import json
import os
import queue
import re
import socket
import subprocess
import sys
import threading
import uuid

PORT = 50505
DISCOVERY_PORT = 50506
CFG_PATH = os.path.join(os.path.expanduser("~"), ".testtv_sender.json")


def local_mac():
    n = uuid.getnode()
    return ":".join(f"{(n >> s) & 0xFF:02X}" for s in range(40, -1, -8))


DEFAULTS = {
    "ip": "",
    "tv_mac": "7C:82:74:8D:5F:5F",  # the TV's MAC, used only to verify we reach the right device
    "my_mac": local_mac(),          # this PC's MAC, checked by the TV against its trusted list
    "res": "1280x720",
    "fps": 30,
    "bitrate": "4M",
    "ffmpeg": "ffmpeg",
    "verify_tv_mac": True,
}


def load_cfg():
    cfg = dict(DEFAULTS)
    try:
        with open(CFG_PATH, "r", encoding="utf-8") as f:
            cfg.update(json.load(f))
    except Exception:
        pass
    return cfg


def save_cfg(cfg):
    try:
        with open(CFG_PATH, "w", encoding="utf-8") as f:
            json.dump(cfg, f, indent=2)
    except Exception:
        pass


def norm_mac(s):
    return s.strip().upper().replace("-", ":")


def discover(timeout=2.0):
    """Broadcast on the local network and return [(ip, name), ...]."""
    found = {}
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.settimeout(0.5)
    try:
        s.sendto(b"TESTTV?", ("255.255.255.255", DISCOVERY_PORT))
        import time
        end = time.time() + timeout
        while time.time() < end:
            try:
                data, addr = s.recvfrom(256)
            except socket.timeout:
                continue
            txt = data.decode(errors="ignore")
            if txt.startswith("TESTTV!"):
                found[addr[0]] = txt[7:].split(";")[0]
    finally:
        s.close()
    return list(found.items())


def read_line(sock):
    buf = b""
    while len(buf) < 256:
        c = sock.recv(1)
        if not c:
            break
        if c == b"\n":
            break
        buf += c
    return buf.decode(errors="ignore").strip()


def arp_mac(ip):
    """Return the MAC the OS has cached for this IP, or None."""
    try:
        cmd = ["arp", "-a", ip] if os.name == "nt" else ["arp", "-n", ip]
        out = subprocess.run(cmd, capture_output=True, text=True, timeout=5).stdout
        m = re.search(r"([0-9a-fA-F]{2}[-:]){5}[0-9a-fA-F]{2}", out)
        return norm_mac(m.group(0)) if m else None
    except Exception:
        return None


class Session:
    def __init__(self, cfg, code, log):
        self.cfg, self.code, self.log = cfg, code, log
        self.stop_evt = threading.Event()
        self.sock = None
        self.proc = None
        self.thread = None

    def start(self):
        self.thread = threading.Thread(target=self._run, daemon=True)
        self.thread.start()

    def stop(self):
        self.stop_evt.set()
        try:
            if self.proc:
                self.proc.kill()
        except Exception:
            pass
        try:
            if self.sock:
                self.sock.close()
        except Exception:
            pass

    def alive(self):
        return self.thread is not None and self.thread.is_alive()

    def _run(self):
        cfg = self.cfg
        try:
            w, h = (int(x) for x in cfg["res"].lower().split("x"))
            fps = int(cfg["fps"])
            self.log(f"Connecting to {cfg['ip']}:{PORT} ...")
            s = socket.create_connection((cfg["ip"], PORT), timeout=8)
            self.sock = s
            s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)

            if cfg.get("verify_tv_mac", True) and cfg.get("tv_mac"):
                found = arp_mac(cfg["ip"])
                want = norm_mac(cfg["tv_mac"])
                if found and found != want:
                    raise RuntimeError(f"Device at {cfg['ip']} has MAC {found}, expected the TV {want}. Aborted.")
                if not found:
                    self.log("Warning: could not verify the TV's MAC address (continuing).")

            hello = {"mac": cfg["my_mac"], "name": socket.gethostname(), "w": w, "h": h}
            s.sendall(b"HELLO " + json.dumps(hello).encode() + b"\n")
            r = read_line(s)
            if r == "CODE?":
                if not self.code:
                    raise RuntimeError("The TV needs the 4-digit code. Type it and press Start again.")
                s.sendall(f"CODE {self.code}\n".encode())
                r = read_line(s)
            if r != "OK":
                raise RuntimeError(f"TV refused: {r or 'no answer'}")
            s.settimeout(None)
            self.log("Connected. Streaming your screen...")

            vf = (f"scale={w}:{h}:force_original_aspect_ratio=decrease,"
                  f"pad={w}:{h}:(ow-iw)/2:(oh-ih)/2,format=yuv420p")
            cmd = [cfg["ffmpeg"], "-loglevel", "error",
                   "-f", "gdigrab", "-framerate", str(fps), "-draw_mouse", "1", "-i", "desktop",
                   "-vf", vf,
                   "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
                   "-profile:v", "baseline",
                   "-b:v", cfg["bitrate"], "-maxrate", cfg["bitrate"], "-bufsize", "1M",
                   "-g", str(fps),
                   "-x264-params", "aud=1:repeat-headers=1:bframes=0",
                   "-f", "h264", "pipe:1"]
            flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
            self.proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                         bufsize=0, creationflags=flags)
            threading.Thread(target=self._pump_err, daemon=True).start()

            while not self.stop_evt.is_set():
                data = self.proc.stdout.read(65536)
                if not data:
                    break
                s.sendall(data)
            self.log("Stopped.")
        except FileNotFoundError:
            self.log("ffmpeg not found. Install ffmpeg or set its full path.")
        except Exception as e:
            if not self.stop_evt.is_set():
                self.log(f"Error: {e}")
        finally:
            self.stop()

    def _pump_err(self):
        try:
            for line in self.proc.stderr:
                t = line.decode(errors="ignore").strip()
                if t:
                    self.log("ffmpeg: " + t)
        except Exception:
            pass


# ------------------------------------------------------------------ GUI

def run_gui():
    import tkinter as tk
    from tkinter import ttk

    cfg = load_cfg()
    root = tk.Tk()
    root.title("Test TV Sender")
    root.resizable(False, False)
    msgs = queue.Queue()
    session = {"s": None}

    v = {k: tk.StringVar(value=str(cfg[k])) for k in ("ip", "res", "fps", "bitrate", "tv_mac", "my_mac", "ffmpeg")}
    v["code"] = tk.StringVar()
    v["verify"] = tk.BooleanVar(value=bool(cfg["verify_tv_mac"]))
    status = tk.StringVar(value="Ready")

    frm = ttk.Frame(root, padding=12)
    frm.grid()

    def row(r, label, widget):
        ttk.Label(frm, text=label).grid(row=r, column=0, sticky="w", pady=3)
        widget.grid(row=r, column=1, sticky="ew", pady=3, padx=(8, 0))

    row(0, "TV IP address", ttk.Entry(frm, textvariable=v["ip"], width=22))
    find_btn = ttk.Button(frm, text="Find TV")
    find_btn.grid(row=0, column=2, padx=(6, 0))
    row(1, "4-digit code", ttk.Entry(frm, textvariable=v["code"], width=22))
    row(2, "Resolution", ttk.Combobox(frm, textvariable=v["res"], width=19,
                                      values=["1280x720", "1920x1080", "960x540"]))
    row(3, "FPS", ttk.Combobox(frm, textvariable=v["fps"], width=19, values=["15", "24", "30", "60"]))
    row(4, "Bitrate", ttk.Combobox(frm, textvariable=v["bitrate"], width=19, values=["2M", "4M", "6M", "8M"]))
    row(5, "TV MAC (verify)", ttk.Entry(frm, textvariable=v["tv_mac"], width=22))
    row(6, "This PC MAC", ttk.Entry(frm, textvariable=v["my_mac"], width=22))
    row(7, "ffmpeg path", ttk.Entry(frm, textvariable=v["ffmpeg"], width=22))
    ttk.Checkbutton(frm, text="Abort if IP is not the TV's MAC", variable=v["verify"]).grid(
        row=8, column=0, columnspan=3, sticky="w")
    btn = ttk.Button(frm, text="Start")
    btn.grid(row=9, column=0, columnspan=3, sticky="ew", pady=(10, 4))
    ttk.Label(frm, textvariable=status, wraplength=320, foreground="#444").grid(
        row=10, column=0, columnspan=3, sticky="w")

    def log(t):
        msgs.put(t)

    def do_find():
        def work():
            log("Searching for the TV ...")
            res = discover()
            if res:
                v["ip"].set(res[0][0])
                log(f"Found {res[0][1]} at {res[0][0]}")
            else:
                log("No TV answered. Check the app is open and type the IP.")
        threading.Thread(target=work, daemon=True).start()

    def toggle():
        s = session["s"]
        if s and s.alive():
            s.stop()
            return
        c = dict(cfg)
        c.update({k: v[k].get().strip() for k in ("ip", "res", "fps", "bitrate", "tv_mac", "my_mac", "ffmpeg")})
        c["verify_tv_mac"] = v["verify"].get()
        c["my_mac"] = norm_mac(c["my_mac"])
        if not c["ip"]:
            log("Enter the TV IP or press Find TV.")
            return
        save_cfg(c)
        session["s"] = Session(c, v["code"].get().strip(), log)
        session["s"].start()

    find_btn.config(command=do_find)
    btn.config(command=toggle)

    def poll():
        try:
            while True:
                status.set(msgs.get_nowait())
        except queue.Empty:
            pass
        s = session["s"]
        btn.config(text="Stop" if (s and s.alive()) else "Start")
        root.after(200, poll)

    def on_close():
        s = session["s"]
        if s:
            s.stop()
        root.destroy()

    root.protocol("WM_DELETE_WINDOW", on_close)
    poll()
    root.mainloop()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cli", action="store_true")
    ap.add_argument("--ip")
    ap.add_argument("--code", default="")
    args = ap.parse_args()
    if not args.cli:
        run_gui()
        return
    cfg = load_cfg()
    if args.ip:
        cfg["ip"] = args.ip
    if not cfg["ip"]:
        found = discover()
        if not found:
            sys.exit("No TV found. Use --ip.")
        cfg["ip"] = found[0][0]
    s = Session(cfg, args.code, print)
    s.start()
    try:
        while s.alive():
            s.thread.join(0.5)
    except KeyboardInterrupt:
        s.stop()


if __name__ == "__main__":
    main()
