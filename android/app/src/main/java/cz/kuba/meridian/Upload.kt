package cz.kuba.meridian

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 5.2.0: Záloha Knihy jízd na internet – export .xlsx se po nastartování nahraje do soukromého repozitáře
 * na GitHubu (GitHub API, „contents“). Rádio má vlastní datovou SIM, z domova je pak soubor na github.com.
 *
 *  - Token (fine-grained, jen „Contents: Read and write“ k jednomu repu) je uložený jen tady v Androidu
 *    (SharedPreferences aplikace). Webová část ho nikdy nedostane zpátky – vidí jen „vložen / nezadán“.
 *  - Fronta: každý soubor se nejdřív zapíše do files/upload (přežije vypnutí rádia). Bez internetu čeká;
 *    nahraje se, jakmile se síť objeví (NetworkCallback), jinak zkouší znovu po 1, 2, 5 a 10 minutách.
 *  - Stejná cesta ve frontě se přepíše novější verzí (nahrává se jen nejnovější stav).
 */
object Upload {
    private const val API = "https://api.github.com"
    private val RETRY = longArrayOf(60_000, 120_000, 300_000, 600_000)

    private var prefs: SharedPreferences? = null
    private var dir: File? = null
    private var handler: Handler? = null
    private var tries = 0
    @Volatile private var busy = false
    private val runner = Runnable { run() }
    private val lock = Any()

