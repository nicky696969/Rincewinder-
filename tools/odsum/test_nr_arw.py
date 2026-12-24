#!/usr/bin/env python3
"""python test_nr_arw.py [--table] [--arw soubor.ARW]

Syntetická noční scéna se šumem ILCE-7M2 (profil darktable), 2x3 dlaždice sítě, lampa jen vlevo nahoře.
"""
import argparse
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np
from scipy.ndimage import distance_transform_edt

import nr_arw
from nr_calib import measure

BLACK, WHITE = 512, 15360
SPAN = WHITE - BLACK
# darktable data/noiseprofiles.json, ILCE-7M2: var = a*x + b pro R, G, B, x v 0..1
PROFILE = {3200: ([1.4530e-4, 5.0119e-5, 7.7069e-5], [1.7610e-7, 1.0986e-7, 1.6747e-7]),
           6400: ([2.7468e-4, 9.7507e-5, 1.4880e-4], [4.6060e-7, 2.8720e-7, 4.5182e-7])}
LAMP = (300, 330, 40)
failed = []


def check(name, ok, detail=""):
    print(f"{'PASS' if ok else 'FAIL'} {name} {detail}")
    if not ok:
        failed.append(name)


def scene():
    """Čisté roviny R, G1, G2, B v ADC nad černou."""
    h, w = 768, 1152
    y, x = np.mgrid[0:h, 0:w].astype(np.float32)
    s = np.zeros((h, w), np.float32)
    s[384:, :384] = np.linspace(0, 40, 384)[None]                               # přechod ze tmy
    rng = np.random.default_rng(5)
    s[384:, 384:768] = 60 + 12 * nr_arw.gaussian_filter(rng.normal(size=(384, 384)), 1.2) * 4   # beton
    s[384:, 768:] = 3                                                           # plocha 3 ADC
    r = np.hypot(y - LAMP[0], x - LAMP[1])
    s += np.where((r < 400) & (y < 384) & (x < 768), 4000 * np.exp(-np.maximum(r - LAMP[2], 0) / 3), 0)
    s[r < LAMP[2]] = 30000
    return s[None] * np.array([1.2, 1, 1, 0.5], np.float32)[:, None, None]


def add_noise(clean, iso, seed=0):
    a, b = (np.array([v[0], v[1], v[1], v[2]])[:, None, None] for v in PROFILE[iso])
    n = clean / SPAN + np.random.default_rng(seed).normal(size=clean.shape) * np.sqrt(a * clean / SPAN + b)
    return nr_arw.unpack(np.clip(np.rint(n * SPAN + BLACK), 0, WHITE)).astype(np.uint16)


def regions():
    y, x = np.mgrid[0:768, 0:1152]
    r = np.hypot(y - LAMP[0], x - LAMP[1]) - LAMP[2]
    inner = (y > 20) & (y < 364)
    return {"černá u lampy (dlaždice 1)": inner & (x < 384) & (r > 60), "černá (dlaždice 2)": inner & (x > 404) & (x < 748),
            "černá bez světla (dlaždice 3)": inner & (x > 788), "lem 30-60 px od přepalu": (r > 30) & (r < 60) & (y < 384),
            "plocha 3 ADC": (y > 420) & (x > 810)}


def evaluate(session, clean, noisy, **kw):
    out = nr_arw.pack(nr_arw.denoise(session, noisy, [BLACK] * 4, WHITE, **kw)[0])
    err = out - clean
    return {k: ([float(err[c][m].mean()) for c in range(4)], float(np.mean([err[c][m].std() for c in range(4)])))
            for k, m in regions().items()}, out


def test_synthetic(session, table):
    clean = scene()
    for iso in PROFILE:
        noisy = add_noise(clean, iso)
        src = nr_arw.pack(noisy.astype(np.float32)) - BLACK
        variants = {"darktable (gain po dlaždicích)": dict(gain="tile", fix=0), "pevné měřítko": dict(fix=0),
                    "výchozí (+ nízká propust)": {}}
        for name, kw in variants.items() if table else [("výchozí", {})]:
            stats, out = evaluate(session, clean, noisy, **kw)
            if table:
                print(f"\nISO {iso}, {name}")
                for region, (bias, sd) in stats.items():
                    print(f"  {region:32} posun R G1 G2 B " + " ".join(f"{b:+6.2f}" for b in bias) + f"  sigma {sd:.2f}")
        for region in ("černá u lampy (dlaždice 1)", "černá (dlaždice 2)", "černá bez světla (dlaždice 3)", "plocha 3 ADC"):
            bias, sd = stats[region]
            check(f"ISO {iso} {region}: posun do 0,5 ADC", max(map(abs, bias)) <= 0.5, " ".join(f"{b:+.2f}" for b in bias))
            check(f"ISO {iso} {region}: šum aspoň 5x menší", sd * 5 <= (src - clean)[:, regions()[region]].std(), f"{sd:.2f}")
        means = [np.mean(stats[r][0]) for r in list(stats)[:3]]
        check(f"ISO {iso} skok černé mezi dlaždicemi do 0,5 ADC", np.ptp(means) <= 0.5, f"{np.ptp(means):.2f}")
        concrete = (slice(1, 2), slice(400, 752), slice(400, 752))
        corr = np.corrcoef(out[concrete].ravel(), clean[concrete].ravel())[0, 1]
        before = np.corrcoef(src[concrete].ravel(), clean[concrete].ravel())[0, 1]
        check(f"ISO {iso} beton: detail věrnější než se šumem", corr > before, f"{before:.2f} -> {corr:.2f}")


