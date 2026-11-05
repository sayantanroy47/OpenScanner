"""Minimal EXIF reader: orientation, focal length (mm), 35-mm equivalent focal length, model."""
import struct

def read(path):
    with open(path, "rb") as f:
        data = f.read(256 * 1024)
    i = 2
    while i < len(data) - 4:
        if data[i] != 0xFF:
            return {}
        marker = data[i + 1]
        size = struct.unpack(">H", data[i + 2:i + 4])[0]
        if marker == 0xE1 and data[i + 4:i + 10] == b"Exif\0\0":
            return _tiff(data[i + 10:i + 2 + size])
        i += 2 + size
    return {}

def _tiff(t):
    e = "<" if t[:2] == b"II" else ">"
    out = {}
    def ifd(off, tags):
        n = struct.unpack(e + "H", t[off:off + 2])[0]
        for k in range(n):
            p = off + 2 + 12 * k
            tag, typ, cnt = struct.unpack(e + "HHI", t[p:p + 8])
            val = t[p + 8:p + 12]
            if tag in tags:
                name = tags[tag]
                if typ == 3:
                    out[name] = struct.unpack(e + "H", val[:2])[0]
                elif typ == 4:
                    out[name] = struct.unpack(e + "I", val)[0]
                elif typ == 5:
                    o = struct.unpack(e + "I", val)[0]
                    a, b = struct.unpack(e + "II", t[o:o + 8])
                    out[name] = a / b if b else 0
                elif typ == 2:
                    o = struct.unpack(e + "I", val)[0] if cnt > 4 else None
                    s = t[o:o + cnt] if o is not None else val[:cnt]
                    out[name] = s.split(b"\0")[0].decode(errors="replace")
    try:
        off = struct.unpack(e + "I", t[4:8])[0]
        ifd(off, {0x0112: "orientation", 0x0110: "model", 0x8769: "exif"})
        if "exif" in out:
            ifd(out["exif"], {0x920A: "focal", 0xA405: "focal35", 0xA002: "pxw", 0xA003: "pxh"})
    except Exception:
        pass
    return out
