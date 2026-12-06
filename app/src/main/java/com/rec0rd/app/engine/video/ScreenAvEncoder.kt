package com.rec0rd.app.engine.video

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.view.Surface
import com.rec0rd.app.engine.audio.AudioMixerEngine
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import java.io.FileDescriptor
import kotlin.math.max

class ScreenAvEncoder(
    private val width: Int,
    private val height: Int,
    private val density: Int,
    private val fps: Int,
    private val bitrate: Int,
    private val audioMode: AudioMode,
    private val voiceEffect: VoiceEffect,
    private val outputFd: FileDescriptor,
    private val mediaProjection: MediaProjection,
    private val onMicAmplitude: (Float) -> Unit = {}
) {
    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var mediaMuxer: MediaMuxer? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var audioMixer: AudioMixerEngine? = null

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false

    // Normalisasi timestamp agar durasi video selalu mulai dari 0 detik
    private var firstVideoPtsUs = -1L
    private var lastVideoPtsUs = 0L
    private var firstAudioPtsUs = -1L
    private var lastAudioPtsUs = 0L

    @Volatile
    private var isEncoding = false
    private var videoDrainThread: Thread? = null
    private var audioDrainThread: Thread? = null
    private val muxerLock = Any()

    private val hasAudio: Boolean
        get() = audioMode != AudioMode.MUTE

    fun start() {
        firstVideoPtsUs = -1L
        lastVideoPtsUs = 0L
        firstAudioPtsUs = -1L
        lastAudioPtsUs = 0L

        mediaMuxer = MediaMuxer(outputFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        setupVideoEncoder()
        if (hasAudio) {
            setupAudioEncoder()
        }

        isEncoding = true

        videoDrainThread = Thread { drainVideoEncoder() }.apply { start() }

        if (hasAudio) {
            audioDrainThread = Thread { drainAudioEncoder() }.apply { start() }
            audioMixer = AudioMixerEngine(
                mediaProjection = mediaProjection,
                audioMode = audioMode,
                voiceEffect = voiceEffect,
                onMicAmplitude = onMicAmplitude
            ) { pcmData, length ->
                feedAudioPcm(pcmData, length)
            }.also { it.start() }
        }

        virtualDisplay = mediaProjection.createVirtualDisplay(
            "rec0rd_av_display",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            inputSurface,
            null,
            null
        )
    }

    private fun setupVideoEncoder() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = createInputSurface()
            start()
        }
    }

    private fun setupAudioEncoder() {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            AudioMixerEngine.SAMPLE_RATE,
            1
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
        }

        audioEncoder = MediaCodec.createAudioEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
    }

    private fun feedAudioPcm(pcmData: ByteArray, length: Int) {
        if (!isEncoding) return
        val encoder = audioEncoder ?: return
        try {
            val inputIndex = encoder.dequeueInputBuffer(10000)
            if (inputIndex >= 0) {
                val inputBuffer = encoder.getInputBuffer(inputIndex) ?: return
                inputBuffer.clear()
                inputBuffer.put(pcmData, 0, length)

                val rawUs = System.nanoTime() / 1000L
                if (firstAudioPtsUs < 0L) {
                    firstAudioPtsUs = rawUs
                }
                val normalizedPts = max(lastAudioPtsUs + 1L, rawUs - firstAudioPtsUs)
                lastAudioPtsUs = normalizedPts

                encoder.queueInputBuffer(inputIndex, 0, length, normalizedPts, 0)
            }
        } catch (_: Exception) {}
    }

    private fun drainVideoEncoder() {
        val encoder = videoEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()

        while (isEncoding) {
            val outputIndex = try {
                encoder.dequeueOutputBuffer(bufferInfo, 10000)
            } catch (_: Exception) {
                break
            }

            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(muxerLock) {
                    if (videoTrackIndex == -1) {
                        videoTrackIndex = mediaMuxer?.addTrack(encoder.outputFormat) ?: -1
                        checkStartMuxer()
                    }
                }
            } else if (outputIndex >= 0) {
                val encodedData = encoder.getOutputBuffer(outputIndex)
                if (encodedData != null && bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    synchronized(muxerLock) {
                        if (muxerStarted && videoTrackIndex != -1) {
                            if (firstVideoPtsUs < 0L) {
                                firstVideoPtsUs = bufferInfo.presentationTimeUs
                            }
                            val normalizedPts = max(lastVideoPtsUs + 1L, bufferInfo.presentationTimeUs - firstVideoPtsUs)
                            lastVideoPtsUs = normalizedPts
                            bufferInfo.presentationTimeUs = normalizedPts

                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            mediaMuxer?.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                        }
                    }
                }
                encoder.releaseOutputBuffer(outputIndex, false)
            }
        }
    }

    private fun drainAudioEncoder() {
        val encoder = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()

        while (isEncoding) {
            val outputIndex = try {
                encoder.dequeueOutputBuffer(bufferInfo, 10000)
            } catch (_: Exception) {
                break
            }

            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(muxerLock) {
                    if (audioTrackIndex == -1) {
                        audioTrackIndex = mediaMuxer?.addTrack(encoder.outputFormat) ?: -1
                        checkStartMuxer()
                    }
                }
            } else if (outputIndex >= 0) {
                val encodedData = encoder.getOutputBuffer(outputIndex)
                if (encodedData != null && bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    synchronized(muxerLock) {
                        if (muxerStarted && audioTrackIndex != -1) {
                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            mediaMuxer?.writeSampleData(audioTrackIndex, encodedData, bufferInfo)
                        }
                    }
                }
                encoder.releaseOutputBuffer(outputIndex, false)
            }
        }
    }

    private fun checkStartMuxer() {
        val videoReady = videoTrackIndex != -1
        val audioReady = !hasAudio || audioTrackIndex != -1
        if (videoReady && audioReady && !muxerStarted) {
            mediaMuxer?.start()
            muxerStarted = true
        }
    }

    fun stop() {
        if (!isEncoding) return
        isEncoding = false

        audioMixer?.stop()
        audioMixer = null

        try {
            videoDrainThread?.join(500)
            audioDrainThread?.join(500)
        } catch (_: Exception) {}

        try {
            virtualDisplay?.release()
            videoEncoder?.stop()
            videoEncoder?.release()
            audioEncoder?.stop()
            audioEncoder?.release()
            if (muxerStarted) {
                mediaMuxer?.stop()
            }
            mediaMuxer?.release()
        } catch (_: Exception) {}

        muxerStarted = false
        videoTrackIndex = -1
        audioTrackIndex = -1
    }
}
