package cz.kuba.meridian

import android.app.Activity
import android.content.Context
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.provider.Settings
import android.media.AudioManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * Most mezi Meridianem (JavaScript, objekt window.MeridianAndroid) a rádiem.
 * Metody s @JavascriptInterface volá Meridian; [push] posílá události opačným směrem
 * do funkce window.meridianNative(typ, data).
 */
class Bridge(private val activity: Activity, @Volatile var web: WebView) {
    /** OBD adaptér (4.2.0). */
    val obd = Obd(activity) { type, data -> push(type, data) }
    /** CAN box přes službu MCU rádia (4.3.0). */
    val can = Can(activity) { type, data -> push(type, data) }
    private val MAPY = "cz.seznam.mapy"
    private val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @JavascriptInterface
    fun info(): String = JSONObject()
        .put("version", Updater.currentVersion(activity))
        .put("volume", volume())
        .put("volumeMax", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        .put("mapy", BuildConfig.MAPY_KEY.isNotEmpty())
        .toString()

    /** API klíč Mapy.com vložený při sestavení (prázdný = mapa z CARTO). */
    @JavascriptInterface
    fun mapyKey(): String = BuildConfig.MAPY_KEY

    /** Hlasitost rádia (hudba / navigace), 0 až volumeMax. */
    @JavascriptInterface
    fun volume(): Int = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

    @JavascriptInterface
    fun setVolume(v: Int) { setVolume2(v) }

    /**
     * 5.4.2 (z auta: posuvník Hlasitost v rychlé nabídce hlasitost nezměnil): nastaví hlasitost a vrátí, co rádio opravdu má.
     * Když rádio přímé nastavení ignoruje, zkusí ji po krocích ubrat / přidat jako tlačítka hlasitosti (adjustVolume).
     * JSON {v: skutečná hlasitost, max, how: "set" | "step" | "none"}.
     */
    @JavascriptInterface
    fun setVolume2(v: Int): String {
        val S = AudioManager.STREAM_MUSIC
        val max = audio.getStreamMaxVolume(S)
        val want = v.coerceIn(0, max)
        val before = audio.getStreamVolume(S)
        var how = "none"
        try { audio.setStreamVolume(S, want, 0) } catch (e: Exception) { }
        var now = audio.getStreamVolume(S)
        if (now == want) how = "set"
        else {
            // Rádio s hlasitostí v MCU: krok po kroku jako fyzická tlačítka (s ukazatelem hlasitosti rádia)
            var n = 0
            while (now != want && n < max + 2) {
                val dir = if (want > now) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                try { audio.adjustStreamVolume(S, dir, if (n == 0) AudioManager.FLAG_SHOW_UI else 0) } catch (e: Exception) { break }
                val nx = audio.getStreamVolume(S)
                if (nx == now) { try { audio.adjustVolume(dir, 0) } catch (e: Exception) { }; if (audio.getStreamVolume(S) == now) break }
                now = audio.getStreamVolume(S); n++
            }
            if (now != before) how = "step"
        }
        return JSONObject().put("v", now).put("max", max).put("how", how).put("from", before).toString()
    }

    /**
     * 5.4.2 (z auta: Počasí zůstalo na „Načítám“): poslední známá poloha z kteréhokoli zdroje rádia (GPS, síť, pasivní),
     * když GPS zrovna nemá fix. "lat,lon,stáří v ms" nebo "".
     */
    @JavascriptInterface
    @android.annotation.SuppressLint("MissingPermission")
    fun lastPos(): String {
        return try {
            val m = activity.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            var best: android.location.Location? = null
            for (p in m.allProviders) {
                val l = try { m.getLastKnownLocation(p) } catch (e: Exception) { null } ?: continue
                if (best == null || l.time > best.time) best = l
            }
            best?.let { "${it.latitude},${it.longitude},${System.currentTimeMillis() - it.time}" } ?: ""
        } catch (e: Exception) { "" }
    }

    /** Jas obrazovky Meridianu v procentech (10–100). Platí, dokud je Meridian vpředu. */
    @JavascriptInterface
    fun setBrightness(pct: Int) {
        activity.runOnUiThread {
            val lp = activity.window.attributes
            lp.screenBrightness = pct.coerceIn(10, 100) / 100f
            activity.window.attributes = lp
        }
    }

    /** Spustí aplikaci rádia: maps (Mapy.com), music (YouTube Music), waze, phone (vytáčení). */
    @JavascriptInterface
    fun open(kind: String): Boolean {
        val pm = activity.packageManager
        val intent = when (kind) {
            "maps" -> pm.getLaunchIntentForPackage("cz.seznam.mapy")
            "music" -> pm.getLaunchIntentForPackage("com.google.android.apps.youtube.music")
            "waze" -> pm.getLaunchIntentForPackage("com.waze")
            "phone" -> Intent(Intent.ACTION_DIAL)
            "climate" -> climateApp()?.let { Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(it) }
            "voice" -> voiceIntent()
            else -> null
        } ?: return false
        return try {
            activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 5.3.1: hlasový asistent (tlačítko na Domů). Zkusí v pořadí: hlasový povel (Google Asistent / asistent rádia),
     * ASSIST, hlasové vyhledávání Google, aplikaci Google. V rádiu bez asistenta vrátí null → Meridian ukáže hlášku.
     */
    private fun voiceIntent(): Intent? {
        val pm = activity.packageManager
        val list = listOf(
            Intent(Intent.ACTION_VOICE_COMMAND),
            Intent(Intent.ACTION_ASSIST),
            Intent(android.speech.RecognizerIntent.ACTION_WEB_SEARCH),
            pm.getLaunchIntentForPackage("com.google.android.googlequicksearchbox")
        )
        return list.firstOrNull { it != null && it.resolveActivity(pm) != null }
    }

    /**
     * 5.1.0: vlastní aplikace klimatizace rádia (jako zkratka v Dashi): první spustitelná aplikace,
     * jejíž název nebo balíček obsahuje některé z klíčových slov. Meridian sám do CAN boxu nic neposílá.
     */
    private fun climateApp(): android.content.ComponentName? = climateHit()?.let { android.content.ComponentName(it.activityInfo.packageName, it.activityInfo.name) }

    private val CLIMA_KEYS = listOf("klimatiz", "centrální ovládání", "centralni ovladani", "climate", "hvac", "aircon", "air condition")
    private val CLIMA_SKIP = listOf("weather", "počasí", "pocasi", "meteo")
    private fun prefs() = activity.getSharedPreferences("meridian_set", Context.MODE_PRIVATE)

    /** Všechny spustitelné obrazovky rádia (kromě Meridianu), seřazené podle názvu. */
    private fun launchers(): List<android.content.pm.ResolveInfo> {
        val pm = activity.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != activity.packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
    }

    /** Odhad podle názvu: nejdřív shoda v názvu obrazovky, až pak v názvu balíčku; počasí se přeskočí. */
    private fun climateGuess(all: List<android.content.pm.ResolveInfo>): android.content.pm.ResolveInfo? {
        val pm = activity.packageManager
        val list = all.map { it to it.loadLabel(pm).toString() }
            .filter { (r, l) -> CLIMA_SKIP.none { k -> l.contains(k, true) || r.activityInfo.packageName.contains(k, true) } }
        return (list.firstOrNull { (_, l) -> CLIMA_KEYS.any { k -> l.contains(k, true) } }
            ?: list.firstOrNull { (r, _) -> listOf("hvac", "aircon", "climate").any { k -> r.activityInfo.packageName.contains(k, true) } })?.first
    }

    /**
     * Obrazovka klimatizace: 5.1.1 přednost má ruční výběr z Nastavení (uložený balíček + obrazovka),
     * pokud v rádiu pořád je; jinak odhad podle názvu.
     */
    private fun climateHit(): android.content.pm.ResolveInfo? = try { climateIn(launchers()) } catch (e: Exception) { null }

    private fun climateIn(all: List<android.content.pm.ResolveInfo>): android.content.pm.ResolveInfo? {
        val pkg = prefs().getString("clima_pkg", null); val cls = prefs().getString("clima_cls", null)
        return all.firstOrNull { pkg != null && it.activityInfo.packageName == pkg && it.activityInfo.name == cls } ?: climateGuess(all)
    }

    /** 5.1.0: název nalezené obrazovky klimatizace rádia a její balíček, nebo "" (Nastavení, hlavička záznamu). */
    @JavascriptInterface
    fun climateName(): String = try {
        climateHit()?.let {
            val manual = prefs().getString("clima_pkg", null) == it.activityInfo.packageName && prefs().getString("clima_cls", null) == it.activityInfo.name
            it.loadLabel(activity.packageManager).toString() + " (" + it.activityInfo.packageName + ")" + if (manual) " · vybráno ručně" else " · odhad podle názvu"
        } ?: ""
    } catch (e: Exception) { "" }

    /**
     * 5.1.1: seznam aplikací rádia pro ruční výběr klimatizace (Nastavení → Diagnostika vozidla).
     * JSON pole {n: název, p: balíček, c: obrazovka, g: odhad podle názvu, s: právě vybraná}; odhad a vybraná nahoře.
     */
    @JavascriptInterface
    fun climateApps(): String {
        val out = org.json.JSONArray()
        try {
            val pm = activity.packageManager
            val all = launchers(); val guess = climateGuess(all); val cur = climateIn(all) // stejné objekty → porovnání ===
            val sorted = all.sortedByDescending { (if (it === cur) 2 else 0) + (if (it === guess) 1 else 0) }
            for (r in sorted) out.put(JSONObject().put("n", r.loadLabel(pm).toString()).put("p", r.activityInfo.packageName)
                .put("c", r.activityInfo.name).put("g", r === guess).put("s", r === cur))
        } catch (e: Exception) { }
        return out.toString()
    }

    /** 5.1.1: uloží ručně vybranou aplikaci klimatizace; prázdný balíček = zpět na odhad podle názvu. */
    @JavascriptInterface
    fun setClimateApp(pkg: String, cls: String): Boolean = try {
        val e = prefs().edit()
        if (pkg.isBlank()) e.remove("clima_pkg").remove("clima_cls") else e.putString("clima_pkg", pkg).putString("clima_cls", cls)
        e.apply(); true
    } catch (e: Exception) { false }

    /** 5.1.1: zkusí otevřít vybranou aplikaci (tlačítko Vyzkoušet v Nastavení). */
    @JavascriptInterface
    fun openClimate(): Boolean = open("climate")

    @Volatile private var sniffing = false

    /**
     * 5.1.0: záznam povelů klimatizace. Po dobu [sec] sekund čte systémový log rádia (logcat) a uloží řádky
     * od aplikací rádia a MCU/CAN boxu, k nim záznam rámců z CAN boxu, do Stažených. Podle toho se dá zjistit,
     * jaké povely posílá vlastní ovládání klimatizace rádia. Jen čte – nic neposílá.
     * Vrací "ok" (běží, výsledek přijde jako zpráva "sniff"), "perm" (chybí READ_LOGS) nebo "busy".
     */
    @JavascriptInterface
    fun sniff(sec: Int): String {
        if (activity.checkSelfPermission("android.permission.READ_LOGS") != PackageManager.PERMISSION_GRANTED) return "perm"
        if (sniffing) return "busy"
        sniffing = true
        val dur = sec.coerceIn(10, 300)
        Thread {
          var res = "err:záznam se nepovedl"
          try {
            val sb = StringBuilder("Meridian – záznam povelů klimatizace (" + dur + " s), " + java.util.Date() + "\n")
            sb.append("Aplikace klimatizace rádia: ").append(climateName().ifBlank { "nenalezena" }).append("\n\n--- Systémový log (filtrováno) ---\n")
            val keys = Regex("(?i)mcu|canbus|can_?box|rzc|raise|hvac|clima|aircon|air_?con|airc|\\bac\\b|qf\\.|navigationbar|carinfo|carset|serial|uart|tty")
            var timeUp = false
            try {
                val p = Runtime.getRuntime().exec(arrayOf("logcat", "-v", "time", "-T", "1"))
                val stop = Thread { try { Thread.sleep(dur * 1000L) } catch (e: InterruptedException) { }; timeUp = true; p.destroy() }
                stop.start()
                p.inputStream.bufferedReader().useLines { lines ->
                    for (l in lines) if (keys.containsMatchIn(l) && sb.length < 3_000_000) sb.append(l).append('\n')
                }
            } catch (e: Exception) { if (!timeUp) sb.append("Log nejde číst: ").append(e.message).append('\n') } // po uplynutí času destroy() zavře čtení – to není chyba
            sb.append("\n--- Rámce z CAN boxu ---\n").append(can.logText())
            val name = "Meridian-povely-klima-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".txt"
            res = writeDownload(name, "text/plain", sb.toString().toByteArray(), false)
          } catch (e: Throwable) { res = "err:" + (e.message ?: e.javaClass.simpleName) }
          finally {
            sniffing = false
            push("sniff", res)
            // Meridian je při záznamu obvykle na pozadí (ovládá se aplikace rádia) – oznámit i hláškou Androidu
            val msg = if (res.startsWith("ok:")) "Meridian: záznam povelů uložen do " + res.substring(3) else "Meridian: záznam povelů se nepovedl (" + res.removePrefix("err:") + ")"
            activity.runOnUiThread { try { android.widget.Toast.makeText(activity, msg, android.widget.Toast.LENGTH_LONG).show() } catch (e: Exception) { } }
          }
        }.start()
        return "ok"
    }

    /**
     * 4.4.1: Mapy.com v plovoucím okně (freeform) přesně přes mapu Navigace.
     * [fx], [fy], [fw], [fh] = obdélník v podílech okna WebView (0–1), ať nezáleží na měřítku.
     * Vrací: "ok" | "noapp" (Mapy.com nejsou nainstalované) | "restart" (zapnuto, projeví se po restartu
     * rádia) | "perm" (freeform vypnutý a Meridian ho nesmí zapnout sám) | "err:…".
     */
    @JavascriptInterface
    fun mapyFloat(fx: Double, fy: Double, fw: Double, fh: Double): String {
        val intent = activity.packageManager.getLaunchIntentForPackage(MAPY) ?: return "noapp"
        val cr = activity.contentResolver
        val feature = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
        val on = Settings.Global.getInt(cr, "enable_freeform_support", 0) == 1 &&
            Settings.Global.getInt(cr, "force_resizable_activities", 0) == 1
        if (!feature && !on) {
            // Stejné nastavení jako u Dashe; zapsat ho smí jen aplikace s WRITE_SECURE_SETTINGS (pm grant).
            if (activity.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return "perm"
            return try {
                Settings.Global.putInt(cr, "enable_freeform_support", 1)
                Settings.Global.putInt(cr, "force_resizable_activities", 1)
                "restart"
            } catch (e: Exception) { "perm" }
        }
        val loc = IntArray(2)
        web.getLocationOnScreen(loc)
        val w = web.width.toDouble(); val h = web.height.toDouble()
        val r = Rect(
            (loc[0] + fx * w).toInt(), (loc[1] + fy * h).toInt(),
            (loc[0] + (fx + fw) * w).toInt(), (loc[1] + (fy + fh) * h).toInt()
        )
        return try {
            val opts = ActivityOptions.makeBasic().setLaunchBounds(r)
            // Režim okna 5 = WINDOWING_MODE_FREEFORM (skryté API Androidu 10, proto přes reflexi;
            // když ho systém nepustí, plovoucí okno zařídí už samotné hranice setLaunchBounds).
            try {
                ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType).invoke(opts, 5)
            } catch (e: Throwable) { }
            activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), opts.toBundle())
            "ok"
        } catch (e: Exception) {
            "err:" + (e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * 4.4.2: Uloží soubor (export do Excelu) do Stažené soubory/Meridian a nabídne sdílení – stejně jako Dash.
     * WebView sám stahovat neumí (nemá DownloadListener), proto přes most. [b64] = obsah v Base64.
     * Vrací "ok:Stažené soubory/Meridian/<název>" nebo "err:<důvod>".
     */
    @JavascriptInterface
    fun saveFile(name: String, mime: String, b64: String): String = try {
        writeDownload(name, mime, android.util.Base64.decode(b64, android.util.Base64.DEFAULT), true)
    } catch (e: Exception) { "err:" + (e.message ?: e.javaClass.simpleName) }

    /** 5.4.1: jako [saveFile], ale bez nabídky sdílení, když [share] = false (záznam rámců – bod C7). */
    @JavascriptInterface
    fun saveFile2(name: String, mime: String, b64: String, share: Boolean): String = try {
        writeDownload(name, mime, android.util.Base64.decode(b64, android.util.Base64.DEFAULT), share)
    } catch (e: Exception) { "err:" + (e.message ?: e.javaClass.simpleName) }

    /** Zápis do Stažených soubory/Meridian (MediaStore, Android 10+); [share] = nabídnout sdílení. */
    private fun writeDownload(name: String, mime: String, bytes: ByteArray, share: Boolean): String {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "Meridian.xlsx" }
        return try {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, safe)
                put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
                put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/Meridian")
            }
            val r = activity.contentResolver
            val uri = r.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return "err:Do Stažených souborů nejde zapisovat"
            (r.openOutputStream(uri) ?: return "err:Soubor nejde otevřít").use { it.write(bytes) }
            if (share) activity.runOnUiThread {
                try {
                    val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    activity.startActivity(Intent.createChooser(send, "Odeslat soubor").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) { /* rádio nemá aplikaci ke sdílení – soubor zůstává ve Stažených */ }
            }
            "ok:Stažené soubory/Meridian/$safe"
        } catch (e: Exception) {
            "err:" + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** 4.5.1: počítadla km, start/stop motoru a události od čísla [since] pro Knihu jízd (viz [Drive]). */
    @JavascriptInterface
    fun drive(since: Int): String = Drive.json(since)

    // ----- 5.2.0: záloha Knihy jízd na internet (GitHub, viz [Upload]) -----
    /** Zařadí export do fronty nahrávání: [repo] = vlastník/název, [path] = cesta v repu, [b64] = obsah. Vrací "ok" nebo "err:…". */
    @JavascriptInterface
    fun uploadQueue(repo: String, path: String, b64: String): String = Upload.queue(repo, path, b64)

    /** Uloží token (prázdný = smazat). Zpátky do stránky se token nikdy nevrací. */
    @JavascriptInterface
    fun uploadToken(token: String) = Upload.setToken(token)

    /** Ověří přístup tokenu k repu; výsledek je pak v [uploadStatus]. */
    @JavascriptInterface
    fun uploadTest(repo: String) = Upload.test(repo)

    /** Stav: {at, ok, msg, n, okAt, token, pend}. */
    @JavascriptInterface
    fun uploadStatus(): String = Upload.json()

    /** Zkusit frontu nahrát hned. */
    @JavascriptInterface
    fun uploadNow() = Upload.kick(200)

    // ----- 4.8.0: hudba, rychlá volba, odkazy do aplikací, volby pro Android -----
    /** Právě hraje (JSON viz [NowPlaying.json]); allowed=false = chybí přístup k oznámením. */
    @JavascriptInterface
    fun media(): String = NowPlaying.json()

    /** play (přehrát / pozastavit) | next | prev */
    @JavascriptInterface
    fun mediaCmd(cmd: String) = NowPlaying.command(cmd)

    /** Otevře v Androidu nastavení Přístup k oznámením (povolení pro čtení přehrávače). */
    @JavascriptInterface
    fun mediaAccess(): Boolean = try {
        activity.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    /** Kontakty z telefonu spárovaného s rádiem (jméno + číslo), nejvýš 500. Prázdné pole = bez oprávnění. */
    @JavascriptInterface
    fun contacts(): String {
        val out = org.json.JSONArray()
        if (activity.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return out.toString()
        try {
            activity.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER, android.provider.ContactsContract.CommonDataKinds.Phone.STARRED),
                null, null, android.provider.ContactsContract.CommonDataKinds.Phone.STARRED + " DESC, " + android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC" // oblíbené vždy před limitem 500
            )?.use { c ->
                while (c.moveToNext() && out.length() < 500) out.put(JSONObject().put("n", c.getString(0) ?: "").put("num", c.getString(1) ?: "").put("fav", c.getInt(2) == 1))
            }
        } catch (e: Exception) { }
        return out.toString()
    }

    /** Požádá o oprávnění ke kontaktům a k vytáčení (rychlá volba). */
    @JavascriptInterface
    fun askContacts() = activity.runOnUiThread {
        try { activity.requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.CALL_PHONE, android.Manifest.permission.ANSWER_PHONE_CALLS), 7) } catch (e: Exception) { }
    }

    /** Zavolá číslo – starší rozhraní (true = něco se otevřelo). Od 5.4.1 přes [callTo]. */
    @JavascriptInterface
    fun call(number: String): Boolean = callTo(number).let { it == "bt" || it == "app" || it == "sim" }

    /**
     * 5.4.1: zavolá číslo z rychlé volby přes Bluetooth telefon rádia (nebo přes SIM rádia, když to Jakub zvolí).
     * Vrací "bt" | "app" (otevřena aplikace telefonu, číslo vytočit v ní) | "sim" | "none" | "err:…" – viz [Phone.call].
     */
    @JavascriptInterface
    fun callTo(number: String): String = try {
        Phone.call(activity, number, prefs().getString("call_via", "sim") ?: "sim")
    } catch (e: Throwable) { "err:" + (e.message ?: e.javaClass.simpleName) }

    /** 5.4.1: kudy volat – "bt" (Bluetooth telefon rádia, výchozí) nebo "sim" (Android přes SIM rádia). */
    @JavascriptInterface
    fun setCallVia(v: String) { prefs().edit().putString("call_via", if (v == "bt") "bt" else "sim").apply() }

    /** 5.4.1: přijmout příchozí hovor (jen když je Meridian aplikací pro hovory). */
    @JavascriptInterface
    fun answerCall(): Boolean = Phone.answer()

    /** 5.4.1: tónová volba během hovoru (jen s obrazovkou hovoru Meridianu). */
    @JavascriptInterface
    fun dtmf(k: String): Boolean = k.isNotEmpty() && CallService.dtmf(k[0])

    /** 5.4.1: je Meridian aplikací pro hovory (vlastní obrazovka hovoru)? */
    @JavascriptInterface
    fun isDialer(): Boolean = Phone.isDialer(activity)

    /** 5.4.1: požádá Android o nastavení Meridianu jako aplikace pro hovory. Vrací false, když to rádio neumí. */
    @JavascriptInterface
    fun askDialer(): Boolean {
        val i = Phone.dialerIntent(activity) ?: return false
        activity.runOnUiThread { try { activity.startActivityForResult(i, 9) } catch (e: Exception) { } }
        return true
    }

    /** 5.4.1: číslo z vytáčení (DIAL tel:) při studeném startu – stránka si ho vyzvedne a otevře klávesnici. */
    @JavascriptInterface
    fun takeDial(): String { val s = MainActivity.pendingDial ?: ""; MainActivity.pendingDial = null; return s }

    /** 5.4.1: aplikace telefonu rádia (název + balíček), nebo "". */
    @JavascriptInterface
    fun phoneName(): String = Phone.name(activity)

    /** 5.4.1: seznam aplikací pro ruční výběr telefonu (stejný tvar jako [climateApps]). */
    @JavascriptInterface
    fun phoneApps(): String = Phone.apps(activity)

    @JavascriptInterface
    fun setPhoneApp(pkg: String, cls: String): Boolean = Phone.setApp(activity, pkg, cls)

    /** 5.4.1: stav hovoru Androidu {st: idle|ring|off, t: začátek v ms}. */
    @JavascriptInterface
    fun callState(): String = Phone.json()

    /** 5.4.1: červené sluchátko v liště hovoru. "ok" | "key" | "perm" | "none". */
    @JavascriptInterface
    fun endCall(): String {
        val r = Phone.end(activity)
        if (r == "perm") activity.runOnUiThread { try { activity.requestPermissions(arrayOf(android.Manifest.permission.ANSWER_PHONE_CALLS), 8) } catch (e: Exception) { } }
        return r
    }

    /** 5.4.1: otevře aplikaci telefonu rádia (obrazovka hovoru). */
    @JavascriptInterface
    fun openPhoneApp(): Boolean = try {
        val r = Phone.current(activity) ?: throw IllegalStateException()
        activity.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(android.content.ComponentName(r.activityInfo.packageName, r.activityInfo.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    /** 5.4.1: zkusí otevřít libovolnou aplikaci ze seznamu (tlačítko Vyzkoušet u výběru klimatizace / telefonu). */
    @JavascriptInterface
    fun tryApp(pkg: String, cls: String): Boolean = try {
        activity.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(android.content.ComponentName(pkg, cls)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    // ----- 5.4.1: horní lišta Meridianu – stav a zapnutí z Nastavení (bod A1) -----
    /** {perm: má WRITE_SECURE_SETTINGS, want: není vypnutá, on: povolená v Androidu, run: běží, pc: policy_control, err: poslední chyba}. */
    @JavascriptInterface
    fun barState(): String = Bar.state(activity)

    /** Zapnout / vypnout horní lištu Meridianu (zapnutí zruší i vypnutí podržením Domů). */
    @JavascriptInterface
    fun setBar(on: Boolean): String {
        if (on) Bar.on(activity) else Bar.disable(activity)
        return Bar.state(activity)
    }

    // ----- 5.4.1: záznam pádu -----
    /** Cesta k souboru s pádem z minula (uloží se do Stažených), nebo "". */
    @JavascriptInterface
    fun lastCrash(): String = Crash.take(activity)

    /** Telefon rádia: keypad (vytáčení), contacts (kontakty), log (poslední hovory). */
    @JavascriptInterface
    fun phone(kind: String): Boolean {
        if (kind == "keypad" && Phone.isDialer(activity)) { push("dial", ""); return true } // 5.4.1: klávesnice Meridianu
        val i = when (kind) {
            "contacts" -> Intent(Intent.ACTION_VIEW, android.provider.ContactsContract.Contacts.CONTENT_URI)
            "log" -> Intent(Intent.ACTION_VIEW).setType(android.provider.CallLog.Calls.CONTENT_TYPE)
            else -> Intent(Intent.ACTION_DIAL)
        }
        return try { activity.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) {
            try { activity.startActivity(Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e2: Exception) { false }
        }
    }

    /** Otevře odkaz v aplikaci [pkg] (YouTube Music playlist, Mapy.com hledání / trasa); bez aplikace v čemkoli, co ho umí. */
    @JavascriptInterface
    fun openUrl(url: String, pkg: String): Boolean {
        val uri = android.net.Uri.parse(url)
        if (uri.scheme != "https") return false
        val i = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { activity.startActivity(Intent(i).setPackage(pkg.ifBlank { null })); true } catch (e: Exception) {
            try { activity.startActivity(i); true } catch (e2: Exception) { false }
        }
    }

    /**
     * 5.3.0: seznam aplikací rádia pro okno Aplikace (tlačítko vlevo na horní liště).
     * [{n: název, p: balíček, i: ikona PNG v base64 (72 px)}], seřazené podle názvu.
     */
    @JavascriptInterface
    fun apps(): String {
        val pm = activity.packageManager
        val out = org.json.JSONArray()
        try {
            val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val seen = HashSet<String>()
            pm.queryIntentActivities(main, 0)
                .filter { it.activityInfo.packageName != activity.packageName && seen.add(it.activityInfo.packageName) }
                .map { it to (it.loadLabel(pm)?.toString() ?: it.activityInfo.packageName) }
                .sortedBy { it.second.lowercase() }
                .forEach { (ri, name) ->
                    val o = JSONObject().put("n", name).put("p", ri.activityInfo.packageName)
                    try {
                        val d = ri.loadIcon(pm)
                        val bmp = android.graphics.Bitmap.createBitmap(72, 72, android.graphics.Bitmap.Config.ARGB_8888)
                        val cv = android.graphics.Canvas(bmp); d.setBounds(0, 0, 72, 72); d.draw(cv)
                        val bo = java.io.ByteArrayOutputStream(); bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bo)
                        o.put("i", android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP))
                    } catch (e: Exception) { }
                    out.put(o)
                }
        } catch (e: Exception) { }
        return out.toString()
    }

    /** 5.3.0: spustí aplikaci z okna Aplikace. */
    @JavascriptInterface
    fun launch(pkg: String): Boolean = try {
        val i = activity.packageManager.getLaunchIntentForPackage(pkg) ?: throw IllegalStateException()
        activity.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    /** 5.3.0: Aplikace z horní lišty při studeném startu Meridianu (stránka si ho vyzvedne po načtení). */
    @JavascriptInterface
    fun takeGo(): String { val s = MainActivity.pendingGo ?: ""; MainActivity.pendingGo = null; return s }

    /** 4.8.0: text sdílený do Meridianu při jeho spuštění (jednou, pak prázdný). */
    @JavascriptInterface
    fun takeShare(): String { val s = MainActivity.pendingShare ?: ""; MainActivity.pendingShare = null; return s }

    /** Volby z Nastavení, které potřebuje Android (start s rádiem, lišty, aktualizace). */
    @JavascriptInterface
    fun setPrefs(json: String) {
        try {
            val o = JSONObject(json)
            activity.getSharedPreferences("meridian_set", Context.MODE_PRIVATE).edit()
                .putBoolean("start", o.optBoolean("start", true)).putBoolean("bars0", o.optBoolean("bars0", true))
                .putBoolean("upd", o.optBoolean("upd", true)).putString("bg", o.optString("bg", "kov")).apply()
            (activity as? MainActivity)?.let { a -> a.runOnUiThread { a.applyBars() } }
            BarService.refresh() // 5.3.0: horní lišta převezme pozadí obrazovek
        } catch (e: Exception) { }
    }

    /** Ruční kontrola aktualizace (Nastavení → Chování aplikace). */
    @JavascriptInterface
    fun checkUpdate() = Updater.check(activity, manual = true)

    // ----- OBD adaptér -----
    @JavascriptInterface
    fun obdDevices(): String = obd.devices()

    /** Připojit adaptér: [name] = název z Nastavení, [ms] = obnovení dat, [auto] = zkoušet znovu, dokud se auto nenastartuje. */
    @JavascriptInterface
    fun obdConnect(name: String, ms: Int, auto: Boolean) = obd.connect(name, ms, auto)

    @JavascriptInterface
    fun obdDisconnect() = obd.disconnect()

    @JavascriptInterface
    fun obdReadDtc() = obd.readDtc()

    @JavascriptInterface
    fun obdClearDtc() = obd.clearDtc()

    // ----- CAN box -----
    /** Najde stav tachometru v datech CAN boxu podle čísla opsaného ze štítu. Vrací větu o výsledku. */
    @JavascriptInterface
    fun canLearnOdo(km: Int): String = can.learnOdo(km)

    @JavascriptInterface
    fun canForgetOdo() = can.forgetOdo()

    /** 4.7.0: záznam rámců CAN boxu a MCU (text) – Meridian ho uloží do Stažených přes [saveFile]. */
    @JavascriptInterface
    fun canLog(): String = can.logText()

    /** 5.4.1: značka do záznamu rámců (např. „Ruční brzda zatažena“) – podle ní se v záznamu najde správný bajt (bod C3). */
    @JavascriptInterface
    fun canMark(text: String) = can.mark(text)

    /** 4.7.0: protokol OBD z Nastavení: auto | can | kwp (platí od dalšího připojení). */
    @JavascriptInterface
    fun obdProto(p: String) { obd.proto = p }

    /**
     * 5.1.1: Meridian na pozadí (vpředu jiná aplikace nebo zhasnutá obrazovka). Průběžná data (CAN box, GPS, OBD)
     * se pak do stránky posílají nejvýš jednou za [BG_PUSH_MS] – šetří procesor rádia. Kniha jízd počítá v [Drive] dál naplno.
     */
    @Volatile var background = false
        set(v) { field = v; push("vis", if (v) "0" else "1") }
    private val lastPush = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Událost do Meridianu, např. push("gps", "50.2,15.8,42,180"). */
    fun push(type: String, data: String) {
        // odpojení OBD ("on":false) projde vždy, ať Meridian neukazuje starý stav
        if (background && (type == "can" || type == "gps" || (type == "obd" && !data.contains("\"on\":false")))) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - (lastPush[type] ?: 0L) < BG_PUSH_MS) return
            lastPush[type] = now
        }
        val js = "window.meridianNative && window.meridianNative(${JSONObject.quote(type)}, ${JSONObject.quote(data)})"
        val w = web // 5.4.1: po pádu vykreslování se WebView vymění – posílat do té aktuální
        w.post { try { w.evaluateJavascript(js, null) } catch (e: Throwable) { } }
    }

    private companion object {
        const val BG_PUSH_MS = 3_000L
    }
}
