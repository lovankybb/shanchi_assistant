package com.shanchi.assistant.voice.wakeword

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.SoundPool
import android.media.ToneGenerator
import androidx.annotation.RawRes
import com.shanchi.assistant.R
import com.shanchi.assistant.core.model.BubbleStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

class WakeWordBeepPlayer(private val context: Context) {

    private val soundPool: SoundPool?
    private val soundIds = ConcurrentHashMap<BubbleStyle, Int>()
    private val loadedSoundIds = ConcurrentHashMap.newKeySet<Int>()

    init {
        soundPool = runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(attrs)
                .build()
                .apply {
                    setOnLoadCompleteListener { _, sampleId, status ->
                        if (status == 0) {
                            loadedSoundIds.add(sampleId)
                        }
                    }
                    BubbleStyle.entries.forEach { style ->
                        val resId = rawResForStyle(style) ?: return@forEach
                        val id = load(context, resId, 1)
                        if (id > 0) {
                            soundIds[style] = id
                        }
                    }
                }
        }.getOrNull()
    }

    suspend fun playWakeBeep(style: BubbleStyle = BubbleStyle.CORGI) {
        val rawRes = rawResForStyle(style)
        if (rawRes != null) {
            if (playPreloadedSound(style)) {
                return
            }
            if (playMascotSoundFallback(rawRes)) {
                delay(POST_MASCOT_DELAY_MS)
                return
            }
        }
        playToneBeep()
    }

    private suspend fun playPreloadedSound(style: BubbleStyle): Boolean {
        val pool = soundPool ?: return false
        val soundId = soundIds[style] ?: return false
        if (!loadedSoundIds.contains(soundId)) return false
        val streamId = pool.play(soundId, 0.88f, 0.88f, 1, 0, 1.0f)
        if (streamId == 0) return false
        delay(durationMsForStyle(style) + POST_MASCOT_DELAY_MS)
        return true
    }

    @RawRes
    private fun rawResForStyle(style: BubbleStyle): Int? = when (style) {
        BubbleStyle.CORGI -> R.raw.wake_corgi
        BubbleStyle.PENGUIN -> R.raw.wake_penguin
        BubbleStyle.RABBIT -> R.raw.wake_rabbit
        BubbleStyle.IGUANA -> R.raw.wake_iguana
        BubbleStyle.SIRI_ORB -> null
    }

    private fun durationMsForStyle(style: BubbleStyle): Long = when (style) {
        BubbleStyle.CORGI -> 360L
        BubbleStyle.PENGUIN, BubbleStyle.RABBIT, BubbleStyle.IGUANA -> 350L
        BubbleStyle.SIRI_ORB -> 140L
    }

    private suspend fun playMascotSoundFallback(@RawRes resId: Int): Boolean =
        withContext(Dispatchers.Main) {
            var player: MediaPlayer? = null
            try {
                val afd = context.resources.openRawResourceFd(resId) ?: return@withContext false
                val createdPlayer = MediaPlayer().also { player = it }
                createdPlayer.apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    try {
                        setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                    } finally {
                        afd.close()
                    }
                    prepare()
                }
                val completedWithoutError = withTimeoutOrNull(MASCOT_SOUND_TIMEOUT_MS) {
                    suspendCancellableCoroutine { cont ->
                        createdPlayer.setOnCompletionListener {
                            if (cont.isActive) cont.resume(true)
                        }
                        createdPlayer.setOnErrorListener { _, _, _ ->
                            if (cont.isActive) cont.resume(false)
                            true
                        }
                        cont.invokeOnCancellation {
                            runCatching {
                                if (createdPlayer.isPlaying) createdPlayer.stop()
                            }
                        }
                        createdPlayer.start()
                    }
                }
                completedWithoutError != false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            } finally {
                runCatching { player?.setOnCompletionListener(null) }
                runCatching { player?.setOnErrorListener(null) }
                runCatching { player?.release() }
            }
        }

    private suspend fun playToneBeep() {
        var toneGenerator: ToneGenerator? = null
        try {
            val started = runCatching {
                ToneGenerator(AudioManager.STREAM_MUSIC, BEEP_VOLUME).also { generator ->
                    toneGenerator = generator
                    generator.startTone(ToneGenerator.TONE_PROP_BEEP, BEEP_DURATION_MS)
                }
            }.isSuccess || runCatching {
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
        private const val BEEP_VOLUME = 75
        private const val BEEP_DURATION_MS = 110
        private const val POST_BEEP_DELAY_MS = 140L
        private const val POST_MASCOT_DELAY_MS = 35L
        private const val MASCOT_SOUND_TIMEOUT_MS = 850L
    }
}
