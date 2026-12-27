package id.tjktskamuda.kamerav60pro

import java.nio.ByteBuffer

/**
 * Seberapa tajam objek dan latarnya menurut gambar kecil dari GPU. Tiap petak berisi beda terang terbesar antara dua titik yang berdekatan
 * (merah) dan yang agak berjauhan (hijau). Pada tepi yang tajam keduanya hampir sama besar; makin kabur tepinya, makin kecil yang pertama.
 * Di video 7.6 sampai 7.8 nilainya 0,65 sampai 0,80 bila lensanya berfokus tepat dan 0,44 sampai 0,53 bila meleset, juga di tempat redup.
 *
 * Yang dinilai hanya kotak kecil di bagian objek yang dibidik lensanya. Dulu daerahnya sepertiga lebar gambar, sehingga meja di sekitar kotaknya ikut
 * dinilai; meja itu justru makin tajam saat fokusnya meleset ke belakang, dan kesalahannya tidak terlihat (video 7.8).
 */
class Ketajaman {
    /** -1 bila tidak cukup banyak tepi yang jelas untuk dinilai. */
    var objek = -1f
        private set
    var latar = -1f
        private set
    private val banyak = Array(2) { IntArray(256) }
    private val lapis = ByteArray(L * T)
    private val nisbah = FloatArray(L * T)

    /** [peta] = peta fokus bingkai yang sama ([lebar] x [tinggi], dua bita tiap titik, 128 = tajam); ([x], [y]) = bagian objek yang dibidik lensanya. */
    fun ukur(petak: ByteBuffer, peta: ByteBuffer, lebar: Int, tinggi: Int, x: Float, y: Float) {
        banyak[0].fill(0); banyak[1].fill(0)
        val jumlah = IntArray(2)
        for (j in 0 until T) for (i in 0 until L) {
            val u = (i + 0.5f) / L; val v = (j + 0.5f) / T
            val kabur = kotlin.math.abs((peta.get(2 * ((v * tinggi).toInt() * lebar + (u * lebar).toInt())).toInt() and 255) - 128)
            val dx = kotlin.math.abs(u - x); val dy = kotlin.math.abs(v - y) * T / L
            val milik = if (kabur < 20 && dx < DEKAT && dy < DEKAT) 0 else if (kabur > 70) 1 else -1
            lapis[j * L + i] = milik.toByte()
            if (milik >= 0) { banyak[milik][petak.get((j * L + i) * 4 + 1).toInt() and 255]++; jumlah[milik]++ }
        }
        objek = nilai(petak, 0, jumlah[0]); latar = nilai(petak, 1, jumlah[1])
    }

    /** Nilai tengah pada tepi-tepi yang paling jelas saja; permukaan yang polos tidak menunjukkan apa-apa. */
    private fun nilai(petak: ByteBuffer, milik: Int, jumlah: Int): Float {
        if (jumlah < SEDIKIT) return -1f
        var batas = 255; var n = banyak[milik][255]
        while (batas > 0 && n < jumlah * 0.15f) n += banyak[milik][--batas]
        if (batas < TEPI) return -1f
        n = 0
        for (i in 0 until L * T) if (lapis[i].toInt() == milik) {
            val kasar = petak.get(i * 4 + 1).toInt() and 255
            if (kasar >= batas) nisbah[n++] = (petak.get(i * 4).toInt() and 255) / kasar.toFloat()
        }
        nisbah.sort(0, n)
        return nisbah[n / 2]
    }

    companion object {
        const val L = 48
        const val T = 85
        /** Pengali beda terangnya, supaya tepi yang lemah pun masih terbaca dalam satu bita. */
        const val KUAT = 1.5f
        private const val SEDIKIT = 30
        /** Setengah sisi kotak yang dinilai, dibanding lebar gambar; sedikit lebih luas daripada daerah fokus lensanya. */
        private const val DEKAT = 0.12f
        private const val TEPI = 36
    }
}

