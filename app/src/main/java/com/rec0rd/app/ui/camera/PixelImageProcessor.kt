package com.rec0rd.app.ui.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

object PixelImageProcessor {

    /**
     * Menerapkan pemrosesan komputasional ala Google Pixel HDR+:
     * 1. Koreksi orientasi EXIF otomatis.
     * 2. Kurva Tone Mapping (Shadow Lift + Highlight Roll-off + Filmic Contrast).
     * 3. Mikrokontras & penajaman detail (Pixel Clarity).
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

            // Batasi sisi terpanjang maks 4096px agar aman dari OOM di sensor 50MP/108MP
            val maxDim = max(boundsOptions.outWidth, boundsOptions.outHeight)
            var sampleSize = 1
            while (maxDim / sampleSize > 4096) {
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
            // Jika gagal, biarkan file JPEG asli tetap tersimpan utuh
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

    private fun applyPixelHdrToneAndClarity(
        src: Bitmap,
        shadowBoost: Float,
        isNightSight: Boolean
    ): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        // Precompute Look-Up Table (LUT) 256 level untuk kurva HDR+ cepat
        val effectiveShadow = if (isNightSight) max(shadowBoost, 0.55f) else shadowBoost
        val contrastAmount = if (isNightSight) 1.14f else 1.10f
        val lut = IntArray(256)

        for (i in 0..255) {
            var v = i / 255f

            // 1. Shadow lifting (mengangkat area gelap tanpa mengangkat titik hitam pekat)
            if (effectiveShadow > 0.01f) {
                val lift = effectiveShadow * 0.38f * (1f - v).pow(2.2f) * (v * 3.5f).coerceIn(0f, 1f)
                v += lift
            }

            // 2. Highlight roll-off lembut khas Pixel (menahan area terang agar tidak clipping)
            if (v > 0.72f) {
                val excess = (v - 0.72f) / 0.28f
                v = 0.72f + 0.28f * (1f - (1f - excess).pow(1.22f))
            }

            // 3. Filmic S-curve contrast
            v = ((v - 0.5f) * contrastAmount + 0.5f).coerceIn(0f, 1f)
            lut[i] = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        }

        val saturationBoost = if (isNightSight) 1.08f else 1.05f
        val outPixels = IntArray(w * h)

        // Pass 1: Tone curve + Pixel balanced color science
        for (idx in pixels.indices) {
            val c = pixels[idx]
            val a = c ushr 24
            var r = lut[(c ushr 16) and 0xFF]
            var g = lut[(c ushr 8) and 0xFF]
            var b = lut[c and 0xFF]

            // Sedikit keseimbangan warna natural (menghindari tint kekuningan berlebih)
            val lum = (0.299f * r + 0.587f * g + 0.114f * b)
            r = (lum + (r - lum) * saturationBoost).toInt().coerceIn(0, 255)
            g = (lum + (g - lum) * saturationBoost).toInt().coerceIn(0, 255)
            b = (lum + (b - lum) * (saturationBoost + 0.01f)).toInt().coerceIn(0, 255)

            outPixels[idx] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        // Pass 2: Micro-contrast / Pixel Clarity ringan pada area tengah gambar
        val sharpenStrength = if (isNightSight) 0.16f else 0.22f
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
