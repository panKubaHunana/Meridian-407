package cz.kuba.meridian

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioManager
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

    /** Událost do Meridianu, např. push("gps", "50.2,15.8,42,180"). */
    fun push(type: String, data: String) {
        val js = "window.meridianNative && window.meridianNative(${JSONObject.quote(type)}, ${JSONObject.quote(data)})"
        web.post { web.evaluateJavascript(js, null) }
    }
}
