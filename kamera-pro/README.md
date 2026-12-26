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

Zoom lewat tombol langsung menyahut, secepat iPhone di tengah, lalu berhenti pelan: 2× dalam 0,6 detik, 1× ke 3× dalam 0,7 detik (`GerakZoom` di `Logika.kt`). Sampai 6.9 mulainya sepelan berhentinya, dan setengah jalan ke 3× baru tercapai setelah 0,42 detik; sekarang 0,29. Waktu yang sudah habis untuk menunggu lensa dikurangkan dari sisa jalannya. Zoom keluar selalu langsung bergerak, juga bila lensa yang lebih lebar belum bisa diminta karena lensa lain masih ditutup (`Peminjam`); di 7.0 itu sempat menunggu setengah detik. Posisinya dihitung dari waktu bingkai dipotret, jadi langkahnya rata di video. Zoom kamera sendiri baru menyusul setelah gerakannya selesai.

**Lensa siaga.** Membuka dan menutup kamera adalah bagian terlama dari pergantian lensa: di V60 0,6 sampai 1,1 detik, dan selama itu lensa yang sedang merekam kehilangan tujuh sampai delapan gambar per detik. Kamera yang terbuka tetapi diam hampir tidak membebani. Karena itu lensa yang baru ditinggalkan tidak ditutup, hanya dihentikan (`istirahatkan` di `Kamera.kt`), dan kembali kepadanya cukup dengan memintanya mengirim gambar lagi (`bangunkan`). Paling banyak satu lensa yang siaga; di mode foto ia ditutup setelah 20 detik. Di mode video lensa 3× (atau 1×) sudah dibuka sebelum merekam (`sediakan`), karena pembukaan pertamanya menahan perekam sampai 0,8 detik. Lensanya mulai dibangunkan sejak jari menyentuh tombol, lensa utama tampil begitu pajanannya siap (sekitar 60 ms sesudah gambar pertamanya), dan pengukuran warna serta letaknya cukup sekali karena letaknya sudah dikenal. Bila lensa siaga tidak menyahut dua kali berturut-turut, cara biasa yang dipakai.

**Zoom mendahului lensa.** Lensa 3× tidak bisa melihat lebih lebar daripada gambarnya, jadi dulu layar diam sampai lensa 1× siap. Sekarang zoomnya langsung bergerak sampai 0,93 kali memakai sebagian ruang gerak penstabil (`MENDAHULUI` di `Logika.kt`), lalu menyambung tanpa jeda begitu lensa 1× tampil. `uji_mendahului` di `alat/uji_stabil.py` memastikan tepi gambarnya tidak pernah terlihat. Berlaku juga di Sinematik; di sana gambarnya melebar melewati tepinya sendiri, jadi sisa tepinya tidak boleh dihitung minus (`sisaGeser`). Versi 6.4 berhenti sendiri karena itu.

**Layar Sinematik di utas sendiri.** Di Sinematik layar dulu digambar sesudah tiap bingkai selesai diolah. Rekamannya mulus, tetapi selama lensa berganti utas itu mengejar antrean, jadi zoom di layar hanya sekitar 15 gambar per detik dan terlambat sampai seperempat detik. Sekarang `UtasLayar` (`Layar.kt`) menggambar ulang bingkai terakhir pada tiap detak layar dengan zoom untuk saat itu juga. `ZoomLayar` menjaga supaya layar tidak melompat ketika gerakannya diarahkan ulang menurut waktu bingkai yang lebih lama. Selama zoom keluar, gambarnya disusun sampai 1,67 kali lebih lebar daripada yang tampil (`lebarPenampung`), supaya layarnya bisa mendahului; bila tetap kurang, tepi gambar didekati makin pelan, dan kamera khayalnya ditarik ke tengah secukupnya (`zoomkan` di `cpp/stabil.cpp`). Uji: `zoomDiLayarSinematikMulus` dan `uji_layar`.

**Berhenti sendiri.** Sebabnya disimpan di HP (`CatatanKeluar` di `BukuRekam.kt`) dan ikut tersalin lewat "Salin catatan rekaman", termasuk kesalahan di kode C++ dan memori habis menurut Android.

**Lewat lensa utama.** Dari 3× ke 0,6× (dan sebaliknya) lensa yang siaga harus ditutup dulu sebelum tujuannya bisa dibuka, dan di V60 zoomnya baru bergerak setelah 2,4 detik. Sekarang lensa utama yang siaga ditampilkan dulu dan zoomnya sudah melebar sampai 1×, sementara lensa tujuannya dibuka (`singgah` di `Kamera.kt`). Bila lensa ketiga dipilih sebelum yang kedua sempat tampil, yang kedua dibatalkan dan lensa pertama terus tampil (`batalkanDulu`).

**Ganti lensa cepat-cepat.** Tombol lensa bisa ditekan lagi sebelum pergantian sebelumnya selesai. Kabar "lensa baru sudah tampil" karena itu menyebut lensanya, dan kabar tentang lensa yang sudah ditinggalkan diabaikan (`selesaiTumpuk` di `Kamera.kt`). Sampai 7.2 kabar seperti itu menutup kamera yang justru sedang tampil, dan videonya diam sampai 0,8 detik. Membuka dan menutup kamera berjalan di utas sendiri (`pintu`), dan pilihan baru menunggu peleburan yang sedang berjalan. Zoom tiap bingkai mengikuti saat bingkai itu dipotret, juga bila zoom barunya sudah diminta sesudahnya: `GerakZoom` mengingat jalannya satu detik terakhir. Selisih antara saat dipotret dan saat diolah dijaga `JamZoom`. Tiruannya (`zoomTidakMelompatSelagiTertinggal`): langkah terbesar dalam satu bingkai turun dari 2,2 kali menjadi 1,1 kali. Ujinya menekan tombol lensa 90 kali secara acak selagi merekam.

