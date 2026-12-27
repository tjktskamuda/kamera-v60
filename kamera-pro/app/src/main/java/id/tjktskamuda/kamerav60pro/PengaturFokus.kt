package id.tjktskamuda.kamerav60pro

import java.nio.ByteBuffer

/**
 * Seberapa tajam objek dan latarnya menurut gambar kecil dari GPU. Tiap petak berisi beda terang terbesar antara dua titik yang berdekatan
 * (merah) dan yang agak berjauhan (hijau). Pada tepi yang tajam keduanya hampir sama besar; makin kabur tepinya, makin kecil yang pertama.
 * Di video 7.6 dan 7.7 nilainya 0,65 sampai 0,80 bila lensanya berfokus tepat dan 0,44 sampai 0,50 bila meleset, juga di tempat redup.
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
            val dx = u - x; val dy = (v - y) * T / L
            val milik = if (kabur < 20 && dx * dx + dy * dy < 0.09f) 0 else if (kabur > 70) 1 else -1
            lapis[j * L + i] = milik.toByte()
            if (milik >= 0) { banyak[milik][petak.get((j * L + i) * 4 + 1).toInt() and 255]++; jumlah[milik]++ }
        }
        objek = nilai(petak, 0, jumlah[0]); latar = nilai(petak, 1, jumlah[1])
    }

    /** Nilai tengah pada tepi-tepi yang paling jelas saja; permukaan yang polos tidak menunjukkan apa-apa. */
    private fun nilai(petak: ByteBuffer, milik: Int, jumlah: Int): Float {
        if (jumlah < SEDIKIT) return -1f
        var batas = 255; var n = banyak[milik][255]
        while (batas > 0 && n < jumlah * 0.08f) n += banyak[milik][--batas]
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
        private const val SEDIKIT = 100
        private const val TEPI = 36
    }
}

/**
 * Mengatur fokus lensa selama Sinematik. Fokus otomatis kameranya punya dua kelemahan yang terlihat di video: sesudah tajam ia sesekali
 * mencari lagi tanpa perlu, sehingga gambarnya kabur setengah detik (dua kali di video 7.7); dan bila sempat berfokus ke latarnya, ia
 * merasa sudah tajam dan tetap di sana (28 detik di video 7.6). Karena itu fokusnya dikunci begitu objeknya tajam, dilepas begitu objeknya
 * berganti atau mulai kabur, dan disuruh mencari di objeknya bila objeknya kabur padahal kameranya merasa sudah selesai.
 *
 * Hanya menghitung; yang mengirim perintahnya [Kamera]. Semua waktu dalam milidetik.
 */
class PengaturFokus(private val catat: (String) -> Unit = {}) {
    /** KUNCI dan LEPAS = tahan atau lepaskan fokus otomatis yang sedang berjalan; CARI = cari sekali di objeknya lalu diam; TERUS = kembali ke fokus otomatis. */
    enum class Perintah { TIDAK, KUNCI, LEPAS, CARI, TERUS }
    private enum class Tahap { BEBAS, MENGUNCI, TERKUNCI, MENCARI, MENILAI }

    private var tahap = Tahap.BEBAS
    private var sejak = 0L
    private var nomor = 0
    private var sejakObjek = 0L
    private var lainSejak = 0L
    private var sejakTajam = 0L
    private var sejakDiam = 0L
    private var lamaKabur = 0L
    private var lamaTurun = 0L
    private var terbaik = 0f
    private var sebelum = 0f
    private var cobaan = 0
    private var bolehCari = 0L
    private var gagalKunci = 0
    private var sudahMulai = false
    private var istirahat = 15_000L
    private var laluT = 0L
    /** Fokusnya ditahan dengan CARI, bukan dengan KUNCI. */
    private var sekali = false
    private val waktu = LongArray(48)
    private val isi = FloatArray(48)
    private val isiLatar = FloatArray(48)
    private var banyak = 0
    private var sampelLalu = 0L

