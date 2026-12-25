package id.tjktskamuda.kamerav60pro

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

// Tiap lensa punya sensor dan pengolah gambar sendiri, sehingga terang dan ronanya berbeda walau adegannya sama.
// Saat lensa berganti, gambar lensa lama dan baru dibandingkan pada bagian yang sama, lalu lensa baru disamakan.
// Patokannya selalu lensa utama. Berkas ini hanya berisi hitungan, tanpa Android, supaya bisa diuji.

private const val MERAH = 0.2126f
private const val HIJAU = 0.7152f
private const val BIRU = 0.0722f

/**
 * Penguatan per warna dalam cahaya linear: x menjadi g·x / (1 + (g − 1)·x).
 * Hitam dan putih tetap di tempatnya, jadi bagian terang tidak terbakar.
 */
data class Koreksi(val r: Float, val g: Float, val b: Float) {
    /** Penguatan terang keseluruhan. */
    val terang get() = exp(MERAH * ln(r) + HIJAU * ln(g) + BIRU * ln(b))
    val berarti get() = selisih(NETRAL) > 0.05f

    /** Perbedaan terbesar di antara ketiga warna (0,05 kira-kira 5%). */
    fun selisih(k: Koreksi) = maxOf(abs(ln(r / k.r)), abs(ln(g / k.g)), abs(ln(b / k.b)))

    fun menuju(k: Koreksi, t: Float) = Koreksi(r * exp(ln(k.r / r) * t), g * exp(ln(k.g / g) * t), b * exp(ln(k.b / b) * t))

    /** Sebagian saja: [bobotTerang] untuk terang, [bobotWarna] untuk rona (0..1). */
    fun sebagian(bobotTerang: Float, bobotWarna: Float): Koreksi {
        val t = ln(terang)
        fun satu(v: Float) = exp(t * bobotTerang + (ln(v) - t) * bobotWarna)
        return Koreksi(satu(r), satu(g), satu(b))
    }

    /** Jangan percaya hasil yang tidak masuk akal. */
    fun batasi(): Koreksi {
        val t = ln(terang)
        // Di tempat redup ultra-wide dan telefoto V60 lima sampai enam kali lebih gelap (linear) daripada lensa utama
        val terangAman = t.coerceIn(-2.1f, 2.1f)
        fun satu(v: Float) = exp(terangAman + (ln(v) - t).coerceIn(-0.5f, 0.5f))
        return Koreksi(satu(r), satu(g), satu(b))
    }

    fun tulis() = "$r;$g;$b"

    companion object {
        val NETRAL = Koreksi(1f, 1f, 1f)

        fun baca(s: String?): Koreksi? {
            val v = s?.split(';')?.mapNotNull { it.toFloatOrNull() }?.filter { it.isFinite() && it > 0f }
            return if (v?.size == 3) Koreksi(v[0], v[1], v[2]).batasi() else null
        }

        fun terapkan(x: Float, g: Float) = g * x / (1f + (g - 1f) * x)

        /** Hanya menyamakan terang rata-ratanya (linear), untuk gambar yang terlalu berbeda untuk dicocokkan titik demi titik. */
        fun kasar(acuan: Float, baru: Float): Koreksi {
            fun peluang(v: Float) = v.coerceIn(0.002f, 0.95f).let { it / (1f - it) }
            val g = peluang(acuan) / peluang(baru)
            return Koreksi(g, g, g).batasi()
        }
    }
}

/**
 * Sebagian aliran kamera menyimpan terangnya di rentang yang lebih sempit (16 sampai 235), tetapi GPU membacanya seolah penuh (0 sampai
 * 255). Hitamnya jadi kelabu dan gambarnya pucat. Nilai yang benar = (nilai yang terbaca - [geser]) x [kali].
 */
data class Nada(val geser: Float, val kali: Float) {
    fun terapkan(c: Float) = ((c - geser) * kali).coerceIn(0f, 1f)
    fun pada(c: Cuplikan) = if (this == SAMA) c else Cuplikan(FloatArray(c.rgb.size) { val v = terapkan(sqrt(c.rgb[it])); v * v })
    fun menuju(n: Nada, t: Float) = Nada(geser + (n.geser - geser) * t, kali + (n.kali - kali) * t)
    fun jarak(n: Nada) = maxOf(abs(geser - n.geser), abs(kali - n.kali) / 2)
    fun tulis() = "$geser;$kali"

