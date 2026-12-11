package cz.kuba.meridian

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * OBD adaptér ELM327 (Vgate iCar Pro = „Android-Vlink“) přes Bluetooth SPP.
 * Převzato z Dash 407 a zjednodušeno: jedno vlákno se ptá na standardní hodnoty režimu 01,
 * na požádání čte (03) nebo maže (04) chybové kódy. Výsledky posílá do Meridianu přes [out]:
 *  - "obd": {"on":true,"st":"Čtu data z auta","rpm":820,"spd":0,"cool":88,"iat":24,"map":33,"load":19,"thr":0,"v":14.1}
 *  - "dtc": {"ok":true,"codes":["P0401"],"msg":"…"}
 */
class Obd(private val context: Context, private val out: (String, String) -> Unit) {
    private val spp: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    @Volatile private var thread: Thread? = null
    @Volatile private var stop = false
    @Volatile private var auto = false
    @Volatile private var hint = ""
    /** 4.7.0: protokol z Nastavení (auto | can | kwp). */
    @Volatile var proto = "auto"
    @Volatile private var intervalMs = 1000L
    @Volatile private var wantDtc = false
    @Volatile private var wantClear = false
    @Volatile private var status = "Odpojeno"
    @Volatile private var connected = false

    val isConnected: Boolean get() = connected

    /** Spárovaná zařízení Bluetooth (názvy), aby šel adaptér vybrat v Nastavení. */
    @SuppressLint("MissingPermission")
    fun devices(): String {
        val a = JSONArray()
        try {
            val bt = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            bt?.bondedDevices?.forEach { a.put(it.name ?: it.address) }
        } catch (e: SecurityException) { /* bez oprávnění */ }
        return a.toString()
    }

    /** Spustí spojování. [auto] = při neúspěchu zkoušet znovu (auto se nastartuje později). */
    fun connect(name: String, everyMs: Int, auto: Boolean) {
        hint = name.trim(); intervalMs = everyMs.coerceIn(300, 5000).toLong(); this.auto = auto
        if (thread?.isAlive == true) return
        stop = false
        thread = Thread({ loop() }, "obd").also { it.isDaemon = true; it.start() }
    }

    fun disconnect() {
        auto = false; stop = true
        thread?.interrupt()
        state("Odpojeno", false)
    }

    fun readDtc() { if (connected) wantDtc = true else notConnected() }
    fun clearDtc() { if (connected) wantClear = true else notConnected() }
    private fun notConnected() = out("dtc", JSONObject().put("ok", false).put("msg", "OBD adaptér není připojen").toString())

    private fun state(st: String, on: Boolean, extra: JSONObject? = null) {
        status = st; connected = on
        out("obd", (extra ?: JSONObject()).put("on", on).put("st", st).toString())
    }

    private fun loop() {
        while (!stop) {
            try {
                session()
            } catch (e: SecurityException) {
                state("Chybí oprávnění Bluetooth – povol ho v nastavení aplikace", false)
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                state(explain(e), false)
            }
            connected = false
            if (stop || !auto) break
            // Auto je vypnuté nebo adaptér mimo dosah: zkusit znovu za 15 s.
            try { Thread.sleep(15_000) } catch (e: InterruptedException) { break }
        }
        if (!stop) state(status, false)
    }

