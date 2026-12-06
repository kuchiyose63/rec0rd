package com.rec0rd.app.ui.editor

import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@UnstableApi
class VideoEditorActivity : ComponentActivity() {

    private lateinit var videoUri: Uri
    private lateinit var videoView: VideoView
    private lateinit var tvTrimInfo: TextView
    private lateinit var btnExport: Button

    private var totalDurationMs = 1000L
    private var startMs = 0L
    private var endMs = 1000L
    private var targetHeight = 0 // 0 = Original, 720, 480
    private var removeAudio = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uriString = intent.getStringExtra("VIDEO_URI")
        if (uriString.isNullOrEmpty()) {
            finish()
            return
        }
        videoUri = Uri.parse(uriString)

        try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(this, videoUri)
            totalDurationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1000L
            retriever.release()
        } catch (_: Exception) {}

        endMs = totalDurationMs

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 40, 36, 48)
        }

        val header = TextView(this).apply {
            text = "Editor & Preview Video"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 20)
        }
        root.addView(header)

        videoView = VideoView(this).apply {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                620
            ).apply { bottomMargin = 16 }
            layoutParams = lp
            setVideoURI(videoUri)
            setOnPreparedListener { mp ->
                mp.isLooping = true
                start()
            }
        }
        root.addView(videoView)

        // Tombol Play/Pause & Share & Hapus
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val btnPlayPause = Button(this).apply {
            text = "⏯ Play/Pause"
            setOnClickListener {
                if (videoView.isPlaying) videoView.pause() else videoView.start()
            }
        }

        val btnShare = Button(this).apply {
            text = "📤 Bagikan"
            setOnClickListener {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, videoUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Bagikan Video"))
            }
        }

        val btnDelete = Button(this).apply {
            text = "🗑️ Hapus"
            setOnClickListener {
                try {
                    contentResolver.delete(videoUri, null, null)
                    Toast.makeText(this@VideoEditorActivity, "Video dihapus", Toast.LENGTH_SHORT).show()
                    finish()
                } catch (e: Exception) {
                    Toast.makeText(this@VideoEditorActivity, "Gagal menghapus: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        actionRow.addView(btnPlayPause)
        actionRow.addView(btnShare)
        actionRow.addView(btnDelete)
        root.addView(actionRow)

        // Kontrol Trim
        tvTrimInfo = TextView(this).apply {
            text = "Potong Durasi: ${formatMs(startMs)} - ${formatMs(endMs)}"
            textSize = 15f
            setTextColor(Color.parseColor("#00E5FF"))
            setPadding(0, 28, 0, 8)
        }
        root.addView(tvTrimInfo)

        val seekStart = SeekBar(this).apply {
            max = 100
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val newStart = (totalDurationMs * p) / 100L
                    startMs = minOf(newStart, maxOf(0L, endMs - 500L))
                    tvTrimInfo.text = "Potong Durasi: ${formatMs(startMs)} - ${formatMs(endMs)}"
                    videoView.seekTo(startMs.toInt())
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(TextView(this).apply { text = "Titik Mulai:"; setTextColor(Color.LTGRAY) })
        root.addView(seekStart)

        val seekEnd = SeekBar(this).apply {
            max = 100
            progress = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val newEnd = (totalDurationMs * p) / 100L
                    endMs = maxOf(newEnd, minOf(totalDurationMs, startMs + 500L))
                    tvTrimInfo.text = "Potong Durasi: ${formatMs(startMs)} - ${formatMs(endMs)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(TextView(this).apply { text = "Titik Akhir:"; setTextColor(Color.LTGRAY) })
        root.addView(seekEnd)

        // Resolusi Kompresi
        root.addView(TextView(this).apply {
            text = "Resolusi Ekspor:"
            textSize = 15f
            setTextColor(Color.parseColor("#00E5FF"))
            setPadding(0, 24, 0, 8)
        })

        val rgRes = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Pair("Asli (Tanpa Ubah Ukuran)", 0),
            Pair("HD 720p (Kompres Ringan)", 720),
            Pair("SD 480p (Hemat Kuota WhatsApp)", 480)
        ).forEachIndexed { idx, (label, hVal) ->
            rgRes.addView(RadioButton(this).apply {
                text = label
                setTextColor(Color.WHITE)
                id = 5000 + idx
                isChecked = (hVal == targetHeight)
                setOnClickListener { targetHeight = hVal }
            })
        }
        root.addView(rgRes)

        val cbMute = CheckBox(this).apply {
            text = "Bisukan Audio (Mute Video)"
            setTextColor(Color.WHITE)
            setPadding(0, 12, 0, 24)
            setOnCheckedChangeListener { _, checked -> removeAudio = checked }
        }
        root.addView(cbMute)

        btnExport = Button(this).apply {
            text = "Simpan Hasil Edit ke Galeri"
            setOnClickListener { startExport() }
        }
        root.addView(btnExport)

        scrollView.addView(root)
        setContentView(scrollView)
    }

    private fun startExport() {
        btnExport.isEnabled = false
        btnExport.text = "Memproses Video..."

        val tempOutFile = File(cacheDir, "edit_${System.currentTimeMillis()}.mp4")
        if (tempOutFile.exists()) tempOutFile.delete()

        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
            .setEndPositionMs(endMs)
            .build()

        val mediaItem = MediaItem.Builder()
            .setUri(videoUri)
            .setClippingConfiguration(clipping)
            .build()

        val videoEffects = if (targetHeight > 0) {
            listOf(Presentation.createForHeight(targetHeight))
        } else {
            emptyList()
        }

        val editedItem = EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(removeAudio)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        val transformer = Transformer.Builder(this)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    saveTempFileToGallery(tempOutFile)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    btnExport.isEnabled = true
                    btnExport.text = "Simpan Hasil Edit ke Galeri"
                    Toast.makeText(this@VideoEditorActivity, "Gagal ekspor: ${exportException.message}", Toast.LENGTH_LONG).show()
                }
            })
            .build()

        transformer.start(editedItem, tempOutFile.absolutePath)
    }

    private fun saveTempFileToGallery(tempFile: File) {
        try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val fileName = "rec0rd_edit_$timestamp.mp4"

            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/rec0rd!")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }

            val outUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            if (outUri != null) {
                contentResolver.openOutputStream(outUri)?.use { outStream ->
                    tempFile.inputStream().use { inStream ->
                        inStream.copyTo(outStream)
                    }
                }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                contentResolver.update(outUri, values, null, null)
            }
            tempFile.delete()
            Toast.makeText(this, "Video hasil edit disimpan!", Toast.LENGTH_LONG).show()
            finish()
        } catch (e: Exception) {
            btnExport.isEnabled = true
            btnExport.text = "Simpan Hasil Edit ke Galeri"
            Toast.makeText(this, "Error simpan: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun formatMs(ms: Long): String {
        val totalSec = ms / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        return String.format(Locale.getDefault(), "%02d:%02d", min, sec)
    }
}
