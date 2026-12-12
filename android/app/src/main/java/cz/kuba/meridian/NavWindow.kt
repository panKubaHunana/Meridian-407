package cz.kuba.meridian

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/**
 * 5.4.3: navigace v plovoucím okně nad plochou Navigace – převzato 1:1 z Dash 407 3.3 (nav/MapyWindow.kt).
 *
 * Android neumí vložit cizí aplikaci dovnitř jiné aplikace (ActivityView je jen pro systémové aplikace
 * podepsané klíčem výrobce) a do obrazu v obraze (PiP) se může přepnout jen aplikace sama. Jediná cesta
 * bez rootu je okno „freeform“: navigace se spustí jako samostatné okno s přesnou polohou a velikostí
 * (ActivityOptions.setLaunchBounds + režim okna 5 = WINDOWING_MODE_FREEFORM).
 *
 * Okna freeform musí být v rádiu zapnutá (jednou, pak restart rádia):
 *   adb shell settings put global enable_freeform_support 1
 *   adb shell settings put global force_resizable_activities 1
 * Když má Meridian oprávnění WRITE_SECURE_SETTINGS (stejné jako pro skrytí lišt), zapne je sám.
 */
object NavWindow {
    private const val FREEFORM = "enable_freeform_support"
    private const val RESIZABLE = "force_resizable_activities"
    /** WindowConfiguration.WINDOWING_MODE_FREEFORM (skrytá konstanta Androidu). */
    private const val WINDOWING_MODE_FREEFORM = 5
    const val MAPY = "cz.seznam.mapy"

    /** Navigační aplikace, které jde dát do okna (balíček → název). Mapy.com první = výchozí. */
    val APPS = listOf(
        MAPY to "Mapy.com",
        "com.google.android.apps.maps" to "Google Mapy",
        "com.waze" to "Waze",
        "com.sygic.aura" to "Sygic",
        "app.organicmaps" to "Organic Maps",
        "net.osmand.plus" to "OsmAnd+",
        "net.osmand" to "OsmAnd",
        "com.here.app.maps" to "HERE WeGo"
    )

    fun label(pkg: String): String = APPS.firstOrNull { it.first == pkg }?.second ?: pkg

    private fun global(c: Context, key: String): Int =
        try { Settings.Global.getInt(c.contentResolver, key, 0) } catch (e: Exception) { 0 }

    fun hasPermission(c: Context): Boolean =
        c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    /** Rádio umí okna freeform (vlastnost systému, nebo zapnuté nastavení – to platí až po restartu). */
    fun supported(c: Context): Boolean =
        c.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT) ||
            (global(c, FREEFORM) != 0 && global(c, RESIZABLE) != 0 && !restartPending(c))

    /** Čas startu rádia (ms). */
    private fun bootAt(): Long = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()

    /** 6.0 (kontrola kódu): okna zapnutá z Meridianu platí až po restartu rádia – do té doby nehlásit „podporováno“. */
    fun restartPending(c: Context): Boolean {
        val at = c.getSharedPreferences("meridian_set", Context.MODE_PRIVATE).getLong("nav_enable_boot", 0L)
        return at != 0L && kotlin.math.abs(at - bootAt()) < 60_000L
    }

    fun installed(c: Context, pkg: String): Boolean = c.packageManager.getLaunchIntentForPackage(pkg) != null

    /** Zapne okna freeform v nastavení systému. Vrací "restart" | "perm" | "err:…". */
    fun enable(c: Context): String {
        if (!hasPermission(c)) return "perm"
        return try {
            Settings.Global.putInt(c.contentResolver, FREEFORM, 1)
            Settings.Global.putInt(c.contentResolver, RESIZABLE, 1)
            c.getSharedPreferences("meridian_set", Context.MODE_PRIVATE).edit().putLong("nav_enable_boot", bootAt()).apply()
            "restart"
        } catch (e: Exception) {
            "err:" + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** Stav pro Nastavení › Chování aplikace › Navigace (stejný text jako diagnostika v Dashi). */
    fun info(c: Context, pkg: String): String {
        val feature = c.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
        return JSONObject()
            .put("android", Build.VERSION.RELEASE).put("api", Build.VERSION.SDK_INT)
            .put("win", if (feature) "ano (systém)" else if (global(c, FREEFORM) != 0) "zapnuto v nastavení" else "vypnuto")
            .put("ok", supported(c))
            .put("perm", hasPermission(c))
            .put("app", label(pkg)).put("installed", installed(c, pkg))
            .toString()
    }

    /** Nainstalované navigační aplikace pro výběr v Nastavení: [{p, n}]. */
    fun apps(c: Context): String {
        val a = JSONArray()
        for ((p, n) in APPS) if (installed(c, p)) a.put(JSONObject().put("p", p).put("n", n))
        return a.toString()
    }

    /** Android 10 a starší: povolí volání skrytých metod (setLaunchWindowingMode) – stejně jako Dash. */
    private fun allowHidden() {
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.Q) return
        try {
            val forName = Class::class.java.getDeclaredMethod("forName", String::class.java)
            val getMethod = Class::class.java.getDeclaredMethod(
                "getDeclaredMethod", String::class.java, arrayOf<Class<*>>()::class.java
            )
            val vmRuntime = forName.invoke(null, "dalvik.system.VMRuntime") as Class<*>
            val getRuntime = getMethod.invoke(vmRuntime, "getRuntime", null) as java.lang.reflect.Method
            val setExemptions = getMethod.invoke(
                vmRuntime, "setHiddenApiExemptions", arrayOf<Class<*>>(Array<String>::class.java)
            ) as java.lang.reflect.Method
            setExemptions.invoke(getRuntime.invoke(null), arrayOf("L"))
        } catch (e: Throwable) {
            // Bez výjimky to zkusíme jen s polohou okna.
        }
    }

    private fun options(bounds: Rect): ActivityOptions {
        val o = ActivityOptions.makeBasic()
        o.setLaunchBounds(bounds)
        allowHidden()
        try {
            ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                .invoke(o, WINDOWING_MODE_FREEFORM)
        } catch (e: Throwable) {
            // Systém metodu nepustil; s polohou okna freeform většinou stačí.
        }
        return o
    }

    /**
     * Otevře navigaci [pkg] v okně s polohou [bounds] (pixely obrazovky).
     * Vrací "ok" | "noapp" | "full" (okna nejsou zapnutá – otevřeno na celou obrazovku) | "err:…".
     */
    fun open(a: Activity, pkg: String, bounds: Rect): String {
        val intent = a.packageManager.getLaunchIntentForPackage(pkg) ?: return "noapp"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!supported(a)) {
            try { a.startActivity(intent) } catch (e: Exception) { }
            return "full"
        }
        return try {
            a.startActivity(intent, options(bounds).toBundle())
            "ok"
        } catch (e: Exception) {
            try { a.startActivity(intent) } catch (e2: Exception) { }
            "err:" + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** Navigace na celou obrazovku (tlačítko „Otevřít na celou obrazovku“). */
    fun openFull(a: Activity, pkg: String): Boolean {
        val intent = a.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return try { a.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false }
    }

    /** Schová okno navigace: Meridian se vrátí dopředu přes celou obrazovku (navigace běží dál). */
    fun hide(a: Activity) {
        try {
            a.startActivity(
                Intent(a, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        } catch (e: Exception) {
            // Meridian už je vpředu.
        }
    }
}
