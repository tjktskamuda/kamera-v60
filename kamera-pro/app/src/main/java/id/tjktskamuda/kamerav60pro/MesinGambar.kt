package id.tjktskamuda.kamerav60pro

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Choreographer
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/**
 * Menerima gambar kamera di GPU, memberi filter dan efek Sinematik, lalu mengirimnya ke layar dan perekam.
 *
 * Pergantian lensa: bila HP mengizinkan, lensa lama tetap berjalan sampai gambar lensa baru siap. Bila tidak, gambar
 * terakhirnya digeser mengikuti gerakan HP selama jeda. Gambar lensa baru disejajarkan dulu dengan yang sedang tampil,
 * lalu keduanya dilebur. Karena layar dan perekam sama-sama digambar dari sini, video ikut mendapat peralihan yang sama.
 */
class MesinGambar(private val pengenal: Pengenal, private val gerak: Gerak, private val bingkaiPertama: () -> Unit) {
    private val utas = HandlerThread("gambar", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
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
    /** Jarak bingkai rekaman yang distabilkan; null = waktunya dibiarkan apa adanya. */
    private var irama: Irama? = null
    private var prosesLalu = 0L

    /** Sumber gambar satu lensa: [penampung] bila bingkainya ditahan tanpa disalin, selain itu [st]. */
    private class Masukan(var tekstur: Int, val st: SurfaceTexture?, val penampung: Penampung?, val surface: Surface, val rasio: Float, val dasar: Float, var menyatu: Boolean,
                          val lensa: String, val patokan: Boolean, var awal: Koreksi, val pandang: Pandangan, val intip: Penampung? = null) {
        /** Gambar ukuran penuh sudah datang. Sebelumnya lensa ini bisa disiapkan dulu lewat aliran kecil [intip]. */
        var penuh = intip == null
        /** Lensa ini tampil lewat aliran kecilnya dulu, dan gambar penuhnya sudah boleh diterima. */
        var lewatKecil = intip != null
        var bolehPenuh = !lewatKecil
        /** Kameranya sudah terbuka dan tersusun sebelum diminta, lihat [lensaSiaga]. */
        var dariSiaga = false
        /** Nada aliran kecilnya dibanding aliran penuhnya; null = belum diketahui. */
        var nada: Nada? = null
        /** Nada gambar yang sedang dipegang. */
        val nadaKini get() = if (intip != null && gambar?.asal === intip) nada ?: Nada.SAMA else Nada.SAMA
        /** Saat aliran penuhnya diminta, 0 = belum. */
        var dimintaPenuh = 0L
        /** Dari mana gambar berikutnya diambil. */
        val sumber get() = if (penuh) penampung else intip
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

        /** Sisi panjang gambar yang sedang dipegang, dalam titik kamera. */
        var panjang = 1920
        val panjangKini get() = gambar?.asal?.lebar ?: panjang

        /** Jam HP saat bingkai terakhir mulai diolah, saat ia datang, dan rata-rata lamanya perjalanan sejak dipotret (nanodetik). */
        var tiba = 0L
        var datang = 0L
        var perjalanan = 0L
        val masihJalan get() = tiba != 0L && System.nanoTime() - tiba < 100_000_000L
        /** Kameranya masih terbuka ketika lensa penggantinya tampil. */
        var bertumpuk = false

        var umurSejajar = 0f
        /** Sejak kapan lensa ini tampil tanpa lensa lain, dan sejak kapan ia diminta. */
        var sendiri = 0L
        var diminta = 0L
        /** Kameranya sudah boleh ditutup walau gambar terakhirnya masih memudar. */
        var dilepas = false
        var pensiunSejak = 0L
        /**
         * Penyejajaran dengan lensa lain selama berganti; pengaruhnya [bobot] hilang perlahan setelah lensa ini tampil sendirian.
         * Yang digeser selalu lensa yang lebih lebar, karena hanya gambarnya yang punya sisa di tepi.
         */
        var sejajar = Sejajar.PAS
        var bobot = 0f
        var terukur = false
        /** Letaknya terhadap lensa sebelumnya selama pergantian ini. */
        var penilai: PenilaiLetak? = null
        /** Letak yang sedang dituju lensa ini supaya cocok dengan penggantinya yang lebih sempit. */
        var tuju: Sejajar? = null
            set(v) { if (v == null) menuju = false; field = v }
        private var menuju = false
        private val geser = GeserHalus()
        /** Bergeser ke [tuju] secara halus, kira-kira 0,3 detik. */
        fun dekatiTujuan(dt: Float) {
            val k = tuju ?: return
            if (!menuju) { geser.mulai(letak); lentur.kali(bobot); menuju = true }
            sejajar = geser.maju(k, dt)
            lengkung?.let { lentur.maju(it.terhadap(k), dt) }
            bobot = 1f
            umurSejajar = 0f
        }
        val letak get() = if (bobot > 0f) sejajar.sebagian(bobot) else Sejajar.PAS

        /**
         * Yang tersisa di luar [sejajar], bagian demi bagian: benda dekat dan latarnya tidak bisa pas bersamaan dengan satu geseran.
         * Pengaruhnya juga mengikuti [bobot].
         */
        var lengkung: Lengkung? = null
        var sejakLengkung = 0L
        /** Lengkungannya terukur pada pergantian ini juga, bukan diingat dari yang sebelumnya. */
        var lengkungBaru = false
        val lentur = Lentur()
        fun lepasLengkung() { if (lengkung != null) { lengkung = null; lentur.nol() } }
        val lengkungan get() = lengkung?.takeIf { bobot > 0f }?.let { Lengkungan(lentur.kini, it.luasX, it.luasY, bobot) }
        /** Lengkungannya baru saja diketahui dan gambarnya masih menuju ke sana. */
        val melentur get() = SystemClock.elapsedRealtime() - sejakLengkung < 350 && tuju?.let { k -> lengkung?.let { lentur.jarak(it.terhadap(k)) > 0.008f } } == true

        /** Kembali ke keadaan sebelum gambar pertamanya datang. Nada dan koreksi warnanya tetap diingat. */
        fun ulang() {
            penuh = intip == null; lewatKecil = intip != null; bolehPenuh = !lewatKecil
            gambar = null; stempel = 0L; waktu = 0L; hidup = false; zoom = 1f; sejak = 0L; dimintaPenuh = 0L
            awal = if (patokan) Koreksi.NETRAL else cocok
            cocok = awal; koreksi = awal
            tiba = 0L; datang = 0L; bertumpuk = false; umurSejajar = 0f; sendiri = 0L; diminta = 0L; dilepas = false
            sejajar = Sejajar.PAS; bobot = 0f; terukur = false; penilai = null; tuju = null; lengkungBaru = false
            lepasLengkung()
            menyatu = true; dariSiaga = true
        }

        /** Setengah luas pandang bingkai ini (tangen). */
        val luasY get() = (if (pandang.panjang * rasio > pandang.pendek * 1.01f) pandang.pendek / rasio else pandang.panjang) / zoom
        val luasX get() = luasY * rasio
    }
    /** @param cerminDepan sumbu untuk membalik gambar kamera depan, lihat [sumbuCermin]; 0 = tampil seperti cermin */
    private class Keluaran(val egl: EGLSurface, val lebar: Int, val tinggi: Int, val cerminDepan: Int = 0, val fps: Int = 30) {
        /** Gambar terakhir sebelum kamera depan dan belakang bertukar. */
        var kilas: Kilas? = null
        /** Saat gambar kamera berikutnya mulai tampil di keluaran ini, 0 = belum. */
        var lebur = 0L
        fun lepasKilas() { kilas?.hapus(); kilas = null; lebur = 0L }
    }

    @Volatile private var baru: Masukan? = null  // menunggu bingkai pertama
    @Volatile private var calon: Masukan? = null // sudah hidup, sedang dilebur masuk
    private var kini: Masukan? = null  // yang tampil
    @Volatile private var pudar = 0f
    private var layar: Keluaran? = null
    private var perekam: Keluaran? = null
    private var kanvasKecil: KanvasBitmap? = null

    /** Zoom yang tampil sekarang, terhadap lensa utama. */
    private var tampil = 1f
    private val gerakZoom = GerakZoom()
    /** Dibaca [Kamera]: zoom kamera tidak boleh mendahului yang tampil, karena gambarnya tidak bisa dilebarkan lagi. */
    @Volatile var tampilKini = 1f
    /** Begitu yang tampil sesempit ini, [zoomTenang] dipanggil supaya kamera ikut menyempit selagi zoomnya masih bergerak. */
    @Volatile var zoomTunggu = Float.MAX_VALUE
    private var mulaiZoom: Pair<Long, Float>? = null
        private set
    /** Dipanggil setiap kali gerakan zoom selesai. */
    @Volatile var zoomTenang: (() -> Unit)? = null
    private var zoomBergerak = false
    private var lukisLalu = 0L
    private var kameraLalu = 0L
    private var detakTerjadwal = false
    private var waktuTerakhir = 0L
    private var jamTerakhir = 0L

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
        // Gerakannya dimulai saat ini juga, tanpa menunggu utas gambar yang mungkin sedang sibuk
        val lalu = gerakZoom.tujuan
        val jam = SystemClock.elapsedRealtime()
        gerakZoom.tuju(detik(System.nanoTime()), zoom, jari)
        utasLayarAda?.bangun()
        h.post {
            if (!jari && abs(zoom / lalu - 1f) > 0.05f) mulaiZoom = jam to tampil
            jadwalkan()
        }
    }

    private val mula = System.nanoTime()
    private fun detik(ns: Long) = (ns - mula) / 1e9

    /** Keterangan bingkai-bingkai terakhir dari satu lensa. Dipisah per lensa karena dua lensa bisa berjalan bersamaan. */
    private class CatatanBingkai {
        val waktu = LongArray(48)
        val zoom = FloatArray(48)
        /** Negatif = belum dilaporkan. */
        val derau = FloatArray(48)
        var derauAkhir = 0f
        var ke = 0
        @Volatile var pajanan = 0L
        @Volatile var sapuan = 0L
    }
    private val catatanLensa = ConcurrentHashMap<String, CatatanBingkai>()
    private fun catatan(lensa: String) = catatanLensa.getOrPut(lensa) { CatatanBingkai() }

    /** Rasio zoom yang dipakai kamera untuk bingkai dengan stempel waktu tertentu. */
    fun catatZoom(lensa: String, waktu: Long, zoom: Float) {
        val c = catatan(lensa)
        synchronized(c) {
            val ada = c.waktu.indexOf(waktu)
            val i = if (ada >= 0) ada else { c.ke = (c.ke + 1) % c.waktu.size; c.ke }
            c.waktu[i] = waktu
            c.zoom[i] = zoom
            if (ada < 0) c.derau[i] = -1f
        }
    }

    /** Besar bintik pada bingkai itu; 0 = sudah diredam oleh kameranya. */
    fun catatDerau(lensa: String, waktu: Long, derau: Float) {
        val c = catatan(lensa)
        synchronized(c) {
            c.derauAkhir = derau
            c.waktu.indexOf(waktu).takeIf { it >= 0 }?.let { c.derau[it] = derau }
        }
    }

    private fun derau(g: GambarKamera) = derauPada(g.lensa, g.waktu)
    private fun derauKini(m: Masukan) = m.gambar?.let(::derau) ?: derauPada(m.lensa, m.stempel)

    /** Gambar yang langsung ditampilkan sering datang lebih dulu daripada laporannya; besar bintiknya dianggap sama dengan yang terakhir. */
    private fun derauPada(lensa: String, waktu: Long): Float {
        val c = catatanLensa[lensa] ?: return 0f
        return synchronized(c) { c.waktu.indices.firstOrNull { abs(c.waktu[it] - waktu) < 3_000_000L }?.let { c.derau[it] }?.takeIf { it >= 0f } ?: c.derauAkhir }
    }

    /** Peredam bintik untuk gambar yang disalin atau digambar tanpa penstabil. [perbesaran] = titik keluaran per titik gambar kamera. */
    private fun redaman(m: Masukan, arah: Arah, perbesaran: Float): Redaman? {
        val besar = derauKini(m)
        if (besar <= 0f || m.tekstur == 0) return null
        return Redaman(besar, pelukis.peta.untuk(m, m.stempel, m.tekstur, besar), jangkauan(arah, perbesaran), 8, m.koreksi.bayang)
    }

    /** Banyaknya bingkai yang dipotret lensa itu di antara dua gambar yang sampai, menurut kameranya. */
    private fun dipotret(lensa: String, dari: Long, sampai: Long): Int {
        val c = catatan(lensa)
        return synchronized(c) { c.waktu.count { it > dari + 3_000_000L && it < sampai - 3_000_000L } }
    }

    /** Kejadian selama merekam, untuk disalin dari Pengaturan. */
    val buku = BukuRekam()

    /** Jalankan [aksi]; catat bila utas gambar tertahan olehnya. */
    private inline fun <T> ukurLama(nama: String, aksi: () -> T): T {
        val t = System.nanoTime()
        try { return aksi() } finally {
            val ms = (System.nanoTime() - t) / 1_000_000
            if (ms >= 25 && fpsHitung > 0) buku.tulis("utas gambar tertahan $ms ms: $nama")
        }
    }

    /** Lama tiap tahap pengolahan selama merekam. */
    private val rincian = Rincian(70, System::nanoTime, android.os.Debug::threadCpuTimeNanos) { buku.tulis(it) }

    /** Memberi tahu sistem lamanya pekerjaan tiap bingkai, supaya prosesornya tidak melambat di tengah rekaman. */
    fun pacu(p: Pemacu) { h.post { p.mulai(); pemacu = p } }
    private var pemacu: Pemacu? = null
    @Volatile var pantau: PantauHp? = null

    /** Lama pajanan dan lama rana bergulir bingkai terakhir (nanodetik). */
    fun catatBaca(lensa: String, pajananNs: Long, sapuanNs: Long) = catatan(lensa).let { it.pajanan = pajananNs; it.sapuan = sapuanNs.coerceIn(0L, 50_000_000L) }

    /** Awal pajanan menurut jam sensor gerak (elapsedRealtime). */
    private fun waktuSensor(m: Masukan): Long {
        val t = m.stempel
        val boot = SystemClock.elapsedRealtimeNanos()
        val beda = boot - System.nanoTime()
        val k = catatan(m.lensa)
        val asli = synchronized(k) { k.waktu.minByOrNull { c -> minOf(abs(c - t), abs(c - t - beda), abs(c - t + beda)) } }
            ?.takeIf { c -> minOf(abs(c - t), abs(c - t - beda), abs(c - t + beda)) < 3_000_000L } ?: t
        return if (m.pandang.jamNyata || abs(boot - asli) <= abs(boot - (asli + beda))) asli else asli + beda
    }

    /** Tengah pajanan dan tengah pembacaan bingkai terakhir, terhadap awal pajanannya (nanodetik). */
    private fun tengahBaca(m: Masukan) = catatan(m.lensa).let { it.pajanan / 2 + it.sapuan / 2 }

