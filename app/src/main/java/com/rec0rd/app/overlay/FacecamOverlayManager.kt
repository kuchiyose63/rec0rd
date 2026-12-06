package com.rec0rd.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Shader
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
import kotlin.math.max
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
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val bottomFadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val destRect = Rect()
    private var lastGradientHeight = -1

    init {
        // Software layer ringan khusus untuk gradasi transparan DST_IN di tepi bawah
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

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

        if (lastGradientHeight != height) {
            lastGradientHeight = height
            bottomFadePaint.shader = LinearGradient(
                0f,
                height * 0.78f,
                0f,
                height.toFloat(),
                Color.WHITE,
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }

        val saveCount = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        synchronized(bitmapLock) {
            val bmp = displayBitmap
            if (bmp != null && !bmp.isRecycled) {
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
        // Memudarkan potongan bawah tubuh secara halus agar menyatu dengan latar layar
        canvas.drawRect(0f, height * 0.76f, width.toFloat(), height.toFloat(), bottomFadePaint)
        canvas.restoreToCount(saveCount)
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

    // Reusable buffers untuk menghindari alokasi memori berulang (zero-lag)
    private var pixelBuffer = IntArray(0)
    private var rawMaskBuffer = FloatArray(0)
    private var tempMaskBuffer = FloatArray(0)
    private var blurredMaskBuffer = FloatArray(0)
    private var prevMaskBuffer = FloatArray(0)
    private var lastBufferSize = 0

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

                @Suppress("DEPRECATION")
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(360, 480))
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

    private fun ensureReusableBuffers(totalPixels: Int) {
        if (lastBufferSize != totalPixels) {
            lastBufferSize = totalPixels
            pixelBuffer = IntArray(totalPixels)
            rawMaskBuffer = FloatArray(totalPixels)
            tempMaskBuffer = FloatArray(totalPixels)
            blurredMaskBuffer = FloatArray(totalPixels)
            prevMaskBuffer = FloatArray(totalPixels)
        }
    }

    private fun processCutoutFrame(segClient: Segmenter, imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (isProcessingFrame || now - lastProcessedMs < 40L) {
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
                    ensureReusableBuffers(total)
                    uprightBmp.getPixels(pixelBuffer, 0, w, 0, 0, w, h)

                    // 1. Kurva Smoothstep untuk transisi alpha rambut & bahu yang lembut
                    for (i in 0 until total) {
                        val conf = maskBuf.float
                        val t = ((conf - 0.36f) / 0.44f).coerceIn(0f, 1f)
                        rawMaskBuffer[i] = t * t * (3f - 2f * t)
                    }

                    // 2. Separable Box Blur (radius 2) untuk menghilangkan tepi bergerigi
                    featherMask(rawMaskBuffer, tempMaskBuffer, blurredMaskBuffer, w, h, radius = 2)

                    // 3. Temporal smoothing & anti-halo tepi luar
                    for (i in 0 until total) {
                        val smoothed = blurredMaskBuffer[i] * 0.74f + prevMaskBuffer[i] * 0.26f
                        prevMaskBuffer[i] = smoothed

                        val alpha = (smoothed * 255f).roundToInt().coerceIn(0, 255)
                        if (alpha <= 4) {
                            pixelBuffer[i] = Color.TRANSPARENT
                        } else if (alpha >= 248) {
                            pixelBuffer[i] = (0xFF shl 24) or (pixelBuffer[i] and 0x00FFFFFF)
                        } else {
                            // Sedikit kurangi kecerahan piksel pinggiran agar tidak muncul halo putih dari tembok latar
                            val rgb = pixelBuffer[i]
                            val edgeFactor = 0.85f + 0.15f * (alpha / 255f)
                            val r = (((rgb shr 16) and 0xFF) * edgeFactor).toInt()
                            val g = (((rgb shr 8) and 0xFF) * edgeFactor).toInt()
                            val b = ((rgb and 0xFF) * edgeFactor).toInt()
                            pixelBuffer[i] = (alpha shl 24) or (r shl 16) or (g shl 8) or b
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

    private fun featherMask(
        src: FloatArray,
        temp: FloatArray,
        dst: FloatArray,
        w: Int,
        h: Int,
        radius: Int
    ) {
        val window = (radius * 2 + 1).toFloat()
        // Pass horizontal
        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (dx in -radius..radius) {
                    val sx = (x + dx).coerceIn(0, w - 1)
                    sum += src[rowOffset + sx]
                }
                temp[rowOffset + x] = sum / window
            }
        }
        // Pass vertikal
        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (dy in -radius..radius) {
                    val sy = (y + dy).coerceIn(0, h - 1)
                    sum += temp[sy * w + x]
                }
                dst[rowOffset + x] = sum / window
            }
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
        lastBufferSize = 0
    }

    fun switchCamera() {
        if (currentMode == FacecamMode.OFF) return
        isFrontCamera = !isFrontCamera
        lastBufferSize = 0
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
