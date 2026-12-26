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
 * Penguatan saja tidak cukup:
 * - Tiap lensa mencampur warnanya sendiri: bila tembok kuningnya dipaskan, benda abu-abu dan kulit di telefoto V60 tetap kekuningan.
 *   Karena itu tiap warna juga meminjam sedikit dari dua warna lain ([rg] = merah dari hijau, dan seterusnya). Yang dipinjam adalah
 *   selisihnya, jadi abu-abu dan putih tidak ikut berubah.
 * - Di tempat gelap seluruh gambar telefoto tertutup kabut keunguan, dan penguatannya ikut memperjelas kabut itu. [hr], [hg], [hb] adalah
 *   nilai hitamnya, dibuang paling dulu.
 * - [kontras] di bawah 1 mengangkat bagian yang redup tanpa mengangkat yang sudah terang.
 *
 * Bagian yang nyaris hitam hampir seluruhnya bintik. Bila kabutnya dipotong lurus dan pangkat kontrasnya dipakai apa adanya, selisih satu
 * tingkat saja di sana menjadi puluhan tingkat, dan ultra-wide berubah menjadi hitam pekat bertabur titik merah dan biru. Jadi kabutnya
 * dikurangkan melengkung ([tanpaKabut]) dan pangkatnya menjadi garis lurus di dekat hitam ([KAKI]).
 */