/**
 * Mengatur fokus lensa selama Sinematik, dengan objek berupa benda. Fokus otomatis V60 yang terus berjalan ("terus") paling teliti, tetapi
 * tidak bisa dibiarkan sendiri: ia kadang melompat ke latarnya, lalu merasa sudah tajam di sana (28 detik di video 7.6). Perintah kunci tidak
 * menolong: V60 melaporkan fokusnya terkunci, tetapi lensanya tetap melompat ke latar di tengah kunci, dan kotak di video 7.8 kabur 10 detik.
 *
 * Yang terbukti di video 7.8 saat layarnya diketuk: fokus sekali jalan langsung kena dalam 0,1 detik, lensanya diam selama cara itu dipakai,
 * dan begitu dikembalikan ke "terus" fokusnya dihaluskan seketika. Maka urutannya:
 * 1. "terus" berjalan di daerah bendanya sampai ketajaman yang diukur aplikasi sendiri ([Ketajaman]) baik;
 * 2. kameranya dipindah ke cara sekali jalan tanpa disuruh mencari, sehingga lensanya berhenti di tempat itu;
 * 3. bila tajamnya turun, "terus" dijalankan lagi sebentar; bila bendanya tetap kabur, lensanya disuruh mencari sekali di bendanya.
 *
 * Hanya menghitung; yang mengirim perintahnya [Kamera]. Semua waktu dalam milidetik.
 */
class PengaturFokus(private val catat: (String) -> Unit = {}) {
    /** TAHAN = lensanya diam di tempatnya; CARI = cari sekali di bendanya; TERUS = fokus otomatis yang terus berjalan. */
    enum class Perintah { TIDAK, TAHAN, CARI, TERUS }
    private enum class Tahap { TERUS, MENCARI, MENAHAN }

    private var tahap = Tahap.TERUS
    private var sejak = 0L
    /** Benda yang sedang dipegang. [BELUM] = baru diketuk, nomornya menyusul. */
    private var nomor = 0
    private var sejakObjek = 0L
    private var lainSejak = 0L
    private var sejakDiam = 0L
    private var lamaTurun = 0L
    private var lamaKabur = 0L
    private var terbaik = 0f
    /** Tajamnya saat ditahan terakhir dilepas, atau sebelum dicari; -1 = tidak ada yang dibandingkan. */
    private var sebelum = -1f
    private var cobaan = 0
    private var bolehCari = 0L
    private var bolehTahan = 0L
    private var bolehLepas = 0L
    private var istirahatCari = JEDA
    private var istirahatLepas = JEDA
    /** Berapa kali lensanya ternyata bergerak saat diminta diam; tiga kali berturut-turut berarti cara itu tidak bisa dipakai di HP ini. */
    private var gagalTahan = 0
    private var gagalCari = 0
    private var sudahMulai = false
    private var laluT = 0L
    private val pelepasan = ArrayDeque<Long>()
    private val waktu = LongArray(48)
    private val isi = FloatArray(48)
    private var banyak = 0
    private var sampelLalu = 0L
    private var latarKini = -1f

    /** Kameranya harus memakai fokus sekali jalan, bukan yang terus berjalan. Selama itu daerahnya juga tidak diubah. */
    val sekaliJalan get() = tahap != Tahap.TERUS
    /** Seberapa kecil daerah fokusnya dibanding biasanya: percobaan kedua lebih teliti. */
    val sempit get() = if (cobaan >= 2) 0.6f else 1f

    fun ulang() {
        tahap = Tahap.TERUS; laluT = 0; bolehCari = 0; bolehTahan = 0; pelepasan.clear()
        kosongkan(0)
    }

    private fun kosongkan(t: Long) {
        nomor = 0; sejakObjek = t; lainSejak = 0; sejakDiam = 0; lamaTurun = 0; lamaKabur = 0; terbaik = 0f; sebelum = -1f; cobaan = 0; banyak = 0
        bolehLepas = 0; istirahatCari = JEDA; istirahatLepas = JEDA
    }

