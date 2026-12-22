# Kamera V60 Pro

Kamera Android asli (Kotlin, Camera2, OpenGL ES) untuk vivo V60 5G. Berbeda dari Kamera V60 yang berbasis web, aplikasi ini membuka ketiga lensa belakang secara langsung.

| Lensa | ID di V60 | Video |
|---|---|---|
| 0,6× Ultra-wide, 16 mm | 3 (tidak didaftarkan sistem) | 1080p |
| 1× Utama, 23 mm | 0 | 4K 30 fps |
| 3× Telefoto, 73 mm | 4 (tidak didaftarkan sistem) | 4K 30 fps |
| Depan, 20 mm | 1 | 4K 30 fps |

ID di atas berasal dari laporan Cek Lensa V60. Aplikasi mencari lensa berdasarkan panjang fokusnya, jadi tidak bergantung pada nomor ID tertentu.

ID 2 (kamera gabungan) sengaja tidak dipakai karena tidak mengirim gambar ke aplikasi lain.

## Pergantian lensa

Android menutup lensa lama sebelum membuka yang baru. Selama jeda itu gambar terakhir di-zoom halus menuju lensa baru, lalu keduanya dilebur setelah pencahayaan lensa baru stabil. Peralihan yang sama masuk ke video, jadi lensa bisa diganti saat merekam. Video 4K yang berpindah ke 0,6× memakai gambar 1080p yang diperbesar.

## Warna antar lensa

Ketiga lensa punya sensor dan pengolah gambar sendiri, sehingga terang dan ronanya berbeda. Saat lensa berganti, gambar terakhir lensa lama dibandingkan dengan gambar lensa baru pada bagian yang sama, lalu lensa baru disamakan. Patokannya lensa 1×.

- Hitungannya ada di `Warna.kt`, diuji di `WarnaTest.kt`.
- Hasilnya berlaku untuk pratinjau, video, Sinematik, dan foto, serta diingat per lensa dan tingkat cahaya.
- Terangnya disamakan lewat hitungan, bukan dengan menaikkan pajanan sensor, karena cara itu memotong warna yang sudah terang.
- Bila cahaya berubah jauh sejak diukur, pengaruhnya memudar sampai lensa diganti lagi.

## Sinematik

Berjalan pada 1080p 30 fps di semua lensa, seluruhnya di HP.

1. Tiap bingkai diperkecil menjadi 168 x 308 untuk dianalisis, sementara versi 1080p-nya ditahan.
2. Model kedalaman (Depth Anything V2 Small) mengukur jarak orang, hewan, dan benda. Hasilnya datang beberapa kali per detik.
3. Model orang (MediaPipe) memberi siluet orang pada setiap bingkai.
4. `cpp/fokus.cpp` melacak gerakan gambar dan menggeser peta kedalaman mengikutinya, mengikuti titik fokus, dan menjaga satu objek tetap tajam seutuhnya.
5. `Sinematik.kt` menghaluskan tepi sampai ke helai rambut dan bulu dengan penapis terpandu berbobot, lalu membuat bokeh yang makin kuat sesuai jarak.
6. Bingkai yang ditahan baru ditampilkan dan direkam bersama petanya sendiri, sehingga blur tidak tertinggal dari gerakan.

Kalau HP kewalahan, ukuran model dan jumlah titik bokeh diturunkan otomatis. Angkanya terlihat di bagian bawah Pengaturan saat mode Sinematik terbuka.

## Isi kode

- `cpp/fokus.cpp`: pelacakan gerakan dan fokus. Diuji dengan `alat/uji_fokus.py`.
- `Pengenal.kt`: menjalankan kedua model.

- `Logika.kt`: perhitungan zoom, arah, titik fokus, dan pilihan video. Diuji di `LogikaTest.kt`.
- `Lensa.kt`: mencari lensa dan membaca kemampuannya.
- `Kamera.kt`: membuka, mengganti, dan mengatur kamera.
- `Gl.kt`, `MesinGambar.kt`: filter warna di GPU untuk layar dan video.
- `Sinematik.kt`: tepi halus dan bokeh di GPU.
- `Filter.kt`: nilai filter, sama dengan Kamera V60.
- `Penyimpanan.kt`: foto dan video ke galeri.
- `Komponen.kt`, `MainActivity.kt`: tampilan.

Model pengenal orang (`assets/orang.tflite`) berasal dari MediaPipe Selfie Segmentation (Apache 2.0), diubah dengan `alat/ubah_model.py`.

Model kedalaman (`assets/kedalaman.onnx`) adalah [Depth Anything V2](https://github.com/DepthAnything/Depth-Anything-V2) Small (Apache 2.0), dari [Depth-Anything-ONNX](https://github.com/fabio-sim/Depth-Anything-ONNX), diperkecil dengan `alat/ubah_kedalaman.py`.

Ikon dari [Lucide](https://lucide.dev) (lisensi ISC).
