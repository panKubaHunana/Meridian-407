package cz.kuba.meridian

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

/**
 * ZKOUŠKA (po 5.2.0): vlastní horní lišta Meridianu místo lišty rádia.
 * Firmware QF dává aplikacím jen rámeček [0,160]–[768,870]; okno služby přístupnosti
 * (TYPE_ACCESSIBILITY_OVERLAY) smí kreslit i nad ním – stejně to dělá qf001-206-launcher.
 * Lišta rádia nahoře se schová přes policy_control immersive.status=*, klimatizace dole zůstane.
 * Vypnutí: podržet tlačítko Domů 3 s (nebo adb: settings put secure enabled_accessibility_services null).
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
            bar = v
            // Diagnostika zkoušky: kam lištu firmware opravdu pustil.
            v.post {
                val loc = IntArray(2); v.getLocationOnScreen(loc)
                Toast.makeText(this, "Lišta Meridianu: y=${loc[1]}, výška ${v.height} px", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Lištu Meridianu nejde zobrazit: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        bar?.let { try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(it) } catch (e: Exception) { } }
        bar = null
        super.onDestroy()
    }

    fun home() {
        try { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) } catch (e: Exception) { }
    }

    fun off() {
        Bar.disable(this)
        Toast.makeText(this, "Lišta Meridianu vypnutá, lišta rádia je zpět", Toast.LENGTH_LONG).show()
        disableSelf()
    }

    companion object { const val HEIGHT = 160 }
}

/** Zapnutí/vypnutí zkušební lišty (potřebuje WRITE_SECURE_SETTINGS z adb pm grant). */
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

/** Lišta kreslená ručně (768 × 160): Domů, Zpět, Nedávné · čas a datum · hlasitost − číslo +. */
@SuppressLint("ViewConstructor")
class BarView(private val svc: BarService) : View(svc) {
    private val audio = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blue = Color.rgb(0x3D, 0x9B, 0xFF)
    private val days = arrayOf("neděle", "pondělí", "úterý", "středa", "čtvrtek", "pátek", "sobota")
    private val months = arrayOf("ledna", "února", "března", "dubna", "května", "června", "července", "srpna", "září", "října", "listopadu", "prosince")
    private var pressed = -1
    private var downAt = 0L
    private val tick = object : Runnable { override fun run() { invalidate(); postDelayed(this, 5000) } }

    // Tlačítka: střed x, poloměr
    private val btn = listOf(70f, 180f, 290f, 568f, 698f) // domů, zpět, nedávné, hlasitost −, +
    private val r = 46f

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cy = h / 2
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, 0f, h, Color.rgb(0x0A, 0x0E, 0x14), Color.rgb(0x14, 0x1B, 0x25), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p); p.shader = null
        p.color = Color.argb(90, 0x3D, 0x9B, 0xFF); c.drawRect(0f, h - 2f, w, h, p)
        // Tlačítka
        btn.forEachIndexed { i, x ->
            p.style = Paint.Style.FILL
            p.color = if (pressed == i) Color.argb(70, 0x3D, 0x9B, 0xFF) else Color.argb(28, 255, 255, 255)
            c.drawCircle(x, cy, r, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f; p.color = Color.argb(200, 0x3D, 0x9B, 0xFF)
            c.drawCircle(x, cy, r, p)
            p.strokeWidth = 4.5f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; p.color = Color.rgb(0xE8, 0xF2, 0xFF)
            val g = Path()
            when (i) {
                0 -> { g.moveTo(x - 20, cy - 2); g.lineTo(x, cy - 20); g.lineTo(x + 20, cy - 2); g.moveTo(x - 14, cy - 6); g.lineTo(x - 14, cy + 18); g.lineTo(x + 14, cy + 18); g.lineTo(x + 14, cy - 6) }
                1 -> { g.moveTo(x + 6, cy - 18); g.lineTo(x - 12, cy); g.lineTo(x + 6, cy + 18) }
                2 -> { g.addRoundRect(x - 16, cy - 16, x + 16, cy + 16, 6f, 6f, Path.Direction.CW) }
                3 -> { g.moveTo(x - 16, cy); g.lineTo(x + 16, cy) }
                4 -> { g.moveTo(x - 16, cy); g.lineTo(x + 16, cy); g.moveTo(x, cy - 16); g.lineTo(x, cy + 16) }
            }
            c.drawPath(g, p)
        }
        // Čas a datum
        val now = java.util.Calendar.getInstance()
        p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.color = Color.WHITE
        p.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); p.textSize = 64f
        c.drawText(String.format("%d:%02d", now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE)), 429f, cy + 12, p)
        p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); p.textSize = 19f; p.color = Color.rgb(0x9A, 0xA5, 0xB2)
        c.drawText("${days[now.get(java.util.Calendar.DAY_OF_WEEK) - 1]} ${now.get(java.util.Calendar.DAY_OF_MONTH)}. ${months[now.get(java.util.Calendar.MONTH)]}", 429f, cy + 46, p)
        // Hlasitost mezi − a +
        p.color = Color.WHITE; p.textSize = 30f
        c.drawText(audio.getStreamVolume(AudioManager.STREAM_MUSIC).toString(), 633f, cy + 11, p)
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
                    0 -> if (e.eventTime - downAt > 3000) svc.off() else svc.home()
                    1 -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    2 -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                    3 -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
                    4 -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                }
            }
            MotionEvent.ACTION_CANCEL -> { pressed = -1; invalidate() }
        }
        return true
    }
}
