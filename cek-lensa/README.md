# Cek Lensa V60

Aplikasi Android asli (Kotlin + Camera2) untuk mengetahui lensa mana di vivo V60 5G yang boleh dibuka aplikasi lain. Hasilnya menjadi dasar pembuatan Kamera V60 versi Android asli.

Tiap lensa dicoba lewat beberapa jalur:

1. **Langsung**: membuka ID kamera yang didaftarkan sistem, juga ID yang tidak didaftarkan tetapi datanya bisa dibaca.
2. **Lensa fisik**: meminta gambar dari satu lensa di balik kamera gabungan.
3. **Zoom**: mengubah rasio zoom kamera gabungan, lalu memeriksa apakah lensanya benar-benar berganti.

Lensa hanya dinyatakan terbuka bila gambarnya benar-benar masuk. Kecepatan 4K dihitung dari jumlah bingkai yang diterima.

Aplikasi tidak meminta izin internet, tidak menyimpan foto, dan tidak mengirim data. Laporan hanya dibagikan bila tombol **Bagikan laporan** ditekan.
