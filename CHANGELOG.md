# Meridian 407 – changelog

Číslování: X.Y.Z – Z = detaily, Y = dokončená celá plocha, X = nová verze.

## 6.0.0 – 12. 12. 2026 (ostrá verze; zahrnuje návrh 5.4.2)
- Navigace: vypínač otevře Mapy.com (nebo jinou navigaci z Nastavení) v plovoucím okně přes plochu – stejně jako v Dashi
- Klimatizace: Meridian ukazuje stav z CAN boxu, ovládáš ji tlačítky pod rádiem (tlačítko Ovládat v rádiu zrušeno)
- Počasí: načte se i bez aktuálního GPS podle poslední známé polohy, při chybě ukáže důvod a zkusí to znovu
- Hlasitost: posuvník v rychlé nabídce ukazuje skutečnou hlasitost rádia a řekne, když ji rádio nepřijme
- Plynulost: katalog widgetů se vykreslí celý, skryté plochy se neobnovují a animace běží jen na aktuální ploše
- Neověřeno v autě: zda rádio přijme hlasitost z aplikace (hlasitost může řídit MCU rádia)

## 5.4.1 – 12. 12. 2026 (návrh: opravy z kontroly v autě)
- Telefon: hovory přes SIM rádia mají obrazovku hovoru Meridianu – délka hovoru, červené sluchátko, přijetí příchozího a klávesnice
- Horní lišta: stav a tlačítko Zapnout v Nastavení › Chování aplikace, lišta se sama znovu spustí, když ji rádio vypne
- Plochy: plynulejší přechod mezi plochami
- Klimatizace a CAN box: výběr aplikace s tlačítkem Zkusit, značky do záznamu rámců, záznam se uloží bez sdílení
- Pád aplikace se uloží do Stažených a Meridian se po pádu stránky sám znovu načte
- Neověřeno v autě: Meridian jako aplikace pro hovory, ukončení hovoru z lišty, opětovné spuštění horní lišty

## 5.4.0 – 12. 12. 2026 (návrh: další vzhledy widgetů)
- Widgety: 16 nových vzhledů – rychloměr, hodiny, počasí, hudba, kontrola vozu, stav vozu a chybové kódy
- Úprava plochy: tlačítko Vzhled přepne vybraný widget na jiný vzhled, v katalogu jsou vzhledy hned za původním widgetem
- Počasí: nový widget s předpovědí na 5 dní, klepnutím otevřeš okno Počasí

## 5.3.1 – 12. 12. 2026 (Domů z widgetů, černá horní lišta)
- Domů: rychlá volba, rychloměr, hodiny s počasím a Model 407 jsou widgety – přesuneš, zvětšíš, odebereš nebo přidáš je sám (Upravit plochu)
- Horní lišta: nový černý vzhled s chromovými tlačítky, 4 vlevo a 2 vpravo
- Domů: místo panelu Jízda hodiny s počasím, rychlá volba je celá zelená
- Domů: místo tlačítka Klimatizace je Hlasový asistent (klimatizaci dál ovládáš na spodní liště rádia)
- Neověřeno v autě: vzhled horní lišty v rádiu, hlasový asistent

## 5.3.0 – 12. 12. 2026 (návrh: Domů podle náčrtu, horní lišta Meridianu, odemčené plochy)
- Domů: nové rozložení podle tvého náčrtu – rychloměr s hodinami, panel Jízda, Model 407 a rychlá volba vlevo
- Horní lišta: vlastní lišta Meridianu se 6 tlačítky (Aplikace, Domů, předchozí a další skladba, Nastavení Androidu, Zpět) v barvě pozadí obrazovek
- Aplikace: nové okno se seznamem aplikací rádia, otevře ho tlačítko vlevo na horní liště
- Plochy: všechny plochy jsou odemčené – widgety jde přidat a přesouvat všude (podržet prst na ploše)
- Neověřeno v autě: tlačítka horní lišty (skladby, Nastavení Androidu, Zpět), seznam aplikací rádia

