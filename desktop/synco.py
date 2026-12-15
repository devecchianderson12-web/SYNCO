#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
SYNCO Escritorio — receptor + cliente, multiplataforma (Windows y Linux).

- Receptor (pestana "Este equipo"): otros dispositivos (el celular o esta misma app)
  se conectan y controlan esta PC. Mismo protocolo de red que el receptor original.
- Cliente (pestana "Servidores"): descubre PCs en la red, las guarda en una lista,
  y con doble clic abre el ESCRITORIO REMOTO del equipo elegido (ventana maximizable)
  con control de mouse y teclado.

Red: UDP 47920 (descubrimiento) + TCP 47921 (control). Cifrado opcional AES-256-CBC
+ HMAC-SHA256 con PIN (PBKDF2-SHA256, 60000). Ver PROTOCOLO.md.
"""
import os, sys, json, socket, struct, threading, time, hmac, hashlib, base64, subprocess, platform, queue, io

APP = "SYNCO"
VERSION = os.environ.get("SYNCO_VER", "0")
PORT_DISC, PORT_CTL = 47920, 47921
IS_WIN = (os.name == "nt")
IS_LINUX = sys.platform.startswith("linux")

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC
from cryptography.hazmat.primitives import hashes, padding as _pad
from cryptography.hazmat.backends import default_backend
try:
    from PIL import Image, ImageTk, ImageDraw, ImageGrab
except Exception:
    Image = None
try:
    import psutil
except Exception:
    psutil = None
try:
    import pystray
except Exception:
    pystray = None
# Permite importar paquetes empaquetados junto al script (p.ej. mss vendored en el .deb).
try:
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
except Exception:
    pass

# ----------------------------- utilidades -----------------------------
def b64(b): return base64.b64encode(b).decode("ascii")
def unb64(s): return base64.b64decode(s)
def rand(n): return os.urandom(n)

def hmac256(key, *parts):
    h = hmac.new(key, b"", hashlib.sha256)
    for p in parts: h.update(p)
    return h.digest()

def pbkdf2(pin, salt):
    k = PBKDF2HMAC(algorithm=hashes.SHA256(), length=32, salt=salt, iterations=60000, backend=default_backend())
    return k.derive(pin.encode("utf-8"))

def aes_encrypt(key, iv, data):
    p = _pad.PKCS7(128).padder(); data = p.update(data) + p.finalize()
    e = Cipher(algorithms.AES(key), modes.CBC(iv), backend=default_backend()).encryptor()
    return e.update(data) + e.finalize()

def aes_decrypt(key, iv, ct):
    d = Cipher(algorithms.AES(key), modes.CBC(iv), backend=default_backend()).decryptor()
    data = d.update(ct) + d.finalize()
    u = _pad.PKCS7(128).unpadder(); return u.update(data) + u.finalize()

def same(a, b):
    return hmac.compare_digest(a, b)

def config_dir():
    if IS_WIN:
        base = os.environ.get("APPDATA") or os.path.expanduser("~")
    else:
        base = os.environ.get("XDG_CONFIG_HOME") or os.path.join(os.path.expanduser("~"), ".config")
    d = os.path.join(base, APP); os.makedirs(d, exist_ok=True); return d

# ----------------------------- config -----------------------------
class Config:
    def __init__(self):
        self.path = os.path.join(config_dir(), "config.json")
        self.id = ""; self.name = ""; self.pin = ""; self.require_pin = False
        self.salt = ""; self.servers = []  # [{id,name,host,port,secure}]
        self.load()
    def load(self):
        try:
            with open(self.path, "r", encoding="utf-8") as f: d = json.load(f)
            for k in ("id", "name", "pin", "require_pin", "salt", "servers"):
                if k in d: setattr(self, k, d[k])
        except Exception:
            pass
        dirty = False
        if not self.id: self.id = base64.b16encode(rand(6)).decode().lower(); dirty = True
        if not self.name: self.name = socket.gethostname(); dirty = True
        if not self.pin: self.pin = "%06d" % (struct.unpack("<I", rand(4))[0] % 1000000); dirty = True
        if not self.salt: self.salt = b64(rand(16)); dirty = True
        if dirty: self.save()
    def save(self):
        try:
            with open(self.path, "w", encoding="utf-8") as f:
                json.dump({"id": self.id, "name": self.name, "pin": self.pin,
                           "require_pin": self.require_pin, "salt": self.salt, "servers": self.servers}, f)
        except Exception:
            pass
    def upsert(self, sv):
        for s in self.servers:
            if (s.get("id") and s.get("id") == sv.get("id")) or (s.get("host") == sv.get("host") and not sv.get("id")):
                s.update(sv); self.save(); return
        self.servers.insert(0, sv); self.save()
    def remove(self, sid):
        self.servers = [s for s in self.servers if s.get("id") != sid]; self.save()

# ----------------------------- canal (framing + cifrado) -----------------------------
class Channel:
    def __init__(self, sock, write_dir, read_dir):
        self.s = sock; self.wd = write_dir; self.rd = read_dir
        self.enc = None; self.mac = None; self.tx = 0; self.rx = 0
        self.wlock = threading.Lock()
    def set_keys(self, enc, mac): self.enc = enc; self.mac = mac; self.tx = 0; self.rx = 0
    @property
    def secure(self): return self.enc is not None
    def _readn(self, n):
        buf = b""
        while len(buf) < n:
            r = self.s.recv(n - len(buf))
            if not r: raise ConnectionError("cerrado")
            buf += r
        return buf
    @staticmethod
    def _counter(n, d):
        return struct.pack(">Q", n) + bytes([d])
    def read(self):
        h = self._readn(4); ln = struct.unpack(">I", h)[0]
        if ln > 16 * 1024 * 1024: raise ValueError("mensaje invalido")
        b = self._readn(ln)
        if not self.secure: return b.decode("utf-8")
        iv, ct, tag = b[:16], b[16:-32], b[-32:]
        if not same(tag, hmac256(self.mac, self._counter(self.rx, self.rd), iv, ct)):
            raise ValueError("firma invalida")
        self.rx += 1
        return aes_decrypt(self.enc, iv, ct).decode("utf-8")
    def write(self, text):
        p = text.encode("utf-8")
        with self.wlock:
            if not self.secure:
                self.s.sendall(struct.pack(">I", len(p)) + p); return
            iv = rand(16); ct = aes_encrypt(self.enc, iv, p)
            tag = hmac256(self.mac, self._counter(self.tx, self.wd), iv, ct); self.tx += 1
            out = iv + ct + tag
            self.s.sendall(struct.pack(">I", len(out)) + out)

# ----------------------------- info de red -----------------------------
def local_macs():
    r = []
    try:
        if psutil:
            stats = psutil.net_if_stats()
            for name, addrs in psutil.net_if_addrs().items():
                st = stats.get(name)
                if st and not st.isup: continue
                if name.lower().startswith(("lo", "loopback")): continue
                for a in addrs:
                    if getattr(psutil, "AF_LINK", None) == getattr(a, "family", None):
                        m = a.address.replace("-", ":").upper()
                        if len(m.split(":")) == 6 and m != "00:00:00:00:00:00": r.append(m)
    except Exception:
        pass
    return list(dict.fromkeys(r))

def monitors():
    out = []
    try:
        if IS_WIN:
            import ctypes
            from ctypes import wintypes
            user32 = ctypes.windll.user32
            MONITORENUMPROC = ctypes.WINFUNCTYPE(ctypes.c_int, ctypes.c_ulong, ctypes.c_ulong, ctypes.POINTER(wintypes.RECT), ctypes.c_double)
            def cb(h, hdc, lprc, lp):
                r = lprc.contents; out.append((r.left, r.top, r.right - r.left, r.bottom - r.top)); return 1
            user32.EnumDisplayMonitors(0, 0, MONITORENUMPROC(cb), 0)
        elif IS_LINUX:
            import re
            txt = subprocess.check_output(["xrandr", "--listmonitors"], text=True, stderr=subprocess.DEVNULL)
            for ln in txt.splitlines()[1:]:
                m = re.search(r"(\d+)/\d+x(\d+)/\d+\+(\d+)\+(\d+)", ln)
                if m: out.append((int(m.group(3)), int(m.group(4)), int(m.group(1)), int(m.group(2))))
    except Exception:
        pass
    if not out:
        try:
            if Image:
                im = ImageGrab.grab(); out = [(0, 0, im.width, im.height)]
        except Exception:
            pass
    if not out: out = [(0, 0, 1920, 1080)]
    return out

def os_name():
    try:
        if IS_WIN:
            return "Windows " + platform.release()
        return platform.system() + " " + platform.release()
    except Exception:
        return platform.system()

# clipboard vía Tk (se setea al iniciar GUI)
_TKROOT = None
def _tk_clip_get():
    return _TKROOT.clipboard_get() if _TKROOT else ""
def _tk_clip_set(s):
    if _TKROOT: _TKROOT.clipboard_clear(); _TKROOT.clipboard_append(s)

# ----------------------------- backends del receptor -----------------------------
class LinuxBackend:
    def __init__(self):
        self._sct = None; self._glock = threading.Lock()
    def _run(self, args):
        try: subprocess.run(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5)
        except Exception: pass
    def _out(self, args):
        try: return subprocess.check_output(args, text=True, stderr=subprocess.DEVNULL, timeout=5)
        except Exception: return ""
    def move(self, dx, dy): self._run(["xdotool", "mousemove_relative", "--", str(dx), str(dy)])
    def move_abs(self, mon, fx, fy):
        x0, y0, w, h = mon
        self._run(["xdotool", "mousemove", str(int(x0 + max(0, min(1, fx)) * (w - 1))), str(int(y0 + max(0, min(1, fy)) * (h - 1)))])
    def click(self, b, n):
        btn = {"l": "1", "m": "2", "r": "3"}.get(b, "1")
        self._run(["xdotool", "click", "--repeat", str(max(1, min(3, n))), btn])
    def down(self, b): self._run(["xdotool", "mousedown", {"l": "1", "m": "2", "r": "3"}.get(b, "1")])
    def up(self, b): self._run(["xdotool", "mouseup", {"l": "1", "m": "2", "r": "3"}.get(b, "1")])
    def wheel(self, v, h):
        if v: self._run(["xdotool", "click", "--repeat", str(max(1, abs(v) // 120 or 1)), "4" if v > 0 else "5"])
        if h: self._run(["xdotool", "click", "--repeat", str(max(1, abs(h) // 120 or 1)), "7" if h > 0 else "6"])
    def key(self, name): self._run(["xdotool", "key", "--", lin_key(name)])
    def keydown(self, name): self._run(["xdotool", "keydown", "--", lin_key(name)])
    def keyup(self, name): self._run(["xdotool", "keyup", "--", lin_key(name)])
    def combo(self, keys): self._run(["xdotool", "key", "--", "+".join(lin_key(k) for k in keys)])
    def text(self, s): self._run(["xdotool", "type", "--clearmodifiers", "--", s])
    def focus_process(self, names):
        for n in names:
            wid = (self._out(["xdotool", "search", "--classname", "--limit", "1", n]).strip()
                   or self._out(["xdotool", "search", "--class", "--limit", "1", n]).strip())
            if wid:
                self._run(["xdotool", "windowactivate", wid.splitlines()[0]]); return True
        return False
    def grab(self, mon):
        x0, y0, w, h = mon
        # mss: captura X11 por memoria compartida (~10 ms). Mucho más rápido que scrot/ImageGrab.
        try:
            import mss
            with self._glock:
                if self._sct is None: self._sct = mss.mss()
                s = self._sct.grab({"left": x0, "top": y0, "width": w, "height": h})
            return Image.frombytes("RGB", (s.width, s.height), s.rgb)
        except Exception:
            pass
        try:
            return ImageGrab.grab(bbox=(x0, y0, x0 + w, y0 + h))
        except Exception:
            import tempfile
            f = os.path.join(tempfile.gettempdir(), "synco_scr.png")
            self._run(["scrot", "-o", f]); img = Image.open(f).convert("RGB")
            return img.crop((x0, y0, x0 + w, y0 + h))
    def cursor(self):
        o = self._out(["xdotool", "getmouselocation", "--shell"]); d = {}
        for ln in o.splitlines():
            if "=" in ln: k, v = ln.split("=", 1); d[k] = v
        try: return int(d.get("X", 0)), int(d.get("Y", 0))
        except Exception: return 0, 0
    def vol_get(self):
        import re
        o = self._out(["pactl", "get-sink-volume", "@DEFAULT_SINK@"])
        m = re.search(r"(\d+)%", o); v = int(m.group(1)) if m else 0
        mu = "yes" in self._out(["pactl", "get-sink-mute", "@DEFAULT_SINK@"]).lower()
        return v, mu
    def vol_set(self, p): self._run(["pactl", "set-sink-volume", "@DEFAULT_SINK@", str(max(0, min(100, p))) + "%"])
    def vol_mute(self, m): self._run(["pactl", "set-sink-mute", "@DEFAULT_SINK@", "1" if m else "0"])
    def power(self, op, secs):
        if op == "shutdown": self._run(["systemctl", "poweroff"])
        elif op == "restart": self._run(["systemctl", "reboot"])
        elif op == "sleep": self._run(["systemctl", "suspend"])
        elif op == "hibernate": self._run(["systemctl", "hibernate"])
        elif op == "lock": self._run(["loginctl", "lock-session"])
        elif op == "logoff": self._run(["loginctl", "terminate-session", os.environ.get("XDG_SESSION_ID", "")])
        elif op == "monoff": self._run(["xset", "dpms", "force", "off"])
        elif op in ("timer", "timer_restart"):
            flag = "reboot" if op == "timer_restart" else "poweroff"
            threading.Timer(max(0, secs), lambda: self._run(["systemctl", flag])).start()
    def open_path(self, p): self._run(["xdg-open", p])
    def url(self, u): self._run(["xdg-open", u])
    def run_cmd(self, cmd, args):
        try: subprocess.Popen((["sh", "-c", args] if cmd == "sh" else [cmd] + (args.split() if args else [])))
        except Exception: pass
    def clip_get(self):
        return self._out(["xclip", "-selection", "clipboard", "-o"]) or self._out(["xsel", "-b"])
    def clip_set(self, s):
        for cmd in (["xclip", "-selection", "clipboard"], ["xsel", "-b", "-i"]):
            try:
                p = subprocess.Popen(cmd, stdin=subprocess.PIPE); p.communicate(s.encode("utf-8"), timeout=3); return
            except Exception: pass
    def now_playing(self, withimg):
        st = self._out(["playerctl", "status"]).strip().lower()
        if not st: return {"t": "np", "has": False}
        meta = lambda f: self._out(["playerctl", "metadata", "--format", f]).strip()
        try: pos = float(self._out(["playerctl", "position"]).strip() or 0)
        except Exception: pos = 0
        try: dur = float(meta("{{mpris:length}}") or 0) / 1e6
        except Exception: dur = 0
        return {"t": "np", "has": True, "app": meta("{{playerName}}"), "title": meta("{{title}}"),
                "artist": meta("{{artist}}"), "album": meta("{{album}}"), "playing": st == "playing",
                "pos": pos, "dur": dur, "seek": True, "key": meta("{{playerName}}|{{title}}|{{artist}}"), "img": None}
    def media(self, op, secs):
        cmd = {"toggle": "play-pause", "play": "play", "pause": "pause", "next": "next", "prev": "previous", "stop": "stop"}.get(op)
        if cmd: self._run(["playerctl", cmd])
        elif op in ("seek", "skip"):
            self._run(["playerctl", "position", (str(abs(secs)) + ("+" if secs >= 0 else "-")) if op == "skip" else str(secs)])
        return self.now_playing(False)


class WinBackend:
    def __init__(self):
        import ctypes
        self.ctypes = ctypes; self.u = ctypes.windll.user32
    def move(self, dx, dy): self.u.mouse_event(0x0001, dx, dy, 0, 0)
    def move_abs(self, mon, fx, fy):
        vx = self.u.GetSystemMetrics(76); vy = self.u.GetSystemMetrics(77)
        vw = self.u.GetSystemMetrics(78); vh = self.u.GetSystemMetrics(79)
        x0, y0, w, h = mon
        px = x0 + int(max(0, min(1, fx)) * (w - 1)); py = y0 + int(max(0, min(1, fy)) * (h - 1))
        nx = int((px - vx) * 65535.0 / max(1, vw - 1)); ny = int((py - vy) * 65535.0 / max(1, vh - 1))
        self.u.mouse_event(0x0001 | 0x8000 | 0x4000, nx, ny, 0, 0)
    def _btn(self, b, down):
        return {("l", True): 0x0002, ("l", False): 0x0004, ("r", True): 0x0008, ("r", False): 0x0010,
                ("m", True): 0x0020, ("m", False): 0x0040}[(b, down)]
    def click(self, b, n):
        for _ in range(max(1, min(3, n))):
            self.u.mouse_event(self._btn(b, True), 0, 0, 0, 0); self.u.mouse_event(self._btn(b, False), 0, 0, 0, 0)
    def down(self, b): self.u.mouse_event(self._btn(b, True), 0, 0, 0, 0)
    def up(self, b): self.u.mouse_event(self._btn(b, False), 0, 0, 0, 0)
    def wheel(self, v, h):
        if v: self.u.mouse_event(0x0800, 0, 0, v, 0)
        if h: self.u.mouse_event(0x1000, 0, 0, h, 0)
    def key(self, name): self.combo([name])
    def keydown(self, name): self.u.keybd_event(win_vk(name), 0, 0, 0)
    def keyup(self, name): self.u.keybd_event(win_vk(name), 0, 2, 0)
    def combo(self, keys):
        vks = [win_vk(k) for k in keys]
        for vk in vks: self.u.keybd_event(vk, 0, 0, 0)
        for vk in reversed(vks): self.u.keybd_event(vk, 0, 2, 0)
    def text(self, s):
        for ch in s.replace("\r\n", "\n"):
            if ch == "\n": self.u.keybd_event(0x0D, 0, 0, 0); self.u.keybd_event(0x0D, 0, 2, 0); continue
            code = ord(ch)
            self.u.keybd_event(0, code, 0x0004, 0); self.u.keybd_event(0, code, 0x0004 | 0x0002, 0)
    def focus_process(self, names): return False
    def grab(self, mon):
        x0, y0, w, h = mon; return ImageGrab.grab(bbox=(x0, y0, x0 + w, y0 + h))
    def cursor(self):
        from ctypes import wintypes, byref
        p = wintypes.POINT(); self.u.GetCursorPos(byref(p)); return p.x, p.y
    def vol_get(self): return 50, False
    def vol_set(self, p): pass
    def vol_mute(self, m): self.key("VOLUME_MUTE")
    def power(self, op, secs):
        m = {"shutdown": "/s /t 0", "restart": "/r /t 0", "logoff": "/l", "abort": "/a",
             "timer": "/s /t %d" % max(0, secs), "timer_restart": "/r /t %d" % max(0, secs)}
        if op in m: subprocess.Popen(["shutdown"] + m[op].split())
        elif op == "lock": self.u.LockWorkStation()
    def open_path(self, p):
        try: os.startfile(p)
        except Exception: pass
    def url(self, u):
        import webbrowser; webbrowser.open(u)
    def run_cmd(self, cmd, args):
        try:
            if cmd == "cmd": subprocess.Popen(["cmd", "/c", args])
            else: subprocess.Popen([cmd] + (args.split() if args else []))
        except Exception: pass
    def clip_get(self):
        try: return _tk_clip_get()
        except Exception: return ""
    def clip_set(self, s): _tk_clip_set(s)
    def now_playing(self, withimg): return {"t": "np", "has": False}
    def media(self, op, secs):
        k = {"toggle": "MEDIA_PLAY_PAUSE", "play": "MEDIA_PLAY_PAUSE", "pause": "MEDIA_PLAY_PAUSE",
             "next": "MEDIA_NEXT", "prev": "MEDIA_PREV", "stop": "MEDIA_STOP"}.get(op)
        if k: self.key(k)
        return {"t": "np", "has": False}

# ----------------------------- mapa de teclas -----------------------------
def lin_key(name):
    if not name: return "space"
    n = name.strip().upper()
    m = {
        "ENTER": "Return", "RETURN": "Return", "BACK": "BackSpace", "BACKSPACE": "BackSpace",
        "TAB": "Tab", "ESC": "Escape", "ESCAPE": "Escape", "SPACE": "space", "DELETE": "Delete", "DEL": "Delete",
        "INSERT": "Insert", "INS": "Insert", "HOME": "Home", "END": "End", "PGUP": "Prior", "PAGEUP": "Prior",
        "PGDN": "Next", "PAGEDOWN": "Next", "UP": "Up", "DOWN": "Down", "LEFT": "Left", "RIGHT": "Right",
        "CTRL": "ctrl", "CONTROL": "ctrl", "SHIFT": "shift", "ALT": "alt", "WIN": "super", "LWIN": "super",
        "CAPSLOCK": "Caps_Lock", "PRINTSCREEN": "Print", "PRTSC": "Print", "PAUSE": "Pause",
        "VOLUME_UP": "XF86AudioRaiseVolume", "VOLUME_DOWN": "XF86AudioLowerVolume", "VOLUME_MUTE": "XF86AudioMute",
        "MEDIA_NEXT": "XF86AudioNext", "MEDIA_PREV": "XF86AudioPrev", "MEDIA_PLAY_PAUSE": "XF86AudioPlay",
        "MEDIA_STOP": "XF86AudioStop", "PLUS": "plus", "MINUS": "minus", "EQUALS": "equal", "COMMA": "comma",
        "PERIOD": "period", "SLASH": "slash", "BACKSLASH": "backslash", "SEMICOLON": "semicolon",
        "QUOTE": "apostrophe", "LBRACKET": "bracketleft", "RBRACKET": "bracketright", "BACKQUOTE": "grave",
    }
    if n in m: return m[n]
    if len(n) == 1: return n.lower()
    if n.startswith("F") and n[1:].isdigit(): return n
    if n.startswith("NUM") and n[3:].isdigit(): return "KP_" + n[3:]
    return n.lower()

_WIN_VK = {}
def _build_win_vk():
    for c in range(ord('A'), ord('Z') + 1): _WIN_VK[chr(c)] = c
    for c in range(ord('0'), ord('9') + 1): _WIN_VK[chr(c)] = c
    for i in range(1, 25): _WIN_VK["F" + str(i)] = 0x6F + i
    for i in range(10): _WIN_VK["NUM" + str(i)] = 0x60 + i
    _WIN_VK.update({"BACK": 0x08, "BACKSPACE": 0x08, "TAB": 0x09, "ENTER": 0x0D, "RETURN": 0x0D, "SHIFT": 0x10,
        "CTRL": 0x11, "CONTROL": 0x11, "ALT": 0x12, "PAUSE": 0x13, "CAPSLOCK": 0x14, "ESC": 0x1B, "ESCAPE": 0x1B,
        "SPACE": 0x20, "PGUP": 0x21, "PAGEUP": 0x21, "PGDN": 0x22, "PAGEDOWN": 0x22, "END": 0x23, "HOME": 0x24,
        "LEFT": 0x25, "UP": 0x26, "RIGHT": 0x27, "DOWN": 0x28, "PRINTSCREEN": 0x2C, "PRTSC": 0x2C, "INSERT": 0x2D,
        "INS": 0x2D, "DELETE": 0x2E, "DEL": 0x2E, "WIN": 0x5B, "LWIN": 0x5B, "RWIN": 0x5C, "APPS": 0x5D,
        "NUMLOCK": 0x90, "SCROLLLOCK": 0x91, "VOLUME_MUTE": 0xAD, "VOLUME_DOWN": 0xAE, "VOLUME_UP": 0xAF,
        "MEDIA_NEXT": 0xB0, "MEDIA_PREV": 0xB1, "MEDIA_STOP": 0xB2, "MEDIA_PLAY_PAUSE": 0xB3, "PLUS": 0xBB,
        "EQUALS": 0xBB, "COMMA": 0xBC, "MINUS": 0xBD, "PERIOD": 0xBE, "SLASH": 0xBF, "BACKQUOTE": 0xC0,
        "LBRACKET": 0xDB, "BACKSLASH": 0xDC, "RBRACKET": 0xDD, "QUOTE": 0xDE, "SEMICOLON": 0xBA})
_build_win_vk()
def win_vk(name):
    return _WIN_VK.get((name or "").strip().upper(), 0)

# ----------------------------- comandos del receptor -----------------------------
class Commands:
    def __init__(self, be, cfg):
        self.be = be; self.cfg = cfg
    def run(self, m):
        a = m.get("a", ""); be = self.be
        try:
            if a == "ping": return {"t": "pong"}
            if a == "mm": be.move(int(m.get("x", 0)), int(m.get("y", 0))); return None
            if a == "mabs": be.move_abs(self._mon(int(m.get("mon", 0))), float(m.get("fx", 0)), float(m.get("fy", 0))); return None
            if a == "mc": be.click(m.get("b", "l"), int(m.get("n", 1))); return None
            if a == "md": be.down(m.get("b", "l")); return None
            if a == "mu": be.up(m.get("b", "l")); return None
            if a == "ms": be.wheel(int(m.get("y", 0)), int(m.get("x", 0))); return None
            if a == "k": be.key(m.get("k", "")); return None
            if a == "kc": be.combo(list(m.get("keys", []))); return None
            if a == "kd": be.keydown(m.get("k", "")); return None
            if a == "ku": be.keyup(m.get("k", "")); return None
            if a == "txt": be.text(m.get("s", "")); return None
            if a == "app":
                be.focus_process(list(m.get("proc", [])))
                if m.get("keys"): time.sleep(0.12); be.combo(list(m.get("keys")))
                return None
            if a == "vol": return self._vol(m)
            if a == "vol?":
                v, mu = be.vol_get(); return {"t": "vol", "v": v, "mute": mu}
            if a == "np?": return be.now_playing(bool(m.get("img")))
            if a == "npc": return be.media(m.get("op", ""), float(m.get("s", 0)))
            if a == "pwr": be.power(m.get("op", ""), int(m.get("s", 60))); return None
            if a == "scr": return self._shot(int(m.get("mon", 0)), int(m.get("w", 1280)), int(m.get("q", 60)))
            if a == "ls": return self._ls(m.get("p", ""))
            if a == "open": be.open_path(m.get("p", "")); return None
            if a == "url": be.url(m.get("u", "")); return None
            if a == "run": be.run_cmd(m.get("cmd", ""), m.get("args", "")); return None
            if a == "ps": return self._ps(bool(m.get("all")))
            if a == "kill":
                try:
                    if psutil: psutil.Process(int(m.get("pid"))).kill()
                except Exception: pass
                return self._ps(False)
            if a == "clip?": return {"t": "clip", "s": be.clip_get() or ""}
            if a == "clip": be.clip_set(m.get("s", "")); return None
            if a == "perf": return self._perf()
        except Exception as e:
            return {"t": "error", "msg": str(e)}
        return {"t": "error", "msg": "Orden desconocida"}
    def _mon(self, i):
        mons = monitors(); return mons[max(0, min(len(mons) - 1, i))]
    def _vol(self, m):
        be = self.be; cur, mute = be.vol_get()
        if "set" in m: be.vol_set(int(m["set"]))
        elif "delta" in m: be.vol_set(cur + int(m["delta"]))
        if "mute" in m: be.vol_mute((not mute) if not isinstance(m["mute"], bool) else m["mute"])
        v, mu = be.vol_get(); return {"t": "vol", "v": v, "mute": mu}
    def _shot(self, mon, maxw, q):
        mons = monitors(); mi = max(0, min(len(mons) - 1, mon)); x0, y0, w, h = mons[mi]
        img = self.be.grab(mons[mi]).convert("RGB")
        try:
            cx, cy = self.be.cursor()
            if x0 <= cx < x0 + w and y0 <= cy < y0 + h:
                d = ImageDraw.Draw(img, "RGBA"); r = max(6, w // 160); px, py = cx - x0, cy - y0
                d.ellipse([px - r, py - r, px + r, py + r], fill=(125, 211, 252, 220), outline=(11, 42, 58, 230), width=max(2, r // 3))
        except Exception: pass
        maxw = max(320, min(3840, maxw)); k = min(1.0, maxw / w)
        ow, oh = max(1, int(w * k)), max(1, int(h * k))
        small = img.resize((ow, oh), Image.BILINEAR)
        buf = io.BytesIO(); small.save(buf, "JPEG", quality=max(10, min(95, q)))
        return {"t": "scr", "mon": mon, "n": len(mons), "w": ow, "h": oh, "sw": w, "sh": h, "img": b64(buf.getvalue())}
    def _ls(self, path):
        items = []
        if not path:
            if IS_WIN:
                import string, ctypes
                bits = ctypes.windll.kernel32.GetLogicalDrives()
                for i in range(26):
                    if bits & (1 << i):
                        d = "%s:\\" % string.ascii_uppercase[i]; items.append({"n": d, "p": d, "d": True, "s": 0, "m": ""})
            else:
                items.append({"n": "/", "p": "/", "d": True, "s": 0, "m": ""})
            home = os.path.expanduser("~")
            for f in ("Desktop", "Documents", "Downloads", "Music", "Pictures", "Videos", "Escritorio", "Descargas"):
                p = os.path.join(home, f)
                if os.path.isdir(p): items.append({"n": f, "p": p, "d": True, "s": 0, "m": ""})
            return {"t": "ls", "p": "", "parent": "", "items": items}
        try:
            entries = sorted(os.scandir(path), key=lambda e: (not e.is_dir(), e.name.lower()))
            for e in entries:
                try:
                    if e.name.startswith("."): continue
                    st = e.stat(); mt = time.strftime("%Y-%m-%d %H:%M", time.localtime(st.st_mtime))
                    items.append({"n": e.name, "p": e.path, "d": e.is_dir(), "s": 0 if e.is_dir() else st.st_size, "m": mt})
                except Exception: pass
        except Exception as ex:
            return {"t": "error", "msg": str(ex)}
        parent = os.path.dirname(path.rstrip("/\\")) if path not in ("/", "") else ""
        return {"t": "ls", "p": path, "parent": parent, "items": items}
    def _ps(self, allp):
        items = []
        if psutil:
            for p in psutil.process_iter(["pid", "name", "memory_info"]):
                try:
                    mem = int(p.info["memory_info"].rss / (1024 * 1024)) if p.info.get("memory_info") else 0
                    items.append({"pid": p.info["pid"], "n": p.info["name"] or "", "title": "", "mem": mem})
                except Exception: pass
            items.sort(key=lambda x: x["n"].lower())
        return {"t": "ps", "items": items}
    def _perf(self):
        cpu = int(psutil.cpu_percent(interval=0.1)) if psutil else 0
        vm = psutil.virtual_memory() if psutil else None
        disks = []
        if psutil:
            for part in psutil.disk_partitions(all=False):
                try:
                    u = psutil.disk_usage(part.mountpoint)
                    disks.append({"n": part.mountpoint, "free": u.free / 1073741824.0, "total": u.total / 1073741824.0})
                except Exception: pass
        up = int(time.time() - psutil.boot_time()) if psutil else 0
        return {"t": "perf", "cpu": cpu, "ram": int(vm.percent) if vm else 0,
                "ramTotal": (vm.total / 1073741824.0) if vm else 0, "ramFree": (vm.available / 1073741824.0) if vm else 0,
                "up": up, "disks": disks, "procs": len(psutil.pids()) if psutil else 0}

# ----------------------------- receptor (servidor) -----------------------------
class Server:
    def __init__(self, cfg, backend, log=None):
        self.cfg = cfg; self.backend = backend; self.log = log or (lambda s: None)
        self.running = False; self.clients = []; self.fails = []; self.locked_until = 0
        self.cmds = Commands(backend, cfg); self.on_clients = lambda: None
    def start(self):
        self.running = True
        threading.Thread(target=self._tcp_loop, daemon=True).start()
        threading.Thread(target=self._disc_loop, daemon=True).start()
    def stop(self): self.running = False
    def _disc_loop(self):
        try:
            u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            u.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            try: u.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            except Exception: pass
            u.bind(("", PORT_DISC)); u.settimeout(1.0)
        except Exception as e:
            self.log("Descubrimiento no disponible: %s" % e); return
        while self.running:
            try:
                data, addr = u.recvfrom(1024)
                if data.strip() != b"SYNCO?": continue
                reply = json.dumps({"t": "synco", "v": 1, "id": self.cfg.id, "name": self.cfg.name,
                                    "port": PORT_CTL, "secure": self.cfg.require_pin, "mac": local_macs(), "ver": VERSION})
                u.sendto(reply.encode("utf-8"), addr)
            except socket.timeout: continue
            except Exception:
                if not self.running: return
    def _tcp_loop(self):
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            srv.bind(("", PORT_CTL)); srv.listen(8); srv.settimeout(1.0)
        except Exception as e:
            self.log("Receptor no disponible (puerto %d ocupado): %s" % (PORT_CTL, e)); return
        while self.running:
            try: c, addr = srv.accept()
            except socket.timeout: continue
            except Exception:
                if not self.running: break
                continue
            threading.Thread(target=self._serve, args=(c, addr), daemon=True).start()
        try: srv.close()
        except Exception: pass
    def _locked(self): return time.time() < self.locked_until
    def _fail(self):
        now = time.time(); self.fails.append(now)
        self.fails = [t for t in self.fails if now - t <= 300]
        if len(self.fails) >= 5: self.locked_until = now + 300; self.fails = []; self.log("Demasiados PIN: bloqueado 5 min")
    def _serve(self, c, addr):
        who = addr[0]; c.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        ch = Channel(c, write_dir=1, read_dir=0); added = False
        try:
            salt = unb64(self.cfg.salt); nonce = rand(16); auth = self.cfg.require_pin
            ch.write(json.dumps({"t": "hello", "v": 1, "id": self.cfg.id, "name": self.cfg.name,
                                 "auth": auth, "salt": self.cfg.salt, "nonce": b64(nonce)}))
            if auth:
                c.settimeout(30)
                hello = json.loads(ch.read())
                cn = unb64(hello["nonce"]); proof = unb64(hello["proof"])
                master = pbkdf2(self.cfg.pin, salt)
                enc = hmac256(master, b"enc", nonce, cn); mac = hmac256(master, b"mac", nonce, cn)
                if self._locked() or not same(proof, hmac256(mac, b"cliente")):
                    if not self._locked(): self._fail()
                    ch.write(json.dumps({"t": "denied", "locked": self._locked()})); self.log("%s: PIN incorrecto" % who); return
                ch.set_keys(enc, mac); c.settimeout(None)
            ch.write(json.dumps({"t": "info", "id": self.cfg.id, "name": self.cfg.name, "os": os_name(),
                                 "mac": local_macs(), "monitors": len(monitors()), "ver": VERSION}))
            self.clients.append(who); added = True; self.on_clients(); self.log("%s conectado" % who)
            while self.running:
                text = ch.read()
                try: reply = self.cmds.run(json.loads(text))
                except Exception as e: reply = {"t": "error", "msg": str(e)}
                if reply is not None: ch.write(json.dumps(reply))
        except Exception:
            pass
        finally:
            try: c.close()
            except Exception: pass
            if added:
                try: self.clients.remove(who)
                except ValueError: pass
                self.on_clients(); self.log("%s desconectado" % who)

# ----------------------------- cliente -----------------------------
def discover(timeout=1.6):
    found = {}
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1); s.settimeout(0.3)
        msg = b"SYNCO?"; targets = {"255.255.255.255"}
        try:
            if psutil:
                for name, addrs in psutil.net_if_addrs().items():
                    for a in addrs:
                        if getattr(a, "family", None) == socket.AF_INET and getattr(a, "broadcast", None): targets.add(a.broadcast)
        except Exception: pass
        end = time.time() + timeout; nxt = 0
        while time.time() < end:
            if time.time() >= nxt:
                for t in targets:
                    try: s.sendto(msg, (t, PORT_DISC))
                    except Exception: pass
                nxt = time.time() + 0.5
            try:
                data, addr = s.recvfrom(8192)
                o = json.loads(data.decode("utf-8"))
                if o.get("t") != "synco": continue
                host = addr[0]; sid = o.get("id", host)
                if sid not in found or host.startswith(("192.168.", "10.")):
                    found[sid] = {"id": sid, "name": o.get("name", host), "host": host, "port": o.get("port", PORT_CTL),
                                  "secure": o.get("secure", False), "mac": o.get("mac", [])}
            except socket.timeout: continue
            except Exception: continue
        s.close()
    except Exception: pass
    return list(found.values())

class ClientConn:
    def __init__(self):
        self.sock = None; self.ch = None; self.info = {}; self.alive = False
        self.on_msg = lambda o: None; self.on_close = lambda: None
        self.gen = 0; self._wq = queue.Queue()
    def connect(self, host, port, pin=None, timeout=4.0):
        self.gen += 1; my = self.gen
        s = socket.socket(socket.AF_INET, socket.SOCK_STREAM); s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        s.settimeout(timeout); s.connect((host, port)); s.settimeout(None)
        ch = Channel(s, write_dir=0, read_dir=1)
        hello = json.loads(ch.read())
        secure = hello.get("auth", False)
        if secure:
            if not pin: s.close(); raise PermissionError("PIN requerido")
            salt = unb64(hello["salt"]); master = pbkdf2(pin, salt)
            sn = unb64(hello["nonce"]); cn = rand(16)
            enc = hmac256(master, b"enc", sn, cn); mac = hmac256(master, b"mac", sn, cn)
            ch.write(json.dumps({"nonce": b64(cn), "proof": b64(hmac256(mac, b"cliente"))}))
            ch.set_keys(enc, mac)
            try:
                first = json.loads(ch.read())
            except Exception:
                # PIN incorrecto: el servidor manda "denied" en texto plano y la firma no valida.
                s.close(); raise PermissionError("PIN incorrecto")
            if first.get("t") == "denied":
                s.close(); raise PermissionError("PIN incorrecto" + (" (bloqueado)" if first.get("locked") else ""))
            info = first
        else:
            info = json.loads(ch.read())
        self.sock = s; self.ch = ch; self.info = info if isinstance(info, dict) else {}; self.alive = True
        threading.Thread(target=self._reader, args=(my,), daemon=True).start()
        threading.Thread(target=self._writer, args=(my,), daemon=True).start()
        return self.info
    def _reader(self, my):
        try:
            while self.alive and my == self.gen:
                o = json.loads(self.ch.read()); self.on_msg(o)
        except Exception: pass
        finally:
            if my == self.gen: self.close()
    def _writer(self, my):
        try:
            while self.alive and my == self.gen:
                try: m = self._wq.get(timeout=20)
                except queue.Empty: m = json.dumps({"a": "ping"})
                self.ch.write(m)
        except Exception: pass
    def send(self, a, **kw):
        if not self.alive: return
        o = {"a": a}; o.update(kw); self._wq.put(json.dumps(o))
    def close(self):
        if not self.alive and self.sock is None: return
        self.alive = False; self.gen += 1
        try: self.sock.close()
        except Exception: pass
        self.on_close()

# ----------------------------- GUI -----------------------------
import tkinter as tk
from tkinter import ttk, messagebox, simpledialog

# Paleta igual al receptor de Windows.
BG = "#0e1116"; CARD = "#171c24"; CHIP = "#1e252f"; LINE = "#263040"
FG = "#e6edf3"; MUT = "#8b98a9"; ACC = "#7dd3fc"; ONACC = "#0b2a3a"; GREEN = "#4ade80"; DANGER = "#f87171"
PANEL = CARD   # compatibilidad
UIFONT = "Segoe UI" if IS_WIN else "DejaVu Sans"

def _font(sz, bold=False): return (UIFONT, sz, "bold" if bold else "normal")

# Rectángulo redondeado en un Canvas (esquinas suaves).
def rrect(cv, x1, y1, x2, y2, r, **kw):
    p = [x1 + r, y1, x2 - r, y1, x2, y1, x2, y1 + r, x2, y2 - r, x2, y2,
         x2 - r, y2, x1 + r, y2, x1, y2, x1, y2 - r, x1, y1 + r, x1, y1]
    return cv.create_polygon(p, smooth=True, **kw)

# Botón plano (celeste o gris) con hover.
def gbtn(parent, text, cmd, primary=False):
    bg = ACC if primary else CHIP
    fg = ONACC if primary else FG
    hv = "#a5e1fd" if primary else "#283040"
    b = tk.Button(parent, text=text, command=cmd, bg=bg, fg=fg, bd=0, relief="flat",
                  activebackground=hv, activeforeground=fg, cursor="hand2",
                  font=_font(10, primary), padx=14, pady=5, highlightthickness=0)
    b.bind("<Enter>", lambda e: b.config(bg=hv)); b.bind("<Leave>", lambda e: b.config(bg=bg))
    return b

# Interruptor redondeado.
class Toggle(tk.Canvas):
    def __init__(self, master, on=False, cmd=None, bg=CARD):
        super().__init__(master, width=46, height=26, bg=bg, highlightthickness=0, bd=0)
        self.on = on; self.cmd = cmd; self.bind("<Button-1>", self._t); self._draw()
    def _draw(self):
        self.delete("all")
        rrect(self, 2, 2, 44, 24, 11, fill=ACC if self.on else LINE, outline="")
        x = 28 if self.on else 5
        self.create_oval(x, 5, x + 16, 21, fill=ONACC if self.on else MUT, outline="")
    def _t(self, e):
        self.on = not self.on; self._draw()
        if self.cmd: self.cmd(self.on)

# Tarjeta con fondo redondeado (se dibuja sobre el fondo de la ventana).
class Card(tk.Canvas):
    def __init__(self, master, w, h):
        super().__init__(master, width=w, height=h, bg=BG, highlightthickness=0, bd=0)
        rrect(self, 1, 1, w - 1, h - 1, 16, fill=CARD, outline=LINE)

# Fila de una PC remota, estilo DualScreen (chip con ícono, nombre, estado y flecha).
class DeviceCard(tk.Canvas):
    def __init__(self, master, dev, on_open, w=392):
        super().__init__(master, width=w, height=56, bg=CARD, highlightthickness=0, bd=0, cursor="hand2")
        self.dev = dev; self.on_open = on_open; self.w = w
        self.bind("<Enter>", lambda e: self._draw(True))
        self.bind("<Leave>", lambda e: self._draw(False))
        self.bind("<Button-1>", lambda e: on_open(dev))
        self._draw(False)
    def _draw(self, hv):
        self.delete("all"); w = self.w
        rrect(self, 1, 1, w - 1, 52, 12, fill="#232c38" if hv else CHIP, outline=ACC if hv else LINE)
        rrect(self, 10, 8, 50, 48, 10, fill="#2c3542", outline="")
        self.create_rectangle(19, 19, 41, 33, outline=ACC, width=2)
        self.create_rectangle(27, 33, 33, 37, fill=ACC, outline="")
        self.create_rectangle(22, 37, 38, 39, fill=ACC, outline="")
        self.create_text(62, 16, anchor="w", text=self.dev.get("name", "PC"), fill=FG, font=_font(11, True))
        online = self.dev.get("online", True)
        self.create_oval(63, 33, 71, 41, fill=GREEN if online else MUT, outline="")
        if online:
            st = (self.dev.get("host", "") + " · pide PIN") if self.dev.get("secure") else self.dev.get("host", "")
        else:
            st = "Guardada · " + self.dev.get("host", "")
        self.create_text(78, 37, anchor="w", text=st, fill=MUT, font=_font(8))
        self.create_text(w - 18, 27, text="›", fill=ACC if hv else MUT, font=_font(16, True))

TK2NAME = {"Return": "ENTER", "BackSpace": "BACK", "Tab": "TAB", "Escape": "ESC", "space": "SPACE",
    "Delete": "DELETE", "Insert": "INSERT", "Home": "HOME", "End": "END", "Prior": "PGUP", "Next": "PGDN",
    "Up": "UP", "Down": "DOWN", "Left": "LEFT", "Right": "RIGHT", "Print": "PRINTSCREEN", "Caps_Lock": "CAPSLOCK",
    "F1": "F1", "F2": "F2", "F3": "F3", "F4": "F4", "F5": "F5", "F6": "F6", "F7": "F7", "F8": "F8",
    "F9": "F9", "F10": "F10", "F11": "F11", "F12": "F12"}

class RemoteViewer(tk.Toplevel):
    QUALITY = {"Baja": (55, 1100), "Media": (72, 1500), "Alta": (85, 1920)}

    def __init__(self, master, sv, pin=None):
        super().__init__(master)
        self.sv = sv; self.conn = ClientConn(); self.running = True
        self.tkimg = None; self.rw = self.rh = 1; self.sw = self.sh = 1
        self.ox = self.oy = 0; self.mon = 0; self.nmon = 1
        self.q, self.maxw = self.QUALITY["Media"]
        self._inflight = 0; self._ilock = threading.Lock(); self._wake = threading.Event()
        self._frame = None; self._flock = threading.Lock(); self._last_move = 0.0; self._maxed = False
        self.title("SYNCO — " + sv.get("name", sv.get("host", "")))
        self.configure(bg=BG); self.geometry("1100x680"); self.minsize(560, 380)
        try: self.iconphoto(False, _TKROOT.iconph) if hasattr(_TKROOT, "iconph") else None
        except Exception: pass

        bar = tk.Frame(self, bg=CARD); bar.pack(fill="x")
        tk.Label(bar, text=sv.get("name", sv.get("host", "")), bg=CARD, fg=FG, font=_font(10, True)).pack(side="left", padx=12, pady=7)
        gbtn(bar, "Maximizar", self.toggle_max).pack(side="right", padx=(4, 10), pady=6)
        self.mon_btn = gbtn(bar, "Monitor 1", self.next_mon); self.mon_btn.pack(side="right", padx=4, pady=6)
        self.qbtn = gbtn(bar, "Calidad: Media", self.cycle_quality); self.qbtn.pack(side="right", padx=4, pady=6)
        self.status = tk.Label(bar, text="Conectando…", bg=CARD, fg=MUT, font=_font(9)); self.status.pack(side="right", padx=10)

        self.canvas = tk.Canvas(self, bg=BG, highlightthickness=0, cursor="arrow"); self.canvas.pack(fill="both", expand=True)
        self.canvas.bind("<Motion>", self.on_motion)
        self.canvas.bind("<ButtonPress-1>", lambda e: self.on_press(e, "l")); self.canvas.bind("<ButtonRelease-1>", lambda e: self.on_release(e, "l"))
        self.canvas.bind("<ButtonPress-3>", lambda e: self.on_press(e, "r")); self.canvas.bind("<ButtonRelease-3>", lambda e: self.on_release(e, "r"))
        self.canvas.bind("<ButtonPress-2>", lambda e: self.on_press(e, "m")); self.canvas.bind("<ButtonRelease-2>", lambda e: self.on_release(e, "m"))
        self.canvas.bind("<Double-Button-1>", lambda e: self.conn.send("mc", b="l", n=2))
        self.canvas.bind("<MouseWheel>", lambda e: self.conn.send("ms", y=int(e.delta)))
        self.canvas.bind("<Button-4>", lambda e: self.conn.send("ms", y=120)); self.canvas.bind("<Button-5>", lambda e: self.conn.send("ms", y=-120))
        self.bind("<KeyPress>", self.on_key)
        self.protocol("WM_DELETE_WINDOW", self.close)
        self.conn.on_msg = self._on_msg
        self.conn.on_close = lambda: self.after(0, lambda: self.status.config(text="Desconectado"))
        threading.Thread(target=self._connect, args=(pin,), daemon=True).start()
        self.after(16, self._pump)

    def _connect(self, pin):
        try:
            info = self.conn.connect(self.sv["host"], self.sv.get("port", PORT_CTL), pin)
            self.nmon = int(info.get("monitors", 1) or 1)
            self.after(0, lambda: self.status.config(text="Conectado"))
            threading.Thread(target=self._stream, daemon=True).start()
        except PermissionError:
            self.after(0, self._ask_pin)
        except Exception as e:
            self.after(0, lambda: (messagebox.showerror("SYNCO", "No se pudo conectar:\n%s" % e, parent=self), self.close()))

    def _ask_pin(self):
        pin = simpledialog.askstring("PIN", "Escribí el PIN de %s:" % self.sv.get("name", "la PC"), parent=self, show="*")
        if not pin: self.close(); return
        threading.Thread(target=self._connect, args=(pin,), daemon=True).start()

    def _target_w(self):
        try: w = self.canvas.winfo_width()
        except Exception: w = 1280
        return max(640, min(self.maxw, w))

    # Pedidos encauzados: mantiene 2 capturas en vuelo (sin sleep fijo) para máxima fluidez en la LAN.
    def _stream(self):
        while self.running and self.conn.alive:
            send = 0
            with self._ilock:
                send = 2 - self._inflight
                if send > 0: self._inflight += send
            if send > 0:
                w = self._target_w()
                for _ in range(send): self.conn.send("scr", mon=self.mon, w=w, q=self.q)
            self._wake.wait(0.25); self._wake.clear()

    def _on_msg(self, o):
        if o.get("t") != "scr" or not o.get("img"): return
        with self._ilock:
            if self._inflight > 0: self._inflight -= 1
        self._wake.set()
        try:
            im = Image.open(io.BytesIO(base64.b64decode(o["img"]))).convert("RGB")
            self.sw = o.get("sw", im.width); self.sh = o.get("sh", im.height)
            with self._flock: self._frame = im
        except Exception: pass

    def _pump(self):
        if not self.running: return
        im = None
        with self._flock:
            if self._frame is not None: im = self._frame; self._frame = None
        if im is not None: self._show(im)
        self.after(16, self._pump)

    def _show(self, im):
        cw = max(1, self.canvas.winfo_width()); chh = max(1, self.canvas.winfo_height())
        k = min(cw / im.width, chh / im.height)
        nw, nh = max(1, int(im.width * k)), max(1, int(im.height * k))
        if (nw, nh) != (im.width, im.height): im = im.resize((nw, nh), Image.BILINEAR)
        self.ox = (cw - nw) // 2; self.oy = (chh - nh) // 2; self.rw = nw; self.rh = nh
        self.tkimg = ImageTk.PhotoImage(im)
        self.canvas.delete("all"); self.canvas.create_image(self.ox, self.oy, anchor="nw", image=self.tkimg)

    def _map(self, x, y):
        fx = (x - self.ox) / self.rw if self.rw else 0
        fy = (y - self.oy) / self.rh if self.rh else 0
        return max(0.0, min(1.0, fx)), max(0.0, min(1.0, fy))

    def on_motion(self, e):
        now = time.time()
        if now - self._last_move < 0.016: return
        self._last_move = now
        fx, fy = self._map(e.x, e.y); self.conn.send("mabs", mon=self.mon, fx=fx, fy=fy)

    def on_press(self, e, b):
        self.focus_set(); fx, fy = self._map(e.x, e.y)
        self.conn.send("mabs", mon=self.mon, fx=fx, fy=fy); self.conn.send("md", b=b)

    def on_release(self, e, b): self.conn.send("mu", b=b)

    def on_key(self, e):
        name = TK2NAME.get(e.keysym)
        mods = []
        if e.state & 0x4: mods.append("CTRL")
        if e.state & 0x8 or e.state & 0x80: mods.append("ALT")
        if mods and (name or (e.char and e.char.strip())):
            self.conn.send("kc", keys=mods + [name or e.char.upper()]); return
        if name: self.conn.send("k", k=name)
        elif e.char and e.char.isprintable() and e.char.strip(): self.conn.send("txt", s=e.char)

    def cycle_quality(self):
        order = ["Baja", "Media", "Alta"]
        cur = next((k for k, v in self.QUALITY.items() if v == (self.q, self.maxw)), "Media")
        nxt = order[(order.index(cur) + 1) % len(order)]
        self.q, self.maxw = self.QUALITY[nxt]; self.qbtn.config(text="Calidad: " + nxt)

    def next_mon(self):
        if self.nmon > 1: self.mon = (self.mon + 1) % self.nmon; self.mon_btn.config(text="Monitor %d" % (self.mon + 1))

    def toggle_max(self):
        self._maxed = not self._maxed
        try: self.attributes("-zoomed", self._maxed)
        except Exception:
            try: self.state("zoomed" if self._maxed else "normal")
            except Exception: self.attributes("-fullscreen", self._maxed)

    def close(self):
        self.running = False
        try: self.conn.close()
        except Exception: pass
        try: self.destroy()
        except Exception: pass

class SettingsDialog(tk.Toplevel):
    def __init__(self, master, cfg):
        super().__init__(master); self.cfg = cfg
        self.title("Ajustes"); self.configure(bg=BG); self.resizable(False, False); self.transient(master)
        h = 300 if not IS_WIN else 150
        self.geometry("360x%d" % h)
        c = Card(self, 320, h - 40); c.pack(padx=20, pady=20)
        c.create_text(16, 14, anchor="w", text="Nombre de este equipo", fill=MUT, font=_font(9))
        self.nv = tk.StringVar(value=cfg.name)
        e = tk.Entry(c, textvariable=self.nv, bg=CHIP, fg=FG, insertbackground=FG, bd=0, relief="flat", font=_font(11))
        c.create_window(16, 36, anchor="nw", window=e, width=200, height=30)
        c.create_window(224, 35, anchor="nw", window=gbtn(c, "Guardar", self._save))
        if not IS_WIN:
            c.create_text(16, 92, anchor="w", text="Iniciar con el sistema", fill=FG, font=_font(10))
            self.atg = Toggle(c, on=self._auto_on(), cmd=self._set_auto)
            c.create_window(250, 80, anchor="nw", window=self.atg)
            c.create_text(16, 136, anchor="w", text="Versión %s" % VERSION, fill=MUT, font=_font(9))
            self.upd_btn = gbtn(c, "Buscar actualizaciones", self._check_updates)
            c.create_window(16, 152, anchor="nw", window=self.upd_btn)
            c.create_window(16, 206, anchor="nw", window=gbtn(c, "Listo", self.destroy, primary=True))
        else:
            c.create_window(16, 80, anchor="nw", window=gbtn(c, "Listo", self.destroy, primary=True))

    def _check_updates(self):
        try: self.upd_btn.config(text="Buscando…")
        except Exception: pass
        self.master._check_updates(done=lambda msg: self._upd_result(msg))

    def _upd_result(self, msg):
        try: self.upd_btn.config(text=msg or "Buscar actualizaciones")
        except Exception: pass

    def _save(self):
        self.cfg.name = self.nv.get().strip() or self.cfg.name; self.cfg.save()

    def _auto_file(self):
        return os.path.join(os.path.expanduser("~"), ".config", "autostart", "synco.desktop")

    def _auto_on(self):
        return os.path.exists(self._auto_file())

    def _set_auto(self, on):
        f = self._auto_file()
        if on:
            try:
                os.makedirs(os.path.dirname(f), exist_ok=True)
                with open(f, "w") as fp:
                    fp.write("[Desktop Entry]\nType=Application\nName=SYNCO\nExec=synco\n"
                             "Terminal=false\nX-GNOME-Autostart-enabled=true\n")
            except Exception: pass
        else:
            try: os.remove(f)
            except Exception: pass


class MainWindow(tk.Tk):
    def __init__(self):
        super().__init__()
        global _TKROOT; _TKROOT = self
        self.cfg = Config()
        self.backend = WinBackend() if IS_WIN else LinuxBackend()
        self.server = Server(self.cfg, self.backend, log=self._log)
        self.server.on_clients = lambda: self.after(0, self._refresh_clients)
        self._devs = {}
        self.title("SYNCO Escritorio"); self.configure(bg=BG)
        self.geometry("460x716"); self.minsize(440, 664)
        self._build()
        self.server.start()
        self.after(300, self.scan)
        self._tray = None
        self._start_tray()
        # La X minimiza a la bandeja si hay bandeja; si no, cierra.
        self.protocol("WM_DELETE_WINDOW", self._on_close)

    def _build(self):
        x = 20; w = 420
        hdr = tk.Frame(self, bg=BG); hdr.pack(fill="x", padx=x, pady=(16, 0))
        tk.Label(hdr, text="SYNCO", bg=BG, fg=FG, font=_font(18, True)).pack(side="left")
        g = tk.Label(hdr, text="⚙", bg=BG, fg=MUT, font=_font(15), cursor="hand2"); g.pack(side="right")
        g.bind("<Button-1>", lambda e: self._settings())
        g.bind("<Enter>", lambda e: g.config(fg=FG)); g.bind("<Leave>", lambda e: g.config(fg=MUT))
        tk.Label(self, text="Receptor y control remoto", bg=BG, fg=MUT, font=_font(9)).pack(anchor="w", padx=x)

        self.info = Card(self, w, 120); self.info.pack(padx=x, pady=(10, 8))
        self.info.create_text(16, 16, anchor="w", text=self.cfg.name, fill=FG, font=_font(13, True))
        self.info.create_text(16, 44, anchor="w", text="IP:    " + "     ·     ".join(self._ips()), fill=MUT, font=_font(9))
        self._cl = self.info.create_text(16, 70, anchor="w", text="Sin equipos conectados", fill=ACC, font=_font(9, True))
        self.info.create_text(16, 96, anchor="w", text="Versión %s    ·    puertos %d / %d" % (VERSION, PORT_CTL, PORT_DISC), fill=MUT, font=_font(8))

        self.pinc = Card(self, w, 134); self.pinc.pack(padx=x, pady=8)
        self.pinc.create_text(16, 14, anchor="w", text="PIN para conectar", fill=MUT, font=_font(9))
        self._pin = self.pinc.create_text(16, 30, anchor="nw", text="", fill=ACC, font=_font(24, True))
        self.pinc.create_window(w - 128, 56, anchor="nw", window=gbtn(self.pinc, "Nuevo PIN", self._new_pin))
        self.pinc.create_text(16, 106, anchor="w", text="Pedir PIN (opcional)", fill=FG, font=_font(10))
        self._pin_tg = Toggle(self.pinc, on=self.cfg.require_pin, cmd=self._toggle_pin)
        self.pinc.create_window(w - 58, 94, anchor="nw", window=self._pin_tg)

        self.ctrl = Card(self, w, 242); self.ctrl.pack(padx=x, pady=8)
        self.ctrl.create_text(16, 16, anchor="w", text="Ver y controlar otra PC", fill=FG, font=_font(11, True))
        self.ctrl.create_text(16, 38, anchor="w", text="Un clic abre su pantalla y la controlás desde acá", fill=MUT, font=_font(8))
        self.ctrl.create_window(w - 100, 14, anchor="nw", window=gbtn(self.ctrl, "Buscar", self.scan, primary=True))
        self.devbox = tk.Frame(self.ctrl, bg=CARD)
        self.ctrl.create_window(12, 60, anchor="nw", window=self.devbox, width=w - 24, height=142)
        self._empty = tk.Label(self.devbox, text="Buscando PCs en la red…", bg=CARD, fg=MUT, font=_font(9)); self._empty.pack(anchor="w", pady=8)
        self.ctrl.create_window(16, 210, anchor="nw", window=gbtn(self.ctrl, "Agregar por IP…", self._add_ip))

        self.status = tk.Label(self, text="Esperando conexiones en la red local…", bg=BG, fg=MUT, font=_font(8))
        self.status.pack(anchor="w", padx=x + 2, pady=(8, 0))
        self._show_pin()

    def _ips(self):
        r = []
        try:
            if psutil:
                for name, addrs in psutil.net_if_addrs().items():
                    for a in addrs:
                        if getattr(a, "family", None) == socket.AF_INET and not a.address.startswith("127."):
                            r.append(a.address)
        except Exception: pass
        return r or ["(desconocida)"]

    def _log(self, s):
        try: self.after(0, lambda: self.status.config(text=s))
        except Exception: pass

    def _refresh_clients(self):
        n = len(self.server.clients)
        self.info.itemconfig(self._cl, text="Sin equipos conectados" if n == 0 else "Conectado:  " + ",  ".join(self.server.clients))

    def _show_pin(self):
        if self.cfg.require_pin:
            self.pinc.itemconfig(self._pin, text="  ".join(self.cfg.pin), fill=ACC)
        else:
            self.pinc.itemconfig(self._pin, text="Sin PIN", fill=MUT)

    def _new_pin(self):
        self.cfg.pin = "%06d" % (struct.unpack("<I", rand(4))[0] % 1000000); self.cfg.save(); self._show_pin()

    def _toggle_pin(self, on):
        self.cfg.require_pin = on; self.cfg.save(); self._show_pin()

    def scan(self):
        self._devs = {}
        for s in self.cfg.servers:
            d = dict(s); d["online"] = False; self._devs[s.get("id") or s.get("host")] = d
        self._render()
        threading.Thread(target=self._scan_bg, daemon=True).start()

    def _scan_bg(self):
        for sv in discover(): self.after(0, lambda s=sv: self._found(s))

    def _found(self, sv):
        key = sv.get("id") or sv.get("host"); d = dict(sv); d["online"] = True; self._devs[key] = d
        self.cfg.upsert({"id": sv.get("id", ""), "name": sv.get("name", ""), "host": sv.get("host", ""),
                         "port": sv.get("port", PORT_CTL), "secure": sv.get("secure", False)})
        self._render()

    def _render(self):
        for ch in self.devbox.winfo_children(): ch.destroy()
        devs = sorted(self._devs.values(), key=lambda d: 0 if d.get("online") else 1)
        if not devs:
            tk.Label(self.devbox, text="No se encontraron PCs en la red.", bg=CARD, fg=MUT, font=_font(9)).pack(anchor="w", pady=8); return
        for d in devs:
            DeviceCard(self.devbox, d, self._open).pack(fill="x", pady=3)

    def _open(self, dev):
        RemoteViewer(self, dev, pin=None)

    def _add_ip(self):
        ip = simpledialog.askstring("Agregar PC", "Dirección IP de la PC:", parent=self)
        if not ip: return
        sv = {"id": "", "name": ip, "host": ip, "port": PORT_CTL, "secure": False}
        self.cfg.upsert(sv); d = dict(sv); d["online"] = False; self._devs[ip] = d; self._render()

    def _settings(self):
        SettingsDialog(self, self.cfg)

    # ----- bandeja del sistema -----
    def _tray_img(self):
        for p in ("/usr/share/icons/hicolor/256x256/apps/synco.png",
                  os.path.join(os.path.dirname(os.path.abspath(__file__)), "icono.png"),
                  os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "icono.png")):
            try: return Image.open(p).convert("RGBA")
            except Exception: pass
        im = Image.new("RGBA", (64, 64), (0, 0, 0, 0)); d = ImageDraw.Draw(im)
        d.rounded_rectangle([6, 6, 58, 58], radius=14, fill=(125, 211, 252, 255))
        d.ellipse([24, 24, 40, 40], fill=(11, 42, 58, 255))
        return im

    def _start_tray(self):
        if not pystray:
            return
        try:
            menu = pystray.Menu(
                pystray.MenuItem("Abrir SYNCO", lambda i=None: self.after(0, self._show_window), default=True),
                pystray.MenuItem("Buscar actualizaciones", lambda i=None: self.after(0, self._check_updates)),
                pystray.MenuItem("Cerrar", lambda i=None: self.after(0, self._quit_app)),
            )
            self._tray = pystray.Icon("synco", self._tray_img(), "SYNCO", menu)
            threading.Thread(target=self._tray.run, daemon=True).start()
        except Exception:
            self._tray = None

    def _on_close(self):
        # La X: si hay bandeja, se minimiza ahí (sin pestaña en la barra de tareas); si no, cierra.
        if self._tray:
            self.withdraw()
        else:
            self._quit_app()

    def _show_window(self):
        try:
            self.deiconify(); self.lift(); self.focus_force()
        except Exception: pass

    def _check_updates(self, done=None):
        # done(msg): callback opcional para mostrar el resultado en un botón (Ajustes).
        def work():
            try:
                import urllib.request, json, re
                req = urllib.request.Request(
                    "https://api.github.com/repos/devecchianderson12-web/SYNCO/releases/latest",
                    headers={"User-Agent": "SYNCO"})
                data = json.load(urllib.request.urlopen(req, timeout=8))
                tag = data.get("tag_name", ""); m = re.search(r"(\d+)\s*$", tag)
                remote = int(m.group(1)) if m else 0
                local = int(VERSION) if str(VERSION).isdigit() else 0
                deb = None
                for a in data.get("assets", []):
                    if str(a.get("name", "")).endswith(".deb"):
                        deb = a.get("browser_download_url"); break
                if remote > local and deb:
                    if done: self.after(0, lambda: done("Actualizar a %s" % tag))
                    self.after(0, lambda: self._update_available(tag, deb))
                elif remote > local:
                    if done: self.after(0, lambda: done("Nueva versión en GitHub"))
                    self.after(0, lambda: messagebox.showinfo("SYNCO", "Hay una versión nueva (%s) pero no encontré el .deb." % tag, parent=self))
                else:
                    if done: self.after(0, lambda: done("Estás al día (%s)" % VERSION))
                    else: self.after(0, lambda: messagebox.showinfo("SYNCO", "Ya tenés la última versión (%s)." % VERSION, parent=self))
            except Exception as e:
                if done: self.after(0, lambda: done("No se pudo verificar"))
                else: self.after(0, lambda: messagebox.showerror("SYNCO", "No se pudo verificar: %s" % e, parent=self))
        threading.Thread(target=work, daemon=True).start()

    def _update_available(self, tag, deb_url):
        self._show_window()
        if messagebox.askyesno("SYNCO",
                               "Hay una versión nueva: %s.\n\n¿Actualizar ahora desde la app?\n"
                               "El sistema te va a pedir la contraseña para instalar." % tag, parent=self):
            threading.Thread(target=self._do_update, args=(deb_url,), daemon=True).start()

    def _do_update(self, deb_url):
        import urllib.request, tempfile
        try:
            self.after(0, lambda: self._log("Descargando actualización…"))
            f = os.path.join(tempfile.gettempdir(), "synco_update.deb")
            urllib.request.urlretrieve(deb_url, f)
            self.after(0, lambda: self._log("Instalando (ingresá la contraseña del sistema)…"))
            # pkexec abre el diálogo gráfico del sistema: la contraseña la pone el usuario, no la app.
            r = subprocess.run(["pkexec", "apt-get", "install", "-y", f], capture_output=True, text=True)
            if r.returncode != 0:
                r = subprocess.run(["pkexec", "dpkg", "-i", f], capture_output=True, text=True)
            if r.returncode == 0:
                self.after(0, self._update_done)
            else:
                err = (r.stderr or r.stdout or "error desconocido").strip()[:400]
                self.after(0, lambda: (self._log("Falló la actualización"),
                                       messagebox.showerror("SYNCO", "No se pudo instalar:\n%s" % err, parent=self)))
        except Exception as e:
            self.after(0, lambda: (self._log("Error al actualizar"),
                                   messagebox.showerror("SYNCO", "Error al actualizar: %s" % e, parent=self)))

    def _update_done(self):
        self._log("Actualizado")
        if messagebox.askyesno("SYNCO", "Actualizado correctamente. ¿Reiniciar SYNCO ahora?", parent=self):
            self._restart()

    def _restart(self):
        try: subprocess.Popen(["synco"])
        except Exception:
            try: subprocess.Popen([sys.executable, os.path.abspath(__file__)])
            except Exception: pass
        self._quit_app()

    def _quit_app(self):
        try:
            if self._tray: self._tray.stop()
        except Exception: pass
        try: self.server.stop()
        except Exception: pass
        self.destroy()

def main():
    MainWindow().mainloop()

if __name__ == "__main__":
    main()
