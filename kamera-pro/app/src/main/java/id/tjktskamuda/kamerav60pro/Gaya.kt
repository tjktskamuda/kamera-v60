package id.tjktskamuda.kamerav60pro

import kotlin.math.abs

/**
 * Photographic Styles. Berbeda dari filter, tiap gaya bisa diatur dengan tiga angka: Tone (gelap terangnya),
 * Color (kejenuhan warnanya), dan Palette (seberapa kuat karakter gayanya). Rona kulit dijaga di shader.
 * Hasilnya sebuah [Filter], sehingga foto, video, Sinematik, dan penstabil memakainya lewat jalur yang sama.
 */
class Gaya(
    val id: String, val nama: String,
    val dasar: FloatArray, val nada: FloatArray, val bayangan: FloatArray, val sorotan: FloatArray, val warna: FloatArray,
    val hitamPutih: Boolean = false,
)

private val WARNA_RATA = FloatArray(18)

val DAFTAR_GAYA: List<Gaya> = listOf(
    Gaya("standar", "Standar", floatArrayOf(0f, 0f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 1f), FloatArray(4), FloatArray(4), WARNA_RATA),
    Gaya("vibrant", "Vibrant", floatArrayOf(0.04f, 0.16f, 1.16f, 0.3f), floatArrayOf(0.04f, 0f, 0f, 1f), FloatArray(4), FloatArray(4),
        // merah, kuning, hijau, sian, biru, ungu: geser rona, kejenuhan, kecerahan
        floatArrayOf(0f, 0.06f, 0f, 0f, 0.08f, 0.02f, 0.006f, 0.12f, 0f, 0f, 0.08f, -0.02f, 0f, 0.12f, -0.04f, 0f, 0f, 0f)),
    Gaya("natural", "Natural", floatArrayOf(0.02f, -0.06f, 0.9f, 0f), floatArrayOf(0.1f, 0f, 0.008f, 0.99f),
        floatArrayOf(0.02f, 0.012f, 0f, 0.5f), FloatArray(4),
        floatArrayOf(0f, -0.04f, 0f, 0f, -0.06f, 0f, -0.012f, -0.14f, 0f, 0f, -0.08f, 0f, 0f, -0.08f, 0f, 0f, -0.05f, 0f)),
    Gaya("luminous", "Luminous", floatArrayOf(0.3f, -0.08f, 0.94f, 0.05f), floatArrayOf(-0.08f, 0.12f, 0.02f, 1f),
        floatArrayOf(0.02f, 0f, 0.035f, 0.6f), floatArrayOf(0.02f, 0f, 0.012f, 0.6f),
        floatArrayOf(0f, 0f, 0.04f, 0f, -0.06f, 0.03f, 0.01f, -0.2f, 0.03f, 0f, -0.08f, 0.03f, 0f, 0f, 0.02f, 0f, 0f, 0.02f)),
    Gaya("dramatic", "Dramatic", floatArrayOf(-0.1f, 0.42f, 0.86f, 0f), floatArrayOf(-0.18f, 0f, 0f, 0.98f),
        floatArrayOf(-0.02f, 0.008f, 0.03f, 0.7f), floatArrayOf(0.02f, 0.01f, -0.01f, 0.4f),
        floatArrayOf(0f, 0f, -0.02f, 0f, -0.1f, -0.02f, 0.02f, -0.24f, -0.06f, 0f, 0.02f, -0.06f, 0f, 0.06f, -0.1f, 0f, -0.1f, 0f)),
    Gaya("quiet", "Quiet", floatArrayOf(0.06f, -0.14f, 0.6f, 0f), floatArrayOf(0.06f, 0f, 0.035f, 0.965f),
        floatArrayOf(0.012f, 0.008f, 0.012f, 0.6f), FloatArray(4),
        floatArrayOf(0f, 0f, 0f, 0f, -0.05f, 0f, -0.01f, -0.18f, 0.02f, 0f, -0.1f, 0f, 0f, -0.1f, 0.02f, 0f, 0f, 0f)),
    Gaya("cozy", "Cozy", floatArrayOf(0f, 0.14f, 1f, 0f), floatArrayOf(0.34f, 0f, 0.012f, 0.98f),
        floatArrayOf(0.03f, 0.008f, -0.02f, 0.7f), floatArrayOf(0.02f, 0.008f, -0.02f, 0.5f),
        floatArrayOf(0f, 0.04f, 0f, -0.035f, 0.04f, 0f, -0.15f, -0.08f, -0.02f, -0.03f, -0.25f, -0.04f, -0.01f, -0.2f, -0.04f, 0f, -0.1f, 0f)),
    Gaya("hitamputih", "Hitam Putih", floatArrayOf(0f, 0.2f, 1f, 0f), floatArrayOf(0f, 0f, 0.008f, 1f), FloatArray(4), FloatArray(4), WARNA_RATA, hitamPutih = true),
)

/** [tone] dan [color] -100..100, [palette] 0..100. */
data class SetelanGaya(val id: String = "standar", val tone: Int = 0, val color: Int = 0, val palette: Int = 100) {
    val gaya get() = DAFTAR_GAYA.firstOrNull { it.id == id } ?: DAFTAR_GAYA[0]
    val standar get() = gaya === DAFTAR_GAYA[0]
    /** Tidak mengubah apa pun. */
    val netral get() = tone == 0 && color == 0 && (standar || palette == 0)
    fun tulis() = "$tone;$color;$palette"
}

fun bacaGaya(id: String?, isi: String?): SetelanGaya {
    val g = DAFTAR_GAYA.firstOrNull { it.id == id } ?: return SetelanGaya()
    val v = isi?.split(';')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 3 } ?: return SetelanGaya(g.id)
    return SetelanGaya(g.id, v[0].coerceIn(-100, 100), v[1].coerceIn(-100, 100), v[2].coerceIn(0, 100))
}

/** Titik di kotak geser (0..1 dari kiri atas) menjadi Color dan Tone. Dekat garis tengah dianggap tepat nol. */
fun gayaDariKotak(x: Float, y: Float): Pair<Int, Int> {
    fun nilai(v: Float) = (v * 200 - 100).let { Math.round(it).coerceIn(-100, 100) }.let { if (abs(it) <= 4) 0 else it }
    return nilai(x) to nilai(1f - y)
}

private fun campur(a: FloatArray, b: FloatArray, t: Float) = FloatArray(a.size) { a[it] + (b[it] - a[it]) * t }

/** Gaya sebagai filter berkekuatan penuh; bila netral, sama dengan tanpa filter supaya GPU tidak bekerja sia-sia. */
fun filterGaya(s: SetelanGaya): Filter {
    val asli = DAFTAR_FILTER[0]
    if (s.netral) return asli
    val g = s.gaya
    val p = if (s.standar) 0f else s.palette / 100f
    return Filter("gaya-${g.id}", "Gaya", g.nama,
        campur(asli.dasar, g.dasar, p), campur(asli.nada, g.nada, p), campur(asli.bayangan, g.bayangan, p), campur(asli.sorotan, g.sorotan, p),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.3f, 0.59f, 0.11f), campur(asli.warna, g.warna, p),
        // Hitam putih memudar masuk mengikuti Palette, dan di sana tidak ada kulit yang perlu dijaga
        gaya = floatArrayOf(s.tone / 100f, s.color / 100f, if (g.hitamPutih) p else 0f, if (g.hitamPutih) 1f else 2f))
}
