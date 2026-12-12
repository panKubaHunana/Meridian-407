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
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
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

    /** Rádio při startu služby přístupnosti maže – Meridian si tu svou zapíše znovu. */
    fun enable(c: Context) {
        if (!allowed(c) || !wanted(c)) return
        try {
            val cr = c.contentResolver
            val list = (Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
                .split(':').filter { it.isNotBlank() }
            if (name(c) !in list) Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (list + name(c)).joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            // Lišta rádia nahoře pryč pro všechny aplikace, klimatizace dole zůstane.
            if (Settings.Global.getString(cr, "policy_control") != "immersive.status=*")
                Settings.Global.putString(cr, "policy_control", "immersive.status=*")
        } catch (e: Throwable) { }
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
    private var wall: Bitmap? = null

    // Aplikace · Domů · Předchozí · Další · Nastavení Androidu · Zpět (rozestup 128 px)
    private val btn = floatArrayOf(64f, 192f, 320f, 448f, 576f, 704f)
    private val col = intArrayOf(0xFFB07CFF.toInt(), 0xFFC9D2DD.toInt(), 0xFFFF4E8A.toInt(), 0xFFFF4E8A.toInt(), 0xFF2ED3C9.toInt(), 0xFF4FA3FF.toInt())
    private val r = 49f

    init { setLayerType(LAYER_TYPE_SOFTWARE, null); reload() } // software kvůli záři (setShadowLayer)

    /** Pozadí podle Nastavení Meridianu: kov (tapeta), grafit, černá. */
    fun reload() {
        bg = svc.getSharedPreferences("meridian_set", Context.MODE_PRIVATE).getString("bg", "kov") ?: "kov"
        if (bg == "kov" && wall == null) wall = try { svc.assets.open("web/assets/wallpaper.jpg").use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { null }
        invalidate()
    }

    private fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private fun drawBg(c: Canvas, w: Float, h: Float) {
        val img = wall
        when {
            bg == "cerna" -> { p.color = Color.BLACK; c.drawRect(0f, 0f, w, h, p) }
            bg == "kov" && img != null -> {
                // Stejné umístění jako #wall v Meridianu (inset −6 %, cover, střed) prodloužené nahoru o lištu:
                // tapeta nad oknem 768 × 710 má šířku 860 px a horní okraj 217 px nad oknem → v liště 57 px nad horou.
                val s = maxOf(860.16f / img.width, 795.2f / img.height)
                val iw = img.width * s; val ih = img.height * s
                val left = -46.08f + (860.16f - iw) / 2
                val top = BarService.HEIGHT - 42.6f + (795.2f - ih) / 2
                c.drawBitmap(img, null, RectF(left, top, left + iw, top + ih), p)
            }
            else -> { // grafit (nebo tapeta chybí)
                p.shader = RadialGradient(w / 2, h * 1.3f, w * .75f, Color.rgb(0x2A, 0x32, 0x3D), Color.rgb(0x14, 0x19, 0x20), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w, h, p); p.shader = null
            }
        }
        // jemné stmavení nahoře a světlá linka dole – lišta se odliší, ale barvou navazuje na obrazovku
        p.shader = LinearGradient(0f, 0f, 0f, h, Color.argb(70, 0, 0, 0), Color.argb(0, 0, 0, 0), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p); p.shader = null
        p.color = Color.argb(28, 255, 255, 255); c.drawRect(0f, h - 1f, w, h, p)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cy = h / 2
        p.style = Paint.Style.FILL
        drawBg(c, w, h)
        btn.forEachIndexed { i, x ->
            val k = col[i]; val on = pressed == i
            // vnější disk se stínem
            p.style = Paint.Style.FILL; p.setShadowLayer(12f, 0f, 6f, Color.argb(140, 0, 0, 0))
            p.shader = RadialGradient(x, cy - r * .2f, r, Color.rgb(0x2A, 0x2F, 0x36), Color.rgb(0x11, 0x14, 0x18), Shader.TileMode.CLAMP)
            c.drawCircle(x, cy, r, p); p.shader = null; p.clearShadowLayer()
            // svítící kroužek (inset 7 px, 3 px)
            p.style = Paint.Style.STROKE; p.strokeWidth = 3f
            p.color = alpha(k, if (on) 255 else 128); p.setShadowLayer(if (on) 18f else 8f, 0f, 0f, alpha(k, if (on) 230 else 115))
            c.drawCircle(x, cy, r - 8.5f, p); p.clearShadowLayer()
            // vnitřní disk (inset 14 px)
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(x, cy - r * .3f, r - 14, Color.rgb(0x24, 0x29, 0x2F), Color.rgb(0x0E, 0x11, 0x14), Shader.TileMode.CLAMP)
            c.drawCircle(x, cy, r - 14, p); p.shader = null
            // ikona v barvě tlačítka se září
            p.style = Paint.Style.STROKE; p.strokeWidth = 3.6f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            p.color = k; p.setShadowLayer(6f, 0f, 0f, alpha(k, 150))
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
        btn.forEachIndexed { i, bx -> val dx = x - bx; val dy = y - height / 2f; if (dx * dx + dy * dy <= (r + 14) * (r + 14)) return i }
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
