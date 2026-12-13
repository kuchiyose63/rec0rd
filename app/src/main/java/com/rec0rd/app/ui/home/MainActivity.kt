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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import com.rec0rd.app.overlay.FacecamMode
import com.rec0rd.app.service.RecordService
import com.rec0rd.app.ui.OpenSourceLicensesScreen
import com.rec0rd.app.ui.editor.VideoEditorActivity
import com.rec0rd.app.util.AppChangelog
import com.rec0rd.app.util.DeviceCapabilities
import com.rec0rd.app.util.ResolutionOption
import java.util.Locale
import java.util.concurrent.Executors

data class RecordedVideoItem(
    val uri: Uri,
    val name: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val sizeBytes: Long
)

class MainActivity : ComponentActivity() {

    private lateinit var scrollView: ScrollView
    private lateinit var licensesContainer: FrameLayout
    private lateinit var btnToggleRecord: Button
    private lateinit var galleryHeader: TextView
    private lateinit var galleryContainer: LinearLayout
    private lateinit var rgFps: RadioGroup
    private lateinit var tvBitrateHint: TextView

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

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("rec0rd_prefs", Context.MODE_PRIVATE) }
    private val accentTint by lazy { ColorStateList.valueOf(Color.parseColor("#00E5FF")) }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closeLicensesScreen()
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
            Toast.makeText(this, "Video berhasil dihapus", Toast.LENGTH_SHORT).show()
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
            text = "Layar Maks: ${maxRes.width}×${maxRes.height} • Dual Audio • Facecam"
            textSize = 12.5f
            setTextColor(Color.parseColor("#90A4AE"))
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 18)
        }

        layout.addView(titleRow)
        layout.addView(subtitle)

        // --- BARIS TOMBOL AKSI UTAMA (REKAM + PINTASAN GALERI) ---
        val primaryActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 12 }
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

        val btnJumpGallery = Button(this).apply {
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

        primaryActionRow.addView(btnToggleRecord)
        primaryActionRow.addView(btnJumpGallery)
        layout.addView(primaryActionRow)

        // --- BARIS TOMBOL INFO SEJAJAR (CHANGELOG & LISENSI OPEN SOURCE) ---
        val infoButtonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 20 }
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

        // --- 1. PENGATURAN RESOLUSI & FPS ---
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

        layout.addView(videoCard)

        // --- 2. PENGATURAN FACECAM ---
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
        layout.addView(camCard)

        // --- 3. PENGATURAN AUDIO & EFEK SUARA ---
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
        layout.addView(audioCard)

        // --- 4. PENGATURAN & PANDUAN FLOATING MENU ---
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
                • ⏹ : Stop rekam & simpan video (atau lewat notifikasi)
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
        layout.addView(menuCard)

        // --- 5. GALERI HASIL REKAMAN ---
        galleryHeader = TextView(this).apply {
            text = "Hasil Rekaman (Movies/rec0rd!)"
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
    }

    private fun savePreferences() {
        prefs.edit()
            .putInt("res_idx", selectedResolutionIndex)
            .putInt("fps", selectedFps)
            .putString("audio_mode", selectedAudioMode.name)
            .putString("voice_fx", selectedVoiceEffect.name)
            .putString("facecam_mode", selectedFacecamMode.name)
            .putBoolean("floating_enabled", floatingEnabled)
            .putInt("floating_size", floatingSizeDp)
            .putFloat("floating_alpha", floatingAlpha)
            .putBoolean("floating_labels", floatingShowLabels)
            .apply()
    }

    private fun loadRecordingsListAsync() {
        bgExecutor.execute {
            val items = mutableListOf<RecordedVideoItem>()
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE
            )
            val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
            val selectionArgs = arrayOf("%rec0rd!%")
            val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

            try {
                contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection,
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

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "video.mp4"
                        var vidW = cursor.getInt(widthCol)
                        var vidH = cursor.getInt(heightCol)
                        var durMs = cursor.getLong(durCol)
                        val sizeBytes = cursor.getLong(sizeCol)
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

                        items.add(RecordedVideoItem(uri, name, vidW, vidH, durMs, sizeBytes))
                    }
                }
            } catch (_: Exception) {}

            runOnUiThread {
                renderRecordingsList(items)
            }
        }
    }

    private fun renderRecordingsList(items: List<RecordedVideoItem>) {
        galleryContainer.removeAllViews()

        if (items.isEmpty()) {
            galleryContainer.addView(TextView(this).apply {
                text = "Belum ada video rekaman di folder Movies/rec0rd!"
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

            val totalSec = item.durationMs / 1000
            val durStr = String.format(Locale.getDefault(), "%02d:%02d", totalSec / 60, totalSec % 60)
            val sizeMb = String.format(Locale.getDefault(), "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
            val resStr = if (item.width > 0 && item.height > 0) "${item.width}×${item.height}" else "Resolusi -"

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
                confirmAndDeleteVideo(item)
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

    private fun confirmAndDeleteVideo(item: RecordedVideoItem) {
        AlertDialog.Builder(this)
            .setTitle("Hapus Rekaman?")
            .setMessage("Video \"${item.name}\" akan dihapus permanen dari penyimpanan.")
            .setPositiveButton("Hapus") { _, _ ->
                deleteVideoUri(item.uri)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun deleteVideoUri(uri: Uri) {
        try {
            val rows = contentResolver.delete(uri, null, null)
            if (rows > 0) {
                Toast.makeText(this, "Video dihapus", Toast.LENGTH_SHORT).show()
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
