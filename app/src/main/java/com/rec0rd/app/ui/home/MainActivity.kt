package com.rec0rd.app.ui.home

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.rec0rd.app.engine.audio.AudioMode
import com.rec0rd.app.engine.audio.VoiceEffect
import com.rec0rd.app.overlay.FacecamMode
import com.rec0rd.app.service.RecordService

class MainActivity : ComponentActivity() {

    private lateinit var btnToggleRecord: Button
    private var selectedAudioMode: AudioMode = AudioMode.INTERNAL_AND_MIC
    private var selectedVoiceEffect: VoiceEffect = VoiceEffect.NORMAL
    private var selectedFacecamMode: FacecamMode = FacecamMode.CAT_AVATAR

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            checkRuntimePermissions()
        } else {
            Toast.makeText(this, "Izin overlay diperlukan untuk tombol melayang, facecam & kuas", Toast.LENGTH_SHORT).show()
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
            val serviceIntent = Intent(this, RecordService::class.java).apply {
                action = RecordService.ACTION_START
                putExtra(RecordService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(RecordService.EXTRA_DATA, result.data)
                putExtra(RecordService.EXTRA_AUDIO_MODE, selectedAudioMode.name)
                putExtra(RecordService.EXTRA_VOICE_EFFECT, selectedVoiceEffect.name)
                putExtra(RecordService.EXTRA_FACECAM_MODE, selectedFacecamMode.name)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            btnToggleRecord.text = "Hentikan Rekaman"
            moveTaskToBack(true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 56, 48, 56)
        }

        val title = TextView(this).apply {
            text = "rec0rd!"
            textSize = 32f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val subtitle = TextView(this).apply {
            text = "1080p • 60 FPS • Dual Audio • Cat VTuber • Brush"
            textSize = 13f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 28)
        }

        layout.addView(title)
        layout.addView(subtitle)

        layout.addView(createSectionTitle("Mode Facecam:"))
        val rgCam = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val camOptions = listOf(
            Pair("🐱 Avatar Kucing Gamer (Reaktif Suara)", FacecamMode.CAT_AVATAR),
            Pair("📹 Kamera Wajah Asli (Depan/Belakang)", FacecamMode.REAL_CAMERA),
            Pair("❌ Matikan Facecam", FacecamMode.OFF)
        )
        camOptions.forEachIndexed { idx, (label, mode) ->
            rgCam.addView(RadioButton(this).apply {
                text = label
                setTextColor(Color.WHITE)
                id = 1000 + idx
                isChecked = (mode == selectedFacecamMode)
                setOnClickListener { selectedFacecamMode = mode }
            })
        }
        layout.addView(rgCam)

        layout.addView(createSectionTitle("Sumber Audio:"))
        val rgAudio = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val audioOptions = listOf(
            Pair("🔊 Internal + Mikrofon (Noise Suppression)", AudioMode.INTERNAL_AND_MIC),
            Pair("🎮 Audio Internal Saja", AudioMode.INTERNAL_ONLY),
            Pair("🎙️ Mikrofon Saja", AudioMode.MIC_ONLY),
            Pair("🔇 Tanpa Suara", AudioMode.MUTE)
        )
        audioOptions.forEachIndexed { idx, (label, mode) ->
            rgAudio.addView(RadioButton(this).apply {
                text = label
                setTextColor(Color.WHITE)
                id = 2000 + idx
                isChecked = (mode == selectedAudioMode)
                setOnClickListener { selectedAudioMode = mode }
            })
        }
        layout.addView(rgAudio)

        layout.addView(createSectionTitle("Efek Suara (Voice Changer):"))
        val rgFx = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val fxOptions = listOf(
            Pair("Normal (Asli)", VoiceEffect.NORMAL),
            Pair("🐱 Kucing / Imut (Pitch Tinggi)", VoiceEffect.CAT_HIGH),
            Pair("🦍 Deep / Berat (Pitch Rendah)", VoiceEffect.DEEP_BASS),
            Pair("🤖 Robot", VoiceEffect.ROBOT)
        )
        fxOptions.forEachIndexed { idx, (label, fx) ->
            rgFx.addView(RadioButton(this).apply {
                text = label
                setTextColor(Color.WHITE)
                id = 3000 + idx
                isChecked = (fx == selectedVoiceEffect)
                setOnClickListener { selectedVoiceEffect = fx }
            })
        }
        layout.addView(rgFx)

        btnToggleRecord = Button(this).apply {
            text = if (RecordService.isRecording) "Hentikan Rekaman" else "Mulai Rekam Layar"
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 36 }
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
        scrollView.addView(layout)
        setContentView(scrollView)
    }

    private fun createSectionTitle(label: String): TextView {
        return TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.parseColor("#00E5FF"))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 20; bottomMargin = 6 }
            layoutParams = lp
        }
    }

    private fun checkPermissionsAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Aktifkan izin 'Tampilkan di atas aplikasi lain' untuk rec0rd!", Toast.LENGTH_LONG).show()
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
        btnToggleRecord.text = "Mulai Rekam Layar"
        Toast.makeText(this, "Video disimpan ke Movies/rec0rd!", Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        btnToggleRecord.text = if (RecordService.isRecording) "Hentikan Rekaman" else "Mulai Rekam Layar"
    }
}
