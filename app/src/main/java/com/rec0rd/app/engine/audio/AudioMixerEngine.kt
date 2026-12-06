package com.rec0rd.app.engine.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class AudioMode {
    INTERNAL_AND_MIC,
    INTERNAL_ONLY,
    MIC_ONLY,
    MUTE
}

enum class VoiceEffect {
    NORMAL,
    CAT_HIGH,
    DEEP_BASS,
    ROBOT
}

class AudioMixerEngine(
    private val mediaProjection: MediaProjection,
    private val audioMode: AudioMode,
    private val voiceEffect: VoiceEffect = VoiceEffect.NORMAL,
    private val onMicAmplitude: (Float) -> Unit = {},
    private val onPcmDataReady: (ByteArray, Int) -> Unit
) {
    private var internalRecord: AudioRecord? = null
    private var micRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var captureThread: Thread? = null
    private var robotPhase = 0.0

    @Volatile
    private var isRunning = false

    companion object {
        const val SAMPLE_RATE = 44100
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (audioMode == AudioMode.MUTE) return

        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val bufferSize = max(minBufferSize * 2, 4096)

        val format = AudioFormat.Builder()
            .setEncoding(AUDIO_FORMAT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(CHANNEL_CONFIG)
            .build()

        if (audioMode == AudioMode.INTERNAL_AND_MIC || audioMode == AudioMode.INTERNAL_ONLY) {
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            internalRecord = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .build()
        }

        if (audioMode == AudioMode.INTERNAL_AND_MIC || audioMode == AudioMode.MIC_ONLY) {
            micRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )

            micRecord?.audioSessionId?.let { sessionId ->
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply {
                        enabled = true
                    }
                }
            }
        }

        isRunning = true
        internalRecord?.startRecording()
        micRecord?.startRecording()

        captureThread = Thread {
            val internalBuf = ByteArray(2048)
            val micBuf = ByteArray(2048)
            val fxMicBuf = ByteArray(2048)
            val mixedBuf = ByteArray(2048)

            while (isRunning) {
                val readInternal = internalRecord?.read(internalBuf, 0, internalBuf.size) ?: 0
                val readMic = micRecord?.read(micBuf, 0, micBuf.size) ?: 0

                if (readMic > 0) {
                    val amp = calculateAmplitude(micBuf, readMic)
                    onMicAmplitude(amp)
                    applyVoiceEffect(micBuf, fxMicBuf, readMic)
                } else {
                    onMicAmplitude(0f)
                }

                when (audioMode) {
                    AudioMode.INTERNAL_ONLY -> {
                        if (readInternal > 0) onPcmDataReady(internalBuf, readInternal)
                    }
                    AudioMode.MIC_ONLY -> {
                        if (readMic > 0) onPcmDataReady(fxMicBuf, readMic)
                    }
                    AudioMode.INTERNAL_AND_MIC -> {
                        val validBytes = max(readInternal, readMic)
                        if (validBytes > 0) {
                            mixPcm16(
                                internalBuf,
                                if (readInternal > 0) readInternal else 0,
                                fxMicBuf,
                                if (readMic > 0) readMic else 0,
                                mixedBuf,
                                validBytes
                            )
                            onPcmDataReady(mixedBuf, validBytes)
                        }
                    }
                    AudioMode.MUTE -> Unit
                }
            }
        }.apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun calculateAmplitude(buf: ByteArray, length: Int): Float {
        var maxVal = 0
        var i = 0
        while (i + 1 < length) {
            val sample = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt()
            val absSample = abs(sample)
            if (absSample > maxVal) maxVal = absSample
            i += 2
        }
        return min(1f, maxVal / 12000f)
    }

    private fun applyVoiceEffect(inBuf: ByteArray, outBuf: ByteArray, length: Int) {
        if (voiceEffect == VoiceEffect.NORMAL) {
            System.arraycopy(inBuf, 0, outBuf, 0, length)
            return
        }
        val sampleCount = length / 2
        val pitchRatio = when (voiceEffect) {
            VoiceEffect.CAT_HIGH -> 1.45f
            VoiceEffect.DEEP_BASS -> 0.72f
            else -> 1.0f
        }

        for (idx in 0 until sampleCount) {
            val srcIdx = if (voiceEffect == VoiceEffect.ROBOT) {
                idx
            } else {
                ((idx * pitchRatio).toInt()) % max(1, sampleCount)
            }
            val bytePos = srcIdx * 2
            var sample = ((inBuf[bytePos + 1].toInt() shl 8) or (inBuf[bytePos].toInt() and 0xFF)).toShort().toInt()

            if (voiceEffect == VoiceEffect.ROBOT) {
                val mod = sin(robotPhase)
                robotPhase += 0.08
                if (robotPhase > 6.28318) robotPhase -= 6.28318
                sample = (sample * mod).toInt()
            }

            val clamped = max(-32768, min(32767, sample))
            outBuf[idx * 2] = (clamped and 0xFF).toByte()
            outBuf[idx * 2 + 1] = ((clamped shr 8) and 0xFF).toByte()
        }
    }

    private fun mixPcm16(
        bufA: ByteArray,
        lenA: Int,
        bufB: ByteArray,
        lenB: Int,
        outBuf: ByteArray,
        length: Int
    ) {
        var i = 0
        while (i + 1 < length) {
            val sampleA = if (i + 1 < lenA) {
                ((bufA[i + 1].toInt() shl 8) or (bufA[i].toInt() and 0xFF)).toShort().toInt()
            } else 0

            val sampleB = if (i + 1 < lenB) {
                ((bufB[i + 1].toInt() shl 8) or (bufB[i].toInt() and 0xFF)).toShort().toInt()
            } else 0

            val mixed = max(-32768, min(32767, sampleA + sampleB))
            outBuf[i] = (mixed and 0xFF).toByte()
            outBuf[i + 1] = ((mixed shr 8) and 0xFF).toByte()
            i += 2
        }
    }

    fun stop() {
        isRunning = false
        try {
            captureThread?.join(500)
        } catch (_: Exception) {}

        try {
            noiseSuppressor?.release()
            internalRecord?.stop()
            internalRecord?.release()
            micRecord?.stop()
            micRecord?.release()
        } catch (_: Exception) {}

        noiseSuppressor = null
        internalRecord = null
        micRecord = null
    }
}
