package com.rec0rd.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class FacecamMode {
    OFF,
    CAT_AVATAR,
    REAL_CAMERA
}

class FacecamOverlayManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var containerView: FrameLayout? = null
    private var previewView: PreviewView? = null
    private var catAvatarView: CatAvatarView? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var analysisExecutor: ExecutorService? = null
    private var faceDetector: FaceDetector? = null

    var currentMode = FacecamMode.OFF
        private set
    private var isFrontCamera = true
    private var isCircleShape = false
    private var sizeIndex = 1
    private val sizeOptions = listOf(280, 360, 460)

    private val overlayType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    @SuppressLint("ClickableViewAccessibility")
    fun setMode(mode: FacecamMode, hasCameraPerm: Boolean) {
        if (mode == FacecamMode.OFF) {
            hide()
            return
        }
        if (mode == FacecamMode.REAL_CAMERA && !hasCameraPerm) {
            return
        }

        currentMode = mode
        ensureContainer()

        val container = containerView ?: return
        container.removeAllViews()
        unbindCamera()

        if (mode == FacecamMode.CAT_AVATAR) {
            val catView = CatAvatarView(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            catAvatarView = catView
            container.addView(catView)

            if (hasCameraPerm) {
                bindFaceTrackingAnalysis()
            }
        } else if (mode == FacecamMode.REAL_CAMERA) {
            catAvatarView = null
            val preview = PreviewView(context).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            previewView = preview
            container.addView(preview)
            bindRealCamera()
        }
    }

    fun updateVoiceAmplitude(amplitude: Float) {
        catAvatarView?.updateAmplitude(amplitude)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureContainer() {
        if (containerView != null) return

        val currentSize = sizeOptions[sizeIndex]
        val container = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            clipToOutline = true
            elevation = 16f
            foreground = GradientDrawable().apply {
                setStroke(6, Color.WHITE)
                if (isCircleShape) {
                    shape = GradientDrawable.OVAL
                } else {
                    cornerRadius = 36f
                }
            }
        }

        applyOutlineShape(container)

        val params = WindowManager.LayoutParams(
            currentSize,
            currentSize,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 36
            y = 200
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX - (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(container, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val diffX = abs(event.rawX - initialTouchX)
                    val diffY = abs(event.rawY - initialTouchY)
                    if (diffX < 15 && diffY < 15) {
                        cycleSize()
                    }
                    true
                }
                else -> false
            }
        }

        containerView = container
        windowManager.addView(container, params)
    }

    private fun bindFaceTrackingAnalysis() {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .enableTracking()
            .build()

        val detector = FaceDetection.getClient(options)
        faceDetector = detector

        val executor = Executors.newSingleThreadExecutor()
        analysisExecutor = executor

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                val provider = cameraProviderFuture.get()
                cameraProvider = provider
                provider.unbindAll()

                @Suppress("DEPRECATION")
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(320, 240))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(executor) { imageProxy ->
                    processFaceFrame(detector, imageProxy)
                }

                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    analysis
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    @OptIn(ExperimentalGetImage::class)
    private fun processFaceFrame(detector: FaceDetector, imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }

        val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        detector.process(image)
            .addOnSuccessListener { faces ->
                val face = faces.firstOrNull()
                if (face != null) {
                    val leftEye = face.leftEyeOpenProbability ?: 1f
                    val rightEye = face.rightEyeOpenProbability ?: 1f

                    // Hitung bukaan mulut dari landmark bibir & hidung
                    var mouthRatio = 0f
                    val mouthBottom = face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position
                    val mouthLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
                    val mouthRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
                    val noseBase = face.getLandmark(FaceLandmark.NOSE_BASE)?.position

                    if (mouthBottom != null && mouthLeft != null && mouthRight != null && noseBase != null) {
                        val mouthWidth = max(1f, hypot(mouthRight.x - mouthLeft.x, mouthRight.y - mouthLeft.y))
                        val noseToChin = hypot(mouthBottom.x - noseBase.x, mouthBottom.y - noseBase.y)
                        val ratio = noseToChin / mouthWidth
                        mouthRatio = min(1f, max(0f, (ratio - 0.52f) * 3.8f))
                    }

                    catAvatarView?.updateFaceTracking(
                        targetYaw = face.headEulerAngleY,
                        targetPitch = face.headEulerAngleX,
                        targetRoll = face.headEulerAngleZ,
                        targetLeftEye = leftEye,
                        targetRightEye = rightEye,
                        targetCamMouth = mouthRatio
                    )
                } else {
                    catAvatarView?.onFaceLost()
                }
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    }

    private fun bindRealCamera() {
        val preview = previewView ?: return
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)

        cameraProviderFuture.addListener({
            try {
                val provider = cameraProviderFuture.get()
                cameraProvider = provider
                provider.unbindAll()

                val previewUseCase = Preview.Builder().build().also {
                    it.setSurfaceProvider(preview.surfaceProvider)
                }

                val selector = if (isFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                provider.bindToLifecycle(lifecycleOwner, selector, previewUseCase)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun unbindCamera() {
        try { cameraProvider?.unbindAll() } catch (_: Exception) {}
        try { faceDetector?.close() } catch (_: Exception) {}
        try { analysisExecutor?.shutdownNow() } catch (_: Exception) {}
        cameraProvider = null
        faceDetector = null
        analysisExecutor = null
        previewView = null
    }

    fun switchCamera() {
        if (currentMode != FacecamMode.REAL_CAMERA) return
        isFrontCamera = !isFrontCamera
        bindRealCamera()
    }

    fun toggleShape() {
        if (currentMode == FacecamMode.OFF) return
        isCircleShape = !isCircleShape
        containerView?.let { container ->
            applyOutlineShape(container)
            container.foreground = GradientDrawable().apply {
                setStroke(6, Color.WHITE)
                if (isCircleShape) {
                    shape = GradientDrawable.OVAL
                } else {
                    cornerRadius = 36f
                }
            }
        }
    }

    private fun cycleSize() {
        val container = containerView ?: return
        sizeIndex = (sizeIndex + 1) % sizeOptions.size
        val newSize = sizeOptions[sizeIndex]
        val params = container.layoutParams as WindowManager.LayoutParams
        params.width = newSize
        params.height = newSize
        windowManager.updateViewLayout(container, params)
        container.invalidateOutline()
    }

    private fun applyOutlineShape(view: View) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                if (isCircleShape) {
                    outline.setOval(0, 0, v.width, v.height)
                } else {
                    outline.setRoundRect(0, 0, v.width, v.height, 36f)
                }
            }
        }
    }

    fun hide() {
        unbindCamera()
        catAvatarView = null
        containerView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        containerView = null
        currentMode = FacecamMode.OFF
    }
}
