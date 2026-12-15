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

BG = "#15161a"; PANEL = "#1e2026"; FG = "#e8e8ea"; MUT = "#9aa0ab"; ACC = "#4da3ff"

TK2NAME = {"Return": "ENTER", "BackSpace": "BACK", "Tab": "TAB", "Escape": "ESC", "space": "SPACE",
    "Delete": "DELETE", "Insert": "INSERT", "Home": "HOME", "End": "END", "Prior": "PGUP", "Next": "PGDN",
    "Up": "UP", "Down": "DOWN", "Left": "LEFT", "Right": "RIGHT", "Print": "PRINTSCREEN", "Caps_Lock": "CAPSLOCK",
    "F1": "F1", "F2": "F2", "F3": "F3", "F4": "F4", "F5": "F5", "F6": "F6", "F7": "F7", "F8": "F8",
    "F9": "F9", "F10": "F10", "F11": "F11", "F12": "F12"}

class RemoteViewer(tk.Toplevel):
    def __init__(self, master, sv, pin=None):
        super().__init__(master)
        self.sv = sv; self.conn = ClientConn(); self.running = True
        self.tkimg = None; self.draw = (0, 0, 1, 1)
        self.sw = self.sh = 1; self.mon = 0; self.nmon = 1; self.q = 60
        self.title("SYNCO — " + sv.get("name", sv.get("host", "")))
        self.configure(bg="#0b0c0f"); self.geometry("1100x680")
        bar = tk.Frame(self, bg=PANEL); bar.pack(fill="x")
        tk.Label(bar, text=sv.get("name", sv.get("host", "")), bg=PANEL, fg=FG, font=("Segoe UI", 10, "bold")).pack(side="left", padx=10, pady=6)
        tk.Button(bar, text="Maximizar", command=self.toggle_max, bg="#2a2d36", fg=FG, bd=0, padx=10, pady=4, cursor="hand2").pack(side="right", padx=6)
        self.mon_btn = tk.Button(bar, text="Monitor 1", command=self.next_mon, bg="#2a2d36", fg=FG, bd=0, padx=10, pady=4, cursor="hand2")
        self.mon_btn.pack(side="right", padx=6)
        self.status = tk.Label(bar, text="Conectando...", bg=PANEL, fg=MUT, font=("Segoe UI", 9)); self.status.pack(side="right", padx=10)
        self.canvas = tk.Canvas(self, bg="#0b0c0f", highlightthickness=0, cursor="tcross"); self.canvas.pack(fill="both", expand=True)
        self.canvas.bind("<Motion>", self.on_motion)
        self.canvas.bind("<Button-1>", lambda e: self.on_click(e, "l")); self.canvas.bind("<Button-3>", lambda e: self.on_click(e, "r"))
        self.canvas.bind("<Button-2>", lambda e: self.on_click(e, "m"))
        self.canvas.bind("<Double-Button-1>", lambda e: self.conn.send("mc", b="l", n=2))
        self.canvas.bind("<MouseWheel>", lambda e: self.conn.send("ms", y=int(e.delta)))
        self.canvas.bind("<Button-4>", lambda e: self.conn.send("ms", y=120)); self.canvas.bind("<Button-5>", lambda e: self.conn.send("ms", y=-120))
        self.bind("<Key>", self.on_key)
        self.protocol("WM_DELETE_WINDOW", self.close)
        self._maxed = False
        self.conn.on_msg = self._on_msg
        self.conn.on_close = lambda: self.after(0, lambda: self.status.config(text="Desconectado"))
        self._frame_q = queue.Queue(maxsize=2)
        threading.Thread(target=self._connect, args=(pin,), daemon=True).start()
        self.after(60, self._pump)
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
        pin = simpledialog.askstring("PIN", "Escribi el PIN que muestra %s:" % self.sv.get("name", "la PC"), parent=self, show="*")
        if not pin: self.close(); return
        threading.Thread(target=self._connect, args=(pin,), daemon=True).start()
    def _stream(self):
        while self.running and self.conn.alive:
            try:
                w = max(640, int(self.canvas.winfo_width())) or 1280
                self.conn.send("scr", mon=self.mon, w=min(1920, w), q=self.q)
            except Exception: pass
            time.sleep(0.12)
    def _on_msg(self, o):
        if o.get("t") == "scr" and o.get("img"):
            try:
                im = Image.open(io.BytesIO(base64.b64decode(o["img"]))).convert("RGB")
                self.sw = o.get("sw", im.width); self.sh = o.get("sh", im.height)
                if not self._frame_q.full(): self._frame_q.put(im)
            except Exception: pass
    def _pump(self):
        if not self.running: return
        try:
            while True:
                im = self._frame_q.get_nowait(); self._show(im)
        except queue.Empty: pass
        self.after(30, self._pump)
    def _show(self, im):
        cw = max(1, self.canvas.winfo_width()); chh = max(1, self.canvas.winfo_height())
        k = min(cw / im.width, chh / im.height); nw, nh = max(1, int(im.width * k)), max(1, int(im.height * k))
        ox, oy = (cw - nw) // 2, (chh - nh) // 2
        self.tkimg = ImageTk.PhotoImage(im.resize((nw, nh), Image.BILINEAR)); self.canvas.delete("all")
        self.canvas.create_image(ox, oy, anchor="nw", image=self.tkimg)
        self.draw = (ox, oy, nw / self.sw if self.sw else 1, nh / self.sh if self.sh else 1)
    def _map(self, x, y):
        ox, oy, sx, sy = self.draw
        fx = (x - ox) / (self.sw * sx) if sx else 0; fy = (y - oy) / (self.sh * sy) if sy else 0
        return max(0.0, min(1.0, fx)), max(0.0, min(1.0, fy))
    def on_motion(self, e):
        fx, fy = self._map(e.x, e.y); self.conn.send("mabs", mon=self.mon, fx=fx, fy=fy)
    def on_click(self, e, b):
        fx, fy = self._map(e.x, e.y); self.conn.send("mabs", mon=self.mon, fx=fx, fy=fy); self.conn.send("mc", b=b, n=1); self.focus_set()
    def on_key(self, e):
        name = TK2NAME.get(e.keysym)
        if name: self.conn.send("k", k=name)
        elif e.char and e.char.isprintable() and e.char.strip(): self.conn.send("txt", s=e.char)
    def next_mon(self):
        if self.nmon > 1: self.mon = (self.mon + 1) % self.nmon; self.mon_btn.config(text="Monitor %d" % (self.mon + 1))
    def toggle_max(self):
        self._maxed = not self._maxed
        try: self.state("zoomed" if self._maxed else "normal")
        except Exception: self.attributes("-fullscreen", self._maxed)
    def close(self):
        self.running = False
        try: self.conn.close()
        except Exception: pass
        try: self.destroy()
        except Exception: pass