    /** Fokusnya sedang ditahan atau sedang dicari atas perintah pengatur ini, jadi daerahnya tidak boleh diubah. */
    val menahan get() = tahap != Tahap.BEBAS
    /** Kameranya harus memakai fokus sekali jalan, bukan yang terus-menerus. */
    val sekaliJalan get() = sekali
    /** Seberapa kecil daerah fokusnya dibanding biasanya: percobaan kedua lebih teliti. */
    val sempit get() = if (cobaan >= 2) 0.6f else 1f

    fun ulang() { tahap = Tahap.BEBAS; nomor = 0; sejakObjek = 0; lainSejak = 0; sejakTajam = 0; sejakDiam = 0; lamaKabur = 0; lamaTurun = 0; cobaan = 0; sekali = false; banyak = 0; laluT = 0; bolehCari = 0 }

    /**
     * Laporan tiap gambar kamera. [af] = CONTROL_AF_STATE, [objek] = nomor benda yang dipegang (0 = tidak ada), [tajam] dan [latar] =
     * [Ketajaman] yang diukur pada [sampel], [tenang] = zoomnya sedang tidak berubah, [asing] = bagian gambar yang belum pernah dilihat.
     */
    fun lapor(t: Long, af: Int, objek: Int, tajam: Float, latar: Float, sampel: Long, tenang: Boolean, asing: Float = 0f): Perintah {
        val dt = if (laluT == 0L) 0L else (t - laluT).coerceIn(0, 200)
        laluT = t
        if (!tenang) { banyak = 0; terbaik = 0f; lamaKabur = 0; lamaTurun = 0 } // zoom digital mengubah tajamnya tepi
        else if (sampel != sampelLalu && tajam >= 0) { val i = banyak++ % waktu.size; waktu[i] = t; isi[i] = tajam; isiLatar[i] = latar }
        sampelLalu = sampel

        if (tahap == Tahap.BEBAS) { if (objek != nomor) { nomor = objek; sejakObjek = t; cobaan = 0; banyak = 0; lamaKabur = 0 } }
        else if (objek == nomor) lainSejak = 0L else if (lainSejak == 0L) lainSejak = t
        sejakTajam = if (af != TAJAM) 0L else if (sejakTajam == 0L) t else sejakTajam
        sejakDiam = if (af == MENCARI_SENDIRI || af == MENCARI_DISURUH) 0L else if (sejakDiam == 0L) t else sejakDiam

        val kini = pucuk(t, isi)
        val kabur = kini >= 0 && (kini < KABUR || kini < AGAK_KABUR && pucuk(t, isiLatar) > kini + 0.15f)
        lamaKabur = if (kabur) lamaKabur + dt else 0
        when (tahap) {
            Tahap.BEBAS -> {
                if (nomor == 0 || !tenang || sejakDiam == 0L) return Perintah.TIDAK
                val pegang = t - sejakObjek
                if (lamaKabur >= 500 && pegang >= 700 && t - sejakDiam >= 500 && t >= bolehCari) return cari(t, kini)
                if (gagalKunci < 2 && kini >= CUKUP && pegang >= 1000 && sejakTajam != 0L && t - sejakTajam >= 500) {
                    ke(Tahap.MENGUNCI, t); sekali = false
                    return Perintah.KUNCI
                }
            }
            Tahap.MENGUNCI -> {
                if (af == TERKUNCI) { ke(Tahap.TERKUNCI, t); terbaik = kini; lamaTurun = 0; catat("fokus dikunci, tajam %.2f".format(java.util.Locale.ROOT, kini)) }
                else if (af == MENCARI_DISURUH || af == TERKUNCI_KABUR || t - sejak > 1000) {
                    gagalKunci++
                    catat("fokus tidak mau dikunci (keadaan $af)")
                    return lepas(t)
                }
            }
            Tahap.TERKUNCI -> {
                // HP diarahkan ke tempat lain: fokus otomatisnya harus bebas sejak awal, bukan menunggu objek barunya dikenali
                if (asing > 0.5f) { catat("fokus dilepas, pemandangannya berganti"); return lepas(t) }
                if (lainSejak != 0L && t - lainSejak >= (if (objek == 0) 1200 else 400)) { catat("fokus dilepas, objeknya berganti"); return lepas(t) }
                if (af != TERKUNCI && af != TERKUNCI_KABUR && t - sejak > 500) { catat("kunci fokusnya hilang (keadaan $af)"); return lepas(t) }
                if (kini < 0) return Perintah.TIDAK
                if (terbaik == 0f || kini > terbaik) terbaik = kini else terbaik -= dt * 0.000004f
                lamaTurun = if (kini < terbaik * 0.8f) lamaTurun + dt else 0
                if (lamaKabur >= 500 && t >= bolehCari) return cari(t, kini)
                if (lamaTurun >= 700) { catat("fokus dilepas, objeknya mulai kabur: %.2f dari %.2f".format(java.util.Locale.ROOT, kini, terbaik)); return lepas(t) }
            }
            Tahap.MENCARI -> {
                // Laporan yang datang pertama masih tentang gambar sebelum perintahnya
                if (af != TERKUNCI && af != TERKUNCI_KABUR && af != TAJAM) sudahMulai = true
                val selesai = af == TERKUNCI || af == TERKUNCI_KABUR
                if (selesai && (sudahMulai || t - sejak > 1200) || t - sejak > 3000) { ke(Tahap.MENILAI, t); banyak = 0 }
            }
            Tahap.MENILAI -> {
                if (lainSejak != 0L && t - lainSejak >= 400) return lepas(t)
                if (t - sejak < 700) return Perintah.TIDAK
                val hasil = "fokus dicari di objeknya, tajam %.2f menjadi %.2f".format(java.util.Locale.ROOT, sebelum, kini)
                bolehCari = t + 4000
                if (kini >= CUKUP || kini > sebelum + 0.1f) { catat(hasil); istirahat = 15_000L; ke(Tahap.TERKUNCI, t); terbaik = kini; lamaTurun = 0; lamaKabur = 0; cobaan = 0; return Perintah.TIDAK }
                if (cobaan < 2) { catat("$hasil, dicoba lagi"); return cari(t, kini) }
                catat("$hasil, dibiarkan")
                bolehCari = t + istirahat // misalnya objeknya lebih dekat daripada yang bisa dijangkau lensanya
                istirahat = minOf(istirahat * 2, 120_000L)
                return lepas(t)
            }
        }
        return Perintah.TIDAK
    }

