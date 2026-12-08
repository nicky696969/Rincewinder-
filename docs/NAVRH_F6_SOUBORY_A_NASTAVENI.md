# F6: správce souborů, úpravy z telefonu, nastavení — návrh rozsahu a stav (21. 11. 2026)

> Stav: **implementováno v pracovním stromu, nic není commitnuté ani nasazené.** Vychází z auditu 20. 11. 2026 (`zprava_rincewinder.md`, `overeni_rincewinder.md`) a z kódu `main` = v1.0 (9cff1cc). Rozhodnutí Nickyho jsou v §6.
> Značky: **Doloženo** (kód/test) · **Odvozeno** · **Odhad** · **Nevím**.

## 1) Závěr

| Oblast | Co se dělá | Co se nedělá | Rozhodne Nicky |
|---|---|---|---|
| Předpoklady (krok 0) | R‑01 (MD5 lokální kopie těsně před `rm`, jedinečné lokální jméno při kolizi, `finish` nepřepisuje, kopii sdílenou dvěma záznamy nejde smazat), R‑02 (SAF najde kopii ve složce z uložené cesty, `.part` z předchozího dne se dokončí tam, kde leží), R‑03 jen `todo` + souhrn (STAZENO se při ověřování bere znovu). **Jediné změny starého kódu** | R‑04 (pauzy / `AgentHttpException`), R‑05..R‑22 | zda krok 0 ponechat, nebo ho oddělit. Nové mazání na něm stojí |
| Správce souborů | procházení karty (strom, jen čtení, jakékoli soubory) a Pixelu (SAF strom), hromadný výběr (vše / opak / den), řazení (čas, název, velikost, stav, hodnocení; obě strany), filtr (stav, den, hledání v názvu, hodnocení, odmítnuté, štítek), mřížka 2/3 sloupce / seznam, seskupení po dnech; operace nad **kopiemi na Pixelu**: přejmenovat, přesunout, kopírovat, smazat; z karty smazat jen ověřené (stávající tok) | přejmenování/přesun **na kartě** (DCF jména, změna jména rozbíjí klíč název + velikost, vyžaduje změnu Agenta), mazání čehokoli jiného než ověřených snímků z karty, „smazat vše“ | smí se smazat poslední kopie (karta už nemá)? Nyní **ne** |
| Úpravy z telefonu | přejmenování podle vzoru (`{orig} {ext} {date} {time} {dir} {n}`) s náhledem a kontrolou kolizí; hodnocení −1…5, barevný štítek, klíčová slova, **ruční otočení** (`tiff:Orientation`) zapsané do **XMP sidecaru** `NAME.xmp` vedle kopie; náhled se otáčí podle ručního přepsání | zápis do ARW (RAW se nikdy nemění), zápis EXIF, kód objektivu (lens_core / EXIF Lens Tagger, CLAUDE.md:38), GPS (F5) | název sidecaru `NAME.xmp` (Adobe/ExifTool) vs `NAME.ARW.xmp` (darktable); nyní `NAME.xmp`, přepíše se **jen vlastní** (značka `rincewinder-sidecar`), cizí se nechá |
| Nastavení z telefonu | obrazovka Nastavení (ozubené kolo vpravo od stavového proužku; **4 položky spodní lišty zůstávají**, zamčené rozhodnutí č. 1): souběžné přenosy 1–2, sledovat i JPG, vzor jména kopie při stažení (výchozí = originál), výchozí filtr / řazení / zobrazení / sloupce / seskupení po dnech, zápis XMP ke všem | změna parametrů těla bez Agenta | — |
| Nastavení těla přes Agenta | **kód Agenta 0.3** (zdroj `0.3.0`, vc 4): `caps` ve `/status`, `POST /settime?ms=&k=`, `POST /autopoweroff?value=&k=` (jen s klíčem, reflexe Sony API, na PC vypnuté, hodnota jen z nabídky `getSupportedAutoPowerOffTimes`) + selftest; Pixel to nabídne **jen když `/status` hlásí caps** a po výslovném potvrzení | **sestavení APK, nasazení Agenta 0.3 na tělo, `adb install`, jakýkoli zápis do těla** | souhlas k sestavení a instalaci 0.3; zápis hodin a power‑off je **Nevím** (API 2.10, jednotky `setAutoPowerOffTime` nedoloženy, F0b: čtení 300→0 po restartu) |

## 2) Vazba na nálezy auditu

| Nález | Jak se promítá do nových funkcí |
|---|---|
| R‑01 | Každé mazání z karty (i hromadné) jde přes `DeleteFlow` s MD5 kopie těsně před `rm`; kopie sdílená dvěma záznamy se nesmaže. Přejmenování / přesun nikdy nepřepíše existující soubor. Jedinečné jméno kopie při kolizi (`10361107_NCK01518.ARW`, pak `_2`…) |
| R‑02 | Veškeré nové operace (přejmenovat, přesunout, otevřít, MD5, sidecar) řeší složku **z cesty**, ne z „dnes“ |
| R‑03 | `todo` bere STAZENO při ověřování, souhrn „vše ověřeno“ platí jen když opravdu je. „Ověřit vybrané“ používá totéž ověření jako detail |
| R‑04 | **Neřešeno**: 404/403 z `/file` je pořád „pauza“. Nová mazací akce při `AgentHttpException` neopakuje, jen ohlásí |

