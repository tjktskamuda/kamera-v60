package id.tjktskamuda.kamerav60pro

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GayaTest {
    @Test fun gayaNetralSamaDenganTanpaFilter() {
        assertSame(DAFTAR_FILTER[0], filterGaya(SetelanGaya()))
        assertSame(DAFTAR_FILTER[0], filterGaya(SetelanGaya("cozy", palette = 0)))
        assertEquals("gaya-standar", filterGaya(SetelanGaya("standar", tone = -20)).id)
    }

    @Test fun paletteMengaturKekuatanGaya() {
        val g = DAFTAR_GAYA.first { it.id == "cozy" }
        assertArrayEquals(g.warna, filterGaya(SetelanGaya("cozy")).warna, 1e-6f)
        assertEquals(g.nada[0] / 2, filterGaya(SetelanGaya("cozy", palette = 50)).nada[0], 1e-6f)
        // Tone tetap berlaku walau Palette nol, tetapi karakter gayanya hilang
        val f = filterGaya(SetelanGaya("cozy", tone = 40, palette = 0))
        assertArrayEquals(DAFTAR_FILTER[0].warna, f.warna, 0f)
        assertArrayEquals(floatArrayOf(0.4f, 0f, 0f, 2f), f.gaya, 1e-6f)
    }

    @Test fun hanyaHitamPutihYangTidakMenjagaKulit() {
        for (g in DAFTAR_GAYA) assertEquals(g.id, if (g.hitamPutih) 1f else 2f, filterGaya(SetelanGaya(g.id, tone = 10)).gaya[3], 0f)
        assertEquals(1f, filterGaya(SetelanGaya("hitamputih")).gaya[2], 0f)
        assertTrue(DAFTAR_FILTER.all { f -> f.gaya.all { it == 0f } }) // filter lama tidak berubah
        assertEquals(listOf("Standar", "Vibrant", "Natural", "Luminous", "Dramatic", "Quiet", "Cozy", "Hitam Putih"), DAFTAR_GAYA.map { it.nama })
    }

    @Test fun gayaDisimpanDanDibaca() {
        val s = SetelanGaya("quiet", -35, 60, 45)
        assertEquals(s, bacaGaya(s.id, s.tulis()))
        assertEquals(SetelanGaya(), bacaGaya(null, null))
        assertEquals(SetelanGaya(), bacaGaya("tidakada", "1;2;3"))
        assertEquals(SetelanGaya("cozy"), bacaGaya("cozy", "rusak"))
        assertEquals(SetelanGaya("cozy", 100, -100, 100), bacaGaya("cozy", "900;-900;900"))
    }

    @Test fun kotakGeser() {
        assertEquals(0 to 0, gayaDariKotak(0.5f, 0.5f))
        assertEquals(0 to 0, gayaDariKotak(0.515f, 0.49f)) // dekat tengah menempel ke nol
        assertEquals(100 to 100, gayaDariKotak(1f, 0f))    // kanan atas: paling berwarna dan paling terang
        assertEquals(-100 to -100, gayaDariKotak(0f, 1f))
    }
}
