package com.rec0rd.app.util

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.widget.ScrollView
import android.widget.TextView

object AppChangelog {

    const val CURRENT_VERSION = "v2.0.0"

    private val CHANGELOG_TEXT = """
📌 [v2.0.0] - Rilis Awal Live Stream & Screen Record
  ✨ Fitur Baru
   • Tambah mode Live Stream RTMP/RTMPS (YouTube Live & TikTok Live) tanpa simpan ke HP
   • Dukungan Facecam Plug & Play (Frameless & Auto Cutout) saat Live maupun Rekam Layar
  ⚡ Peningkatan & Optimasi
   • Aktifkan R8 Code & Resource Shrinking serta filter ARM64-v8a agar ukuran APK ringan
   • Auto bump version & auto changelog berbasis pesan commit GitHub Actions
    """.trimIndent()

    fun showDialog(context: Context) {
        val scrollView = ScrollView(context).apply {
            setBackgroundColor(Color.parseColor("#181A22"))
            setPadding(42, 32, 42, 32)
        }

        val tv = TextView(context).apply {
            text = CHANGELOG_TEXT
            textSize = 13f
            setLineSpacing(6f, 1f)
            setTextColor(Color.parseColor("#E0E6ED"))
            typeface = Typeface.SANS_SERIF
        }

        scrollView.addView(tv)

        AlertDialog.Builder(context)
            .setTitle("Riwayat Versi rec0rd! ($CURRENT_VERSION)")
            .setView(scrollView)
            .setPositiveButton("Tutup", null)
            .show()
    }
}
