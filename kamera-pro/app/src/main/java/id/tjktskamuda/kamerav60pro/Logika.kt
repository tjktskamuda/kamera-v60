package id.tjktskamuda.kamerav60pro

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Logika murni tanpa kelas Android, supaya bisa diuji otomatis. */

/** [dasar] adalah angka zoom yang ditampilkan saat lensa ini dipakai tanpa zoom digital. */
enum class Peran(val nama: String, val label: String, val dasar: Float) {
    ULTRA("Ultra-wide", "0,6", 0.6f),
    UTAMA("Utama", "1", 1f),
    TELE("Telefoto", "3", 3f),
    DEPAN("Depan", "1", 1f),
}

private const val DIAGONAL_35MM = 43.27f

fun fokusSetara(fokusMm: Float?, lebarMm: Float?, tinggiMm: Float?): Float? {
    if (fokusMm == null || lebarMm == null || tinggiMm == null) return null
    val diagonal = hypot(lebarMm, tinggiMm)
    if (fokusMm <= 0f || diagonal <= 0f) return null
    return fokusMm * DIAGONAL_35MM / diagonal
}

fun peranBelakang(setara: Float?): Peran = when {
    setara == null -> Peran.UTAMA
    setara < 19.5f -> Peran.ULTRA
    setara < 45f -> Peran.UTAMA
    else -> Peran.TELE
}

// ---- Zoom ----

const val ZOOM_MIN = 0.6f

/** Lensa untuk angka zoom tertentu, dengan sedikit jeda di batas supaya tidak bolak-balik. */
fun peranUntukZoom(z: Float, sekarang: Peran, tersedia: Set<Peran>): Peran {
    val batasTele = if (sekarang == Peran.TELE) 2.85f else 3f
    val batasUltra = if (sekarang == Peran.ULTRA) 1f else 0.97f
    return when {
        z >= batasTele && Peran.TELE in tersedia -> Peran.TELE
        z < batasUltra && Peran.ULTRA in tersedia -> Peran.ULTRA
        else -> Peran.UTAMA
    }
}

/**
 * Rasio zoom yang diminta ke lensa. [banding] = fokus lensa utama / fokus ultra-wide (V60: 23/16),
 * dipakai supaya luas gambar ultra-wide di angka 1× pas dengan lensa utama.
 */
fun zoomLokal(peran: Peran, z: Float, banding: Float = 1.44f): Float = when (peran) {
    Peran.ULTRA -> if (z <= 1f) 1f + (z - 0.6f) / 0.4f * (banding - 1f) else z * banding
    Peran.TELE -> z / 3f
    else -> z
}.coerceAtLeast(1f)

/** Video berhenti di 15×: di atas itu gambarnya sudah terlalu kabur untuk direkam. */
fun batasZoom(depan: Boolean, tersedia: Set<Peran>, video: Boolean = false): ClosedFloatingPointRange<Float> =
    if (depan) 1f..5f
    else (if (Peran.ULTRA in tersedia) ZOOM_MIN else 1f)..(if (Peran.TELE !in tersedia) 10f else if (video) 15f else 30f)

// ---- Roda zoom ----

class TandaZoom(val nilai: Float, /** Panjang fokus setara 35 mm. */ val mm: Int?)

/** Skala roda zoom: tiap kali zoomnya berlipat dua, rodanya berputar sejauh [DERAJAT]. */
class SkalaZoom(val min: Float, val maks: Float, val tanda: List<TandaZoom>) {
    /** Letak [z] terhadap puncak roda ketika zoomnya [kini]; positif = ke kanan. */
    fun sudut(z: Float, kini: Float) = DERAJAT * (ln(z / kini) / ln(2f))
    /** Zoom setelah roda diputar sejauh [derajat]; positif = membesar. */
    fun geser(z: Float, derajat: Float) = (z * exp(derajat / DERAJAT * ln(2f))).coerceIn(min, maks)
    /** Di dekat angka bulat zoomnya tepat di angka itu, supaya mudah berhenti di 1× atau 3×. */
    fun tempel(z: Float) = tanda.firstOrNull { abs(ln(z / it.nilai)) < 0.02f }?.nilai ?: z
    fun melewati(dari: Float, ke: Float) = tanda.any { it.nilai == ke || (it.nilai > minOf(dari, ke) && it.nilai < maxOf(dari, ke)) }

    companion object { const val DERAJAT = 19.1f }
}

fun skalaZoom(batas: ClosedFloatingPointRange<Float>, mm: (Float) -> Int?): SkalaZoom {
    val (a, b) = batas.start to batas.endInclusive
    val angka = listOf(a, 1f, 2f, 3f, 5f) + (if (b > 15f) listOf(10f) else emptyList()) + b
    return SkalaZoom(a, b, angka.filter { it in batas }.distinct().map { TandaZoom(it, mm(it)) })
}

fun labelRoda(z: Float): String { val r = (z * 10).roundToInt(); return if (r % 10 == 0) "${r / 10}×" else "${r / 10},${r % 10}×" }

/** Angka zoom yang menyala: yang terbesar di bawah zoom sekarang. */
fun angkaMenyala(angka: List<Float>, zoom: Float) = angka.indexOfLast { it <= zoom * 1.004f }.coerceAtLeast(0)

// ---- Pergantian lensa ----

/**
 * Zoom yang tampil sebagai fungsi waktu: langsung menyahut, cepat di tengah, lalu berhenti pelan. Lajunya yang tertinggi sama dengan iPhone.
 * Karena dihitung dari waktu bingkai dan bukan dari bingkai sebelumnya, bingkai yang terlambat diolah tidak membuatnya tersendat.
 * Bila tujuannya berganti di tengah jalan, kecepatannya menyambung. Semua hitungan memakai logaritma zoom supaya lajunya terasa rata.
 *
 * Diminta dari utas mana pun; dijalankan dengan [pada] oleh utas gambar dan dibaca dengan [lihat] oleh [ZoomLayar].
 */
class GerakZoom(awal: Float = 1f) {
    private val c = DoubleArray(6).also { it[0] = ln(awal.toDouble()) } // polinom derajat lima terhadap (t - mulai)
    private var mulai = 0.0
    private var lama = 0.0
    private var akhir = c[0]
    private var jari = false
    /** Batas dan sasaran terakhir pada [pada], dan saat pengguna meminta zoom yang sekarang. */
    private var tepi = Double.NEGATIVE_INFINITY
    private var ujung = Double.NEGATIVE_INFINITY
    private var diminta = -9.0
    private var versi = 0
    private var lajuJari = 0.0
    /** Gerakannya menuju batas dengan cepat, karena lensa berikutnya disangka sudah siaga. */
    private var kejar = false
    /** Zoom yang diminta; yang tampil bisa tertahan lebih sempit oleh batas pada [pada]. */
    @Volatile var tujuan = awal
        private set

    /** Jalannya zoom antara dua permintaan. */
    private class Ruas(val c: DoubleArray, val mulai: Double, val lama: Double, val akhir: Double, val jari: Boolean) {
        fun pada(t: Double): Pair<Double, Double> {
            val x = maxOf(0.0, t - mulai)
            if (jari) { val e = c[0] * exp(-x / TAU_JARI); return akhir + e to -e / TAU_JARI }
            if (x >= lama) return akhir to 0.0
            return c[0] + x * (c[1] + x * (c[2] + x * (c[3] + x * (c[4] + x * c[5])))) to
                c[1] + x * (2 * c[2] + x * (3 * c[3] + x * (4 * c[4] + x * 5 * c[5])))
        }
    }
    /**
     * Ruas-ruas sebelumnya, yang terbaru di belakang. Permintaan baru berlaku sejak jam sekarang, sedangkan bingkai yang sedang diolah
     * dipotret sampai seperlima detik sebelumnya. Dulu bingkai itu memakai zoom yang belum waktunya: di video 7.2 gambarnya melompat
     * sampai 1,8 kali dalam satu bingkai lalu diam beberapa bingkai, setiap kali lensanya diganti cepat-cepat.
     */
    private val lalu = ArrayDeque<Ruas>()

    /** Posisi dan kecepatan pada [t]. */
    private fun keadaan(t: Double): Pair<Double, Double> =
        (if (t < mulai) lalu.lastOrNull { it.mulai <= t } ?: lalu.firstOrNull() else null)?.pada(t) ?: Ruas(c, mulai, lama, akhir, jari).pada(t)

    /** @param tertahan [ke] bukan tujuannya, hanya ujung lensa yang sedang tampil; lensa berikutnya belum siap */
    private fun arahkan(t: Double, ke: Double, denganJari: Boolean, segera: Boolean = false, tertahan: Boolean = false) {
        val (p, v0) = keadaan(t)
        if (mulai < t) lalu += Ruas(c.copyOf(), mulai, lama, akhir, jari)
        while (lalu.isNotEmpty() && lalu.last().mulai >= t) lalu.removeLast()
        while (lalu.size > 1 && lalu[1].mulai < t - INGATAN) lalu.removeFirst()
        mulai = t
        akhir = ke
        jari = denganJari
        kejar = segera
        versi++
        if (denganJari) { c[0] = p - ke; return }
        val d = ke - p
        val v = v0.coerceIn(-4.0, 4.0)
        val sejak = (t - diminta).coerceIn(0.0, 1.0)
        val biasa = 0.42 + 0.18 * abs(d) / LN2
        var l = when {
            segera -> 0.3
            // Lensa berikutnya baru ada lebih dari satu detik lagi: jalannya dipanjangkan, supaya tidak lama berhenti di tengah
            tertahan -> maxOf(biasa, 1.15 - sejak)
            else -> maxOf(0.75 * biasa, biasa - 0.5 * sejak) // sebagian waktunya sudah habis untuk menunggu lensanya
        }.coerceIn(0.3, 1.2)
        if (v * d > 0) l = minOf(l, maxOf(0.08, 3.0 * abs(d) / abs(v))) // sudah dekat dan masih cepat: jangan kebablasan
        lama = l
        // Dari keadaan sekarang sampai diam di tujuan. Percepatan awalnya sengaja besar: gerakan yang mulainya terlalu pelan terasa terlambat
        val a0 = (10 * d - 6 * v * l).let { if (d >= 0) it.coerceIn(-8 * d, 16 * d) else it.coerceIn(16 * d, -8 * d) }
        c[0] = p; c[1] = v; c[2] = a0 / 2 / (l * l)
        c[3] = (20 * d - 12 * v * l - 3 * a0) / (2 * l * l * l)
        c[4] = (-30 * d + 16 * v * l + 3 * a0) / (2 * l * l * l * l)
        c[5] = (12 * d - 6 * v * l - a0) / (2 * l * l * l * l * l)
    }

