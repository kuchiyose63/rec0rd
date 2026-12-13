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
    private val widthRatios = listOf(0.22f, 0.28f, 0.34f)

    // LUT dengan pemangkasan halo latar (mulai dari confidence 0.50f agar pinggiran tembok terbuang)
    private val alphaLut = IntArray(256) { idx ->
        val conf = idx / 255f
        val t = ((conf - 0.50f) / 0.42f).coerceIn(0f, 1f)
        val smooth = t * t * (3f - 2f * t)
        (smooth * 255f).roundToInt().coerceIn(0, 255)
    }

    // Buffer daur ulang (zero-allocation per frame)
    private var pixelBuffer = IntArray(0)
    private var rawAlphaBuffer = IntArray(0)
    private var tempAlphaBuffer = IntArray(0)
    private var blurAlphaBuffer = IntArray(0)
    private var prevAlphaBuffer = IntArray(0)
    private var rowFadeLut = IntArray(0)
    private var colFadeLut = IntArray(0)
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
        val w = (baseShortSide * widthRatios[sizeIndex]).roundToInt().coerceAtLeast(156)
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
                    .setTargetResolution(Size(320, 426))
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
            tempAlphaBuffer = IntArray(total)
            blurAlphaBuffer = IntArray(total)
            prevAlphaBuffer = IntArray(total)

            // Pudaran bawah 24% agar torso melebur lembut ke latar layar
            val fadeStartY = (h * 0.76f).toInt()
            val fadeSpanY = (h - fadeStartY).coerceAtLeast(1)
            rowFadeLut = IntArray(h) { y ->
                if (y <= fadeStartY) {
                    256
                } else {
                    val ratio = 1f - ((y - fadeStartY).toFloat() / fadeSpanY.toFloat())
                    (ratio * ratio * 256f).roundToInt().coerceIn(0, 256)
                }
            }

            // Pudaran tepi kiri & kanan 7% agar bahu yang menyentuh sisi kamera tidak terpotong garis lurus
            val sideMargin = (w * 0.07f).toInt().coerceAtLeast(1)
            colFadeLut = IntArray(w) { x ->
                val distEdge = min(x, w - 1 - x)
                if (distEdge >= sideMargin) {
                    256
                } else {
                    val ratio = distEdge.toFloat() / sideMargin.toFloat()
                    (ratio * ratio * 256f).roundToInt().coerceIn(0, 256)
                }
            }
        }
    }

    private fun processCutoutFrame(segClient: Segmenter, imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (isProcessingFrame || now - lastProcessedMs < 35L) {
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

                    for (i in 0 until total) {
                        val idx = (maskBuf.float * 255f).toInt().coerceIn(0, 255)
                        rawAlphaBuffer[i] = alphaLut[idx]
                    }

                    // 2-pass O(1) sliding-window box blur (radius 4) untuk transisi rambut & bahu yang lembut
                    fastBoxBlurHorizontal(rawAlphaBuffer, tempAlphaBuffer, w, h, radius = 4)
                    fastBoxBlurVertical(tempAlphaBuffer, blurAlphaBuffer, w, h, radius = 4)

                    for (y in 0 until h) {
                        val rowOffset = y * w
                        val rFade = rowFadeLut[y]
                        for (x in 0 until w) {
                            val i = rowOffset + x
                            val smoothed = (blurAlphaBuffer[i] * 3 + prevAlphaBuffer[i]) shr 2
                            prevAlphaBuffer[i] = smoothed

                            val edgeFade = (rFade * colFadeLut[x]) shr 8
                            val finalAlpha = (smoothed * edgeFade) shr 8

                            if (finalAlpha <= 5) {
                                pixelBuffer[i] = Color.TRANSPARENT
                            } else if (finalAlpha >= 246) {
                                pixelBuffer[i] = (0xFF shl 24) or (pixelBuffer[i] and 0x00FFFFFF)
                            } else {
                                // Redam bias cahaya latar belakang pada piksel pinggiran rambut/bahu
                                val rgb = pixelBuffer[i]
                                val dim = 205 + ((finalAlpha * 50) shr 8)
                                val r = (((rgb shr 16) and 0xFF) * dim) shr 8
                                val g = (((rgb shr 8) and 0xFF) * dim) shr 8
                                val b = ((rgb and 0xFF) * dim) shr 8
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

    private fun fastBoxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val window = radius * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var sum = src[row] * (radius + 1)
            for (i in 1..radius) {
                sum += src[row + min(i, w - 1)]
            }
            for (x in 0 until w) {
                dst[row + x] = sum / window
                val addIdx = min(x + radius + 1, w - 1)
                val subIdx = (x - radius).coerceAtLeast(0)
                sum += src[row + addIdx] - src[row + subIdx]
            }
        }
    }

    private fun fastBoxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val window = radius * 2 + 1
        for (x in 0 until w) {
            var sum = src[x] * (radius + 1)
            for (i in 1..radius) {
                sum += src[min(i, h - 1) * w + x]
            }
            for (y in 0 until h) {
                dst[y * w + x] = sum / window
                val addIdx = min(y + radius + 1, h - 1)
                val subIdx = (y - radius).coerceAtLeast(0)
                sum += src[addIdx * w + x] - src[subIdx * w + x]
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
