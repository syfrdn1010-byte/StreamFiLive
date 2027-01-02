# StreamFi Live — Aplikasi Android Video Switcher Multi-UVC ala YoloBox Ultra + Multistream Pro

Aplikasi Android (Kotlin + Material 3 Dark Broadcast Switcher) bergaya **YoloBox Ultra** untuk live streaming simultan ke **YouTube, Facebook, TikTok, Custom RTMP/RTMPS, & SRT** dengan **Video Switcher Multi-Input** (**Beberapa USB Webcam / HDMI Capture Card UVC**, **Video Lokal MP4/MOV/MKV**, **Foto/Gambar JPG/PNG**, **Kamera Belakang/Depan HP**, & **Screen Capture Live Game**), transisi **Seamless (Cut / Fade / Dip-to-Black)**, dan **Audio Mixer 5-Tab**.

## Fitur Lengkap

### 1. Video Switcher Multi-Input ala YoloBox Ultra & Transisi Seamless
- **Tampilan Split-Screen Studio**:
  - **Kiri Atas**: Program Monitor 16:9 lengkap dengan Stereo Audio VU Bar, pemilih resolusi cepat, tombol **Transition (`FADE`/`CUT`/`DIP`)**, **`● REC`**, tombol melingkar **`GO LIVE`**, snapshot, & toggle **Fullscreen Program**.
  - **Kiri Bawah**: Grid Switcher **3 Kolom** dengan border tally merah-pink (`PGM`) untuk input aktif, tombol pengaturan `⚙` di tiap tile, dan tile `+ Tambah Input` untuk menambah sumber baru kapan saja.
  - **Kanan**: Panel kontrol permanen 5-tab ala YoloBox Ultra (**Transition & Media**, **Overlay & Filter**, **Multi-Stream & Akun**, **Kamera UVC & Encoder**, & **Audio Mixer**).
- **Input Multi-Sumber Lengkap**:
  - **Beberapa Kamera USB / HDMI Capture Card (UVC)** sekaligus via OTG (`UVCAndroid 1.0.13` + Pure-Kotlin Bulk MJPEG engine untuk DJI Osmo / Sony).
  - **Input Video Lokal (MP4 / MOV / MKV / WebM)** dengan kontrol Play/Pause, Restart, Seek bar, Loop otomatis, & thumbnail frame otomatis.
  - **Input Foto / Gambar (JPG / PNG / WebP)** dengan koreksi rotasi EXIF otomatis dan mode skala **Fit (Utuh)** / **Fill (Penuh)**.
  - **Kamera Belakang HP (+ Flash)**, **Kamera Depan HP**, & **Screen Capture (Live Game)**.
- **Seamless Video Switching**: transisi **Fade / Dissolve** (150ms–1000ms), **Dip-to-Black**, & **Cut Instan** berbasis OpenGL tanpa memutus koneksi RTMP/SRT maupun rekaman MP4, dan tanpa kedipan layar hitam.

### 2. Audio Mixer ala YoloBox Ultra & DSP Delay 0–420ms
- Fader dB real-time (`-inf` s.d. `+10 dB`) untuk **Program (Master + AFV / Audio Follow Video)**, **Monitor**, **MIC**, **VIDEO (Media)**, serta channel **USB-UVC**.
- **Audio Sync Delay (0–420ms)** berbasis PCM ring-buffer real-time untuk menyinkronkan lip-sync mikrofon dengan kamera HDMI/UVC.
- **Indikator Audio Stereo `L` / `R` Segmented LED + Peak-Hold** (`-54..0 dB`) + pilihan input Mic (USB Mic, Internal HP, Headset, Bluetooth, Mix Mic + Game) + Noise Suppressor & Echo Canceler.

### 3. Dual Camera PiP, Kontrol Hardware UVC & Telemetry
- Membaca seluruh **Resolusi Input, FPS, & Format Pixel (`MJPEG` / `YUYV`)** dari sensor webcam UVC + kontrol Brightness, Contrast, Saturation, Sharpness, Zoom, Auto Focus, & White Balance.
- **Dual Camera Picture-in-Picture (PiP)**: tampilkan Facecam HP di atas USB Webcam, Video Lokal, Foto, maupun Screen Capture.
- **Top Status Bar Telemetry**: LIVE timer, badge platform, Upload Bitrate, FPS, Suhu perangkat (°C), jumlah USB, Jam sistem, & Baterai (%).

### 4. Multi-Platform Live Streaming & Login OAuth YouTube / Facebook
- **Multistream Simultan** ke **YouTube Live**, **Facebook Live (RTMPS)**, **TikTok Live (RTMP)**, **Custom RTMP/RTMPS**, & **SRT** lengkap dengan status koneksi individual dan **Auto-Reconnect**.
- **Login OAuth 2.0 YouTube** & **Facebook**: buat judul siaran & ambil Stream Key/RTMPS otomatis tanpa salin manual.

### 5. Overlay, Scoreboard, Filter OpenGL, Rekam MP4 & Snapshot
- **Lower-Third Banner Teks**, **Live Scoreboard Olahraga** (dengan bar kontrol cepat `+1/-1` & match timer), **Watermark Logo PNG/JPG dari Galeri**, **Jam Digital Live**.
- **12 Filter OpenGL Real-Time**: Normal, Beauty, Warm, Cool, Vintage/Sepia, B&W, Contrast, Vivid, Tajam, Blur, Cartoon, Glitch.
- **Ubah Video Bitrate saat LIVE** (500 kbps – 12 Mbps), output 480p–1440p, 24/30/60 FPS, H.264/H.265.
- **Rekam Lokal MP4** (`Movies/StreamFiLive/`) & **Snapshot** (`Pictures/StreamFiLive/`).

## Unduh APK Otomatis (GitHub Actions)
Setiap commit ke branch `main` otomatis membangun APK melalui workflow `.github/workflows/build-apk.yml`. Anda dapat langsung mengunduh **`StreamFiLive-debug.apk`** dari tab **Releases** (tag `latest-apk`) atau tab **Actions** langsung ke HP Android Anda.

## Build Lokal
```bash
./gradlew testDebugUnitTest assembleDebug
```
APK hasil build: `app/build/outputs/apk/debug/app-debug.apk`