    /** Minta zoom baru pada saat [t] (detik). [dariJari] = mengikuti cubitan, tanpa animasi. */
    @Synchronized fun tuju(t: Double, z: Float, dariJari: Boolean) {
        if (z == tujuan) return
        val ke = ln(maxOf(z, 0.01f).toDouble())
        val jeda = t - diminta
        lajuJari = if (!dariJari || !jari || jeda > 0.12) 0.0 else lajuJari + ((ke - ln(tujuan.toDouble())) / maxOf(jeda, 0.004) - lajuJari) * minOf(1.0, jeda / 0.04)
        tujuan = z
        diminta = t
        // Sedikit lewat ujung lensanya belum berarti lensanya berganti: jangan melebar lalu ditarik kembali pada bingkai berikutnya
        arahkan(t, if (ke > ujung + LN_PINDAH) maxOf(ke, ujung, tepi) else maxOf(ke, tepi), dariJari, segera = tepi > ke + 0.05)
    }

    /** Langsung di [z] tanpa gerakan. */
    @Synchronized fun lompat(z: Float) { tujuan = z; akhir = ln(maxOf(z, 0.01f).toDouble()); jari = false; lama = 0.0; mulai = 0.0; lalu.clear(); versi++ }

    /**
     * Zoom pada [saat] bingkai, tidak pernah lebih lebar daripada [batas] (gambar yang ada belum bisa menampilkannya). [sasaran] = zoom
     * terlebar lensa berikutnya: gerakannya diarahkan sampai ke sana, tetapi tidak dipaksa sampai seketika. [segera] = lensa berikutnya
     * sudah siaga, jadi gerakan pendek sampai batas ini akan segera disambung, lihat [MENDAHULUI]. Bila ternyata tidak siaga, sisa
     * jalannya diperlambat supaya tidak lama berhenti di batas itu.
     */
    @Synchronized fun pada(saat: Double, batas: Float = 0f, sasaran: Float = 0f, segera: Boolean = false): Float {
        // Jam bingkainya bisa mundur sedikit bila antreannya baru saja terkejar; gerakan yang sama tidak ikut mundur
        val t = if (versi == versiPada) maxOf(saat, saatPada) else saat
        try { return hitung(t, batas, sasaran, segera) } finally { versiPada = versi; saatPada = t }
    }
    private var versiPada = -1
    private var saatPada = 0.0

    private fun hitung(t: Double, batas: Float, sasaran: Float, segera: Boolean): Float {
        tepi = if (batas > 0f) ln(batas.toDouble()) else Double.NEGATIVE_INFINITY
        ujung = if (sasaran > 0f) ln(sasaran.toDouble()) else Double.NEGATIVE_INFINITY
        val ingin = ln(maxOf(tujuan, sasaran, 0.01f).toDouble())
        val ke = maxOf(ingin, tepi)
        val tertahan = tepi > ingin + 0.05
        if (abs(ke - akhir) > 1e-6 || kejar && !segera && tertahan && !jari && t - mulai < lama) arahkan(maxOf(t, mulai), ke, jari, segera, tertahan)
        return exp(maxOf(keadaan(t).first, tepi)).toFloat()
    }

    /** Zoom pada saat [t] untuk layar, yang digambar di antara gambar kamera. Gerakannya sendiri tidak berubah. */
    @Synchronized fun lihat(t: Double): Float = exp(maxOf(keadaan(t).first, tepi)).toFloat()

    /** Perkiraan zoom [depan] detik sesudah [t]. Gerakan jari diperkirakan terus dengan laju yang sama. */
    @Synchronized fun ramal(t: Double, depan: Double): Float =
        if (jari && t - diminta < 0.1) exp(maxOf(akhir + lajuJari.coerceIn(-6.0, 6.0) * depan, tepi)).toFloat() else lihat(t + depan)

    /** Lihat [ZoomLayar]: letak (logaritma zoom), lajunya, dan [versi] yang bertambah setiap kali gerakannya diarahkan ulang. */
    class Titik(val letak: Double, val laju: Double, val versi: Int, val bergerak: Boolean, val diminta: Double, val jari: Boolean = false)
    @Synchronized fun titik(t: Double): Titik {
        val (p, v) = keadaan(t)
        return if (p < tepi) Titik(tepi, 0.0, versi, !selesai(t), diminta, jari) else Titik(p, v, versi, !selesai(t), diminta, jari)
    }

    @Synchronized fun selesai(t: Double) = abs(keadaan(t).first - akhir) < 0.0008 && (jari || t - mulai >= lama)

    private companion object {
        const val TAU_JARI = 0.03
        /** Setua apa bingkai yang masih mungkin diolah (detik). */
        const val INGATAN = 1.0
        val LN_PINDAH = ln(PASTI_PINDAH.toDouble())
        const val LN2 = 0.6931471805599453
    }
}

/**
 * Zoom di layar pada mode Sinematik, dihitung sendiri pada tiap detak layar. Gambar yang tampil sudah diolah beberapa saat yang lalu,
 * dan gerakan zoom diarahkan ulang menurut waktu gambar itu, bukan menurut jam. Tanpa kelas ini layarnya melompat ketika itu terjadi:
 * selisihnya di sini dihabiskan perlahan seperti pegas tanpa pantulan, dengan kecepatan yang menyambung.
 */
class ZoomLayar {
    private var versi = Int.MIN_VALUE
    private var lalu = 0.0
    private var x = 0.0
    private var v = 0.0
    private var sisa = 0.0
    private var lajuSisa = 0.0
    /** Masih ada yang harus digambar pada detak berikutnya. */
    var bergerak = false
        private set

    fun lupakan() { versi = Int.MIN_VALUE }

    /** @param terlebar zoom terlebar yang masih tertutup gambar yang ada di layar */
    fun pada(t: Double, g: GerakZoom.Titik, terlebar: Float): Float {
        val mula = versi == Int.MIN_VALUE
        val dari = x
        val h = (t - lalu).coerceIn(0.0, 0.05)
        if (mula) { sisa = 0.0; lajuSisa = 0.0 }
        else {
            // Jari meminta zoom baru di hampir setiap detak, dan letaknya selalu menyambung; layarnya menempel saja
            if (versi != g.versi && !g.jari) { sisa = x + v * h - g.letak; lajuSisa = v - g.laju }
            else {
                val w = lajuSisa + LAJU * sisa
                val e = exp(-LAJU * h)
                lajuSisa = (lajuSisa - LAJU * w * h) * e
                sisa = (sisa + w * h) * e
            }
        }
        versi = g.versi
        lalu = t
        x = g.letak + sisa
        v = g.laju + lajuSisa
        // Tepi gambar didekati makin pelan, supaya zoomnya tidak berhenti mendadak bila gambar yang lebih lebar terlambat datang
        val tepi = ln(maxOf(terlebar, 0.01f).toDouble())
        val terjauh = if (mula || dari <= tepi) tepi else tepi + (dari - tepi) * exp(-LAJU_TEPI * h)
        if (x < terjauh) { x = terjauh; v = if (mula || h <= 0.0) 0.0 else minOf(0.0, (x - dari) / h); sisa = x - g.letak; lajuSisa = v - g.laju }
        bergerak = g.bergerak || abs(sisa) > 0.0008 || abs(lajuSisa) > 0.01
        if (!bergerak) { sisa = 0.0; lajuSisa = 0.0 }
        return exp(x).toFloat()
    }

    private companion object { const val LAJU = 13.0; const val LAJU_TEPI = 20.0 }
}

/**
 * Selama zoom keluar, gambar Sinematik dibuat lebih lebar daripada yang tampil saat itu: di layar ia baru muncul sekian lama kemudian,
 * ketika zoomnya sudah lebih lebar lagi. [nanti] = zoom ketika gambar ini digantikan yang berikutnya. Yang terekam tetap zoom [tampil].
 */
fun lebarPenampung(tampil: Float, nanti: Float): Float = tampil * (nanti / tampil).coerceIn(LEBAR_TAMBAHAN, 1f)
const val LEBAR_TAMBAHAN = 0.6f

/**
 * Zoom yang dikerjakan kamera sendiri; sisanya dipotong di GPU. Kamera memotong dari sensornya, jadi lebih tajam daripada memotong
 * alirannya, tetapi permintaannya baru terlihat 6 sampai 7 gambar kemudian. Kalau kamera memotong sepenuhnya, zoom keluar harus menunggu
 * selama itu, dan melompat bila permintaannya masih di jalan. Karena itu kamera selalu mengirim gambar [longgar] kali lebih lebar daripada
 * yang tampil. Aliran 2304 titik dari sensor 4096 titik tidak kehilangan ketajaman selama kelonggarannya di bawah 1,78 kali zoomnya.
 *
 * @param ingin zoom yang dituju, [tampil] zoom yang sedang terlihat; keduanya terhadap lensa ini
 */
fun zoomKamera(ingin: Float, tampil: Float, longgar: Float): Float = minOf(zoomKameraAkhir(ingin, longgar), maxOf(1f, tampil / SELA_ZOOM))
/** [zoomKamera] sesudah gerakannya selesai. */
fun zoomKameraAkhir(ingin: Float, longgar: Float): Float = maxOf(1f, ingin / longgar)
const val LONGGAR = 1.5f
/**
 * Di mode video, sampai 3x kameranya tidak diminta apa-apa. Potongan yang masih di jalan menahan zoom keluar: di video 7.2 zoomnya berhenti
 * setengah detik di tengah jalan, lalu melompat. Di tempat redup potongannya malah hanya menambah bintik yang muncul mendadak.
 */
const val LONGGAR_VIDEO = 3.2f
/** Lensa ultrawide di mode video tidak pernah diminta memotong. */
const val LONGGAR_ULTRA = 100f
/** Selagi zoom masuk, kamera sudah boleh menyempit asal yang tampil sekian kali lebih sempit lagi, supaya masih bisa berbalik. */
const val SELA_ZOOM = 1.25f

/**
 * Zoom keluar ke lensa yang lebih lebar boleh dimulai sebelum lensa itu siap, dengan meminjam sebagian ruang gerak penstabil: sampai
 * sekian kali zoom terlebar lensa yang sedang tampil. Harus tetap lebih besar daripada 1 / [POTONG_STABIL], supaya tepi gambarnya tidak terlihat.
 */
const val MENDAHULUI = 0.93f

/**
 * Batas dan sasaran untuk [GerakZoom.pada] selama lensa dengan zoom terlebar [besar] tampil. [mendahului] = lensa yang lebih lebar
 * sedang disiapkan. Bila batal, zoomnya kembali perlahan, tidak melompat. Batasnya selalu sudah termasuk ruang pinjaman itu, supaya
 * permintaan zoom keluar langsung bergerak pada detak layar berikutnya, tanpa menunggu bingkai kamera.
 */
fun batasZoomLensa(besar: Float, mendahului: Boolean): Pair<Float, Float> = besar * MENDAHULUI to if (mendahului) 0f else besar

