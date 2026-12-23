package id.tjktskamuda.kamerav60pro

import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Menggambar bingkai rekaman dari utas dan konteks GPU tersendiri. Perekam bisa menahan pemanggilnya sampai sepertiga detik, misalnya
 * saat lensa lain dibuka. Kalau itu terjadi di utas gambar, layarnya ikut tersendat dan gambar kamera menumpuk.
 *
 * Teksturnya milik bersama, tetapi tiap utas memakai program GPU-nya sendiri. Bingkai yang selesai dilaporkan ke [utama].
 */
class UtasRekam(private val induk: Egl, private val utama: Handler, private val derau: (GambarKamera) -> Float, catat: (String) -> Unit) {
    /**
     * @param ke permukaan perekam, atau null untuk pemanasan: digambar kecil di luar layar supaya program GPU-nya selesai disiapkan
     * @param usai dipanggil di utas gambar setelah GPU selesai membaca gambar kameranya; false bila bingkainya dilewati
     */
    class Tugas(
        val ke: EGLSurface?, val lebar: Int, val tinggi: Int, val waktu: Long, val lapisan: List<Lapisan>, val h: FloatArray, val cermin: Int,
        val tajam: Boolean, val filter: Filter, val kuat: Float, val detik: Float, val usai: (Boolean) -> Unit,
    ) { val saat = System.nanoTime() }

    private val utas = HandlerThread("perekam", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val h = Handler(utas.looper)
    private val antre = ArrayDeque<Tugas>()
    private var sedang: Tugas? = null
    private var egl: Egl? = null
    private lateinit var pelukis: PelukisStabil
    private lateinit var pengukur: PengukurGpu
    private val rincian = Rincian(120, System::nanoTime, Debug::threadCpuTimeNanos) { catat("perekam: $it") }

    /** False bila konteks keduanya ditolak; rekaman lalu digambar dari utas gambar seperti biasa. */
    @Volatile var bisa = true
        private set
    /** Lama GPU menggambar satu bingkai dan lama perekam menerimanya, untuk catatan (milidetik). */
    @Volatile var gpu: Float? = null
        private set
    @Volatile var tungguMs = 0f
        private set

    init {
        h.post {
            try { egl = Egl(induk); pelukis = PelukisStabil(); pengukur = PengukurGpu() } catch (e: RuntimeException) {
                Log.w("KameraPro", "Konteks GPU perekam", e)
                bisa = false
            }
        }
    }

    /** Bingkai yang belum selesai, termasuk yang sedang dikerjakan, dan umur yang paling lama (nanodetik). */
    val menunggu: Int get() = synchronized(antre) { antre.size + if (sedang != null) 1 else 0 }
    val umur: Long get() = synchronized(antre) { (sedang ?: antre.firstOrNull())?.let { System.nanoTime() - it.saat } ?: 0L }

    fun ulang() = h.post { rincian.ulang(); tungguMs = 0f; if (egl != null) pengukur.ulang() }.let {}

    fun kirim(t: Tugas) {
        synchronized(antre) { antre += t }
        h.post(::kerjakan)
    }

    /** Buang [n] bingkai terlama yang belum dikerjakan. Mengembalikan banyaknya yang dibuang. */
    fun lewati(n: Int): Int {
        val buang = synchronized(antre) { List(minOf(n, antre.size).coerceAtLeast(0)) { antre.removeFirst() } }
        buang.forEach { it.usai(false) }
        return buang.size
    }

    /** Tunggu sampai semua yang dikirim selesai digambar. Sesudahnya permukaan perekam boleh dipakai utas pemanggil. */
    fun tungguKosong() {
        if (menunggu == 0) return
        val selesai = CountDownLatch(1)
        h.post { selesai.countDown() }
        if (!selesai.await(4, TimeUnit.SECONDS)) Log.w("KameraPro", "Perekam belum selesai setelah 4 detik")
    }

    private fun kerjakan() {
        val t = synchronized(antre) { antre.removeFirstOrNull().also { sedang = it } } ?: return
        var jadi = false
        try { jadi = gambar(t) } catch (e: RuntimeException) { Log.w("KameraPro", "Menggambar rekaman", e) } finally {
            synchronized(antre) { sedang = null }
            utama.post { t.usai(jadi) }
        }
    }

    private fun gambar(t: Tugas): Boolean {
        val e = egl ?: return false
        if (t.ke == null) {
            e.pakaiKosong()
            for (alfa in listOf(1f, 0.5f)) pelukis.gambar(t.lapisan.map { it.pudar(alfa) }, t.h, Arah.PEREKAM, t.lebar, t.tinggi, t.cermin, t.filter, t.kuat, t.detik, t.tajam, derau)
            GLES30.glFinish()
            return true
        }
        rincian.mulai()
        if (!e.pakai(t.ke)) return false
        // Perintah gambar pertama menunggu perekam menyediakan tempat kosong; dipisah supaya ketahuan bila di situ macetnya
        rincian.ukur("tunggu perekam") { GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT) }
        rincian.ukur("gambar rekam") {
            pengukur.ukur(0) { pelukis.gambar(t.lapisan, t.h, Arah.PEREKAM, t.lebar, t.tinggi, t.cermin, t.filter, t.kuat, t.detik, t.tajam, derau) }
        }
        e.waktu(t.ke, t.waktu)
        val mulai = System.nanoTime()
        rincian.ukur("kirim rekam") { e.tampilkan(t.ke) }
        tungguMs += ((System.nanoTime() - mulai) / 1e6f - tungguMs) * 0.1f
        // Gambar kameranya baru boleh dikembalikan setelah GPU selesai membacanya
        rincian.ukur("GPU") {
            val pagar = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            GLES30.glClientWaitSync(pagar, GLES30.GL_SYNC_FLUSH_COMMANDS_BIT, 500_000_000L)
            GLES30.glDeleteSync(pagar)
        }
        gpu = pengukur.rata(0)
        e.pakaiKosong() // permukaannya bisa dipakai utas gambar di antara dua bingkai
        rincian.selesai(menunggu - 1)
        return true
    }

    fun tutup() {
        lewati(Int.MAX_VALUE)
        h.post { egl?.tutup(); egl = null }
        utas.quitSafely()
    }
}
