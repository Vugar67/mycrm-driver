package center.mycrm.driver.duty

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import center.mycrm.driver.R

/**
 * v1.13: the alarm. Plays res/raw/giver (the ringtone Vugar chose) on the ALARM stream — it sounds through the silent /
 * vibrate profile and through most "do not disturb" setups, like an alarm clock — for at most [maxMs] or until [stop].
 * One ring at a time; the record in the database decides WHEN to ring (CallRules.ringDue), this only makes the noise.
 */
object Ringer {

    @Volatile private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var stopRunnable: Runnable? = null
    /** Called (on the main thread) when a ring ends by itself or by stop() — CallMonitor re-posts the notification without "ringing". */
    @Volatile var onEnded: (() -> Unit)? = null
    /** The ALARM volume before we raised it (null = we did not touch it). Restored in stop(). */
    private var savedAlarmVolume: Int? = null
    private var audio: AudioManager? = null

    val isRinging: Boolean get() = player != null

    /** ALARM volume as a percentage of the maximum. */
    fun alarmVolumePercent(context: Context): Int {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
        return am.getStreamVolume(AudioManager.STREAM_ALARM) * 100 / max
    }

    /** Alarm clocks do this too: a ring at volume 0 is no ring. Raised to ≥ 70 % for the ring, put back after. */
    private fun raiseVolume(ctx: Context) {
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audio = am
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val cur = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val want = (max * 7 + 9) / 10
            if (cur < want) {
                savedAlarmVolume = cur
                am.setStreamVolume(AudioManager.STREAM_ALARM, want, 0)
            }
        } catch (_: Exception) { }
    }

    private fun restoreVolume() {
        val v = savedAlarmVolume ?: return
        savedAlarmVolume = null
        try { audio?.setStreamVolume(AudioManager.STREAM_ALARM, v, 0) } catch (_: Exception) { }
    }

    private val alarmAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    /** Starts the ringtone (if not already ringing). Returns false when the sound could not start (no file / codec). */
    @Synchronized
    fun start(context: Context, maxMs: Long): Boolean {
        if (player != null) return true
        val ctx = context.applicationContext
        raiseVolume(ctx)
        val mp = try {
            MediaPlayer().apply {
                setAudioAttributes(alarmAttrs)
                val afd = ctx.resources.openRawResourceFd(R.raw.giver) ?: throw IllegalStateException("no ringtone")
                afd.use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }
                isLooping = true
                setOnErrorListener { _, _, _ -> stop(); true }
                prepare()
                start()
            }
        } catch (_: Exception) {
            null
        }
        player = mp
        vibrate(ctx, true)
        stopRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { stop() }
        stopRunnable = r
        handler.postDelayed(r, maxMs)
        return mp != null
    }

    @Synchronized
    fun stop() {
        stopRunnable?.let { handler.removeCallbacks(it) }
        stopRunnable = null
        val mp = player ?: run { vibCancel(); restoreVolume(); return }
        player = null
        try { if (mp.isPlaying) mp.stop() } catch (_: Exception) { }
        try { mp.release() } catch (_: Exception) { }
        vibCancel()
        restoreVolume()
        onEnded?.let { cb -> handler.post { try { cb() } catch (_: Exception) { } } }
    }

    /** A short attention signal (the dispatcher cancelled the pickup after the driver said he is coming) — not the ringtone. */
    fun shortSignal(context: Context) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1200)
            handler.postDelayed({ try { tg.release() } catch (_: Exception) { } }, 1600)
        } catch (_: Exception) { }
        val ctx = context.applicationContext
        vibrate(ctx, false)
    }

    private var vib: Vibrator? = null

    @Suppress("DEPRECATION")
    private fun vibrator(ctx: Context): Vibrator? {
        vib?.let { return it }
        val v: Vibrator? = try {
            if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            else ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        } catch (_: Exception) { null }
        vib = v
        return v
    }

    @Suppress("DEPRECATION")
    private fun vibrate(ctx: Context, repeat: Boolean) {
        val v = vibrator(ctx) ?: return
        try {
            val pattern = if (repeat) longArrayOf(0, 700, 400, 700, 1200) else longArrayOf(0, 300, 200, 300)
            v.vibrate(VibrationEffect.createWaveform(pattern, if (repeat) 0 else -1), alarmAttrs)
        } catch (_: Exception) { }
    }

    private fun vibCancel() {
        try { vib?.cancel() } catch (_: Exception) { }
    }
}