/** Zoom selebar ini terhadap ujung lensa yang tampil pasti diikuti pergantian lensa, lihat [peranUntukZoom]; di atasnya lensanya bertahan. */
const val PASTI_PINDAH = 0.945f

/**
 * Menentukan kapan zoom keluar boleh meminjam ruang penstabil. Lensa yang lebih lebar kadang baru bisa diminta setengah detik kemudian,
 * karena lensa lain masih ditutup; selama itu zoomnya sudah boleh bergerak. Bila lensa itu ternyata tidak datang, pinjamannya dikembalikan.
 */
class Peminjam {
    private var tujuan = 0f
    private var sejak = 0.0

    /** @param disiapkan lensa yang lebih lebar sudah diminta */
    fun boleh(t: Double, tujuan: Float, besar: Float, disiapkan: Boolean): Boolean {
        if (tujuan != this.tujuan) { this.tujuan = tujuan; sejak = t }
        return if (disiapkan) tujuan < besar * 0.999f else tujuan < besar * PASTI_PINDAH && t - sejak < TUNGGU
    }

    /** Lama sejak zoomnya diminta masih terlalu singkat untuk tahu lensa mana yang akan datang. */
    fun baru(t: Double) = t - sejak < 0.15

    private companion object { const val TUNGGU = 3.0 }
}

/**
 * Pergeseran dan skala yang membuat gambar sebuah lensa jatuh tepat di atas gambar lensa sebelumnya.
 * [x], [y] dalam bagian gambar lensa itu (0..1, y ke atas).
 */
class Sejajar(val x: Float, val y: Float, val skala: Float) {
    /** Sebagian saja: 1 = penuh, 0 = letak lensa yang sebenarnya. */
    fun sebagian(b: Float) = Sejajar(x * b, y * b, 1f + (skala - 1f) * b)

    /**
     * Berapa kali gambar harus dibesarkan supaya tepinya tidak terlihat. [bagianX], [bagianY] = bagian gambar yang tampil
     * bila lensa dipakai seutuhnya.
     */
    fun butuh(bagianX: Float, bagianY: Float) = maxOf(1f, bagianX / (skala - 2 * abs(x)).coerceAtLeast(0.1f), bagianY / (skala - 2 * abs(y)).coerceAtLeast(0.1f))

    /**
     * Kebalikannya: lensa ini tetap di tempatnya dan lensa lain yang digeser ke arahnya. [luasX], [luasY] = luas gambar lensa ini
     * dibanding luas gambar lensa lain itu.
     */
    fun kebalikan(luasX: Float, luasY: Float) = Sejajar(-x * luasX / skala, -y * luasY / skala, 1f / skala)

    fun menuju(k: Sejajar, t: Float) = Sejajar(x + (k.x - x) * t, y + (k.y - y) * t, skala + (k.skala - skala) * t)
    fun jarak(k: Sejajar) = maxOf(abs(x - k.x), abs(y - k.y), abs(skala - k.skala) / 2)
    /** Masih mungkin untuk dua lensa di HP yang sama; di luar itu ukurannya pasti keliru. */
    val wajar get() = abs(x) < 0.06f && abs(y) < 0.06f && abs(skala - 1f) < 0.1f
    fun tulis() = "$x;$y;$skala"
    val ringkas get() = "%.3f %.3f skala %.3f".format(java.util.Locale.ROOT, x, y, skala)

    companion object {
        val PAS = Sejajar(0f, 0f, 1f)
        fun baca(s: String?): Sejajar? = s?.split(';')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 3 && it.all(Float::isFinite) }?.let { Sejajar(it[0], it[1], it[2]) }?.takeIf { it.wajar }
    }
}

/**
 * Menggeser gambar menuju letak yang diminta seperti pegas tanpa pantulan: mulai pelan, dan kecepatannya menyambung bila tujuannya
 * diperbaiki di tengah jalan. Hasilnya hanya bergantung pada lamanya, bukan pada banyaknya bingkai.
 */
class GeserHalus {
    private val x = floatArrayOf(0f, 0f, 1f)
    private val v = FloatArray(3)

    fun mulai(dari: Sejajar) { x[0] = dari.x; x[1] = dari.y; x[2] = dari.skala; v.fill(0f) }

    fun maju(ke: Sejajar, dt: Float): Sejajar {
        val e = exp(-LAJU * dt)
        for ((i, k) in floatArrayOf(ke.x, ke.y, ke.skala).withIndex()) {
            val d = x[i] - k
            val w = v[i] + LAJU * d
            x[i] = k + (d + w * dt) * e
            v[i] = (v[i] - LAJU * w * dt) * e
        }
        return Sejajar(x[0], x[1], x[2])
    }

    private companion object { const val LAJU = 13f } // 90% dalam 0,3 detik
}

/**
 * Berapa bagian penampung penstabil yang masih tertutup gambar lensa penggantinya saat ia mulai tampil. [rasio] = sisi pendek / sisi
 * panjang gambarnya, [besar] = zoom terlebarnya, [luasX] = lebar penampung, [tujuan] = zoom yang diminta.
 */
fun ruangLensa(rasio: Float, besar: Float, luasX: Float, tujuan: Float): Float = minOf(1f, rasio / luasX * maxOf(tujuan, besar) / besar)

// ---- Cuplikan untuk membandingkan dua lensa ----

private const val BENTUK_CUPLIK = Cuplikan.L.toFloat() / Cuplikan.T

/** Zoom terlebar yang cuplikannya masih tertutup seluruhnya oleh gambar lensa ini. Gambar 16:9 lebih sempit daripada cuplikannya. */
fun zoomCuplik(besar: Float, rasio: Float): Float = besar * maxOf(1f, BENTUK_CUPLIK / rasio)

/**
 * Bagian gambar (lebar, tinggi) yang dibaca supaya cuplikan semua lensa memuat luas pandang yang sama pada [zoom], apa pun bentuk
 * alirannya. Bila luasnya berbeda, letak yang terukur salah dan kedua gambar terlihat berbayang saat dilebur.
 */
fun potonganCuplik(besar: Float, rasio: Float, zoom: Float): Pair<Float, Float> =
    (besar / zoom * BENTUK_CUPLIK / rasio).coerceIn(0.02f, 1f) to (besar / zoom).coerceIn(0.02f, 1f)

/**
 * [letak] diukur [PencocokWarna] pada cuplikan yang menampilkan [bagianX] x [bagianY] gambar lensa baru. [gerak] = pergeseran isi
 * gambar karena HP bergerak sejak gambar lama diambil, supaya hanya selisih letak kedua lensa yang tersisa.
 */
fun sejajarkan(letak: Letak, bagianX: Float, bagianY: Float, gerak: Pair<Float, Float>) =
    Sejajar(letak.x / Cuplikan.L * bagianX + gerak.first, -letak.y / Cuplikan.T * bagianY + gerak.second, letak.skala)

// ---- Lengkungan selama lensa berganti ----

/** Kisi yang diukur cpp/lengkung.cpp. */
const val KISI_X = 7
const val KISI_Y = 9

/**
 * Letak sebuah titik gambar lensa yang lebih sempit pada gambar lensa yang lebih lebar: tengah + titik·[skala] + ([x], [y]), dalam bagian
 * cuplikannya, y ke bawah.
 */
class LetakLebar(val x: Float, val y: Float, val skala: Float)

/**
 * Letak bersama kedua lensa seperti yang seharusnya terlihat pada dua cuplikan. [k] = letak lensa yang lebih lebar. Cuplikan lensa yang akan
 * tampil memuat [bagianX] x [bagianY] gambarnya; [luasX], [luasY] = luas gambar lensa itu dibanding luas gambar lensa yang satunya, dan
 * [gerak] = pergeseran isinya karena HP bergerak di antara kedua gambar. [barunyaLebar] = yang akan tampil itu yang lebih lebar.
 */
fun letakLebar(k: Sejajar, barunyaLebar: Boolean, luasX: Float, luasY: Float, bagianX: Float, bagianY: Float, gerak: Pair<Float, Float>): LetakLebar {
    val ini = if (barunyaLebar) k else k.kebalikan(1f / luasX, 1f / luasY)
    val x = (ini.x - gerak.first) / bagianX
    val y = -(ini.y - gerak.second) / bagianY
    return if (barunyaLebar) LetakLebar(-x / ini.skala, -y / ini.skala, 1f / ini.skala) else LetakLebar(x, y, ini.skala)
}

/**
 * Dua lensa melihat dari tempat yang sedikit berbeda, jadi benda dekat dan latarnya tidak bisa pas bersamaan dengan satu [Sejajar]. [tambah]
 * = geseran tiap titik kisi di luar letak bersamanya, [letak] (x, y bergantian; dalam bagian cuplikan, y ke bawah). [luasX], [luasY] = besar
 * cuplikan itu pada gambar lensa yang lebih lebar.
 */
class Lengkung(private val tambah: FloatArray, private val letak: Sejajar, val luasX: Float, val luasY: Float) {
    /** Geseran yang tersisa bila letak bersama yang dipakai adalah [k]. */
    fun terhadap(k: Sejajar) = FloatArray(tambah.size) { i ->
        val titik = i / 2
        if (i % 2 == 0) { val p = (titik % KISI_X + 0.5f) / KISI_X - 0.5f; tambah[i] + (p * luasX - letak.x) / (letak.skala * luasX) - (p * luasX - k.x) / (k.skala * luasX) }
        else { val p = (titik / KISI_X + 0.5f) / KISI_Y - 0.5f; tambah[i] + (p * luasY + letak.y) / (letak.skala * luasY) - (p * luasY + k.y) / (k.skala * luasY) }
    }

    /** Isi gambarnya sudah bergeser ([dx], [dy]) bagian cuplikan sejak diukur, y ke bawah. */
    fun bergeser(dx: Float, dy: Float): Lengkung {
        val o = FloatArray(tambah.size)
        for (j in 0 until KISI_Y) for (i in 0 until KISI_X) {
            val u = (i - dx * KISI_X).coerceIn(0f, KISI_X - 1.001f); val v = (j - dy * KISI_Y).coerceIn(0f, KISI_Y - 1.001f)
            val a = u.toInt(); val b = v.toInt(); val p = u - a; val q = v - b
            for (c in 0..1) {
                fun n(x: Int, y: Int) = tambah[(y * KISI_X + x) * 2 + c]
                o[(j * KISI_X + i) * 2 + c] = (n(a, b) * (1 - p) + n(a + 1, b) * p) * (1 - q) + (n(a, b + 1) * (1 - p) + n(a + 1, b + 1) * p) * q
            }
        }
        return Lengkung(o, letak, luasX, luasY)
    }

    val terjauh get() = tambah.maxOf { abs(it) }

