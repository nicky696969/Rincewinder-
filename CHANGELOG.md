# Changelog

## Nevydáno

- **Agent 0.3: ochrana proti zahlcení** (20. 12. 2026, větev `fix/agent-brana`). Dřív bral každý požadavek do nového vlákna
  bez stropu (`newCachedThreadPool`). Teď: pevně 16 vláken; pruhy podle zdroje — hromadné čtení (celý soubor, MD5) 2 souběžně,
  z toho MD5 nejvýš 1, interaktivní (náhledy, Range do 1 MB) 1, `/probe` 1; každý pruh má krátkou frontu (2 / 2 / 4 / 0)
  s termínem 20 s (pod readTimeoutem Pixelu), co se nevejde, dostane hned `503` + `Retry-After: 1` + `X-Busy: <pruh>`.
  Plný pool odpoví 503 přímo z accept vlákna. Shodné MD5 téhož souboru se počítají jednou (ostatní se připojí, `X-Cache: join`).
  Jeden 64kB buffer na vlákno, smyčky přenosu a MD5 reagují na zastavení, vlákna pod normální prioritou. `/status` hlásí
  `busyBulk`, `waitBulk`, `busyInteractive`, `waitInteractive`, `busyMd5`, `rejected`, `md5Joined`.
  Hlídač zápisu: přenos, který 30 s nepostoupil (Pixel zmizel uprostřed), se zavře a pruh uvolní (`stalled` v `/status`);
  write() na socketu jinak timeout nemá. Fronta MD5 má termín 12 s, aby se čekání + výpočet vešly do 30 s readTimeoutu Pixelu.
  Test `agent/tests/LoadTest.java` (29 kontrol, bez závislostí; i v `tools/test_agent.ps1`). Nálezy nezávislé kontroly 23. 12. zapracované.
- **Pixel respektuje 503**: `AgentBusyException` (podtřída `AgentHttpException`, Retry-After + náhodný rozptyl 0–0,5 s),
  `retryWhileBusy` v náhledech, velkém náhledu, orientaci, stahování, MD5, ručním ověření, stahování logů a balíku diagnostiky. Čekání na volný pruh se nepočítá jako pokus ani výpadek;
  povolení semaforu se během čekání uvolní. Starý Agent 0.2 503 neposílá, chování s ním se nemění. Test `BusyRetryTest`.
- Sestavení: AGP 9.0.0 → 9.1.1 a Gradle 9.1.0 → 9.3.1. AGP 9.0 oficiálně podporuje nejvýš API 36.1 a s compileSdk 37 varoval;
  API 37 podporuje až 9.1. Kód aplikace beze změny, versionCode zůstává 4 (nové APK není třeba instalovat).

## 1.1.0 STRAYLIGHT — 19. 12. 2026 (větev `straylight`)

Nové ID `com.nicky.straylight` (instaluje se vedle Rincewinderu 1.0), sestavení v GitHub Actions, podpis mimo GitHub
(`tools/sign_v2.py`, klíč u Nickyho). Obsahuje celou F6 níže. Na Pixelu zatím neověřeno.

### Nové
- **Identita STRAYLIGHT**: palety NOC (jantar na matné černé) a DAY:HI-CON (Nastavení → Vzhled), monospace, 1px linky, bez zaoblení.
- **Prohlížeč** na celou obrazovku: listování, štípnutí a dvojklep = zoom, 1:1 na nejostřejší místo, překryvy OSTROST (hrany) a
  PŘEPALY (zebra PRV z vloženého JPEG), histogram s podílem přepalu a slité černé, rychlé hodnocení ✕/1–5, OPTIC.
- **OPTIC** (sklo a clona k sérii): čelo objektivu s čísly clon a lamelami, značka `rw:LensCode` / `rw:FNumber` do XMP sidecaru;
  seznam skel v Nastavení (přidat, odebrat, vložit CSV z registru nebo ze souboru).
- **Diagnostika**: přehled spojení s měřením odezvy (10× ping), historie akcí a chyb (`history.tsv`), balík diagnostiky ZIP
  (bez klíče z QR), logcat těla (jen čtení).
- Mřížka 2–4 sloupce, přepínání štípnutím.


## Nevydáno — F6 (pracovní strom, 21. 11. 2026)

Návrh a stav: `docs/NAVRH_F6_SOUBORY_A_NASTAVENI.md`. Nic z toho není commitnuté, nasazené na tělo ani projeté na Pixelu (testy jádra a překlad ano).

