package com.rec0rd.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.max
import kotlin.math.min

class CatAvatarView(context: Context) : View(context) {

    // Parameter animasi real-time (smoothed)
    private var yaw = 0f          // Tengok kiri/kanan (-35..35)
    private var pitch = 0f        // Angguk atas/bawah (-25..25)
    private var roll = 0f         // Miring kepala (-35..35)
    private var leftEyeOpen = 1f  // 0f = merem, 1f = melek
    private var rightEyeOpen = 1f
    private var mouthOpen = 0f    // 0f..1f gabungan mulut kamera + suara mic
    private var micLevel = 0f
    private var camMouth = 0f
    private var hasFaceLock = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#181820") }
    private val chairAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#6C2BD9") }
    private val furBasePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val furShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#7A3E0E") }
    private val muzzlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F5D0A9") }
    private val innerEarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF9EB5") }

    private val irisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#00E676") }
    private val pupilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0D0D12") }
    private val eyelidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#B5651D") }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    private val headsetBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1C1C24")
        style = Paint.Style.STROKE
        strokeWidth = 14f
        strokeCap = Paint.Cap.ROUND
    }
    private val earCupPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1C1C24") }
    private val neonCyanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val glassesFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2B2B33")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val glassesTintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4400E5FF")
        style = Paint.Style.FILL
    }
    private val mouthInsidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#4A0816") }
    private val tonguePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF5E7E") }
    private val whiskerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF8E7")
        strokeWidth = 2.5f
        strokeCap = Paint.Cap.ROUND
    }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun updateFaceTracking(
        targetYaw: Float,
        targetPitch: Float,
        targetRoll: Float,
        targetLeftEye: Float,
        targetRightEye: Float,
        targetCamMouth: Float
    ) {
        hasFaceLock = true
        // Kamera depan mirror, jadi balik arah yaw & roll agar natural
        yaw = yaw * 0.45f + (-targetYaw) * 0.55f
        pitch = pitch * 0.45f + targetPitch * 0.55f
        roll = roll * 0.45f + (-targetRoll) * 0.55f
        leftEyeOpen = leftEyeOpen * 0.35f + targetLeftEye * 0.65f
        rightEyeOpen = rightEyeOpen * 0.35f + targetRightEye * 0.65f
        camMouth = targetCamMouth
        mouthOpen = max(micLevel, camMouth)
        postInvalidate()
    }

    fun onFaceLost() {
        hasFaceLock = false
        yaw *= 0.85f
        pitch *= 0.85f
        roll *= 0.85f
        leftEyeOpen = 1f
        rightEyeOpen = 1f
        camMouth = 0f
        postInvalidate()
    }

    fun updateAmplitude(amplitude: Float) {
        micLevel = micLevel * 0.35f + amplitude * 0.65f
        mouthOpen = max(micLevel, camMouth)
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f

        // 1. Latar studio gaming neon
        bgPaint.shader = LinearGradient(
            0f, 0f, w, h,
            Color.parseColor("#1D0B38"),
            Color.parseColor("#0A192F"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // 2. Kursi Gaming di belakang (sedikit bergeser paralaks berlawanan arah kepala)
        val bgShiftX = -yaw * 0.4f
        canvas.drawRoundRect(
            cx - w * 0.36f + bgShiftX, h * 0.25f,
            cx + w * 0.36f + bgShiftX, h * 1.05f,
            48f, 48f, chairPaint
        )
        canvas.drawRoundRect(
            cx - w * 0.31f + bgShiftX, h * 0.30f,
            cx + w * 0.31f + bgShiftX, h * 0.95f,
            36f, 36f, chairAccentPaint
        )

        // Hitung pergeseran 2.5D berdasarkan rotasi kepala (Yaw & Pitch)
        val parallaxX = (yaw / 35f) * (w * 0.09f)
        val parallaxY = (-pitch / 25f) * (h * 0.07f)
        val headR = w * 0.27f
        val headCenterX = cx + parallaxX * 0.5f
        val headCenterY = cy + h * 0.06f + parallaxY * 0.5f - (micLevel * 6f)

        // Badan kucing
        furBasePaint.shader = RadialGradient(
            headCenterX, headCenterY, headR * 1.4f,
            Color.parseColor("#E69138"),
            Color.parseColor("#9C5214"),
            Shader.TileMode.CLAMP
        )
        canvas.drawOval(
            cx - headR * 0.85f + parallaxX * 0.25f,
            headCenterY + headR * 0.55f,
            cx + headR * 0.85f + parallaxX * 0.25f,
            h * 1.15f,
            furBasePaint
        )

        // 3. Transformasi Rotasi Kepala (Roll)
        canvas.save()
        canvas.rotate(roll, headCenterX, headCenterY)

        // Telinga Kiri & Kanan (ikut bergeser 2.5D)
        val earShiftX = -parallaxX * 0.35f
        drawEar(canvas, headCenterX - headR * 0.72f + earShiftX, headCenterY - headR * 0.55f, -22f, headR)
        drawEar(canvas, headCenterX + headR * 0.72f + earShiftX, headCenterY - headR * 0.55f, 22f, headR)

        // Bando Headset Gaming
        val bandRect = RectF(
            headCenterX - headR * 1.08f,
            headCenterY - headR * 1.08f,
            headCenterX + headR * 1.08f,
            headCenterY + headR * 0.85f
        )
        canvas.drawArc(bandRect, 185f, 170f, false, headsetBandPaint)

        // Kepala Utama + Bulu Pipi
        canvas.drawCircle(headCenterX, headCenterY, headR, furBasePaint)
        drawCheekTuft(canvas, headCenterX - headR * 0.92f, headCenterY + headR * 0.15f, -1f, headR)
        drawCheekTuft(canvas, headCenterX + headR * 0.92f, headCenterY + headR * 0.15f, 1f, headR)

        // Layer Fitur Wajah (Bergeser lebih jauh untuk efek kedalaman 3D)
        val faceX = headCenterX + parallaxX * 0.65f
        val faceY = headCenterY + parallaxY * 0.65f

        // Loreng dahi
        canvas.drawLine(faceX, faceY - headR * 0.88f, faceX, faceY - headR * 0.55f, furShadowPaint)
        canvas.drawLine(faceX - headR * 0.20f, faceY - headR * 0.82f, faceX - headR * 0.14f, faceY - headR * 0.58f, furShadowPaint)
        canvas.drawLine(faceX + headR * 0.20f, faceY - headR * 0.82f, faceX + headR * 0.14f, faceY - headR * 0.58f, furShadowPaint)

        // Mata Kiri & Kanan (Berkedip & Pupil Lirik)
        val eyeSpacing = headR * 0.38f
        val eyeY = faceY - headR * 0.08f
        val eyeRadius = headR * 0.21f
        drawCatEye(canvas, faceX - eyeSpacing, eyeY, eyeRadius, leftEyeOpen, parallaxX * 0.18f, parallaxY * 0.18f)
        drawCatEye(canvas, faceX + eyeSpacing, eyeY, eyeRadius, rightEyeOpen, parallaxX * 0.18f, parallaxY * 0.18f)

        // Kacamata Bulat Transparan
        val glassR = eyeRadius * 1.28f
        canvas.drawCircle(faceX - eyeSpacing, eyeY, glassR, glassesTintPaint)
        canvas.drawCircle(faceX + eyeSpacing, eyeY, glassR, glassesTintPaint)
        canvas.drawCircle(faceX - eyeSpacing, eyeY, glassR, glassesFramePaint)
        canvas.drawCircle(faceX + eyeSpacing, eyeY, glassR, glassesFramePaint)
        canvas.drawLine(faceX - eyeSpacing + glassR, eyeY, faceX + eyeSpacing - glassR, eyeY, glassesFramePaint)

        // Moncong & Hidung
        val noseY = faceY + headR * 0.20f
        canvas.drawOval(
            faceX - headR * 0.34f, noseY - headR * 0.10f,
            faceX + headR * 0.34f, noseY + headR * 0.36f,
            muzzlePaint
        )
        val nosePath = Path().apply {
            moveTo(faceX - 9f, noseY)
            lineTo(faceX + 9f, noseY)
            lineTo(faceX, noseY + 9f)
            close()
        }
        canvas.drawPath(nosePath, innerEarPaint)

        // Mulut & Rahang Reaktif (Kamera + Suara Mic)
        val mouthY = noseY + 12f
        val clampedOpen = min(1f, max(0f, mouthOpen))
        val openHeight = 5f + clampedOpen * (headR * 0.38f)
        val mouthRect = RectF(
            faceX - headR * 0.24f,
            mouthY,
            faceX + headR * 0.24f,
            mouthY + openHeight
        )
        canvas.drawArc(mouthRect, 0f, 180f, true, mouthInsidePaint)

        if (clampedOpen > 0.14f) {
            val tongueRect = RectF(
                faceX - headR * 0.13f,
                mouthY + openHeight * 0.42f,
                faceX + headR * 0.13f,
                mouthY + openHeight * 0.96f
            )
            canvas.drawOval(tongueRect, tonguePaint)
            canvas.drawCircle(faceX - headR * 0.14f, mouthY + 3f, 3.5f, highlightPaint)
            canvas.drawCircle(faceX + headR * 0.14f, mouthY + 3f, 3.5f, highlightPaint)
        }

        // Kumis
        canvas.drawLine(faceX - headR * 0.36f, mouthY, faceX - headR * 0.88f, mouthY - 8f, whiskerPaint)
        canvas.drawLine(faceX - headR * 0.36f, mouthY + 8f, faceX - headR * 0.88f, mouthY + 12f, whiskerPaint)
        canvas.drawLine(faceX + headR * 0.36f, mouthY, faceX + headR * 0.88f, mouthY - 8f, whiskerPaint)
        canvas.drawLine(faceX + headR * 0.36f, mouthY + 8f, faceX + headR * 0.88f, mouthY + 12f, whiskerPaint)

        // Earcup Headset Kiri & Kanan
        canvas.drawRoundRect(
            headCenterX - headR * 1.22f, headCenterY - headR * 0.32f,
            headCenterX - headR * 0.90f, headCenterY + headR * 0.32f,
            16f, 16f, earCupPaint
        )
        canvas.drawRoundRect(
            headCenterX + headR * 0.90f, headCenterY - headR * 0.32f,
            headCenterX + headR * 1.22f, headCenterY + headR * 0.32f,
            16f, 16f, earCupPaint
        )
        canvas.drawRoundRect(
            headCenterX - headR * 1.16f, headCenterY - headR * 0.24f,
            headCenterX - headR * 0.96f, headCenterY + headR * 0.24f,
            10f, 10f, neonCyanPaint
        )
        canvas.drawRoundRect(
            headCenterX + headR * 0.96f, headCenterY - headR * 0.24f,
            headCenterX + headR * 1.16f, headCenterY + headR * 0.24f,
            10f, 10f, neonCyanPaint
        )

        canvas.restore()

        // 4. Indikator status Face Tracking di pojok kiri atas jendela
        statusPaint.color = if (hasFaceLock) Color.parseColor("#00E676") else Color.parseColor("#FFAB00")
        canvas.drawCircle(24f, 24f, 8f, statusPaint)
    }

    private fun drawEar(canvas: Canvas, x: Float, y: Float, angle: Float, headR: Float) {
        canvas.save()
        canvas.rotate(angle, x, y)
        val outer = Path().apply {
            moveTo(x - headR * 0.28f, y + headR * 0.15f)
            lineTo(x, y - headR * 0.68f)
            lineTo(x + headR * 0.28f, y + headR * 0.15f)
            close()
        }
        val inner = Path().apply {
            moveTo(x - headR * 0.16f, y + headR * 0.08f)
            lineTo(x, y - headR * 0.48f)
            lineTo(x + headR * 0.16f, y + headR * 0.08f)
            close()
        }
        canvas.drawPath(outer, furBasePaint)
        canvas.drawPath(inner, innerEarPaint)
        canvas.restore()
    }

    private fun drawCheekTuft(canvas: Canvas, x: Float, y: Float, dir: Float, headR: Float) {
        val path = Path().apply {
            moveTo(x, y - headR * 0.14f)
            lineTo(x + dir * headR * 0.22f, y)
            lineTo(x, y + headR * 0.16f)
            close()
        }
        canvas.drawPath(path, furBasePaint)
    }

    private fun drawCatEye(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        openProb: Float,
        lookX: Float,
        lookY: Float
    ) {
        val clampedOpen = min(1f, max(0.05f, openProb))
        if (clampedOpen < 0.22f) {
            // Mata berkedip (garis lengkung)
            val blinkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#3E1F05")
                style = Paint.Style.STROKE
                strokeWidth = 5f
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawArc(cx - r, cy - r * 0.4f, cx + r, cy + r * 0.5f, 10f, 160f, false, blinkPaint)
            return
        }

        // Bola mata & iris
        canvas.drawCircle(cx, cy, r, highlightPaint)
        canvas.drawCircle(cx + lookX, cy + lookY, r * 0.72f, irisPaint)
        canvas.drawOval(
            cx + lookX - r * 0.24f,
            cy + lookY - r * 0.52f,
            cx + lookX + r * 0.24f,
            cy + lookY + r * 0.52f,
            pupilPaint
        )
        // Kilau cahaya mata
        canvas.drawCircle(cx + lookX - r * 0.25f, cy + lookY - r * 0.25f, r * 0.20f, highlightPaint)

        // Kelopak mata atas saat setengah terpejam
        if (clampedOpen < 0.85f) {
            val lidHeight = r * 2f * (1f - clampedOpen)
            canvas.drawRect(cx - r, cy - r, cx + r, cy - r + lidHeight, eyelidPaint)
        }
    }
}
