package id.tjktskamuda.kamerav60pro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import java.util.Random

class WarnaTest {
    private val acak = Random(3)

    /** Ruangan buatan: dinding berwarna, beberapa benda, dan perubahan terang yang halus. */
    private fun adegan(dx: Float, dy: Float, skala: Float, benih: Int = 0) = FloatArray(Cuplikan.L * Cuplikan.T * 3).also { o ->
        for (y in 0 until Cuplikan.T) for (x in 0 until Cuplikan.L) {
            val u = (x - 24f) * skala + 24f + dx
            val v = (y - 32f) * skala + 32f + dy
            val c = when {
                (u - 14 - benih) * (u - 14 - benih) + (v - 40) * (v - 40) < 60 -> floatArrayOf(0.06f, 0.05f, 0.07f)
                u > 28 && u < 40 && v > 18 + benih && v < 36 + benih -> floatArrayOf(0.5f, 0.48f, 0.46f)
                v > 50 + 2 * sin(u / 6) -> floatArrayOf(0.3f, 0.05f, 0.04f)
                else -> floatArrayOf(0.42f, 0.38f, 0.08f)
            }
            for (k in 0..2) o[(y * Cuplikan.L + x) * 3 + k] = c[k] * (0.8f + 0.2f * sin(u / 20f + v / 30f))
        }
    }

    private fun lensa(a: FloatArray, k: Koreksi) = Cuplikan(FloatArray(a.size) { i ->
        val g = when (i % 3) { 0 -> k.r; 1 -> k.g; else -> k.b }
        (Koreksi.terapkan(a[i], 1f / g) * (1f + 0.03f * acak.nextGaussian().toFloat())).coerceIn(0f, 1f)
    })

    private fun dekat(a: Koreksi, b: Koreksi, batas: Float) =
        assertTrue("$a seharusnya $b", a.selisih(b) < batas)

    @Test fun lensaGelapDanKehijauanDisamakan() {
        val benar = Koreksi(2.16f, 2.0f, 1.74f)
        val h = PencocokWarna.cocokkan(Cuplikan(adegan(0f, 0f, 1f)), lensa(adegan(2.4f, -3.1f, 1.07f), benar))
        assertNotNull(h)
        dekat(h!!.koreksi!!, benar, 0.05f)
        assertEquals(1.07f, h.letak.skala, 0.02f)
        assertEquals(2.4f, h.letak.x, 0.6f)
        assertEquals(-3.1f, h.letak.y, 0.6f)
        // bingkai berikutnya memakai letak sebelumnya
        val lagi = PencocokWarna.cocokkan(Cuplikan(adegan(0f, 0f, 1f)), lensa(adegan(2.9f, -2.8f, 1.07f), benar), h.letak)
        dekat(lagi!!.koreksi!!, benar, 0.05f)
    }

    @Test fun pemanasanTidakGagal() = PencocokWarna.pemanasan()

    @Test fun lensaYangSudahSamaTidakDiubah() {
        val a = adegan(0f, 0f, 1f)
        assertTrue(!PencocokWarna.cocokkan(Cuplikan(a), lensa(a, Koreksi.NETRAL))!!.koreksi!!.berarti)
    }

    @Test fun dindingPolosTetapBisa() {
        val a = FloatArray(Cuplikan.L * Cuplikan.T * 3) { floatArrayOf(0.4f, 0.36f, 0.07f)[it % 3] }
        val benar = Koreksi(1.9f, 2.2f, 2.1f)
        val h = PencocokWarna.cocokkan(Cuplikan(a), lensa(a, benar))!!
        dekat(h.koreksi!!, benar, 0.05f)
        assertTrue(!h.pasti)
    }

    @Test fun adeganBerbedaDitolak() {
        val lain = adegan(0f, 0f, 1f).let { a -> FloatArray(a.size) { i -> val p = i / 3; a[((Cuplikan.T - 1 - p / Cuplikan.L) * Cuplikan.L + p % Cuplikan.L) * 3 + i % 3] } }
        assertNull(PencocokWarna.cocokkan(Cuplikan(adegan(0f, 0f, 1f)), Cuplikan(lain)))
    }

