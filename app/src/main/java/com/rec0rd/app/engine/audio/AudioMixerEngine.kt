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

    private val ringSize = 8192
    private val ringBuffer = ShortArray(ringSize)
    private var writePos = 0
    private var readPosA = 0.0
    private var readPosB = 2048.0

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
            try {
                val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()

                val rec = AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(captureConfig)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .build()

                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    internalRecord = rec
                } else {
                    rec.release()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        if (audioMode == AudioMode.INTERNAL_AND_MIC || audioMode == AudioMode.MIC_ONLY) {
            try {
                // Gunakan MIC standar agar sistem tidak membisukan audio internal
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    bufferSize
                )

                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    micRecord = rec
                    if (NoiseSuppressor.isAvailable()) {
                        noiseSuppressor = NoiseSuppressor.create(rec.audioSessionId)?.apply {
                            enabled = true
                        }
                    }
                } else {
                    rec.release()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        isRunning = true
        try { internalRecord?.startRecording() } catch (_: Exception) {}
        try { micRecord?.startRecording() } catch (_: Exception) {}

        captureThread = Thread {
            val chunkSize = 2048
            val internalBuf = ByteArray(chunkSize)
            val micBuf = ByteArray(chunkSize)
            val fxMicBuf = ByteArray(chunkSize)
            val mixedBuf = ByteArray(chunkSize)
            val zeroBuf = ByteArray(chunkSize)

            while (isRunning) {
                val readInternal = if (internalRecord != null) {
                    internalRecord?.read(internalBuf, 0, chunkSize) ?: -1
                } else -1

                val readMic = if (micRecord != null) {
                    micRecord?.read(micBuf, 0, chunkSize) ?: -1
                } else -1

                val validInternal = if (readInternal > 0) readInternal else 0
                val validMic = if (readMic > 0) readMic else 0

                if (validMic > 0) {
                    val amp = calculateAmplitude(micBuf, validMic)
                    onMicAmplitude(amp)
                    applySmoothVoiceEffect(micBuf, fxMicBuf, validMic)
                } else {
                    onMicAmplitude(0f)
                }

                // Jika kedua sumber belum menghasilkan data pada siklus ini, tidur singkat agar timing tetap stabil
                if (validInternal == 0 && validMic == 0) {
                    try { Thread.sleep(10) } catch (_: InterruptedException) {}
                    onPcmDataReady(zeroBuf, chunkSize)
                    continue
                }

                when (audioMode) {
                    AudioMode.INTERNAL_ONLY -> {
                        if (validInternal > 0) {
                            onPcmDataReady(internalBuf, validInternal)
                        } else {
                            onPcmDataReady(zeroBuf, chunkSize)
                        }
                    }
                    AudioMode.MIC_ONLY -> {
                        if (validMic > 0) {
                            onPcmDataReady(fxMicBuf, validMic)
                        } else {
                            onPcmDataReady(zeroBuf, chunkSize)
                        }
                    }
                    AudioMode.INTERNAL_AND_MIC -> {
                        val outLen = max(validInternal, validMic)
                        mixPcm16(
                            internalBuf,
                            validInternal,
                            fxMicBuf,
                            validMic,
                            mixedBuf,
                            outLen
                        )
                        onPcmDataReady(mixedBuf, outLen)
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
        return min(1f, maxVal / 9000f)
    }

    private fun applySmoothVoiceEffect(inBuf: ByteArray, outBuf: ByteArray, length: Int) {
        if (voiceEffect == VoiceEffect.NORMAL) {
            System.arraycopy(inBuf, 0, outBuf, 0, length)
            return
        }

        val sampleCount = length / 2
        if (voiceEffect == VoiceEffect.ROBOT) {
            for (idx in 0 until sampleCount) {
                val bytePos = idx * 2
                val sample = ((inBuf[bytePos + 1].toInt() shl 8) or (inBuf[bytePos].toInt() and 0xFF)).toShort().toInt()
                val mod = sin(robotPhase)
                robotPhase += 0.09
                if (robotPhase > 6.28318) robotPhase -= 6.28318
                val processed = max(-32768, min(32767, (sample * mod * 1.15).toInt()))
                outBuf[bytePos] = (processed and 0xFF).toByte()
                outBuf[bytePos + 1] = ((processed shr 8) and 0xFF).toByte()
            }
            return
        }

        // Granular dual-head ring buffer pitch shifter (halus tanpa klik)
        val pitchFactor = if (voiceEffect == VoiceEffect.CAT_HIGH) 1.38 else 0.75
        val windowLen = 2048.0

        for (idx in 0 until sampleCount) {
            val bytePos = idx * 2
            val sample = ((inBuf[bytePos + 1].toInt() shl 8) or (inBuf[bytePos].toInt() and 0xFF)).toShort()
            ringBuffer[writePos] = sample

            val distA = ((writePos - readPosA) + ringSize) % ringSize
            val weightA = sin(Math.PI * min(windowLen, distA) / windowLen)
            val valA = readInterpolated(readPosA)

            val distB = ((writePos - readPosB) + ringSize) % ringSize
            val weightB = sin(Math.PI * min(windowLen, distB) / windowLen)
            val valB = readInterpolated(readPosB)

            val wSum = max(0.001, weightA + weightB)
            val blended = ((valA * weightA + valB * weightB) / wSum).toInt()
            val clamped = max(-32768, min(32767, blended))

            outBuf[bytePos] = (clamped and 0xFF).toByte()
            outBuf[bytePos + 1] = ((clamped shr 8) and 0xFF).toByte()

            writePos = (writePos + 1) % ringSize
            readPosA = (readPosA + pitchFactor) % ringSize
            readPosB = (readPosB + pitchFactor) % ringSize
        }
    }

    private fun readInterpolated(pos: Double): Double {
        val idx0 = pos.toInt() % ringSize
        val idx1 = (idx0 + 1) % ringSize
        val frac = pos - pos.toInt()
        return ringBuffer[idx0] * (1.0 - frac) + ringBuffer[idx1] * frac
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
        try { captureThread?.join(500) } catch (_: Exception) {}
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
