package com.rec0rd.app.ui.home

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import com.rec0rd.app.overlay.FacecamMode
import com.rec0rd.app.service.LiveStreamService
import com.rec0rd.app.service.RecordService
import com.rec0rd.app.ui.OpenSourceLicensesScreen
import com.rec0rd.app.ui.editor.VideoEditorActivity
import com.rec0rd.app.util.AppChangelog
import com.rec0rd.app.util.DeviceCapabilities
import com.rec0rd.app.util.ResolutionOption
import java.util.Locale
import java.util.concurrent.Executors

data class RecordedMediaItem(
    val uri: Uri,
    val name: String,
    val isVideo: Boolean,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateAddedSec: Long
)

enum class StreamPlatformPreset(val title: String, val defaultUrl: String, val isPortraitDefault: Boolean) {
    YOUTUBE("▶️ YouTube Live", "rtmp://a.rtmp.youtube.com/live2", false),
    TIKTOK("🎵 TikTok Live", "", true),
    CUSTOM("🌐 Custom RTMP", "", true)
}

class MainActivity : ComponentActivity() {

    private lateinit var scrollView: ScrollView
    private lateinit var licensesContainer: FrameLayout

    private lateinit var btnModeScreen: Button
    private lateinit var btnModeLive: Button
    private lateinit var screenRecordSection: LinearLayout
    private lateinit var liveStreamSection: LinearLayout

    private lateinit var btnToggleRecord: Button
    private lateinit var btnToggleLive: Button
    private lateinit var tvLiveStatusBanner: TextView
    private lateinit var etStreamServerUrl: EditText
    private lateinit var etStreamKey: EditText
    private lateinit var rgLiveFacecam: RadioGroup

    private lateinit var galleryHeader: TextView
    private lateinit var galleryContainer: LinearLayout
    private lateinit var rgFps: RadioGroup
    private lateinit var tvBitrateHint: TextView

    // 0 = Mode Rekam Layar (Simpan MP4), 1 = Mode Live Stream (YouTube / TikTok)
    private var activeAppMode = 0
    private var pendingCaptureAction = 0 // 0 = Record, 1 = Live Stream

    // Pengaturan Rekam Layar
    private var supportedResolutions: List<ResolutionOption> = emptyList()
    private var selectedResolutionIndex = 0
    private var selectedFps = 30
    private var selectedAudioMode: AudioMode = AudioMode.INTERNAL_AND_MIC
    private var selectedVoiceEffect: VoiceEffect = VoiceEffect.NORMAL
    private var selectedFacecamMode: FacecamMode = FacecamMode.OFF

    // Pengaturan Floating Menu
    private var floatingEnabled = true
    private var floatingSizeDp = 40
    private var floatingAlpha = 0.85f
    private var floatingShowLabels = true

