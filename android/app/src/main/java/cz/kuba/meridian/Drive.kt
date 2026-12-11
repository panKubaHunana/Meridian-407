package cz.kuba.meridian

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * 4.5.1: Kniha jízd i na pozadí – počítadla ujetých km a start/stop motoru běží v Androidu, ne ve webové části.
 *
 * Když je navrchu jiná aplikace (Mapy.com, YouTube Music), webová část Meridianu je skrytá a prohlížeč
 * jí brzdí časovače (až na 1× za minutu). Dřív proto km z rychlosti nepřibývaly. Tady se sčítá vždy:
 *  - km z rychlosti z OBD (každé měření × čas od minulého),
 *  - km z polohy GPS (stejné filtry jako Trip.kt v Dashi: přesnost do 40 m, rychlost aspoň 3 km/h,
 *    skok nejvýš 400 m, mezi body nejvýš 10 s).
 *
 * Start a stop motoru (stejně jako Engine.kt v Dashi):
 *  1. OBD adaptér připojený: motor běží, když řídicí jednotka hlásí otáčky aspoň 350 (stop = 3 s pod hranicí
 *     nebo 6 s bez odpovědi).
 *  2. Bez OBD: zapalování podle rádia – rádio běží jen se zapnutým klíčem. Rozsvícení obrazovky = start,
 *     zhasnutí obrazovky nebo vypnutí rádia = stop.
 * Každá změna se zapíše jako událost s časem, polohou a stavem počítadel. Meridian si události přečte
 * přes Bridge.drive() a jízdu podle nich založí / uzavře – i když mezitím vůbec neběžel.
 *
 * Stav se každých 30 s uloží; po pádu nebo vypnutí rádia bez varování ho další spuštění vrátí jako „prev“,
 * aby Meridian rozjetou jízdu uzavřel k poslednímu známému okamžiku.
 */
object Drive {
    const val RPM_RUNNING = 350
    private const val STOP_CONFIRM_MS = 3_000L
    private const val ECU_SILENT_MS = 6_000L
    private const val DARK_SPLIT_MS = 60_000L
    private const val DARK_ANSWER_MS = 8_000L

    /** Začátek tohoto běhu aplikace – Meridian podle něj pozná, že se aplikace mezitím restartovala. */
    val born = System.currentTimeMillis()

    private var obdKm = 0.0
    private var obdPrev = -1
    private var obdAt = 0L
    private var obdSeen = 0L

    private var gpsKm = 0.0
    private var gLat = 0.0
    private var gLon = 0.0
    private var gAt = 0L
    private var gpsSeen = 0L
    /** 5.2.0: čas v pohybu (ms, rychlost aspoň 3 km/h) a nejvyšší rychlost od posledního startu motoru – pro export Knihy jízd. */
    private var movMs = 0L
    private var vmax = 0.0
    /** Poslední přesná poloha (pro start / cíl jízdy). */
    private var lat: Double? = null
    private var lon: Double? = null
    private var fixAt = 0L

    // --- zapalování a motor (Engine.kt z Dashe) ---
    private var accOn = true
    private var shutdown = false
    private var obdRunning: Boolean? = null
    private var obdSaidOff = false
    private var lowSince = 0L
    private var lastAnswerAt = 0L
    private var firstAskAt = 0L
    private var darkSince = 0L
    private var darkAnswers = 0
    private var running = false
    private var source = "zatím nevím"
    private var seq = 0
    private val events = ArrayList<JSONObject>()

