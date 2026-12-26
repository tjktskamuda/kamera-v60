package id.tjktskamuda.kamerav60pro

import android.annotation.TargetApi
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.PerformanceHintManager
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.Date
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

    /** Kejadian-kejadian terakhir saja. */
    @Synchronized fun ekor(n: Int) = baris.takeLast(n).joinToString("\n")

    @Synchronized fun isi() = baris.joinToString("\n") + if (terbuang > 0) "\n($terbuang baris lagi tidak dimuat)" else ""

    private companion object { const val BATAS = 700 }
}

/**
 * Kalau aplikasi berhenti sendiri, sebabnya disimpan di HP dan ikut tersalin bersama catatan rekaman berikutnya. Yang disimpan hanya nama
 * kesalahannya, letaknya di kode, dan catatan rekaman terakhir.
 */
class CatatanKeluar(private val ctx: Context, private val versi: String) {
    private val berkas = File(ctx.filesDir, "keluar.txt")
    /** Dibaca sekali saat aplikasi dibuka; null = tidak pernah berhenti sendiri. */
    val lalu: String? = try { berkas.takeIf { it.exists() }?.readText()?.take(6000) } catch (e: IOException) { null }

    /** @param ekor kejadian terakhir sebelum berhenti */
    fun pasang(ekor: () -> String) {
        val bawaan = Thread.getDefaultUncaughtExceptionHandler().let { if (it is Penangkap) it.bawaan else it }
        Thread.setDefaultUncaughtExceptionHandler(Penangkap(bawaan) { utas, e ->
            berkas.writeText("$versi, ${Date()}, utas ${utas.name}\n${Log.getStackTraceString(e).lineSequence().take(30).joinToString("\n")}\n${ekor()}")
        })
    }

    private class Penangkap(val bawaan: Thread.UncaughtExceptionHandler?, val simpan: (Thread, Throwable) -> Unit) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(utas: Thread, e: Throwable) {
            try { simpan(utas, e) } catch (_: Throwable) { }
            bawaan?.uncaughtException(utas, e)
        }
    }

    /** Berhenti yang tidak bisa ditangkap dari dalam: kesalahan di kode C++, memori habis, atau aplikasinya tidak menyahut. */
    fun dariSistem(): String = try {
        ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 8).filter { it.reason in SEBAB }.take(3)
            .joinToString("") { "${Date(it.timestamp)}: ${SEBAB[it.reason]}, ${it.description ?: "tanpa keterangan"}, memori ${it.pss / 1024} MB\n" }
    } catch (e: RuntimeException) { "" }

    private companion object {
        val SEBAB = mapOf(ApplicationExitInfo.REASON_CRASH to "kesalahan", ApplicationExitInfo.REASON_CRASH_NATIVE to "kesalahan di C++", ApplicationExitInfo.REASON_ANR to "tidak menyahut",
            ApplicationExitInfo.REASON_LOW_MEMORY to "memori habis", ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to "terlalu berat")
    }
}

/** Menempatkan utas di inti prosesor yang cepat, lihat cpp/prosesor.cpp. */
object Prosesor {
    init { System.loadLibrary("fokus") }
    /** @param utas nomor utasnya, null = yang memanggil. Mengembalikan inti cepatnya (satu bit per inti), 0 bila semua inti setara. */
    external fun tempatkan(utas: IntArray?, diCepat: Boolean): Long
    /** Pindahkan [utas] (null = yang memanggil) ke inti cepat yang tidak dibutuhkan pekerjaan tiap bingkai, untuk hitungan yang panjang. */
    external fun sisihkan(utas: IntArray?)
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
