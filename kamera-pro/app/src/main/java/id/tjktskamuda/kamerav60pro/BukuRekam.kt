package id.tjktskamuda.kamerav60pro

import android.annotation.TargetApi
import android.content.Context
import android.os.PerformanceHintManager
import java.util.Locale

/**
 * Catatan kejadian selama merekam: gambar yang hilang beserta keadaannya, tahap-tahap pergantian lensa, dan saat utas gambar tertahan.
 * Isinya bisa disalin dari Pengaturan, supaya sebab video tersendat di HP sungguhan bisa dibaca, bukan ditebak.
 */
class BukuRekam(private val jam: () -> Long = System::nanoTime) {
    private val baris = ArrayList<String>()
    private var mula = 0L
    private var terbuang = 0

    val ada: Boolean @Synchronized get() = baris.isNotEmpty()

    @Synchronized fun mulai(judul: String) { baris.clear(); terbuang = 0; mula = jam(); baris += judul }
    @Synchronized fun selesai(penutup: String) { if (mula != 0L) tambah(penutup); mula = 0L }

    /** Keterangan yang baru diketahui sesudah rekaman selesai. */
    @Synchronized fun susulan(isi: String) { if (mula == 0L && baris.isNotEmpty()) baris += isi }

    @Synchronized fun tulis(isi: String) { if (mula != 0L) tambah(isi) }

    private fun tambah(isi: String) {
        if (baris.size < BATAS) baris += "%.2f %s".format(Locale.ROOT, (jam() - mula) / 1e9, isi) else terbuang++
    }

    @Synchronized fun isi() = baris.joinToString("\n") + if (terbuang > 0) "\n($terbuang baris lagi tidak dimuat)" else ""

    private companion object { const val BATAS = 700 }
}

/** Menempatkan utas di inti prosesor yang cepat, lihat cpp/prosesor.cpp. */
object Prosesor {
    init { System.loadLibrary("fokus") }
    /** @param utas nomor utasnya, null = yang memanggil. Mengembalikan inti cepatnya (satu bit per inti), 0 bila semua inti setara. */
    external fun tempatkan(utas: IntArray?, diCepat: Boolean): Long
    /** Inti yang sedang menjalankan pemanggilnya. */
    external fun kini(): Int
}

/** Di inti prosesor mana saja sebuah pekerjaan berjalan, untuk catatan rekaman. */
class CatatanInti {
    private val n = IntArray(16)
    fun tandai() { n[Prosesor.kini().coerceIn(0, 15)]++ }
    /** Tambahkan ke [baris] rangkuman per detik dari [Rincian], misalnya ", inti 4:20 7:11", lalu mulai dari nol lagi. */
    fun pada(baris: String): String = if ("rata" !in baris) baris else "$baris, inti " + n.withIndex().filter { it.value > 0 }.joinToString(" ") { "${it.index}:${it.value}" }.also { n.fill(0) }
}

/** Melaporkan lamanya pekerjaan tiap bingkai ke Android, supaya kecepatan prosesor dijaga selama utas ini masih dikejar waktu. */
@TargetApi(31)
class Pemacu(ctx: Context, private val sasaran: Long = 10_000_000L) {
    private val pengelola = ctx.getSystemService(PerformanceHintManager::class.java)
    private var sesi: PerformanceHintManager.Session? = null

    /** HP ini benar-benar mendengarkan laporannya. */
    val bisa get() = (pengelola?.preferredUpdateRateNanos ?: -1L) > 0L

    /** Panggil dari utas yang pekerjaannya dilaporkan, atau sebutkan [utas]-nya bila lebih dari satu. */
    fun mulai(utas: IntArray = intArrayOf(android.os.Process.myTid())) { tutup(); sesi = try { pengelola?.createHintSession(utas, sasaran) } catch (e: RuntimeException) { null } }
    fun lapor(ns: Long) { if (ns > 0) sesi?.reportActualWorkDuration(ns) }
    fun tutup() { sesi?.close(); sesi = null }
}