    @SuppressLint("MissingPermission")
    private fun session() {
        val bt = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: throw IOException("Rádio nemá Bluetooth")
        if (!bt.isEnabled) throw IOException("Bluetooth je vypnutý")
        val dev = pick(bt.bondedDevices ?: emptySet())
            ?: throw IOException("Adaptér „${hint.ifBlank { "Android-Vlink" }}“ není spárovaný – spáruj ho v nastavení Bluetooth rádia")
        state("Připojuji k ${dev.name ?: dev.address}…", false)
        bt.cancelDiscovery()
        val socket = open(dev)
        try {
            val port = Port(socket.inputStream, socket.outputStream)
            val ver = clean(port.ask("ATZ", 3500))
            // 4.7.0: protokol z Nastavení (auto = adaptér hledá sám, can = ISO 15765-4 CAN 500 kb/s, kwp = ISO 14230-4 KWP rychlý start)
            val sp = when (proto) { "can" -> "ATSP6"; "kwp" -> "ATSP5"; else -> "ATSP0" }
            for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", sp)) port.ask(c, 1500)
            state("Připojeno · hledám řídicí jednotku…", true)
            val probe = clean(port.ask("0100", 8000)).replace(" ", "")
            if (probe.contains("UNABLE") || probe.contains("ERROR") || probe.contains("NODATA")) {
                state("Adaptér odpovídá, ale auto ne – zapni zapalování", true)
            }
            val can = clean(port.ask("ATDPN", 1500)).replace("A", "").trim().let { it in setOf("6", "7", "8", "9") }
            var errors = 0
            // 4.4.0: chybové kódy jednou po připojení jen PŘEČÍST (režim 03, nic se nemaže).
            wantDtc = true
            // PID, které auto opakovaně nevrací, se přestanou číst (šetří čas cyklu).
            val miss = HashMap<String, Int>()
            fun opt(cmd: String, n: Int): IntArray? {
                if ((miss[cmd] ?: 0) >= 3) return null
                val r = pid(port, cmd, n)
                miss[cmd] = if (r == null) (miss[cmd] ?: 0) + 1 else 0
                return r
            }
            var cycle = 0
            var baro: Int? = null
            var amb: Int? = null
            var mon: JSONObject? = null
            while (!stop) {
                if (wantDtc) { wantDtc = false; out("dtc", readCodes(port, can)) }
                if (wantClear) {
                    wantClear = false
                    val r = clean(port.ask("04", 5000)).replace(" ", "")
                    val ok = r.contains("44")
                    out("dtc", JSONObject().put("ok", ok).put("cleared", ok).put("codes", JSONArray())
                        .put("msg", if (ok) "Chybové kódy vymazány" else "Řídicí jednotka mazání odmítla (zapalování zapnuté, motor vypnutý)").toString())
                }
                val o = JSONObject().put("adapter", ver)
                pid(port, "010C", 2)?.let { o.put("rpm", (it[0] * 256 + it[1]) / 4) }
                pid(port, "010D", 1)?.let { o.put("spd", it[0]) }
                pid(port, "0105", 1)?.let { o.put("cool", it[0] - 40) }
                pid(port, "010F", 1)?.let { o.put("iat", it[0] - 40) }
                pid(port, "010B", 1)?.let { o.put("map", it[0]) }
                pid(port, "0104", 1)?.let { o.put("load", it[0] * 100 / 255) }
                pid(port, "0111", 1)?.let { o.put("thr", it[0] * 100 / 255) }
                volts(port.ask("ATRV", 1500))?.let { o.put("v", it) }
                // 4.5.1: km a start/stop motoru i s Meridianem na pozadí
                Drive.obd(if (o.has("spd")) o.getInt("spd") else null, if (o.has("rpm")) o.getInt("rpm") else null)
                if (o.has("rpm") || o.has("spd")) {
                    // 4.4.0: hodnoty HDi (jen když je auto vrací)
                    opt("0110", 2)?.let { o.put("maf", (it[0] * 256 + it[1]) / 100.0) }          // g/s
                    opt("0123", 2)?.let { o.put("rail", (it[0] * 256 + it[1]) * 10) }           // kPa (přetlak)
                    if (cycle % 10 == 0) {
                        opt("0133", 1)?.let { baro = it[0] }                                     // kPa
                        opt("0146", 1)?.let { amb = it[0] - 40 }                                 // °C
                        opt("0101", 4)?.let { mon = monitors(it) }
                    }
                    cycle++
                    baro?.let { o.put("baro", it) }
                    amb?.let { o.put("amb", it) }
                    mon?.let { o.put("mon", it) }
                }
                if (!o.has("rpm") && !o.has("spd")) {
                    // Auto neodpovídá (zhasnuto). Po 20 pokusech spojení ukončit, ať se adaptér uspí.
                    if (++errors >= 20) throw IOException("Auto neodpovídá – zapalování je vypnuté")
                    state("Adaptér odpovídá, ale auto ne – zapni zapalování", true, o)
                } else {
                    errors = 0
                    state("Čtu data z auta", true, o)
                }
                Thread.sleep(intervalMs)
            }
        } finally {
            try { socket.close() } catch (e: Exception) { }
            Drive.obdLost()
        }
    }

