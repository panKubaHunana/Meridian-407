package cz.kuba.meridian

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 5.4.1: záznam pádu. Když Meridian spadne (chyba v aplikaci nebo pád vykreslování stránky), zapíše
 * příčinu do souboru v aplikaci. Při dalším spuštění ho uloží do Stažené soubory/Meridian
 * (Meridian-pad-….txt) a Meridian ukáže hlášku – Jakub pak soubor pošle a pád se dá opravit bez adb.
 */
object Crash {
    private const val FILE = "posledni-pad.txt"
    private var installed = false

    fun install(c: Context) {
        if (installed) return
        installed = true
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = java.io.StringWriter(); e.printStackTrace(java.io.PrintWriter(sw))
                note(app, "Pád aplikace (vlákno ${t.name})\n$sw")
            } catch (x: Throwable) { }
            prev?.uncaughtException(t, e)
        }
    }

    /** Připíše záznam (čas, verze, text) – i pád vykreslování stránky nebo jiná vážná událost. */
    fun note(c: Context, text: String) {
        try {
            val f = File(c.filesDir, FILE)
            val head = SimpleDateFormat("d. M. yyyy HH:mm:ss", Locale.US).format(Date()) +
                " · Meridian " + Updater.currentVersion(c) + " · Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
            f.appendText(head + text.take(20_000) + "\n\n")
        } catch (e: Throwable) { }
    }

    /**
     * Po spuštění: je-li záznam z minula, uloží ho do Stažených a smaže. Vrací cestu k souboru,
     * nebo "" (žádný pád). Stránka si ho vyzvedne přes Bridge.lastCrash().
     */
    fun take(c: Context): String {
        val f = File(c.filesDir, FILE)
        if (!f.exists()) return ""
        return try {
            val text = f.readText()
            val name = "Meridian-pad-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/Meridian")
            }
            val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
            if (uri != null) c.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            f.delete()
            if (uri != null) "Stažené soubory/Meridian/$name" else "v aplikaci (Stažené nejdou zapsat)"
        } catch (e: Throwable) { "" }
    }
}
