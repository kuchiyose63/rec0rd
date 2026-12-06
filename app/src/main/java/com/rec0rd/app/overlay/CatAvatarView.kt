package com.rec0rd.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

class CatAvatarView(context: Context) : View(context) {

    private var mouthOpenRatio = 0f
    private var headBounce = 0f

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val furPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D9822B") }
    private val darkFurPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#8C4A12") }
    private val innerEarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFB6C1") }
    private val headsetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E1E24")
        style = Paint.Style.STROKE
        strokeWidth = 14f
    }
    private val neonBluePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val glassesPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#222222")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66111111")
        style = Paint.Style.FILL
    }
    private val mouthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#4A0E17") }
    private val tonguePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF6B81") }
    private val toothPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val whiskerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 3f
    }

    fun updateAmplitude(amplitude: Float) {
        mouthOpenRatio = mouthOpenRatio * 0.4f + amplitude * 0.6f
        headBounce = mouthOpenRatio * 10f
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f

        bgPaint.shader = LinearGradient(
            0f, 0f, w, h,
            Color.parseColor("#2A0845"),
            Color.parseColor("#0F2027"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        canvas.save()
        canvas.translate(0f, -headBounce)

        val headR = w * 0.30f
        val headY = cy + h * 0.05f

        val leftEar = Path().apply {
            moveTo(cx - headR * 0.85f, headY - headR * 0.45f)
            lineTo(cx - headR * 0.95f, headY - headR * 1.25f)
            lineTo(cx - headR * 0.25f, headY - headR * 0.85f)
            close()
        }
        val rightEar = Path().apply {
            moveTo(cx + headR * 0.85f, headY - headR * 0.45f)
            lineTo(cx + headR * 0.95f, headY - headR * 1.25f)
            lineTo(cx + headR * 0.25f, headY - headR * 0.85f)
            close()
        }
        canvas.drawPath(leftEar, furPaint)
        canvas.drawPath(rightEar, furPaint)

        val leftInner = Path().apply {
            moveTo(cx - headR * 0.78f, headY - headR * 0.52f)
            lineTo(cx - headR * 0.85f, headY - headR * 1.08f)
            lineTo(cx - headR * 0.35f, headY - headR * 0.82f)
            close()
        }
        val rightInner = Path().apply {
            moveTo(cx + headR * 0.78f, headY - headR * 0.52f)
            lineTo(cx + headR * 0.85f, headY - headR * 1.08f)
            lineTo(cx + headR * 0.35f, headY - headR * 0.82f)
            close()
        }
        canvas.drawPath(leftInner, innerEarPaint)
        canvas.drawPath(rightInner, innerEarPaint)

        canvas.drawOval(cx - headR * 0.85f, headY + headR * 0.5f, cx + headR * 0.85f, h * 1.15f, furPaint)
        canvas.drawCircle(cx, headY, headR, furPaint)

        canvas.drawLine(cx, headY - headR * 0.92f, cx, headY - headR * 0.55f, darkFurPaint)
        canvas.drawLine(cx - headR * 0.22f, headY - headR * 0.85f, cx - headR * 0.15f, headY - headR * 0.58f, darkFurPaint)
        canvas.drawLine(cx + headR * 0.22f, headY - headR * 0.85f, cx + headR * 0.15f, headY - headR * 0.58f, darkFurPaint)

        val hsRect = RectF(cx - headR * 1.12f, headY - headR * 1.12f, cx + headR * 1.12f, headY + headR * 0.9f)
        canvas.drawArc(hsRect, 185f, 170f, false, headsetPaint)
        val earCupPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E1E24") }
        canvas.drawRoundRect(cx - headR * 1.25f, headY - headR * 0.35f, cx - headR * 0.92f, headY + headR * 0.35f, 16f, 16f, earCupPaint)
        canvas.drawRoundRect(cx + headR * 0.92f, headY - headR * 0.35f, cx + headR * 1.25f, headY + headR * 0.35f, 16f, 16f, earCupPaint)
        canvas.drawRoundRect(cx - headR * 1.20f, headY - headR * 0.28f, cx - headR * 0.97f, headY + headR * 0.28f, 12f, 12f, neonBluePaint)
        canvas.drawRoundRect(cx + headR * 0.97f, headY - headR * 0.28f, cx + headR * 1.20f, headY + headR * 0.28f, 12f, 12f, neonBluePaint)

        val eyeOffsetX = headR * 0.38f
        val eyeY = headY - headR * 0.12f
        val lensR = headR * 0.26f
        canvas.drawCircle(cx - eyeOffsetX, eyeY, lensR, lensPaint)
        canvas.drawCircle(cx + eyeOffsetX, eyeY, lensR, lensPaint)
        canvas.drawCircle(cx - eyeOffsetX, eyeY, lensR, glassesPaint)
        canvas.drawCircle(cx + eyeOffsetX, eyeY, lensR, glassesPaint)
        canvas.drawLine(cx - eyeOffsetX + lensR, eyeY, cx + eyeOffsetX - lensR, eyeY, glassesPaint)

        val noseY = headY + headR * 0.18f
        val nosePath = Path().apply {
            moveTo(cx - 10f, noseY)
            lineTo(cx + 10f, noseY)
            lineTo(cx, noseY + 10f)
            close()
        }
        canvas.drawPath(nosePath, innerEarPaint)

        val mouthY = noseY + 14f
        val openH = 6f + (mouthOpenRatio * headR * 0.42f)
        val mouthRect = RectF(cx - headR * 0.28f, mouthY, cx + headR * 0.28f, mouthY + openH)
        canvas.drawArc(mouthRect, 0f, 180f, true, mouthPaint)

        if (mouthOpenRatio > 0.15f) {
            val tongueRect = RectF(cx - headR * 0.14f, mouthY + openH * 0.45f, cx + headR * 0.14f, mouthY + openH * 0.95f)
            canvas.drawOval(tongueRect, tonguePaint)
            canvas.drawCircle(cx - headR * 0.16f, mouthY + 4f, 4f, toothPaint)
            canvas.drawCircle(cx + headR * 0.16f, mouthY + 4f, 4f, toothPaint)
        }

        canvas.drawLine(cx - headR * 0.45f, mouthY, cx - headR * 0.95f, mouthY - 8f, whiskerPaint)
        canvas.drawLine(cx - headR * 0.45f, mouthY + 8f, cx - headR * 0.95f, mouthY + 12f, whiskerPaint)
        canvas.drawLine(cx + headR * 0.45f, mouthY, cx + headR * 0.95f, mouthY - 8f, whiskerPaint)
        canvas.drawLine(cx + headR * 0.45f, mouthY + 8f, cx + headR * 0.95f, mouthY + 12f, whiskerPaint)

        canvas.restore()
    }
}