    private fun zoomBingkai(m: Masukan): Float? {
        val c = catatan(m.lensa)
        synchronized(c) {
            val beda = SystemClock.elapsedRealtimeNanos() - System.nanoTime()
            for (t in longArrayOf(m.stempel, m.stempel + beda, m.stempel - beda)) {
                var terbaik = -1
                for (i in c.waktu.indices) if (abs(c.waktu[i] - t) < 3_000_000L &&
                    (terbaik < 0 || abs(c.waktu[i] - t) < abs(c.waktu[terbaik] - t))) terbaik = i
                if (terbaik >= 0) return c.zoom[terbaik]
            }
            // Stempel waktunya tidak cocok: pakai catatan terbaru daripada menebak.
            return if (c.waktu[c.ke] != 0L) c.zoom[c.ke] else null
        }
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

    /** Lensa yang akan tampil ternyata sekian kali lebih gelap daripada yang sedang tampil, pada luas pandang yang sama. Dipanggil sebelum ia terlihat. */
    @Volatile var terlaluGelap: ((lensa: String, kali: Float) -> Unit)? = null

    /** Gambar lensa lama yang ditiru, beserta zoom saat dibandingkan. */
    private class Acuan(val zoom: Float, val untuk: Masukan, val dariPatokan: Boolean) {
        @Volatile var gambar: Cuplikan? = null // dihitung di utas pencocok
        var letak: Letak? = null
        var berhasil = 0
        /** Sudah ada hasil, untuk catatan. */
        var pernah = false
        var gagal = 0
        var sibuk = false
        var mulai = 0L
        /** Dua ukuran terakhir sepakat, artinya pajanan lensa baru sudah tenang. */
        var tenang = false
        var lalu: Koreksi? = null
        /** Berapa kali berturut-turut lensa baru jauh lebih gelap. */
        var gelap = 0
        /** Berapa kali lensa lama lebih terang; 0 = belum dibandingkan. */
        @Volatile var kali = 0f
        @Volatile var kasar = Koreksi.NETRAL
        /** Saat [gambar] dipotret menurut jam sensor. */
        var waktu = 0L
        /** Lengkungannya sudah dicoba diukur dan tidak terbaca. */
        var lengkungGagal = false
    }
    private var acuan: Acuan? = null
    private val isiAcuan = bufferCuplik()
    private val isiBaru = bufferCuplik()
    private val pencocok = Executors.newSingleThreadExecutor { kerja -> Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); kerja.run() }, "pencocok") }
    /** Lensa berikutnya baru tampil setelah dicocokkan, jadi hitungannya di inti cepat. Di inti pelan V60 perlu sampai 0,5 detik, bukan 0,03. */
    private fun keIntiCepat() { try { Prosesor.tempatkan(null, true) } catch (e: Throwable) { Log.w("KameraPro", "Inti cepat", e) } }
    private var pencocokHangat = false

    /** Kanvas dan pembacanya dibuat sebelum merekam. Membuatnya saat lensa pertama kali berganti menahan utas gambar 0,2 detik. */
    private fun hangatkanPencocok() {
        val m = kini?.takeIf { it.hidup && it.tekstur != 0 } ?: return
        if (pencocokHangat || acuan != null || perekam != null) return
        pencocokHangat = true
        for (k in listOf(kirimAcuan, kirimBaru)) repeat(2) { cuplik(m, zoomCuplik(m.besar, m.rasio) * 1.5f, k.value, isiKecilNada.value) {} }
    }

    init { pencocok.execute { repeat(3) { Cuplikan.dari(bufferCuplik()) }; PencocokWarna.pemanasan() } }

    private fun bufferCuplik() = ByteBuffer.allocateDirect(Cuplikan.L * Cuplikan.T * Cuplikan.PETAK * Cuplikan.PETAK * 4).order(ByteOrder.nativeOrder())

    /** Yang menunggu GPU menyelesaikan gambar kecil, supaya utas gambar tidak ikut menunggu. */
    private val utasBaca = HandlerThread("pembaca", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val pembaca = Handler(utasBaca.looper)
    /** Satu untuk gambar lensa lama, satu untuk lensa baru, karena keduanya dikirim beruntun. */
    private val kirimAcuan = lazy(LazyThreadSafetyMode.NONE) { KanvasKirim(egl, Cuplikan.L * Cuplikan.PETAK, Cuplikan.T * Cuplikan.PETAK, pembaca) }
    private val kirimBaru = lazy(LazyThreadSafetyMode.NONE) { KanvasKirim(egl, Cuplikan.L * Cuplikan.PETAK, Cuplikan.T * Cuplikan.PETAK, pembaca) }

    /**
     * Baca bagian tengah gambar yang tampak pada [zoom], tanpa filter dan tanpa koreksi, ke [ke]. [selesai] dipanggil di utas gambar
     * setelah isinya siap, atau dengan false bila gambarnya tidak pernah sampai. Mengembalikan false bila tidak bisa dikirim sekarang.
     */
    private fun cuplik(m: Masukan, zoom: Float, k: KanvasKirim, ke: ByteBuffer, nada: Nada = m.nadaKini, selesai: (Boolean) -> Unit): Boolean {
        val potong = potonganCuplik(m.besar, m.rasio, zoom)
        return k.kirim(ke, { ada -> h.post { selesai(ada) } }) {
            pelukis.gambar(m.tekstur, m.matriks, Arah.LAYAR, k.lebar, k.tinggi, potong, 0, DAFTAR_FILTER[0], 0f, 0f, nada = nada)
        }.also { egl.pakaiKosong() }
    }

    // Aliran kecil di V60 lebih pucat daripada aliran penuhnya. Selisihnya tetap, jadi diukur sekali saat lensa itu berpindah dari yang
    // kecil ke yang penuh, lalu diingat. Sebelum pernah terukur, yang dicoba lebih dulu adalah rentang video yang salah dibaca.
    private fun kunciNada(m: Masukan) = "nada_${m.lensa}_${m.intip?.lebar}"
    private val isiKecilNada = lazy(LazyThreadSafetyMode.NONE) { bufferCuplik() }
    private val isiPenuhNada = lazy(LazyThreadSafetyMode.NONE) { bufferCuplik() }

    /** Baca gambar kecil terakhir; hasilnya dipakai [ukurNada] setelah gambar penuh pertama diambil. */
    private fun bacaKecil(m: Masukan): Boolean = m.gambar?.asal === m.intip && m.intip != null &&
        cuplik(m, zoomCuplik(m.besar, m.rasio) * 1.05f, kirimAcuan.value, isiKecilNada.value, Nada.SAMA) { kecilAda = it }
    private var kecilAda = false
    /** Gambar kecil terakhirnya sudah dibaca, tinggal menunggu gambar penuhnya. */
    private var nadaDitunggu: Masukan? = null
    private val nadaRagu = HashMap<String, Nada>()

    private fun ukurNada(m: Masukan) {
        cuplik(m, zoomCuplik(m.besar, m.rasio) * 1.05f, kirimBaru.value, isiPenuhNada.value, Nada.SAMA) { ada ->
            if (!ada || !kecilAda) return@cuplik
            kecilAda = false
            pencocok.execute {
                val n = Nada.ukur(Cuplikan.dari(isiKecilNada.value), Cuplikan.dari(isiPenuhNada.value))
                h.post {
                    buku.tulis("nada aliran kecil L${m.lensa}: ${n?.let { "%.3f x%.3f".format(java.util.Locale.ROOT, it.geser, it.kali) } ?: "tidak terbaca"}, dipakai ${m.nada?.let { "%.3f x%.3f".format(java.util.Locale.ROOT, it.geser, it.kali) } ?: "-"}")
                    if (n != null) {
                        // Satu ukuran yang jauh berbeda biasanya karena HP sempat menoleh; baru dipercaya bila terulang
                        val lalu = Nada.baca(gerak.buku.baca(kunciNada(m)))
                        val ragu = nadaRagu.put(m.lensa, n)
                        val patokan = lalu ?: m.nada
                        if (patokan == null || patokan.jarak(n) < 0.03f) gerak.buku.tulis(kunciNada(m), (lalu?.menuju(n, 0.5f) ?: n).tulis())
                        else if (ragu != null && ragu.jarak(n) < 0.03f) gerak.buku.tulis(kunciNada(m), n.tulis())
                    }
                }
            }
        }
    }

    private fun mulaiSamakan(lama: Masukan, m: Masukan) {
        // Sedikit lebih sempit dari keduanya, supaya masih ada isi yang sama walau tangan bergerak
        val a = Acuan(maxOf(zoomCuplik(lama.besar, lama.rasio), zoomCuplik(m.besar, m.rasio)) * 1.08f, m, lama.patokan)
        val k = lama.koreksi
        a.waktu = lama.waktu + tengahBaca(lama)
        acuan = a
        if (lama.masihJalan) return // [samakan] segera membaca keduanya sekaligus
        a.sibuk = cuplik(lama, a.zoom, kirimAcuan.value, isiAcuan) { ada -> if (!ada) a.sibuk = false else if (acuan === a) hitung(a, { a.gambar = Cuplikan.dari(isiAcuan, k); null }) { a.sibuk = false } }
    }

    private fun <R> hitung(a: Acuan, kerja: () -> R, terima: (R?) -> Unit) = pencocok.execute {
        keIntiCepat()
        val hasil = try { kerja() } catch (e: RuntimeException) { Log.w("KameraPro", "Menyamakan warna", e); null }
        h.post { if (acuan === a) terima(hasil) }
    }

    /** Selama dua detik pertama lensa baru terus disamakan, karena pajanan dan putihnya masih menyesuaikan diri. */
    private fun samakan(m: Masukan) {
        val a = acuan ?: return
        if (a.untuk !== m) return
        val umur = SystemClock.elapsedRealtime() - m.sejak
        val cukup = if (m === calon && !m.terukur) 2500 // jangan berhenti sebelum letaknya pasti
            else if (m.patokan) { if (a.tenang) 350 else 900 } else if (a.tenang) 1500 else 2500
        if (umur > cukup || zoomCuplik(m.besar, m.rasio) > a.zoom * 1.02f || a.gagal >= 6) {
            acuan = null
            Log.i("KameraPro", "Menyamakan lensa ${m.lensa}: ${a.berhasil} berhasil, ${a.gagal} gagal, $umur ms, ${m.cocok}")
            if (m.patokan) m.cocok = Koreksi.NETRAL
            else if (a.dariPatokan && a.tenang && umur > 900) selesaiCocok?.invoke(m.lensa, m.cocok)
            return
        }
        // Setelah lensa ini tampil pun warnanya disusulkan serapat mungkin dulu: putihnya masih menyesuaikan diri, dan 0,6x sempat tampak biru.
        // Sesudah itu cukup sesekali
        val kiniMs = SystemClock.elapsedRealtime()
        if (a.sibuk || kiniMs - a.mulai < (if (m === calon || umur < 1200) 50 else 200)) return
        a.mulai = kiniMs
        val letak = a.letak
        // Selama lensa lama masih berjalan, bandingkan dengan gambarnya yang terbaru, bukan yang diambil saat lensa mulai diganti
        val lama = kini?.takeIf { it !== m && it.masihJalan }
        val koreksiLama = lama?.koreksi ?: Koreksi.NETRAL
        var tunggu = if (lama != null) 2 else 1
        var lengkap = true
        lateinit var lanjut: () -> Unit
        fun sampai(ada: Boolean) { lengkap = lengkap && ada; if (--tunggu == 0) { if (lengkap) lanjut() else a.sibuk = false } }
        if (lama != null) { if (!cuplik(lama, a.zoom, kirimAcuan.value, isiAcuan, selesai = ::sampai)) return; a.waktu = lama.waktu + tengahBaca(lama) }
        val (pl, pt) = potonganCuplik(m.besar, m.rasio, a.zoom)
        val gerakHp = geseran(m, a.waktu, m.waktu + tengahBaca(m))
        // Kedua gambarnya dipotret hampir bersamaan, jadi goyangan tangan di antaranya kecil dan satu ukuran sudah cukup
        val serempak = abs(m.waktu + tengahBaca(m) - a.waktu) < 100_000_000L && maxOf(abs(gerakHp.first), abs(gerakHp.second)) < 0.03f
        lanjut = { if (acuan === a) terimaCuplikan(a, m, lama != null, koreksiLama, letak, pl, pt, gerakHp, serempak) }
        a.sibuk = cuplik(m, a.zoom, kirimBaru.value, isiBaru, selesai = ::sampai)
    }

    /** [m] belum terlihat dan masih jauh lebih gelap daripada lensa yang tampil. Ditunggu sampai 1,5 detik, barangkali pajanannya menyusul. */
    private fun masihGelap(a: Acuan, m: Masukan) = m === calon && !m.patokan && pudar == 0f && (a.kali > PenilaiTele.KALI || a.kali == 0f) &&
        SystemClock.elapsedRealtime() - m.sejak < if (a.kali == 0f) 900 else if (m.besar < 1f) 500 else 1500 // ultra-wide tidak punya pengganti

    private fun terimaCuplikan(a: Acuan, m: Masukan, adaLama: Boolean, koreksiLama: Koreksi, letak: Letak?, bagianX: Float, bagianY: Float, gerakHp: Pair<Float, Float>, serempak: Boolean) {
        val tebak = m.intip != null && m.nada == null && m.gambar?.asal === m.intip
        var tebakan: Nada? = null
        val dikirim = SystemClock.elapsedRealtime()
        // Lengkungannya diukur lebih dulu bila letak bersamanya sudah dikenal: hitungannya hanya beberapa milidetik, dan lensanya bisa segera tampil
        val lain = kini?.takeIf { m === calon && pudar == 0f && penstabilJalan && serempak && it.lensa != m.lensa }
        if (lain != null) penilai(lain, m).letak.let { k -> if (k != null) ukurLengkung(a, lain, m, k, gerakHp) }
        hitung(a, {
            if (adaLama) a.gambar = Cuplikan.dari(isiAcuan, koreksiLama)
            a.gambar?.let { lama ->
                val baru = Cuplikan.dari(isiBaru)
                a.kali = lama.rata / maxOf(1e-4f, baru.rata)
                a.kasar = Koreksi.kasar(lama.rata, baru.rata)
                val biasa = PencocokWarna.cocokkan(lama, baru, letak, m.awal)
                val sempit = if (tebak) PencocokWarna.cocokkan(lama, Nada.TERBATAS.pada(baru), letak, m.awal) else null
                if (biasa == null && sempit == null || !tebak) biasa
                else if (sempit == null || (biasa != null && biasa.galat < 0.8f * sempit.galat)) biasa.also { tebakan = Nada.SAMA }
                else sempit.also { tebakan = Nada.TERBATAS }
            }
        }) { r ->
            if (tebak && m.nada == null) m.nada = tebakan
            a.sibuk = false
            if (r != null && !a.pernah) { a.pernah = true; val kini = SystemClock.elapsedRealtime(); buku.tulis("L${m.lensa} pertama dicocokkan ${kini - m.sejak} ms sesudah gambar pertamanya, hitungannya ${kini - dikirim} ms${if (r.yakin && serempak) ", yakin" else ""}") }
            // Pajanannya menetap dulu; telefoto yang baru bangun memang gelap sesaat
            a.gelap = if (a.kali > PenilaiTele.KALI && m === calon && pudar == 0f && pajananSiap && SystemClock.elapsedRealtime() - m.sejak > 350) a.gelap + 1 else 0
            if (a.gelap == 2) { buku.tulis("L${m.lensa} ${"%.1f".format(java.util.Locale.ROOT, a.kali)} kali lebih gelap"); terlaluGelap?.invoke(m.lensa, a.kali) }
            fun sejajarkanBaru() {
                if (pudar != 0f || m !== calon) return
                // Lensa yang sama dengan susunan baru sudah pasti sejajar
                val sana = kini?.takeIf { it.lensa != m.lensa }
                if (sana == null) m.terukur = true else if (r?.pasti == true) sejajarkanLensa(sana, m, sejajarkan(r.letak, bagianX, bagianY, gerakHp), r.yakin && serempak)
            }
            val koreksi = r?.koreksi
            // Gambar yang nyaris hitam tidak bisa dicocokkan; jangan menyerah sebelum diputuskan apakah lensanya jadi dipakai
            if (koreksi == null) {
                if (!masihGelap(a, m)) a.gagal++
                a.letak = r?.letak; a.lalu = null
                if (r != null) sejajarkanBaru() // warnanya tidak bisa disamakan, tetapi letaknya ketemu
                // Bagian hitam yang sudah hilang tidak bisa dicocokkan, tetapi lensanya jangan tampil gelap begitu saja
                if (a.berhasil == 0 && m === calon && pudar == 0f && !m.patokan && !m.awal.berarti) { m.cocok = a.kasar; m.koreksi = a.kasar }
                return@hitung
            }
            a.gagal = 0
            a.berhasil++
            a.tenang = a.lalu?.selisih(koreksi)?.let { it < 0.05f } == true
            a.lalu = koreksi
            a.letak = r.letak.takeIf { r.pasti }
            // Antara 0,6x dan 3x tanpa lewat lensa utama: condong ke catatan lama supaya selisih kecil tidak menumpuk
            m.cocok = if (a.dariPatokan || m.patokan || !m.awal.berarti) koreksi else koreksi.menuju(m.awal, 0.4f)
            if (pudar == 0f && m === calon) { // belum terlihat, langsung pas
                m.koreksi = m.cocok
                sejajarkanBaru()
            }
        }
    }

    /** Jarak fokus terakhir yang dilaporkan tiap lensa, dalam diopter. */
    val jarakFokus = ConcurrentHashMap<String, Float>()

    /**
     * Geseran lensa yang lebih lebar supaya cocok dengan lensa yang lebih sempit. Dua lensanya melihat dari tempat yang sedikit berbeda,
     * jadi letaknya bergantung pada jarak bendanya. Yang dipakai lebih dulu adalah yang baru saja terukur ([LetakTerakhir]), lalu catatan
     * menurut jarak fokus lensa yang sedang tampil ([kelompokJarak]). Keduanya tetap diperiksa pada setiap pergantian ([PenilaiLetak]).
     */
    private val letakLensa = HashMap<String, Sejajar>()
    private val letakTerakhir = LetakTerakhir()
    private fun pasangan(a: Masukan, m: Masukan) = listOf(a, m).sortedBy { it.besar }.joinToString { "%s %.2f %.3f".format(java.util.Locale.ROOT, it.lensa, it.besar, it.rasio) }
    private fun kunciLetak(pasangan: String, lensa: String) = "$pasangan $lensa j${kelompokJarak(jarakFokus[lensa] ?: 0f)}"
    private fun letakDikenal(a: Masukan, m: Masukan): Sejajar? {
        val p = pasangan(a, m)
        letakTerakhir.cari(p, a.lensa, jarakFokus[a.lensa], SystemClock.elapsedRealtime())?.let { return it }
        val kunci = kunciLetak(p, a.lensa)
        return letakLensa[kunci] ?: letakTersimpan.getOrPut(kunci) { Sejajar.baca(gerak.buku.baca("letak3_$kunci")) ?: Sejajar.PAS }.takeIf { it !== Sejajar.PAS }
    }
    private val letakTersimpan = HashMap<String, Sejajar>()
    private fun penilai(a: Masukan, m: Masukan) = m.penilai ?: PenilaiLetak(letakDikenal(a, m), skalaDikenal(pasangan(a, m))).also { m.penilai = it }
    /** Perbandingan besar kedua lensa, dirata-rata dari pergantian-pergantian sebelumnya. */
    private val skalaPasangan = HashMap<String, Float?>()
    private fun skalaDikenal(p: String) = skalaPasangan.getOrPut(p) { gerak.buku.baca("skala_$p")?.toFloatOrNull() }

    /** [s] = letak gambar [m] terhadap [a] yang baru terukur. Ukuran berulang dirata-rata supaya tujuannya tidak ikut bergetar. */
    private fun sejajarkanLensa(a: Masukan, m: Masukan, s: Sejajar, yakin: Boolean) {
        val banding = a.besar / m.besar
        val ini = if (banding < 1f) s.kebalikan(banding * m.rasio / a.rasio, banding) else s
        // Letak yang salah membuat gambarnya melompat dan berbayang, lebih buruk daripada tidak disejajarkan
        val n = penilai(a, m); val lalu = n.letak
        n.terima(ini, yakin)
        Log.i("KameraPro", "Letak ${a.lensa}-${m.lensa}: ${ini.ringkas}${if (yakin) ", yakin" else ""}${if (n.terukur) "" else ", belum pasti"}")
        val k = n.letak
        if (k == null) { if (lalu != null) { buku.tulis("letak ${lalu.ringkas} terbantah, terukur ${ini.ringkas}"); pasangLetak(a, m, Sejajar.PAS) }; return }
        if (!n.terukur) return
        if (lalu != null && !m.terukur && lalu.jarak(k) > 0.01f) buku.tulis("letak ${lalu.ringkas} diperbaiki menjadi ${k.ringkas}")
        val p = pasangan(a, m)
        letakTerakhir.catat(p, k, SystemClock.elapsedRealtime(), jarakFokus)
        if (n.sepakat && !n.tercatat) {
            n.tercatat = true
            val baru = skalaDikenal(p)?.let { it + (k.skala - it) * 0.3f } ?: k.skala
            skalaPasangan[p] = baru
            gerak.buku.tulis("skala_$p", baru.toString())
        }
        if (n.sepakat) for (l in listOf(a.lensa, m.lensa)) {
            val kunci = kunciLetak(p, l)
            letakLensa[kunci] = k
            if ((letakTersimpan[kunci] ?: Sejajar.PAS).jarak(k) > 0.002f) { letakTersimpan[kunci] = k; gerak.buku.tulis("letak3_$kunci", k.tulis()) }
        }
        m.terukur = true
        pasangLetak(a, m, k)
    }

    private fun pasangLetak(a: Masukan, m: Masukan, k: Sejajar) {
        if (a.besar < m.besar) a.tuju = k else { m.sejajar = k; m.bobot = 1f }
    }

    // Selisih letak bagian demi bagian ([Lengkung]). Yang dilengkungkan selalu lensa yang lebih lebar, seperti pada [Masukan.sejajar]:
    // sebelum lensa yang lebih sempit tampil gambarnya berangsur menyamai gambar lensa itu, dan setelah ia sendiri tampil berangsur kembali.
    private class LengkungLalu(val isi: Lengkung, val saat: Long, val arah: Pair<Float, Float>)
    /** Yang terakhir terukur untuk tiap pasangan lensa. */
    private val lengkungLalu = HashMap<String, LengkungLalu>()

    private fun ukurLengkung(a: Acuan, lama: Masukan, m: Masukan, k: Sejajar, gerakHp: Pair<Float, Float>) {
        val lebar = if (m.besar < lama.besar) m else lama
        val banding = lama.besar / m.besar
        val (bagianX, bagianY) = potonganCuplik(m.besar, m.rasio, a.zoom)
        val (luasX, luasY) = potonganCuplik(lebar.besar, lebar.rasio, a.zoom)
        val l = letakLebar(k, lebar === m, banding * m.rasio / lama.rasio, banding, bagianX, bagianY, gerakHp)
        val isi = FloatArray(2 * KISI_X * KISI_Y)
        val mirip = FloatArray(2)
        hitung(a, {
            IntiLengkung.hitung(if (lebar === m) isiBaru else isiAcuan, if (lebar === m) isiAcuan else isiBaru, l.x, l.y, l.skala, isi, mirip)
            Lengkung.dari(isi, mirip, k, luasX, luasY)
        }) { q ->
            Log.i("KameraPro", "Lengkung ${lama.lensa}-${m.lensa}: mirip %.2f menjadi %.2f, terjauh %.1f%%".format(java.util.Locale.ROOT, mirip[0], mirip[1], (q?.terjauh ?: 0f) * 100))
            if (pudar != 0f || m !== calon || lama !== kini) return@hitung
            if (q == null) { a.lengkungGagal = true; return@hitung }
            m.lengkungBaru = true
            if (lebar.lengkung == null) lebar.sejakLengkung = SystemClock.elapsedRealtime()
            lebar.lengkung = q
            lengkungLalu[pasangan(lama, m)] = LengkungLalu(q, SystemClock.elapsedRealtime(), gerak.jumlahGeseran())
        }
    }

    /** Lensa yang lebih lebar akan segera tampil lagi: pakai lengkungan yang terukur beberapa detik lalu, digeser menurut putaran HP sejak itu. */
    private fun ingatLengkung(lama: Masukan, m: Masukan) {
        if (!penstabilJalan || m.besar >= lama.besar) return
        val i = lengkungLalu[pasangan(lama, m)]?.takeIf { SystemClock.elapsedRealtime() - it.saat < 30_000 } ?: return
        val f = gerak.fokus(m.lensa.toIntOrNull()?.and(15) ?: 15) / 2
        val (x, y) = gerak.jumlahGeseran()
        val dx = (x - i.arah.first) * f / m.luasX / i.isi.luasX
        val dy = -(y - i.arah.second) * f / m.luasY / i.isi.luasY
        if (maxOf(abs(dx), abs(dy)) < 0.3f) m.lengkung = i.isi.bergeser(dx, dy)
    }

    /** Pergeseran isi gambar [m] (bagian gambarnya) karena HP berputar di antara dua saat menurut jam sensor. */
    private fun geseran(m: Masukan, dari: Long, sampai: Long): Pair<Float, Float> =
        gerak.geseran(dari, sampai).let { (x, y) ->
            val f = gerak.fokus(m.lensa.toIntOrNull()?.and(15) ?: 15) / 2
            (x * f / m.luasX).coerceIn(-0.25f, 0.25f) to (y * f / m.luasY).coerceIn(-0.25f, 0.25f)
        }

    /** Pengguna mengatur terang atau warna sendiri; jangan dilawan. */
    fun berhentiSamakan() { h.post { acuan?.untuk?.let { if (it.patokan) it.cocok = Koreksi.NETRAL }; acuan = null } }

    private fun susulkan(m: Masukan, dt: Float) {
        val sedang = acuan?.untuk === m
        val ke = if (sedang) m.cocok else m.cocok.sebagian(bobotTerang, bobotRona)
        m.koreksi = m.koreksi.menuju(ke, 1f - exp(-dt / if (sedang) 0.05f else 0.5f))
    }

    // ---- Kamera ----

    /**
     * Permukaan baru untuk kamera.
     * @param dasar zoom lensa itu terhadap lensa utama
     * @param menyatu lebur halus dari gambar yang sedang tampil
     * @param patokan lensa ini menjadi patokan warna bagi yang lain
     * @param awal koreksi warna yang diingat dari pemakaian sebelumnya
     * @param jenis lihat [JenisAliran]
     * @param tahan banyaknya bingkai yang perlu ditahan; 0 = gambarnya disalin lewat SurfaceTexture, 1 = cukup bingkai terakhir
     * @param bertumpuk kamera sebelumnya masih mengirim gambar sampai lensa ini tampil, lihat [tergantikan]
     */
    fun masukan(lebar: Int, tinggi: Int, dasar: Float, menyatu: Boolean, lensa: String, patokan: Boolean, awal: Koreksi, pandang: Pandangan, tahan: Int, jenis: JenisAliran, bertumpuk: Boolean, kecil: Size? = null): Pair<Surface, Surface?> {
        var hasil: Pair<Surface, Surface?>? = null
        tunggu {
            bersiapGanti(bertumpuk, tahan)
            val m = buatMasukan(lebar, tinggi, dasar, menyatu, lensa, patokan,
                kini?.takeIf { !menyatu && it.lensa == lensa && !patokan }?.koreksi ?: awal, pandang, tahan, jenis, kecil) // lensa sama, hanya ganti mode
            // Tanpa lensa lain yang berjalan, gambar penuhnya langsung dipakai; aliran kecilnya baru berguna saat lensa ini dibangunkan lagi
            if (!bertumpuk) { m.penuh = true; m.lewatKecil = false; m.bolehPenuh = true }
            buku.tulis("minta lensa $lensa, $lebar x $tinggi${if (m.intip != null) ", kecil ${kecil?.width} x ${kecil?.height}" else ""}")
            mulaiTunggu(m)
            hasil = m.surface to m.intip?.surface
        }
        return hasil ?: throw Terlambat()
    }

    /** Rapikan pergantian lensa yang belum selesai, sebelum lensa berikutnya dipasang. */
    private fun bersiapGanti(bertumpuk: Boolean, tahan: Int) {
        baru?.let(::hapus)
        // Lensa diganti lagi sebelum peleburan selesai: pertahankan yang paling terlihat.
        calon?.let { c -> if (pudar > 0.5f || bertumpuk) { kini?.let(::tinggalkan); kini = c } else tinggalkan(c) }
        baru = null
        calon = null
        pudar = 0f
        pajananSiap = false
        kini?.bertumpuk = bertumpuk
        kini?.dilepas = false
        kini?.tuju = null
        if (tahan <= 1) penstabil?.lepasTahanan()
        pengembalian.tandai()
        pengembalian.kembalikan(20_000_000L)
        acuan = null
        bobotTerang = 1f
        bobotRona = 1f
    }

    private fun mulaiTunggu(m: Masukan) {
        m.diminta = SystemClock.elapsedRealtime().let { kini -> mulaiGanti.takeIf { kini - it < 5000 } ?: kini }
        hilangAwal = hilang
        baru = m
        if (modeSinema) { pengenal.tunda = SystemClock.elapsedRealtime() + 600; pengenal.hentikanKedalaman() }
        jadwalkan()
    }

    private fun buatMasukan(lebar: Int, tinggi: Int, dasar: Float, menyatu: Boolean, lensa: String, patokan: Boolean, awal: Koreksi, pandang: Pandangan, tahan: Int, jenis: JenisAliran, kecil: Size?): Masukan {
        lateinit var m: Masukan
        // Selain yang ditahan: satu tampil, dua masih dibaca GPU, sisanya (hampir 0,4 detik) boleh antre bila utas gambar terlambat.
        // Memorinya baru dipakai saat dibutuhkan.
        val penampung = if (tahan > 0) try { Penampung(lebar, tinggi, tahan + 14, jenis, pompa) { gambarPenuh(m) } } catch (e: RuntimeException) { Log.w("KameraPro", "Penampung", e); null } else null
        // Lensa ini bisa tampil dan terekam dulu dari aliran kecilnya, jadi jumlahnya sama longgarnya; satu gambarnya hanya 1 sampai 2 MB
        val intip = if (kecil == null || penampung == null) null else try { Penampung(kecil.width, kecil.height, tahan + 20, JenisAliran.LAYAR, pompa) { if (m.penuh) m.intip?.buang() else bingkai(m) } } catch (e: RuntimeException) { Log.w("KameraPro", "Aliran kecil", e); null }
        val t = if (penampung == null) teksturKamera() else 0
        val st = if (penampung == null) SurfaceTexture(t).apply { setDefaultBufferSize(lebar, tinggi) } else null
        m = Masukan(t, st, penampung, penampung?.surface ?: Surface(st), tinggi.toFloat() / lebar, dasar, menyatu, lensa, patokan, awal, pandang, intip)
        m.panjang = lebar
        if (intip != null) m.nada = Nada.baca(gerak.buku.baca(kunciNada(m)))
        st?.setOnFrameAvailableListener({ bingkai(m) }, h)
        return m
    }

    private fun gambarPenuh(m: Masukan) {
        // Sisa gambar dari sebelum lensa ini diistirahatkan; yang ditunggu gambar kecilnya
        if (!m.bolehPenuh) { m.penampung?.buang(); return }
        if (!m.penuh) {
            nadaDitunggu = m.takeIf { it.intip != null && egl.pakaiKosong() && bacaKecil(it) }
            m.penuh = true
            m.intip?.let { it.buang(); it.kosongkan() }
            buku.tulis("L${m.lensa} gambar penuh pertama")
        }
        bingkai(m)
        // Gambar penuhnya bisa belum terambil; jangan sampai gambar kecil dibandingkan dengan dirinya sendiri
        if (nadaDitunggu === m && m.gambar != null && m.gambar?.asal !== m.intip) { nadaDitunggu = null; ukurNada(m) }
    }

    /** Aliran penuh lensa terakhir akan diminta, jadi gambarnya boleh diterima. */
    fun mintaPenuh() { h.post { (baru ?: calon ?: kini)?.bolehPenuh = true } }

    // ---- Lensa siaga ----

    /** Lensa yang kameranya tetap terbuka tetapi sedang tidak mengirim gambar, sehingga bisa tampil lagi seketika. */
    private var lensaSiaga: Masukan? = null
    /** Lensa yang akan siaga begitu gambarnya selesai memudar. */
    private var akanSiaga: Masukan? = null

    /** Permukaan lensa yang akan disiagakan sudah tidak ada, jadi kameranya tidak berguna lagi. */
    @Volatile var siagaHilang: ((Surface) -> Unit)? = null

    /** Lensa dengan permukaan [s] berhenti mengirim gambar, tetapi kameranya tidak ditutup. */
    fun istirahatkan(s: Surface) {
        h.post {
            val m = (listOfNotNull(kini, calon, baru) + pensiun).firstOrNull { it.surface === s }
            if (m == null) { siagaHilang?.invoke(s); return@post }
            if (m === kini || m === calon) akanSiaga = m else { pensiun -= m; if (baru === m) baru = null; parkir(m) }
        }
    }

    private fun parkir(m: Masukan) {
        if (akanSiaga === m) akanSiaga = null
        lensaSiaga?.takeIf { it !== m }?.let(::hapus)
        if (nadaDitunggu === m) nadaDitunggu = null
        m.gambar?.let(pengembalian::lepas)
        m.ulang()
        m.penampung?.buang()
        m.intip?.buang()
        buangSisa(m)
        lensaSiaga = m
        pengembalian.tandai()
        // Belasan gambar 4K memakan ratusan MB. Dikembalikan setelah yang masih ditahan penstabil selesai dipakai.
        h.postDelayed({ if (lensaSiaga === m) m.penampung?.kosongkan() }, 700)
    }

    /**
     * SurfaceTexture tidak mengabarkan gambar berikutnya selama masih ada satu yang belum diambil, jadi sisa dari sebelum lensanya
     * diistirahatkan harus diambil dulu.
     */
    private fun buangSisa(m: Masukan) {
        val st = m.st ?: return
        egl.pakaiKosong()
        try { st.updateTexImage() } catch (e: RuntimeException) { Log.w("KameraPro", "Membuang sisa gambar", e) }
    }

    /** Lensa ini tidak dipakai lagi. Yang akan siaga disimpan, bukan dibuang. */
    private fun tinggalkan(m: Masukan) { if (m === akanSiaga) parkir(m) else hapus(m) }

    /** Permukaan untuk lensa yang dibuka sebelum dibutuhkan. */
    fun masukanSiaga(lebar: Int, tinggi: Int, dasar: Float, lensa: String, patokan: Boolean, awal: Koreksi, pandang: Pandangan, tahan: Int, jenis: JenisAliran, kecil: Size?): Pair<Surface, Surface?> {
        var hasil: Pair<Surface, Surface?>? = null
        tunggu {
            lensaSiaga?.let(::hapus)
            val m = buatMasukan(lebar, tinggi, dasar, true, lensa, patokan, awal, pandang, tahan, jenis, kecil)
            m.dariSiaga = true
            lensaSiaga = m
            hasil = m.surface to m.intip?.surface
        }
        return hasil ?: throw Terlambat()
    }

    /** Lensa siaga dengan permukaan [s] dipakai lagi. False bila permukaannya sudah tidak ada. */
    fun bangunkan(s: Surface, tahan: Int): Boolean {
        var bisa = false
        tunggu {
            bersiapGanti(true, tahan)
            val m = lensaSiaga?.takeIf { it.surface === s } ?: return@tunggu
            lensaSiaga = null
            m.penampung?.lupakan()
            m.intip?.lupakan()
            buangSisa(m)
            // Jarak yang dilaporkan lensa lain untuk benda yang sama: dari pasangannya kelak diketahui kapan bendanya terlalu dekat untuk telefoto
            val fokus = kini?.lensa?.let { l -> jarakFokus[l]?.let { ", L$l berfokus di %.2f dpt".format(java.util.Locale.ROOT, it) } } ?: ""
            buku.tulis("bangunkan lensa ${m.lensa}$fokus")
            mulaiTunggu(m)
            bisa = true
        }
        return bisa
    }

    /** Kamera lensa siaga akan ditutup. */
    fun lepasLensaSiaga() { h.post { lensaSiaga?.let(::pensiunkan); lensaSiaga = null; akanSiaga = null } }

    /** Utas GPU tidak sempat menyiapkan permukaan. */
    class Terlambat : RuntimeException("Utas GPU sibuk")

    /** Lensa yang sudah digantikan tetapi kameranya belum selesai ditutup; permukaannya baru boleh dilepas sesudah itu. */
    private val pensiun = ArrayList<Masukan>()
    /** Lensa lama tidak dibutuhkan lagi: kameranya boleh ditutup, lalu panggil [buangPensiun]. */
    @Volatile var tergantikan: ((Surface) -> Unit)? = null
    /** Peleburan dua lensa sedang berjalan; sesudahnya [selesaiLebur] dipanggil. */
    val melebur get() = pudar > 0f
    @Volatile var selesaiLebur: (() -> Unit)? = null
    /** Lensa terakhir sudah mengirim gambar ukuran penuh, walau mungkin belum sempat diolah. */
    val sudahPenuh get() = (baru ?: calon ?: kini)?.let { it.penuh || it.penampung?.pernahDatang == true } != false

    /** Yang tampil sekarang sudah gambar dari [s], tanpa campuran lensa sebelumnya. */
    fun sedangTampil(s: Surface?) = s != null && kini?.surface === s

    /** Gambar lensa berikutnya sudah datang tetapi belum tampil. */
    val adaCalon get() = calon != null || baru?.sumber?.pernahDatang == true

    /**
     * Yang baru saja pensiun dibiarkan dulu: kabar penutupan kamera lain bisa datang tepat sebelum [istirahatkan] sempat menyelamatkannya.
     * Ia dibuang pada panggilan berikutnya.
     */
    fun buangPensiun() {
        h.post {
            val kini = SystemClock.elapsedRealtime()
            val buang = pensiun.filter { kini - it.pensiunSejak >= 500 }
            if (buang.isEmpty()) return@post
            ukurLama("buang lensa lama") { egl.pakaiKosong(); buang.forEach(::hapus); pensiun.removeAll(buang.toSet()); pengembalian.tandai() }
        }
    }
    private fun pensiunkan(m: Masukan) {
        m.pensiunSejak = SystemClock.elapsedRealtime()
        pensiun += m
        h.postDelayed({ buangPensiun() }, 4000) // biasanya lebih cepat, saat kameranya selesai ditutup
    }

    /**
     * Batalkan lensa yang belum tampil karena pengguna kembali ke lensa [lama]. False bila sudah terlanjur berganti, atau bila peleburannya
     * sudah mulai dan tidak [paksa].
     */
    fun batalkanBaru(lama: String, paksa: Boolean): Boolean {
        var bisa = false
        tunggu {
            if (kini?.lensa != lama || (pudar > 0f && !paksa)) return@tunggu
            listOfNotNull(baru, calon).forEach(::pensiunkan)
            baru = null
            calon = null
            pudar = 0f
            acuan = null
            kini?.bertumpuk = false
            kini?.tuju = null
            pajananSiap = true
            bisa = true
        }
        return bisa
    }

    private fun hapus(m: Masukan) {
        if (nadaDitunggu === m) nadaDitunggu = null
        if (akanSiaga === m) akanSiaga = null
        m.penampung?.let { p ->
            m.gambar?.let(pengembalian::lepas)
            m.gambar = null
            p.tutup()
            m.intip?.tutup()
            return
        }
        m.st?.setOnFrameAvailableListener(null)
        m.surface.release()
        m.st?.release()
        GLES30.glDeleteTextures(1, intArrayOf(m.tekstur), 0)
    }

    private val pompa by lazy(LazyThreadSafetyMode.NONE) { Pompa(h).also { it.tahan = ::sinemaPenuh } }
    private val pengembalian = Pengembalian()

    /** Buffer kamera tidak bisa dipakai langsung oleh GPU; pemilik harus membuka kamera lagi dengan tahan = 0. */
    @Volatile var tanpaSalinGagal: (() -> Unit)? = null

    /** Ambil bingkai berikutnya dari [m]. False bila belum ada. */
    private fun ambil(m: Masukan): Boolean {
        val p = m.sumber
        if (p == null) {
            val st = m.st ?: return false
            try { st.updateTexImage() } catch (e: RuntimeException) { return false }
            st.getTransformMatrix(m.matriks)
            m.stempel = st.timestamp
            return true
        }
        if (p.penuh && p.menunggu == 0) pengembalian.kembalikan(40_000_000L)
        val g = try { p.ambil() } catch (e: TanpaSalinGagal) {
            Log.w("KameraPro", "Buffer kamera ditolak GPU")
            p.tutup()
            tanpaSalinGagal?.invoke()
            null
        }
        if (g == null) return false
        m.gambar?.let(pengembalian::lepas)
        m.gambar = g
        g.lensa = m.lensa
        m.tekstur = g.tekstur
        m.stempel = g.waktu
        m.pandang.matriks.copyInto(m.matriks)
        return true
    }

    private val penimbang = Penimbang()
    private var dilewati = 0
    private var susulan = false
    /** Semua gambar sedang dipegang: kembalikan begitu GPU selesai membacanya, tanpa menunggu gambar berikutnya yang tidak bisa datang. */
    private fun susulkanKembali(p: Penampung) {
        if (susulan || p.ditutup || !p.penuh) return
        susulan = true
        h.postDelayed({ susulan = false; pengembalian.kembalikan(); susulkanKembali(p) }, 8)
    }

    /** Aplikasi tidak tampil: kembalikan memori buffer yang sedang kosong. */
    fun istirahat() { h.post { akhiriBeku() }; h.postDelayed({ listOfNotNull(kini, calon, baru).forEach { it.penampung?.kosongkan() } }, 600) }

    // ---- Bingkai yang hilang selama merekam ----

    /** [hilang] = bingkai yang seharusnya dikirim kamera tetapi tidak pernah sampai; [antre] = bagian waktu GPU atau perekam tertinggal. */
    class HasilRekam(val bingkai: Int, val hilang: Int, val antre: Float, val langsung: Boolean, val rinci: String,
                     /** Gambar yang datang dan yang hilang dari tiap lensa selama ia bekerja sendirian. */
                     val perLensa: Map<String, Pair<Int, Int>>)
    @Volatile var hasilRekam: HasilRekam? = null
        private set
    private var fpsHitung = 0 // 0 = tidak sedang menghitung
    private var hitungan = 0
    private var hilang = 0
    private var diisi = 0
    /** Yang hilang dalam tiga detik pertama rekaman. */
    private var hilangMula = 0
    private val perLensa = HashMap<String, IntArray>()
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
        rincian.ulang()
        penimbang.ulang()
        dilewati = 0
        hitungan = 0; hilang = 0; diisi = 0; hilangMula = 0; tertinggal = 0; pegang = 0
        perLensa.clear()
        kirimMs = 0f; tampilMs = 0f
        lensaLalu = null
        tampilSinema = 0; lewatSinema = 0; pengenal.tanpaPeta = 0; jejakSinema = null
        rincianSinema.ulang()
        layarRekam.ulang()
        if (fps > 0) { pengukurGpu.ulang(); if (rekamAda) utasRekam.ulang() }
    }

    private fun rangkumHitungan(): HasilRekam? {
        val n = hitungan
        if (n == 0) return null
        fun d(v: Float?) = v?.let { "%.1f".format(it) } ?: "?"
        val p = (calon ?: kini)?.penampung
        val sendiri = rekamAda && utasRekam.gpu != null
        val rinci = "GPU ${d(if (sendiri) utasRekam.gpu else pengukurGpu.rata(0))}+${d(pengukurGpu.rata(1))} ms, tunggu ${d(if (sendiri) utasRekam.tungguMs else kirimMs / n)}+${d(tampilMs / n)} ms, antre ${tertinggal * 100 / n}%" +
            (if (p != null) ", pegang $pegang/${p.maks}" else "") + (if (diisi > 0) ", diisi $diisi" else "") + ", bintik ${"%.3f".format(java.util.Locale.ROOT, (calon ?: kini)?.let(::derauKini) ?: 0f)}" + (if (dilewati > 0) ", dilewati $dilewati" else "") + (if (hilangMula > 0) ", $hilangMula hilang di awal" else "") +
            (if (tampilSinema > 0) ", Sinematik $tampilSinema jadi $lewatSinema dilewati, GPU efek ${d(pengukurGpu.rata(2))}+${d(pengukurGpu.rata(3))} ms, $catatan, ${pengenal.catatan}" else "") +
            (if (perLensa.size > 1) perLensa.entries.joinToString("") { (l, c) -> ", lensa $l hilang ${c[1]} dari ${c[0] + c[1]}" } else "")
        return HasilRekam(n, hilang, tertinggal.toFloat() / n, langsung, rinci, perLensa.mapValues { it.value[0] to it.value[1] })
    }

    /** Hitung bingkai yang datang tanpa merekam. */
    fun mulaiHitung(fps: Int) = tunggu { aturHitungan(fps) }
    fun selesaiHitung(): HasilRekam? { var r: HasilRekam? = null; tunggu { r = rangkumHitungan(); fpsHitung = 0 }; return r }

    private fun catatHilang(m: Masukan) {
        val fps = fpsHitung
        if (fps == 0) return
        if (lensaLalu === m) {
            // Yang sengaja dilewati untuk mengejar sudah dihitung sendiri
            val n = Math.round((m.stempel - stempelLalu) * fps / 1e9).toInt() - lewatIni
            if (n in 2..fps) {
                hilang += n - 1
                buku.tulis("L${m.lensa} hilang ${n - 1}, dipotret ${dipotret(m.lensa, stempelLalu, m.stempel)}, pegang ${m.sumber?.dipegang}/${m.sumber?.maks}, antre ${m.sumber?.menunggu}, diolah ${(m.tiba - m.datang) / 1_000_000} ms sesudah datang, rana ${"%.1f".format(java.util.Locale.ROOT, catatan(m.lensa).pajanan / 1e6)} ms" +
                    (if (baru != null) ", membuka lensa" else if (calon != null) ", dua lensa" else if (pensiun.isNotEmpty()) ", menutup lensa" else lensaSiaga?.let { ", L${it.lensa} siaga" } ?: "") + (if (modeSinema) ", kedalaman ${pengenal.saatIni()}" else ""))
            }
            // Sekitar pergantian lensa kameranya memang berat; itu bukan ukuran kesanggupan lensa ini
            if (calon == null && baru == null && SystemClock.elapsedRealtime() - m.sendiri > 3000)
                perLensa.getOrPut(m.lensa) { IntArray(2) }.let { it[0]++; if (n in 2..fps) it[1] += n - 1 }
        }
        lewatIni = 0
        lensaLalu = m
        stempelLalu = m.stempel
        hitungan++
        if (hitungan + hilang <= 3 * fps) hilangMula = hilang
        if ((m.penampung?.menunggu ?: 0) > 0) tertinggal++
        m.penampung?.let { pegang = maxOf(pegang, it.dipegang) }
    }

    /** Lama menunggu perekam atau layar menerima gambar. */
    private fun lamaTukar(o: Keluaran): Float { val t = System.nanoTime(); kirim(o); return (System.nanoTime() - t) / 1e6f }

    /** Kamera yang bingkainya menentukan irama rekaman. Selama dua lensa berjalan, hanya satu yang boleh menggerakkannya. */
    private fun pemandu(): Masukan? { val a = kini; val b = calon; return if (b != null && (pudar > 0f || a == null || !a.masihJalan)) b else a }

    private fun bingkai(m: Masukan) {
        if (m !== baru && m !== kini && m !== calon) {
            m.sumber?.buang()
            if (m === lensaSiaga) buangSisa(m)
            return
        }
        if (fpsHitung > 0) rincian.mulai()
        egl.pakaiKosong()
        rincian.ukur("kembalikan") { pengembalian.kembalikan() }
        m.sumber?.let { p ->
            // Tanpa rekaman tidak ada yang perlu diselamatkan: layar selalu mengejar gambar terbaru
            if (perekam == null) p.sisakan(2)
            else if (m === pemandu()) {
                val dulu = penimbang.kewalahan
                val direkam = if (rekamAda) utasRekam.menunggu else 0
                val n = penimbang.lewatkan(System.nanoTime(), p.menunggu + direkam, p.penuh, maxOf(p.umurAntrean, if (rekamAda) utasRekam.umur else 0L))
                if (n > 0) { val m1 = p.sisakan(maxOf(0, p.menunggu - n)); dilewati += m1; if (m1 < n && direkam > 0) dilewati += utasRekam.lewati(n - m1) }
                // Sinematik mengejar dengan melewati satu gambar di antara dua, yang lalu diisi. Kalau antreannya dibiarkan penuh, kameranya
                // membuang beberapa gambar berturut-turut, dan layar serta ganti lensa tertinggal sampai satu detik.
                else if (modeSinema && p.menunggu >= KEJAR) { lewatIni = p.sisakan(p.menunggu - 1); dilewati += lewatIni }
                if (penimbang.kewalahan != dulu) buku.tulis(if (dulu) "HP kembali mengejar, $dilewati gambar dilewati" else "HP tertinggal, antrean dipendekkan")
            }
            // Lensa yang belum tampil cukup diikuti sejauh ketertinggalan lensa yang tampil, supaya waktunya tetap sejajar
            else p.sisakan(maxOf(2, pemandu()?.sumber?.menunggu ?: 0))
        }
        if (!rincian.ukur("ambil") { ambil(m) }) return
        beku?.let { if (it.tahap == 1 && m in it.lama) { pengembalian.tandai(); return } } // gambarnya sudah dibekukan
        zoomBingkai(m)?.let { m.zoom = it }
        m.waktu = waktuSensor(m)
        m.tiba = System.nanoTime()
        m.datang = m.gambar?.tiba ?: m.tiba
        val perjalanan = m.datang - waktuPerekam(m.stempel)
        m.perjalanan = if (m.perjalanan == 0L || abs(perjalanan - m.perjalanan) > 60_000_000L) perjalanan else m.perjalanan + (perjalanan - m.perjalanan) / 16
        if (m === baru) {
            baru = null
            m.sejak = SystemClock.elapsedRealtime()
            buku.tulis("L${m.lensa} gambar pertama")
            if (kini == null || !m.menyatu) {
                kini?.let(::hapus)
                kini = m
                m.sendiri = SystemClock.elapsedRealtime()
                jejak = null
                gerakZoom.lompat(gerakZoom.tujuan)
            } else {
                calon = m
                kini?.let { a -> mulaiSamakan(a, m); penilai(a, m).letak?.let { pasangLetak(a, m, it); ingatLengkung(a, m) } }
            }
        }
        rincian.ukur("samakan") { samakan(m) }
        bingkaiMasuk++
        val memandu = m === pemandu()
        if (memandu) { kameraLalu = SystemClock.elapsedRealtime(); layarRekam.perjalanan = m.perjalanan; catatHilang(m) }
        beku?.let {
            // Kamera berikutnya baru ditampilkan setelah terangnya pas
            val umur = SystemClock.elapsedRealtime() - m.sejak
            if (it.tahap == 1 && ((pajananSiap && umur > 60) || umur > 500)) { it.tahap = 2; penstabil?.mulaiLagi() }
        }
        if (memandu && beban != Beban.KAMERA && beku?.tahap != 1) { val t = System.nanoTime(); lukis(m); if (!modeSinema) pemacu?.lapor(System.nanoTime() - t) }
        beku?.let { if (it.tahap == 0 && it.tertangkap) bekukan(it) }
        pengembalian.tandai()
        if (!m.hidup) { m.hidup = true; bingkaiPertama() }
        m.sumber?.let(::susulkanKembali)
        rincian.selesai(m.sumber?.menunggu ?: 0)
        jadwalkan()
    }

    // ---- Animasi di antara bingkai kamera ----

    private fun perluDetak() = kini != null && (beku?.tahap == 1 || calon != null || baru?.menyatu == true || zoomBergerak || kini?.let { it.bobot > 0f } == true || !gerakZoom.selesai(detik(System.nanoTime())))

    private fun jadwalkan() {
        if (detakTerjadwal || !perluDetak()) return
        detakTerjadwal = true
        h.postDelayed({
            detakTerjadwal = false
            if (perluDetak()) { lukis(null); pengembalian.tandai(); jadwalkan() }
        }, 12)
    }

    /** Zoom paling lebar yang tepinya masih tertutup gambar [m] setelah disejajarkan. */
    private fun tersempit(m: Masukan): Float {
        if (penstabilJalan || m.bobot <= 0f) return m.besar // penstabil punya sisa gambar di tepinya
        val rasioLayar = layar?.let { it.lebar.toFloat() / it.tinggi } ?: m.rasio
        val (pl, pt) = potongan(m.rasio, rasioLayar)
        return m.besar * m.letak.butuh(pl, pt)
    }

    /**
     * @param saat waktu bingkai yang akan digambar (nanodetik, jam HP)
     * @param bingkai kamera baru saja mengirim gambar, jadi ini benar-benar akan menjadi satu bingkai
     */
    private fun majukan(dt: Float, saat: Long, bingkai: Boolean) {
        val a = kini ?: return
        val b = calon
        // Selama gambar lama masih terlihat, tampilan tidak bisa lebih lebar darinya.
        val menahan = b != null || baru?.menyatu == true
        val berikut = b ?: baru?.takeIf { it.menyatu }
        siapkanRuang(a, berikut, dt)
        // Letak yang sudah dikenal dipakai sejak lensanya diminta, jadi geserannya selesai selagi zoomnya masih berjalan
        if (berikut != null && a.tuju == null && a.besar < berikut.besar && berikut.lensa != a.lensa && berikut !== tanpaLetak) {
            a.tuju = penilai(a, berikut).letak
            if (a.tuju == null) tanpaLetak = berikut
        }
        if (berikut != null) a.dekatiTujuan(dt)
        if (!menahan) { a.tuju = null; tanpaLetak = null }
        // Sudah tampil sendirian: kembali perlahan ke letaknya sendiri. Juga selagi menunggu lensa yang lebih lebar, karena lensa itulah yang
        // nanti digeser ke letak ini; pada 3x ke 0,6x lensa utama dulu tertahan di letak pinjamannya, lalu gambarnya bergeser saat 0,6x tampil.
        if ((!menahan || berikut != null && berikut.besar < a.besar && pudar == 0f) && a.bobot > 0f) {
            a.umurSejajar += dt
            a.bobot = 1f - halus(a.umurSejajar / 0.6f)
            if (a.bobot <= 0f) a.lepasLengkung()
        }
        // Lensa yang belum terlihat langsung dilengkungkan sepenuhnya, dan ikut berubah bila letak bersamanya diperbaiki
        if (b != null && pudar == 0f) b.lengkung?.let { b.lentur.lompat(it.terhadap(b.sejajar)) }
        // Lensa yang lebih lebar belum siap: gerakannya sudah boleh dimulai memakai sebagian ruang penstabil
        val t = detik(saat)
        val mendahului = peminjam.boleh(t, gerakZoom.tujuan, a.besar, menahan) && bolehMendahului
        var (batas, sasaran) = if (bolehMendahului) batasZoomLensa(a.besar, mendahului) else tersempit(a) to 0f
        if (b != null) {
            val umur = SystemClock.elapsedRealtime() - b.sejak
            // Gambar baru baru boleh terlihat setelah pajanan, warna, dan letaknya pas
            // Dua lensa yang berjalan bersamaan membuat kamera melewatkan gambar video, jadi di sana jangan lama-lama.
            // Terang yang belum tenang tidak masalah: koreksinya terus mengikuti sesudah lensa ini tampil.
            // Selama yang datang baru gambar kecil, bebannya ringan dan boleh lebih sabar.
            val sabar = if (b.lewatKecil) 900 else if (stabil != null || perekam != null) 700 else if (a.masihJalan) 1400 else 900
            // Lensa utama adalah patokan warnanya. Yang dibangunkan dari siaga tidak perlu menunggu perbandingan, supaya 3x ke 1x segera
            // menyahut. Pajanannya melanjutkan yang terakhir, jadi sudah benar begitu kameranya melaporkannya.
            val pulang = b.patokan && b.dariSiaga && pajananSiap
            // Letak yang diingat terbantah: tunggu ukuran kedua sebentar, lalu tampil tanpa disejajarkan dan tanpa lebur
            val letak = b.terukur || penilai(a, b).letak != null
            // Belum pernah terukur: tunggu ukuran pertamanya, karena tanpa itu gambarnya melompat
            val letakSiap = b.terukur || b.dariSiaga && letak || b.dariSiaga && umur > if (b.patokan) 400 else 800
            // Letaknya baru saja diketahui dan gambarnya masih bergeser ke sana
            val menggeser = letak && a.tuju?.let { t -> a.letak.jarak(t) > 0.006f || a.melentur } == true
            // Telefoto yang baru dibuka masih mencari putihnya: di video 7.0 birunya berubah sampai lima kali lipat tepat saat ia tampil. Zoom
            // masuk tidak perlu menunggunya, karena lensa yang tampil masih bisa diperbesar; jadi lebih baik sabar sampai dua ukuran sepakat.
            val menyempit = b.besar > a.besar * 1.5f
            val warnaSiap = acuan?.let {
                it.untuk !== b || ((pulang || it.berhasil > 0 && (it.tenang || if (menyempit) umur > SABAR_WARNA else umur > (if (modeSinema) SABAR_LEBAR else sabar / 2) || b.dariSiaga && pajananSiap)) && letakSiap && !menggeser) || it.gagal >= 3
            } ?: true
            // Kembali ke lensa yang lebih lebar: sebentar saja menunggu letaknya terukur. Yang diingat dari beberapa detik lalu tidak cukup:
            // penstabil optik di kedua lensa bergerak sendiri-sendiri, dan di video 7.1 gambarnya melompat sampai 18 titik. Zoomnya tidak
            // tertahan, karena sejak tombolnya ditekan ia sudah bergerak di ruang penstabil.
            val lengkungSiap = !penstabilJalan || b.besar >= a.besar || b.lengkungBaru || umur > SABAR_LETAK || acuan?.lengkungGagal != false
            val siap = lengkungSiap && acuan?.let { it.untuk === b && b.lensa != a.lensa && masihGelap(it, b) } != true && ((pajananSiap && umur > (if (pulang) 30 else 60)) || umur > (if (b.lewatKecil) 600 else 300)) && (warnaSiap || umur > sabar + if (menggeser || !letak) 350 else 0)
            if (siap && pudar == 0f && b.bobot > 0f && !penstabilJalan) {
                // Geseran yang terlalu jauh akan membuat zoomnya memantul; cukup sejajarkan sebagian
                while (b.bobot > 0.05f && tersempit(b) > maxOf(gerakZoom.tujuan, b.besar) * 1.07f) b.bobot -= 0.05f
                b.sejajar = b.letak
                b.bobot = 1f
            }
            // Zoomnya diarahkan sampai cukup sempit untuk lensa ini. Baru dipaksa setelah gambarnya ikut terlihat.
            if (siap) sasaran = tersempit(b)
            if (pudar > 0f) batas = maxOf(batas, sasaran)
            if (siap && ruangSiap && tampil >= tersempit(b) * 0.997f) {
                // Dua gambar yang letaknya tidak pasti sama, atau HP yang sedang diayun, terlihat berbayang bila dilebur lama. Selagi zoomnya
                // melaju pun begitu: pergantian seketika tidak kentara, sedangkan gambar ganda benda dekat terlihat (0,6x ke 1x di video 6.9)
                val melaju = abs(gerakZoom.titik(detik(saat)).laju) > 0.8
                if (pudar == 0f) lamaLebur = when {
                    !letak || melaju || lajuHp(b) >= 0.02f -> LEBUR_SINGKAT
                    // Pulang dari 3x ke lensa utama: zoomnya belum bisa melebar selama dilebur, jadi satu bingkai campuran saja
                    pulang && b.besar < a.besar -> LEBUR_PULANG
                    b.besar < a.besar -> LEBUR_KELUAR
                    else -> LEBUR
                }
                pudar += langkahLebur(a, dt, saat, bingkai) / lamaLebur
            }
            if (pudar > 0f) {
                pengenal.tunda = 0L
                sejakTampil = SystemClock.elapsedRealtime()
                // Gambar terakhir lensa lama cukup untuk peleburan; kameranya langsung ditutup supaya bebannya hilang
                // Lensa ini tampil dari aliran kecilnya dulu. Gambar penuhnya baru diminta sesudah lensa lama berhenti: dua aliran 4K
                // sekaligus membuat seluruh HP tersendat sampai setengah detik.
                if (a.bertumpuk && !a.dilepas) { a.dilepas = true; if (b.lewatKecil) b.dimintaPenuh = SystemClock.elapsedRealtime(); buku.tulis("L${b.lensa} mulai tampil, letak ${(if (a.tuju != null) a else b).letak.ringkas}${if (b.terukur) "" else if (letak) " diingat" else " tak terukur"}, lengkung ${(if (a.tuju != null) a else b).let { l -> l.lengkung?.let { "%.1f%%".format(java.util.Locale.ROOT, l.lentur.kini.maxOf { v -> abs(v) } * 100) + if (b.lengkungBaru) "" else " diingat" } ?: "-" }}${if (lamaLebur == LEBUR_SINGKAT) ", tanpa lebur" else ""}, ${SystemClock.elapsedRealtime() - b.diminta} ms sejak diminta, warna ${b.koreksi.ringkas}"); tergantikan?.invoke(b.surface) }
            }
            if (pudar >= 1f) {
                if (a === akanSiaga) parkir(a) else if (a.bertumpuk) pensiunkan(a) else hapus(a)
                b.sendiri = SystemClock.elapsedRealtime()
                catatanGanti = (catatanGanti + ("${a.lensa}>${b.lensa} ${if (b.dariSiaga) "siaga" else if (b.lewatKecil) "ringan" else if (a.bertumpuk) "tumpuk" else "urut"} ${b.sejak - b.diminta}+$umur ms" +
                    (if (b.terukur) "" else if (letak) ", letak diingat" else ", letak tak terukur") + (if (perekam != null) ", hilang ${hilang - hilangAwal}" else ""))).takeLast(4)
                kini = b
                calon = null
                pudar = 0f
                selesaiLebur?.invoke()
                Log.i("KameraPro", "Lensa ${a.lensa} ke ${b.lensa}: ${if (b.dariSiaga) "dari siaga, " else ""}${if (b.lewatKecil) "ringan (penuh ${b.penuh}, diminta ${b.dimintaPenuh - b.sejak} ms)" else if (a.bertumpuk) "bertumpuk" else "berurutan"}, siap setelah $umur ms, " +
                    (if (a.tuju != null) a else b).let { "geser ${it.lensa} %.3f %.3f skala %.3f".format(java.util.Locale.ROOT, it.letak.x, it.letak.y, it.letak.skala) })
            }
        }
        tampil = gerakZoom.pada(t, batas, sasaran, mendahului && (berikut?.dariSiaga ?: peminjam.baru(t)) && !(b != null && pudar > 0f))
        tampilKini = tampil
        val bergerak = !gerakZoom.selesai(t)
        mulaiZoom?.let { (jam, awal) ->
            if (abs(gerakZoom.tujuan / awal - 1f) < 0.05f) mulaiZoom = null // berbalik sebelum sempat bergerak
            else if (abs(tampil / awal - 1f) > 0.01f) { mulaiZoom = null; buku.tulis("zoom ${"%.1f ke %.1f".format(java.util.Locale.ROOT, awal, gerakZoom.tujuan)}, bergerak ${SystemClock.elapsedRealtime() - jam} ms sesudah diminta") }
        }
        if (zoomBergerak && !bergerak || tampil >= zoomTunggu) { zoomTunggu = Float.MAX_VALUE; zoomTenang?.invoke() }
        zoomBergerak = bergerak
    }

    private val peminjam = Peminjam()

    private var leburLalu = 0L
    /**
     * Seberapa jauh peleburan maju pada langkah ini (detik). Dengan penstabil hanya bingkai sungguhan yang memajukannya: ultra-wide V60
     * mengirim gambarnya 0,15 detik lebih lambat daripada lensa utama, dan selama itu tidak ada bingkai baru. Dulu peleburannya habis di
     * masa kosong itu, sehingga di videonya gambar tajam langsung menjadi kabur dan berbintik dalam satu bingkai.
     */
    private fun langkahLebur(a: Masukan, dt: Float, saat: Long, bingkai: Boolean): Float {
        if (!penstabilJalan) return dt
        val langkah = if (pudar == 0f) 0.033f else ((saat - leburLalu) / 1e9f).coerceIn(0.01f, 0.04f)
        if (!bingkai && if (pudar == 0f) a.masihJalan else saat - leburLalu < 400_000_000L) return 0f // tunggu bingkai berikutnya, kecuali kameranya sudah berhenti
        leburLalu = saat
        return if (bingkai || pudar == 0f) langkah else 0.2f
    }
    /** Hanya penstabil biasa yang punya ruang untuk itu, termasuk di Sinematik; keluarannya tetap di dalam gambar lensanya, lihat [letakkan]. */
    private val bolehMendahului get() = penstabilJalan && (modeSinema || stabil?.first == Stabil.STABIL)

    private var lamaLebur = LEBUR
    /** Lensa yang letaknya belum pernah terukur, supaya tidak dicari lagi di setiap bingkai. */
    private var tanpaLetak: Masukan? = null
    /** Seberapa jauh isi gambar bergeser selama satu bingkai karena HP berputar, terhadap setengah tinggi yang tampil. */
    private fun lajuHp(m: Masukan) = geseran(m, m.waktu - 33_000_000L, m.waktu).let { (x, y) -> maxOf(abs(x) * m.luasX, abs(y) * m.luasY) * tampil / m.pandang.panjang }

    /**
     * Aliran 16:9 lebih sempit daripada penampung penstabil. Kalau ruang geraknya menyempit tepat saat lensa itu tampil, kamera khayal
     * yang sedang menepi terdorong sekaligus dan gambarnya melompat. Karena itu ruangnya disempitkan perlahan sejak lensa itu diminta.
     */
    private var ruang = 1f
    private var majuRuang = 0f
    private var ruangTuju = 1f
    private val ruangSiap get() = ruangTuju >= 1f || majuRuang >= 1f
    private fun siapkanRuang(a: Masukan, berikut: Masukan?, dt: Float) {
        val u = if (penstabilJalan) susunanKini() else null
        val tuju = if (u == null || berikut == null || berikut.pandang.depan != a.pandang.depan) 1f else ruangLensa(berikut.rasio, berikut.besar, u.luasX, gerakZoom.tujuan)
        if (tuju < 1f) { ruangTuju = tuju; majuRuang = minOf(1f, majuRuang + dt / 0.45f) }
        else { majuRuang = maxOf(0f, majuRuang - dt / 0.45f); if (majuRuang == 0f) ruangTuju = 1f }
        ruang = 1f - (1f - ruangTuju) * halus(majuRuang)
    }

    /** Pergantian lensa terakhir: lama sampai gambar pertama datang + lama sampai tampil, untuk ditulis di Pengaturan. */
    @Volatile var catatanGanti = emptyList<String>()
        private set
    private var hilangAwal = 0
    private var lewatIni = 0
    /** Diisi [Kamera] saat lensa mulai diganti. */
    @Volatile var mulaiGanti = 0L

    private val jamZoom = JamZoom()

    /** Gambar ke semua keluaran. [dari] = kamera yang baru mengirim bingkai, null bila hanya animasi. */
    private fun lukis(dari: Masukan?) {
        val jam = System.nanoTime()
        val irama = irama?.takeIf { penstabilJalan && beku == null }
        val tempat = if (dari != null && irama != null) irama.terima(waktuPerekam(dari.stempel)) ?: return else null
        val geser = if (dari != null && tempat != null) tempat.saat - waktuPerekam(dari.stempel) else 0L
        egl.pakaiKosong()
        beku?.let { if (it.tahap == 1) { lukisLalu = jam; lukisBeku(it, jam); return } }
        val saat = if (dari != null) jamZoom.saat(waktuPerekam(dari.stempel), jam, zoomBergerak) + geser else if (irama != null && irama.akhir != 0L) minOf(jam, irama.akhir + irama.langkah + jamZoom.jeda) else jam
        // Animasi maju menurut waktu bingkainya, bukan saat ia sempat diolah. Kalau tidak, setiap kali HP tersendat sebentar, geseran dan
        // peleburan di videonya meloncat walau gambarnya lengkap.
        val dt = if (lukisLalu == 0L) 0.016f else ((saat - lukisLalu) / 1e9f).coerceIn(0.001f, 0.1f)
        lukisLalu = maxOf(saat, lukisLalu)
        if (saat < lukisLalu - 500_000_000L) lukisLalu = saat
        majukan(dt, saat, dari != null)
        val a = kini ?: return
        susulkan(a, dt)
        calon?.let { susulkan(it, dt) }
        koreksiKini = (calon ?: a).koreksi
        val b = calon?.takeIf { pudar > 0f }
        val f = filter
        val k = kuat
        val w = (SystemClock.elapsedRealtime() % 9973) / 7.31f

        if (modeSinema != diIntiCepat || (modeSinema && ++sejakTempat >= 300)) {
            diIntiCepat = modeSinema
            sejakTempat = 0
            try { Prosesor.tempatkan(null, modeSinema) } catch (e: Throwable) { Log.w("KameraPro", "Inti cepat", e) }
        }
        if (modeSinema) efek()?.let { s -> antrekan(s, a, b, dari, jam, dt, irama, tempat, geser); return } else sinema?.lupakan()
        if (!modeSinema && penstabilJalan) { stabilkan(a, b, dari, jam, irama, tempat, geser); return }
        if (!penstabilJalan) { penstabil?.kosongkan(); jejak = null }
        if (dari != null && perekam != null && terlaluDini(waktuPerekam(dari.stempel))) return
        fun keluarkan(o: Keluaran, arah: Arah) = sumber(a, b, arah, o.lebar, o.tinggi, if (a.pandang.depan) o.cerminDepan else 0, f, k, w)

        perekam?.let { p ->
            // Saat lensa berganti tidak ada bingkai kamera; animasi mengisinya supaya video tidak tersendat.
            val mengisi = dari == null && SystemClock.elapsedRealtime() - kameraLalu > 60 && jam - jamTerakhir >= 1_000_000_000L / p.fps - 4_000_000L
            if ((dari != null || mengisi) && pakaiPerekam(p)) {
                pengukurGpu.ukur(0) { keluarkan(p, Arah.PEREKAM) }
                val calonWaktu = if (dari != null) waktuPerekam(dari.stempel) else waktuTerakhir + (jam - jamTerakhir)
                if (dari != null || waktuTerakhir > 0) {
                    waktuTerakhir = maxOf(calonWaktu, waktuTerakhir + 1_000_000L)
                    jamTerakhir = jam
                    egl.waktu(p.egl, waktuTerakhir)
                    kirimMs += lamaTukar(p)
                }
            }
        }
        layar?.let { l ->
            if (pakaiLayar(l)) {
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
            if (k != null && waktuTerakhir > 0 && jam - jamTerakhir >= 1_000_000_000L / p.fps - 4_000_000L && pakaiPerekam(p)) {
                k.gambar(buram, 1f)
                waktuTerakhir += jam - jamTerakhir
                jamTerakhir = jam
                egl.waktu(p.egl, waktuTerakhir)
                egl.tampilkan(p.egl)
            }
        }
        layar?.let { l ->
            val k = l.kilas
            if (k != null && umur < 0.35f && pakaiLayar(l)) { k.gambar(buram, 1f); egl.tampilkan(l.egl) } // setelah itu gambarnya diam
        }
        egl.pakaiKosong()
    }

    /**
     * Bingkai pertama kamera baru bisa bertumpuk waktu dengan gambar terakhir yang sudah direkam; lewati, jangan dimampatkan.
     * Yang tertinggal terlalu jauh berarti jam kameranya berbeda, jadi tetap direkam.
     */
    private fun terlaluDini(waktu: Long, terakhir: Long = waktuTerakhir) =
        terakhir > 0 && waktu < terakhir + 350_000_000L / (perekam?.fps ?: 30) && waktu > terakhir - 400_000_000L

    private fun akhiriBeku() {
        beku = null
        jejak = null
        irama?.ulang()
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
    private fun susunanKini() = stabil?.let { (cara, video, rasio) -> susunStabil(cara, video, rasio, modeSinema, hemat) }

    private fun siapkanPenstabil(): Penstabil? {
        val (cara, video, rasio) = stabil ?: return null
        val p = penstabil ?: Penstabil(gerak, pengembalian, egl, pembaca).also { penstabil = it; it.derau = ::derau; it.sebelumHapus = ::ambilLayar }
        p.sudut = sudut
        if (cara != caraLalu || video != videoLalu) { caraLalu = cara; videoLalu = video; hemat = false; beratStabil = 0 }
        p.susun(susunStabil(cara, video, rasio, modeSinema, hemat))
        return p
    }

    /**
     * Letak gambar yang akan disusun dari [a] dan [b] terhadap arah pandang HP. [dari] = kamera yang baru mengirim
     * bingkai, null bila gambar ditahan selama lensa berganti. [penampung] = zoom gambar yang disusun, lihat [lebarPenampung].
     */
    private fun letakkan(p: Penstabil, a: Masukan, b: Masukan?, dari: Masukan?, jam: Long, kecil: ByteBuffer?, langkah: Long? = null, geser: Long = 0L, penampung: Float = tampil): Penstabil.Letak {
        val u = checkNotNull(susunanKini())
        val m = b ?: a
        val acuan = m.pandang.panjang * m.dasar
        val terlebar = m.besar * (if (bolehMendahului) MENDAHULUI else 1f)
        val s = acuan / maxOf(penampung, terlebar)
        val keluar = acuan / maxOf(tampil, terlebar)
        // Aliran memakai seluruh sisi panjang sensor, kecuali bila bentuknya lebih jangkung daripada sensornya
        val lx = m.luasX
        val ly = m.luasY
        val g = m.letak
        var batasX = lx * (g.skala - 2 * abs(g.x))
        var batasY = ly * (g.skala - 2 * abs(g.y))
        if (b != null) { batasY = minOf(batasY, acuan / a.besar); batasX = minOf(batasX, acuan / a.besar * a.rasio) }
        val sahX = minOf(u.luasX * s * ruang, batasX)
        val sahY = minOf(u.luasY * s, batasY)
        val tengah = (m.waktu + tengahBaca(m)) * 1e-9
        tampilSensor = if (dari != null) (dari.waktu + tengahBaca(dari) + geser) * 1e-9 else maxOf(tampilSensor, tengah) + (langkah ?: (jam - antreJam)).div(1e9).coerceIn(0.0, 0.1)
        val hidup = dari != null && dari === m && beratStabil < 200 // kewalahan: pengukuran sisa goyangan dilewati
        if (hidup && kecil != null) p.perkecil(m.tekstur, m.matriks, UKUR, UKUR, kecil)
        return Penstabil.Letak(tengah, tampilSensor, catatan(m.lensa).sapuan * 1e-9, u.luasX * s, u.luasY * s, sahX, sahY,
            m.pandang.baca * m.pandang.pendek, if (m.pandang.depan) 1f else -1f, m.lensa.toIntOrNull()?.and(15) ?: 15,
            kecil?.takeIf { hidup }, lx * UKUR, ly * UKUR, u.keluarX * keluar, u.keluarY * keluar, u.luasX * s / lx, u.luasY * s / ly, batasX, batasY, 2 * lx * g.x, 2 * ly * g.y)
    }

    private fun perluBingkai(dari: Masukan?, jam: Long) =
        dari != null || (SystemClock.elapsedRealtime() - kameraLalu > 60 && jam - antreJam >= 29_000_000L)

    // ---- Bingkai yang hilang diisi ----

    /** Matikan selama uji kelancaran, supaya yang terhitung hanya gambar yang benar-benar datang. */
    @Volatile var isiHilang = true

    /** Bingkai terakhir yang masuk ke penstabil, untuk membuat pengganti bila yang berikutnya terlambat. */
    private class Jejak(val lapisan: List<Lapisan>, val letak: Penstabil.Letak, val tampil: Float, val waktu: Long) {
        val utuh get() = lapisan.all { it.gambar.pemakai > 0 }
    }
    private var jejak: Jejak? = null

    /**
     * Kamera melewatkan [kosong] gambar di antara [a] dan [b]. Buat gantinya dari gambar terdekat, dilihat dari arah kamera
     * khayal dan zoom pada saat yang hilang itu, sehingga gerakan tangan dan zoom tetap mengalir rata di video.
     */
    private fun isi(p: Penstabil, a: Jejak, b: Jejak, kosong: Int) {
        for (i in 1..kosong) {
            val x = i / (kosong + 1f)
            val s = if (x <= 0.5f && a.utuh) a else b
            val lain = if (s === b) a.takeIf { it.utuh } else b
            val zoom = a.tampil * (b.tampil / a.tampil).pow(x)
            val saat = a.letak.tampil + (b.letak.tampil - a.letak.tampil) * x
            val r = zoom / s.tampil
            val q = zoom / (lain ?: s).tampil
            p.tahan(s.letak.untuk(r, saat), a.waktu + (b.waktu - a.waktu) * i / (kosong + 1), s.lapisan.map { it.untuk(r) },
                lain?.letak?.untuk(q, saat), lain?.lapisan?.map { it.untuk(q) }, p.geser(a.letak, b.letak, x, s === b, kosong + 1 - i))
            diisi++
        }
    }

    /** Kamera terlambat mengirim gambar untuk tempat berikutnya, dan tidak ada yang sedang menunggu diolah. */
    private fun sudahTelat(r: Irama, a: Masukan, jam: Long) = r.akhir != 0L &&
        jam - r.akhir - r.langkah - jamZoom.jeda.coerceAtMost(150_000_000L) > r.langkah * 5 / 2 &&
        listOfNotNull(a, calon).none { (it.penampung?.menunggu ?: 0) > 0 }

    private fun stabilkan(a: Masukan, b: Masukan?, dari: Masukan?, jam: Long, irama: Irama?, tempat: Irama.Tempat?, geser: Long) {
        // Saat merekam, pengisi mengikuti jarak bingkai yang rata, dan baru dibuat bila gambar aslinya jelas tidak datang
        val pengisi = irama.takeIf { dari == null && a.gambar != null }
        if (pengisi != null) { if (!sudahTelat(pengisi, a, jam)) return }
        else if (!perluBingkai(dari, jam)) return
        val waktu = tempat?.saat ?: pengisi?.isi() ?: if (dari != null) waktuPerekam(dari.stempel) else antreWaktu + (jam - antreJam)
        if (dari != null && tempat == null && perekam != null && terlaluDini(waktu, antreWaktu)) return
        val p = siapkanPenstabil() ?: return
        // Bila semua gambarnya bisa ditahan, tidak ada yang disalin dan pengukuran goyangannya menyusul
        langsung = a.gambar != null && (b == null || b.gambar != null)
        val l = letakkan(p, a, b, dari, jam, if (langsung) null else isiKecil, pengisi?.langkah, geser)
        if (pengisi != null) diisi++
        antreWaktu = waktu
        antreJam = jam
        val m = b ?: a
        val lebur = halus(pudar)
        // Penampung mengikuti arah pandang lensa [m]; gambar lensa lain digeser ke tempat isinya berada pada saat itu
        fun letakSatu(x: Masukan): Sejajar = if (x === m) x.letak else geseran(x, x.waktu + tengahBaca(x), m.waktu + tengahBaca(m)).let { (gx, gy) -> x.letak.let { Sejajar(it.x + gx, it.y + gy, it.skala) } }
        if (langsung) {
            fun satu(x: Masukan, alfa: Float): Lapisan {
                val k = x.besar / m.besar
                val g = letakSatu(x)
                return Lapisan(checkNotNull(x.gambar), x.matriks.copyOf(), l.bagianX * k * m.rasio / x.rasio / g.skala, l.bagianY * k / g.skala,
                    g.x / g.skala, g.y / g.skala, alfa, x.koreksi, x.nadaKini, x.lengkungan?.salin())
            }
            val ini = Jejak(if (b == null) listOf(satu(a, 1f)) else listOf(satu(a, 1f), satu(b, lebur)), l, tampil, waktu)
            // Tertinggal jauh berarti HP-nya yang kewalahan; gambar tambahan hanya memperparah. Begitu antreannya pendek lagi, diisi lagi.
            val sanggup = !penimbang.kewalahan || (tempat?.kosong ?: 0) + (dari?.sumber?.menunggu ?: 0) + (if (rekamAda) utasRekam.menunggu else 0) < 7
            if (tempat != null && tempat.kosong in 1..20 && jam - waktu < 1_500_000_000L && sanggup) jejak?.let { rincian.ukur("hitung") { isi(p, it, ini, tempat.kosong) } }
            rincian.ukur("hitung") { p.tahan(l, waktu, ini.lapisan) }
            jejak = ini
            if (dari != null && dari === m) rincian.ukur("ukur") { p.ukurNanti(m.tekstur, m.matriks, UKUR, UKUR, l.cx, l.cy) }
        } else { jejak = null; p.terima(l, waktu) { yuv, lebar, tinggi ->
            fun satu(x: Masukan, alfa: Float) {
                // Luas penampung dibanding luas gambar lensa ini; bagian yang kosong tidak pernah ikut tampil
                val k = x.besar / m.besar
                val g = letakSatu(x)
                pelukis.gambar(x.tekstur, x.matriks, Arah.LAYAR, lebar, tinggi, l.bagianX * k * m.rasio / x.rasio / g.skala to l.bagianY * k / g.skala,
                    0, DAFTAR_FILTER[0], 0f, 0f, alfa, x.koreksi, yuv, g.x / g.skala to g.y / g.skala, x.nadaKini, redaman(x, Arah.PEREKAM, 1f), x.lengkungan)
            }
            satu(a, 1f)
            if (b != null) satu(b, lebur)
        } }
        kirimRekaman(p, beku?.tahap == 0)
        macet += ((if ((dari?.sumber?.menunggu ?: 0) > 0) 1f else 0f) - macet) * 0.05f
        tampilSlot = tampil
        // Layar digambar pada detak berikutnya. Bila beberapa gambar diolah beruntun, hanya yang terbaru yang ditampilkan.
        if (beku == null) mintaLayar() else layarStabil(p)
        // Saat perekamnya disiagakan, gambar kameranya mungkin belum datang
        if (rekamAda && perekam == null && !(perekamHangat && pencocokHangat)) { hangatkanPerekam(); hangatkanPencocok() }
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

    /** Serahkan satu bingkai ke [utasRekam]. Tekstur yang baru dipasang atau diisi harus sudah terlihat dari konteksnya. */
    private fun kirimKeUtas(b: Penstabil.Siap, ke: EGLSurface?, lebar: Int, tinggi: Int, waktu: Long, cermin: Int, tajam: Boolean, detik: Float) {
        val pagar = if (b.lapisan == null) GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0) else 0L
        GLES30.glFlush()
        utasRekam.kirim(UtasRekam.Tugas(ke, lebar, tinggi, waktu, b.lapisan, b.salinan, pagar, b.h, cermin, tajam, filter, kuat, detik) {
            if (pagar != 0L) GLES30.glDeleteSync(pagar)
            b.selesai()
            pengembalian.tandai()
        })
    }

    private fun kirimRekaman(p: Penstabil, habiskan: Boolean) {
        val r = perekam ?: return
        p.keluarkan(habiskan) { b ->
            if (beku?.tahap == 2 && terlaluDini(b.waktu)) return@keluarkan false
            waktuTerakhir = maxOf(b.waktu, waktuTerakhir + 1_000_000L)
            jamTerakhir = System.nanoTime()
            if (fpsHitung > 0) p.rangkuman()?.let(buku::tulis)
            val detik = (SystemClock.elapsedRealtime() % 9973) / 7.31f
            // Selama kamera depan dan belakang bertukar, gambarnya ditindih gambar beku milik utas ini
            if (beku == null && utasRekam.bisa) {
                kirimKeUtas(b, r.egl, r.lebar, r.tinggi, waktuTerakhir, if (b.depan) r.cerminDepan else 0, b.tajam(r.lebar, r.tinggi), detik)
                return@keluarkan true
            }
            if (pakaiPerekam(r)) {
                rincian.ukur("tunggu perekam") { GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT) }
                rincian.ukur("gambar rekam") { pengukurGpu.ukur(0) { b.gambar(r.lebar, r.tinggi, r.cerminDepan, filter, kuat, detik) } }
                egl.waktu(r.egl, waktuTerakhir)
                kirimMs += rincian.ukur("kirim rekam") { lamaTukar(r) }
                egl.pakaiKosong() // bingkai berikutnya mungkin sudah digambar utas perekam
            }
            false
        }
    }

    // ---- Layar ----

    /** Zoom saat bingkai yang sedang tampil diterima. */
    private var tampilSlot = 1f
    private var layarDiminta = false
    private var layarLalu = 0L
    /** Seberapa rata layar bergerak selama zoom, untuk catatan rekaman. */
    private val layarRekam = CatatanLayar { buku.tulis(it) }

    /**
     * Gambar layar pada detak layar berikutnya. Selama zoom bergerak detaknya diteruskan, dan zoomnya dihitung untuk saat itu juga.
     * Dengan begitu zoom di layar tetap rata walau kamera melewatkan gambar atau lensa lain sedang dibuka.
     */
    private fun mintaLayar() {
        if (layarDiminta || layar == null) return
        layarDiminta = true
        Choreographer.getInstance().postFrameCallback(detakLayar)
    }

    private val detakLayar: Choreographer.FrameCallback = Choreographer.FrameCallback { saat ->
        layarDiminta = false
        val p = penstabil
        if (p == null || !p.siap || !penstabilJalan || modeSinema || beku != null) return@FrameCallback
        val t = detik(System.nanoTime())
        val bergerak = !gerakZoom.selesai(t)
        // Layar 120 Hz cukup digambar 60 kali per detik, dan 30 kali selama perekam tertinggal: rekamannya didahulukan
        val jarak = if (rekamAda && utasRekam.menunggu > 3) 28_000_000L else 11_000_000L
        if (saat - layarLalu < jarak) { mintaLayar(); return@FrameCallback }
        layarLalu = saat
        val r = if (bergerak || zoomBergerak) (gerakZoom.lihat(t) / tampilSlot).coerceIn(0.75f, 1.35f) else 1f
        layarStabil(p, if (abs(r - 1f) < 0.0005f) 1f else r)
        egl.pakaiKosong()
        layarRekam.catat(System.nanoTime(), bergerak, usia = System.nanoTime() - antreWaktu)
        if (bergerak) mintaLayar()
    }

    private fun layarStabil(p: Penstabil, r: Float = 1f) {
        val l = layar ?: return
        if (pakaiLayar(l)) {
            rincian.ukur("gambar layar") { pengukurGpu.ukur(1) { p.gambarLayar(l.lebar, l.tinggi, filter, kuat, (SystemClock.elapsedRealtime() % 9973) / 7.31f, r) } }
            tampilMs += rincian.ukur("kirim layar") { lamaTukar(l) }
        }
    }

    /** Titik di layar menjadi titik pada gambar utuh dari lensa, atau null bila penstabil mati. */
    fun keLensa(x: Float, y: Float): Pair<Float, Float>? = penstabil?.takeIf { penstabilJalan }?.keLensa(x, y)
    /** Keadaan pengenal Sinematik untuk [PengaturFokus], atau null di luar mode itu. */
    val pengenalSinema get() = if (modeSinema && pengenal.keadaan.siap) pengenal else null
    /** Arah (tangen) bagian objek Sinematik yang polanya paling jelas, dilihat dari [lensa]; [tele] = lensa itu telefoto. Null di luar Sinematik atau sebelum objeknya dikenal. */
    fun arahObjek(lensa: String, tele: Boolean): Pair<Float, Float>? {
        val k = pengenal.keadaan
        if (!modeSinema || !k.siap) return null
        return penstabil?.takeIf { penstabilJalan && it.siap }?.arah(if (tele) k.teleX else k.bidikX, if (tele) k.teleY else k.bidikY, lensa.toIntOrNull()?.and(15) ?: 15)
    }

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
    private fun antrekan(s: Sinematik, a: Masukan, b: Masukan?, dari: Masukan?, jam: Long, dt: Float, irama: Irama?, tempat: Irama.Tempat?, geser: Long) {
        // Seperti di [stabilkan]: saat merekam, bingkai tanpa gambar baru dibuat hanya bila gambarnya jelas tidak datang
        val pengisi = irama.takeIf { dari == null }
        if (pengisi != null) { if (!sudahTelat(pengisi, a, jam)) return } else if (!perluBingkai(dari, jam)) return
        if (dari != null && tempat == null && perekam != null && terlaluDini(waktuPerekam(dari.stempel), antreWaktu)) return
        val slot = s.kosong()
        if (slot == null) { if (dari != null && perekam != null) lewatSinema++; return } // HP kewalahan: lewati bingkai daripada blur meleset
        efekKe++
        // Tidak lebih lebar daripada yang bisa dilihat lensanya, supaya zoom yang diberitahukan ke pelacak tepat, lihat [letakkan]
        val besar = if (penstabilJalan) maxOf(lebarPenampung(tampil, gerakZoom.ramal(detik(jam), SAMPAI_LAYAR)), minOf(tampil, (b ?: a).besar * (if (bolehMendahului) MENDAHULUI else 1f))) else tampil
        ukurEfek(2) { slot.gambar.gambari { sumber(a, b, Arah.LAYAR, slot.gambar.lebar, slot.gambar.tinggi, 0, DAFTAR_FILTER[0], 0f, 0f, besar) } }
        val m = b ?: a
        var kecil: (() -> Unit)? = null
        slot.letak = if (penstabilJalan) siapkanPenstabil()?.let { p ->
            rincian.ukur("letak") { letakkan(p, a, b, dari, jam, null, pengisi?.langkah, geser, besar) }.also {
                if (dari != null && dari === m) kecil = { p.lukisKecil(m.tekstur, m.matriks, UKUR, UKUR, Inti.T) }
            }
        } else null
        if (pengisi != null) diisi++
        slot.waktu = tempat?.saat ?: pengisi?.isi() ?: if (dari != null) waktuPerekam(dari.stempel) else antreWaktu + (jam - antreJam)
        slot.tampil = tampil
        slot.lebar = besar / tampil
        slot.jaga = SystemClock.elapsedRealtime() - sejakTampil < PenjagaWarna.LAMA
        // Menurut saat dipotretnya: gambar yang sempat menunggu diolah beruntun dalam sekejap
        val jeda = if (antreJam == 0L) dt else ((slot.waktu - antreWaktu) / 1e9f).coerceIn(0.005f, 0.1f)
        antreWaktu = slot.waktu
        antreJam = jam
        slot.depan = a.pandang.depan
        slot.bebas = false
        slot.siap = false
        antreSinema += slot
        val kemiringan = sudut
        val dikirim = System.nanoTime()
        val zoom = besar
        fun olah(ada: Boolean) { slot.terbaca = ada; pengenal.olah(slot.analisis, kemiringan, jeda, zoom, ada, dikirim) { h.post { slot.siap = true; keluarkanSinema(s) } } }
        val kanvas = kirimSinema.getOrPut(slot) { KanvasKirim(egl, Inti.L, Inti.T + IntiStabil.T, pembaca) }
        if (!rincian.ukur("kirim kecil") { s.siapkan(slot, kanvas, kecil, ::olah) }) olah(false)
        egl.pakaiKosong()
        kerjaIni = System.nanoTime() - jam
    }

    /** Gambar tampil dan terekam menurut urutan datangnya, walau peta salah satunya selesai lebih dulu. */
    private fun keluarkanSinema(s: Sinematik) { while (antreSinema.firstOrNull()?.siap == true) tampilkanSinema(s, antreSinema.removeFirst()) }
    private val antreSinema = ArrayDeque<Sinematik.Slot>()
    /** Satu kanvas untuk tiap tempat, supaya gambar yang dikirim beruntun tidak saling menimpa. */
    private val kirimSinema = HashMap<Sinematik.Slot, KanvasKirim>()

    /** Bingkai terakhir yang masuk ke penstabil, untuk mengisi tempat yang tidak kebagian gambar. */
    private class JejakSinema(val letak: Penstabil.Letak, val tampil: Float, val waktu: Long)
    private var jejakSinema: JejakSinema? = null

    /** Lihat [isi]; di sini yang dipakai ulang adalah gambar yang efeknya sudah jadi. */
    private fun isianSinema(l: Penstabil.Letak, slot: Sinematik.Slot): List<Penstabil.Pengisi> {
        val j = jejakSinema ?: return emptyList()
        val langkah = irama?.langkah ?: return emptyList()
        val st = penstabil ?: return emptyList()
        val kosong = Math.round((slot.waktu - j.waktu).toDouble() / langkah).toInt() - 1
        if (perekam == null || beku != null || kosong !in 1..30) return emptyList() // satu detik; penstabil mengingat 64 bingkai
        return susunIsian(kosong, j.tampil, slot.tampil, j.letak.ruang, l.ruang).mapIndexed { i, p ->
            Penstabil.Pengisi(p.dariBaru, if (p.dariBaru) l else j.letak, p.besar, j.letak.tampil + (l.tampil - j.letak.tampil) * p.x, j.waktu + ((slot.waktu - j.waktu) * p.x.toDouble()).toLong(),
                st.geser(j.letak, l, p.x, p.dariBaru, kosong - i), if (p.cadangan == null) null else if (p.dariBaru) j.letak else l)
        }
    }

    private var tahanSejak = 0L
    /**
     * Semua tempat masih dianalisis. Selama merekam, gambar berikutnya lalu menunggu di antrean kamera, bukan dibuang: sehabis ganti
     * lensa HP selalu sempat mengejar. Bila tidak ada yang selesai juga, penahannya dilepas supaya layar tidak ikut berhenti.
     */
    private fun sinemaPenuh(): Boolean {
        val s = sinema
        if (!modeSinema || perekam == null || beku != null || s == null || s.kosong() != null) { tahanSejak = 0L; return false }
        val jam = System.nanoTime()
        if (tahanSejak == 0L) { tahanSejak = jam; h.postDelayed({ pompa.bangunkan() }, TAHAN_MS + 10) }
        return jam - tahanSejak < TAHAN_MS * 1_000_000L
    }

    private var layarSinemaLalu = 0L
    /** Utas ini sedang dibatasi ke inti prosesor yang cepat. Diulang sesekali, karena Android menghapusnya saat aplikasi pindah ke belakang. */
    private var diIntiCepat = false
    private var sejakTempat = 0
    init { pengenal.catat = { buku.tulis(it) } }
    /** Lama GPU cukup dicuplik sesekali; mengukurnya sendiri ada ongkosnya. */
    private inline fun ukurEfek(j: Int, aksi: () -> Unit) { if (efekKe % 4 == 0) pengukurGpu.ukur(j, aksi) else aksi() }
    private var efekKe = 0
    private var tampilSinema = 0
    private var lewatSinema = 0
    private val rincianSinema = Rincian(70, System::nanoTime, android.os.Debug::threadCpuTimeNanos) { buku.tulis("Sinematik: ${intiGambar.pada(it)}") }
    private val intiGambar = CatatanInti()

    /** Kapan lensa terakhir mulai tampil, untuk [PenjagaWarna]. */
    private var sejakTampil = -10_000L
    private val penjagaWarna = PenjagaWarna()
    private var jagaLalu = 0L
    private var dijaga = floatArrayOf(1f, 1f, 1f)
    private fun jagaWarna(s: Sinematik, slot: Sinematik.Slot) {
        if (beku != null || !slot.terbaca && !slot.jaga) penjagaWarna.lupakan()
        else if (slot.terbaca && (slot.jaga || calon != null || !penjagaWarna.netral)) {
            val dt = if (jagaLalu == 0L) 0.033f else ((slot.waktu - jagaLalu) / 1e9f).coerceIn(0.005f, 0.2f)
            penjagaWarna.terima(slot.analisis.rgba, Inti.L, Inti.T, slot.tampil * slot.lebar, dt, slot.jaga)
            if (slot.jaga) { val p = penjagaWarna.pengali; if (p.maxOf { abs(ln(it)) } > dijaga.maxOf { abs(ln(it)) }) dijaga = p.copyOf() }
            else if (dijaga.maxOf { abs(ln(it)) } > 0.03f) { buku.tulis("warna ditahan paling banyak %.2f %.2f %.2f kali sesudah ganti lensa".format(java.util.Locale.ROOT, dijaga[0], dijaga[1], dijaga[2])); dijaga = floatArrayOf(1f, 1f, 1f) }
        } else if (penjagaWarna.netral) penjagaWarna.lupakan()
        jagaLalu = slot.waktu
        s.jaga = penjagaWarna.pengali
    }

    private fun tampilkanSinema(s: Sinematik, slot: Sinematik.Slot) {
        slot.bebas = true
        pompa.bangunkan()
        // Kamera sudah berganti arah sejak bingkai ini dikirim
        if (!modeSinema || beku?.tahap == 1 || slot.depan != kini?.pandang?.depan) { jejakSinema = null; return }
        egl.pakaiKosong()
        val jam = System.nanoTime()
        if (fpsHitung > 0) rincianSinema.mulai()
        rincianSinema.ukur("efek") { ukurEfek(3) { s.proses(slot, if (prosesLalu == 0L) 0.033f else ((jam - prosesLalu) / 1e9f).coerceIn(0.005f, 0.1f), bukaan) } }
        if (prosesLalu != 0L) jedaMs += (((jam - prosesLalu) / 1e6f).coerceAtMost(1000f) - jedaMs) * 0.1f
        prosesLalu = jam
        if (perekam != null) tampilSinema++
        rincianSinema.ukur("jaga") { jagaWarna(s, slot) }
        val l = slot.letak
        val st = penstabil
        var masukLayar = true
        if (l != null && st != null) {
            val pengisi = isianSinema(l, slot)
            val masuk = rincianSinema.ukur("simpan") { st.terima(l, slot.waktu, pengisi) { yuv, lebar, tinggi -> s.gambar(Arah.LAYAR, lebar, tinggi, 0, DAFTAR_FILTER[0], 0f, 0f, yuv) } }
            if (masuk && slot.kecilAda && !slot.kecilSibuk) {
                slot.kecilSibuk = true
                st.ukurBacaan(slot.kecil, l.cx, l.cy, slot.analisis.peta) { slot.kecilSibuk = false; pompa.bangunkan() }
            }
            if (masuk) { jejakSinema = JejakSinema(l, slot.tampil, slot.waktu); diisi += pengisi.size } else lewatSinema++
            masukLayar = masuk
            if (perekam == null) { st.cicil(); if (rekamAda) hangatkanPerekam() } else rincianSinema.ukur("rekam") { kirimRekaman(st, beku?.tahap == 0) }
        } else perekam?.let { p ->
            if (!(beku?.tahap == 2 && terlaluDini(slot.waktu)) && pakaiPerekam(p)) {
                gambarSinema(s, p, Arah.PEREKAM, if (slot.depan) p.cerminDepan else 0)
                waktuTerakhir = maxOf(slot.waktu, waktuTerakhir + 1_000_000L)
                jamTerakhir = jam
                egl.waktu(p.egl, waktuTerakhir)
                kirim(p)
            }
        }
        // Selama mengejar ketinggalan, videonya didahulukan: layar cukup digambar sesekali
        val mengejar = perekam != null && (pemandu()?.sumber?.menunggu ?: 0) >= 2 && jam - layarSinemaLalu < 60_000_000L
        egl.pakaiKosong()
        val diserahkan = l != null && st != null && beku == null && rincianSinema.ukur("layar") { if (masukLayar) serahkanLayar(st, slot) else utasLayarAda?.sedangMenggambar == true }
        if (!diserahkan && !mengejar) { layarSinemaLalu = jam; rincianSinema.ukur("layar") { if (l != null && st != null) layarStabil(st) else layarSinema(s) } }
        egl.pakaiKosong()
        intiGambar.tandai()
        rincianSinema.selesai(antreSinema.size)
        beku?.let { if (it.tahap == 0 && it.tertangkap) bekukan(it) }
        val ms = (System.nanoTime() - jam + kerjaIni) / 1e6f
        kerjaMs += (ms - kerjaMs) * 0.1f
        // Pemacu disetel untuk 10 ms, sedangkan satu bingkai Sinematik wajar sampai 16 ms
        pemacu?.lapor((ms * 1e6f * 10 / 16).toLong())
        // Sejak pembacaannya tidak lagi menunggu GPU, lamanya utas ini saja tidak menunjukkan GPU yang kewalahan
        s.sesuaikan(maxOf(ms, (pengukurGpu.rata(2) ?: 0f) + (pengukurGpu.rata(3) ?: 0f)))
    }

    /** Dibuat saat Sinematik pertama kali jalan. Dibaca dari utas lain oleh [tampilkan]. */
    @Volatile private var utasLayarAda: UtasLayar? = null

    /** Serahkan bingkai yang baru jadi ke [UtasLayar]. False bila layarnya harus digambar di sini. */
    private fun serahkanLayar(st: Penstabil, slot: Sinematik.Slot): Boolean {
        val l = layar ?: return true
        val u = utasLayarAda ?: UtasLayar(egl, h, gerak.inti, gerakZoom, ::detik, layarRekam) { buku.tulis(it) }.also { utasLayarAda = it }
        if (!u.bisa) return false
        val detik = (SystemClock.elapsedRealtime() % 9973) / 7.31f
        return st.tayang { salinan, id, letak, terlebar, usai ->
            val pagar = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            GLES30.glFlush()
            u.kirim(UtasLayar.Bahan(salinan, id, letak, slot.tampil, slot.tampil * terlebar, slot.waktu, pagar, filter, kuat, detik, tandaUntuk(slot)) { if (pagar != 0L) GLES30.glDeleteSync(pagar); usai() }, l.egl, l.lebar, l.tinggi)
        } ?: false
    }

    /** Setengah sisi tanda objek dibanding lebar layar, 0 = tidak ditampilkan. Dilukis bersama gambarnya, lihat [PelukisTanda]. */
    @Volatile var sisiTanda = 0f
    /** Layarnya sedang digambar [UtasLayar], jadi tandanya tidak perlu digambar siapa pun lagi. */
    val melukisTanda get() = utasLayarAda?.sedangMenggambar == true
    private fun tandaUntuk(slot: Sinematik.Slot): Tanda? {
        val s = sisiTanda; val a = slot.analisis
        if (s <= 0f || a.tandaX < 0f) return null
        return keLayar(a.tandaX, a.tandaY).let { (x, y) -> Tanda(x, y, s) }
    }

    /** Permukaan layar hanya boleh dipakai satu utas. Semua yang menggambar atau menghapusnya di utas gambar lewat sini. */
    private fun ambilLayar() { utasLayarAda?.berhenti() }
    private fun pakaiLayar(l: Keluaran): Boolean { ambilLayar(); return egl.pakai(l.egl) }

    private fun gambarSinema(s: Sinematik, o: Keluaran, arah: Arah, cermin: Int) =
        s.gambar(arah, o.lebar, o.tinggi, cermin, filter, kuat, (SystemClock.elapsedRealtime() % 9973) / 7.31f)

    private fun layarSinema(s: Sinematik) {
        val l = layar ?: return
        if (pakaiLayar(l)) {
            gambarSinema(s, l, Arah.LAYAR, 0)
            kirim(l)
        }
    }

    private fun sumber(a: Masukan, b: Masukan?, arah: Arah, lebar: Int, tinggi: Int, cermin: Int, f: Filter, k: Float, w: Float, besar: Float = tampil) {
        val rasio = if (arah == Arah.PEREKAM) tinggi.toFloat() / lebar else lebar.toFloat() / tinggi
        fun satu(m: Masukan, alfa: Float) {
            val z = bagianTampil(m.besar, besar, if (bolehMendahului) 1 / MENDAHULUI else 1f)
            val (pl, pt) = potongan(m.rasio, rasio)
            val g = m.letak
            var x = g.x
            var y = g.y
            // Dengan penstabil, gambar yang sendirian sudah ditempatkan menurut waktunya; hanya selama dilebur ia harus menyusul lensa berikutnya
            if (m === a && !m.pandang.depan && if (penstabilJalan) b != null else calon != null || baru?.menyatu == true) {
                // Lensa sedang berganti dan kamera lama mungkin sudah berhenti: geser gambar terakhirnya mengikuti gerakan HP
                val awal = m.waktu + tengahBaca(m)
                val (gx, gy) = geseran(m, awal, if (b != null) b.waktu + tengahBaca(b) else maxOf(awal, SystemClock.elapsedRealtimeNanos() - m.perjalanan + tengahBaca(m)))
                val sisaX = sisaGeser(pl * z)
                val sisaY = sisaGeser(pt * z)
                x += gx.coerceIn(-sisaX, sisaX)
                y += gy.coerceIn(-sisaY, sisaY)
            }
            pelukis.gambar(m.tekstur, m.matriks, arah, lebar, tinggi, pl * z / g.skala to pt * z / g.skala, cermin, f, k, w, alfa, m.koreksi,
                geser = x / g.skala to y / g.skala, redaman = redaman(m, arah, maxOf(lebar, tinggi) * g.skala / (m.panjangKini * pt * z)), lengkungan = m.lengkungan)
        }
        satu(a, 1f)
        if (b != null) satu(b, halus(pudar))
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
            ambilLayar()
            layar?.let { it.lepasKilas(); egl.hapus(it.egl) }
            layar = try { egl.permukaan(s)?.let { Keluaran(it, lebar, tinggi) } } catch (e: RuntimeException) { null }
            val s = sinema
            val st = penstabil
            if (penstabilJalan && st?.siap == true) { layarStabil(st); egl.pakaiKosong() } else if (modeSinema && s?.terakhir != null) { layarSinema(s); egl.pakaiKosong() } else if (kini != null) lukis(null)
        }
    }

    fun lepasLayar() = tunggu {
        ambilLayar()
        layar?.let { it.lepasKilas(); egl.hapus(it.egl) }
        layar = null
    }

    // ---- Perekam ----

    private val utasRekam by lazy(LazyThreadSafetyMode.NONE) { UtasRekam(egl, h, ::derau) { buku.tulis(it) }.also { rekamAda = true } }
    private var rekamAda = false
    /** Permukaan perekam hanya boleh dipakai satu utas; tunggu dulu bila [utasRekam] masih menggambar. */
    private fun pakaiPerekam(p: Keluaran): Boolean { if (rekamAda) utasRekam.tungguKosong(); return egl.pakai(p.egl) }

    /** Permukaan perekam yang sudah disiapkan tetapi belum merekam. */
    @Volatile private var siaga: Pair<Surface, EGLSurface>? = null

    /** Buka permukaan perekam sebelum tombol rekam ditekan, supaya bak gambarnya bisa dibuat lebih dulu lewat [IntiGambar.siapkanBak]. */
    fun siagakan(s: Surface): Boolean {
        tunggu { buangSiaga(); siaga = egl.permukaan(s)?.let { s to it }; hangatkanPencocok(); hangatkanPerekam() }
        return siaga?.first === s
    }

    /**
     * Lewatkan beberapa gambar kosong supaya tiap bak juga sudah dikenal GPU dan penyandinya. Selama perekamnya belum dimulai, Android
     * membuang gambar yang datang, jadi tidak ada yang masuk ke video. Berjalan di utas sendiri: bila perekam di suatu HP ternyata
     * tidak membuangnya, yang tertahan hanya utas itu dan pratinjaunya tetap jalan.
     */
    fun panaskan(s: Surface): Egl.Pemanas? = siaga?.takeIf { it.first === s }?.let { egl.Pemanas(it.second, 10).apply { start() } }

    /** Program GPU di utas perekam baru benar-benar disiapkan saat pertama kali menggambar, dan itu tidak boleh terjadi di awal video. */
    private fun hangatkanPerekam() {
        val p = penstabil?.takeIf { penstabilJalan && it.siap }
        if ((if (p?.menyalin == true) salinanHangat else perekamHangat) || !utasRekam.bisa) return
        val b = p?.contoh() ?: return
        if (p.menyalin) salinanHangat = true else perekamHangat = true
        kirimKeUtas(b, null, 64, 64, 0L, 0, false, 0f)
    }
    private var perekamHangat = false
    private var salinanHangat = false

    private fun buangSiaga() { siaga?.let { egl.hapus(it.second) }; siaga = null }
    fun lepasSiaga() = tunggu { buangSiaga() }

    /** @param cerminDepan lihat [Keluaran] */
    fun pasangPerekam(s: Surface, lebar: Int, tinggi: Int, fps: Int, cerminDepan: Int) = tunggu {
        waktuTerakhir = 0
        jamTerakhir = 0
        val siap = siaga?.takeIf { it.first === s }?.second
        if (siap != null) siaga = null else buangSiaga()
        perekam = (siap ?: egl.permukaan(s))?.let { Keluaran(it, lebar, tinggi, cerminDepan, fps) }
        irama = if (isiHilang) Irama(fps) else null
        penstabil?.mulaiRekam()
        aturHitungan(fps)
        buku.mulai("Rekaman $lebar x $tinggi, $fps/detik, lensa ${kini?.lensa}")
        pantau?.mulai(buku::tulis)
    }

    fun lepasPerekam() = tunggu(8) {
        // Rekaman yang distabilkan tertunda beberapa bingkai; kirim sisanya dulu supaya ujung videonya tidak hilang
        penstabil?.let { p -> kirimRekaman(p, true); p.selesaiRekam() }
        if (rekamAda) utasRekam.tungguKosong()
        pengembalian.tandai()
        hasilRekam = rangkumHitungan()
        pantau?.berhenti()
        buku.selesai("selesai: ${hitungan} gambar, $hilang hilang, $diisi diisi")
        fpsHitung = 0
        hasilRekam?.let { Log.i("KameraPro", "Rekaman: ${it.bingkai} bingkai, ${it.hilang} hilang, tertinggal ${(it.antre * 100).toInt()}%, ${if (it.langsung) "langsung" else "salin"}; ${it.rinci}") }
        buku.isi().chunked(3500).forEach { Log.i("KameraPro", "Catatan rekaman\n$it") }
        perekam?.let { it.lepasKilas(); egl.hapus(it.egl) }
        perekam = null
        irama = null
    }

    // ---- Tirai ----

    /**
     * Salinan kecil dan buram dari gambar yang sedang tampil, atau null bila belum ada. Dikerjakan mendahului antrean, supaya sempat
     * diambil sebelum kameranya disusun ulang. [selesai] dipanggil di utas gambar.
     */
    fun salinBuram(selesai: (Bitmap?) -> Unit) {
        h.postAtFrontOfQueue {
            selesai(try { kini?.takeIf { it.tekstur != 0 && it.stempel != 0L }?.let(::salinan) } catch (e: RuntimeException) { Log.w("KameraPro", "Salinan layar", e); null })
        }
    }

    private fun salinan(m: Masukan): Bitmap {
        val rasio = layar?.let { it.lebar.toFloat() / it.tinggi } ?: (9f / 16)
        val lebar = 72
        val tinggi = (lebar / rasio).toInt().coerceIn(72, 160)
        egl.pakaiKosong()
        val kanvas = kanvasTirai?.takeIf { it.second == tinggi }?.first ?: KanvasBitmap(lebar, tinggi).also { kanvasTirai = it to tinggi }
        val z = bagianTampil(m.besar, tampil)
        val (pl, pt) = potongan(m.rasio, rasio)
        val b = kanvas.ambil { pelukis.gambar(m.tekstur, m.matriks, Arah.BITMAP, lebar, tinggi, pl * z to pt * z, 0, filter, kuat, 0f, koreksi = m.koreksi) }
        val p = IntArray(lebar * tinggi)
        b.getPixels(p, 0, lebar, 0, 0, lebar, tinggi)
        buramkan(p, lebar, tinggi, 3)
        return Bitmap.createBitmap(p, lebar, tinggi, Bitmap.Config.ARGB_8888)
    }
    private var kanvasTirai: Pair<KanvasBitmap, Int>? = null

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
        pantau?.tutup()
        h.post {
            try {
                if (rekamAda) utasRekam.tutup()
                utasLayarAda?.tutup()
                penstabil?.kosongkan()
                penstabil?.tutup()
                buangSiaga()
                (listOfNotNull(baru, calon, kini, lensaSiaga) + pensiun).forEach(::hapus)
                pengembalian.tandai()
                pengembalian.kembalikan(200_000_000L)
                for (k in listOf(kirimAcuan, kirimBaru)) if (k.isInitialized()) k.value.tutup()
                kirimSinema.values.forEach { it.tutup() }
                layar?.let { egl.hapus(it.egl) }
                perekam?.let { egl.hapus(it.egl) }
                egl.tutup()
            } catch (e: RuntimeException) {
                Log.w("KameraPro", "Menutup GPU", e)
            }
        }
        utas.quitSafely()
        utasBaca.quitSafely()
        pencocok.shutdown()
    }

    private companion object {
        /** Lama gambar lensa baru muncul di atas yang lama (detik). Pendek, karena letak dan warnanya sudah disamakan. */
        const val LEBUR = 0.14f
        /** Praktis langsung berganti, tanpa gambar ganda. */
        const val LEBUR_SINGKAT = 0.03f
        /** Zoom keluar ke ultra-wide: selama lebur zoomnya belum bisa melebar, jadi lebih singkat. */
        const val LEBUR_KELUAR = 0.1f
        /** Dua bingkai: yang pertama campuran, yang kedua sudah lensa utama sepenuhnya. */
        const val LEBUR_PULANG = 0.065f
        /** Paling lama menunggu letaknya terukur bila yang diingat ada (milidetik sesudah gambar pertamanya). */
        const val SABAR_LETAK = 160
        /** Paling lama menunggu warna telefoto tenang sesudah gambar pertamanya (milidetik). */
        const val SABAR_WARNA = 650
        /** Sama, untuk lensa yang lebih lebar: di sana zoomnya sedang tertahan, dan perubahan warnanya sudah ditahan [PenjagaWarna]. */
        const val SABAR_LEBAR = 250
        const val CONTOH_L = 132
        const val CONTOH_T = 176
        /** Bagian gambar lensa yang dipakai untuk mengukur sisa goyangan. */
        const val UKUR = 0.98f
        /** Banyaknya gambar kamera yang boleh menunggu di mode Sinematik sebelum mulai dikejar. */
        const val KEJAR = 6
        /** Dari diolahnya sebuah gambar Sinematik sampai gambar berikutnya menggantikannya di layar (detik). */
        const val SAMPAI_LAYAR = 0.15
        /** Paling lama gambar kamera ditahan menunggu tempat di mode Sinematik (milidetik). */
        const val TAHAN_MS = 300L
    }
}