    /** Garis sejajar cocok di mana pun sepanjang garisnya, jadi satu ukuran saja belum menentukan letaknya. */
    @Test fun polaGarisTidakMenentukanLetak() {
        fun buat(gx: Float, gy: Float, k: Float) = Cuplikan(FloatArray(Cuplikan.L * Cuplikan.T * 3) { i -> val p = i / 3; val x = p % Cuplikan.L + gx; val y = p / Cuplikan.L + gy
            0.3f + 0.2f * kotlin.math.sin(x / 3f) + k * kotlin.math.sin(y / 4f) })
        val garis = checkNotNull(PencocokWarna.cocokkan(buat(0f, 0f, 0.01f), buat(2f, 3f, 0.01f))); assertFalse(garis.yakin)
        val kotak = checkNotNull(PencocokWarna.cocokkan(buat(0f, 0f, 0.2f), buat(2f, 3f, 0.2f))); assertTrue(kotak.yakin); assertEquals(3f, kotak.letak.y, 0.3f)
        assertFalse("tembok polos", PencocokWarna.cocokkan(Cuplikan(FloatArray(Cuplikan.L * Cuplikan.T * 3) { 0.3f }), Cuplikan(FloatArray(Cuplikan.L * Cuplikan.T * 3) { 0.2f }))?.yakin == true)
    }

    @Test fun koreksiMenjagaHitamDanPutih() {
        assertEquals(0f, Koreksi.terapkan(0f, 2.2f), 1e-6f)
        assertEquals(1f, Koreksi.terapkan(1f, 2.2f), 1e-6f)
        assertTrue(Koreksi(30f, 30f, 30f).batasi().terang < 8.5f)
        val s = Koreksi(2f, 1.8f, 1.5f).sebagian(0f, 0f)
        dekat(s, Koreksi.NETRAL, 0.001f)
        dekat(Koreksi(2f, 1.8f, 1.5f).sebagian(1f, 1f), Koreksi(2f, 1.8f, 1.5f), 0.001f)
    }

    /** Telefoto V60 menurut videonya: birunya kurang, dan temboknya sudah pas padahal abu-abunya kekuningan. */
    private val campuran = Koreksi(1.25f, 1.2f, 1.8f, 0f, 0.1f, 0f, 0.11f, -0.03f, -0.07f)

    /** Kamera yang gambarnya menjadi [a] setelah dikoreksi dengan [k]. */
    private fun lensaBercampur(a: FloatArray, k: Koreksi, bintik: Float = 0.02f): Cuplikan {
        val o = a.copyOf()
        for (i in o.indices step 3) { // balikkan hitungannya dengan mendekatinya berulang-ulang
            val x = floatArrayOf(a[i], a[i + 1], a[i + 2]); val c = FloatArray(3)
            repeat(60) { x.copyInto(c); k.pada(c, 0); for (j in 0..2) x[j] = (x[j] * (a[i + j] / maxOf(1e-4f, c[j]))).coerceIn(0.0005f, 0.98f) }
            for (j in 0..2) o[i + j] = (x[j] * (1f + bintik * acak.nextGaussian().toFloat())).coerceIn(0f, 1f)
        }
        return Cuplikan(o)
    }

    private fun meleset(k: Koreksi, dari: Cuplikan, ke: FloatArray, titik: (FloatArray, Int) -> Boolean): Float {
        val o = dari.rgb.copyOf(); val d = ArrayList<Float>()
        for (i in o.indices step 3) if (titik(ke, i)) { k.pada(o, i); for (j in 0..2) d += kotlin.math.abs(sqrt(o[i + j]) - sqrt(ke[i + j])) * 255 }
        return d.sorted()[d.size / 2]
    }