    /** Pengguna mengetuk objeknya, dan perintah carinya sudah dikirim. */
    fun diketuk(t: Long) {
        ulang(); ke(Tahap.MENCARI, t); nomor = BELUM; sejakObjek = t; cobaan = 1; sudahMulai = false; laluT = t
        catat("fokus dicari di ketukan")
    }

    /**
     * Laporan tiap gambar kamera. [af] = CONTROL_AF_STATE, [objek] = nomor benda yang dipegang (0 = tidak ada, atau orang), [tajam] dan
     * [latar] = [Ketajaman] yang diukur pada [sampel], [tenang] = zoomnya sedang tidak berubah, [asing] = bagian gambar yang belum pernah
     * dilihat, [diam] = sudah berapa lama lensanya tidak bergeser. Keadaan yang dilaporkan kameranya tidak cukup: di detik 38 log 7.9 ia sudah
     * "tajam" selagi lensanya masih bergeser dari 1,9 ke 1,5 dpt, dan yang ditahan tajam di tengah jalan itu.
     */
    fun lapor(t: Long, af: Int, objek: Int, tajam: Float, latar: Float, sampel: Long, tenang: Boolean, asing: Float = 0f, diam: Long = 1000L): Perintah {
        val dt = if (laluT == 0L) 0L else (t - laluT).coerceIn(0, 200)
        laluT = t
        if (!tenang) { banyak = 0; terbaik = 0f; lamaTurun = 0; lamaKabur = 0 } // zoom digital mengubah tajamnya tepi
        else if (sampel != sampelLalu && tajam >= 0) { val i = banyak++ % waktu.size; waktu[i] = t; isi[i] = tajam }
        sampelLalu = sampel; latarKini = latar

        if (nomor == BELUM && objek != 0) { nomor = objek; lainSejak = 0L }
        if (tahap == Tahap.TERUS) { if (objek != nomor && !(nomor == BELUM && t - sejakObjek < 2500)) kosongkan(t).also { nomor = objek } }
        else if (objek == nomor) lainSejak = 0L else if (lainSejak == 0L) lainSejak = t
        sejakDiam = if (af == MENCARI_SENDIRI || af == MENCARI_DISURUH) 0L else if (sejakDiam == 0L) t else sejakDiam

        val kini = pucuk(t)
        lamaKabur = if (kini >= 0 && kini < KABUR) lamaKabur + dt else 0
        if (tahap != Tahap.TERUS) {
            // HP diarahkan ke tempat lain: fokus otomatisnya harus bebas sejak awal, bukan menunggu objek barunya dikenali
            val sebab = if (asing > 0.5f) "pemandangannya berganti" else if (lainSejak != 0L && t - lainSejak >= (if (objek == 0) 1200 else 400)) "objeknya berganti" else null
            if (sebab != null) { terus(t, sebab); kosongkan(t); return Perintah.TERUS }
        }
        when (tahap) {
            Tahap.TERUS -> {
                val pegang = t - sejakObjek
                if (nomor <= 0 || !tenang || asing > 0.3f || pegang < 700 || t - sejak < 500 || kini < 0) return Perintah.TIDAK
                if (lamaKabur >= 400 && t >= bolehCari && gagalCari < 2) {
                    catat("fokus dicari di bendanya, tajam %.2f latar %.2f".format(java.util.Locale.ROOT, kini, latar))
                    ke(Tahap.MENCARI, t); sudahMulai = false; cobaan++; sebelum = kini
                    return Perintah.CARI
                }
                if (kini >= CUKUP && t >= bolehTahan && gagalTahan < 3 && sejakDiam != 0L && t - sejakDiam >= 400 && diam >= 350) {
                    // Menjalankan "terus" tidak menambah tajamnya: memang segitu, jadi berikutnya jangan terlalu cepat dilepas
                    istirahatLepas = if (sebelum >= 0 && kini < sebelum * 1.06f) minOf(istirahatLepas * 2, 30_000L) else JEDA
                    istirahatCari = JEDA; cobaan = 0; bolehLepas = t + istirahatLepas; terbaik = kini; lamaTurun = 0
                    ke(Tahap.MENAHAN, t); catat("fokus ditahan, tajam %.2f".format(java.util.Locale.ROOT, kini))
                    return Perintah.TAHAN
                }
            }
            Tahap.MENCARI -> {
                // Laporan yang datang pertama masih tentang gambar sebelum perintahnya
                if (af != TERKUNCI && af != TERKUNCI_KABUR && af != TAJAM) sudahMulai = true
                val selesai = (af == TERKUNCI || af == TERKUNCI_KABUR) && (sudahMulai || t - sejak > 1200)
                if (selesai) gagalCari = 0 else if (t - sejak > 3000) gagalCari++ else return Perintah.TIDAK
                // Satu kali lagi dengan daerah yang lebih kecil; sesudah itu makin jarang, misalnya karena objeknya lebih dekat daripada jangkauan lensanya
                if (cobaan >= 2) { bolehCari = t + istirahatCari * 6; istirahatCari = minOf(istirahatCari * 2, 20_000L); cobaan = 0 }
                terus(t, if (selesai) "pencariannya selesai" else "pencariannya tidak selesai (keadaan $af)")
                return Perintah.TERUS
            }
            Tahap.MENAHAN -> {
                if (kini < 0) return Perintah.TIDAK
                if (kini > terbaik) terbaik = kini else terbaik -= dt * 0.000008f
                lamaTurun = if (kini < terbaik * TURUN) lamaTurun + dt else 0
                if (lamaTurun < 250 || t < bolehLepas && kini >= KABUR) return Perintah.TIDAK
                if (t - lamaTurun - sejak < 700) { gagalTahan++; if (gagalTahan == 3) catat("lensanya tidak mau diam, fokusnya tidak ditahan lagi") } else gagalTahan = 0
                while (pelepasan.isNotEmpty() && t - pelepasan.first() > 9000) pelepasan.removeFirst()
                pelepasan.addLast(t)
                // Benda yang terus maju mundur lebih baik dikejar daripada dibetulkan sedikit-sedikit
                if (pelepasan.size >= 3) { bolehTahan = t + 8000; pelepasan.clear() }
                sebelum = kini
                terus(t, "tajamnya turun dari %.2f menjadi %.2f".format(java.util.Locale.ROOT, terbaik, kini))
                return Perintah.TERUS
            }
        }
        return Perintah.TIDAK
    }

