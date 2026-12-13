package com.rec0rd.app.service

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import com.rec0rd.app.engine.stream.ScreenRtmpStreamer
import com.rec0rd.app.overlay.FacecamMode
import com.rec0rd.app.overlay.FacecamOverlayManager
import com.rec0rd.app.overlay.FloatingMenuConfig
import com.rec0rd.app.overlay.FloatingOverlayManager
import com.rec0rd.app.ui.home.MainActivity

class LiveStreamService : LifecycleService() {

    private var mediaProjection: MediaProjection? = null
    private var rtmpStreamer: ScreenRtmpStreamer? = null
    private var overlayManager: FloatingOverlayManager? = null
    private var facecamManager: FacecamOverlayManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        const val ACTION_START_LIVE = "ACTION_START_LIVE"
        const val ACTION_STOP_LIVE = "ACTION_STOP_LIVE"
        const val ACTION_LIVE_STATUS_CHANGED = "com.rec0rd.app.LIVE_STATUS_CHANGED"

        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_DATA = "EXTRA_DATA"
        const val EXTRA_SERVER_URL = "EXTRA_SERVER_URL"
        const val EXTRA_STREAM_KEY = "EXTRA_STREAM_KEY"
        const val EXTRA_PLATFORM_NAME = "EXTRA_PLATFORM_NAME"
        const val EXTRA_VIDEO_WIDTH = "EXTRA_VIDEO_WIDTH"
        const val EXTRA_VIDEO_HEIGHT = "EXTRA_VIDEO_HEIGHT"
        const val EXTRA_VIDEO_FPS = "EXTRA_VIDEO_FPS"
        const val EXTRA_VIDEO_BITRATE = "EXTRA_VIDEO_BITRATE"
        const val EXTRA_AUDIO_MODE = "EXTRA_AUDIO_MODE"
        const val EXTRA_VOICE_EFFECT = "EXTRA_VOICE_EFFECT"
        const val EXTRA_FACECAM_MODE = "EXTRA_FACECAM_MODE"
        const val EXTRA_FLOATING_ENABLED = "EXTRA_FLOATING_ENABLED"
        const val EXTRA_FLOATING_SIZE_DP = "EXTRA_FLOATING_SIZE_DP"
        const val EXTRA_FLOATING_ALPHA = "EXTRA_FLOATING_ALPHA"
        const val EXTRA_FLOATING_LABELS = "EXTRA_FLOATING_LABELS"
        const val EXTRA_FROM_STOP_LIVE = "EXTRA_FROM_STOP_LIVE"

        const val CHANNEL_ID = "rec0rd_live_channel"
        const val NOTIFICATION_ID = 1002

        @Volatile
        var isLive = false

        @Volatile
        var statusText = "Siap Siaran Langsung"

        @Volatile
        var currentUploadKbps = 0

        @Volatile
        var liveStartTimeMs = 0L
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START_LIVE -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val serverUrl = intent.getStringExtra(EXTRA_SERVER_URL).orEmpty()
                val streamKey = intent.getStringExtra(EXTRA_STREAM_KEY).orEmpty()
                val platformName = intent.getStringExtra(EXTRA_PLATFORM_NAME) ?: "YouTube / TikTok"

                val width = intent.getIntExtra(EXTRA_VIDEO_WIDTH, 720)
                val height = intent.getIntExtra(EXTRA_VIDEO_HEIGHT, 1280)
                val fps = intent.getIntExtra(EXTRA_VIDEO_FPS, 30)
                val bitrate = intent.getIntExtra(EXTRA_VIDEO_BITRATE, 2_500_000)

                val audioMode = runCatching {
                    AudioMode.valueOf(intent.getStringExtra(EXTRA_AUDIO_MODE) ?: AudioMode.INTERNAL_AND_MIC.name)
                }.getOrDefault(AudioMode.INTERNAL_AND_MIC)

                val voiceEffect = runCatching {
                    VoiceEffect.valueOf(intent.getStringExtra(EXTRA_VOICE_EFFECT) ?: VoiceEffect.NORMAL.name)
                }.getOrDefault(VoiceEffect.NORMAL)

                val facecamMode = runCatching {
                    FacecamMode.valueOf(intent.getStringExtra(EXTRA_FACECAM_MODE) ?: FacecamMode.OFF.name)
                }.getOrDefault(FacecamMode.OFF)

