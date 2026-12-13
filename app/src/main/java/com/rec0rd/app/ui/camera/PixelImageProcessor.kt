package com.rec0rd.app.ui.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.camera.core.ImageProxy
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

object PixelImageProcessor {

    /**
     * Mengonversi ImageProxy in-memory ke Bitmap dengan rotasi sensor yang benar
     * dan batas resolusi aman (maks 2560px) agar penggabungan 3-4 frame bebas OOM.
     */
    fun imageProxyToAlignedBitmap(imageProxy: ImageProxy, maxLongEdge: Int = 2560): Bitmap? {
        return try {
            val rawBitmap = imageProxy.toBitmap()
            val rotation = imageProxy.imageInfo.rotationDegrees.toFloat()

            val w = rawBitmap.width
            val h = rawBitmap.height
            val longEdge = max(w, h)
            val scale = if (longEdge > maxLongEdge) maxLongEdge.toFloat() / longEdge else 1f

            if (rotation == 0f && scale == 1f) {
                rawBitmap
            } else {
                val matrix = Matrix().apply {
                    if (scale < 1f) postScale(scale, scale)
                    if (rotation != 0f) postRotate(rotation)
                }
                val transformed = Bitmap.createBitmap(rawBitmap, 0, 0, w, h, matrix, true)
                if (transformed !== rawBitmap) {
                    rawBitmap.recycle()
                }
                transformed
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 1. MULTI-FRAME HDR EXPOSURE BRACKETING (Mertens-style Exposure Fusion)
     * Menggabungkan frame eksposur gelap (EV-), normal (EV 0), dan terang (EV+):
     * - Menyelaraskan pergeseran X/Y akibat getaran tangan terhadap frame referensi EV 0.
     * - Menghitung bobot tiap piksel berdasarkan Well-Exposedness + Local Contrast + Saturation.
     * - Menghasilkan rentang dinamis luas tanpa langit pecah atau bayangan hitam pekat.
     */
    suspend fun mergeExposureBracketedFrames(
        frames: List<Bitmap>,
        shadowBoost: Float = 0.35f
    ): Bitmap = withContext(Dispatchers.Default) {
        if (frames.isEmpty()) {
            return@withContext Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        if (frames.size == 1) {
            return@withContext applyPixelHdrToneAndClarity(frames[0], shadowBoost, isNightSight = false)
        }

        // Frame tengah (EV 0) dijadikan referensi posisi utama
        val refIndex = frames.size / 2
        val refBitmap = frames[refIndex]
        val w = refBitmap.width
        val h = refBitmap.height
        val totalPixels = w * h

        val refPixels = IntArray(totalPixels)
        refBitmap.getPixels(refPixels, 0, w, 0, 0, w, h)
        val refLum = computeLuminanceArray(refPixels)

        // Precompute Look-Up Table bobot Well-Exposedness (kurva Gaussian di tengah midtone 0.5)
        val exposednessLut = FloatArray(256) { i ->
            val norm = i / 255f
            val diff = norm - 0.5f
            exp(-(diff * diff) / (2f * 0.22f * 0.22f)) + 0.02f
        }

        val accR = FloatArray(totalPixels)
        val accG = FloatArray(totalPixels)
        val accB = FloatArray(totalPixels)
        val accW = FloatArray(totalPixels)

        for (fIdx in frames.indices) {
            val bmp = frames[fIdx]
            if (bmp.width != w || bmp.height != h) continue

            val rawPixels = IntArray(totalPixels)
            bmp.getPixels(rawPixels, 0, w, 0, 0, w, h)

            val alignedPixels = if (fIdx == refIndex) {
                rawPixels
            } else {
                val frameLum = computeLuminanceArray(rawPixels)
                val (dx, dy) = estimateTranslationShift(refLum, frameLum, w, h, maxShift = 20)
                shiftPixels(rawPixels, w, h, dx, dy)
            }

            // Hitung bobot Mertens (Contrast * Well-Exposedness * Saturation)
            for (y in 0 until h) {
                val row = y * w
                val yUp = max(0, y - 1) * w
                val yDn = min(h - 1, y + 1) * w
                for (x in 0 until w) {
                    val idx = row + x
                    val c = alignedPixels[idx]
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF

                    // Bobot 1: Well-exposedness per kanal warna
                    val wExp = exposednessLut[r] * exposednessLut[g] * exposednessLut[b]

                    // Bobot 2: Kontras lokal (Laplacian sederhana)
                    val xLt = max(0, x - 1)
                    val xRt = min(w - 1, x + 1)
                    val lumC = (r * 77 + g * 150 + b * 29) shr 8
                    val lumNeighbors = (
                        getLumaFast(alignedPixels[yUp + x]) +
                        getLumaFast(alignedPixels[yDn + x]) +
                        getLumaFast(alignedPixels[row + xLt]) +
                        getLumaFast(alignedPixels[row + xRt])
                    ) shr 2
                    val contrast = (abs(lumC - lumNeighbors) / 255f) + 0.05f

                    // Bobot 3: Saturasi warna
                    val maxCh = max(r, max(g, b))
                    val minCh = min(r, min(g, b))
                    val sat = ((maxCh - minCh) / 255f) + 0.1f

                    // Beri sedikit prioritas pada referensi EV 0 untuk mencegah ghosting objek bergerak
                    val baseBias = if (fIdx == refIndex) 1.25f else 1.0f
                    val weight = (wExp * contrast * sat * baseBias).coerceAtLeast(1e-4f)

                    accR[idx] += r * weight
                    accG[idx] += g * weight
                    accB[idx] += b * weight
                    accW[idx] += weight
                }
            }
        }

        val fusedPixels = IntArray(totalPixels)
        for (i in 0 until totalPixels) {
            val invW = 1f / max(accW[i], 1e-5f)
            val r = (accR[i] * invW).toInt().coerceIn(0, 255)
            val g = (accG[i] * invW).toInt().coerceIn(0, 255)
            val b = (accB[i] * invW).toInt().coerceIn(0, 255)
            fusedPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val fusedBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        fusedBitmap.setPixels(fusedPixels, 0, w, 0, 0, w, h)

        val finalOut = applyPixelHdrToneAndClarity(
            src = fusedBitmap,
            shadowBoost = shadowBoost * 0.75f,
            isNightSight = false
        )
        if (finalOut !== fusedBitmap) {
            fusedBitmap.recycle()
        }
        finalOut
    }

    /**
     * 2. MULTI-FRAME BURST DENOISING (Night Sight / Low-Light Stacking)
     * Menumpuk 4-5 frame beruntun:
     * - Menyelaraskan pergeseran tangan antar-frame.
     * - Menggunakan robust temporal averaging (menolak piksel objek bergerak agar tidak berbayang).
     * - Mengangkat detail gelap Night Sight tanpa mengorbankan ketajaman tekstur.
     */
    suspend fun mergeBurstDenoiseFrames(
        frames: List<Bitmap>,
        shadowBoost: Float = 0.55f,
        isNightSight: Boolean = true
    ): Bitmap = withContext(Dispatchers.Default) {
        if (frames.isEmpty()) {
            return@withContext Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        if (frames.size == 1) {
            return@withContext applyPixelHdrToneAndClarity(frames[0], shadowBoost, isNightSight)
        }

        val refBitmap = frames[0]
        val w = refBitmap.width
        val h = refBitmap.height
        val totalPixels = w * h

        val refPixels = IntArray(totalPixels)
        refBitmap.getPixels(refPixels, 0, w, 0, 0, w, h)
        val refLum = computeLuminanceArray(refPixels)

        val sumR = IntArray(totalPixels)
        val sumG = IntArray(totalPixels)
        val sumB = IntArray(totalPixels)
        val countW = IntArray(totalPixels)

        // Masukkan frame referensi dengan bobot 2x sebagai jangkar ketajaman
        for (i in 0 until totalPixels) {
            val c = refPixels[i]
            sumR[i] = ((c ushr 16) and 0xFF) * 2
            sumG[i] = ((c ushr 8) and 0xFF) * 2
            sumB[i] = (c and 0xFF) * 2
            countW[i] = 2
        }

        // Ambang batas perbedaan luminansi untuk menolak piksel objek bergerak (anti-ghosting)
        val motionThreshold = 34

        for (fIdx in 1 until frames.size) {
            val bmp = frames[fIdx]
            if (bmp.width != w || bmp.height != h) continue

            val rawPixels = IntArray(totalPixels)
            bmp.getPixels(rawPixels, 0, w, 0, 0, w, h)
            val frameLum = computeLuminanceArray(rawPixels)

            val (dx, dy) = estimateTranslationShift(refLum, frameLum, w, h, maxShift = 24)
            val alignedPixels = shiftPixels(rawPixels, w, h, dx, dy)

            for (i in 0 until totalPixels) {
                val c = alignedPixels[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val luma = (r * 77 + g * 150 + b * 29) shr 8

                if (abs(luma - refLum[i]) <= motionThreshold) {
                    sumR[i] += r
                    sumG[i] += g
                    sumB[i] += b
                    countW[i] += 1
                }
            }
        }

        val denoisedPixels = IntArray(totalPixels)
        for (i in 0 until totalPixels) {
            val div = countW[i]
            val r = (sumR[i] / div).coerceIn(0, 255)
            val g = (sumG[i] / div).coerceIn(0, 255)
            val b = (sumB[i] / div).coerceIn(0, 255)
            denoisedPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val denoisedBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        denoisedBitmap.setPixels(denoisedPixels, 0, w, 0, 0, w, h)

        val finalOut = applyPixelHdrToneAndClarity(
            src = denoisedBitmap,
            shadowBoost = shadowBoost,
            isNightSight = isNightSight
        )
        if (finalOut !== denoisedBitmap) {
            denoisedBitmap.recycle()
        }
        finalOut
    }

    /**
     * Penyelarasan posisi 2D (Block Matching SAD pada area tengah gambar)
     * untuk mengompensasi getaran tangan saat pengambilan burst.
     */
    private fun estimateTranslationShift(
        refLum: IntArray,
        targetLum: IntArray,
        w: Int,
        h: Int,
        maxShift: Int
    ): Pair<Int, Int> {
        val startX = (w * 0.2f).toInt().coerceAtLeast(maxShift + 2)
        val endX = (w * 0.8f).toInt().coerceAtMost(w - maxShift - 2)
        val startY = (h * 0.2f).toInt().coerceAtLeast(maxShift + 2)
        val endY = (h * 0.8f).toInt().coerceAtMost(h - maxShift - 2)
        if (endX <= startX || endY <= startY) return Pair(0, 0)

        var bestDx = 0
        var bestDy = 0
        var bestScore = Long.MAX_VALUE

        // Langkah kasar (step 2px) terlebih dahulu agar sangat cepat
        for (dy in -maxShift..maxShift step 2) {
            for (dx in -maxShift..maxShift step 2) {
                val score = computeSad(refLum, targetLum, w, startX, endX, startY, endY, dx, dy, sampleStep = 6)
                if (score < bestScore) {
                    bestScore = score
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        // Penghalusan sub-langkah (±1px di sekitar titik terbaik)
        for (dy in (bestDy - 1)..(bestDy + 1)) {
            for (dx in (bestDx - 1)..(bestDx + 1)) {
                if (dx < -maxShift || dx > maxShift || dy < -maxShift || dy > maxShift) continue
                val score = computeSad(refLum, targetLum, w, startX, endX, startY, endY, dx, dy, sampleStep = 4)
                if (score < bestScore) {
                    bestScore = score
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        return Pair(bestDx, bestDy)
    }

    private fun computeSad(
        refLum: IntArray,
        targetLum: IntArray,
        w: Int,
        startX: Int,
        endX: Int,
        startY: Int,
        endY: Int,
        dx: Int,
        dy: Int,
        sampleStep: Int
    ): Long {
        var sad = 0L
        var y = startY
        while (y < endY) {
            val refRow = y * w
            val tgtRow = (y + dy) * w
            var x = startX
            while (x < endX) {
                sad += abs(refLum[refRow + x] - targetLum[tgtRow + x + dx])
                x += sampleStep
            }
            y += sampleStep
        }
        return sad
    }

    private fun shiftPixels(src: IntArray, w: Int, h: Int, dx: Int, dy: Int): IntArray {
        if (dx == 0 && dy == 0) return src
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val srcY = (y + dy).coerceIn(0, h - 1)
            val dstRow = y * w
            val srcRow = srcY * w
            for (x in 0 until w) {
                val srcX = (x + dx).coerceIn(0, w - 1)
                out[dstRow + x] = src[srcRow + srcX]
            }
        }
        return out
    }

    private fun computeLuminanceArray(pixels: IntArray): IntArray {
        return IntArray(pixels.size) { i -> getLumaFast(pixels[i]) }
    }

    private fun getLumaFast(c: Int): Int {
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        return (r * 77 + g * 150 + b * 29) shr 8
    }

    /**
     * Pemrosesan single-file untuk mode Portrait / fallback.
     */
    suspend fun enhancePhotoInPlace(
        context: Context,
        photoUri: Uri,
        shadowBoost: Float = 0.35f,
        isNightSight: Boolean = false
    ) = withContext(Dispatchers.Default) {
        try {
            val resolver = context.contentResolver

            val orientation = resolver.openInputStream(photoUri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL

            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(photoUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, boundsOptions)
            }

            val maxDim = max(boundsOptions.outWidth, boundsOptions.outHeight)
            var sampleSize = 1
            while (maxDim / sampleSize > 3200) {
                sampleSize *= 2
            }

            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            val decoded = resolver.openInputStream(photoUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOptions)
            } ?: return@withContext

            val oriented = applyExifOrientation(decoded, orientation)
            if (oriented !== decoded) {
                decoded.recycle()
            }

            val processed = applyPixelHdrToneAndClarity(
                src = oriented,
                shadowBoost = shadowBoost.coerceIn(0f, 1f),
                isNightSight = isNightSight
            )
            if (processed !== oriented) {
                oriented.recycle()
            }

            resolver.openOutputStream(photoUri, "w")?.use { out ->
                processed.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            processed.recycle()
        } catch (_: Exception) {
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    fun applyPixelHdrToneAndClarity(
        src: Bitmap,
        shadowBoost: Float,
        isNightSight: Boolean
    ): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val effectiveShadow = if (isNightSight) max(shadowBoost, 0.52f) else shadowBoost
        val contrastAmount = if (isNightSight) 1.12f else 1.09f
        val lut = IntArray(256)

        for (i in 0..255) {
            var v = i / 255f

            if (effectiveShadow > 0.01f) {
                val lift = effectiveShadow * 0.36f * (1f - v).pow(2.2f) * (v * 3.5f).coerceIn(0f, 1f)
                v += lift
            }

            if (v > 0.72f) {
                val excess = (v - 0.72f) / 0.28f
                v = 0.72f + 0.28f * (1f - (1f - excess).pow(1.22f))
            }

            v = ((v - 0.5f) * contrastAmount + 0.5f).coerceIn(0f, 1f)
            lut[i] = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        }

        val saturationBoost = if (isNightSight) 1.07f else 1.04f
        val outPixels = IntArray(w * h)

        for (idx in pixels.indices) {
            val c = pixels[idx]
            val a = c ushr 24
            var r = lut[(c ushr 16) and 0xFF]
            var g = lut[(c ushr 8) and 0xFF]
            var b = lut[c and 0xFF]

            val lum = (0.299f * r + 0.587f * g + 0.114f * b)
            r = (lum + (r - lum) * saturationBoost).toInt().coerceIn(0, 255)
            g = (lum + (g - lum) * saturationBoost).toInt().coerceIn(0, 255)
            b = (lum + (b - lum) * (saturationBoost + 0.01f)).toInt().coerceIn(0, 255)

            outPixels[idx] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        val sharpenStrength = if (isNightSight) 0.18f else 0.22f
        val finalPixels = outPixels.copyOf()

        for (y in 1 until h - 1) {
            val rowOffset = y * w
            for (x in 1 until w - 1) {
                val idx = rowOffset + x
                val center = outPixels[idx]
                val top = outPixels[idx - w]
                val bottom = outPixels[idx + w]
                val left = outPixels[idx - 1]
                val right = outPixels[idx + 1]

                val cR = (center ushr 16) and 0xFF
                val cG = (center ushr 8) and 0xFF
                val cB = center and 0xFF

                val avgR = (((top ushr 16) and 0xFF) + ((bottom ushr 16) and 0xFF) +
                    ((left ushr 16) and 0xFF) + ((right ushr 16) and 0xFF)) shr 2
                val avgG = (((top ushr 8) and 0xFF) + ((bottom ushr 8) and 0xFF) +
                    ((left ushr 8) and 0xFF) + ((right ushr 8) and 0xFF)) shr 2
                val avgB = ((top and 0xFF) + (bottom and 0xFF) +
                    (left and 0xFF) + (right and 0xFF)) shr 2

                val newR = min(255, max(0, (cR + (cR - avgR) * sharpenStrength).toInt()))
                val newG = min(255, max(0, (cG + (cG - avgG) * sharpenStrength).toInt()))
                val newB = min(255, max(0, (cB + (cB - avgB) * sharpenStrength).toInt()))

                finalPixels[idx] = (0xFF shl 24) or (newR shl 16) or (newG shl 8) or newB
            }
        }

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(finalPixels, 0, w, 0, 0, w, h)
        return result
    }
}