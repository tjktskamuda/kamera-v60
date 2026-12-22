package id.tjktskamuda.kamerav60pro

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Menerima gambar kamera di GPU, memberi filter, lalu mengirimnya ke layar dan ke perekam.
 * Karena perekam menerima gambar dari sini, lensa bisa diganti di tengah rekaman.
 */
class MesinGambar(private val bingkaiPertama: () -> Unit) {
    private val utas = HandlerThread("gambar", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val h = Handler(utas.looper)

    private lateinit var egl: Egl
    private lateinit var pelukis: Pelukis

    private class Masukan(val tekstur: Int, val st: SurfaceTexture, val surface: Surface, val rasio: Float) {
        var hidup = false
    }
    private class Keluaran(val egl: EGLSurface, val lebar: Int, val tinggi: Int, val cermin: Boolean = false)

    private var baru: Masukan? = null
    private var kini: Masukan? = null
    private var layar: Keluaran? = null
    private var perekam: Keluaran? = null
    private var waktuTerakhir = 0L
    private val matriks = FloatArray(16)
    private var kanvasKecil: KanvasBitmap? = null

    @Volatile var filter: Filter = DAFTAR_FILTER[0]
    @Volatile var kuat = 1f

    init {
        h.post {
            egl = Egl()
            pelukis = Pelukis(true)
        }
    }

    private fun tunggu(aksi: () -> Unit) {
        val selesai = CountDownLatch(1)
        h.post { try { aksi() } finally { selesai.countDown() } }
        selesai.await(3, TimeUnit.SECONDS)
    }

    // ---- Kamera ----

    /** Permukaan baru untuk kamera. Gambar lama tetap tampil sampai bingkai pertama yang baru datang. */
    fun masukan(lebar: Int, tinggi: Int): Surface {
        var hasil: Surface? = null
        tunggu {
            baru?.let(::hapus)
            val t = teksturKamera()
            val st = SurfaceTexture(t).apply { setDefaultBufferSize(lebar, tinggi) }
            val m = Masukan(t, st, Surface(st), tinggi.toFloat() / lebar)
            st.setOnFrameAvailableListener({ bingkai(m) }, h)
            baru = m
            hasil = m.surface
        }
        return checkNotNull(hasil)
    }

    private fun hapus(m: Masukan) {
        m.st.setOnFrameAvailableListener(null)
        m.surface.release()
        m.st.release()
        GLES30.glDeleteTextures(1, intArrayOf(m.tekstur), 0)
    }

    private fun bingkai(m: Masukan) {
        if (m !== baru && m !== kini) return
        egl.pakaiKosong()
        try { m.st.updateTexImage() } catch (e: RuntimeException) { return }
        if (m === baru) {
            kini?.let(::hapus)
            kini = m
            baru = null
        }
        if (m !== kini) return
        gambar(m)
        if (!m.hidup) { m.hidup = true; bingkaiPertama() }
    }

    private fun gambar(m: Masukan) {
        m.st.getTransformMatrix(matriks)
        val f = filter
        val k = kuat
        val w = (SystemClock.elapsedRealtime() % 9973) / 7.31f
        perekam?.let { p ->
            if (egl.pakai(p.egl)) {
                pelukis.gambar(m.tekstur, matriks, Arah.PEREKAM, p.lebar, p.tinggi,
                    potongan(m.rasio, p.tinggi.toFloat() / p.lebar), p.cermin, f, k, w)
                val ns = maxOf(waktuPerekam(m.st.timestamp), waktuTerakhir + 1000)
                waktuTerakhir = ns
                egl.waktu(p.egl, ns)
                egl.tampilkan(p.egl)
            }
        }
        layar?.let { l ->
            if (egl.pakai(l.egl)) {
                pelukis.gambar(m.tekstur, matriks, Arah.LAYAR, l.lebar, l.tinggi,
                    potongan(m.rasio, l.lebar.toFloat() / l.tinggi), false, f, k, w)
                egl.tampilkan(l.egl)
            }
        }
        egl.pakaiKosong()
    }

    /**
     * Perekam memakai jam CLOCK_MONOTONIC, sedangkan stempel waktu kamera bisa memakai BOOTTIME
     * (ikut berjalan saat HP tidur). Tanpa penyesuaian ini, video dan suara tidak sinkron.
     */
    private fun waktuPerekam(ts: Long): Long {
        val mono = System.nanoTime()
        val boot = SystemClock.elapsedRealtimeNanos()
        return if (abs(ts - boot) < abs(ts - mono)) ts - (boot - mono) else ts
    }

    // ---- Layar ----

    fun pasangLayar(s: Surface, lebar: Int, tinggi: Int) {
        h.post {
            layar?.let { egl.hapus(it.egl) }
            layar = try { egl.permukaan(s)?.let { Keluaran(it, lebar, tinggi) } } catch (e: RuntimeException) { null }
            kini?.takeIf { it.hidup }?.let(::gambar)
        }
    }

    fun lepasLayar() = tunggu {
        layar?.let { egl.hapus(it.egl) }
        layar = null
    }

    // ---- Perekam ----

    fun pasangPerekam(s: Surface, lebar: Int, tinggi: Int, cermin: Boolean) = tunggu {
        waktuTerakhir = 0
        perekam = egl.permukaan(s)?.let { Keluaran(it, lebar, tinggi, cermin) }
    }

    fun lepasPerekam() = tunggu {
        perekam?.let { egl.hapus(it.egl) }
        perekam = null
    }

    // ---- Contoh filter ----

    /** Gambar kamera saat ini dengan setiap filter, untuk deretan pilihan. */
    fun contohFilter(selesai: (List<Bitmap>) -> Unit) {
        h.post {
            val m = kini?.takeIf { it.hidup } ?: return@post
            egl.pakaiKosong()
            m.st.getTransformMatrix(matriks)
            val kanvas = kanvasKecil ?: KanvasBitmap(CONTOH_L, CONTOH_T).also { kanvasKecil = it }
            val potong = potongan(m.rasio, CONTOH_L.toFloat() / CONTOH_T)
            selesai(DAFTAR_FILTER.map { f ->
                kanvas.ambil { pelukis.gambar(m.tekstur, matriks, Arah.BITMAP, CONTOH_L, CONTOH_T, potong, false, f, 1f, 0f) }
            })
        }
    }

    fun tutup() {
        h.post {
            try {
                listOfNotNull(baru, kini).forEach(::hapus)
                layar?.let { egl.hapus(it.egl) }
                perekam?.let { egl.hapus(it.egl) }
                egl.tutup()
            } catch (e: RuntimeException) {
                Log.w("KameraPro", "Menutup GPU", e)
            }
        }
        utas.quitSafely()
    }

    private companion object {
        const val CONTOH_L = 132
        const val CONTOH_T = 176
    }
}
