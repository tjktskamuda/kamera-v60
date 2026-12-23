package id.tjktskamuda.kamerav60pro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogikaTest {
    private val semua = setOf(Peran.ULTRA, Peran.UTAMA, Peran.TELE)

    private fun dekat(a: Pair<Float, Float>, b: Pair<Float, Float>) {
        assertEquals(b.first, a.first, 0.001f); assertEquals(b.second, a.second, 0.001f)
    }

    @Test fun zoomMemilihLensaAsli() {
        assertEquals(Peran.ULTRA, peranUntukZoom(0.6f, Peran.UTAMA, semua))
        assertEquals(Peran.UTAMA, peranUntukZoom(1f, Peran.ULTRA, semua))
        assertEquals(Peran.UTAMA, peranUntukZoom(2.9f, Peran.UTAMA, semua))
        assertEquals(Peran.TELE, peranUntukZoom(2.9f, Peran.TELE, semua))
        assertEquals(Peran.TELE, peranUntukZoom(3f, Peran.UTAMA, semua))
        assertEquals(Peran.UTAMA, peranUntukZoom(5f, Peran.UTAMA, setOf(Peran.UTAMA)))
    }

    @Test fun zoomLokalMenyambung() {
        assertEquals(1f, zoomLokal(Peran.ULTRA, 0.6f), 0.001f)
        assertEquals(1.44f, zoomLokal(Peran.ULTRA, 1f), 0.001f)
        assertEquals(1f, zoomLokal(Peran.TELE, 3f), 0.001f)
        assertEquals(1f, zoomLokal(Peran.TELE, 2.9f), 0.001f)
        assertEquals(10f, zoomLokal(Peran.TELE, 30f), 0.001f)
    }

    @Test fun zoomTampilHalus() {
        var d = 1f
        var langkah = 0
        while (d != 3.17f && langkah < 200) { val l = d; d = dekati(d, 3.17f, 0.016f, 0.09f); assertTrue(d > l && d <= 3.17f); langkah++ }
        assertTrue(langkah in 20..60) // sekitar 0,3 sampai 1 detik sampai benar-benar diam
        assertEquals(1f, dekati(1f, 1f, 0.016f, 0.09f), 0f)
        // Lensa utama pada tampilan 3,17x tinggal sepertiganya; telefoto penuh
        assertEquals(0.315f, bagianTampil(1f, 3.17f), 0.001f)
        assertEquals(1f, bagianTampil(3.17f, 3.17f), 0f)
        assertEquals(1f, bagianTampil(3.17f, 1f), 0f)
    }

    @Test fun rekam4KTetapBisaPindahKeUltraWide() {
        val ultra = listOf(PilihanVideo(1920, 1080, 30), PilihanVideo(1280, 720, 30))
        assertEquals(ultra[0], cocokkanVideo(ultra, PILIHAN_VIDEO[0]))
        assertEquals(ultra[0], cocokkanVideo(ultra, VIDEO_SINEMATIK))
    }

    @Test fun blurMengikutiBukaan() {
        val r = DAFTAR_BUKAAN.map(::jariBlur)
        assertTrue(r.zipWithNext().all { (a, b) -> a >= b })
        assertTrue(r.first() == 22f && r.last() < 1f)
    }

    @Test fun label() {
        assertEquals("0,6×", labelZoom(0.6f)); assertEquals("1×", labelZoom(1f))
        assertEquals("2,4×", labelZoom(2.4f)); assertEquals("15×", labelZoom(15.3f))
        assertEquals("1/125", labelRana(8_000_000)); assertEquals("1/30", labelRana(33_333_333)); assertEquals("2 dtk", labelRana(2_000_000_000))
        assertEquals("+0,7", labelEv(4, 1f / 6)); assertEquals("−1,0", labelEv(-6, 1f / 6)); assertEquals("0,0", labelEv(0, 1f / 6))
        assertEquals("∞", labelFokus(0f)); assertEquals("50 cm", labelFokus(2f)); assertEquals("2,0 m", labelFokus(0.5f))
        assertEquals("01:05", labelDurasi(65_400)); assertEquals("1:00:01", labelDurasi(3_601_000))
    }

    @Test fun orientasi() {
        assertEquals(0, bulatkanSudut(40, 0)); assertEquals(90, bulatkanSudut(80, 0))
        assertEquals(0, bulatkanSudut(350, 0)); assertEquals(270, bulatkanSudut(280, 0)); assertEquals(0, bulatkanSudut(358, 90))
        assertEquals(90, bulatkanSudut(-1, 90))
        assertEquals(90, putarFoto(90, 0, false)); assertEquals(0, putarFoto(90, 270, false)); assertEquals(180, putarFoto(270, 90, true))
        // Video belakang harus sama dengan arah foto
        for (s in listOf(0, 90, 180, 270)) assertEquals(putarFoto(90, s, false), putarVideo(s))
    }

    @Test fun cerminDepanSearahDenganKameraBelakang() {
        // Titik pada gambar tegak, sesudah dibalik menurut sumbunya lalu diputar menurut petunjuk putar, harus sama
        // dengan titik yang dibalik kiri-kanan pada gambar yang dilihat orang. Berlaku untuk semua arah HP.
        fun putar(x: Float, y: Float, searahJam: Int): Pair<Float, Float> = when (searahJam) { 90 -> y to -x; 180 -> -x to -y; 270 -> -y to x; else -> x to y }
        for (sudut in listOf(0, 90, 180, 270)) {
            // Gambar tegak tersimpan mendatar 90 derajat ke kiri, jadi putaran yang tersisa adalah sudut HP itu sendiri
            val sisa = (putarVideo(sudut) + 270) % 360
            val (x, y) = 0.3f to 0.7f
            val (bx, by) = if (sumbuCermin(sudut) == 1) -x to y else x to -y
            val dilihat = putar(x, y, sisa)
            assertEquals("sudut $sudut", -dilihat.first to dilihat.second, putar(bx, by, sisa))
        }
    }

    @Test fun titikFokus() {
        // Tengah selalu tengah
        dekat(titikSensor(0.5f, 0.5f, 90, false, 0.75f, 0.75f, 0.75f), 0.5f to 0.5f)
        // Belakang, sensor 90: atas layar = kiri sensor, kanan layar = atas sensor
        dekat(titikSensor(1f, 0f, 90, false, 0.75f, 0.75f, 0.75f), 0f to 0f)
        // Depan, sensor 270 dan pratinjau cermin: atas layar = kanan sensor
        dekat(titikSensor(1f, 0f, 270, true, 0.75f, 0.75f, 0.75f), 1f to 0f)
        // Video 16:9 memakai bagian tengah sensor 4:3
        val (_, y) = titikSensor(1f, 0.5f, 90, false, 0.5625f, 0.5625f, 0.75f)
        assertEquals(0.125f, y, 0.001f)
    }

    @Test fun potong() {
        dekat(potongan(0.75f, 0.75f), 1f to 1f)
        dekat(potongan(0.75f, 0.5625f), 0.75f to 1f)
        dekat(potongan(0.75f, 1f), 1f to 0.75f)
    }

    @Test fun pilihanVideo() {
        val ultra = listOf(PilihanVideo(1920, 1080, 30))
        assertEquals(ultra[0], cocokkanVideo(ultra, PILIHAN_VIDEO[0]))
        assertEquals(ultra[0], cocokkanVideo(ultra, PILIHAN_VIDEO[1]))
        val utama = listOf(PilihanVideo(3840, 2160, 30), PilihanVideo(1920, 1080, 30))
        assertEquals(utama[0], cocokkanVideo(utama, PILIHAN_VIDEO[0]))
        assertEquals(utama[1], cocokkanVideo(utama, PILIHAN_VIDEO[1]))
        assertNull(cocokkanVideo(emptyList(), PILIHAN_VIDEO[0]))
        assertEquals(50_000_000.0, lajuBit(PILIHAN_VIDEO[0], false).toDouble(), 1_000_000.0)
    }

    @Test fun pajananPanjangDipendekkanDiPratinjau() {
        assertEquals(8_000_000L to 100, pajananPratinjau(8_000_000, 100, 6400))
        val (r, i) = pajananPratinjau(1_000_000_000, 100, 6400)
        assertEquals(66_666_666L, r); assertEquals(1500, i)
        assertEquals(6400, pajananPratinjau(30_000_000_000, 400, 6400).second)
    }

    @Test fun nilaiManual() {
        assertEquals(listOf(100, 125, 160, 200), daftarIso(100, 200))
        val r = daftarRana(100_000, 30_000_000_000)
        assertTrue(r.zipWithNext().all { (a, b) -> a < b })
        assertEquals(20, DAFTAR_FILTER.size)
        assertTrue(DAFTAR_FILTER.all { it.warna.size == 18 && it.dasar.size == 4 && it.campuran.size == 3 })
    }

    @Test fun penampungPenstabil() {
        val s = susunStabil(Stabil.STABIL, PilihanVideo(3840, 2160, 30), 0.75f, false)
        assertEquals(3840, s.tinggi); assertEquals(2880, s.lebar); assertEquals(8, s.tunda)
        assertEquals(9f / 16, s.keluarX / s.keluarY, 0.001f)
        val h = susunStabil(Stabil.HORIZON, VIDEO_HORIZON, 0.75f, false)
        assertEquals(h.lebar, h.tinggi)
        // Pada sudut putar mana pun, sudut keluaran tetap di dalam gambar
        assertTrue(kotlin.math.hypot(h.keluarX, h.keluarY) < h.luasX * 0.93f)
        // Keluaran 1080p tidak perlu diperbesar
        assertTrue(h.keluarY / h.luasY * h.tinggi >= 1919f)
        // Sinematik tidak punya kunci horizon
        assertEquals(1, susunStabil(Stabil.HORIZON, VIDEO_SINEMATIK, 0.75f, true).cara)
    }

    @Test fun aliranLuasUntukPenstabil() {
        val v60 = listOf(Ukuran(4080, 3060), Ukuran(3840, 2160), Ukuran(3264, 2448), Ukuran(2560, 1920), Ukuran(1920, 1440), Ukuran(1920, 1080))
        val k4 = PilihanVideo(3840, 2160, 30)
        val hd = PilihanVideo(1920, 1080, 30)
        assertEquals(Ukuran(4080, 3060), aliranStabil(v60, k4, Stabil.STABIL, false))
        assertEquals(Ukuran(2560, 1920), aliranStabil(v60, hd, Stabil.STABIL, false))
        assertEquals(Ukuran(3264, 2448), aliranStabil(v60, hd, Stabil.HORIZON, false))
        // Tidak ada 4:3 yang cukup rinci: pakai ukuran video biasa
        assertEquals(null, aliranStabil(listOf(Ukuran(1920, 1440), Ukuran(3840, 2160)), k4, Stabil.STABIL, false))
        assertEquals(null, aliranStabil(listOf(Ukuran(1920, 1080)), hd, Stabil.STABIL, false))
    }

    @Test fun arahBacaSensor() {
        assertEquals(-1, arahBaca(90, false))
        assertEquals(-1, arahBaca(270, true))
        assertEquals(1, arahBaca(270, false))
    }

    /** Titik pada gambar tegak menjadi titik pada buffer sensor. */
    private fun FloatArray.titik(x: Float, y: Float) = listOf(this[0] * x + this[4] * y + this[12], this[1] * x + this[5] * y + this[13])

    @Test fun matriksKeSensor() {
        // Kamera belakang biasa: kiri atas gambar tegak adalah kiri bawah sensor
        val belakang = matriksSensor(90, false)
        assertEquals(listOf(0f, 1f), belakang.titik(0f, 1f)); assertEquals(listOf(1f, 0f), belakang.titik(1f, 0f)); assertEquals(listOf(0f, 0f), belakang.titik(1f, 1f))
        // Kamera depan dicerminkan: kanan atas pratinjau adalah kanan atas buffer
        val depan = matriksSensor(270, true)
        assertEquals(listOf(1f, 0f), depan.titik(1f, 1f)); assertEquals(listOf(1f, 1f), depan.titik(0f, 1f)); assertEquals(listOf(0f, 0f), depan.titik(1f, 0f))
        // Sensor yang sudah tegak hanya dibalik atas-bawahnya
        assertEquals(listOf(0f, 0f), matriksSensor(0, false).titik(0f, 1f))
        // Bagian kosong di tepi buffer dilewati
        val (u, v) = matriksSensor(90, false, 0.1f, 0f, 0.8f, 0.9f).titik(0f, 1f)
        assertEquals(0.1f, u, 1e-5f); assertEquals(0.9f, v, 1e-5f)
    }

    @Test fun resepDisimpanDanDibaca() {
        for (r in RESEP_UJI) assertEquals(r.copy(stabil = true, beban = Beban.REKAM), Resep.baca(r.tulis()))
        assertEquals(null, Resep.baca(null)); assertEquals(null, Resep.baca("1;9;0;0;0")); assertEquals(null, Resep.baca("rusak"))
    }

    @Test fun memilihYangPalingLancar() {
        fun h(r: Resep, hilang: Float, gagal: String? = null) = HasilUji(r, 30f, hilang, gagal = gagal)
        val sempit = Resep(false); val video = Resep(false, 1); val luas = Resep(true, 1)
        assertEquals(video, resepTerbaik(listOf(h(sempit, 0.18f), h(video, 0.01f), h(luas, 0.09f)))!!.resep)
        // Sama-sama lancar: yang gambarnya lebih luas menang
        assertEquals(luas, resepTerbaik(listOf(h(video, 0f), h(luas, 0.004f)))!!.resep)
        // Uji pembanding dan yang gagal tidak boleh terpilih
        assertEquals(sempit, resepTerbaik(listOf(h(sempit, 0.2f), h(sempit.copy(stabil = false), 0f), h(sempit.copy(beban = Beban.LANGSUNG), 0f), h(video, 0f, "ditolak kamera")))!!.resep)
        assertEquals(null, resepTerbaik(listOf(h(sempit, 0f, "ditolak kamera"))))
        // 24 per detik dan olah ringan hanya dicoba bila masih tersendat, dan hanya menang bila memang jauh lebih lancar
        assertEquals(2, resepLanjutan(h(video, 0.02f), false, true).size)
        assertEquals(24, resepLanjutan(h(video, 0.2f), false, true).last().fps)
        val pelan = video.copy(fps = 24)
        assertEquals(pelan, resepTerbaik(listOf(h(video, 0.18f), h(pelan, 0f)))!!.resep)
        assertEquals(video, resepTerbaik(listOf(h(video, 0.02f), h(pelan, 0f)))!!.resep)
        assertEquals(pelan, Resep.baca(pelan.tulis()))
    }

    @Test fun duaPuluhEmpatMemakaiUkuranTigaPuluh() {
        val k4 = PilihanVideo(3840, 2160, 30); val hd = PilihanVideo(1920, 1080, 30)
        assertEquals(k4.copy(fps = 24), cocokkanVideo(listOf(k4, hd), k4.copy(fps = 24)))
        assertEquals(hd.copy(fps = 24), cocokkanVideo(listOf(hd), k4.copy(fps = 24)))
        assertEquals(k4, cocokkanVideo(listOf(k4, hd), k4))
    }

    @Test fun menghitungGambarHilangDariBerkas() {
        val semua = LongArray(91) { it * 1_000_000L / 30 }
        val (laju, hilang) = nilaiWaktu(semua, 30)!!
        assertEquals(30f, laju, 0.01f); assertEquals(0f, hilang, 0f)
        val (l2, h2) = nilaiWaktu(semua.filterIndexed { i, _ -> i % 5 != 3 }.toLongArray(), 30)!!
        assertEquals(24f, l2, 0.4f); assertEquals(0.2f, h2, 0.01f)
        assertEquals(null, nilaiWaktu(LongArray(3), 30))
    }
}