    companion object {
        /**
         * [mirip] = kemiripan kedua gambar tanpa dan dengan lengkungannya. Null bila gambarnya terlalu polos atau terlalu berbeda untuk
         * dipercaya. Lengkungan yang malah membuatnya berbeda dibuang, tetapi letak bersamanya tetap berguna.
         *
         * Lengkungan yang kemiripannya tidak naik pun dipakai: selisih 7 titik di layar 1080 hanya setengah titik pada cuplikannya, jadi
         * hampir tidak mengubah kemiripan. Dulu semuanya dibuang, dan tepi plafon di video 7.0 melompat 7 sampai 16 titik tiap ganti lensa.
         */
        fun dari(tambah: FloatArray, mirip: FloatArray, letak: Sejajar, luasX: Float, luasY: Float): Lengkung? = when {
            mirip.any { !it.isFinite() } || tambah.any { !it.isFinite() || abs(it) > 0.12f } || mirip[1] < 0.5f -> null
            mirip[1] - mirip[0] < -0.01f -> Lengkung(FloatArray(tambah.size), letak, luasX, luasY)
            else -> Lengkung(tambah, letak, luasX, luasY)
        }
    }
}

/** Seperti [GeserHalus], untuk seluruh titik kisi. */
class Lentur {
    val kini = FloatArray(2 * KISI_X * KISI_Y)
    private val v = FloatArray(kini.size)

    fun nol() { kini.fill(0f); v.fill(0f) }
    fun lompat(ke: FloatArray) { ke.copyInto(kini); v.fill(0f) }
    fun kali(s: Float) { for (i in kini.indices) { kini[i] *= s; v[i] *= s } }
    fun maju(ke: FloatArray, dt: Float) {
        val e = exp(-13f * dt)
        for (i in kini.indices) {
            val d = kini[i] - ke[i]
            val w = v[i] + 13f * d
            kini[i] = ke[i] + (d + w * dt) * e
            v[i] = (v[i] - 13f * w * dt) * e
        }
    }
    fun jarak(ke: FloatArray): Float { var m = 0f; for (i in kini.indices) m = maxOf(m, abs(kini[i] - ke[i])); return m }
}

/** Dua ukuran letak berturut-turut sepakat, dan selisihnya masih masuk akal untuk dua lensa di HP yang sama. */
fun layakDiingat(lalu: Sejajar, ini: Sejajar) = lalu.jarak(ini) < 0.01f && lalu.wajar && ini.wajar

/**
 * Dua lensa di HP berjarak kira-kira satu sentimeter, jadi selisih letak gambarnya bergantung pada jarak bendanya. Letak yang diingat
 * hanya berlaku untuk jarak yang mirip. [diopter] = 1 / jarak fokus dalam meter.
 */
fun kelompokJarak(diopter: Float): Int = when { diopter < 0.7f -> 0; diopter < 2f -> 1; diopter < 5f -> 2; else -> 3 }

/**
 * Letak lensa yang dipakai selama satu pergantian: yang diingat, sampai gambarnya sendiri membuktikan lain. [skala] = perbandingan besar
 * kedua lensanya yang sudah dikenal. Letaknya bergeser menurut jarak benda, tetapi skalanya hampir tetap (0,97 sampai 1,01 di V60).
 */
class PenilaiLetak(private val ingat: Sejajar?, private val skala: Float? = null) {
    private var ukuran: Sejajar? = null
    /** Letak yang boleh dipakai sekarang, null = jangan disejajarkan. */
    var letak = ingat
        private set
    /** Sudah dibuktikan gambarnya sendiri. */
    var terukur = false
        private set

    /** Dua ukuran sudah sepakat, jadi boleh disimpan untuk rekaman berikutnya. */
    var sepakat = false
        private set
    /** Skalanya sudah ikut dirata-rata; sekali saja untuk tiap pergantian. */
    var tercatat = false

    /**
     * Satu ukuran bisa keliru karena bendanya bergerak atau polanya hanya garis sejajar, jadi dibutuhkan dua yang sepakat; yang diingat
     * dihitung sebagai satu. [yakin] = polanya cukup menentukan letaknya: langsung dipakai, karena ukuran keduanya sering baru datang
     * sesudah lensanya terlanjur tampil. Pada kipas yang sedang menoleh skalanya pernah terukur 4% terlalu kecil, jadi skala yang
     * janggal harus terbukti dua kali.
     */
    fun terima(ini: Sejajar, yakin: Boolean = false) {
        if (!ini.wajar) return
        val lalu = listOfNotNull(ukuran, ingat.takeIf { !sepakat }).firstOrNull { layakDiingat(it, ini) }
        if (lalu != null) { val k = lalu.menuju(ini, 0.5f); ukuran = k; letak = k; terukur = true; sepakat = true }
        else if (yakin && !sepakat && abs(ini.skala - (skala ?: 1f)) < if (skala != null) 0.025f else 0.035f) { ukuran = ini; letak = ini; terukur = true }
        else if (!terukur) { ukuran = ini; if (ingat == null || ingat.jarak(ini) > 0.02f) letak = null } // selisih kecil bisa karena tangan bergerak
    }
}

/**
 * Letak lensa yang baru saja terukur. Pada pergantian berikutnya bendanya hampir selalu masih yang sama, sedangkan [kelompokJarak] bisa
 * berbeda karena tiap lensa melaporkan jarak fokusnya sendiri-sendiri. Waktunya dalam milidetik.
 */
class LetakTerakhir {
    private class Isi(val letak: Sejajar, val saat: Long, val jarak: Map<String, Float>)
    private val isi = HashMap<String, Isi>()

    /** [jarak] = jarak fokus (diopter) tiap lensa yang diketahui saat itu. */
    fun catat(pasangan: String, letak: Sejajar, saat: Long, jarak: Map<String, Float>) { isi[pasangan] = Isi(letak, saat, HashMap(jarak)) }

    /** Letak yang masih berlaku ketika [lensa] sedang berfokus pada [diopter]; null = bendanya mungkin sudah berganti. */
    fun cari(pasangan: String, lensa: String, diopter: Float?, saat: Long): Sejajar? {
        val i = isi[pasangan] ?: return null
        val umur = saat - i.saat
        if (umur < 10_000) return i.letak // baru saja; jarak fokusnya mungkin masih mencari waktu itu
        val dulu = i.jarak[lensa]
        if (umur > 60_000 || (diopter == null) != (dulu == null)) return null
        return i.letak.takeIf { diopter == null || dulu == null || abs(diopter - dulu) < maxOf(0.5f, 0.3f * maxOf(diopter, dulu)) }
    }
}

/**
 * Irama rekaman: tiap bingkai mendapat tempat berjarak rata (nanodetik), walau kamera melewatkan gambar atau lensanya berganti
 * dan lensa berikutnya memotret pada saat yang sedikit berbeda. Tempatnya mengikuti jam kamera secara perlahan.
 */
class Irama(fps: Int) {
    val langkah = 1_000_000_000L / fps
    private val terpanjang = fps
    /** Tempat terakhir yang sudah terisi, 0 = belum ada. */
    var akhir = 0L
        private set

    class Tempat(val saat: Long, /** Tempat sebelum ini yang tidak kebagian gambar. */ val kosong: Int)

    /** Tempat untuk gambar yang dipotret pada [waktu], atau null bila tempatnya sudah diisi. */
    fun terima(waktu: Long): Tempat? {
        val n = Math.round((waktu - akhir).toDouble() / langkah)
        when {
            akhir == 0L || n > terpanjang -> akhir = waktu
            waktu < akhir - 400_000_000L -> { akhir += langkah; return Tempat(akhir, 0) } // jam kameranya berbeda
            n <= 0 -> return null
            else -> {
                val tepat = akhir + n * langkah
                akhir = tepat + ((waktu - tepat) / 8).coerceIn(-langkah / 20, langkah / 20)
                return Tempat(akhir, (n - 1).toInt())
            }
        }
        return Tempat(akhir, 0)
    }

    /** Tempat berikutnya diisi gambar pengganti. */
    fun isi(): Long { akhir += langkah; return akhir }

    /** Gambar berikutnya memulai irama baru. */
    fun ulang() { akhir = 0L }
}

/**
 * Antrean gambar dari kamera ke utas gambar. Diisi dari utas pengambil begitu gambarnya datang; kamera menimpa gambar yang
 * dibiarkan lebih lama daripada jarak antar bingkai, jadi pengambilannya tidak boleh menunggu utas gambar yang sedang sibuk.
 * Paling banyak [maks] gambar dipegang sekaligus, termasuk yang sudah dipakai tetapi belum dikembalikan.
 */
class Antrean<T : Any>(private val maks: Int, private val buang: (T) -> Unit, private val ambilBaru: () -> T?) {
    private val isi = ArrayDeque<T>()
    private var dipakai = 0
    private var terhalang = false
    private var selesai = false

    /** Yang sudah diambil dari kamera dan menunggu diolah. */
    val menunggu: Int @Synchronized get() = isi.size
    val dipegang: Int @Synchronized get() = dipakai + isi.size
    /** Sudah ditutup dan semua gambarnya sudah kembali. */
    val habis: Boolean @Synchronized get() = selesai && dipakai == 0

    /** Ambil semua yang sudah dikirim kamera. Mengembalikan banyaknya yang baru masuk. */
    @Synchronized fun isiUlang(): Int {
        var n = 0
        while (!selesai) {
            terhalang = dipakai + isi.size >= maks
            if (terhalang) break
            isi += ambilBaru() ?: break
            n++
        }
        return n
    }

    @Synchronized fun ambil(): T? = isi.removeFirstOrNull()?.also { dipakai++ }

    /** Satu gambar dikembalikan. True bila tadinya antrean penuh, jadi mungkin ada gambar yang belum sempat diambil: panggil [isiUlang]. */
    @Synchronized fun kembali(): Boolean { dipakai--; return terhalang && !selesai }

    /** Buang yang menunggu. True bila perlu [isiUlang], seperti pada [kembali]. */
    @Synchronized fun kosongkan(): Boolean { isi.forEach(buang); isi.clear(); return terhalang && !selesai }

    /** Buang yang paling lama sampai paling banyak [n] yang menunggu. Mengembalikan banyaknya yang dibuang. */
    @Synchronized fun sisakan(n: Int): Int { var b = 0; while (isi.size > n) { buang(isi.removeFirst()); b++ }; return b }

    /** Yang paling lama menunggu, tanpa diambil. */
    fun terlama(): T? = synchronized(this) { isi.firstOrNull() }

    /** Sebelumnya antrean penuh, jadi mungkin ada gambar yang belum sempat diambil. */
    val perluDiisi: Boolean @Synchronized get() = terhalang && !selesai

    @Synchronized fun tutup() { selesai = true; kosongkan() }
}

