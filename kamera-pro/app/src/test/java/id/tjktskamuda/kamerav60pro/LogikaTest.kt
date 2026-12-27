package id.tjktskamuda.kamerav60pro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ln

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

    /** Langkah zoom tiap bingkai (persen) pada 30 bingkai per detik. */
    private fun langkah(z: GerakZoom, dari: Double, sampai: Double): List<Float> {
        val t = generateSequence(dari) { it + 1 / 30.0 }.takeWhile { it <= sampai }.map { z.pada(it) }.toList()
        return t.zipWithNext { a, b -> (b / a - 1) * 100 }
    }

    @Test fun zoomLangsungMenyahutLaluBerhentiPelan() {
        val z = GerakZoom()
        z.tuju(1.0, 2f, false)
        val l = langkah(z, 1.0, 2.0)
        assertTrue("sudah terlihat bergerak pada gambar pertama: ${l[0]}", l[0] in 0.8f..2f)
        assertTrue("separuh jalan dalam seperempat detik: ${z.pada(1.25)}", z.pada(1.25) > 1.42f)
        assertTrue("${l.max()}", l.max() in 5f..8f)   // iPhone: 6,9
        assertTrue(l.all { it >= -0.001f })
        assertEquals(2f, z.pada(1.61), 0.002f)
        assertTrue(!z.selesai(1.4) && z.selesai(1.62))
        // Berhentinya tetap pelan, dan perubahan laju di antara dua bingkai tidak terasa menyentak
        assertTrue("${l.filter { it > 0.01f }.takeLast(2)}", l.last { it > 0.01f } < 0.8f)
        assertTrue(l.zipWithNext { a, b -> kotlin.math.abs(b - a) }.max() < 2.2f)
        val jauh = GerakZoom(); jauh.tuju(1.0, 3.1f, false)
        assertTrue("1x ke 3x", jauh.pada(1.3) > 1.72f && !jauh.selesai(1.6) && jauh.selesai(1.73))
    }

    /** Dari kecepatan apa pun ke tujuan mana pun: tidak pernah kebablasan lalu kembali. */
    @Test fun zoomTidakKebablasan() {
        for (awal in listOf(2f, 3.1f, 0.6f)) for (saat in 1..20) for (ke in listOf(1.15f, 1.5f, 2.9f, 3.1f, 5f, 0.6f, 0.93f)) {
            val z = GerakZoom(1f); z.tuju(1.0, awal, false)
            val s = 1 + saat / 30.0; val p = z.pada(s); val laju = ln(p / z.pada(s - 0.005))
            z.tuju(s, ke, false)
            val t = (0..90).map { z.pada(s + it / 60.0) }
            assertEquals(ke, t.last(), 0.003f)
            if (laju * ln(ke / p) >= 0) {
                val naik = ke > p; val lewat = t.maxOf { if (naik) ln(it / ke) else ln(ke / it) }
                assertTrue("$awal $saat $ke lewat $lewat", lewat < if (abs(ln(ke / p)) < 0.12f) 0.03f else 0.004f)
            }
        }
    }

    /**
     * Layar pada mode Sinematik: gambarnya diolah 60 sampai 250 ms sesudah dipotret, dan lensa berikutnya baru ada setelah beberapa saat.
     * Gerakan di layar harus langsung menyahut, tidak pernah mundur, dan tidak pernah melompat.
     */
    @Test fun zoomDiLayarSinematikMulus() {
        fun jalan(dari: Float, ke: Float, siap: Double, telat: Double): List<Float> {
            val g = GerakZoom(dari); val z = ZoomLayar(); var tampil = dari
            val antre = ArrayDeque<Triple<Double, Float, Float>>(); var slot = Triple(0.0, dari, dari / 1.15f)
            val hasil = ArrayList<Float>(); var ditekan = false
            for (i in -20..150) {
                val t = i / 60.0
                if (t >= 0 && !ditekan) { ditekan = true; g.tuju(t, ke, false) }
                if (i % 2 == 0) { // gambar kamera, diolah [telat] detik kemudian
                    val lebar = t >= siap || ke > dari
                    val besar = if (lebar) minOf(ke, dari) else dari
                    val (b, s) = batasZoomLensa(besar, !lebar && ditekan)
                    tampil = g.pada(t - telat, b, s, !lebar && ditekan)
                    val p = maxOf(lebarPenampung(tampil, g.lihat(t + 0.12)), besar * MENDAHULUI)
                    antre += Triple(t + 0.05, tampil, maxOf(p / 1.15f, besar * 0.9f))
                }
                while (antre.isNotEmpty() && antre.first().first <= t) slot = antre.removeFirst()
                hasil += z.pada(t, g.titik(t), slot.third)
            }
            return hasil.drop(19)
        }
        for ((dari, ke) in listOf(1f to 3.1f, 3.1f to 1f, 1f to 0.6f, 0.6f to 1f)) for (siap in listOf(0.0, 0.1, 0.2, 0.35, 0.6)) for (telat in listOf(0.0, 0.08, 0.2)) {
            val z = jalan(dari, ke, siap, telat); val nama = "$dari ke $ke, siap $siap, telat $telat"
            val laju = z.zipWithNext { a, b -> ln(b / a) * if (ke > dari) 1 else -1 }
            if (System.getenv("JEJAK") == nama) z.zipWithNext().take(60).forEachIndexed { i, (a, b) -> println("$i %.3f %.4f".format(b, ln(b / a))) }
            assertTrue("$nama: menyahut dalam 4 detak layar: ${z[5] / z[1]}", abs(ln(z[5] / z[1])) > 0.01f)
            assertTrue("$nama: mundur ${laju.min()}", laju.min() > -0.0015f)
            assertTrue("$nama: terlalu cepat ${laju.max()}", laju.max() < 0.115f)
            assertTrue("$nama: menyentak ${laju.zipWithNext { a, b -> abs(b - a) }.max()}", laju.zipWithNext { a, b -> abs(b - a) }.max() < if (telat < 0.1) 0.030f else 0.040f)
            assertEquals(nama, ke, z.last(), 0.01f)
            if (siap <= 0.2) assertTrue("$nama: selesai dalam 0,9 detik", abs(ln(z[1 + 54] / ke)) < 0.02f)
        }
    }

    /** Memutar roda atau mencubit pada mode Sinematik: layarnya menempel pada jari, dan berhenti tepat saat jarinya berhenti. */
    @Test fun zoomDiLayarSinematikMengikutiJari() {
        for (arah in listOf(1, -1)) {
            val awal = if (arah > 0) 1f else 3f
            val g = GerakZoom(awal); val z = ZoomLayar(); val a0 = ln(awal.toDouble()); var jari = a0; val beda = ArrayList<Double>(); val laju = ArrayList<Float>(); var lalu = awal
            val antre = ArrayDeque<Pair<Double, Float>>(); var tepi = awal / 1.15f * 1.1f
            for (i in 0..120) {
                val t = i / 60.0
                for (k in 0..1) { val s = t - (1 - k) / 120.0; jari = a0 + arah * 1.05 * (s.coerceIn(0.2, 1.0) - 0.2); g.tuju(s, kotlin.math.exp(jari).toFloat(), true) }
                if (i % 2 == 0) { val tampil = g.pada(t - 0.03, 1f); antre += t + 0.07 to lebarPenampung(tampil, g.ramal(t, 0.15)) / 1.15f * 1.1f }
                while (antre.isNotEmpty() && antre.first().first <= t) tepi = antre.removeFirst().second
                val x = z.pada(t, g.titik(t), tepi); beda += (jari - ln(x.toDouble())) * arah; laju += ln(x / lalu) * arah; lalu = x
            }
            assertTrue("$arah tertinggal ${beda.max()}", beda.max() < 1.05 * if (arah > 0) 0.055 else 0.11)
            assertTrue("$arah kebablasan ${beda.min()}", beda.min() > -0.004)
            assertTrue("$arah rata ${laju.subList(26, 58).max()} ${laju.subList(26, 58).min()}", laju.subList(26, 58).let { it.max() - it.min() } < 0.010f)
            assertTrue("$arah tidak mundur", laju.min() > -0.001f)
        }
    }

    /** 3x ke 0,6x lewat lensa utama: lensa 0,6x baru ada 1,45 detik kemudian. Zoomnya tidak boleh lama diam di tengah jalan. */
    @Test fun zoomTidakLamaBerhentiMenungguLensa() {
        fun diam(dari: Float, utama: Double, ultra: Double): Double {
            val g = GerakZoom(dari); var tampil = dari; g.pada(-0.01, minOf(dari, 2.9f)); g.tuju(0.0, 0.6f, false)
            val z = (1..180).map { i ->
                val t = i / 60.0
                val besar = if (t >= ultra) 0.6f else if (t >= utama) 1f else 2.9f
                val (b, s) = batasZoomLensa(besar, t < ultra)
                tampil = g.pada(t, b, s, t < utama); tampil
            }
            assertEquals(0.6f, z.last(), 0.002f)
            z.zipWithNext { a, b -> assertTrue("mundur", b <= a * 1.0005f) }
            assertTrue("langsung menyahut", z[6] < dari * 0.985f || dari == 1f)
            assertTrue("selesai setengah detik sesudah lensanya ada", z[(ultra * 60).toInt() + 32] < 0.604f)
            return z.takeWhile { it > 0.6005f }.zipWithNext { a, b -> ln(a / b) }.drop(3).count { it < 0.0004f } / 60.0
        }
        val lama = diam(3.1f, 0.2, 1.45)
        assertTrue("diam $lama detik", lama < 0.4)
    }

    /** Video 7.0: 1x ke 0,6x baru bergerak setengah detik kemudian, karena telefotonya masih ditutup dan ultra-wide belum bisa diminta. */
    @Test fun zoomKeluarMenyahutWalauLensaLainMasihDitutup() {
        fun jalan(ke: Float, dariJari: Boolean, diminta: Double, siap: Double, siaga: Boolean = false): List<Float> {
            val g = GerakZoom(1f); val p = Peminjam(); var ditekan = false
            for (i in 0..3) { val (b, s) = batasZoomLensa(1f, p.boleh(i / 30.0 - 0.2, g.tujuan, 1f, false)); g.pada(i / 30.0 - 0.2, b, s) }
            return (0..300).map { i ->
                val t = i / 60.0
                if (!ditekan) { ditekan = true; g.tuju(0.0, ke, dariJari) }
                if (i % 2 == 1) { val besar = if (t >= siap) 0.6f else 1f; val m = p.boleh(t, g.tujuan, besar, t in diminta..siap); val (b, s) = batasZoomLensa(besar, m); g.pada(t, b, s, m && if (t >= diminta) siaga else p.baru(t)) }
                g.lihat(t)
            }
        }
        for (diminta in listOf(0.0, 0.1, 0.5)) {
            val z = jalan(0.6f, false, diminta, diminta + 1.0)
            assertTrue("diminta $diminta: menyahut dalam 0,1 detik ${z[6]}", z[6] < 0.99f)
            assertTrue("tepi gambarnya tidak terlihat", z.take(((diminta + 1) * 60).toInt()).all { it >= MENDAHULUI - 1e-4f })
            z.zipWithNext { a, b -> assertTrue("mundur $a $b", b <= a * 1.0003f) }
            z.zipWithNext { a, b -> ln(a / b) }.zipWithNext { a, b -> assertTrue("menyentak ${abs(b - a)}", abs(b - a) < 0.03f) }
            assertEquals(0.6f, z.last(), 0.002f)
        }
        // Lensanya ternyata tidak pernah datang: pinjamannya dikembalikan perlahan
        val batal = jalan(0.6f, false, 99.0, 99.0)
        assertEquals(1f, batal.last(), 0.003f); batal.zipWithNext { a, b -> assertTrue(abs(ln(b / a)) < 0.012f) }
        // Sedikit di bawah 1x masih memakai lensa utama, jadi gambarnya diam di 1x dan tidak bolak-balik
        for (jari in listOf(true, false)) for (ke in listOf(0.98f, 0.96f)) assertTrue("$jari $ke", jalan(ke, jari, 99.0, 99.0).all { abs(it - 1f) < 0.004f })
    }

    @Test fun zoomMenyambungSaatTujuanBerganti() {
        for ((ke, saat) in listOf(5f to 1.3, 1f to 1.35, 0.7f to 1.2, 3f to 1.6)) {
            val z = GerakZoom()
            z.tuju(1.0, 2f, false)
            val sebelum = (3 downTo 1).map { z.pada(saat - it / 30.0) }.zipWithNext { a, b -> (b / a - 1) * 100 }
            z.tuju(saat, ke, false)
            val sesudah = langkah(z, saat, saat + 1.4)
            assertTrue("$ke: $sebelum $sesudah", kotlin.math.abs(sesudah[0] - sebelum.last()) < 3.5f)
            assertEquals(ke, z.pada(saat + 1.4), 0.003f)
        }
        // Cubitan langsung diikuti, lalu tombol melanjutkannya tanpa melompat
        val z = GerakZoom()
        z.tuju(1.0, 1.5f, true)
        assertEquals(1.5f, z.pada(1.2), 0.01f)
        z.tuju(1.02, 1f, false)
        assertTrue(langkah(z, 1.02, 2.0).all { kotlin.math.abs(it) < 15f })
    }

    /**
     * Tombolnya ditekan cepat-cepat selagi HP tertinggal, seperti detik 33 sampai 38 di video 7.2: permintaannya berlaku saat itu juga,
     * sedangkan bingkai yang diolah sesudahnya dipotret sampai 0,18 detik sebelumnya. Zoom di videonya tetap menyambung.
     */
    @Test fun zoomTidakMelompatSelagiTertinggal() {
        for (macet in listOf(0L, 90L, 150L, 220L)) for (irama in listOf(230L, 370L, 510L, 900L)) for (selang in listOf(17, 26, 41)) {
            val z = GerakZoom(1f); val jz = JamZoom()
            val tekan = generateSequence(1000L) { it + irama + it * 7 % 130 }.takeWhile { it < 7000 }.toMutableList()
            var tiga = false; var bergerak = false; var jam = 0L; val jejak = ArrayList<Float>()
            fun ketuk(sampai: Long) { while (tekan.isNotEmpty() && tekan[0] <= sampai) { tiga = !tiga; z.tuju(tekan.removeAt(0) / 1000.0, if (tiga) 3.1f else 1f, false) } }
            fun gambar(saat: Long): Float = z.pada(saat / 1e9, MENDAHULUI, 1f).also { bergerak = !z.selesai(saat / 1e9) }
            for (i in 27 until 270) {
                val dipotret = i * 1000L / 30
                // Satu bingkai 21 ms; sesekali HP tertahan, lalu antreannya terkejar beruntun
                jam = maxOf(jam, dipotret + 25) + (if (i % selang == 0) macet else 0L)
                ketuk(jam)
                jejak += gambar(jz.saat(dipotret * 1_000_000, jam * 1_000_000, bergerak))
                jam += 21; ketuk(jam)
                if (jam < dipotret + 50) gambar(minOf(jam * 1_000_000, (dipotret + 33) * 1_000_000 + jz.jeda)) // detak di antara dua bingkai
            }
            val l = jejak.zipWithNext { a, b -> ln(b / a) }
            val nama = "tertahan $macet tiap $selang, tekan tiap $irama"
            assertTrue("$nama: terbesar ${l.maxOf { abs(it) }}", l.all { abs(it) < 0.14f })
            assertTrue("$nama: menyentak ${l.zipWithNext { a, b -> abs(b - a) }.max()}", l.zipWithNext { a, b -> abs(b - a) }.max() < 0.075f)
            assertEquals(nama, if (tiga) 3.1f else 1f, jejak.last(), 0.01f)
        }
    }

    @Test fun zoomYangSudahSampaiTidakMundur() {
        val z = GerakZoom(3.1f); z.tuju(1.0, 1f, false)
        for (i in 0..30) z.pada(1 + i / 30.0)
        assertEquals("antreannya terkejar 0,9 detik", 1f, z.pada(1.1), 0.001f)
    }

    @Test fun intiYangPenuhDihindariSebentar() {
        val p = PenghindarInti()
        assertNull("pekerjaan biasa", p.lapor(0, 8f, 5)); assertEquals(1L shl 5, p.lapor(100, 88f, 5))
        assertNull("sudah dihindari", p.lapor(133, 60f, 5)); assertNull(p.lapor(1000, 5f, 7))
        assertEquals("inti lain juga penuh", (1L shl 5) or (1L shl 6), p.lapor(1100, 40f, 6))
        assertEquals("semua inti cepat penuh, inti mana saja boleh", PenghindarInti.SEMUA, p.lapor(1200, 40f, 4))
        assertNull(p.lapor(1300, 50f, 1))
        assertNull(p.lapor(2700, 5f, 7)); assertEquals("boleh dipakai lagi", 0L, p.lapor(2800, 5f, 7)); assertNull(p.lapor(2900, 5f, 7))
    }

    @Test fun utasLayarPindahHanyaBilaLebihBaik() {
        val p = PilihanInti()
        assertFalse(p.lapor(1000, 1f, 2f)); assertFalse("ramai sebentar", p.lapor(2000, 6f, 2f)); assertFalse(p.lapor(3000, 1f, 2f)); assertTrue(p.diCepat)
        assertFalse(p.lapor(4000, 6f, 2f)); assertTrue("terus mengantre", p.lapor(5000, 6f, 2f)); assertFalse(p.diCepat)
        assertFalse("di semua inti lebih baik, tetap di sana", p.lapor(6000, 1f, 4f)); assertFalse(p.diCepat)
        assertFalse(p.lapor(7000, 9f, 4f)); assertFalse("belum lama dicoba", p.lapor(8000, 9f, 4f)); assertTrue(p.lapor(13_000, 9f, 4f)); assertTrue(p.diCepat)
        assertTrue("inti cepat tidak lebih baik, kembali", p.lapor(14_000, 10f, 2f)); assertFalse(p.diCepat)
        for (s in 15..25) assertFalse("yang gagal tidak segera diulang", p.lapor(s * 1000L, 10f, 2f)); assertTrue(p.lapor(26_000, 10f, 2f))
        assertTrue(p.lapor(27_000, 10f, 2f)); for (s in 28..50) assertFalse(p.lapor(s * 1000L, 10f, 2f)); assertTrue(p.lapor(51_000, 10f, 2f))
    }

    @Test fun petaRinciHanyaSaatBendanyaDipegang() {
        assertTrue(petaRinci(true, 0.02f, 5000)); assertFalse("belum ada benda", petaRinci(false, 0f, 5000)); assertFalse("HP sedang pindah tempat", petaRinci(true, 0.3f, 5000)); assertFalse("baru zoom", petaRinci(true, 0f, 300))
        assertTrue("HP mengitari bendanya", petaRinci(true, 0.15f, 5000)); assertEquals(1700f, jedaRinci(0f), 0f); assertEquals(1700f, jedaRinci(700f), 0f); assertEquals("lambat", 1900f, jedaRinci(1000f), 0.1f)
    }

    /** Tepi tajam: beda dekat hampir sama dengan beda jauh. Tepi kabur: jauh lebih kecil. */
    @Test fun ketajamanMembedakanObjekDanLatar() {
        val petak = java.nio.ByteBuffer.allocateDirect(Ketajaman.L * Ketajaman.T * 4); val peta = java.nio.ByteBuffer.allocateDirect(168 * 308 * 2)
        fun dekat(x: Float, y: Float) = (x - 0.5f) * (x - 0.5f) + (y - 0.5f) * (y - 0.5f) * 3 < 0.05f
        for (y in 0 until 308) for (x in 0 until 168) peta.put(2 * (y * 168 + x), (if (dekat((x + 0.5f) / 168, (y + 0.5f) / 308)) 128 else 20).toByte())
        val acak = java.util.Random(3)
        fun isi(objek: Float, latar: Float, kuat: Int) { for (j in 0 until Ketajaman.T) for (i in 0 until Ketajaman.L) {
            val kasar = if (acak.nextInt(6) == 0) kuat + acak.nextInt(kuat) else acak.nextInt(12)
            petak.put((j * Ketajaman.L + i) * 4, (kasar * (if (dekat((i + 0.5f) / Ketajaman.L, (j + 0.5f) / Ketajaman.T)) objek else latar)).toInt().toByte()); petak.put((j * Ketajaman.L + i) * 4 + 1, kasar.toByte())
        } }
        val k = Ketajaman()
        isi(0.75f, 0.45f, 90); k.ukur(petak, peta, 168, 308, 0.5f, 0.5f); assertEquals(0.75f, k.objek, 0.03f); assertEquals(0.45f, k.latar, 0.03f)
        isi(0.45f, 0.75f, 90); k.ukur(petak, peta, 168, 308, 0.5f, 0.5f); assertEquals(0.45f, k.objek, 0.03f); assertEquals(0.75f, k.latar, 0.03f)
        isi(0.45f, 0.75f, 10); k.ukur(petak, peta, 168, 308, 0.5f, 0.5f); assertEquals("polos, tidak bisa dinilai", -1f, k.objek, 0f)
        for (i in 0 until 168 * 308) peta.put(2 * i, 20); isi(0.7f, 0.7f, 90); k.ukur(petak, peta, 168, 308, 0.5f, 0.5f); assertEquals("tidak ada objek", -1f, k.objek, 0f); assertEquals(0.7f, k.latar, 0.03f)
    }

    /**
     * Kamera tiruan. Fokus "terus" mengejar bendanya, kecuali selagi [tersesat] ke latar; cara sekali jalan diam sampai disuruh mencari.
     * Jarak dalam dioptri.
     */
    private class FokusTiruan(val bisaDiam: Boolean = true, val batas: Float = 9f, val cariSelesai: Boolean = true) {
        val catatan = ArrayList<String>(); val perintah = ArrayList<Pair<Long, PengaturFokus.Perintah>>()
        val p = PengaturFokus { catatan += it }
        var t = 1000L; var af = 2; var objek = 1; var tenang = true; var asing = 0f; var goyang = false; var benda = 1.6f; var lensa = 1.6f; var tersesat = false
        /** Lensanya bergeser sekian dpt tiap gambar, bukan sekejap, walau kameranya sudah melapor "tajam". */
        var laju = 9f; private var lensaSejak = 0L
        private var terus = true; private var mulai = -1L; private var nomor = 0L; private val nilai = ArrayList<Pair<Long, Float>>()
        fun tajam() = (0.76f - 1.1f * kotlin.math.abs(benda - lensa)).coerceAtLeast(0.44f)
        fun ketuk() { terus = false; mulai = t; p.diketuk(t) }
        fun jalan(ms: Int) { val akhir = t + ms; while (t < akhir) {
            t += 33; nomor++
            val dulu = lensa
            if (terus) { af = 2; lensa += ((if (tersesat) 1.3f else minOf(batas, benda)) - lensa).coerceIn(-laju, laju) }
            else if (mulai >= 0) { val u = t - mulai; if (u > 100) { af = 3; lensa = minOf(batas, benda) }; if (u > 1000 && cariSelesai) { af = 4; mulai = -1 } }
            nilai += t to tajam(); if (lensa != dulu) lensaSejak = t
            val r = p.lapor(t, af, objek, if (goyang && nomor % 3 != 0L) 0.42f else tajam(), 0.45f, nomor, tenang, asing, t - lensaSejak)
            if (r != PengaturFokus.Perintah.TIDAK) { perintah += t to r; when (r) {
                PengaturFokus.Perintah.TAHAN -> { terus = false; af = 0; if (!bisaDiam) lensa = 1.2f }
                PengaturFokus.Perintah.CARI -> { terus = false; mulai = t }
                else -> { terus = true; mulai = -1 }
            } }
        } }
        /** Berapa lama (ms) bendanya kabur sejak [sejak]. */
        fun kabur(sejak: Long) = nilai.count { it.first >= sejak && it.second < 0.6f } * 33
        val jenis get() = perintah.map { it.second }
    }
    private val TAHAN = PengaturFokus.Perintah.TAHAN; private val CARI = PengaturFokus.Perintah.CARI; private val TERUS = PengaturFokus.Perintah.TERUS

    @Test fun lensaDitahanSelamaBendanyaTajam() {
        val k = FokusTiruan(); k.jalan(20_000)
        assertEquals("ditahan sekali, lalu dibiarkan", listOf(TAHAN), k.jenis); assertTrue("segera", k.perintah[0].first in 1700..2500)
        k.tersesat = true; k.goyang = true; k.jalan(10_000); assertEquals("fokus otomatisnya tidak lagi bisa tersesat, dan tangan bergetar bukan alasan melepas", 1, k.perintah.size); assertEquals(0, k.kabur(0))
        k.tersesat = false; k.goyang = false; k.objek = 0; k.jalan(800); k.objek = 1; k.jalan(3000); assertEquals("hilang sekejap", 1, k.perintah.size)
        k.objek = 2; k.jalan(700); assertEquals("objek lain", TERUS, k.jenis.last()); k.jalan(3000); assertEquals(TAHAN, k.jenis.last())
        k.asing = 0.7f; k.jalan(66); assertEquals("HP diarahkan ke tempat lain", TERUS, k.jenis.last()); assertFalse(k.p.sekaliJalan)
    }

    /** Detik 38 di log 7.9: kameranya melapor "tajam" selagi lensanya masih berjalan, dan ia ditahan di tengah jalan. */
    @Test fun lensaBaruDitahanSesudahSampai() {
        val k = FokusTiruan(); k.jalan(5000); k.benda = 1.2f; k.laju = 0.02f; k.jalan(4000)
        assertEquals(listOf(TAHAN, TERUS, TAHAN), k.jenis); assertEquals("berhenti tepat di bendanya", 1.2f, k.lensa, 0.001f); assertTrue(k.tajam() > 0.75f)
    }

    /** Bendanya didekati pelan-pelan: lensanya menyusul dalam sekejap, tanpa disuruh mencari. */
    @Test fun lensaMenyusulBendanya() {
        val k = FokusTiruan(); k.jalan(5000); val saat = k.t; k.benda = 1.85f; k.jalan(6000)
        assertEquals(listOf(TAHAN, TERUS, TAHAN), k.jenis); assertTrue("kabur ${k.kabur(saat)} ms", k.kabur(saat) < 900)
        // Bergeser sedikit: masih di dalam ruang tajamnya
        val q = FokusTiruan(); q.jalan(5000); q.benda = 1.65f; q.jalan(20_000); assertEquals(1, q.perintah.size)
        // Maju mundur terus: serahkan ke fokus otomatis
        val g = FokusTiruan(); g.jalan(3000); for (i in 0 until 12) { g.benda = if (i % 2 == 0) 2.1f else 1.6f; g.jalan(1500) }
        assertTrue("${g.jenis}", g.jenis.count { it == TAHAN } <= 7); val lepas = g.perintah.zipWithNext().maxOf { (a, b) -> if (a.second == TERUS) b.first - a.first else 0 }; assertTrue("jeda $lepas", lepas > 6000 || g.jenis.last() == TERUS)
    }

    /** Detik 104 sampai 124 di video 7.6: kameranya merasa sudah tajam, padahal yang tajam lemari di belakang objeknya. */
    @Test fun fokusYangMelesetDicariDiBendanya() {
        val k = FokusTiruan(); k.tersesat = true; val mulai = k.t; k.jalan(1500); assertEquals(listOf(CARI), k.jenis); assertTrue("kabur ${k.kabur(mulai)} ms", k.kabur(mulai) < 1400)
        k.tersesat = false; k.jalan(4000); assertEquals("ketemu, dihaluskan, lalu ditahan", listOf(CARI, TERUS, TAHAN), k.jenis)
        k.jalan(20_000); assertEquals(3, k.perintah.size)
        // Diketuk: langsung mencari di ketukan, sesudahnya mengikuti bendanya
        val q = FokusTiruan(); q.jalan(3000); q.ketuk(); assertTrue(q.p.sekaliJalan); q.objek = 0; q.jalan(300); q.objek = 7; q.benda = 2.2f; q.jalan(4000); assertEquals(listOf(TAHAN, TERUS, TAHAN), q.jenis)
        val o = FokusTiruan(); o.ketuk(); o.objek = 0; o.jalan(6000); assertEquals("yang diketuk orang: fokus otomatis", listOf(TERUS), o.jenis)
    }

    @Test fun fokusYangTidakBisaTajamDibiarkan() {
        val k = FokusTiruan(batas = 1.5f); k.benda = 2.5f; k.jalan(60_000)
        val n = k.jenis.count { it == CARI }; assertTrue("makin jarang: $n", n in 2..10); assertFalse("tidak pernah ditahan dalam keadaan kabur", TAHAN in k.jenis)
        val z = FokusTiruan(); z.tersesat = true; z.tenang = false; z.jalan(9000); assertTrue("selama zoom tidak diapa-apakan", z.perintah.isEmpty())
        val o = FokusTiruan(); o.objek = 0; o.jalan(20_000); assertTrue("tanpa benda dibiarkan", o.perintah.isEmpty())
        val m = FokusTiruan(cariSelesai = false); m.tersesat = true; m.jalan(60_000); assertEquals("pencarian yang tidak pernah selesai tidak diulang terus", 2, m.jenis.count { it == CARI }); assertFalse(m.p.sekaliJalan)
    }

    /** Bila lensanya ternyata tetap bergerak saat diminta diam, cara itu ditinggalkan. */
    @Test fun lensaYangTidakMauDiamDibiarkan() {
        val k = FokusTiruan(bisaDiam = false); k.jalan(60_000)
        assertEquals(3, k.jenis.count { it == TAHAN }); assertFalse(k.p.sekaliJalan); val saat = k.t; k.jalan(20_000); assertEquals(0, k.kabur(saat))
    }

    @Test fun petaKedalamanLebihJarangSaatTenang() {
        assertEquals("baru zoom", 368f, jedaKedalaman(230f, 4, 500, 0f), 0.1f); assertEquals("tenang", 800f, jedaKedalaman(230f, 1, 5000, 0f), 0.1f)
        assertEquals("HP digeser ke tempat yang belum terlihat", 368f, jedaKedalaman(230f, 1, 5000, 0.4f), 0.1f); assertEquals("HP mengitari bendanya", 650f, jedaKedalaman(230f, 1, 5000, 0.2f), 0.1f)
        assertEquals("panas dan tenang", 800f, jedaKedalaman(230f, 3, 5000, 0f), 0.1f); assertEquals("panas, tempat baru", 650f, jedaKedalaman(230f, 3, 5000, 0.4f), 0.1f)
        assertEquals("sudah lambat sendiri", 960f, jedaKedalaman(600f, 4, 5000, 0f), 0.1f); assertEquals(150f, jedaKedalaman(0f, 0, 0, 1f), 0f)
    }

    @Test fun ultrawideTidakDimintaMemotong() {
        assertEquals("persinggahan menuju 3x", 1f, zoomKamera(5.28f, 1.9f, LONGGAR_ULTRA), 0f); assertEquals(1f, zoomKameraAkhir(5.28f, LONGGAR_ULTRA), 0f)
    }

    @Test fun zoomMenungguLensaYangLebihLebar() {
        val z = GerakZoom(3.17f)
        z.tuju(1.0, 1f, false)
        for (i in 0..12) assertEquals(3.17f, z.pada(1 + i / 30.0, 3.17f), 0.001f) // telefoto tidak bisa menampilkan yang lebih lebar
        val t = generateSequence(1.4) { it + 1 / 30.0 }.takeWhile { it < 2.6 }.map { z.pada(it, 1.03f) }.toList()
        assertTrue(3.17f / t[1] < 1.035f)
        assertTrue(t.zipWithNext().all { (a, b) -> b <= a + 1e-4f && a / b < 1.15f })
        assertEquals(1.03f, t.last(), 0.001f)
        // Batasnya mengendur perlahan setelah letak lensa baru dilepas
        val u = (0..40).map { i -> z.pada(2.6 + i / 30.0, 1f + 0.03f * (1 - halus(i / 18f))) }
        assertTrue(u.zipWithNext().all { (a, b) -> b <= a + 1e-4f })
        assertEquals(1f, u.last(), 0.001f)
    }

    @Test fun zoomTidakMelompatSaatLensaBaruSiap() {
        // Di V60 lensa 3x sering sudah siap ketika zoomnya masih berjalan; dulu sisa gerakannya habis dalam satu gambar (+7%)
        for (ke in listOf(3f, 3.17f)) for (siap in listOf(1.3, 1.5, 1.65, 1.9)) {
            val z = GerakZoom()
            z.tuju(1.0, ke, false)
            val t = generateSequence(1.0) { it + 1 / 30.0 }.takeWhile { it < 3.2 }.map { z.pada(it, 1f, if (it >= siap) 3.17f else 0f) }.toList()
            val l = t.zipWithNext { a, b -> (b / a - 1) * 100 }
            assertTrue("$ke $siap: $l", l.zipWithNext { a, b -> abs(b - a) }.max() < 2.7f)
            assertEquals(3.17f, t.last(), 0.002f)
        }
    }

    @Test fun zoomDiLayarMengikutiJamnyaSendiri() {
        // Layar bertanya zoom pada saatnya sendiri, di antara gambar kamera, tanpa mengubah gerakannya
        val z = GerakZoom(); val y = GerakZoom()
        z.tuju(1.0, 3f, false); y.tuju(1.0, 3f, false)
        val layar = ArrayList<Float>()
        for (i in 0..30) {
            val t = 1.0 + i / 30.0
            assertEquals(y.pada(t, 1f), z.pada(t, 1f), 0f)
            for (j in 0..1) layar += z.lihat(t + j / 60.0)
        }
        val l = layar.zipWithNext { a, b -> (b / a - 1) * 100 }
        assertTrue(l.all { it > -0.001f } && l.max() < 5.5f && l.zipWithNext { a, b -> abs(b - a) }.max() < 0.8f)
        assertEquals(3f, layar.last(), 0.001f)
        z.pada(1.0, 3.17f); assertEquals(3.17f, z.lihat(1.0), 1e-5f) // tertahan oleh lensa yang sedang tampil
    }

    @Test fun cuplikanDuaLensaMelihatLuasYangSama() {
        // Lensa utama 4:3, lensa 3x 16:9, seperti video 4K di V60; dulu yang dibandingkan berbeda 1,33 kali
        val lensa = listOf(1f to 0.75f, 3.17f to 0.5625f, 3.17f to 0.75f, 0.65f to 0.5625f)
        for ((a, b) in lensa.flatMap { x -> lensa.map { x to it } }) {
            val zoom = maxOf(zoomCuplik(a.first, a.second), zoomCuplik(b.first, b.second)) * 1.08f
            val (p, q) = listOf(a, b).map { (besar, rasio) ->
                val (lebar, tinggi) = potonganCuplik(besar, rasio, zoom)
                assertTrue("$lebar $tinggi", lebar <= 1f && tinggi <= 1f)
                lebar * rasio / besar to tinggi / besar // luas pandang yang terbaca, dalam satuan yang sama untuk semua lensa
            }
            assertEquals(p.first, q.first, 1e-5f)
            assertEquals(p.second, q.second, 1e-5f)
            assertEquals(Cuplikan.L.toFloat() / Cuplikan.T, p.first / p.second, 1e-4f)
        }
    }

    @Test fun lensaBergeserTanpaMenyentak() {
        val g = GeserHalus()
        g.mulai(Sejajar.PAS)
        val ke = Sejajar(0.03f, -0.02f, 0.98f)
        val x = (0 until 24).map { g.maju(if (it < 6) ke else Sejajar(0.026f, -0.02f, 0.98f), 1 / 30f).x * 1710 } // piksel pada lebar 540, zoom 3,17
        val laju = (listOf(0f) + x).zipWithNext { a, b -> b - a }
        assertTrue("$laju", laju.max() < 9f && (listOf(0f) + laju).zipWithNext { a, b -> abs(b - a) }.max() < 5f)
        assertEquals(0.026f * 1710, x.last(), 0.6f)
        // Gambar yang datang terlambat menempuh jarak yang sama
        val h = GeserHalus().also { it.mulai(Sejajar.PAS) }
        repeat(4) { h.maju(ke, 1 / 30f) }
        val k = GeserHalus().also { it.mulai(Sejajar.PAS) }
        assertEquals(h.maju(ke, 0f).x, k.maju(ke, 4 / 30f).x, 1e-4f)
    }

    @Test fun ruangGerakMenyempitSebelumLensaSempitTampil() {
        assertEquals(0.75f, ruangLensa(0.5625f, 3.17f, 0.75f, 3f), 1e-4f)          // 16:9 di penampung 4:3
        assertEquals(0.946f, ruangLensa(0.5625f, 3.17f, 0.75f, 4f), 1e-3f)         // tertutup lagi oleh zoom digital
        assertEquals(1f, ruangLensa(0.75f, 1f, 0.75f, 1f), 0f)
        assertEquals(1f, ruangLensa(0.5625f, 3.17f, 0.5625f, 3.17f), 0f)
    }

    @Test fun letakLensaDiingatHanyaBilaMeyakinkan() {
        val a = Sejajar(-0.011f, 0.007f, 0.985f)
        assertTrue(layakDiingat(a, Sejajar(-0.013f, 0.006f, 0.98f)))
        assertFalse(layakDiingat(a, Sejajar(-0.038f, 0.006f, 0.985f)))      // tidak sepakat
        assertFalse(layakDiingat(Sejajar(0.02f, 0.01f, 1.16f), Sejajar(0.02f, 0.01f, 1.16f))) // batas pencarian, bukan jawaban
        val aneh = Sejajar(-0.087f, 0.022f, 0.885f)                         // pernah terukur di emulator
        assertFalse(layakDiingat(aneh, aneh))
        assertEquals(0f, a.jarak(checkNotNull(Sejajar.baca(a.tulis()))), 0f)
        for (s in listOf(null, "", "1;2", "NaN;0;1", aneh.tulis())) assertEquals(null, Sejajar.baca(s))
    }

    @Test fun penajamanBerkurangBertahap() {
        assertEquals(1f, penajaman(besarBintik(200)), 0f)
        assertEquals(0f, penajaman(besarBintik(1600)), 0f)
        var lalu = 1f
        for (iso in 200..1600 step 10) { val b = penajaman(besarBintik(iso)); assertTrue(b <= lalu && lalu - b < 0.05f); lalu = b }
    }

    @Test fun penghalusLayarMengikutiPengecilan() {
        assertEquals(1f, jangkauanLayar(1f), 1e-6f)
        assertEquals(1.8f, jangkauanLayar(0.5f), 1e-6f)
        assertEquals(3f, jangkauanLayar(0f), 1e-6f)
    }

    @Test fun bintikMengikutiIso() {
        assertEquals(0.008f, besarBintik(100), 1e-6f)
        assertEquals(0.032f, besarBintik(1600), 1e-6f)
        assertEquals(0.05f, besarBintik(12800), 1e-6f)
    }

    @Test fun peredamMelebarSaatDiperbesar() {
        assertEquals(1f, jangkauanRedam(0.95f), 1e-6f)
        assertEquals(1f, jangkauanRedam(1.3f), 1e-6f)
        assertEquals(1.6f, jangkauanRedam(2.9f), 1e-6f)
        assertTrue(jangkauanRedam(1.8f) in 1.2f..1.5f)
    }

    @Test fun bukuRekamHanyaMencatatSelamaMerekam() {
        var jam = 5_000_000_000L
        val b = BukuRekam { jam }
        b.tulis("sebelum")
        assertFalse(b.ada)
        b.mulai("Rekaman")
        jam += 1_230_000_000L
        b.tulis("L0 hilang 2")
        b.selesai("selesai")
        b.tulis("sesudah")
        assertEquals("Rekaman\n1.23 L0 hilang 2\n1.23 selesai", b.isi())
        b.mulai("Lagi")
        repeat(1300) { b.tulis("x") }
        assertTrue(b.isi().endsWith("(101 baris lagi tidak dimuat)"))
    }

    /** Kamera Android hanya menyimpan satu gambar yang belum diambil; yang berikutnya menimpanya. */
    private class KameraTiruan { var kini: Int? = null; var tertimpa = 0; fun kirim(i: Int) { if (kini != null) tertimpa++; kini = i }; fun ambil() = kini.also { kini = null } }

    @Test fun gambarTidakHilangSaatUtasGambarTertahan() {
        val k = KameraTiruan()
        val dibuang = ArrayList<Int>()
        val a = Antrean(20, { i: Int -> dibuang += i }, k::ambil)
        // 11 gambar ditahan penstabil dan GPU, lalu utas gambar tertahan 0,3 detik: 9 gambar datang tanpa ada yang diolah
        val dipakai = ArrayList<Int>()
        for (i in 0 until 11) { k.kirim(i); assertEquals(1, a.isiUlang()); dipakai += a.ambil()!! }
        for (i in 11 until 20) { k.kirim(i); assertEquals(1, a.isiUlang()) }
        assertEquals(0, k.tertimpa); assertEquals(9, a.menunggu); assertEquals(20, a.dipegang)
        // Lebih lama lagi: antreannya penuh, dan baru di sini ada yang tertimpa
        k.kirim(20); assertEquals(0, a.isiUlang()); k.kirim(21); assertEquals(0, a.isiUlang())
        assertEquals(1, k.tertimpa)
        // Begitu satu dikembalikan, yang tertunda langsung diambil, dan urutannya tetap
        assertTrue(a.kembali()); assertEquals(1, a.isiUlang())
        // Masih penuh, jadi satu kali lagi diperiksa; ternyata tidak ada lagi
        assertTrue(a.kembali()); assertEquals(0, a.isiUlang())
        assertFalse(a.kembali())
        assertEquals((11..19).toList() + 21, generateSequence { a.ambil() }.toList())
        assertEquals(emptyList<Int>(), dibuang)
    }

    @Test fun antreanDitutupDanDikosongkan() {
        val k = KameraTiruan()
        val dibuang = ArrayList<Int>()
        val a = Antrean(3, { i: Int -> dibuang += i }, k::ambil)
        for (i in 0..2) { k.kirim(i); a.isiUlang() }
        k.kirim(3); a.isiUlang()
        assertEquals(0, a.ambil())
        assertTrue(a.kosongkan()); assertEquals(listOf(1, 2), dibuang); assertEquals(1, a.isiUlang())
        a.tutup()
        assertEquals(listOf(1, 2, 3), dibuang)
        k.kirim(4); assertEquals(0, a.isiUlang()); assertEquals(null, a.ambil())
        assertFalse(a.habis) // satu masih dipakai
        assertFalse(a.kembali()); assertTrue(a.habis)
    }

    /** Kamera 30 gambar per detik, utas gambar butuh [lama] ms tiap gambar (menurut saatnya). Hasil: hilang, dan antrean terpanjang sesudah [mulai] detik. */
    private fun jalankan(detik: Int, mulai: Int, lama: (Double) -> Double): Pair<Int, Int> {
        val p = Penimbang(); val antre = ArrayDeque<Double>()
        var jam = 0.0; var datang = 0; var hilang = 0; var panjang = 0
        while (jam < detik * 1000) {
            while (datang * 1000.0 / 30 <= jam) { if (antre.size < 12) antre += datang * 1000.0 / 30 else hilang++; datang++ }
            val n = p.lewatkan((jam * 1e6).toLong(), antre.size, antre.size >= 12, antre.firstOrNull()?.let { ((jam - it) * 1e6).toLong() } ?: 0L)
            repeat(n) { antre.removeFirst(); hilang++ }
            if (antre.removeFirstOrNull() == null) { jam = datang * 1000.0 / 30; continue }
            jam += lama(jam / 1000)
            if (jam > mulai * 1000) panjang = maxOf(panjang, antre.size)
        }
        return hilang to panjang
    }

    @Test fun antreanMeredamHambatanTetapiTidakMenumpuk() {
        // Seperti di V60: 24 ms tiap gambar, tertahan 230 ms tiap sepuluh detik, dan 58 ms selama hampir sedetik saat dua lensa berjalan
        var lalu = 0
        val (hilang, _) = jalankan(40, 0) { t -> if ((t / 2).toInt() != lalu) { lalu = (t / 2).toInt(); if (lalu % 5 == 0) 230.0 else 24.0 } else if (t in 13.0..13.9) 58.0 else 24.0 }
        assertEquals(0, hilang)
        // HP yang memang tidak sanggup: yang hilang tidak bisa dihindari, tetapi layarnya tidak boleh terus tertinggal
        for (ms in listOf(45.0, 60.0, 120.0)) { val (_, panjang) = jalankan(10, 6) { ms }; assertTrue("$ms $panjang", panjang <= 5) }
    }

    @Test fun antreanPendekBilaHpTidakSanggup() {
        val d = 1_000_000_000L
        val p = Penimbang()
        assertEquals(0, p.lewatkan(1, 12, true, 0)); assertEquals(0, p.lewatkan(19 * d / 10, 12, true, 0)); assertFalse(p.kewalahan)
        assertEquals(6, p.lewatkan(21 * d / 10, 12, true, 0)); assertTrue(p.kewalahan)
        assertEquals(1, p.lewatkan(22 * d / 10, 3, false, 0)); assertEquals(0, p.lewatkan(23 * d / 10, 2, false, 0))
        assertEquals(0, p.lewatkan(13 * d, 5, false, 0)); assertFalse(p.kewalahan)
        // Kali kedua bertahan dua kali lebih lama
        assertEquals(0, p.lewatkan(15 * d, 6, false, 8 * d / 10)); assertEquals(3, p.lewatkan(17 * d + 1, 6, false, 8 * d / 10)); assertTrue(p.kewalahan)
        p.lewatkan(36 * d, 2, false, 0); assertTrue(p.kewalahan)
        p.lewatkan(38 * d, 2, false, 0); assertFalse(p.kewalahan)
        // Antrean panjang yang sedang menyusut bukan tanda kewalahan
        p.ulang(); p.lewatkan(1, 12, true, 0); p.lewatkan(3 * d / 2, 7, false, 0)
        assertEquals(0, p.lewatkan(4 * d, 11, false, 0)); assertFalse(p.kewalahan)
        // Lensa 3x dibuka pertama kali di V60: tertahan hampir satu detik, lalu tertinggalnya menyusut perlahan selama dua detik. Dulu
        // ini dianggap tidak sanggup, sebelas gambar dibuang dan yang hilang tidak diisi selama sepuluh detik
        p.ulang()
        for (i in 0..90) assertEquals("$i", 0, p.lewatkan(d + i * d / 30, maxOf(2, 19 - i / 6), i < 3, 900_000_000L - i * 3_000_000L))
        assertFalse(p.kewalahan)
        // Seperti di V60 saat berganti lensa: tertahan 573 ms, lalu antreannya dikejar 10 ms tiap gambar
        p.ulang()
        for (i in 0..16) assertEquals(0, p.lewatkan(d + i * 10_000_000L, 17 - i, i == 0, maxOf(0L, 750_000_000L - i * 23_000_000L)))
        assertFalse(p.kewalahan)
    }

    @Test fun gelapDinilaiTanpaBolakBalik() {
        val p = PenilaiGelap()
        val isoSerupa = { iso: Int -> kegelapan(iso, 33_333_333L) }
        assertTrue(isoSerupa(640) > PenilaiGelap.MASUK); assertTrue(isoSerupa(560) < PenilaiGelap.MASUK)
        assertFalse(p.terima(50, isoSerupa(1600))); assertFalse(p.terima(1000, isoSerupa(1600))); assertTrue(p.terima(1600, isoSerupa(1600))); assertTrue(p.gelap)
        // Setelah 24 per detik, pajanannya lebih lama dan ISO-nya turun, tetapi adegannya sama gelapnya
        assertFalse(p.terima(5000, kegelapan(1280, 41_666_667L))); assertTrue(p.gelap)
        // Sedikit lebih terang belum cukup; terang sebentar juga tidak
        assertFalse(p.terima(6000, isoSerupa(450))); assertFalse(p.terima(9000, isoSerupa(450))); assertTrue(p.gelap)
        assertFalse(p.terima(10_000, isoSerupa(100))); assertFalse(p.terima(10_500, isoSerupa(1600))); assertFalse(p.terima(12_000, isoSerupa(100))); assertTrue(p.gelap)
        assertTrue(p.terima(13_600, isoSerupa(100))); assertFalse(p.gelap)
    }

    @Test fun celahDibacaDariBerkas() {
        fun k(nama: String, vararg isi: ByteArray): ByteArray { val n = isi.sumOf { it.size }; return java.nio.ByteBuffer.allocate(8 + n).putInt(8 + n).put(nama.toByteArray()).also { b -> isi.forEach(b::put) }.array() }
        fun a(vararg v: Int): ByteArray = java.nio.ByteBuffer.allocate(v.size * 4).also { b -> v.forEach(b::putInt) }.array()
        fun jalur(jenis: String, skala: Int, stts: ByteArray, elst: ByteArray? = null, ctts: ByteArray? = null) = k("trak", *listOfNotNull(elst?.let { k("edts", k("elst", it)) }).toTypedArray(),
            k("mdia", k("mdhd", a(0, 0, 0, skala, 0)), k("hdlr", a(0, 0), jenis.toByteArray(), a(0)), k("minf", k("stbl", *listOfNotNull(k("stts", stts), ctts?.let { k("ctts", it) }).toTypedArray()))))
        val moov = k("moov", k("mvhd", a(0, 0, 0, 1000, 0)),
            jalur("soun", 48000, a(0, 1, 100, 1024)),
            jalur("vide", 90000, a(0, 4, 10, 3000, 1, 6000, 5, 3000, 2, 15000), a(0, 2, 120, -1, 0x10000, 900, 0, 0x10000)))
        val f = java.io.File.createTempFile("uji", ".mp4")
        try {
            f.writeBytes(k("ftyp", a(0)) + k("mdat", ByteArray(1000)) + moov)
            java.io.FileInputStream(f).use {
                assertEquals("berkas: 18 gambar, 0.90 s, gambar mulai 0.12, suara mulai 0.00, 2 celah (detik +ms): 0.40 +66, 0.73 +166", Mp4.periksa(it.channel, 30))
            }
            // Penyandi V60 menyimpan gambar tidak urut (gambar B): jarak simpannya bergantian 0 dan 66 ms, padahal tayangnya rata
            f.writeBytes(k("moov", k("mvhd", a(0, 0, 0, 1000, 0)), jalur("vide", 90000, a(0, 7, 1, 9, 1, 5991, 1, 9, 1, 5991, 1, 9, 1, 5991, 1, 3000), null,
                a(0x1000000, 7, 1, 0, 1, 5991, 1, -3000, 1, 5991, 1, -3000, 1, 5991, 1, -3000))))
            java.io.FileInputStream(f).use { assertEquals("berkas: 7 gambar, 0.23 s, gambar mulai 0.00, tanpa celah", Mp4.periksa(it.channel, 30)) }
            f.writeBytes(ByteArray(300)); java.io.FileInputStream(f).use { assertEquals(null, Mp4.periksa(it.channel, 30)) }
        } finally { f.delete() }
    }

    @Test fun antreanDipendekkanDariYangTerlama() {
        val k = KameraTiruan(); val dibuang = ArrayList<Int>()
        val a = Antrean(4, { i: Int -> dibuang += i }, k::ambil)
        for (i in 0..4) { k.kirim(i); a.isiUlang() }
        assertTrue(a.perluDiisi)
        assertEquals(2, a.sisakan(2)); assertEquals(listOf(0, 1), dibuang); assertEquals(1, a.isiUlang())
        assertEquals(0, a.sisakan(3)); assertEquals(2, a.ambil())
    }

    @Test fun antreanAmanDipakaiDuaUtas() {
        val datang = java.util.concurrent.LinkedBlockingQueue<Int>()
        val a = Antrean<Int>(6, {}) { datang.poll() }
        val pengambil = Thread { for (i in 0 until 20000) { datang += i; a.isiUlang() }; while (datang.isNotEmpty()) a.isiUlang() }
        pengambil.start()
        val hasil = ArrayList<Int>()
        while (hasil.size < 20000) { val g = a.ambil() ?: continue; hasil += g; assertTrue(a.dipegang <= 6); a.kembali() }
        pengambil.join()
        assertEquals((0 until 20000).toList(), hasil)
        assertEquals(0, a.dipegang)
    }

    @Test fun rincianMerangkumTiapDetik() {
        var jam = 0L; var cpu = 0L
        val b = ArrayList<String>()
        val r = Rincian(70, { jam }, { cpu }) { b += it }
        fun lewat(ms: Int) { jam += ms * 1_000_000L; cpu += 1_000_000L }
        r.ukur("diabaikan") { lewat(5) } // tidak sedang mengolah bingkai
        jam = 1_000_000_000L
        for (i in 0 until 30) { val t = 1_000_000_000L + (i + 1) * 34_000_000L; r.mulai(); r.ukur("tunggu perekam") { lewat(if (i == 9) 80 else 20) }; r.ukur("gambar") { lewat(4) }; lewat(2); r.selesai(if (i == 10) 3 else 0); jam = maxOf(jam, t) }
        assertEquals(listOf("satu gambar 86 ms (prosesor 3): tunggu perekam 80, gambar 4, lain 2, antre 0",
            "30 gambar, rata 28 terlama 86 ms (prosesor 3): tunggu perekam 22, gambar 4, lain 2, antre 3"), b)
    }

    /** Layar yang diam zoomnya pun dicatat: seberapa rata, dan seberapa lama sesudah dipotret gambarnya baru terlihat. */
    @Test fun layarTenangDicatat() {
        val b = ArrayList<String>(); val c = CatatanLayar { b += it }; c.perjalanan = 90_000_000L
        for (i in 0..160) if (i % 40 != 7) c.catat(i * 33_333_333L, false, 3f, 0.0, 0.0, 150_000_000L + i % 2 * 10_000_000L)
        assertEquals(listOf("layar: 29 gambar/detik, jeda terlama 66 ms, 4 kali lewat 50 ms, umur gambarnya 154 ms (paling lama 160), 90 ms di antaranya sebelum diterima dari kamera"), b)
        // Selama zoom bergerak yang dicatat zoomnya, dan hitungannya mulai lagi sesudahnya
        b.clear(); c.ulang(); for (i in 0..100) c.catat(i * 33_333_333L, i in 60..70, 3f, 0.0, 0.0, 150_000_000L); assertTrue("$b", b.none { it.startsWith("layar") })
    }

    @Test fun kelancaranLayarDicatat() {
        val b = ArrayList<String>(); val c = CatatanLayar { b += it }
        val ms = 1_000_000L
        c.catat(5 * ms, false); c.catat(300 * ms, true)
        for (i in 1..60) c.catat(300 * ms + i * 16 * ms + (if (i > 30) 40 * ms else 0), i < 60)
        assertEquals(listOf("zoom di layar: 60 gambar/detik, jeda terlama 56 ms"), b)
        c.catat(2000 * ms, false); c.catat(2300 * ms, false); assertEquals(1, b.size)
        c.catat(3000 * ms, true, antre = 100 * ms)
        for (i in 1..30) c.catat(3000 * ms + i * 16 * ms + (if (i > 9) 60 * ms else 0), i < 30, antre = 100 * ms + (if (i > 9) 45 * ms else 0))
        assertEquals("sebab jedanya disebut", "zoom di layar: 56 gambar/detik, jeda terlama 76 ms (mengantre 45)", b.last())
    }

    @Test fun iramaRekamanRata() {
        val b = 1_000_000_000L / 30
        // Pola yang terekam di V60 saat dua lensa berjalan bersamaan: gambar hilang, lalu lensa lain dengan saat potret berbeda
        val r = Irama(30)
        val saat = ArrayList<Long>()
        var kosong = 0
        for (w in listOf(0, 1, 3, 4, 6, 7, 14, 18, 23, 24).map { 5 * b + it * b } + (0 until 40).map { 30 * b + it * b + b * 2 / 5 }) {
            val lalu = r.akhir
            val t = checkNotNull(r.terima(w))
            for (i in 1..t.kosong) saat += lalu + (t.saat - lalu) * i / (t.kosong + 1)
            kosong += t.kosong
            saat += t.saat
        }
        assertEquals(15, kosong - 0)
        assertTrue(saat.zipWithNext().all { (x, y) -> abs(y - x - b) <= b / 20 + 10 })
        assertTrue(abs(saat.last() - (69 * b + b * 2 / 5)) < b / 50) // sudah kembali mengikuti jam kameranya
    }

    @Test fun iramaMenolakTempatYangSudahDiisi() {
        val b = 1_000_000_000L / 30
        val r = Irama(30)
        r.terima(10 * b)
        assertEquals(11 * b, r.isi())
        assertEquals(12 * b, r.isi())
        assertNull(r.terima(11 * b))                       // terlambat, tempatnya sudah diisi pengganti
        assertEquals(0, r.terima(13 * b)!!.kosong)
        assertEquals(0, r.terima(200 * b)!!.kosong)         // berhenti terlalu lama untuk ditutupi
        assertEquals(201 * b, r.terima(50 * b)!!.saat)       // jam kamera lain: tetap direkam, waktunya tetap maju
        r.ulang()
        assertEquals(7 * b, r.terima(7 * b)!!.saat)
    }

    @Test fun aliranKecilSebangun() {
        val ada = listOf(Ukuran(4096, 3072), Ukuran(3840, 2160), Ukuran(1920, 1440), Ukuran(1920, 1080), Ukuran(1440, 1080), Ukuran(1280, 960), Ukuran(1280, 720), Ukuran(640, 480))
        assertEquals(ada.filter { it.lebar * 3 == it.tinggi * 4 && it.lebar in 960..1920 }.minBy { kotlin.math.abs(it.lebar - 1440) }, pilihIntip(ada, Ukuran(4096, 3072)))
        assertEquals(Ukuran(1280, 720), pilihIntip(ada, Ukuran(3840, 2160)))
        assertNull(pilihIntip(listOf(Ukuran(4096, 3072), Ukuran(1920, 1080), Ukuran(640, 480)), Ukuran(4096, 3072)))
    }

    @Test fun lensaDisejajarkan() {
        // Titik yang sama terlihat di (0,30; 0,60) pada cuplikan lensa baru dan (0,36; 0,57) pada cuplikan lama (y ke bawah)
        val l = Letak(0.05f * Cuplikan.L, -0.02f * Cuplikan.T, 1.02f)
        val lamaX = (0.30f - 0.5f) * l.skala + 0.5f + l.x / Cuplikan.L
        val lamaY = (0.60f - 0.5f) * l.skala + 0.5f + l.y / Cuplikan.T
        val pl = 0.4f; val pt = 0.3f
        val s = sejajarkan(l, pl, pt, 0f to 0f)
        // Rumus yang sama dengan shader: di mana lensa baru dibaca untuk titik layar tempat gambar lama menampilkannya
        val u = (lamaX - 0.5f) * pl / s.skala + 0.5f - s.x / s.skala
        val v = (0.5f - lamaY) * pt / s.skala + 0.5f - s.y / s.skala
        assertEquals((0.30f - 0.5f) * pl + 0.5f, u, 1e-5f)
        assertEquals((0.5f - 0.60f) * pt + 0.5f, v, 1e-5f)
        // Kebalikannya: lensa lama (tiga kali lebih lebar) digeser sehingga titik itu jatuh di tempat lensa baru menampilkannya
        val r = 1 / 3f
        val k = s.kebalikan(r, r)
        val ua = (0.30f - 0.5f) * pl * r / k.skala + 0.5f - k.x / k.skala
        val va = (0.5f - 0.60f) * pt * r / k.skala + 0.5f - k.y / k.skala
        assertEquals((lamaX - 0.5f) * pl * r + 0.5f, ua, 1e-5f)
        assertEquals((0.5f - lamaY) * pt * r + 0.5f, va, 1e-5f)
        // HP bergerak di antara kedua gambar: hanya selisih letak lensanya yang tersisa
        val g = sejajarkan(Letak(-0.05f * Cuplikan.L, 0f, 1f), 1f, 1f, 0.05f to 0f)
        assertEquals(0f, g.x, 1e-6f)
        assertEquals(1f, Sejajar.PAS.butuh(1f, 1f), 0f)
        assertEquals(1f / 0.94f, Sejajar(0.03f, 0f, 1f).butuh(1f, 1f), 1e-4f)
        assertEquals(1f, Sejajar(0.03f, 0f, 1f).sebagian(0f).butuh(1f, 1f), 0f)
    }

    @Test fun bagianGambarYangTampil() {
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
        // tetapi boleh melihat lebih jauh ke depan, karena yang disimpan salinannya sendiri
        assertEquals(16, susunStabil(Stabil.STABIL, VIDEO_SINEMATIK, 0.75f, true).tunda); assertEquals(10, susunStabil(Stabil.STABIL, VIDEO_SINEMATIK, 0.75f, false).tunda)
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

    @Test fun zoomKeluarLangsungBergerakSebelumLensaSiap() {
        fun jalan(siap: Double, batal: Double = 9.0): List<Float> {
            val z = GerakZoom(3.17f); var tampil = 3.17f; z.tuju(0.0, 1f, false)
            return (1..100).map { i ->
                val t = i / 60.0
                if (t >= batal && z.tujuan == 1f) z.tuju(t, 3.17f, false)
                val lebar = t >= siap
                val (b, s) = batasZoomLensa(if (lebar) 1f else 3.17f, !lebar && t < batal)
                tampil = z.pada(t, b, s, !lebar && t < batal); tampil
            }
        }
        for (siap in listOf(0.15, 0.3, 0.45, 0.8)) {
            val z = jalan(siap)
            assertTrue("bergerak dalam 0,15 detik", z[8] < 3.17f * 0.985f)
            assertTrue("tepi gambar tidak terlihat", z.filterIndexed { i, _ -> (i + 1) / 60.0 < siap }.all { it >= 3.17f * MENDAHULUI - 1e-4f })
            assertEquals(1f, z.last(), 0.002f)
            z.zipWithNext { a, b -> assertTrue("tidak pernah mundur", b <= a * 1.0005f) }
            val laju = z.zipWithNext { a, b -> ln(b / a) }
            laju.zipWithNext { a, b -> assertTrue("tidak menyentak: ${abs(b - a)}", abs(b - a) < 0.012f) }
        }
        val z = jalan(9.0, 0.2)
        assertEquals(3.17f, z.last(), 0.004f)
        z.zipWithNext { a, b -> assertTrue("kembali tanpa melompat", abs(ln(b / a)) < 0.012f) }
        assertTrue(MENDAHULUI > 1 / POTONG_STABIL + 0.05f)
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

    @Test fun sahutanMencatatLamanya() {
        var jam = 1000L
        val ke = ArrayList<String>()
        val s = Sahutan({ jam }) { ke += it }
        s.sampai("jepret", "rana") // belum dimulai: tidak dicatat
        s.mulai("jepret"); jam += 80
        s.sampai("jepret", "rana", false); jam += 300
        s.sampai("jepret", "foto jadi"); jam += 50
        s.sampai("jepret", "foto jadi") // sudah selesai
        s.mulai("ganti mode"); s.batal("ganti mode"); s.sampai("ganti mode", "gambar pertama")
        assertEquals(listOf("jepret: rana 80 ms", "jepret: foto jadi 380 ms"), ke)
        assertEquals(ke.joinToString("\n"), s.isi())
        repeat(100) { s.mulai("x"); s.sampai("x", "$it") }
        assertEquals(60, s.isi().lines().size)
    }

    @Test fun tiraiMemburamTanpaMengubahKecerahan() {
        val l = 36; val t = 64
        val rata = IntArray(l * t) { 0xFF406080.toInt() }
        buramkan(rata, l, t, 3)
        assertTrue(rata.all { it == 0xFF406080.toInt() })
        val belah = IntArray(l * t) { if (it % l < l / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        buramkan(belah, l, t, 3)
        val baris = (0 until l).map { belah[32 * l + it] and 255 }
        assertEquals(0, baris.first()); assertEquals(255, baris.last())
        assertTrue(baris.zipWithNext().all { (a, b) -> b >= a && b - a < 60 })
    }

    private val semuaLensa = setOf(Peran.ULTRA, Peran.UTAMA, Peran.TELE)

    @Test fun rodaZoomMelipatDuaTiapDerajatnya() {
        assertEquals(0.6f..15f, batasZoom(false, semuaLensa, true)); assertEquals(0.6f..30f, batasZoom(false, semuaLensa)); assertEquals(1f..5f, batasZoom(true, semuaLensa, true))
        val s = skalaZoom(batasZoom(false, semuaLensa, true)) { if (it == 1f) 23 else null }
        assertEquals(listOf(0.6f, 1f, 2f, 3f, 5f, 15f), s.tanda.map { it.nilai }); assertEquals(23, s.tanda[1].mm)
        assertEquals(19.1f, s.sudut(2f, 1f), 0.01f); assertEquals(-14.1f, s.sudut(0.6f, 1f), 0.1f)
        assertEquals(2f, s.geser(1f, 19.1f), 0.001f); assertEquals(1f, s.geser(2f, -19.1f), 0.001f)
        assertEquals(15f, s.geser(12f, 90f), 0f); assertEquals(0.6f, s.geser(1f, -90f), 0f)
        assertEquals(listOf(0.6f, 1f, 2f, 3f, 5f, 10f, 30f), skalaZoom(0.6f..30f) { null }.tanda.map { it.nilai })
        assertEquals(listOf(1f, 2f, 3f, 5f), skalaZoom(1f..5f) { null }.tanda.map { it.nilai })
    }

    @Test fun rodaZoomBerhentiTepatDiAngkaBulatTetapiTidakTersangkut() {
        val s = skalaZoom(0.6f..15f) { null }
        assertEquals(3f, s.tempel(3.04f), 0f); assertEquals(1f, s.tempel(0.985f), 0f); assertEquals(3.2f, s.tempel(3.2f), 0f)
        // Digeser pelan dari 0,6 sampai 15: zoomnya tidak pernah mundur, dan melewati semua angka
        var mentah = 0.6f; var lalu = 0.6f; var dilewati = 0
        repeat(1000) {
            mentah = s.geser(mentah, 0.1f)
            val z = s.tempel(mentah)
            assertTrue(z >= lalu)
            if (z != lalu && s.melewati(lalu, z)) dilewati++
            lalu = z
        }
        assertEquals(15f, lalu, 0f); assertTrue(dilewati >= 5)
        assertEquals("10,3×", labelRoda(10.34f)); assertEquals("15×", labelRoda(15f)); assertEquals("0,6×", labelRoda(0.6f))
        val angka = listOf(0.6f, 1f, 2f, 3f)
        assertEquals(listOf(0, 0, 1, 1, 2, 3, 3), listOf(0.6f, 0.9f, 1f, 1.9f, 2f, 3f, 12f).map { angkaMenyala(angka, it) })
    }

    /** HP secepat apa pun harus menetap di satu ukuran, dari ukuran mana pun mulanya, dan tidak terjebak di yang paling ringan. */
    @Test fun ukuranModelKedalamanMenetap() {
        val petak = floatArrayOf(448f, 264f, 180f) // banyaknya petak gambar yang dihitung model untuk tiap ukuran
        for (pangkat in listOf(1.0, 1.25)) for (cepat in 1..60) {
            val lama = { u: Int -> (cepat * 10 * Math.pow(petak[u] / 264.0, pangkat)).toFloat() }
            for (mula in 0..2) {
                var u = mula
                repeat(6) { u = ukuranKedalaman(lama(u), u) }
                assertEquals("bolak-balik pada ${cepat * 10} ms", u, ukuranKedalaman(lama(u), u))
                if (cepat * 10 <= 160) assertTrue("terjebak di model ringan pada ${cepat * 10} ms", u < 2)
            }
        }
    }

    @Test fun isianMemakaiGambarTerdekatYangCukupLebar() {
        // Zoom diam: paruh pertama dari gambar lama, paruh kedua dari yang baru, dan zoomnya tidak berubah
        val diam = susunIsian(4, 1f, 1f, 0.9f, 0.9f)
        assertEquals(listOf(false, false, true, true), diam.map { it.dariBaru }); diam.forEach { assertEquals(1f, it.besar, 1e-4f) }
        // Zoom mendekat jauh: gambar baru terlalu sempit untuk zoom yang lebih lebar, jadi semua dari yang lama
        assertTrue(susunIsian(6, 1f, 3f, 0.9f, 0.9f).dropLast(1).none { it.dariBaru })
        // Zoom menjauh: kebalikannya
        assertTrue(susunIsian(6, 3f, 1f, 0.9f, 0.9f).drop(1).all { it.dariBaru })
        // Zoom yang terlihat selalu di jalurnya, gambar mana pun yang dipakai, dan tidak pernah lebih lebar daripada isinya bila ada pilihan
        for (n in 1..20) for ((a, b) in listOf(1f to 1.4f, 1.4f to 1f, 1f to 3f, 3f to 1f, 2f to 2f)) susunIsian(n, a, b, 0.95f, 0.95f).forEachIndexed { i, p ->
            val x = (i + 1) / (n + 1f)
            assertEquals(x, p.x, 1e-5f)
            assertEquals(a * Math.pow((b / a).toDouble(), x.toDouble()).toFloat(), p.besar * if (p.dariBaru) b else a, 1e-3f)
            assertTrue(p.besar >= 0.95f || a == b)
        }
    }

    @Test fun tambahanPajananHanyaDiTempatRedup() {
        assertEquals(0f, evTele(2f), 0f); assertEquals(0f, evTele(4.5f), 0f); assertEquals(1.5f, evTele(6f), 0f); assertEquals(1.5f, evTele(9f), 0f)
        // Pajanan yang dinaikkan sedikit salah dibaca sebagai adegan yang lebih gelap; itu tidak boleh membuatnya naik sendiri
        for (adegan in listOf(4.8f, 5.2f, 5.6f, 6.5f)) { var ev = 0f; repeat(60) { ev += (evTele(adegan + 0.15f * ev) - ev).coerceIn(-0.34f, 0.34f) }
            val lalu = ev; repeat(20) { ev += (evTele(adegan + 0.15f * ev) - ev).coerceIn(-0.34f, 0.34f) }; assertEquals("tenang pada $adegan", lalu, ev, 0.02f) }
    }

    /** Letak 1x ke 0,6x di V60 diukur pada benda sedekat 20 cm, lalu dipakai untuk tembok: gambarnya dobel dan melompat 6%. */
    @Test fun letakYangDiingatBisaTidakBerlaku() {
        val dekat = Sejajar(-0.027f, -0.002f, 1.07f); val jauh = Sejajar(-0.002f, 0f, 1.004f)
        assertTrue(kelompokJarak(5.2f) != kelompokJarak(0.6f)); assertEquals(kelompokJarak(0f), kelompokJarak(0.5f))
        val a = PenilaiLetak(dekat); assertEquals(dekat, a.letak)
        a.terima(jauh); assertNull("yang diingat terbantah", a.letak); assertFalse(a.terukur)
        a.terima(Sejajar(-0.003f, 0.001f, 1.006f)); assertTrue(a.terukur); assertTrue(a.letak!!.jarak(jauh) < 0.002f)
        val b = PenilaiLetak(jauh); b.terima(Sejajar(-0.003f, 0f, 1.0f)); assertTrue("cocok dengan yang diingat", b.terukur)
        b.terima(dekat); assertTrue("satu ukuran keliru sesudahnya diabaikan", b.letak!!.jarak(jauh) < 0.003f)
        val g = PenilaiLetak(jauh); g.terima(Sejajar(0.012f, 0.004f, 1f)); assertEquals("tangan yang bergerak bukan bantahan", jauh, g.letak); assertFalse(g.terukur)
        val c = PenilaiLetak(null); c.terima(jauh); assertNull(c.letak); c.terima(Sejajar(0.2f, 0f, 1f)); c.terima(jauh); assertTrue(c.terukur)
    }

    /** Dari catatan 6.6 di V60: ukuran pertamanya benar dan datang 740 ms sesudah lensanya bangun, tetapi dibuang karena baru satu. */
    @Test fun satuUkuranYangYakinLangsungDipakai() {
        val lama = Sejajar(-0.008f, 0.007f, 0.985f); val benar = Sejajar(-0.011f, 0.040f, 1.009f)
        val a = PenilaiLetak(lama); a.terima(benar, true)
        assertTrue(a.terukur); assertEquals(benar, a.letak); assertFalse("baru disimpan setelah ada yang sepakat", a.sepakat)
        a.terima(Sejajar(-0.012f, 0.039f, 1.001f), true); assertTrue(a.sepakat); assertTrue(a.letak!!.jarak(benar) < 0.005f)
        a.terima(lama, true); assertTrue("yang sudah sepakat tidak goyah oleh satu ukuran", a.letak!!.jarak(benar) < 0.005f)
        val b = PenilaiLetak(null); b.terima(lama, true); b.terima(benar, true); assertEquals("yang terbaru selama belum ada yang sepakat", benar, b.letak)
        // Skala kedua lensa hampir tetap: satu ukuran yang skalanya janggal belum dipercaya, dua yang sepakat baru dipercaya
        val aneh = Sejajar(-0.003f, 0.009f, 0.95f)
        for (d in listOf(PenilaiLetak(null), PenilaiLetak(null, 0.99f))) { d.terima(aneh, true); assertNull(d.letak); d.terima(aneh, true); assertTrue(d.terukur) }
        val e = PenilaiLetak(null, 0.99f); e.terima(aneh, true); e.terima(Sejajar(-0.008f, 0.007f, 0.998f), true); assertEquals(0.998f, e.letak!!.skala, 1e-5f)
        val c = PenilaiLetak(lama); c.terima(Sejajar(0.2f, 0f, 1f), true); assertEquals("tidak mungkin untuk dua lensa di HP", lama, c.letak); assertFalse(c.terukur)
    }

    @Test fun letakTerakhirBerlakuSelamaBendanyaSama() {
        val k = Sejajar(-0.010f, 0.037f, 1.01f); val t = LetakTerakhir()
        assertNull(t.cari("0,4", "0", 2f, 0L))
        t.catat("0,4", k, 1000L, mapOf("0" to 2f, "4" to 0.3f))
        assertEquals("fokus telefoto yang baru bangun belum bisa dipegang", k, t.cari("0,4", "4", 2.4f, 6000L))
        assertEquals(k, t.cari("0,4", "0", 2.3f, 40_000L)); assertNull("pindah ke benda jauh", t.cari("0,4", "0", 0.3f, 40_000L))
        assertNull("sudah lama", t.cari("0,4", "0", 2f, 90_000L)); assertNull(t.cari("0,3", "0", 2f, 2000L))
        t.catat("0,3", k, 1000L, emptyMap()); assertEquals("lensa tanpa autofokus", k, t.cari("0,3", "3", null, 40_000L))
    }

    /** Isi gambar yang sedang digeser harus terus bergerak rata melewati gambar-gambar pengisi. */
    @Test fun pengisiIkutBergeser() {
        for (kosong in 1..5) { val a = 0.12f; val b = 0.04f
            for (i in 1..kosong) { val x = i / (kosong + 1f)
                for (baru in listOf(false, true)) { val g = GeserIsian(0f, a, 0f, b, x, baru, 0)
                    // Letak isi yang terlihat = letak pada gambar yang dipinjam dikurangi geserannya
                    assertEquals(a + (b - a) * x, (if (baru) b else a) - g.y1, 1e-6f); assertEquals(a + (b - a) * x, (if (baru) a else b) - g.y2, 1e-6f); assertEquals(0f, g.x1, 0f) } } }
    }

    /** Gambar cadangan pengisi: zoomnya harus sama besar di layar, dan yang tidak cukup lebar tidak boleh dipakai. */
    @Test fun pengisiPunyaCadangan() {
        susunIsian(3, 2f, 1f, 0.9f, 0.9f).forEach { p ->
            val zoom = 2f * Math.pow(0.5, p.x.toDouble()).toFloat()
            val c = if (p.dariBaru) 2f else 1f // zoom gambar di sisi satunya
            if (zoom / c < 0.9f) assertNull("gambar 2x tidak bisa menutupi tampilan $zoom", p.cadangan) else assertEquals(zoom / c, p.cadangan!!, 1e-5f)
        }
        assertTrue(susunIsian(4, 3f, 3f, 0.9f, 0.9f).all { it.cadangan == 1f })
        val lama = GeserIsian(0f, 0f, 0f, 0f, 0.3f, false, 2); val baru = GeserIsian(0f, 0f, 0f, 0f, 0.7f, true, 1)
        assertEquals("sisa goyangannya ikut pemilik gambarnya", listOf(0, 2, 1, 0), listOf(lama.asal, lama.asalCadangan, baru.asal, baru.asalCadangan))
    }

    @Test fun petakFokusMengikutiArahObjek() {
        assertEquals(0.5f to 0.5f, titikArah(0f, 0f, 0.56f, 0.75f))
        val (x, y) = titikArah(0.28f, 0.375f, 0.56f, 0.75f); assertEquals(0.75f, x, 1e-5f); assertEquals("y ke atas", 0.25f, y, 1e-5f)
        assertEquals("tidak terlihat oleh telefoto", 0.5f to 0.5f, titikArah(0.28f, -0.4f, 0.18f, 0.24f))
        val (u, v) = titikArah(0.175f, 0f, 0.18f, 0.24f); assertEquals("petaknya tetap di dalam gambar", 0.9f, u, 1e-5f); assertEquals(0.5f, v, 1e-5f)
    }

    /**
     * Kamera baru melaksanakan permintaan zoom enam sampai tujuh gambar kemudian (terukur di V60). Gambar yang sudah dipotong tidak bisa
     * ditampilkan lebih lebar, jadi zoom keluar tidak boleh tertahan olehnya dan tidak boleh melompat, kapan pun tombolnya ditekan.
     */
    @Test fun zoomKeluarTidakMenungguKamera() {
        for (longgar in listOf(LONGGAR, 3f, LONGGAR_VIDEO)) for (tekan in 1..60) {
            val g = GerakZoom(1f); val antre = ArrayDeque(List(7) { 1f }); var diminta = 1f; var tunggu = Float.MAX_VALUE
            fun kirim(ingin: Float, tampil: Float) { diminta = zoomKamera(ingin, tampil, longgar); tunggu = if (diminta < zoomKameraAkhir(ingin, longgar) - 0.001f) zoomKameraAkhir(ingin, longgar) * SELA_ZOOM else Float.MAX_VALUE }
            var ingin = 3f; g.tuju(0.0, 3f, false); kirim(ingin, 1f)
            val jejak = ArrayList<Float>()
            for (i in 0 until 110) {
                val t = i / 30.0
                if (i == tekan) { ingin = 1f; g.tuju(t, 1f, false); kirim(ingin, jejak.last()) }
                antre.addLast(diminta); val r = antre.removeFirst()
                val z = g.pada(t, r); jejak += z
                assertTrue("gambar kamera terlalu sempit", z >= r - 0.001f)
                if (z >= tunggu) kirim(ingin, z)
            }
            assertEquals(1f, jejak.last(), 0.01f)
            val sesudah = jejak.drop(tekan)
            // Sampai 3x dulu bila tombolnya ditekan di tengah jalan (gerakannya punya kecepatan), lalu turun terus tanpa melompat
            val puncak = sesudah.indexOf(sesudah.max())
            for (i in puncak + 1 until sesudah.size) assertTrue("tekan $tekan, gambar $i: ${sesudah[i - 1]} ke ${sesudah[i]}", sesudah[i] <= sesudah[i - 1] + 0.0005f && Math.log((sesudah[i - 1] / sesudah[i]).toDouble()) < 0.125)
            if (tekan > 40) assertTrue("langsung bergerak", sesudah[3] < 2.98f)
        }
        assertEquals("video: sampai 3,1x kameranya tidak disentuh", 1f, zoomKamera(3.1f, 3.1f, LONGGAR_VIDEO), 0f)
        assertEquals("ketajamannya tidak berkurang: potongan 2x masih penuh", 2f, zoomKamera(3f, 3f, LONGGAR), 0.001f)
    }

    @Test fun telefotoYangTerlaluGelapTidakDipakai() {
        val p = PenilaiTele(); var jam = 0L
        fun lama(gelap: Float, ms: Int): Int { var n = 0; repeat(ms / 500) { jam += 500; if (p.terima(jam, gelap)) n++ }; return n }
        lama(9f, 5000); assertFalse("telefoto selalu dicoba dulu, segelap apa pun", p.redup)
        p.tolak(5.5f); assertTrue(p.redup)
        assertEquals("cahayanya sama, jadi tetap", 0, lama(5.5f, 20000)); assertEquals(0, lama(4.9f, 20000)); assertTrue(p.redup)
        assertEquals(0, lama(4.4f, 1500)); assertEquals("sudah terang", 1, lama(4.4f, 4000)); assertFalse(p.redup)
        lama(5.0f, 5000); assertFalse(p.redup); assertEquals("gelap lagi, tidak perlu dicoba dulu", 1, lama(5.5f, 2000)); assertTrue(p.redup)
        p.ulang(); lama(9f, 5000); assertFalse(p.redup)
    }

    @Test fun teleKeUltraLewatLensaUtama() {
        assertTrue(perluSinggah(Peran.TELE, Peran.ULTRA, Peran.UTAMA)); assertTrue(perluSinggah(Peran.ULTRA, Peran.TELE, Peran.UTAMA))
        assertFalse(perluSinggah(Peran.TELE, Peran.ULTRA, null)); assertFalse(perluSinggah(Peran.TELE, Peran.ULTRA, Peran.ULTRA)) // tujuannya sendiri yang siaga
        assertFalse(perluSinggah(Peran.TELE, Peran.UTAMA, Peran.UTAMA)); assertFalse(perluSinggah(Peran.UTAMA, Peran.TELE, Peran.UTAMA))
    }

    /** Sinematik meminjam tepi yang nanti dipotong penstabil, supaya zoom keluar sudah bergerak sebelum lensa yang lebih lebar siap. */
    @Test fun zoomKeluarMeminjamTepi() {
        assertEquals(1f, bagianTampil(3.1f, 2.9f), 1e-6f)
        val z = bagianTampil(3.1f, 3.1f * MENDAHULUI, 1 / MENDAHULUI); assertEquals(1 / MENDAHULUI, z, 1e-5f)
        assertTrue("tepinya tidak boleh ikut tampil", z / POTONG_STABIL < 1f)
        assertEquals(0.5f, bagianTampil(1f, 2f, 1 / MENDAHULUI), 1e-6f)
    }

    /** 6.4 berhenti sendiri di sini: selagi zoom meminjam tepi, sisa gambarnya menjadi minus dan coerceIn menolak rentang terbalik. */
    @Test fun sisaGeserTidakPernahMinus() {
        for (t in listOf(0.5f, 0.99f, 1f, 1.05f, 1.07f, 1 / MENDAHULUI, 1.2f)) { val s = sisaGeser(t); assertTrue("$t $s", s >= 0.03f - 1e-6f); 0.01f.coerceIn(-s, s) }
        assertEquals(0.28f, sisaGeser(0.5f), 1e-6f)
        // Yang dipotong penstabil lebih lebar daripada geseran terbesar, jadi tepinya tidak terlihat
        assertTrue(1 / POTONG_STABIL / MENDAHULUI + 2 * sisaGeser(1 / MENDAHULUI) < 1f)
    }

    // ---- Lengkungan selama lensa berganti ----

    /** Yang dihitung dari letak yang dikenal harus sama dengan yang akan terukur pada cuplikannya, dari lensa mana pun pergantiannya. */
    @Test fun letakLebarKebalikanDariUkuran() {
        for ((lama, m) in listOf(1f to 3.05f, 3.05f to 1f, 1f to 0.6f)) {
            val rasioLama = 0.75f; val rasio = 0.5625f; val zoom = maxOf(zoomCuplik(lama, rasioLama), zoomCuplik(m, rasio)) * 1.08f
            val banding = lama / m; val (bx, by) = potonganCuplik(m, rasio, zoom); val k = Sejajar(-0.012f, 0.017f, 1.02f); val gerak = 0.011f to -0.006f
            val l = letakLebar(k, m < lama, banding * rasio / rasioLama, banding, bx, by, gerak)
            // Seperti hasil PencocokWarna: titik lama = tengah + titik baru x skala + geser
            val u = if (m < lama) Letak(-l.x / l.skala * Cuplikan.L, -l.y / l.skala * Cuplikan.T, 1f / l.skala) else Letak(l.x * Cuplikan.L, l.y * Cuplikan.T, l.skala)
            val ini = sejajarkan(u, bx, by, gerak); val kembali = if (m < lama) ini else ini.kebalikan(banding * rasio / rasioLama, banding)
            assertTrue("$lama ke $m: ${kembali.ringkas}", kembali.jarak(k) < 1e-4f)
        }
    }

    /** Titik p di cuplikan harus jatuh di tempat yang terukur, letak bersama mana pun yang sedang dipakai menggambar. */
    @Test fun lengkungMengikutiLetakYangDipakai() {
        val acak = java.util.Random(5); val tambah = FloatArray(2 * KISI_X * KISI_Y) { (acak.nextFloat() - 0.5f) * 0.08f }
        val diukur = Sejajar(0.010f, -0.014f, 1.01f); val l = Lengkung(tambah, diukur, 0.31f, 0.30f)
        l.terhadap(diukur).forEachIndexed { i, v -> assertEquals(tambah[i], v, 1e-6f) }
        // Sama dengan yang dikerjakan shader: s = titik keluaran / skala - geser / skala + lengkungan
        fun tempat(k: Sejajar, d: FloatArray, t: Int): Pair<Float, Float> {
            val x = (t % KISI_X + 0.5f) / KISI_X - 0.5f; val y = 0.5f - (t / KISI_X + 0.5f) / KISI_Y // y ke atas
            return (x * l.luasX / k.skala - k.x / k.skala + d[2 * t] * l.luasX) to (y * l.luasY / k.skala - k.y / k.skala - d[2 * t + 1] * l.luasY)
        }
        for (k in listOf(Sejajar.PAS, Sejajar(0.02f, 0.01f, 0.98f))) for (t in 0 until KISI_X * KISI_Y) {
            val a = tempat(diukur, tambah, t); val b = tempat(k, l.terhadap(k), t)
            assertEquals(a.first, b.first, 1e-5f); assertEquals(a.second, b.second, 1e-5f)
        }
    }

    @Test fun lengkungIkutBergeserBersamaIsinya() {
        // Benda di kolom 2, baris 4 bergeser satu petak ke kanan dan satu ke bawah
        val t = FloatArray(2 * KISI_X * KISI_Y).also { it[(4 * KISI_X + 2) * 2 + 1] = 0.05f }
        val b = Lengkung(t, Sejajar.PAS, 0.3f, 0.3f).bergeser(1f / KISI_X, 1f / KISI_Y).terhadap(Sejajar.PAS)
        assertEquals(0.05f, b[(5 * KISI_X + 3) * 2 + 1], 1e-3f); assertEquals(0f, b[(4 * KISI_X + 2) * 2 + 1], 1e-3f)
        assertEquals(0.05f, b.maxOf { kotlin.math.abs(it) }, 1e-3f)
    }

    @Test fun lengkungYangMeragukanDitolak() {
        val t = FloatArray(2 * KISI_X * KISI_Y) { 0.02f }
        assertNull(Lengkung.dari(t, floatArrayOf(0.1f, 0.3f), Sejajar.PAS, 1f, 1f))
        assertNull(Lengkung.dari(t.copyOf().also { it[9] = 0.2f }, floatArrayOf(0.5f, 0.8f), Sejajar.PAS, 1f, 1f))
        assertNull(Lengkung.dari(t.copyOf().also { it[9] = Float.NaN }, floatArrayOf(0.5f, 0.8f), Sejajar.PAS, 1f, 1f))
        assertEquals(0f, Lengkung.dari(t, floatArrayOf(0.8f, 0.78f), Sejajar.PAS, 1f, 1f)!!.terjauh, 0f) // lebih pas tanpa itu
        // Setengah titik cuplikan hampir tidak mengubah kemiripannya, tetapi di layar 1080 itu lompatan 7 titik
        assertEquals(0.02f, Lengkung.dari(t, floatArrayOf(0.80f, 0.803f), Sejajar.PAS, 1f, 1f)!!.terjauh, 1e-6f)
        assertEquals(0.02f, Lengkung.dari(t, floatArrayOf(0.6f, 0.8f), Sejajar.PAS, 1f, 1f)!!.terjauh, 1e-6f)
    }

    @Test fun lenturanHalusDanTidakBergantungLaju() {
        val ke = FloatArray(2 * KISI_X * KISI_Y) { 0.05f }
        val a = Lentur(); val b = Lentur(); var lalu = 0f; var langkah = 0f
        repeat(10) { a.maju(ke, 1 / 30f); assertTrue(a.kini[0] >= lalu); langkah = maxOf(langkah, a.kini[0] - lalu); lalu = a.kini[0] }
        repeat(20) { b.maju(ke, 1 / 60f) }
        assertEquals(a.kini[7], b.kini[7], 1e-5f)
        assertTrue("$lalu", lalu > 0.045f); assertTrue("$langkah", langkah < 0.011f) // paling banyak seperlima jaraknya tiap gambar
        a.kali(0.5f); assertEquals(lalu / 2, a.kini[3], 1e-6f); assertEquals(0.05f - lalu / 2, a.jarak(ke), 1e-6f)
        a.nol(); assertEquals(0f, a.kini[0], 0f)
    }
}
