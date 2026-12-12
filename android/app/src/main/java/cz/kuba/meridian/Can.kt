package cz.kuba.meridian

import android.content.Context
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * CAN box Raise PSA-RZ přes službu MCU rádia (Hizpo / ROCO K706, firmware QF) – převzato z Dash 407.
 * Služba „mcu_service“ (android.qf.mcu.IMcuManager) posílá zaregistrované aplikaci zprávy [příkaz, data…]:
 * proud z CAN boxu (protokol RZC), napětí, světla a ruční brzdu. Root není potřeba.
 * Na jiném zařízení služba není – Meridian pak ukáže „CAN box nepřipojen“.
 *
 * Do Meridianu jde jednou za sekundu "can": {"lk":true,"doors":{…},"hb":false,"lights":true,"v":14.1,
 * "inst":6.2,"range":380,"trips":[{"avg":5.9,"kmh":54,"km":801}],"warn":[18],"odo":214380,"frames":7}
 * Význam rámců 0x33–0x3A je převzatý z Dashe a na Peugeotu 407 zatím neověřený.
 */
class Can(private val context: Context, private val out: (String, String) -> Unit) {
    private val ui = Handler(Looper.getMainLooper())
    private val worker: Handler by lazy { Handler(HandlerThread("can").also { it.start() }.looper) }
    private val prefs = context.getSharedPreferences("meridian_can", Context.MODE_PRIVATE)

    @Volatile private var remote: IBinder? = null
    private var waitMs = 2_000L
    private var started = false
    private val pending = ArrayList<Byte>(256)
    /** Poslední podoba každého typu rámce (pro hledání tachometru). */
    private val frames = ConcurrentHashMap<Int, ByteArray>()

    // Stav auta (null = zatím nepřišlo)
    @Volatile private var lastAt = 0L
    @Volatile private var doors: JSONObject? = null
    @Volatile private var handbrake: Boolean? = null
    @Volatile private var lights: Boolean? = null
    @Volatile private var volts: Double? = null
    @Volatile private var inst: Double? = null
    @Volatile private var range: Int? = null
    @Volatile private var trip1: JSONObject? = null
    @Volatile private var trip2: JSONObject? = null
    @Volatile private var warn: List<Int> = emptyList()
    @Volatile private var odo: Int? = null
    /** 4.7.0: stav klimatizace z rámce 0x21 (rozložení podle protokolu Raise; na 407 neověřené). */
    @Volatile private var clima: JSONObject? = null
    @Volatile private var climaAt = 0L
    /** 4.7.0: záznam rámců pro ověření v autě – každá změna obsahu rámce (čas, zdroj, hex), nejvýš 3000 řádků. */
    private val log = ArrayDeque<String>()
    private val lastHex = HashMap<String, String>()
    private val seen = HashMap<String, Int>()

