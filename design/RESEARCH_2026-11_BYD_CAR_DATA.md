# BYD car data over local ADB: research notes (issue #115)

> **Status: current.** Research behind EV routing (`design/EV_ROUTING_ANDROID_AUTO.md`): the car
> models, then what CarLink can read from a BYD DiLink head unit (outside temperature, state of
> health, battery capacity, speed, gear, parking brake). Sources read on 2026-11-30, read-only;
> Part 4 records the check on a BYD Tang EV (DiLink 3.0, CAN) on 2026-12-01: the table below lists
> the CAN-FD IDs, the CAN IDs that worked are in Part 4. byd-trip-stats is BSL-licensed: facts only,
> no code copied.

What CarLink uses from this, and what still needs a real car:

| Read | Device / feature | Used for | Checked on a car |
|---|---|---|---|
| Outside °C | 1007 / 1246769216, else A/C 1000 / 1077936184 | energy model field 1.7 | no |
| State of health % | 1014 / 1145045032 (Song Plus 1145047080) | wears a chosen model's pack | no |
| Battery capacity | 1001 / 1146093584 | logged only (Ah does not identify the pack) | no |
| Wheel speed km/h | 1013, id per platform (DiPlay resolves it) | CarPlay tunnels, Android Auto sensor 3 | yes (DiPlay) |
| Gear | 1011 / 555745336 (1 P, 2 R, 3 N, 4 D) | Android Auto sensors 8 and 7 (brake = P) | yes (DiPlay) |

The three parts below are the research reports as written. "You" in them means CarLink.

---

## Part 1. BYD battery-electric models


How to read this
- "Usable" = net capacity as given by EV-database.org (EVDB), which also gives "Nominal" (gross). Where a source only says "battery capacity" the number is in the Usable column with a `?` (usable-vs-gross not stated; LFP packs differ by only about 2-3 percent).
- Weight: "EU" = EV-database figure, EU unladen weight, which includes a 75 kg driver (curb is about 75 kg lower; checked against Tang 2564 EU vs 2489 curb, Atto 2 1645 EU vs 1570 curb). "C" = curb weight from the cited source.
- Frontal area: no source gives it (EVKX gave 2.65 m2 for Tang, which is the only one). Column shows width (no mirrors) x height in mm and **estimated** A = 0.84 x W x H (standard approximation, estimated, not measured).
- Cd: sourced where a number is given, otherwise `n/f` (not found). Cd source tags in the Sources column.
- DC = peak DC charge kW, AC = on-board charger kW (3-phase unless noted). `n/f` = not found.
- Anything with `(est)` is my estimate, not from a source.

