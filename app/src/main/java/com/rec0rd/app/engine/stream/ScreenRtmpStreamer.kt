package com.rec0rd.app.engine.stream

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.view.Surface
import com.rec0rd.app.engine.audio.AudioMixerEngine
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max

class ScreenRtmpStreamer(
    private val width: Int,
    private val height: Int,
    private val density: Int,
    private val fps: Int,
    private val bitrate: Int,
    private val audioMode: AudioMode,
    private val voiceEffect: VoiceEffect,
    private val serverUrl: String,
    private val streamKey: String,
    private val mediaProjection: MediaProjection,
    private val onLiveConnected: () -> Unit,
    private val onStreamError: (String) -> Unit,
    private val onBitrateUpdate: (Int) -> Unit = {}
) {
    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var audioMixer: AudioMixerEngine? = null
    private var rtmpPublisher: RtmpPublisher? = null

    private var cachedSps: ByteArray? = null
    private var cachedPps: ByteArray? = null
    private var videoConfigSent = false
    private var cachedAsc: ByteArray? = null
    private var audioConfigSent = false

    private var firstVideoPtsUs = -1L
    private var lastVideoPtsMs = 0L
    private var totalAudioSamplesFed = 0L

    @Volatile
    private var isStreaming = false

    @Volatile
    private var publisherReady = false

    private var videoDrainThread: Thread? = null
    private var audioDrainThread: Thread? = null

    private val hasAudio: Boolean
        get() = audioMode != AudioMode.MUTE

    fun start() {
        firstVideoPtsUs = -1L
        lastVideoPtsMs = 0L
        totalAudioSamplesFed = 0L
        videoConfigSent = false
        audioConfigSent = false
        publisherReady = false

        setupVideoEncoder()
        if (hasAudio) {
            setupAudioEncoder()
        }

        rtmpPublisher = RtmpPublisher(
            serverUrl = serverUrl,
            streamKey = streamKey,
            width = width,
            height = height,
            fps = fps,
            videoBitrateBps = bitrate,
            onConnected = {
                publisherReady = true
                flushCachedHeadersIfReady()
                onLiveConnected()
            },
            onError = { errMsg ->
                if (isStreaming) {
                    onStreamError(errMsg)
                }
            },
            onBitrateUpdate = onBitrateUpdate
        ).also { it.start() }

        isStreaming = true

        videoDrainThread = Thread({ drainVideoEncoder() }, "LiveVideoDrain").apply { start() }

        if (hasAudio) {
            audioDrainThread = Thread({ drainAudioEncoder() }, "LiveAudioDrain").apply { start() }
            audioMixer = AudioMixerEngine(
                mediaProjection = mediaProjection,
                audioMode = audioMode,
                voiceEffect = voiceEffect,
                onMicAmplitude = {}
            ) { pcmData, length ->
                feedAudioPcm(pcmData, length)
            }.also { it.start() }
        }

        virtualDisplay = mediaProjection.createVirtualDisplay(
            "rec0rd_live_display",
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
            // Interval keyframe 2 detik wajib untuk ingest YouTube Live & TikTok Live
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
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

        audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
    }

    private fun feedAudioPcm(pcmData: ByteArray, length: Int) {
        if (!isStreaming) return
        val encoder = audioEncoder ?: return
        try {
            val inputIndex = encoder.dequeueInputBuffer(25000)
            if (inputIndex >= 0) {
                val inputBuffer = encoder.getInputBuffer(inputIndex) ?: return
                inputBuffer.clear()
                inputBuffer.put(pcmData, 0, length)

                val ptsUs = (totalAudioSamplesFed * 1_000_000L) / AudioMixerEngine.SAMPLE_RATE
                totalAudioSamplesFed += (length / 2).toLong()

                encoder.queueInputBuffer(inputIndex, 0, length, ptsUs, 0)
            }
        } catch (_: Exception) {}
    }

    @Synchronized
    private fun flushCachedHeadersIfReady() {
        if (!publisherReady) return
        val pub = rtmpPublisher ?: return

        val sps = cachedSps
        val pps = cachedPps
        if (!videoConfigSent && sps != null && pps != null) {
            pub.sendVideoConfig(sps, pps)
            videoConfigSent = true
        }

        val asc = cachedAsc
        if (!audioConfigSent && asc != null) {
            pub.sendAudioConfig(asc)
            audioConfigSent = true
        }
    }

    private fun drainVideoEncoder() {
        val encoder = videoEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()

        while (isStreaming) {
            val outputIndex = try {
                encoder.dequeueOutputBuffer(bufferInfo, 10000)
            } catch (_: Exception) {
                break
            }

            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val fmt = encoder.outputFormat
                fmt.getByteBuffer("csd-0")?.let { csd0 ->
                    val arr = ByteArray(csd0.remaining())
                    csd0.get(arr)
                    extractSpsPpsFromAnnexB(arr)
                }
                fmt.getByteBuffer("csd-1")?.let { csd1 ->
                    val arr = ByteArray(csd1.remaining())
                    csd1.get(arr)
                    val ppsClean = stripStartCode(arr)
                    if (ppsClean.isNotEmpty()) cachedPps = ppsClean
                }
                flushCachedHeadersIfReady()
            } else if (outputIndex >= 0) {
                val encodedData = encoder.getOutputBuffer(outputIndex)
                if (encodedData != null && bufferInfo.size > 0) {
                    encodedData.position(bufferInfo.offset)
                    encodedData.limit(bufferInfo.offset + bufferInfo.size)
                    val bytes = ByteArray(bufferInfo.size)
                    encodedData.get(bytes)

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        extractSpsPpsFromAnnexB(bytes)
                        flushCachedHeadersIfReady()
                    } else if (publisherReady) {
                        flushCachedHeadersIfReady()
                        if (videoConfigSent) {
                            if (firstVideoPtsUs < 0L) {
                                firstVideoPtsUs = bufferInfo.presentationTimeUs
                            }
                            val ptsMs = max(
                                lastVideoPtsMs + 1L,
                                (bufferInfo.presentationTimeUs - firstVideoPtsUs) / 1000L
                            )
                            lastVideoPtsMs = ptsMs

                            val isKey = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            val avccBytes = annexBToAvcc(bytes)
                            if (avccBytes.isNotEmpty()) {
                                rtmpPublisher?.sendVideoFrame(avccBytes, isKey, ptsMs)
                            }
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

        while (isStreaming) {
            val outputIndex = try {
                encoder.dequeueOutputBuffer(bufferInfo, 10000)
            } catch (_: Exception) {
                break
            }

            if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                encoder.outputFormat.getByteBuffer("csd-0")?.let { csd0 ->
                    val asc = ByteArray(csd0.remaining())
                    csd0.get(asc)
                    if (asc.isNotEmpty()) {
                        cachedAsc = asc
                        flushCachedHeadersIfReady()
                    }
                }
            } else if (outputIndex >= 0) {
                val encodedData = encoder.getOutputBuffer(outputIndex)
                if (encodedData != null && bufferInfo.size > 0) {
                    encodedData.position(bufferInfo.offset)
                    encodedData.limit(bufferInfo.offset + bufferInfo.size)
                    val bytes = ByteArray(bufferInfo.size)
                    encodedData.get(bytes)

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        cachedAsc = bytes
                        flushCachedHeadersIfReady()
                    } else if (publisherReady) {
                        flushCachedHeadersIfReady()
                        if (audioConfigSent) {
                            val ptsMs = max(0L, bufferInfo.presentationTimeUs / 1000L)
                            rtmpPublisher?.sendAudioFrame(bytes, ptsMs)
                        }
                    }
                }
                encoder.releaseOutputBuffer(outputIndex, false)
            }
        }
    }

    private fun extractSpsPpsFromAnnexB(data: ByteArray) {
        val nalus = splitAnnexBNalus(data)
        for (nalu in nalus) {
            if (nalu.isEmpty()) continue
            val nalType = nalu[0].toInt() and 0x1F
            if (nalType == 7) cachedSps = nalu
            if (nalType == 8) cachedPps = nalu
        }
    }

    private fun annexBToAvcc(data: ByteArray): ByteArray {
        val nalus = splitAnnexBNalus(data)
        if (nalus.isEmpty()) return ByteArray(0)
        val baos = ByteArrayOutputStream(data.size + 16)
        for (nalu in nalus) {
            if (nalu.isEmpty()) continue
            val nalType = nalu[0].toInt() and 0x1F
            // Lewati SPS/PPS/AUD di dalam frame slice karena sudah dikirim via sequence header
            if (nalType == 7 || nalType == 8 || nalType == 9) continue
            val len = nalu.size
            baos.write((len shr 24) and 0xFF)
            baos.write((len shr 16) and 0xFF)
            baos.write((len shr 8) and 0xFF)
            baos.write(len and 0xFF)
            baos.write(nalu)
        }
        return baos.toByteArray()
    }

    private fun splitAnnexBNalus(data: ByteArray): List<ByteArray> {
        val result = mutableListOf<ByteArray>()
        var i = 0
        var naluStart = -1

        while (i < data.size) {
            val is4ByteStart = (i + 3 < data.size &&
                data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
                data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte())
            val is3ByteStart = (!is4ByteStart && i + 2 < data.size &&
                data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
                data[i + 2] == 1.toByte())

            if (is4ByteStart || is3ByteStart) {
                if (naluStart >= 0 && i > naluStart) {
                    result.add(data.copyOfRange(naluStart, i))
                }
                i += if (is4ByteStart) 4 else 3
                naluStart = i
            } else {
                i++
            }
        }
        if (naluStart >= 0 && naluStart < data.size) {
            result.add(data.copyOfRange(naluStart, data.size))
        } else if (naluStart == -1 && data.isNotEmpty()) {
            result.add(data)
        }
        return result
    }

    private fun stripStartCode(data: ByteArray): ByteArray {
        return splitAnnexBNalus(data).firstOrNull() ?: data
    }

    fun stop() {
        if (!isStreaming) return
        isStreaming = false
        publisherReady = false

        audioMixer?.stop()
        audioMixer = null

        try {
            videoDrainThread?.join(500)
            audioDrainThread?.join(500)
        } catch (_: Exception) {}

        rtmpPublisher?.stop()
        rtmpPublisher = null

        try {
            virtualDisplay?.release()
            videoEncoder?.stop()
            videoEncoder?.release()
            audioEncoder?.stop()
            audioEncoder?.release()
        } catch (_: Exception) {}
    }
}