**Benda dekat.** Lensa 1× dan 3× berjarak sekitar satu sentimeter, jadi benda setengah meter di depan HP bergeser 13–14% tinggi gambar saat lensa berganti. Pencarian letaknya dulu berhenti di 9 dari 64 titik, sehingga gambarnya melompat dan warnanya ikut tidak disamakan. Sekarang sampai 18 titik (`GESER_MAKS` di `Warna.kt`). Satu ukuran langsung dipakai bila polanya memang menentukan letaknya (`yakin`), karena ukuran keduanya sering baru datang sesudah lensanya tampil. Pada pergantian berikutnya dipakai letak yang baru saja terukur (`LetakTerakhir` di `Logika.kt`), bukan catatan menurut jarak fokus: tiap lensa melaporkan jarak fokusnya sendiri, sehingga catatan yang salah bisa terambil.

**Tidak ada yang melompat.** Karena kedua lensa melihat dari tempat yang berbeda, satu geseran tidak bisa membuat benda dekat dan latarnya pas bersamaan. Sampai 6.8 yang dipaskan latarnya, dan di sebuah ruangan kursi sejauh 75 cm melompat 4% lebar gambar setiap kali lensa berganti. Sekarang selisihnya diukur bagian demi bagian pada kisi 7 × 9 (`cpp/lengkung.cpp`, sekitar 2 ms), dan lensa yang lebih lebar dilengkungkan mengikutinya (`Lengkung` di `Logika.kt`, `LENGKUNG` di `Gl.kt`). Saat zoom masuk lengkungannya tumbuh selagi zoom berjalan; saat zoom keluar ia sudah ada sejak lensa 1× tampil lalu hilang dalam 0,6 detik. Pada delapan pergantian lensa dari video pengguna, lompatan rata-ratanya turun dari 11,9 menjadi 1,7 titik pada lebar 540, dan yang terjauh dari 26 menjadi 6. Benda dekat yang sempit di depan tembok terang masih luput di 6.9: pucuknya melompat 40 titik dari 1080, karena semua tetangganya diam. Sekarang tiap titik memilih geserannya dari seluruh permukaan kemiripan (`pilih`), dan sisanya 10. Di 7.0 selisih yang kecil masih dibuang seluruhnya, karena setengah titik pada cuplikannya tidak menaikkan kemiripan; di layar 1080 itu 7 sampai 16 titik, dan tepi plafon melompat sejauh itu di tiap pergantian. Sekarang ukurannya diperhalus pada cuplikan seukuran aslinya (`perhalus`) dan selalu dipakai: pada 13 pergantian dari video 7.0 sisanya turun dari 4,9 menjadi 2,1 titik rata-rata, dan yang terjauh dari 11 menjadi 6. Ukuran dari gambar yang polos atau tidak mirip ditolak. Petak yang isinya memang berubah, misalnya baling-baling yang berputar, mengikuti tetangganya yang jelas (`saring`); di 7.1 kisinya bisa terseret sampai 8%. Untuk zoom keluar letaknya juga diukur ulang sebelum lensa 1× tampil, paling lama 130 ms sesudah gambar pertamanya (`SABAR_LETAK`). Sampai 7.1 yang dipakai ukuran beberapa detik sebelumnya, padahal penstabil optik kedua lensa sudah bergeser sendiri: pada sepuluh pergantian di video 7.1 gambarnya melompat rata-rata 8,5 titik dari 1080, dan dengan ukuran baru tinggal 3. Bila belum terukur juga, ukuran lama itu tetap dipakai, digeser menurut putaran HP. Uji: `python3 alat/uji_lengkung.py`.

Lensa berikutnya dibuka selagi lensa lama masih mengirim gambar. Android tidak menyediakan cara untuk menanyakan apakah lensa V60 boleh berjalan bersamaan, jadi aplikasi mencobanya dan mengingat hasilnya per pasangan lensa. Bila ditolak, lensa lama ditutup dulu dan gambar terakhirnya digeser mengikuti giroskop selama jeda.

Dua aliran 4K yang berjalan bersamaan membuat V60 melewatkan sebagian besar gambarnya, sedangkan 4K dan 1080p bersamaan hampir tidak. Karena itu lensa berikutnya dinyalakan dulu lewat aliran kecil (sekitar 1440 x 1080) untuk menyesuaikan terang, warna, dan letaknya, lalu tampil dan terekam dari aliran itu. Begitu ia tampil, lensa lama dihentikan, dan baru sesudahnya aliran 4K-nya diminta, sehingga dua aliran 4K tidak pernah berjalan bersamaan. Gambarnya agak lunak selama kira-kira setengah detik itu. Bila lensa menolak dua ukuran dalam satu sesi, cara lama yang dipakai.

Sebelum berganti, gambar kedua lensa dibandingkan untuk mengetahui selisih letak, skala, terang, dan warnanya. Cuplikan yang dibandingkan harus memuat luas pandang yang sama walau bentuk alirannya berbeda (`potonganCuplik`). Dulu lensa utama 4:3 dibandingkan dengan telefoto 16:9 pada luas yang berbeda, sehingga lensa utama dibesarkan 17% sebelum lebur dan gambarnya berbayang. Letaknya baru dipercaya setelah dua ukuran sepakat, lalu disimpan menurut jarak bendanya (`kelompokJarak`): kedua lensa melihat dari tempat yang sedikit berbeda, jadi letak yang diukur pada benda sedekat 20 cm salah 6% untuk tembok. Yang diingat tetap diperiksa pada setiap pergantian, dan ditinggalkan bila terbantah (`PenilaiLetak`). Gambar lensa yang lebih lebar digeser perlahan sampai pas (`GeserHalus`), baru keduanya dilebur selama 0,14 detik. Bila letaknya tidak pasti atau HP sedang diayun, lensanya langsung berganti tanpa dilebur. Zoom yang masih berjalan tidak dipotong saat lensa berikutnya siap; ia hanya diarahkan sampai ke zoom lensa itu. Peralihan yang sama masuk ke video. Video 4K yang berpindah ke 0,6× memakai gambar 1080p yang diperbesar.

