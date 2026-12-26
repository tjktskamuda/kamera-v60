package id.tjktskamuda.kamerav60pro

import android.annotation.TargetApi
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PerformanceHintManager
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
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

    private companion object { const val BATAS = 1200 }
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
    /** Batasi utas yang memanggil ke inti cepat selain [topeng], satu bit per inti, atau bebaskan bila semuanya; lihat [PenghindarInti]. */
    external fun hindari(topeng: Long)
    /** Inti yang sedang menjalankan pemanggilnya. */
    external fun kini(): Int
    /** Berapa lama pemanggilnya sudah mengantre inti prosesor sejak utasnya dibuat (nanodetik), 0 bila tidak diketahui. */
    external fun antre(): Long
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

/**
 * Keadaan HP selama merekam: panasnya, kecepatan inti prosesornya, dan berapa lama utas-utas yang penting berjalan dan mengantre. Di V60
 * semuanya melambat sekitar 17 detik sesudah mulai merekam walau hitungannya tidak bertambah, dan dari luar sebabnya tidak terlihat.
 */
class PantauHp(ctx: Context) {
    private val daya = ctx.getSystemService(PowerManager::class.java)
    private val utas = HandlerThread("pantau", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val h = Handler(utas.looper)
    private var tulis: (String) -> Unit = {}
    private var lalu = HashMap<String, LongArray>()
    private var saat = 0L
    private var prosesor = 0L

    fun mulai(tulis: (String) -> Unit) { h.post { h.removeCallbacksAndMessages(null); this.tulis = tulis; lalu = baca(); saat = SystemClock.elapsedRealtime(); prosesor = Process.getElapsedCpuTime(); h.postDelayed(detak, JEDA) } }
    fun berhenti() { h.post { h.removeCallbacksAndMessages(null) } }
    fun tutup() { utas.quitSafely() }

    private val detak: Runnable = object : Runnable {
        override fun run() {
            try { catat() } catch (e: RuntimeException) { Log.w("KameraPro", "Keadaan HP", e); return }
            h.postDelayed(this, JEDA)
        }
    }

    private fun catat() {
        val kini = baca(); val jam = SystemClock.elapsedRealtime(); val p = Process.getElapsedCpuTime()
        val s = maxOf(1L, jam - saat) / 1000f
        val isi = kini.entries.mapNotNull { (n, v) -> lalu[n]?.let { l -> Triple(n, (v[0] - l[0]) / 1e6f / s, (v[1] - l[1]) / 1e6f / s) } }.filter { it.second + it.third > 8 }.sortedByDescending { it.second }.take(12)
        val panas = daya?.let { d -> "panas ${d.currentThermalStatus}" + if (Build.VERSION.SDK_INT >= 30) d.getThermalHeadroom(0).let { if (it.isNaN()) "" else " (%.2f)".format(Locale.ROOT, it) } else "" } ?: ""
        tulis("HP: $panas, inti ${laju()}, seluruhnya %.0f ms/detik; jalan+antre ".format(Locale.ROOT, (p - prosesor) / s) + isi.joinToString(" ") { "${it.first} %.0f+%.0f".format(Locale.ROOT, it.second, it.third) })
        lalu = kini; saat = jam; prosesor = p
    }

    /** Kecepatan sekarang dan batasnya (MHz) tiap kelompok inti, dan inti yang menyala. */
    private fun laju(): String {
        fun angka(f: String) = try { File(f).readText().trim() } catch (e: IOException) { null } catch (e: SecurityException) { null }
        fun mhz(f: String) = angka(f)?.toLongOrNull()?.let { (it / 1000).toString() } ?: "?"
        return listOf(0, 3, 7).joinToString(" ") { "$it:${mhz("$INTI/cpu$it/cpufreq/scaling_cur_freq")}/${mhz("$INTI/cpu$it/cpufreq/scaling_max_freq")}" } + " nyala ${angka("$INTI/online") ?: "?"}"
    }

    /** Lama berjalan dan lama mengantre (nanodetik) menurut nama utas; utas yang senama dijumlahkan. */
    private fun baca(): HashMap<String, LongArray> {
        val hasil = HashMap<String, LongArray>()
        for (t in File("/proc/self/task").list().orEmpty()) try {
            val v = File("/proc/self/task/$t/schedstat").readText().trim().split(' ')
            val nama = File("/proc/self/task/$t/comm").readText().trim().trimEnd { it.isDigit() || it == '-' || it == '_' || it == ':' }.ifEmpty { "utas" }
            val o = hasil.getOrPut(nama) { LongArray(2) }
            o[0] += v[0].toLong(); o[1] += v[1].toLong()
        } catch (e: IOException) { /* utasnya baru saja selesai */ } catch (e: RuntimeException) { /* isinya tidak terbaca */ }
        return hasil
    }

    private companion object { const val JEDA = 5000L; const val INTI = "/sys/devices/system/cpu" }
}