/**
 * Antrean panjang ada untuk meredam hambatan sesaat. Bila tetap penuh atau tetap basi berdetik-detik, HP-nya memang
 * tidak sanggup: antrean itu hanya membuat layar tertinggal tanpa menyelamatkan satu gambar pun, jadi untuk sementara
 * dipendekkan. Setiap kali terulang, masa pendeknya digandakan.
 */
class Penimbang {
    private var sejak = 0L
    private var sampai = 0L
    private var masa = MASA
    private var puncak = 0L
    /** Sedang memakai antrean pendek; gambar tambahan hanya memperparah. */
    var kewalahan = false
        private set

    fun ulang() { sejak = 0L; sampai = 0L; masa = MASA; kewalahan = false }

    /**
     * Banyaknya gambar terlama yang sebaiknya dilewati.
     * @param penuh kamera sudah tidak kebagian tempat
     * @param umur lamanya gambar terlama sudah menunggu (nanodetik)
     */
    fun lewatkan(jam: Long, menunggu: Int, penuh: Boolean, umur: Long): Int {
        if (kewalahan && jam > sampai) { kewalahan = false; sejak = 0L }
        if (!kewalahan) {
            // Satu hambatan panjang belum berarti apa-apa: sesudahnya antrean itu habis dikejar dalam sekejap
            val basi = umur >= 700_000_000L
            if (menunggu < 8 && !basi) sejak = 0L
            // Selama tertinggalnya terus menyusut, HP-nya sedang mengejar dan tidak perlu dibantu dengan membuang gambar
            else if (sejak != 0L && umur < puncak * 9 / 10) { sejak = jam; puncak = umur }
            else if ((penuh || basi) && sejak == 0L) { sejak = jam; puncak = umur }
            puncak = maxOf(puncak, umur)
            if (sejak == 0L || jam - sejak < 2_000_000_000L) return 0
            kewalahan = true
            sampai = jam + masa
            masa = minOf(masa * 2, 8 * MASA)
        }
        return (menunggu - 2).coerceIn(0, maxOf(3, menunggu / 2))
    }

    private companion object { const val MASA = 10_000_000_000L }
}

/** Seberapa rata layar bergerak selama zoom, dan seberapa cepat ia menyahut. Ditulis sebagai satu baris setiap kali zoomnya selesai. */
class CatatanLayar(private val tulis: (String) -> Unit) {
    private var mula = 0L
    private var lalu = 0L
    private var banyak = 0
    private var terlama = 0L
    private var diminta = -9.0
    private var awal = 1f
    private var sahut = -1
    private var belum = false
    private var umur = 0L
    private var antreLalu = 0L
    private var antreJeda = 0L
    /** Rata-rata perjalanan gambar dari sensor sampai diterima aplikasi (nanodetik), diisi [MesinGambar]. */
    @Volatile var perjalanan = 0L
    private val tenang = LayarTenang()

    @Synchronized fun ulang() { tenang.ulang(); hapus() }
    private fun hapus() { mula = 0L; antreJeda = 0L; lalu = 0L; banyak = 0; terlama = 0L; sahut = -1; umur = 0L }

    /**
     * Dipanggil setiap kali layar digambar pada saat [jam] (nanodetik).
     * @param zoom yang tergambar, 0 = tidak dicatat; [minta] = saat pengguna memintanya dan [kini] = saat ini, dalam detik
     * @param usia umur gambarnya sejak dipotret (nanodetik)
     * @param antre jumlah waktu utasnya mengantre prosesor sejak dibuat (nanodetik), supaya sebab jedanya diketahui
     */
    @Synchronized fun catat(jam: Long, bergerak: Boolean, zoom: Float = 0f, minta: Double = 0.0, kini: Double = 0.0, usia: Long = 0L, antre: Long = 0L) {
        if (bergerak || mula != 0L) tenang.ulang() else tenang.catat(jam, usia)?.let { tulis("$it, ${perjalanan / 1_000_000} ms di antaranya sebelum diterima dari kamera") }
        if (mula != 0L) { banyak++; if (jam - lalu > terlama) { terlama = jam - lalu; antreJeda = antre - antreLalu }; umur = maxOf(umur, usia) }
        lalu = jam
        antreLalu = antre
        if (zoom > 0f) {
            if (minta != diminta) { diminta = minta; sahut = -1; belum = true } else if (belum && abs(ln(zoom / awal)) > 0.004f) { sahut = ((kini - minta) * 1000).toInt(); belum = false }
            if (!bergerak) awal = zoom
        }
        if (bergerak) { if (mula == 0L) mula = jam; return }
        if (mula != 0L && jam > mula && banyak > 2) tulis("zoom di layar: ${(banyak * 1_000_000_000L + (jam - mula) / 2) / (jam - mula)} gambar/detik, jeda terlama ${terlama / 1_000_000} ms" +
            (if (antreJeda >= 1_000_000) " (mengantre ${antreJeda / 1_000_000})" else "") +
            (if (sahut > 0) ", menyahut $sahut ms" else "") + if (umur > 0) ", gambarnya paling lama ${umur / 1_000_000} ms sejak dipotret" else "")
        hapus()
    }
}

/**
 * Seberapa segar dan rata gambar di layar selama zoomnya diam, dirangkum tiap lima detik. Sampai 7.9 hal ini tidak pernah tercatat, sehingga
 * layar yang tertinggal hanya ketahuan dari keluhan penggunanya.
 */
class LayarTenang {
    private var mula = 0L
    private var lalu = 0L
    private var banyak = 0
    private var terlama = 0L
    private var umur = 0L
    private var tertua = 0L
    private var telat = 0

    fun ulang() { mula = 0L }

    /** Layar digambar pada saat [jam] dengan gambar yang dipotret [usia] nanodetik sebelumnya. Rangkumannya, atau null bila belum waktunya. */
    fun catat(jam: Long, usia: Long): String? {
        if (mula == 0L || jam - lalu > 1_000_000_000L) { mula = jam; lalu = jam; banyak = 0; terlama = 0L; umur = 0L; tertua = 0L; telat = 0; return null }
        val jeda = jam - lalu
        lalu = jam; banyak++; umur += usia
        tertua = maxOf(tertua, usia); terlama = maxOf(terlama, jeda)
        if (jeda > 50_000_000L) telat++
        if (jam - mula < 5_000_000_000L) return null
        return "layar: %.0f gambar/detik, jeda terlama %d ms, %d kali lewat 50 ms, umur gambarnya %d ms (paling lama %d)"
            .format(java.util.Locale.ROOT, banyak * 1e9 / (jam - mula), terlama / 1_000_000, telat, umur / banyak / 1_000_000, tertua / 1_000_000).also { mula = 0L }
    }
}

/** Ke mana waktu utas gambar habis. Dirangkum per detik, ditambah satu baris untuk tiap bingkai yang lamanya melewati [lama] ms. */
class Rincian(private val lama: Int, private val jam: () -> Long, private val prosesor: () -> Long, private val tulis: (String) -> Unit) {
    private val ini = LinkedHashMap<String, Long>()
    private val detik = LinkedHashMap<String, Long>()
    private var mula = 0L
    private var mulaProsesor = 0L
    private var sejak = 0L
    private var banyak = 0
    private var total = 0L
    private var totalProsesor = 0L
    private var terlama = 0L
    private var antre = 0

    fun ulang() { ini.clear(); detik.clear(); mula = 0L; sejak = 0L; banyak = 0; total = 0L; totalProsesor = 0L; terlama = 0L; antre = 0 }

    fun mulai() {
        ini.clear()
        mula = jam()
        mulaProsesor = prosesor()
        if (sejak == 0L) sejak = mula
    }

    fun <T> ukur(tahap: String, aksi: () -> T): T {
        val t = jam()
        try { return aksi() } finally { if (mula != 0L) ini[tahap] = (ini[tahap] ?: 0L) + jam() - t }
    }

    /** @param menunggu banyaknya gambar yang menunggu diolah sesudah bingkai ini */
    fun selesai(menunggu: Int) {
        if (mula == 0L) return
        val kini = jam()
        val ns = kini - mula
        val cpu = prosesor() - mulaProsesor
        mula = 0L
        if (ns >= lama * 1_000_000L) tulis("satu gambar ${ms(ns)} ms (prosesor ${ms(cpu)}): ${sebut(ini, 1, ns)}, antre $menunggu")
        for ((k, v) in ini) detik[k] = (detik[k] ?: 0L) + v
        banyak++
        total += ns
        totalProsesor += cpu
        terlama = maxOf(terlama, ns)
        antre = maxOf(antre, menunggu)
        if (kini - sejak < 1_000_000_000L) return
        tulis("$banyak gambar, rata ${ms(total / banyak)} terlama ${ms(terlama)} ms (prosesor ${ms(totalProsesor / banyak)}): ${sebut(detik, banyak, total)}, antre $antre")
        ulang()
    }

    private fun ms(ns: Long) = ((ns + 500_000L) / 1_000_000L).toString()
    private fun sebut(m: Map<String, Long>, n: Int, semua: Long) =
        (m.entries.map { it.key to it.value } + ("lain" to semua - m.values.sum())).filter { it.second / n >= 500_000L }.joinToString { "${it.first} ${ms(it.second / n)}" }
}

/** Besar bintik (0..1) pada gambar yang tidak diredam kamera, kira-kira sebanding dengan akar ISO. */
fun besarBintik(iso: Int) = (0.008f * sqrt(iso / 100f)).coerceIn(0.006f, 0.05f)

/** Jarak ketukan peredam bintik pada gambar yang diperbesar [perbesaran] kali. Lebih dari 1,6 meninggalkan pola garis halus. */
fun jangkauanRedam(perbesaran: Float) = 1f + 0.6f * ((perbesaran - 1.3f) / 0.9f).coerceIn(0f, 1f)

/** Layar lebih kecil daripada gambar kameranya, jadi satu titiknya mewakili beberapa titik gambar. */
fun jangkauanLayar(perbesaran: Float) = (0.9f / perbesaran.coerceAtLeast(0.1f)).coerceIn(1f, 3f)

/** Menajamkan gambar ikut menajamkan bintiknya. Dikurangi sedikit demi sedikit, supaya tidak ada perubahan mendadak saat cahayanya berubah. */
fun penajaman(bintik: Float) = 1f - ((bintik - 0.014f) / 0.008f).coerceIn(0f, 1f)

/** Ukuran kecil yang bentuknya sama dengan [penuh] (luas pandangnya jadi sama), paling dekat dengan lebar 1440. */
fun pilihIntip(ada: List<Ukuran>, penuh: Ukuran): Ukuran? = ada
    .filter { it.lebar in 960..1920 && it.tinggi <= 1440 && abs(it.lebar.toFloat() / it.tinggi / (penuh.lebar.toFloat() / penuh.tinggi) - 1f) < 0.01f }
    .minByOrNull { abs(it.lebar - 1440) }

