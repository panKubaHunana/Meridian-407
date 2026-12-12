package cz.kuba.meridian

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * 4.8.0: Služba přístupu k oznámením – Android díky ní dovolí Meridianu číst běžící přehrávač
 * (YouTube Music, rádio, Spotify…) a ovládat ho. Obsah oznámení Meridian nečte. Převzato z Dashe (Media.kt).
 * Povoluje se jednou v Nastavení Androidu → Přístup k oznámením → Meridian.
 */
class MediaListener : NotificationListenerService()

/** Právě hrající hudba a její ovládání; změny posílá do Meridianu jako "media". */
object NowPlaying {
    @Volatile var sink: ((String) -> Unit)? = null
    private const val YTM = "com.google.android.apps.youtube.music"
    private var manager: MediaSessionManager? = null
    private var component: ComponentName? = null
    private var controller: MediaController? = null
    private var listening = false
    private var allowed = false
    private var artKey: Any? = null
    private var artB64 = ""
    private var last = ""

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list) }
    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        // 4.8.1: když vybraný přehrávač přestane hrát, podívat se, jestli nehraje jiný (seznam relací se nemusí změnit)
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (state?.state != PlaybackState.STATE_PLAYING) repick() else publish()
        }
        override fun onSessionDestroyed() { controller = null; publish() }
    }

    /** Volá se při každém návratu do Meridianu: přístup mohl být mezitím povolen. */
    @Synchronized
    fun refresh(context: Context) {
        val app = context.applicationContext
        val m = manager ?: (app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager).also { manager = it } ?: return
        val c = component ?: ComponentName(app, MediaListener::class.java).also { component = it }
        try {
            if (!listening) { m.addOnActiveSessionsChangedListener(sessionsChanged, c); listening = true }
            allowed = true
            pick(m.getActiveSessions(c))
        } catch (e: SecurityException) {
            listening = false; allowed = false; publish()
        } catch (e: Exception) { publish() }
    }

    private fun repick() {
        val m = manager; val c = component
        if (m == null || c == null || !allowed) { publish(); return }
        try { pick(m.getActiveSessions(c)) } catch (e: Exception) { publish() }
    }

    private fun pick(list: List<MediaController>?) {
        // Přednost má YouTube Music; když hraje jiná aplikace a YouTube Music ne, ukáže se ta, co hraje.
        val ytm = list?.firstOrNull { it.packageName == YTM }
        val best = if (ytm?.playbackState?.state == PlaybackState.STATE_PLAYING) ytm
            else list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: ytm ?: list?.firstOrNull()
        if (best?.sessionToken != controller?.sessionToken) {
            try { controller?.unregisterCallback(callback) } catch (e: Exception) { }
            controller = best
            try { best?.registerCallback(callback) } catch (e: Exception) { }
        }
        publish()
    }

    private fun art(meta: MediaMetadata?): String {
        val bmp: Bitmap = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON) ?: return ""
        if (bmp === artKey) return artB64
        artKey = bmp
        artB64 = try {
            val side = 240
            val s = if (bmp.width > side) Bitmap.createScaledBitmap(bmp, side, (side * bmp.height / bmp.width.coerceAtLeast(1)).coerceAtLeast(1), true) else bmp
            val out = ByteArrayOutputStream(); s.compress(Bitmap.CompressFormat.JPEG, 80, out)
            "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) { "" }
        return artB64
    }

    /** [live] = poloha přepočtená na tuto chvíli a čas Date.now() pro stránku; bez [live] klíč pro „změnilo se něco?“. */
    @Synchronized
    fun json(live: Boolean = true): String {
        val c = controller; val meta = c?.metadata; val st = c?.playbackState
        val o = JSONObject().put("allowed", allowed).put("session", c != null)
        if (c != null) {
            o.put("pkg", c.packageName)
                .put("title", meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "")
                .put("artist", meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "")
                .put("album", meta?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "")
                .put("dur", meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
                .put("playing", st?.state == PlaybackState.STATE_PLAYING)
                .put("pos", pos(st, live)).put("posAt", if (live) System.currentTimeMillis() else st?.lastPositionUpdateTime ?: 0L)
                .put("speed", st?.playbackSpeed?.toDouble() ?: 1.0)
                .put("art", art(meta))
        }
        return o.toString()
    }

    // PlaybackState.position platí k lastPositionUpdateTime (hodiny elapsedRealtime) – stránka počítá s Date.now(),
    // proto se poloha posune na „teď“ už tady.
    private fun pos(st: PlaybackState?, live: Boolean): Long {
        val p0 = st?.position ?: return 0L
        if (!live || st.state != PlaybackState.STATE_PLAYING || st.lastPositionUpdateTime <= 0L) return p0
        val dt = android.os.SystemClock.elapsedRealtime() - st.lastPositionUpdateTime
        return (p0 + dt * st.playbackSpeed).toLong().coerceAtLeast(0L)
    }

    private fun publish() {
        val k = json(false)
        if (k == last) return
        last = k
        sink?.invoke(json(true))
    }

    /** 5.3.0: je k dispozici přehrávač z oznámení (horní lišta pak přepíná skladby přes něj). */
    fun active() = controller != null

    fun command(cmd: String) {
        val c = controller ?: return
        try {
            when (cmd) {
                "play" -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
                "next" -> c.transportControls.skipToNext()
                "prev" -> c.transportControls.skipToPrevious()
            }
        } catch (e: Exception) { }
    }
}
