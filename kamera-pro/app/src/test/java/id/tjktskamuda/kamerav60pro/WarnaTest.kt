package id.tjktskamuda.kamerav60pro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
        dekat(h!!.koreksi, benar, 0.05f)
        assertEquals(1.07f, h.letak.skala, 0.02f)
        assertEquals(2.4f, h.letak.x, 0.6f)
        assertEquals(-3.1f, h.letak.y, 0.6f)
        // bingkai berikutnya memakai letak sebelumnya
        val lagi = PencocokWarna.cocokkan(Cuplikan(adegan(0f, 0f, 1f)), lensa(adegan(2.9f, -2.8f, 1.07f), benar), h.letak)
        dekat(lagi!!.koreksi, benar, 0.05f)
    }

    @Test fun pemanasanTidakGagal() = PencocokWarna.pemanasan()

    @Test fun lensaYangSudahSamaTidakDiubah() {
        val a = adegan(0f, 0f, 1f)
        assertTrue(!PencocokWarna.cocokkan(Cuplikan(a), lensa(a, Koreksi.NETRAL))!!.koreksi.berarti)
    }

    @Test fun dindingPolosTetapBisa() {
        val a = FloatArray(Cuplikan.L * Cuplikan.T * 3) { floatArrayOf(0.4f, 0.36f, 0.07f)[it % 3] }
        val benar = Koreksi(1.9f, 2.2f, 2.1f)
        val h = PencocokWarna.cocokkan(Cuplikan(a), lensa(a, benar))!!
        dekat(h.koreksi, benar, 0.05f)
        assertTrue(!h.pasti)
    }

    @Test fun adeganBerbedaDitolak() {
        val lain = adegan(0f, 0f, 1f).let { a -> FloatArray(a.size) { i -> val p = i / 3; a[((Cuplikan.T - 1 - p / Cuplikan.L) * Cuplikan.L + p % Cuplikan.L) * 3 + i % 3] } }
        assertNull(PencocokWarna.cocokkan(Cuplikan(adegan(0f, 0f, 1f)), Cuplikan(lain)))
    }

    @Test fun koreksiMenjagaHitamDanPutih() {
        assertEquals(0f, Koreksi.terapkan(0f, 2.2f), 1e-6f)
        assertEquals(1f, Koreksi.terapkan(1f, 2.2f), 1e-6f)
        assertTrue(Koreksi(30f, 30f, 30f).batasi().terang < 8.5f)
        val s = Koreksi(2f, 1.8f, 1.5f).sebagian(0f, 0f)
        dekat(s, Koreksi.NETRAL, 0.001f)
        dekat(Koreksi(2f, 1.8f, 1.5f).sebagian(1f, 1f), Koreksi(2f, 1.8f, 1.5f), 0.001f)
    }

    @Test fun koreksiBisaDiingat() {
        val k = Koreksi(2.1f, 1.9f, 1.6f)
        dekat(Koreksi.baca(k.tulis())!!, k, 0.001f)
        for (rusak in listOf(null, "", "rusak", "1;2", "1;0;1", "NaN;1;1")) assertNull(Koreksi.baca(rusak))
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
}
