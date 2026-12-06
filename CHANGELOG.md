# Changelog — rec0rd!

Semua catatan perubahan penting pada proyek **rec0rd!** didokumentasikan di file ini.

## [v1.3] - 2026-12-06
### Ditambahkan
- **Standar Resolusi Adaptif:** Label resolusi standar (`2160p 4K`, `1440p 2K`, `1080p FHD`, `720p HD`, `480p SD`) yang otomatis menyesuaikan batas maksimal layar dan hardware encoder masing-masing HP.
- **Riwayat Versi & Changelog In-App:** Halaman dialog riwayat pembaruan langsung dari menu utama aplikasi.

### Diperbaiki
- **Smooth Auto Cutout Facecam:** Penambahan *feathering* (penghalusan tepi rambut/bahu), *temporal anti-flicker*, peredam halo latar belakang, gradasi pudar di bagian bawah, serta daur ulang buffer piksel agar tetap ringan tanpa lag.

---

## [v1.2] - 2026-12-06
### Ditambahkan
- **Facecam Kamera Asli Menyatu Latar:** Mendukung mode *Frameless* (kotak sudut membulat / lingkaran) dan *Auto Cutout* (potong latar belakang real-time via ML Kit Selfie Segmentation) dengan ukuran ringkas proporsional.
- **Pengaturan & Panduan Floating Menu:** Opsi sembunyikan tombol melayang, pengaturan ukuran tombol (`Kecil / Sedang / Besar`), transparansi (`Solid / 85% / 45%`), label teks di bawah ikon, dan kartu legenda fungsi.
- **Galeri Anti-Lag & Aksi Langsung:** Pemuatan daftar video di *background thread*, tampilan detail resolusi (`Lebar×Tinggi`), serta tombol langsung **Putar/Edit**, **Bagikan**, dan **Hapus** (`MediaStore` Android 11+).

### Diperbaiki
- **Bug Durasi Video (`151:28:06`):** Normalisasi *Presentation Time Stamp (PTS)* jalur video dan audio agar selalu dimulai dari `0` detik.
- **Audio Internal & Mix:** Penggunaan sumber `AudioSource.MIC` agar peredam gema sistem tidak membisukan audio internal, serta penghalusan efek *pitch shifter*.
- **Optimasi Performa UI:** Menghapus rendering vektor avatar berat dan menurunkan prioritas *thread* audio ke level normal.

---

## [v1.1] - 2026-12-06
### Ditambahkan
- **Built-in Video Editor (`Media3 Transformer`):** Fitur pratinjau video, potong durasi (*Trim* awal/akhir), kompres resolusi (`720p / 480p`), dan bisukan audio (*Mute*).
- Daftar hasil rekaman dari folder `Movies/rec0rd!` di layar utama.

---

## [v1.0] - 2026-12-05
### Ditambahkan
- Mesin perekam layar H.264 (`MediaProjection` + `MediaCodec` + `MediaMuxer`).
- Perekam audio ganda (`AudioPlaybackCapture` internal + mikrofon) beserta *Voice Changer* (Normal, Imut, Deep Bass, Robot).
- Tombol kontrol melayang (*Floating Menu*) dan fitur coretan kuas layar (*Screen Brush*).
