package com.rec0rd.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class FloatingOverlayManager(
    private val context: Context,
    private val onCycleFacecamMode: () -> String,
    private val onSwitchCamera: () -> Unit,
    private val onToggleFacecamShape: () -> Unit,
    private val onStopClicked: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var floatingContainer: LinearLayout? = null
    private var brushView: BrushOverlayView? = null
    private var isBrushActive = false
    private var isExpanded = false
    private var colorIndex = 0

    private val brushColors = listOf(
        Color.parseColor("#FF3B30"),
        Color.parseColor("#FFCC00"),
        Color.parseColor("#34C759"),
        Color.parseColor("#007AFF")
    )

    private val overlayType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    @SuppressLint("ClickableViewAccessibility")
    fun show(initialCamLabel: String = "📷") {
        if (floatingContainer != null) return

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(14, 10, 14, 10)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC1C1C1E"))
                cornerRadius = 60f
            }
        }

        val btnMain = createBubbleButton("REC", Color.parseColor("#FF3B30"))
        val btnCam = createBubbleButton(initialCamLabel, Color.parseColor("#3A3A3C")).apply {
            visibility = View.GONE
        }
        val btnFlip = createBubbleButton("🔄", Color.parseColor("#3A3A3C")).apply {
            visibility = View.GONE
        }
        val btnShape = createBubbleButton("🔲", Color.parseColor("#3A3A3C")).apply {
            visibility = View.GONE
        }
        val btnBrush = createBubbleButton("✏️", Color.parseColor("#3A3A3C")).apply {
            visibility = View.GONE
            alpha = 0.5f
        }
        val btnColor = createBubbleButton("🎨", Color.parseColor("#3A3A3C")).apply {
            visibility = View.GONE
        }
        val btnClear = createBubbleButton("🧹", Color.parseColor("#3A3A3C")).apply {
            visibility = View.GONE
        }
        val btnStop = createBubbleButton("⏹", Color.parseColor("#FF3B30")).apply {
            visibility = View.GONE
        }

        btnCam.setOnClickListener {
            btnCam.text = onCycleFacecamMode()
        }

        btnFlip.setOnClickListener {
            onSwitchCamera()
        }

        btnShape.setOnClickListener {
            onToggleFacecamShape()
        }

        btnBrush.setOnClickListener {
            toggleBrushMode()
            btnBrush.alpha = if (isBrushActive) 1.0f else 0.5f
        }

        btnColor.setOnClickListener {
            colorIndex = (colorIndex + 1) % brushColors.size
            val nextColor = brushColors[colorIndex]
            brushView?.setBrushColor(nextColor)
            (btnColor.background as? GradientDrawable)?.setColor(nextColor)
        }

        btnClear.setOnClickListener {
            brushView?.clearCanvas()
        }

        btnStop.setOnClickListener {
            onStopClicked()
        }

        container.addView(btnMain)
        container.addView(btnCam)
        container.addView(btnFlip)
        container.addView(btnShape)
        container.addView(btnBrush)
        container.addView(btnColor)
        container.addView(btnClear)
        container.addView(btnStop)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 30
            y = 300
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        btnMain.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(container, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val diffX = abs(event.rawX - initialTouchX)
                    val diffY = abs(event.rawY - initialTouchY)
                    if (diffX < 15 && diffY < 15) {
                        isExpanded = !isExpanded
                        val vis = if (isExpanded) View.VISIBLE else View.GONE
                        btnCam.visibility = vis
                        btnFlip.visibility = vis
                        btnShape.visibility = vis
                        btnBrush.visibility = vis
                        btnColor.visibility = vis
                        btnClear.visibility = vis
                        btnStop.visibility = vis
                    }
                    true
                }
                else -> false
            }
        }

        floatingContainer = container
        windowManager.addView(container, params)
    }

    private fun createBubbleButton(label: String, bgColor: Int): TextView {
        return TextView(context).apply {
            text = label
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            val size = 76
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins(4, 0, 4, 0)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bgColor)
            }
        }
    }

    private fun toggleBrushMode() {
        if (isBrushActive) {
            removeBrushView()
            isBrushActive = false
        } else {
            val canvasView = BrushOverlayView(context)
            val brushParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            )
            windowManager.addView(canvasView, brushParams)
            brushView = canvasView

            floatingContainer?.let { menu ->
                val currentParams = menu.layoutParams
                windowManager.removeView(menu)
                windowManager.addView(menu, currentParams)
            }
            isBrushActive = true
        }
    }

    private fun removeBrushView() {
        brushView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
            brushView = null
        }
    }

    fun hide() {
        removeBrushView()
        floatingContainer?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
            floatingContainer = null
        }
        isBrushActive = false
        isExpanded = false
    }
}