Aliran kecil sebagian lensa memakai rentang terang yang berbeda dari aliran penuhnya (hitamnya 35, bukan 7), sehingga gambarnya pucat sekejap setiap kali lensa berganti. Perbedaannya diukur saat aliran kecil diganti aliran penuh, lalu dibetulkan di shader (`Nada` di `Warna.kt`). Hasilnya disimpan per lensa; satu ukuran yang menyimpang jauh harus terulang dulu sebelum dipercaya.

Kamera depan juga bisa dipakai di tengah rekaman, pada semua resolusi. Pandangannya berlawanan arah, jadi tidak bisa di-zoom menuju lensa berikutnya. Sebagai gantinya gambar terakhir dibekukan dan memburam (`Kilas.kt`), suara tetap terekam, lalu gambar itu dilebur ke kamera berikutnya setelah terangnya pas. Cermin kamera depan dihitung per kamera pada sumbu yang sesuai dengan arah HP, sehingga satu petunjuk putar berlaku untuk seluruh video.

## Photographic Styles

Delapan gaya (Standar, Vibrant, Natural, Luminous, Dramatic, Quiet, Cozy, Hitam Putih) dengan Tone, Color, dan Palette, meniru cara kerja di iPhone. Berlaku untuk foto, video, dan Sinematik, dan bisa diubah saat merekam.

- Gaya diterjemahkan menjadi filter biasa (`Gaya.kt`), jadi semua jalur gambar memakainya tanpa perlakuan khusus.
- Warna kulit dikenali dari ronanya. Kulit mengikuti terang gaya, tetapi rona dan kejenuhannya tetap milik kulit itu.
- Angkanya disetel dengan membandingkan mata, bukan data resmi Apple. Gaya menyatu dengan hasil, tidak bisa diganti setelah foto diambil.
- Gaya dan filter tidak ditumpuk; yang terakhir dipilih yang berlaku.

## Warna antar lensa

Ketiga lensa punya sensor dan pengolah gambar sendiri, sehingga terang dan ronanya berbeda. Saat lensa berganti, gambar terakhir lensa lama dibandingkan dengan gambar lensa baru pada bagian yang sama, lalu lensa baru disamakan. Patokannya lensa 1×.

- Hitungannya ada di `Warna.kt`, diuji di `WarnaTest.kt`.
- Tiap warna dikuatkan, lalu meminjam sedikit dari dua warna lain (`Koreksi`). Penguatan saja membuat tembok kuning pas tetapi benda abu-abu dan kulit di telefoto tetap kekuningan. Semua rona ikut bersuara sama kuat, seluas apa pun temboknya (`bobotRona`).
- Di ruangan gelap seluruh gambar telefoto tertutup kabut keunguan (hitamnya 45, 30, 55 dari 255), dan penguatan ikut memperjelasnya. Tebalnya dibaca dari bagian yang hitam di lensa utama, lalu dibuang sebelum dikuatkan. Kontrasnya juga disamakan, supaya bagian redup terangkat tanpa membuat yang putih terbakar.
- Bagian yang nyaris hitam hampir seluruhnya bintik. Sampai 6.8 kabutnya dipotong lurus dan pangkat kontrasnya dipakai apa adanya, sehingga selisih satu tingkat menjadi puluhan tingkat: di ultra-wide layar monitor yang abu-abu tua menjadi hitam pekat bertabur titik merah dan biru. Sekarang kabutnya dikurangkan melengkung (`tanpaKabut`), kontrasnya menjadi garis lurus di dekat hitam (`KAKI`), dan cuplikannya dirata-rata seperti di layar supaya bintik tidak terbaca sebagai kabut.
- Lensa yang bagian gelapnya diangkat ikut membesarkan bintiknya. Sebanyak itu pula terang di bagian gelapnya dihaluskan lebih jauh (`bayang`, `uBayang` di `REDAM`).
- Bila letaknya ketemu tetapi warnanya tidak bisa disamakan, letaknya tetap dipakai.
- Hasilnya berlaku untuk pratinjau, video, Sinematik, dan foto, serta diingat per lensa dan tingkat cahaya.
- Kamera yang baru dibuka masih mencari putihnya: di video 6.9 ultra-wide berubah 1,5 kali lebih biru dalam dua gambar, dan koreksinya baru menyusul seperempat detik kemudian. Di Sinematik lompatan seperti itu ditahan pada bingkai itu juga dari gambar kecilnya (`PenjagaWarna`), lalu dilepas perlahan. Telefoto yang baru dibuka lebih parah: birunya tembok kuning berubah 4,8 kali lipat dalam satu bingkai, melebihi batas penjaganya. Batasnya sekarang lebih lebar, dan telefoto baru tampil setelah dua ukuran warna berturut-turut sepakat, paling lama 0,65 detik sesudah gambar pertamanya.
- Terangnya disamakan lewat hitungan, bukan dengan menaikkan pajanan sensor, karena cara itu memotong warna yang sudah terang.
- Bila cahaya berubah jauh sejak diukur, pengaruhnya memudar sampai lensa diganti lagi.

## Penstabil video

Android tidak menyediakan penstabil video untuk lensa V60, jadi aplikasi ini membuatnya sendiri. Berlaku di mode Video dan Sinematik.

