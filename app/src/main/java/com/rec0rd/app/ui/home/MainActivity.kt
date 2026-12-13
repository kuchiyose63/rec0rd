package com.rec0rd.app.ui.home

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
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
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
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
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import com.rec0rd.app.overlay.FacecamMode
import com.rec0rd.app.service.RecordService
import com.rec0rd.app.ui.OpenSourceLicensesScreen
import com.rec0rd.app.ui.camera.CameraCaptureScreen
import com.rec0rd.app.ui.camera.CameraInitialSettings
import com.rec0rd.app.ui.camera.CameraSubMode
import com.rec0rd.app.ui.camera.VideoQualityOption
import com.rec0rd.app.ui.camera.WhiteBalancePreset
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

class MainActivity : ComponentActivity() {

    private lateinit var scrollView: ScrollView
    private lateinit var licensesContainer: FrameLayout
    private lateinit var cameraContainer: FrameLayout

    private lateinit var btnModeScreen: Button
    private lateinit var btnModeCamera: Button
    private lateinit var screenRecordSection: LinearLayout
    private lateinit var cameraModeSection: LinearLayout

    private lateinit var btnToggleRecord: Button
    private lateinit var galleryHeader: TextView
    private lateinit var galleryContainer: LinearLayout
    private lateinit var rgFps: RadioGroup
    private lateinit var tvBitrateHint: TextView

    // 0 = Mode Rekam Layar, 1 = Mode Pixel Camera
    private var activeAppMode = 0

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

