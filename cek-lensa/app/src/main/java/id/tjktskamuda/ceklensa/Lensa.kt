package id.tjktskamuda.ceklensa

import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Logika murni (tanpa kelas Android) supaya bisa diuji otomatis. */

enum class Kelas(val nama: String, val zoom: String) {
    ULTRA("Ultra-wide", "0,6×"),
    UTAMA("Utama", "1×"),
    TELE("Telefoto", "3×"),
}

private const val DIAGONAL_35MM = 43.27f

/** Panjang fokus setara 35 mm. Null bila data sensornya tidak wajar. */
fun fokusSetara(fokusMm: Float?, lebarMm: Float?, tinggiMm: Float?): Float? {
    if (fokusMm == null || lebarMm == null || tinggiMm == null) return null
    val diagonal = hypot(lebarMm, tinggiMm)
    if (fokusMm <= 0f || diagonal <= 0f) return null
    return fokusMm * DIAGONAL_35MM / diagonal
}

/** Sudut pandang diagonal dalam derajat. */
fun sudutPandang(setara: Float): Int =
    Math.toDegrees(2.0 * atan(DIAGONAL_35MM / 2.0 / setara)).roundToInt()

/** V60: ultra-wide sekitar 16 mm, utama 23 mm, telefoto 73 mm. */
fun kelasDariSetara(setara: Float?): Kelas? = when {
    setara == null -> null
    setara < 19.5f -> Kelas.ULTRA
    setara < 45f -> Kelas.UTAMA
    else -> Kelas.TELE
}

/**
 * Lensa mana yang sebenarnya bekerja saat zoom diubah.
 * Null berarti tidak ada bukti lensa berganti, jadi dianggap zoom digital.
 */
fun kelasDariZoom(rasio: Float, kelasLensaAktif: Kelas?, fokusSaatZoom: Float?, fokusUtama: Float?): Kelas? {
    if (kelasLensaAktif != null) return kelasLensaAktif
    if (fokusSaatZoom != null && fokusUtama != null && fokusUtama > 0f) {
        val beda = fokusSaatZoom / fokusUtama
        if (rasio > 1f && beda > 1.15f) return Kelas.TELE
        if (rasio < 1f && beda < 0.87f) return Kelas.ULTRA
    }
    // Rasio di bawah 1 tidak mungkin dicapai dengan memotong gambar lensa utama.
    return if (rasio < 0.95f) Kelas.ULTRA else null
}

fun fps(jumlahBingkai: Int, durasiNs: Long): Float =
    if (jumlahBingkai < 2 || durasiNs <= 0) 0f else (jumlahBingkai - 1) * 1_000_000_000f / durasiNs

fun desimal(nilai: Float, angka: Int = 1): String =
    String.format(java.util.Locale.ROOT, "%.${angka}f", nilai).replace('.', ',')

fun megapiksel(lebar: Int, tinggi: Int): String {
    val mp = lebar.toLong() * tinggi / 1_000_000f
    return if (mp >= 10f) "${mp.roundToInt()} MP" else "${desimal(mp)} MP"
}

enum class Jalur(val urutan: Int) { LANGSUNG(0), TERSEMBUNYI(1), FISIK(2), ZOOM(3) }

/** Satu cara membuka lensa. */
data class Rute(
    val jalur: Jalur,
    val idBuka: String,
    val idFisik: String? = null,
    val zoom: Float? = null,
) {
    val penjelasan: String
        get() = when (jalur) {
            Jalur.LANGSUNG -> "ID $idBuka, dibuka langsung"
            Jalur.TERSEMBUNYI -> "ID $idBuka, tidak didaftarkan sistem"
            Jalur.FISIK -> "Lensa fisik $idFisik lewat ID $idBuka"
            Jalur.ZOOM -> "Zoom ${desimal(zoom ?: 1f)}× pada ID $idBuka"
        }
}

enum class Status { MASUK, GELAP, GAGAL }

data class RingkasanRute(val rute: Rute, val kelas: Kelas?, val status: Status)

/** Jalur terbaik untuk satu kelas lensa: gambar masuk lebih dulu, lalu jalur yang paling langsung. */
fun <T> jalurTerbaik(semua: List<T>, kelas: Kelas, ringkas: (T) -> RingkasanRute): T? =
    semua.filter { ringkas(it).let { r -> r.kelas == kelas && r.status != Status.GAGAL } }
        .minWithOrNull(compareBy({ ringkas(it).status.ordinal }, { ringkas(it).rute.jalur.urutan }))
