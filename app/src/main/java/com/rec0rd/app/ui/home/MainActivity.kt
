package com.rec0rd.app.ui.home

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.rec0rd.app.service.RecordService

class MainActivity : AppCompatActivity() {

    private lateinit var btnToggleRecord: Button

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] ?: false
        if (audioGranted) {
            requestScreenCapture()
        } else {
            Toast.makeText(this, "Izin mikrofon diperlukan untuk merekam", Toast.LENGTH_SHORT).show()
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
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            btnToggleRecord.text = "Hentikan Rekaman"
            Toast.makeText(this, "Perekaman dimulai!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }

        val title = TextView(this).apply {
            text = "rec0rd!"
            textSize = 32f
            gravity = Gravity.CENTER
        }

        val subtitle = TextView(this).apply {
            text = "1080p • 60 FPS • Tanpa Watermark"
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 48)
        }

        btnToggleRecord = Button(this).apply {
            text = if (RecordService.isRecording) "Hentikan Rekaman" else "Mulai Rekam Layar"
            setOnClickListener {
                if (RecordService.isRecording) {
                    stopRecordService()
                } else {
                    checkPermissionsAndStart()
                }
            }
        }

        layout.addView(title)
        layout.addView(subtitle)
        layout.addView(btnToggleRecord)
        setContentView(layout)
    }

    private fun checkPermissionsAndStart() {
        val requiredPermissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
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
