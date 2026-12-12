package cz.kuba.meridian

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * 5.4.1: hovory z rychlé volby (oprava bodu E2 z kontroly v autě 12. 12. 2026).
 *
 * Rádio má vlastní SIM s hlasovým tarifem (Jakub 12. 12.) a volá se přes ni. Obrazovka hovoru Androidu ale
 * v rádiu chybí: při volání zůstala černá obrazovka a hovor nešel ukončit. Teď:
 *  1) výchozí je dál SIM rádia; Meridian může být aplikací pro hovory ([CallService]) a ukázat vlastní lištu
 *     hovoru (číslo, délka, červené sluchátko, u příchozího přijmout);
 *  2) bez toho Meridian aspoň hlídá stav hovoru, dá se dopředu přes černou obrazovku a hovor ukončí;
 *  3) volitelně jde volat přes Bluetooth telefon rádia (spárovaný mobil).
 */
object Phone {
    private const val PREF = "meridian_set"
    /** Systémové aplikace hovorů Androidu – volají přes SIM rádia a v rádiu nemají obrazovku hovoru. */
    private val SYSTEM = setOf(
        "com.android.server.telecom", "com.android.phone", "com.android.dialer", "com.google.android.dialer",
        "com.android.incallui", "com.android.contacts", "com.google.android.contacts", "com.android.settings"
    )
    private val KEYS = listOf("bluetooth", "telefon", "phone", "hands", "handsfree", "dial", "hovor", "bt ", "btphone", "bt_phone", "bt.phone")
    private val SKIP = listOf("settings", "nastavení", "music", "hudba", "contacts sync")

    @Volatile var state = "idle"; private set
    @Volatile private var since = 0L
    @Volatile private var number = ""
    /** Hovor řídí Meridian jako aplikace pro hovory (umí přijmout i odmítnout). */
    @Volatile private var svc = false
    /** Kdy Meridian naposledy spustil hovor přes Android (pro návrat z černé obrazovky). */
    @Volatile private var ourCallAt = 0L
    private var started = false
    var sink: ((String) -> Unit)? = null

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun json(): String = JSONObject().put("st", state).put("t", if (since == 0L) 0 else since).put("n", number).put("svc", svc).toString()

    /** Stav z [CallService] (Meridian = aplikace pro hovory). */
    fun fromService(st: String, t: Long, num: String) {
        state = st; since = t; number = if (st == "idle") "" else num; svc = st != "idle"
        sink?.invoke(json())
    }

