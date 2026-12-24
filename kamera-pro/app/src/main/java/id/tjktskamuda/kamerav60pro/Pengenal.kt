package id.tjktskamuda.kamerav60pro

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicInteger

/** Inti pelacakan fokus dalam C++, lihat cpp/fokus.cpp. */
object Inti {
    const val L = 168
    const val T = 308
    init { System.loadLibrary("fokus") }
    external fun buat(): Long
    external fun hapus(f: Long)
    external fun ulang(f: Long)
    external fun mulaiKedalaman(f: Long)
    external fun terimaKedalaman(f: Long, d: ByteBuffer, lebar: Int, tinggi: Int, sudut: Int)
    external fun pilih(f: Long, x: Float, y: Float)
    external fun otomatis(f: Long)
    external fun bingkai(f: Long, rgba: ByteBuffer, orang: ByteBuffer?, sisi: Int, sudut: Int, dt: Float, keluar: ByteBuffer)
    external fun keadaan(f: Long, k: FloatArray)
    /** Bagian gambar yang ditempati orang menurut topeng terakhir. */
    external fun luasOrang(f: Long): Float
    external fun masukanOrang(rgba: ByteBuffer, sisi: Int, sudut: Int, keluar: ByteBuffer)
    external fun masukanKedalaman(rgba: ByteBuffer, lebar: Int, tinggi: Int, sudut: Int, keluar: ByteBuffer)
}

private fun buffer(n: Int): ByteBuffer = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder())

/**
 * Menentukan bagian mana yang tajam dan seberapa blur sisanya.
 *
 * Dua model bekerja sama. Model kedalaman memahami orang, hewan, dan benda apa pun, tetapi butuh beberapa
 * bingkai untuk selesai. Model orang ringan dan berjalan pada setiap bingkai, sehingga siluet orang selalu
 * tepat waktu. [Inti] menggabungkan keduanya dan menggeser peta kedalaman mengikuti gerakan.
 */
class Pengenal(private val ctx: Context) {
    /** Satu bingkai yang sedang dianalisis. */
    class Bingkai {
        val rgba: ByteBuffer = buffer(Inti.L * Inti.T * 4)
        val peta: ByteBuffer = buffer(Inti.L * Inti.T * 2)
    }

    class Keadaan(val siap: Boolean, val memilih: Boolean, val orang: Boolean, val x: Float, val y: Float)

    private val utas = HandlerThread("sinematik", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val h = Handler(utas.looper)
    private val utasDalam = HandlerThread("kedalaman", Process.THREAD_PRIORITY_DEFAULT + 3 * Process.THREAD_PRIORITY_LESS_FAVORABLE).apply { start() }
    private val hDalam = Handler(utasDalam.looper)

    // Hanya disentuh dari utas "sinematik"
    private var inti = 0L
    private var alatOrang: Interpreter? = null
    private var orangGagal = false
    private val masukOrang = buffer(SISI * SISI * 3 * 4)
    private val keluarOrang = buffer(SISI * SISI * 4)
    private var bingkaiKe = 0
    private var tanpaOrang = 0
    private val menunggu = AtomicInteger()
    private var petaAkhir: ByteBuffer? = null
    private var rataMs = 0f
    private val k = FloatArray(5)
    private var generasi = 0

    // Kedalaman
    private class Hasil(val d: ByteBuffer, val l: Int, val t: Int, val sudut: Int, val generasi: Int)
    private val lingkungan by lazy { OrtEnvironment.getEnvironment() }
    private var sesi: OrtSession? = null
    private var model: MappedByteBuffer? = null
    private var ukuran = 1
    private var rataDalam = 0f
    private val masukDalam = buffer(3 * UKURAN[0].first * UKURAN[0].second * 4)
    @Volatile private var dalamSibuk = false
    @Volatile private var dalamGagal = false
    @Volatile private var hasilDalam: Hasil? = null
    private var mulaiDalam = 0L

    @Volatile var gagal = false
        private set
    @Volatile var keadaan = Keadaan(false, false, false, 0.5f, 0.5f)
        private set

    private fun aset(nama: String): MappedByteBuffer = ctx.assets.openFd(nama).use { f ->
        f.createInputStream().channel.use { it.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.declaredLength) }
    }

