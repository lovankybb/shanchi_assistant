package com.shanchi.assistant.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.util.Log

internal data class VoiceAudioCapture(
    val audioRecord: AudioRecord,
    val noiseSuppressor: NoiseSuppressor?
)

internal object AudioInputHelper {

    @SuppressLint("MissingPermission")
    fun createVoiceAudioRecord(
        sampleRateHz: Int,
        chunkSamples: Int,
        tag: String
    ): VoiceAudioCapture? {
        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes == AudioRecord.ERROR || minBufBytes == AudioRecord.ERROR_BAD_VALUE) {
            return null
        }

        val bufferSizeBytes = maxOf(minBufBytes, chunkSamples * 2 * 4)
        val sources = intArrayOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        )

        for (source in sources) {
            val record = runCatching {
                AudioRecord(
                    source,
                    sampleRateHz,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSizeBytes
                )
            }.getOrNull() ?: continue

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { record.release() }
                continue
            }

            val suppressor = attachNoiseSuppressor(record, tag)
            val started = runCatching {
                record.startRecording()
                record.recordingState == AudioRecord.RECORDSTATE_RECORDING
            }.getOrDefault(false)

            if (started) {
                Log.i(
                    tag,
                    "AudioRecord started: source=$source, sr=$sampleRateHz, ns=${suppressor != null}"
                )
                return VoiceAudioCapture(audioRecord = record, noiseSuppressor = suppressor)
            }

            runCatching { suppressor?.release() }
            runCatching { record.stop() }
            runCatching { record.release() }
        }

        return null
    }

    fun stopAndRelease(capture: VoiceAudioCapture?) {
        if (capture == null) return
        runCatching { capture.noiseSuppressor?.release() }
        runCatching { capture.audioRecord.stop() }
        runCatching { capture.audioRecord.release() }
    }

    private fun attachNoiseSuppressor(record: AudioRecord, tag: String): NoiseSuppressor? {
        val available = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)
        if (!available) return null
        return runCatching {
            NoiseSuppressor.create(record.audioSessionId)?.apply {
                enabled = true
            }
        }.onFailure { err ->
            Log.w(tag, "Unable to enable NoiseSuppressor: ${err.message}")
        }.getOrNull()
    }
}
