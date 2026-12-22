package id.tjktskamuda.kamerav60pro

import java.util.Locale
import kotlin.math.roundToInt

/** Bagian yang ikut bekerja selama satu uji. */
enum class Beban(val label: String) { KAMERA("kamera saja"), LAYAR("tanpa merekam"), REKAM(""), LANGSUNG("kamera langsung ke perekam") }

/**
 * Cara kamera, GPU, dan perekam disusun untuk video. Tiap HP lancar dengan cara yang berbeda, dan hanya bisa diketahui
 * dengan mencobanya di HP itu; lihat uji kelancaran di Pengaturan.
 */
data class Resep(
    /** Aliran 4:3 yang lebih luas daripada videonya; selain itu 16:9 seukuran videonya. */
    val luas: Boolean,
    /** 0 = aliran kamera untuk GPU, 1 = ditandai juga untuk perekam video, 2 = juga meminta kegunaan VIDEO_RECORD. */
    val guna: Int = 0,
    /** Pratinjau digambar lebih kecil dan layar 60 Hz. */
    val hemat: Boolean = false,
    /** Kamera tidak merapikan bintik dan tepi, sehingga lebih cepat tetapi lebih kasar. */
    val ringan: Boolean = false,
    /** Gambar per detik bila bukan yang diminta pengguna. */
    val fps: Int? = null,
    val stabil: Boolean = true,
    val beban: Beban = Beban.REKAM,
    val hevc: Boolean? = null,
) {
    val nama: String get() = listOfNotNull(
        if (beban == Beban.LANGSUNG) null else if (luas) "4:3" else "16:9",
        when (guna) { 1 -> "aliran video"; 2 -> "aliran rekam"; else -> null },
        if (hemat) "layar hemat" else null, if (ringan) "olah ringan" else null, fps?.let { "$it gambar/detik" }, if (stabil || beban != Beban.REKAM) null else "tanpa penstabil",
        hevc?.let { if (it) "H.265" else "H.264" }, beban.label.ifEmpty { null },
    ).joinToString(", ")

    fun tulis() = "${if (luas) 1 else 0};$guna;${if (hemat) 1 else 0};${if (ringan) 1 else 0};${fps ?: 0}"

    companion object {
        fun baca(s: String?): Resep? = s?.split(';')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 5 && it[1] in 0..2 && it[4] in intArrayOf(0, 24) }
            ?.let { Resep(it[0] == 1, it[1], it[2] == 1, it[3] == 1, it[4].takeIf { f -> f > 0 }) }
    }
}

/** Dicoba berurutan. Yang pertama hanya mengukur kesanggupan kamera; sisanya calon yang bisa dipakai. */
val RESEP_UJI = listOf(
    Resep(luas = false, stabil = true, beban = Beban.KAMERA),
    Resep(luas = false, guna = 1, beban = Beban.KAMERA),
    Resep(luas = false, beban = Beban.LAYAR),
    Resep(luas = false),
    Resep(luas = false, guna = 1),
    Resep(luas = false, guna = 2),
    Resep(luas = true),
    Resep(luas = true, guna = 1),
    Resep(luas = false, stabil = false),
    Resep(luas = false, beban = Beban.LANGSUNG),
)

/** Gambar yang hilang sebanyak ini mulai terlihat tersendat. */
const val BATAS_HILANG = 0.04f

/**
 * Setelah calon terbaik diketahui: apakah layar hemat atau perekam yang lain membuatnya lebih lancar lagi. Bila masih
 * tersendat, dicoba juga yang mengorbankan mutu: olah ringan, dan 24 gambar per detik yang jaraknya rata.
 */
fun resepLanjutan(h: HasilUji, hevc: Boolean, bisa24: Boolean): List<Resep> {
    val r = h.resep
    val biasa = listOf(r.copy(hemat = true), r.copy(hevc = !hevc))
    return if (h.hilang <= BATAS_HILANG) biasa else biasa + listOfNotNull(r.copy(ringan = true), if (bisa24) r.copy(fps = 24) else null)
}

/** @param hilang bagian bingkai yang hilang, 0..1. [gagal] = alasan uji ini tidak bisa dijalankan. */
class HasilUji(val resep: Resep, val laju: Float, val hilang: Float, val rinci: String = "", val gagal: String? = null) {
    fun baris() = resep.nama + ": " + (gagal ?: String.format(Locale.ROOT, "%.1f/detik, hilang %d%%", laju, (hilang * 100).roundToInt()).replace('.', ',')) +
        if (rinci.isEmpty()) "" else " ($rinci)"
}

/** Yang paling sedikit kehilangan bingkai. Selisih kecil dimenangkan oleh cara yang tidak mengorbankan apa-apa. */
fun resepTerbaik(hasil: List<HasilUji>): HasilUji? = hasil
    .filter { it.gagal == null && it.resep.beban == Beban.REKAM && it.resep.stabil && it.resep.hevc == null }
    .minByOrNull { it.hilang * 100 + (if (it.resep.luas) 0f else 0.8f) + (if (it.resep.hemat) 1.5f else 0f) + (if (it.resep.ringan) 2f else 0f) + (if (it.resep.fps != null) 3f else 0f) + it.resep.guna * 0.1f }

/** Laju dan bagian yang hilang dari stempel waktu bingkai (mikrodetik) di dalam berkas video. */
fun nilaiWaktu(us: LongArray, fps: Int): Pair<Float, Float>? {
    if (us.size < 10) return null
    val t = us.sortedArray()
    var hilang = 0
    for (i in 1 until t.size) hilang += (((t[i] - t[i - 1]) * fps / 1e6).roundToInt() - 1).coerceAtLeast(0)
    return (t.size - 1) * 1e6f / (t.last() - t.first()) to hilang.toFloat() / (t.size + hilang)
}