    fun siapkan() {
        h.post { buka() }
        hDalam.post { bukaDalam() }
    }

    private fun buka(): Boolean {
        if (inti == 0L && !gagal) try { inti = Inti.buat() } catch (e: Throwable) { Log.e(TAG, "Inti Sinematik", e); gagal = true }
        if (alatOrang == null && !orangGagal) try {
            alatOrang = Interpreter(aset("orang.tflite"), Interpreter.Options().setNumThreads(2))
        } catch (e: Throwable) { Log.e(TAG, "Pengenal orang", e); orangGagal = true }
        return inti != 0L
    }

    private fun bukaDalam(): OrtSession? {
        if (sesi == null && !dalamGagal) try {
            val m = aset("kedalaman.onnx").also { model = it }
            sesi = lingkungan.createSession(m, OrtSession.SessionOptions().apply {
                // Model ini boleh terlambat, penggambarannya tidak. Utas-utasnya mewarisi prioritas rendah dari utas ini, dan tidak
                // berputar menunggu kerjaan: itu menghabiskan inti prosesor yang dibutuhkan setiap bingkai.
                setIntraOpNumThreads(3)
                addConfigEntry("session.intra_op.allow_spinning", "0")
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            })
        } catch (e: Throwable) { Log.e(TAG, "Model kedalaman", e); dalamGagal = true }
        return sesi
    }

    /** Lupakan adegan sebelumnya, dipakai saat mode dibuka atau kamera dibalik. */
    fun ulang() {
        h.post {
            generasi++
            hasilDalam = null
            if (inti != 0L) Inti.ulang(inti)
            keadaan = Keadaan(false, false, false, 0.5f, 0.5f)
        }
    }

    /** Fokus ke titik (0..1 dari kiri atas) dan ikuti objeknya. */
    fun pilih(x: Float, y: Float) { h.post { if (inti != 0L) { Inti.pilih(inti, x, y); baca() } } }
    fun otomatis() { h.post { if (inti != 0L) { Inti.otomatis(inti); baca() } } }

    private fun baca() {
        Inti.keadaan(inti, k)
        keadaan = Keadaan(k[0] > 0, k[1] > 0, k[2] > 0, k[3], k[4])
    }

    /**
     * Analisis satu bingkai; [selesai] dipanggil setelah [Bingkai.peta] terisi, urut menurut panggilannya. [sudut] = kemiringan HP.
     * [ada] = false bila gambar kecilnya tidak pernah sampai; petanya disamakan dengan bingkai sebelumnya.
     */
    fun olah(b: Bingkai, sudut: Int, dt: Float, ada: Boolean, selesai: () -> Unit) {
        menunggu.incrementAndGet()
        h.post {
            val sisa = menunggu.decrementAndGet()
            try {
                if (!ada) samakan(b) else if (buka()) proses(b, sudut, dt, sisa) else kosongkan(b)
                petaAkhir = b.peta
            } catch (e: Exception) {
                Log.w(TAG, "Analisis Sinematik", e)
                kosongkan(b)
            }
            selesai()
        }
    }

    private fun samakan(b: Bingkai) { val p = petaAkhir ?: return kosongkan(b); if (p !== b.peta) for (i in 0 until b.peta.capacity()) b.peta.put(i, p.get(i)) }

    private fun kosongkan(b: Bingkai) { for (i in 0 until Inti.L * Inti.T) { b.peta.put(2 * i, 128.toByte()); b.peta.put(2 * i + 1, 0) } }

