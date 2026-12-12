package cz.kuba.meridian

import android.content.Intent
import android.telecom.Call
import android.telecom.InCallService
import android.telecom.VideoProfile

/**
 * 5.4.1: obrazovka hovoru Meridianu pro hovory přes SIM rádia (bod E2 z kontroly v autě 12. 12. 2026).
 * Rádio v sobě nemá funkční obrazovku hovoru Androidu – při volání zůstala černá obrazovka a hovor nešel ukončit.
 * Když Jakub nastaví Meridian jako aplikaci pro hovory (Nastavení › Chování aplikace › Telefon), Android posílá
 * každý hovor sem: Meridian se dá dopředu a ukáže lištu hovoru (číslo, délka, červené sluchátko, u příchozího zelené).
 */
class CallService : InCallService() {
    private val cb = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) = report()
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        call.registerCallback(cb)
        current = call
        report()
        try {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (e: Throwable) { }
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        call.unregisterCallback(cb)
        if (current === call) current = calls.lastOrNull { it !== call }
        report()
    }

    override fun onDestroy() { current = null; report(); super.onDestroy() }

    private fun report() {
        val c = current
        val st = when (c?.state) {
            null, Call.STATE_DISCONNECTED -> "idle"
            Call.STATE_RINGING -> "ring"
            Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT -> "dial"
            Call.STATE_HOLDING -> "hold"
            else -> "off"
        }
        val t = if (st == "off" || st == "hold") (c?.details?.connectTimeMillis ?: 0L).takeIf { it > 0 } ?: System.currentTimeMillis() else 0L
        val num = try { c?.details?.handle?.schemeSpecificPart ?: "" } catch (e: Throwable) { "" }
        Phone.fromService(st, t, num)
    }

    companion object {
        @Volatile var current: Call? = null

        /** Ukončí (nebo odmítne) hovor. */
        fun end(): Boolean {
            val c = current ?: return false
            return try { if (c.state == Call.STATE_RINGING) c.reject(false, null) else c.disconnect(); true } catch (e: Throwable) { false }
        }

        /** Tónová volba během hovoru (klávesnice Meridianu). */
        fun dtmf(ch: Char): Boolean {
            val c = current ?: return false
            return try {
                c.playDtmfTone(ch)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ try { c.stopDtmfTone() } catch (e: Throwable) { } }, 180)
                true
            } catch (e: Throwable) { false }
        }

        /** Přijme příchozí hovor. */
        fun answer(): Boolean {
            val c = current ?: return false
            return try { c.answer(VideoProfile.STATE_AUDIO_ONLY); true } catch (e: Throwable) { false }
        }
    }
}