## 5.2.0 – 11. 12. 2026 (návrh: export knihy jízd podle vzoru, záloha na internet)
- Kniha jízd: export do Excelu přesně podle vzoru z Dashe – listy Kniha jízd, Tankování a Statistika, řádek Celkem
- Kniha jízd: nově čas v pohybu, max. rychlost a odhad paliva a nákladů u každé jízdy
- Záloha: po každém nastartování se export sám nahraje do soukromého repa na GitHubu (bez internetu počká)
- Nastavení › Kniha jízd: repo, token, stav posledního nahrání a období ručního exportu
- Tankování: spotřeba počítá i částečná tankování mezi dvěma plnými
- Neověřeno v autě: nahrávání přes SIM rádia (testováno s napodobeným rádiem), čas v pohybu a max. rychlost z OBD/GPS

## 5.1.1 – 11. 12. 2026 (návrh: výkon na pozadí, výběr klimatizace, odolnost)
- Klimatizace: v Nastavení → Diagnostika vozidla jde ručně vybrat aplikaci, kterou otevře tlačítko Ovládat v rádiu (a vyzkoušet ji)
- Výkon: když je Meridian na pozadí nebo zhasne obrazovka, obnovuje se nejvýš jednou za 5 s a Android posílá data jednou za 3 s – méně zatěžuje rádio, Kniha jízd počítá dál
- Odolnost: widget neznámého typu nebo poškozený záznam v rozložení se přeskočí a nezastaví vykreslení plochy
- Neověřeno v autě: výběr aplikace klimatizace, chování na pozadí (testováno s napodobeným rádiem)

## 5.1.0 – 11. 12. 2026 (klimatizace: bezpečné ovládání přes rádio)
- Klimatizace: tlačítko Ovládat v rádiu (vpravo nahoře) otevře vlastní ovládání klimatizace rádia
- Klimatizace: Meridian dál ukazuje stav z CAN boxu a sám do auta nic neposílá – povely pro 407 nejsou ověřené
- Diagnostika: záznam povelů klimatizace (2 min) do Stažených – podklad pro přímé ovládání v další verzi

## 5.0.0 – 11. 12. 2026 (vše funkční: obsahuje 4.7.0, 4.8.0 a 4.8.1)
- Hudba: okno i widget ovládají skutečný přehrávač (YouTube Music) – jednou povol přístup k oznámením
- Rychlá volba a playlisty YouTube Music: kontakty z telefonu, playlisty sdílením (Sdílet → Meridian)
- Navigace: Domů, Práce, pumpa a parkoviště otevřou aplikaci Mapy.com s trasou
- Klimatizace a diagnostika: stav klimatizace z CAN boxu (jen zobrazení), kontrola vozu po nastartování
- Nastavení: všech 14 dosud nefunkčních voleb funguje (start s rádiem, první plocha, zavírání oken…)

Neověřeno v autě: význam dat klimatizace z CAN boxu (ovládání klimatizace zatím není), přístup k přehrávači a kontaktům, vytáčení, spuštění po zapnutí rádia, sdílení z YouTube Music, trasa v Mapy.com, protokol OBD CAN/KWP. Postup zkoušky: kontrolní seznam PDF v souborech projektu (navody/).

## 4.8.1 – 11. 12. 2026 (návrh, vydán jako součást 5.0.0: audit a kontrola kódu)
- Kontrola: všech 27 widgetů ve třech režimech (sandbox, rádio bez dat, rádio s OBD a CAN boxem), bez chyb skriptu
- Widgety: Hudba, Navigace a Počasí čitelné i v nejmenší velikosti, Stav vozu bez CAN boxu ukazuje pomlčku
- Diagnostika: potvrzení chybového kódu už neztlumí výstrahy chladiva a dobíjení; potvrzení přežije restart
- Playlisty: stejný playlist se nepřidá dvakrát, plný seznam se nepřepíše, odkaz z www.youtube.com jde vložit
- Hudba: když přestane hrát YouTube Music a hraje jiná aplikace, Meridian přepne na ni

