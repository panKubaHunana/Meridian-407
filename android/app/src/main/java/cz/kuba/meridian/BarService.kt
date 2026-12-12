package cz.kuba.meridian

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

/**
 * 5.3.0: vlastní horní lišta Meridianu místo lišty rádia (vyzkoušeno v rádiu 11. 12. 2026).
 * Firmware QF dává aplikacím jen rámeček [0,160]–[768,870]; okno služby přístupnosti
 * (TYPE_ACCESSIBILITY_OVERLAY) smí kreslit i nad ním – stejně to dělá qf001-206-launcher.
 * Lišta rádia nahoře se schová přes policy_control immersive.status=*, klimatizace dole zůstane.
 * Šest tlačítek (náčrt Jakuba 12. 12.): Aplikace · Domů · Předchozí · Další · Nastavení Androidu · Zpět.
 * Pozadí lišty = pozadí obrazovek Meridianu (Nastavení › Vzhled aplikace › Pozadí), navazuje na tapetu.
 * Vypnutí: podržet Domů 3 s (nebo adb: settings put secure enabled_accessibility_services null).
 */
class BarService : AccessibilityService() {
    private var bar: BarView? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val v = BarView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, HEIGHT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = 0; lp.y = 0
        try {
            wm.addView(v, lp)
            bar = v; view = v
        } catch (e: Exception) {
            Toast.makeText(this, "Lištu Meridianu nejde zobrazit: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        bar?.let { try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(it) } catch (e: Exception) { } }
        bar = null; view = null
        super.onDestroy()
    }

    /** Meridian dopředu; [what] = "home" (plocha Domů) nebo "apps" (okno Aplikace). */
    fun meridian(what: String) {
        try {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra(MainActivity.EXTRA_GO, what))
        } catch (e: Exception) { }
    }

    /** Nastavení Androidu (systémová aplikace Nastavení rádia). */
    fun settings() {
        try { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { Toast.makeText(this, "Nastavení Androidu se nepodařilo otevřít", Toast.LENGTH_SHORT).show() }
    }

    /** Předchozí / další skladba: přehrávač z oznámení (YouTube Music), jinak mediální klávesa pro všechny přehrávače. */
    fun track(next: Boolean) {
        if (NowPlaying.active()) { NowPlaying.command(if (next) "next" else "prev"); return }
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val code = if (next) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS
        val t = SystemClock.uptimeMillis()
        try {
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        } catch (e: Exception) { }
    }

    fun off() {
        Bar.disable(this)
        Toast.makeText(this, "Lišta Meridianu vypnutá, lišta rádia je zpět", Toast.LENGTH_LONG).show()
        disableSelf()
    }

    companion object {
        const val HEIGHT = 160
        @Volatile var view: BarView? = null
        /** Změnilo se pozadí v Nastavení Meridianu – lišta se překreslí. */
        fun refresh() { view?.let { v -> v.post { v.reload() } } }
    }
}

/** Zapnutí/vypnutí lišty (potřebuje WRITE_SECURE_SETTINGS z adb pm grant). */
object Bar {
    private const val PREF = "meridian_set"

    fun name(c: Context) = "${c.packageName}/${BarService::class.java.name}"
    fun allowed(c: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
        c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED
    fun wanted(c: Context) = !c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean("bar_off", false)

    @Volatile private var lastRebind = 0L

    /**
     * Rádio při startu služby přístupnosti maže – Meridian si tu svou zapíše znovu.
     * 5.4.1 (bod A1 z auta: lišta se neukázala): [rebind] = je-li služba v seznamu, ale neběží, zapíše seznam
     * znovu bez ní a s ní – Android ji pak spustí. Chyba se uloží a ukáže v Nastavení › Chování aplikace.
     */
    fun enable(c: Context, rebind: Boolean = false) {
        if (!wanted(c)) return
        if (!allowed(c)) { err(c, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "Android 11+ lištu nepodporuje" else "chybí povolení WRITE_SECURE_SETTINGS (adb pm grant)"); return }
        try {
            val cr = c.contentResolver
            val list = (Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
                .split(':').filter { it.isNotBlank() && it != "null" }
            val has = name(c) in list
            val now = SystemClock.elapsedRealtime()
            if (has && rebind && BarService.view == null && now - lastRebind > 20_000) {
                lastRebind = now
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.filter { it != name(c) }.joinToString(":"))
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.joinToString(":"))
            } else if (!has) Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (list + name(c)).joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            // Lišta rádia nahoře pryč pro všechny aplikace, klimatizace dole zůstane.
            if (Settings.Global.getString(cr, "policy_control") != "immersive.status=*")
                Settings.Global.putString(cr, "policy_control", "immersive.status=*")
            err(c, "")
        } catch (e: Throwable) { err(c, e.message ?: e.javaClass.simpleName) }
    }

