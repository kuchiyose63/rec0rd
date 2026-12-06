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
    private val bitmapLock = Any()
    private var displayBitmap: Bitmap? = null
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destRect = Rect()

    fun updateFromPixels(pixels: IntArray, w: Int, h: Int) {
        synchronized(bitmapLock) {
            var bmp = displayBitmap
            if (bmp == null || bmp.isRecycled || bmp.width != w || bmp.height != h) {
                bmp?.recycle()
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                displayBitmap = bmp
            }
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        }
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        synchronized(bitmapLock) {
            val bmp = displayBitmap ?: return
            if (bmp.isRecycled) return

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
    }

    fun clear() {
        synchronized(bitmapLock) {
            displayBitmap?.let {
                if (!it.isRecycled) it.recycle()
            }
            displayBitmap = null
        }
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
    private val widthRatios = listOf(0.21f, 0.27f, 0.33f)

    // Precomputed Smoothstep LUT (0..255 -> 0..255) untuk transisi tepi lembut tanpa hitung ulang per piksel
    private val smoothstepLut = IntArray(256) { idx ->
        val conf = idx / 255f
        val t = ((conf - 0.35f) / 0.45f).coerceIn(0f, 1f)
        val smooth = t * t * (3f - 2f * t)
        (smooth * 255f).roundToInt().coerceIn(0, 255)
    }

    // Reusable integer buffers (zero-allocation & zero floating-point blur loop)
    private var pixelBuffer = IntArray(0)
    private var rawAlphaBuffer = IntArray(0)
    private var prevAlphaBuffer = IntArray(0)
    private var rowFadeLut = IntArray(0)
    private var lastBufferW = 0
    private var lastBufferH = 0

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
        val h = if (isCircleShape && currentMode == FacecamMode.FRAMELESS_CAMERA) {
            w
        } else {
            (w * 1.32f).roundToInt()
        }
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
            x = 24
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
            container.setBackgroundColor(Color.TRANSPARENT)
            container.clipToOutline = false
            container.elevation = 0f
            container.foreground = null
        } else {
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

                // Resolusi analisis ringkas (256x340) untuk kecepatan tinggi; GPU bilinear otomatis menghaluskan tampilan
                @Suppress("DEPRECATION")
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(256, 340))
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

    private fun ensureReusableBuffers(w: Int, h: Int) {
        if (lastBufferW != w || lastBufferH != h) {
            lastBufferW = w
            lastBufferH = h
            val total = w * h
            pixelBuffer = IntArray(total)
            rawAlphaBuffer = IntArray(total)
            prevAlphaBuffer = IntArray(total)

            // Tabel gradasi bawah (22% bagian terbawah memudar lembut 256 -> 0) tanpa saveLayer
            val fadeStart = (h * 0.78f).toInt()
            val fadeSpan = (h - fadeStart).coerceAtLeast(1)
            rowFadeLut = IntArray(h) { y ->
                if (y <= fadeStart) {
                    256
                } else {
                    val ratio = 1f - ((y - fadeStart).toFloat() / fadeSpan.toFloat())
                    (ratio * ratio * 256f).roundToInt().coerceIn(0, 256)
                }
            }
        }
    }

    private fun processCutoutFrame(segClient: Segmenter, imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (isProcessingFrame || now - lastProcessedMs < 33L) {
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
                    val total = w * h
                    ensureReusableBuffers(w, h)
                    uprightBmp.getPixels(pixelBuffer, 0, w, 0, 0, w, h)

                    // 1. Konversi masker ML Kit ke alpha 0..255 via LUT
                    for (i in 0 until total) {
                        val idx = (maskBuf.float * 255f).toInt().coerceIn(0, 255)
                        rawAlphaBuffer[i] = smoothstepLut[idx]
                    }

                    // 2. Satu pass fast cross-feathering + temporal anti-flicker + bottom fade
                    for (y in 0 until h) {
                        val rowOffset = y * w
                        val rowFade = rowFadeLut[y]
                        val upOffset = if (y > 0) (y - 1) * w else rowOffset
                        val downOffset = if (y + 1 < h) (y + 1) * w else rowOffset

                        for (x in 0 until w) {
                            val i = rowOffset + x
                            val c = rawAlphaBuffer[i]

                            val feathered = if (c == 0 || c == 255) {
                                c
                            } else {
                                val l = if (x > 0) rawAlphaBuffer[i - 1] else c
                                val r = if (x + 1 < w) rawAlphaBuffer[i + 1] else c
                                val u = rawAlphaBuffer[upOffset + x]
                                val d = rawAlphaBuffer[downOffset + x]
                                (c * 4 + l + r + u + d) shr 3
                            }

                            val blended = (feathered * 3 + prevAlphaBuffer[i]) shr 2
                            prevAlphaBuffer[i] = blended

                            val finalAlpha = (blended * rowFade) shr 8
                            if (finalAlpha <= 4) {
                                pixelBuffer[i] = Color.TRANSPARENT
                            } else if (finalAlpha >= 248) {
                                pixelBuffer[i] = (0xFF shl 24) or (pixelBuffer[i] and 0x00FFFFFF)
                            } else {
                                val rgb = pixelBuffer[i]
                                val r = (((rgb shr 16) and 0xFF) * 228) shr 8
                                val g = (((rgb shr 8) and 0xFF) * 228) shr 8
                                val b = ((rgb and 0xFF) * 228) shr 8
                                pixelBuffer[i] = (finalAlpha shl 24) or (r shl 16) or (g shl 8) or b
                            }
                        }
                    }

                    cutoutView?.updateFromPixels(pixelBuffer, w, h)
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
        lastBufferW = 0
        lastBufferH = 0
    }

    fun switchCamera() {
        if (currentMode == FacecamMode.OFF) return
        isFrontCamera = !isFrontCamera
        lastBufferW = 0
        lastBufferH = 0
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
