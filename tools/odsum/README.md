# Odšum RAW: `nr_arw.py`

Převede ARW ze Sony A7 II na odšuměné CFA DNG, které se v Lightroomu upravuje dál jako raw. Zdrojové ARW nemění.
Návrh a důvody: dokument „Odšum pro noční styl a moduly Rincewinderu“ (prosinec 2026). Původní skript se ztratil,
tohle je nová stavba podle dokumentu (24. 12. 2026).

```powershell
pip install -r requirements.txt
python nr_arw.py NCK05660.ARW --diag                        # vznikne NCK05660_nr.dng
python nr_calib.py --dark kryt3200.ARW kryt6400.ARW --out calib.json   # snímky s krytkou
python nr_arw.py *.ARW --out dng --calib calib.json
python test_nr_arw.py --table --arw NCK05660.ARW
```

Při prvním spuštění se stáhne model (57 MB) z vydání `darktable-org/darktable-ai` a ověří otiskem SHA-256.
Je pod GPL-3.0, proto v repu není. `--strength 0.7` nechá 30 % původního šumu.

## Postup

1. Surová mozaika minus černá, **bez ořezu záporných hodnot**.
2. Síť RawNIND po dlaždicích 1024 px s přesahem 128 px, výstup zpět do mozaiky.
3. Pevné měřítko `NET_GAIN` místo vyrovnání jasu po dlaždicích, které dělá darktable.
4. Oprava nízkou propustí: přičte se rozmazaný rozdíl vstup − výstup (sigma 32 px), bez přepálených pixelů. Počítá se
   zvlášť po jasových vrstvách 1 EV, aby se chyba sítě z rozsvícených oken neroznesla do tmy (dřív zelený lem).
5. DNG v 1/4 ADC, záporný šum zůstává v podstavci. EXIF se kopíruje, MakerNote ne.

## Co je změřeno

Doloženo na syntetice (šum ILCE-7M2 z profilu darktable, ISO 6400, posun v ADC pro R / G / B):

| Varianta | Černá u lampy | Černá v dlaždici bez světla | Plocha 3 ADC |
|---|---|---|---|
| jako darktable | +2,0 / +2,7 / +1,0 | +0,7 / +1,1 / +0,4 | −0,9 / +0,7 / −0,2 |
| pevné měřítko | +1,9 / +2,7 / +1,0 | +1,8 / +2,6 / +0,9 | −0,8 / +0,9 / −0,2 |
| **výchozí, s opravou** | +0,1 / 0,0 / 0,0 | 0,0 / 0,0 / 0,0 | 0,0 / 0,0 / −0,1 |

Výstup sítě / vstup je 0,998–1,023 × 10⁶ pro 300 a 3000 ADC, ISO 1600–16000 a všechny barvy; `NET_GAIN` je 1,0083 × 10⁶.

Doloženo na jednom skutečném ARW, ale **ze Sony A6000** (ISO 12800, ukázka z `darktable-ai`): měřítko 1,002 s rozpětím
1,4 %, posun bloků do 1000 ADC nejvýš 0,2 ADC, průměr každé barvy do 0,1 %. Převod 24 Mpx trval 21–38 s na 4 jádrech.

Doloženo na ARW z **A7 II**: `NCK06035` (ISO 12800) a `NCK05888` (ISO 6400) mají posun bloků 5–1000 ADC nejvýš
0,06 ADC, bloky pod 5 ADC +0,2 až +0,3 ADC. Převod asi 44 s na laptopu. Skript běží i na Pixelu (Termux, Ubuntu).

Lem kolem rozsvícených oken, `NCK06035`, tmavé okolí 20–40 px snímače od jasné plochy, posun R / G1 / G2 / B v ADC:
společná propust +2,5 / +8,6 / +9,3 / −2,2, po vrstvách +0,9 / +1,1 / +0,5 / −0,3.

## Co ověřené není

- Srovnání s odšumem v Lightroomu a darktable na stejném snímku.
- Otevření DNG v Lightroomu (mobile i desktop) a profil barev. Ověřeno je jen čtení přes LibRaw.
- `nr_calib.py` na skutečných snímcích s krytkou, jen na syntetice. Prahy jsou návrh (Odhad).
- Lem 30–60 px od přepalu má v syntetice posun do ±0,4 ADC a sigma 1,6 ADC.
- V hlubokých stínech při ISO 12800 zůstávají měkké barevné fleky. Nízkofrekvenční šum neubírá síť ani oprava.