data class Koreksi(val r: Float, val g: Float, val b: Float,
                   val rg: Float = 0f, val rb: Float = 0f, val gr: Float = 0f, val gb: Float = 0f, val br: Float = 0f, val bg: Float = 0f,
                   val hr: Float = 0f, val hg: Float = 0f, val hb: Float = 0f, val kontras: Float = 1f) {
    /** Penguatan terang keseluruhan. */
    val terang get() = exp(MERAH * ln(r) + HIJAU * ln(g) + BIRU * ln(b))
    val berarti get() = selisih(NETRAL) > 0.05f

    /** Perbedaan terbesar di antara ketiga warna (0,05 kira-kira 5%). */
    fun selisih(k: Koreksi) = maxOf(maxOf(abs(ln(r / k.r)), abs(ln(g / k.g)), abs(ln(b / k.b))),
        maxOf(maxOf(abs(rg - k.rg), abs(rb - k.rb)), maxOf(abs(gr - k.gr), abs(gb - k.gb)), maxOf(abs(br - k.br), abs(bg - k.bg))) / 2,
        maxOf(maxOf(abs(hr - k.hr), abs(hg - k.hg), abs(hb - k.hb)) * 5, abs(kontras - k.kontras) / 2))

    private fun ubah(r: Float, g: Float, b: Float, campur: (Float) -> Float, hitam: (Float) -> Float, kontras: Float) =
        Koreksi(r, g, b, campur(rg), campur(rb), campur(gr), campur(gb), campur(br), campur(bg), hitam(hr), hitam(hg), hitam(hb), kontras)

    fun menuju(k: Koreksi, t: Float): Koreksi {
        fun c(a: Float, b: Float) = a + (b - a) * t
        return Koreksi(r * exp(ln(k.r / r) * t), g * exp(ln(k.g / g) * t), b * exp(ln(k.b / b) * t),
            c(rg, k.rg), c(rb, k.rb), c(gr, k.gr), c(gb, k.gb), c(br, k.br), c(bg, k.bg), c(hr, k.hr), c(hg, k.hg), c(hb, k.hb), c(kontras, k.kontras))
    }

    /** Sebagian saja: [bobotTerang] untuk terang, [bobotWarna] untuk rona (0..1). */
    fun sebagian(bobotTerang: Float, bobotWarna: Float): Koreksi {
        val t = ln(terang)
        fun satu(v: Float) = exp(t * bobotTerang + (ln(v) - t) * bobotWarna)
        return ubah(satu(r), satu(g), satu(b), { it * bobotWarna }, { it * bobotTerang }, 1 + (kontras - 1) * bobotTerang)
    }

    /** Jangan percaya hasil yang tidak masuk akal. */
    fun batasi(): Koreksi {
        val t = ln(terang)
        // Di tempat redup ultra-wide dan telefoto V60 lima sampai enam kali lebih gelap (linear) daripada lensa utama
        val terangAman = t.coerceIn(-2.1f, 2.1f)
        fun satu(v: Float) = exp(terangAman + (ln(v) - t).coerceIn(-0.7f, 0.7f))
        return ubah(satu(r), satu(g), satu(b), { it.coerceIn(-0.35f, 0.35f) }, { it.coerceIn(0f, HITAM_MAKS) }, kontras.coerceIn(KONTRAS_MIN, KONTRAS_MAKS))
    }

    /**
     * Koreksi yang mengangkat bagian gelap ikut membesarkan bintiknya, sampai empat kali. Sebanyak itulah terang di bagian gelap boleh
     * dihaluskan lebih jauh (0..0,8), supaya bintik di telefoto dan ultra-wide tidak lebih kasar daripada di lensa utama.
     */
    val bayang: Float by lazy(LazyThreadSafetyMode.PUBLICATION) {
        fun layar(h: Float, g: Float, t: Float) = sqrt(terapkan(tanpaKabut((sqrt(h) + t).pow(2), h), g, kontras))
        fun beda(h: Float, g: Float) = (layar(h, g, 0.07f) - layar(h, g, 0.01f)) / 0.06f
        val besar = MERAH * beda(hr, r) + HIJAU * beda(hg, g) + BIRU * beda(hb, b)
        ((besar - 1.1f) * 1.1f).coerceIn(0f, 0.8f)
    }

    /** Pencampur warnanya untuk GPU, kolom demi kolom. Dipakai sesudah penguatannya, dalam cahaya linear. */
    val campur: FloatArray by lazy(LazyThreadSafetyMode.PUBLICATION) { floatArrayOf(1 - rg - rb, gr, br, rg, 1 - gr - gb, bg, rb, gb, 1 - br - bg) }

    /** Terapkan pada satu titik linear di [o] mulai [i]. Urutannya sama dengan SAMAKAN di Gl.kt. */
    fun pada(o: FloatArray, i: Int) {
        fun satu(v: Float, h: Float, g: Float) = terapkan(tanpaKabut(v, h), g, kontras)
        val x = satu(o[i], hr, r); val y = satu(o[i + 1], hg, g); val z = satu(o[i + 2], hb, b)
        o[i] = (x + rg * (y - x) + rb * (z - x)).coerceIn(0f, 1f)
        o[i + 1] = (y + gr * (x - y) + gb * (z - y)).coerceIn(0f, 1f)
        o[i + 2] = (z + br * (x - z) + bg * (y - z)).coerceIn(0f, 1f)
    }

    fun tulis() = listOf(r, g, b, rg, rb, gr, gb, br, bg, hr, hg, hb, kontras).joinToString(";")
    val ringkas get() = "%.2f %.2f %.2f, hitam %.0f %.0f %.0f, kontras %.2f".format(java.util.Locale.ROOT, r, g, b, sqrt(hr) * 255, sqrt(hg) * 255, sqrt(hb) * 255, kontras)

    companion object {
        val NETRAL = Koreksi(1f, 1f, 1f)
        /** Kabut paling tebal yang boleh dibuang: 69 dari 255 di layar. */
        const val HITAM_MAKS = 0.073f
        const val KONTRAS_MIN = 0.55f
        const val KONTRAS_MAKS = 1.4f

        fun baca(s: String?): Koreksi? {
            val v = s?.split(';')?.mapNotNull { it.toFloatOrNull() }?.filter { it.isFinite() }
            if (v == null || v.size != 3 && v.size != 13 || v[0] <= 0f || v[1] <= 0f || v[2] <= 0f) return null
            return (if (v.size == 3) Koreksi(v[0], v[1], v[2]) else Koreksi(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9], v[10], v[11], v[12])).batasi()
        }

        fun terapkan(x: Float, g: Float) = g * x / (1f + (g - 1f) * x)
        fun terapkan(x: Float, g: Float, kontras: Float): Float {
            if (kontras == 1f) return terapkan(x, g)
            val p = g * x * (x + KAKI).pow(kontras - 1f)
            return p / (p + (1f - x).pow(kontras))
        }

        /** Di bawah ini (linear, 14 dari 255 di layar) kemiringan [kontras] tidak bertambah curam lagi. */
        const val KAKI = 0.003f
        /** Besar bintik di layar yang tersisa di bagian gelap; selebar itulah lengkung [tanpaKabut]. */
        const val LUNAK = 0.02f

        /** [x] linear tanpa kabut setebal [h]: jauh di atasnya sama dengan pengurangan biasa, mendekatinya melandai tanpa pernah terpotong. */
        fun tanpaKabut(x: Float, h: Float): Float {
            if (h <= 0f) return x
            val d = (x - h) / (1f - h)
            return minOf(1f, (d + sqrt(d * d + LUNAK * LUNAK * h)) / 2)
        }

        /** Kebalikan [terapkan]: nilai yang akan menjadi [y]. */
        fun asal(y: Float, g: Float, kontras: Float): Float {
            var a = 0f; var b = 1f
            repeat(22) { val c = (a + b) / 2; if (terapkan(c, g, kontras) < y) a = c else b = c }
            return (a + b) / 2
        }

        /** Kabut yang membuat [x] menjadi [l] setelah dibuang, lihat [tanpaKabut]. */
        fun kabut(x: Float, l: Float): Float {
            val t = maxOf(l, LUNAK * LUNAK / 2) // lengkungnya tidak pernah lebih rendah daripada ini
            return ((x - t) / (1 - LUNAK * LUNAK / (4 * t))).coerceIn(0f, HITAM_MAKS)
        }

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
    /** Terang seperti di layar. */
    private val akar = FloatArray(L * T) { i -> sqrt(MERAH * rgb[3 * i] + HIJAU * rgb[3 * i + 1] + BIRU * rgb[3 * i + 2]) }
    private fun tepi(a: FloatArray, i: Int) = maxOf(abs(a[i] - a[i - 1]), abs(a[i] - a[i + 1]), abs(a[i] - a[i - L]), abs(a[i] - a[i + L]))
    /**
     * Titik yang jauh dari tepi, jadi aman dibandingkan walau letaknya sedikit meleset. Di bagian yang gelap bintik saja sudah mengubah
     * [nada] banyak-banyak, jadi di sana yang dilihat selisihnya di layar.
     */
    val tenang = BooleanArray(L * T) { i ->
        val x = i % L
        val y = i / L
        x > 0 && y > 0 && x < L - 1 && y < T - 1 && (tepi(nada, i) < 0.4f || tepi(akar, i) < 0.045f)
    }
    /** Titik gelap yang tetangganya sama gelapnya. */
    val gelapRata = BooleanArray(L * T) { i ->
        val x = i % L
        val y = i / L
        x > 0 && y > 0 && x < L - 1 && y < T - 1 && maxOf(nada[i], maxOf(nada[i - 1], nada[i + 1]), maxOf(nada[i - L], nada[i + L])) < -3.6f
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
                for (c in 0..2) o[q + c] += (isi.get(p + c).toInt() and 255).toFloat()
            }
            // Dirata-rata seperti di layar, sama dengan peredam bintik. Rata-rata cahaya linearnya ikut menjumlahkan bintiknya, sehingga
            // bagian gelap terbaca lebih terang daripada yang tampil dan kabutnya dibuang terlalu banyak.
            for (i in o.indices) { val v = o[i] / (PETAK * PETAK * 255); o[i] = v * v }
            if (koreksi != Koreksi.NETRAL) for (i in o.indices step 3) koreksi.pada(o, i)
            return Cuplikan(o)
        }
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
class HasilCocok(/** Null bila letaknya ketemu tetapi warnanya tidak bisa disamakan. */ val koreksi: Koreksi?, val letak: Letak, val pasti: Boolean, val galat: Float,
                 /** Seberapa banyak kemiripannya turun bila letaknya digeser sedikit ke arah mana pun; kecil berarti polanya tidak menentukan letak. */
                 val tajam: Float = 0f) {
    /** Satu ukuran saja sudah bisa dipercaya. */
    val yakin get() = pasti && tajam >= 0.05f
}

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
        var tajam = 0f
        val letak = if (polos) Letak.PAS else {
            val (l, mirip) = cariLetak(acuan, baru, dugaan)
            if (mirip < 0.8f) return null
            tajam = ketajaman(acuan, baru, l)
            l
        }
        val x3 = FloatArray(L * T * 3)
        val y3 = FloatArray(L * T * 3)
        val terang = FloatArray(L * T)
        val gelapX = Array(3) { FloatArray(L * T) }
        val gelapY = Array(3) { FloatArray(L * T) }
        var nGelap = 0
        var n = 0
        val w = FloatArray(3)
        val p = FloatArray(3)
        for (y in 1 until T - 1) for (x in 1 until L - 1) {
            val i = y * L + x
            val u = (x - L / 2f) * letak.skala + L / 2f + letak.x
            val v = (y - T / 2f) * letak.skala + T / 2f + letak.y
            if (u < 1f || v < 1f || u > L - 2.01f || v > T - 2.01f) continue
            val j = (v + 0.5f).toInt() * L + (u + 0.5f).toInt()
            for (c in 0..2) p[c] = sampel(acuan.rgb, u, v, 3, c)
            // Bagian yang hitam di acuan menunjukkan setebal apa kabut lensa baru. Tetangganya harus sama gelapnya, supaya bukan tepi benda.
            if (maxOf(p[0], p[1], p[2]) < GELAP && acuan.gelapRata[j]) {
                for (c in 0..2) { gelapX[c][nGelap] = baru.rgb[3 * i + c]; gelapY[c][nGelap] = p[c] }
                nGelap++
            }
            if (!baru.tenang[i] || !acuan.tenang[j]) continue
            var aman = true
            for (c in 0..2) {
                val a = p[c]
                val b = baru.rgb[3 * i + c]
                // Yang nyaris hitam hanya berisi bintik, yang nyaris putih sudah terpotong
                if (a < 0.003f || b < 0.003f || a > 0.92f || b > 0.92f) { aman = false; break }
                w[c] = ln(a / (1 - a)) - ln(b / (1 - b))
            }
            if (!aman) continue
            for (c in 0..2) { x3[3 * n + c] = baru.rgb[3 * i + c]; y3[3 * n + c] = p[c] }
            terang[n] = MERAH * w[0] + HIJAU * w[1] + BIRU * w[2]
            n++
        }
        if (n < 120) return if (polos) null else HasilCocok(null, letak, true, 1f, tajam)
        val t = tengah(terang, n)
        for (i in 0 until n) terang[i] = abs(terang[i] - t)
        val galat = tengah(terang, n)
        val hitam = if (nGelap < 40) null else yangTergelap(gelapX, gelapY, nGelap)
        val (koreksi, sisa) = suaikan(x3, y3, n, ingat, hitam)
        return if (sisa > 0.3f) (if (polos) null else HasilCocok(null, letak, true, galat, tajam)) else HasilCocok(koreksi.batasi(), letak, !polos, galat, tajam)
    }

    /** Nilai tengah separuh yang tergelap menurut acuan [y]: tiga warna di [x], lalu tiga di [y]. Titiknya sama, jadi pasangannya tidak tertukar. */
    private fun yangTergelap(x: Array<FloatArray>, y: Array<FloatArray>, n: Int): FloatArray {
        val t = FloatArray(n) { MERAH * y[0][it] + HIJAU * y[1][it] + BIRU * y[2][it] }
        val batas = tengah(t, n)
        var m = 0
        for (i in 0 until n) if (t[i] <= batas) { for (c in 0..2) { x[c][m] = x[c][i]; y[c][m] = y[c][i] }; m++ }
        return FloatArray(6) { if (it < 3) tengah(x[it], m) else tengah(y[it - 3], m) }
    }

    /** Lebih gelap daripada ini (linear, 18 dari 255 di layar) hampir hanya berisi bintik. */
    private const val GELAP_SEKALI = 0.005f
    /** Lebih gelap daripada ini (linear, 36 dari 255 di layar) dianggap hitam. */
    private const val GELAP = 0.02f

    /** Bobot tiap titik: semua rona di acuan [y] ikut bersuara, seluas apa pun tembok di belakangnya. Rona bagian yang gelap hanya bintik. */
    private fun bobotRona(y: FloatArray, n: Int, w: FloatArray) {
        val isi = IntArray(145)
        fun petak(i: Int): Int {
            val s = y[3 * i] + y[3 * i + 1] + y[3 * i + 2]
            return if (s < 0.08f) 144 else minOf(11, (y[3 * i] / s * 12).toInt()) * 12 + minOf(11, (y[3 * i + 2] / s * 12).toInt())
        }
        for (i in 0 until n) isi[petak(i)]++
        var j = 0f
        for (i in 0 until n) { w[i] = 1f / maxOf(isi[petak(i)].toFloat(), n * 0.012f).pow(0.8f); j += w[i] }
        for (i in 0 until n) w[i] /= j
    }

    /**
     * Cari [Koreksi] yang mengubah titik-titik [x] menjadi [y] (linear, tiga nilai per titik), dan seberapa jauh terangnya masih meleset.
     * Kabut, kontras, penguatan, dan campuran warnanya dicari bergantian. Semuanya ditarik ke [ingat], supaya adegan yang hanya berisi satu
     * warna tidak mengarang sendiri. [hitam] = nilai tengah bagian yang hitam: tiga warna di [x], lalu tiga di [y].
     */
    private fun suaikan(x: FloatArray, y: FloatArray, banyak: Int, ingat: Koreksi, hitam: FloatArray?): Pair<Koreksi, Float> {
        // Seribu titik lebih dari cukup; sisanya hanya menambah waktu
        val langkah = maxOf(1, banyak / 1000)
        val n = banyak / langkah
        if (langkah > 1) for (i in 0 until n) for (c in 0..2) { x[3 * i + c] = x[3 * i * langkah + c]; y[3 * i + c] = y[3 * i * langkah + c] }
        val w = FloatArray(n).also { bobotRona(y, n, it) }
        val bersih = FloatArray(3 * n) // tanpa kabut
        val lx = FloatArray(3 * n)
        val lt = FloatArray(3 * n)
        val z = FloatArray(3 * n)
        val petak = FloatArray(KOTAK)
        val g = floatArrayOf(1f, 1f, 1f)
        // Sedikit ditarik ke nol setiap kali, supaya bagian yang tidak pernah terukur tidak hanyut dari satu pergantian ke pergantian berikutnya
        val dulu = Koreksi.NETRAL.menuju(ingat, 0.85f)
        val m0 = dulu.campur
        val m = m0.copyOf() // kolom demi kolom, seperti Koreksi.campur
        var s = dulu.kontras
        val h = floatArrayOf(dulu.hr, dulu.hg, dulu.hb)
        for (putaran in 0 until 8) {
            val k = kebalikan(m)
            fun tuju(y: FloatArray, i: Int, c: Int) = k[c] * y[i] + k[c + 3] * y[i + 1] + k[c + 6] * y[i + 2]
            // Kabut: yang tersisa di bagian hitam setelah nilai yang seharusnya dikurangkan
            if (hitam != null && putaran > 0) for (c in 0..2) {
                val t = tuju(hitam, 3, c).coerceIn(0.0004f, 0.5f)
                h[c] += (Koreksi.kabut(hitam[c], Koreksi.asal(t, g[c], s)) - h[c]) * 0.7f
            }
            // Dengan [Koreksi.KAKI], log-peluang hasilnya = ln g + s·lx − kaki. Kakinya dipindah ke [lt], sehingga hubungannya tetap garis lurus.
            for (i in 0 until 3 * n) { val c = i % 3; val b = Koreksi.tanpaKabut(x[i], h[c]).coerceIn(0.0003f, 0.98f); bersih[i] = b; lx[i] = ln((b + Koreksi.KAKI) / (1 - b)) }
            for (i in 0 until n) for (c in 0..2) { val j = 3 * i + c; val t = tuju(y, 3 * i, c).coerceIn(0.001f, 0.98f); lt[j] = ln(t / (1 - t)) + ln(1 + Koreksi.KAKI / bersih[j]) }
            // Kontras: kemiringan yang sama untuk ketiga warna. Yang nyaris hitam tidak ikut, isinya bintik.
            var peragam = 0f; var ragam = 0f
            for (c in 0..2) {
                var sw = 0f; var sx = 0f; var sy = 0f; var sxx = 0f; var sxy = 0f
                for (i in c until 3 * n step 3) {
                    if (bersih[i] < GELAP_SEKALI) continue
                    val e = if (putaran == 0) 0f else (lt[i] - ln(g[c]) - s * lx[i]) / 0.35f
                    val f = w[i / 3] / (1 + e * e)
                    sw += f; sx += f * lx[i]; sy += f * lt[i]; sxx += f * lx[i] * lx[i]; sxy += f * lx[i] * lt[i]
                }
                if (sw > 1e-3f) { peragam += sxy - sx * sy / sw; ragam += sxx - sx * sx / sw }
            }
            // Tembok polos tidak mengatakan apa-apa tentang kontras; adegan yang berisi gelap dan terang mengatakannya dengan jelas
            val tahan = TAHAN_KONTRAS + 0.3f * exp(-ragam / 0.25f)
            s = ((peragam + dulu.kontras * tahan) / (ragam + tahan)).coerceIn(Koreksi.KONTRAS_MIN, Koreksi.KONTRAS_MAKS)
            for (c in 0..2) {
                petak.fill(0f)
                var berat = 0f
                for (i in 0 until n) {
                    val j = 3 * i + c
                    val f = if (bersih[j] < GELAP_SEKALI) w[i] * 0.05f else w[i]
                    petak[((lt[j] - s * lx[j] + RENTANG) / (2 * RENTANG) * KOTAK).toInt().coerceIn(0, KOTAK - 1)] += f
                    berat += f
                }
                var j = 0f
                var q = 0
                while (q < KOTAK - 1 && j + petak[q] < berat / 2) j += petak[q++]
                g[c] = exp(((q + ((berat / 2 - j) / maxOf(petak[q], 1e-6f)).coerceIn(0f, 1f)) / KOTAK * 2 - 1) * RENTANG)
            }
            for (i in 0 until 3 * n) z[i] = Koreksi.terapkan(bersih[i], g[i % 3], s)
            for (c in 0..2) {
                val d = (c + 1) % 3; val e = (c + 2) % 3
                val d0 = m0[c + 3 * d]; val e0 = m0[c + 3 * e]
                var a = m[c + 3 * d]; var b = m[c + 3 * e]
                repeat(2) { // yang meleset jauh (benda dekat yang bergeser antar lensa) hampir tidak ikut menentukan
                    var dd = TAHAN_CAMPUR; var de = 0f; var ee = TAHAN_CAMPUR; var dy = 0f; var ey = 0f
                    for (i in 0 until n) {
                        val zc = z[3 * i + c]; val u = z[3 * i + d] - zc; val v = z[3 * i + e] - zc; val o = y[3 * i + c] - zc
                        val skala = 1f / (y[3 * i + c] + 0.03f); val r = (o - a * u - b * v) * skala * 10f
                        val f = w[i] * skala * skala / (1 + r * r)
                        val sisa = o - d0 * u - e0 * v
                        dd += f * u * u; de += f * u * v; ee += f * v * v; dy += f * u * sisa; ey += f * v * sisa
                    }
                    val det = dd * ee - de * de
                    a = (d0 + (dy * ee - ey * de) / det).coerceIn(-0.35f, 0.35f); b = (e0 + (ey * dd - dy * de) / det).coerceIn(-0.35f, 0.35f)
                }
                m[c + 3 * d] = a; m[c + 3 * e] = b; m[c + 3 * c] = 1 - a - b
            }
        }
        val hasil = Koreksi(g[0], g[1], g[2], m[3], m[6], m[1], m[7], m[2], m[5], h[0], h[1], h[2], s)
        val beda = FloatArray(n) { i ->
            hasil.pada(x, 3 * i)
            fun nada(o: FloatArray) = (MERAH * o[3 * i] + HIJAU * o[3 * i + 1] + BIRU * o[3 * i + 2]).coerceIn(0.002f, 0.98f).let { ln(it / (1 - it)) }
            abs(nada(x) - nada(y))
        }
        return hasil to tengah(beda, n)
    }

    /** Penahan kontras: makin besar makin lama berubah dari yang diingat. */
    private const val TAHAN_KONTRAS = 0.08f
    private const val TAHAN_CAMPUR = 0.03f

    /** Kira-kira 0,06 tinggi gambar lensa utama ([Sejajar.wajar]) pada 3x. */
    private const val GESER_MAKS = 18f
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

    private fun ketajaman(a: Cuplikan, b: Cuplikan, l: Letak): Float {
        val m = mirip(a, b, l, 1)
        return m - maxOf(maxOf(mirip(a, b, l.copy(x = l.x + 3f), 1), mirip(a, b, l.copy(x = l.x - 3f), 1)), maxOf(mirip(a, b, l.copy(y = l.y + 3f), 1), mirip(a, b, l.copy(y = l.y - 3f), 1)))
    }

    private fun cariLetak(a: Cuplikan, b: Cuplikan, dugaan: Letak?): Pair<Letak, Float> {
        var l = dugaan ?: Letak.PAS
        if (dugaan == null) {
            var m = -2f
            // Benda setengah meter di depan HP bergeser 13 titik antara 1x dan 3x, hampir seluruhnya ke atas atau ke bawah
            for (s in -2..2) for (y in -5..5) for (x in -2..2) {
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
                if (abs(c.x) > 9f || abs(c.y) > GESER_MAKS || abs(c.skala - 1f) > 0.16f) continue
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

// ---- Warna tidak melompat saat lensa berganti ----

/**
 * Menahan lompatan warna dan terang sesaat sesudah lensa berganti pada mode Sinematik.
 *
 * Kamera yang baru dibuka masih mencari putih dan pajanannya. Di video 6.9 ultra-wide berubah 1,5 kali lebih biru dalam dua gambar, dan
 * koreksinya ([PencocokWarna]) baru menyusul seperempat detik kemudian. Gambar kecil tiap bingkai sudah ada di prosesor sebelum bingkainya
 * tampil, jadi lompatannya bisa diukur dan ditahan pada bingkai itu juga. Yang ditahan hanya perubahan mendadak: penahannya mengendur
 * perlahan, sehingga warna yang sebenarnya tetap tercapai.
 */
class PenjagaWarna {
    private var lalu = FloatArray(0)
    private var kini = FloatArray(L * T * 3)
    private var zoomLalu = 0f
    private val tahan = FloatArray(3)
    private val banding = Array(3) { FloatArray(MX * MY) }

    /** Pengali terang linear untuk merah, hijau, dan biru. */
    val pengali = floatArrayOf(1f, 1f, 1f)
    val netral get() = pengali.all { it == 1f }

    fun lupakan() { zoomLalu = 0f; tahan.fill(0f); pengali.fill(1f) }

    /**
     * @param rgba gambar kecil bingkai ini, [lebar] x [tinggi], dan [zoom] = zoomnya
     * @param jaga lensanya baru saja berganti; selain itu penahannya hanya dilepas
     */
    fun terima(rgba: ByteBuffer, lebar: Int, tinggi: Int, zoom: Float, dt: Float, jaga: Boolean) {
        cuplik(rgba, lebar, tinggi)
        if (zoomLalu > 0f && jaga) ukur(zoom)?.let { for (i in 0..2) tahan[i] = (tahan[i] - it[i]).coerceIn(-TERJAUH, TERJAUH) }
        val e = exp(-dt / if (jaga) KENDUR else KENDUR / 2)
        val paling = LAJU * dt * if (jaga) 1f else 2f
        for (i in 0..2) { tahan[i] -= (tahan[i] * (1 - e)).coerceIn(-paling, paling); if (abs(tahan[i]) < 0.004f) tahan[i] = 0f; pengali[i] = exp(tahan[i]) }
        val t = lalu; lalu = kini; kini = if (t.size == kini.size) t else FloatArray(L * T * 3)
        zoomLalu = zoom
    }

    private fun cuplik(b: ByteBuffer, lebar: Int, tinggi: Int) {
        for (y in 0 until T) for (x in 0 until L) for (c in 0..2) {
            var s = 0f
            for (j in 0..1) for (i in 0..1) s += LINEAR[b.get(((y * 2 + j) * tinggi / (2 * T) * lebar + (x * 2 + i) * lebar / (2 * L)) * 4 + c).toInt() and 255]
            kini[(y * L + x) * 3 + c] = s / 4
        }
    }

    private fun ambil(k: FloatArray, u: Float, v: Float, c: Int): Float {
        val x = (u * L - 0.5f).coerceIn(0f, L - 1.001f); val y = (v * T - 0.5f).coerceIn(0f, T - 1.001f)
        val i = x.toInt(); val j = y.toInt(); val p = x - i; val q = y - j; val o = (j * L + i) * 3 + c
        return (k[o] * (1 - p) + k[o + 3] * p) * (1 - q) + (k[o + L * 3] * (1 - p) + k[o + L * 3 + 3] * p) * q
    }

    /** Seberapa jauh warnanya berubah sejak bingkai lalu (logaritma), pada bagian pandangan yang sama. Null bila terlalu sedikit yang bisa dibandingkan. */
    private fun ukur(zoom: Float): FloatArray? {
        val sempit = maxOf(zoom, zoomLalu)
        var n = 0
        for (y in 0 until MY) for (x in 0 until MX) {
            val u = (x + 0.5f) / MX - 0.5f; val v = (y + 0.5f) / MY - 0.5f
            val a = zoomLalu / sempit * 0.94f; val b = zoom / sempit * 0.94f
            var terang = 0f; var gelap = 1f
            for (c in 0..2) {
                val p = ambil(lalu, 0.5f + u * a, 0.5f + v * a, c); val q = ambil(kini, 0.5f + u * b, 0.5f + v * b, c)
                terang = maxOf(terang, p, q); gelap = minOf(gelap, p, q)
                banding[c][n] = ln((q + 0.0008f) / (p + 0.0008f))
            }
            if (terang < 0.7f && gelap > 0.0012f) n++ // yang jenuh atau hitam tidak menunjukkan warnanya
        }
        if (n < 24) return null
        return FloatArray(3) { c -> banding[c].sort(0, n); banding[c][n / 2] }
    }

    companion object {
        private const val L = 21
        private const val T = 38
        private const val MX = 10
        private const val MY = 18
        /** Birunya tembok kuning di telefoto pernah berubah 4,8 kali dalam satu bingkai (video 7.0); dengan batas 0,8 separuhnya masih terlihat. */
        private const val TERJAUH = 1.6f
        /** Tetapan waktu mengendurnya (detik). */
        private const val KENDUR = 0.8f
        /** Paling cepat mengendur sekian (logaritma) per detik. Lompatan besar biasanya hilang sendiri begitu koreksinya menyusul. */
        private const val LAJU = 0.6f
        /** Lamanya dijaga sesudah lensa berganti (milidetik). */
        const val LAMA = 1500L
        private val LINEAR = FloatArray(256) { (it / 255f) * (it / 255f) }
    }
}
