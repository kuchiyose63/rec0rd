package com.rec0rd.app.engine.stream

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class RtmpPublisher(
    private val serverUrl: String,
    private val streamKey: String,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val videoBitrateBps: Int,
    private val onConnected: () -> Unit,
    private val onError: (String) -> Unit,
    private val onBitrateUpdate: (Int) -> Unit = {}
) {
    private data class OutboundPacket(
        val csid: Int,
        val messageTypeId: Int,
        val timestampMs: Long,
        val payload: ByteArray,
        val isVideo: Boolean,
        val isKeyFrameOrHeader: Boolean
    )

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null

    private val running = AtomicBoolean(false)
    private val isPublishing = AtomicBoolean(false)
    private val packetQueue = LinkedBlockingQueue<OutboundPacket>(180)
    private val bytesSentWindow = AtomicLong(0L)

    private var connectThread: Thread? = null
    private var senderThread: Thread? = null
    private var readerThread: Thread? = null

    private var outChunkSize = 4096
    private var inChunkSize = 128
    private var messageStreamId = 1

    private val prevTimestamps = IntArray(64) { -1 }
    private val prevMessageLengths = IntArray(64) { -1 }
    private val prevMessageTypes = IntArray(64) { -1 }
    private val prevStreamIds = IntArray(64) { -1 }

    @Volatile
    private var lastConnectResultSuccess = false

    @Volatile
    private var lastCreateStreamId = -1

    @Volatile
    private var lastPublishStarted = false

    @Volatile
    private var protocolErrorMessage: String? = null

    fun start() {
        if (running.getAndSet(true)) return
        connectThread = Thread({
            try {
                connectAndPublish()
            } catch (e: Exception) {
                if (running.get()) {
                    val msg = e.message ?: "Gagal terhubung ke server RTMP"
                    onError(msg)
                    stop()
                }
            }
        }, "RtmpConnectThread").apply { start() }
    }

    private fun connectAndPublish() {
        val parsed = parseRtmpUrl(serverUrl)
            ?: throw IllegalArgumentException("Format Server URL harus diawali rtmp:// atau rtmps://")

        val cleanKey = streamKey.trim()
        if (cleanKey.isEmpty()) {
            throw IllegalArgumentException("Stream Key tidak boleh kosong")
        }

        val tcpSocket = Socket()
        tcpSocket.tcpNoDelay = true
        tcpSocket.soTimeout = 15000
        tcpSocket.connect(InetSocketAddress(parsed.host, parsed.port), 10000)

        val activeSocket: Socket = if (parsed.useTls) {
            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val sslSock = sslFactory.createSocket(tcpSocket, parsed.host, parsed.port, true) as SSLSocket
            sslSock.startHandshake()
            sslSock
        } else {
            tcpSocket
        }

        socket = activeSocket
        input = DataInputStream(BufferedInputStream(activeSocket.getInputStream(), 32768))
        output = DataOutputStream(BufferedOutputStream(activeSocket.getOutputStream(), 65536))

        performHandshake()

        readerThread = Thread({ readIncomingLoop() }, "RtmpReaderThread").apply { start() }

        // 1. Set Chunk Size menjadi 4096 byte
        sendControlMessage(
            messageTypeId = 1,
            payload = ByteBuffer.allocate(4).putInt(outChunkSize).array()
        )

        // 2. Command: connect
        sendConnectCommand(parsed.app, parsed.tcUrl)
        waitForCondition(timeoutMs = 8000L) { lastConnectResultSuccess || protocolErrorMessage != null }
        protocolErrorMessage?.let { throw IllegalStateException(it) }
        if (!lastConnectResultSuccess) {
            throw IllegalStateException("Server menolak koneksi RTMP (timeout connect)")
        }

        // 3. Command: releaseStream & FCPublish (standar FMLE YouTube & TikTok)
        sendSimpleStreamCommand("releaseStream", 2.0, cleanKey)
        sendSimpleStreamCommand("FCPublish", 3.0, cleanKey)

        // 4. Command: createStream
        sendCreateStreamCommand(4.0)
        waitForCondition(timeoutMs = 6000L) { lastCreateStreamId > 0 || protocolErrorMessage != null }
        protocolErrorMessage?.let { throw IllegalStateException(it) }
        if (lastCreateStreamId > 0) {
            messageStreamId = lastCreateStreamId
        }

        // 5. Command: publish
        sendPublishCommand(5.0, cleanKey, messageStreamId)
        waitForCondition(timeoutMs = 6000L) { lastPublishStarted || protocolErrorMessage != null }
        protocolErrorMessage?.let { throw IllegalStateException(it) }

        // 6. Kirim Metadata Video & Audio
        sendMetadata(messageStreamId)

        isPublishing.set(true)
        onConnected()

        senderThread = Thread({ senderLoop() }, "RtmpSenderThread").apply { start() }
    }

    private fun performHandshake() {
        val out = output ?: return
        val inp = input ?: return

        val c1 = ByteArray(1536)
        SecureRandom().nextBytes(c1)
        // Timestamp = 0, Zero = 0
        for (i in 0 until 8) c1[i] = 0

        out.writeByte(0x03) // C0: RTMP version 3
        out.write(c1)
        out.flush()

        val s0 = inp.readUnsignedByte()
        if (s0 != 3) {
            throw IllegalStateException("Versi protokol RTMP tidak didukung: $s0")
        }
        val s1 = ByteArray(1536)
        val s2 = ByteArray(1536)
        inp.readFully(s1)
        inp.readFully(s2)

        // C2 adalah salinan persis S1
        out.write(s1)
        out.flush()
    }

    private fun senderLoop() {
        var lastStatsTime = System.currentTimeMillis()
        while (running.get()) {
            try {
                val pkt = packetQueue.poll(200, TimeUnit.MILLISECONDS)
                if (pkt != null) {
                    writeRtmpChunkedMessage(
                        csid = pkt.csid,
                        timestampMs = pkt.timestampMs.toInt().coerceAtLeast(0),
                        messageTypeId = pkt.messageTypeId,
                        messageStreamId = messageStreamId,
                        payload = pkt.payload
                    )
                    bytesSentWindow.addAndGet(pkt.payload.size.toLong())
                }

                val now = System.currentTimeMillis()
                if (now - lastStatsTime >= 1000L) {
                    val bytes = bytesSentWindow.getAndSet(0L)
                    val kbps = ((bytes * 8L) / 1000L).toInt()
                    onBitrateUpdate(kbps)
                    lastStatsTime = now
                }
            } catch (e: Exception) {
                if (running.get()) {
                    onError("Koneksi live terputus: ${e.message ?: "Network error"}")
                    stop()
                }
                break
            }
        }
    }

    fun sendVideoConfig(sps: ByteArray, pps: ByteArray) {
        if (!isPublishing.get()) return
        val baos = ByteArrayOutputStream()
        // FrameType 1 (keyframe) | CodecID 7 (AVC) = 0x17, AVCPacketType 0 = sequence header
        baos.write(0x17)
        baos.write(0x00)
        baos.write(0x00)
        baos.write(0x00)
        baos.write(0x00)

        // AVCDecoderConfigurationRecord
        baos.write(0x01) // configurationVersion
        baos.write(if (sps.size > 1) sps[1].toInt() else 0x42) // AVCProfileIndication
        baos.write(if (sps.size > 2) sps[2].toInt() else 0xC0) // profile_compatibility
        baos.write(if (sps.size > 3) sps[3].toInt() else 0x1F) // AVCLevelIndication
        baos.write(0xFF) // lengthSizeMinusOne = 3 (4 bytes)

        // SPS
        baos.write(0xE1) // 1 SPS
        baos.write((sps.size shr 8) and 0xFF)
        baos.write(sps.size and 0xFF)
        baos.write(sps)

        // PPS
        baos.write(0x01) // 1 PPS
        baos.write((pps.size shr 8) and 0xFF)
        baos.write(pps.size and 0xFF)
        baos.write(pps)

        enqueuePacket(
            OutboundPacket(
                csid = 6,
                messageTypeId = 9,
                timestampMs = 0L,
                payload = baos.toByteArray(),
                isVideo = true,
                isKeyFrameOrHeader = true
            )
        )
    }

    fun sendVideoFrame(avccData: ByteArray, isKeyFrame: Boolean, timestampMs: Long) {
        if (!isPublishing.get() || avccData.isEmpty()) return
        val payload = ByteArray(5 + avccData.size)
        payload[0] = if (isKeyFrame) 0x17.toByte() else 0x27.toByte()
        payload[1] = 0x01 // AVC NALU
        payload[2] = 0x00
        payload[3] = 0x00
        payload[4] = 0x00
        System.arraycopy(avccData, 0, payload, 5, avccData.size)

        enqueuePacket(
            OutboundPacket(
                csid = 6,
                messageTypeId = 9,
                timestampMs = timestampMs,
                payload = payload,
                isVideo = true,
                isKeyFrameOrHeader = isKeyFrame
            )
        )
    }

    fun sendAudioConfig(audioSpecificConfig: ByteArray) {
        if (!isPublishing.get() || audioSpecificConfig.isEmpty()) return
        val payload = ByteArray(2 + audioSpecificConfig.size)
        payload[0] = 0xAF.toByte() // SoundFormat 10 (AAC) | 44kHz | 16-bit | Stereo flag
        payload[1] = 0x00 // AAC sequence header
        System.arraycopy(audioSpecificConfig, 0, payload, 2, audioSpecificConfig.size)

        enqueuePacket(
            OutboundPacket(
                csid = 4,
                messageTypeId = 8,
                timestampMs = 0L,
                payload = payload,
                isVideo = false,
                isKeyFrameOrHeader = true
            )
        )
    }

    fun sendAudioFrame(rawAac: ByteArray, timestampMs: Long) {
        if (!isPublishing.get() || rawAac.isEmpty()) return
        val payload = ByteArray(2 + rawAac.size)
        payload[0] = 0xAF.toByte()
        payload[1] = 0x01 // AAC raw
        System.arraycopy(rawAac, 0, payload, 2, rawAac.size)

        enqueuePacket(
            OutboundPacket(
                csid = 4,
                messageTypeId = 8,
                timestampMs = timestampMs,
                payload = payload,
                isVideo = false,
                isKeyFrameOrHeader = false
            )
        )
    }

    private fun enqueuePacket(packet: OutboundPacket) {
        if (packetQueue.remainingCapacity() == 0) {
            // Jika jaringan melambat, buang frame video P-frame lama agar audio & keyframe tetap lancar
            val iterator = packetQueue.iterator()
            while (iterator.hasNext()) {
                val queued = iterator.next()
                if (queued.isVideo && !queued.isKeyFrameOrHeader) {
                    iterator.remove()
                    break
                }
            }
        }
        packetQueue.offer(packet)
    }

    private fun sendControlMessage(messageTypeId: Int, payload: ByteArray) {
        writeRtmpChunkedMessage(
            csid = 2,
            timestampMs = 0,
            messageTypeId = messageTypeId,
            messageStreamId = 0,
            payload = payload
        )
    }

    private fun sendConnectCommand(app: String, tcUrl: String) {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        writeAmfString(dos, "connect")
        writeAmfNumber(dos, 1.0)
        dos.writeByte(0x03) // AMF0 Object
        writeAmfObjectProperty(dos, "app", app)
        writeAmfObjectProperty(dos, "type", "nonprivate")
        writeAmfObjectProperty(dos, "flashVer", "FMLE/3.0 (compatible; FMSc/1.0)")
        writeAmfObjectProperty(dos, "tcUrl", tcUrl)
        dos.writeShort(0)
        dos.writeByte(0x09) // Object End

        writeRtmpChunkedMessage(
            csid = 3,
            timestampMs = 0,
            messageTypeId = 20,
            messageStreamId = 0,
            payload = baos.toByteArray()
        )
    }

    private fun sendSimpleStreamCommand(cmdName: String, txnId: Double, streamKey: String) {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        writeAmfString(dos, cmdName)
        writeAmfNumber(dos, txnId)
        dos.writeByte(0x05) // Null
        writeAmfString(dos, streamKey)

        writeRtmpChunkedMessage(
            csid = 3,
            timestampMs = 0,
            messageTypeId = 20,
            messageStreamId = 0,
            payload = baos.toByteArray()
        )
    }

    private fun sendCreateStreamCommand(txnId: Double) {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        writeAmfString(dos, "createStream")
        writeAmfNumber(dos, txnId)
        dos.writeByte(0x05) // Null

        writeRtmpChunkedMessage(
            csid = 3,
            timestampMs = 0,
            messageTypeId = 20,
            messageStreamId = 0,
            payload = baos.toByteArray()
        )
    }

    private fun sendPublishCommand(txnId: Double, streamKey: String, streamId: Int) {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        writeAmfString(dos, "publish")
        writeAmfNumber(dos, txnId)
        dos.writeByte(0x05) // Null
        writeAmfString(dos, streamKey)
        writeAmfString(dos, "live")

        writeRtmpChunkedMessage(
            csid = 8,
            timestampMs = 0,
            messageTypeId = 20,
            messageStreamId = streamId,
            payload = baos.toByteArray()
        )
    }

    private fun sendMetadata(streamId: Int) {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        writeAmfString(dos, "@setDataFrame")
        writeAmfString(dos, "onMetaData")
        dos.writeByte(0x03) // AMF0 Object
        writeAmfObjectNumber(dos, "width", width.toDouble())
        writeAmfObjectNumber(dos, "height", height.toDouble())
        writeAmfObjectNumber(dos, "framerate", fps.toDouble())
        writeAmfObjectNumber(dos, "videocodecid", 7.0)
        writeAmfObjectNumber(dos, "videodatarate", videoBitrateBps / 1000.0)
        writeAmfObjectNumber(dos, "audiocodecid", 10.0)
        writeAmfObjectNumber(dos, "audiodatarate", 128.0)
        writeAmfObjectNumber(dos, "audiosamplerate", 44100.0)
        writeAmfObjectNumber(dos, "audiosamplesize", 16.0)
        writeAmfObjectBoolean(dos, "stereo", false)
        dos.writeShort(0)
        dos.writeByte(0x09) // Object End

        writeRtmpChunkedMessage(
            csid = 4,
            timestampMs = 0,
            messageTypeId = 18,
            messageStreamId = streamId,
            payload = baos.toByteArray()
        )
    }

    @Synchronized
    private fun writeRtmpChunkedMessage(
        csid: Int,
        timestampMs: Int,
        messageTypeId: Int,
        messageStreamId: Int,
        payload: ByteArray
    ) {
        val out = output ?: return
        val totalLen = payload.size
        var offset = 0
        var firstChunk = true

        while (offset < totalLen) {
            val chunkBytes = minOf(outChunkSize, totalLen - offset)
            if (firstChunk) {
                val useExtTs = timestampMs >= 0xFFFFFF
                val tsHeader = if (useExtTs) 0xFFFFFF else timestampMs

                // Type 0 Header (12 byte + optional 4 byte extended timestamp)
                out.writeByte(csid and 0x3F)
                out.writeByte((tsHeader shr 16) and 0xFF)
                out.writeByte((tsHeader shr 8) and 0xFF)
                out.writeByte(tsHeader and 0xFF)

                out.writeByte((totalLen shr 16) and 0xFF)
                out.writeByte((totalLen shr 8) and 0xFF)
                out.writeByte(totalLen and 0xFF)

                out.writeByte(messageTypeId and 0xFF)

                // Message Stream ID dalam format Little-Endian
                out.writeByte(messageStreamId and 0xFF)
                out.writeByte((messageStreamId shr 8) and 0xFF)
                out.writeByte((messageStreamId shr 16) and 0xFF)
                out.writeByte((messageStreamId shr 24) and 0xFF)

                if (useExtTs) {
                    out.writeInt(timestampMs)
                }
                firstChunk = false
            } else {
                // Type 3 Continuation Header (1 byte)
                out.writeByte(0xC0 or (csid and 0x3F))
                if (timestampMs >= 0xFFFFFF) {
                    out.writeInt(timestampMs)
                }
            }

            out.write(payload, offset, chunkBytes)
            offset += chunkBytes
        }
        out.flush()
    }

    private fun readIncomingLoop() {
        val inp = input ?: return
        val streamBuffers = HashMap<Int, ByteArrayOutputStream>()

        while (running.get()) {
            try {
                val basicHeader = inp.readUnsignedByte()
                val fmt = (basicHeader shr 6) and 0x03
                var csid = basicHeader and 0x3F
                if (csid == 0) {
                    csid = inp.readUnsignedByte() + 64
                } else if (csid == 1) {
                    csid = inp.readUnsignedByte() + (inp.readUnsignedByte() shl 8) + 64
                }

                var ts = prevTimestamps[csid]
                var msgLen = prevMessageLengths[csid]
                var msgType = prevMessageTypes[csid]
                var streamId = prevStreamIds[csid]

                when (fmt) {
                    0 -> {
                        ts = readUint24(inp)
                        msgLen = readUint24(inp)
                        msgType = inp.readUnsignedByte()
                        streamId = Integer.reverseBytes(inp.readInt())
                    }
                    1 -> {
                        val delta = readUint24(inp)
                        ts = (if (ts < 0) 0 else ts) + delta
                        msgLen = readUint24(inp)
                        msgType = inp.readUnsignedByte()
                    }
                    2 -> {
                        val delta = readUint24(inp)
                        ts = (if (ts < 0) 0 else ts) + delta
                    }
                    3 -> {
                        // Reuse header sebelumnya
                    }
                }

                if (ts == 0xFFFFFF) {
                    ts = inp.readInt()
                }

                prevTimestamps[csid] = ts
                prevMessageLengths[csid] = msgLen
                prevMessageTypes[csid] = msgType
                prevStreamIds[csid] = streamId

                if (msgLen <= 0 || msgLen > 1_048_576) continue

                val acc = streamBuffers.getOrPut(csid) { ByteArrayOutputStream() }
                val remaining = msgLen - acc.size()
                val toRead = minOf(inChunkSize, remaining)
                val buf = ByteArray(toRead)
                inp.readFully(buf)
                acc.write(buf)

                if (acc.size() >= msgLen) {
                    val fullMsg = acc.toByteArray()
                    acc.reset()
                    handleServerMessage(msgType, fullMsg)
                }
            } catch (_: Exception) {
                break
            }
        }
    }

    private fun handleServerMessage(msgType: Int, data: ByteArray) {
        when (msgType) {
            1 -> {
                // Set Chunk Size
                if (data.size >= 4) {
                    inChunkSize = ByteBuffer.wrap(data, 0, 4).int.coerceIn(128, 65536)
                }
            }
            4 -> {
                // User Control PingRequest (eventType == 6) -> balas PingResponse (7)
                if (data.size >= 6) {
                    val eventType = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                    if (eventType == 6) {
                        val pong = data.copyOf(6)
                        pong[0] = 0
                        pong[1] = 7
                        sendControlMessage(4, pong)
                    }
                }
            }
            5 -> {
                // Window Acknowledgement Size -> balas dengan Window Ack Size yang sama
                if (data.size >= 4) {
                    sendControlMessage(5, data.copyOf(4))
                }
            }
            20 -> {
                // AMF0 Command (_result, _error, onStatus)
                val ascii = String(data, StandardCharsets.ISO_8859_1)
                when {
                    ascii.contains("NetConnection.Connect.Success") -> {
                        lastConnectResultSuccess = true
                    }
                    ascii.contains("NetConnection.Connect.Rejected") ||
                        ascii.contains("NetConnection.Connect.Failed") -> {
                        protocolErrorMessage = "Koneksi ditolak server (periksa Server URL)"
                    }
                    ascii.contains("NetStream.Publish.BadName") -> {
                        protocolErrorMessage = "Stream Key tidak valid atau sudah kedaluwarsa"
                    }
                    ascii.contains("NetStream.Publish.Start") -> {
                        lastPublishStarted = true
                    }
                    ascii.contains("_result") -> {
                        if (!lastConnectResultSuccess) {
                            lastConnectResultSuccess = true
                        } else if (lastCreateStreamId <= 0) {
                            lastCreateStreamId = 1
                        }
                    }
                }
            }
        }
    }

    private fun waitForCondition(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (running.get() && !condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(40L)
        }
    }

    private fun readUint24(inp: DataInputStream): Int {
        val b1 = inp.readUnsignedByte()
        val b2 = inp.readUnsignedByte()
        val b3 = inp.readUnsignedByte()
        return (b1 shl 16) or (b2 shl 8) or b3
    }

    private fun writeAmfString(dos: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        dos.writeByte(0x02)
        dos.writeShort(bytes.size)
        dos.write(bytes)
    }

    private fun writeAmfNumber(dos: DataOutputStream, value: Double) {
        dos.writeByte(0x00)
        dos.writeDouble(value)
    }

    private fun writeAmfObjectProperty(dos: DataOutputStream, key: String, value: String) {
        val keyBytes = key.toByteArray(StandardCharsets.UTF_8)
        dos.writeShort(keyBytes.size)
        dos.write(keyBytes)
        writeAmfString(dos, value)
    }

    private fun writeAmfObjectNumber(dos: DataOutputStream, key: String, value: Double) {
        val keyBytes = key.toByteArray(StandardCharsets.UTF_8)
        dos.writeShort(keyBytes.size)
        dos.write(keyBytes)
        writeAmfNumber(dos, value)
    }

    private fun writeAmfObjectBoolean(dos: DataOutputStream, key: String, value: Boolean) {
        val keyBytes = key.toByteArray(StandardCharsets.UTF_8)
        dos.writeShort(keyBytes.size)
        dos.write(keyBytes)
        dos.writeByte(0x01)
        dos.writeByte(if (value) 1 else 0)
    }

    fun stop() {
        running.set(false)
        isPublishing.set(false)
        packetQueue.clear()
        try { input?.close() } catch (_: Exception) {}
        try { output?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        input = null
        output = null
        socket = null
    }

    private data class ParsedRtmpUrl(
        val useTls: Boolean,
        val host: String,
        val port: Int,
        val app: String,
        val tcUrl: String
    )

    private fun parseRtmpUrl(rawUrl: String): ParsedRtmpUrl? {
        val trimmed = rawUrl.trim().trimEnd('/')
        val useTls = when {
            trimmed.startsWith("rtmps://", ignoreCase = true) -> true
            trimmed.startsWith("rtmp://", ignoreCase = true) -> false
            else -> return null
        }
        val withoutScheme = trimmed.substringAfter("://")
        val slashIdx = withoutScheme.indexOf('/')
        if (slashIdx <= 0) return null

        val hostPort = withoutScheme.substring(0, slashIdx)
        val app = withoutScheme.substring(slashIdx + 1)
        if (app.isBlank()) return null

        val colonIdx = hostPort.indexOf(':')
        val host: String
        val port: Int
        if (colonIdx > 0) {
            host = hostPort.substring(0, colonIdx)
            port = hostPort.substring(colonIdx + 1).toIntOrNull() ?: if (useTls) 443 else 1935
        } else {
            host = hostPort
            port = if (useTls) 443 else 1935
        }

        return ParsedRtmpUrl(
            useTls = useTls,
            host = host,
            port = port,
            app = app,
            tcUrl = trimmed
        )
    }
}
