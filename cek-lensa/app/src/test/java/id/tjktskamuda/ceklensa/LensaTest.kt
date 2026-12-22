package id.tjktskamuda.ceklensa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LensaTest {
    @Test fun setaraLensaV60() {
        // 1/1,56 inci (sekitar 8,19 x 6,14 mm), fokus 5,44 mm = 23 mm
        val utama = fokusSetara(5.44f, 8.19f, 6.14f)!!
        assertEquals(23f, utama, 0.5f)
        assertEquals(Kelas.UTAMA, kelasDariSetara(utama))
        assertEquals(Kelas.TELE, kelasDariSetara(73f))
        assertEquals(Kelas.ULTRA, kelasDariSetara(16f))
        assertNull(kelasDariSetara(null))
        assertNull(fokusSetara(5f, 0f, 0f))
    }

    @Test fun zoomHanyaTeleBilaAdaBukti() {
        assertNull(kelasDariZoom(3.5f, null, 5.4f, 5.4f))
        assertNull(kelasDariZoom(3.5f, null, null, null))
        assertEquals(Kelas.TELE, kelasDariZoom(3.5f, null, 15f, 5.4f))
        assertEquals(Kelas.UTAMA, kelasDariZoom(3.5f, Kelas.UTAMA, 15f, 5.4f))
        assertEquals(Kelas.ULTRA, kelasDariZoom(0.6f, null, null, null))
    }

    @Test fun hitungFps() {
        assertEquals(30f, fps(31, 1_000_000_000L), 0.01f)
        assertEquals(0f, fps(1, 1_000L), 0f)
    }

    @Test fun formatAngka() {
        assertEquals("8,0 MP", megapiksel(3264, 2448))
        assertEquals("50 MP", megapiksel(8192, 6144))
        assertEquals("0,6", desimal(0.6f))
    }

    @Test fun pilihJalurPalingLangsungYangBerhasil() {
        fun r(j: Jalur, s: Status, k: Kelas? = Kelas.TELE) = RingkasanRute(Rute(j, "0"), k, s)
        val zoom = r(Jalur.ZOOM, Status.MASUK)
        val fisik = r(Jalur.FISIK, Status.MASUK)
        val langsungGagal = r(Jalur.LANGSUNG, Status.GAGAL)
        val tersembunyiGelap = r(Jalur.TERSEMBUNYI, Status.GELAP)
        assertEquals(fisik, jalurTerbaik(listOf(zoom, langsungGagal, tersembunyiGelap, fisik), Kelas.TELE) { it })
        assertEquals(tersembunyiGelap, jalurTerbaik(listOf(langsungGagal, tersembunyiGelap), Kelas.TELE) { it })
        assertNull(jalurTerbaik(listOf(langsungGagal), Kelas.TELE) { it })
        assertNull(jalurTerbaik(listOf(zoom), Kelas.ULTRA) { it })
    }
}
