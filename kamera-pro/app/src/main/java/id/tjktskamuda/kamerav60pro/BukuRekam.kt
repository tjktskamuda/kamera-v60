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