1. `Penstabil.kt` membaca giroskop sekitar 400 kali per detik. `cpp/stabil.cpp` mengubahnya menjadi arah HP pada saat tiap baris gambar dibaca, sehingga gambar tidak meliuk seperti agar-agar.
2. Lensa mengirim gambar 4:3 yang lebih luas daripada hasilnya, supaya ada ruang untuk digeser melawan goyangan.
3. Rekaman tertunda 8 sampai 16 bingkai. Jalur kamera khayal jadi tahu gerakan yang akan datang, sehingga awal dan akhir gerakan tidak menyentak. Tampilan di layar tidak ditunda.
4. Gerakan yang tidak terbaca giroskop (langkah kaki, penstabil optik) diukur dengan membandingkan gambar berurutan. Dari situ juga dipelajari selisih jam kamera dan giroskop serta panjang fokus tiap lensa, lalu diingat.
5. **Kunci horizon** menahan sisi atas gambar tetap ke atas menurut gravitasi, bebas diputar 360 derajat. Gambarnya dipotong lebih sempit dan direkam 1080p.

Supaya 4K tetap 30 bingkai per detik, bingkai yang tertunda **tidak disalin**. `Tangkapan.kt` menahannya di buffer kamera, dan `cpp/gambar.cpp` memasangnya langsung sebagai tekstur GPU. Letak gambarnya dihitung per titik kisi, bukan per piksel, dan sisa goyangan diukur di utas lain tanpa membuat GPU menunggu. Bila rekaman tetap kehilangan bingkai, susunan yang lebih ringan dipakai untuk rekaman berikutnya. Jumlah bingkai yang hilang tertulis di bagian bawah Pengaturan.

Gambar kamera diambil di **utas tersendiri** (`Penampung` di `Tangkapan.kt`, `Antrean` di `Logika.kt`). Android tidak mengantrekan aliran yang dibaca GPU: gambar yang belum diambil saat gambar berikutnya datang akan ditimpa. Dulu pengambilannya dikerjakan utas gambar, jadi setiap kali utas itu tertahan lebih dari 33 ms (misalnya saat lensa lain dibuka), gambar yang sudah dipotret ikut hilang. Sekarang gambarnya menunggu di antrean sampai hampir 0,4 detik, lalu diolah satu per satu menurut saat datangnya (`Pompa`), sehingga pekerjaan lain seperti menyiapkan lensa berikutnya bisa menyela. Bila antrean itu penuh atau basi terus selama dua detik, HP memang tidak sanggup, dan antreannya dipendekkan supaya layar tidak tertinggal (`Penimbang`). Selama antrean itu terus menyusut, HP dianggap sedang mengejar dan tidak ada gambar yang dibuang. Di luar rekaman, layar selalu memakai gambar terbaru.

Gambar yang tetap dilewatkan kamera **diisi**: dibuatkan gantinya dari gambar terdekat, dilihat dari arah kamera khayal dan zoom pada saat yang hilang itu (`isi` di `MesinGambar.kt`). Tiap bingkai rekaman mendapat tempat berjarak rata (`Irama` di `Logika.kt`), juga saat lensa berganti. Gerakan kamera jadi tetap mengalir, tetapi benda yang bergerak sendiri tetap maju dua langkah sekaligus. Jumlah yang hilang dan yang diisi ditulis di bagian bawah Pengaturan. Isian ini dimatikan selama Uji kelancaran.

Video digambar di **utas perekam** dengan konteks GPU sendiri (`Rekam.kt`). Perekam kadang menahan penggambarnya ratusan milidetik, terutama saat lensa lain dibuka. Dulu yang tertahan adalah utas gambar, sehingga layar ikut berhenti dan antrean kamera penuh. Bingkai kameranya baru dikembalikan setelah GPU selesai membacanya. Bingkai Sinematik yang distabilkan ikut lewat utas ini sejak 5.5. Yang masih digambar di utas gambar hanya pertukaran kamera depan-belakang dan Sinematik dengan penstabil mati. Pada 5 dari 12 rekaman yang dicatat, perekam V60 berhenti menerima gambar sekitar satu detik sesudah mulai, juga saat lensanya tidak berganti: biasanya 0,2 sampai 0,4 detik, sekali 1,03 detik. Sebabnya di dalam perekam Android dan belum diketahui. Gambar 1080p yang datang selama itu disimpan di tempat tambahan (`palingBanyak` di `Penstabil.kt`, 4 MB tiap gambar), yang baru dibuat saat dibutuhkan.

**Layar** digambar mengikuti detak layar, bukan mengikuti datangnya gambar kamera (`detakLayar` di `MesinGambar.kt`). Selama zoom bergerak, zoomnya dihitung untuk saat itu juga, paling banyak 60 kali per detik, dan turun ke 30 kali selama perekam tertinggal. Isi gambarnya tetap berganti 30 kali per detik. Seberapa rata zoom di layar ditulis di catatan rekaman: "zoom di layar: N gambar/detik, jeda terlama X ms".

Kamera khayal menempuh jalurnya dalam langkah kecil, delapan kali per bingkai. Kalau hanya sekali per bingkai, saat HP menoleh cepat ia bergantian diam lalu melompat, dan video terlihat patah-patah walau tidak ada gambar yang hilang. `uji_menoleh` di `alat/uji_stabil.py` menjaga hal ini.

Bila goyangannya lebih besar daripada ruang geraknya, sebagian gerakan asli ikut masuk ke video. Banyaknya dihitung dengan menjalankan kamera khayal lebih dulu sampai ujung yang sudah terlihat, memakai zoom tiap bingkai masing-masing. Dulu bingkai tetangga dinilai dengan zoom bingkai yang sedang digambar, sehingga penstabilnya lepas mendadak di awal dan akhir setiap zoom. `uji_zoom` menjaga hal ini. Telefoto pada 4K memakai aliran 16:9 yang ruang geraknya lebih sempit, jadi ruangnya disempitkan perlahan sejak lensa itu diminta (`siapkanRuang` di `MesinGambar.kt`).