    private fun ke(x: Tahap, t: Long) { tahap = x; sejak = t }

    private fun terus(t: Long, sebab: String) {
        catat("fokus terus berjalan lagi, $sebab")
        ke(Tahap.TERUS, t); banyak = 0; lamaKabur = 0; lamaTurun = 0; sejakDiam = 0; lainSejak = 0
    }

    /** Nilai yang dicapai seperempat gambar tertajam belakangan ini: gambar yang kabur karena tangannya bergerak tidak ikut dinilai. -1 = belum cukup. */
    private fun pucuk(t: Long): Float {
        var n = 0
        for (i in 0 until minOf(banyak, waktu.size)) if (t - waktu[i] <= 600) urut[n++] = isi[i]
        if (n < 6) return -1f
        urut.sort(0, n)
        return urut[n * 3 / 4]
    }
    private val urut = FloatArray(48)

    /** Untuk catatan rekaman. */
    fun ringkas(t: Long): String = "tajam objek %.2f latar %.2f, %s".format(java.util.Locale.ROOT, pucuk(t), latarKini, tahap.name.lowercase())

    private companion object {
        const val BELUM = -1
        const val JEDA = 1500L
        const val MENCARI_SENDIRI = 1; const val TAJAM = 2; const val MENCARI_DISURUH = 3; const val TERKUNCI = 4; const val TERKUNCI_KABUR = 5
        /** Di bawah ini lensanya meleset; lihat [Ketajaman]. */
        const val KABUR = 0.54f
        /** Mulai dari sini lensanya boleh ditahan di tempatnya. */
        const val CUKUP = 0.62f
        /** Turun sejauh ini dari yang terbaik berarti fokusnya sudah bergeser. */
        const val TURUN = 0.86f
    }
}
