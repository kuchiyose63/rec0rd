package com.rec0rd.app.util

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.widget.ScrollView
import android.widget.TextView

object AppChangelog {

    const val CURRENT_VERSION = "v2.1.1"

    private val CHANGELOG_TEXT = """
📌 [v2.1.1] - 2026-12-13 19:54 WIB
  ⚡ Peningkatan & Optimasi
   • Build.yml
   • Build.yml

────────────────────────

📌 [v2.1.0] - 2026-12-13 19:11 WIB
  ✨ Fitur Baru
   • Create .github/workflows/build.yml
   • Create .github/scripts/bump_and_changelog.py
   • Create .github/workflows/build-apk.yml
   • Create app/proguard-rules.pro
   • Create .github/workflows/scripts/bump_and_changelog.py
   • Create app/src/main/java/com/rec0rd/app/service/LiveStreamService.kt
   • Create app/src/main/java/com/rec0rd/app/engine/stream/ScreenRtmpStreamer.kt
   • Create app/src/main/java/com/rec0rd/app/engine/stream/RtmpPublisher.kt
  ⚡ Peningkatan & Optimasi
   • Build.gradle.kts
   • Build-apk.yml
   • Build-apk.yml
   • Build-apk.yml
   • Build.gradle.kts
   • AppChangelog.kt
   • Build-apk.yml
   • MainActivity.kt
   • AndroidManifest.xml
   • Build.gradle.kts
  🔧 Pemeliharaan & Lainnya
   • Delete .github/workflows/build-apk.yml
   • Delete .github/scripts/bump_and_changelog.py
   • Delete .github/workflows/scripts/bump_and_changelog.py
   • Delete .github/workflows/build-apk.yml
   • Delete app/src/main/java/com/rec0rd/app/ui/camera/CameraCaptureScreen.kt
   • Delete app/src/main/java/com/rec0rd/app/ui/camera/PixelImageProcessor.kt

────────────────────────

📌 [v1.4] - 2026-12-06
  Ditambahkan
   • **Studio Vocal DSP Chain (Mikrofon):** Pemrosesan vokal *real-time* yang mencakup *High-Pass Filter* 85 Hz (buang dengung/napas), *Smooth Noise Gate* (peredam desis ruangan), *3-Band Vocal EQ* (kehangatan, anti-mendem, dan kejelasan suara), *Vocal Compressor* 3.2:1, serta *Soft-Knee Limiter* agar hasil rekaman terdengar jernih seperti sudah diedit.
   • **Auto-Balance Commentary:** Penyesuaian otomatis volume audio internal (~82%) saat mode *Internal + Mikrofon* aktif agar suara vokal tetap dominan di depan.
  Diperbaiki
   • **Efek Suara Tanpa Putus-Putus:** Pembaruan algoritma *Phase-Locked Dual-Tap Pitch Shifter* dan pemisahan *ring buffer* audio serta *timestamp* berbasis jumlah sampel PCM agar efek suara (*Imut*, *Deep Bass*, *Robot*) berjalan mulus tanpa jeda hening.
   • **Opsi Resolusi 1080p Upscale:** Mengembalikan opsi **1080p FHD (Upscale Tajam)** pada perangkat berlayar 720p yang memiliki *hardware encoder* 1080p, sekaligus tetap mendukung resolusi native layar tinggi.
   • **Cutout Facecam Lebih Menyatu:** Pemangkasan *halo* latar belakang, penghalusan tepi *2-pass sliding-window blur*, dan pudaran lembut di sisi bawah, kiri, serta kanan jendela kamera.

────────────────────────

📌 [v1.3] - 2026-12-06
  Ditambahkan
   • **Standar Resolusi Adaptif:** Label resolusi standar (`2160p 4K`, `1440p 2K`, `1080p FHD`, `720p HD`, `480p SD`) yang menyesuaikan kemampuan perangkat.
   • **Riwayat Versi & Changelog In-App:** Halaman dialog riwayat pembaruan langsung dari menu utama aplikasi.

────────────────────────

📌 [v1.2] - 2026-12-06
  Ditambahkan
   • **Facecam Kamera Asli Menyatu Latar:** Mode *Frameless* (kotak sudut membulat / lingkaran) dan *Auto Cutout* (potong latar belakang *real-time* via ML Kit Selfie Segmentation).
   • **Pengaturan & Panduan Floating Menu:** Opsi sembunyikan tombol melayang, pengaturan ukuran tombol (`Kecil / Sedang / Besar`), transparansi (`Solid / 85% / 45%`), label teks di bawah ikon, dan kartu legenda fungsi.
   • **Galeri Anti-Lag & Aksi Langsung:** Pemuatan daftar video di *background thread*, detail resolusi (`Lebar×Tinggi`), serta tombol **Putar/Edit**, **Bagikan**, dan **Hapus**.
  Diperbaiki
   • **Bug Durasi Video (`151:28:06`):** Normalisasi *Presentation Time Stamp (PTS)* jalur video dan audio agar selalu dimulai dari `0` detik.

────────────────────────

📌 [v1.1] - 2026-12-06
  Ditambahkan
   • **Built-in Video Editor (`Media3 Transformer`):** Fitur pratinjau video, potong durasi (*Trim* awal/akhir), kompres resolusi (`720p / 480p`), dan bisukan audio (*Mute*).
   • Daftar hasil rekaman dari folder `Movies/rec0rd!` di layar utama.

────────────────────────

📌 [v1.0] - 2026-12-05
  Ditambahkan
   • Mesin perekam layar H.264 (`MediaProjection` + `MediaCodec` + `MediaMuxer`).
   • Perekam audio ganda (`AudioPlaybackCapture` internal + mikrofon) beserta *Voice Changer*.
   • Tombol kontrol melayang (*Floating Menu*) dan fitur coretan kuas layar (*Screen Brush*).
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
