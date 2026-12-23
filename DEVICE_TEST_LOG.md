# Testy na zařízení

**Další verzi aplikace nezačínej, dokud poslední nainstalovaná nemá výsledek OK nebo CHYBA.** Oprava nahlášené chyby je povolená vždy.

Jeden řádek = jedna verze na Pixelu nebo v těle. Repo je veřejné: žádné klíče, otisky z QR, adresy v síti ani fotky.
Výsledky: **OK** / **CHYBA** (co) / **ČEKÁ** (nainstalováno, v provozu neověřeno) / **NEINSTALOVÁNO**.

## Co čeká na test

| Aplikace | Verze | Co ověřit |
|---|---|---|
| STRAYLIGHT (Pixel) | 1.1.0 | prohlížeč: 1:1 skočí na nejostřejší místo; OPTIC s vybraným sklem (zatím zapsána jen clona) |
| STRAYLIGHT (Pixel) | 1.1.0 | mazání z karty: jen na testovacím snímku a s výslovným pokynem |
| Agent (tělo) | 0.3, PR #3 | NEINSTALOVÁNO, chybí build a podpis klíčem Agenta; ověřit náhledy a stažení při souběžných požadavcích |

## Záznam

| Datum | Kde | Aplikace | Verze | Výsledek | Poznámka |
|---|---|---|---|---|---|
| 23. 12. 2026 | Pixel + tělo (Agent 0.2.0) | STRAYLIGHT | 1.1.0 | OK | připojení bez nového párování, náhledy, hledání; staženo 5 ARW po 49 MB rychlostí 2,5–3,4 MB/s, všechny ověřené MD5; ping medián 14 ms; OPTIC zapsal clonu, balík diagnostiky se uložil a je úplný, bez EBUSY. Vada vzhledu: hlavička ukazuje starý název RINCEWINDER (`HomeScreen.kt`). 1:1, OPTIC se sklem a mazání z karty neověřeny |
| 20. 12. 2026 | Pixel | STRAYLIGHT | 1.1.0 | nainstalováno | výsledek viz 23. 12. |
| 14. 11. 2026 | Pixel + tělo | Rincewinder | 1.0.0 | OK | instalace, spuštění a odinstalace aplikace v těle z Pixelu |
| 8. 11. 2026 | tělo | Agent | 0.2.0 | OK | 8/8 ARW ověřeno i po výpadku uprostřed přenosu, 2,95 MB/s |

Agent 0.3 (ochrana proti zahlcení) je hotový v PR #3, testy na PC prošly, na zařízení neběžel.
