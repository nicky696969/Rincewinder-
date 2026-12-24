#!/usr/bin/env python3
"""Změří černou z ARW s krytkou na objektivu a řekne, jestli na nich odšum může stát.

    python nr_calib.py --dark kryt3200.ARW kryt6400.ARW --out calib.json
    python nr_arw.py NCK05660.ARW --calib calib.json

Prahy jsou návrh z dokumentu „Odšum pro noční styl“ (Odhad).
"""
import argparse
import json
from pathlib import Path

import numpy as np

from nr_arw import pack, read_metadata


def measure(mosaic, nominal=512):
    """Statistika tmavého snímku v ADC. Průměry ořezávají horké pixely (nad 6 sigma)."""
    planes = pack(mosaic.astype(np.float64))
    black, sigma, clean = [], [], []
    for plane in planes:
        mid = np.median(plane)
        mad = 1.4826 * np.median(np.abs(plane - mid)) + 0.5
        ok = np.abs(plane - mid) < 6 * mad
        black.append(plane[ok].mean())
        sigma.append(plane[ok].std())
        clean.append(np.where(ok, plane, plane[ok].mean()) - plane[ok].mean())
    clean = np.array(clean)
    # rozptyl průměrů řádků a sloupců bez podílu bílého šumu = pruhy; po rovinách, ať se nesčítá rozdíl barev
    band = lambda axis: float(np.sqrt(max(0, np.mean([
        p.mean(axis).var() - p.var() / p.shape[axis] for p in clean]))))
    h, w = clean.shape[1:]
    s = min(h, w) // 8
    corners = np.mean([clean[:, y, x].mean() for y in (slice(0, s), slice(-s, None)) for x in (slice(0, s), slice(-s, None))])
    middle = clean[:, h // 2 - s // 2:h // 2 + s // 2, w // 2 - s // 2:w // 2 + s // 2].mean()
    return {"black": [round(b, 3) for b in black], "sigma": [round(s, 3) for s in sigma],
            "below": float((planes < nominal).mean()), "rows": band(1), "cols": band(0), "glow": float(corners - middle)}


def report(name, iso, m, nominal=512):
    off = max(abs(b - nominal) for b in m["black"])
    checks = [
        ("černá R G1 G2 B", " ".join(f"{b - nominal:+.2f}" for b in m["black"]) + " ADC", off <= 0.5, "do ±0,5; jinak --calib"),
        ("pixely pod černou", f"{m['below'] * 100:.0f} %", 0.3 <= m["below"] <= 0.7, "asi polovina"),
        ("pruhy v řádcích", f"{m['rows']:.2f} ADC", m["rows"] <= 1, "do 1"),
        ("pruhy ve sloupcích", f"{m['cols']:.2f} ADC", m["cols"] <= 0.5, "do 0,5"),
        ("záře v rozích", f"{m['glow']:+.2f} ADC", m["glow"] <= 2, "do 2"),
    ]
    print(f"{name}, ISO {iso}, šum {np.mean(m['sigma']):.1f} ADC")
    for label, value, ok, limit in checks:
        print(f"  {'OK    ' if ok else 'POZOR '} {label:20} {value:32} {limit}")


def main():
    import rawpy
    p = argparse.ArgumentParser(description="Černá a pruhy z ARW s krytkou")
    p.add_argument("--dark", nargs="+", type=Path, required=True)
    p.add_argument("--out", type=Path, help="zapsat JSON pro nr_arw.py --calib")
    args = p.parse_args()
    result = {}
    for path in args.dark:
        iso = read_metadata(path)["iso"]
        with rawpy.imread(str(path)) as raw:
            m = measure(raw.raw_image_visible)
        report(path.name, iso, m)
        if str(iso) in result:
            print(f"  ISO {iso} už je změřené z předchozího souboru, do JSON se nezapisuje")
        else:
            result[str(iso)] = m
    if args.out:
        args.out.write_text(json.dumps(result, indent=1))
        print(f"zapsáno {args.out}")


if __name__ == "__main__":
    main()