    /** Je Meridian aplikací pro hovory (role Telefon v Androidu)? */
    fun isDialer(c: Context): Boolean = try {
        val rm = c.getSystemService(android.app.role.RoleManager::class.java)
        rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_DIALER) && rm.isRoleHeld(android.app.role.RoleManager.ROLE_DIALER)
    } catch (e: Throwable) { false }

    /** Žádost o roli Telefon (Android ukáže dotaz „Nastavit Meridian jako výchozí aplikaci pro telefon?“). */
    fun dialerIntent(c: Context): Intent? = try {
        val rm = c.getSystemService(android.app.role.RoleManager::class.java)
        if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_DIALER)) rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_DIALER) else null
    } catch (e: Throwable) { null }

    fun answer(): Boolean = CallService.answer()

    /** Sleduje stav hovoru Androidu (bez oprávnění – číslo volajícího Meridian nečte). */
    fun init(c: Context) {
        if (started) return
        started = true
        val app = c.applicationContext
        Handler(Looper.getMainLooper()).post {
            try {
                val tm = app.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return@post
                @Suppress("DEPRECATION")
                tm.listen(object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(st: Int, number: String?) {
                        val s = when (st) { TelephonyManager.CALL_STATE_RINGING -> "ring"; TelephonyManager.CALL_STATE_OFFHOOK -> "off"; else -> "idle" }
                        if (CallService.current != null) return // hovor řídí obrazovka hovoru Meridianu
                        if (s == state) return
                        state = s
                        since = if (s == "idle") 0L else System.currentTimeMillis()
                        sink?.invoke(json())
                        if (s == "off" && SystemClock.elapsedRealtime() - ourCallAt < 20_000) front(app, 1500) // obrazovka hovoru Androidu v rádiu je černá
                        if (s == "idle" && SystemClock.elapsedRealtime() - ourCallAt < 3_600_000) { ourCallAt = 0; front(app, 600) }
                    }
                }, PhoneStateListener.LISTEN_CALL_STATE)
            } catch (e: Throwable) { /* rádio bez telefonní služby – lišta hovoru se neukáže */ }
        }
    }

    /** Meridian zpátky dopředu (přes černou obrazovku hovoru). */
    private fun front(c: Context, delay: Long) {
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                c.startActivity(Intent(c, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            } catch (e: Throwable) { }
        }, delay)
    }

    // ----- Která aplikace volá -----
    private fun tel(action: String) = Intent(action, Uri.parse("tel:123"))

    private fun launchers(c: Context): List<ResolveInfo> {
        val pm = c.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != c.packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
    }

    /** Aplikace (mimo systémové Androidu), které umí číslo tel: – v rádiu typicky Bluetooth telefon. */
    private fun telApps(c: Context): List<String> {
        val pm = c.packageManager
        val out = LinkedHashSet<String>()
        for (a in listOf(Intent.ACTION_CALL, Intent.ACTION_DIAL, Intent.ACTION_VIEW))
            try { pm.queryIntentActivities(tel(a), 0).forEach { out.add(it.activityInfo.packageName) } } catch (e: Exception) { }
        return out.filter { it != c.packageName && it !in SYSTEM }
    }

    /** Odhad aplikace telefonu rádia: kdo umí tel:, jinak název (Bluetooth, Telefon, Phone…). */
    fun guess(c: Context, all: List<ResolveInfo> = launchers(c)): ResolveInfo? {
        val pm = c.packageManager
        val tel = telApps(c)
        all.firstOrNull { it.activityInfo.packageName in tel }?.let { return it }
        val named = all.map { it to (it.loadLabel(pm).toString() + " " + it.activityInfo.packageName) }
            .filter { (r, l) -> r.activityInfo.packageName !in SYSTEM && SKIP.none { k -> l.contains(k, true) } }
        return named.firstOrNull { (_, l) -> KEYS.any { k -> l.contains(k, true) } }?.first
    }

    private fun picked(c: Context, all: List<ResolveInfo>): ResolveInfo? {
        val p = prefs(c).getString("phone_pkg", null) ?: return null
        val cls = prefs(c).getString("phone_cls", null)
        return all.firstOrNull { it.activityInfo.packageName == p && it.activityInfo.name == cls }
            ?: all.firstOrNull { it.activityInfo.packageName == p }
    }

    fun current(c: Context): ResolveInfo? = try { val all = launchers(c); picked(c, all) ?: guess(c, all) } catch (e: Exception) { null }

    fun name(c: Context): String = try {
        val all = launchers(c); val p = picked(c, all)
        val r = p ?: guess(c, all)
        if (r == null) "" else r.loadLabel(c.packageManager).toString() + " (" + r.activityInfo.packageName + ")" + if (p != null) " · vybráno ručně" else " · odhad"
    } catch (e: Exception) { "" }

    /** Seznam pro ruční výběr (stejný tvar jako climateApps): {n, p, c, g, s}. */
    fun apps(c: Context): String {
        val out = JSONArray()
        try {
            val pm = c.packageManager
            val all = launchers(c); val g = guess(c, all); val cur = picked(c, all) ?: g
            val tel = telApps(c)
            for (r in all.sortedByDescending { (if (it === cur) 4 else 0) + (if (it === g) 2 else 0) + (if (it.activityInfo.packageName in tel) 1 else 0) })
                out.put(JSONObject().put("n", r.loadLabel(pm).toString()).put("p", r.activityInfo.packageName).put("c", r.activityInfo.name)
                    .put("g", r === g || r.activityInfo.packageName in tel).put("s", r === cur))
        } catch (e: Exception) { }
        return out.toString()
    }

    fun setApp(c: Context, pkg: String, cls: String): Boolean = try {
        val e = prefs(c).edit()
        if (pkg.isBlank()) e.remove("phone_pkg").remove("phone_cls") else e.putString("phone_pkg", pkg).putString("phone_cls", cls)
        e.apply(); true
    } catch (e: Exception) { false }

    /**
     * Zavolá [number]. Vrací "bt" (hovor předán Bluetooth telefonu rádia), "app" (aplikace telefonu je otevřená,
     * číslo je třeba vytočit v ní), "sim" (volá Android přes SIM rádia), "none" (aplikace telefonu nenalezena) nebo "err:…".
     */
    fun call(c: Context, number: String, via: String): String {
        val uri = Uri.parse("tel:" + Uri.encode(number))
        val canCall = c.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        if (via == "sim") {
            ourCallAt = if (isDialer(c)) 0L else SystemClock.elapsedRealtime() // s vlastní obrazovkou hovoru se Meridian dopředu dá sám
            return try { c.startActivity(Intent(if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "sim" }
            catch (e: Exception) { "err:" + (e.message ?: e.javaClass.simpleName) }
        }
        val pm = c.packageManager
        val r = current(c) ?: return "none"
        val pkg = r.activityInfo.packageName
        // 1) aplikace telefonu rádia sama umí číslo tel: (CALL > DIAL > VIEW)
        for (a in listOf(Intent.ACTION_CALL, Intent.ACTION_DIAL, Intent.ACTION_VIEW)) {
            if (a == Intent.ACTION_CALL && !canCall) continue
            val i = Intent(a, uri).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (i.resolveActivity(pm) != null) { try { c.startActivity(i); return "bt" } catch (e: Exception) { } }
        }
        // 2) neumí – aspoň ji otevřít, číslo vytočí Jakub (Meridian ho ukáže)
        return try {
            c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(pkg, r.activityInfo.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "app"
        } catch (e: Exception) { "err:" + (e.message ?: e.javaClass.simpleName) }
    }

    /**
     * Ukončí hovor, o kterém ví Android. TelecomManager.endCall (oprávnění ANSWER_PHONE_CALLS), jinak tlačítko
     * sluchátka (HEADSETHOOK), které Android během hovoru bere jako zavěsit. Vrací "ok" | "key" | "perm" | "none".
     */
    fun end(c: Context): String {
        if (CallService.end()) return "ok"
        if (state == "idle") return "none"
        if (c.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            try {
                val tm = c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                @Suppress("DEPRECATION")
                if (tm.endCall()) return "ok"
            } catch (e: Throwable) { }
        }
        return try {
            val audio = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val t = SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HEADSETHOOK, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_HEADSETHOOK, 0))
            if (c.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) "key" else "perm"
        } catch (e: Throwable) { "perm" }
    }
}
