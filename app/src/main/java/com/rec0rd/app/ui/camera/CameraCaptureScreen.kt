package com.rec0rd.app.ui.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridOff
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

enum class CameraSubMode {
    PHOTO, VIDEO
}

enum class VideoQualityOption(val label: String, val quality: Quality) {
    HD_720("720p HD", Quality.HD),
    FHD_1080("1080p FHD", Quality.FHD),
    UHD_4K("4K UHD", Quality.UHD)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraCaptureScreen(
    onMediaSaved: (Uri, Boolean) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    var hasPermissions by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasPermissions = result[Manifest.permission.CAMERA] == true
    }

    LaunchedEffect(Unit) {
        if (!hasPermissions) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO
                )
            )
        }
    }

    // State mode & custom settings
    var subMode by remember { mutableStateOf(CameraSubMode.PHOTO) }
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var torchEnabled by remember { mutableStateOf(false) }
    var showGrid by remember { mutableStateOf(true) }
    var timerSeconds by remember { mutableIntStateOf(0) }
    var countdownRemaining by remember { mutableIntStateOf(0) }
    var selectedQuality by remember { mutableStateOf(VideoQualityOption.FHD_1080) }
    var useRatio16x9 by remember { mutableStateOf(true) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    // Camera control states
    var cameraInstance by remember { mutableStateOf<Camera?>(null) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var minZoom by remember { mutableFloatStateOf(1f) }
    var maxZoom by remember { mutableFloatStateOf(1f) }
    var exposureIndex by remember { mutableIntStateOf(0) }
    var minExposure by remember { mutableIntStateOf(0) }
    var maxExposure by remember { mutableIntStateOf(0) }

    // Capture & Recording states
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var isRecordingVideo by remember { mutableStateOf(false) }
    var recordingSeconds by remember { mutableLongStateOf(0L) }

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

    // Re-bind CameraX setiap kali lensa, sub-mode, kualitas, atau aspect ratio berubah
    LaunchedEffect(hasPermissions, lensFacing, subMode, selectedQuality, useRatio16x9) {
        if (!hasPermissions) return@LaunchedEffect

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val aspectRatio = if (useRatio16x9) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3

            val preview = Preview.Builder()
                .setTargetAspectRatio(aspectRatio)
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }

            val cameraSelector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            try {
                cameraProvider.unbindAll()
                val boundCamera = if (subMode == CameraSubMode.PHOTO) {
                    val imgCap = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .setTargetAspectRatio(aspectRatio)
                        .setFlashMode(flashMode)
                        .build()
                    imageCapture = imgCap
                    videoCapture = null
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        cameraSelector,
                        preview,
                        imgCap
                    )
                } else {
                    val qualitySelector = QualitySelector.from(
                        selectedQuality.quality,
                        FallbackStrategy.higherQualityOrLowerThan(Quality.SD)
                    )
                    val recorder = Recorder.Builder()
                        .setQualitySelector(qualitySelector)
                        .build()
                    val vidCap = VideoCapture.withOutput(recorder)
                    videoCapture = vidCap
                    imageCapture = null
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        cameraSelector,
                        preview,
                        vidCap
                    )
                }

                cameraInstance = boundCamera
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
    }

    DisposableEffect(Unit) {
        onDispose {
            activeRecording?.stop()
        }
    }

    fun executeTakePhoto() {
        val capture = imageCapture ?: return
        capture.flashMode = flashMode

        val fileName = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(System.currentTimeMillis()) + "_IMG.jpg"

        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/rec0rd")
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
                    val uri = outputFileResults.savedUri
                    Toast.makeText(context, "Foto tersimpan di Pictures/rec0rd", Toast.LENGTH_SHORT).show()
                    if (uri != null) onMediaSaved(uri, false)
                }

                override fun onError(exception: ImageCaptureException) {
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
            .format(System.currentTimeMillis()) + "_CAM.mp4"

        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/rec0rd")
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
                        Toast.makeText(context, "Video tersimpan di Movies/rec0rd", Toast.LENGTH_SHORT).show()
                        onMediaSaved(uri, true)
                    } else {
                        Toast.makeText(context, "Error rekam video: ${event.error}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    if (!hasPermissions) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Izin Kamera Diperlukan",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Aktifkan izin kamera dan mikrofon untuk mengambil foto atau merekam video.",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = {
                    permissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.CAMERA,
                            Manifest.permission.RECORD_AUDIO
                        )
                    )
                }
            ) {
                Text("Berikan Izin")
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Bar atas: Flash, Timer, Grid, dan Custom Settings
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    if (subMode == CameraSubMode.PHOTO) {
                        flashMode = when (flashMode) {
                            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                            else -> ImageCapture.FLASH_MODE_OFF
                        }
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

            if (subMode == CameraSubMode.PHOTO) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.15f),
                    modifier = Modifier.clickable {
                        timerSeconds = when (timerSeconds) {
                            0 -> 3
                            3 -> 5
                            5 -> 10
                            else -> 0
                        }
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.Timer,
                            contentDescription = "Timer",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (timerSeconds == 0) "Off" else "${timerSeconds}s",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            } else if (isRecordingVideo) {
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
            }

            Row {
                IconButton(onClick = { showGrid = !showGrid }) {
                    Icon(
                        imageVector = if (showGrid) Icons.Default.GridOn else Icons.Default.GridOff,
                        contentDescription = "Grid",
                        tint = Color.White
                    )
                }
                IconButton(
                    enabled = !isRecordingVideo,
                    onClick = { showSettingsSheet = true }
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Custom Setting",
                        tint = Color.White
                    )
                }
            }
        }

        // Area Preview Kamera
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(if (useRatio16x9) 9f / 16f else 3f / 4f)
            )

            // Garis bantu 3x3 (Rule of Thirds)
            if (showGrid) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(if (useRatio16x9) 9f / 16f else 3f / 4f)
                ) {
                    val stroke = 1.dp.toPx()
                    val lineColor = Color.White.copy(alpha = 0.35f)
                    drawLine(lineColor, Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), stroke)
                    drawLine(lineColor, Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), stroke)
                    drawLine(lineColor, Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), stroke)
                    drawLine(lineColor, Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), stroke)
                }
            }

            // Countdown Timer overlay
            if (countdownRemaining > 0) {
                Text(
                    text = "$countdownRemaining",
                    style = MaterialTheme.typography.displayLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }

        // Kontrol bawah: Mode Foto/Video & Tombol Shutter
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SingleChoiceSegmentedButtonRow {
                SegmentedButton(
                    selected = subMode == CameraSubMode.PHOTO,
                    enabled = !isRecordingVideo,
                    onClick = { subMode = CameraSubMode.PHOTO },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    icon = { Icon(Icons.Default.PhotoCamera, contentDescription = null) }
                ) {
                    Text("Foto")
                }
                SegmentedButton(
                    selected = subMode == CameraSubMode.VIDEO,
                    enabled = !isRecordingVideo,
                    onClick = { subMode = CameraSubMode.VIDEO },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    icon = { Icon(Icons.Default.Videocam, contentDescription = null) }
                ) {
                    Text("Video")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Info resolusi / rasio aktif
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.15f),
                    modifier = Modifier.clickable(enabled = !isRecordingVideo) {
                        showSettingsSheet = true
                    }
                ) {
                    Text(
                        text = if (subMode == CameraSubMode.VIDEO) selectedQuality.label else if (useRatio16x9) "16:9" else "4:3",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                // Tombol Shutter utama
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .border(4.dp, Color.White, CircleShape)
                        .padding(6.dp)
                        .clip(if (isRecordingVideo) RoundedCornerShape(12.dp) else CircleShape)
                        .background(if (subMode == CameraSubMode.VIDEO) Color.Red else Color.White)
                        .clickable {
                            if (subMode == CameraSubMode.PHOTO) {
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
                        }
                )

                // Tombol Switch Kamera Depan / Belakang
                IconButton(
                    enabled = !isRecordingVideo,
                    onClick = {
                        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                            CameraSelector.LENS_FACING_FRONT
                        } else {
                            CameraSelector.LENS_FACING_BACK
                        }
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

    // Bottom Sheet Custom Settings Kamera
    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Pengaturan Kamera",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                // Aspect Ratio
                Text("Rasio Aspek", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = useRatio16x9,
                        onClick = { useRatio16x9 = true },
                        label = { Text("16:9 (Layar Penuh)") }
                    )
                    FilterChip(
                        selected = !useRatio16x9,
                        onClick = { useRatio16x9 = false },
                        label = { Text("4:3 (Standar)") }
                    )
                }

                // Resolusi Video
                if (subMode == CameraSubMode.VIDEO) {
                    Text("Resolusi Video Kamera", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VideoQualityOption.entries.forEach { option ->
                            FilterChip(
                                selected = selectedQuality == option,
                                onClick = { selectedQuality = option },
                                label = { Text(option.label) }
                            )
                        }
                    }
                }

                // Zoom Slider
                if (maxZoom > minZoom) {
                    Text(
                        text = String.format(Locale.US, "Zoom: %.1fx", zoomRatio),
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

                // Exposure (EV) Slider
                if (maxExposure > minExposure) {
                    Text(
                        text = "Kecerahan (EV): $exposureIndex",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Slider(
                        value = exposureIndex.toFloat(),
                        valueRange = minExposure.toFloat()..maxExposure.toFloat(),
                        onValueChange = { newExp ->
                            val idx = newExp.toInt()
                            exposureIndex = idx
                            cameraInstance?.cameraControl?.setExposureCompensationIndex(idx)
                        }
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}
