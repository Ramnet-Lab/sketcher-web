package bg.smartsketcher.kids.ui

import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lightweight, zero-asset kid-friendly audio feedback using Android ToneGenerator.
 * Plays a gentle chime when advancing steps and a joyful ascending chime on the final step.
 */
class SoundFeedback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile var enabled: Boolean = true

    fun playStepChime() {
        if (!enabled) return
        scope.launch {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 65)
                try {
                    tg.startTone(ToneGenerator.TONE_PROP_ACK, 110)
                    delay(140)
                } finally {
                    tg.release()
                }
            }
        }
    }

    fun playWheelTick() {
        if (!enabled) return
        scope.launch {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 50)
                try {
                    tg.startTone(ToneGenerator.TONE_PROP_BEEP, 35)
                    delay(55)
                } finally {
                    tg.release()
                }
            }
        }
    }

    fun playCelebration() {
        if (!enabled) return
        scope.launch {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
                try {
                    tg.startTone(ToneGenerator.TONE_DTMF_1, 110)
                    delay(130)
                    tg.startTone(ToneGenerator.TONE_DTMF_5, 110)
                    delay(130)
                    tg.startTone(ToneGenerator.TONE_DTMF_9, 130)
                    delay(150)
                    tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 220)
                    delay(260)
                } finally {
                    tg.release()
                }
            }
        }
    }
}