    // Pengaturan Live Stream (YouTube / TikTok)
    private var streamPlatform: StreamPlatformPreset = StreamPlatformPreset.YOUTUBE
    private var streamServerUrl: String = StreamPlatformPreset.YOUTUBE.defaultUrl
    private var streamKey: String = ""
    private var streamPortrait9x16: Boolean = false
    private var streamShortSidePx: Int = 720
    private var streamFps: Int = 30
    private var streamBitrateBps: Int = 2_500_000
    private var showStreamKeyVisible = false

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("rec0rd_prefs", Context.MODE_PRIVATE) }
    private val accentTint by lazy { ColorStateList.valueOf(Color.parseColor("#00E5FF")) }

    private val liveStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateLiveUiState()
        }
    }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (licensesContainer.visibility == View.VISIBLE) {
                closeLicensesScreen()
            }
        }
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            checkRuntimePermissions()
        } else {
            Toast.makeText(
                this,
                "Izin overlay diperlukan untuk tombol melayang & facecam",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] ?: false
        if (audioGranted || selectedAudioMode == AudioMode.MUTE) {
            requestScreenCapture()
        } else {
            Toast.makeText(this, "Izin audio diperlukan untuk suara siaran/rekaman", Toast.LENGTH_SHORT).show()
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            if (pendingCaptureAction == 1) {
                // JALANKAN LIVE STREAM (TIDAK SIMPAN KE HP)
                val shortSide = streamShortSidePx
                val longSide = ((shortSide * 16) / 9).let { if (it % 2 == 0) it else it + 1 }
                val outW = if (streamPortrait9x16) shortSide else longSide
                val outH = if (streamPortrait9x16) longSide else shortSide

                val liveIntent = Intent(this, LiveStreamService::class.java).apply {
                    action = LiveStreamService.ACTION_START_LIVE
                    putExtra(LiveStreamService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(LiveStreamService.EXTRA_DATA, result.data)
                    putExtra(LiveStreamService.EXTRA_SERVER_URL, streamServerUrl.trim())
                    putExtra(LiveStreamService.EXTRA_STREAM_KEY, streamKey.trim())
                    putExtra(LiveStreamService.EXTRA_PLATFORM_NAME, streamPlatform.title)
                    putExtra(LiveStreamService.EXTRA_VIDEO_WIDTH, outW)
                    putExtra(LiveStreamService.EXTRA_VIDEO_HEIGHT, outH)
                    putExtra(LiveStreamService.EXTRA_VIDEO_FPS, streamFps)
                    putExtra(LiveStreamService.EXTRA_VIDEO_BITRATE, streamBitrateBps)
                    putExtra(LiveStreamService.EXTRA_AUDIO_MODE, selectedAudioMode.name)
                    putExtra(LiveStreamService.EXTRA_VOICE_EFFECT, selectedVoiceEffect.name)
                    putExtra(LiveStreamService.EXTRA_FACECAM_MODE, selectedFacecamMode.name)
                    putExtra(LiveStreamService.EXTRA_FLOATING_ENABLED, floatingEnabled)
                    putExtra(LiveStreamService.EXTRA_FLOATING_SIZE_DP, floatingSizeDp)
                    putExtra(LiveStreamService.EXTRA_FLOATING_ALPHA, floatingAlpha)
                    putExtra(LiveStreamService.EXTRA_FLOATING_LABELS, floatingShowLabels)
                }
                ContextCompat.startForegroundService(this, liveIntent)
                updateLiveUiState()
                moveTaskToBack(true)
            } else {
                // JALANKAN REKAM LAYAR (SIMPAN KE GALERI HP)
                val res = supportedResolutions.getOrElse(selectedResolutionIndex) {
                    DeviceCapabilities.getSupportedResolutions(this).first()
                }
                val bitrate = DeviceCapabilities.calculateRecommendedBitrate(res.width, res.height, selectedFps)

                val serviceIntent = Intent(this, RecordService::class.java).apply {
                    action = RecordService.ACTION_START
                    putExtra(RecordService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(RecordService.EXTRA_DATA, result.data)
                    putExtra(RecordService.EXTRA_VIDEO_WIDTH, res.width)
                    putExtra(RecordService.EXTRA_VIDEO_HEIGHT, res.height)
                    putExtra(RecordService.EXTRA_VIDEO_FPS, selectedFps)
                    putExtra(RecordService.EXTRA_VIDEO_BITRATE, bitrate)
                    putExtra(RecordService.EXTRA_AUDIO_MODE, selectedAudioMode.name)
                    putExtra(RecordService.EXTRA_VOICE_EFFECT, selectedVoiceEffect.name)
                    putExtra(RecordService.EXTRA_FACECAM_MODE, selectedFacecamMode.name)
                    putExtra(RecordService.EXTRA_FLOATING_ENABLED, floatingEnabled)
                    putExtra(RecordService.EXTRA_FLOATING_SIZE_DP, floatingSizeDp)
                    putExtra(RecordService.EXTRA_FLOATING_ALPHA, floatingAlpha)
                    putExtra(RecordService.EXTRA_FLOATING_LABELS, floatingShowLabels)
                }
                ContextCompat.startForegroundService(this, serviceIntent)
                updateRecordButtonState(true)
                moveTaskToBack(true)
            }
        }
    }

    private val deleteRequestLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            Toast.makeText(this, "File berhasil dihapus", Toast.LENGTH_SHORT).show()
            loadRecordingsListAsync()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, backCallback)

        supportedResolutions = DeviceCapabilities.getSupportedResolutions(this)
        loadSavedPreferences()

        val rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
        }

        scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
            isFillViewport = true
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(36, 44, 36, 56)
        }

        // --- HEADER APLIKASI ---
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val title = TextView(this).apply {
            text = "rec0rd!"
            textSize = 28f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }

        val versionBadge = TextView(this).apply {
            text = AppChangelog.CURRENT_VERSION
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#00E5FF"))
            setPadding(16, 4, 16, 4)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1D2B36"))
                cornerRadius = 50f
                setStroke(2, Color.parseColor("#4400E5FF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 14 }
        }

        titleRow.addView(title)
        titleRow.addView(versionBadge)

        val maxRes = supportedResolutions.first()
        val subtitle = TextView(this).apply {
            text = "Layar Maks: ${maxRes.width}×${maxRes.height} • Screen Record & Live Stream"
            textSize = 12.5f
            setTextColor(Color.parseColor("#90A4AE"))
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 16)
        }

        layout.addView(titleRow)
        layout.addView(subtitle)

        // --- SWITCHER 2 MODE UTAMA (REKAM LAYAR vs LIVE STREAM) ---
        val modeSwitcherRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(8, 8, 8, 8)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1B1E29"))
                cornerRadius = 24f
                setStroke(2, Color.parseColor("#2B3142"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 16 }
        }

        btnModeScreen = Button(this).apply {
            text = "🖥️ Rekam Layar"
            textSize = 13.5f
            isAllCaps = false
            setPadding(12, 18, 12, 18)
            minHeight = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { rightMargin = 4 }
            setOnClickListener { switchAppMode(0) }
        }

        btnModeLive = Button(this).apply {
            text = "📡 Live YT / TikTok"
            textSize = 13.5f
            isAllCaps = false
            setPadding(12, 18, 12, 18)
            minHeight = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { leftMargin = 4 }
            setOnClickListener { switchAppMode(1) }
        }

        modeSwitcherRow.addView(btnModeScreen)
        modeSwitcherRow.addView(btnModeLive)
        layout.addView(modeSwitcherRow)

        // --- BARIS TOMBOL INFO SEJAJAR (CHANGELOG & LISENSI OPEN SOURCE) ---
        val infoButtonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 18 }
        }

        val btnChangelog = createUtilityPillButton("📜 Riwayat Versi") {
            AppChangelog.showDialog(this)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { rightMargin = 8 }
        }

        val btnLicenses = createUtilityPillButton("⚖️ Lisensi Open Source") {
            openLicensesScreen()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { leftMargin = 8 }
        }

        infoButtonsRow.addView(btnChangelog)
        infoButtonsRow.addView(btnLicenses)
        layout.addView(infoButtonsRow)

        // =========================================================================
        // BAGIAN A: MODE 1 - SCREEN RECORD (SIMPAN VIDEO KE GALERI HP)
        // =========================================================================
        screenRecordSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val primaryActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 16 }
        }

        btnToggleRecord = Button(this).apply {
            textSize = 15f
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(24, 24, 24, 24)
            minHeight = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                2.2f
            ).apply { rightMargin = 10 }
            setOnClickListener {
                if (LiveStreamService.isLive) {
                    Toast.makeText(this@MainActivity, "Hentikan Live Stream terlebih dahulu", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (RecordService.isRecording) {
                    stopRecordService()
                } else {
                    pendingCaptureAction = 0
                    checkPermissionsAndStart()
                }
            }
        }
        updateRecordButtonState(RecordService.isRecording)

        val btnJumpGalleryScreen = createGalleryShortcutButton()

        primaryActionRow.addView(btnToggleRecord)
        primaryActionRow.addView(btnJumpGalleryScreen)
        screenRecordSection.addView(primaryActionRow)

        // 1. PENGATURAN RESOLUSI & FPS
        val videoCard = createCardContainer()
        videoCard.addView(createCardHeader("1. Resolusi & FPS Video"))

        val rgRes = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        supportedResolutions.forEachIndexed { idx, resOption ->
            rgRes.addView(
                createStyledRadioButton(
                    label = resOption.label,
                    viewId = 4000 + idx,
                    checked = (idx == selectedResolutionIndex)
                ) {
                    selectedResolutionIndex = idx
                    savePreferences()
                    rebuildFpsOptions()
                }
            )
        }
        videoCard.addView(rgRes)
        videoCard.addView(createSectionDivider())

        videoCard.addView(createSubLabel("Frame Rate (FPS)"))
        rgFps = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        videoCard.addView(rgFps)

        tvBitrateHint = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#80CBC4"))
            setPadding(16, 12, 16, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#142226"))
                cornerRadius = 14f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10 }
        }
        videoCard.addView(tvBitrateHint)
        rebuildFpsOptions()

        screenRecordSection.addView(videoCard)

        // 2. PENGATURAN FACECAM
        val camCard = createCardContainer()
        camCard.addView(createCardHeader("2. Mode Facecam"))

        val camHint = TextView(this).apply {
            text = "Ketuk jendela facecam saat rekam/live untuk ubah ukuran. Tanpa setting kamera rumit."
            textSize = 12f
            setTextColor(Color.parseColor("#90A4AE"))
            setPadding(0, 0, 0, 8)
        }
        camCard.addView(camHint)

        val rgCam = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Pair("❌ Matikan Facecam", FacecamMode.OFF),
            Pair("📹 Kamera Asli Tanpa Bingkai (Frameless)", FacecamMode.FRAMELESS_CAMERA),
            Pair("✨ Kamera Potong Latar (Auto Cutout)", FacecamMode.CUTOUT_CAMERA)
        ).forEachIndexed { idx, (label, mode) ->
            rgCam.addView(
                createStyledRadioButton(
                    label = label,
                    viewId = 1000 + idx,
                    checked = (mode == selectedFacecamMode)
                ) {
                    selectedFacecamMode = mode
                    syncFacecamRadioSelection()
                    savePreferences()
                }
            )
        }
        camCard.addView(rgCam)
        screenRecordSection.addView(camCard)

        // 3. PENGATURAN AUDIO & EFEK SUARA
        val audioCard = createCardContainer()
        audioCard.addView(createCardHeader("3. Sumber Audio & Efek Suara (Berlaku untuk Record & Live)"))

        val rgAudio = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Pair("🔊 Internal + Mikrofon (Studio Vocal)", AudioMode.INTERNAL_AND_MIC),
            Pair("🎮 Audio Internal Saja", AudioMode.INTERNAL_ONLY),
            Pair("🎙️ Mikrofon Saja (Studio Vocal)", AudioMode.MIC_ONLY),
            Pair("🔇 Tanpa Suara (Mute)", AudioMode.MUTE)
        ).forEachIndexed { idx, (label, mode) ->
            rgAudio.addView(
                createStyledRadioButton(
                    label = label,
                    viewId = 2000 + idx,
                    checked = (mode == selectedAudioMode)
                ) {
                    selectedAudioMode = mode
                    savePreferences()
                }
            )
        }
        audioCard.addView(rgAudio)
        audioCard.addView(createSectionDivider())

        audioCard.addView(createSubLabel("Efek Suara Mikrofon"))
        val rgFx = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Pair("🎙️ Normal (Studio Jernih)", VoiceEffect.NORMAL),
            Pair("🐱 Imut / Tinggi", VoiceEffect.CAT_HIGH),
            Pair("🦍 Deep / Berat", VoiceEffect.DEEP_BASS),
            Pair("🤖 Robot", VoiceEffect.ROBOT)
        ).forEachIndexed { idx, (label, fx) ->
            rgFx.addView(
                createStyledRadioButton(
                    label = label,
                    viewId = 3000 + idx,
                    checked = (fx == selectedVoiceEffect)
                ) {
                    selectedVoiceEffect = fx
                    savePreferences()
                }
            )
        }
        audioCard.addView(rgFx)
        screenRecordSection.addView(audioCard)

        // 4. PENGATURAN & PANDUAN FLOATING MENU
        val menuCard = createCardContainer()
        menuCard.addView(createCardHeader("4. Pengaturan Floating Menu"))

        menuCard.addView(
            createStyledCheckBox(
                label = "Tampilkan Tombol Melayang Saat Rekam / Live",
                checked = floatingEnabled
            ) { checked ->
                floatingEnabled = checked
                savePreferences()
            }
        )

        menuCard.addView(
            createStyledCheckBox(
                label = "Tampilkan Nama Fungsi di Bawah Ikon",
                checked = floatingShowLabels
            ) { checked ->
                floatingShowLabels = checked
                savePreferences()
            }
        )

        menuCard.addView(createSectionDivider())
        menuCard.addView(createSubLabel("Ukuran Tombol Melayang"))

        val rgMenuSize = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(Pair("Kecil", 34), Pair("Sedang", 40), Pair("Besar", 48)).forEachIndexed { idx, (lbl, dp) ->
            rgMenuSize.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 6000 + idx,
                    checked = (floatingSizeDp == dp),
                    equalWeight = true
                ) {
                    floatingSizeDp = dp
                    savePreferences()
                }
            )
        }
        menuCard.addView(rgMenuSize)

        menuCard.addView(createSubLabel("Transparansi Menu"))
        val rgMenuAlpha = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(Pair("Solid", 1.0f), Pair("85%", 0.85f), Pair("Samar", 0.45f)).forEachIndexed { idx, (lbl, aVal) ->
            rgMenuAlpha.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 7000 + idx,
                    checked = (floatingAlpha == aVal),
                    equalWeight = true
                ) {
                    floatingAlpha = aVal
                    savePreferences()
                }
            )
        }
        menuCard.addView(rgMenuAlpha)

        val tvLegend = TextView(this).apply {
            text = """
                Panduan Ikon Floating Menu:
                • REC : Ketuk buka/tutup menu • Tahan & geser posisi
                • 📷/📹/✨ : Nyalakan / Matikan Facecam langsung saat Live/Record
                • 🔄 : Balik kamera Facecam depan / belakang
                • 🔲 : Ubah bingkai Facecam (Kotak / Lingkaran)
                • ✏️ / 🎨 / 🧹 : Kuas coretan layar, ganti warna & hapus
                • ⏹ : Stop Rekam / Stop Live Stream
            """.trimIndent()
            textSize = 11.5f
            setLineSpacing(4f, 1f)
            setTextColor(Color.parseColor("#CFD8DC"))
            setPadding(18, 16, 18, 16)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#23242E"))
                cornerRadius = 16f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 14 }
        }
        menuCard.addView(tvLegend)
        screenRecordSection.addView(menuCard)

        layout.addView(screenRecordSection)

        // =========================================================================
        // BAGIAN B: MODE 2 - LIVE STREAM YOUTUBE / TIKTOK (TANPA SIMPAN KE HP)
        // =========================================================================
        liveStreamSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        btnToggleLive = Button(this).apply {
            text = "📡 Mulai Live Stream"
            textSize = 15.5f
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#081318"))
            setPadding(24, 26, 24, 26)
            minHeight = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 12 }
            setOnClickListener {
                if (RecordService.isRecording) {
                    Toast.makeText(this@MainActivity, "Hentikan Rekam Layar terlebih dahulu", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (LiveStreamService.isLive) {
                    stopLiveStreamService()
                } else {
                    if (streamServerUrl.trim().isEmpty() || streamKey.trim().isEmpty()) {
                        Toast.makeText(
                            this@MainActivity,
                            "Isi Server URL dan Stream Key terlebih dahulu",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnClickListener
                    }
                    pendingCaptureAction = 1
                    checkPermissionsAndStart()
                }
            }
        }
        liveStreamSection.addView(btnToggleLive)

        tvLiveStatusBanner = TextView(this).apply {
            text = "Mode Hemat Penyimpanan: Video siaran langsung dikirim ke YouTube/TikTok dan tidak disimpan ke HP."
            textSize = 12f
            setLineSpacing(4f, 1f)
            setTextColor(Color.parseColor("#80CBC4"))
            setPadding(18, 14, 18, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#142226"))
                cornerRadius = 16f
                setStroke(2, Color.parseColor("#233B42"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 16 }
        }
        liveStreamSection.addView(tvLiveStatusBanner)

        // 1. PLATFORM & STREAM KEY (YOUTUBE / TIKTOK)
        val platformCard = createCardContainer()
        platformCard.addView(createCardHeader("1. Tujuan Live Stream (RTMP / RTMPS)"))

        val rgPlatform = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        StreamPlatformPreset.entries.forEachIndexed { idx, preset ->
            rgPlatform.addView(
                createStyledRadioButton(
                    label = preset.title,
                    viewId = 9000 + idx,
                    checked = (streamPlatform == preset)
                ) {
                    streamPlatform = preset
                    if (preset.defaultUrl.isNotEmpty()) {
                        streamServerUrl = preset.defaultUrl
                        etStreamServerUrl.setText(preset.defaultUrl)
                    }
                    streamPortrait9x16 = preset.isPortraitDefault
                    savePreferences()
                }
            )
        }
        platformCard.addView(rgPlatform)
        platformCard.addView(createSectionDivider())

        platformCard.addView(createSubLabel("Server URL (RTMP / RTMPS)"))
        etStreamServerUrl = EditText(this).apply {
            hint = "rtmp://a.rtmp.youtube.com/live2"
            setText(streamServerUrl)
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#607D8B"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setPadding(20, 18, 20, 18)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#12131A"))
                cornerRadius = 14f
                setStroke(2, Color.parseColor("#2E3446"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 10 }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    streamServerUrl = s?.toString().orEmpty()
                    savePreferences()
                }
            })
        }
        platformCard.addView(etStreamServerUrl)

        platformCard.addView(createSubLabel("Stream Key"))
        val keyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        etStreamKey = EditText(this).apply {
            hint = "Tempel Stream Key dari YouTube Studio / TikTok Live Center"
            setText(streamKey)
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#607D8B"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
            setPadding(20, 18, 20, 18)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#12131A"))
                cornerRadius = 14f
                setStroke(2, Color.parseColor("#2E3446"))
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { rightMargin = 8 }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    streamKey = s?.toString().orEmpty()
                    savePreferences()
                }
            })
        }

        val btnToggleKeyVis = Button(this).apply {
            text = "👁️"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(18, 16, 18, 16)
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#232530"))
                cornerRadius = 14f
            }
            setOnClickListener {
                showStreamKeyVisible = !showStreamKeyVisible
                etStreamKey.inputType = if (showStreamKeyVisible) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                etStreamKey.setSelection(etStreamKey.text?.length ?: 0)
            }
        }

        keyRow.addView(etStreamKey)
        keyRow.addView(btnToggleKeyVis)
        platformCard.addView(keyRow)

        val streamTip = TextView(this).apply {
            text = "• YouTube Live: Server URL otomatis terisi, cukup tempel Stream Key dari YouTube Studio.\n• TikTok Live: Buka livecenter.tiktok.com/producer -> Go Live -> salin Server URL & Stream Key."
            textSize = 11.5f
            setLineSpacing(4f, 1f)
            setTextColor(Color.parseColor("#90A4AE"))
            setPadding(0, 12, 0, 0)
        }
        platformCard.addView(streamTip)
        liveStreamSection.addView(platformCard)

        // 2. FACECAM PLUG-AND-PLAY SAAT LIVE
        val liveFacecamCard = createCardContainer()
        liveFacecamCard.addView(createCardHeader("2. Facecam Saat Live (Plug & Play)"))

        val liveCamHint = TextView(this).apply {
            text = "Facecam otomatis masuk ke siaran langsung layar. Bisa juga dinyalakan/dimatikan kapan saja lewat tombol melayang."
            textSize = 12f
            setTextColor(Color.parseColor("#90A4AE"))
            setPadding(0, 0, 0, 8)
        }
        liveFacecamCard.addView(liveCamHint)

        rgLiveFacecam = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Pair("❌ Tanpa Facecam (Layar Saja)", FacecamMode.OFF),
            Pair("📹 Facecam Bingkai Asli (Frameless)", FacecamMode.FRAMELESS_CAMERA),
            Pair("✨ Facecam Potong Latar (Auto Cutout)", FacecamMode.CUTOUT_CAMERA)
        ).forEachIndexed { idx, (label, mode) ->
            rgLiveFacecam.addView(
                createStyledRadioButton(
                    label = label,
                    viewId = 9100 + idx,
                    checked = (mode == selectedFacecamMode)
                ) {
                    selectedFacecamMode = mode
                    savePreferences()
                }
            )
        }
        liveFacecamCard.addView(rgLiveFacecam)
        liveStreamSection.addView(liveFacecamCard)

        // 3. ORIENTASI, RESOLUSI & BITRATE STREAM
        val streamQualityCard = createCardContainer()
        streamQualityCard.addView(createCardHeader("3. Orientasi & Kualitas Siaran"))

        streamQualityCard.addView(createSubLabel("Orientasi Layar Live"))
        val rgOrientation = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(
            Pair("📱 Portrait 9:16 (TikTok)", true),
            Pair("🖥️ Landscape 16:9 (YT)", false)
        ).forEachIndexed { idx, (lbl, isPortrait) ->
            rgOrientation.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 9200 + idx,
                    checked = (streamPortrait9x16 == isPortrait),
                    equalWeight = true
                ) {
                    streamPortrait9x16 = isPortrait
                    savePreferences()
                }
            )
        }
        streamQualityCard.addView(rgOrientation)
        streamQualityCard.addView(createSectionDivider())

        streamQualityCard.addView(createSubLabel("Resolusi Video Live"))
        val rgStreamRes = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(
            Pair("480p", 480),
            Pair("720p HD", 720),
            Pair("1080p FHD", 1080)
        ).forEachIndexed { idx, (lbl, shortPx) ->
            rgStreamRes.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 9300 + idx,
                    checked = (streamShortSidePx == shortPx),
                    equalWeight = true
                ) {
                    streamShortSidePx = shortPx
                    savePreferences()
                }
            )
        }
        streamQualityCard.addView(rgStreamRes)
        streamQualityCard.addView(createSectionDivider())

        streamQualityCard.addView(createSubLabel("Target Bitrate Upload"))
        val rgStreamBitrate = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(
            Pair("1.5 Mbps", 1_500_000),
            Pair("2.5 Mbps", 2_500_000),
            Pair("4.0 Mbps", 4_000_000),
            Pair("6.0 Mbps", 6_000_000)
        ).forEachIndexed { idx, (lbl, bps) ->
            rgStreamBitrate.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 9400 + idx,
                    checked = (streamBitrateBps == bps),
                    equalWeight = true
                ) {
                    streamBitrateBps = bps
                    savePreferences()
                }
            )
        }
        streamQualityCard.addView(rgStreamBitrate)
        liveStreamSection.addView(streamQualityCard)

        layout.addView(liveStreamSection)

        // =========================================================================
        // GALERI HASIL REKAMAN LOKAL (HANYA DARI MODE REKAM LAYAR)
        // =========================================================================
        galleryHeader = TextView(this).apply {
            text = "Hasil Rekaman Layar (Movies/rec0rd!)"
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#00E5FF"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8; bottomMargin = 12 }
        }
        layout.addView(galleryHeader)

        galleryContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        layout.addView(galleryContainer)

        scrollView.addView(layout)
        rootContainer.addView(
            scrollView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        licensesContainer = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#121212"))
        }
        rootContainer.addView(
            licensesContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(rootContainer)
        switchAppMode(activeAppMode)
        updateLiveUiState()
        handleReturnIntents(intent)
        loadRecordingsListAsync()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(LiveStreamService.ACTION_LIVE_STATUS_CHANGED)
        ContextCompat.registerReceiver(
            this,
            liveStatusReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        try {
            unregisterReceiver(liveStatusReceiver)
        } catch (_: Exception) {}
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleReturnIntents(intent)
        updateRecordButtonState(RecordService.isRecording)
        updateLiveUiState()
        loadRecordingsListAsync()
    }

    private fun handleReturnIntents(intent: Intent?) {
        if (intent?.getBooleanExtra(RecordService.EXTRA_FROM_STOP_RECORD, false) == true) {
            intent.removeExtra(RecordService.EXTRA_FROM_STOP_RECORD)
            updateRecordButtonState(false)
            Toast.makeText(this, "Rekaman selesai & tersimpan di Movies/rec0rd!", Toast.LENGTH_LONG).show()
            galleryContainer.postDelayed({ loadRecordingsListAsync() }, 600)
        }
        if (intent?.getBooleanExtra(LiveStreamService.EXTRA_FROM_STOP_LIVE, false) == true) {
            intent.removeExtra(LiveStreamService.EXTRA_FROM_STOP_LIVE)
            updateLiveUiState()
            Toast.makeText(this, "Siaran langsung dihentikan", Toast.LENGTH_SHORT).show()
        }
    }

    private fun switchAppMode(mode: Int) {
        activeAppMode = mode
        savePreferences()

        if (mode == 0) {
            screenRecordSection.visibility = View.VISIBLE
            liveStreamSection.visibility = View.GONE

            btnModeScreen.setTypeface(null, Typeface.BOLD)
            btnModeScreen.setTextColor(Color.parseColor("#00E5FF"))
            btnModeScreen.background = GradientDrawable().apply {
                setColor(Color.parseColor("#152C34"))
                cornerRadius = 18f
                setStroke(2, Color.parseColor("#00E5FF"))
            }

            btnModeLive.setTypeface(null, Typeface.NORMAL)
            btnModeLive.setTextColor(Color.parseColor("#90A4AE"))
            btnModeLive.background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = 18f
            }
        } else {
            screenRecordSection.visibility = View.GONE
            liveStreamSection.visibility = View.VISIBLE
            syncFacecamRadioSelection()

            btnModeLive.setTypeface(null, Typeface.BOLD)
            btnModeLive.setTextColor(Color.parseColor("#00E5FF"))
            btnModeLive.background = GradientDrawable().apply {
                setColor(Color.parseColor("#152C34"))
                cornerRadius = 18f
                setStroke(2, Color.parseColor("#00E5FF"))
            }

            btnModeScreen.setTypeface(null, Typeface.NORMAL)
            btnModeScreen.setTextColor(Color.parseColor("#90A4AE"))
            btnModeScreen.background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = 18f
            }
        }
    }

    private fun syncFacecamRadioSelection() {
        if (!::rgLiveFacecam.isInitialized) return
        val targetId = when (selectedFacecamMode) {
            FacecamMode.OFF -> 9100
            FacecamMode.FRAMELESS_CAMERA -> 9101
            FacecamMode.CUTOUT_CAMERA -> 9102
        }
        if (rgLiveFacecam.checkedRadioButtonId != targetId) {
            rgLiveFacecam.check(targetId)
        }
    }

    private fun createGalleryShortcutButton(): Button {
        return Button(this).apply {
            text = "📂 Galeri"
            textSize = 13.5f
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(18, 24, 18, 24)
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#232530"))
                cornerRadius = 22f
                setStroke(2, Color.parseColor("#383C4D"))
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
            setOnClickListener {
                scrollView.smoothScrollTo(0, galleryHeader.top)
            }
        }
    }

    private fun openLicensesScreen() {
        if (licensesContainer.childCount == 0) {
            val composeView = ComposeView(this).apply {
                setContent {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        OpenSourceLicensesScreen(
                            onBack = { closeLicensesScreen() }
                        )
                    }
                }
            }
            licensesContainer.addView(
                composeView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        licensesContainer.visibility = View.VISIBLE
        backCallback.isEnabled = true
    }

    private fun closeLicensesScreen() {
        licensesContainer.visibility = View.GONE
        backCallback.isEnabled = false
    }

    private fun updateRecordButtonState(recording: Boolean) {
        btnToggleRecord.text = if (recording) "⏹ Hentikan Rekaman" else "⏺ Mulai Rekam Layar"
        btnToggleRecord.background = GradientDrawable().apply {
            setColor(Color.parseColor(if (recording) "#D32F2F" else "#E53935"))
            cornerRadius = 22f
            if (recording) {
                setStroke(3, Color.parseColor("#FFCDD2"))
            }
        }
    }

    private fun updateLiveUiState() {
        if (!::btnToggleLive.isInitialized) return
        val liveActive = LiveStreamService.isLive
        if (liveActive) {
            btnToggleLive.text = "⏹ Hentikan Live Stream"
            btnToggleLive.setTextColor(Color.WHITE)
            btnToggleLive.background = GradientDrawable().apply {
                setColor(Color.parseColor("#D32F2F"))
                cornerRadius = 22f
                setStroke(3, Color.parseColor("#FFCDD2"))
            }
            val kbps = LiveStreamService.currentUploadKbps
            val elapsedSec = if (LiveStreamService.liveStartTimeMs > 0L) {
                (System.currentTimeMillis() - LiveStreamService.liveStartTimeMs) / 1000L
            } else {
                0L
            }
            val durStr = String.format(Locale.US, "%02d:%02d", elapsedSec / 60, elapsedSec % 60)
            tvLiveStatusBanner.text = "${LiveStreamService.statusText}\nDurasi: $durStr • Upload: $kbps kbps • Tanpa simpan ke HP"
            tvLiveStatusBanner.setTextColor(Color.parseColor("#FFCDD2"))
            tvLiveStatusBanner.background = GradientDrawable().apply {
                setColor(Color.parseColor("#2C1518"))
                cornerRadius = 16f
                setStroke(2, Color.parseColor("#E53935"))
            }
        } else {
            btnToggleLive.text = "📡 Mulai Live Stream"
            btnToggleLive.setTextColor(Color.parseColor("#081318"))
            btnToggleLive.background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E5FF"))
                cornerRadius = 22f
            }
            tvLiveStatusBanner.text = "Mode Hemat Penyimpanan: Video siaran langsung dikirim ke YouTube/TikTok dan tidak disimpan ke HP."
            tvLiveStatusBanner.setTextColor(Color.parseColor("#80CBC4"))
            tvLiveStatusBanner.background = GradientDrawable().apply {
                setColor(Color.parseColor("#142226"))
                cornerRadius = 16f
                setStroke(2, Color.parseColor("#233B42"))
            }
        }
    }

    private fun createUtilityPillButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.parseColor("#E0F7FA"))
            setPadding(16, 16, 16, 16)
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1B1E29"))
                cornerRadius = 18f
                setStroke(2, Color.parseColor("#2E384D"))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createStyledRadioButton(
        label: String,
        viewId: Int,
        checked: Boolean,
        equalWeight: Boolean = false,
        onSelect: () -> Unit
    ): RadioButton {
        return RadioButton(this).apply {
            text = label
            textSize = 13.5f
            setTextColor(Color.WHITE)
            buttonTintList = accentTint
            id = viewId
            isChecked = checked
            setPadding(8, 10, 8, 10)
            if (equalWeight) {
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }
            setOnClickListener { onSelect() }
        }
    }

    private fun createStyledCheckBox(
        label: String,
        checked: Boolean,
        onToggle: (Boolean) -> Unit
    ): CheckBox {
        return CheckBox(this).apply {
            text = label
            textSize = 13.5f
            setTextColor(Color.WHITE)
            buttonTintList = accentTint
            isChecked = checked
            setPadding(8, 10, 8, 10)
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        }
    }

    private fun createSubLabel(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#B0BEC5"))
            setPadding(0, 6, 0, 6)
        }
    }

    private fun createSectionDivider(): View {
        return View(this).apply {
            setBackgroundColor(Color.parseColor("#2A2A35"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                2
            ).apply { topMargin = 12; bottomMargin = 12 }
        }
    }

    private fun rebuildFpsOptions() {
        rgFps.removeAllViews()
        val currentRes = supportedResolutions.getOrElse(selectedResolutionIndex) {
            supportedResolutions.first()
        }
        val fpsOptions = DeviceCapabilities.getSupportedFpsOptions(this, currentRes.width, currentRes.height)
        if (selectedFps !in fpsOptions) {
            selectedFps = fpsOptions.last()
        }

        fpsOptions.forEachIndexed { idx, fpsVal ->
            rgFps.addView(
                createStyledRadioButton(
                    label = "$fpsVal FPS",
                    viewId = 8000 + idx,
                    checked = (fpsVal == selectedFps),
                    equalWeight = true
                ) {
                    selectedFps = fpsVal
                    savePreferences()
                    updateBitrateHint()
                }
            )
        }
        updateBitrateHint()
    }

    private fun updateBitrateHint() {
        val currentRes = supportedResolutions.getOrElse(selectedResolutionIndex) {
            supportedResolutions.first()
        }
        val bitrateMbps = DeviceCapabilities.calculateRecommendedBitrate(
            currentRes.width,
            currentRes.height,
            selectedFps
        ) / 1_000_000.0
        tvBitrateHint.text = String.format(
            Locale.getDefault(),
            "Target Output: %d×%d @ %d FPS • Bitrate: %.1f Mbps",
            currentRes.width,
            currentRes.height,
            selectedFps,
            bitrateMbps
        )
    }

    private fun loadSavedPreferences() {
        activeAppMode = prefs.getInt("active_app_mode", 0).coerceIn(0, 1)

        selectedResolutionIndex = prefs.getInt("res_idx", 0).coerceIn(0, supportedResolutions.lastIndex)
        selectedFps = prefs.getInt("fps", 30)
        selectedAudioMode = runCatching {
            AudioMode.valueOf(prefs.getString("audio_mode", AudioMode.INTERNAL_AND_MIC.name)!!)
        }.getOrDefault(AudioMode.INTERNAL_AND_MIC)
        selectedVoiceEffect = runCatching {
            VoiceEffect.valueOf(prefs.getString("voice_fx", VoiceEffect.NORMAL.name)!!)
        }.getOrDefault(VoiceEffect.NORMAL)
        selectedFacecamMode = runCatching {
            FacecamMode.valueOf(prefs.getString("facecam_mode", FacecamMode.OFF.name)!!)
        }.getOrDefault(FacecamMode.OFF)

        floatingEnabled = prefs.getBoolean("floating_enabled", true)
        floatingSizeDp = prefs.getInt("floating_size", 40)
        floatingAlpha = prefs.getFloat("floating_alpha", 0.85f)
        floatingShowLabels = prefs.getBoolean("floating_labels", true)

        streamPlatform = runCatching {
            StreamPlatformPreset.valueOf(prefs.getString("stream_platform", StreamPlatformPreset.YOUTUBE.name)!!)
        }.getOrDefault(StreamPlatformPreset.YOUTUBE)
        streamServerUrl = prefs.getString("stream_server_url", StreamPlatformPreset.YOUTUBE.defaultUrl).orEmpty()
        streamKey = prefs.getString("stream_key", "").orEmpty()
        streamPortrait9x16 = prefs.getBoolean("stream_portrait", false)
        streamShortSidePx = prefs.getInt("stream_short_px", 720)
        streamFps = prefs.getInt("stream_fps", 30)
        streamBitrateBps = prefs.getInt("stream_bitrate_bps", 2_500_000)
    }

    private fun savePreferences() {
        prefs.edit()
            .putInt("active_app_mode", activeAppMode)
            .putInt("res_idx", selectedResolutionIndex)
            .putInt("fps", selectedFps)
            .putString("audio_mode", selectedAudioMode.name)
            .putString("voice_fx", selectedVoiceEffect.name)
            .putString("facecam_mode", selectedFacecamMode.name)
            .putBoolean("floating_enabled", floatingEnabled)
            .putInt("floating_size", floatingSizeDp)
            .putFloat("floating_alpha", floatingAlpha)
            .putBoolean("floating_labels", floatingShowLabels)
            .putString("stream_platform", streamPlatform.name)
            .putString("stream_server_url", streamServerUrl)
            .putString("stream_key", streamKey)
            .putBoolean("stream_portrait", streamPortrait9x16)
            .putInt("stream_short_px", streamShortSidePx)
            .putInt("stream_fps", streamFps)
            .putInt("stream_bitrate_bps", streamBitrateBps)
            .apply()
    }

    private fun loadRecordingsListAsync() {
        bgExecutor.execute {
            val items = mutableListOf<RecordedMediaItem>()
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            val selectionArgs = arrayOf("%rec0rd!%")
            val sortOrder = "${MediaStore.MediaColumns.DATE_ADDED} DESC"

            val videoProjection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_ADDED
            )
            try {
                contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    videoProjection,
                    selection,
                    selectionArgs,
                    sortOrder
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                    val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                    val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                    val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "video.mp4"
                        var vidW = cursor.getInt(widthCol)
                        var vidH = cursor.getInt(heightCol)
                        var durMs = cursor.getLong(durCol)
                        val sizeBytes = cursor.getLong(sizeCol)
                        val dateSec = cursor.getLong(dateCol)
                        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)

                        if (vidW <= 0 || vidH <= 0 || durMs <= 0L) {
                            try {
                                val retriever = MediaMetadataRetriever()
                                retriever.setDataSource(this, uri)
                                if (vidW <= 0) {
                                    vidW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                                }
                                if (vidH <= 0) {
                                    vidH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                                }
                                if (durMs <= 0L) {
                                    durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                                }
                                retriever.release()
                            } catch (_: Exception) {}
                        }

                        items.add(
                            RecordedMediaItem(
                                uri = uri,
                                name = name,
                                isVideo = true,
                                width = vidW,
                                height = vidH,
                                durationMs = durMs,
                                sizeBytes = sizeBytes,
                                dateAddedSec = dateSec
                            )
                        )
                    }
                }
            } catch (_: Exception) {}

            val sortedItems = items.sortedByDescending { it.dateAddedSec }
            runOnUiThread {
                renderRecordingsList(sortedItems)
            }
        }
    }

    private fun renderRecordingsList(items: List<RecordedMediaItem>) {
        galleryContainer.removeAllViews()

        if (items.isEmpty()) {
            galleryContainer.addView(TextView(this).apply {
                text = "Belum ada video rekaman layar di folder Movies/rec0rd!"
                textSize = 13f
                setTextColor(Color.GRAY)
                gravity = Gravity.CENTER
                setPadding(24, 28, 24, 28)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1B1B22"))
                    cornerRadius = 20f
                }
            })
            return
        }

        for (item in items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 20, 24, 18)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1B1B22"))
                    cornerRadius = 20f
                    setStroke(2, Color.parseColor("#272732"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 14 }
            }

            val tvName = TextView(this).apply {
                text = "🎬 ${item.name}"
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
            }

            val sizeMb = String.format(Locale.getDefault(), "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
            val resStr = if (item.width > 0 && item.height > 0) "${item.width}×${item.height}" else "Resolusi -"
            val totalSec = item.durationMs / 1000
            val durStr = String.format(Locale.getDefault(), "%02d:%02d", totalSec / 60, totalSec % 60)

            val tvMeta = TextView(this).apply {
                text = "$resStr • Durasi $durStr • $sizeMb"
                textSize = 12.5f
                setTextColor(Color.parseColor("#80CBC4"))
                setPadding(0, 6, 0, 14)
            }

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val btnEdit = createGalleryActionButton("▶️ Edit", "#2E7D32", marginEnd = 8) {
                val editIntent = Intent(this, VideoEditorActivity::class.java).apply {
                    putExtra("VIDEO_URI", item.uri.toString())
                }
                startActivity(editIntent)
            }

            val btnShare = createGalleryActionButton("📤 Bagikan", "#1565C0", marginStart = 4, marginEnd = 4) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, item.uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Bagikan Video"))
            }

            val btnDelete = createGalleryActionButton("🗑️ Hapus", "#C62828", marginStart = 8) {
                confirmAndDeleteMedia(item)
            }

            actionRow.addView(btnEdit)
            actionRow.addView(btnShare)
            actionRow.addView(btnDelete)

            card.addView(tvName)
            card.addView(tvMeta)
            card.addView(actionRow)
            galleryContainer.addView(card)
        }
    }

    private fun createGalleryActionButton(
        label: String,
        hexColor: String,
        marginStart: Int = 0,
        marginEnd: Int = 0,
        onClick: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(12, 14, 12, 14)
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor(hexColor))
                cornerRadius = 14f
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                leftMargin = marginStart
                rightMargin = marginEnd
            }
            setOnClickListener { onClick() }
        }
    }

    private fun confirmAndDeleteMedia(item: RecordedMediaItem) {
        AlertDialog.Builder(this)
            .setTitle("Hapus Rekaman?")
            .setMessage("File \"${item.name}\" akan dihapus permanen dari penyimpanan.")
            .setPositiveButton("Hapus") { _, _ ->
                deleteMediaUri(item.uri)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun deleteMediaUri(uri: Uri) {
        try {
            val rows = contentResolver.delete(uri, null, null)
            if (rows > 0) {
                Toast.makeText(this, "File dihapus", Toast.LENGTH_SHORT).show()
                loadRecordingsListAsync()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                deleteRequestLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            }
        } catch (securityException: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                deleteRequestLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                securityException is RecoverableSecurityException
            ) {
                deleteRequestLauncher.launch(
                    IntentSenderRequest.Builder(securityException.userAction.actionIntent.intentSender).build()
                )
            } else {
                Toast.makeText(this, "Gagal menghapus file", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Error hapus: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createCardContainer(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(26, 22, 26, 22)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1B1B22"))
                cornerRadius = 22f
                setStroke(2, Color.parseColor("#262631"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 16 }
        }
    }

    private fun createCardHeader(title: String): TextView {
        return TextView(this).apply {
            text = title
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#00E5FF"))
            setPadding(0, 0, 0, 10)
        }
    }

    private fun checkPermissionsAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Aktifkan izin 'Tampilkan di atas aplikasi lain' untuk rec0rd!",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
            return
        }
        checkRuntimePermissions()
    }

    private fun checkRuntimePermissions() {
        val requiredPermissions = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requiredPermissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val allGranted = requiredPermissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

        if (allGranted) {
            requestScreenCapture()
        } else {
            permissionLauncher.launch(requiredPermissions.toTypedArray())
        }
    }

    private fun requestScreenCapture() {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun stopRecordService() {
        val serviceIntent = Intent(this, RecordService::class.java).apply {
            action = RecordService.ACTION_STOP
        }
        startService(serviceIntent)
        updateRecordButtonState(false)
        Toast.makeText(this, "Video disimpan ke Movies/rec0rd!", Toast.LENGTH_LONG).show()
        galleryContainer.postDelayed({ loadRecordingsListAsync() }, 800)
    }

    private fun stopLiveStreamService() {
        val serviceIntent = Intent(this, LiveStreamService::class.java).apply {
            action = LiveStreamService.ACTION_STOP_LIVE
        }
        startService(serviceIntent)
        updateLiveUiState()
    }

    override fun onResume() {
        super.onResume()
        updateRecordButtonState(RecordService.isRecording)
        updateLiveUiState()
        loadRecordingsListAsync()
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        super.onDestroy()
    }
}