                val menuConfig = FloatingMenuConfig(
                    enabled = intent.getBooleanExtra(EXTRA_FLOATING_ENABLED, true),
                    buttonSizeDp = intent.getIntExtra(EXTRA_FLOATING_SIZE_DP, 40),
                    alpha = intent.getFloatExtra(EXTRA_FLOATING_ALPHA, 0.85f),
                    showLabels = intent.getBooleanExtra(EXTRA_FLOATING_LABELS, true)
                )

                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }

                if (resultCode == Activity.RESULT_OK && data != null) {
                    startAsForeground("Menghubungkan ke $platformName...")
                    startStreaming(
                        resultCode = resultCode,
                        data = data,
                        serverUrl = serverUrl,
                        streamKey = streamKey,
                        platformName = platformName,
                        width = width,
                        height = height,
                        fps = fps,
                        bitrate = bitrate,
                        audioMode = audioMode,
                        voiceEffect = voiceEffect,
                        initialFacecamMode = facecamMode,
                        menuConfig = menuConfig
                    )
                }
            }
            ACTION_STOP_LIVE -> {
                stopStreaming(returnToApp = true)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground(contentText: String) {
        val notification = createNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var serviceTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                serviceTypes = serviceTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            startForeground(NOTIFICATION_ID, notification, serviceTypes)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startStreaming(
        resultCode: Int,
        data: Intent,
        serverUrl: String,
        streamKey: String,
        platformName: String,
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int,
        audioMode: AudioMode,
        voiceEffect: VoiceEffect,
        initialFacecamMode: FacecamMode,
        menuConfig: FloatingMenuConfig
    ) {
        val density = resources.displayMetrics.densityDpi
        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, data) ?: return
        mediaProjection = projection

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                super.onStop()
                stopStreaming(returnToApp = true)
                stopSelf()
            }
        }, null)

        isLive = true
        currentUploadKbps = 0
        liveStartTimeMs = 0L
        statusText = "Menghubungkan ke $platformName..."
        notifyStatusBroadcast()

        rtmpStreamer = ScreenRtmpStreamer(
            width = width,
            height = height,
            density = density,
            fps = fps,
            bitrate = bitrate,
            audioMode = audioMode,
            voiceEffect = voiceEffect,
            serverUrl = serverUrl,
            streamKey = streamKey,
            mediaProjection = projection,
            onLiveConnected = {
                mainHandler.post {
                    liveStartTimeMs = System.currentTimeMillis()
                    statusText = "LIVE AKTIF • $platformName (${width}×${height})"
                    updateNotification("LIVE di $platformName • Tidak disimpan ke HP")
                    notifyStatusBroadcast()
                }
            },
            onStreamError = { errMsg ->
                mainHandler.post {
                    statusText = "Gagal Live: $errMsg"
                    notifyStatusBroadcast()
                    stopStreaming(returnToApp = true)
                    stopSelf()
                }
            },
            onBitrateUpdate = { kbps ->
                currentUploadKbps = kbps
                notifyStatusBroadcast()
            }
        ).also { it.start() }

        // Nyalakan Facecam Overlay Plug-and-Play + Floating Control Bubble
        if (Settings.canDrawOverlays(this)) {
            val hasCameraPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED

            facecamManager = FacecamOverlayManager(this, this).apply {
                setMode(initialFacecamMode, hasCameraPerm)
            }

            if (menuConfig.enabled) {
                val (initIcon, initLabel) = getFacecamBadge(initialFacecamMode)
                overlayManager = FloatingOverlayManager(
                    context = this,
                    config = menuConfig,
                    onCycleFacecamMode = {
                        val manager = facecamManager ?: return@FloatingOverlayManager Pair("📷", "Cam Off")
                        val nextMode = when (manager.currentMode) {
                            FacecamMode.OFF -> if (hasCameraPerm) FacecamMode.FRAMELESS_CAMERA else FacecamMode.OFF
                            FacecamMode.FRAMELESS_CAMERA -> if (hasCameraPerm) FacecamMode.CUTOUT_CAMERA else FacecamMode.OFF
                            FacecamMode.CUTOUT_CAMERA -> FacecamMode.OFF
                        }
                        manager.setMode(nextMode, hasCameraPerm)
                        getFacecamBadge(nextMode)
                    },
                    onSwitchCamera = { facecamManager?.switchCamera() },
                    onToggleFacecamShape = { facecamManager?.toggleShape() },
                    onStopClicked = {
                        stopStreaming(returnToApp = true)
                        stopSelf()
                    }
                )
                overlayManager?.show(initialCamIcon = initIcon, initialCamLabel = initLabel)
            }
        }
    }

    private fun getFacecamBadge(mode: FacecamMode): Pair<String, String> {
        return when (mode) {
            FacecamMode.OFF -> Pair("📷", "Cam Off")
            FacecamMode.FRAMELESS_CAMERA -> Pair("📹", "Kamera")
            FacecamMode.CUTOUT_CAMERA -> Pair("✨", "No Latar")
        }
    }

    private fun stopStreaming(returnToApp: Boolean = false) {
        if (!isLive) return
        isLive = false
        currentUploadKbps = 0
        liveStartTimeMs = 0L

        facecamManager?.hide()
        facecamManager = null

        overlayManager?.hide()
        overlayManager = null

        rtmpStreamer?.stop()
        rtmpStreamer = null

        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null

        notifyStatusBroadcast()

        if (returnToApp) {
            openMainActivity()
        }
    }

    private fun notifyStatusBroadcast() {
        val intent = Intent(ACTION_LIVE_STATUS_CHANGED).apply {
            setPackage(packageName)
        }
        sendBroadcast(intent)
    }

    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_FROM_STOP_LIVE, true)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onDestroy() {
        stopStreaming(returnToApp = false)
        super.onDestroy()
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, createNotification(contentText))
    }

    private fun createNotification(contentText: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "rec0rd! Live Stream",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, LiveStreamService::class.java).apply {
            action = ACTION_STOP_LIVE
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this, 1, openAppIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("rec0rd! Live Stream")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPendingIntent)
            .addAction(android.R.drawable.ic_media_pause, "STOP LIVE", stopPendingIntent)
            .setOngoing(true)
            .build()
    }
}
