package com.shanchi.assistant.voice.wakeword

import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.delay

class WakeWordBeepPlayer {

    suspend fun playWakeBeep() {
        var toneGenerator: ToneGenerator? = null
        try {
            val started = runCatching {
                ToneGenerator(AudioManager.STREAM_NOTIFICATION, BEEP_VOLUME).also { generator ->
                    toneGenerator = generator
                    generator.startTone(ToneGenerator.TONE_PROP_BEEP, BEEP_DURATION_MS)
                }
            }.isSuccess
            if (started) {
                delay(POST_BEEP_DELAY_MS)
            }
        } finally {
            runCatching { toneGenerator?.stopTone() }
            runCatching { toneGenerator?.release() }
        }
    }

    companion object {
        private const val BEEP_VOLUME = 85
        private const val BEEP_DURATION_MS = 120
        private const val POST_BEEP_DELAY_MS = 220L
    }
}