    /**
     * Režim 01 PID 01: stav monitorů (připravenost). A = kontrolka MIL a počet kódů,
     * B = společné monitory (+ bit 3 = vznětový motor), C = dostupné, D = nedokončené.
     */
    private fun monitors(b: IntArray): JSONObject {
        val diesel = b[1] and 0x08 != 0
        val list = JSONArray()
        fun add(k: String, avail: Boolean, incomplete: Boolean) {
            if (avail) list.put(JSONObject().put("k", k).put("ok", !incomplete))
        }
        add("misfire", b[1] and 0x01 != 0, b[1] and 0x10 != 0)
        add("fuel", b[1] and 0x02 != 0, b[1] and 0x20 != 0)
        add("comp", b[1] and 0x04 != 0, b[1] and 0x40 != 0)
        val names = if (diesel) arrayOf("nmhc", "nox", "", "boost", "", "exh", "pm", "egr")
                    else arrayOf("cat", "hcat", "evap", "air", "", "o2", "o2h", "egr")
        for (i in 0 until 8) if (names[i].isNotEmpty()) add(names[i], b[2] and (1 shl i) != 0, b[3] and (1 shl i) != 0)
        return JSONObject().put("mil", b[0] and 0x80 != 0).put("n", b[0] and 0x7F).put("diesel", diesel).put("list", list)
    }

    /** Vybere adaptér: podle názvu z Nastavení, jinak první, který se jmenuje jako OBD adaptér. */
    @SuppressLint("MissingPermission")
    private fun pick(list: Set<BluetoothDevice>): BluetoothDevice? {
        val h = hint.lowercase()
        if (h.isNotEmpty()) list.firstOrNull { (it.name ?: "").lowercase().contains(h) }?.let { return it }
        return list.firstOrNull { Regex("vlink|obd|elm|icar|vgate", RegexOption.IGNORE_CASE).containsMatchIn(it.name ?: "") }
    }