    companion object {
        val SAMA = Nada(0f, 1f)
        val TERBATAS = Nada(16f / 255, 255f / 219)

        private fun wajar(n: Nada) = n.geser in -0.03f..0.2f && n.kali in 0.9f..1.5f
        fun baca(s: String?): Nada? = s?.split(';')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 2 && it.all(Float::isFinite) }?.let { Nada(it[0], it[1]) }?.takeIf(::wajar)

        /**
         * Bandingkan gambar aliran [kecil] dan [penuh] dari lensa yang sama pada saat yang hampir sama. Yang dibandingkan sebaran
         * terangnya, bukan titik demi titik, supaya gerakan tangan di antara keduanya tidak berpengaruh. Null bila tidak meyakinkan.
         */
        fun ukur(kecil: Cuplikan, penuh: Cuplikan): Nada? {
            fun sebaran(c: Cuplikan): FloatArray { val a = FloatArray(c.rgb.size) { sqrt(c.rgb[it]) }; a.sort(); return FloatArray(46) { a[((0.05f + it * 0.02f) * (a.size - 1)).toInt()] } }
            val y = sebaran(kecil); val x = sebaran(penuh)
            if (x.last() - x.first() < 0.25f) return null
            val mx = x.average().toFloat(); val my = y.average().toFloat()
            var a = 0f; var b = 0f
            for (i in x.indices) { a += (x[i] - mx) * (y[i] - my); b += (x[i] - mx) * (x[i] - mx) }
            val s = a / b
            val d = my - s * mx
            if (s <= 0f || x.indices.any { abs(y[it] - d - s * x[it]) > 0.03f }) return null
            val n = Nada(d, 1f / s)
            return if (!wajar(n)) null else if (abs(n.geser) < 0.012f && abs(n.kali - 1f) < 0.025f) SAMA else n
        }
    }
}

/** Gambar mungil dari satu lensa untuk dibandingkan. [rgb] linear, tiga nilai per titik, baris pertama = atas. */
class Cuplikan(val rgb: FloatArray) {
    /** Terang dalam skala log-peluang: penguatan hanya menggesernya, sehingga bentuknya sama di semua lensa. */
    val nada = FloatArray(L * T) { i ->
        val y = (MERAH * rgb[3 * i] + HIJAU * rgb[3 * i + 1] + BIRU * rgb[3 * i + 2]).coerceIn(0.002f, 0.98f)
        ln(y / (1f - y))
    }
    /** Titik yang jauh dari tepi, jadi aman dibandingkan walau letaknya sedikit meleset. */
    val tenang = BooleanArray(L * T) { i ->
        val x = i % L
        val y = i / L
        x > 0 && y > 0 && x < L - 1 && y < T - 1 &&
            maxOf(abs(nada[i] - nada[i - 1]), abs(nada[i] - nada[i + 1]), abs(nada[i] - nada[i - L]), abs(nada[i] - nada[i + L])) < 0.4f
    }
    /** Terang rata-rata, linear. */
    val rata: Float get() { var s = 0f; for (i in 0 until L * T) s += MERAH * rgb[3 * i] + HIJAU * rgb[3 * i + 1] + BIRU * rgb[3 * i + 2]; return s / (L * T) }
    val ragam: Float = run {
        val m = nada.average().toFloat()
        sqrt(nada.fold(0f) { a, v -> a + (v - m) * (v - m) } / nada.size)
    }

    companion object {
        const val L = 48
        const val T = 64
        /** Sisi satu titik cuplikan pada gambar yang dibaca dari GPU; dirata-rata supaya bintik tidak ikut terukur. */
        const val PETAK = 4

        /** [isi] = RGBA berukuran (L·PETAK) x (T·PETAK). */
        fun dari(isi: ByteBuffer, koreksi: Koreksi = Koreksi.NETRAL): Cuplikan {
            val o = FloatArray(L * T * 3)
            val lebar = L * PETAK
            for (y in 0 until T * PETAK) for (x in 0 until lebar) {
                val p = (y * lebar + x) * 4
                val q = (y / PETAK * L + x / PETAK) * 3
                for (c in 0..2) o[q + c] += KUADRAT[isi.get(p + c).toInt() and 255]
            }
            val g = floatArrayOf(koreksi.r, koreksi.g, koreksi.b)
            for (i in o.indices) o[i] = Koreksi.terapkan(o[i] / (PETAK * PETAK), g[i % 3])
            return Cuplikan(o)
        }

        private val KUADRAT = FloatArray(256) { val v = it / 255f; v * v }
    }
}

