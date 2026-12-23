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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp

/**
 * Menerima gambar kamera di GPU, memberi filter dan efek Sinematik, lalu mengirimnya ke layar dan perekam.
 *
 * Pergantian lensa: Android menutup lensa lama sebelum membuka yang baru, jadi ada jeda tanpa gambar.
 * Selama jeda itu gambar terakhir tetap di-zoom secara halus menuju lensa baru, lalu keduanya dilebur.
 * Karena layar dan perekam sama-sama digambar dari sini, video ikut mendapat peralihan yang sama.
 */
class MesinGambar(private val pengenal: Pengenal, private val gerak: Gerak, private val bingkaiPertama: () -> Unit) {
    private val utas = HandlerThread("gambar", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val h = Handler(utas.looper)

    private lateinit var egl: Egl
    private lateinit var pelukis: Pelukis
    private var sinema: Sinematik? = null
    /** GPU menolak efek Sinematik; gambar tetap tampil tanpa blur. */
    @Volatile var sinemaGagal = false
        private set
    private var kerjaMs = 0f
    private var kerjaIni = 0L
    private var jedaMs = 0f
    val catatan get() = "${if (jedaMs > 0) (1000 / jedaMs).toInt() else 0} bingkai/detik, gambar ${kerjaMs.toInt()} ms, mutu ${3 - (sinema?.mutu ?: 0)}/3"
    private var antreWaktu = 0L
    private var antreJam = 0L
    private var prosesLalu = 0L

    /** Sumber gambar satu lensa: [penampung] bila bingkainya ditahan tanpa disalin, selain itu [st]. */
    private class Masukan(var tekstur: Int, val st: SurfaceTexture?, val penampung: Penampung?, val surface: Surface, val rasio: Float, val dasar: Float, val menyatu: Boolean,
                          val lensa: String, val patokan: Boolean, val awal: Koreksi, val pandang: Pandangan) {
        /** Bingkai terakhir bila memakai [penampung]. */
        var gambar: GambarKamera? = null
        /** Stempel waktu bingkai terakhir dari kamera. */
        var stempel = 0L
        /** Awal pajanan bingkai terakhir menurut jam sensor gerak. */
        var waktu = 0L
        val matriks = FloatArray(16)
        var hidup = false
        var zoom = 1f
        var sejak = 0L
        /** Koreksi hasil pencocokan, dan yang sedang dipakai (menyusul perlahan). */
        var cocok = awal
        var koreksi = awal
        /** Zoom bingkai ini terhadap lensa utama. */
        val besar get() = dasar * zoom
    }
    /** @param cerminDepan sumbu untuk membalik gambar kamera depan, lihat [sumbuCermin]; 0 = tampil seperti cermin */
    private class Keluaran(val egl: EGLSurface, val lebar: Int, val tinggi: Int, val cerminDepan: Int = 0, val fps: Int = 30) {
        /** Gambar terakhir sebelum kamera depan dan belakang bertukar. */
        var kilas: Kilas? = null
        /** Saat gambar kamera berikutnya mulai tampil di keluaran ini, 0 = belum. */
        var lebur = 0L
        fun lepasKilas() { kilas?.hapus(); kilas = null; lebur = 0L }
    }

    private var baru: Masukan? = null  // menunggu bingkai pertama
    private var calon: Masukan? = null // sudah hidup, sedang dilebur masuk
    private var kini: Masukan? = null  // yang tampil
    private var pudar = 0f
    private var layar: Keluaran? = null
    private var perekam: Keluaran? = null
    private var kanvasKecil: KanvasBitmap? = null

    private var tampil = 1f
    private var lukisLalu = 0L
    private var kameraLalu = 0L
    private var detakTerjadwal = false
    private var waktuTerakhir = 0L
    private var jamTerakhir = 0L

    @Volatile private var tujuan = 1f
    @Volatile private var tau = 0.09f

    /** Pencahayaan lensa yang baru dibuka sudah stabil. */
    @Volatile var pajananSiap = false

    /** Jumlah bingkai yang sudah diterima, dipantau untuk mengetahui kamera yang diam. */
    @Volatile var bingkaiMasuk = 0
        private set

    @Volatile var filter: Filter = DAFTAR_FILTER[0]
    @Volatile var kuat = 1f
    @Volatile var modeSinema = false
    @Volatile var bukaan = 2.8f
    /** Kemiringan HP, supaya model mengenali gambar dalam posisi tegak. */
    @Volatile var sudut = 0

    @Volatile private var dijawab = true

    /** False selama utas GPU masih mengerjakan hal lain, sehingga belum tentu kameranya yang diam. */
    fun menjawab(): Boolean {
        if (!dijawab) return false
        dijawab = false
        h.post { dijawab = true }
        return true
    }

    init {
        h.post {
            egl = Egl()
            pelukis = Pelukis(true)
        }
    }

    private fun tunggu(detik: Long = 3, aksi: () -> Unit) {
        val selesai = CountDownLatch(1)
        h.post { try { aksi() } finally { selesai.countDown() } }
        selesai.await(detik, TimeUnit.SECONDS)
    }

    // ---- Zoom ----

    /** Zoom yang ingin dilihat, terhadap lensa utama. [jari] = mengikuti cubitan, selain itu beranimasi. */
    fun tampilkan(zoom: Float, jari: Boolean) {
        tujuan = zoom
        tau = if (jari) 0.03f else 0.1f
        h.post { jadwalkan() }
    }

    private val catatanWaktu = LongArray(48)
    private val catatanZoom = FloatArray(48)
    private var catatanKe = 0

    /** Rasio zoom yang dipakai kamera untuk bingkai dengan stempel waktu tertentu. */
    fun catatZoom(waktu: Long, zoom: Float) = synchronized(catatanWaktu) {
        val ada = catatanWaktu.indexOf(waktu)
        val i = if (ada >= 0) ada else { catatanKe = (catatanKe + 1) % catatanWaktu.size; catatanKe }
        catatanWaktu[i] = waktu
        catatanZoom[i] = zoom
    }

    @Volatile private var pajanan = 0L
    @Volatile private var sapuan = 0L

    /** Lama pajanan dan lama rana bergulir bingkai terakhir (nanodetik). */
    fun catatBaca(pajananNs: Long, sapuanNs: Long) { pajanan = pajananNs; sapuan = sapuanNs.coerceIn(0L, 50_000_000L) }

    /** Awal pajanan menurut jam sensor gerak (elapsedRealtime). */
    private fun waktuSensor(m: Masukan): Long {
        val t = m.stempel
        val boot = SystemClock.elapsedRealtimeNanos()
        val beda = boot - System.nanoTime()
        val asli = synchronized(catatanWaktu) { catatanWaktu.minByOrNull { c -> minOf(abs(c - t), abs(c - t - beda), abs(c - t + beda)) } }
            ?.takeIf { c -> minOf(abs(c - t), abs(c - t - beda), abs(c - t + beda)) < 3_000_000L } ?: t
        return if (m.pandang.jamNyata || abs(boot - asli) <= abs(boot - (asli + beda))) asli else asli + beda
    }

    private fun zoomBingkai(waktu: Long): Float? = synchronized(catatanWaktu) {
        val beda = SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        for (t in longArrayOf(waktu, waktu + beda, waktu - beda)) {
            var terbaik = -1
            for (i in catatanWaktu.indices) if (abs(catatanWaktu[i] - t) < 3_000_000L &&
                (terbaik < 0 || abs(catatanWaktu[i] - t) < abs(catatanWaktu[terbaik] - t))) terbaik = i
            if (terbaik >= 0) return catatanZoom[terbaik]
        }
        // Stempel waktunya tidak cocok: pakai catatan terbaru daripada menebak.
        if (catatanWaktu[catatanKe] != 0L) catatanZoom[catatanKe] else null
    }

    // ---- Menyamakan warna antar lensa ----

    /** Seberapa berlaku koreksinya setelah cahaya berubah sejak diukur, diisi oleh [Kamera]. */
    @Volatile var bobotTerang = 1f
    @Volatile var bobotRona = 1f

    /** Koreksi lensa yang sedang tampil, dipakai juga untuk foto. */
    @Volatile var koreksiKini = Koreksi.NETRAL
        private set

    /** Dipanggil sekali setelah lensa baru selesai disamakan langsung dengan lensa utama. */
    @Volatile var selesaiCocok: ((lensa: String, hasil: Koreksi) -> Unit)? = null

    /** Gambar lensa lama yang ditiru, beserta zoom saat dibandingkan. */
    private class Acuan(val zoom: Float, val untuk: Masukan, val dariPatokan: Boolean) {
        @Volatile var gambar: Cuplikan? = null // dihitung di utas pencocok
        var letak: Letak? = null
        var berhasil = 0
        var gagal = 0
        var sibuk = false
        /** Dua ukuran terakhir sepakat, artinya pajanan lensa baru sudah tenang. */
        var tenang = false
        var lalu: Koreksi? = null
    }
    private var acuan: Acuan? = null
    private var kanvasCuplik: KanvasBitmap? = null
    private val isiAcuan = bufferCuplik()
    private val isiBaru = bufferCuplik()
    private val pencocok = Executors.newSingleThreadExecutor()

    init { pencocok.execute { repeat(3) { Cuplikan.dari(bufferCuplik()) }; PencocokWarna.pemanasan() } }

    private fun bufferCuplik() = ByteBuffer.allocateDirect(Cuplikan.L * Cuplikan.T * Cuplikan.PETAK * Cuplikan.PETAK * 4).order(ByteOrder.nativeOrder())

    /** Baca bagian tengah gambar yang tampak pada [zoom], tanpa filter dan tanpa koreksi. */
    private fun cuplik(m: Masukan, zoom: Float, isi: ByteBuffer) {
        val l = Cuplikan.L * Cuplikan.PETAK
        val t = Cuplikan.T * Cuplikan.PETAK
        val kanvas = kanvasCuplik ?: KanvasBitmap(l, t).also { kanvasCuplik = it }
        val z = bagianTampil(m.besar, zoom)
        val (pl, pt) = potongan(m.rasio, l.toFloat() / t)
        kanvas.baca(isi) { pelukis.gambar(m.tekstur, m.matriks, Arah.BITMAP, l, t, pl * z to pt * z, 0, DAFTAR_FILTER[0], 0f, 0f) }
    }

    private fun mulaiSamakan(lama: Masukan, m: Masukan) {
        // Sedikit lebih sempit dari keduanya, supaya masih ada isi yang sama walau tangan bergerak
        val a = Acuan(maxOf(lama.besar, m.besar) * 1.08f, m, lama.patokan)
        cuplik(lama, a.zoom, isiAcuan)
        val k = lama.koreksi
        acuan = a
        a.sibuk = true
        hitung(a, { a.gambar = Cuplikan.dari(isiAcuan, k); null }) { a.sibuk = false }
    }

    private fun <R> hitung(a: Acuan, kerja: () -> R, terima: (R?) -> Unit) = pencocok.execute {
        val hasil = try { kerja() } catch (e: RuntimeException) { Log.w("KameraPro", "Menyamakan warna", e); null }
        h.post { if (acuan === a) terima(hasil) }
    }

    /** Selama dua detik pertama lensa baru terus disamakan, karena pajanan dan putihnya masih menyesuaikan diri. */
    private fun samakan(m: Masukan) {
        val a = acuan ?: return
        if (a.untuk !== m) return
        val umur = SystemClock.elapsedRealtime() - m.sejak
        val cukup = if (m.patokan) { if (a.tenang) 350 else 900 } else if (a.tenang) 2000 else 4000
        if (umur > cukup || m.besar > a.zoom * 1.02f || a.gagal >= 6) {
            acuan = null
            Log.i("KameraPro", "Menyamakan lensa ${m.lensa}: ${a.berhasil} berhasil, ${a.gagal} gagal, $umur ms, ${m.cocok}")
            if (m.patokan) m.cocok = Koreksi.NETRAL
            else if (a.dariPatokan && a.tenang && umur > 900) selesaiCocok?.invoke(m.lensa, m.cocok)
            return
        }
        if (a.sibuk) return
        a.sibuk = true
        cuplik(m, a.zoom, isiBaru)
        val letak = a.letak
        hitung(a, { a.gambar?.let { PencocokWarna.cocokkan(it, Cuplikan.dari(isiBaru), letak) } }) { r ->
            a.sibuk = false
            if (r == null) { a.gagal++; a.letak = null; a.lalu = null; return@hitung }
            a.gagal = 0
            a.berhasil++
            a.tenang = a.lalu?.selisih(r.koreksi)?.let { it < 0.05f } == true
            a.lalu = r.koreksi
            a.letak = r.letak.takeIf { r.pasti }
            // Antara 0,6x dan 3x tanpa lewat lensa utama: condong ke catatan lama supaya selisih kecil tidak menumpuk
            m.cocok = if (a.dariPatokan || m.patokan || !m.awal.berarti) r.koreksi else r.koreksi.menuju(m.awal, 0.4f)
            if (pudar == 0f && m === calon) m.koreksi = m.cocok // belum terlihat, langsung pas
        }
    }

    /** Pengguna mengatur terang atau warna sendiri; jangan dilawan. */
    fun berhentiSamakan() { h.post { acuan?.untuk?.let { if (it.patokan) it.cocok = Koreksi.NETRAL }; acuan = null } }

    private fun susulkan(m: Masukan, dt: Float) {
        val sedang = acuan?.untuk === m
        val ke = if (sedang) m.cocok else m.cocok.sebagian(bobotTerang, bobotRona)
        m.koreksi = m.koreksi.menuju(ke, 1f - exp(-dt / if (sedang) 0.07f else 0.5f))
    }

    // ---- Kamera ----

    /**
     * Permukaan baru untuk kamera.
     * @param dasar zoom lensa itu terhadap lensa utama
     * @param menyatu lebur halus dari gambar yang sedang tampil
     * @param patokan lensa ini menjadi patokan warna bagi yang lain
     * @param awal koreksi warna yang diingat dari pemakaian sebelumnya
     * @param untukVideo aliran ditandai juga untuk perekam video, lihat [Penampung]
     * @param tahan banyaknya bingkai yang perlu ditahan penstabil; 0 = tidak ada, cukup bingkai terakhir
     */
    fun masukan(lebar: Int, tinggi: Int, dasar: Float, menyatu: Boolean, lensa: String, patokan: Boolean, awal: Koreksi, pandang: Pandangan, tahan: Int, untukVideo: Boolean): Surface {
        var hasil: Surface? = null
        tunggu {
            baru?.let(::hapus)
            // Lensa diganti lagi sebelum peleburan selesai: pertahankan yang paling terlihat.
            calon?.let { c -> if (pudar > 0.5f) { kini?.let(::hapus); kini = c } else hapus(c) }
            calon = null
            pudar = 0f
            pajananSiap = false
            if (tahan == 0) penstabil?.lepasTahanan()
            pengembalian.tandai()
            pengembalian.kembalikan(20_000_000L)
            acuan = null
            bobotTerang = 1f
            bobotRona = 1f
            lateinit var m: Masukan
            // Selain yang ditahan: satu tampil, dua masih dibaca GPU, satu menunggu giliran
            val penampung = if (tahan > 0) try { Penampung(lebar, tinggi, tahan + 5, untukVideo, h) { bingkai(m) } } catch (e: RuntimeException) { Log.w("KameraPro", "Penampung", e); null } else null
            val t = if (penampung == null) teksturKamera() else 0
            val st = if (penampung == null) SurfaceTexture(t).apply { setDefaultBufferSize(lebar, tinggi) } else null
            m = Masukan(t, st, penampung, penampung?.surface ?: Surface(st), tinggi.toFloat() / lebar, dasar, menyatu, lensa, patokan,
                kini?.takeIf { !menyatu && it.lensa == lensa && !patokan }?.koreksi ?: awal, pandang) // lensa sama, hanya ganti mode
            st?.setOnFrameAvailableListener({ bingkai(m) }, h)
            baru = m
            hasil = m.surface
            jadwalkan()
        }
        return checkNotNull(hasil)
    }

    private fun hapus(m: Masukan) {
        m.penampung?.let { p ->
            m.gambar?.let(pengembalian::lepas)
            m.gambar = null
            p.tutup()
            return
        }
        m.st?.setOnFrameAvailableListener(null)
        m.surface.release()
        m.st?.release()
        GLES30.glDeleteTextures(1, intArrayOf(m.tekstur), 0)
    }

    private val pengembalian = Pengembalian()

    /** Buffer kamera tidak bisa dipakai langsung oleh GPU; pemilik harus membuka kamera lagi dengan tahan = 0. */
    @Volatile var tanpaSalinGagal: (() -> Unit)? = null

    /** Ambil bingkai berikutnya dari [m]. False bila belum ada. */
    private fun ambil(m: Masukan): Boolean {
        val p = m.penampung
        if (p == null) {
            val st = m.st ?: return false
            try { st.updateTexImage() } catch (e: RuntimeException) { return false }
            st.getTransformMatrix(m.matriks)
            m.stempel = st.timestamp
            return true
        }
        if (p.penuh && !p.menunggu()) pengembalian.kembalikan(40_000_000L)
        val g = try { p.ambil() } catch (e: TanpaSalinGagal) {
            Log.w("KameraPro", "Buffer kamera ditolak GPU")
            p.tutup()
            tanpaSalinGagal?.invoke()
            null
        }
        if (g == null) { if (p.penuh) h.postDelayed({ bingkai(m) }, 8); return false }
        m.gambar?.let(pengembalian::lepas)
        m.gambar = g
        m.tekstur = g.tekstur
        m.stempel = g.waktu
        m.pandang.matriks.copyInto(m.matriks)
        return true
    }

    /** Aplikasi tidak tampil: kembalikan memori buffer yang sedang kosong. */
    fun istirahat() { h.post { akhiriBeku() }; h.postDelayed({ listOfNotNull(kini, calon, baru).forEach { it.penampung?.kosongkan() } }, 600) }

    // ---- Bingkai yang hilang selama merekam ----

    /** [hilang] = bingkai yang seharusnya dikirim kamera tetapi tidak pernah sampai; [antre] = bagian waktu GPU atau perekam tertinggal. */
    class HasilRekam(val bingkai: Int, val hilang: Int, val antre: Float, val langsung: Boolean, val rinci: String)
    @Volatile var hasilRekam: HasilRekam? = null
        private set
    private var fpsHitung = 0 // 0 = tidak sedang menghitung
    private var hitungan = 0
    private var hilang = 0
    private var tertinggal = 0
    private var stempelLalu = 0L
    private var lensaLalu: Masukan? = null
    private var pegang = 0
    private var kirimMs = 0f
    private var tampilMs = 0f
    private val pengukurGpu by lazy(LazyThreadSafetyMode.NONE) { PengukurGpu() }
    /** Untuk uji kelancaran: [Beban.KAMERA] menerima gambar tanpa mengolahnya. */
    @Volatile var beban = Beban.REKAM

    private fun aturHitungan(fps: Int) {
        fpsHitung = fps
        hitungan = 0; hilang = 0; tertinggal = 0; pegang = 0
        kirimMs = 0f; tampilMs = 0f
        lensaLalu = null
        if (fps > 0) pengukurGpu.ulang()
    }

    private fun rangkumHitungan(): HasilRekam? {
        val n = hitungan
        if (n == 0) return null
        fun d(v: Float?) = v?.let { "%.1f".format(it) } ?: "?"
        val p = (calon ?: kini)?.penampung
        val rinci = "GPU ${d(pengukurGpu.rata(0))}+${d(pengukurGpu.rata(1))} ms, tunggu ${d(kirimMs / n)}+${d(tampilMs / n)} ms, antre ${tertinggal * 100 / n}%" +
            if (p != null) ", pegang $pegang/${p.maks}" else ""
        return HasilRekam(n, hilang, tertinggal.toFloat() / n, langsung, rinci)
    }

    /** Hitung bingkai yang datang tanpa merekam. */
    fun mulaiHitung(fps: Int) = tunggu { aturHitungan(fps) }
    fun selesaiHitung(): HasilRekam? { var r: HasilRekam? = null; tunggu { r = rangkumHitungan(); fpsHitung = 0 }; return r }

    private fun catatHilang(m: Masukan) {
        val fps = fpsHitung
        if (fps == 0) return
        if (lensaLalu === m) {
            val n = Math.round((m.stempel - stempelLalu) * fps / 1e9).toInt()
            if (n in 2..fps) hilang += n - 1
        }
        lensaLalu = m
        stempelLalu = m.stempel
        hitungan++
        if (m.penampung?.menunggu() == true) tertinggal++
        m.penampung?.let { pegang = maxOf(pegang, it.dipegang) }
    }

    /** Lama menunggu perekam atau layar menerima gambar. */
    private fun lamaTukar(o: Keluaran): Float { val t = System.nanoTime(); kirim(o); return (System.nanoTime() - t) / 1e6f }

    private fun bingkai(m: Masukan) {
        if (m !== baru && m !== kini && m !== calon) return
        egl.pakaiKosong()
        pengembalian.kembalikan()
        if (!ambil(m)) return
        beku?.let { if (it.tahap == 1 && m in it.lama) { pengembalian.tandai(); return } } // gambarnya sudah dibekukan
        catatHilang(m)
        zoomBingkai(m.stempel)?.let { m.zoom = it }
        m.waktu = waktuSensor(m)
        if (m === baru) {
            baru = null
            m.sejak = SystemClock.elapsedRealtime()
            if (kini == null || !m.menyatu) {
                kini?.let(::hapus)
                kini = m
                tampil = tujuan
            } else {
                calon = m
                kini?.let { mulaiSamakan(it, m) }
            }
        }
        samakan(m)
        kameraLalu = SystemClock.elapsedRealtime()
        bingkaiMasuk++
        beku?.let {
            // Kamera berikutnya baru ditampilkan setelah terangnya pas
            val umur = SystemClock.elapsedRealtime() - m.sejak
            if (it.tahap == 1 && ((pajananSiap && umur > 60) || umur > 500)) { it.tahap = 2; penstabil?.mulaiLagi() }
        }
        if (beban != Beban.KAMERA && beku?.tahap != 1) lukis(m)
        beku?.let { if (it.tahap == 0 && it.tertangkap) bekukan(it) }
        pengembalian.tandai()
        if (!m.hidup) { m.hidup = true; bingkaiPertama() }
        jadwalkan()
    }

    // ---- Animasi di antara bingkai kamera ----

    private fun perluDetak() = kini != null && (beku?.tahap == 1 || calon != null || baru?.menyatu == true || tampil != tujuan)

    private fun jadwalkan() {
        if (detakTerjadwal || !perluDetak()) return
        detakTerjadwal = true
        h.postDelayed({
            detakTerjadwal = false
            if (perluDetak()) { lukis(null); pengembalian.tandai(); jadwalkan() }
        }, 12)
    }

    private fun majukan(dt: Float) {
        val a = kini ?: return
        val b = calon
        // Selama gambar lama masih terlihat, tampilan tidak bisa lebih lebar darinya.
        val menahan = b != null || baru?.menyatu == true
        tampil = dekati(tampil, if (menahan) maxOf(tujuan, a.besar) else tujuan, dt, tau)
        if (b != null) {
            val umur = SystemClock.elapsedRealtime() - b.sejak
            // Gambar baru baru boleh terlihat setelah pajanan dan warnanya pas
            val warnaSiap = acuan?.let { it.untuk !== b || it.tenang || it.gagal >= 2 } ?: true
            val siap = ((pajananSiap && umur > 60) || umur > 450) && (warnaSiap || umur > 900)
            if (siap && tampil >= b.besar * 0.985f) pudar += dt / 0.18f
            if (pudar >= 1f) {
                hapus(a)
                kini = b
                calon = null
                pudar = 0f
            }
        }
    }

    /** Gambar ke semua keluaran. [dari] = kamera yang baru mengirim bingkai, null bila hanya animasi. */
    private fun lukis(dari: Masukan?) {
        val jam = System.nanoTime()
        val dt = if (lukisLalu == 0L) 0.016f else ((jam - lukisLalu) / 1e9f).coerceIn(0.001f, 0.1f)
        lukisLalu = jam
        egl.pakaiKosong()
        beku?.let { if (it.tahap == 1) { lukisBeku(it, jam); return } }
        majukan(dt)
        val a = kini ?: return
        susulkan(a, dt)
        calon?.let { susulkan(it, dt) }
        koreksiKini = (calon ?: a).koreksi
        val b = calon?.takeIf { pudar > 0f }
        val f = filter
        val k = kuat
        val w = (SystemClock.elapsedRealtime() % 9973) / 7.31f

        if (modeSinema) efek()?.let { s -> antrekan(s, a, b, dari, jam, dt); return } else sinema?.lupakan()
        if (!modeSinema && penstabilJalan) { stabilkan(a, b, dari, jam); return }
        if (!penstabilJalan) penstabil?.kosongkan()
        fun keluarkan(o: Keluaran, arah: Arah) = sumber(a, b, arah, o.lebar, o.tinggi, if (a.pandang.depan) o.cerminDepan else 0, f, k, w)

        perekam?.let { p ->
            // Saat lensa berganti tidak ada bingkai kamera; animasi mengisinya supaya video tidak tersendat.
            val mengisi = dari == null && SystemClock.elapsedRealtime() - kameraLalu > 60 && jam - jamTerakhir >= 1_000_000_000L / p.fps - 4_000_000L
            if ((dari != null || mengisi) && egl.pakai(p.egl)) {
                pengukurGpu.ukur(0) { keluarkan(p, Arah.PEREKAM) }
                val calonWaktu = if (dari != null) waktuPerekam(dari.stempel) else waktuTerakhir + (jam - jamTerakhir)
                if ((dari != null || waktuTerakhir > 0) && !terlaluDini(calonWaktu)) {
                    waktuTerakhir = maxOf(calonWaktu, waktuTerakhir + 1_000_000L)
                    jamTerakhir = jam
                    egl.waktu(p.egl, waktuTerakhir)
                    kirimMs += lamaTukar(p)
                }
            }
        }
        layar?.let { l ->
            if (egl.pakai(l.egl)) {
                pengukurGpu.ukur(1) { keluarkan(l, Arah.LAYAR) }
                tampilMs += lamaTukar(l)
            }
        }
        egl.pakaiKosong()
    }

    // ---- Bertukar antara kamera depan dan belakang selama merekam ----

    /**
     * Android harus menutup satu kamera sebelum membuka yang lain, jadi ada jeda tanpa gambar.
     * [tahap]: 0 menunggu gambar terakhir, 1 gambar terakhir dibekukan sambil memburam, 2 melebur ke kamera berikutnya.
     */
    private class Beku(val lama: List<Masukan>, val siap: () -> Unit) {
        var tahap = 0
        var tertangkap = false
        var mulai = 0L
    }
    private var beku: Beku? = null
    private val pelukisKilas by lazy(LazyThreadSafetyMode.NONE) { PelukisKilas() }

    /** Bekukan gambar terakhir, lalu panggil [siap]: saat itulah kamera boleh ditukar. */
    fun beralih(siap: () -> Unit) {
        h.post {
            akhiriBeku()
            val b = Beku(listOfNotNull(kini, calon, baru), siap)
            beku = b
            // Kamera yang lambat atau diam tidak boleh menahan pertukaran
            h.postDelayed({ if (beku === b && b.tahap == 0) { penstabil?.let { if (penstabilJalan) kirimRekaman(it, true) }; bekukan(b) } }, 300)
        }
    }

    private fun bekukan(b: Beku) {
        b.tahap = 1
        b.mulai = System.nanoTime()
        egl.pakaiKosong()
        for (o in listOfNotNull(layar, perekam)) o.kilas?.siapkan()
        b.siap()
        jadwalkan()
    }

    private fun lukisBeku(b: Beku, jam: Long) {
        val umur = (jam - b.mulai) / 1e9f
        val buram = halus(umur / 0.25f)
        perekam?.let { p ->
            val k = p.kilas
            if (k != null && waktuTerakhir > 0 && jam - jamTerakhir >= 1_000_000_000L / p.fps - 4_000_000L && egl.pakai(p.egl)) {
                k.gambar(buram, 1f)
                waktuTerakhir += jam - jamTerakhir
                jamTerakhir = jam
                egl.waktu(p.egl, waktuTerakhir)
                egl.tampilkan(p.egl)
            }
        }
        layar?.let { l ->
            val k = l.kilas
            if (k != null && umur < 0.35f && egl.pakai(l.egl)) { k.gambar(buram, 1f); egl.tampilkan(l.egl) } // setelah itu gambarnya diam
        }
        egl.pakaiKosong()
    }

    /** Bingkai pertama kamera baru bisa bertumpuk waktu dengan gambar beku terakhir; lewati, jangan dimampatkan. */
    private fun terlaluDini(waktu: Long) = beku?.tahap == 2 && waktu < waktuTerakhir + 8_000_000L

    private fun akhiriBeku() {
        beku = null
        egl.pakaiKosong()
        for (o in listOfNotNull(layar, perekam)) o.lepasKilas()
    }

    /** Kirim gambar yang baru selesai ke layar atau perekam, ditindih gambar beku yang memudar bila kamera baru bertukar. */
    private fun kirim(o: Keluaran) {
        val b = beku
        if (b?.tahap == 0) {
            (o.kilas ?: Kilas(o.lebar, o.tinggi, pelukisKilas).also { o.kilas = it }).tangkap()
            b.tertangkap = true
        } else if (b?.tahap == 2) o.kilas?.let { k ->
            val kini = if (o === perekam) waktuTerakhir else System.nanoTime()
            if (o.lebur == 0L) o.lebur = kini
            val x = (kini - o.lebur) / 0.3e9f
            if (x < 1f) k.gambar(1f, 1f - halus(x)) else o.lepasKilas()
        }
        egl.tampilkan(o.egl)
        if (b?.tahap == 2 && layar?.kilas == null && perekam?.kilas == null) beku = null
    }

    private fun halus(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

    // ---- Penstabil ----

    /** Penstabil untuk mode video; null = mati. Berisi cara, ukuran video, dan rasio aliran kamera tersempit. */
    @Volatile var stabil: Triple<Stabil, PilihanVideo, Float>? = null
    private var penstabil: Penstabil? = null
    private val penstabilJalan get() = stabil != null && gerak.ada
    private val isiKecil = ByteBuffer.allocateDirect(IntiStabil.L * IntiStabil.T * 4)
    private var tampilSensor = 0.0
    private var caraLalu: Stabil? = null
    private var videoLalu: PilihanVideo? = null
    private var hemat = false
    private var beratStabil = 0
    /** GPU sendiri yang menghambat, bukan lensanya. */
    val gpuSibuk get() = (if (langsung) macet > 0.2f else stabilMs > 24f) || kerjaMs > 24f
    /** Bingkai video sedang ditahan di buffer kamera, tidak disalin. */
    @Volatile var langsung = false
        private set
    /** Seberapa sering bingkai berikutnya sudah menunggu sebelum yang ini selesai, 0..1. */
    @Volatile private var macet = 0f
    private var layarDilewati = 0

    private fun siapkanPenstabil(): Penstabil? {
        val (cara, video, rasio) = stabil ?: return null
        val p = penstabil ?: Penstabil(gerak, pengembalian).also { penstabil = it }
        p.sudut = sudut
        if (cara != caraLalu || video != videoLalu) { caraLalu = cara; videoLalu = video; hemat = false; beratStabil = 0 }
        p.susun(susunStabil(cara, video, rasio, modeSinema, hemat))
        return p
    }

    /**
     * Letak gambar yang akan disusun dari [a] dan [b] terhadap arah pandang HP. [dari] = kamera yang baru mengirim
     * bingkai, null bila gambar ditahan selama lensa berganti.
     */
    private fun letakkan(p: Penstabil, a: Masukan, b: Masukan?, dari: Masukan?, jam: Long, kecil: ByteBuffer?): Penstabil.Letak {
        val u = checkNotNull(stabil).let { (cara, video, rasio) -> susunStabil(cara, video, rasio, modeSinema, hemat) }
        val m = b ?: a
        val acuan = m.pandang.panjang * m.dasar
        val s = acuan / maxOf(tampil, m.besar)
        // Aliran memakai seluruh sisi panjang sensor, kecuali bila bentuknya lebih jangkung daripada sensornya
        val ly = (if (m.pandang.panjang * m.rasio > m.pandang.pendek * 1.01f) m.pandang.pendek / m.rasio else m.pandang.panjang) / m.zoom
        val lx = ly * m.rasio
        var sahX = minOf(u.luasX * s, lx)
        var sahY = minOf(u.luasY * s, ly)
        if (b != null) { sahY = minOf(sahY, acuan / a.besar); sahX = minOf(sahX, acuan / a.besar * a.rasio) }
        val tengah = (m.waktu + pajanan / 2 + sapuan / 2) * 1e-9
        tampilSensor = if (dari != null) (dari.waktu + pajanan / 2 + sapuan / 2) * 1e-9 else maxOf(tampilSensor, tengah) + ((jam - antreJam) / 1e9).coerceIn(0.0, 0.1)
        val hidup = dari != null && dari === m && beratStabil < 200 // kewalahan: pengukuran sisa goyangan dilewati
        if (hidup && kecil != null) p.perkecil(m.tekstur, m.matriks, UKUR, UKUR, kecil)
        return Penstabil.Letak(tengah, tampilSensor, sapuan * 1e-9, u.luasX * s, u.luasY * s, sahX, sahY,
            m.pandang.baca * m.pandang.pendek, if (m.pandang.depan) 1f else -1f, m.lensa.toIntOrNull()?.and(15) ?: 15,
            kecil?.takeIf { hidup }, lx * UKUR, ly * UKUR, u.keluarX * s, u.keluarY * s, u.luasX * s / lx, u.luasY * s / ly)
    }

    private fun perluBingkai(dari: Masukan?, jam: Long) =
        dari != null || (SystemClock.elapsedRealtime() - kameraLalu > 60 && jam - antreJam >= 29_000_000L)

    private fun stabilkan(a: Masukan, b: Masukan?, dari: Masukan?, jam: Long) {
        if (!perluBingkai(dari, jam)) return
        val p = siapkanPenstabil() ?: return
        // Bila semua gambarnya bisa ditahan, tidak ada yang disalin dan pengukuran goyangannya menyusul
        langsung = a.gambar != null && (b == null || b.gambar != null)
        val l = letakkan(p, a, b, dari, jam, if (langsung) null else isiKecil)
        val waktu = if (dari != null) waktuPerekam(dari.stempel) else antreWaktu + (jam - antreJam)
        antreWaktu = waktu
        antreJam = jam
        val m = b ?: a
        val lebur = pudar.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        if (langsung) {
            fun satu(x: Masukan, alfa: Float): Lapisan {
                val k = x.besar / m.besar
                return Lapisan(checkNotNull(x.gambar), x.matriks.copyOf(), l.bagianX * k * m.rasio / x.rasio, l.bagianY * k, alfa, x.koreksi)
            }
            p.periksaUkuran()
            p.tahan(l, waktu, if (b == null) listOf(satu(a, 1f)) else listOf(satu(a, 1f), satu(b, lebur)))
            if (dari != null && dari === m) p.ukurNanti(m.tekstur, m.matriks, UKUR, UKUR, l.cx, l.cy)
        } else p.terima(l, waktu) { yuv, lebar, tinggi ->
            fun satu(x: Masukan, alfa: Float) {
                // Luas penampung dibanding luas gambar lensa ini; bagian yang kosong tidak pernah ikut tampil
                val k = x.besar / m.besar
                pelukis.gambar(x.tekstur, x.matriks, Arah.LAYAR, lebar, tinggi, l.bagianX * k * m.rasio / x.rasio to l.bagianY * k,
                    0, DAFTAR_FILTER[0], 0f, 0f, alfa, x.koreksi, yuv)
            }
            satu(a, 1f)
            if (b != null) satu(b, lebur)
        }
        kirimRekaman(p, beku?.tahap == 0)
        // Rekaman didahulukan: bila bingkai berikutnya sudah menunggu, layar boleh melewatkan satu atau dua gambar
        val menunggu = dari?.penampung?.menunggu() == true
        macet += ((if (menunggu) 1f else 0f) - macet) * 0.05f
        if (menunggu && perekam != null && beku == null && layarDilewati < 2) layarDilewati++
        else { layarDilewati = 0; layarStabil(p) }
        egl.pakaiKosong()
        val ms = (System.nanoTime() - jam) / 1e6f
        stabilMs += (ms - stabilMs) * 0.1f
        // Lebih lama dari jarak antar bingkai berarti video akan tersendat
        if (langsung) { beratStabil = 0; return }
        beratStabil = if (ms > 850f / checkNotNull(stabil?.second ?: videoLalu).fps) beratStabil + 1 else maxOf(0, beratStabil - 2)
        if (beratStabil in 60..199 && !hemat && perekam == null) { hemat = true; beratStabil = 0; Log.i("KameraPro", "Penstabil memakai ukuran hemat, ${ms.toInt()} ms") }
    }

    private var stabilMs = 0f
    fun catatanStabil(lensa: String) = if (penstabilJalan) "Penstabil: ${if (langsung) "langsung" else "salin"} ${stabilMs.toInt()} ms, tertinggal ${(macet * 100).toInt()}%, ${gerak.catatan(lensa.toIntOrNull()?.and(15) ?: 15)}" else null

    private fun kirimRekaman(p: Penstabil, habiskan: Boolean) {
        val r = perekam ?: return
        p.keluarkan(habiskan) { waktu, gambar ->
            if (terlaluDini(waktu) || !egl.pakai(r.egl)) return@keluarkan
            pengukurGpu.ukur(0) { gambar(r.lebar, r.tinggi, r.cerminDepan, filter, kuat, (SystemClock.elapsedRealtime() % 9973) / 7.31f) }
            waktuTerakhir = maxOf(waktu, waktuTerakhir + 1_000_000L)
            jamTerakhir = System.nanoTime()
            egl.waktu(r.egl, waktuTerakhir)
            kirimMs += lamaTukar(r)
        }
    }

    private fun layarStabil(p: Penstabil) {
        val l = layar ?: return
        if (egl.pakai(l.egl)) {
            pengukurGpu.ukur(1) { p.gambarLayar(l.lebar, l.tinggi, filter, kuat, (SystemClock.elapsedRealtime() % 9973) / 7.31f) }
            tampilMs += lamaTukar(l)
        }
    }

    /** Titik di layar menjadi titik pada gambar utuh dari lensa, atau null bila penstabil mati. */
    fun keLensa(x: Float, y: Float): Pair<Float, Float>? = penstabil?.takeIf { penstabilJalan }?.keLensa(x, y)
    /** Titik di layar menjadi titik pada gambar yang dianalisis Sinematik, dan sebaliknya. */
    fun keAnalisis(x: Float, y: Float) = penstabil?.takeIf { penstabilJalan && it.siap }?.petakan(x, y) ?: (x to y)
    fun keLayar(x: Float, y: Float) = penstabil?.takeIf { penstabilJalan && it.siap }?.petakan(x, y, true) ?: (x to y)

    // ---- Sinematik ----

    /** Null selama masih disiapkan; sementara itu gambar kamera tampil biasa. */
    private fun efek(): Sinematik? = if (sinemaGagal) null else try {
        (sinema ?: Sinematik().also { sinema = it }).takeIf { it.selangkah() }
    } catch (e: IllegalStateException) {
        Log.e("KameraPro", "Sinematik", e)
        sinemaGagal = true
        null
    }

    /** Kirim bingkai untuk dianalisis; ditampilkan di [tampilkanSinema] setelah peta fokusnya selesai. */
    private fun antrekan(s: Sinematik, a: Masukan, b: Masukan?, dari: Masukan?, jam: Long, dt: Float) {
        if (!perluBingkai(dari, jam)) return
        val slot = s.kosong() ?: return // HP kewalahan: lewati bingkai daripada blur meleset
        slot.gambar.gambari { sumber(a, b, Arah.LAYAR, slot.gambar.lebar, slot.gambar.tinggi, 0, DAFTAR_FILTER[0], 0f, 0f) }
        s.siapkan(slot)
        slot.letak = if (penstabilJalan) siapkanPenstabil()?.let { letakkan(it, a, b, dari, jam, slot.kecil) } else null
        slot.waktu = if (dari != null) waktuPerekam(dari.stempel) else antreWaktu + (jam - antreJam)
        val jeda = if (antreJam == 0L) dt else ((jam - antreJam) / 1e9f).coerceIn(0.005f, 0.1f)
        antreWaktu = slot.waktu
        antreJam = jam
        slot.depan = a.pandang.depan
        slot.bebas = false
        kerjaIni = System.nanoTime() - jam
        pengenal.olah(slot.analisis, sudut, jeda) { h.post { tampilkanSinema(s, slot) } }
    }

    private fun tampilkanSinema(s: Sinematik, slot: Sinematik.Slot) {
        slot.bebas = true
        // Kamera sudah berganti arah sejak bingkai ini dikirim
        if (!modeSinema || beku?.tahap == 1 || slot.depan != kini?.pandang?.depan) return
        egl.pakaiKosong()
        val jam = System.nanoTime()
        s.proses(slot, if (prosesLalu == 0L) 0.033f else ((jam - prosesLalu) / 1e9f).coerceIn(0.005f, 0.1f), bukaan)
        if (prosesLalu != 0L) jedaMs += (((jam - prosesLalu) / 1e6f).coerceAtMost(1000f) - jedaMs) * 0.1f
        prosesLalu = jam
        val l = slot.letak
        val st = penstabil
        if (l != null && st != null) {
            st.terima(l, slot.waktu) { yuv, lebar, tinggi -> s.gambar(Arah.LAYAR, lebar, tinggi, 0, DAFTAR_FILTER[0], 0f, 0f, yuv) }
            kirimRekaman(st, beku?.tahap == 0)
        } else perekam?.let { p ->
            if (!terlaluDini(slot.waktu) && egl.pakai(p.egl)) {
                gambarSinema(s, p, Arah.PEREKAM, if (slot.depan) p.cerminDepan else 0)
                waktuTerakhir = maxOf(slot.waktu, waktuTerakhir + 1_000_000L)
                jamTerakhir = jam
                egl.waktu(p.egl, waktuTerakhir)
                kirim(p)
            }
        }
        if (l != null && st != null) layarStabil(st) else layarSinema(s)
        egl.pakaiKosong()
        beku?.let { if (it.tahap == 0 && it.tertangkap) bekukan(it) }
        val ms = (System.nanoTime() - jam + kerjaIni) / 1e6f
        kerjaMs += (ms - kerjaMs) * 0.1f
        s.sesuaikan(ms)
    }

    private fun gambarSinema(s: Sinematik, o: Keluaran, arah: Arah, cermin: Int) =
        s.gambar(arah, o.lebar, o.tinggi, cermin, filter, kuat, (SystemClock.elapsedRealtime() % 9973) / 7.31f)

    private fun layarSinema(s: Sinematik) {
        val l = layar ?: return
        if (egl.pakai(l.egl)) {
            gambarSinema(s, l, Arah.LAYAR, 0)
            kirim(l)
        }
    }

    private fun sumber(a: Masukan, b: Masukan?, arah: Arah, lebar: Int, tinggi: Int, cermin: Int, f: Filter, k: Float, w: Float) {
        val rasio = if (arah == Arah.PEREKAM) tinggi.toFloat() / lebar else lebar.toFloat() / tinggi
        fun satu(m: Masukan, alfa: Float) {
            val z = bagianTampil(m.besar, tampil)
            val (pl, pt) = potongan(m.rasio, rasio)
            pelukis.gambar(m.tekstur, m.matriks, arah, lebar, tinggi, pl * z to pt * z, cermin, f, k, w, alfa, m.koreksi)
        }
        satu(a, 1f)
        if (b != null) { val p = pudar.coerceIn(0f, 1f); satu(b, p * p * (3 - 2 * p)) }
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
            layar?.let { it.lepasKilas(); egl.hapus(it.egl) }
            layar = try { egl.permukaan(s)?.let { Keluaran(it, lebar, tinggi) } } catch (e: RuntimeException) { null }
            val s = sinema
            val st = penstabil
            if (penstabilJalan && st?.siap == true) { layarStabil(st); egl.pakaiKosong() } else if (modeSinema && s?.terakhir != null) { layarSinema(s); egl.pakaiKosong() } else if (kini != null) lukis(null)
        }
    }

    fun lepasLayar() = tunggu {
        layar?.let { it.lepasKilas(); egl.hapus(it.egl) }
        layar = null
    }

    // ---- Perekam ----

    /** @param cerminDepan lihat [Keluaran] */
    fun pasangPerekam(s: Surface, lebar: Int, tinggi: Int, fps: Int, cerminDepan: Int) = tunggu {
        waktuTerakhir = 0
        jamTerakhir = 0
        perekam = egl.permukaan(s)?.let { Keluaran(it, lebar, tinggi, cerminDepan, fps) }
        penstabil?.mulaiRekam()
        aturHitungan(fps)
    }

    fun lepasPerekam() = tunggu(8) {
        // Rekaman yang distabilkan tertunda beberapa bingkai; kirim sisanya dulu supaya ujung videonya tidak hilang
        penstabil?.let { p -> kirimRekaman(p, true); p.selesaiRekam() }
        pengembalian.tandai()
        hasilRekam = rangkumHitungan()
        fpsHitung = 0
        hasilRekam?.let { Log.i("KameraPro", "Rekaman: ${it.bingkai} bingkai, ${it.hilang} hilang, tertinggal ${(it.antre * 100).toInt()}%, ${if (it.langsung) "langsung" else "salin"}") }
        perekam?.let { it.lepasKilas(); egl.hapus(it.egl) }
        perekam = null
    }

    // ---- Contoh filter ----

    /** Gambar kamera saat ini dengan setiap filter, untuk deretan pilihan. */
    fun contohFilter(selesai: (List<Bitmap>) -> Unit) {
        h.post {
            val m = kini ?: return@post
            egl.pakaiKosong()
            val kanvas = kanvasKecil ?: KanvasBitmap(CONTOH_L, CONTOH_T).also { kanvasKecil = it }
            val z = bagianTampil(m.besar, tampil)
            val (pl, pt) = potongan(m.rasio, CONTOH_L.toFloat() / CONTOH_T)
            selesai(DAFTAR_FILTER.map { f ->
                kanvas.ambil { pelukis.gambar(m.tekstur, m.matriks, Arah.BITMAP, CONTOH_L, CONTOH_T, pl * z to pt * z, 0, f, 1f, 0f, koreksi = m.koreksi) }
            })
        }
    }

    fun tutup() {
        h.post {
            try {
                penstabil?.kosongkan()
                penstabil?.tutup()
                listOfNotNull(baru, calon, kini).forEach(::hapus)
                pengembalian.tandai()
                pengembalian.kembalikan(200_000_000L)
                layar?.let { egl.hapus(it.egl) }
                perekam?.let { egl.hapus(it.egl) }
                egl.tutup()
            } catch (e: RuntimeException) {
                Log.w("KameraPro", "Menutup GPU", e)
            }
        }
        utas.quitSafely()
        pencocok.shutdown()
    }

    private companion object {
        const val CONTOH_L = 132
        const val CONTOH_T = 176
        /** Bagian gambar lensa yang dipakai untuk mengukur sisa goyangan. */
        const val UKUR = 0.98f
    }
}