    /** 5.4.1: zapnutí z Nastavení – zruší vypnutí podržením Domů a lištu spustí. */
    fun on(c: Context) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean("bar_off", false).apply()
        lastRebind = 0L
        enable(c, rebind = true)
    }

    private fun err(c: Context, m: String) { c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("bar_err", m).apply() }

    /** 5.4.1: stav pro Nastavení (JSON). */
    fun state(c: Context): String {
        val o = org.json.JSONObject()
        try {
            val cr = c.contentResolver
            val list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            o.put("perm", allowed(c)).put("want", wanted(c)).put("on", list.split(':').contains(name(c)))
                .put("run", BarService.view != null).put("pc", Settings.Global.getString(cr, "policy_control") ?: "")
                .put("err", c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("bar_err", "") ?: "")
        } catch (e: Throwable) { o.put("err", e.message ?: "") }
        return o.toString()
    }

    fun disable(c: Context) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean("bar_off", true).apply()
        if (!allowed(c)) return
        try {
            val cr = c.contentResolver
            val list = (Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
                .split(':').filter { it.isNotBlank() && it != name(c) }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.joinToString(":"))
            if (Settings.Global.getString(cr, "policy_control") == "immersive.status=*")
                Settings.Global.putString(cr, "policy_control", null)
        } catch (e: Throwable) { }
    }
}

/**
 * Lišta kreslená ručně (768 × 160): šest kulatých tlačítek ve stylu spodních tlačítek Domů (.dk) –
 * tmavý disk 98 px, svítící barevný kroužek, barevná ikona se září.
 */
