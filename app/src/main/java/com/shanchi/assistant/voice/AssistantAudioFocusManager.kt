package com.shanchi.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log

/**
 * Coordinates transient exclusive audio focus so active media/audio apps pause
 * when the assistant is summoned and resume once the command session completes.
 *
 * If an app ignores AudioFocus (`isMusicActive` stays true), temporarily mutes
 * `STREAM_MUSIC` silently during the listening window and restores the prior
 * volume immediately once listening finishes or the session ends.
 */
class AssistantAudioFocusManager(context: Context) {

    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val lock = Any()
    private var activeFocusRequest: AudioFocusRequest? = null
    private var savedMusicVolume: Int? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
            synchronized(lock) {
                activeFocusRequest = null
            }
        }
    }

    fun acquire(): Boolean = synchronized(lock) {
        if (activeFocusRequest != null) return true

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()

        val result = runCatching { audioManager.requestAudioFocus(request) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            activeFocusRequest = request
            Log.i(TAG, "Acquired transient exclusive audio focus")
            true
        } else {
            Log.w(TAG, "Failed to acquire audio focus (result=$result)")
            false
        }
    }

    /**
     * Fallback for apps (browsers, games, short-video players) that ignore AudioFocus:
     * silently saves & mutes `STREAM_MUSIC` while Shanchi listens for the command.
     */
    fun muteStubbornMediaIfNeeded() = synchronized(lock) {
        if (savedMusicVolume != null) return@synchronized
        val musicActive = runCatching { audioManager.isMusicActive }.getOrDefault(false)
        if (!musicActive || audioManager.isVolumeFixed) return@synchronized

        val currentVol = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(0)
        if (currentVol <= 0) return@synchronized

        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            savedMusicVolume = currentVol
            Log.i(TAG, "Media ignored AudioFocus; temporarily muted STREAM_MUSIC (saved=$currentVol)")
        }.onFailure { err ->
            Log.w(TAG, "Unable to temporarily mute STREAM_MUSIC", err)
        }
    }

    fun restoreStubbornMediaIfMuted() {
        val volToRestore: Int? = synchronized(lock) {
            savedMusicVolume.also { savedMusicVolume = null }
        }
        if (volToRestore != null) {
            runCatching {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volToRestore, 0)
                Log.i(TAG, "Restored STREAM_MUSIC volume to $volToRestore")
            }.onFailure { err ->
                Log.w(TAG, "Failed to restore STREAM_MUSIC volume", err)
            }
        }
    }

    fun release() {
        restoreStubbornMediaIfMuted()
        val toAbandon: AudioFocusRequest? = synchronized(lock) {
            activeFocusRequest.also { activeFocusRequest = null }
        }
        if (toAbandon != null) {
            runCatching { audioManager.abandonAudioFocusRequest(toAbandon) }
                .onSuccess { res -> Log.i(TAG, "Abandoned audio focus (result=$res)") }
                .onFailure { err -> Log.w(TAG, "Failed to abandon audio focus", err) }
        }
    }

    companion object {
        private const val TAG = "ShanchiAudioFocus"
    }
}