## 4.8.0 – 11. 12. 2026 (návrh, vydán jako součást 5.0.0)
- Hudba: okno i widget ukazují a ovládají skutečný přehrávač (YouTube Music)
- Rychlá volba: 6 kontaktů z telefonu, vytočení jedním klepnutím, klávesnice a poslední hovory
- YouTube Music: vlastní playlisty – sdílením (Sdílet → Meridian) nebo odkazem
- Navigace: Domů, Práce, čerpací stanice a parkoviště otevřou aplikaci Mapy.com; Počasí jako na Domů
- Nastavení: start s rádiem, první plocha, automatické zavírání oken, skrytí lišt a nabídka aktualizací fungují

## 4.7.0 – 11. 12. 2026 (návrh, vydán jako součást 5.0.0)
- Klimatizace: stav z CAN boxu (zapnutí, A/C, AUTO, recirkulace, ventilátor, teploty) – jen zobrazení, ovládání zatím není
- Klimatizace: venkovní teplota z čidla auta (OBD), jinak z počasí podle polohy
- Diagnostika: kontrola vozu sama po nastartování a nenápadný pruh při novém chybovém kódu nebo hlášení vozu
- Nastavení OBD: volba protokolu (automaticky, CAN, KWP) se opravdu použije při připojení
- Diagnostika: záznam rámců CAN boxu do Stažených – podklad pro ověření klimatizace v autě

## 4.6.0 – 11. 12. 2026 (Kniha jízd podle Dashe, obsahuje 4.5.1)
- Kniha jízd: km se počítají i na pozadí (Mapy.com, YouTube Music) a jízdy jdou i bez OBD – podle zapnutí rádia a GPS
- Kniha jízd: místo souřadnic název místa (obec, ulice), průměrná rychlost a tlačítko Ukončit jízdu
- Kniha jízd: účel jízdy soukromá / služební a poznámka – klepni na jízdu; účel jde i do Excelu
- Tankování: „Tankoval jsi?“ – když auto stojí minutu u čerpací stanice, nabídne zápis; cena jde zadat i za litr
- Servis: hlídání data (STK, roční prohlídka) – měsíc předem se dlaždice zbarví
- Neověřeno v autě: počítání km na pozadí, jízdy podle zapnutí rádia, nabídka u čerpací stanice (testováno jen s napodobeným rádiem)

## 4.5.1 – 11. 12. 2026 (návrh, vydán jako součást 4.6.0)
- Kniha jízd: km se počítají i na pozadí – když je navrchu Mapy.com nebo YouTube Music
- Kniha jízd: jízdy jdou i bez OBD – začnou zapnutím rádia (zapalování) a skončí jeho vypnutím, km podle GPS
- Kniha jízd: s OBD podle otáček motoru; ujetá vzdálenost = větší z OBD a GPS (výpadek GPS v tunelu nevadí)
- Kniha jízd: rozjetá jízda se po vypnutí rádia nebo pádu aplikace uzavře k poslednímu známému místu
- Kniha jízd: tlačítko Ukončit jízdu – zapíše jízdu hned, když motor běží dál

## 4.5.0 – 10. 12. 2026 (plocha jako Dash)
- Plocha jako v Dashi: mřížka 24 × 21 se čtvercovými poli 32 px pro okno rádia 768 × 710
- Diagnostika: nové výchozí rozložení pro okno rádia; vlastní rozložení se samo přepočítá a widgety zůstanou na místě
- Klimatizace: celá se vejde do okna (kolečka teplot, MONO, odmlžení vpředu i vzadu)
- Úprava plochy: lišta Přidat / Zpět / Smazat / Hotovo je teď vidět nahoře (dřív byla pod okrajem obrazovky)
- Drobnosti: widget Chybové kódy v úzké velikosti, hlasitost bez „NaN“