Bingkai pengisi memilih tetangga yang memuat bagian yang harus tampil, dan ditahan di tepi yang sama dengan bingkai asli yang seharusnya ada. Tanpa itu pengisi diam sesaat setiap kali HP berhenti menoleh. Selama isi gambarnya digeser untuk menyejajarkan dua lensa, pengisi ikut berada di tengah geseran itu (`GeserIsian`); dulu ia berhenti di letak lama, lalu gambar berikutnya melompat dua kali lipat. Di Sinematik pengisi juga punya gambar cadangan dari sisi satunya (`salinanCadangan`). Pada 3× ruang geraknya sempit, dan tanpa cadangan satu gambar yang hilang selagi HP digeser membuat pengisinya tertahan di tepi, lalu melompat sampai 32 piksel.

**Sisa goyangan.** Yang tidak terbaca giroskop diukur dari gambar kecil (`ukur` di `stabil.cpp`), lalu perlahan kembali ke nol. Sampai 5.4.109 letak titiknya meleset setengah piksel di tepi. Bila polanya hanya di satu sisi gambar, itu terbaca sebagai gerakan terus-menerus walau HP diam, lalu dibuang sekaligus saat lensa berganti, sehingga seluruh gambar melompat sampai 145 titik. Sekarang letaknya dihitung dari tengah titik, dan sisa yang memang ada diteruskan ke lensa berikutnya. Dijaga oleh `uji_sisa` di `alat/uji_stabil.py`.

**Peredam bintik.** Peredam bintik di prosesor kamera mencampur gambar-gambar sebelumnya tanpa mengetahui persis letaknya. Pada orang yang bergerak sisanya tertinggal sebagai bayangan (mata dan hidung tampak ganda), dan saat HP dipegang diam tulisan memudar seperti berkabut. Jadi di semua mode video peredam itu mati (`tanpaRedam` di `Kamera.kt`), dan aplikasi menghaluskan bintiknya sendiri.

Di V60 permintaan mati itu tidak selalu dituruti. Di tempat redup lensa utama tetap mencampur gambar walau melaporkan peredamnya mati. Yang berpengaruh adalah jalurnya (`CaraRedam`). Jalur rekam memotret paling lama 1/100 detik, tetapi benda yang bergerak meninggalkan beberapa salinan tipis. Jalur pratinjau memotret sampai 1/30 detik: tanpa salinan, tetapi gambar yang bergerak lebih kabur. Video sampai 1080p 30 memakai jalur pratinjau di semua lensa; 4K tetap memakai jalur rekam, karena jalur pratinjau kadang melewatkan gambar. Versi 5.9 sampai 6.2 punya uji di HP yang memilih jalurnya sendiri. Uji itu tiga kali memilih yang salah, karena saat HP diam yang bisa diukur hanya bintiknya. Terakhir ia memilih jalur rekam dengan pajanan +3 EV: campurannya memang hilang, tetapi gambarnya terlalu terang dan bintiknya sebesar 40 dari 255.

**3× dari telefoto.** 3× selalu memakai telefoto. Zoomnya langsung bergerak memakai lensa utama, lalu berganti begitu telefoto siap. Di tempat redup telefoto V60 mengejar gambar yang jauh lebih gelap, jadi pajanannya ditambah sampai 1,5 EV (`evTele`) dan sisanya disamakan. Hanya bila gambarnya tetap lebih dari delapan kali lebih gelap, 3× dipotong dari lensa utama (`PenilaiTele`). Di versi 6.3 lensa utama dibiarkan terus menyala selama 3×, supaya kembalinya cepat; di V60 itu membuat telefoto kehilangan tujuh gambar per detik, jadi sekarang ia diam dan baru dinyalakan saat jari menyentuh tombolnya (`hampirDipilih` di `Kamera.kt`).

**Zoom yang dikerjakan kamera.** Memotong di sensor lebih tajam daripada memotong alirannya, tetapi di V60 permintaannya baru terlihat 6 sampai 7 gambar kemudian. Dulu kamera diminta memotong penuh begitu zoom berhenti. Akibatnya bintiknya naik mendadak setengah detik sesudah sampai di 3×, tombol 1× menunggu 0,2 detik, dan bila ditekan tepat saat permintaan itu di jalan, zoomnya mundur lalu melompat. Sekarang kamera selalu mengirim gambar 1,5 kali lebih lebar daripada yang tampil (`zoomKamera`), diminta selagi zoom masih bergerak. Pada 3× ketajamannya tetap penuh. Di tempat redup kamera tidak diminta memotong sampai 3×. `zoomKeluarTidakMenungguKamera` di `LogikaTest.kt` meniru keterlambatan itu untuk setiap saat menekan tombol. Sejak 7.3 kamera tidak diminta memotong sama sekali sampai 3× dalam mode video (`LONGGAR_VIDEO`): bila lensa diganti cepat, potongan yang masih di jalan menahan zoom keluar setengah detik lalu melompat.

Yang dipakai aplikasi hanya gambar itu sendiri, tidak pernah gambar lain, sehingga tidak ada yang bisa tertinggal sebagai bayangan (`REDAM` di `Gl.kt`). Terangnya dihaluskan dengan titik di dekatnya yang mirip. Warnanya diambil dari `PetaWarna`, gambar 256 x 192 yang tiap titiknya merata-rata 25 contoh yang mirip, lalu dicocokkan lagi menurut terang dan warnanya supaya tidak luntur melewati tepi benda. Pada video gelap dari V60 bintik warnanya turun dari 4,8 menjadi 1,3, sedangkan ketajaman tepinya tetap. Versi 5.3 mencampur empat gambar berikutnya dan hanya mencapai 1,8. Kaburnya gambar karena pajanan panjang di tempat gelap tidak bisa dihilangkan dengan cara ini.

