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
    /** Banyaknya gambar yang boleh dipakai peredam video vivo; hanya bersama [semua]. */
    val gambar: Int = 0,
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
    SEMUA("semua sakelar mati", semua = true),
    PRATINJAU_SEMUA("jalur pratinjau, semua sakelar mati", niat = Niat.PRATINJAU, semua = true),
    PRATINJAU_SATU("jalur pratinjau, peredam satu gambar", niat = Niat.PRATINJAU, semua = true, gambar = 1);

    enum class Niat { REKAM, PRATINJAU, MANUAL }

    companion object {
        fun baca(s: String?) = entries.firstOrNull { it.name == s }
        /**
         * Yang dicoba pada lensa utama. Dua uji di V60 menunjukkan bahwa yang berpengaruh hanya tanda rekam pada alirannya; MINIMAL,
         * MANUAL, NIAT, dan SEMUA di jalur rekam selalu sama buruknya dengan LAMA. [WAJIB] selalu dicoba, sisanya bila belum ada yang bersih.
         */
        val DIUJI = listOf(LAMA, PRATINJAU, TANPA_TANDA, YUV_PRATINJAU, PRATINJAU_SEMUA, PRATINJAU_SATU)
        val WAJIB = listOf(LAMA, PRATINJAU)
    }
}

/** Beberapa petak asli dari satu gambar kamera. [ke] = urutan gambarnya menurut jam kamera; gambar yang hilang ikut dihitung. */
class Potret(val ke: Int, val terang: ByteArray)

/**
 * @param sisa perbedaan bintik dengan gambar tepat sebelumnya dibanding dengan gambar yang sudah lama lewat. 1 = tidak dicampur.
 * @param jarak perbedaannya pada tiap jarak gambar, untuk catatan: campuran mendatar sesudah beberapa gambar, isi yang bergeser terus naik.
 */
class Campuran(val sisa: Float, val bintik: Float, private val jarak: String = "") {
    val bersih get() = sisa >= BERSIH
    override fun toString() = String.format(Locale.ROOT, "beda %d%%, bintik %.1f", Math.round(sisa * 100), bintik).replace('.', ',') + (if (jarak.isEmpty()) "" else " ($jarak)")

    companion object {
        /** Tanpa campuran bintik tiap gambar tidak saling bergantung, jadi angkanya 1. Campuran ringan pun sudah menurunkannya ke 0,6. */
        const val BERSIH = 0.8f
        const val PETAK = 64
        const val BANYAK = 4
        /** Mulai jarak ini campuran gambar sebelumnya sudah hampir tidak bersisa. */
        const val JAUH = 5
        const val TERJAUH = 16
    }
}

/**
 * Apakah kamera mencampur gambar sebelumnya? HP harus diam. Isi gambarnya lalu saling menghapus, dan yang tersisa hanya bintik: pada
 * kamera yang mencampur, bintik dua gambar berurutan mirip, sedangkan yang berjarak jauh tidak. Isi yang bergeser pelan (fokus, meja yang
 * bergetar) menambah perbedaan yang terus naik menurut jaraknya; bagian itu dibuang lewat [datar]. Null bila bintiknya terlalu sedikit.
 */
fun nilaiCampuran(p: List<Potret>): Campuran? {
    val n = Campuran.PETAK; val m = Campuran.TERJAUH
    val beda = Array(Campuran.BANYAK) { DoubleArray(m + 1) }; val banyak = IntArray(m + 1)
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
        if (jarak in 1..m) { for (k in beda.indices) beda[k][jarak] += ragam(p[i].terang, p[j].terang, k); banyak[jarak]++ }
    }
    val jauh = (Campuran.JAUH..m).filter { banyak[it] >= 4 }
    if (banyak[1] < 6 || jauh.size < 4) return null
    for (b in beda) for (k in 1..m) if (banyak[k] > 0) b[k] /= banyak[k].toDouble()
    val nilai = beda.mapNotNull { b ->
        val (tetap, a, c) = datar(jauh.map { it.toDouble() }, jauh.map { b[it] })
        if (tetap <= 0.3) null else {
            val urutan = listOf(1, 2, 3, 5, 9, m).filter { banyak[it] > 0 }.joinToString(" ") { "$it:${Math.round(b[it] / tetap * 100)}" }
            Campuran(((b[1] - a - c) / tetap).toFloat().coerceIn(0f, 1.5f), Math.sqrt(tetap / 2).toFloat(), urutan)
        }
    }.sortedBy { it.sisa }
    return nilai.getOrNull(nilai.size / 2)
}

