# StreamFi Live — Aplikasi Android Live Streaming USB Webcam (UVC) + Multistream Pro

Aplikasi Android (Kotlin + Material 3 Dark Broadcast Studio) lengkap mirip **CameraFi Live** untuk live streaming simultan ke **YouTube, Facebook, TikTok, Custom RTMP/RTMPS, & SRT** dengan input **USB Webcam / HDMI Capture Card (UVC)**, **Screen Capture (Live Game)**, **Dual Camera Picture-in-Picture (PiP)**, dan **Login OAuth YouTube & Facebook**.

## Fitur Lengkap

### 1. USB Webcam (UVC) & Pemilihan Resolusi Input Hardware
- Auto-detect USB Webcam & HDMI Capture Card via OTG (`UVCAndroid 1.0.13`).
- Membaca seluruh **Resolusi Input, FPS, & Format Pixel (`MJPEG` / `YUYV`)** langsung dari hardware sensor webcam (4K / 1080p FHD / 720p HD / 480p SD) dan menggantinya secara langsung.
- **Kontrol Hardware Sensor UVC**: Brightness, Contrast, Saturation, Sharpness, Optical/Digital Zoom, Auto/Manual Focus, Auto/Manual White Balance, & Reset Default.
- Hot-switch kamera saat live: **USB Webcam ↔ Kamera Belakang HP (+ Flash) ↔ Kamera Depan HP ↔ Screen Capture (Live Game)**.
- Orientasi **Landscape 16:9** (YouTube/FB) & **Portrait 9:16** (TikTok/Reels), plus Flip Horizontal/Vertikal.

### 2. Screen Capture (Live Game) & Dual Camera Picture-in-Picture (PiP)
- **Screen Capture (`MediaProjection`)** dengan Foreground Service penuh (kompatibel Android 14/15) + dukungan **Mix Mic + Audio Game** & **Audio Internal Game** (Android 10+).
- **Dual Camera Picture-in-Picture (PiP)**: tampilkan **Kamera Depan / Belakang HP (Facecam)** di pojok layar secara real-time di atas **USB Webcam** maupun **Screen Capture Live Game**, lengkap dengan pengaturan posisi (4 sudut) dan ukuran kotak PiP (18%–44%).

### 3. Hardware Monitor HUD & Indikator Audio Stereo L/R ala Kamera Pro
- **HUD Telemetry Perangkat Real-Time**: menampilkan persentase **CPU (%)**, **RAM (%)**, **GPU (%)**, **Suhu HP (°C)** dengan indikator warna panas (hijau/kuning/merah), **Baterai (%)**, **FPS**, dan **Upload Bitrate**.
- **Indikator Audio Stereo `L` / `R` Segmented LED + Peak-Hold**: persis seperti kamera broadcast/DSLR (zona hijau `-54..-12 dB`, kuning `-12..-3 dB`, merah `-3..0 dB` + skala dB).
- **Pilihan Input Mikrofon Lengkap**: USB Webcam Mic / USB Audio, Mic Internal HP, Headset Kabel, Bluetooth, Mix Mic + Game, & Audio Game, dilengkapi **Mic Gain Boost (0%–200%)**, Noise Suppressor, & Echo Canceler.

### 4. Multi-Platform Live Streaming & Login OAuth YouTube / Facebook
- **Multistream Simultan** ke **YouTube Live**, **Facebook Live (RTMPS)**, **TikTok Live (RTMP)**, **Custom RTMP/RTMPS**, & **SRT** lengkap dengan status koneksi individual dan **Auto-Reconnect**.
- **Login OAuth 2.0 YouTube (Google PKCE + YouTube Data API v3)** & **Facebook (Meta Graph API v21.0)**: buat judul siaran & ambil Stream Key/RTMPS otomatis tanpa salin manual.
  - Redirect URI YouTube: `streamfilive://oauth/youtube`
  - Redirect URI Facebook: `streamfilive://oauth/facebook`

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