    private fun proses(b: Bingkai, sudut: Int, dt: Float, sisa: Int) {
        val mulai = SystemClock.elapsedRealtimeNanos()
        bingkaiKe++
        // Topeng orang tidak selalu perlu dihitung: di antaranya ia digeser mengikuti gerakan. Selama tidak ada orang cukup sesekali,
        // dan bila bingkai lain sudah mengantre yang ini tidak boleh menahannya.
        val perlu = if (tanpaOrang > 10) bingkaiKe % 4 == 0 else rataMs < 20f || bingkaiKe % 2 == 0
        val orang = alatOrang?.takeIf { perlu && sisa < 2 }?.let { a ->
            Inti.masukanOrang(b.rgba, SISI, sudut, masukOrang)
            masukOrang.rewind()
            keluarOrang.rewind()
            a.run(masukOrang, keluarOrang)
            keluarOrang
        }
        Inti.bingkai(inti, b.rgba, orang, SISI, sudut, dt, b.peta)
        if (orang != null) tanpaOrang = if (Inti.luasOrang(inti) < 0.004f) tanpaOrang + 1 else 0
        rataMs += ((SystemClock.elapsedRealtimeNanos() - mulai) / 1e6f - rataMs) * 0.1f

        hasilDalam?.let { r ->
            hasilDalam = null
            if (r.generasi == generasi) Inti.terimaKedalaman(inti, r.d, r.l, r.t, r.sudut)
            dalamSibuk = false
        }
        val kini = SystemClock.elapsedRealtime()
        if (dalamGagal) {
            // Tanpa model kedalaman, siluet orang dipakai sebagai pengganti: orang dekat, sisanya jauh.
            if (orang != null) { Inti.mulaiKedalaman(inti); Inti.terimaKedalaman(inti, orang, SISI, SISI, sudut) }
        } else if (!dalamSibuk && kini - mulaiDalam >= maxOf(100f, rataDalam * 1.35f)) {
            dalamSibuk = true
            mulaiDalam = kini
            val (sisiPendek, sisiPanjang) = UKURAN[ukuran]
            val l = if (sudut % 180 == 0) sisiPendek else sisiPanjang
            val t = if (sudut % 180 == 0) sisiPanjang else sisiPendek
            Inti.masukanKedalaman(b.rgba, l, t, sudut, masukDalam)
            Inti.mulaiKedalaman(inti)
            val g = generasi
            hDalam.post { hitungDalam(l, t, sudut, g) }
        }
        baca()
    }

    private fun hitungDalam(l: Int, t: Int, sudut: Int, g: Int) {
        val s = bukaDalam()
        if (s == null) { dalamSibuk = false; return }
        try {
            val mulai = SystemClock.elapsedRealtimeNanos()
            masukDalam.rewind()
            OnnxTensor.createTensor(lingkungan, masukDalam.asFloatBuffer().apply { limit(3 * l * t) }, longArrayOf(1, 3, t.toLong(), l.toLong())).use { x ->
                s.run(mapOf(s.inputNames.first() to x)).use { r ->
                    val y = r[0] as OnnxTensor
                    val d = buffer(l * t * 4)
                    d.asFloatBuffer().put(y.floatBuffer)
                    hasilDalam = Hasil(d, l, t, sudut, g)
                }
            }
            val ms = (SystemClock.elapsedRealtimeNanos() - mulai) / 1e6f
            rataDalam = if (rataDalam == 0f) ms else rataDalam + (ms - rataDalam) * 0.15f
            sesuaikanUkuran()
        } catch (e: Exception) {
            Log.e(TAG, "Menghitung kedalaman", e)
            dalamGagal = true
            dalamSibuk = false
        }
    }

    private var sejakUbah = 0

    /** HP yang cepat memakai peta lebih rinci, HP yang panas atau lambat memakai yang lebih ringan. */
    private fun sesuaikanUkuran() {
        if (++sejakUbah < 12) return
        val baru = when {
            rataDalam < 45f && ukuran > 0 -> ukuran - 1
            rataDalam > 130f && ukuran < UKURAN.lastIndex -> ukuran + 1
            else -> return
        }
        Log.i(TAG, "Kedalaman ${rataDalam.toInt()} ms, ukuran ${UKURAN[baru]}")
        ukuran = baru
        rataDalam = 0f
        sejakUbah = 0
    }

    val catatan get() = "analisis ${rataMs.toInt()} ms, kedalaman ${rataDalam.toInt()} ms (${UKURAN[ukuran].first} x ${UKURAN[ukuran].second})"

    fun tutup() {
        h.post { alatOrang?.close(); alatOrang = null; if (inti != 0L) Inti.hapus(inti); inti = 0L; gagal = true }
        hDalam.post { sesi?.close(); sesi = null; dalamGagal = true }
        utas.quitSafely()
        utasDalam.quitSafely()
    }

    private companion object {
        const val TAG = "KameraPro"
        const val SISI = 256
        /** Ukuran masukan model kedalaman (sisi pendek, sisi panjang), kelipatan 14. */
        val UKURAN = listOf(224 to 392, 168 to 308, 140 to 252)
    }
}
