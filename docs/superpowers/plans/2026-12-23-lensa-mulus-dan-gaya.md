# Kamera V60 Pro 4.4 Implementation Plan

**Goal:** 1080p/horizon/Sinematik memakai aliran video, zoom dan pergantian lensa seperti iPhone, Photographic Styles untuk foto dan video.
**Architecture:** Gaya dihitung menjadi `Filter` biasa sehingga semua jalur gambar (foto, video, Sinematik, penstabil) memakainya tanpa cabang baru.
Zoom dihitung sebagai fungsi waktu bingkai (jerk minimum), bukan langkah per gambar. `Kamera` boleh memegang dua kamera sebentar; mesin gambar
menentukan kapan yang lama tidak dibutuhkan.
**Tech Stack:** Kotlin, Camera2, OpenGL ES 3, C++ (tanpa pustaka baru). **Spec:** docs/superpowers/specs/2026-12-23-lensa-mulus-dan-gaya-design.md
**Pelaksanaan:** langsung di sesi ini (pengguna sudah menyetujui pembangunan dan penerbitan).

## Global Constraints
- minSdk 30, targetSdk 35, tanpa izin baru, tulisan antarmuka bahasa Indonesia; nama gaya persis: Standar, Vibrant, Natural, Luminous, Dramatic, Quiet, Cozy, Hitam Putih.
- Tone dan Color -100..100, Palette 0..100. Gaya dan filter tidak ditumpuk.
- Zoom 2x = 0,7 detik. Langkah pertama < 1%, langkah terbesar < 8% per bingkai 30 fps.
- 4K 30 yang sudah lancar (4:3, aliran video) tidak boleh berubah susunannya.

## Review Focus
1. Kamera kedua ditolak saat merekam: rekaman lanjut dengan cara berurutan, tidak terputus. (T4, emulator: paksa gagal)
2. Cubit bolak-balik melewati 3x: tidak ada layar hitam, kamera lama tidak tertinggal terbuka. (T4, emulator mode `lensa`)
3. Zoom ditekan lagi saat masih bergerak: kecepatan menyambung, tidak menyentak. (T2, uji unit)
4. Kulit dengan Vibrant/Cozy/Dramatic penuh: rona kulit bergeser < 6 derajat. (T1, uji shader)
5. Simpanan rusak atau dari versi lama: gaya kembali ke Standar. (T1, uji unit)

### Task 1: Gaya
Files: Create `Gaya.kt`; Modify `Filter.kt` (medan `gaya: FloatArray`), `Gl.kt` (`WARNA`, `Program.filter`), `MainActivity.kt`, `Komponen.kt` (`KotakGaya`); Test `GayaTest.kt`.
Produces: `class Gaya(id, nama, ...)`, `DAFTAR_GAYA`, `data class SetelanGaya(id: String, tone: Int, color: Int, palette: Int) { fun tulis(): String }`, `bacaGaya(String?)`, `filterGaya(SetelanGaya): Filter`.
- [ ] Uji: standar netral = tanpa filter; palette 0 = netral; simpan-baca bolak-balik; simpanan rusak -> Standar; angka dijepit
- [ ] Shader: tone (gamma pada terang), color (saturasi), pelindung kulit; diuji di WebGL2 dengan foto kulit dan dedaunan
- [ ] Panel dua tab, kotak geser, penggeser Palette; bisa dipakai saat merekam

### Task 2: Gerak zoom
Files: Modify `Logika.kt` (`class GerakZoom`), `MesinGambar.kt`, `Kamera.kt`; Test `LogikaTest.kt`.
Produces: `GerakZoom.tuju(t: Double, z: Float, jari: Boolean)`, `GerakZoom.pada(t: Double, batas: Float): Float`, `GerakZoom.selesai`.
- [ ] Uji: 2x selesai 0,7 dtk; langkah pertama < 1%; langkah terbesar < 8%; ganti tujuan di tengah tanpa lompatan kecepatan; tidak pernah melewati tujuan > 1%
- [ ] Zoom kamera tidak mendahului yang tampil

### Task 3: Kesejajaran dan gerak selama jeda
Files: Modify `MesinGambar.kt`, `Penstabil.kt`, `Gl.kt`, `Logika.kt`; Test `LogikaTest.kt`.
Produces: `sejajarkan(letak, ...)`: geser dan skala lensa baru dalam satuan gambarnya; `Gerak.geseran(dari: Long, ke: Long): Pair<Float, Float>`; catatan zoom per lensa.
- [ ] Uji: titik yang sama pada kedua lensa jatuh di tempat yang sama setelah disejajarkan

### Task 4: Dua kamera bertumpang tindih
Files: Modify `Kamera.kt`, `MesinGambar.kt`.
- [ ] Buka lensa baru saat yang lama masih berjalan; tutup yang lama setelah lebur; cadangan berurutan; hasil diingat per pasangan
- [ ] Emulator mode `lensa` dan `lensagagal`

### Task 5: Aliran video bawaan
Files: Modify `MainActivity.kt`, `MesinGambar.kt`; Test: emulator `lensa`, `laju`, `stabilsinema`.

### Task 6: README, versi 4.4, terbit, periksa APK
