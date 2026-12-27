package id.tjktskamuda.kamerav60pro

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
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
    /** Zoom yang tampil pada bingkai berikutnya, supaya peta tiap zoom bisa diingat. */
    external fun zoom(f: Long, z: Float)
    /** Zoom terlebar telefoto (0 = tidak ada), supaya tempat fokusnya sudah dicari sebelum ia tampil. */
    external fun tele(f: Long, z: Float)
    external fun mulaiKedalaman(f: Long)
    external fun terimaKedalaman(f: Long, d: ByteBuffer, lebar: Int, tinggi: Int, sudut: Int)
    external fun pilih(f: Long, x: Float, y: Float)
    external fun otomatis(f: Long)
    external fun bingkai(f: Long, rgba: ByteBuffer, orang: ByteBuffer?, sisi: Int, sudut: Int, dt: Float, keluar: ByteBuffer)
    external fun keadaan(f: Long, k: FloatArray)
    /** Topeng terakhir memang orang, bukan benda yang mirip. */
    external fun adaOrang(f: Long): Boolean
    external fun masukanOrang(rgba: ByteBuffer, sisi: Int, sudut: Int, keluar: ByteBuffer)
    external fun masukanKedalaman(rgba: ByteBuffer, lebar: Int, tinggi: Int, sudut: Int, keluar: ByteBuffer)
}