/** 0 sampai 1, mulai dan berakhir pelan. */
fun halus(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/**
 * Bagian gambar yang diambil (0..1) agar sebuah lensa tampak pada zoom [tampil].
 * [lensa] adalah zoom bingkai lensa itu sendiri; lensa tidak bisa menampilkan yang lebih lebar darinya. [terluas] lebih dari 1 hanya
 * bila tepinya nanti dipotong penstabil, lihat [MENDAHULUI].
 */
fun bagianTampil(lensa: Float, tampil: Float, terluas: Float = 1f): Float = (lensa / tampil).coerceIn(0.02f, terluas)

/**
 * Seberapa jauh gambar boleh digeser sebelum tepinya terlihat, bila [bagian]-nya yang tampil. [bagian] bisa lebih dari 1 selagi zoom
 * meminjam tepi yang nanti dipotong penstabil ([MENDAHULUI]); sisanya tetap tidak boleh minus.
 */
fun sisaGeser(bagian: Float): Float = (1 - minOf(1f, bagian)) / 2 + 0.03f

fun desimal(v: Float): String = "${(v * 10).roundToInt() / 10},${(v * 10).roundToInt() % 10}"

fun labelZoom(z: Float): String {
    val r = (z * 10).roundToInt()
    return if (r % 10 == 0 || r >= 100) "${(z).roundToInt()}×" else "${r / 10},${r % 10}×"
}

// ---- Orientasi ----

/** Sudut HP (searah jarum jam) dibulatkan ke 0/90/180/270, dengan jeda agar tidak goyah di 45°. */
fun bulatkanSudut(derajat: Int, sekarang: Int): Int {
    if (derajat < 0) return sekarang
    val selisih = abs(((derajat - sekarang + 540) % 360) - 180)
    return if (selisih < 55) sekarang else ((derajat + 45) / 90 * 90) % 360
}

/** Petunjuk putar untuk video yang direkam mendatar (gambar tegak diputar 90° ke kiri). */
fun putarVideo(sudutHp: Int): Int = (90 + sudutHp) % 360

/**
 * Sumbu untuk mengembalikan gambar kamera depan yang tercermin: 1 = kiri-kanan, 2 = atas-bawah pada gambar tegak.
 * Saat HP mendatar, kiri-kanan yang dilihat orang adalah atas-bawah gambar. Dengan begini petunjuk putarnya sama untuk
 * kamera depan dan belakang, sehingga keduanya bisa berada dalam satu video.
 */
fun sumbuCermin(sudutHp: Int): Int = if (sudutHp % 180 == 0) 1 else 2

/** Nilai JPEG_ORIENTATION sesuai dokumentasi Camera2. */
fun putarFoto(sudutSensor: Int, sudutHp: Int, depan: Boolean): Int =
    if (depan) (sudutSensor - sudutHp + 360) % 360 else (sudutSensor + sudutHp) % 360

// ---- Potongan dan fokus ----

/**
 * Petak pada gambar satu lensa (0..1 dari kiri atas, tegak) yang menghadap ke arah ([x], [y]) tangen, y ke atas. [luasX], [luasY] =
 * setengah luas pandang gambarnya. Bila arahnya tidak terlihat oleh lensa itu, dipakai tengahnya.
 */
fun titikArah(x: Float, y: Float, luasX: Float, luasY: Float): Pair<Float, Float> {
    val u = x / (2 * luasX) + 0.5f
    val v = 0.5f - y / (2 * luasY)
    return if (u < 0f || v < 0f || u > 1f || v > 1f) 0.5f to 0.5f else u.coerceIn(0.1f, 0.9f) to v.coerceIn(0.1f, 0.9f)
}

/** Bagian aliran (lebar, tinggi; 0..1) yang tampil bila rasio lebar/tinggi keluaran berbeda. */
fun potongan(rasioAliran: Float, rasioKeluaran: Float): Pair<Float, Float> =
    if (rasioKeluaran < rasioAliran) rasioKeluaran / rasioAliran to 1f else 1f to rasioAliran / rasioKeluaran

/**
 * Titik sentuh (0..1, dari kiri atas pratinjau tegak) menjadi titik di sensor (0..1, mendatar).
 * [rasioAliran] = tinggi/lebar aliran kamera, [rasioSensor] = tinggi/lebar sensor aktif.
 */
fun titikSensor(
    x: Float, y: Float, sudutSensor: Int, depan: Boolean,
    rasioAliran: Float, rasioKeluaran: Float, rasioSensor: Float,
): Pair<Float, Float> {
    val (pw, ph) = potongan(rasioAliran, rasioKeluaran)
    var u = (x - 0.5f) * pw + 0.5f
    val v = (y - 0.5f) * ph + 0.5f
    if (depan) u = 1f - u // pratinjau depan tampil seperti cermin
    val (sx, sy) = when (sudutSensor) {
        270 -> 1f - v to u
        180 -> 1f - u to 1f - v
        0 -> u to v
        else -> v to 1f - u
    }
    // Aliran 16:9 adalah potongan tengah dari sensor 4:3
    val (kw, kh) = if (rasioAliran < rasioSensor) 1f to rasioAliran / rasioSensor else rasioSensor / rasioAliran to 1f
    return ((sx - 0.5f) * kw + 0.5f).coerceIn(0f, 1f) to ((sy - 0.5f) * kh + 0.5f).coerceIn(0f, 1f)
}

// ---- Pilihan video ----

data class PilihanVideo(val lebar: Int, val tinggi: Int, val fps: Int) {
    val label: String get() = (if (lebar >= 3840) "4K" else "${tinggi}p") + " · $fps"
}

val PILIHAN_VIDEO = listOf(PilihanVideo(3840, 2160, 30), PilihanVideo(1920, 1080, 60), PilihanVideo(1920, 1080, 30))

/** Pilihan terbaik yang didukung lensa dan tidak melebihi permintaan. */
fun cocokkanVideo(didukung: List<PilihanVideo>, minta: PilihanVideo): PilihanVideo? {
    val fps = maxOf(minta.fps, 30) // 24 per detik memakai ukuran yang sama dengan 30
    val v = didukung.filter { it.lebar <= minta.lebar && it.fps <= fps }.maxWithOrNull(compareBy({ it.lebar }, { it.fps }))
        ?: didukung.minByOrNull { it.lebar.toLong() * it.fps }
    return if (minta.fps < 30) v?.copy(fps = minta.fps) else v
}

/** Video 24 per detik adalah pilihan 30 per detik yang dilambatkan, jadi keduanya memakai susunan kamera yang sama. */
fun PilihanVideo.dasar() = if (fps < 30) copy(fps = 30) else this

/**
 * Menentukan kapan adegan cukup gelap untuk direkam 24 gambar per detik, sehingga tiap gambar mendapat cahaya seperempat lebih banyak.
 * Batas masuk dan keluarnya berbeda dan harus bertahan sebentar, supaya tidak bolak-balik.
 */
class PenilaiGelap {
    var gelap = false
        private set
    private var sejak = 0L

    fun ulang() { gelap = false; sejak = 0L }

    /** @param kegelapan lihat [kegelapan]. True bila keputusannya baru berubah. */
    fun terima(jamMs: Long, kegelapan: Float): Boolean {
        val mau = kegelapan > if (gelap) KELUAR else MASUK
        if (mau == gelap) { sejak = 0L; return false }
        if (sejak == 0L) sejak = jamMs
        if (jamMs - sejak < 1500) return false
        gelap = mau
        sejak = 0L
        return true
    }

    /** Kira-kira ISO 600 dan ISO 400 pada 1/30 detik. */
    companion object { const val MASUK = 4.32f; const val KELUAR = 3.74f }
}

/**
 * 3x selalu diambil dari telefoto. Hanya bila gambarnya terbukti nyaris hitam dibanding lensa utama ([tolak]), 3x dipotong dari lensa
 * utama sampai cahayanya bertambah.
 */
class PenilaiTele {
    /** 3x memakai lensa utama. */
    var redup = false
        private set
    var batas = Float.MAX_VALUE
        private set
    private var sejak = 0L

    fun ulang() { redup = false; batas = Float.MAX_VALUE; sejak = 0L }

    /** Telefoto terbukti jauh lebih gelap daripada lensa utama pada kegelapan ini. */
    fun tolak(gelap: Float) { batas = minOf(batas, gelap - 0.3f); redup = true; sejak = 0L }

    /** @param gelap [kegelapan] menurut lensa utama. True bila keputusannya baru berubah. */
    fun terima(jamMs: Long, gelap: Float): Boolean {
        val mau = gelap > if (redup) batas - 0.6f else batas
        if (mau == redup) { sejak = 0L; return false }
        if (sejak == 0L) sejak = jamMs
        if (jamMs - sejak < if (mau) 400 else 2500) return false
        redup = mau
        sejak = 0L
        return true
    }

    companion object {
        /** Selisih cahaya telefoto terhadap lensa utama (EV) karena bukaannya. */
        const val EV_TELE = 1f
        /** Dalam cahaya linear. Di atas ini penyamaan terang hanya membesarkan bintik, dan yang nyaris hitam tetap hitam. */
        const val KALI = 8f
    }
}

/** Dari lensa [kini] ke [tujuan] lebih cepat lewat lensa utama, asal lensa itu yang sedang siaga. */
fun perluSinggah(kini: Peran, tujuan: Peran, siaga: Peran?): Boolean =
    siaga == Peran.UTAMA && (kini == Peran.TELE && tujuan == Peran.ULTRA || kini == Peran.ULTRA && tujuan == Peran.TELE)

/** Mode Sinematik memakai 1080p 30 fps, yang didukung semua lensa V60. */
val VIDEO_SINEMATIK = PilihanVideo(1920, 1080, 30)

val DAFTAR_BUKAAN = listOf(1.4f, 1.8f, 2f, 2.2f, 2.8f, 3.2f, 4f, 4.5f, 5.6f, 6.3f, 8f, 11f, 16f)

/**
 * Satu tempat rekaman yang diisi ulang. [dariBaru] = memakai gambar sesudahnya, bukan yang sebelumnya. [x] = letaknya di antara keduanya.
 * @param cadangan zoomnya dibanding gambar di sisi satunya, atau null bila gambar itu tidak cukup lebar. Dipakai saat HP digeser cepat dan
 * bagian yang harus tampil sudah di luar gambar yang dipinjam; tanpa itu pengisinya tertahan di tepi, lalu gambar berikutnya melompat.
 */
class Isian(val dariBaru: Boolean, val x: Float, /** Zoomnya dibanding gambar yang dipakai. */ val besar: Float, val cadangan: Float? = null)

/**
 * Cara mengisi [kosong] tempat di antara dua gambar dengan zoom [zoomLama] dan [zoomBaru]. Yang dipakai adalah gambar terdekat, supaya
 * isinya paling lama berhenti separuh jarak itu. Gambar yang sudah dipotong tidak bisa dilihat lebih lebar daripada isinya ([ruangLama],
 * [ruangBaru] = zoom terkecil terhadapnya); kalau yang terdekat tidak cukup lebar, dipakai yang satunya.
 */
fun susunIsian(kosong: Int, zoomLama: Float, zoomBaru: Float, ruangLama: Float, ruangBaru: Float): List<Isian> = List(kosong) { i ->
    val x = (i + 1) / (kosong + 1f)
    val zoom = zoomLama * Math.pow((zoomBaru / zoomLama).toDouble(), x.toDouble()).toFloat()
    val lamaMuat = zoom / zoomLama >= ruangLama
    val baruMuat = zoom / zoomBaru >= ruangBaru
    val baru = if (x > 0.5f) baruMuat || !lamaMuat else !lamaMuat && baruMuat
    Isian(baru, x, zoom / if (baru) zoomBaru else zoomLama, if (!(if (baru) lamaMuat else baruMuat)) null else zoom / if (baru) zoomLama else zoomBaru)
}

/**
 * Pergeseran satu gambar pengisi. Selama lensa berganti, isi gambarnya digeser sedikit demi sedikit dari ([aX], [aY]) pada gambar
 * sebelumnya ke ([bX], [bY]) pada gambar sesudahnya. Tanpa ini pengisi berhenti di letak gambar yang dipinjamnya, lalu gambar berikutnya
 * melompat dua kali lipat. [x] = saat pengisi itu di antara keduanya (0..1), [sesudah] = gambar yang baru adalah bingkai sekian nomor
 * sesudahnya.
 */
class GeserIsian(aX: Float, aY: Float, bX: Float, bY: Float, x: Float, dariBaru: Boolean, sesudah: Int) {
    /** Pemilik gambar yang dipinjam dan gambar cadangannya: bingkai sekian nomor sesudah pengisi ini, 0 = yang sebelumnya. */
    val asal = if (dariBaru) sesudah else 0
    val asalCadangan = if (dariBaru) 0 else sesudah
    /** Untuk gambar yang dipinjam. */
    val x1 = (aX - bX) * if (dariBaru) x - 1f else x
    val y1 = (aY - bY) * if (dariBaru) x - 1f else x
    /** Untuk gambar di sisi satunya, yang menjadi cadangan. */
    val x2 = (aX - bX) * if (dariBaru) x else x - 1f
    val y2 = (aY - bY) * if (dariBaru) x else x - 1f
}

/**
 * Ukuran masukan model kedalaman (0 = paling rinci, 2 = paling ringan) menurut lamanya sekali hitung. Yang paling ringan sering salah
 * menilai bagian benda, sedangkan hasil yang terlambat masih bisa digeser mengikuti gerakan. Karena itu ia pilihan terakhir, dan
 * ditinggalkan lagi begitu yang sedang diperkirakan muat.
 */
fun ukuranKedalaman(ms: Float, ukuran: Int): Int = when {
    ukuran == 0 -> if (ms > 130f) 1 else 0
    ukuran == 1 -> if (ms < 45f) 0 else if (ms > 230f) 2 else 1
    else -> if (ms < 125f) 1 else 2
}

/** Jari-jari blur terbesar pada gambar 360 x 640. f/1,4 sangat kuat, f/16 hampir tajam. */
fun jariBlur(bukaan: Float): Float = minOf(22f, 38.4f * maxOf(0f, 1f / bukaan - 1f / 20f))

fun lajuBit(p: PilihanVideo, hevc: Boolean): Int {
    val dasar = p.lebar.toLong() * p.tinggi * p.fps
    val bitPerPiksel = if (p.lebar >= 3840) 0.2 else 0.29
    return (dasar * bitPerPiksel * if (hevc) 0.65 else 1.0).toInt()
}

// ---- Kontrol manual ----

fun daftarIso(min: Int, maks: Int): List<Int> =
    listOf(50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800)
        .filter { it in min..maks }.ifEmpty { listOf(min) }

private val PEMBAGI = listOf(12000, 8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320, 250, 200, 160, 125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3, 2)
private val DETIK = listOf(1, 2, 4, 8, 15, 30)

/** Daftar kecepatan rana (nanodetik), dari cepat ke lambat. */
fun daftarRana(minNs: Long, maksNs: Long): List<Long> =
    (PEMBAGI.map { 1_000_000_000L / it } + DETIK.map { it * 1_000_000_000L }).filter { it in minNs..maksNs }.ifEmpty { listOf(minNs) }

fun labelRana(ns: Long): String =
    if (ns >= 950_000_000L) "${(ns / 1e9).roundToInt()} dtk"
    else {
        val n = 1e9 / ns
        val dekat = PEMBAGI.minBy { abs(it - n) }
        "1/${if (abs(dekat - n) / n < 0.04) dekat else n.roundToInt()}"
    }

fun labelEv(langkah: Int, besar: Float): String {
    val v = ((langkah * besar) * 10).roundToInt()
    val tanda = if (v > 0) "+" else if (v < 0) "−" else ""
    return "$tanda${abs(v) / 10},${abs(v) % 10}"
}

/** 0 = tak hingga, 1 = terdekat. Dikuadratkan karena jarak dekat butuh gerak lebih halus. */
fun fokusDariGeser(t: Float, dioptriMaks: Float): Float = t.toDouble().pow(2.0).toFloat() * dioptriMaks

fun labelFokus(dioptri: Float): String = when {
    dioptri < 0.05f -> "∞"
    dioptri <= 1f -> "${((10 / dioptri).roundToInt() / 10f).toString().replace('.', ',')} m"
    else -> "${(100 / dioptri).roundToInt()} cm"
}

/** Pratinjau dibatasi 1/15 detik supaya tetap lancar; ISO dinaikkan sebagai gantinya. */
fun pajananPratinjau(ranaNs: Long, iso: Int, isoMaks: Int, batasNs: Long = 1_000_000_000L / 15): Pair<Long, Int> {
    if (ranaNs <= batasNs) return ranaNs to iso
    return batasNs to (iso.toDouble() * ranaNs / batasNs).coerceAtMost(isoMaks.toDouble()).toInt()
}

fun labelDurasi(ms: Long): String {
    val d = ms / 1000
    return if (d >= 3600) "%d:%02d:%02d".format(d / 3600, d / 60 % 60, d % 60) else "%02d:%02d".format(d / 60, d % 60)
}

// ---- Penstabil video ----

enum class Stabil(val label: String) { MATI("Mati"), STABIL("Stabil"), HORIZON("Kunci horizon") }

/** Kunci horizon membutuhkan ruang di sekeliling gambar untuk berputar, jadi hasilnya 1080p. */
val VIDEO_HORIZON = PilihanVideo(1920, 1080, 30)

/** Tepi yang disisihkan supaya gambar bisa digeser melawan goyangan. */
const val POTONG_STABIL = 1.15f
/** Bagian sisi pendek gambar yang ditempati lingkaran putar pada kunci horizon. */
const val LINGKARAN_HORIZON = 0.92f
private const val DIAGONAL_16_9 = 18.357559f

/**
 * Ukuran penampung bingkai dan luas keluaran.
 * [cara] 1 stabil, 2 kunci horizon. [lebar] x [tinggi] ukuran penampung (piksel, HP tegak).
 * [luasX], [luasY] luas penampung dan [keluarX], [keluarY] luas keluaran, terhadap sisi panjang gambar lensa.
 * [tunda] = banyaknya bingkai yang dilihat ke depan oleh rekaman.
 */
data class SusunanStabil(
    val cara: Int, val lebar: Int, val tinggi: Int, val luasX: Float, val luasY: Float,
    val keluarX: Float, val keluarY: Float, val tunda: Int, val fps: Int,
)

private fun genap(v: Float) = (v / 2).roundToInt() * 2

/** @param rasio sisi pendek / sisi panjang aliran kamera, yang tersempit di antara semua lensa */
fun susunStabil(cara: Stabil, v: PilihanVideo, rasio: Float, sinema: Boolean, hemat: Boolean = false): SusunanStabil {
    val besar = if (hemat && !sinema) 0.75f else 1f // GPU kewalahan: simpan bingkai sedikit lebih kecil
    // Sinematik menyimpan salinannya sendiri, jadi boleh melihat setengah detik ke depan. Yang lain menahan gambar kamera, dan jumlahnya terbatas.
    val tunda = if (v.fps > 30 || sinema) 16 else if (v.lebar >= 3840) 8 else 10
    if (cara == Stabil.HORIZON && !sinema) {
        val sisi = v.tinggi / 9f * DIAGONAL_16_9 / LINGKARAN_HORIZON * besar
        val jari = rasio * LINGKARAN_HORIZON
        return SusunanStabil(2, genap(sisi), genap(sisi), rasio, rasio, jari * 9 / DIAGONAL_16_9, jari * 16 / DIAGONAL_16_9, tunda, v.fps)
    }
    val lebarnya = if (sinema) 9f / 16 else rasio
    val t = if (sinema) 2160f else minOf(3840f, v.lebar * POTONG_STABIL) * besar
    return SusunanStabil(1, genap(t * lebarnya), genap(t), lebarnya, 1f, 9f / 16 / POTONG_STABIL, 1 / POTONG_STABIL, tunda, v.fps)
}

/**
 * Matriks (kolom demi kolom) dari titik pada gambar tegak (0..1, nol di kiri bawah, kamera depan seperti cermin)
 * ke titik pada buffer sensor. SurfaceTexture memberikannya sendiri, sedangkan ImageReader tidak.
 * [kiri], [atas], [lebar], [tinggi] = bagian buffer yang berisi gambar, 0..1.
 */
fun matriksSensor(sudutSensor: Int, depan: Boolean, kiri: Float = 0f, atas: Float = 0f, lebar: Float = 1f, tinggi: Float = 1f): FloatArray {
    // Kolom dan baris pada gambar tegak dihitung dari kiri atas: X = x0 + xs * sx, Y = 1 - sy
    val x0 = if (depan) 1f else 0f
    val xs = if (depan) -1f else 1f
    // u = u0 + ux * sx + uy * sy, demikian juga v
    val (u, v) = when ((sudutSensor % 360 + 360) % 360) {
        90 -> floatArrayOf(1f, 0f, -1f) to floatArrayOf(1f - x0, -xs, 0f)
        180 -> floatArrayOf(1f - x0, -xs, 0f) to floatArrayOf(0f, 0f, 1f)
        270 -> floatArrayOf(0f, 0f, 1f) to floatArrayOf(x0, xs, 0f)
        else -> floatArrayOf(x0, xs, 0f) to floatArrayOf(1f, 0f, -1f)
    }
    return floatArrayOf(
        u[1] * lebar, v[1] * tinggi, 0f, 0f,
        u[2] * lebar, v[2] * tinggi, 0f, 0f,
        0f, 0f, 1f, 0f,
        kiri + u[0] * lebar, atas + v[0] * tinggi, 0f, 1f,
    )
}

/** Ukuran aliran dari kamera. */
data class Ukuran(val lebar: Int, val tinggi: Int)

/**
 * Aliran 4:3 memberi ruang gerak lebih lebar daripada 16:9. Mengembalikan null bila lensa tidak punya yang cukup rinci,
 * sehingga ukuran video biasa yang dipakai. [tersedia] hanya berisi ukuran yang sanggup dikirim secepat video.
 */
fun aliranStabil(tersedia: List<Ukuran>, v: PilihanVideo, cara: Stabil, sinema: Boolean): Ukuran? {
    val lebar43 = tersedia.filter { abs(it.lebar * 3f / (it.tinggi * 4f) - 1f) < 0.02f && it.lebar <= 4200 }
    val butuh = when {
        cara == Stabil.HORIZON && !sinema -> v.tinggi / 9f * DIAGONAL_16_9 / LINGKARAN_HORIZON * 4 / 3
        sinema -> 2160f
        else -> v.lebar * POTONG_STABIL
    }
    val pilih = lebar43.filter { it.lebar >= butuh * 0.99f }.minByOrNull { it.lebar } ?: lebar43.maxByOrNull { it.lebar } ?: return null
    val paling = if (v.lebar >= 3840) 3600 else 1900
    return pilih.takeIf { it.lebar >= paling }
}

/**
 * Yang dilihat sebuah lensa: setengah luas pandang (tangen) tanpa zoom, arah baca sensor ([arahBaca]),
 * apakah jamnya sama dengan jam sensor gerak, dan matriks dari gambar tegak ke buffer sensor ([matriksSensor]).
 */
class Pandangan(val panjang: Float, val pendek: Float, val baca: Int, val depan: Boolean, val jamNyata: Boolean, val matriks: FloatArray)

/** Arah baca sensor pada gambar tegak: -1 bila baris pertama ada di kanan. */
fun arahBaca(sudutSensor: Int, depan: Boolean): Int = if ((sudutSensor == 270) == depan) -1 else 1

// ---- Tirai ----

/** Kaburkan gambar kecil [p] (ARGB, [l] x [t]) di tempat: dua kali rata-rata geser sejauh [jari] titik ke tiap arah. */
fun buramkan(p: IntArray, l: Int, t: Int, jari: Int) {
    val baris = IntArray(maxOf(l, t))
    fun geser(awal: Int, langkah: Int, n: Int) {
        for (i in 0 until n) baris[i] = p[awal + i * langkah]
        var r = 0; var g = 0; var b = 0
        fun tambah(i: Int, kali: Int) { val c = baris[i.coerceIn(0, n - 1)]; r += kali * (c shr 16 and 255); g += kali * (c shr 8 and 255); b += kali * (c and 255) }
        for (i in -jari..jari) tambah(i, 1)
        val lebar = 2 * jari + 1
        for (i in 0 until n) {
            p[awal + i * langkah] = (255 shl 24) or ((r + jari) / lebar shl 16) or ((g + jari) / lebar shl 8) or ((b + jari) / lebar)
            tambah(i + jari + 1, 1); tambah(i - jari, -1)
        }
    }
    repeat(2) {
        for (y in 0 until t) geser(y * l, 1, l)
        for (x in 0 until l) geser(x, l, t)
    }
}

/**
 * Zoom mengikuti waktu bingkai dipotret, bukan saat bingkai itu sempat diolah, supaya langkahnya rata di video. Selisih kedua waktu itu
 * dikunci selama zoom bergerak, juga ketika lensa yang memandu berganti. Bila antreannya terkejar selagi zoom bergerak, selisihnya
 * dikurangi pelan-pelan; kalau tidak, bingkainya mendahului jam yang sebenarnya, lalu melompat begitu gerakannya selesai.
 */
class JamZoom {
    /** Selisihnya sekarang (nanodetik). */
    var jeda = 0L
        private set

    fun saat(dipotret: Long, jam: Long, bergerak: Boolean): Long {
        val ini = jam - dipotret
        // Satu bingkai yang tertahan belum berarti lensanya memang lambat: kalau langsung diikuti, zoom yang diminta selama itu mulai di tengah jalan
        if (!bergerak || jeda == 0L) jeda = if (jeda == 0L || jeda - ini > 60_000_000L) ini else jeda + (ini - jeda) / 8
        else if (ini < jeda) jeda -= minOf(jeda - ini, 4_000_000L)
        return dipotret + jeda
    }
}

/**
 * Utas yang dikejar waktu kadang terus ditaruh Android di inti yang sedang dipakai pekerjaan lain: di detik 32 log 7.2 pelacak Sinematik
 * yang hitungannya 9 ms menunggu 90 ms di inti 5, 22 bingkai berturut-turut, padahal inti lain ada. Inti seperti itu dihindari sebentar.
 * Selagi kamera kedua dibuka semua inti cepatnya bisa penuh (detik 14 log 7.3: 36 sampai 116 ms di kelimanya). Saat itu inti kecil pun
 * lebih cepat, walau hitungannya di sana 20 ms, jadi inti mana saja boleh dipakai.
 */
class PenghindarInti {
    /** Inti cepat yang sedang dihindari, satu bit per inti; [SEMUA] = tidak perlu di inti cepat. */
    var hindari = 0L
        private set
    private var sampai = 0L

    /**
     * @param jam milidetik, [tunggu] lama pekerjaan terakhir menunggu giliran di [inti] (milidetik)
     * @return inti yang harus dihindari mulai sekarang (0 = tidak ada lagi), null bila tidak berubah
     */
    fun lapor(jam: Long, tunggu: Float, inti: Int): Long? {
        if (tunggu > LAMA) {
            sampai = jam + SEBENTAR
            val ini = 1L shl inti.coerceIn(0, 62)
            val baru = if (hindari and ini != 0L) hindari else if (java.lang.Long.bitCount(hindari) >= 2) SEMUA else hindari or ini
            return if (baru == hindari) null else baru.also { hindari = it }
        }
        return if (hindari != 0L && jam >= sampai) 0L.also { hindari = 0L } else null
    }

    companion object { const val SEMUA = -1L; private const val LAMA = 35f; private const val SEBENTAR = 1500L }
}

/**
 * Memilih tempat utas layar dari lamanya ia mengantre. Di inti cepat ia berebut dengan utas gambar, pelacak, dan model kedalaman: sesudah
 * 25 detik merekam (7.3) antreannya naik dari 1 menjadi 6 ms tiap gambar, dan layarnya turun dari 60 ke 50 gambar per detik. Pekerjaannya
 * sendiri hanya 2 ms, jadi inti kecil yang kosong bisa lebih cepat. Mana yang lebih baik dicoba dan diukur, bukan diduga.
 */
class PilihanInti {
    /** Sedang dibatasi ke inti cepat. */
    var diCepat = true
        private set
    private var sebelumnya = 0f
    private var bolehCoba = 0L
    private var buruk = 0
    /** Percobaan yang gagal diulang makin jarang: di V60 (7.4) sebelas kali dicoba, tidak sekali pun lebih baik. */
    private var ulangi = ULANGI

    /**
     * Laporkan satu potongan waktu, sekitar satu detik.
     * @param jam milidetik, [antre] lamanya mengantre tiap gambar, [jalan] lamanya berjalan tiap gambar (milidetik)
     * @return true bila tempatnya baru saja diganti
     */
    fun lapor(jam: Long, antre: Float, jalan: Float): Boolean {
        val biaya = antre + jalan
        if (sebelumnya > 0f) {
            val tetap = biaya < sebelumnya * 0.8f
            sebelumnya = 0f
            ulangi = if (tetap) ULANGI else minOf(ulangi * 2, PALING_JARANG)
            bolehCoba = jam + ulangi
            if (tetap) return false
            diCepat = !diCepat
            return true
        }
        // Sekali saja belum berarti: sedetik selagi kamera lain dibuka memang ramai di mana-mana
        buruk = if (antre < BURUK) 0 else buruk + 1
        if (buruk < 2 || jam < bolehCoba) return false
        buruk = 0
        sebelumnya = biaya
        diCepat = !diCepat
        return true
    }

    private companion object { const val BURUK = 3f; const val ULANGI = 6000L; const val PALING_JARANG = 60_000L }
}

/**
 * Apakah peta kedalaman berikutnya sebaiknya yang rinci. Peta kecil yang cepat sering keliru pada benda dekat di tempat redup: mikrofon dan
 * lemari di belakangnya mendapat jarak yang sama, sehingga latarnya tetap tajam dan lensanya berfokus ke lemari (video 7.6). Peta rinci
 * jarang keliru, tetapi lebih dari dua kali lebih lama. Karena itu ia dipakai begitu bendanya sudah dipegang ([objek]) dan pemandangannya
 * itu-itu saja; selagi mencari, zoom, atau pindah tempat ([asing] = bagian gambar yang belum pernah dilihat) yang dipakai tetap yang cepat.
 */
fun petaRinci(objek: Boolean, asing: Float, tenang: Long): Boolean = objek && asing <= 0.2f && tenang >= 1000

/** Jarak antara dua peta rinci (milidetik), lihat [jedaKedalaman]. */
fun jedaRinci(rata: Float): Float = maxOf(1700f, rata * 1.9f)

/**
 * Jarak antara dua hitungan peta kedalaman (milidetik). [rata] = lama sekali hitung, [panas] = tingkat panas HP menurut Android, [tenang] =
 * sudah berapa lama zoom dan lensanya tidak berubah, [asing] = bagian gambar yang belum pernah dilihat modelnya. Pekerjaan ini separuh dari
 * seluruh beban prosesor aplikasi, dan selama ia berjalan telefoto V60 kehilangan gambar lima kali lebih sering: hampir satu untuk tiap
 * hitungan (log 7.6). Di antara dua hitungan petanya tetap mengikuti gerakan, jadi selagi pemandangannya itu-itu saja ia cukup jarang.
 *
 * Jarak yang rapat dulu hanya dilonggarkan saat HP-nya panas. Akibatnya HP yang dingin malah lebih sering kehilangan gambar: di log 7.9
 * modelnya berjalan 54% dari waktu dan telefoto kehilangan 5,4% gambarnya, sedangkan di log 7.8 yang lebih panas 40% dan 1,5%. Diputar ulang
 * dengan jadwal yang longgar, blurnya di kedua video itu sama rapinya.
 */
fun jedaKedalaman(rata: Float, panas: Int, tenang: Long, asing: Float): Float {
    val biasa = maxOf(150f, rata * 1.6f)
    return if (tenang < 2000 || asing > 0.35f && panas < 3) biasa else maxOf(biasa, if (asing > 0.1f) 650f else 800f)
}
