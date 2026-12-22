# Kamera V60 Pro

Kamera Android asli (Kotlin, Camera2, OpenGL ES) untuk vivo V60 5G. Berbeda dari Kamera V60 yang berbasis web, aplikasi ini membuka ketiga lensa belakang secara langsung.

| Lensa | ID di V60 | Video |
|---|---|---|
| 0,6× Ultra-wide, 16 mm | 3 (tidak didaftarkan sistem) | 1080p |
| 1× Utama, 23 mm | 0 | 4K 30 fps |
| 3× Telefoto, 73 mm | 4 (tidak didaftarkan sistem) | 4K 30 fps |
| Depan, 20 mm | 1 | 4K 30 fps |

ID di atas berasal dari laporan Cek Lensa V60. Aplikasi mencari lensa berdasarkan panjang fokusnya, jadi tidak bergantung pada nomor ID tertentu.

## Isi kode

- `Logika.kt`: perhitungan zoom, arah, titik fokus, dan pilihan video. Diuji di `LogikaTest.kt`.
- `Lensa.kt`: mencari lensa dan membaca kemampuannya.
- `Kamera.kt`: membuka, mengganti, dan mengatur kamera.
- `Gl.kt`, `MesinGambar.kt`: filter warna di GPU untuk layar dan video.
- `Filter.kt`: nilai filter, sama dengan Kamera V60.
- `Penyimpanan.kt`: foto dan video ke galeri.
- `Komponen.kt`, `MainActivity.kt`: tampilan.

Ikon dari [Lucide](https://lucide.dev) (lisensi ISC).
