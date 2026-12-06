package com.rec0rd.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlin.math.abs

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

    var currentMode = FacecamMode.OFF
        private set
    private var isFrontCamera = true
    private var isCircleShape = false
    private var sizeIndex = 1
    private val sizeOptions = listOf(260, 340, 440)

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
            bindCamera()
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
            x = 40
            y = 220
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

    private fun bindCamera() {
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
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {}
        cameraProvider = null
        previewView = null
    }

    fun switchCamera() {
        if (currentMode != FacecamMode.REAL_CAMERA) return
        isFrontCamera = !isFrontCamera
        bindCamera()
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
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
        }
        containerView = null
        currentMode = FacecamMode.OFF
    }
}
