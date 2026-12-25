package id.tjktskamuda.kamerav60pro

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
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
 *
 * Penguatan saja tidak cukup, karena tiap lensa mencampur warnanya sendiri: bila tembok kuningnya dipaskan, benda abu-abu dan kulit di
 * telefoto V60 tetap kekuningan. Karena itu tiap warna juga meminjam sedikit dari dua warna lain ([rg] = merah dari hijau, dan
 * seterusnya). Yang dipinjam adalah selisihnya, jadi abu-abu dan putih tidak ikut berubah.
 */
data class Koreksi(val r: Float, val g: Float, val b: Float,
                   val rg: Float = 0f, val rb: Float = 0f, val gr: Float = 0f, val gb: Float = 0f, val br: Float = 0f, val bg: Float = 0f) {
    /** Penguatan terang keseluruhan. */
    val terang get() = exp(MERAH * ln(r) + HIJAU * ln(g) + BIRU * ln(b))
    val berarti get() = selisih(NETRAL) > 0.05f

    /** Perbedaan terbesar di antara ketiga warna (0,05 kira-kira 5%). */
    fun selisih(k: Koreksi) = maxOf(abs(ln(r / k.r)), abs(ln(g / k.g)), abs(ln(b / k.b)),
        maxOf(maxOf(abs(rg - k.rg), abs(rb - k.rb)), maxOf(abs(gr - k.gr), abs(gb - k.gb)), maxOf(abs(br - k.br), abs(bg - k.bg))) / 2)

    private fun denganCampur(r: Float, g: Float, b: Float, f: (Float) -> Float) = Koreksi(r, g, b, f(rg), f(rb), f(gr), f(gb), f(br), f(bg))

    fun menuju(k: Koreksi, t: Float): Koreksi {
        fun c(a: Float, b: Float) = a + (b - a) * t
        return Koreksi(r * exp(ln(k.r / r) * t), g * exp(ln(k.g / g) * t), b * exp(ln(k.b / b) * t),
            c(rg, k.rg), c(rb, k.rb), c(gr, k.gr), c(gb, k.gb), c(br, k.br), c(bg, k.bg))
    }

    /** Sebagian saja: [bobotTerang] untuk terang, [bobotWarna] untuk rona (0..1). */
    fun sebagian(bobotTerang: Float, bobotWarna: Float): Koreksi {
        val t = ln(terang)
        fun satu(v: Float) = exp(t * bobotTerang + (ln(v) - t) * bobotWarna)
        return denganCampur(satu(r), satu(g), satu(b)) { it * bobotWarna }
    }

    /** Jangan percaya hasil yang tidak masuk akal. */
    fun batasi(): Koreksi {
        val t = ln(terang)
        // Di tempat redup ultra-wide dan telefoto V60 lima sampai enam kali lebih gelap (linear) daripada lensa utama
        val terangAman = t.coerceIn(-2.1f, 2.1f)
        fun satu(v: Float) = exp(terangAman + (ln(v) - t).coerceIn(-0.7f, 0.7f))
        return denganCampur(satu(r), satu(g), satu(b)) { it.coerceIn(-0.35f, 0.35f) }
    }

    /** Pencampur warnanya untuk GPU, kolom demi kolom. Dipakai sesudah penguatannya, dalam cahaya linear. */
    val campur: FloatArray by lazy(LazyThreadSafetyMode.PUBLICATION) { floatArrayOf(1 - rg - rb, gr, br, rg, 1 - gr - gb, bg, rb, gb, 1 - br - bg) }

    /** Terapkan pada satu titik linear di [o] mulai [i]. */
    fun pada(o: FloatArray, i: Int) {
        val x = terapkan(o[i], r); val y = terapkan(o[i + 1], g); val z = terapkan(o[i + 2], b)
        o[i] = (x + rg * (y - x) + rb * (z - x)).coerceIn(0f, 1f)
        o[i + 1] = (y + gr * (x - y) + gb * (z - y)).coerceIn(0f, 1f)
        o[i + 2] = (z + br * (x - z) + bg * (y - z)).coerceIn(0f, 1f)
    }

    fun tulis() = listOf(r, g, b, rg, rb, gr, gb, br, bg).joinToString(";")

    companion object {
        val NETRAL = Koreksi(1f, 1f, 1f)

        fun baca(s: String?): Koreksi? {
            val v = s?.split(';')?.mapNotNull { it.toFloatOrNull() }?.filter { it.isFinite() }
            if (v == null || v.size != 3 && v.size != 9 || v[0] <= 0f || v[1] <= 0f || v[2] <= 0f) return null
            return (if (v.size == 3) Koreksi(v[0], v[1], v[2]) else Koreksi(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8])).batasi()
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
            for (i in o.indices) o[i] /= PETAK * PETAK
            if (koreksi != Koreksi.NETRAL) for (i in o.indices step 3) koreksi.pada(o, i)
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
     * [dugaan] = letak dari bingkai sebelumnya, supaya pencarian cepat. [ingat] = koreksi yang sudah dikenal; warna yang tidak ada di
     * adegan ini mengikutinya.
     */
    fun cocokkan(acuan: Cuplikan, baru: Cuplikan, dugaan: Letak? = null, ingat: Koreksi = Koreksi.NETRAL): HasilCocok? {
        val polos = acuan.ragam < 0.2f || baru.ragam < 0.2f
        val letak = if (polos) Letak.PAS else {
            val (l, mirip) = cariLetak(acuan, baru, dugaan)
            if (mirip < 0.8f) return null
            l
        }
        val x3 = FloatArray(L * T * 3)
        val y3 = FloatArray(L * T * 3)
        val terang = FloatArray(L * T)
        var n = 0
        val w = FloatArray(3)
        val p = FloatArray(3)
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
                p[c] = a
                w[c] = ln(a / (1 - a)) - ln(b / (1 - b))
            }
            if (!aman) continue
            for (c in 0..2) { x3[3 * n + c] = baru.rgb[3 * i + c]; y3[3 * n + c] = p[c] }
            terang[n] = MERAH * w[0] + HIJAU * w[1] + BIRU * w[2]
            n++
        }
        if (n < 120) return null
        val t = tengah(terang, n)
        for (i in 0 until n) terang[i] = abs(terang[i] - t)
        val galat = tengah(terang, n)
        if (galat > 0.3f) return null
        return HasilCocok(suaikan(x3, y3, n, ingat).batasi(), letak, !polos, galat)
    }

    /** Bobot tiap titik: semua rona ikut bersuara, seluas apa pun tembok di belakangnya. */
    private fun bobotRona(x: FloatArray, n: Int, w: FloatArray) {
        val isi = IntArray(144)
        fun petak(i: Int): Int {
            val s = x[3 * i] + x[3 * i + 1] + x[3 * i + 2]
            return minOf(11, (x[3 * i] / s * 12).toInt()) * 12 + minOf(11, (x[3 * i + 2] / s * 12).toInt())
        }
        for (i in 0 until n) isi[petak(i)]++
        var j = 0f
        for (i in 0 until n) { w[i] = 1f / maxOf(isi[petak(i)].toFloat(), n * 0.012f).pow(0.8f); j += w[i] }
        for (i in 0 until n) w[i] /= j
    }

    /**
     * Cari [Koreksi] yang mengubah titik-titik [x] menjadi [y] (linear, tiga nilai per titik). Penguatan dan campuran warnanya dicari
     * bergantian. Campurannya ditarik ke [ingat], supaya adegan yang hanya berisi satu warna tidak mengarang campuran sendiri.
     */
    private fun suaikan(x: FloatArray, y: FloatArray, banyak: Int, ingat: Koreksi): Koreksi {
        // Seribu titik lebih dari cukup; sisanya hanya menambah waktu
        val langkah = maxOf(1, banyak / 1000)
        val n = banyak / langkah
        if (langkah > 1) for (i in 0 until n) for (c in 0..2) { x[3 * i + c] = x[3 * i * langkah + c]; y[3 * i + c] = y[3 * i * langkah + c] }
        val w = FloatArray(n).also { bobotRona(x, n, it) }
        val lx = FloatArray(3 * n) { ln(x[it] / (1 - x[it])) }
        val z = FloatArray(3 * n)
        val petak = FloatArray(KOTAK)
        val g = FloatArray(3)
        // Sedikit ditarik ke nol setiap kali, supaya bagian yang tidak pernah terukur tidak hanyut dari satu pergantian ke pergantian berikutnya
        val m0 = Koreksi.NETRAL.menuju(ingat, 0.85f).campur
        val m = m0.copyOf() // kolom demi kolom, seperti Koreksi.campur
        for (putaran in 0 until 6) {
            val k = kebalikan(m)
            for (c in 0..2) {
                petak.fill(0f)
                for (i in 0 until n) {
                    val t = (k[c] * y[3 * i] + k[c + 3] * y[3 * i + 1] + k[c + 6] * y[3 * i + 2]).coerceIn(0.001f, 0.98f)
                    petak[((ln(t / (1 - t)) - lx[3 * i + c] + RENTANG) / (2 * RENTANG) * KOTAK).toInt().coerceIn(0, KOTAK - 1)] += w[i]
                }
                var s = 0f
                var q = 0
                while (q < KOTAK - 1 && s + petak[q] < 0.5f) s += petak[q++]
                g[c] = exp(((q + ((0.5f - s) / maxOf(petak[q], 1e-6f)).coerceIn(0f, 1f)) / KOTAK * 2 - 1) * RENTANG)
            }
            for (i in 0 until 3 * n) z[i] = Koreksi.terapkan(x[i], g[i % 3])
            for (c in 0..2) {
                val d = (c + 1) % 3; val e = (c + 2) % 3
                val d0 = m0[c + 3 * d]; val e0 = m0[c + 3 * e]
                var a = m[c + 3 * d]; var b = m[c + 3 * e]
                repeat(2) { // yang meleset jauh (benda dekat yang bergeser antar lensa) hampir tidak ikut menentukan
                    var dd = 0.01f; var de = 0f; var ee = 0.01f; var dy = 0f; var ey = 0f
                    for (i in 0 until n) {
                        val zc = z[3 * i + c]; val u = z[3 * i + d] - zc; val v = z[3 * i + e] - zc; val h = y[3 * i + c] - zc
                        val skala = 1f / (y[3 * i + c] + 0.03f); val r = (h - a * u - b * v) * skala * 10f
                        val f = w[i] * skala * skala / (1 + r * r)
                        val sisa = h - d0 * u - e0 * v
                        dd += f * u * u; de += f * u * v; ee += f * v * v; dy += f * u * sisa; ey += f * v * sisa
                    }
                    val det = dd * ee - de * de
                    a = (d0 + (dy * ee - ey * de) / det).coerceIn(-0.35f, 0.35f); b = (e0 + (ey * dd - dy * de) / det).coerceIn(-0.35f, 0.35f)
                }
                m[c + 3 * d] = a; m[c + 3 * e] = b; m[c + 3 * c] = 1 - a - b
            }
        }
        return Koreksi(g[0], g[1], g[2], m[3], m[6], m[1], m[7], m[2], m[5])
    }

    private const val KOTAK = 1024
    /** Penguatan terbesar yang dicari, dalam ln. */
    private const val RENTANG = 3f

    private fun kebalikan(m: FloatArray): FloatArray {
        fun k(a: Int, b: Int, c: Int, d: Int) = m[a] * m[d] - m[b] * m[c]
        val a = k(4, 5, 7, 8); val b = k(5, 3, 8, 6); val c = k(3, 4, 6, 7)
        val det = (m[0] * a + m[1] * b + m[2] * c).let { if (abs(it) < 1e-3f) 1e-3f else it }
        return floatArrayOf(a, k(7, 8, 1, 2), k(1, 2, 4, 5), b, k(8, 6, 2, 0), k(2, 0, 5, 3), c, k(6, 7, 0, 1), k(0, 1, 3, 4)).also { for (i in 0..8) it[i] /= det }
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
