package id.tjktskamuda.kamerav60pro

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

/**
 * Memeriksa jarak antar gambar di berkas MP4 yang baru direkam, langsung dari daftar isinya tanpa membuka gambarnya.
 * Yang dihitung selama merekam adalah gambar yang dikirim ke perekam; di sini terlihat apa yang akhirnya sampai ke berkas.
 */
object Mp4 {
    private class Jalur { var jenis = ""; var skala = 1000L; var mula = 0L; val jarak = ArrayList<LongArray>(); val geser = ArrayList<LongArray>() }

    /** Satu baris untuk catatan rekaman, atau null bila berkasnya tidak terbaca. */
    fun periksa(berkas: FileChannel, fps: Int): String? {
        val moov = cariMoov(berkas) ?: return null
        var skalaFilm = 1000L
        val jalur = ArrayList<Jalur>()
        kotak(moov) { jenis, isi ->
            if (jenis == "mvhd") skalaFilm = isi.getInt(if (isi.get(0).toInt() == 1) 20 else 12).toLong() and 0xFFFFFFFFL
            else if (jenis == "trak") jalur += Jalur().also { bacaJalur(isi, it) }
        }
        val v = jalur.firstOrNull { it.jenis == "vide" } ?: return null
        val s = jalur.firstOrNull { it.jenis == "soun" }
        fun d(x: Double) = "%.2f".format(Locale.ROOT, x)
        // Urutan di berkas adalah urutan menyandi. Penyandi yang memakai gambar B menyimpannya tidak urut, jadi waktu tayangnya
        // harus dihitung (saat simpan + geserannya) lalu diurutkan sebelum jaraknya dinilai.
        val banyak = v.jarak.sumOf { it[0] }.coerceAtMost(2_000_000L).toInt()
        val tayang = LongArray(banyak)
        var waktu = 0L
        var i = 0
        for ((n, jarak) in v.jarak.map { it[0] to it[1] }) repeat(n.toInt()) { if (i < banyak) { tayang[i++] = waktu; waktu += jarak } }
        i = 0
        for ((n, geser) in v.geser.map { it[0] to it[1] }) repeat(n.toInt()) { if (i < banyak) tayang[i++] += geser }
        tayang.sort()
        val celah = ArrayList<String>()
        for (k in 1 until banyak) {
            val jarak = tayang[k] - tayang[k - 1]
            if (jarak * fps > v.skala * 3 / 2) celah += "${d((tayang[k] - tayang[0]).toDouble() / v.skala)} +${jarak * 1000 / v.skala}"
        }
        return "berkas: $banyak gambar, ${d(waktu.toDouble() / v.skala)} s, gambar mulai ${d(v.mula.toDouble() / skalaFilm)}" +
            (if (s != null) ", suara mulai ${d(s.mula.toDouble() / skalaFilm)}" else "") +
            (if (celah.isEmpty()) ", tanpa celah" else ", ${celah.size} celah (detik +ms): ${celah.take(40).joinToString()}")
    }

    private fun cariMoov(berkas: FileChannel): ByteBuffer? {
        var di = 0L
        val kepala = ByteBuffer.allocate(16)
        while (di + 8 <= berkas.size()) {
            kepala.clear()
            berkas.read(kepala, di)
            if (kepala.position() < 8) return null
            var besar = kepala.getInt(0).toLong() and 0xFFFFFFFFL
            var awal = 8
            if (besar == 1L) { if (kepala.position() < 16) return null; besar = kepala.getLong(8); awal = 16 } else if (besar == 0L) besar = berkas.size() - di
            if (besar < awal) return null
            if (nama(kepala, 4) == "moov") {
                if (besar > 64_000_000L) return null
                val isi = ByteBuffer.allocate((besar - awal).toInt())
                while (isi.hasRemaining() && berkas.read(isi, di + awal + isi.position()) > 0) Unit
                if (isi.hasRemaining()) return null
                isi.flip()
                return isi
            }
            di += besar
        }
        return null
    }

    private fun bacaJalur(b: ByteBuffer, j: Jalur) {
        kotak(b) { jenis, isi ->
            when (jenis) {
                "mdia", "minf", "stbl", "edts" -> bacaJalur(isi, j)
                "hdlr" -> if (j.jenis.isEmpty()) j.jenis = nama(isi, 8)
                "mdhd" -> j.skala = isi.getInt(if (isi.get(0).toInt() == 1) 20 else 12).toLong() and 0xFFFFFFFFL
                // Bagian kosong di depan: jalur ini mulai lebih lambat daripada yang lain
                "elst" -> if (isi.getInt(4) > 0) {
                    val panjang = isi.get(0).toInt() == 1
                    if ((if (panjang) isi.getLong(16) else isi.getInt(12).toLong()) == -1L) j.mula = if (panjang) isi.getLong(8) else isi.getInt(8).toLong() and 0xFFFFFFFFL
                }
                // Bertanda, juga pada versi 0: ada penyandi yang menulis geseran negatif di sana
                "ctts" -> for (i in 0 until isi.getInt(4)) j.geser += longArrayOf(isi.getInt(8 + i * 8).toLong(), isi.getInt(12 + i * 8).toLong())
                "stts" -> for (i in 0 until isi.getInt(4)) j.jarak += longArrayOf(isi.getInt(8 + i * 8).toLong(), isi.getInt(12 + i * 8).toLong())
            }
        }
    }

    private fun nama(b: ByteBuffer, di: Int) = String(CharArray(4) { (b.get(di + it).toInt() and 0xFF).toChar() })

    private fun kotak(b: ByteBuffer, untuk: (String, ByteBuffer) -> Unit) {
        var di = 0
        while (di + 8 <= b.limit()) {
            val besar = b.getInt(di)
            if (besar < 8 || besar > b.limit() - di) return
            val isi = b.duplicate()
            isi.position(di + 8)
            isi.limit(di + besar)
            untuk(nama(b, di + 4), isi.slice())
            di += besar
        }
    }
}
