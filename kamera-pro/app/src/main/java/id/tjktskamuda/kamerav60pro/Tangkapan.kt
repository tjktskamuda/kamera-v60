package id.tjktskamuda.kamerav60pro

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Surface
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

/** Lihat cpp/gambar.cpp. */
object IntiGambar {
    init { System.loadLibrary("fokus") }
    external fun pasang(buffer: HardwareBuffer, tekstur: Int): Long
    external fun lepas(gambar: Long)
    external fun siapkanBak(permukaan: Surface)
}

/** GPU menolak memakai buffer kamera secara langsung. */
class TanpaSalinGagal : RuntimeException("Buffer kamera ditolak GPU")

/**
 * Satu gambar kamera yang ditahan di memori aslinya. Selama [pemakai] belum nol, kamera tidak boleh menimpanya.
 * Hanya dipakai dari utas GPU.
 */
class GambarKamera(val asal: Penampung, private val image: Image, val tekstur: Int, private val egl: Long, /** Jam HP saat gambar ini datang. */ val tiba: Long) {
    var pemakai = 1
    val waktu: Long = image.timestamp
    /** Lensa pengirimnya. */
    var lensa = ""

    fun tutup() {
        GLES30.glDeleteTextures(1, intArrayOf(tekstur), 0)
        IntiGambar.lepas(egl)
        image.close()
    }
}

/**
 * Menyerahkan gambar dari semua lensa ke utas gambar, satu per satu menurut saat datangnya. Di antara dua gambar, utas itu
 * sempat mengerjakan hal lain; kalau tidak, lensa berikutnya baru disiapkan setelah seluruh antrean habis diolah.
 */
class Pompa(private val h: Handler) {
    private val daftar = ArrayList<Penampung>() // hanya dari utas gambar
    private val terjadwal = AtomicBoolean()
    /** True bila gambar berikutnya belum punya tempat; ia lalu menunggu di antreannya sampai [bangunkan] dipanggil lagi. */
    var tahan: () -> Boolean = { false }

    fun tambah(p: Penampung) { daftar += p }
    fun lepas(p: Penampung) { daftar -= p }

    /** Ada gambar yang menunggu. Boleh dipanggil dari utas mana pun. */
    fun bangunkan() { if (terjadwal.compareAndSet(false, true)) h.post(::satu) }

    private fun satu() {
        terjadwal.set(false) // sebelum antreannya dibaca, supaya gambar yang datang sesudah ini tetap membangunkan
        if (daftar.any { it.menunggu > 0 } && tahan()) return
        daftar.filter { it.menunggu > 0 }.maxByOrNull { it.umurAntrean }?.masuk?.invoke()
        if (daftar.any { it.menunggu > 0 }) bangunkan()
    }
}

/**
 * Untuk siapa aliran kamera ditandai. Sebagian HP menjalankan kameranya dengan jalur video bila alirannya ditandai juga untuk perekam,
 * dan dengan jalur lain lagi bila isinya bisa dibaca aplikasi (YUV). Pengolahannya bisa berbeda di tiap jalur.
 */
enum class JenisAliran { LAYAR, VIDEO, YUV }

/**
 * Gambar dari satu lensa. Berbeda dengan SurfaceTexture, beberapa gambar bisa ditahan sekaligus, sehingga penstabil bisa
 * menunda rekaman tanpa menyalin tiap bingkai 4K.
 *
 * Android menjalankan aliran yang dibaca GPU tanpa antrean: gambar yang belum diambil saat gambar berikutnya datang akan
 * ditimpa. Karena itu pengambilannya dikerjakan utas tersendiri, dan utas gambar boleh tertahan sebentar tanpa ada yang
 * hilang. [masuk] dipanggil di utas gambar selama masih ada yang menunggu, dan setiap kali harus mengambil atau membuangnya.
 */
class Penampung(val lebar: Int, tinggi: Int, val maks: Int, jenis: JenisAliran, private val pompa: Pompa, val masuk: () -> Unit) {
    private val pembaca = ImageReader.newInstance(lebar, tinggi, if (jenis == JenisAliran.YUV) ImageFormat.YUV_420_888 else ImageFormat.PRIVATE, maks,
        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or if (jenis == JenisAliran.VIDEO) HardwareBuffer.USAGE_VIDEO_ENCODE else 0L)
    private class Datang(val gambar: Image, val saat: Long)
    private val antrean = Antrean<Datang>(maks, { it.gambar.close() }) {
        try { pembaca.acquireNextImage()?.let { Datang(it, System.nanoTime()) } } catch (e: IllegalStateException) { null }
    }
    init { pompa.tambah(this); pembaca.setOnImageAvailableListener({ isiUlang() }, PENGAMBIL) }
    val surface: Surface get() = pembaca.surface