    private var prefs: SharedPreferences? = null
    private var prev: String? = null
    private var savedAt = 0L
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SHUTDOWN -> acc(false, true)
                Intent.ACTION_SCREEN_OFF -> acc(false)
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> acc(true)
            }
        }
    }

    /** Zaregistruje sledování obrazovky (jednou za běh aplikace). Volá služba Jízda i okno Meridianu. */
    fun init(context: Context) {
        synchronized(this) {
            if (registered) return
            registered = true
            val app = context.applicationContext
            prefs = app.getSharedPreferences("meridian_drive", Context.MODE_PRIVATE)
            prev = prefs?.getString("state", null)
            try {
                val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null && !pm.isInteractive) { accOn = false; darkSince = System.currentTimeMillis() }
            } catch (e: Exception) { }
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_SHUTDOWN)
            }
            try { app.registerReceiver(receiver, f) } catch (e: Exception) { /* zůstane OBD a spuštění aplikace */ }
        }
        evaluate()
    }

    /** Rychlost a otáčky z OBD po každém dotazu (null = auto neodpovědělo). */
    fun obd(kmh: Int?, rpm: Int?) {
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (kmh != null) {
                val dt = now - obdAt
                if (obdAt > 0 && obdPrev >= 0 && dt in 1..10_000) {
                    obdKm += (obdPrev + kmh) / 2.0 * dt / 3_600_000.0
                    if ((obdPrev + kmh) / 2.0 >= 3) movMs += dt
                }
                if (kmh in 1..250) vmax = maxOf(vmax, kmh.toDouble())
                obdPrev = kmh; obdAt = now; obdSeen = now
            } else { obdAt = 0L; obdPrev = -1 }
            if (firstAskAt == 0L) firstAskAt = now
            if (rpm != null) {
                lastAnswerAt = now
                if (!accOn) darkAnswers++
                if (rpm >= RPM_RUNNING) { obdRunning = true; obdSaidOff = false; lowSince = 0L }
                else {
                    if (lowSince == 0L) lowSince = now
                    if (now - lowSince >= STOP_CONFIRM_MS || obdRunning == null) obdRunning = false
                }
            } else if (now - (if (lastAnswerAt == 0L) firstAskAt else lastAnswerAt) >= ECU_SILENT_MS) obdRunning = false
        }
        evaluate()
    }

    /** OBD adaptér se odpojil: dál rozhoduje rádio (ale motor, který OBD vidělo vypnutý, sám nenaskočí). */
    fun obdLost() {
        synchronized(this) {
            obdAt = 0L; obdPrev = -1
            if (obdRunning == false) obdSaidOff = true
            obdRunning = null; lowSince = 0L; lastAnswerAt = 0L; firstAskAt = 0L
        }
        evaluate()
    }

    /** Poloha z GPS rádia ([time] = čas polohy, [accuracy] v metrech). */
    fun gpsFix(la: Double, lo: Double, accuracy: Float?, speedKmh: Float?, time: Long) {
        synchronized(this) {
            gpsSeen = System.currentTimeMillis()
            // Nepřesná poloha (garáž, po tunelu) se nepoužije ani jako předchozí bod (Dash Trip.kt).
            if (accuracy != null && accuracy > 40f) return
            val dt = time - gAt
            if (gAt > 0 && dt in 1..10_000) {
                val d = distance(gLat, gLon, la, lo)
                val v = speedKmh ?: (d / dt * 3600.0).toFloat()
                if (v >= 3f && d <= 400) {
                    gpsKm += d / 1000.0
                    // bez OBD (nebo když OBD mlčí) čas v pohybu a max. rychlost z GPS
                    if (System.currentTimeMillis() - obdSeen > 5_000) { movMs += dt; if (v < 250f) vmax = maxOf(vmax, v.toDouble()) }
                }
            }
            gLat = la; gLon = lo; gAt = time
            lat = la; lon = lo; fixAt = System.currentTimeMillis()
        }
        saveMaybe()
    }

    /** Obrazovka rádia se rozsvítila / zhasla (zapalování), [down] = rádio se vypíná. */
    fun acc(on: Boolean, down: Boolean = false) {
        var splitAt = 0L
        synchronized(this) {
            val now = System.currentTimeMillis()
            if (!on) {
                if (accOn) { darkSince = now; darkAnswers = 0 }
                accOn = false
                if (down) shutdown = true
            } else if (!accOn) {
                // Jízda držená přes OBD při zhasnuté obrazovce: dělí se, když rádio mezitím spalo.
                val gap = if (darkSince > 0) now - darkSince else 0L
                if (running && gap > DARK_SPLIT_MS && darkAnswers * DARK_ANSWER_MS < gap) splitAt = darkSince
                accOn = true; shutdown = false; obdSaidOff = false; darkSince = 0L; darkAnswers = 0
            }
            if (splitAt > 0) change(false, "rádio spalo", splitAt)
        }
        evaluate()
        save()
    }

    private fun evaluate() {
        synchronized(this) {
            val obd = obdRunning
            val (run, src) = when {
                !accOn && (shutdown || obd != true) -> false to "rádio vypnuté"
                !accOn -> true to "otáčky z OBD (obrazovka zhasnutá)"
                obd != null -> obd to "otáčky z OBD"
                obdSaidOff -> false to "OBD hlásilo vypnutý motor"
                else -> true to "zapalování (rádio zapnuté)"
            }
            source = src
            if (run != running) change(run, src, System.currentTimeMillis())
        }
    }

    /** Zapíše událost start / stop se stavem počítadel a poslední polohou. */
    private fun change(run: Boolean, src: String, at: Long) {
        running = run
        val e = JSONObject().put("n", ++seq).put("on", run).put("at", at).put("src", src)
            .put("obd", obdKm).put("gps", gpsKm).put("mv", movMs).put("vx", vmax)
        if (run) vmax = 0.0 // nová jízda: max. rychlost od nuly
        if (lat != null && System.currentTimeMillis() - fixAt < 120_000) e.put("lat", lat).put("lon", lon)
        events.add(e)
        while (events.size > 40) events.removeAt(0)
    }

    private fun state(): JSONObject = JSONObject()
        .put("born", born).put("at", System.currentTimeMillis())
        .put("obd", obdKm).put("ot", obdSeen).put("gps", gpsKm).put("gt", gpsSeen).put("mv", movMs).put("vx", vmax)
        .put("acc", accOn).put("run", running).put("src", source).put("seq", seq)
        .also { o -> if (lat != null && System.currentTimeMillis() - fixAt < 120_000) o.put("lat", lat).put("lon", lon) }

    private fun saveMaybe() { if (System.currentTimeMillis() - savedAt > 30_000) save() }

    fun save() {
        val s = synchronized(this) { savedAt = System.currentTimeMillis(); state().toString() }
        try { prefs?.edit()?.putString("state", s)?.apply() } catch (e: Exception) { }
    }

    /** Pro Meridian: počítadla, stav motoru, události od [since] a stav minulého běhu aplikace. */
    fun json(since: Int): String {
        saveMaybe()
        synchronized(this) {
            val o = state()
            val ev = JSONArray(); for (e in events) if (e.optInt("n") > since) ev.put(e)
            o.put("ev", ev)
            prev?.let { try { o.put("prev", JSONObject(it)) } catch (e: Exception) { } }
            return o.toString()
        }
    }

    /** Vzdálenost dvou bodů v metrech (haversine). */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(a)))
    }
}
