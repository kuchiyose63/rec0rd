package com.rec0rd.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.rec0rd.app.util.DeviceCapabilities
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

enum class FacecamMode {
    OFF,
    FRAMELESS_CAMERA,
    CUTOUT_CAMERA
}

class CutoutCanvasView(context: Context) : View(context) {
    private var currentBitmap: Bitmap? = null
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destRect = Rect()

    fun updateFrame(bitmap: Bitmap) {
        val old = currentBitmap
        currentBitmap = bitmap
        if (old != null && old != bitmap && !old.isRecycled) {
            old.recycle()
        }
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = currentBitmap ?: return
        if (bmp.isRecycled || width <= 0 || height <= 0) return

        // Center-crop agar proporsi wajah selalu pas memenuhi area jendela
        val viewRatio = width.toFloat() / height.toFloat()
        val bmpRatio = bmp.width.toFloat() / bmp.height.toFloat()

        if (bmpRatio > viewRatio) {
            val scaledW = (height * bmpRatio).roundToInt()
            val offsetX = (width - scaledW) / 2
            destRect.set(offsetX, 0, offsetX + scaledW, height)
        } else {
            val scaledH = (width / bmpRatio).roundToInt()
            val offsetY = (height - scaledH) / 2
            destRect.set(0, offsetY, width, offsetY + scaledH)
        }

        canvas.drawBitmap(bmp, null, destRect, bitmapPaint)
    }

    fun clear() {
        currentBitmap?.let {
            if (!it.isRecycled) it.recycle()
        }
        currentBitmap = null
    }
}

class FacecamOverlayManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var containerView: FrameLayout? = null
    private var previewView: PreviewView? = null
    private var cutoutView: CutoutCanvasView? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var analysisExecutor: ExecutorService? = null
    private var segmenter: Segmenter? = null

    var currentMode = FacecamMode.OFF
        private set
    private var isFrontCamera = true
    private var isCircleShape = false
    private var sizeIndex = 0
    private val widthRatios = listOf(0.20f, 0.26f, 0.32f)

    @Volatile
    private var lastProcessedMs = 0L
    @Volatile
    private var isProcessingFrame = false

    private val overlayType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    fun setMode(mode: FacecamMode, hasCameraPerm: Boolean) {
        if (mode == FacecamMode.OFF || !hasCameraPerm) {
            hide()
            return
        }

        currentMode = mode
        ensureContainer()
        updateContainerStyle()

        val container = containerView ?: return
        container.removeAllViews()
        unbindCamera()

        if (mode == FacecamMode.FRAMELESS_CAMERA) {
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
            bindFramelessCamera()
        } else if (mode == FacecamMode.CUTOUT_CAMERA) {
            val view = CutoutCanvasView(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            cutoutView = view
            container.addView(view)
            bindCutoutCamera()
        }
    }

    private fun computeDimensions(): Pair<Int, Int> {
        val (screenW, screenH) = DeviceCapabilities.getRealScreenSize(context)
        val baseShortSide = min(screenW, screenH)
        val w = (baseShortSide * widthRatios[sizeIndex]).roundToInt().coerceAtLeast(150)
        val h = if (isCircleShape) w else (w * 1.30f).roundToInt()
        return Pair(w, h)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureContainer() {
        if (containerView != null) return

        val (initW, initH) = computeDimensions()
        val container = FrameLayout(context)

        val params = WindowManager.LayoutParams(
            initW,
            initH,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 28
            y = 180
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

    private fun updateContainerStyle() {
        val container = containerView ?: return
        val (w, h) = computeDimensions()
        val params = container.layoutParams as WindowManager.LayoutParams
        params.width = w
        params.height = h
        windowManager.updateViewLayout(container, params)

        if (currentMode == FacecamMode.CUTOUT_CAMERA) {
            // Transparan total tanpa bingkai kotak agar menyatu langsung dengan layar
            container.setBackgroundColor(Color.TRANSPARENT)
            container.clipToOutline = false
            container.elevation = 0f
            container.foreground = null
        } else {
            // Mode Frameless: sudut membulat bersih dengan garis tepi sangat tipis
            container.setBackgroundColor(Color.TRANSPARENT)
            container.clipToOutline = true
            container.elevation = 8f
            container.foreground = GradientDrawable().apply {
                setStroke(2, Color.parseColor("#55FFFFFF"))
                if (isCircleShape) {
                    shape = GradientDrawable.OVAL
                } else {
                    cornerRadius = 28f
                }
            }
            applyOutlineShape(container)
        }
    }

    private fun bindFramelessCamera() {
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

    private fun bindCutoutCamera() {
        val options = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .build()
        val segClient = Segmentation.getClient(options)
        segmenter = segClient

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
                    .setTargetResolution(Size(240, 320))
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(executor) { imageProxy ->
                    processCutoutFrame(segClient, imageProxy)
                }

                val selector = if (isFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                provider.bindToLifecycle(lifecycleOwner, selector, analysis)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun processCutoutFrame(segClient: Segmenter, imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        // Batasi maksimal ~24 FPS (42ms) agar CPU tetap adem & UI responsif
        if (isProcessingFrame || now - lastProcessedMs < 42L) {
            imageProxy.close()
            return
        }

        val uprightBmp = extractUprightBitmap(imageProxy, isFrontCamera)
        imageProxy.close()

        if (uprightBmp == null) return

        isProcessingFrame = true
        lastProcessedMs = now

        val inputImage = InputImage.fromBitmap(uprightBmp, 0)
        segClient.process(inputImage)
            .addOnSuccessListener { mask ->
                val w = uprightBmp.width
                val h = uprightBmp.height
                val maskW = mask.width
                val maskH = mask.height
                val maskBuf = mask.buffer
                maskBuf.rewind()

                if (maskW == w && maskH == h) {
                    val pixels = IntArray(w * h)
                    uprightBmp.getPixels(pixels, 0, w, 0, 0, w, h)

                    for (i in pixels.indices) {
                        val conf = maskBuf.float
                        if (conf < 0.35f) {
                            pixels[i] = Color.TRANSPARENT
                        } else if (conf < 0.72f) {
                            val alpha = (((conf - 0.35f) / 0.37f) * 255f).toInt().coerceIn(0, 255)
                            pixels[i] = (alpha shl 24) or (pixels[i] and 0x00FFFFFF)
                        }
                    }

                    val cutoutBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    cutoutBmp.setPixels(pixels, 0, w, 0, 0, w, h)
                    cutoutView?.updateFrame(cutoutBmp)
                }
                uprightBmp.recycle()
            }
            .addOnFailureListener {
                uprightBmp.recycle()
            }
            .addOnCompleteListener {
                isProcessingFrame = false
            }
    }

    private fun extractUprightBitmap(imageProxy: ImageProxy, mirror: Boolean): Bitmap? {
        return try {
            val plane = imageProxy.planes[0]
            val buffer = plane.buffer
            buffer.rewind()

            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val w = imageProxy.width
            val h = imageProxy.height
            val rowPadding = rowStride - pixelStride * w

            val paddedBmp = Bitmap.createBitmap(
                w + rowPadding / pixelStride,
                h,
                Bitmap.Config.ARGB_8888
            )
            paddedBmp.copyPixelsFromBuffer(buffer)

            val croppedBmp = if (rowPadding == 0) {
                paddedBmp
            } else {
                Bitmap.createBitmap(paddedBmp, 0, 0, w, h).also { paddedBmp.recycle() }
            }

            val rotation = imageProxy.imageInfo.rotationDegrees
            if (rotation == 0 && !mirror) {
                croppedBmp
            } else {
                val matrix = Matrix().apply {
                    if (rotation != 0) postRotate(rotation.toFloat())
                    if (mirror) postScale(-1f, 1f)
                }
                Bitmap.createBitmap(croppedBmp, 0, 0, croppedBmp.width, croppedBmp.height, matrix, true)
                    .also { croppedBmp.recycle() }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun unbindCamera() {
        try { cameraProvider?.unbindAll() } catch (_: Exception) {}
        try { segmenter?.close() } catch (_: Exception) {}
        try { analysisExecutor?.shutdownNow() } catch (_: Exception) {}
        cutoutView?.clear()
        cameraProvider = null
        segmenter = null
        analysisExecutor = null
        previewView = null
        cutoutView = null
        isProcessingFrame = false
    }

    fun switchCamera() {
        if (currentMode == FacecamMode.OFF) return
        isFrontCamera = !isFrontCamera
        if (currentMode == FacecamMode.FRAMELESS_CAMERA) {
            bindFramelessCamera()
        } else {
            bindCutoutCamera()
        }
    }

    fun toggleShape() {
        if (currentMode != FacecamMode.FRAMELESS_CAMERA) return
        isCircleShape = !isCircleShape
        updateContainerStyle()
    }

    private fun cycleSize() {
        sizeIndex = (sizeIndex + 1) % widthRatios.size
        updateContainerStyle()
    }

    private fun applyOutlineShape(view: View) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                if (isCircleShape) {
                    outline.setOval(0, 0, v.width, v.height)
                } else {
                    outline.setRoundRect(0, 0, v.width, v.height, 28f)
                }
            }
        }
    }

    fun hide() {
        unbindCamera()
        containerView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        containerView = null
        currentMode = FacecamMode.OFF
    }
}
