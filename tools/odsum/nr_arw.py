#!/usr/bin/env python3
"""ARW -> odšuměné CFA DNG pro Lightroom.

Síť RawNIND (UtNet2, varianta Bayer) běží na surové mozaice před ořezem černé. Její výstup se vrátí zpět do mozaiky,
srovná se pevným měřítkem a střední hodnota stínů se opraví nízkou propustí z původních dat. Zdrojové ARW se nemění.

    python nr_arw.py NCK05660.ARW                  # vedle vznikne NCK05660_nr.dng
    python nr_arw.py *.ARW --out dng --diag
"""
import argparse
import hashlib
import json
import os
import struct
import sys
import time
import urllib.request
import zipfile
from pathlib import Path

import numpy as np
from scipy.ndimage import binary_dilation, gaussian_filter, zoom

MODEL_URL = "https://github.com/darktable-org/darktable-ai/releases/download/release-5.8.0/rawdenoise-nind.dtmodel"
MODEL_MEMBER = "rawdenoise-nind/model_bayer.onnx"
MODEL_SHA256 = "da27509dab6a2915da67e988acd86cf71f9d5bbc8d1aa0ed32933578a887b901"

TILE, OVERLAP = 512, 64          # v rovinách R/G1/G2/B, tj. 1024 a 128 px snímače; rozměr 512 je v modelu napevno
STEP = TILE - 2 * OVERLAP
NET_GAIN = 1.0083e6              # výstup sítě / vstup; změřeno na syntetice ISO 1600-16000, 300 a 3000 ADC (viz README)
SCALE = 4                        # DNG v 1/4 ADC, aby se vyhlazené stíny nerozpadly na schody


# --- model -----------------------------------------------------------------------------------------------------------

def model_path(explicit=None):
    path = Path(explicit) if explicit else Path.home() / ".cache" / "nr_arw" / "model_bayer.onnx"
    if not path.exists():
        if explicit:
            raise SystemExit(f"model neexistuje: {path}")
        path.parent.mkdir(parents=True, exist_ok=True)
        print(f"stahuji model (57 MB): {MODEL_URL}", file=sys.stderr)
        archive = path.with_suffix(".zip")
        urllib.request.urlretrieve(MODEL_URL, archive)
        data = zipfile.ZipFile(archive).read(MODEL_MEMBER)
        archive.unlink()
        if hashlib.sha256(data).hexdigest() != MODEL_SHA256:
            raise SystemExit("stažený model má jiný otisk, nepoužívám ho")
        path.write_bytes(data)
    elif hashlib.sha256(path.read_bytes()).hexdigest() != MODEL_SHA256:
        print(f"pozor: {path} není ověřený model, měřítko NET_GAIN nemusí platit", file=sys.stderr)
    return path


def load_session(explicit=None):
    import onnxruntime as ort
    return ort.InferenceSession(str(model_path(explicit)), providers=["CPUExecutionProvider"])


# --- odšum -----------------------------------------------------------------------------------------------------------

def pack(mosaic):
    """Mozaika RGGB -> [R, G1, G2, B] v poloviční velikosti."""
    return np.stack([mosaic[0::2, 0::2], mosaic[0::2, 1::2], mosaic[1::2, 0::2], mosaic[1::2, 1::2]])


def unpack(planes):
    out = np.empty((planes.shape[1] * 2, planes.shape[2] * 2), planes.dtype)
    out[0::2, 0::2], out[0::2, 1::2], out[1::2, 0::2], out[1::2, 1::2] = planes
    return out


