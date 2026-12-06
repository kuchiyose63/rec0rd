package com.rec0rd.app.ui.home

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import com.rec0rd.app.overlay.FacecamMode
import com.rec0rd.app.service.RecordService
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

    private lateinit var btnToggleRecord: Button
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
            btnToggleRecord.text = "⏹ Hentikan Rekaman"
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

        supportedResolutions = DeviceCapabilities.getSupportedResolutions(this)
        loadSavedPreferences()

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(40, 48, 40, 56)
        }

        val title = TextView(this).apply {
            text = "rec0rd! ${AppChangelog.CURRENT_VERSION}"
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val maxRes = supportedResolutions.first()
        val subtitle = TextView(this).apply {
            text = "Deteksi Layar Maks: ${maxRes.width}×${maxRes.height} • Dual Audio • Facecam"
            textSize = 12.5f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 12)
        }

        val btnChangelog = Button(this).apply {
            text = "📜 Riwayat Versi & Changelog (${AppChangelog.CURRENT_VERSION})"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.parseColor("#00E5FF"))
            setPadding(28, 10, 28, 10)
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E2230"))
                cornerRadius = 50f
                setStroke(2, Color.parseColor("#3300E5FF"))
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 20 }
            layoutParams = lp
            setOnClickListener {
                AppChangelog.showDialog(this@MainActivity)
            }
        }

        layout.addView(title)
        layout.addView(subtitle)
        layout.addView(btnChangelog)

        // 1. Pengaturan Resolusi & FPS (Adaptif Perangkat)
        val videoCard = createCardContainer()
        videoCard.addView(createCardHeader("1. Resolusi & FPS Video"))

        val rgRes = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        supportedResolutions.forEachIndexed { idx, resOption ->
            rgRes.addView(RadioButton(this).apply {
                text = resOption.label
                setTextColor(Color.WHITE)
                id = 4000 + idx
                isChecked = (idx == selectedResolutionIndex)
                setOnClickListener {
                    selectedResolutionIndex = idx
                    savePreferences()
                    rebuildFpsOptions()
                }
            })
        }
        videoCard.addView(rgRes)

        videoCard.addView(TextView(this).apply {
            text = "Frame Rate (FPS):"
            textSize = 13.5f
            setTextColor(Color.parseColor("#B0BEC5"))
            setPadding(0, 14, 0, 4)
        })

        rgFps = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        videoCard.addView(rgFps)

        tvBitrateHint = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#80CBC4"))
            setPadding(0, 8, 0, 0)
        }
        videoCard.addView(tvBitrateHint)
        rebuildFpsOptions()

        layout.addView(videoCard)

        // 2. Pengaturan Facecam
        val camCard = createCardContainer()
        camCard.addView(createCardHeader("2. Mode Facecam (Ketuk Jendela untuk Ubah Ukuran)"))

        val rgCam = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Pair("❌ Matikan Facecam", FacecamMode.OFF),
            Pair("📹 Kamera Asli Tanpa Bingkai (Frameless)", FacecamMode.FRAMELESS_CAMERA),
            Pair("✨ Kamera Potong Latar (Auto Cutout)", FacecamMode.CUTOUT_CAMERA)
        ).forEachIndexed { idx, (label, mode) ->
            rgCam.addView(RadioButton(this).apply {
                text = label
                setTextColor(Color.WHITE)
                id = 1000 + idx
                isChecked = (mode == selectedFacecamMode)
                setOnClickListener {
                    selectedFacecamMode = mode
                    savePreferences()
                }
            })
        }
        camCard.addView(rgCam)
        layout.addView(camCard)

        // 3. Pengaturan Audio & Efek Suara
        val audioCard = createCardContainer()
        audioCard.addView(createCardHeader("3. Sumber Audio & Efek Suara"))

        val rgAudio = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Pair("🔊 Internal + Mikrofon", AudioMode.INTERNAL_AND_MIC),
            Pair("🎮 Audio Internal Saja", AudioMode.INTERNAL_ONLY),
            Pair("🎙️ Mikrofon Saja", AudioMode.MIC_ONLY),
            Pair("🔇 Tanpa Suara (Mute)", AudioMode.MUTE)
        ).forEachIndexed { idx, (label, mode) ->
            rgAudio.addView(RadioButton(this).apply {
                text = label
                setTextColor(Color.WHITE)
                id = 2000 + idx
                isChecked = (mode == selectedAudioMode)
                setOnClickListener {
                    selectedAudioMode = mode
                    savePreferences()
                }
            })
        }
        audioCard.addView(rgAudio)

        audioCard.addView(TextView(this).apply {
            text = "Efek Suara Mikrofon:"
            textSize = 13.5f
            setTextColor(Color.parseColor("#B0BEC5"))
            setPadding(0, 14, 0, 4)
        })

        val rgFx = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Pair("Normal (Asli)", VoiceEffect.NORMAL),
            Pair("🐱 Imut / Tinggi", VoiceEffect.CAT_HIGH),
            Pair("🦍 Deep / Berat", VoiceEffect.DEEP_BASS),
            Pair("🤖 Robot", VoiceEffect.ROBOT)
        ).forEachIndexed { idx, (label, fx) ->
            rgFx.addView(RadioButton(this).apply {
                text = label
                setTextColor(Color.WHITE)
                id = 3000 + idx
                isChecked = (fx == selectedVoiceEffect)
                setOnClickListener {
                    selectedVoiceEffect = fx
                    savePreferences()
                }
            })
        }
        audioCard.addView(rgFx)
        layout.addView(audioCard)

        // 4. Pengaturan & Panduan Floating Menu
        val menuCard = createCardContainer()
        menuCard.addView(createCardHeader("4. Pengaturan Floating Menu"))

        val cbShowFloating = CheckBox(this).apply {
            text = "Tampilkan Tombol Melayang Saat Rekam"
            setTextColor(Color.WHITE)
            isChecked = floatingEnabled
            setOnCheckedChangeListener { _, checked ->
                floatingEnabled = checked
                savePreferences()
            }
        }
        menuCard.addView(cbShowFloating)

        val cbShowLabels = CheckBox(this).apply {
            text = "Tampilkan Nama Fungsi di Bawah Ikon"
            setTextColor(Color.WHITE)
            isChecked = floatingShowLabels
            setOnCheckedChangeListener { _, checked ->
                floatingShowLabels = checked
                savePreferences()
            }
        }
        menuCard.addView(cbShowLabels)

        menuCard.addView(TextView(this).apply {
            text = "Ukuran Tombol Melayang:"
            textSize = 13f
            setTextColor(Color.parseColor("#B0BEC5"))
            setPadding(0, 10, 0, 2)
        })
        val rgMenuSize = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        listOf(Pair("Kecil", 34), Pair("Sedang", 40), Pair("Besar", 48)).forEachIndexed { idx, (lbl, dp) ->
            rgMenuSize.addView(RadioButton(this).apply {
                text = lbl
                setTextColor(Color.WHITE)
                id = 6000 + idx
                isChecked = (floatingSizeDp == dp)
                setOnClickListener {
                    floatingSizeDp = dp
                    savePreferences()
                }
            })
        }
        menuCard.addView(rgMenuSize)

        menuCard.addView(TextView(this).apply {
            text = "Transparansi Menu:"
            textSize = 13f
            setTextColor(Color.parseColor("#B0BEC5"))
            setPadding(0, 10, 0, 2)
        })
        val rgMenuAlpha = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        listOf(Pair("Solid", 1.0f), Pair("85%", 0.85f), Pair("Samar 45%", 0.45f)).forEachIndexed { idx, (lbl, aVal) ->
            rgMenuAlpha.addView(RadioButton(this).apply {
                text = lbl
                setTextColor(Color.WHITE)
                id = 7000 + idx
                isChecked = (floatingAlpha == aVal)
                setOnClickListener {
                    floatingAlpha = aVal
                    savePreferences()
                }
            })
        }
        menuCard.addView(rgMenuAlpha)

        val tvLegend = TextView(this).apply {
            text = """
                Panduan Fungsi Tombol Melayang:
                • REC : Ketuk buka/tutup menu • Tahan & geser pindah posisi
                • 📷/📹/✨ : Ganti mode Facecam (Mati / Frameless / Potong Latar)
                • 🔄 : Balik kamera depan / belakang
                • 🔲 : Ubah bingkai Facecam (Kotak Membulat / Lingkaran)
                • ✏️ / 🎨 / 🧹 : Aktifkan kuas coretan, ganti warna, & hapus coretan
                • ⏹ : Stop rekam & simpan video (atau lewat panel notifikasi)
            """.trimIndent()
            textSize = 11.5f
            setTextColor(Color.parseColor("#CFD8DC"))
            setPadding(16, 14, 16, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#252530"))
                cornerRadius = 14f
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12 }
            layoutParams = lp
        }
        menuCard.addView(tvLegend)
        layout.addView(menuCard)

        // Tombol Mulai / Stop Rekam
        btnToggleRecord = Button(this).apply {
            text = if (RecordService.isRecording) "⏹ Hentikan Rekaman" else "⏺ Mulai Rekam Layar"
            textSize = 16f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E53935"))
                cornerRadius = 24f
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12; bottomMargin = 24 }
            layoutParams = lp
            setOnClickListener {
                if (RecordService.isRecording) {
                    stopRecordService()
                } else {
                    checkPermissionsAndStart()
                }
            }
        }
        layout.addView(btnToggleRecord)

        // 5. Galeri Hasil Rekaman
        val galleryHeader = TextView(this).apply {
            text = "Hasil Rekaman (Movies/rec0rd!)"
            textSize = 17f
            setTextColor(Color.parseColor("#00E5FF"))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 10 }
            layoutParams = lp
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
        setContentView(scrollView)
        loadRecordingsListAsync()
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
            rgFps.addView(RadioButton(this).apply {
                text = "$fpsVal FPS"
                setTextColor(Color.WHITE)
                id = 8000 + idx
                isChecked = (fpsVal == selectedFps)
                setOnClickListener {
                    selectedFps = fpsVal
                    savePreferences()
                    updateBitrateHint()
                }
            })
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
            "Target Output: %d×%d @ %d FPS • Bitrate Otomatis: %.1f Mbps",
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
                setTextColor(Color.GRAY)
                setPadding(0, 12, 0, 12)
            })
            return
        }

        for (item in items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 20, 24, 18)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E1E26"))
                    cornerRadius = 20f
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 14 }
            }

            val tvName = TextView(this).apply {
                text = "🎬 ${item.name}"
                textSize = 14f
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
                gravity = Gravity.END
            }

            val btnEdit = createSmallActionButton("▶️ Putar / Edit", "#2E7D32") {
                val editIntent = Intent(this, VideoEditorActivity::class.java).apply {
                    putExtra("VIDEO_URI", item.uri.toString())
                }
                startActivity(editIntent)
            }

            val btnShare = createSmallActionButton("📤 Bagikan", "#1565C0") {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, item.uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Bagikan Video"))
            }

            val btnDelete = createSmallActionButton("🗑️ Hapus", "#C62828") {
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

    private fun createSmallActionButton(label: String, hexColor: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11.5f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(20, 8, 20, 8)
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor(hexColor))
                cornerRadius = 14f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 10 }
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
        btnToggleRecord.text = "⏺ Mulai Rekam Layar"
        Toast.makeText(this, "Video disimpan ke Movies/rec0rd!", Toast.LENGTH_LONG).show()
        galleryContainer.postDelayed({ loadRecordingsListAsync() }, 800)
    }

    override fun onResume() {
        super.onResume()
        btnToggleRecord.text = if (RecordService.isRecording) "⏹ Hentikan Rekaman" else "⏺ Mulai Rekam Layar"
        loadRecordingsListAsync()
    }

    override fun onDestroy() {
        bgExecutor.shutdownNow()
        super.onDestroy()
    }
}