    fun init(context: Context) {
        synchronized(this) {
            if (handler != null) return
            val app = context.applicationContext
            prefs = app.getSharedPreferences("meridian_upload", Context.MODE_PRIVATE)
            dir = File(app.filesDir, "upload").apply { mkdirs() }
            handler = Handler(HandlerThread("meridian-upload").apply { start() }.looper)
            try {
                val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { tries = 0; kick(5_000) } // chvíli počkat, než síť opravdu jede
                })
            } catch (e: Exception) { /* zůstanou opakované pokusy */ }
        }
        kick(20_000)
    }

    /** Token z Nastavení (prázdný = smazat). */
    fun setToken(token: String) {
        val t = token.trim()
        prefs?.edit()?.apply { if (t.isEmpty()) remove("token") else putString("token", t) }?.apply()
        tries = 0
        if (t.isNotEmpty()) kick(500)
    }

    fun hasToken() = !prefs?.getString("token", null).isNullOrEmpty()

    /** Zařadí soubor [path] (např. "mesice/Kniha_jizd_2026-12_mesic.xlsx") do repa [repo] (vlastník/název). */
    fun queue(repo: String, path: String, b64: String): String {
        val d = dir ?: return "err:nezapnuto"
        val r = repo.trim().trim('/')
        if (!Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(r)) return "err:repo"
        val p = path.trim('/')
        if (p.isEmpty() || p.contains("..")) return "err:cesta"
        return try {
            val id = sha1("$r/$p")
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            synchronized(lock) {
                File(d, "$id.bin").writeBytes(bytes)
                File(d, "$id.json").writeText(JSONObject().put("repo", r).put("path", p).put("at", System.currentTimeMillis()).toString())
            }
            tries = 0
            kick(1_000)
            "ok"
        } catch (e: Exception) { "err:" + (e.message ?: e.javaClass.simpleName) }
    }

    /** Ověří, že token má přístup k repu (výsledek se ukáže ve stavu). */
    fun test(repo: String) {
        handler?.post {
            val token = prefs?.getString("token", null)
            if (token.isNullOrEmpty()) { status(false, "Chybí token", 0); return@post }
            try {
                val c = open("$API/repos/${repo.trim().trim('/')}", "GET", token)
                val code = c.responseCode
                val body = read(c)
                when {
                    code == 200 -> {
                        val o = JSONObject(body)
                        val push = o.optJSONObject("permissions")?.optBoolean("push", true) ?: true
                        status(push, if (!push) "Token nemá právo zápisu" else if (o.optBoolean("private")) "Spojení v pořádku (soukromé repo)" else "Spojení v pořádku – POZOR, repo je veřejné", 0)
                    }
                    code == 401 -> status(false, "Neplatný nebo prošlý token", 0)
                    code == 404 -> status(false, "Repo nenalezeno nebo k němu token nemá přístup", 0)
                    else -> status(false, "GitHub odpověděl $code", 0)
                }
            } catch (e: Exception) { status(false, "Bez internetu – zkus to znovu", 0) }
        }
    }

    /** Stav pro Nastavení: poslední pokus, výsledek, počet souborů ve frontě, zda je token. */
    fun json(): String {
        val p = prefs
        val o = JSONObject(p?.getString("status", null) ?: "{}")
        o.put("token", hasToken()).put("pend", pending().size)
        return o.toString()
    }

    fun kick(delay: Long) {
        val h = handler ?: return
        h.removeCallbacks(runner)
        h.postDelayed(runner, delay)
    }

    private fun pending(): List<File> = dir?.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.lastModified() } ?: emptyList()

    private fun run() {
        if (busy) return
        val items = pending()
        if (items.isEmpty()) return
        val token = prefs?.getString("token", null)
        if (token.isNullOrEmpty()) { status(false, "Čeká – v Nastavení chybí token", 0); return }
        busy = true
        var done = 0
        try {
            for (meta in items) {
                val bin = File(meta.path.removeSuffix(".json") + ".bin")
                val (m, bytes) = synchronized(lock) {
                    if (!meta.exists()) null else if (!bin.exists()) { meta.delete(); null } else JSONObject(meta.readText()) to bin.readBytes()
                } ?: continue
                val code = put(token, m.getString("repo"), m.getString("path"), bytes, m.optLong("at"))
                when {
                    code in 200..299 -> {
                        // smazat jen když se soubor mezitím nepřepsal novějším
                        synchronized(lock) { if (meta.exists() && JSONObject(meta.readText()).optLong("at") == m.optLong("at")) { bin.delete(); meta.delete() } }
                        done++
                    }
                    code == 401 -> { status(false, "Neplatný nebo prošlý token", done); return }
                    code == 403 || code == 404 -> { status(false, "Token nemá přístup k repu ${m.getString("repo")} ($code)", done); return }
                    else -> throw IllegalStateException("GitHub odpověděl $code")
                }
            }
            tries = 0
            status(true, "Nahráno", done)
        } catch (e: Exception) {
            val wait = RETRY[minOf(tries, RETRY.size - 1)]
            tries++
            status(false, (if (e is java.io.IOException) "Čeká na internet" else e.message ?: "Chyba") + " – zkusím znovu za ${wait / 60_000} min", done)
            handler?.let { it.removeCallbacks(runner); it.postDelayed(runner, wait) }
        } finally {
            busy = false
        }
    }

    /** PUT /repos/{repo}/contents/{path}; při nesouhlasu sha (409/422) zjistí aktuální sha a zkusí jednou znovu. */
    private fun put(token: String, repo: String, path: String, bytes: ByteArray, at: Long): Int {
        val enc = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val url = "$API/repos/$repo/contents/$enc"
        val key = "sha:$repo/$path"
        var sha = prefs?.getString(key, null)
        for (attempt in 0..1) {
            val stamp = SimpleDateFormat("d. M. yyyy H:mm", Locale("cs", "CZ")).format(Date(if (at > 0) at else System.currentTimeMillis()))
            val body = JSONObject().put("message", "Meridian: ${path.substringAfterLast('/')} ($stamp)")
                .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
            if (sha != null) body.put("sha", sha)
            val c = open(url, "PUT", token)
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val text = read(c)
            if (code in 200..299) {
                val s = try { JSONObject(text).getJSONObject("content").getString("sha") } catch (e: Exception) { null }
                prefs?.edit()?.apply { if (s != null) putString(key, s) else remove(key) }?.apply()
                return code
            }
            if ((code == 409 || code == 422) && attempt == 0) { sha = remoteSha(token, url); continue }
            return code
        }
        return 409
    }

    private fun remoteSha(token: String, url: String): String? {
        val c = open(url, "GET", token)
        // „object“: u souborů nad 1 MB vrátí sha bez obsahu (výchozí JSON by u nich selhal)
        c.setRequestProperty("Accept", "application/vnd.github.object+json")
        val code = c.responseCode
        val text = read(c)
        return if (code == 200) try { JSONObject(text).getString("sha") } catch (e: Exception) { null } else null
    }

    private fun open(url: String, method: String, token: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Meridian407-Upload")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private fun read(c: HttpURLConnection): String = try {
        (if (c.responseCode < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
    } catch (e: Exception) { "" } finally { c.disconnect() }

    private fun status(ok: Boolean, msg: String, n: Int) {
        val o = JSONObject().put("at", System.currentTimeMillis()).put("ok", ok).put("msg", msg).put("n", n)
        if (ok) o.put("okAt", System.currentTimeMillis())
        else prefs?.getString("status", null)?.let { try { JSONObject(it).optLong("okAt").takeIf { t -> t > 0 }?.let { t -> o.put("okAt", t) } } catch (e: Exception) { } }
        prefs?.edit()?.putString("status", o.toString())?.apply()
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