def run_network(session, x, gain="fixed"):
    """x: roviny 0..1 bez ořezu pod nulou. Vrátí roviny ve stejném měřítku a gain po dlaždicích (vstup/výstup × NET_GAIN)."""
    _, h, w = x.shape
    ny, nx = -(-h // STEP), -(-w // STEP)
    after = [max(OVERLAP, (n - 1) * STEP + TILE - size - OVERLAP) for n, size in ((ny, h), (nx, w))]
    padded = np.pad(x, ((0, 0), (OVERLAP, after[0]), (OVERLAP, after[1])), mode="reflect").astype(np.float32)
    name = session.get_inputs()[0].name
    out, gains = np.empty((4, h, w), np.float32), np.empty((ny, nx))
    for ty in range(ny):
        for tx in range(nx):
            y0, x0 = ty * STEP, tx * STEP
            tile = padded[:, y0:y0 + TILE, x0:x0 + TILE]
            rgb = session.run(None, {name: np.ascontiguousarray(tile[None])})[0][0]
            net = np.stack([rgb[0, 0::2, 0::2], rgb[1, 0::2, 1::2], rgb[1, 1::2, 0::2], rgb[2, 1::2, 1::2]])
            g = float(tile.mean()) / float(net.mean())
            gains[ty, tx] = g * NET_GAIN
            net *= g if gain == "tile" else 1 / NET_GAIN
            ch, cw = min(STEP, h - y0), min(STEP, w - x0)
            out[:, y0:y0 + ch, x0:x0 + cw] = net[:, OVERLAP:OVERLAP + ch, OVERLAP:OVERLAP + cw]
    return out, gains


def mean_fix(src, net, sigma, saturated):
    """Přičte rozmazaný rozdíl vstup - výstup (ADC). Šumný vstup je v průměru správně, síť ne.

    Počítá se po jasových vrstvách odstupňovaných po 1 EV: tmavá zeď se opravuje jen podle tmavého okolí. Jedna společná
    propust roznášela chybu sítě z rozsvícených oken do tmy a dělala kolem nich zelený lem. Jas řídí odšuměný obraz,
    šumný by výběrem pixelů posouval průměr. Přepálené pixely se vynechávají, jejich ořez by stáhl okolí dolů.
    """
    h, w = net.shape[1:]
    step = max(1, int(sigma // 4))               # rozdíl je po rozmazání hladký, stačí ho počítat zmenšený
    pad = ((0, -h % step), (0, -w % step))
    small = lambda a: np.pad(a, pad).reshape((h + pad[0][1]) // step, step, -1, step).mean((1, 3))
    blur = lambda a: gaussian_filter(small(a), sigma / step, mode="reflect")
    full = lambda a: zoom(a, step, order=1, mode="nearest", grid_mode=True)[:h, :w] if step > 1 else a
    level = np.log2(np.maximum(gaussian_filter(net.mean(0), 1), 0) + 16)
    valid = ~binary_dilation(saturated.any(0), iterations=2)
    out = net.copy()
    for k in range(int(level.min()), int(level.max()) + 2):
        member = np.clip(1 - np.abs(level - k), 0, 1).astype(np.float32)     # sousední vrstvy se prolínají, součet je 1
        if not member.any():
            continue
        weight = member * valid
        den = blur(weight)
        trust = np.clip(den / 1e-2, 0, 1) / np.maximum(den, 1e-6)
        for c in range(4):
            out[c] += member * full(blur(weight * (src[c] - net[c])) * trust)
    return out


def denoise(session, mosaic, black, white, gain="fixed", fix=32.0, strength=1.0):
    """mosaic RGGB v ADC, black pro [R, G1, G2, B]. Vrátí mozaiku v ADC bez podstavce (černá = 0) a diagnostiku."""
    black = np.asarray(black, np.float32)[:, None, None]
    raw = pack(mosaic.astype(np.float32))
    src = raw - black
    saturated = raw >= white * 0.995
    span = float(white - black.mean())
    net, gains = run_network(session, src / span, gain)
    net *= span
    out = mean_fix(src, net, fix / 2, saturated) if fix else net
    if strength < 1:
        out = src + strength * (out - src)
    out = np.where(saturated, src, out)
    return unpack(out), {"gains": gains, "src": src, "net": net, "out": out, "saturated": saturated}


# --- metadata a DNG --------------------------------------------------------------------------------------------------

TYPE_SIZE = {1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 6: 1, 7: 1, 8: 2, 9: 4, 10: 8, 11: 4, 12: 8}


def read_ifd(buf, offset):
    """Little-endian IFD -> {tag: (typ, počet, bajty)}. Sony ARW je vždy II."""
    tags = {}
    for i in range(struct.unpack_from("<H", buf, offset)[0]):
        tag, typ, count = struct.unpack_from("<HHI", buf, offset + 2 + 12 * i)
        size = TYPE_SIZE.get(typ, 1) * count
        pos = offset + 10 + 12 * i
        if size > 4:
            pos = struct.unpack_from("<I", buf, pos)[0]
        tags[tag] = (typ, count, bytes(buf[pos:pos + size]))
    return tags


def read_metadata(path):
    buf = Path(path).read_bytes()
    if buf[:4] != b"II*\0":
        raise SystemExit(f"{path}: nečekaná hlavička, čekám Sony ARW")
    ifd0 = read_ifd(buf, struct.unpack_from("<I", buf, 4)[0])
    sub = {tag: read_ifd(buf, struct.unpack("<I", ifd0[tag][2])[0]) for tag in (0x8769, 0x8825) if tag in ifd0}
    raw_ifd = read_ifd(buf, struct.unpack_from("<I", ifd0[0x14A][2])[0]) if 0x14A in ifd0 else {}
    exif = sub.get(0x8769, {})
    iso = exif.get(0x8827)
    return {"ifd0": ifd0, "exif": exif, "gps": sub.get(0x8825), "raw": raw_ifd,
            "iso": struct.unpack_from("<H", iso[2])[0] if iso else None}


def short(*v): return 3, len(v), struct.pack(f"<{len(v)}H", *v)
def long(*v): return 4, len(v), struct.pack(f"<{len(v)}I", *v)
def byte(*v): return 1, len(v), bytes(v)
def text(s): return 2, len(s.encode()) + 1, s.encode() + b"\0"


def rational(values, signed=False):
    flat = [n for v in values for n in (round(v * 10000), 10000)]
    return (10 if signed else 5), len(values), struct.pack(f"<{len(flat)}{'i' if signed else 'I'}", *flat)


def write_dng(path, image, meta, *, black, white, matrix, neutral, crop):
    """Jeden nekomprimovaný CFA obraz v IFD0. EXIF se kopíruje z ARW kromě MakerNote, ta má absolutní odkazy."""
    height, width = image.shape
    get = lambda tag: meta["ifd0"][tag][2].split(b"\0")[0].decode("ascii", "replace")
    ifd0 = {t: v for t, v in meta["ifd0"].items()
            if t in (0x10E, 0x10F, 0x110, 0x112, 0x131, 0x132, 0x13B, 0x2BC, 0x8298)}
    ifd0.update({
        0xFE: long(0), 0x100: long(width), 0x101: long(height), 0x102: short(16), 0x103: short(1),
        0x106: short(32803), 0x115: short(1), 0x116: long(height), 0x117: long(width * height * 2), 0x11C: short(1),
        0x828D: short(2, 2), 0x828E: byte(0, 1, 1, 2),
        0xC612: byte(1, 4, 0, 0), 0xC613: byte(1, 1, 0, 0),
        0xC614: text(f"{get(0x10F).title()} {get(0x110)}"),      # "Sony ILCE-7M2": Lightroom podle něj hledá profil
        0xC617: short(1), 0xC619: short(2, 2), 0xC61A: rational(black), 0xC61D: long(white),
        0xC61F: long(*crop[:2]), 0xC620: long(*crop[2:]),
        0xC621: rational(np.asarray(matrix).ravel(), signed=True), 0xC628: rational(neutral), 0xC65A: short(21),
    })
    subs = {0x8769: {t: v for t, v in meta["exif"].items() if t not in (0x927C, 0xA005)}}
    if meta["gps"]:
        subs[0x8825] = meta["gps"]
    ifd0.update({t: long(0) for t in (*subs, 0x111)})

    def ifd_size(tags): return 6 + 12 * len(tags) + sum((len(v[2]) + 1) // 2 * 2 for v in tags.values() if len(v[2]) > 4)

    def ifd_bytes(tags, at):
        head, tail = struct.pack("<H", len(tags)), b""
        data_at = at + 6 + 12 * len(tags)
        for tag in sorted(tags):
            typ, count, data = tags[tag]
            if len(data) > 4:
                field = struct.pack("<I", data_at + len(tail))
                tail += data + b"\0" * (len(data) % 2)
            else:
                field = data.ljust(4, b"\0")
            head += struct.pack("<HHI", tag, typ, count) + field
        return head + struct.pack("<I", 0) + tail

    offset, blocks = 8 + ifd_size(ifd0), []
    for tag, tags in subs.items():
        ifd0[tag] = long(offset)
        blocks.append(ifd_bytes(tags, offset))
        offset += len(blocks[-1])
    ifd0[0x111] = long(offset)
    tmp = Path(str(path) + ".part")
    with open(tmp, "wb") as f:
        f.write(struct.pack("<2sHI", b"II", 42, 8) + ifd_bytes(ifd0, 8) + b"".join(blocks))
        f.write(image.astype("<u2").tobytes())
    os.replace(tmp, path)


# --- diagnostika -----------------------------------------------------------------------------------------------------

def block_means(planes, size=64):
    _, h, w = planes.shape
    return planes[:, :h // size * size, :w // size * size].reshape(4, h // size, size, w // size, size).mean((2, 4))


def print_diag(info):
    gains, src, out, sat = info["gains"], info["src"], info["out"], info["saturated"]
    means = [[float(src[:, y * STEP:(y + 1) * STEP, x * STEP:(x + 1) * STEP].mean()) for x in range(gains.shape[1])]
             for y in range(gains.shape[0])]
    bright = gains[np.array(means) > 1000]       # v tmavších dlaždicích měřítko zkresluje podlaha černé, kterou síť přidává
    if bright.size:
        print(f"  měřítko v {bright.size} dlaždicích nad 1000 ADC: medián {np.median(bright):.4f}, "
              f"rozpětí {np.ptp(bright) / np.median(bright) * 100:.1f} % (cíl do 2 %)")
    # střední hodnota po blocích 128 x 128 px snímače, rozdělená podle jasu bloku
    a, b = block_means(src), block_means(out)
    for low, high in ((-np.inf, 5), (5, 30), (30, 100), (100, 1000)):
        inside = (a > low) & (a <= high)
        if inside.any():
            print(f"  bloky {max(low, 0):.0f}-{high} ADC ({inside.mean() * 100:4.1f} %): posun {(b - a)[inside].mean():+.2f} ADC")
    print(f"  přepal: {sat.mean() * 100:.3f} % snímku")


# --- hlavní program --------------------------------------------------------------------------------------------------

def convert(session, source, target, args, calib):
    import rawpy
    meta = read_metadata(source)
    with rawpy.imread(str(source)) as raw:
        if raw.raw_pattern is None or raw.raw_pattern.tolist() != [[0, 1], [3, 2]]:
            raise SystemExit(f"{source}: čekám mozaiku RGGB")
        mosaic = raw.raw_image_visible.copy()
        black = np.array([raw.black_level_per_channel[i] for i in (0, 1, 3, 2)], float)
        white = int((raw.camera_white_level_per_channel or [raw.white_level])[0])
        wb, matrix = np.array(raw.camera_whitebalance[:3]), raw.rgb_xyz_matrix[:3].copy()
    if calib:
        entry = calib.get(str(meta["iso"]))
        if entry:
            black = np.array(entry["black"])
        else:
            print(f"  kalibrace nemá ISO {meta['iso']}, černá zůstává {black[0]:.0f}")
    h, w = (n // 2 * 2 for n in mosaic.shape)
    result, info = denoise(session, mosaic[:h, :w], black, white, args.gain, args.mean_fix, args.strength)
    pedestal = 512
    image = np.clip(np.rint((result + pedestal) * SCALE), 0, 65535)
    long_tag = lambda t: struct.unpack("<2I", meta["raw"][t][2]) if t in meta["raw"] and meta["raw"][t][0] == 4 else None
    size = long_tag(0xC620) or (min(w, 6000), min(h, 4000))
    origin = long_tag(0xC61F) or ((w - size[0]) // 2 // 2 * 2, (h - size[1]) // 2 // 2 * 2)
    write_dng(target, image, meta, black=[pedestal * SCALE] * 4, white=round((white - black.mean() + pedestal) * SCALE),
              matrix=matrix, neutral=wb[1] / wb, crop=(*origin, *size))
    if args.diag:
        print_diag(info)


def main():
    p = argparse.ArgumentParser(description="ARW -> odšuměné CFA DNG (RawNIND, pevné měřítko, oprava střední hodnoty)")
    p.add_argument("files", nargs="+", type=Path)
    p.add_argument("--out", type=Path, help="složka pro DNG, jinak vedle ARW")
    p.add_argument("--force", action="store_true", help="přepsat existující DNG")
    p.add_argument("--strength", type=float, default=1.0, help="0-1, podíl odšumu proti originálu")
    p.add_argument("--gain", choices=("fixed", "tile"), default="fixed", help="tile = jako darktable, jen pro srovnání")
    p.add_argument("--mean-fix", type=float, default=32.0, help="sigma opravy v px snímače, 0 = vypnuto")
    p.add_argument("--calib", type=Path, help="JSON z nr_calib.py se změřenou černou")
    p.add_argument("--model", help="vlastní cesta k model_bayer.onnx")
    p.add_argument("--diag", action="store_true")
    args = p.parse_args()
    if not 0 <= args.strength <= 1 or args.mean_fix < 0:
        p.error("--strength musí být 0-1 a --mean-fix nezáporné")
    calib = json.loads(args.calib.read_text()) if args.calib else None
    session = load_session(args.model)
    if args.out:
        args.out.mkdir(parents=True, exist_ok=True)
    for source in args.files:
        target = (args.out or source.parent) / f"{source.stem}_nr.dng"
        if target.exists() and not args.force:
            print(f"{target} už existuje, přeskakuji (--force přepíše)")
            continue
        start = time.perf_counter()
        convert(session, source, target, args, calib)
        print(f"{source.name} -> {target} ({time.perf_counter() - start:.0f} s)")


if __name__ == "__main__":
    main()