/** Letak gambar baru pada gambar acuan: titik acuan = tengah + (titik baru − tengah)·skala + geser. */
data class Letak(val x: Float, val y: Float, val skala: Float) {
    companion object { val PAS = Letak(0f, 0f, 1f) }
}

/**
 * [pasti] = letaknya benar-benar terbaca dari gambar, bukan dianggap pas karena adegannya polos. [galat] = seberapa berbeda koreksi yang
 * diminta bagian gelap dan bagian terang; kecil bila satu koreksi memang cukup untuk semuanya.
 */
class HasilCocok(val koreksi: Koreksi, val letak: Letak, val pasti: Boolean, val galat: Float)

object PencocokWarna {
    private const val L = Cuplikan.L
    private const val T = Cuplikan.T

    /**
     * Koreksi yang membuat [baru] tampak seperti [acuan], atau null bila isinya sudah berbeda (HP bergerak jauh).
     * [dugaan] = letak dari bingkai sebelumnya, supaya pencarian cepat.
     */
    fun cocokkan(acuan: Cuplikan, baru: Cuplikan, dugaan: Letak? = null): HasilCocok? {
        val polos = acuan.ragam < 0.2f || baru.ragam < 0.2f
        val letak = if (polos) Letak.PAS else {
            val (l, mirip) = cariLetak(acuan, baru, dugaan)
            if (mirip < 0.8f) return null
            l
        }
        val rasio = Array(3) { FloatArray(L * T) }
        val terang = FloatArray(L * T)
        var n = 0
        val w = FloatArray(3)
        for (y in 1 until T - 1) for (x in 1 until L - 1) {
            val i = y * L + x
            if (!baru.tenang[i]) continue
            val u = (x - L / 2f) * letak.skala + L / 2f + letak.x
            val v = (y - T / 2f) * letak.skala + T / 2f + letak.y
            if (u < 1f || v < 1f || u > L - 2.01f || v > T - 2.01f || !acuan.tenang[(v + 0.5f).toInt() * L + (u + 0.5f).toInt()]) continue
            var aman = true
            for (c in 0..2) {
                val a = sampel(acuan.rgb, u, v, 3, c)
                val b = baru.rgb[3 * i + c]
                // Yang nyaris hitam hanya berisi bintik, yang nyaris putih sudah terpotong
                if (a < 0.003f || b < 0.003f || a > 0.92f || b > 0.92f) { aman = false; break }
                w[c] = ln(a / (1 - a)) - ln(b / (1 - b))
            }
            if (!aman) continue
            for (c in 0..2) rasio[c][n] = w[c]
            terang[n] = MERAH * w[0] + HIJAU * w[1] + BIRU * w[2]
            n++
        }
        if (n < 120) return null
        val t = tengah(terang, n)
        for (i in 0 until n) terang[i] = abs(terang[i] - t)
        val galat = tengah(terang, n)
        if (galat > 0.3f) return null
        return HasilCocok(Koreksi(exp(tengah(rasio[0], n)), exp(tengah(rasio[1], n)), exp(tengah(rasio[2], n))).batasi(), letak, !polos, galat)
    }

    /** Jalankan sekali di awal: Android baru mempercepat kode setelah dipakai, dan pergantian lensa pertama tidak boleh terlambat. */
    fun pemanasan() {
        val a = Cuplikan(FloatArray(L * T * 3) { i -> 0.3f + 0.2f * sin(i / 3 % L / 5f) * sin(i / 3 / L / 7f) })
        repeat(6) { cocokkan(a, a) }
        repeat(12) { cocokkan(a, a, Letak(0.5f, 0.5f, 1.01f)) }
    }

    private fun tengah(a: FloatArray, n: Int): Float { val s = a.copyOf(n); s.sort(); return s[n / 2] }

    private fun sampel(d: FloatArray, x: Float, y: Float, k: Int, c: Int): Float {
        val x0 = x.toInt()
        val y0 = y.toInt()
        val a = x - x0
        val b = y - y0
        val i = (y0 * L + x0) * k + c
        return (d[i] * (1 - a) + d[i + k] * a) * (1 - b) + (d[i + L * k] * (1 - a) + d[i + L * k + k] * a) * b
    }