**Roda zoom.** Deretan angka zoom (`BarisKeping`) bisa diketuk, ditahan, atau digeser. Bila ditahan atau digeser, muncul `RodaZoom`: tiap zoom berlipat dua, rodanya berputar 19,1 derajat, dan pinggirnya bergerak sejauh jarinya. Hitungannya di `SkalaZoom`. Video dibatasi 15×, foto 30×.

**Kecepatan menyahut.** Kamera dibuka tanpa menunggu galeri. Setelah rekaman berhenti, tombolnya bisa dipakai begitu gambar terakhir diterima penyandi; menutup dan memeriksa berkasnya berjalan di belakang. Jepretan dan pergantian mode yang diminta selagi sibuk dikerjakan sesudahnya, bukan diabaikan. Selagi kamera disusun ulang, layar memperlihatkan gambar terakhir yang buram. Lamanya tiap langkah dicatat oleh `Sahutan` dan ikut tersalin bersama catatan rekaman.

Koreksi panjang fokus yang dipelajari penstabil hanya dipakai untuk melawan goyangan, tidak mengubah ukuran gambar. Kalau ikut mengubah ukuran, gambar melompat setiap kali lensa berganti.

Penstabil optik (OIS) dimatikan selama penstabil ini bekerja, supaya goyangan tidak dilawan dua kali. Bila lensa menolak aliran 4:3 atau mengirimnya terlalu lambat, ukuran video biasa yang dipakai.

**Uji kelancaran** (Pengaturan, saat di mode Video) mencoba beberapa cara menyusun kamera, GPU, dan perekam selama sekitar dua menit, menghitung gambar yang hilang dari berkas hasilnya, lalu menyimpan yang paling lancar. Hasilnya berlaku untuk lensa yang sedang dipakai saja, karena kesanggupan tiap lensa berbeda. Telefoto pada 4K mulai dari aliran 16:9, karena aliran 4:3-nya kehilangan sepertiga gambar. Daftar caranya ada di `UjiLancar.kt`. Baris pertamanya mengukur kamera tanpa beban apa pun, jadi terlihat apakah gambar hilang di kamera, di GPU, atau di perekam.

Gambar kecil untuk mengukur warna, letak, dan sisa goyangan tidak dibaca dengan `glReadPixels`. Di GPU Adreno perintah itu menahan pemanggilnya sampai GPU selesai, juga bila tujuannya buffer GPU: di V60 14 sampai 21 ms tiap bingkai, lebih dari separuh jatahnya. Gambarnya dikirim lewat `ImageReader` dan ditunggu oleh utas lain (`KanvasKirim` di `Gl.kt`). Utas yang tertahan terlalu lama tetap bisa membuat antreannya penuh.

**Catatan rekaman** (Pengaturan, setelah merekam) memuat setiap gambar yang hilang beserta keadaannya, tahap pergantian lensa, dan ringkasan per detik ke mana waktu utas gambar habis (`BukuRekam.kt`, `Rincian` di `Logika.kt`). Isinya hanya angka, tanpa gambar atau suara. Cara membacanya: "dipotret 0" berarti kamera tidak memotret sama sekali, sedangkan "dipotret 1" atau lebih berarti gambarnya sempat dipotret tetapi tidak sampai. Pada ringkasannya, "tunggu perekam" adalah lama menunggu perekam menyediakan tempat, "prosesor" adalah waktu yang benar-benar dipakai menghitung, dan "antre" adalah gambar yang sedang menunggu diolah. Baris terakhirnya memeriksa berkas videonya (`Mp4.kt`) menurut waktu tayangnya, bukan urutan simpannya: setiap celah yang benar-benar ada di video, dan selisih mulai antara gambar dan suara. Tiap lima detik ada baris "HP:" berisi tingkat panas, kecepatan dan batas inti prosesor, serta lama tiap utas berjalan dan mengantre (`PantauHp`).

**Awal rekaman.** Selama mode video terbuka, perekam berikutnya sudah siaga: penyandinya dibuka dan semua bak gambarnya dibuat (`samakanSiaga` di `MainActivity.kt`). Kalau baru dibuat saat dipakai, utas gambar 4K tertahan 0,06 sampai 0,3 detik sebanyak tujuh kali di dua detik pertama. Perekam siaga dilepas saat pindah ke mode foto atau keluar dari aplikasi. Gambar sudah dialirkan ke perekam sebelum perekamnya dimulai. Dulu suara mulai lebih dulu sehingga gambar pertama membeku.

**Fps cahaya rendah otomatis** (Pengaturan) merekam video 30 fps pada 24 fps di tempat gelap (`PenilaiGelap` di `Logika.kt`). Keputusannya diambil sebelum merekam, dan tetap sampai rekaman selesai. Berlaku di mode Video, bukan Sinematik, dan tidak dipakai saat ISO atau rana diatur sendiri.

Uji: `python3 alat/uji_stabil.py`.

## Sinematik

Berjalan pada 1080p 30 fps di semua lensa, seluruhnya di HP.

