package com.rec0rd.app.ui.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridOff
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Portrait
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

enum class CameraSubMode(val title: String) {
    NIGHT_SIGHT("Night Sight"),
    PORTRAIT("Portrait"),
    PHOTO("Kamera HDR+"),
    VIDEO("Video")
}

enum class VideoQualityOption(val shortLabel: String, val label: String, val quality: Quality) {
    HD_720("720p", "720p HD", Quality.HD),
    FHD_1080("1080p", "1080p FHD", Quality.FHD),
    UHD_4K("4K", "4K UHD", Quality.UHD)
}

enum class WhiteBalancePreset(val label: String, val awbMode: Int) {
    AUTO("Auto", CaptureRequest.CONTROL_AWB_MODE_AUTO),
    DAYLIGHT("Siang", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("Mendung", CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    WARM("Hangat", CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT),
    COOL("Neon", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT)
}

data class CameraInitialSettings(
    val subMode: CameraSubMode = CameraSubMode.PHOTO,
    val lensFacing: Int = CameraSelector.LENS_FACING_BACK,
    val videoQuality: VideoQualityOption = VideoQualityOption.FHD_1080,
    val useRatio16x9: Boolean = true,
    val timerSeconds: Int = 0,
    val flashMode: Int = ImageCapture.FLASH_MODE_OFF,
    val showGrid: Boolean = true,
    val pixelHdrEnabled: Boolean = true,
    val shadowBoost: Float = 0.35f,
    val showHorizonLeveler: Boolean = true,
    val videoStabilization: Boolean = true,
    val whiteBalance: WhiteBalancePreset = WhiteBalancePreset.AUTO
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalCamera2Interop::class)
@Composable
fun CameraCaptureScreen(
    initialSettings: CameraInitialSettings = CameraInitialSettings(),
    onSettingsChanged: (CameraInitialSettings) -> Unit = {},
    onMediaSaved: (Uri, Boolean) -> Unit = { _, _ -> },
    onClose: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current

    var subMode by remember { mutableStateOf(initialSettings.subMode) }
    var lensFacing by remember { mutableIntStateOf(initialSettings.lensFacing) }
    var flashMode by remember { mutableIntStateOf(initialSettings.flashMode) }
    var torchEnabled by remember { mutableStateOf(false) }
    var showGrid by remember { mutableStateOf(initialSettings.showGrid) }
    var timerSeconds by remember { mutableIntStateOf(initialSettings.timerSeconds) }
    var countdownRemaining by remember { mutableIntStateOf(0) }
    var selectedQuality by remember { mutableStateOf(initialSettings.videoQuality) }
    var useRatio16x9 by remember { mutableStateOf(initialSettings.useRatio16x9) }

    // Fitur Pixel / GCam
    var pixelHdrEnabled by remember { mutableStateOf(initialSettings.pixelHdrEnabled) }
    var shadowBoost by remember { mutableFloatStateOf(initialSettings.shadowBoost) }
    var showHorizonLeveler by remember { mutableStateOf(initialSettings.showHorizonLeveler) }
    var videoStabilization by remember { mutableStateOf(initialSettings.videoStabilization) }
    var whiteBalance by remember { mutableStateOf(initialSettings.whiteBalance) }
    var activeExtensionBadge by remember { mutableStateOf("HDR+ Engine") }
    var isProcessingPhoto by remember { mutableStateOf(false) }
    var showGcamSliders by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    // Touch-to-focus & AE/AF Lock
    var focusTapOffset by remember { mutableStateOf<Offset?>(null) }
    var isAeAfLocked by remember { mutableStateOf(false) }

    // Zoom & Exposure hardware
    var cameraInstance by remember { mutableStateOf<Camera?>(null) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var minZoom by remember { mutableFloatStateOf(1f) }
    var maxZoom by remember { mutableFloatStateOf(1f) }
    var exposureIndex by remember { mutableIntStateOf(0) }
    var minExposure by remember { mutableIntStateOf(0) }
    var maxExposure by remember { mutableIntStateOf(0) }

    // Horizon Leveler sensor angle (derajat)
    var rollDegrees by remember { mutableFloatStateOf(0f) }

    // Capture & Recording
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var isRecordingVideo by remember { mutableStateOf(false) }
    var recordingSeconds by remember { mutableLongStateOf(0L) }

    fun notifySettingsUpdated() {
        onSettingsChanged(
            CameraInitialSettings(
                subMode = subMode,
                lensFacing = lensFacing,
                videoQuality = selectedQuality,
                useRatio16x9 = useRatio16x9,
                timerSeconds = timerSeconds,
                flashMode = flashMode,
                showGrid = showGrid,
                pixelHdrEnabled = pixelHdrEnabled,
                shadowBoost = shadowBoost,
                showHorizonLeveler = showHorizonLeveler,
                videoStabilization = videoStabilization,
                whiteBalance = whiteBalance
            )
        )
    }

    // Sensor Accelerometer untuk GCam Horizon Leveler
    DisposableEffect(showHorizonLeveler) {
        if (!showHorizonLeveler) {
            onDispose {}
        } else {
            val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val ax = event.values[0]
                    val ay = event.values[1]
                    val rawAngle = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
                    // Normalisasi agar 0 derajat saat posisi tegak (portrait) atau mendatar (landscape)
                    val normalized = when {
                        abs(rawAngle) <= 45f -> rawAngle
                        rawAngle > 45f && rawAngle <= 135f -> rawAngle - 90f
                        rawAngle < -45f && rawAngle >= -135f -> rawAngle + 90f
                        else -> if (rawAngle > 0) rawAngle - 180f else rawAngle + 180f
                    }
                    rollDegrees = rollDegrees * 0.75f + normalized * 0.25f
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            if (accel != null) {
                sensorManager.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
            }
            onDispose {
                sensorManager.unregisterListener(listener)
            }
        }
    }

    // Sembunyikan cincin fokus otomatis setelah 4 detik jika tidak dikunci
    LaunchedEffect(focusTapOffset, isAeAfLocked) {
        if (focusTapOffset != null && !isAeAfLocked) {
            delay(4000L)
            focusTapOffset = null
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    LaunchedEffect(isRecordingVideo) {
        if (isRecordingVideo) {
            recordingSeconds = 0L
            while (isRecordingVideo) {
                delay(1000L)
                recordingSeconds += 1L
            }
        }
    }

    // Bind CameraX + Extensions (HDR / Night Sight / Portrait) + Camera2 Interop
    LaunchedEffect(
        lensFacing,
        subMode,
        selectedQuality,
        useRatio16x9,
        whiteBalance,
        videoStabilization
    ) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val extensionsManagerFuture = ExtensionsManager.getInstanceAsync(context, cameraProvider)

            extensionsManagerFuture.addListener({
                val extensionsManager = runCatching { extensionsManagerFuture.get() }.getOrNull()
                @Suppress("DEPRECATION")
                val aspectRatio = if (useRatio16x9) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3

                val baseSelector = CameraSelector.Builder()
                    .requireLensFacing(lensFacing)
                    .build()

                val desiredExtMode = when (subMode) {
                    CameraSubMode.NIGHT_SIGHT -> ExtensionMode.NIGHT
                    CameraSubMode.PORTRAIT -> ExtensionMode.BOKEH
                    CameraSubMode.PHOTO -> ExtensionMode.HDR
                    CameraSubMode.VIDEO -> ExtensionMode.NONE
                }

                val hasHardwareExt = desiredExtMode != ExtensionMode.NONE &&
                    extensionsManager?.isExtensionAvailable(baseSelector, desiredExtMode) == true

                val activeSelector = if (hasHardwareExt && extensionsManager != null) {
                    extensionsManager.getExtensionEnabledCameraSelector(baseSelector, desiredExtMode)
                } else {
                    baseSelector
                }

                activeExtensionBadge = when (subMode) {
                    CameraSubMode.NIGHT_SIGHT -> if (hasHardwareExt) "Night Sight HW" else "Night Sight+"
                    CameraSubMode.PORTRAIT -> if (hasHardwareExt) "Portrait Bokeh" else "Portrait Tone"
                    CameraSubMode.PHOTO -> if (hasHardwareExt) "HDR+ Hardware" else "HDR+ Pixel"
                    CameraSubMode.VIDEO -> if (videoStabilization) "EIS/OIS Stabil" else "Video Standar"
                }

                @Suppress("DEPRECATION")
                val previewBuilder = Preview.Builder()
                    .setTargetAspectRatio(aspectRatio)

                if (!hasHardwareExt) {
                    Camera2Interop.Extender(previewBuilder).apply {
                        setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, whiteBalance.awbMode)
                        setCaptureRequestOption(
                            CaptureRequest.NOISE_REDUCTION_MODE,
                            CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                        )
                        setCaptureRequestOption(
                            CaptureRequest.EDGE_MODE,
                            CaptureRequest.EDGE_MODE_HIGH_QUALITY
                        )
                    }
                }

                val preview = previewBuilder.build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                try {
                    cameraProvider.unbindAll()
                    val boundCamera = if (subMode != CameraSubMode.VIDEO) {
                        @Suppress("DEPRECATION")
                        val imgCapBuilder = ImageCapture.Builder()
                            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                            .setFlashMode(flashMode)

                        if (!hasHardwareExt) {
                            imgCapBuilder.setTargetAspectRatio(aspectRatio)
                            Camera2Interop.Extender(imgCapBuilder).apply {
                                setCaptureRequestOption(
                                    CaptureRequest.CONTROL_AWB_MODE,
                                    whiteBalance.awbMode
                                )
                                setCaptureRequestOption(
                                    CaptureRequest.NOISE_REDUCTION_MODE,
                                    CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                                )
                                setCaptureRequestOption(
                                    CaptureRequest.EDGE_MODE,
                                    CaptureRequest.EDGE_MODE_HIGH_QUALITY
                                )
                            }
                        }

                        val imgCap = imgCapBuilder.build()
                        imageCapture = imgCap
                        videoCapture = null

                        try {
                            cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                activeSelector,
                                preview,
                                imgCap
                            )
                        } catch (_: Exception) {
                            // Fallback ke baseSelector jika OEM menolak kombinasi extension tertentu
                            activeExtensionBadge = "${subMode.title} (Pixel)"
                            cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                baseSelector,
                                preview,
                                imgCap
                            )
                        }
                    } else {
                        val qualitySelector = QualitySelector.from(
                            selectedQuality.quality,
                            FallbackStrategy.higherQualityOrLowerThan(Quality.SD)
                        )
                        val recorder = Recorder.Builder()
                            .setQualitySelector(qualitySelector)
                            .build()
                        val vidCapBuilder = VideoCapture.Builder(recorder)
                            .setVideoStabilizationEnabled(videoStabilization)

                        Camera2Interop.Extender(vidCapBuilder).apply {
                            setCaptureRequestOption(
                                CaptureRequest.CONTROL_AWB_MODE,
                                whiteBalance.awbMode
                            )
                        }

                        val vidCap = vidCapBuilder.build()
                        videoCapture = vidCap
                        imageCapture = null
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            baseSelector,
                            preview,
                            vidCap
                        )
                    }

                    cameraInstance = boundCamera
                    isAeAfLocked = false
                    focusTapOffset = null

                    boundCamera.cameraInfo.zoomState.value?.let { z ->
                        minZoom = z.minZoomRatio
                        maxZoom = z.maxZoomRatio
                        zoomRatio = z.zoomRatio
                    }
                    val expState = boundCamera.cameraInfo.exposureState
                    if (expState.isExposureCompensationSupported) {
                        minExposure = expState.exposureCompensationRange.lower
                        maxExposure = expState.exposureCompensationRange.upper
                        exposureIndex = expState.exposureCompensationIndex
                    } else {
                        minExposure = 0
                        maxExposure = 0
                        exposureIndex = 0
                    }
                    if (subMode == CameraSubMode.VIDEO && boundCamera.cameraInfo.hasFlashUnit()) {
                        boundCamera.cameraControl.enableTorch(torchEnabled)
                    }
                } catch (e: Exception) {
                    Toast.makeText(context, "Gagal membuka kamera: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }, ContextCompat.getMainExecutor(context))
        }, ContextCompat.getMainExecutor(context))
    }

    DisposableEffect(Unit) {
        onDispose {
            activeRecording?.stop()
        }
    }

    fun triggerTapFocus(tapOffset: Offset, lockFocus: Boolean) {
        val cam = cameraInstance ?: return
        val factory = previewView.meteringPointFactory
        val point = factory.createPoint(tapOffset.x, tapOffset.y)
        val actionBuilder = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        )
        if (lockFocus) {
            actionBuilder.disableAutoCancel()
        } else {
            actionBuilder.setAutoCancelDuration(4, TimeUnit.SECONDS)
        }
        cam.cameraControl.startFocusAndMetering(actionBuilder.build())
        focusTapOffset = tapOffset
        showGcamSliders = true
    }

    fun executeTakePhoto() {
        val capture = imageCapture ?: return
        capture.flashMode = flashMode

        val prefix = when (subMode) {
            CameraSubMode.NIGHT_SIGHT -> "NIGHT"
            CameraSubMode.PORTRAIT -> "PORTRAIT"
            else -> "PXL"
        }
        val fileName = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(System.currentTimeMillis()) + "_$prefix.jpg"

        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/rec0rd!")
            }
        }

        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues
        ).build()

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    val uri = outputFileResults.savedUri ?: return
                    if (pixelHdrEnabled || subMode == CameraSubMode.NIGHT_SIGHT) {
                        isProcessingPhoto = true
                        coroutineScope.launch {
                            PixelImageProcessor.enhancePhotoInPlace(
                                context = context,
                                photoUri = uri,
                                shadowBoost = shadowBoost,
                                isNightSight = (subMode == CameraSubMode.NIGHT_SIGHT)
                            )
                            isProcessingPhoto = false
                            Toast.makeText(
                                context,
                                "Foto HDR+ tersimpan di Pictures/rec0rd!",
                                Toast.LENGTH_SHORT
                            ).show()
                            onMediaSaved(uri, false)
                        }
                    } else {
                        Toast.makeText(
                            context,
                            "Foto tersimpan di Pictures/rec0rd!",
                            Toast.LENGTH_SHORT
                        ).show()
                        onMediaSaved(uri, false)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    isProcessingPhoto = false
                    Toast.makeText(context, "Gagal memotret: ${exception.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    @SuppressLint("MissingPermission")
    fun toggleVideoRecording() {
        val currentRecording = activeRecording
        if (currentRecording != null) {
            currentRecording.stop()
            activeRecording = null
            isRecordingVideo = false
            return
        }

        val capture = videoCapture ?: return
        val fileName = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(System.currentTimeMillis()) + "_VID.mp4"

        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/rec0rd!")
            }
        }

        val outputOptions = MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(contentValues).build()

        var pending = capture.output.prepareRecording(context, outputOptions)
        val hasAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasAudio) {
            pending = pending.withAudioEnabled()
        }

        activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    isRecordingVideo = true
                }
                is VideoRecordEvent.Finalize -> {
                    isRecordingVideo = false
                    activeRecording = null
                    if (!event.hasError()) {
                        val uri = event.outputResults.outputUri
                        Toast.makeText(context, "Video tersimpan di Movies/rec0rd!", Toast.LENGTH_SHORT).show()
                        onMediaSaved(uri, true)
                    } else {
                        Toast.makeText(context, "Error rekam video: ${event.error}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // --- BAR ATAS KHAS PIXEL CAMERA ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    enabled = !isRecordingVideo,
                    onClick = onClose
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Kembali",
                        tint = Color.White
                    )
                }

                IconButton(
                    onClick = {
                        if (subMode != CameraSubMode.VIDEO) {
                            flashMode = when (flashMode) {
                                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                                else -> ImageCapture.FLASH_MODE_OFF
                            }
                            notifySettingsUpdated()
                        } else {
                            torchEnabled = !torchEnabled
                            cameraInstance?.cameraControl?.enableTorch(torchEnabled)
                        }
                    }
                ) {
                    val icon = when {
                        subMode == CameraSubMode.VIDEO && torchEnabled -> Icons.Default.FlashOn
                        subMode == CameraSubMode.VIDEO -> Icons.Default.FlashOff
                        flashMode == ImageCapture.FLASH_MODE_ON -> Icons.Default.FlashOn
                        flashMode == ImageCapture.FLASH_MODE_AUTO -> Icons.Default.FlashAuto
                        else -> Icons.Default.FlashOff
                    }
                    Icon(icon, contentDescription = "Flash", tint = Color.White)
                }
            }

            // Badge Status Engine Aktif (HDR+ / Night Sight / Portrait / EIS) atau Timer REC
            if (subMode == CameraSubMode.VIDEO && isRecordingVideo) {
                val mins = recordingSeconds / 60
                val secs = recordingSeconds % 60
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Red
                ) {
                    Text(
                        text = String.format(Locale.US, "REC %02d:%02d", mins, secs),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF00E5FF).copy(alpha = 0.16f),
                    modifier = Modifier.clickable {
                        showGcamSliders = !showGcamSliders
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = Color(0xFF00E5FF),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = activeExtensionBadge,
                            color = Color(0xFF00E5FF),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (subMode != CameraSubMode.VIDEO) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color.White.copy(alpha = 0.14f),
                        modifier = Modifier.clickable {
                            timerSeconds = when (timerSeconds) {
                                0 -> 3
                                3 -> 5
                                5 -> 10
                                else -> 0
                            }
                            notifySettingsUpdated()
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Timer,
                                contentDescription = "Timer",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (timerSeconds == 0) "Off" else "${timerSeconds}s",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }

                IconButton(
                    onClick = {
                        showGcamSliders = !showGcamSliders
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Brightness6,
                        contentDescription = "Slider GCam",
                        tint = if (showGcamSliders) Color(0xFF00E5FF) else Color.White
                    )
                }

                IconButton(
                    enabled = !isRecordingVideo,
                    onClick = { showSettingsSheet = true }
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Pengaturan Pixel",
                        tint = Color.White
                    )
                }
            }
        }

        // --- VIEWFINDER + TOUCH-TO-FOCUS + HORIZON LEVELER + DUAL SLIDERS ---
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(if (useRatio16x9) 9f / 16f else 3f / 4f)
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            triggerTapFocus(offset, lockFocus = isAeAfLocked)
                        }
                    }
                    .pointerInput(minZoom, maxZoom) {
                        detectTransformGestures { _, _, zoomChange, _ ->
                            if (maxZoom > minZoom) {
                                val nextZoom = (zoomRatio * zoomChange).coerceIn(minZoom, maxZoom)
                                zoomRatio = nextZoom
                                cameraInstance?.cameraControl?.setZoomRatio(nextZoom)
                            }
                        }
                    }
            ) {
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize()
                )

                // Grid 3x3 Rule of Thirds
                if (showGrid) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stroke = 1.dp.toPx()
                        val lineColor = Color.White.copy(alpha = 0.28f)
                        drawLine(lineColor, Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), stroke)
                        drawLine(lineColor, Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), stroke)
                        drawLine(lineColor, Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), stroke)
                        drawLine(lineColor, Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), stroke)
                    }
                }

                // GCam Horizon Leveler (Garis Waterpass Kemiringan di Tengah Layar)
                if (showHorizonLeveler) {
                    val isLevel = abs(rollDegrees) <= 1.5f
                    val levelColor = if (isLevel) Color(0xFF00E5FF) else Color.White.copy(alpha = 0.65f)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val barHalf = 44.dp.toPx()
                        val tickOuter = 58.dp.toPx()

                        // Garis patokan diam kiri & kanan
                        drawLine(
                            color = Color.White.copy(alpha = 0.45f),
                            start = Offset(cx - tickOuter, cy),
                            end = Offset(cx - barHalf - 6.dp.toPx(), cy),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = Color.White.copy(alpha = 0.45f),
                            start = Offset(cx + barHalf + 6.dp.toPx(), cy),
                            end = Offset(cx + tickOuter, cy),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )

                        // Garis kemiringan dinamis mengikuti sensor ponsel
                        rotate(degrees = -rollDegrees, pivot = Offset(cx, cy)) {
                            drawLine(
                                color = levelColor,
                                start = Offset(cx - barHalf, cy),
                                end = Offset(cx + barHalf, cy),
                                strokeWidth = if (isLevel) 3.dp.toPx() else 2.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }

                // Cincin Fokus Tap-to-Focus + Tombol Kunci AE/AF
                focusTapOffset?.let { tap ->
                    val ringRadiusPx = with(density) { 32.dp.toPx() }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.offset {
                            IntOffset(
                                x = (tap.x - ringRadiusPx).roundToInt(),
                                y = (tap.y - ringRadiusPx).roundToInt()
                            )
                        }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .border(
                                    width = 2.dp,
                                    color = if (isAeAfLocked) Color(0xFFFFD54F) else Color(0xFF00E5FF),
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(
                                        if (isAeAfLocked) Color(0xFFFFD54F) else Color(0xFF00E5FF),
                                        CircleShape
                                    )
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color.Black.copy(alpha = 0.7f),
                            modifier = Modifier.clickable {
                                isAeAfLocked = !isAeAfLocked
                                triggerTapFocus(tap, lockFocus = isAeAfLocked)
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isAeAfLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                                    contentDescription = "Kunci AE/AF",
                                    tint = if (isAeAfLocked) Color(0xFFFFD54F) else Color.White,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = if (isAeAfLocked) "AF/AE Terkunci" else "Kunci",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }

                // GCam Dual Sliders (Kecerahan EV & Bayangan HDR+) + White Balance Quick Bar
                androidx.compose.animation.AnimatedVisibility(
                    visible = showGcamSliders,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 12.dp, vertical = 52.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = Color.Black.copy(alpha = 0.72f)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (maxExposure > minExposure) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.Brightness6,
                                        contentDescription = "Kecerahan",
                                        tint = Color(0xFFFFD54F),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "EV",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.width(24.dp)
                                    )
                                    Slider(
                                        value = exposureIndex.toFloat(),
                                        valueRange = minExposure.toFloat()..maxExposure.toFloat(),
                                        onValueChange = { newExp ->
                                            val idx = newExp.roundToInt()
                                            exposureIndex = idx
                                            cameraInstance?.cameraControl?.setExposureCompensationIndex(idx)
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(28.dp)
                                    )
                                    Text(
                                        text = if (exposureIndex > 0) "+$exposureIndex" else "$exposureIndex",
                                        color = Color(0xFFFFD54F),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.width(28.dp)
                                    )
                                }
                            }

                            if (subMode != CameraSubMode.VIDEO) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.Contrast,
                                        contentDescription = "Bayangan HDR+",
                                        tint = Color(0xFF00E5FF),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "HDR",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.width(24.dp)
                                    )
                                    Slider(
                                        value = shadowBoost,
                                        valueRange = 0f..1f,
                                        onValueChange = { valNew ->
                                            shadowBoost = valNew
                                            notifySettingsUpdated()
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(28.dp)
                                    )
                                    Text(
                                        text = "${(shadowBoost * 100).roundToInt()}%",
                                        color = Color(0xFF00E5FF),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.width(34.dp)
                                    )
                                }
                            }

                            // Preset Suhu Warna / White Balance
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                WhiteBalancePreset.entries.forEach { wb ->
                                    val selected = whiteBalance == wb
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) Color(0xFF00E5FF) else Color.White.copy(alpha = 0.12f),
                                        modifier = Modifier.clickable(enabled = !isRecordingVideo) {
                                            whiteBalance = wb
                                            notifySettingsUpdated()
                                        }
                                    ) {
                                        Text(
                                            text = wb.label,
                                            color = if (selected) Color.Black else Color.White,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Quick Zoom Pills ala Pixel Camera (0.6x / 1x / 2x / 4x)
                if (maxZoom > minZoom) {
                    val zoomSteps = buildList {
                        if (minZoom < 0.9f) add(minZoom)
                        add(1f)
                        if (maxZoom >= 2f) add(2f)
                        if (maxZoom >= 4f) add(4f)
                    }
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 10.dp)
                            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        zoomSteps.forEach { targetZ ->
                            val isSelected = abs(zoomRatio - targetZ) < 0.18f
                            val label = if (isSelected) {
                                String.format(Locale.US, "%.1fx", zoomRatio)
                            } else if (targetZ < 1f) {
                                String.format(Locale.US, ".%dx", (targetZ * 10).roundToInt())
                            } else {
                                "${targetZ.roundToInt()}x"
                            }
                            Box(
                                modifier = Modifier
                                    .size(if (isSelected) 34.dp else 28.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isSelected) Color(0xFF00E5FF) else Color.White.copy(alpha = 0.15f)
                                    )
                                    .clickable {
                                        zoomRatio = targetZ
                                        cameraInstance?.cameraControl?.setZoomRatio(targetZ)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    color = if (isSelected) Color.Black else Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // Countdown Timer
            if (countdownRemaining > 0) {
                Text(
                    text = "$countdownRemaining",
                    style = MaterialTheme.typography.displayLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }

            // Indikator HDR+ Processing
            if (isProcessingPhoto) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Black.copy(alpha = 0.8f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = Color(0xFF00E5FF),
                            strokeWidth = 2.5.dp
                        )
                        Text(
                            text = "Memproses Pixel HDR+...",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }

        // --- KONTROL BAWAH: CAROUSEL MODE PIXEL & SHUTTER ---
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Carousel Mode Khas Pixel: Night Sight | Portrait | Kamera HDR+ | Video
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CameraSubMode.entries.forEach { mode ->
                    val selected = subMode == mode
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (selected) Color(0xFF00E5FF).copy(alpha = 0.2f) else Color.Transparent,
                        modifier = Modifier.clickable(enabled = !isRecordingVideo && !isProcessingPhoto) {
                            subMode = mode
                            notifySettingsUpdated()
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val modeIcon = when (mode) {
                                CameraSubMode.NIGHT_SIGHT -> Icons.Default.NightsStay
                                CameraSubMode.PORTRAIT -> Icons.Default.Portrait
                                CameraSubMode.PHOTO -> Icons.Default.PhotoCamera
                                CameraSubMode.VIDEO -> Icons.Default.Videocam
                            }
                            Icon(
                                imageVector = modeIcon,
                                contentDescription = null,
                                tint = if (selected) Color(0xFF00E5FF) else Color.LightGray,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = mode.title,
                                color = if (selected) Color(0xFF00E5FF) else Color.LightGray,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.15f),
                    modifier = Modifier.clickable(enabled = !isRecordingVideo) {
                        showSettingsSheet = true
                    }
                ) {
                    Text(
                        text = if (subMode == CameraSubMode.VIDEO) {
                            selectedQuality.label
                        } else if (useRatio16x9) {
                            "16:9"
                        } else {
                            "4:3"
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                // Tombol Shutter Pixel
                Box(
                    modifier = Modifier
                        .size(74.dp)
                        .border(4.dp, Color.White, CircleShape)
                        .padding(6.dp)
                        .clip(if (isRecordingVideo) RoundedCornerShape(12.dp) else CircleShape)
                        .background(
                            when {
                                subMode == CameraSubMode.VIDEO -> Color.Red
                                subMode == CameraSubMode.NIGHT_SIGHT -> Color(0xFFFFD54F)
                                else -> Color.White
                            }
                        )
                        .clickable(enabled = !isProcessingPhoto) {
                            if (subMode != CameraSubMode.VIDEO) {
                                if (countdownRemaining > 0) return@clickable
                                if (timerSeconds > 0) {
                                    coroutineScope.launch {
                                        for (t in timerSeconds downTo 1) {
                                            countdownRemaining = t
                                            delay(1000L)
                                        }
                                        countdownRemaining = 0
                                        executeTakePhoto()
                                    }
                                } else {
                                    executeTakePhoto()
                                }
                            } else {
                                toggleVideoRecording()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (subMode == CameraSubMode.NIGHT_SIGHT) {
                        Icon(
                            imageVector = Icons.Default.NightsStay,
                            contentDescription = "Night Sight",
                            tint = Color.Black,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                IconButton(
                    enabled = !isRecordingVideo && !isProcessingPhoto,
                    onClick = {
                        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                            CameraSelector.LENS_FACING_FRONT
                        } else {
                            CameraSelector.LENS_FACING_BACK
                        }
                        notifySettingsUpdated()
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Cameraswitch,
                        contentDescription = "Ganti Kamera",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
        }
    }

    // --- BOTTOM SHEET PENGATURAN LENGKAP PIXEL / GCAM ---
    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Pengaturan Pixel Camera / GCam",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Pixel HDR+ Tone Engine", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text("Angkat detail bayangan & pertajam mikrokontras foto", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = pixelHdrEnabled,
                        onCheckedChange = {
                            pixelHdrEnabled = it
                            notifySettingsUpdated()
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Horizon Leveler (Waterpass)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text("Indikator kemiringan 0° di tengah layar", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = showHorizonLeveler,
                        onCheckedChange = {
                            showHorizonLeveler = it
                            notifySettingsUpdated()
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Garis Bantu Grid (3×3)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Switch(
                        checked = showGrid,
                        onCheckedChange = {
                            showGrid = it
                            notifySettingsUpdated()
                        }
                    )
                }

                if (subMode == CameraSubMode.VIDEO) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Stabilisasi Video (EIS / OIS)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        }
                        Switch(
                            checked = videoStabilization,
                            onCheckedChange = {
                                videoStabilization = it
                                notifySettingsUpdated()
                            }
                        )
                    }

                    Text("Resolusi Video Kamera", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VideoQualityOption.entries.forEach { option ->
                            FilterChip(
                                selected = selectedQuality == option,
                                onClick = {
                                    selectedQuality = option
                                    notifySettingsUpdated()
                                },
                                label = { Text(option.label) }
                            )
                        }
                    }
                }

                Text("Rasio Aspek", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = useRatio16x9,
                        onClick = {
                            useRatio16x9 = true
                            notifySettingsUpdated()
                        },
                        label = { Text("16:9 (Layar Penuh)") }
                    )
                    FilterChip(
                        selected = !useRatio16x9,
                        onClick = {
                            useRatio16x9 = false
                            notifySettingsUpdated()
                        },
                        label = { Text("4:3 (Standar)") }
                    )
                }

                if (maxZoom > minZoom) {
                    Text(
                        text = String.format(Locale.US, "Zoom Digital: %.1fx", zoomRatio),
                        style = MaterialTheme.typography.labelLarge
                    )
                    Slider(
                        value = zoomRatio,
                        valueRange = minZoom..maxZoom,
                        onValueChange = { newZoom ->
                            zoomRatio = newZoom
                            cameraInstance?.cameraControl?.setZoomRatio(newZoom)
                        }
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
            }
        }
    }
}
