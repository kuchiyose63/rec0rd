package com.rec0rd.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

data class FloatingMenuConfig(
    val enabled: Boolean = true,
    val buttonSizeDp: Int = 40,
    val alpha: Float = 0.85f,
    val showLabels: Boolean = true
)

class FloatingOverlayManager(
    private val context: Context,
    private val config: FloatingMenuConfig = FloatingMenuConfig(),
    private val onCycleFacecamMode: () -> Pair<String, String>,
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

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            context.resources.displayMetrics
        ).roundToInt()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(initialCamIcon: String = "📷", initialCamLabel: String = "Cam Off") {
        if (!config.enabled || floatingContainer != null) return

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            alpha = config.alpha
            setPadding(dpToPx(6), dpToPx(6), dpToPx(6), dpToPx(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D918181E"))
                cornerRadius = dpToPx(28).toFloat()
            }
        }

        val (itemMain, btnMain) = createMenuItem("REC", "Menu", Color.parseColor("#FF3B30"))
        val (itemCam, btnCam, lblCam) = createMenuItemWithLabel(initialCamIcon, initialCamLabel, Color.parseColor("#3A3A3C"))
        val (itemFlip, btnFlip) = createMenuItem("🔄", "Balik", Color.parseColor("#3A3A3C"))
        val (itemShape, btnShape) = createMenuItem("🔲", "Bentuk", Color.parseColor("#3A3A3C"))
        val (itemBrush, btnBrush) = createMenuItem("✏️", "Kuas", Color.parseColor("#3A3A3C")).also {
            it.first.alpha = 0.55f
        }
        val (itemColor, btnColor) = createMenuItem("🎨", "Warna", Color.parseColor("#3A3A3C"))
        val (itemClear, btnClear) = createMenuItem("🧹", "Hapus", Color.parseColor("#3A3A3C"))
        val (itemStop, btnStop) = createMenuItem("⏹", "Stop", Color.parseColor("#FF3B30"))

        val toolItems = listOf(itemCam, itemFlip, itemShape, itemBrush, itemColor, itemClear, itemStop)
        toolItems.forEach { it.visibility = View.GONE }

        btnCam.setOnClickListener {
            val (nextIcon, nextLabel) = onCycleFacecamMode()
            btnCam.text = nextIcon
            lblCam.text = nextLabel
        }
        btnFlip.setOnClickListener { onSwitchCamera() }
        btnShape.setOnClickListener { onToggleFacecamShape() }

        btnBrush.setOnClickListener {
            toggleBrushMode()
            itemBrush.alpha = if (isBrushActive) 1.0f else 0.55f
        }

        btnColor.setOnClickListener {
            colorIndex = (colorIndex + 1) % brushColors.size
            val nextColor = brushColors[colorIndex]
            brushView?.setBrushColor(nextColor)
            (btnColor.background as? GradientDrawable)?.setColor(nextColor)
        }

        btnClear.setOnClickListener { brushView?.clearCanvas() }
        btnStop.setOnClickListener { onStopClicked() }

        container.addView(itemMain)
        toolItems.forEach { container.addView(it) }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 260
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
                        toolItems.forEach { it.visibility = vis }
                    }
                    true
                }
                else -> false
            }
        }

        floatingContainer = container
        windowManager.addView(container, params)
    }

    private fun createMenuItem(icon: String, labelText: String, bgColor: Int): Pair<LinearLayout, TextView> {
        val (wrapper, iconBtn, _) = createMenuItemWithLabel(icon, labelText, bgColor)
        return Pair(wrapper, iconBtn)
    }

    private fun createMenuItemWithLabel(
        icon: String,
        labelText: String,
        bgColor: Int
    ): Triple<LinearLayout, TextView, TextView> {
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dpToPx(3), 0, dpToPx(3), 0)
            }
        }

        val btnSizePx = dpToPx(config.buttonSizeDp)
        val iconView = TextView(context).apply {
            text = icon
            textSize = (config.buttonSizeDp * 0.34f).coerceIn(11f, 16f)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(btnSizePx, btnSizePx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bgColor)
            }
        }

        val labelView = TextView(context).apply {
            text = labelText
            textSize = 9f
            setTextColor(Color.parseColor("#E5E5EA"))
            gravity = Gravity.CENTER
            visibility = if (config.showLabels) View.VISIBLE else View.GONE
            setPadding(0, dpToPx(2), 0, 0)
        }

        wrapper.addView(iconView)
        wrapper.addView(labelView)
        return Triple(wrapper, iconView, labelView)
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
            try { windowManager.removeView(it) } catch (_: Exception) {}
            brushView = null
        }
    }

    fun hide() {
        removeBrushView()
        floatingContainer?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            floatingContainer = null
        }
        isBrushActive = false
        isExpanded = false
    }
}
