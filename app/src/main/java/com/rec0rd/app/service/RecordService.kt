package com.rec0rd.app.service

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import com.rec0rd.app.engine.video.ScreenAvEncoder
import com.rec0rd.app.overlay.FacecamMode
import com.rec0rd.app.overlay.FacecamOverlayManager
import com.rec0rd.app.overlay.FloatingMenuConfig
import com.rec0rd.app.overlay.FloatingOverlayManager
import com.rec0rd.app.ui.home.MainActivity
import com.rec0rd.app.util.DeviceCapabilities
import java.io.FileDescriptor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordService : LifecycleService() {

    private var mediaProjection: MediaProjection? = null
    private var avEncoder: ScreenAvEncoder? = null
    private var videoUri: Uri? = null
    private var overlayManager: FloatingOverlayManager? = null
    private var facecamManager: FacecamOverlayManager? = null

    companion object {
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_DATA = "EXTRA_DATA"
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
        const val EXTRA_FROM_STOP_RECORD = "EXTRA_FROM_STOP_RECORD"
        const val EXTRA_SAVED_VIDEO_URI = "EXTRA_SAVED_VIDEO_URI"
        const val CHANNEL_ID = "rec0rd_channel"
        const val NOTIFICATION_ID = 1001
        var isRecording = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val defaultRes = DeviceCapabilities.getSupportedResolutions(this).first()

                val width = intent.getIntExtra(EXTRA_VIDEO_WIDTH, defaultRes.width)
                val height = intent.getIntExtra(EXTRA_VIDEO_HEIGHT, defaultRes.height)
                val fps = intent.getIntExtra(EXTRA_VIDEO_FPS, 30)
                val bitrate = intent.getIntExtra(
                    EXTRA_VIDEO_BITRATE,
                    DeviceCapabilities.calculateRecommendedBitrate(width, height, fps)
                )

                val audioMode = AudioMode.valueOf(
                    intent.getStringExtra(EXTRA_AUDIO_MODE) ?: AudioMode.INTERNAL_AND_MIC.name
                )
                val voiceEffect = VoiceEffect.valueOf(
                    intent.getStringExtra(EXTRA_VOICE_EFFECT) ?: VoiceEffect.NORMAL.name
                )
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
                    startAsForeground()
                    startRecording(
                        resultCode = resultCode,
                        data = data,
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
            ACTION_STOP -> {
                stopRecording(returnToApp = true)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val notification = createNotification()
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

    private fun startRecording(
        resultCode: Int,
        data: Intent,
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
        val fileDescriptor = createVideoFileDescriptor() ?: return

        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, data) ?: return
        mediaProjection = projection

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                super.onStop()
                stopRecording(returnToApp = true)
                stopSelf()
            }
        }, null)

        avEncoder = ScreenAvEncoder(
            width = width,
            height = height,
            density = density,
            fps = fps,
            bitrate = bitrate,
            audioMode = audioMode,
            voiceEffect = voiceEffect,
            outputFd = fileDescriptor,
            mediaProjection = projection
        ).also { it.start() }

        isRecording = true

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
                        stopRecording(returnToApp = true)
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

    private fun createVideoFileDescriptor(): FileDescriptor? {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "rec0rd_$timestamp.mp4"

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/rec0rd!")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        videoUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        return videoUri?.let { contentResolver.openFileDescriptor(it, "w")?.fileDescriptor }
    }

    private fun stopRecording(returnToApp: Boolean = false) {
        if (!isRecording) return
        isRecording = false

        facecamManager?.hide()
        facecamManager = null

        overlayManager?.hide()
        overlayManager = null

        avEncoder?.stop()
        avEncoder = null

        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null

        val savedUri = videoUri
        videoUri = null
        savedUri?.let { uri ->
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            contentResolver.update(uri, values, null, null)
        }

        if (returnToApp) {
            openMainActivity(savedUri)
        }
    }

    private fun openMainActivity(savedUri: Uri?) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_FROM_STOP_RECORD, true)
            savedUri?.let { putExtra(EXTRA_SAVED_VIDEO_URI, it.toString()) }
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onDestroy() {
        stopRecording(returnToApp = false)
        super.onDestroy()
    }

    private fun createNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "rec0rd! Active Recording",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, RecordService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this, 0, openAppIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("rec0rd! sedang merekam")
            .setContentText("Ketuk STOP untuk mengakhiri & menyimpan video")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPendingIntent)
            .addAction(android.R.drawable.ic_media_pause, "STOP", stopPendingIntent)
            .setOngoing(true)
            .build()
    }
}
