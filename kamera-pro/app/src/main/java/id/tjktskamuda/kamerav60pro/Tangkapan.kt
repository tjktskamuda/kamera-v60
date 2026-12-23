package id.tjktskamuda.kamerav60pro

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.util.Log
import android.view.Surface
import java.time.Duration

/** Lihat cpp/gambar.cpp. */
object IntiGambar {
    init { System.loadLibrary("fokus") }
    external fun pasang(buffer: HardwareBuffer, tekstur: Int): Long
    external fun lepas(gambar: Long)
}

/** GPU menolak memakai buffer kamera secara langsung. */
class TanpaSalinGagal : RuntimeException("Buffer kamera ditolak GPU")

/**
 * Satu gambar kamera yang ditahan di memori aslinya. Selama [pemakai] belum nol, kamera tidak boleh menimpanya.
 * Hanya dipakai dari utas GPU.
 */
class GambarKamera(val asal: Penampung, private val image: Image, val tekstur: Int, private val egl: Long) {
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
 * Antrean gambar dari satu lensa. Berbeda dengan SurfaceTexture, beberapa gambar bisa ditahan sekaligus, sehingga
 * penstabil bisa menunda rekaman tanpa menyalin tiap bingkai 4K.
 */
class Penampung(lebar: Int, tinggi: Int, val maks: Int, untukVideo: Boolean, h: Handler, masuk: () -> Unit) {
    // Ditandai juga untuk perekam, sebagian HP menjalankan kameranya dengan jalur video, bukan jalur pratinjau
    private val pembaca = ImageReader.newInstance(lebar, tinggi, ImageFormat.PRIVATE, maks,
        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or if (untukVideo) HardwareBuffer.USAGE_VIDEO_ENCODE else 0L)
        .apply { setOnImageAvailableListener({ masuk() }, h) }
    val surface: Surface get() = pembaca.surface
    private var berikut: Image? = null
    private var ditahan = 0
    private var selesai = false

    /** Banyaknya gambar yang sedang dipegang aplikasi. */
    val dipegang get() = ditahan + if (berikut != null) 1 else 0
    val penuh get() = ditahan + (if (berikut != null) 1 else 0) >= maks

    private fun terima(): Image? = if (penuh) null else try { pembaca.acquireNextImage() } catch (e: IllegalStateException) { null }

    /** Sudah ada gambar lain yang menunggu, artinya pekerjaan tertinggal dari kamera. */
    fun menunggu(): Boolean {
        if (berikut == null && !selesai) berikut = terima()
        return berikut != null
    }

    /** Gambar berikutnya menurut urutan datang, atau null bila belum ada. */
    fun ambil(): GambarKamera? {
        if (selesai) return null
        val i = berikut ?: terima() ?: return null
        berikut = null
        if (Build.VERSION.SDK_INT >= 33) try { i.fence.use { it.await(Duration.ofMillis(60)) } } catch (e: Exception) { Log.w("KameraPro", "Pagar kamera", e) }
        val t = teksturKamera()
        val egl = i.hardwareBuffer?.use { IntiGambar.pasang(it, t) } ?: 0L
        if (egl == 0L) {
            GLES30.glDeleteTextures(1, intArrayOf(t), 0)
            i.close()
            throw TanpaSalinGagal()
        }
        ditahan++
        return GambarKamera(this, i, t, egl)
    }

    fun kosongkan() { if (!selesai) pembaca.discardFreeBuffers() }

    /** Gambar yang datang tidak dibutuhkan lagi. */
    fun buang() { while (!selesai) { berikut?.close(); berikut = null; berikut = terima() ?: return } }

    fun kembali() { ditahan--; if (selesai && ditahan == 0) tutupPembaca() }

    /** Melepas belasan buffer 4K memakan waktu; jangan sampai menahan utas gambar. */
    private fun tutupPembaca() { PENUTUP.execute { pembaca.close() } }

    /** Tutup setelah semua gambar yang masih dipakai dikembalikan. */
    fun tutup() {
        if (selesai) return
        selesai = true
        pembaca.setOnImageAvailableListener(null, null)
        berikut?.close()
        berikut = null
        if (ditahan == 0) tutupPembaca()
    }

    private companion object {
        val PENUTUP: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "penutup").apply { isDaemon = true } }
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
