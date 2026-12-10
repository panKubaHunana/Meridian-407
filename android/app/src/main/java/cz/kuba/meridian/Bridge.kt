package cz.kuba.meridian

import android.app.Activity
import android.content.Context
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.provider.Settings
import android.media.AudioManager
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * Most mezi Meridianem (JavaScript, objekt window.MeridianAndroid) a rádiem.
 * Metody s @JavascriptInterface volá Meridian; [push] posílá události opačným směrem
 * do funkce window.meridianNative(typ, data).
 */
class Bridge(private val activity: Activity, private val web: WebView) {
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
    fun setVolume(v: Int) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, v.coerceIn(0, max), 0)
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

    /**
     * 4.6.0: odkaz do aplikace Mapy.com – navigace na adresu Domů / Práce, hledání čerpacích stanic a parkovišť.
     * Otevře jen https odkazy na mapy.com / mapy.cz (aplikace Mapy.com je převezme, jinak prohlížeč).
     */
    @JavascriptInterface
    fun openUrl(url: String): Boolean {
        val u = android.net.Uri.parse(url)
        if (u.scheme != "https" || u.host !in setOf("mapy.com", "www.mapy.com", "mapy.cz", "www.mapy.cz")) return false
        return try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 4.6.0: ovládání přehrávače, který právě hraje (YouTube Music, Spotify…) – stejně jako tlačítka na volantu.
     * k = play (přehrát / pozastavit), next, prev.
     */
    @JavascriptInterface
    fun mediaKey(k: String): Boolean {
        val code = when (k) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return false
        }
        return try {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            true
        } catch (e: Exception) {
            false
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
    fun saveFile(name: String, mime: String, b64: String): String {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "Meridian.xlsx" }
        return try {
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, safe)
                put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
                put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/Meridian")
            }
            val r = activity.contentResolver
            val uri = r.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return "err:Do Stažených souborů nejde zapisovat"
            (r.openOutputStream(uri) ?: return "err:Soubor nejde otevřít").use { it.write(bytes) }
            activity.runOnUiThread {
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

    /** Ruční kontrola aktualizace (Nastavení → Chování aplikace). */
    @JavascriptInterface
    fun checkUpdate() = Updater.check(activity, manual = true)

    // ----- OBD adaptér -----
    @JavascriptInterface
    fun obdDevices(): String = obd.devices()

    /** Připojit adaptér: [name] = název z Nastavení, [ms] = obnovení dat, [auto] = zkoušet znovu, dokud se auto nenastartuje. */
    @JavascriptInterface
    fun obdConnect(name: String, ms: Int, auto: Boolean) = obd.connect(name, ms, auto)

    /** 4.6.0: protokol OBD – auto (ATSP0), can (ATSP6 = ISO 15765-4 CAN 11 bit 500 kb/s), kwp (ATSP5 = ISO 14230-4 rychlý start). Platí od dalšího připojení. */
    @JavascriptInterface
    fun obdProto(p: String) = obd.setProto(p)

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

    /** Událost do Meridianu, např. push("gps", "50.2,15.8,42,180"). */
    fun push(type: String, data: String) {
        val js = "window.meridianNative && window.meridianNative(${JSONObject.quote(type)}, ${JSONObject.quote(data)})"
        web.post { web.evaluateJavascript(js, null) }
    }
}
