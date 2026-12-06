package com.rec0rd.app.util

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ResolutionOption(
    val label: String,
    val width: Int,
    val height: Int
)

object DeviceCapabilities {

    fun getRealScreenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            Pair(metrics.widthPixels, metrics.heightPixels)
        }
    }

    fun getSupportedResolutions(context: Context): List<ResolutionOption> {
        val (rawW, rawH) = getRealScreenSize(context)
        val isPortrait = rawH >= rawW
        var maxW = align16(rawW)
        var maxH = align16(rawH)

        val videoCaps = findAvcVideoCapabilities()
        if (videoCaps != null) {
            // Sesuaikan jika resolusi layar melebihi batas maksimal hardware encoder HP
            var scale = 1.0
            while (scale >= 0.35 && !isDimensionSupported(videoCaps, maxW, maxH)) {
                scale -= 0.05
                maxW = align16((rawW * scale).roundToInt())
                maxH = align16((rawH * scale).roundToInt())
            }
        }

        val options = mutableListOf<ResolutionOption>()
        options.add(
            ResolutionOption(
                label = "Maksimal Perangkat (${maxW}×${maxH})",
                width = maxW,
                height = maxH
            )
        )

        val medW = align16((maxW * 0.75).roundToInt())
        val medH = align16((maxH * 0.75).roundToInt())
        if (medW != maxW && medH != maxH && min(medW, medH) >= 360) {
            options.add(
                ResolutionOption(
                    label = "Menengah / Seimbang (${medW}×${medH})",
                    width = medW,
                    height = medH
                )
            )
        }

        val lowW = align16((maxW * 0.50).roundToInt())
        val lowH = align16((maxH * 0.50).roundToInt())
        if (lowW != medW && lowH != medH && min(lowW, lowH) >= 256) {
            options.add(
                ResolutionOption(
                    label = "Hemat / Game Berat (${lowW}×${lowH})",
                    width = lowW,
                    height = lowH
                )
            )
        }

        // Pastikan orientasi konsisten dengan layar saat ini
        return if (isPortrait) options else options.map {
            it.copy(width = max(it.width, it.height), height = min(it.width, it.height))
        }
    }

    fun getSupportedFpsOptions(context: Context, width: Int, height: Int): List<Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val displayRefresh = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 60f
            } else {
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 60f
            }
        } catch (_: Exception) {
            60f
        }

        var encoderMaxFps = 60
        val videoCaps = findAvcVideoCapabilities()
        if (videoCaps != null) {
            val longSide = max(width, height)
            val shortSide = min(width, height)
            try {
                val range = if (videoCaps.isSizeSupported(width, height)) {
                    videoCaps.getSupportedFrameRatesFor(width, height)
                } else if (videoCaps.isSizeSupported(longSide, shortSide)) {
                    videoCaps.getSupportedFrameRatesFor(longSide, shortSide)
                } else null

                if (range != null) {
                    encoderMaxFps = range.upper.toInt()
                }
            } catch (_: Exception) {}
        }

        val hardwareCap = min(displayRefresh.roundToInt(), encoderMaxFps)
        val candidates = listOf(24, 30, 60, 90)
        val filtered = candidates.filter { it <= hardwareCap + 1 }

        return if (filtered.isEmpty()) listOf(24, 30) else filtered
    }

    fun calculateRecommendedBitrate(width: Int, height: Int, fps: Int): Int {
        val rawBitrate = (width.toLong() * height.toLong() * fps.toLong() * 0.08).toInt()
        return rawBitrate.coerceIn(2_000_000, 20_000_000)
    }

    private fun align16(value: Int): Int {
        return max(256, (value / 16) * 16)
    }

    private fun isDimensionSupported(
        caps: android.media.MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int
    ): Boolean {
        return caps.isSizeSupported(w, h) || caps.isSizeSupported(h, w)
    }

    private fun findAvcVideoCapabilities(): android.media.MediaCodecInfo.VideoCapabilities? {
        return try {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in codecList.codecInfos) {
                if (!info.isEncoder) continue
                if (info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) {
                    val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)?.videoCapabilities
                    if (caps != null) return caps
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}