    /** Banyaknya gambar yang sedang dipegang aplikasi, dan yang di antaranya menunggu diolah. */
    val dipegang get() = antrean.dipegang
    val menunggu get() = antrean.menunggu
    val penuh get() = dipegang >= maks
    /** Lamanya gambar terlama sudah menunggu diolah (nanodetik). */
    val umurAntrean get() = antrean.terlama()?.let { System.nanoTime() - it.saat } ?: 0L

    /** Sudah ada gambar yang dikirim kamera ke sini. */
    @Volatile var pernahDatang = false
        private set
    /** Lensanya dipakai lagi setelah siaga: yang datang sebelum ini tidak dihitung. */
    fun lupakan() { pernahDatang = false }
    private fun isiUlang() { if (antrean.isiUlang() > 0) { pernahDatang = true; pompa.bangunkan() } }

    /** Gambar berikutnya menurut urutan datang, atau null bila belum ada. */
    fun ambil(): GambarKamera? {
        val d = antrean.ambil() ?: return null
        val i = d.gambar
        if (Build.VERSION.SDK_INT >= 33) try { i.fence.use { it.await(Duration.ofMillis(60)) } } catch (e: Exception) { Log.w("KameraPro", "Pagar kamera", e) }
        val t = teksturKamera()
        val egl = i.hardwareBuffer?.use { IntiGambar.pasang(it, t) } ?: 0L
        if (egl == 0L) {
            GLES30.glDeleteTextures(1, intArrayOf(t), 0)
            i.close()
            kembali()
            throw TanpaSalinGagal()
        }
        return GambarKamera(this, i, t, egl, d.saat)
    }

    fun kosongkan() { if (!ditutup) pembaca.discardFreeBuffers() }

    /** Gambar yang datang tidak dibutuhkan lagi. */
    fun buang() { if (antrean.kosongkan()) PENGAMBIL.post { isiUlang() } }

    /** Lewati yang paling lama sampai paling banyak [n] yang menunggu. Mengembalikan banyaknya yang dilewati. */
    fun sisakan(n: Int): Int = antrean.sisakan(n).also { if (it > 0 && antrean.perluDiisi) PENGAMBIL.post { isiUlang() } }

    fun kembali() { if (antrean.kembali()) PENGAMBIL.post { isiUlang() }; if (antrean.habis) tutupPembaca() }

    /** Melepas belasan buffer 4K memakan waktu; jangan sampai menahan utas gambar. */
    private fun tutupPembaca() { PENUTUP.execute { pembaca.close() } }

    var ditutup = false
        private set

    /** Tutup setelah semua gambar yang masih dipakai dikembalikan. */
    fun tutup() {
        if (ditutup) return
        ditutup = true
        pompa.lepas(this)
        pembaca.setOnImageAvailableListener(null, null)
        antrean.tutup()
        if (antrean.habis) tutupPembaca()
    }

    private companion object {
        val PENUTUP: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "penutup").apply { isDaemon = true } }
        val PENGAMBIL by lazy { Handler(HandlerThread("pengambil", Process.THREAD_PRIORITY_AUDIO).apply { start() }.looper) }
    }
}

/** Gambar yang sudah tidak dipakai, menunggu GPU selesai membacanya sebelum dikembalikan ke kamera. */
class Pengembalian {
    private val baru = ArrayList<GambarKamera>()
    private val antre = ArrayDeque<Pair<Long, List<GambarKamera>>>()

    fun lepas(g: GambarKamera) { if (--g.pemakai == 0) baru += g }

    /** Panggil setelah semua perintah gambar untuk satu bingkai dikirim. */
    fun tandai() {
        if (baru.isEmpty()) return
        antre += GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0) to baru.toList()
        baru.clear()
        GLES30.glFlush()
    }

    /** Kembalikan yang sudah selesai. [tungguNs] > 0: tunggu yang paling lama lebih dulu. */
    fun kembalikan(tungguNs: Long = 0L) {
        var tunggu = tungguNs
        while (antre.isNotEmpty()) {
            val (pagar, gambar) = antre.first()
            val s = GLES30.glClientWaitSync(pagar, GLES30.GL_SYNC_FLUSH_COMMANDS_BIT, tunggu)
            if (s == GLES30.GL_TIMEOUT_EXPIRED) return
            tunggu = 0L
            GLES30.glDeleteSync(pagar)
            antre.removeFirst()
            for (g in gambar) { g.tutup(); g.asal.kembali() }
        }
    }
}
