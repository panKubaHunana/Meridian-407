# Meridian 407

Vlastní prémiové rozhraní autorádia pro Peugeot 407 SW (displej 768 × 1024 na výšku).

- Aktuální verze: **4.3.1** (podrobnosti a changelog ve `version.json`)
- Zatím jen jako webový náhled (PWA). Vývoj a zkoušení probíhá v sandboxu, do autorádia se zatím nic neinstaluje.
- Písmo Inter – licence SIL OFL (`fonts/OFL-Inter.txt`).

## Číslování verzí
- `X.Y.Z` – Z = drobné úpravy detailů, Y = dokončená celá plocha, X = nová verze

## Aplikace pro rádio (od 4.1.0)
- Složka `android/` = Android aplikace (WebView), ve které běží Meridian offline.
- Sestavení a vydání: `.github/workflows/android.yml` – push do `main` vydá GitHub Release `vX.Y.Z` s APK, rádio pak nabídne aktualizaci.
- Podpisový klíč je jen v tajných údajích repozitáře (`MERIDIAN_KEYSTORE_B64`, `MERIDIAN_KS_PASS`).