    // Pengaturan Custom Mode Kamera Pixel / GCam
    private var camDefaultSubMode: CameraSubMode = CameraSubMode.PHOTO
    private var camLensFacing: Int = CameraSelector.LENS_FACING_BACK
    private var camVideoQuality: VideoQualityOption = VideoQualityOption.FHD_1080
    private var camUseRatio16x9: Boolean = true
    private var camTimerSeconds: Int = 0
    private var camFlashMode: Int = ImageCapture.FLASH_MODE_OFF
    private var camShowGrid: Boolean = true
    private var camPixelHdrEnabled: Boolean = true
    private var camHdrBracketingEnabled: Boolean = true
    private var camBurstDenoiseEnabled: Boolean = true
    private var camRawCaptureEnabled: Boolean = false
    private var camDisableIspSmoothingOnBurst: Boolean = true
    private var camShadowBoost: Float = 0.35f
    private var camShowHorizonLeveler: Boolean = true
    private var camVideoStabilization: Boolean = true
    private var camWhiteBalance: WhiteBalancePreset = WhiteBalancePreset.AUTO

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("rec0rd_prefs", Context.MODE_PRIVATE) }
    private val accentTint by lazy { ColorStateList.valueOf(Color.parseColor("#00E5FF")) }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                licensesContainer.visibility == View.VISIBLE -> closeLicensesScreen()
                cameraContainer.visibility == View.VISIBLE -> closeCameraScreen()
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
                "Izin overlay diperlukan untuk tombol melayang, facecam & kuas",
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
            Toast.makeText(this, "Izin audio diperlukan untuk merekam suara", Toast.LENGTH_SHORT).show()
        }
    }

    private val cameraOnlyPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] ?: false
        if (cameraGranted) {
            launchCameraOverlayView()
        } else {
            Toast.makeText(this, "Izin kamera diperlukan untuk membuka mode kamera", Toast.LENGTH_SHORT).show()
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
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
            text = "Layar Maks: ${maxRes.width}×${maxRes.height} • Screen Record & Computational Camera"
            textSize = 12.5f
            setTextColor(Color.parseColor("#90A4AE"))
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 16)
        }

        layout.addView(titleRow)
        layout.addView(subtitle)

        // --- SWITCHER 2 MODE UTAMA (SCREEN RECORD vs CAMERA) ---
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

        btnModeCamera = Button(this).apply {
            text = "📷 Pixel Camera"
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
        modeSwitcherRow.addView(btnModeCamera)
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
        // BAGIAN A: MODE 1 - SCREEN RECORD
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
                if (RecordService.isRecording) {
                    stopRecordService()
                } else {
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
            text = "Ketuk jendela kamera saat rekam untuk mengubah ukuran."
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
                    savePreferences()
                }
            )
        }
        camCard.addView(rgCam)
        screenRecordSection.addView(camCard)

        // 3. PENGATURAN AUDIO & EFEK SUARA
        val audioCard = createCardContainer()
        audioCard.addView(createCardHeader("3. Sumber Audio & Efek Suara"))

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
                label = "Tampilkan Tombol Melayang Saat Rekam",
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
                • 📷/📹/✨ : Ubah mode Facecam (Mati / Frameless / Cutout)
                • 🔄 : Balik kamera depan / belakang
                • 🔲 : Ubah bingkai Facecam (Kotak / Lingkaran)
                • ✏️ / 🎨 / 🧹 : Kuas coretan layar, ganti warna & hapus
                • ⏹ : Stop rekam & simpan video (kembali otomatis ke app)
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
        // BAGIAN B: MODE 2 - PIXEL CAMERA / COMPUTATIONAL PHOTOGRAPHY
        // =========================================================================
        cameraModeSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val cameraActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 16 }
        }

        val btnOpenCamera = Button(this).apply {
            text = "📷 Buka Pixel Camera"
            textSize = 15f
            isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#081318"))
            setPadding(24, 24, 24, 24)
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#00E5FF"))
                cornerRadius = 22f
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                2.2f
            ).apply { rightMargin = 10 }
            setOnClickListener { openCameraScreen() }
        }

        val btnJumpGalleryCam = createGalleryShortcutButton()

        cameraActionRow.addView(btnOpenCamera)
        cameraActionRow.addView(btnJumpGalleryCam)
        cameraModeSection.addView(cameraActionRow)

        // 1. MODE PEMOTRETAN PIXEL & LENSA
        val camModeCard = createCardContainer()
        camModeCard.addView(createCardHeader("1. Mode Pemotretan Pixel & Lensa"))

        camModeCard.addView(createSubLabel("Mode Awal Saat Kamera Dibuka"))
        val rgCamSubMode = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Pair("✨ Kamera HDR+ (3-Frame Exposure Bracketing)", CameraSubMode.PHOTO),
            Pair("🌙 Night Sight (4-Frame Burst Denoising)", CameraSubMode.NIGHT_SIGHT),
            Pair("👤 Portrait (Bokeh Latar Belakang)", CameraSubMode.PORTRAIT),
            Pair("🎥 Rekam Video Stabil (EIS / OIS)", CameraSubMode.VIDEO)
        ).forEachIndexed { idx, (lbl, mode) ->
            rgCamSubMode.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 9000 + idx,
                    checked = (camDefaultSubMode == mode)
                ) {
                    camDefaultSubMode = mode
                    savePreferences()
                }
            )
        }
        camModeCard.addView(rgCamSubMode)
        camModeCard.addView(createSectionDivider())

        camModeCard.addView(createSubLabel("Lensa Kamera Utama"))
        val rgCamLens = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(
            Pair("🔄 Belakang", CameraSelector.LENS_FACING_BACK),
            Pair("🤳 Depan (Selfie)", CameraSelector.LENS_FACING_FRONT)
        ).forEachIndexed { idx, (lbl, facing) ->
            rgCamLens.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 9100 + idx,
                    checked = (camLensFacing == facing),
                    equalWeight = true
                ) {
                    camLensFacing = facing
                    savePreferences()
                }
            )
        }
        camModeCard.addView(rgCamLens)
        cameraModeSection.addView(camModeCard)

        // 2. COMPUTATIONAL PHOTOGRAPHY & RAW DNG
        val pixelEngineCard = createCardContainer()
        pixelEngineCard.addView(createCardHeader("2. Engine Multi-Frame HDR+, Burst & RAW"))

        pixelEngineCard.addView(
            createStyledCheckBox(
                label = "Multi-Frame HDR Bracketing (Gabung EV-, EV 0, EV+)",
                checked = camHdrBracketingEnabled
            ) { checked ->
                camHdrBracketingEnabled = checked
                savePreferences()
            }
        )

        pixelEngineCard.addView(
            createStyledCheckBox(
                label = "Night Sight Burst Denoising (Tumpuk 4 Frame Malam)",
                checked = camBurstDenoiseEnabled
            ) { checked ->
                camBurstDenoiseEnabled = checked
                savePreferences()
            }
        )

        pixelEngineCard.addView(
            createStyledCheckBox(
                label = "Matikan ISP Oversmoothing saat Burst (Anti Cat Air)",
                checked = camDisableIspSmoothingOnBurst
            ) { checked ->
                camDisableIspSmoothingOnBurst = checked
                savePreferences()
            }
        )

        pixelEngineCard.addView(
            createStyledCheckBox(
                label = "Simpan Foto RAW (.DNG) + JPEG (Jika Sensor Mendukung)",
                checked = camRawCaptureEnabled
            ) { checked ->
                camRawCaptureEnabled = checked
                savePreferences()
            }
        )

        pixelEngineCard.addView(
            createStyledCheckBox(
                label = "Horizon Leveler (Waterpass Kemiringan 0°)",
                checked = camShowHorizonLeveler
            ) { checked ->
                camShowHorizonLeveler = checked
                savePreferences()
            }
        )

        pixelEngineCard.addView(
            createStyledCheckBox(
                label = "Stabilisasi Video Kamera (EIS / OIS)",
                checked = camVideoStabilization
            ) { checked ->
                camVideoStabilization = checked
                savePreferences()
            }
        )

        pixelEngineCard.addView(
            createStyledCheckBox(
                label = "Garis Bantu Grid (3×3)",
                checked = camShowGrid
            ) { checked ->
                camShowGrid = checked
                savePreferences()
            }
        )

        pixelEngineCard.addView(createSectionDivider())
        pixelEngineCard.addView(createSubLabel("Resolusi Rekam Video Kamera"))
        val rgCamQuality = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        VideoQualityOption.entries.forEachIndexed { idx, opt ->
            rgCamQuality.addView(
                createStyledRadioButton(
                    label = opt.shortLabel,
                    viewId = 9200 + idx,
                    checked = (camVideoQuality == opt),
                    equalWeight = true
                ) {
                    camVideoQuality = opt
                    savePreferences()
                }
            )
        }
        pixelEngineCard.addView(rgCamQuality)
        pixelEngineCard.addView(createSectionDivider())

        pixelEngineCard.addView(createSubLabel("Rasio Aspek Bingkai"))
        val rgCamRatio = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(
            Pair("16:9 (Layar Penuh)", true),
            Pair("4:3 (Standar Foto)", false)
        ).forEachIndexed { idx, (lbl, is16x9) ->
            rgCamRatio.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 9300 + idx,
                    checked = (camUseRatio16x9 == is16x9),
                    equalWeight = true
                ) {
                    camUseRatio16x9 = is16x9
                    savePreferences()
                }
            )
        }
        pixelEngineCard.addView(rgCamRatio)
        cameraModeSection.addView(pixelEngineCard)

        // 3. TIMER & FLASH
        val camExtraCard = createCardContainer()
        camExtraCard.addView(createCardHeader("3. Timer & Mode Flash"))

        camExtraCard.addView(createSubLabel("Timer Jepret Foto"))
        val rgCamTimer = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(Pair("Off", 0), Pair("3s", 3), Pair("5s", 5), Pair("10s", 10)).forEachIndexed { idx, (lbl, sec) ->
            rgCamTimer.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 9400 + idx,
                    checked = (camTimerSeconds == sec),
                    equalWeight = true
                ) {
                    camTimerSeconds = sec
                    savePreferences()
                }
            )
        }
        camExtraCard.addView(rgCamTimer)
        camExtraCard.addView(createSectionDivider())

        camExtraCard.addView(createSubLabel("Mode Flash Foto"))
        val rgCamFlash = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf(
            Pair("Off", ImageCapture.FLASH_MODE_OFF),
            Pair("On", ImageCapture.FLASH_MODE_ON),
            Pair("Auto", ImageCapture.FLASH_MODE_AUTO)
        ).forEachIndexed { idx, (lbl, mode) ->
            rgCamFlash.addView(
                createStyledRadioButton(
                    label = lbl,
                    viewId = 9500 + idx,
                    checked = (camFlashMode == mode),
                    equalWeight = true
                ) {
                    camFlashMode = mode
                    savePreferences()
                }
            )
        }
        camExtraCard.addView(rgCamFlash)

        val camTip = TextView(this).apply {
            text = "Tips: Saat memotret HDR+ 3-Frame atau Night Sight 4-Frame, tahan ponsel sekitar 0,5 detik hingga proses penyelarasan selesai."
            textSize = 11.5f
            setLineSpacing(4f, 1f)
            setTextColor(Color.parseColor("#CFD8DC"))
            setPadding(18, 14, 18, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#23242E"))
                cornerRadius = 16f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12 }
        }
        camExtraCard.addView(camTip)
        cameraModeSection.addView(camExtraCard)

        layout.addView(cameraModeSection)

        // =========================================================================
        // GALERI HASIL REKAMAN & FOTO (UNTUK KEDUA MODE)
        // =========================================================================
        galleryHeader = TextView(this).apply {
            text = "Hasil Rekaman & Foto (rec0rd!)"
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

        cameraContainer = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.BLACK)
        }
        rootContainer.addView(
            cameraContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(rootContainer)
        switchAppMode(activeAppMode)
        handleReturnFromStopIntent(intent)
        loadRecordingsListAsync()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleReturnFromStopIntent(intent)
        updateRecordButtonState(RecordService.isRecording)
        loadRecordingsListAsync()
    }

    private fun handleReturnFromStopIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(RecordService.EXTRA_FROM_STOP_RECORD, false) == true) {
            intent.removeExtra(RecordService.EXTRA_FROM_STOP_RECORD)
            updateRecordButtonState(false)
            Toast.makeText(this, "Rekaman selesai & tersimpan di Movies/rec0rd!", Toast.LENGTH_LONG).show()
            galleryContainer.postDelayed({ loadRecordingsListAsync() }, 600)
        }
    }

    private fun switchAppMode(mode: Int) {
        activeAppMode = mode
        savePreferences()

        if (mode == 0) {
            screenRecordSection.visibility = View.VISIBLE
            cameraModeSection.visibility = View.GONE

            btnModeScreen.setTypeface(null, Typeface.BOLD)
            btnModeScreen.setTextColor(Color.parseColor("#00E5FF"))
            btnModeScreen.background = GradientDrawable().apply {
                setColor(Color.parseColor("#152C34"))
                cornerRadius = 18f
                setStroke(2, Color.parseColor("#00E5FF"))
            }

            btnModeCamera.setTypeface(null, Typeface.NORMAL)
            btnModeCamera.setTextColor(Color.parseColor("#90A4AE"))
            btnModeCamera.background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = 18f
            }
        } else {
            screenRecordSection.visibility = View.GONE
            cameraModeSection.visibility = View.VISIBLE

            btnModeCamera.setTypeface(null, Typeface.BOLD)
            btnModeCamera.setTextColor(Color.parseColor("#00E5FF"))
            btnModeCamera.background = GradientDrawable().apply {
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

    private fun openCameraScreen() {
        val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasCam) {
            cameraOnlyPermissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
            return
        }
        launchCameraOverlayView()
    }

    private fun launchCameraOverlayView() {
        cameraContainer.removeAllViews()
        val initialSettings = CameraInitialSettings(
            subMode = camDefaultSubMode,
            lensFacing = camLensFacing,
            videoQuality = camVideoQuality,
            useRatio16x9 = camUseRatio16x9,
            timerSeconds = camTimerSeconds,
            flashMode = camFlashMode,
            showGrid = camShowGrid,
            pixelHdrEnabled = camPixelHdrEnabled,
            hdrBracketingEnabled = camHdrBracketingEnabled,
            burstDenoiseEnabled = camBurstDenoiseEnabled,
            rawCaptureEnabled = camRawCaptureEnabled,
            disableIspSmoothingOnBurst = camDisableIspSmoothingOnBurst,
            shadowBoost = camShadowBoost,
            showHorizonLeveler = camShowHorizonLeveler,
            videoStabilization = camVideoStabilization,
            whiteBalance = camWhiteBalance
        )
        val composeView = ComposeView(this).apply {
            setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    CameraCaptureScreen(
                        initialSettings = initialSettings,
                        onSettingsChanged = { updated ->
                            camDefaultSubMode = updated.subMode
                            camLensFacing = updated.lensFacing
                            camVideoQuality = updated.videoQuality
                            camUseRatio16x9 = updated.useRatio16x9
                            camTimerSeconds = updated.timerSeconds
                            camFlashMode = updated.flashMode
                            camShowGrid = updated.showGrid
                            camPixelHdrEnabled = updated.pixelHdrEnabled
                            camHdrBracketingEnabled = updated.hdrBracketingEnabled
                            camBurstDenoiseEnabled = updated.burstDenoiseEnabled
                            camRawCaptureEnabled = updated.rawCaptureEnabled
                            camDisableIspSmoothingOnBurst = updated.disableIspSmoothingOnBurst
                            camShadowBoost = updated.shadowBoost
                            camShowHorizonLeveler = updated.showHorizonLeveler
                            camVideoStabilization = updated.videoStabilization
                            camWhiteBalance = updated.whiteBalance
                            savePreferences()
                        },
                        onMediaSaved = { _, _ ->
                            loadRecordingsListAsync()
                        },
                        onClose = {
                            closeCameraScreen()
                        }
                    )
                }
            }
        }
        cameraContainer.addView(
            composeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        cameraContainer.visibility = View.VISIBLE
        backCallback.isEnabled = true
    }

    private fun closeCameraScreen() {
        cameraContainer.visibility = View.GONE
        cameraContainer.removeAllViews()
        backCallback.isEnabled = (licensesContainer.visibility == View.VISIBLE)
        loadRecordingsListAsync()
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
        backCallback.isEnabled = (cameraContainer.visibility == View.VISIBLE)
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

        camDefaultSubMode = runCatching {
            CameraSubMode.valueOf(prefs.getString("cam_sub_mode", CameraSubMode.PHOTO.name)!!)
        }.getOrDefault(CameraSubMode.PHOTO)
        camLensFacing = prefs.getInt("cam_lens_facing", CameraSelector.LENS_FACING_BACK)
        camVideoQuality = runCatching {
            VideoQualityOption.valueOf(prefs.getString("cam_video_quality", VideoQualityOption.FHD_1080.name)!!)
        }.getOrDefault(VideoQualityOption.FHD_1080)
        camUseRatio16x9 = prefs.getBoolean("cam_ratio_16x9", true)
        camTimerSeconds = prefs.getInt("cam_timer_sec", 0)
        camFlashMode = prefs.getInt("cam_flash_mode", ImageCapture.FLASH_MODE_OFF)
        camShowGrid = prefs.getBoolean("cam_show_grid", true)
        camPixelHdrEnabled = prefs.getBoolean("cam_pixel_hdr", true)
        camHdrBracketingEnabled = prefs.getBoolean("cam_hdr_bracketing", true)
        camBurstDenoiseEnabled = prefs.getBoolean("cam_burst_denoise", true)
        camRawCaptureEnabled = prefs.getBoolean("cam_raw_capture", false)
        camDisableIspSmoothingOnBurst = prefs.getBoolean("cam_disable_isp_smooth", true)
        camShadowBoost = prefs.getFloat("cam_shadow_boost", 0.35f)
        camShowHorizonLeveler = prefs.getBoolean("cam_horizon_leveler", true)
        camVideoStabilization = prefs.getBoolean("cam_video_stab", true)
        camWhiteBalance = runCatching {
            WhiteBalancePreset.valueOf(prefs.getString("cam_wb", WhiteBalancePreset.AUTO.name)!!)
        }.getOrDefault(WhiteBalancePreset.AUTO)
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
            .putString("cam_sub_mode", camDefaultSubMode.name)
            .putInt("cam_lens_facing", camLensFacing)
            .putString("cam_video_quality", camVideoQuality.name)
            .putBoolean("cam_ratio_16x9", camUseRatio16x9)
            .putInt("cam_timer_sec", camTimerSeconds)
            .putInt("cam_flash_mode", camFlashMode)
            .putBoolean("cam_show_grid", camShowGrid)
            .putBoolean("cam_pixel_hdr", camPixelHdrEnabled)
            .putBoolean("cam_hdr_bracketing", camHdrBracketingEnabled)
            .putBoolean("cam_burst_denoise", camBurstDenoiseEnabled)
            .putBoolean("cam_raw_capture", camRawCaptureEnabled)
            .putBoolean("cam_disable_isp_smooth", camDisableIspSmoothingOnBurst)
            .putFloat("cam_shadow_boost", camShadowBoost)
            .putBoolean("cam_horizon_leveler", camShowHorizonLeveler)
            .putBoolean("cam_video_stab", camVideoStabilization)
            .putString("cam_wb", camWhiteBalance.name)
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

            val imageProjection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_ADDED
            )
            try {
                contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    imageProjection,
                    selection,
                    selectionArgs,
                    sortOrder
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
                    val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                    val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "photo.jpg"
                        val imgW = cursor.getInt(widthCol)
                        val imgH = cursor.getInt(heightCol)
                        val sizeBytes = cursor.getLong(sizeCol)
                        val dateSec = cursor.getLong(dateCol)
                        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

                        items.add(
                            RecordedMediaItem(
                                uri = uri,
                                name = name,
                                isVideo = false,
                                width = imgW,
                                height = imgH,
                                durationMs = 0L,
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
                text = "Belum ada video rekaman atau foto di folder rec0rd!"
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
            val isDng = item.name.endsWith(".dng", ignoreCase = true)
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

            val iconPrefix = when {
                item.isVideo -> "🎬"
                isDng -> "🎞️"
                else -> "🖼️"
            }
            val tvName = TextView(this).apply {
                text = "$iconPrefix ${item.name}"
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
            }

            val sizeMb = String.format(Locale.getDefault(), "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
            val resStr = if (item.width > 0 && item.height > 0) "${item.width}×${item.height}" else "Resolusi -"
            val metaText = when {
                item.isVideo -> {
                    val totalSec = item.durationMs / 1000
                    val durStr = String.format(Locale.getDefault(), "%02d:%02d", totalSec / 60, totalSec % 60)
                    "$resStr • Durasi $durStr • $sizeMb"
                }
                isDng -> "RAW Sensor DNG • $resStr • $sizeMb"
                else -> "Foto Pixel HDR+ • $resStr • $sizeMb"
            }

            val tvMeta = TextView(this).apply {
                text = metaText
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

            val primaryBtnLabel = if (item.isVideo) "▶️ Edit" else "👁️ Lihat"
            val btnPrimary = createGalleryActionButton(primaryBtnLabel, "#2E7D32", marginEnd = 8) {
                if (item.isVideo) {
                    val editIntent = Intent(this, VideoEditorActivity::class.java).apply {
                        putExtra("VIDEO_URI", item.uri.toString())
                    }
                    startActivity(editIntent)
                } else {
                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(item.uri, if (isDng) "image/x-adobe-dng" else "image/jpeg")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(viewIntent, "Buka Foto"))
                }
            }

            val btnShare = createGalleryActionButton("📤 Bagikan", "#1565C0", marginStart = 4, marginEnd = 4) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = when {
                        item.isVideo -> "video/mp4"
                        isDng -> "image/x-adobe-dng"
                        else -> "image/jpeg"
                    }
                    putExtra(Intent.EXTRA_STREAM, item.uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, if (item.isVideo) "Bagikan Video" else "Bagikan Foto"))
            }

            val btnDelete = createGalleryActionButton("🗑️ Hapus", "#C62828", marginStart = 8) {
                confirmAndDeleteMedia(item)
            }

            actionRow.addView(btnPrimary)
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
            .setTitle(if (item.isVideo) "Hapus Rekaman?" else "Hapus Foto?")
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

    override fun onResume() {
        super.onResume()
        updateRecordButtonState(RecordService.isRecording)
        loadRecordingsListAsync()
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        super.onDestroy()
    }
}