/** y = tetap + a x + b x², dengan a dan b tidak negatif. */
private fun datar(x: List<Double>, y: List<Double>): Triple<Double, Double, Double> {
    val rata = y.average()
    /** Kuadrat terkecil untuk y = tetap + sum(k_i * f_i(x)), satu atau dua suku. */
    fun cocok(vararg f: (Double) -> Double): DoubleArray? {
        val g = f.map { h -> x.map(h) }; val r = g.map { it.average() }
        fun s(i: Int, j: Int) = x.indices.sumOf { (g[i][it] - r[i]) * (g[j][it] - r[j]) }
        fun t(i: Int) = x.indices.sumOf { (g[i][it] - r[i]) * (y[it] - rata) }
        val k = if (f.size == 1) doubleArrayOf(t(0) / s(0, 0)) else {
            val d = s(0, 0) * s(1, 1) - s(0, 1) * s(0, 1)
            doubleArrayOf((t(0) * s(1, 1) - t(1) * s(0, 1)) / d, (t(1) * s(0, 0) - t(0) * s(0, 1)) / d)
        }
        if (k.any { it < 0 || it.isNaN() }) return null
        return doubleArrayOf(rata - k.indices.sumOf { k[it] * r[it] }) + k
    }
    cocok({ it }, { it * it })?.let { return Triple(it[0], it[1], it[2]) }
    cocok({ it * it })?.let { return Triple(it[0], 0.0, it[1]) }
    return Triple(rata, 0.0, 0.0)
}

/** Selisih sekecil ini di antara dua cara masih kebetulan. */
private const val SERI = 0.08f

/**
 * Yang dipakai seterusnya: yang pertama bersih. Kalau tidak ada, yang paling sedikit mencampur asal jelas lebih baik daripada susunan biasa.
 * Bila beberapa cara seri, yang disebut lebih dulu: jalur pratinjau sudah terbukti di V60 saat HP digerakkan.
 */
fun caraTerbaik(hasil: List<Pair<CaraRedam, Campuran?>>): CaraRedam {
    val semua = hasil.mapNotNull { (c, n) -> n?.let { c to it } }
    val sah = semua.filter { it.first != CaraRedam.LAMA }
    sah.firstOrNull { it.second.bersih }?.let { return it.first }
    val biasa = semua.filter { it.first == CaraRedam.LAMA || it.first == CaraRedam.BAKU }.maxOfOrNull { it.second.sisa } ?: 0f
    val terbaik = sah.maxOfOrNull { it.second.sisa } ?: return CaraRedam.BAKU
    if (terbaik < biasa + SERI) return CaraRedam.BAKU
    return sah.filter { it.second.sisa >= maxOf(terbaik - SERI, biasa + 0.05f) }.minBy { it.first.ordinal }.first
}

/**
 * Cara untuk lensa selain lensa utama. Jalur yang berbeda mengatur pajanan dengan cara yang berbeda: di V60 jalur rekam berhenti di
 * 1/100 detik, jalur pratinjau sampai 1/30. Kalau lensa utama memakai yang satu dan telefoto yang lain, gambar 3x menjadi jauh lebih gelap.
 * Karena itu telefoto dan kamera depan selalu memakai cara lensa utama. Lensa 0,6x mengatur pajanannya sama di semua jalur, jadi ia
 * boleh memakai yang lain bila cara lensa utama jelas lebih banyak mencampur atau meredam di sana.
 */
fun caraSerasi(utama: CaraRedam, hasil: List<Pair<CaraRedam, Campuran?>>): CaraRedam {
    val milik = hasil.firstOrNull { it.first == utama }?.second ?: return if (hasil.all { it.second == null }) utama else caraTerbaik(hasil)
    val baik = hasil.mapNotNull { it.second }.maxBy { it.sisa }
    return if (milik.sisa >= baik.sisa - 0.08f && milik.bintik >= baik.bintik * 0.5f) utama else caraTerbaik(hasil)
}

/** Terang rata-rata petaknya, 0..255. */
fun terangPotret(p: List<Potret>): Float { var s = 0L; var n = 0L; for (x in p) { for (b in x.terang) s += b.toInt() and 255; n += x.terang.size }; return if (n == 0L) 0f else s.toFloat() / n }