    private fun ke(x: Tahap, t: Long) { tahap = x; sejak = t; if (x == Tahap.MENGUNCI || x == Tahap.MENCARI) lainSejak = 0L }

    private fun cari(t: Long, kini: Float): Perintah {
        ke(Tahap.MENCARI, t); sudahMulai = false; cobaan++; sebelum = kini; sekali = true; lamaKabur = 0
        return Perintah.CARI
    }

    private fun lepas(t: Long): Perintah {
        val p = if (sekali) Perintah.TERUS else Perintah.LEPAS
        ke(Tahap.BEBAS, t); sekali = false; nomor = 0; sejakObjek = t; cobaan = 0; banyak = 0; lamaKabur = 0; sejakTajam = 0; lainSejak = 0
        return p
    }

    /** Nilai yang dicapai seperlima gambar tertajam dalam sedetik terakhir: gambar yang kabur karena tangannya bergerak tidak ikut dinilai. -1 = belum cukup. */
    private fun pucuk(t: Long, dari: FloatArray): Float {
        var n = 0
        for (i in 0 until minOf(banyak, waktu.size)) if (t - waktu[i] <= 1000) urut[n++] = dari[i]
        if (n < 8) return -1f
        urut.sort(0, n)
        return urut[n * 4 / 5]
    }
    private val urut = FloatArray(48)

    /** Untuk catatan rekaman. */
    fun ringkas(t: Long): String = "tajam objek %.2f latar %.2f, %s".format(java.util.Locale.ROOT, pucuk(t, isi), pucuk(t, isiLatar), tahap.name.lowercase())

    private companion object {
        const val MENCARI_SENDIRI = 1; const val TAJAM = 2; const val MENCARI_DISURUH = 3; const val TERKUNCI = 4; const val TERKUNCI_KABUR = 5
        const val KABUR = 0.5f; const val AGAK_KABUR = 0.6f; const val CUKUP = 0.62f
    }
}
