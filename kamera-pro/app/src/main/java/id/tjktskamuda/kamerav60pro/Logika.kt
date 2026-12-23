package id.tjktskamuda.kamerav60pro

import kotlin.math.abs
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

fun batasZoom(depan: Boolean, tersedia: Set<Peran>): ClosedFloatingPointRange<Float> =
    if (depan) 1f..5f
    else (if (Peran.ULTRA in tersedia) ZOOM_MIN else 1f)..(if (Peran.TELE in tersedia) 30f else 10f)

// ---- Pergantian lensa ----

/** Dekati [tujuan] secara halus pada skala zoom (logaritmik), supaya kecepatannya terasa rata. */
fun dekati(kini: Float, tujuan: Float, dt: Float, tau: Float): Float {
    if (kini <= 0f || abs(ln(tujuan / kini)) < 0.0025f) return tujuan
    return kini * (tujuan / kini).pow(1f - exp(-dt / tau))
}

/**
 * Bagian gambar yang diambil (0..1) agar sebuah lensa tampak pada zoom [tampil].
 * [lensa] adalah zoom bingkai lensa itu sendiri; lensa tidak bisa menampilkan yang lebih lebar darinya.
 */
fun bagianTampil(lensa: Float, tampil: Float): Float = (lensa / tampil).coerceIn(0.02f, 1f)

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

/** Mode Sinematik memakai 1080p 30 fps, yang didukung semua lensa V60. */
val VIDEO_SINEMATIK = PilihanVideo(1920, 1080, 30)

val DAFTAR_BUKAAN = listOf(1.4f, 1.8f, 2f, 2.2f, 2.8f, 3.2f, 4f, 4.5f, 5.6f, 6.3f, 8f, 11f, 16f)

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
    val tunda = if (v.fps > 30) 16 else if (v.lebar >= 3840) 8 else 10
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