### Source key
- EVDB:ID = https://ev-database.org/car/ID (1783 Tang, 2095 Tang Flagship, 1784 Han, 1782 Atto 3, 3192 Atto 3 MY25, 1917 Dolphin 44.9, 3297 Dolphin 60.4, 3102 Seal 61.4, 3515 Seal 82.5 RWD, 2094 Seal U 71.8, 2067 Seal U 87, 3070 Sealion 7 82.5, 3072 Sealion 7 91.3, 3125 Atto 2 45.1, 3268 Atto 2 64.8, 3195 Dolphin Surf)
- ARENA = https://www.arenaev.com/byd_tang_2020-114.php
- AUTODATA-T = https://auto-data.net/en/byd-tang-ii-facelift-2021-ev-86.4-kwh-517hp-awd-46808
- CNC = data.carnewschina.com params pages: byd-yuan-plus/2025, byd-han-ev/2025, byd-tang-ev/2023, byd-seagull/2026, sea-lion-06ev/2026, seal-06ev/2025, sea-lion-05ev/2026, denza/denza-n7/2025, byd-e2, byd-yuan-up/2025, byd-song-plus-ev/2024 (all under https://data.carnewschina.com/database/byd/... or /denza/...)
- EVSPEC = https://www.evspecifications.com/en/comparison/0c728936 , /6cf584e7 , /30138ca4
- WIKI = https://en.wikipedia.org/wiki/BYD_Dolphin , BYD_Seagull , BYD_Seal , BYD_Seal_U , BYD_Sealion_7 , BYD_Atto_2 , BYD_Atto_3 , BYD_Han , BYD_e6
- BYDUK = https://bydukmedia.com/en/archive/byd-atto-3.html
- ACI = https://www.autocarindia.com/cars/byd/emax-7/specifications
- AD-EMAX = https://auto-data.net/en/byd-emax-7-71.8-kwh-204hp-electric-6-seat-53085
- AD-D9 = https://www.auto-data.net/en/denza-d9-ev-103.36-kwh-374hp-4wd-52278
- BYD-FLYER = https://www.byd.com/content/dam/byd-site/america-public/flyer/yuan-plus-flyer-en-20230525.pdf
- BYD-TANG = https://byd.com/content/dam/byd-site/en-be/product/tang/BYD%20TANG.pdf (Cd 0.335 per search summary)

### Naming across markets
- Atto 3 = Yuan Plus (China) = Atto 3 Evo for the 2025+ refresh (74.8 kWh).
- Atto 2 = Yuan Up (China, Uzbekistan, Colombia) = Yuan Pro (most of Latin America) = S1 Pro (Costa Rica). [WIKI Atto 2]
- Seal U EV = Song Plus EV (China). Seal U DM-i is a PHEV (out).
- Atto 1 = Dolphin Mini = Dolphin Surf (Europe, South Africa) = Seagull (China) = Seagull Surf (Uruguay). [WIKI Seagull]
- Sealion 7 = sold in China as Song L EV per WIKI "related model" (the page does not say outright; treat as likely, unverified).
- Seal 06 EV, Sealion 05 EV, Sealion 06 EV are China models (Sealion 05 EV is the "Seal 05 EV" asked about; Seal 05 DM-i is a PHEV and out). Seal 6 (paultan) is an export Seal 06.
- eMAX 7 = M6 in several Asian/Latin markets (from search results, not confirmed on a spec sheet); first-gen e6 is a separate older van/MPV.
- Dolphin Surf = Europe name for Seagull (43.2 kWh export pack).

### Table

| # | Display name | Usable kWh | Gross/nominal kWh | Weight kg | Cd | W x H mm (est. frontal m2) | DC kW | AC kW | Markets / years | Sources |
|---|---|---|---|---|---|---|---|---|---|---|
| 1 | Tang EV 86.4 kWh (export Tang EV, AWD) | 86.4 (EVDB); ARENA says 83.3 usable of 86.4 | 88.0 (EVDB); 89 (EVSpecs) | 2564 EU; 2489 C (AUTODATA-T, ARENA); 2455 C (CNC 2021) | 0.335 | 1950 x 1725 (2.83 est; EVKX 2.65) | 120 (EVDB); 110 (ARENA) | 7.2 (EVDB); 7 (ARENA) | Europe 2022-2025 (AUTODATA-T: Jun 2022-Apr 2025); China 2021- | EVDB:1783, ARENA, AUTODATA-T, BYD-TANG |
| 2 | Tang EV 108.8 kWh (Tang Flagship, AWD) | 108.8 | 111.0 | 2705 EU; 2560 C (China AWD) | 0.335 (est, same body) | 1950 x 1725 (2.83 est) | 170 | 11 | Europe Nov 2024-; China 2023- | EVDB:2095, CNC byd-tang-ev/2023 |
| 3 | Tang EV 90.3 kWh (China only) | 90.3? | n/f | 2360 C | 0.335 (est) | 1950 x 1725 (2.83 est) | 140 | n/f | China 2023- | CNC byd-tang-ev/2023 |
| 4 | Han EV 85.4 kWh (AWD, export) | 85.4 | 88.0 | 2325 EU | 0.233 | 1910 x 1495 (2.40 est) | 120 | 6.6 std (7.4 option) | Europe Mar 2023-Dec 2024; China 2020- (85.44 kWh) | EVDB:1784, CNC byd-han-ev/2025 (Cd) |
| 5 | Han EV 64.8 kWh (China, pre-facelift FWD) | 64.8? | n/f | n/f | 0.233 (est, same body) | 1910 x 1495 (2.40 est) | n/f | n/f | China 2021-2022 | WIKI Han |
| 6 | Han EV 76.9 kWh (China, pre-facelift FWD) | 76.9? | n/f | n/f | 0.233 (est) | 1910 x 1495 (2.40 est) | n/f | n/f | China 2020-2022 | WIKI Han |
| 7 | Han EV 60.5 kWh (China 2025) | 60.5? | n/f | 1920 C | 0.233 | 1910 x 1495 (2.40 est) | 110 | n/f | China 2025 | CNC byd-han-ev/2025 |
| 8 | Han EV 67.4 / 72 / 79.6 kWh (China 2025) | 67.4? / 72? / 79.6? | n/f | 1980 / 2000 / 2080 C | 0.233 | 1910 x 1495 (2.40 est) | 130 / 130 / 155 | n/f | China 2025 | CNC byd-han-ev/2025 |
| 9 | Seal 61.4 kWh RWD | 61.4 | 63.0 | 2045 EU | 0.219 | 1875 x 1460 (2.30 est) | 110 | 11 | Europe from Sep 2023, Australia, SE Asia, Latin America, South Africa, Japan | EVDB:3102, WIKI Seal |
| 10 | Seal 82.5 kWh RWD (MY26) | 82.5 | 84.0 | 2130 EU | 0.219 | 1875 x 1460 (2.30 est) | 150 | 11 | Europe 2026 | EVDB:3515 |
| 11 | Seal 82.5 kWh AWD | 82.5 | 84.0 (est, same pack) | n/f (est about 2250 EU) | 0.219 | 1875 x 1460 (2.30 est) | 150 (est) | 11 (est) | as Seal | WIKI Seal; weight/DC not verified |
| 12 | Seal U 71.8 kWh (Comfort) | 71.8 | 73.0 | 2095 EU; 1995 C (EVSPEC) | 0.32 | 1890 x 1668 (2.65 est) | 115 | 11 | Europe Feb/Apr 2024-; China as Song Plus EV 2021-; not UK/Ireland | EVDB:2094, EVSPEC 30138ca4 (Cd), WIKI Seal U |
| 13 | Seal U 87.0 kWh (Design) | 87.0 | 89.0 | 2222 EU | 0.32 (est, same body) | 1890 x 1668 (2.65 est) | 140 | 11 | Europe 2024-; China Song Plus EV 605 | EVDB:2067 |
| 14 | Song Plus EV 71.7 kWh (China pre-facelift) | 71.7? | n/f | n/f | 0.32 (est) | 1890 x 1660 (2.64 est) | n/f | n/f | China 2021-2023 | WIKI Seal U |
| 15 | Song Plus EV 71.8 / 87.0 kWh (China 2023-24) | 71.8? / 87.0? | n/f | 1920 / 2050 C | 0.32 (est) | 1890 x 1660 (2.64 est) | 90 / 140 | n/f | China 2023- | CNC byd-song-plus-ev/2024 |
| 16 | Sealion 7 82.5 kWh RWD/AWD | 82.5 | 84.0 | 2300 EU (RWD); 2315 C (EVSPEC AWD) | 0.28 | 1925 x 1620 (2.62 est) | 150 | 11 | Europe Oct/Dec 2024-, Hong Kong, Malaysia, Australia Feb 2025, South Africa, Mexico, Singapore, Indonesia | EVDB:3070, EVSPEC 0c728936, WIKI Sealion 7 |
| 17 | Sealion 7 91.3 kWh AWD | 91.3 | 93.0 | 2510 EU | 0.28 | 1925 x 1620 (2.62 est) | 230 | 11 | Europe, UK Feb 2025 | EVDB:3072 |
| 18 | Sealion 7 71.8 kWh (Singapore, Nepal) | 71.8? | n/f | n/f | 0.28 | 1925 x 1620 (2.62 est) | 150 (est) | 11 | Singapore, Nepal | WIKI Sealion 7 |
| 19 | Sealion 7 80.64 kWh (China, as Song L EV?) | 80.64? | n/f | n/f | 0.28 (est) | 1925 x 1620 (2.62 est) | 240 (WIKI says 240 for 80.64, 180 for 71.8 in China) | 11 | China from May 2024 | WIKI Sealion 7 |
| 20 | Atto 3 / Yuan Plus 49.9 kWh (Standard) | 49.92? | n/f | 1640 C (BYD-FLYER); 1625 C (CNC) | 0.29 | 1875 x 1615 (2.54 est) | 70 | 7 | China Feb 2022; Australia, Singapore, Germany, Thailand 2022; India, Brazil, UK Mar 2023, Japan Feb 2023, Philippines, Indonesia, Vietnam, Korea 2025 | WIKI Atto 3, CNC byd-yuan-plus/2025, BYD-FLYER, BYDUK (Cd) |
| 21 | Atto 3 / Yuan Plus 50.25 kWh (Thailand) | 50.25? | n/f | n/f | 0.29 | 1875 x 1615 (2.54 est) | 70 (est) | 7 (est) | Thailand 2024- | WIKI Atto 3 |
| 22 | Atto 3 60.5 kWh (MY23-24) | 60.5 (60.48) | 62.0 | 1825 EU; 1690 C (CNC China) | 0.29 | 1875 x 1615 (2.54 est) | 89 (EVDB); 80 (CNC China); 150 (BYDUK, conflict) | 11 (7 on base) | as row 20; Aug 2022-Apr 2025 Europe | EVDB:1782, BYDUK, WIKI Atto 3 |
| 23 | Atto 3 60.5 kWh (MY25) | 60.5 | 62.0 | 1825 EU; 1725 C (EVSPEC) | 0.29 | 1875 x 1615 (2.54 est) | 110 | 11 | Europe/Australia 2025 | EVDB:3192, EVSPEC 6cf584e7 |
| 24 | Atto 3 Evo 74.8 kWh (2025 refresh) | 74.8? (74.9 in AU listing) | n/f | 1880 C | 0.29 (est, same body) | 1875 x 1615 (2.54 est) | 220 | 11 | Australia, Europe MY26, 2025- | EVSPEC 30138ca4, EVDB:3474, WIKI Atto 3 |
| 25 | Dolphin 30.72 kWh (China base) | 30.72? | n/f | n/f | 0.301 (est) | 1770 x 1570 (2.33 est) | 40 | n/f | China 2021-2022 | WIKI Dolphin |
| 26 | Dolphin 44.9 kWh | 44.9 | 46.0 | 1581 EU | 0.301 (est) | 1770 x 1570 (2.33 est) | 60 (WIKI 60-65) | 7.4 | China Aug 2021; Europe Apr 2023-Jun 2025; Australia Jun 2023; Malaysia, Thailand, Japan Sep 2023, Brazil Jul 2023, Mexico Sep 2023, Indonesia, South Africa 2024, Vietnam | EVDB:1917, WIKI Dolphin |
| 27 | Dolphin 50.25 kWh (Thailand) | 50.25? | n/f | n/f | 0.301 (est) | 1770 x 1570 (2.33 est) | 70 | n/f | Thailand/Vietnam 2024- | WIKI Dolphin |
| 28 | Dolphin 58.56 kWh Long Range (Japan) | 58.56? | n/f | n/f | 0.301 (est) | 1770 x 1570 (2.33 est) | n/f | n/f | Japan Sep 2023 (conflicts with 60.48 elsewhere) | WIKI Dolphin |
| 29 | Dolphin 60.4 kWh | 60.5 (60.48) | 62.0 | 1733 EU; 1658 C (EVSPEC) | 0.301 | 1770 x 1570 (2.33 est) | 110 (EVDB/EVSPEC); 88 (WIKI global, older) | 11 | Europe Apr 2023-; Australia; Japan; global; China Champion 2024 | EVDB:3297, EVSPEC 6cf584e7 |
| 30 | Dolphin Surf / Atto 1 / Dolphin Mini 43.2 kWh | 43.2 | 46.0 | 1465 EU; 1370 C (other source) | n/f | 1720 x 1590 (2.30 est) | 85 (EVDB); 65 (other source, conflict) | 11 | Europe May 2025; South Africa; Australia/NZ, Thailand (Atto 1) 2025-26; Latin America as Dolphin Mini 2024- | EVDB:3195, WIKI Seagull |
| 31 | Seagull / Atto 1 / Dolphin Mini 30.08 kWh | 30.08? | n/f | 1160 C | n/f | 1715 x 1540 (2.22 est) | 30 | n/f | China Apr 2023; exports from 2024 (Latin America, Thailand, India none) | CNC byd-seagull/2026, WIKI Seagull |
| 32 | Seagull / Atto 1 / Dolphin Mini 38.88 kWh | 38.88? | n/f | 1240 C | n/f | 1715 x 1540 (2.22 est) | 40 | n/f | as above | CNC byd-seagull/2026 |
| 33 | Seagull 2nd gen 39.2 kWh | 39.2? | n/f | n/f | n/f | n/f | n/f | n/f | China 20 Oct 2026 | WIKI Seagull |
| 34 | Atto 2 / Yuan Up 32 kWh (China) | 32? | n/f | 1430 C | 0.301 | 1830 x 1675 (2.57 est) | 45 | n/f | China Mar 2024 | CNC byd-yuan-up/2025 |
| 35 | Atto 2 / Yuan Up 45.1 kWh | 45.1 (45.12) | 46.5 | 1645 EU; 1520-1570 C | 0.301 | 1830 x 1675 (2.57 est) | 65 | 11 | Europe Mar 2025-; Latin America (Yuan Pro) 2024-; Australia/NZ, Asia | EVDB:3125, EVSPEC 6cf584e7, CNC byd-yuan-up/2025 |
| 36 | Atto 2 51.1 kWh | 51.1? | n/f | n/f | 0.301 | 1830 x 1675 (2.57 est) | n/f | n/f | some export markets | WIKI Atto 2 |
| 37 | Atto 2 64.8 kWh (Europe only) | 64.8 | 67.0 | 1795 EU | 0.301 (est) | 1830 x 1675 (2.57 est) | 155 (UK Comfort); 82 (UK Boost) | 11 | Europe from Aug 2025 (UK), Jan 2026 (Germany) | EVDB:3268, WIKI Atto 2 |
| 38 | eMAX 7 / M6 55.4 kWh | 55.4? | n/f | 1780 (6 seat) / 1800 (7 seat) C | n/f | 1810 x 1690 (2.57 est) | 89 (ACI/CarDekho) | 7 (Smartprix) | India Oct 2024-; M6 in SE Asia/Latin America | ACI, AD-EMAX |
| 39 | eMAX 7 / M6 71.8 kWh | 71.8 (gross per auto-data) | 71.8 | 1895 (6 seat) / 1915 (7 seat) C | n/f | 1810 x 1690 (2.57 est) | 115 | 7 | as above; production Jul 2024- | ACI, AD-EMAX |
| 40 | e6 71.7 kWh (2nd gen) | 71.7 | n/f | 1930 C | n/f | n/f | n/f | 6.6 (GLX) | Singapore, Australia (fleet), Hong Kong, Thailand, Nepal, India; 2021- | WIKI e6 |
| 41 | e6 61 / 80 kWh (1st gen) | 61? / 80? | n/f | 2020 C | n/f | n/f | n/f | n/f | China 2011-2021, taxi fleets in Latin America, Europe, Canada | WIKI e6 |
| 42 | Seal 06 EV 56.6 kWh (China) | 56.64? | n/f | 1800 C | n/f | 1880 x 1495 (2.36 est) | n/f | n/f | China Jun 2025 | CNC seal-06ev/2025 |
| 43 | Seal 06 EV 46.08 kWh (China base) | 46.08? | n/f | n/f | n/f | 1880 x 1495 (2.36 est) | n/f | n/f | China 2025 | auto-data.net 54839 (search result) |
| 44 | Seal 06 EV 52.9 / 64.3 kWh (newer labels) | 52.87? / 64.3? | n/f | 1670 / 1795 C | n/f | 1880 x 1495 (2.36 est) | n/f | n/f | China 2026 | carnewschina.com 2026/01/18 |
| 45 | Sealion 05 EV 57.5 kWh (China, "Seal 05 EV") | 57.5? | n/f | 1710 C | n/f | 1860 x 1630 (2.55 est) | n/f | n/f | China 2025-2026 | CNC sea-lion-05ev/2026 |
| 46 | Sealion 05 EV 68.5 kWh (China) | 68.5? | n/f | 1840 C | n/f | 1860 x 1630 (2.55 est) | n/f | n/f | China 2026 | CNC sea-lion-05ev/2026 |
| 47 | Sealion 05 EV 50.0 / 60.9 kWh (China 2025) | 50.0? / 60.9? | n/f | n/f | n/f | 1860 x 1630 (2.55 est) | n/f | n/f | China Mar 2025 | evkx.net search result |
| 48 | Sealion 06 EV 69.1 kWh (China) | 69.1? (65.3 older) | n/f | 1970-2040 C | 0.28 | 1920 x 1675 (2.70 est) | n/f | n/f | China 2025- | CNC sea-lion-06ev/2026 |
| 49 | Sealion 06 EV 82.7 kWh (China) | 82.7? | n/f | 2080 C | 0.28 | 1920 x 1675 (2.70 est) | n/f | n/f | China 2026 (older 78.7 kWh pack exists) | CNC sea-lion-06ev/2026 |
| 50 | e2 43.2 kWh (China) | 43.2? | n/f | 1340 C | n/f | 1760 x 1530 (2.26 est) | n/f (about 30 min 30-80%) | n/f | China Mar 2024- | CNC byd-e2 |
| 51 | e3 35.2 / 47.3 kWh (China, 2019-21) | 35.2? / 47.3? | n/f | 1330-1360 C | n/f | n/f | n/f | n/f | China 2019-2021 | WIKI e3 |
| 52 | T3 44.9? / 50.3 kWh (van/MPV) | 50.3 gross (auto-data); 44.9 (HK EPD sheet), conflict | 50.3 | 1870 C | n/f | n/f | n/f | n/f | China, Hong Kong 2021- | auto-data.net 45642, eeb.gov.hk BYD_T3_ENG.pdf |
| 53 | Yuan Up 32 kWh | see row 34 | | | | | | | China | |
| 54 | Denza D9 EV 103.36 kWh | 103.36 gross (net n/f) | 103.36 | 2785 C (2022 AWD); 2870 C (2025) | n/f | 1960 x 1920 (3.16 est) | 166 (one source) / 200 (Australian listing), conflict | 11 (AU AWD) | China 2022-; Australia, others | AD-D9, evcentral.com.au |
| 55 | Denza N7 91.3 kWh (RWD / AWD) | 91.3? | n/f | 2320 / 2440 C | n/f | 1935 x 1620 (2.63 est) | 230 | n/f | China 2024-; | CNC denza-n7/2025 |
| 56 | Denza N7 71.8 kWh | 71.8? | n/f | about 2190 C | n/f | 1935 x 1620 (2.63 est) | n/f | n/f | China 2024 | search result summary |

Rows 53 is a duplicate pointer to row 34 (kept only so the numbering matches the search notes); real distinct rows: 55.

### Conflicts I could not resolve
1. Tang 86.4: EVDB says 86.4 usable (88.0 nominal); ARENA says 83.3 usable of 86.4 total; AUTODATA says 86.4 gross. If the Maps field wants usable, 86.4 (EVDB) or 83.3 (ARENA) are the two candidates.
2. Tang DC peak 120 (EVDB) vs 110 (ARENA); AC 7.2 vs 7. Tang Cd 0.335 (BYD Belgium brochure, EVSpecs) vs 0.29 / 2.65 m2 frontal (EVKX, blocked from fetching).
3. Atto 3 60.5 kWh DC: 89 (EVDB MY23-24), 80 (China), 110 (EVDB MY25), 150 (BYD UK media).
4. Dolphin Surf DC: 85 (EVDB) vs 65 (another source).
5. Dolphin Japan 58.56 vs 60.48; Atto 3 74.8 vs 74.88 vs 74.9; T3 44.9 vs 50.3; D9 DC 166 vs 200.
6. No frontal-area numbers found anywhere (only EVKX Tang 2.65); all others are estimates. No Cd found for Seagull, eMAX 7, e6, Seal 06/05 EV, Denza, e2/e3, T3. Seal AWD 82.5 weight/DC not verified.
7. eMAX 7 usable vs gross unknown; M6 market names not confirmed on a spec sheet. 2nd-gen Sealion 06 EV, Han EV and Seal 06 EV China figures are CLTC-era trims that change by model year.

---

## Part 2. SDK and autoservice ids (round 1)


Method: read-only. Overdrive-release (shallow clone), angoikon/byd-trip-stats, tonysmith1sme/Car-Staus-Helper
(decompiled BYD SDK stub), luizfasiqueira/byd-car-sdk, wheregoes/byd-apps, KokoMoko/Kom-BYDMate, local
vendor/diplay (BydBattery.kt). Nothing was run against a car. Links use the default branch.

Legend. "Java SDK" = reflection on android.hardware.bydauto.* (needs BYD signature or shell uid).
"service call" = `service call autoservice 5|7 i32 <device> i32 <featureId>` (code 5 getInt, 7 getFloat).
IMPORTANT: no repo shows a numeric `service call` for any item below except the ones you already have. The
feature IDs below are from the SDK's own BYDAutoFeatureIds; reading them via `service call` is an inference
(same mechanism as your known 1014 / 0x4A50203E), NOT demonstrated by any code found.

### 0. Best single source: decompiled BYDAutoFeatureIds with real IDs

tonysmith1sme/Car-Staus-Helper, `byd_sdk_33/src/main/java/android/hardware/bydauto/BYDAutoFeatureIds.java`
(2641 lines, real values, decimal//hex). Device type table: same dir `BYDAutoConstants.java` lines 12-57:
AC 1000, BODYWORK 1001, AUDIO 1002, LIGHT 1004, POWER 1005, ENERGY 1006, INSTRUMENT 1007, PM2P5 1008,
CHARGING 1009, SECURITY 1010, GEARBOX 1011, ENGINE 1012, SPEED 1013, STATISTIC 1014, COLLISION 1015,
TYRE 1016, SETTING 1023, SENSOR 1043, OTA 1032, MOTOR 1020, VEHICLE_DATA 1048, BIG_DATA 1061, ADAS 1038.
https://github.com/tonysmith1sme/Car-Staus-Helper/blob/main/byd_sdk_33/src/main/java/android/hardware/bydauto/BYDAutoConstants.java#L12
These match your known IDs (STATISTIC_ELEC_PERCENTAGE 1246777400 = 0x4A505038 line 2406; ELEC_DRIVING_RANGE
1246765118 = 0x4A50203E line 2404), so the file is trustworthy and it is on the CAN/old-protocol-family side
for those two (your CANFD vs CAN pairs differ per protocol; the SDK only holds one id per name).

IDs found there (file lines in BYDAutoFeatureIds.java; units are NOT in the file, units below come from
Overdrive/trip-stats code where noted):

| Name | decimal | hex | line | likely device | notes |
|---|---|---|---|---|---|
| BODYWORK_AUTO_TYPE | 1087373328 | 0x40D00010 | 357 | 1001 | backs `BYDAutoBodyworkDevice.getAutoType()` (declared at BYDAutoBodyworkDevice.java:237 in same repo); value is one of the `AUTO_TYPE_*` ints, see section 1 |
| BODYWORK_AUTO_VIN | -1728053195 | 0x99000035 | 358 | 1001 | string/hashed; Overdrive says `getAutoVIN` is a hashed wrapper, `getRealAutoVIN` is the real 17-char VIN. A string cannot come back through `service call ... 5/7` (int/float only) |
| BODYWORK_BATTERY_CAPACITY | 1146093584 | 0x44500010 | 360 | 1001 (or 1014: 0x445000xx ids such as STATISTIC_INSTANT_EV_CONSUME 1146093616 live on 1014; unverified which) | `getBatteryCapacity()`; see section 2 for meaning (Ah on most, remaining 0.1 kWh on old) |
| BODYWORK_BATTERY_POWER | 1146093576 | 0x44500008 | 361 | 1001/1014 | `getBatteryPowerHEV` family; PHEV, half-scale per Overdrive |
| STATISTIC_BATTERY_HEALTHY_INDEX | 1145045032 | 0x44400028 | 2399 | 1014 | SOH index; Overdrive BydFeatureIds.java:403 same id; bogus on PHEV per trip-stats |
| STATISTIC_REMAINING_BATTERY_POWER | 1148190760 | 0x44700028 | 2449 | 1014 | remaining kWh (Overdrive: raw/10 on some); half-scale on PHEV |
| STATISTIC_INSTANT_EV_CONSUME | 1146093616 | 0x44500030 | 2418 | 1014 | instant EV consumption; unit not stated anywhere (do not assume kWh/100km) |
| STATISTIC_MAX_CHARGE_POWER_ALLOW | 877658136 | 0x34500018 | 2429 | 1014 | max allowed charge power (BMS limit); unit not shown. Candidate for "max DC charge power" |
| STATISTIC_MAX_DISCHARGE_POWER_ALLOW | 877658120 | 0x34500008 | 2430 | 1014 | |
| STATISTIC_HIGHEST/LOWEST_BATTERY_VOLTAGE | 1147142192 / 1147142160 | 0x44600030 / 0x44600010 | 2416 / 2427 | 1014 | cell voltage, int/1000 = V (Overdrive BydFeatureIds.java:87-91) |
| STATISTIC_TOTAL_ELEC_CONSUMPTION | 1032871984 | 0x3D906030 | 2453 | 1014 | lifetime counter; unit not shown |
| STATISTIC_MILEAGE1/2_ELEC_CONSUMPTION | 1954 / 1960 | 0x7A2 / 0x7A8 | 2433 / 2439 | 1014 | old small-number ids (trip A/B) |
| INSTRUMENT_DD_LAST_50KM_POWER_CONSUME | 1246777376 | 0x4A505020 | 1282 | 1007 | = `getLast50KmPowerConsume()` (double). Unit: trip-stats keeps it as `instrumentLast50KmPowerConsume`; I did not find a documented unit |
| INSTRUMENT_DD_OUT_TEMP | 1246769216 | 0x4A503040 | 1294 | 1007 | the only "out temp" instrument id; assumed to back `getOutCarTemperature` (not proven) |
| AC_TEMP_OUT | 1077936184 | 0x40400038 | 82 | 1000 | `BYDAutoAcDevice.getTemprature(4)`, 4 = AC_TEMPERATURE_OUT |
| INSTRUMENT_EXTERNAL_CHARGING_POWER / DD_EXTERNAL_CHARGE_POWER | 1246789648 | 0x4A508010 | 1329 / 1181 | 1007 | kW per Overdrive, but unreliable on PHEV (flat rated value) |
| CHARGING_CHARGE_POWER_DD | 842006552 | 0x32300018 | 630 | 1009 | same id as Overdrive INSTRUMENT_CHARGING_CHARGE_POWER_DD (BydFeatureIds.java:254) |
| CHARGING_BATTERY_TYPE | -1728053169 | 0x9900004F | 603 | 1009 | battery type/supplier code; no value table found |
| CHARGING_OBC_TYPE_CONFIG | 614465562 | 0x24A0001A | 666 | 1009 | OBC type config; no value table found |
| CHARGING_CHARGE_BATTERY_VOLT | 1145045000 | 0x44400008 | 622 | 1009 | |
| OTA_BATTERY_VOLTAGE / OTA_BATTERY_POWER_VOLTAGE | 1150287896 / 1128267816 | | 1561 / 1560 | 1032 | 12 V aux, not HV |

Not present in the SDK feature ids at all: vehicle mass, rated/NEDC/WLTP range, HV pack voltage (only cell
min/max), cell count, nominal kWh, trim/variant. Searched names: MASS, WEIGHT, RATED, NEDC, WLTP, CELL, MODEL,
CAR_CONFIG, VEHICLE_CONFIG: no hits.

### 1. Car model / variant

1. `BYDAutoBodyworkDevice.getAutoType()` returns an internal platform code, one of ~80 `AUTO_TYPE_*` ints
   (declared in the real SDK stub, Car-Staus-Helper `bodywork/BYDAutoBodyworkDevice.java` lines 26-105, also in
   luizfasiqueira/byd-car-sdk `sdk-hal/.../BYDAutoBodyworkDevice.java:21-100` and Overdrive
   `stubs-bydauto/.../BYDAutoBodyworkDevice.java`). Examples: F0=0 F3=1 F3R=2 G3=3 L3=4 5A=5 F6=6 6A=7 6B=8
   S6=9 M6=10 SA=11 SADM=12 HA=13 HB=14 HC=15 S8=16 S6DM=17 VA=18 VB=19 3A=20 VC=21 5B=22 SE=23 SEF=24
   VBH=25 VBEV=26 5BH=27 HAEV=28 5AEV=29 SC=30 HD=31 SAH=32 L3G=33 e6H=34 SCH=35 3B=36 HA_15A=37 e6B=38
   SAEV=39 SAEA=40 SCEA=41 MEF=42 MEH=43 MEE=44 RSA=45 HAC=46 ST=47 SEH=48 HAEA=49 HAD=50 HADE=51 e6K=52
   5BHE=53 STF=54 STFD=55 STC=56 STM=57 STE=58 STEB=59 STEM=60 SAHG=61 HAEC=62 HADA=63 5BHI=64 SAHE=65
   HADF=66 MEHD=67 SAFG=73 SAHX=74 MEFD=81 SA2FC=82 SA2H=83 SA2E=84 HADG=85 SAHA=88 SAHB=89 SAHC=90 SAEG=94
   (the luizfasiqueira copy adds 95+ e.g. EMEA=95 EL=96 HA2EM=101 HA2HE=102 EK=138 ... EQ=215 EQE=251).
   These are BYD internal platform/project codes, NOT marketing names and NOT per-trim. No file found maps
   them to models (e.g. which code is Seal vs Atto 3); that mapping would have to be learned from owners.
   Reached by: Java SDK `getAutoType()`; feature id BODYWORK_AUTO_TYPE 1087373328 (inferred device 1001).
   No sample values from a real car found in any repo.
2. Older enum `AUTO_MODEL_*` (Overdrive stub lines 10-20: NEW_QIN_HEV=1, NEW_QIN_EV=2, ... SONG_MAX_HEV=10,
   NULL=11): legacy, only old Qin/Tang/Song.
3. VIN: `getRealAutoVIN()` = real 17-char VIN (Overdrive BydDataCollector.java:6831-6844); `getAutoVIN()` = hashed wrapper on that trim. Overdrive also reads via
   AccOffReaders.java:175-183. trip-stats deliberately excludes VIN from diagnostics
   (VehicleCompatibilityProbe.kt:179). Strings: not reachable through numeric `service call 5/7`.
   WMI "LGX" + 4-8 chars of the VIN could identify model family but no decode table was found in code.
4. System properties actually used:
   - `ro.product.model`: Overdrive reads it and maps substrings of the marketing name to capacity
     (SohEstimator.java:1023-1033 and mapCarTypeToCapacity at :3588). Expected values are strings like
     "Seal", "Seal U DM-i", "Tang", "Atto 3", "Sealion 6", "Han DM-i", "Destroyer 05" (test strings in
     app/src/test/.../SohModelCapacityTest.java:28-115). These are the author's test inputs, NOT captured
     values. Overdrive's own CameraProfiles.java:17 comment says some units expose only a generic "BYD AUTO".
     So treat ro.product.model as unreliable.
   - `ro.vehicle.type` (trip-stats DiLink5Platform.kt:21,24-30): DiLink 5 = starts with "Di5", sample
     "Di5.0_DXF_W" (Sealion 7); DiLink 100 (Atto 3 EVO) = "DiLink100_5.0UI" (CarConfig.kt:324,
     docs/DILINK5-PORT.md:3). Identifies head unit generation, not the car.
   - `ro.product.name`, `ro.product.device`, `ro.build.product`, `ro.clu.size` (Overdrive
     DiLink5ClusterCast.kt:4417-4481, ClusterProjectionController.java:2196, tools/dilink5/od_dashcam_probe.sh:114,161):
     read, no sample values printed in code.
   - `ro.car.protocol` / `sys.car.protocol`: CAN or CANFD (already known; vendor/diplay BydBattery.kt:29-39).
   - NOT found anywhere: `ro.car.*` other than protocol, `persist.car.*`, `sys.car.*` other than protocol,
     any "car type config word" property.
5. trip-stats does NOT detect the car: the user picks a `CarConfig` (data/config/CarConfig.kt, ~50 entries
   with batteryKwh, kerb mass, WLTP km, reference kWh/100km, cdA). Overdrive likewise has a user-picked model
   (assets/web/shared/models/manifest.json, 14 models with nominalKwh).

### 2. Traction battery

`BYDAutoBodyworkDevice.getBatteryCapacity()` (int). Meaning varies, per Overdrive BydDataCollector.java:7117-7140:
- Newer models: static Ah rating (e.g. 150 for Atto 3). Overdrive maps Ah to kWh (SohEstimator.java:3463-3484):
  150->60.48, 153->82.56, 157->61.44, 140->71.8, 170->87.0, 166->85.44, 120->44.9, 135->60.48, 100->38.0,
  80->30.08, 200->108.8, 176->56.4, 180->91.3, 110->43.2, 50/56->18.3, 72/75/79->26.6. Known-Ah list for
  fuzzy snap (+-3 Ah): 50 56 72 75 79 80 100 110 120 135 140 150 153 157 166 170 176 180 200 (:3439).
  Note 135 maps to 60.48 here but trip-stats CarConfig.kt:215 puts a Seagull plate at "135 Ah x 288 V = 38.88",
  so Ah is ambiguous (135 Ah pack at ~448 V vs 288 V): Ah alone does not fix kWh.
- Values 1000..60000 are treated as exact Wh (raw/1000 = kWh) (SohEstimator.java:1119-1124). No model shown
  returning this, treat as speculative.
- Older models: remaining energy in 0.1 kWh (changes with SOC).
- Sentinels: <=0, 255, 254, 65534, 65535 mean unavailable (SohEstimator.java:1161-1167).
- DM-i PHEV: static factory nameplate Ah, e.g. observed "54", "41.00" on a 21.5 kWh car
  (SocHistoryDatabase.java:1322-1330, CHARGING-POWER-INVARIANTS.md:115). Not a live value.
- Another app (wheregoes/byd-apps research/byd-auto-api-reference.md:246) says "Battery %". That contradicts
  Overdrive; Overdrive has field captures, wheregoes' note is a one-line table. Treat as wrong/unverified.
Reached by Java SDK; id BODYWORK_BATTERY_CAPACITY 1146093584 (0x44500010) is the likely numeric id.
Real sample values from a car: only "150 Ah (Atto 3)", "54 Ah / 41.00 (PHEV)" in comments.

Other battery facts in code (useful as a lookup table keyed by Ah or user model):
- Pack kWh and series cell counts (Overdrive SohEstimator.java:3541-3558 cellCountForCapacity): 18.3 kWh 80s,
  26.6 84s, 30.08 96s, 38.0 100s, 43.2 96s, 44.9 104s, 56.4 116s, 60.48 126s, 61.44 128s, 71.8 138s,
  82.56 172s, 85.44 156s, 87.0 166s, 91.3 170s, 108.8 192s. (trip-stats uses 82.5 -> 172s, 74.88 -> 156s.)
- HV pack voltage has no direct getter: Overdrive derives it as per-cell voltage x series count
  (BydDataCollector.java:15470-15490); the event id 1151336480 (onDataEventChanged) under-reads (~494 V vs
  ~570 V on Seal 82.5).
- SOH: `STATISTIC_BATTERY_HEALTHY_INDEX` 1145045032 (BEV); trip-stats `vehiclehealth.getBatteryHealthStatus`
  = 100 observed on Sealion 7 (docs/DILINK5-PORT.md ~line 250); bogus on PHEV.
- trip-stats CarCatalog (data/config/CarConfig.kt, e.g. :100-:760) has kWh, WLTP km, kerb mass kg, reference
  kWh/100km per trim: this is the best open table for mass and consumption by model (Seal Dynamic 61.4 kWh/2045 kg/460 km/17.2;
  Seal Premium 82.5/2130/570/17.2; Seal Excellence 82.5/2260/520/18.5; Dolphin 44.9/1650/340; Atto 3 EVO 74.88).
  Source is ev-database.org per comment at CarConfig.kt:~96. Mass is "approximate EU kerb mass", not an SDK value.

### 3. Outside temperature

- `BYDAutoInstrumentDevice.getOutCarTemperature()` (int) and listener `onOutCarTemperatureChanged(int tempC)`.
  Feature id INSTRUMENT_DD_OUT_TEMP 1246769216 (0x4A503040), device 1007 (inferred). Units: whole degrees C.
  Evidence: Overdrive BydDataCollector.java:9729-9740 stores it as int degC with plausibility -50..60
  (isPlausibleOutsideTempC :10387); trip-stats Dilink5Client.kt:365 "getOutCarTemperature is plain C";
  BydVehicleDataSource.kt:5197-5198 accepts -50..80. CONTRADICTION: Overdrive AccOffReaders.java:260 comment
  says "degC x 10 typically, divide by 10"; its collector does not divide. Use plain degC, validate by range.
- DiLink 5 (Sealion 7, `ro.vehicle.type=Di5*`): instrument getter is dead and returns 0 (trip-stats
  BydVehicleDataSource.kt:5283-5288, Dilink5Client.kt:194). Live source is `BYDAutoAcDevice.getTemprature(4)`
  (4 = AC_TEMPERATURE_OUT, SDK range -40..50 C): feature AC_TEMP_OUT 1077936184 (0x40400038), device 1000.
  Overdrive uses the same fallback (BydDataCollector.java:9731-9737, selectDiLink5OutsideTemperatureC :10391).
- Zero is ambiguous on DiLink 3: trip-stats treats 0 C as legitimate on D3, Overdrive drops raw 0 on the
  instrument path for DiLink 5 only.
- Reached by Java SDK; numeric `service call` untested anywhere (do it with 1007/1246769216 getInt and
  1000/1077936184 getInt, and compare).

### 4. Energy-model extras

- Instant EV consumption: STATISTIC_INSTANT_EV_CONSUME 1146093616 (1014). Unit unknown.
- Last 50 km consumption: `getLast50KmPowerConsume()` double, id 1246777376 (1007). Unit unknown; trip-stats
  has a "last50Km" runtime mapping m53 (BydVehicleDataSource.kt:5196).
- Trip consumption: Overdrive STAT_THIS_TRIP_ELEC_CONSUMPTION 1246801976 (BydFeatureIds.java:402),
  STAT_EV_DRIVING_MILEAGE 1146093608 (:400), STAT_TOTAL_MILEAGE 1246765072 (:409), STAT_ELEC_DRIVING_RANGE
  1246765118 (:412). Units not documented.
- Charging: per-session charged kWh counter CHARGING_CHARGE_CAPACITY 666894360 (device 1009, double, range 0..131.07,
  BydFeatureIds.java:284); charge state 876609560 (known). Charge power: -`onChargingPowerChanged` (trip-stats,
  filter >150); instrument external charging power 1246789648 (kW on BEV, flat rated value on PHEV).
- Max charge power allowed (BMS): STATISTIC_MAX_CHARGE_POWER_ALLOW 877658136 (Car-Staus-Helper line 2429);
  not used by any app found, so unit/behaviour unknown.
- Cell temps (int - 40 = degC): 1148190752 highest, 1148190776 average, 1148190736 lowest
  (Overdrive BydFeatureIds.java:78-86), device 1014 presumably.
- On PHEV every remaining-energy getter reads half of gross nameplate (Overdrive BydDataCollector.java:285-300,
  correction x2.0).
- Not found: OBC power rating value, rated range, max DC kW as numbers, vehicle mass getter.

### 5. What did not work / not found

- `gh search code` returned nothing for getBatteryCapacity, getOutCarTemperature, 1246777400,
  "service call autoservice" with the quoting I used (empty results, not proof of absence). It did return
  the BYDAutoBodyworkDevice stub repos (Overdrive, wheregoes/byd-apps, tonysmith1sme/Car-Staus-Helper,
  luizfasiqueira/byd-car-sdk, leminhtran8668/bydaudiomod, rewin0087/byd_dashboard_auto) and 882901008 hits
  that are all copies of DiPlay BYD_NAVIGATION.md (plus huaixiaodu-debug/HS5 java/hr0.java, KokoMoko docs:
  not opened). Only the first three were opened.
- No repo shows real captured values of getAutoType or ro.product.model. No model-name decode for AUTO_TYPE.
- No numeric `service call` examples beyond vendor/diplay BydBattery.kt:48-50.
- Kom-BYDMate (KokoMoko) uses a local DiPlus-style API, not SDK ids; nothing relevant found
  (grep for getprop/ro.*/getAutoType/getBatteryCapacity returned only capacity setting code).
- byd-trip-stats: hides its SDK method/class names behind a runtime "private extension" (RuntimeExtensionBridge,
  maps m29, m53, s10 etc.), so many numeric/method names are not in the open source; known public names
  seen: getBatteryCapacity (BydVehicleDataSource.kt:3086-3089), getOutCarTemperature (Dilink5Client.kt:367),
  getAutoVIN (excluded). No autoservice numeric IDs, no ro.product.model use.

### 6. Recommendation for CarLink (inference, not from code)

1. Primary: read `ro.vehicle.type`, `ro.product.model`, `ro.build.product` over ADB and log them; also try
   `service call autoservice 5 i32 1001 i32 1087373328` (AUTO_TYPE) and `... 1001 i32 1146093584` /
   `... 1014 i32 1146093584` (battery capacity) on the car; record values to build the mapping.
2. If getBatteryCapacity is 40..260, treat as Ah and map with the Ah table above, ambiguous Ah (135, 150
   family) need cell count or HV voltage: the usual extra check is cells = HV pack V / 3.2 on LFP.
3. Fallback is a user-picked model with kWh (trip-stats CarCatalog / Overdrive manifest).

### Source revisions
Overdrive-release (shallow clone), byd-trip-stats 221e3139, Car-Staus-Helper 185346f,
byd-car-sdk 512aabe, Kom-BYDMate 2c75799, byd-apps 4ae5252.
Base URLs: https://github.com/yash-srivastava/Overdrive-release/blob/main/<path>#L<n>,
https://github.com/angoikon/byd-trip-stats/blob/main/<path>#L<n>,
https://github.com/tonysmith1sme/Car-Staus-Helper/blob/main/<path>#L<n>,
https://github.com/luizfasiqueira/byd-car-sdk/blob/main/<path>#L<n>.
Overdrive paths: app/src/main/java/com/overdrive/app/{byd/BydDataCollector.java, byd/BydFeatureIds.java,
abrp/SohEstimator.java, power/AccOffReaders.java, monitor/SocHistoryDatabase.java}.
trip-stats paths: app/src/main/java/com/byd/tripstats/{sdk/BydVehicleDataSource.kt, sdk/DiLink5Platform.kt,
sdk/VehicleCompatibilityProbe.kt, data/config/CarConfig.kt}, app/src/dilink5/java/com/byd/tripstats/sdk/Dilink5Client.kt,
docs/DILINK5-PORT.md.

---

## Part 3. autoservice reads (round 2)


Nothing was run against a car. Sources (default branch; revisions read):
- OD = yash-srivastava/Overdrive-release b5ae270 (`app/src/main/java/com/overdrive/app/...`)
- TS = angoikon/byd-trip-stats 221e313 (BSL: facts only)
- KM = KokoMoko/Kom-BYDMate 2c75799 (`app/src/main/kotlin/com/bydmate/app/...`, `app/src/test/resources/fid-catalog-*.txt`)
- CS = tonysmith1sme/Car-Staus-Helper 185346f (decompiled BYD SDK 33, `byd_sdk_33/src/main/java/android/hardware/bydauto/...`)
- DP = our own vendor/diplay (`shared/src/main/java/com/shilapi/xcertplay/hud/`)
URL form: https://github.com/<owner>/<repo>/blob/<default branch>/<path>#L<n>

### The most important finding (changes how CarLink should read ids)

Feature ids are NOT the same on every head unit. The SDK computes them per platform. KM ships three real firmware
fid dumps (the symbol-to-id table printed by a DiLink head unit), so this is measured, not guessed:

| Symbol | Leopard 3 / DiLink 5 | Song Plus (DiLink 3, 2022) | Song DiLink 4.0 |
|---|---|---|---|
| Speed.SPEED_AUTO_SPEED | -1807745016 | -1176502256 | 303038472 |
| Gearbox.GEARBOX_AUTO_MODE_TYPE | 555745336 | 555745336 | 555745336 |
| Statistic.STATISTIC_BATTERY_HEALTHY_INDEX | 1145045032 | 1145047080 | 1145045032 |

KM: fid-catalog-leopard3.txt:147,198,201; fid-catalog-songplus.txt:114,152,155; fid-catalog-dilink4.txt:129,171,174
(https://github.com/KokoMoko/Kom-BYDMate/blob/main/app/src/test/resources/fid-catalog-leopard3.txt#L198 etc.).
KM test comment: on Song DiLink 4.0 the compiled Leopard 3 speed constant "answered a sentinel"
(app/src/test/kotlin/com/bydmate/app/camera/BlindSpotBatchTest.kt:12-17). CS (SDK 33) has SPEED_AUTO_SPEED = 303038472
(BYDAutoFeatureIds.java:2384), i.e. the DiLink 4 value. Consequence: -1807745016 is the DiLink 5 speed id only; gear
555745336 is the same on all three; SOH differs on Song Plus. KM's resolver (data/nativestack/FidResolver.kt) looks the
symbol up in the firmware's own catalog first and falls back to the constant. DiPlay's BydVehicleFields.kt:15-16 does the
same thing (symbol first, default second).

### 1. getBatteryCapacity (BODYWORK_BATTERY_CAPACITY 1146093584 = 0x44500010)

- Device type: 1001 (BODYWORK). Evidence: CS BYDAutoDeviceFeaturesMap.java line 17 lists BODYWORK_BATTERY_CAPACITY in the
  BODYWORK set only, not in STATISTIC (line 52); BYDAutoConstants.java:17 BYDAUTO_DEVICE_BODYWORK = 1001. The other
  0x445000xx ids are separate names. So 1001, not 1014.
  Caveat: this is the SDK's own feature-to-device table, and the id value itself is the CS (DiLink 4 family) value. Given
  the per-platform id differences above, the number may differ on other firmware. No repo shows a numeric `service call`
  for it. Not in KM's trimmed catalogs. Not found: any real `service call ... 1001 ... 1146093584` output.
- getInt (SDK getter returns int). OD BydDataCollector.java:7117-7140 and SohEstimator.java:1158-1167.
- Meaning (OD, field-tested only through Java reflection, not `service call`):
  - newer BEV: static Ah rating (OD comment: "e.g. 150 for Atto 3");
  - older: remaining energy in 0.1 kWh (moves with SOC; OD detects this by SOC coupling, SohEstimator.java:200-206);
  - DM-i PHEV: static nameplate Ah, field capture "54" (SocHistoryDatabase.java:1322-1330), so NOT a live value.
  - 1001..59999: OD treats as exact Wh (raw/1000 = kWh), SohEstimator.java:1119-1124. No car shown returning it.
- Valid range / sentinels: OD accepts 1..1000 as Ah; rejects <=0, 255, 254, 65534, 65535 (SohEstimator.java:1161-1167).
  KM sentinels for any autoservice int: 65535 (link error), 1048575, -10013 (wrong transact), -10011
  (KM data/autoservice/SentinelDecoder.kt:6-33).
- Ah to kWh table (OD SohEstimator.java:3463-3484 mapAhToKwh; snap list 3439-3441, tolerance +-3 Ah):
  50/56 -> 18.3; 72/75/79 -> 26.6; 80 -> 30.08; 100 -> 38.0; 110 -> 43.2; 120 -> 44.9; 135 -> 60.48; 140 -> 71.8;
  150 -> 60.48; 153 -> 82.56; 157 -> 61.44; 166 -> 85.44; 170 -> 87.0; 176 -> 56.4; 180 -> 91.3; 200 -> 108.8.
  Your four models:
  - Tang EV 108.8 kWh = 200 Ah (OD). Cross-check TS CarConfig.kt:512 (108.8 kWh). Consistent.
  - Tang EV 86.4 kWh: NOT FOUND anywhere (no 86.4 in OD, TS, KM). Its Ah is unknown. OD's Tang string rule returns
    108.8 for any "TANG" (SohEstimator.java:3624-ish, `ct.contains("TANG")`), so it would mis-size a 86.4 pack.
  - Han 85.44 kWh = 166 Ah (OD). TS CarConfig.kt:642-665 has 85.44 kWh, comment "176S x 3.2 V x 152 Ah"; OD's cell
    count for 85.44 is 156S (SohEstimator.java:3541-3558). The two repos disagree on cells; 166 Ah vs 152 Ah is
    unresolved. Do not key on Ah for Han without a real reading.
  - Seal 82.5 kWh = 153 Ah in OD (82.56), TS says 82.5 kWh / 172S (CarConfig.kt:118-140). 153 Ah x 172S x 3.2 V =
    84.2 kWh, so 153 is not exact; treat the OD number as a label, not physics.
  - Ambiguity: 135 Ah maps to 60.48 in OD but TS CarConfig.kt:215 has a Seagull at "135 Ah x 288 V = 38.88".
    Ah alone does not identify the pack.
- Real sample values with model: only "150 (Atto 3)" and "54 (DM-i PHEV)" in code comments. No captured log line found.

### 2. Battery state of health

- Id: STATISTIC_BATTERY_HEALTHY_INDEX. Device 1014 (STATISTIC), getInt (KM `transact 5`). CS BYDAutoFeatureIds.java:2399
  = 1145045032 (0x44400028); in the STATISTIC set (FeaturesMap line 52). Id is per platform: 1145045032 on Leopard 3 and
  DiLink 4, 1145047080 on Song Plus (see table). KM FidMap.kt:204 (`FidEntry("soh", 1014, 1145045032, 5, INT_PERCENT)`),
  KM data/autoservice/AdbOnDeviceClientTest.kt:68 even shows the literal command
  `service call autoservice 6 i32 1014 i32 1145045032` (code 6 there is a test string, not a read).
- Units: whole percent, 0..100. KM decoder INT_PERCENT = value in 0..100 (nativestack/ParamDecoder.kt:33) and treats
  < 50 as insane for use (AutoserviceChargingDetector.kt:148 SOH_SANITY_MIN = 50.0, used at :389). OD
  `isPlausibleOemSohPercent` = 0 < v <= 100 (BydDataCollector.java:13643-13645); 0 = "no reading", never a real pack.
- Sentinels: 0, 65535, 1048575, -10013, -10011, and anything >100 (OD OemSohReadTest.java:42 feeds 0, -999, 101, 65535
  as "invalid" cases).
- Alternative reads: OD tries, in order, (1) instrument device with device type **1000** and feature 0x44400028
  (BydDataCollector.java:15525-15526, read at :13667-13668), (2) `getStatisticBatteryHealthyIndex`, (3)
  `get(1014, id)` (:13700), (4) generic probe (:13724), (5) `vehiclehealth.getBatteryHealthStatus` accepted only
  50..110 (:13766-13770). TS DiLink 5 uses only `vehiclehealth.getBatteryHealthStatus`, accepted 50..110
  (app/src/dilink5/java/com/byd/tripstats/sdk/Dilink5Client.kt:328); TS docs/DILINK5-PORT.md:256 "=100 observed" (Sealion 7).
  `getBatteryHealthStatus` has no known numeric fid in any repo: NOT FOUND.
- Real samples: 100 on Sealion 7 (TS, DiLink 5); 100 (95 in KM's remaining-kWh comment, "72.0 kWh at 100% SOC / 95% SoH",
  FidMap.kt:49-50) on Leopard 3 (Fangchengbao Tai 3). KM README.en.md:865-869: only Leopard 3 confirmed. OD tests use
  87/91/92 but those are fixtures.
- Caveats: bogus on PHEV per TS/OD (byd-sdk-ids.md); an index of 100 may just be a default, not a measurement; KM says
  availability on other models is unconfirmed.

### 3. Parking brake / EPB

No repo shows a numeric `service call` read for it. NOT FOUND as a verified id. What exists:
- GEARBOX_EPB_STATE = 562036753 (0x21800011), CS BYDAutoFeatureIds.java:931; in the GEARBOX set (FeaturesMap line 28)
  so device 1011. SDK listener `onEPBStateChanged(int)` (TS app/src/dilink3/java/android/hardware/bydauto/gearbox/AbsBYDAutoGearboxListener.java:12).
  Value meaning: NOT FOUND (no constants for it in BYDAutoGearboxDevice.java).
- GEARBOX_PARK_BRAKE_SWITCH = 89129008 (0x5500030), CS :933, device 1011, getter `getParkBrakeSwitch()`
  (gearbox/BYDAutoGearboxDevice.java:90). Constants GEARBOX_PARK_BREAK_SWITCH_INVALID = 0, VALID = 1 (:42-43).
  Unclear whether VALID means "switch value valid" or "engaged"; the name suggests signal validity. Not verified.
- Instrument: INSTRUMENT_ELECTRONIC_PARKING 1032917017 (0x3d911019), INSTRUMENT_PARKING_BRAKING 1032859666 (0x3d903012),
  both device 1007 (INSTRUMENT set). Dashboard lamp states; no value table found.
- Setting: OD AccOffReaders.java:126-127 `getElecHandbrakeState` on BYDAutoSettingDevice (reflection, DiLink 3.0, comment
  "engaged?"; value table NOT FOUND). Related SDK id SET_CAR_ELEC_HANDBRAKE_DET 562036736 = 0x21800000 (CS :2009), same
  0x218000xx block as GEARBOX_EPB_STATE.
- ADAS constants EPB_ACTIVE = 10, EPB_FAILURE = 20 (CS adas/BYDAutoADASDevice.java:73-74): ADAS status codes, not parking state.
- Recommendation (inference): do not rely on EPB; use gear P as the "parked" signal. If you want to probe, read 1011 /
  562036753 (getInt) on the car and log it engaged vs released.

### 4. Gear

Confirmed. Device 1011 (GEARBOX), feature 555745336 = GEARBOX_AUTO_MODE_TYPE (0x21200038, CS :927), getInt.
- Values: 1 P, 2 R, 3 N, 4 D, 5 M, 6 S (CS gearbox/BYDAutoGearboxDevice.java:16-21 GEARBOX_AUTO_MODE_P=1, R=2, N=3, D=4, M=5, S=6).
- OD accepts 1..6, everything else invalid (app/.../byd/DiLink5DirectTelemetry.kt:156,171; `decodeInt(gear, 1, 6)`), and
  its sentinels are 65535, 1048575, -10013, -10011 (:197-198). OD "at rest" test = speed <= 0.5 km/h and gear == 1
  (monitor/SocHistoryDatabase.java:11566-11579). DP BydParkedState.kt:22 uses `takeIf { it in 1..6 }`; DP docs/BYD_NAVIGATION.md:300-308 says
  "checked in the car at walking speed: D, R, P = 4, 2, 1".
- Same id on Leopard 3, Song Plus and Song DiLink 4.0 (KM catalogs, table above). TS also derives gear letters but via its own
  daemon, no id.
- Better one: GEARBOX_AUTOMATIC_GEAR 874512416 (0x34200020, CS :925), device 1011 (in the GEARBOX set). No repo reads it and no
  value table exists: NOT FOUND, no evidence it is better. Stay on 555745336.
- Sentinel when unavailable: 65535 (link error) or -10013 etc.; range check 1..6 covers them.

### 5. Vehicle speed

- Device 1013 (SPEED), getFloat (transact 7), id SPEED_AUTO_SPEED. Float km/h: OD decodes the 32-bit word as
  `Float.fromBits`, accepts finite 0..400 and rounds to whole km/h (DiLink5DirectTelemetry.kt:186-190, 153; also
  `readFreshSpeedKmh` :55-59). SDK range 0.0..282.0 (CS speed/BYDAutoSpeedDevice.java:22-23 SPEED_MAX/SPEED_MIN; getter
  `getCurrentSpeed()` returns double). DP BydWheelSpeed.kt:20 comment "float km/h"; DP docs/BYD_NAVIGATION.md:300 "arrives in whole km/h".
- The id is per platform (see table): -1807745016 Leopard 3 / DiLink 5 only; -1176502256 Song Plus; 303038472 DiLink 4.
  KM FidMap.kt:43 reads it as `FLOAT_KW` decoder (just "float", name is misleading), sentinel -1.0f and NaN/inf
  (SentinelDecoder.kt:31-36). Raw `service call` prints 0xBF800000 for -1.0f.
- Other speed ids (CS BYDAutoFeatureIds.java:2379-2388): SPEED_FROM_GATEWAY 134217760 (0x8000020), SPEED_FL/FR/RL/RR wheel
  speeds, STATISTIC_SPEED_SIG_VDIS 339738632 (0x14400008, device 1014). No repo reads them, units unknown. Not recommended.
- Pedals on the same device (OD DiLink5DirectTelemetry.kt:26-27, 51-53, 154-155): accelerator 874512392 (SPEED_ACCELERATOR_S,
  0x34200008) and brake 874512400 (SPEED_BRAKE_S, 0x34200010), device 1013, getInt, 0..100 percent. Seen only on DiLink 5; whether
  the ids move per platform is unknown.

### Driving state (moving / parked), how the repos do it

- OD: one read of speed + accelerator + brake + gear as a tuple (DiLink5DirectTelemetry.kt:73-80, decodeDynamics :147-160);
  "at rest" = speed <= 0.5 km/h and gear == 1 (P), charging and AC off for a measurement context (SocHistoryDatabase.java:11566-11590).
- TS: `isParked` = gear == "P"; "driving" = gear in D or R and speed > 0 (data/model/VehicleTelemetry.kt:179-182). DiLink 5
  additionally blocks starting a trip when power level is 0 and speed <= 5 (TripRepository.kt:199-200). Gear strings come from
  its own daemon, not a numeric id.
- DP (ours): "video allowed only while gear reads P" (BydParkedState.kt:23, 1 = P), unreadable gear counts as not parked.
- Recommendation (inference): parked = gear == 1 from 1011/555745336. Use speed (resolved per platform) only to double check;
  fail closed when the gear read is a sentinel.

### Not found (plain list)
- Numeric `service call` output for getBatteryCapacity (any model).
- Ah or kWh mapping for Tang EV 86.4 kWh.
- Value table for GEARBOX_EPB_STATE, getParkBrakeSwitch (beyond VALID=1/INVALID=0), getElecHandbrakeState.
- Numeric fid for `vehiclehealth.getBatteryHealthStatus`.
- A better gear id than 555745336.
- Real SOH values on cars other than Leopard 3 and Sealion 7 (both read 100).

## Part 4: checked on a car (2026-12-01)

Tang EV 86.4 kWh, DiLink 3.0 (`di3_3.0ui_row`), system 15.1.28.2510120.1, Android 10,
`ro.car.protocol=CAN`. Read over local ADB with `service call autoservice 5 i32 <device> i32 <id>`.

The IDs in parts 2 and 3 are the **CAN-FD** ones. The car's own SDK (`/system/framework/framework.jar`,
`BYDAutoFeatureIds.<clinit>`) picks each address from `isCanFD` (and `isToyota`), the same split
DiPlay's battery reader already makes:

| Value | CAN-FD | CAN | On this car (CAN) |
|---|---|---|---|
| Outside °C, A/C `getTemprature(4)` (AC_TEMP_OUT, device 1000) | `0x40400038` | `0x13B00038` | **1** (the dash showed 1 °C) |
| Outside °C, `getOutCarTemperature` (INSTRUMENT_DD_OUT_TEMP, device 1007) | `0x4A503040` | `0x408` (1032) | -10011 (not available) |
| State of health (STATISTIC_BATTERY_HEALTHY_INDEX, device 1014) | `0x44400028` (1145045032) | `0x44400828` (1145047080) | **88** |
| `getBatteryCapacity` (BODYWORK_BATTERY_CAPACITY, device 1001) | `0x44500010` | `0x44500810` | 118 (units unclear) |

-10011 (`0xffffd8e5`) is the "not available" reply, and the CAN-FD addresses all return it on this
car. The id that part 3 put down to the Song Plus is simply the CAN one. The A/C `getTemprature(3)`
uses a fixed `0x48a00010` and areas 1/2 the AC_TEMP_MAIN/DEPUTY fields; CAN cabin set point
`0x13B00030` read 22, as the SDK logged. CarLink's `ev/BydCarData` now tries the detected protocol's IDs first, then the other set.
