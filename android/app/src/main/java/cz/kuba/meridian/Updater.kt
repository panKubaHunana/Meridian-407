package cz.kuba.meridian

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Aktualizace z GitHubu (repozitář Meridian-407, záložka Releases):
 * při startu rádia se zeptá na nejnovější vydání a nabídne instalaci se stručným changelogem.
 * Po aktualizaci ukáže „Co je nového“. Princip převzatý z Dashe 407.
 */
object Updater {
    private const val REPO = "panKubaHunana/Meridian-407"
    private const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PREFS = "meridian.updater"
    private const val KEY_LAST = "last_version"
    private const val KEY_NOTES = "pending_notes"
    private const val ACTION = "cz.kuba.meridian.UPDATE_STATUS"

    private data class Release(val version: String, val notes: String, val apkUrl: String, val size: Long)

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var checked = false
    private var waitingForPermission: Release? = null
    private var progress: AlertDialog? = null

    fun currentVersion(c: Context): String =
        c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "?"

    fun onStart(a: Activity) {
        showChangelogIfUpdated(a)
        if (checked) return
        checked = true
        // 4.8.0: Nastavení → Chování aplikace → Nabízet nové verze (upd)
        if (!a.getSharedPreferences("meridian_set", Context.MODE_PRIVATE).getBoolean("upd", true)) return
        check(a, manual = false)
    }

    fun check(a: Activity, manual: Boolean) {
        io.execute {
            try {
                val r = parse(JSONObject(get(LATEST)))
                main.post {
                    when {
                        r != null && isNewer(r.version, currentVersion(a)) -> offer(a, r)
                        manual -> toast(a, "Máš nejnovější verzi ${currentVersion(a)}.")
                    }
                }
            } catch (e: Exception) {
                if (manual) main.post { toast(a, "Aktualizaci se nepodařilo zjistit (bez internetu?).") }
            }
        }
    }

    private fun offer(a: Activity, r: Release) {
        if (a.isFinishing) return
        AlertDialog.Builder(a)
            .setTitle("Meridian ${r.version} je k dispozici")
            .setMessage(trimNotes(r.notes).ifBlank { "Nová verze aplikace." })
            .setPositiveButton("Instalovat") { _, _ -> download(a, r) }
            .setNegativeButton("Později", null)
            .show()
    }

    private fun download(a: Activity, r: Release) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            waitingForPermission = r
            toast(a, "Povol prosím Meridianu instalaci aplikací a vrať se zpět.")
            try {
                a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            } catch (e: Exception) {
                toast(a, "Povol „Neznámé zdroje“ pro Meridian ručně v nastavení Androidu.")
            }
            return
        }
        progress = AlertDialog.Builder(a).setTitle("Stahuji Meridian ${r.version}").setMessage("0 %").setCancelable(false).show()
        io.execute {
            try {
                val f = File(a.cacheDir, "update.apk")
                fetch(r, f) { pct -> main.post { progress?.setMessage(if (pct >= 0) "$pct %" else "…") } }
                a.getSharedPreferences(PREFS, 0).edit().putString(KEY_NOTES, r.version + "\n" + r.notes).commit()
                main.post { progress?.setMessage("Instaluji…") }
                install(a, f)
            } catch (e: Exception) {
                main.post {
                    progress?.dismiss()
                    toast(a, "Stažení se nepovedlo: ${e.message ?: "neznámá chyba"}")
                }
            }
        }
    }

    /** Po návratu z nastavení „Instalace neznámých aplikací“ pokračovat. */
    fun resumeAfterPermission(a: Activity) {
        val r = waitingForPermission ?: return
        if (a.packageManager.canRequestPackageInstalls()) {
            waitingForPermission = null
            download(a, r)
        }
    }

    private fun showChangelogIfUpdated(a: Activity) {
        val p = a.getSharedPreferences(PREFS, 0)
        val last = p.getString(KEY_LAST, null)
        val now = currentVersion(a)
        if (last == now) return
        p.edit().putString(KEY_LAST, now).apply()
        if (last == null) return // první instalace
        val pending = p.getString(KEY_NOTES, null)
        p.edit().remove(KEY_NOTES).apply()
        val notes = pending?.substringAfter('\n')?.takeIf { pending.substringBefore('\n') == now }
        AlertDialog.Builder(a)
            .setTitle("Co je nového – Meridian $now")
            .setMessage(notes?.let { trimNotes(it) } ?: "Aplikace byla aktualizována z verze $last na $now.")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun toast(c: Context, t: String) = android.widget.Toast.makeText(c, t, android.widget.Toast.LENGTH_LONG).show()

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "Meridian407-Updater")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (c.responseCode !in 200..299) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    private fun parse(o: JSONObject): Release? {
        val tag = o.optString("tag_name").removePrefix("v").trim()
        if (tag.isEmpty() || o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val assets = o.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val x = assets.getJSONObject(i)
            if (x.optString("name").endsWith(".apk")) return Release(tag, o.optString("body"), x.getString("browser_download_url"), x.optLong("size", -1))
        }
        return null
    }

    /** „4.1.10“ > „4.1.9“: porovnání po číslech. */
    fun isNewer(remote: String, local: String): Boolean {
        val a = remote.split('.').map { it.toIntOrNull() ?: 0 }
        val b = local.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Z poznámek k vydání jen část o této verzi (do řádku „Stáhni…“). */
    private fun trimNotes(md: String): String {
        val lines = md.replace("\r", "").lines()
        val cut = lines.indexOfFirst { it.trim().startsWith("Stáhni") }
        return (if (cut > 0) lines.take(cut) else lines).joinToString("\n") { it.removePrefix("- ").let { l -> if (l != it) "• $l" else l } }.trim()
    }

    private fun fetch(r: Release, target: File, onPct: (Int) -> Unit) {
        var url = r.apkUrl
        var hops = 0
        var c: HttpURLConnection
        while (true) { // GitHub přesměruje na úložiště souborů
            c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "Meridian407-Updater")
            val code = c.responseCode
            if (code in 300..399 && hops < 5) {
                url = c.getHeaderField("Location") ?: throw IllegalStateException("HTTP $code")
                c.disconnect(); hops++; continue
            }
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            break
        }
        try {
            val total = c.contentLengthLong.takeIf { it > 0 } ?: r.size
            var done = 0L
            var shown = -2
            c.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != shown) { shown = pct; onPct(pct) }
                    }
                }
            }
            if (total > 0 && done < total) throw IllegalStateException("soubor není celý")
        } finally {
            c.disconnect()
        }
    }

    private fun install(c: Context, apk: File) {
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(c.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("meridian.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val i = Intent(c, UpdateReceiver::class.java).setAction(ACTION)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(c, id, i, flags).intentSender)
        }
    }

    internal fun onStatus(c: Context, intent: Intent) {
        when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> main.post { progress?.dismiss() }
            else -> main.post {
                progress?.dismiss()
                if (st != PackageInstaller.STATUS_FAILURE_ABORTED) toast(c, "Instalace se nepovedla: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "kód $st"}")
            }
        }
    }
}

/** Výsledek instalace aktualizace od Androidu. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Updater.onStatus(context, intent)
}