1. Tiap bingkai diperkecil menjadi 168 x 308 untuk dianalisis, sementara versi 1080p-nya ditahan.
2. Model kedalaman (Depth Anything V2 Small) mengukur jarak orang, hewan, dan benda. Hasilnya datang beberapa kali per detik.
3. Model orang (MediaPipe) memberi siluet orang. Bila bingkai lain sudah mengantre, siluetnya tidak dihitung ulang melainkan digeser. Selama tidak ada orang, ia hanya dicari tiap delapan bingkai (makin jarang, sampai tiap 24 bingkai, selama tidak pernah ketemu) dan tidak selagi lensa berganti, di utas sendiri (`topengOrang` di `Pengenal.kt`).
4. `cpp/fokus.cpp` melacak gerakan gambar dan menggeser peta kedalaman mengikutinya, mengikuti titik fokus, dan menjaga satu objek tetap tajam seutuhnya.
5. `Sinematik.kt` menghaluskan tepi sampai ke helai rambut dan bulu dengan penapis terpandu berbobot, lalu membuat bokeh yang makin kuat sesuai jarak.
6. Bingkai yang ditahan baru ditampilkan dan direkam bersama petanya sendiri, sehingga blur tidak tertinggal dari gerakan.

Kalau HP kewalahan, ukuran model dan jumlah titik bokeh diturunkan otomatis, dan dinaikkan lagi bila muat (`ukuranKedalaman` di `Logika.kt`). Angkanya terlihat di bagian bawah Pengaturan saat mode Sinematik terbuka.

**Tidak ada yang menunggu GPU.** Sampai 5.4 utas gambar membaca dua gambar kecil per bingkai sambil menunggu GPU, dan ikut tertahan perekam. Tempat bingkainya lalu habis dan bingkai berikutnya dibuang tanpa tercatat: dalam satu rekaman di V60, dari 1.078 gambar kamera hanya 850 yang sampai ke video. Sekarang gambar kecilnya dikirim lewat `KanvasKirim`, bingkainya antre menurut urutan datang (`antreSinema` di `MesinGambar.kt`), dan rekamannya digambar utas perekam. Yang tetap terlewat dihitung dan ditulis di catatan rekaman: "Sinematik N jadi M dilewati".

**Ganti lensa.** Selama dua lensa terbuka, utas gambar bekerja hampir penuh. Sampai 5.5 gambar yang datang saat semua tempat terisi dibuang, sekitar 12 gambar tiap ganti lensa. Sekarang ia menunggu di antrean kamera (`sinemaPenuh` di `MesinGambar.kt`, `tahan` di `Pompa`) dan dikejar sesudahnya, sementara layar cukup digambar sesekali. Bila yang menunggu sudah enam, satu di antara dua gambar dilewati lalu diisi, supaya layar dan ganti lensa tidak tertinggal. Gambar yang dilewatkan kameranya sendiri diisi dan jaraknya diratakan seperti di mode Video, dari gambar terdekat sebelum atau sesudahnya (`susunIsian` di `Logika.kt`). Selama kedua lensa dilebur, gambar lensa lama digeser mengikuti gerakan HP supaya tidak berbayang.

**Inti prosesor.** Android menaruh pekerjaan yang "muat" di inti kecil supaya hemat baterai, walau di sana jauh lebih lama. Di V60 analisisnya memakan 19 ms per bingkai dan model jaraknya 519 ms, padahal di prosesor ARM setara inti besarnya hanya 3 dan 60 ms. Melaporkannya lewat `Pemacu` tidak cukup. Karena itu utas gambar, analisis, dan model jarak dibatasi ke inti yang cepat selama mode Sinematik (`cpp/prosesor.cpp`, uji: `python3 alat/uji_prosesor.py`). Di HP yang semua intinya setara, tidak ada yang diubah. Bila pelacaknya tetap menunggu lebih dari 35 ms, inti itu dihindari 1,5 detik (`PenghindarInti`). Inti yang dipakai ditulis tiap detik di catatan rekaman: "inti 4:20 7:11" berarti 20 kali di inti 4 dan 11 kali di inti 7.

**Model jarak** dijalankan di utas berprioritas biasa. Peta posisinya dipisah ke `assets/posisi.onnx` dan hanya dihitung sekali untuk tiap ukuran; hasilnya sama persis dan modelnya lebih cepat.

**Peta yang tidak sobek.** Pada pola berulang seperti jeruji kipas, sebuah blok mudah tertukar dengan blok di sebelahnya. Karena itu `ikutKamera` di `fokus.cpp` lebih dulu mencari gerakan kamera dari seluruh gambar (geser, besar, putar), dan sebuah blok baru boleh bergerak sendiri bila buktinya kuat dan tetangganya sependapat. Bila HP diayun sekeras itu sampai gambarnya tidak bisa dicocokkan lagi, efeknya mengendur sebentar sampai ada peta baru (`nilaiGerakan`).

**Selama zoom.** Zoom tiap bingkai diketahui pasti, jadi bingkai sebelumnya dibesarkan sebanyak itu sebelum gerakannya dicari (`samakanBesar`). Tanpa ini, bila separuh bingkainya terlewat saat lensa berganti, isi yang berubah 23% tidak lagi dikenali: petanya dibuang dan blurnya hilang sampai model selesai menghitung lagi. Sekarang perubahan 42% pun masih diikuti.

**Tanpa gambar ganda.** Dulu daerah peralihan adalah campuran gambar tajam dan gambar yang sudah kabur, sehingga tepi benda terlihat berbayang. Sekarang kaburnya sendiri yang membesar sedikit demi sedikit (`GABUNG` di `Sinematik.kt`), dan warna benda yang tajam tidak ikut dihitung saat latar dikaburkan (`KASAR`).

**Orang atau benda.** Model orang kadang mengira kipas atau motor sebagai orang. Topengnya bolong-bolong dan berganti tiap saat, sehingga sebagian bendanya ikut kabur dan fokusnya melompat. Pada orang sungguhan bagian yang bimbang hanya 2-38% dari bagian yang pasti, pada benda 40-200%; yang terakhir diabaikan (`nilaiKepastian`). Mikrofon berbusa yang sedang diperbesar juga tampak seperti kepala dan bahu, tetapi hanya sebentar, jadi topengnya harus pasti selama 1,2 detik dulu. Pada 14 klip tanpa orang tidak ada lagi yang dikira orang.

