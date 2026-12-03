package org.opensource.turnback.tracking

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import org.opensource.turnback.data.ActivityType

/**
 * Activity-specific turn-back alarm.
 *
 * - Cycling: pauses media playback first so the tone is heard over headphones.
 * - Everything except walking/hiking: an alarm tone on the alarm stream.
 * - Always (when enabled): a double-pulse vibration.
 */
object TurnBackAlert {
    private const val TONE_DURATION_MS = 3500
    private val PATTERN = longArrayOf(0, 350, 150, 350)

    fun fire(context: Context, activity: ActivityType, audio: Boolean, haptics: Boolean, autoPauseMusic: Boolean) {
        if (activity.isCycling && autoPauseMusic) {
            runCatching {
                val audioManager = context.getSystemService(AudioManager::class.java)
                audioManager?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                audioManager?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            }
        }

        if (audio && !activity.isWalking) {
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_ALARM, 95)
                tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, TONE_DURATION_MS)
                Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, TONE_DURATION_MS + 250L)
            }
        }

        if (haptics) {
            runCatching { vibrator(context)?.vibrate(VibrationEffect.createWaveform(PATTERN, -1)) }
        }
    }

    private fun vibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
}
