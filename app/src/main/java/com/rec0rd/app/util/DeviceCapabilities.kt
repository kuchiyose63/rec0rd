package com.rec0rd.app.util

import android.content.Context
import android.media.MediaCodecInfo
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
        val nativeShort = min(rawW, rawH)
        val nativeLong = max(rawW, rawH)
        val aspectRatio = nativeLong.toDouble() / max(1, nativeShort).toDouble()

        var maxShort = align16(nativeShort)
        var maxLong = align16(nativeLong)

        val videoCaps = findAvcVideoCapabilities()
        if (videoCaps != null) {
            var scale = 1.0
            while (scale >= 0.35 && !isDimensionSupported(videoCaps, maxShort, maxLong)) {
                scale -= 0.05
                maxShort = align16((nativeShort * scale).roundToInt())
                maxLong = align16((nativeLong * scale).roundToInt())
            }
        }

        val options = mutableListOf<ResolutionOption>()

        // 1. Opsi tertinggi sesuai kemampuan maksimal layar & hardware encoder HP
        val (topW, topH) = orientDimensions(maxShort, maxLong, isPortrait)
        options.add(
            ResolutionOption(
                label = "${formatQualityTag(maxShort)} (${topW}×${topH}) • Maks HP",
                width = topW,
                height = topH
            )
        )

        // 2. Opsi standar di bawah resolusi maksimal HP
        val standardTiers = listOf(2160, 1440, 1080, 720, 480, 360)
        for (tier in standardTiers) {
            if (tier >= maxShort - 40) continue

            val s = align16(tier)
            val l = align16((tier * aspectRatio).roundToInt())
            if (min(s, l) < 256) continue

            if (videoCaps == null || isDimensionSupported(videoCaps, s, l)) {
                val (w, h) = orientDimensions(s, l, isPortrait)
                options.add(
                    ResolutionOption(
                        label = "${formatQualityTag(tier)} (${w}×${h})",
                        width = w,
                        height = h
                    )
                )
            }
        }

        return options
    }

    private fun formatQualityTag(shortSidePx: Int): String {
        return when {
            shortSidePx >= 2160 -> "2160p 4K"
            shortSidePx >= 1440 -> "1440p 2K"
            shortSidePx >= 1200 -> "${shortSidePx}p 1.5K"
            shortSidePx >= 1080 -> "1080p FHD"
            shortSidePx >= 720 -> "720p HD"
            shortSidePx >= 480 -> "480p SD"
            else -> "${shortSidePx}p"
        }
    }

    private fun orientDimensions(shortSide: Int, longSide: Int, isPortrait: Boolean): Pair<Int, Int> {
        return if (isPortrait) Pair(shortSide, longSide) else Pair(longSide, shortSide)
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
        caps: MediaCodecInfo.VideoCapabilities,
        w: Int,
        h: Int
    ): Boolean {
        return caps.isSizeSupported(w, h) || caps.isSizeSupported(h, w)
    }

    private fun findAvcVideoCapabilities(): MediaCodecInfo.VideoCapabilities? {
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