    @Test fun temboknyaPasAbuAbunyaJuga() {
        val a = adegan(0f, 0f, 1f); val baru = lensaBercampur(a, campuran)
        val k = PencocokWarna.cocokkan(Cuplikan(a), baru)!!.koreksi!!
        val abu = { p: FloatArray, i: Int -> p[i] > 0.3f && p[i + 2] > 0.7f * p[i] }; val tembok = { p: FloatArray, i: Int -> p[i + 1] > 0.3f && p[i + 2] < 0.3f * p[i] }
        val merah = { p: FloatArray, i: Int -> p[i] > 0.2f && p[i + 1] < 0.3f * p[i] }
        for (t in listOf(abu, tembok, merah)) assertTrue("$k ${meleset(k, baru, a, t)}", meleset(k, baru, a, t) < 4f)
        // Penguatan saja memang tidak sanggup: itulah lompatan warna yang terlihat di video
        val penguatan = Koreksi(k.r, k.g, k.b); assertTrue(maxOf(meleset(penguatan, baru, a, abu), meleset(penguatan, baru, a, tembok)) > 4f)
    }

    /** Hanya tembok yang terlihat: campuran yang sudah dikenal tidak boleh dilupakan. */
    @Test fun campuranDiingatDiDepanTembok() {
        val a = FloatArray(Cuplikan.L * Cuplikan.T * 3) { floatArrayOf(0.42f, 0.38f, 0.08f)[it % 3] }
        val lama = PencocokWarna.cocokkan(Cuplikan(a), lensaBercampur(a, campuran), ingat = campuran)!!.koreksi!!
        dekat(lama, campuran, 0.08f)
        // Benda abu-abu yang baru masuk gambar sesudahnya tetap abu-abu
        val b = adegan(0f, 0f, 1f); assertTrue("$lama", meleset(lama, lensaBercampur(b, campuran), b) { p, i -> p[i] > 0.3f && p[i + 2] > 0.7f * p[i] } < 5f)
        val k = PencocokWarna.cocokkan(Cuplikan(a), lensaBercampur(a, campuran))!!.koreksi!! // belum pernah diukur
        assertTrue("$k", listOf(k.rg, k.rb, k.gr, k.gb, k.br, k.bg).all { kotlin.math.abs(it) < 0.06f })
    }

    @Test fun campuranMenjagaAbuAbuDanPutih() {
        val o = floatArrayOf(0.3f, 0.3f, 0.3f, 1f, 1f, 1f, 0f, 0f, 0f); val k = Koreksi(1f, 1f, 1f, 0.2f, -0.1f, 0.05f, 0.1f, -0.2f, 0.1f)
        val p = o.copyOf(); for (i in p.indices step 3) k.pada(p, i)
        for (i in o.indices) assertEquals(o[i], p[i], 1e-5f)
        val m = k.campur // GPU menghitung hal yang sama
        val x = floatArrayOf(0.5f, 0.2f, 0.1f); val y = x.copyOf().also { k.pada(it, 0) }
        for (c in 0..2) assertEquals(y[c], m[c] * x[0] + m[c + 3] * x[1] + m[c + 6] * x[2], 1e-5f)
        dekat(campuran.sebagian(1f, 1f), campuran, 0.001f); assertEquals(0f, campuran.sebagian(1f, 0f).rb, 1e-6f)
        dekat(Koreksi.NETRAL.menuju(campuran, 1f), campuran, 0.001f)
    }