## 4.4.2 – 10. 12. 2026 (opravy z auditu: Kniha vozu)
- Export do Excelu v rádiu: soubor se uloží do Stažené soubory/Meridian a nabídne se odeslání
- Kniha jízd: rozjetá jízda se průběžně ukládá – neztratí se, když se rádio vypne dřív
- Tankování a servis: tachometr a datum jdou přepsat, záznam jde upravit i smazat (klepni na něj)
- Bez GPS se nezapíše vymyšlená poloha, spotřeba jízdy jen z palubního počítače vozu
- Opravy: widget Palubní počítač už nezamrazí Diagnostiku, žádný falešný poplach Dobíjení, klávesnice nezmenší ani neposune plochu

## 4.4.1 – 6. 12. 2026 (navigace v plovoucím okně)
- Navigace: nové tlačítko NAVIGOVAT – aplikace Mapy.com se otevře v plovoucím okně přesně přes mapu, ne přes celou obrazovku
- Pokud plovoucí okna v rádiu nejsou zapnutá, Meridian je zapne sám (po povolení přes adb) a poradí, co udělat
- Web a mobil: NAVIGOVAT otevře Mapy.com v nové záložce

## 4.4.0 – 6. 12. 2026 (plocha rádia a hodnoty HDi)
- Rádio: Meridian vyplní celou plochu mezi lištami rádia (768 × 710) jako Dash
- Diagnostika: plnicí tlak turba, tlak v railu, průtok vzduchu (MAF) a venkovní teplota z OBD
- Diagnostika: nový widget Monitory – stav samotestů (EGR, FAP, plnicí tlak…) a aktuální chyba s popisem
- Chybové kódy se po připojení OBD samy načtou (jen čtení, nic se nemaže)
- Web a mobil beze změny (náhled okna rádia: adresa ?h=710)

## 4.3.7 – 6. 12. 2026 (celá obrazovka, pod lištami rádia)
- Rádio: Meridian se pokusí kreslit i pod lištami rádia – celá obrazovka 768 × 1024

## 4.3.6 – 6. 12. 2026 (celá obrazovka v rádiu)
- Rádio: Meridian přes celou obrazovku 768 × 1024 (už se neodsazuje od skrytých lišt)
- Rádio: lišty výrobce umí Meridian schovat sám (po jednorázovém povolení přes adb)

## 4.3.5 – 6. 12. 2026 (oprava pádu v rádiu)
- Oprava: aplikace v rádiu padala hned po spuštění (Android 10 uvnitř rádia)
- Skrytí lišt rádia funguje i na Androidu 10; když se nepodaří, Meridian běží dál

## 4.3.4 – 5. 12. 2026 (původní vzhled Mapy.com)
- Mapa: Mapy.com v původních barvách (bez převrácení do tmavé)
- Mapa: logo a © Mapy.com na světlém štítku, čitelné na mapě
- Navigace: pryč popisek o sandboxu, když je mapa Mapy.com

## 4.3.3 – 5. 12. 2026 (mapa i na mobilu)
- Mapa: i v prohlížeči a na mobilu z Mapy.com (CARTO bez klíče už nefunguje)
- Nastavení › Chování aplikace: Mapový podklad ukazuje Mapy.com

## 4.3.2 – 5. 12. 2026 (oprava mapy)
- Oprava: pád stránky v Safari na iPhonu po otevření okna Mapy.com
- Mapa: o dvě třetiny méně dlaždic, při posunu se znovu používají
- Mapa: barevný filtr na celé mapě místo na každé dlaždici (méně paměti)