def test_windows(session):
    """Rozsvícená okna na tmavé fasádě. Chyba sítě z oken se nesmí roznést do okolí (zelený lem, NCK06035)."""
    rng = np.random.default_rng(3)
    s = np.full((896, 896), 35, np.float32)
    s[448:] = 8
    for y in range(90, 800, 170):
        for x in range(70, 800, 190):
            s[y:y + 60, x:x + 50] = rng.choice([1500, 4000, 9000, 30000])
    s = nr_arw.gaussian_filter(s, 1.2)
    clean = (s + 0.02 * nr_arw.gaussian_filter(s, 25))[None] * np.array([.75, 1, 1, .35], np.float32)[:, None, None]
    out = nr_arw.pack(nr_arw.denoise(session, add_noise(clean, 6400), [BLACK] * 4, WHITE)[0])
    dist = distance_transform_edt(s < 1000)
    for low, high, limit in ((10, 20, 0.5), (20, 40, 0.3)):
        ring = (dist > low) & (dist <= high)
        bias = (out - clean)[:, ring].mean(1)
        check(f"okna: {low}-{high} px od okna posun do {limit} ADC", np.abs(bias).max() <= limit, " ".join(f"{b:+.2f}" for b in bias))


def test_mosaic():
    m = np.random.default_rng(0).integers(0, 16000, (64, 96))
    check("pack/unpack je beze ztráty", np.array_equal(nr_arw.unpack(nr_arw.pack(m)), m))


def test_dng():
    import rawpy
    exif = {0x829A: (5, 1, struct.pack("<2I", 1, 30)), 0x8827: nr_arw.short(6400), 0x927C: (7, 8, b"makernot")}
    meta = {"ifd0": {0x10F: nr_arw.text("SONY"), 0x110: nr_arw.text("ILCE-7M2"), 0x112: nr_arw.short(8)}, "exif": exif, "gps": None}
    img = np.random.default_rng(1).integers(0, 65535, (400, 600)).astype(np.uint16)
    matrix = np.array([[.5271, -.0712, -.0347], [-.6153, 1.3653, .2763], [-.1601, .2366, .7242]])
    with tempfile.TemporaryDirectory() as d:
        path = Path(d) / "x.dng"
        nr_arw.write_dng(path, img, meta, black=[2048] * 4, white=61440, matrix=matrix, neutral=[.4, 1, .6], crop=(8, 8, 576, 384))
        with rawpy.imread(str(path)) as r:
            check("DNG: pixely sedí bit po bitu", np.array_equal(r.raw_image, img))
            check("DNG: RGGB, černá, bílá", r.raw_pattern.tolist() == [[0, 1], [3, 2]] and r.black_level_per_channel[0] == 2048
                  and r.white_level == 61440, f"{r.black_level_per_channel} {r.white_level}")
            wb = np.array(r.camera_whitebalance[:3])
            check("DNG: vyvážení bílé", np.allclose(wb / wb[1], [2.5, 1, 1 / .6], rtol=1e-3))
            check("DNG: barevná matice", np.allclose(r.rgb_xyz_matrix[:3], matrix, atol=1e-3))
        back = nr_arw.read_metadata(path)
        check("DNG: model, otočení, ISO, bez MakerNote", back["ifd0"][0xC614][2] == b"Sony ILCE-7M2\0"
              and back["ifd0"][0x112][2] == b"\x08\0" and back["iso"] == 6400 and 0x927C not in back["exif"])


def test_calib():
    rng = np.random.default_rng(2)
    dark = rng.normal(512, 8, (1000, 1500)) + rng.normal(0, 2, (1000, 1))
    dark[1::2, 1::2] += 1.5
    dark[rng.random(dark.shape) < 1e-4] = 9000
    m = measure(np.rint(dark))
    check("kalibrace: posun modré +1,5", abs(m["black"][3] - m["black"][2] - 1.5) < 0.15, str(m["black"]))
    check("kalibrace: pruhy v řádcích 2, sloupce 0", abs(m["rows"] - 2) < 0.2 and m["cols"] < 0.15, f"{m['rows']:.2f} {m['cols']:.2f}")


def test_arw(path):
    """Porovnává surová data, ne vyvolaný obraz: v JPEG ořezaná černá zvedá průměr šumného originálu."""
    import rawpy
    with tempfile.TemporaryDirectory() as d:
        subprocess.run([sys.executable, Path(nr_arw.__file__), path, "--out", d, "--diag"], check=True)
        with rawpy.imread(str(path)) as a, rawpy.imread(str(Path(d) / f"{Path(path).stem}_nr.dng")) as b:
            x = nr_arw.block_means(nr_arw.pack(a.raw_image_visible.astype(float)) - a.black_level_per_channel[0])
            y = nr_arw.block_means(nr_arw.pack(b.raw_image.astype(float) - b.black_level_per_channel[0]) / nr_arw.SCALE)
    dark = x < 300
    if dark.sum() > 20:
        bias = float((y - x)[dark].mean())
        check("skutečné ARW: posun tmavých bloků do 0,5 ADC", abs(bias) <= 0.5, f"{bias:+.2f}")
    ratio = y.mean((1, 2)) / x.mean((1, 2))
    check("skutečné ARW: průměr každé barvy do 1,5 %", np.all(np.abs(ratio - 1) < 0.015), str(np.round(ratio, 4)))


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--table", action="store_true", help="vypsat srovnání variant")
    p.add_argument("--arw", help="navíc celý převod skutečného ARW")
    args = p.parse_args()
    test_mosaic()
    test_dng()
    test_calib()
    session = nr_arw.load_session()
    test_windows(session)
    test_synthetic(session, args.table)
    if args.arw:
        test_arw(args.arw)
    print(f"\n{'VŠE OK' if not failed else f'CHYBY: {len(failed)}'}")
    sys.exit(bool(failed))