class MainWindow(tk.Tk):
    def __init__(self):
        super().__init__()
        global _TKROOT; _TKROOT = self
        self.cfg = Config()
        self.backend = WinBackend() if IS_WIN else LinuxBackend()
        self.server = Server(self.cfg, self.backend, log=self._log)
        self.server.on_clients = lambda: self.after(0, self._refresh_clients)
        self._rows = {}; self._rowdata = {}
        self.title("SYNCO Escritorio"); self.configure(bg=BG); self.geometry("820x620"); self.minsize(760, 560)
        self._build()
        self.server.start()
        self.after(300, self.scan)
        self.protocol("WM_DELETE_WINDOW", self._quit)
    def _build(self):
        style = ttk.Style(self)
        try: style.theme_use("clam")
        except Exception: pass
        style.configure("TNotebook", background=BG, borderwidth=0)
        style.configure("TNotebook.Tab", background=PANEL, foreground=FG, padding=(16, 8))
        style.map("TNotebook.Tab", background=[("selected", ACC)], foreground=[("selected", "#0b1020")])
        style.configure("Treeview", background=PANEL, fieldbackground=PANEL, foreground=FG, borderwidth=0, rowheight=26)
        style.map("Treeview", background=[("selected", ACC)], foreground=[("selected", "#0b1020")])
        nb = ttk.Notebook(self); nb.pack(fill="both", expand=True, padx=10, pady=10)
        self.tab_srv = tk.Frame(nb, bg=BG); self.tab_rx = tk.Frame(nb, bg=BG)
        nb.add(self.tab_srv, text="Servidores"); nb.add(self.tab_rx, text="Este equipo")
        self._build_servers(self.tab_srv); self._build_receptor(self.tab_rx)
    def _build_servers(self, p):
        top = tk.Frame(p, bg=BG); top.pack(fill="x", pady=(4, 8))
        tk.Label(top, text="PCs en la red  (doble clic = escritorio remoto)", bg=BG, fg=MUT, font=("Segoe UI", 10)).pack(side="left")
        tk.Button(top, text="Buscar", command=self.scan, bg=ACC, fg="#0b1020", bd=0, padx=14, pady=6, cursor="hand2", font=("Segoe UI", 10, "bold")).pack(side="right")
        self.tree = ttk.Treeview(p, columns=("name", "host", "sec"), show="headings", height=14)
        for c, t, w in (("name", "Equipo", 260), ("host", "Direccion", 160), ("sec", "PIN", 80)):
            self.tree.heading(c, text=t); self.tree.column(c, width=w, anchor="w")
        self.tree.pack(fill="both", expand=True)
        self.tree.bind("<Double-1>", self._open_selected)
        self.tree.bind("<<TreeviewSelect>>", self._save_selected)
        bottom = tk.Frame(p, bg=BG); bottom.pack(fill="x", pady=6)
        tk.Button(bottom, text="Conectar", command=self._open_selected, bg="#2a2d36", fg=FG, bd=0, padx=12, pady=6, cursor="hand2").pack(side="left")
        tk.Button(bottom, text="Agregar por IP...", command=self._add_ip, bg="#2a2d36", fg=FG, bd=0, padx=12, pady=6, cursor="hand2").pack(side="left", padx=6)
        tk.Button(bottom, text="Quitar guardada", command=self._forget, bg="#2a2d36", fg=FG, bd=0, padx=12, pady=6, cursor="hand2").pack(side="left")
    def _build_receptor(self, p):
        tk.Label(p, text="Este equipo como receptor", bg=BG, fg=FG, font=("Segoe UI", 13, "bold")).pack(anchor="w", pady=(6, 2))
        tk.Label(p, text="Otros dispositivos (el celular o esta app) pueden controlar esta PC.", bg=BG, fg=MUT, font=("Segoe UI", 9)).pack(anchor="w")
        box = tk.Frame(p, bg=PANEL); box.pack(fill="x", pady=12)
        row = tk.Frame(box, bg=PANEL); row.pack(fill="x", padx=14, pady=(12, 4))
        tk.Label(row, text="Nombre:", bg=PANEL, fg=FG, width=10, anchor="w").pack(side="left")
        self.name_var = tk.StringVar(value=self.cfg.name)
        tk.Entry(row, textvariable=self.name_var, bg=BG, fg=FG, insertbackground=FG, bd=0).pack(side="left", fill="x", expand=True, ipady=4)
        tk.Button(row, text="Guardar", command=self._save_name, bg="#2a2d36", fg=FG, bd=0, padx=10, pady=3, cursor="hand2").pack(side="left", padx=6)
        row2 = tk.Frame(box, bg=PANEL); row2.pack(fill="x", padx=14, pady=4)
        self.pin_var = tk.BooleanVar(value=self.cfg.require_pin)
        tk.Checkbutton(row2, text="Pedir PIN para conectarse", variable=self.pin_var, command=self._toggle_pin,
                       bg=PANEL, fg=FG, selectcolor=BG, activebackground=PANEL, font=("Segoe UI", 9)).pack(side="left")
        self.pin_lbl = tk.Label(row2, text="PIN: %s" % self.cfg.pin, bg=PANEL, fg=ACC, font=("Consolas", 12, "bold")); self.pin_lbl.pack(side="right", padx=14)
        info = tk.Frame(box, bg=PANEL); info.pack(fill="x", padx=14, pady=(4, 12))
        tk.Label(info, text="Direccion de esta PC: %s   Puerto: %d" % (", ".join(self._ips()), PORT_CTL),
                 bg=PANEL, fg=MUT, font=("Segoe UI", 9)).pack(anchor="w")
        self.clients_lbl = tk.Label(p, text="Conectados: 0", bg=BG, fg=MUT, font=("Segoe UI", 9)); self.clients_lbl.pack(anchor="w", pady=4)
        tk.Label(p, text="Registro", bg=BG, fg=FG, font=("Segoe UI", 9, "bold")).pack(anchor="w", pady=(8, 2))
        self.logbox = tk.Text(p, height=8, bg=PANEL, fg=MUT, bd=0, font=("Consolas", 9)); self.logbox.pack(fill="both", expand=True)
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
        try: self.after(0, lambda: (self.logbox.insert("end", time.strftime("%H:%M:%S ") + s + "\n"), self.logbox.see("end")))
        except Exception: pass
    def _refresh_clients(self):
        self.clients_lbl.config(text="Conectados: %d" % len(self.server.clients))
    def scan(self):
        self.tree.delete(*self.tree.get_children()); self._rows = {}; self._rowdata = {}
        for s in self.cfg.servers: self._add_row(s)
        threading.Thread(target=self._scan_bg, daemon=True).start()
    def _scan_bg(self):
        for sv in discover():
            self.after(0, lambda s=sv: self._add_row(s))
    def _add_row(self, sv):
        key = sv.get("id") or sv.get("host")
        vals = (sv.get("name", ""), sv.get("host", ""), "Si" if sv.get("secure") else "No")
        if key in self._rows:
            self.tree.item(self._rows[key], values=vals); self._rowdata[key] = sv; return
        self._rows[key] = self.tree.insert("", "end", values=vals); self._rowdata[key] = sv
    def _selected_sv(self):
        sel = self.tree.selection()
        if not sel: return None
        for k, iid in self._rows.items():
            if iid == sel[0]: return self._rowdata.get(k)
        return None
    def _save_selected(self, e=None):
        sv = self._selected_sv()
        if sv: self.cfg.upsert({"id": sv.get("id", ""), "name": sv.get("name", ""), "host": sv.get("host", ""),
                                "port": sv.get("port", PORT_CTL), "secure": sv.get("secure", False)})
    def _open_selected(self, e=None):
        sv = self._selected_sv()
        if not sv: return
        self._save_selected(); RemoteViewer(self, sv, pin=None)
    def _add_ip(self):
        ip = simpledialog.askstring("Agregar PC", "Direccion IP de la PC:", parent=self)
        if not ip: return
        self.cfg.upsert({"id": "", "name": ip, "host": ip, "port": PORT_CTL, "secure": False}); self.scan()
    def _forget(self):
        sv = self._selected_sv()
        if sv and sv.get("id"): self.cfg.remove(sv["id"]); self.scan()
    def _save_name(self):
        self.cfg.name = self.name_var.get().strip() or self.cfg.name; self.cfg.save(); self._log("Nombre guardado")
    def _toggle_pin(self):
        self.cfg.require_pin = self.pin_var.get(); self.cfg.save()
        self._log("PIN " + ("activado" if self.cfg.require_pin else "desactivado"))
    def _quit(self):
        try: self.server.stop()
        except Exception: pass
        self.destroy()

def main():
    MainWindow().mainloop()

if __name__ == "__main__":
    main()
