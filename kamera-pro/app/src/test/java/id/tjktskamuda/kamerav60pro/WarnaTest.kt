package id.tjktskamuda.kamerav60pro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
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
        assertTrue(Koreksi(9f, 9f, 9f).batasi().terang < 3.4f)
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
}
