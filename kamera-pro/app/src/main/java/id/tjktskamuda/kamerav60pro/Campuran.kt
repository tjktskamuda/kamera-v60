package id.tjktskamuda.kamerav60pro

import java.util.Locale

/**
 * Cara meminta kamera tidak mencampur gambar-gambar sebelumnya. Di V60 lensa utama tetap mencampurnya di tempat redup walau
 * NOISE_REDUCTION_MODE_OFF sudah diminta dan dilaporkan aktif: bendanya tampak ganda saat HP bergerak. Lensa telefoto menurut.
 * Mana yang berhasil hanya bisa diketahui di HP itu sendiri, lihat uji bayangan di Pengaturan.
 */
enum class CaraRedam(
    val label: String,
    /** Penstabil bawaan dan sakelar pembuat chip yang dikenal ikut dimatikan. */
    val sakelar: Boolean = true,
    val minimal: Boolean = false,
    val niat: Niat = Niat.REKAM,
    /** Aliran 16:9 biasa, bukan 4:3 yang lebih luas. */
    val biasa: Boolean = false,
    val yuv: Boolean = false,
    /** Semua sakelar pembuat chip yang namanya berhubungan dengan peredam atau mode malam. */
    val semua: Boolean = false,
    /** Aliran ditandai untuk perekam video; null = menurut [niat]. */
    val tanda: Boolean? = null,
) {
    LAMA("seperti 5.8", sakelar = false),
    BAKU("sakelar mati"),
    PRATINJAU("jalur pratinjau", niat = Niat.PRATINJAU),
    TANPA_TANDA("tanpa tanda rekam", tanda = false),
    NIAT("permintaan pratinjau, tanda rekam", niat = Niat.PRATINJAU, tanda = true),
    MINIMAL("peredam minimal", minimal = true),
    MANUAL("jalur manual", niat = Niat.MANUAL),
    DATAR("aliran 16:9", biasa = true),
    YUV("aliran YUV", yuv = true),
    YUV_PRATINJAU("aliran YUV, jalur pratinjau", yuv = true, niat = Niat.PRATINJAU),
    SEMUA("semua sakelar mati", semua = true);

    enum class Niat { REKAM, PRATINJAU, MANUAL }

    companion object {
        fun baca(s: String?) = entries.firstOrNull { it.name == s }
        /** Selalu dicoba pada lensa utama, supaya diketahui bagian mana dari susunannya yang berpengaruh. Sisanya hanya bila belum ada yang bersih. */
        val POKOK = listOf(LAMA, BAKU, PRATINJAU, TANPA_TANDA, NIAT)
    }
}

/** Beberapa petak asli dari satu gambar kamera. [ke] = urutan gambarnya menurut jam kamera; gambar yang hilang ikut dihitung. */
class Potret(val ke: Int, val terang: ByteArray)

/** @param sisa perbedaan bintik dengan gambar tepat sebelumnya dibanding dengan gambar yang sudah lama lewat. 1 = tidak dicampur. */
class Campuran(val sisa: Float, val bintik: Float) {
    val bersih get() = sisa >= BERSIH
    override fun toString() = String.format(Locale.ROOT, "beda %d%%, bintik %.1f", Math.round(sisa * 100), bintik).replace('.', ',')

    companion object {
        /** Tanpa campuran bintik tiap gambar tidak saling bergantung, jadi angkanya 1. Campuran ringan pun sudah menurunkannya ke 0,6. */
        const val BERSIH = 0.8f
        const val PETAK = 64
        const val BANYAK = 4
    }
}

/**
 * Apakah kamera mencampur gambar sebelumnya? HP harus diam. Isi gambarnya lalu saling menghapus, dan yang tersisa hanya bintik: pada
 * kamera yang mencampur, bintik dua gambar berurutan mirip, sedangkan yang berjarak delapan gambar tidak. Null bila bintiknya terlalu
 * sedikit untuk dinilai.
 */
