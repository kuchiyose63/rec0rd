package com.rec0rd.app.util

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlin.math.abs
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

    private fun getPhysicalPanelSize(context: Context): Pair<Int, Int> {
        val (logicalW, logicalH) = getRealScreenSize(context)
        return try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display?.mode
            } else {
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.mode
            }
            if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
                val isPortrait = logicalH >= logicalW
                val pShort = min(mode.physicalWidth, mode.physicalHeight)
                val pLong = max(mode.physicalWidth, mode.physicalHeight)
                if (isPortrait) Pair(pShort, pLong) else Pair(pLong, pShort)
            } else {
                Pair(logicalW, logicalH)
            }
        } catch (_: Exception) {
            Pair(logicalW, logicalH)
        }
    }

    fun getSupportedResolutions(context: Context): List<ResolutionOption> {
        val (panelW, panelH) = getPhysicalPanelSize(context)
        val isPortrait = panelH >= panelW
        val nativeShort = min(panelW, panelH)
        val nativeLong = max(panelW, panelH)
        val aspectRatio = nativeLong.toDouble() / max(1, nativeShort).toDouble()

        val alignedNativeShort = align16(nativeShort)
        val alignedNativeLong = align16(nativeLong)

        val videoCaps = findAvcVideoCapabilities()
        val options = mutableListOf<ResolutionOption>()
        val addedShorts = mutableSetOf<Int>()

        // Tentukan batas atas: minimal 1080p (jika encoder sanggup) atau resolusi fisik HP jika lebih tinggi
        val ceilingShort = max(alignedNativeShort, 1080)
        val standardTiers = listOf(2160, 1440, 1220, 1080, 720, 480)

        for (tier in standardTiers) {
            if (tier > ceilingShort + 32) continue

            val s = align16(tier)
            val l = align16((tier * aspectRatio).roundToInt())
            if (min(s, l) < 256 || !addedShorts.add(s)) continue

            if (videoCaps == null || isDimensionSupported(videoCaps, s, l)) {
                val (w, h) = orientDimensions(s, l, isPortrait)
                val note = when {
                    abs(s - alignedNativeShort) <= 16 -> " • Layar Asli HP"
                    s > alignedNativeShort -> " • Upscale Tajam"
                    else -> ""
                }
                options.add(
                    ResolutionOption(
                        label = "${formatQualityTag(tier)} (${w}×${h})$note",
                        width = w,
                        height = h
                    )
                )
            }
        }

        // Pastikan resolusi asli HP selalu masuk jika ukurannya unik (misal 1220p / 900p)
        if (addedShorts.none { abs(it - alignedNativeShort) <= 16 }) {
            if (videoCaps == null || isDimensionSupported(videoCaps, alignedNativeShort, alignedNativeLong)) {
                val (w, h) = orientDimensions(alignedNativeShort, alignedNativeLong, isPortrait)
                options.add(
                    ResolutionOption(
                        label = "${formatQualityTag(alignedNativeShort)} (${w}×${h}) • Layar Asli HP",
                        width = w,
                        height = h
                    )
                )
            }
        }

        // Urutkan dari resolusi terbesar ke terkecil
        val sorted = options.sortedByDescending { min(it.width, it.height) }
        return if (sorted.isNotEmpty()) {
            sorted
        } else {
            val (fallbackW, fallbackH) = orientDimensions(alignedNativeShort, alignedNativeLong, isPortrait)
            listOf(ResolutionOption("Default (${fallbackW}×${fallbackH})", fallbackW, fallbackH))
        }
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