    private val callback = object : Binder() {
        init { attachInterface(null, IFACE_LISTENER) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != CALLBACK_MESSAGE) return super.onTransact(code, data, reply, flags)
            var m: ByteArray? = null
            try { data.enforceInterface(IFACE_LISTENER); m = data.createByteArray() } catch (e: Exception) { /* nečitelné */ }
            reply?.writeNoException()
            if (m != null && m.isNotEmpty()) { val copy = m; worker.post { handle(copy) } }
            return true
        }
    }

    fun start() {
        if (started) return
        started = true
        worker.post { connect() }
        tick()
    }

    /** Jednou za sekundu stav do Meridianu; každých 5 s dotaz na palubní počítač a výstrahy. */
    private var n = 0
    private fun tick() {
        ui.postDelayed({
            out("can", snapshot().toString())
            if (n++ % 5 == 0) ask()
            tick()
        }, 1000)
    }

    private fun snapshot(): JSONObject {
        val o = JSONObject().put("lk", remote != null).put("age", if (lastAt == 0L) -1 else System.currentTimeMillis() - lastAt)
            .put("frames", frames.size)
        doors?.let { o.put("doors", it) }
        handbrake?.let { o.put("hb", it) }
        lights?.let { o.put("lights", it) }
        volts?.let { o.put("v", it) }
        inst?.let { o.put("inst", it) }
        range?.let { o.put("range", it) }
        val t = JSONArray(); trip1?.let { t.put(it) }; trip2?.let { t.put(it) }
        if (t.length() > 0) o.put("trips", t)
        o.put("warn", JSONArray(warn))
        odo?.let { o.put("odo", it) }
        clima?.let { if (System.currentTimeMillis() - climaAt < 15_000) o.put("ac", it) }
        if (prefs.contains("odo_type")) o.put("odoLearned", true)
        return o
    }

    private fun lookup(): IBinder? = try {
        Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, SERVICE) as? IBinder
    } catch (e: Throwable) { null }

    private fun connect() {
        val binder = lookup() ?: return retry()
        val data = Parcel.obtain(); val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(IFACE_MANAGER)
            data.writeStrongBinder(callback)
            data.writeString(context.packageName)
            binder.transact(CALL_REGISTER, data, reply, 0)
            reply.readException()
            binder.linkToDeath({ remote = null; retry() }, 0)
            remote = binder
            waitMs = 2_000L
        } catch (e: Throwable) {
            retry()
        } finally { data.recycle(); reply.recycle() }
    }

    private fun retry() {
        worker.postDelayed({ connect() }, waitMs)
        waitMs = (waitMs * 2).coerceAtMost(60_000L)
    }

    private fun handle(m: ByteArray) {
        lastAt = System.currentTimeMillis()
        val cmd = m[0].toInt() and 0xFF
        if (cmd != MSG_CAN) record(String.format("MCU %02X", cmd), m, 1)
        when (cmd) {
            MSG_CAN -> accept(m, 1)
            MSG_HEADLIGHTS -> if (m.size > 1) lights = m[1].toInt() == 0
            MSG_HANDBRAKE -> if (m.size > 1) handbrake = m[1].toInt() == 1
            MSG_VOLTAGE -> if (m.size > 1) volts = (m[1].toInt() and 0xFF) / 10.0
        }
    }

    // ----- Protokol RZC: FD LEN TYP data… SUMA (LEN počítá sebe, typ, data a sumu) -----
    private fun accept(chunk: ByteArray, from: Int) {
        for (i in from until chunk.size) pending.add(chunk[i])
        if (pending.size > 1024) pending.clear()
        var pos = 0
        while (true) {
            while (pos < pending.size && pending[pos] != HEAD) pos++
            if (pending.size - pos < 4) break
            val len = pending[pos + 1].toInt() and 0xFF
            if (len < 3 || len > 64) { pos++; continue }
            val total = len + 1
            if (pending.size - pos < total) break
            var sum = 0
            for (i in 1 until total - 1) sum += pending[pos + i].toInt() and 0xFF
            if ((sum and 0xFF) == (pending[pos + total - 1].toInt() and 0xFF)) {
                decode(pending[pos + 2].toInt() and 0xFF, ByteArray(total - 4) { pending[pos + 3 + it] })
                pos += total
            } else pos++
        }
        if (pos > 0) pending.subList(0, pos).clear()
    }

    private fun word(d: ByteArray, i: Int) = ((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF)

    /** 4.7.0: zapíše rámec do záznamu, jen když se změnil jeho obsah. */
    @Synchronized
    private fun record(key: String, d: ByteArray, from: Int) {
        val sb = StringBuilder()
        for (i in from until d.size) { if (sb.isNotEmpty()) sb.append(' '); sb.append(String.format("%02X", d[i].toInt() and 0xFF)) }
        val hex = sb.toString()
        seen[key] = (seen[key] ?: 0) + 1
        if (lastHex[key] == hex) return
        lastHex[key] = hex
        val t = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
        log.addLast("$t  $key  $hex")
        while (log.size > 3000) log.removeFirst()
    }

    /** 5.4.1: značka od Jakuba do záznamu (co právě udělal v autě) – podle ní se najde bajt pro světla a ruční brzdu. */
    @Synchronized
    fun mark(text: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
        log.addLast("$t  ===== ZNAČKA: " + text.take(80) + " =====")
        while (log.size > 3000) log.removeFirst()
    }

    /** Text záznamu pro uložení do Stažených (Nastavení → Diagnostika vozidla). */
    @Synchronized
    fun logText(): String {
        val sb = StringBuilder("Meridian – záznam rámců CAN boxu a MCU rádia\n")
        sb.append("Řádek = změna obsahu rámce: čas, zdroj (RZC typ / MCU příkaz), data v hex.\n\nPOSLEDNÍ STAV\n")
        for (k in lastHex.keys.sorted()) sb.append("$k  ×${seen[k]}  ${lastHex[k]}\n")
        sb.append("\nZMĚNY\n")
        for (l in log) sb.append(l).append('\n')
        return sb.toString()
    }

    private fun decode(type: Int, d: ByteArray) {
        frames[type] = d.copyOf()
        record(String.format("RZC %02X", type), d, 0)
        readOdo(type, d)
        when (type) {
            TRIP_NOW -> if (d.size >= 4) {
                val i = word(d, 0); val r = word(d, 2)
                inst = if (i <= 300) i / 10.0 else null
                range = if (r in 1..2000) r else null
            }
            TRIP_1, TRIP_2 -> if (d.size >= 6) {
                val a = word(d, 0); val s = word(d, 2); val k = word(d, 4)
                val p = JSONObject()
                if (a <= 300) p.put("avg", a / 10.0)
                if (s <= 250) p.put("kmh", s)
                if (k <= 9999) p.put("km", k)
                if (type == TRIP_1) trip1 = p else trip2 = p
            }
            DOORS -> if (d.isNotEmpty()) {
                val b = d[0].toInt() and 0xFF
                doors = JSONObject().put("fl", b and 0x80 != 0).put("fr", b and 0x40 != 0).put("rl", b and 0x20 != 0)
                    .put("rr", b and 0x10 != 0).put("tail", b and 0x08 != 0).put("bonnet", b and 0x04 != 0)
            }
            CLIMA -> if (d.size >= 4) {
                // Kandidát podle protokolu Raise (rámec 0x21 „informace o klimatizaci“). Na 407 NEOVĚŘENO –
                // Meridian ho jen zobrazuje se štítkem „neověřeno“; význam potvrdí záznam rámců z auta.
                val a = d[0].toInt() and 0xFF; val b = d[1].toInt() and 0xFF
                fun temp(v: Int): Any = when (v) { 0x00 -> "LO"; 0x1F, 0xFF -> "HI"; else -> if (v in 0x20..0x40) v / 2.0 else if (v in 1..0x1E) 17.5 + v / 2.0 else JSONObject.NULL }
                clima = JSONObject().put("on", a and 0x80 != 0).put("ac", a and 0x40 != 0).put("rec", a and 0x20 != 0)
                    .put("auto", a and 0x18 != 0).put("dual", a and 0x04 != 0).put("max", a and 0x02 != 0).put("rear", a and 0x01 != 0)
                    .put("wind", b and 0x80 != 0).put("face", b and 0x40 != 0).put("feet", b and 0x20 != 0).put("fan", b and 0x0F)
                    .put("tl", temp(d[2].toInt() and 0xFF)).put("tr", temp(d[3].toInt() and 0xFF))
                    .put("raw", lastHex["RZC 21"] ?: "")
                climaAt = System.currentTimeMillis()
            }
            WARNINGS -> if (d.isNotEmpty()) {
                val c = minOf(d[0].toInt() and 0xFF, d.size - 1)
                val list = ArrayList<Int>()
                for (i in 1..c) { val v = d[i].toInt() and 0xFF; if (v != 0 && v != 0xF0 && v != 0xFF && v !in list) list.add(v) }
                warn = list
            }
        }
    }

    /** Požádá CAN box o palubní počítač a výstrahy (dotaz 0x8F, jen čtení). */
    private fun ask() = worker.post {
        val types = mutableListOf(TRIP_NOW, TRIP_1, TRIP_2, WARNINGS)
        prefs.getInt("odo_type", -1).let { if (it in 0x30..0x3F && it !in types) types.add(it) }
        for (t in types) { if (!send(question(t))) return@post; Thread.sleep(40) }
    }

    private fun question(type: Int): ByteArray {
        val f = byteArrayOf(HEAD, 0x04, ASK.toByte(), type.toByte(), 0)
        var s = 0; for (i in 1 until f.size - 1) s += f[i].toInt() and 0xFF
        f[f.size - 1] = s.toByte()
        return f
    }

    private fun send(payload: ByteArray): Boolean {
        val binder = remote ?: return false
        val data = Parcel.obtain(); val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(IFACE_MANAGER)
            data.writeByte(SEND_TO_CAN.toByte())
            data.writeByteArray(payload)
            data.writeInt(payload.size)
            binder.transact(CALL_SEND, data, reply, 0)
            reply.readException()
            true
        } catch (e: Throwable) { false } finally { data.recycle(); reply.recycle() }
    }

    // ----- Tachometr: jednou se „naučí“ podle stavu opsaného ze štítu -----
    private fun field(type: Int, off: Int, w: Int, little: Boolean, tenths: Boolean, d: ByteArray): Int? {
        if (off + w > d.size) return null
        var v = 0L
        for (i in 0 until w) v = (v shl 8) or (d[off + if (little) w - 1 - i else i].toLong() and 0xFF)
        return (if (tenths) v / 10 else v).toInt()
    }

    private fun readOdo(type: Int, d: ByteArray) {
        if (prefs.getInt("odo_type", -1) != type) return
        val v = field(type, prefs.getInt("odo_off", 0), prefs.getInt("odo_w", 3), prefs.getBoolean("odo_le", false), prefs.getBoolean("odo_t", false), d) ?: return
        val old = odo
        if (v !in 1..2_000_000 || (old != null && (v < old - 1 || v > old + 500))) return // nejde pozpátku ani skokem
        odo = v
    }

    /** Najde v posledních rámcích číslo blízké [km] (±5 km) a zapamatuje si, kde leží. */
    fun learnOdo(km: Int): String {
        if (frames.isEmpty()) return "Z CAN boxu zatím nepřišla žádná data. Zapni zapalování a zkus to za pár sekund znovu."
        for ((type, d) in frames.entries.sortedBy { it.key }) for (w in intArrayOf(3, 4)) for (off in 0..(d.size - w))
            for (le in booleanArrayOf(false, true)) for (t in booleanArrayOf(false, true)) {
                val v = field(type, off, w, le, t, d) ?: continue
                if (abs(v - km) <= 5) {
                    prefs.edit().putInt("odo_type", type).putInt("odo_off", off).putInt("odo_w", w).putBoolean("odo_le", le).putBoolean("odo_t", t).apply()
                    odo = null; readOdo(type, d)
                    return String.format("Tachometr nalezen (rámec %02X). Meridian ho teď čte přímo z CAN boxu – po jízdě zkontroluj, že přibývá.", type)
                }
            }
        return "V datech z CAN boxu (${frames.size} druhů rámců) jsem $km km nenašel – CAN box tachometr asi neposílá. Kilometry se dál přičítají podle ujeté vzdálenosti."
    }

    fun forgetOdo() { prefs.edit().remove("odo_type").apply(); odo = null }

    companion object {
        private const val SERVICE = "mcu_service"
        private const val IFACE_MANAGER = "android.qf.mcu.IMcuManager"
        private const val IFACE_LISTENER = "android.qf.mcu.IMcuListener"
        private const val CALL_REGISTER = 2
        private const val CALL_SEND = 29
        private const val CALLBACK_MESSAGE = 1
        private const val MSG_HEADLIGHTS = 34
        private const val MSG_HANDBRAKE = 35
        private const val MSG_VOLTAGE = 41
        private const val MSG_CAN = 65
        private const val SEND_TO_CAN = 0x40
        private const val HEAD = 0xFD.toByte()
        private const val TRIP_NOW = 0x33
        private const val TRIP_1 = 0x34
        private const val TRIP_2 = 0x35
        private const val DOORS = 0x38
        private const val WARNINGS = 0x3A
        private const val CLIMA = 0x21
        private const val ASK = 0x8F
    }
}