    /**
     * Benda setengah meter di depan HP, di ruangan gelap (video 6.5): telefoto tertutup kabut keunguan (45, 30, 55 dari 255), kontrasnya
     * lebih keras, dan isinya bergeser 13 titik.
     */
    @Test fun kabutUnguDibuangDanLetakJauhKetemu() {
        fun l(v: Float) = (v / 255f) * (v / 255f)
        val kabut = Koreksi(1.6f, 1.2f, 1.5f, 0.02f, 0.08f, 0f, 0.1f, 0.02f, 0.05f, l(45f), l(30f), l(55f), 0.8f)
        val utama = adegan(0f, 0f, 1f).also { a -> for (i in a.indices step 3) if (a[i] < 0.07f) { a[i] = l(22f); a[i + 1] = l(18f); a[i + 2] = l(21f) } }
        fun geser(a: FloatArray, dy: Int) = FloatArray(a.size) { i -> val p = i / 3; val y = (p / Cuplikan.L + dy).coerceIn(0, Cuplikan.T - 1); a[(y * Cuplikan.L + p % Cuplikan.L) * 3 + i % 3] }
        for (dy in listOf(0, 13, -13)) {
            val sasaran = geser(utama, dy); val baru = lensaBercampur(sasaran, kabut, 0.01f)
            val h = PencocokWarna.cocokkan(Cuplikan(utama), baru)!!; val k = h.koreksi!!
            assertEquals("letak $dy", dy.toFloat(), h.letak.y, 0.7f)
            val hitam = { p: FloatArray, i: Int -> p[i] < 0.01f }; val abu = { p: FloatArray, i: Int -> p[i] > 0.3f && p[i + 2] > 0.7f * p[i] }; val tembok = { p: FloatArray, i: Int -> p[i + 1] > 0.25f && p[i + 2] < 0.3f * p[i] }
            for ((n, t) in listOf("hitam" to hitam, "abu" to abu, "tembok" to tembok)) assertTrue("$dy $n ${meleset(k, baru, sasaran, t)} ${k.ringkas}", meleset(k, baru, sasaran, t) < 6f)
        }
    }

    @Test fun kabutDanKontrasMenjagaPutih() {
        val k = Koreksi(1.6f, 1.2f, 1.5f, hr = 0.03f, hg = 0.01f, hb = 0.05f, kontras = 0.8f)
        val o = floatArrayOf(1f, 1f, 1f, 0f, 0f, 0f); for (i in 0..1) k.pada(o, 3 * i)
        for (i in 0..2) assertEquals(1f, o[i], 1e-5f)
        for (i in 3..5) assertEquals(0f, o[i], 0.001f) // 8 dari 255 di layar, tidak terbedakan dari hitam
        // Makin terang tetap makin terang, tanpa bagian yang rata karena terpotong
        var lalu = -1f; for (v in 0..255) { val t = Koreksi.terapkan(Koreksi.tanpaKabut((v / 255f) * (v / 255f), 0.03f), 1.6f, 0.8f); assertTrue("$v", t > lalu); lalu = t }
        assertEquals(k, Koreksi.baca(k.tulis())); assertEquals(1f, k.sebagian(0f, 0f).kontras, 1e-6f); assertEquals(0f, k.sebagian(0f, 1f).hb, 1e-6f)
        assertEquals(Koreksi.terapkan(0.3f, 1.7f), Koreksi.terapkan(0.3f, 1.7f, 0.99999f), 1e-3f)
    }

