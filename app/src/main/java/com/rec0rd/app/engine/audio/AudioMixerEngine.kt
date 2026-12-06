package com.rec0rd.app.engine.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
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
    private var internalReaderThread: Thread? = null
    private var micReaderThread: Thread? = null
    private var mixerThread: Thread? = null

    // Ring buffer terpisah untuk jalur internal & mikrofon agar tidak saling memblokir
    private val streamRingSize = 16384
    private val internalRing = ShortArray(streamRingSize)
    private var internalWriteIdx = 0
    private var internalReadIdx = 0
    private val internalLock = Any()

    private val micRing = ShortArray(streamRingSize)
    private var micWriteIdx = 0
    private var micReadIdx = 0
    private val micLock = Any()

    // State Phase-Locked Dual-Tap Pitch Shifter (4096 samples = ~93ms window)
    private val fxRingSize = 4096
    private val fxRingMask = fxRingSize - 1
    private val fxDelayLine = ShortArray(fxRingSize)
    private var fxWritePos = 0
    private var fxPhaseA = 0f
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
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    bufferSize
                )

                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    micRecord = rec
                } else {
                    rec.release()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        isRunning = true

        internalRecord?.let { rec ->
            try { rec.startRecording() } catch (_: Exception) {}
            internalReaderThread = Thread {
                val buf = ShortArray(1024)
                while (isRunning) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        synchronized(internalLock) {
                            for (i in 0 until read) {
                                internalRing[internalWriteIdx] = buf[i]
                                internalWriteIdx = (internalWriteIdx + 1) % streamRingSize
                                if (internalWriteIdx == internalReadIdx) {
                                    internalReadIdx = (internalReadIdx + 1) % streamRingSize
                                }
                            }
                        }
                    } else {
                        try { Thread.sleep(5) } catch (_: InterruptedException) {}
                    }
                }
            }.apply {
                priority = Thread.NORM_PRIORITY
                start()
            }
        }

        micRecord?.let { rec ->
            try { rec.startRecording() } catch (_: Exception) {}
            micReaderThread = Thread {
                val buf = ShortArray(1024)
                while (isRunning) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        synchronized(micLock) {
                            for (i in 0 until read) {
                                micRing[micWriteIdx] = buf[i]
                                micWriteIdx = (micWriteIdx + 1) % streamRingSize
                                if (micWriteIdx == micReadIdx) {
                                    micReadIdx = (micReadIdx + 1) % streamRingSize
                                }
                            }
                        }
                    } else {
                        try { Thread.sleep(5) } catch (_: InterruptedException) {}
                    }
                }
            }.apply {
                priority = Thread.NORM_PRIORITY
                start()
            }
        }

        mixerThread = Thread {
            val frameSamples = 1024
            val internalSamples = ShortArray(frameSamples)
            val micSamples = ShortArray(frameSamples)
            val outBytes = ByteArray(frameSamples * 2)
            val frameDurationMs = (frameSamples * 1000L) / SAMPLE_RATE

            while (isRunning) {
                val loopStart = System.currentTimeMillis()

                val gotInternal = if (internalRecord != null) {
                    popRingSamples(internalRing, internalLock, isInternal = true, dest = internalSamples, count = frameSamples)
                } else 0

                val gotMic = if (micRecord != null) {
                    popRingSamples(micRing, micLock, isInternal = false, dest = micSamples, count = frameSamples)
                } else 0

                if (gotMic > 0) {
                    applyContinuousVoiceEffect(micSamples, gotMic)
                }

                val outSamples = when (audioMode) {
                    AudioMode.INTERNAL_ONLY -> max(gotInternal, frameSamples)
                    AudioMode.MIC_ONLY -> max(gotMic, frameSamples)
                    AudioMode.INTERNAL_AND_MIC -> frameSamples
                    AudioMode.MUTE -> 0
                }

                if (outSamples > 0) {
                    for (i in 0 until outSamples) {
                        val sInt = if (i < gotInternal) internalSamples[i].toInt() else 0
                        val sMic = if (i < gotMic) micSamples[i].toInt() else 0
                        val mixed = when (audioMode) {
                            AudioMode.INTERNAL_ONLY -> sInt
                            AudioMode.MIC_ONLY -> sMic
                            AudioMode.INTERNAL_AND_MIC -> max(-32768, min(32767, sInt + sMic))
                            AudioMode.MUTE -> 0
                        }
                        val bIdx = i * 2
                        outBytes[bIdx] = (mixed and 0xFF).toByte()
                        outBytes[bIdx + 1] = ((mixed shr 8) and 0xFF).toByte()
                    }
                    onPcmDataReady(outBytes, outSamples * 2)
                }

                val elapsed = System.currentTimeMillis() - loopStart
                val sleepMs = (frameDurationMs - elapsed).coerceAtLeast(2L)
                try { Thread.sleep(sleepMs) } catch (_: InterruptedException) {}
            }
        }.apply {
            priority = Thread.NORM_PRIORITY
            start()
        }
    }

    private fun popRingSamples(
        ring: ShortArray,
        lock: Any,
        isInternal: Boolean,
        dest: ShortArray,
        count: Int
    ): Int {
        synchronized(lock) {
            var rIdx = if (isInternal) internalReadIdx else micReadIdx
            val wIdx = if (isInternal) internalWriteIdx else micWriteIdx
            val available = (wIdx - rIdx + streamRingSize) % streamRingSize
            val toRead = min(available, count)

            for (i in 0 until toRead) {
                dest[i] = ring[rIdx]
                rIdx = (rIdx + 1) % streamRingSize
            }
            for (i in toRead until count) {
                dest[i] = 0
            }

            if (isInternal) {
                internalReadIdx = rIdx
            } else {
                micReadIdx = rIdx
            }
            return toRead
        }
    }

    private fun applyContinuousVoiceEffect(samples: ShortArray, count: Int) {
        if (voiceEffect == VoiceEffect.NORMAL) return

        if (voiceEffect == VoiceEffect.ROBOT) {
            // 35Hz carrier modulation dengan 35% dry blend agar ucapan tetap jelas dan tidak terputus
            val phaseStep = (2.0 * Math.PI * 35.0) / SAMPLE_RATE.toDouble()
            for (i in 0 until count) {
                val s = samples[i].toDouble()
                val carrier = 0.35 + 0.65 * sin(robotPhase)
                robotPhase += phaseStep
                if (robotPhase > 6.2831853) robotPhase -= 6.2831853
                val out = (s * carrier * 1.25).toInt().coerceIn(-32768, 32767)
                samples[i] = out.toShort()
            }
            return
        }

        // Phase-Locked Dual-Tap Overlap-Add Pitch Shifter (wA + wB = 1.0 selalu konstan)
        val isHigh = (voiceEffect == VoiceEffect.CAT_HIGH)
        val pitchFactor = if (isHigh) 1.36f else 0.76f
        val maxSweep = 1800f
        val minDelay = 32f
        val phaseStep = abs(pitchFactor - 1.0f) / maxSweep

        for (i in 0 until count) {
            fxDelayLine[fxWritePos] = samples[i]

            val phaseB = if (fxPhaseA >= 0.5f) fxPhaseA - 0.5f else fxPhaseA + 0.5f

            val delayA = if (isHigh) {
                minDelay + (1.0f - fxPhaseA) * maxSweep
            } else {
                minDelay + fxPhaseA * maxSweep
            }

            val delayB = if (isHigh) {
                minDelay + (1.0f - phaseB) * maxSweep
            } else {
                minDelay + phaseB * maxSweep
            }

            val wA = 1.0f - abs(2.0f * fxPhaseA - 1.0f)
            val wB = 1.0f - abs(2.0f * phaseB - 1.0f)

            val tapA = readDelayedSample(fxWritePos, delayA)
            val tapB = readDelayedSample(fxWritePos, delayB)

            val blended = (tapA * wA + tapB * wB).toInt().coerceIn(-32768, 32767)
            samples[i] = blended.toShort()

            fxWritePos = (fxWritePos + 1) and fxRingMask
            fxPhaseA += phaseStep
            if (fxPhaseA >= 1.0f) fxPhaseA -= 1.0f
        }
    }

    private fun readDelayedSample(writePos: Int, delaySamples: Float): Float {
        val dInt = delaySamples.toInt()
        val frac = delaySamples - dInt
        val idx0 = (writePos - dInt) and fxRingMask
        val idx1 = (idx0 - 1) and fxRingMask
        return fxDelayLine[idx0] * (1.0f - frac) + fxDelayLine[idx1] * frac
    }

    fun stop() {
        isRunning = false
        try { internalReaderThread?.join(300) } catch (_: Exception) {}
        try { micReaderThread?.join(300) } catch (_: Exception) {}
        try { mixerThread?.join(400) } catch (_: Exception) {}
        try {
            internalRecord?.stop()
            internalRecord?.release()
            micRecord?.stop()
            micRecord?.release()
        } catch (_: Exception) {}
        internalRecord = null
        micRecord = null
    }
}
