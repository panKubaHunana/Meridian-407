package cz.kuba.meridian

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat

/**
 * Meridian 407 – domovská obrazovka rádia.
 * Celý vzhled je webová aplikace Meridian uložená uvnitř APK (assets/web). Okno ji zobrazí
 * přes celou obrazovku a most [Bridge] jí zpřístupní rádio: hlasitost, jas, GPS, spouštění aplikací.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var bridge: Bridge
    private var asked = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Crash.install(this) // 5.4.1: příčina pádu se uloží a po dalším spuštění je ve Stažených
        web = makeWeb()
        bridge = Bridge(this, web)
        web.addJavascriptInterface(bridge, "MeridianAndroid")
        // 4.5.1: jedno GPS pro celou aplikaci (běží i na pozadí), zapalování a počítadla km v [Drive]
        Drive.init(this)
        Upload.init(this) // 5.2.0: fronta nahrávání Knihy jízd na GitHub
        Gps.sink = { lat, lon, speedKmh, heading -> bridge.push("gps", "$lat,$lon,$speedKmh,$heading") }
        NowPlaying.sink = { j -> bridge.push("media", j) } // 4.8.0: hudba
        Phone.sink = { j -> bridge.push("call", j) } // 5.4.1: lišta hovoru
        Phone.init(this)
        // Firmware rádia (QF) dává každé aplikaci jen rámeček [0,160]–[768,870] mezi svými lištami
        // (StatusBar 160 px, com.qf.navigationbar 154 px). Pokus o celou obrazovku 768 × 1024 (4.3.7).
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_OVERSCAN
        )
        setContentView(web)
        // Meridian kreslí celou plochu 768 × 1024 sám: odsazení od lišt rádia se nepoužije (4.3.6).
        window.decorView.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.onApplyWindowInsets(insets.consumeSystemWindowInsets())
        }
        applyBars()
        hideBars()
        web.loadUrl("https://appassets.androidplatform.net/assets/web/index.html")
        Updater.onStart(this)
        bridge.can.start()
        share(intent, false)
        pendingGo = intent?.getStringExtra(EXTRA_GO)
        pendingDial = dialNumber(intent)
    }

    /**
     * WebView s Meridianem. Soubory z APK se načítají přes https://appassets.androidplatform.net – stálá adresa,
     * takže uložená data (kniha jízd, nastavení) zůstávají i po aktualizaci.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun makeWeb(): WebView {
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        return WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false // zvuk výstrahy i bez klepnutí
            settings.textZoom = 100 // písmo podle Meridianu, ne podle nastavení systému
            settings.useWideViewPort = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClientCompat() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    loader.shouldInterceptRequest(request.url)

                // Odkazy mimo Meridian se neotevírají uvnitř (např. mapy), jen soubory z APK.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.url.host != "appassets.androidplatform.net"

                // 5.4.1: spadne-li vykreslování stránky (málo paměti v rádiu), Android by bez tohohle ukončil
                // celý Meridian a zůstala by černá obrazovka. Teď se zapíše záznam a stránka se načte znovu.
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    Crash.note(this@MainActivity, "Vykreslování stránky skončilo (" + (if (detail.didCrash()) "pád" else "Android ho ukončil kvůli paměti") + ") – Meridian se načetl znovu")
                    rebuildWeb(view)
                    return true
                }
            }
        }
    }

    /** 5.4.1: nová WebView místo spadlé – most, GPS, CAN box i Kniha jízd běží dál. */
    private fun rebuildWeb(dead: WebView) {
        try { (dead.parent as? android.view.ViewGroup)?.removeView(dead); dead.destroy() } catch (e: Throwable) { }
        try {
            web = makeWeb()
            bridge.web = web
            web.addJavascriptInterface(bridge, "MeridianAndroid")
            setContentView(web)
            web.loadUrl("https://appassets.androidplatform.net/assets/web/index.html")
        } catch (e: Throwable) {
            Crash.note(this, "Stránku nejde znovu načíst: " + e)
            recreate()
        }
    }

    /** 4.8.0: Sdílet → Meridian. Při studeném startu si text vyzvedne stránka (Bridge.takeShare), jinak hned zpráva "share". */
    private fun share(i: Intent?, live: Boolean) {
        if (i?.action != Intent.ACTION_SEND) return
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val j = org.json.JSONObject().put("text", text).put("subject", i.getStringExtra(Intent.EXTRA_SUBJECT) ?: "").toString()
        if (live) bridge.push("share", j) else pendingShare = j
    }

    /**
     * Celá obrazovka 768 × 1024: lišty rádia se schovají, tahem od okraje se na chvíli ukážou.
     * Rádio hlásí Android 14, ale uvnitř může být Android 10 (API 29), kde setDecorFitsSystemWindows
     * a insetsController neexistují (pád NoSuchMethodError, 4.3.5). Proto jen od Androidu 11
     * a vždy v try – skrytí lišt nesmí nikdy shodit aplikaci.
     */
    private fun hideBars() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(false)
                window.insetsController?.let {
                    it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
            // Bez LAYOUT_STABLE: s ním Android 10 dál odsazoval obsah o výšku (už skrytých) lišt (4.3.6).
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        } catch (e: Throwable) {
            // Lišty zůstanou vidět, Meridian běží dál.
        }
    }

    /**
     * Lišty výrobce (horní ikony, spodní klimatizace) na Androidu 10 schová jen systémové nastavení
     * policy_control. Zapíše ho sám, pokud mu ho Jakub jednou povolil přes adb
     * (pm grant cz.kuba.meridian android.permission.WRITE_SECURE_SETTINGS); jinak nic nedělá.
     */
    fun applyBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return // od Androidu 11 nastavení neexistuje
        if (checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return
        // 5.3.0: vlastní horní lišta Meridianu (BarService) – schová jen horní lištu rádia, klimatizace zůstane.
        if (Bar.wanted(this)) { Bar.enable(this); return }
        // 4.8.0: řídí volba Nastavení → Chování aplikace → Skrýt lišty rádia (bars0)
        val hide = getSharedPreferences("meridian_set", MODE_PRIVATE).getBoolean("bars0", true)
        try {
            val want = if (hide) "immersive.full=$packageName" else null
            val now = android.provider.Settings.Global.getString(contentResolver, "policy_control")
            if (hide && now != want) android.provider.Settings.Global.putString(contentResolver, "policy_control", want)
            else if (!hide && now == "immersive.full=$packageName") android.provider.Settings.Global.putString(contentResolver, "policy_control", null)
        } catch (e: Throwable) { /* rádio nastavení nepovolí – lišty zůstanou */ }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        Bar.enable(this, rebind = true) // 5.3.0: lišta Meridianu se zapne i při návratu do Meridianu; 5.4.1: i když ji rádio vypnulo
        web.postDelayed({ Bar.enable(this, rebind = true) }, 8_000) // 5.4.1: rádio ji po zapnutí může vypnout až chvíli po startu
        bridge.background = false // 5.1.1: Meridian zase vpředu – plné obnovování
        // Poloha (GPS) a od Androidu 12 i Bluetooth (OBD adaptér) – zeptat se najednou.
        val need = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startGps()
        else need.add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.BLUETOOTH_CONNECT)
        // 5.4.1: ukončení hovoru z lišty Meridianu – zeptat se spolu s ostatními, když už smí volat
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.ANSWER_PHONE_CALLS)
        if (need.isNotEmpty() && !asked) { asked = true; requestPermissions(need.toTypedArray(), REQ_GPS) }
        Updater.resumeAfterPermission(this)
        NowPlaying.refresh(this)
    }

    // 4.5.1: GPS se při přepnutí na jinou aplikaci už nevypíná (dřív gps.stop() v onPause → km se nepočítaly).
    override fun onPause() {
        super.onPause()
        bridge.background = true // 5.1.1: na pozadí / zhasnutá obrazovka – šetřit procesor
        Drive.save()
        web.onPause()
    }

    private fun startGps() {
        Gps.start(this)
        DriveService.start(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_GPS && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startGps()
        bridge.push("perm", "")
        NowPlaying.refresh(this)
    }

    /** Tlačítko Domů, když už je Meridian vpředu: zpět na plochu Domů. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) bridge.push("home", "")
        // 5.3.0: horní lišta Meridianu – Domů / Aplikace
        intent.getStringExtra(EXTRA_GO)?.let { bridge.push(it, "") }
        share(intent, true)
        dialNumber(intent)?.let { bridge.push("dial", it) } // 5.4.1: vytáčení z jiné aplikace (Meridian = aplikace pro hovory)
    }

    /** 5.4.1: DIAL / VIEW tel: → číslo pro klávesnici Meridianu ("" = jen otevřít klávesnici), jinak null. */
    private fun dialNumber(i: Intent?): String? {
        if (i == null) return null
        if (i.action != Intent.ACTION_DIAL && !(i.action == Intent.ACTION_VIEW && i.data?.scheme == "tel")) return null
        return i.data?.schemeSpecificPart ?: ""
    }

    /** Zpět: zavře otevřené okno v Meridianu (spouštěč nemá kam „odejít“). */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        bridge.push("back", "")
    }

    override fun onDestroy() {
        bridge.obd.disconnect()
        Gps.sink = null
        NowPlaying.sink = null
        Phone.sink = null
        Drive.save()
        try { web.destroy() } catch (e: Throwable) { }
        super.onDestroy()
    }

    companion object {
        private const val REQ_GPS = 1
        @Volatile var pendingShare: String? = null
        @Volatile var pendingGo: String? = null
        @Volatile var pendingDial: String? = null
        const val EXTRA_GO = "meridian.go" // 5.3.0: "home" nebo "apps" z horní lišty
    }
}