    /**
     * Ultra-wide di ruangan gelap (video 6.8): nyaris hitam, berbintik, dan kontrasnya jauh lebih keras. Bagian gelapnya dulu menjadi
     * hitam pekat bertabur titik terang, padahal di lensa utama abu-abu tua yang rata.
     */
    @Test fun gelapUltraWideTidakMenjadiBintik() {
        fun l(v: Float) = (v / 255f) * (v / 255f)
        val gelap = floatArrayOf(10f, 9f, 12f); val g = floatArrayOf(1.4f, 1.6f, 1.25f)
        val utama = adegan(0f, 0f, 1f).also { a -> for (i in a.indices) if (i / 3 / Cuplikan.L > 34) a[i] = l(gelap[i % 3] + if (i / 3 % Cuplikan.L / 8 % 2 == 0) 0f else 14f) }
        val asli = FloatArray(utama.size) { i -> val o = utama[i] / (1 - utama[i]) / g[i % 3]; val u = o.pow(1 / 0.62f); u / (1 + u) * 0.9996f + l(5f) }
        // Seperti yang dibaca dari GPU: 192 x 256 titik, bulat 0 sampai 255, bintiknya terpotong di hitam
        val isi = java.nio.ByteBuffer.allocate(Cuplikan.L * Cuplikan.T * Cuplikan.PETAK * Cuplikan.PETAK * 4); val lebar = Cuplikan.L * Cuplikan.PETAK
        fun bintik(v: Float, b: Float) = Math.round(sqrt(v) * 255 + b * acak.nextGaussian().toFloat()).coerceIn(0, 255)
        for (y in 0 until Cuplikan.T * Cuplikan.PETAK) for (x in 0 until lebar) for (c in 0..2) isi.put((y * lebar + x) * 4 + c, bintik(asli[(y / Cuplikan.PETAK * Cuplikan.L + x / Cuplikan.PETAK) * 3 + c], 3f).toByte())
        val k = PencocokWarna.cocokkan(Cuplikan(utama), Cuplikan.dari(isi))!!.koreksi!!
        val d = ArrayList<Float>(); val o = FloatArray(3)
        for (i in utama.indices step 3) if (i / 3 / Cuplikan.L > 34 && i / 3 % Cuplikan.L / 8 % 2 == 0) { for (c in 0..2) o[c] = l(bintik(asli[i + c], 1.5f).toFloat()); k.pada(o, 0); for (c in 0..2) d += sqrt(o[c]) * 255 - gelap[c] }
        val rata = d.average(); val sebar = sqrt(d.map { (it - rata) * (it - rata) }.average())
        assertTrue("rata $rata, sebar $sebar, ${k.ringkas}", kotlin.math.abs(rata) < 5 && sebar < 6)
        assertTrue("hitam pekat ${d.withIndex().count { (i, v) -> v + gelap[i % 3] < 2f } * 100 / d.size}% ${k.ringkas}", d.withIndex().count { (i, v) -> v + gelap[i % 3] < 2f } < d.size / 50)
    }

    @Test fun koreksiBisaDiingat() {
        val k = Koreksi(2.1f, 1.9f, 1.6f)
        dekat(Koreksi.baca(k.tulis())!!, k, 0.001f)
        assertEquals(campuran.batasi(), Koreksi.baca(campuran.tulis())); dekat(Koreksi.baca("2.1;1.9;1.6")!!, k, 0.001f)
        for (rusak in listOf(null, "", "rusak", "1;2", "1;0;1", "NaN;1;1", "1;1;1;0", "1;1;1;0;0;0;0;0;0")) assertNull(Koreksi.baca(rusak))
    }

    @Test fun koreksiMemudarSaatCahayaBerubah() {
        assertEquals(1f, bobotTerang(0f), 1e-6f)
        assertTrue(bobotTerang(8f) < 0.01f)
        assertTrue(bobotRona(0.05f, 0.05f) > 0.9f)
        assertTrue(bobotRona(0.46f, -0.55f) < 0.05f)
        assertTrue(kotakCahaya(kegelapan(3200, 33_000_000)) > kotakCahaya(kegelapan(50, 500_000)))
    }

    /** Adegan acak bernada gelap sampai terang, dilihat lewat aliran dengan nada tertentu. */
    private fun adegan(benih: Int, n: Nada, geser: Float = 0f): Cuplikan {
        val r = java.util.Random(benih.toLong()); val t = Array(9 * 12) { FloatArray(3) { 0.03f + 0.85f * r.nextFloat() } }; val s = java.util.Random(benih + 100L)
        return Cuplikan(FloatArray(Cuplikan.L * Cuplikan.T * 3) { i ->
            val x = (i / 3 % Cuplikan.L + geser).coerceIn(0f, Cuplikan.L - 1f); val y = i / 3 / Cuplikan.L
            val c = t[(y * 12 / Cuplikan.T) * 9 + (x * 9 / Cuplikan.L).toInt()][i % 3]
            (c / n.kali + n.geser + 0.004f * s.nextGaussian().toFloat()).coerceIn(0f, 1f).let { it * it }
        })
    }