## 4.3.1 – 5. 12. 2026 (mapa Mapy.com)
- Navigace: mapa z Mapy.com (klíč převzatý z Dashe), v tmavém vzhledu
- Navigace: logo a autorská práva Mapy.com přímo na mapě
- Nastavení › Chování aplikace: řádek Mapový podklad ukáže, zda je klíč vložen
- Bez klíče nebo bez signálu se mapa dál kreslí jako dřív (CARTO)
- Klíč Mapy.com je v kódu aplikace; tajný údaj MAPY_API_KEY v GitHubu ho může kdykoli nahradit

## 4.3.0 – 5. 12. 2026 (CAN box)
- CAN box: dveře, kapota, kufr, ruční brzda a světla ze skutečného auta
- CAN box: okamžitá spotřeba, dojezd a palubní počítač
- CAN box: výstrahy z auta v Diagnostice
- Kniha jízd: tachometr přímo z CAN boxu (jednou se naučí podle štítu)
- Klimatizace: zatím beze změny – ovládání přes CAN box u 407 není ověřené

## 4.2.0 – 5. 12. 2026 (OBD adaptér)
- Diagnostika: živá data z OBD adaptéru (otáčky, rychlost, teploty, napětí)
- Diagnostika: čtení a mazání chybových kódů z auta s českým popisem
- Hlídání: teplota chladiva a dobíjení podle skutečných hodnot z OBD
- Kniha jízd: jízda se zapíše sama od nastartování do zhasnutí motoru, tachometr se zadá v Nastavení
- Počasí: skutečné počasí podle polohy vozu
- Aplikace: v autě žádná ukázková data – co nejde zjistit, ukazuje „—“
- Diagnostika: opraveny překrývající se popisky v Kontrole vozu

## 4.1.0 – 5. 12. 2026 (aplikace pro rádio)
- Aplikace: Meridian jako samostatná aplikace pro rádio (celá obrazovka, funguje bez internetu)
- Domů: hlasitost a jas ovládají přímo rádio
- Spodní lišta: telefon, mapy a YouTube Music otevírají aplikace v rádiu
- Poloha: skutečná GPS z rádia místo ukázkové
- Aktualizace: při startu nabídka nové verze s přehledem změn
- Data z auta (OBD, CAN box) zatím ukázková – přijdou ve 4.2.0 a 4.3.0

## 4.0.0 – 5. 12. 2026 (ostrá verze, připravená pro aplikaci do rádia)
- Diagnostika: hlídání teploty chladiva a napětí baterie – výstražný pruh na každé ploše a zvukové varování
- Nastavení: hranice teploty, zvuk a hlasitost varování
- Offline režim: aplikace funguje bez internetu i z GitHubu Meridian-407
- Kód: kompletní kontrola, opraveny drobné chyby, odstraněn nepoužívaný kód

## 3.2.2 – 5. 12. 2026
- Diagnostika: offline databáze chybových kódů v češtině s vyhledáváním podle kódu i slova
- Diagnostika: načtené kódy z auta s českým popisem, klepnutím detail

## 3.2.1 – 5. 12. 2026
- Tankování: graf spotřeby v čase (plná na plnou) s čárou průměru
- Tankování: upozornění na nárůst spotřeby (volba v Nastavení)

## 3.2.0 – 5. 12. 2026
- Nastavení: nová plocha s 9 mini widgety a průhlednými okny s volbami

## 3.0.1 – 5. 12. 2026
- Domů: klepnutím do prázdné plochy rychlý panel – hlasitost, jas a zjednodušená klimatizace

## 3.0.0 – 5. 12. 2026
- Kniha vozu: kniha jízd, evidence tankování, servisní knížka a export do Excelu
- Navigace: plocha nahoře s vypínačem a mapou

## 2.0 – 2.1
- Ovládání: jednotné barvy – vypnuto modře, zapnuto zeleně
- Navigace: první verze plochy

## 1.0 – 1.5
- Plochy v kříži s úvodní animací, Diagnostika, Klimatizace a minimalistická Domů