fun nilaiCampuran(p: List<Potret>): Campuran? {
    val n = Campuran.PETAK
    val dekat = DoubleArray(Campuran.BANYAK); val jauh = DoubleArray(Campuran.BANYAK)
    var nDekat = 0; var nJauh = 0
    val e = FloatArray(n * n); val baris = FloatArray(n); val kolom = FloatArray(n)
    /** Ragam selisih dua petak. Perubahan terang dan garis kedip lampu dibuang. */
    fun ragam(a: ByteArray, b: ByteArray, petak: Int): Double {
        baris.fill(0f); kolom.fill(0f)
        var semua = 0f
        for (y in 0 until n) for (x in 0 until n) {
            val i = y * n + x
            val d = ((a[petak * n * n + i].toInt() and 255) - (b[petak * n * n + i].toInt() and 255)).toFloat()
            e[i] = d; baris[y] += d / n; kolom[x] += d / n; semua += d / (n * n)
        }
        var s = 0.0
        for (y in 0 until n) for (x in 0 until n) { val d = e[y * n + x] - baris[y] - kolom[x] + semua; s += d * d }
        return s / ((n - 1) * (n - 1))
    }
    for (i in p.indices) for (j in i + 1 until p.size) {
        val jarak = p[j].ke - p[i].ke
        if (jarak == 1) { for (k in dekat.indices) dekat[k] += ragam(p[i].terang, p[j].terang, k); nDekat++ }
        else if (jarak in 8..10) { for (k in jauh.indices) jauh[k] += ragam(p[i].terang, p[j].terang, k); nJauh++ }
    }
    if (nDekat < 6 || nJauh < 6) return null
    val sah = dekat.indices.filter { jauh[it] / nJauh > 0.3 }.sortedBy { dekat[it] / jauh[it] }
    if (sah.isEmpty()) return null
    val k = sah[sah.size / 2]
    return Campuran((dekat[k] / nDekat / (jauh[k] / nJauh)).toFloat(), Math.sqrt(jauh[k] / nJauh / 2).toFloat())
}

/** Yang dipakai seterusnya: yang pertama bersih; kalau tidak ada, yang paling sedikit mencampur asal selisihnya berarti. */
fun caraTerbaik(hasil: List<Pair<CaraRedam, Campuran?>>): CaraRedam {
    val sah = hasil.mapNotNull { (c, n) -> n?.let { c to it } }.filter { it.first != CaraRedam.LAMA }
    sah.firstOrNull { it.second.bersih }?.let { return it.first }
    val baku = sah.firstOrNull { it.first == CaraRedam.BAKU }?.second?.sisa ?: 0f
    return sah.maxByOrNull { it.second.sisa }?.takeIf { it.second.sisa > baku + 0.1f }?.first ?: CaraRedam.BAKU
}

/**
 * Cara untuk lensa selain lensa utama. Jalur yang berbeda mengatur pajanan dengan cara yang berbeda: di V60 jalur rekam berhenti di
 * 1/100 detik, jalur pratinjau sampai 1/30. Kalau lensa utama memakai yang satu dan telefoto yang lain, gambar 3x menjadi jauh lebih gelap.
 * Jadi cara lensa utama dipakai juga di sini, kecuali di lensa ini jelas lebih banyak mencampur atau meredam.
 */
fun caraSerasi(utama: CaraRedam, hasil: List<Pair<CaraRedam, Campuran?>>): CaraRedam {
    val milik = hasil.firstOrNull { it.first == utama }?.second ?: return if (hasil.all { it.second == null }) utama else caraTerbaik(hasil)
    val baik = hasil.mapNotNull { it.second }.maxBy { it.sisa }
    return if (milik.sisa >= baik.sisa - 0.08f && milik.bintik >= baik.bintik * 0.5f) utama else caraTerbaik(hasil)
}

/** Terang rata-rata petaknya, 0..255. */
fun terangPotret(p: List<Potret>): Float { var s = 0L; var n = 0L; for (x in p) { for (b in x.terang) s += b.toInt() and 255; n += x.terang.size }; return if (n == 0L) 0f else s.toFloat() / n }