    @Test fun nadaAliranKecilTerukur() {
        for (n in listOf(Nada.SAMA, Nada.TERBATAS, Nada(0.11f, 1.25f))) for (geser in listOf(0f, 0.6f)) {
            val h = checkNotNull(Nada.ukur(adegan(3, n), adegan(3, Nada.SAMA, geser)))
            assertEquals("$n", n.geser, h.geser, 0.012f); assertEquals("$n", n.kali, h.kali, 0.035f)
            assertEquals(h, Nada.baca(h.tulis()))
        }
        assertEquals(Nada.SAMA, Nada.ukur(adegan(5, Nada.SAMA), adegan(5, Nada.SAMA)))
        assertNull(Nada.ukur(adegan(5, Nada.SAMA), adegan(6, Nada(0.3f, 2f))))   // bukan adegan yang sama
        val polos = Cuplikan(FloatArray(Cuplikan.L * Cuplikan.T * 3) { 0.2f }); assertNull(Nada.ukur(polos, polos))
        for (s in listOf(null, "", "1", "NaN;1", "0.5;1", "0.1;3")) assertNull(Nada.baca(s))
    }

    @Test fun nadaDitebakDariLensaLama() {
        val lama = adegan(4, Nada.SAMA)
        fun redup(c: Cuplikan) = Cuplikan(FloatArray(c.rgb.size) { Koreksi.terapkan(c.rgb[it], 0.6f) })
        val g = { c: Cuplikan -> checkNotNull(PencocokWarna.cocokkan(lama, c)).galat }
        val pucat = Cuplikan(FloatArray(lama.rgb.size) { val c = sqrt(redup(adegan(4, Nada.SAMA)).rgb[it]); (c / Nada.TERBATAS.kali + Nada.TERBATAS.geser).let { v -> v * v } })
        assertTrue(g(Nada.TERBATAS.pada(pucat)) < 0.7f * g(pucat))
        val benar = redup(adegan(4, Nada.SAMA)); assertTrue(g(benar) < 0.7f * g(Nada.TERBATAS.pada(benar)))
    }

    /** Angka dari uji di V60 pada ruangan redup: lensa utama 145, telefoto 61, ultra-wide 59 dari 255. */
    @Test fun lensaGelapDisamakanTerangnya() {
        fun l(v: Float) = (v / 255f) * (v / 255f)
        for (gelap in listOf(59f, 61f, 90f)) assertEquals(145f, kotlin.math.sqrt(Koreksi.terapkan(l(gelap), Koreksi.kasar(l(145f), l(gelap)).g)) * 255f, 6f)
        assertEquals("sama terang, tidak diubah", 1f, Koreksi.kasar(0.2f, 0.2f).g, 0.001f)
        assertTrue("yang hitam tidak dipaksa", Koreksi.kasar(0.3f, 0.0001f).g < 8.5f)
    }

