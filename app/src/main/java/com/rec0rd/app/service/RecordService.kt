package com.rec0rd.app.service

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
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
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import com.rec0rd.app.engine.video.ScreenAvEncoder
import com.rec0rd.app.overlay.FacecamMode
import com.rec0rd.app.overlay.FacecamOverlayManager
import com.rec0rd.app.overlay.FloatingOverlayManager
import com.rec0rd.app.ui.home.MainActivity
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
        const val EXTRA_AUDIO_MODE = "EXTRA_AUDIO_MODE"
        const val EXTRA_VOICE_EFFECT = "EXTRA_VOICE_EFFECT"
        const val EXTRA_FACECAM_MODE = "EXTRA_FACECAM_MODE"
        const val CHANNEL_ID = "rec0rd_channel"
        const val NOTIFICATION_ID = 1001
        var isRecording = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val audioMode = AudioMode.valueOf(intent.getStringExtra(EXTRA_AUDIO_MODE) ?: AudioMode.INTERNAL_AND_MIC.name)
                val voiceEffect = VoiceEffect.valueOf(intent.getStringExtra(EXTRA_VOICE_EFFECT) ?: VoiceEffect.NORMAL.name)
                val facecamMode = FacecamMode.valueOf(intent.getStringExtra(EXTRA_FACECAM_MODE) ?: FacecamMode.OFF.name)

                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }

                if (resultCode == Activity.RESULT_OK && data != null) {
                    startAsForeground()
                    startRecording(resultCode, data, audioMode, voiceEffect, facecamMode)
                }
            }
            ACTION_STOP -> {
                stopRecording()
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
        audioMode: AudioMode,
        voiceEffect: VoiceEffect,
        initialFacecamMode: FacecamMode
    ) {
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)

        val width = (metrics.widthPixels / 2) * 2
        val height = (metrics.heightPixels / 2) * 2
        val density = metrics.densityDpi

        val fileDescriptor = createVideoFileDescriptor() ?: return

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, data) ?: return
        mediaProjection = projection

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                super.onStop()
                stopRecording()
                stopSelf()
            }
        }, null)

        avEncoder = ScreenAvEncoder(
            width = width,
            height = height,
            density = density,
            fps = 60,
            bitrate = 12 * 1000 * 1000,
            audioMode = audioMode,
            voiceEffect = voiceEffect,
            outputFd = fileDescriptor,
            mediaProjection = projection,
            onMicAmplitude = { amp ->
                facecamManager?.updateVoiceAmplitude(amp)
            }
        ).also { it.start() }

        isRecording = true

        if (Settings.canDrawOverlays(this)) {
            val hasCameraPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            facecamManager = FacecamOverlayManager(this, this).apply {
                setMode(initialFacecamMode, hasCameraPerm)
            }

            val initialLabel = when (initialFacecamMode) {
                FacecamMode.CAT_AVATAR -> "🐱"
                FacecamMode.REAL_CAMERA -> "📹"
                FacecamMode.OFF -> "📷"
            }

            overlayManager = FloatingOverlayManager(
                context = this,
                onCycleFacecamMode = {
                    val manager = facecamManager ?: return@FloatingOverlayManager "📷"
                    val nextMode = when (manager.currentMode) {
                        FacecamMode.OFF -> FacecamMode.CAT_AVATAR
                        FacecamMode.CAT_AVATAR -> if (hasCameraPerm) FacecamMode.REAL_CAMERA else FacecamMode.OFF
                        FacecamMode.REAL_CAMERA -> FacecamMode.OFF
                    }
                    manager.setMode(nextMode, hasCameraPerm)
                    when (nextMode) {
                        FacecamMode.CAT_AVATAR -> "🐱"
                        FacecamMode.REAL_CAMERA -> "📹"
                        FacecamMode.OFF -> "📷"
                    }
                },
                onSwitchCamera = { facecamManager?.switchCamera() },
                onToggleFacecamShape = { facecamManager?.toggleShape() },
                onStopClicked = {
                    stopRecording()
                    stopSelf()
                }
            )
            overlayManager?.show(initialCamLabel = initialLabel)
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

    private fun stopRecording() {
        if (!isRecording) return
        isRecording = false

        facecamManager?.hide()
        facecamManager = null

        overlayManager?.hide()
        overlayManager = null

        avEncoder?.stop()
        avEncoder = null

        try {
            mediaProjection?.stop()
        } catch (_: Exception) {}
        mediaProjection = null

        videoUri?.let { uri ->
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            contentResolver.update(uri, values, null, null)
        }
    }

    override fun onDestroy() {
        stopRecording()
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

        val openAppIntent = Intent(this, MainActivity::class.java)
        val openPendingIntent = PendingIntent.getActivity(
            this, 0, openAppIntent, PendingIntent.FLAG_IMMUTABLE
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
