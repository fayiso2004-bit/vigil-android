package com.vigil.scanner

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.VibrationEffect
import android.os.Vibrator

/** Sound and haptics instead of animation. Three short designed tones (res/raw), quiet enough for a lobby. */
class Feedback(ctx: Context, volume: Int) {
    private val vib = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    private val pool: SoundPool? = try {
        SoundPool.Builder().setMaxStreams(2).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        ).build()
    } catch (e: Exception) { null }
    private val ids = HashMap<String, Int>()
    private var vol = levels(volume)

    init {
        try {
            pool?.let {
                ids["scan"] = it.load(ctx, R.raw.tone_scan, 1)
                ids["allowed"] = it.load(ctx, R.raw.tone_allowed, 1)
                ids["rejected"] = it.load(ctx, R.raw.tone_rejected, 1)
                ids["error"] = it.load(ctx, R.raw.tone_error, 1)
            }
        } catch (e: Exception) { /* no sound, haptics still work */ }
    }

    private fun levels(v: Int) = when (v) { 0 -> 0.25f; 2 -> 1.0f; else -> 0.6f }
    fun setVolume(v: Int) { vol = levels(v) }

    private fun buzz(p: LongArray) {
        try { vib?.vibrate(VibrationEffect.createWaveform(p, -1)) } catch (e: Exception) { }
    }
    private fun play(name: String) {
        try { ids[name]?.let { pool?.play(it, vol, vol, 1, 0, 1f) } } catch (e: Exception) { }
    }

    fun tick() = buzz(longArrayOf(0, 30))
    /** Short soft beep: the card was read. Not a verdict. */
    fun scanned() { buzz(longArrayOf(0, 30)); play("scan") }
    fun allowed() { buzz(longArrayOf(0, 40)); play("allowed") }
    fun rejected() { buzz(longArrayOf(0, 140, 90, 140)); play("rejected") }
    fun error() { buzz(longArrayOf(0, 450)); play("error") }
    fun preview(name: String) { play(name) }
    fun release() { try { pool?.release() } catch (e: Exception) { } }
}
