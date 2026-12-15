#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Construye el paquete Debian (.deb) de SYNCO Escritorio sin depender de dpkg.
Funciona en Windows (para probar) y en el CI de Linux.

Uso:  python make_deb.py <version> <salida.deb>
El script toma synco.py (al lado) y el icono ../icono.png.
"""
import os, sys, io, gzip, tarfile, time, struct

HERE = os.path.dirname(os.path.abspath(__file__))
PKG = "synco"
MAINT = "SYNCO <devecchianderson12-web@users.noreply.github.com>"

CONTROL = """Package: synco
Version: {ver}
Section: net
Priority: optional
Architecture: all
Maintainer: {maint}
Depends: python3, python3-tk, python3-pil, python3-pil.imagetk, python3-psutil, python3-cryptography, xdotool, scrot, x11-utils
Recommends: playerctl, pulseaudio-utils, xclip, x11-xserver-utils, python3-pystray, gir1.2-ayatanaappindicator3-0.1, gir1.2-appindicator3-0.1
Installed-Size: {size}
Description: SYNCO Escritorio - control remoto de PC (receptor y cliente)
 Convierte esta PC en receptor para que el celular (o esta misma app) la controle,
 y como cliente descubre otras PCs en la red y abre su escritorio remoto.
 Misma red Wi-Fi; cifrado opcional con PIN.
"""

LAUNCHER = """#!/bin/sh
export SYNCO_VER={ver}
exec python3 /usr/lib/synco/synco.py "$@"
"""

DESKTOP = """[Desktop Entry]
Type=Application
Name=SYNCO
GenericName=Control remoto de PC
Comment=Receptor y cliente de escritorio remoto en la red local
Exec=synco
Icon=synco
Terminal=false
Categories=Utility;Network;RemoteAccess;
Keywords=remoto;control;escritorio;celular;
"""

POSTINST = """#!/bin/sh
set -e
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
  gtk-update-icon-cache -q /usr/share/icons/hicolor 2>/dev/null || true
fi
exit 0
"""


def _icon_png():
    src = os.path.join(HERE, "..", "icono.png")
    try:
        from PIL import Image
        im = Image.open(src).convert("RGBA")
        im = im.resize((256, 256), Image.LANCZOS)
        buf = io.BytesIO(); im.save(buf, "PNG"); return buf.getvalue()
    except Exception:
        with open(src, "rb") as f: return f.read()


def _tar_gz(entries):
    """entries: list of (name, data_bytes, mode, is_dir)."""
    raw = io.BytesIO()
    tf = tarfile.open(fileobj=raw, mode="w")
    for name, data, mode, is_dir in entries:
        ti = tarfile.TarInfo(name)
        ti.mtime = int(time.time()); ti.uid = ti.gid = 0; ti.uname = ti.gname = "root"
        if is_dir:
            ti.type = tarfile.DIRTYPE; ti.mode = mode; ti.size = 0
            tf.addfile(ti)
        else:
            ti.type = tarfile.REGTYPE; ti.mode = mode; ti.size = len(data)
            tf.addfile(ti, io.BytesIO(data))
    tf.close()
    gz = io.BytesIO()
    with gzip.GzipFile(fileobj=gz, mode="wb", mtime=0) as g:
        g.write(raw.getvalue())
    return gz.getvalue()


def _ar_member(name, data):
    assert len(name) <= 16
    hdr = "{:<16}{:<12}{:<6}{:<6}{:<8}{:<10}`\n".format(
        name, int(time.time()), 0, 0, "100644", len(data)).encode("ascii")
    out = hdr + data
    if len(data) % 2: out += b"\n"
    return out


# Paquetes Python puros empaquetados dentro del .deb (así no dependen de los repos
# de la distro, que en antiX no traen python3-mss ni python3-pystray por defecto).
VENDOR = ["mss", "pystray", "Xlib", "six.py"]


def _vendor_entries(names):
    """Empaqueta paquetes/módulos Python puros dentro de /usr/lib/synco/."""
    base = "./usr/lib/synco/"
    vroot = os.path.join(HERE, "vendor")
    entries = []; total = 0; seen_dirs = set()
    for name in names:
        p = os.path.join(vroot, name)
        if os.path.isfile(p):  # módulo suelto, p.ej. six.py
            data = open(p, "rb").read()
            entries.append((base + name, data, 0o644, False)); total += len(data)
            continue
        if not os.path.isdir(p):
            continue
        for dirpath, dirnames, filenames in os.walk(p):
            rel_dir = os.path.relpath(dirpath, vroot).replace("\\", "/")
            d = base + rel_dir + "/"
            if d not in seen_dirs:
                entries.append((d, b"", 0o755, True)); seen_dirs.add(d)
            for fn in sorted(filenames):
                if fn.endswith((".pyc", ".pyo")): continue
                data = open(os.path.join(dirpath, fn), "rb").read()
                entries.append((base + rel_dir + "/" + fn, data, 0o644, False)); total += len(data)
    return entries, total


def build(version, out_path):
    synco_py = open(os.path.join(HERE, "synco.py"), "rb").read()
    icon = _icon_png()
    vendor_entries, vendor_size = _vendor_entries(VENDOR)
    launcher = LAUNCHER.format(ver=version).replace("\r\n", "\n").encode("utf-8")
    desktop = DESKTOP.encode("utf-8")

    data_entries = [
        ("./usr/", b"", 0o755, True),
        ("./usr/bin/", b"", 0o755, True),
        ("./usr/bin/synco", launcher, 0o755, False),
        ("./usr/lib/", b"", 0o755, True),
        ("./usr/lib/synco/", b"", 0o755, True),
        ("./usr/lib/synco/synco.py", synco_py, 0o644, False),
        ("./usr/share/", b"", 0o755, True),
        ("./usr/share/applications/", b"", 0o755, True),
        ("./usr/share/applications/synco.desktop", desktop, 0o644, False),
        ("./usr/share/icons/", b"", 0o755, True),
        ("./usr/share/icons/hicolor/", b"", 0o755, True),
        ("./usr/share/icons/hicolor/256x256/", b"", 0o755, True),
        ("./usr/share/icons/hicolor/256x256/apps/", b"", 0o755, True),
        ("./usr/share/icons/hicolor/256x256/apps/synco.png", icon, 0o644, False),
    ]
    data_entries += vendor_entries
    inst_kb = (len(synco_py) + len(icon) + vendor_size) // 1024 + 64
    control = CONTROL.format(ver=version, maint=MAINT, size=inst_kb).replace("\r\n", "\n").encode("utf-8")
    postinst = POSTINST.replace("\r\n", "\n").encode("utf-8")
    control_entries = [
        ("./control", control, 0o644, False),
        ("./postinst", postinst, 0o755, False),
    ]

    data_gz = _tar_gz(data_entries)
    control_gz = _tar_gz(control_entries)
    deb = b"!<arch>\n"
    deb += _ar_member("debian-binary", b"2.0\n")
    deb += _ar_member("control.tar.gz", control_gz)
    deb += _ar_member("data.tar.gz", data_gz)
    with open(out_path, "wb") as f:
        f.write(deb)
    print("Creado %s (%d bytes, version %s)" % (out_path, len(deb), version))


if __name__ == "__main__":
    ver = sys.argv[1] if len(sys.argv) > 1 else "0"
    out = sys.argv[2] if len(sys.argv) > 2 else os.path.join(HERE, "SYNCO-Linux.deb")
    build(ver, out)