### Nové
- **Správce souborů**: karty Snímky / Karta / Pixel. Řazení (čas, název, velikost, stav, hodnocení), filtr (stav, den, hledání, hodnocení, odmítnuté, štítek), mřížka 2/3 nebo seznam, seskupení po dnech, hromadný výběr (vše, opak, den). Procházení karty jen pro čtení, procházení složky na Pixelu.
- **Operace nad kopiemi na Pixelu**: přejmenovat (i podle vzoru s náhledem), přesunout (kopie + kontrola MD5 + smazání zdroje), kopírovat, smazat (ne poslední kopii; potvrzení podržením).
- **Úpravy**: hodnocení, barevný štítek, klíčová slova a ruční otočení náhledu do XMP sidecaru `NAME.xmp` vedle kopie. RAW se nemění, cizí `.xmp` se nepřepíše.
- **Nastavení** (ozubené kolo): souběžné přenosy, sledování JPG, vzor jména kopie, výchozí zobrazení a řazení, zápis XMP.
- **Agent 0.3 (jen zdroj, nenasazeno)**: `caps` ve `/status`, `POST /settime`, `POST /autopoweroff` s klíčem; Pixel je nabídne jen s Agentem, který je hlásí.

### Opravy (předpoklady nového mazání, audit 20. 11. 2026)
- R‑01: před `rm` z karty se znovu počítá MD5 kopie; kopie se při shodě jmen nepřepisuje (jedinečné jméno); kopii sdílenou dvěma záznamy nejde smazat.
- R‑02: kopie a `.part` se hledají ve složce z uložené cesty, ne jen v dnešní.
- R‑03: po výpadku při MD5 se soubor příště ověří a souhrn „vše ověřeno“ platí jen, když je.
## 1.0.0 — 14. 11. 2026

Pixel appka `1.0.0` (versionCode 3), Agent v těle beze změny (`0.2.0`).

### Nové
- **Apky**: detail aplikace v těle (verze, velikost APK, datum instalace, stav „běží“) jako spodní list;
  spustit / ukončit, záloha APK z těla do Pixelu, stažení logů aplikace z karty, vymazat data, odinstalovat.
- **Instalace APK bez kabelu a karty**: soubor z Pixelu, Sdílet / Otevřít v, odkaz https (jen po potvrzení),
  vydání veřejných GitHub rep, katalog rep ze seznamu OpenMemories-AppList. Volitelná záloha stávající verze.
- Srozumitelné hlášky chyb instalace (jiný podpis, starý Android, málo místa).
- Stavový proužek těla na všech kartách, hlavní akce ukotvená dole, nevratné akce podržením 1,5 s.

### Opravy
- `dadb-fork`: kontrolní součet paketu se počítal přes celý buffer místo odeslaného úseku; adbd na
  Androidu 4.1 spojení zavřel a každý `push` (instalace APK, i přibaleného Agenta) spadl.
- Logy z karty: neúplně stažený soubor se smaže a ohlásí s důvodem (dřív zůstal prázdný soubor bez hlášky).

### Ověřeno na těle (A7 II, Tweak 0.11, hotspot Pixelu)
| Funkce | Výsledek |
|---|---|
| Seznam a detail aplikací přes fork dadb | 8 aplikací, údaje sedí s `dumpsys` a `ls -l` |
| Záloha APK | `com.nicky.focusproject_1.14-diag.apk`, 33 325 B = velikost v těle |
| Logy z karty | `TRAPFOC.LOG` 120 968 B, `SHARP.CSV` 2 951 008 B = velikosti na kartě |
| Instalace z GitHubu, spuštění, odinstalace | DoF Math 1.0 (ověřil Nicky na těle) |

### Neověřeno
- Vymazání dat aplikace (`pm clear`) a mazání z karty: netestováno, jen na výslovný pokyn.
- Instalace ze souboru, ze Sdílet a z odkazu: stejná cesta jako GitHub, samostatně nezkoušeno.
- Jeden případ, kdy se `SHARP.CSV` stáhl prázdný (22:55): příčina neznámá, podruhé prošel celý.
- Sestavení je ladicí (debug podpis), ne vydání s vlastním klíčem.

### Odloženo do 1.1+
OTG kopírování, prohlížeč před stažením s překryvy ostrosti a přepalů, značky stavu a 2/3/4 sloupce v mřížce,
diagnostický balík, přehled spojení, historie akcí, značka skla k sérii, seřízení hodin těla, materiálová
varianta vzhledu (návrh na plátně), dálková spoušť (1.2).
