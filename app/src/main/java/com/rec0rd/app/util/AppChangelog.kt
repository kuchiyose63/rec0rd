package com.rec0rd.app.util

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

data class VersionEntry(
    val version: String,
    val date: String,
    val title: String,
    val changes: List<String>
)

object AppChangelog {

    const val CURRENT_VERSION = "v1.4"

    val history = listOf(
        VersionEntry(
            version = "v1.4",
            date = "06 Des 2026",
            title = "Studio Vocal Mic, Smooth Pitch Shifter & Cutout Halus",
            changes = listOf(
                "Studio Vocal DSP Chain pada mikrofon (High-Pass 85Hz, Noise Gate, 3-Band EQ, Compressor & Limiter) agar suara terdengar jernih seperti sudah diedit.",
                "Auto-Balance volume audio game saat komentar mikrofon aktif agar suara vokal tetap jelas di depan.",
                "Perbaikan efek suara (Imut, Deep Bass, Robot) dengan Phase-Locked Dual-Tap Pitch Shifter dan timestamp sampel PCM agar tidak putus-putus.",
                "Pengembalian opsi 1080p FHD (Upscale Tajam) pada layar 720p dengan encoder 1080p.",
                "Penyempurnaan Auto Cutout Facecam dengan blur tepi 2-arah serta pudaran halus di sisi bawah, kiri, dan kanan."
            )
        ),
        VersionEntry(
            version = "v1.3",
            date = "06 Des 2026",
            title = "Standar Resolusi Adaptif & Changelog In-App",
            changes = listOf(
                "Format resolusi standar (4K, 2K, 1.5K, 1080p FHD, 720p HD, 480p SD) otomatis menyesuaikan perangkat.",
                "Penambahan menu Riwayat Versi & Changelog langsung di dalam aplikasi."
            )
        ),
        VersionEntry(
            version = "v1.2",
            date = "06 Des 2026",
            title = "Facecam Menyatu Latar, Perbaikan Durasi & Anti-Lag",
            changes = listOf(
                "Facecam kamera asli mode Frameless (kotak tumpul/lingkaran) dan Auto Cutout (tanpa background).",
                "Perbaikan bug durasi video 151 jam dengan normalisasi timestamp PTS mulai dari 0 detik.",
                "Pengaturan lengkap Floating Menu (ukuran, transparansi, label fungsi) & tombol hapus langsung di galeri."
            )
        ),
        VersionEntry(
            version = "v1.1",
            date = "06 Des 2026",
            title = "Galeri Rekaman & Built-in Video Editor",
            changes = listOf(
                "Penambahan editor video bawaan berbasis Media3 Transformer (potong durasi/trim, kompres 720p/480p, dan mute audio).",
                "Daftar riwayat rekaman dari folder Movies/rec0rd! di layar utama."
            )
        ),
        VersionEntry(
            version = "v1.0",
            date = "05 Des 2026",
            title = "Rilis Awal Mesin Rekam Layar",
            changes = listOf(
                "Perekam layar H.264 menggunakan MediaProjection & Hardware MediaCodec.",
                "Perekaman suara internal + mikrofon dengan Voice Changer (Normal, Imut, Deep Bass, Robot).",
                "Tombol kontrol melayang (Floating Menu) dan kuas coretan layar (Screen Brush)."
            )
        )
    )

    fun showDialog(context: Context) {
        val scrollView = ScrollView(context).apply {
            setBackgroundColor(Color.parseColor("#16161D"))
            setPadding(32, 24, 32, 24)
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        history.forEachIndexed { index, entry ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 20, 24, 20)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (index == 0) "#222536" else "#1E1E26"))
                    cornerRadius = 18f
                    if (index == 0) {
                        setStroke(2, Color.parseColor("#00E5FF"))
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 16 }
            }

            val badgeText = if (index == 0) {
                "${entry.version} (Terbaru) • ${entry.date}"
            } else {
                "${entry.version} • ${entry.date}"
            }
            val tvVersion = TextView(context).apply {
                text = badgeText
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(if (index == 0) "#00E5FF" else "#80CBC4"))
            }

            val tvTitle = TextView(context).apply {
                text = entry.title
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(0, 4, 0, 10)
            }

            card.addView(tvVersion)
            card.addView(tvTitle)

            for (item in entry.changes) {
                val tvItem = TextView(context).apply {
                    text = "• $item"
                    textSize = 12.5f
                    setTextColor(Color.parseColor("#CFD8DC"))
                    setPadding(0, 3, 0, 3)
                }
                card.addView(tvItem)
            }

            container.addView(card)
        }

        scrollView.addView(container)

        AlertDialog.Builder(context)
            .setTitle("Riwayat Versi & Changelog")
            .setView(scrollView)
            .setPositiveButton("Tutup", null)
            .show()
    }
}