    /** Levné klony ELM327 nemají vždy správný záznam služby: zabezpečeně, nezabezpečeně, kanál 1. */
    @SuppressLint("MissingPermission")
    private fun open(d: BluetoothDevice): BluetoothSocket {
        var last: Exception? = null
        val tries = listOf<() -> BluetoothSocket>(
            { d.createRfcommSocketToServiceRecord(spp) },
            { d.createInsecureRfcommSocketToServiceRecord(spp) },
            { d.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType).invoke(d, 1) as BluetoothSocket }
        )
        for (make in tries) {
            var s: BluetoothSocket? = null
            try { s = make(); s.connect(); return s } catch (e: SecurityException) {
                try { s?.close() } catch (x: Exception) { }; throw e
            } catch (e: Exception) {
                try { s?.close() } catch (x: Exception) { }; last = e
            }
        }
        throw last ?: IOException("spojení selhalo")
    }

    private fun explain(e: Exception): String {
        val m = (e.message ?: "").lowercase()
        return when {
            m.contains("read failed") || m.contains("socket might closed") || m.contains("timeout") ->
                "Adaptér neodpovídá – je zapojený v zásuvce OBD a zapalování zapnuté?"
            m.contains("refused") || m.contains("discovery") -> "Adaptér je mimo dosah nebo spojený s telefonem"
            e.message.isNullOrBlank() -> "Spojení selhalo (${e.javaClass.simpleName})"
            else -> e.message!!
        }
    }

    /** Režim 03: uložené chybové kódy. CAN posílá počet kódů, starší protokoly ne. */
    private fun readCodes(port: Port, can: Boolean): String {
        val raw = port.ask("03", 6000)
        val txt = clean(raw)
        if (txt.contains("NO DATA") || txt.contains("NODATA")) return JSONObject().put("ok", true).put("codes", JSONArray()).toString()
        if (!txt.replace(" ", "").contains("43")) return JSONObject().put("ok", false).put("msg", "Řídicí jednotka neodpověděla").toString()
        val codes = LinkedHashSet<String>()
        val lines = raw.replace(">", "").split('\r', '\n').map { it.replace(" ", "").uppercase() }.filter { it.isNotEmpty() }
        if (can) {
            // Víc rámců: „0:43020133“, „1:0401…“ – spojit a za 43 je počet kódů.
            val all = lines.joinToString("") { it.substringAfter(':') }.let { s -> s.substring(maxOf(0, s.indexOf("43"))) }
            val n = all.substring(2, minOf(4, all.length)).toIntOrNull(16) ?: 0
            for (i in 0 until n) code(all, 4 + i * 4)?.let { codes.add(it) }
        } else {
            for (l in lines) {
                val i = l.indexOf("43"); if (i < 0) continue
                for (k in 0 until 3) code(l, i + 2 + k * 4)?.let { codes.add(it) }
            }
        }
        return JSONObject().put("ok", true).put("codes", JSONArray(codes.toList())).toString()
    }

    /** Dva bajty → kód, např. 01 33 → P0133. Nuly = prázdné místo. */
    private fun code(s: String, at: Int): String? {
        if (at + 4 > s.length) return null
        val v = s.substring(at, at + 4).toIntOrNull(16) ?: return null
        if (v == 0) return null
        val sys = "PCBU"[(v shr 14) and 3].toString()
        return sys + ((v shr 12) and 3).toString() + String.format("%03X", v and 0xFFF)
    }

    private fun clean(s: String) = s.replace("\r", " ").replace("\n", " ").replace(">", "").trim().replace(Regex("\\s+"), " ")

    private fun volts(s: String): Double? = Regex("([0-9]+(\\.[0-9])?)\\s*V").find(clean(s))?.groupValues?.get(1)?.toDoubleOrNull()

    /** Odpověď režimu 01: „41 0C 1A F8“ → datové bajty za hlavičkou. */
    private fun pid(port: Port, cmd: String, bytes: Int): IntArray? {
        val raw = clean(port.ask(cmd, 2500)).replace(" ", "").uppercase()
        val head = "41" + cmd.substring(2)
        val i = raw.indexOf(head)
        if (i < 0) return null
        val data = raw.substring(i + head.length)
        if (data.length < bytes * 2) return null
        return IntArray(bytes) { data.substring(it * 2, it * 2 + 2).toIntOrNull(16) ?: return null }
    }

    /** Textový dialog s ELM327: příkaz zakončený CR, odpověď končí znakem „>“. */
    private class Port(val input: InputStream, val output: OutputStream) {
        fun ask(cmd: String, timeoutMs: Int): String {
            while (input.available() > 0) input.read()
            output.write((cmd + "\r").toByteArray())
            output.flush()
            val sb = StringBuilder()
            val end = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < end) {
                if (input.available() > 0) {
                    val c = input.read()
                    if (c < 0) throw IOException("spojení přerušeno")
                    if (c.toChar() == '>') break
                    sb.append(c.toChar())
                } else Thread.sleep(15)
            }
            return sb.toString()
        }
    }
}
