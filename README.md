# Meridian 407

Vlastní prémiové rozhraní autorádia pro Peugeot 407 SW (displej 768 × 1024 na výšku).

- Aktuální verze a changelog: `version.json` (vydání s APK: záložka Releases).
- Zkoušení a schvalování změn: [Sandbox Meridian](https://github.com/panKubaHunana/Sandbox-Meridian) (PWA pro iPhone/iPad).
- Písmo Inter – licence SIL OFL (`fonts/OFL-Inter.txt`).

## Číslování verzí
- `X.Y.Z` – Z = drobné úpravy detailů, Y = dokončená celá plocha, X = nová verze

## Aplikace pro rádio (od 4.1.0)
- Složka `android/` = Android aplikace (WebView), ve které běží Meridian offline.
- Sestavení a vydání: `.github/workflows/android.yml` – push do `main` vydá GitHub Release `vX.Y.Z` s APK, rádio pak nabídne aktualizaci.
- Podpisový klíč je jen v tajných údajích repozitáře (`MERIDIAN_KEYSTORE_B64`, `MERIDIAN_KS_PASS`).

## Sandbox a schvalování návrhů
- Webová část (`index.html`, `assets/`, `fonts/`, `icons/`, `dtc-cs.js`) se každých 30 min kopíruje do repa Sandbox-Meridian (složka `app/`).
- Adresa `index.html?ram=1&h=710` = režim rámečku sandboxu (měřítko 1:1 jako v rádiu, bez pruhu pod obrazovkou); v rádiu se nepoužije.
- Návrh nové verze = větev `navrh-X.Y.Z` (zkušební sestavení APK, nic nevydá). V sandboxu ho Jakub zkontroluje a klepne na **Schválit a nahrát** →
  úkol „Schválit návrh X.Y.Z“ → `.github/workflows/approve.yml` sloučí větev do `main` a spustí `android.yml` → GitHub Release → rádio nabídne aktualizaci.
