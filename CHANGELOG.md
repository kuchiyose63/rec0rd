# Changelog rec0rd!

Daftar perubahan otomatis berdasarkan riwayat commit.

## [v2.1.1] - 2026-12-13 19:54 WIB

### ⚡ Peningkatan & Optimasi
- Build.yml (`28b1d6f`)
- Build.yml (`fd5c807`)

## [v2.1.0] - 2026-12-13 19:11 WIB

### ✨ Fitur Baru
- Create .github/workflows/build.yml (`8d12ab0`)
- Create .github/scripts/bump_and_changelog.py (`e93b373`)
- Create .github/workflows/build-apk.yml (`9f65a83`)
- Create app/proguard-rules.pro (`289b657`)
- Create .github/workflows/scripts/bump_and_changelog.py (`f76101e`)
- Create app/src/main/java/com/rec0rd/app/service/LiveStreamService.kt (`3e161f6`)
- Create app/src/main/java/com/rec0rd/app/engine/stream/ScreenRtmpStreamer.kt (`9ca5f36`)
- Create app/src/main/java/com/rec0rd/app/engine/stream/RtmpPublisher.kt (`8824670`)

### ⚡ Peningkatan & Optimasi
- Build.gradle.kts (`9fd7dc6`)
- Build-apk.yml (`e7906e7`)
- Build-apk.yml (`fbe83cc`)
- Build-apk.yml (`067c32a`)
- Build.gradle.kts (`13229de`)
- AppChangelog.kt (`390924b`)
- Build-apk.yml (`fd71b5a`)
- MainActivity.kt (`da785c7`)
- AndroidManifest.xml (`a332fca`)
- Build.gradle.kts (`2ff7648`)

### 🔧 Pemeliharaan & Lainnya
- Delete .github/workflows/build-apk.yml (`7aaa78d`)
- Delete .github/scripts/bump_and_changelog.py (`f45c844`)
- Delete .github/workflows/scripts/bump_and_changelog.py (`a092161`)
- Delete .github/workflows/build-apk.yml (`5127743`)
- Delete app/src/main/java/com/rec0rd/app/ui/camera/CameraCaptureScreen.kt (`4264cd5`)
- Delete app/src/main/java/com/rec0rd/app/ui/camera/PixelImageProcessor.kt (`d6489cd`)

## [v1.4] - 2026-12-06
### Ditambahkan
- **Studio Vocal DSP Chain (Mikrofon):** Pemrosesan vokal *real-time* yang mencakup *High-Pass Filter* 85 Hz (buang dengung/napas), *Smooth Noise Gate* (peredam desis ruangan), *3-Band Vocal EQ* (kehangatan, anti-mendem, dan kejelasan suara), *Vocal Compressor* 3.2:1, serta *Soft-Knee Limiter* agar hasil rekaman terdengar jernih seperti sudah diedit.
- **Auto-Balance Commentary:** Penyesuaian otomatis volume audio internal (~82%) saat mode *Internal + Mikrofon* aktif agar suara vokal tetap dominan di depan.

### Diperbaiki
- **Efek Suara Tanpa Putus-Putus:** Pembaruan algoritma *Phase-Locked Dual-Tap Pitch Shifter* dan pemisahan *ring buffer* audio serta *timestamp* berbasis jumlah sampel PCM agar efek suara (*Imut*, *Deep Bass*, *Robot*) berjalan mulus tanpa jeda hening.
- **Opsi Resolusi 1080p Upscale:** Mengembalikan opsi **1080p FHD (Upscale Tajam)** pada perangkat berlayar 720p yang memiliki *hardware encoder* 1080p, sekaligus tetap mendukung resolusi native layar tinggi.
- **Cutout Facecam Lebih Menyatu:** Pemangkasan *halo* latar belakang, penghalusan tepi *2-pass sliding-window blur*, dan pudaran lembut di sisi bawah, kiri, serta kanan jendela kamera.

---

## [v1.3] - 2026-12-06
### Ditambahkan
- **Standar Resolusi Adaptif:** Label resolusi standar (`2160p 4K`, `1440p 2K`, `1080p FHD`, `720p HD`, `480p SD`) yang menyesuaikan kemampuan perangkat.
- **Riwayat Versi & Changelog In-App:** Halaman dialog riwayat pembaruan langsung dari menu utama aplikasi.

---

## [v1.2] - 2026-12-06
### Ditambahkan
- **Facecam Kamera Asli Menyatu Latar:** Mode *Frameless* (kotak sudut membulat / lingkaran) dan *Auto Cutout* (potong latar belakang *real-time* via ML Kit Selfie Segmentation).
- **Pengaturan & Panduan Floating Menu:** Opsi sembunyikan tombol melayang, pengaturan ukuran tombol (`Kecil / Sedang / Besar`), transparansi (`Solid / 85% / 45%`), label teks di bawah ikon, dan kartu legenda fungsi.
- **Galeri Anti-Lag & Aksi Langsung:** Pemuatan daftar video di *background thread*, detail resolusi (`Lebar×Tinggi`), serta tombol **Putar/Edit**, **Bagikan**, dan **Hapus**.

### Diperbaiki
- **Bug Durasi Video (`151:28:06`):** Normalisasi *Presentation Time Stamp (PTS)* jalur video dan audio agar selalu dimulai dari `0` detik.

---

## [v1.1] - 2026-12-06
### Ditambahkan
- **Built-in Video Editor (`Media3 Transformer`):** Fitur pratinjau video, potong durasi (*Trim* awal/akhir), kompres resolusi (`720p / 480p`), dan bisukan audio (*Mute*).
- Daftar hasil rekaman dari folder `Movies/rec0rd!` di layar utama.

---

## [v1.0] - 2026-12-05
### Ditambahkan
- Mesin perekam layar H.264 (`MediaProjection` + `MediaCodec` + `MediaMuxer`).
- Perekam audio ganda (`AudioPlaybackCapture` internal + mikrofon) beserta *Voice Changer*.
- Tombol kontrol melayang (*Floating Menu*) dan fitur coretan kuas layar (*Screen Brush*).