    /** Korelasi ternormalisasi: 1 = bentuk terangnya sama persis. */
    private fun mirip(a: Cuplikan, b: Cuplikan, l: Letak, langkah: Int): Float {
        var n = 0
        var sa = 0f; var sb = 0f; var saa = 0f; var sbb = 0f; var sab = 0f
        var y = langkah / 2
        while (y < T) {
            val v = (y - T / 2f) * l.skala + T / 2f + l.y
            if (v >= 0f && v < T - 1.01f) {
                var x = langkah / 2
                while (x < L) {
                    val u = (x - L / 2f) * l.skala + L / 2f + l.x
                    if (u >= 0f && u < L - 1.01f) {
                        val p = sampel(a.nada, u, v, 1, 0)
                        val q = b.nada[y * L + x]
                        n++; sa += p; sb += q; saa += p * p; sbb += q * q; sab += p * q
                    }
                    x += langkah
                }
            }
            y += langkah
        }
        if (n * langkah * langkah < L * T * 0.6f) return -1f
        val va = saa - sa * sa / n
        val vb = sbb - sb * sb / n
        return if (va <= 1e-4f || vb <= 1e-4f) 0f else (sab - sa * sb / n) / sqrt(va * vb)
    }

    private fun cariLetak(a: Cuplikan, b: Cuplikan, dugaan: Letak?): Pair<Letak, Float> {
        var l = dugaan ?: Letak.PAS
        if (dugaan == null) {
            var m = -2f
            for (s in -2..2) for (y in -2..2) for (x in -2..2) {
                val c = Letak(x * 3f, y * 3f, 1f + s * 0.05f)
                val k = mirip(a, b, c, 2)
                if (k > m) { m = k; l = c }
            }
        }
        var langkah = if (dugaan == null) 2 else 1
        var m = mirip(a, b, l, langkah)
        var d = if (dugaan == null) 1.5f else 0.5f
        while (d > 0.1f) {
            if (d < 0.8f && langkah == 2) { langkah = 1; m = mirip(a, b, l, 1) }
            var lebihBaik = false
            for (c in listOf(l.copy(x = l.x + d), l.copy(x = l.x - d), l.copy(y = l.y + d), l.copy(y = l.y - d),
                l.copy(skala = l.skala + d * 0.02f), l.copy(skala = l.skala - d * 0.02f))) {
                if (abs(c.x) > 9f || abs(c.y) > 9f || abs(c.skala - 1f) > 0.16f) continue
                val k = mirip(a, b, c, langkah)
                if (k > m + 1e-5f) { m = k; l = c; lebihBaik = true }
            }
            if (!lebihBaik) d /= 2f
        }
        return l to m
    }
}

/** Seberapa gelap adegannya menurut pajanan yang dipilih kamera, dalam satuan EV. Makin besar makin gelap. */
fun kegelapan(iso: Int, rana: Long): Float = ln(maxOf(1, iso) * maxOf(1000L, rana) / 1e9f) / 0.6931472f

/** Jalur rekam di V60 mengejar gambar yang lebih gelap daripada jalur pratinjau pada adegan yang sama (0,7 sampai 0,8 EV pada dua uji). */
const val EV_JALUR = 0.8f

/**
 * Pajanan yang ditambahkan ke telefoto di tempat redup. Pada adegan yang sama telefoto V60 mengejar gambar yang jauh lebih gelap daripada
 * lensa utama (61 terhadap 145 dari 255), dan bagian hitamnya hilang sebelum sempat disamakan. [gelap] menurut jalur pratinjau lensa utama.
 */
fun evTele(gelap: Float): Float = 1.5f * halus((gelap - 4.5f) / 1.5f)

/** Cahaya siang dan malam butuh koreksi berbeda, jadi catatannya dipisah per 2 EV. */
fun kotakCahaya(gelap: Float): Int = floor(gelap / 2f).toInt()

/** Seberapa jauh koreksi masih berlaku setelah cahaya berubah sejak diukur. */
fun bobotTerang(selisihEv: Float): Float = exp(-(selisihEv / 3f) * (selisihEv / 3f))
fun bobotRona(selisihMerah: Float, selisihBiru: Float): Float = exp(-(selisihMerah * selisihMerah + selisihBiru * selisihBiru) / 0.1225f)