@SuppressLint("ViewConstructor")
class BarView(private val svc: BarService) : View(svc) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var pressed = -1
    private var downAt = 0L
    private var bg = "kov"

    // 5.3.1 (Jakub 12. 12.): černé provedení – Aplikace · Domů · Předchozí · Další · Nastavení Androidu · Zpět
    // 5.4.2 (Jakub 12. 12.): všech 6 tlačítek rovnoměrně po celé šířce lišty (rozestup 128 px, bez mezery uprostřed)
    private val btn = floatArrayOf(64f, 192f, 320f, 448f, 576f, 704f)
    private val r = 44f

    init { setLayerType(LAYER_TYPE_SOFTWARE, null); reload() } // software kvůli stínům (setShadowLayer)

    /** Lišta je od 5.3.1 vždy černá (pozadí z Nastavení se už nepoužívá, pref "bg" jen čteme kvůli kompatibilitě). */
    fun reload() {
        bg = svc.getSharedPreferences("meridian_set", Context.MODE_PRIVATE).getString("bg", "kov") ?: "kov"
        invalidate()
    }

    private fun drawBg(c: Canvas, w: Float, h: Float) {
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, 0f, h, Color.rgb(0x0A, 0x0D, 0x12), Color.rgb(0x03, 0x04, 0x05), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p); p.shader = null
        // zaoblený tmavomodročerný panel (inset 8 px, poloměr 30 px)
        val pr = RectF(8f, 8f, w - 8f, h - 8f)
        p.setShadowLayer(18f, 0f, 6f, Color.argb(150, 0, 0, 0))
        p.shader = LinearGradient(0f, pr.top, 0f, pr.bottom, intArrayOf(Color.rgb(0x18, 0x20, 0x30), Color.rgb(0x0C, 0x11, 0x1A), Color.rgb(0x05, 0x07, 0x0B)), floatArrayOf(0f, .52f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(pr, 30f, 30f, p); p.shader = null; p.clearShadowLayer()
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = Color.argb(14, 255, 255, 255)
        c.drawRoundRect(RectF(pr.left + .5f, pr.top + .5f, pr.right - .5f, pr.bottom - .5f), 30f, 30f, p)
        p.color = Color.argb(26, 255, 255, 255); c.drawLine(pr.left + 30f, pr.top + 1f, pr.right - 30f, pr.top + 1f, p)
        p.style = Paint.Style.FILL
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cy = h / 2
        drawBg(c, w, h)
        val chrome = intArrayOf(0xFFECEFF2.toInt(), 0xFF7A8088.toInt(), 0xFFF7F8FA.toInt(), 0xFF5A6068.toInt(), 0xFFDCE0E4.toInt(), 0xFF7E848C.toInt(), 0xFFECEFF2.toInt())
        val stops = floatArrayOf(0f, .16f, .32f, .5f, .66f, .83f, 1f)
        btn.forEachIndexed { i, x ->
            val on = pressed == i
            // chromový rámeček se stínem
            p.style = Paint.Style.FILL; p.setShadowLayer(12f, 0f, 6f, Color.argb(190, 0, 0, 0))
            val sg = SweepGradient(x, cy, chrome, stops); sg.setLocalMatrix(Matrix().apply { setRotate(110f, x, cy) }); p.shader = sg
            c.drawCircle(x, cy, r, p); p.shader = null; p.clearShadowLayer()
            p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = Color.argb(215, 0, 0, 0); c.drawCircle(x, cy, r + .5f, p)
            // černá drážka a lesklý černý střed
            p.style = Paint.Style.FILL
            if (on) p.setShadowLayer(14f, 0f, 0f, Color.argb(120, 255, 255, 255))
            p.color = Color.rgb(2, 3, 4); c.drawCircle(x, cy, r - 5f, p); p.clearShadowLayer()
            p.shader = RadialGradient(x, cy - (r - 8) * .44f, (r - 8) * 1.1f, intArrayOf(if (on) Color.rgb(0x3C, 0x43, 0x4D) else Color.rgb(0x2C, 0x32, 0x3A), if (on) Color.rgb(0x15, 0x18, 0x1C) else Color.rgb(0x0B, 0x0D, 0x10), Color.rgb(0x04, 0x05, 0x06)), floatArrayOf(0f, .64f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(x, cy, r - 8f, p)
            p.shader = LinearGradient(0f, cy - (r - 8), 0f, cy, Color.argb(if (on) 52 else 34, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
            c.drawCircle(x, cy, r - 8f, p); p.shader = null
            // bílá ikona s jemnou září
            p.style = Paint.Style.STROKE; p.strokeWidth = 3.4f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            p.color = Color.rgb(0xF3, 0xF5, 0xF7); p.setShadowLayer(5f, 0f, 0f, Color.argb(80, 255, 255, 255))
            val g = Path()
            when (i) {
                0 -> for (dx in intArrayOf(-9, 9)) for (dy in intArrayOf(-9, 9)) g.addRoundRect(x + dx - 6, cy + dy - 6, x + dx + 6, cy + dy + 6, 3f, 3f, Path.Direction.CW) // mřížka aplikací
                1 -> { g.moveTo(x - 16, cy - 1); g.lineTo(x, cy - 15); g.lineTo(x + 16, cy - 1); g.moveTo(x - 11, cy - 5); g.lineTo(x - 11, cy + 14); g.lineTo(x + 11, cy + 14); g.lineTo(x + 11, cy - 5) }
                2 -> { g.moveTo(x - 13, cy - 13); g.lineTo(x - 13, cy + 13); g.moveTo(x + 13, cy - 13); g.lineTo(x - 6, cy); g.lineTo(x + 13, cy + 13); g.close() }
                3 -> { g.moveTo(x + 13, cy - 13); g.lineTo(x + 13, cy + 13); g.moveTo(x - 13, cy - 13); g.lineTo(x + 6, cy); g.lineTo(x - 13, cy + 13); g.close() }
                4 -> { // ozubené kolo
                    g.addCircle(x, cy, 6f, Path.Direction.CW)
                    for (a in 0 until 8) { val t = Math.toRadians(a * 45.0); val cs = Math.cos(t).toFloat(); val sn = Math.sin(t).toFloat()
                        g.moveTo(x + cs * 11, cy + sn * 11); g.lineTo(x + cs * 16, cy + sn * 16) }
                    g.addCircle(x, cy, 11f, Path.Direction.CW)
                }
                5 -> { g.moveTo(x - 4, cy - 14); g.lineTo(x - 15, cy - 4); g.lineTo(x - 4, cy + 6); g.moveTo(x - 15, cy - 4); g.lineTo(x + 6, cy - 4)
                    g.cubicTo(x + 13, cy - 4, x + 16, cy + 2, x + 16, cy + 6); g.cubicTo(x + 16, cy + 11, x + 12, cy + 15, x + 6, cy + 15); g.lineTo(x - 2, cy + 15) } // šipka zpět
            }
            c.drawPath(g, p); p.clearShadowLayer()
        }
    }

    private fun hit(x: Float, y: Float): Int {
        btn.forEachIndexed { i, bx -> val dx = x - bx; val dy = y - height / 2f; if (dx * dx + dy * dy <= (r + 4) * (r + 4)) return i }
        return -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressed = hit(e.x, e.y); downAt = e.eventTime; invalidate() }
            MotionEvent.ACTION_UP -> {
                val i = pressed; pressed = -1; invalidate()
                if (i == hit(e.x, e.y)) when (i) {
                    0 -> svc.meridian("apps")
                    1 -> if (e.eventTime - downAt > 3000) svc.off() else svc.meridian("home")
                    2 -> svc.track(false)
                    3 -> svc.track(true)
                    4 -> svc.settings()
                    5 -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                }
            }
            MotionEvent.ACTION_CANCEL -> { pressed = -1; invalidate() }
        }
        return true
    }
}