**Memilih fokus sendiri.** Tanpa orang, jarak di sekitar tengah gambar dibagi dua kelompok. Kalau yang dekat cukup luas dan jelas terpisah, itulah bendanya, walau kecil (`cariSendiri`). Dulu fokusnya bisa jatuh ke tembok di belakang benda yang kecil, sehingga bendanya yang kabur atau efeknya hilang.

**Kabur mengikuti jarak latar.** Peta jarak hanya tahu urutan: benda paling dekat sampai yang paling jauh selalu memakai seluruh rentangnya. Di 3× kaki yang terjulur memakan sebagian besar rentang itu, sehingga lemari di belakangnya hampir tidak kabur. Batas tajam dan kuatnya kabur sekarang dihitung dari jarak rata-rata latar terhadap bidang fokus (`nilaiLatar` di `fokus.cpp`). Ujung rentangnya diambil dari benda terdekat di sekitar tengah gambar (`rentang`). Dulu dari seluruh gambar, sehingga ujung meja di tepi bawah membuat mikrofon dan tembok di belakangnya tampak hampir sama jauh, lalu blurnya hilang sama sekali.

**Sesudah lensa berganti ke yang lebih lebar.** Sebagian besar gambar 1× belum pernah dilihat model saat 3× baru ditinggalkan; jaraknya baru tebakan dari tepi. Selama itu fokusnya ditahan (`hitungAsing`), supaya tidak melompat ke lemari dan seluruh temboknya mendadak kabur. Bila pemandangan yang lebih lebar itu baru saja terlihat, misalnya sebelum zoom masuk, petanya diambil dari ingatan dan sudah pas sejak zoomnya mulai keluar (`pakaiIngatan`). Ingatannya hanya dipakai bila gambarnya masih mirip, dan berlaku 30 detik. Angka jarak hanya berarti di dalam petanya sendiri: kipas yang terdekat di 3× hanyalah sebagian tembok di 1×. Jadi saat petanya berganti, bidang fokusnya dipindahkan ke angka objek yang sama di peta baru, dan blurnya beralih selama 0,45 detik (`jangkar`). Dulu titik fokusnya masih memakai angka peta lama, sehingga objeknya sendiri ikut kabur 0,3 sampai 0,6 detik di setiap zoom keluar.

**Fokus lensanya sendiri.** Autofokus kamera tidak tahu objek mana yang dipilih Sinematik. Pada mikrofon hitam di depan lemari, telefoto V60 dua kali berfokus ke lemarinya, dan buram seperti itu tidak bisa dibetulkan sesudahnya. Sekarang ia diberi petak milik objeknya yang polanya paling jelas (`cariBidik` di `fokus.cpp`, `daerahObjek` di `Kamera.kt`). Yang dilakukan lensanya tercatat di catatan rekaman. Telefoto punya petaknya sendiri, yang selalu dicari di dalam pandangan telefoto walau yang tampil masih 1× (`bidikTele`). Dulu petaknya sama dengan milik lensa utama; yang polanya paling jelas di 1× sering berada di luar pandangan telefoto, sehingga telefoto berfokus ke pojok gambarnya dan mencari lagi sampai tiga kali sesudah tampil. Telefoto V60 melaporkan jarak fokus terdekat 1,5 dioptri, kira-kira 65 cm. Benda yang lebih dekat dari itu tidak bisa tajam di 3×.

**Benda yang luput.** Sesekali model jarak tidak melihat benda yang sedang difokuskan, biasanya saat gambarnya goyang. Hasil seperti itu diabaikan paling banyak dua kali berturut-turut; petanya sementara digeser mengikuti gerakan (`objekHilang`). Bagian yang tembus pandang, misalnya pucuk botol, dulu kabur dan tajam bergantian; selama objeknya diam, bagian itu baru dilepas setelah dua peta sepakat.

Uji: `python3 alat/uji_fokus.py`.

## Isi kode

- `cpp/fokus.cpp`: pelacakan gerakan dan fokus. Diuji dengan `alat/uji_fokus.py`.
- `cpp/lengkung.cpp`: selisih letak isi dua lensa. Diuji dengan `alat/uji_lengkung.py`.
- `Pengenal.kt`: menjalankan kedua model.

- `Logika.kt`: perhitungan zoom, arah, titik fokus, dan pilihan video. Diuji di `LogikaTest.kt`.
- `Lensa.kt`: mencari lensa dan membaca kemampuannya.
- `Kamera.kt`: membuka, mengganti, dan mengatur kamera.
- `Gl.kt`, `MesinGambar.kt`: filter warna di GPU untuk layar dan video.
- `Rekam.kt`: utas yang menggambar bingkai ke perekam.
- `Layar.kt`: utas yang menggambar layar Sinematik.
- `Sinematik.kt`: tepi halus dan bokeh di GPU.
- `Filter.kt`: nilai filter, sama dengan Kamera V60.
- `Penyimpanan.kt`: foto dan video ke galeri.
- `Komponen.kt`, `MainActivity.kt`: tampilan.

Model pengenal orang (`assets/orang.tflite`) berasal dari MediaPipe Selfie Segmentation (Apache 2.0), diubah dengan `alat/ubah_model.py`.

Model kedalaman (`assets/kedalaman.onnx`) adalah [Depth Anything V2](https://github.com/DepthAnything/Depth-Anything-V2) Small (Apache 2.0), dari [Depth-Anything-ONNX](https://github.com/fabio-sim/Depth-Anything-ONNX), diperkecil dan dipisah dari peta posisinya (`assets/posisi.onnx`) dengan `alat/ubah_kedalaman.py`.

Ikon dari [Lucide](https://lucide.dev) (lisensi ISC).
