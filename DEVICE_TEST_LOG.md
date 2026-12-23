# Testy na zařízení

**Další verzi aplikace nezačínej, dokud poslední nainstalovaná nemá výsledek OK nebo CHYBA.** Oprava nahlášené chyby je povolená vždy.

Jeden řádek = jedna verze na Pixelu nebo v těle. Repo je veřejné: žádné klíče, otisky z QR, adresy v síti ani fotky.
Výsledky: **OK** / **CHYBA** (co) / **ČEKÁ** (nainstalováno, v provozu neověřeno) / **NEINSTALOVÁNO**.

## Co čeká na test

| Aplikace | Verze | Co ověřit |
|---|---|---|
| STRAYLIGHT (Pixel) | 1.1.0 | připojení k tělu, náhledy, stažení a ověření 3 ARW, prohlížeč, OPTIC, balík diagnostiky |
| STRAYLIGHT (Pixel) | 1.1.0 | mazání z karty: jen na testovacím snímku a s výslovným pokynem |
| Agent (tělo) | 0.3, PR #3 | NEINSTALOVÁNO, chybí build a podpis klíčem Agenta; ověřit náhledy a stažení při souběžných požadavcích |

## Záznam

| Datum | Kde | Aplikace | Verze | Výsledek | Poznámka |
|---|---|---|---|---|---|
| 20. 12. 2026 | Pixel | STRAYLIGHT | 1.1.0 | ČEKÁ | nainstalováno, funkce neověřené |
| 14. 11. 2026 | Pixel + tělo | Rincewinder | 1.0.0 | OK | instalace, spuštění a odinstalace aplikace v těle z Pixelu |
| 8. 11. 2026 | tělo | Agent | 0.2.0 | OK | 8/8 ARW ověřeno i po výpadku uprostřed přenosu, 2,95 MB/s |

Agent 0.3 (ochrana proti zahlcení) je hotový v PR #3, testy na PC prošly, na zařízení neběžel.