## 3) Pravidla bezpečnosti nových operací

| Operace | Pravidlo |
|---|---|
| Smazat kopii na Pixelu | Jen když záznam není `SMAZANO_Z_KARTY` / `NEZNAMY` (jinak je to poslední kopie → odmítnuto s důvodem). Po smazání: `LOKALNE_CHYBI` (patří do Nových, jde stáhnout znovu). Potvrzení podržením 1,5 s |
| Přejmenovat / přesunout | Cíl nesmí existovat (jinak chyba, nikdy přepis). Přesun = kopie + kontrola velikosti a MD5 + až pak smazání zdroje. `localPath` záznamu i sidecar se aktualizují; při chybě zůstane původní stav. Během přenosu je akce vypnutá |
| Sidecar | Zapisuje se přes `.part` + přejmenování; existující **cizí** `.xmp` se nepřepíše (upozornění) |
| Smazat z karty | Stávající pravidla + MD5 kopie těsně před `rm`; hromadný výběr po dnech jen zjednoduší výběr |
| Karta | Procházení karty je jen `GET /ls`; jediný nový zápis je zařazení souboru do fronty (záznam v Pixelu), stahuje a ověřuje stejný `SyncEngine` |
| Tělo | Zápis hodin / power‑off jen přes Agenta 0.3 s klíčem a po potvrzovacím dialogu; Agent kontroluje rozsah a nabídku hodnot |

## 4) Co je hotové a jak je to ověřené

| Část | Soubory | Ověření |
|---|---|---|
| Krok 0 | `DeleteFlow`, `SyncEngine`, `LocalFiles`, `Reconciler` (`LocalCheck`), `SafLocalFiles`, `SyncService` | `Krok0Test` 7 testů (sondy P3, P4, P5 z auditu, kolize, MD5 před `rm`, sdílená kopie, `.part` z jiné složky) |
| Seznam, filtr, výběr | `FileListing` | `FileListingTest` 4 |
| Operace a sidecar | `LocalOps`, `NamePattern`, `Sidecar`, `FileMeta` | `LocalOpsTest` + `NamePatternTest` 10 (JVM implementace nad obyčejnými soubory) |
| Procházení karty | `CardBrowser`, `FileTypes` | `CardBrowserTest` 2 (FakeAgent) |
| Nastavení | `Settings.kt`, `Prefs` | `SettingsTest` 3, `AgentSettingsTest` 2 |
| Agent 0.3 | `AgentHttpServer`, `SonyControl`, `AgentService` | `tools\test_agent.ps1`: kontrola API 10 OK, **50 PASS, 0 FAIL** (36 původních + 14 nových) |
| UI | `FilesScreen`, `BrowsePanes`, `FileDialogs`, `FileWidgets`, `SettingsScreen`, `MainActivity`, `AppViewModel`, `Thumbs` | **jen překlad** (`:app:assembleDebug`), na zařízení neprojeto |

## 5) Co zůstává otevřené

| Otázka | Stav |
|---|---|
| Identita záznamu = `název + velikost + mtime`: dva soubory téhož jména, velikosti a času ve dvou složkách splynou (`Reconciler.associateBy`) | Odvozeno (ověření auditu): neřeší se, vyžaduje změnu klíče (`cardDir`) a migraci uložených dat |
| SAF: `DocumentFile.fromTreeUri` s URI podsložky, `renameTo`, kopie přes `openFileDescriptor`, cache výpisu složky | Odvozeno, **neověřeno na Pixelu** (JVM testy používají obyčejné soubory); výkon hromadných operací nad stovkami souborů je Odhad |
| Vzor jména při stažení mění jména kopií; při změně vzoru uprostřed přenosu se dokončí `.part` pod původním jménem | Odvozeno |
| JPG z karty nemají náhled (`/thumb` je jen pro ARW) | Dol (kód), dlaždice ukáže příponu |
| Zápis hodin a power‑off přes Sony API | **Nevím**, na těle se nic nevolalo |
| Serializace nových polí záznamu v `JsonFileStore` (`org.json`) | Odvozeno, `:app` nemá jednotkové testy |

## 6) Rozhodnutí pro Nickyho

| # | Otázka | Výchozí v kódu |
|---|---|---|
| 1 | ~~Ponechat krok 0 (R‑01..R‑03) v téže změně, nebo oddělit~~ | **Rozhodnuto Nickym 21. 11. 2026: ponechat spolu** (jedna změna, nové mazání na opravách stojí) |
| 2 | Smazat poslední kopii (karta už soubor nemá)? | zakázáno |
| 3 | Název sidecaru: `NAME.xmp` nebo `NAME.ARW.xmp` | `NAME.xmp` |
| 4 | Sestavit a nasadit Agenta 0.3 na tělo (zápis hodin a power‑off) | nic se nenasazuje; `dist\RincewinderAgent_v0.2.0.apk` zůstává |
| 5 | Zařadit R‑04 (404 jako CHYBA souboru, limit pauz) před vydáním | neřešeno |