/** Selisih letak isi dua lensa bagian demi bagian, lihat cpp/lengkung.cpp dan [Lengkung]. */
object IntiLengkung {
    init { System.loadLibrary("fokus") }
    /** [lebar], [sempit] = dua cuplikan seluas [Cuplikan]. [keluar] = geseran tiap titik kisi, [mirip] = kemiripannya tanpa dan dengan itu. */
    external fun hitung(lebar: ByteBuffer, sempit: ByteBuffer, x: Float, y: Float, skala: Float, keluar: FloatArray, mirip: FloatArray)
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
        /** Petak untuk [Ketajaman]; [adaPetak] = sudah terisi untuk bingkai ini. */
        val petak: ByteBuffer = buffer(Ketajaman.L * Ketajaman.T * 4)
        @Volatile var adaPetak = false
        /** Letak objek yang dipilih pengguna pada bingkai ini (0..1 dari kiri atas), untuk tandanya di layar; negatif = tidak ada. */
        @Volatile var tandaX = -1f
        @Volatile var tandaY = -1f
    }

    class Keadaan(val siap: Boolean, val memilih: Boolean, val orang: Boolean, val x: Float, val y: Float,
                  /** Bagian objeknya yang polanya paling jelas, tempat lensanya sebaiknya berfokus. */ val bidikX: Float = 0.5f, val bidikY: Float = 0.48f,
                  /** Sama, tetapi untuk telefoto: selalu di dalam pandangannya, juga selagi yang tampil masih lensa lain. */ val teleX: Float = 0.5f, val teleY: Float = 0.48f,
                  /** Nomor benda yang sedang dipegang fokusnya. Berubah bila bendanya berganti, 0 = belum yakin atau orang. */ val objek: Int = 0,
                  /** Bagian gambar yang belum pernah dilihat model kedalaman. */ val asing: Float = 0f)

    /** [Ketajaman] pada satu bingkai; [nomor] bertambah tiap kali diukur. */
    class Tajam(val objek: Float, val latar: Float, val nomor: Long)
    @Volatile var tajam = Tajam(-1f, -1f, 0)
        private set
    private val ketajaman = Ketajaman()

    private val utas = HandlerThread("sinematik", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val h = Handler(utas.looper)
    // Prioritasnya diwarisi utas-utas milik modelnya. Lebih rendah daripada yang lain, supaya kamera Android yang juga memakai inti prosesor
    // ini tidak menunggu: selama model berjalan, telefoto V60 kehilangan gambar lima kali lebih sering (log 7.6). Mulai 10,
    // Android memindahkannya ke inti kecil.
    private val utasDalam = HandlerThread("kedalaman", Process.THREAD_PRIORITY_DEFAULT + 8).apply { start() }
    private val hDalam = Handler(utasDalam.looper)
    private val utasOrang = HandlerThread("orang", Process.THREAD_PRIORITY_DEFAULT).apply { start() }
    private val hOrang = Handler(utasOrang.looper)

    // Hanya disentuh dari utas "sinematik"
    private var inti = 0L
    private var alatOrang: Interpreter? = null
    private var orangGagal = false
    private val masukOrang = buffer(SISI * SISI * 3 * 4)
    private val keluarOrang = buffer(SISI * SISI * 4)
    private var bingkaiKe = 0
    private var orangLalu = 0
    /** Selama tidak ada orang, makin lama makin jarang dicari: sekali mencari di V60 menghabiskan sampai 100 ms di dua inti prosesor. */
    private var jarakCari = CARI_ORANG
    /** Sedang dihitung di [hOrang]; selama itu masukan, keluaran, dan modelnya tidak boleh disentuh utas ini. */
    private var orangSibuk = false
    private var orangGenerasi = 0
    @Volatile private var orangSiap = false
    private val menunggu = AtomicInteger()
    private var petaAkhir: ByteBuffer? = null
    /** Tujuan catatan per detik, diisi [MesinGambar]. */
    @Volatile var catat: (String) -> Unit = {}
    /** Zoom terlebar telefoto di HP ini, 0 = tidak ada. */
    @Volatile var zoomTele = 0f
    /**
     * Sampai kapan peta jarak berikutnya ditunda (jam HP). Selama lensa berganti prosesornya dibutuhkan untuk mencocokkan lensa baru, dan
     * peta terakhir masih berlaku: isinya mengikuti gerakan dan zoom.
     */
    @Volatile var tunda = 0L
    private val intiAnalisis = CatatanInti()
    private val intiDalam = CatatanInti()
    private val rincianAnalisis = Rincian(70, System::nanoTime, Debug::threadCpuTimeNanos) { catat("analisis: ${intiAnalisis.pada(it)}, sampai ${sampaiMs.toInt()} ms") }
    private val rincianDalam = Rincian(700, System::nanoTime, Debug::threadCpuTimeNanos) { catat("kedalaman: ${intiDalam.pada(it)}") }
    /** Lamanya gambar kecil dalam perjalanan dari GPU. */
    private var sampaiMs = 0f
    private var utasDalamnya = IntArray(0)
    private var intiCepat = 0L
    private val penghindar = PenghindarInti()
    /** Bingkai yang gambar kecilnya tidak pernah sampai, untuk catatan rekaman. */
    @Volatile var tanpaPeta = 0
    private var rataMs = 0f
    private val k = FloatArray(12)
    private var generasi = 0

    // Kedalaman
    private class Hasil(val d: ByteBuffer, val l: Int, val t: Int, val sudut: Int, val generasi: Int)
    private val lingkungan by lazy { OrtEnvironment.getEnvironment() }
    private var sesi: OrtSession? = null
    private var model: MappedByteBuffer? = null
    private var ukuran = 1
    private val posisi = HashMap<Pair<Int, Int>, OnnxTensor>()
    private val pacuDalam = if (Build.VERSION.SDK_INT >= 31) Pemacu(ctx, 90_000_000L) else null
    private val pacuAnalisis = if (Build.VERSION.SDK_INT >= 31) Pemacu(ctx, 14_000_000L) else null
    private var rataDalam = 0f
    /** Lamanya peta yang rinci, lihat [petaRinci]. */
    private var rataRinci = 0f
    @Volatile private var lambatSejak = 0L
    /** Yang sedang atau terakhir dihitung adalah peta rinci. */
    @Volatile private var sedangRinci = false
    @Volatile private var usang = false
    private val masukDalam = buffer(3 * UKURAN[0].first * UKURAN[0].second * 4)
    @Volatile private var dalamSibuk = false
    @Volatile private var dalamGagal = false
    @Volatile private var hasilDalam: Hasil? = null
    /** Untuk menghentikan hitungan yang sedang berjalan; dijaga oleh [kunciHenti]. */
    private var pilihanJalan: OrtSession.RunOptions? = null
    private val kunciHenti = Any()
    @Volatile private var dihentikan = false
    @Volatile private var mulaiDalam = 0L
    /** Tingkat panas HP menurut Android, dan sejak kapan zoomnya tidak berubah; lihat [jedaKedalaman]. */
    @Volatile private var panas = 0
    private var mendengar = false
    private var zoomTenang = 0f
    private var sejakTenang = 0L
    private val daya = ctx.getSystemService(PowerManager::class.java)
    private val pendengarPanas = PowerManager.OnThermalStatusChangedListener { if (it != panas) { panas = it; catat("panas HP $it") } }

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
        if (!mendengar) try { mendengar = true; daya?.addThermalStatusListener({ hDalam.post(it) }, pendengarPanas) } catch (e: RuntimeException) { Log.w(TAG, "Panas HP", e) }
    }

    private fun buka(): Boolean {
        // Diulang sesekali: Android menghapusnya saat aplikasi sempat berpindah ke belakang. Utas milik model mewarisinya saat dibuat.
        if (bingkaiKe % 60 == 0 && penghindar.hindari == 0L) intiCepat = tempatkan(null)
        if (inti == 0L && !gagal) try { inti = Inti.buat(); if (Build.VERSION.SDK_INT >= 31) pacuAnalisis?.mulai() } catch (e: Throwable) { Log.e(TAG, "Inti Sinematik", e); gagal = true }
        if (alatOrang == null && !orangGagal) try {
            alatOrang = Interpreter(aset("orang.tflite"), Interpreter.Options().setNumThreads(2))
        } catch (e: Throwable) { Log.e(TAG, "Pengenal orang", e); orangGagal = true }
        return inti != 0L
    }

    private fun bukaDalam(): OrtSession? {
        if (sesi == null && !dalamGagal) try {
            val m = aset("kedalaman.onnx").also { model = it }
            sisihkan(null)
            val dulu = utasKini()
            sesi = lingkungan.createSession(m, OrtSession.SessionOptions().apply {
                // Utas ketiga hanya mempercepatnya sedikit (di V60 rata-rata 1,6 inti yang terpakai), tetapi menyisakan satu inti saja untuk kamera
                setIntraOpNumThreads(2)
                // Utas yang berputar menunggu kerjaan menghabiskan inti prosesor yang dibutuhkan setiap bingkai. Tetapi utas yang sering
                // tidur dianggap ringan oleh Android dan ditaruh di inti yang kecil: di V60 model ini jadi 441 ms. Karena itu ia hanya
                // boleh tidur bila Android bisa diberi tahu lewat [pacuDalam] bahwa pekerjaannya berat.
                addConfigEntry("session.intra_op.allow_spinning", if (pacuDalam?.bisa == true) "0" else "1")
                addConfigEntry("session.force_spinning_stop", "1")
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            })
            utasDalamnya = ((utasKini() - dulu) + Process.myTid()).toIntArray()
            if (Build.VERSION.SDK_INT >= 31) pacuDalam?.mulai(utasDalamnya)
        } catch (e: Throwable) { Log.e(TAG, "Model kedalaman", e); dalamGagal = true }
        return sesi
    }

    private fun tempatkan(utas: IntArray?): Long = try { Prosesor.tempatkan(utas, true) } catch (e: Throwable) { Log.w(TAG, "Inti cepat", e); 0L }
    private fun sisihkan(utas: IntArray?) { try { Prosesor.sisihkan(utas) } catch (e: Throwable) { Log.w(TAG, "Inti untuk hitungan panjang", e) } }
    private fun utasKini(): Set<Int> = File("/proc/self/task").list().orEmpty().mapNotNull { it.toIntOrNull() }.toSet()

    /** Peta posisi untuk ukuran masukan [l] x [t]. Hanya bergantung pada ukurannya, jadi cukup dihitung sekali. */
    private fun posisi(l: Int, t: Int): OnnxTensor = posisi.getOrPut(l to t) {
        val isi = ctx.assets.open("posisi.onnx").use { it.readBytes() }
        lingkungan.createSession(isi).use { s ->
            OnnxTensor.createTensor(lingkungan, LongBuffer.wrap(longArrayOf(1, 384, (t / 14).toLong(), (l / 14).toLong())), longArrayOf(4)).use { u ->
                s.run(mapOf("ukuran" to u)).use { r ->
                    val y = r[0] as OnnxTensor
                    val d = buffer(y.floatBuffer.remaining() * 4)
                    d.asFloatBuffer().put(y.floatBuffer)
                    OnnxTensor.createTensor(lingkungan, d.asFloatBuffer(), y.info.shape)
                }
            }
        }
    }

    /** Lupakan adegan sebelumnya, dipakai saat mode dibuka atau kamera dibalik. */
    fun ulang() {
        h.post {
            generasi++
            jarakCari = CARI_ORANG; orangLalu = bingkaiKe - CARI_ORANG // langsung dicari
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
        keadaan = Keadaan(k[0] > 0, k[1] > 0, k[2] > 0, k[3], k[4], k[5], k[6], k[7], k[8], k[11].toInt(), k[10])
    }

    /**
     * Analisis satu bingkai; [selesai] dipanggil setelah [Bingkai.peta] terisi, urut menurut panggilannya. [sudut] = kemiringan HP.
     * [zoom] = zoom yang tampil. [ada] = false bila gambar kecilnya tidak pernah sampai; petanya disamakan dengan bingkai sebelumnya.
     */
    fun olah(b: Bingkai, sudut: Int, dt: Float, zoom: Float, ada: Boolean, dikirim: Long, selesai: () -> Unit) {
        val sampai = (System.nanoTime() - dikirim) / 1e6f
        menunggu.incrementAndGet()
        h.post {
            val sisa = menunggu.decrementAndGet()
            sampaiMs += (sampai - sampaiMs) * 0.1f
            rincianAnalisis.mulai()
            try {
                if (!ada) { samakan(b); tanpaPeta++ } else if (buka()) { Inti.zoom(inti, zoom); Inti.tele(inti, zoomTele); amatiZoom(zoom); proses(b, sudut, dt, sisa) } else kosongkan(b)
                petaAkhir = b.peta
                keadaan.let { b.tandaX = if (it.memilih) it.x else -1f; b.tandaY = it.y }
                if (ada && b.adaPetak) { ketajaman.ukur(b.petak, b.peta, Inti.L, Inti.T, k[5], k[6]); tajam = Tajam(ketajaman.objek, ketajaman.latar, tajam.nomor + 1) }
            } catch (e: Exception) {
                Log.w(TAG, "Analisis Sinematik", e)
                kosongkan(b)
            }
            intiAnalisis.tandai()
            rincianAnalisis.selesai(sisa)
            selesai()
        }
    }

    private fun amatiZoom(z: Float) {
        val kini = SystemClock.elapsedRealtime()
        if (kini < tunda || kotlin.math.abs(z / zoomTenang - 1) > 0.02f) { zoomTenang = z; sejakTenang = kini }
    }

    private fun samakan(b: Bingkai) { val p = petaAkhir ?: return kosongkan(b); if (p !== b.peta) for (i in 0 until b.peta.capacity()) b.peta.put(i, p.get(i)) }

    private fun kosongkan(b: Bingkai) { for (i in 0 until Inti.L * Inti.T) { b.peta.put(2 * i, 128.toByte()); b.peta.put(2 * i + 1, 0) } }

    /**
     * Topeng orang untuk bingkai ini, atau null bila tidak dihitung; di antaranya ia digeser mengikuti gerakan. Selama belum ada orang
     * cukup dicari sesekali di utas lain: di V60 sekali hitung bisa 100 ms, dan semua bingkai berikutnya ikut tertahan.
     */
    private fun topengOrang(b: Bingkai, sudut: Int, sisa: Int): ByteBuffer? {
        val a = alatOrang ?: return null
        if (orangSibuk) {
            if (!orangSiap) return null
            orangSibuk = false
            orangSiap = false
            jarakCari = if (k[9] > 0f) CARI_ORANG else minOf(JARANG_CARI, jarakCari + 4)
            return keluarOrang.takeIf { orangGenerasi == generasi }
        }
        val jarak = bingkaiKe - orangLalu
        val ada = Inti.adaOrang(inti)
        // Ada yang mirip orang, tetapi bukan itu yang difokuskan: topengnya tidak dipakai, jadi cukup diperiksa sesekali. Di video 7.7
        // mikrofon berbusa dikira orang selama 30 detik, dan memeriksanya tiap bingkai menghabiskan seperempat inti prosesor.
        if (ada && k[2] == 0f && k[11] > 0f && jarak < TANPA_FOKUS) return null
        // Kalau HP kewalahan, selang satu bingkai; dan bila bingkai lain sudah mengantre, yang ini tidak boleh menahannya
        if (if (ada) (rataMs >= 20f && jarak < 2) || (sisa >= 2 && jarak < 4) else jarak < (if (k[9] > 0f) CARI_ORANG else jarakCari) || SystemClock.elapsedRealtime() < tunda) return null
        orangLalu = bingkaiKe
        fun hitung(): ByteBuffer { masukOrang.rewind(); keluarOrang.rewind(); a.run(masukOrang, keluarOrang); return keluarOrang }
        if (ada) return rincianAnalisis.ukur("orang") { Inti.masukanOrang(b.rgba, SISI, sudut, masukOrang); hitung() }
        rincianAnalisis.ukur("cari orang") { Inti.masukanOrang(b.rgba, SISI, sudut, masukOrang) }
        orangSibuk = true
        orangGenerasi = generasi
        hOrang.post { try { sisihkan(null); hitung(); orangSiap = true } catch (e: Exception) { Log.w(TAG, "Mencari orang", e) } }
        return null
    }

    private fun proses(b: Bingkai, sudut: Int, dt: Float, sisa: Int) {
        val mulai = SystemClock.elapsedRealtimeNanos()
        bingkaiKe++
        val orang = topengOrang(b, sudut, sisa)
        val jam = System.nanoTime(); val kerja = Debug.threadCpuTimeNanos()
        rincianAnalisis.ukur("lacak") { Inti.bingkai(inti, b.rgba, orang, SISI, sudut, dt, b.peta) }
        if (intiCepat != 0L) hindariYangPenuh((System.nanoTime() - jam - (Debug.threadCpuTimeNanos() - kerja)) / 1e6f)
        val ns = SystemClock.elapsedRealtimeNanos() - mulai
        if (Build.VERSION.SDK_INT >= 31) pacuAnalisis?.lapor(ns)
        rataMs += (ns / 1e6f - rataMs) * 0.1f

        hasilDalam?.let { r ->
            hasilDalam = null
            if (r.generasi == generasi) Inti.terimaKedalaman(inti, r.d, r.l, r.t, r.sudut)
            dalamSibuk = false
        }
        val kini = SystemClock.elapsedRealtime()
        // HP sudah diarahkan ke tempat lain: peta rinci dari pemandangan lama tidak berguna lagi, dan yang baru harus segera dihitung
        if (dalamSibuk && sedangRinci && !usang && k[10] > 0.35f && kini - mulaiDalam in 60..(rataRinci * 0.7f).toLong()) { usang = true; hentikanKedalaman() }
        if (dalamGagal) {
            // Tanpa model kedalaman, siluet orang dipakai sebagai pengganti: orang dekat, sisanya jauh.
            if (orang != null) { Inti.mulaiKedalaman(inti); Inti.terimaKedalaman(inti, orang, SISI, SISI, sudut) }
        } else if (!dalamSibuk && sisa < 3 && (kini >= tunda || kini - mulaiDalam > 1500)) {
            val rinci = ukuran > 0 && kini - lambatSejak > 20_000 && petaRinci(k[11] > 0f, k[10], kini - sejakTenang)
            // Peta yang rinci berlaku lebih lama; begitu bendanya lepas atau pemandangannya berganti, jaraknya kembali rapat
            if (kini - mulaiDalam < if (rinci && sedangRinci) jedaRinci(rataRinci) else jedaKedalaman(rataDalam, panas, kini - sejakTenang, k[10])) return baca()
            dalamSibuk = true
            mulaiDalam = kini
            sedangRinci = rinci
            usang = false
            val u = if (rinci) 0 else ukuran
            val (sisiPendek, sisiPanjang) = UKURAN[u]
            val l = if (sudut % 180 == 0) sisiPendek else sisiPanjang
            val t = if (sudut % 180 == 0) sisiPanjang else sisiPendek
            Inti.masukanKedalaman(b.rgba, l, t, sudut, masukDalam)
            Inti.mulaiKedalaman(inti)
            val g = generasi
            hDalam.post { hitungDalam(l, t, sudut, g, rinci) }
        }
        baca()
    }

    /**
     * Lensa mulai berganti: hentikan hitungan jarak yang telanjur berjalan. Ia memakai dua inti cepat, dan selagi kamera lain dibuka
     * lamanya menjadi hampir satu detik; selama itu layarnya tersendat sampai 148 ms (log 7.5). Peta yang ada tetap mengikuti gerakan.
     */
    fun hentikanKedalaman() = synchronized(kunciHenti) { pilihanJalan?.let { dihentikan = true; try { it.setTerminate(true) } catch (e: Exception) { Log.w(TAG, "Menghentikan kedalaman", e) } }; Unit }

    /** Untuk catatan rekaman: apakah modelnya sedang berjalan, dan sudah berapa lama. */
    fun saatIni(): String = (SystemClock.elapsedRealtime() - mulaiDalam).let { if (dalamSibuk) "berjalan $it ms" else "diam" }

    private fun hindariYangPenuh(tunggu: Float) {
        val di = Prosesor.kini()
        val hindari = penghindar.lapor(SystemClock.elapsedRealtime(), tunggu, di) ?: return
        if (hindari != 0L) catat("analisis menunggu %.0f ms di inti %d, pindah".format(java.util.Locale.ROOT, tunggu, di))
        try { Prosesor.hindari(hindari) } catch (e: Throwable) { Log.w(TAG, "Pindah inti", e) }
    }

    private fun hitungDalam(l: Int, t: Int, sudut: Int, g: Int, rinci: Boolean) {
        val s = bukaDalam()
        if (s == null) { dalamSibuk = false; return }
        val pilihan = OrtSession.RunOptions()
        synchronized(kunciHenti) { dihentikan = false; pilihanJalan = pilihan }
        try {
            if (utasDalamnya.isNotEmpty()) sisihkan(utasDalamnya)
            rincianDalam.mulai()
            val mulai = SystemClock.elapsedRealtimeNanos()
            masukDalam.rewind()
            OnnxTensor.createTensor(lingkungan, masukDalam.asFloatBuffer().apply { limit(3 * l * t) }, longArrayOf(1, 3, t.toLong(), l.toLong())).use { x ->
                s.run(mapOf("image" to x, "posisi" to posisi(l, t)), pilihan).use { r ->
                    val y = r[0] as OnnxTensor
                    val d = buffer(l * t * 4)
                    d.asFloatBuffer().put(y.floatBuffer)
                    hasilDalam = Hasil(d, l, t, sudut, g)
                }
            }
            val ns = SystemClock.elapsedRealtimeNanos() - mulai
            val ms = ns / 1e6f
            intiDalam.tandai()
            rincianDalam.selesai(0)
            if (Build.VERSION.SDK_INT >= 31) pacuDalam?.lapor(ns)
            if (rinci) {
                rataRinci = if (rataRinci == 0f) ms else rataRinci + (ms - rataRinci) * 0.3f
                if (rataRinci > LAMBAT_RINCI) { catat("peta rinci ${rataRinci.toInt()} ms, sementara tidak dipakai"); lambatSejak = SystemClock.elapsedRealtime(); rataRinci = 0f }
            } else {
                rataDalam = if (rataDalam == 0f) ms else rataDalam + (ms - rataDalam) * 0.15f
                sesuaikanUkuran()
            }
        } catch (e: Exception) {
            if (dihentikan) {
                catat("kedalaman dihentikan, ${if (usang) "pemandangannya" else "lensa"} berganti")
                mulaiDalam = if (usang) 0L else SystemClock.elapsedRealtime()
            } else {
                Log.e(TAG, "Menghitung kedalaman", e)
                dalamGagal = true
            }
            dalamSibuk = false
        } finally {
            synchronized(kunciHenti) { pilihanJalan = null }
            pilihan.close()
        }
    }

    private var sejakUbah = 0

    /** HP yang cepat memakai peta lebih rinci, HP yang panas atau lambat memakai yang lebih ringan. */
    private fun sesuaikanUkuran() {
        if (++sejakUbah < 12) return
        val baru = ukuranKedalaman(rataDalam, ukuran)
        if (baru == ukuran) return
        Log.i(TAG, "Kedalaman ${rataDalam.toInt()} ms, ukuran ${UKURAN[baru]}")
        ukuran = baru
        rataDalam = 0f
        sejakUbah = 0
    }

    val catatan get() = "analisis ${rataMs.toInt()} ms, kedalaman ${rataDalam.toInt()} ms (${UKURAN[ukuran].first} x ${UKURAN[ukuran].second})${if (rataRinci > 0f) ", rinci ${rataRinci.toInt()} ms" else ""}, inti cepat ${if (intiCepat == 0L) "tidak ada" else (0..63).filter { intiCepat shr it and 1L == 1L }.joinToString(",")}" + (if (tanpaPeta > 0) ", $tanpaPeta tanpa peta baru" else "")

    fun tutup() {
        try { daya?.removeThermalStatusListener(pendengarPanas) } catch (e: RuntimeException) { Log.w(TAG, "Panas HP", e) }
        h.post {
            val a = alatOrang
            alatOrang = null
            hOrang.post { a?.close() } // mungkin sedang dipakai di sana
            utasOrang.quitSafely()
            if (inti != 0L) Inti.hapus(inti)
            inti = 0L
            gagal = true
        }
        hDalam.post { sesi?.close(); sesi = null; dalamGagal = true; posisi.values.forEach { it.close() }; posisi.clear(); if (Build.VERSION.SDK_INT >= 31) pacuDalam?.tutup() }
        utas.quitSafely()
        utasDalam.quitSafely()
    }

    private companion object {
        const val TAG = "KameraPro"
        const val SISI = 256
        /** Selang berapa bingkai orang dicari selama belum ada. */
        const val CARI_ORANG = 8
        /** Tiap 0,8 detik. */
        const val JARANG_CARI = 24
        /** Selang berapa bingkai orang yang tidak difokuskan diperiksa lagi. */
        const val TANPA_FOKUS = 6
        /** Hasil peta rinci yang lebih lama daripada ini (ms) sudah terlalu usang; terjadi bila HP sangat panas. */
        const val LAMBAT_RINCI = 1100f
        /** Ukuran masukan model kedalaman (sisi pendek, sisi panjang), kelipatan 14. */
        val UKURAN = listOf(224 to 392, 168 to 308, 140 to 252)
    }
}