    /**
     * Video 6.9: sesudah 3x ke 0,6x, ultra-wide berubah 1,5 kali lebih biru dalam dua gambar dan baru dibetulkan delapan gambar kemudian,
     * selagi zoomnya melebar. Warna di layar tidak boleh ikut melompat, dan pada akhirnya harus tetap warna yang sebenarnya.
     */
    @Test fun warnaTidakMelompatSaatLensaBerganti() {
        fun gambar(zoom: Float, kali: FloatArray, n: Int): java.nio.ByteBuffer {
            val b = java.nio.ByteBuffer.allocateDirect(168 * 308 * 4)
            for (y in 0 until 308) for (x in 0 until 168) {
                val u = (x - 84f) / 84 / zoom + 0.004f * sin(n * 0.7f); val v = (y - 154f) / 84 / zoom
                val a = when { u * u + v * v < 0.05f -> floatArrayOf(0.9f, 0.88f, 0.85f); u > 0.6f -> floatArrayOf(0.30f, 0.28f, 0.10f); v > 0.5f -> floatArrayOf(0.10f, 0.09f, 0.05f); else -> floatArrayOf(0.12f, 0.06f, 0.04f) }
                val pola = 0.7f + 0.3f * sin(u * 23f) * sin(v * 19f)
                for (c in 0..2) { val l = a[c] * pola * kali[c]; b.put((y * 168 + x) * 4 + c, (255 * sqrt(l / (1 + l * 0.1f)).coerceIn(0f, 1f) + acak.nextGaussian().toFloat()).coerceIn(0f, 255f).toInt().toByte()) }
            }
            return b
        }
        for (telat in listOf(4, 7)) {
            val j = PenjagaWarna(); val nampak = ArrayList<FloatArray>()
            for (n in 0 until 75) {
                val lensa = if (n < 12) 1f else 0f
                val putih = floatArrayOf(if (n in 15..15 + telat) 0.68f else 1f, if (n in 15..15 + telat) 0.9f else 1f, if (n in 15..15 + telat) 1.35f else 1f)
                val kali = FloatArray(3) { c -> putih[c] * if (lensa > 0f || n > 14) 1f else floatArrayOf(0.84f, 0.97f, 1.1f)[c] }
                j.terima(gambar(1f - 0.4f * (n / 20f).coerceAtMost(1f), kali, n), 168, 308, 1f - 0.4f * (n / 20f).coerceAtMost(1f), 1 / 30f, n in 12..57)
                nampak += FloatArray(3) { c -> kali[c] * j.pengali[c] }
            }
            val lompat = nampak.zipWithNext { a, b -> (0..2).maxOf { abs(kotlin.math.ln(b[it] / a[it])) } }
            assertTrue("lompatan terbesar ${lompat.max()} (tanpa penjaga 0,39)", lompat.max() < 0.07f)
            val jauh = nampak.maxOf { a -> (0..2).maxOf { abs(kotlin.math.ln(a[it])) } }
            assertTrue("penyimpangan terbesar $jauh", jauh < 0.16f)
            for (c in 0..2) assertEquals("warna akhirnya", 1f, nampak.last()[c], 0.02f)
        }
        val d = PenjagaWarna(); repeat(20) { d.terima(gambar(1f, floatArrayOf(1f + it * 0.01f, 1f, 1f), it), 168, 308, 1f, 1 / 30f, false) }
        assertTrue("tanpa ganti lensa gambarnya tidak disentuh", d.netral)
    }

    /** Video 7.0: birunya tembok kuning menjadi 4,8 kali lipat pada bingkai pertama telefoto, dan koreksinya baru menyusul 0,2 detik kemudian. */
    @Test fun penjagaMenahanKilatanBiruTelefoto() {
        val warna = floatArrayOf(0.4f, 0.3f, 0.0235f)
        fun gambar(kali: Float, n: Int): java.nio.ByteBuffer {
            val b = java.nio.ByteBuffer.allocateDirect(168 * 308 * 4)
            for (i in 0 until 168 * 308) { val x = i % 168; val y = i / 168; val t = 0.8f + 0.2f * kotlin.math.sin((x + n) / 9f) * kotlin.math.cos(y / 14f)
                for (c in 0..2) b.put(4 * i + c, (sqrt((warna[c] * t * if (c == 2) kali else 1f).coerceIn(0f, 1f)) * 255 + 0.5f).toInt().toByte()) }
            return b
        }
        val j = PenjagaWarna(); val nampak = ArrayList<Float>()
        for (n in 0 until 60) {
            val kali = if (n < 10) 1f else if (n < 14) 4.8f else maxOf(1.15f, 4.8f - (n - 13) * 1.2f)
            j.terima(gambar(kali, n), 168, 308, 3f, 1 / 30f, n in 10..55); nampak += kali * j.pengali[2]
        }
        assertTrue("kilatan ${nampak.max()}", nampak.max() < 1.3f && nampak.min() > 0.8f)
        assertTrue("lompatan", nampak.zipWithNext { a, b -> abs(kotlin.math.ln(b / a)) }.max() < 0.12f)
    }
}
