package id.tjktskamuda.kamerav60pro

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.HapticFeedbackConstants
import android.view.OrientationEventListener
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Tingkat susunan video: lensa ini menolak aliran yang ditandai untuk perekam. */
private const val TANPA_TANDA = 4

/** Penanda jadwal tirai tanpa gambar, supaya bisa dibatalkan. */
private val TIRAI = Any()

class MainActivity : Activity(), PendengarKamera, LapisanSentuh.Pendengar, SurfaceHolder.Callback {

    private enum class Mode(val label: String) { FOTO("Foto"), VIDEO("Video"), SINEMATIK("Sinematik") }
    private enum class Panel { TIDAK_ADA, FILTER, MANUAL, BUKAAN, STABIL }
    private enum class Param(val nama: String) { EV("EV"), ISO("ISO"), RANA("Rana"), FOKUS("Fokus"), WB("WB") }
    private enum class Rasio(val label: String, val nilai: Float) { EMPAT_TIGA("4:3", 3f / 4), ENAM_BELAS("16:9", 9f / 16), SATU("1:1", 1f) }

    private val ui = Handler(Looper.getMainLooper())
    private val kerja = Executors.newSingleThreadExecutor()
    private val kerjaRekam = Executors.newSingleThreadExecutor()
    private val simpanan by lazy { getSharedPreferences("setelan", Context.MODE_PRIVATE) }
    private val galeri by lazy { Galeri(applicationContext) }
    private val suara by lazy { MediaActionSound() }
    private val pengenal by lazy { Pengenal(applicationContext) }
    private val sahutan = Sahutan(SystemClock::elapsedRealtime) { Log.i("KameraPro", "Sahutan $it") }
    private val buku by lazy {
        object : BukuWarna {
            override fun baca(kunci: String) = simpanan.getString(kunci, null)
            override fun tulis(kunci: String, isi: String) = simpanan.edit().putString(kunci, isi).apply()
        }
    }
    private val gerak by lazy { Gerak(applicationContext, buku) }
    private lateinit var mesin: MesinGambar
    private lateinit var kamera: Kamera
    private var daftar: DaftarLensa? = null

    // ---- Keadaan ----

    @Volatile private var tampil = false
    private var mintaIzin = false
    private var mode = Mode.FOTO
    private val video get() = mode != Mode.FOTO
    private val sinema get() = mode == Mode.SINEMATIK
    private var bukaan = 2.8f
    private var stabil = Stabil.STABIL
    /** Susunan yang disederhanakan karena lensa atau HP tidak sanggup: 1 = gambar disalin, 2 = aliran ukuran biasa, 4 = [TANPA_TANDA]. */
    private val sederhana = HashMap<String, Int>()
    private var tanpaSalinMati = false
    /** Penstabil yang benar-benar berlaku sekarang. */
    private val stabilPakai get() = when {
        !video || !gerak.ada -> Stabil.MATI
        sinema && stabil == Stabil.HORIZON -> Stabil.STABIL
        else -> stabil
    }
    private var rekaman: PilihanVideo? = null // ukuran video yang sedang direkam
    private var belumSiap = 0
    private var depan = false
    private var peran = Peran.UTAMA
    private var zoom = 1f
    private var rasio = Rasio.EMPAT_TIGA
    private var pilihanVideo = PILIHAN_VIDEO[0]
    private var kilat = Kilat.MATI
    private var jeda = 0
    private var filter = DAFTAR_FILTER[0]
    private var kuat = 1f
    private var gaya = SetelanGaya()
    private var tabGaya = true
    /** Gaya dan filter tidak ditumpuk: yang terakhir dipilih yang berlaku. */
    private val filterPakai get() = if (filter.id != "none") filter else filterGaya(gaya)
    private val kuatPakai get() = if (filter.id != "none") kuat else 1f
    private var panel = Panel.TIDAK_ADA
    private var param = Param.EV
    private var setelan = Setelan()
    private var evGeser = false
    private var sudutHp = 0
    private var derajatHp = -1
    private var percobaan = 0
    private var bingkaiLalu = -1
    private var diamSejak = 0L
    private var konfig: Konfig? = null

    private var perekam: Perekam? = null
    @Volatile private var merekam = false
    private var mulaiRekam = 0L
    private var hitungan: Runnable? = null
    private var opsiFoto: Galeri.OpsiFoto? = null
    private var mediaTerakhir: Uri? = null

    private var garis get() = simpanan.getBoolean("garis", false); set(v) = simpan("garis", v)
    private var bunyi get() = simpanan.getBoolean("bunyi", true); set(v) = simpan("bunyi", v)
    private var cermin get() = simpanan.getBoolean("cermin", false); set(v) = simpan("cermin", v)
    private var hevc get() = simpanan.getBoolean("hevc", false); set(v) = simpan("hevc", v)
    private var fpsGelap get() = simpanan.getBoolean("fps_gelap", false); set(v) = simpan("fps_gelap", v)
    private fun simpan(k: String, v: Boolean) = simpanan.edit().putBoolean(k, v).apply()

    // ---- Tampilan ----

    private lateinit var akar: FrameLayout
    private lateinit var layar: SurfaceView
    private lateinit var tirai: ImageView
    private lateinit var sentuhan: LapisanSentuh
    private lateinit var barAtas: LinearLayout
    private lateinit var tKilat: TombolIkon
    private lateinit var tTimer: TombolIkon
    private lateinit var tRasio: TextView
    private lateinit var tStabil: TombolIkon
    private lateinit var tSetelan: TombolIkon
    private lateinit var barLensa: FrameLayout
    private lateinit var tFilter: TombolIkon
    private lateinit var tManual: TombolIkon
    private lateinit var keping: BarisKeping
    private lateinit var roda: RodaZoom
    private lateinit var barPanel: LinearLayout
    private lateinit var barBawah: LinearLayout
    private lateinit var barMode: LinearLayout
    private lateinit var tMode: List<TextView>
    private lateinit var petunjuk: TextView
    private lateinit var rana: TombolRana
    private lateinit var tGaleri: ImageView
    private lateinit var tBalik: TombolIkon
    private lateinit var lencanaRekam: TextView
    private lateinit var angkaJeda: TextView
    private lateinit var pesan: TextView
    private lateinit var lembar: FrameLayout
    private lateinit var layarIzin: LinearLayout
    private var gambarContoh: List<ImageView> = emptyList()
    private var sisiAtas = 0
    private var sisiBawah = 0
    private val batas = IntArray(4) // kiri, atas, lebar, tinggi pratinjau

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sahutan.mulai("buka aplikasi")
        val mula = SystemClock.elapsedRealtime()
        // Daftar lensa dibaca sementara tampilannya disusun
        if (punyaIzin(Manifest.permission.CAMERA)) bacaLensa()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setDecorFitsSystemWindows(false)
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        mesin = MesinGambar(pengenal, gerak) { ui.post { gambarMasuk() } }
        if (Build.VERSION.SDK_INT >= 31) mesin.pacu(Pemacu(applicationContext))
        mesin.terlaluGelap = { lensa, kali -> diUi { teleDitolak(lensa, kali) } }
        mesin.tanpaSalinGagal = { diUi { tanpaSalinMati = true; konfig = null; if (tampil) terapkan() } }
        kamera = Kamera(getSystemService(CameraManager::class.java), mesin, buku, this)
        muatSetelan()
        val siap = SystemClock.elapsedRealtime()
        bangun()
        Log.i("KameraPro", "Mesin disiapkan ${siap - mula} ms, tampilan ${SystemClock.elapsedRealtime() - siap} ms")
        window.insetsController?.apply {
            hide(WindowInsets.Type.statusBars())
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        segarkan()
    }

    private fun muatSetelan() {
        filter = DAFTAR_FILTER.firstOrNull { it.id == simpanan.getString("filter", "none") } ?: DAFTAR_FILTER[0]
        kuat = simpanan.getFloat("kuat", 1f)
        rasio = Rasio.entries[simpanan.getInt("rasio", 0).coerceIn(0, 2)]
        pilihanVideo = PILIHAN_VIDEO[simpanan.getInt("video", 0).coerceIn(0, 2)]
        kilat = Kilat.entries[simpanan.getInt("kilat", 0).coerceIn(0, 2)]
        bukaan = simpanan.getFloat("bukaan", 2.8f)
        stabil = Stabil.entries[simpanan.getInt("stabil", Stabil.STABIL.ordinal).coerceIn(0, 2)]
        if (filter.id == "none") gaya = gayaTersimpan(simpanan.getString("gaya", null))
        tabGaya = filter.id == "none"
        terapkanWarna()
        mesin.bukaan = bukaan
    }

    override fun onResume() {
        super.onResume()
        tampil = true
        arahHp.enable()
        if (punyaIzin(Manifest.permission.CAMERA)) {
            layarIzin.visibility = View.GONE
            mulaiKamera()
            ui.removeCallbacks(pengawas)
            ui.post(pengawas)
        } else if (!mintaIzin) {
            mintaIzin = true
            layarIzin.visibility = View.VISIBLE
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
        }
    }

    override fun onPause() {
        tampil = false
        bertukar = false
        ujian?.batal = true
        arahHp.disable()
        batalHitungan()
        if (merekam) berhentiRekam()
        ui.removeCallbacks(contohBerkala)
        ui.removeCallbacks(ulangKamera)
        ui.removeCallbacks(pengawas)
        ui.removeCallbacks(aturSiaga)
        kerjaRekam.execute { samakanSiaga(null); siagaDitolak = null }
        kamera.lepas()
        gerak.nyalakan(false)
        mesin.istirahat()
        konfig = null
        roda.tutup()
        tutupTirai()
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        kerjaRekam.shutdown()
        kerja.shutdown()
        kamera.tutup()
        ui.postDelayed({ mesin.tutup(); pengenal.tutup() }, 1200)
    }

    private fun punyaIzin(i: String) = checkSelfPermission(i) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(kode: Int, izin: Array<out String>, jawaban: IntArray) {
        // onResume dipanggil setelah ini dan memulai kamera bila izinnya diberikan.
        if (punyaIzin(Manifest.permission.CAMERA)) layarIzin.visibility = View.GONE
    }

    // ---- Kamera ----

    private fun mulaiKamera() {
        percobaan = 0
        val ada = daftar
        if (ada != null) { ada.pulihkan(); terapkan(); return }
        bacaLensa()
    }

    private var membacaLensa = false
    /** Kameranya langsung dibuka begitu daftar lensanya ada. Mencari foto terakhir bisa lama, jadi dikerjakan sesudahnya. */
    private fun bacaLensa() {
        if (membacaLensa) return
        membacaLensa = true
        kerja.execute {
            val d = try { DaftarLensa(getSystemService(CameraManager::class.java)) } catch (e: Exception) {
                Log.e("KameraPro", "Membaca lensa", e); null
            }
            // Mendahului penggambaran tampilan yang pertama, supaya kameranya mulai terbuka bersamaan dengannya
            ui.postAtFrontOfQueue {
                membacaLensa = false
                if (isDestroyed) return@postAtFrontOfQueue
                if (d == null) { beriPesan("Kamera tidak terbaca. Buka ulang aplikasinya."); return@postAtFrontOfQueue }
                daftar = d
                sahutan.sampai("buka aplikasi", "daftar lensa", false)
                bangunKeping()
                terapkan()
            }
            val mula = SystemClock.elapsedRealtime()
            for (b in intArrayOf(MediaActionSound.SHUTTER_CLICK, MediaActionSound.START_VIDEO_RECORDING, MediaActionSound.STOP_VIDEO_RECORDING)) suara.load(b)
            galeri.buangSisa()
            val akhir = galeri.terakhir()
            val kecil = akhir?.let { galeri.gambarKecil(it) }
            Log.i("KameraPro", "Bunyi dan galeri disiapkan ${SystemClock.elapsedRealtime() - mula} ms")
            diUi { if (akhir != null && mediaTerakhir == null) { mediaTerakhir = akhir; pasangGambarKecil(kecil) } }
        }
    }

    private fun lensaKini(): Lensa? {
        val d = daftar ?: return null
        if (depan) return d.ambil(Peran.DEPAN)
        return d.ambil(peran) ?: d.ambil(Peran.UTAMA)
    }

    /**
     * Samakan kamera, zoom, dan tampilan dengan keadaan saat ini. [ringan] dipakai untuk gerakan jari:
     * tata letak tidak dihitung ulang selama lensanya sama, supaya zoom dan penggaris tetap mulus.
     */
    private fun terapkan(ringan: Boolean = false) {
        val d = daftar ?: return
        if (!tampil) return
        zoom = zoom.coerceIn(batasZoom(depan, d.tersedia(), video))
        if (penilaiUntuk != video) { penilaiUntuk = video; penilaiTele.ulang(if (video) PenilaiTele.VIDEO else PenilaiTele.FOTO) }
        peran = if (depan) Peran.DEPAN else peranUntukZoom(zoom, peran, if (penilaiTele.redup && ujian == null) d.tersedia() - Peran.TELE else d.tersedia())
        val l = lensaKini()
        if (l == null) { beriPesan("Kamera ini tidak tersedia."); return }
        val st = stabilPakai
        val k = konfigUntuk(d, l)
        if (k == null) { beriPesan("Lensa ini tidak bisa merekam video."); mode = Mode.FOTO; terapkan(); return }
        val v = k.video
        hematkanLayar(v?.let { resepUntuk(l, it, st) }?.hemat == true)
        val sama = k == konfig
        if (!sama) {
            // Selama merekam, mesin gambar menampilkan gambar terakhir yang memburam sebagai gantinya
            if (!k.menyatu(konfig) && kamera.susunanAktif != k && !merekam) tutupTirai()
            bingkaiLalu = -1
            diamSejak = SystemClock.elapsedRealtime()
            lajuDari = mesin.bingkaiMasuk
            lajuSejak = diamSejak
            lajuHangat = false
            lajuLambat = false
        }
        mesin.modeSinema = sinema
        // Semua lensa memakai bentuk yang sama supaya luas gambar tidak melompat saat lensa berganti
        mesin.stabil = if (v == null || st == Stabil.MATI) null else {
            val hasil = rekaman ?: videoHasil(l, v)
            val lensa = if (depan) listOf(l) else listOf(Peran.ULTRA, Peran.UTAMA, Peran.TELE).mapNotNull(d::ambil)
            val bentuk = lensa.map { x ->
                val vx = cocokkanVideo(x.video, hasil) ?: hasil
                aliranUntuk(x, vx, st)?.let { it.tinggi.toFloat() / it.lebar } ?: (vx.tinggi.toFloat() / vx.lebar)
            }
            // Pada kunci horizon luas hasilnya bergantung pada bentuk ini. Selain itu penampungnya boleh seluas lensa terluas,
            // supaya lensa yang alirannya lebih sempit tidak ikut mengurangi ruang gerak lensa lain.
            Triple(st, hasil, if (st == Stabil.HORIZON && !sinema) bentuk.min() else bentuk.max())
        }
        gerak.nyalakan(true) // juga di mode foto, untuk pergantian lensa
        if (konfig?.lensa !== l) {
            sentuhan.hapusFokus()
            setelan = setelan.copy(fokus = null)
        }
        konfig = k
        setelan = setelan.copy(zoom = zoomLokal(l.peran, zoom, d.banding), senter = video && setelan.senter && l.adaKilat)
        // Lensa belakang lainnya dengan pengaturan yang sama, supaya bisa siaga dan langsung tampil saat dipilih
        val sekitar = if (ringan && sama) null else if (depan || ujian != null) emptyList()
            else listOf(Peran.ULTRA, Peran.UTAMA, Peran.TELE).filter { it != l.peran && it in d.tersedia() }.mapNotNull { p -> d.ambil(p)?.let { konfigUntuk(d, it) } }
        kamera.atur(k, setelan, sekitar)
        mesin.tampilkan(k.zoomDasar * setelan.zoom, ringan)
        if (!(ringan && sama)) jadwalkanSiaga()
        if (ringan && sama) {
            segarkanKeping()
            tManual.menyala = panel == Panel.MANUAL || manualAktif()
        } else segarkan()
    }

    /** Susunan kamera untuk lensa [l] menurut pengaturan saat ini, atau null bila ia tidak bisa merekam video. */
    private fun konfigUntuk(d: DaftarLensa, l: Lensa): Konfig? {
        // Ukuran video tetap selama merekam; lensa yang tidak sanggup mengirim ukuran terbesar yang ia bisa.
        val st = stabilPakai
        val v = if (video) cocokkanVideo(l.video, rekaman ?: if (sinema) VIDEO_SINEMATIK else if (st == Stabil.HORIZON) VIDEO_HORIZON else pilihanVideo)?.let { if (rekaman != null) lajuResep(l, it, st) else lajuPakai(l, it, st) } ?: return null else null
        val langsung = ujian?.permukaan // uji: kamera mengirim langsung ke perekam, layar memakai aliran kecil
        val r = v?.let { resepUntuk(l, it, st) }
        val aliran = if (langsung != null) Ukuran(1920, 1080) else if (v == null || st == Stabil.MATI) null else aliranUntuk(l, v, st)
        // Semua video ditandai untuk perekam; tanpa tanda itu V60 kadang memperlakukannya sebagai pratinjau dan melewatkan gambar
        val redam = if (v == null) CaraRedam.BAKU else redamUntuk(l)
        val guna = r?.guna ?: if (v != null && tingkat(l, v, st) and (1 or TANPA_TANDA) == 0) 1 else 0
        val tahan = if (v == null || tingkat(l, v, st) and 1 != 0) 0
            else if (st == Stabil.MATI || sinema) (if (guna > 0 && langsung == null) 1 else 0) // tidak ditahan, tetapi tandanya hanya ada di jalur ini
            else susunStabil(st, rekaman ?: videoHasil(l, v), 0.75f, false).tunda
        return Konfig(l, v, d.zoomDasar(l), st, aliran, tahan, guna, r?.ringan == true, langsung, redam)
    }

    /** Cara mematikan peredam bintik kamera pada lensa ini: hasil uji bayangan, atau yang baku. Kamera depan dan telefoto mengikuti lensa utama. */
    private fun redamUntuk(l: Lensa): CaraRedam {
        ujian?.cara?.let { return it }
        if (l.id in redamDitolak) return CaraRedam.LAMA
        return redamTersimpan.getOrPut(l.id) {
            val milik = CaraRedam.baca(simpanan.getString("redam_${l.id}", null))
            // Kalau telefoto memakai jalur lain, pajanannya bisa jauh lebih pendek daripada lensa utama dan 3x menjadi nyaris hitam
            val ikut = l.depan && milik == null || l.peran == Peran.TELE
            if (ikut) daftar?.ambil(Peran.UTAMA)?.let { redamUntuk(it) } ?: CaraRedam.BAKU else milik ?: CaraRedam.BAKU
        }
    }
    private val redamTersimpan = HashMap<String, CaraRedam>()
    /** Lensa yang menolak susunan ini sejak aplikasi dibuka. Alasannya bisa hal lain, jadi tidak diingat selamanya. */
    private val redamDitolak = HashSet<String>()

    /** Ukuran video yang akan direkam. Mulai dari 0,6× tetap memakai pilihan pengguna, supaya pindah ke 1× atau 3× tidak turun mutu. */
    private fun videoHasil(l: Lensa, v: PilihanVideo): PilihanVideo =
        if (sinema || l.depan || stabilPakai == Stabil.HORIZON) v
        else daftar?.ambil(Peran.UTAMA)?.let { u -> cocokkanVideo(u.video, pilihanVideo)?.let { lajuPakai(u, it, stabilPakai) } } ?: v

    private fun aliranUntuk(l: Lensa, v: PilihanVideo, st: Stabil): Ukuran? {
        val biasa = resepUntuk(l, v, st)?.let { !it.luas } ?: (tingkat(l, v, st) and 2 != 0 || redamUntuk(l).biasa)
        return if (biasa) null else l.aliranStabil(v, st, sinema)
    }

    /** Cara yang dipilih oleh uji kelancaran untuk lensa dan ukuran video ini, atau yang sedang diuji. */
    private fun resepUntuk(l: Lensa, v: PilihanVideo, st: Stabil): Resep? {
        ujian?.let { return it.resep }
        if (sinema || st != Stabil.STABIL) return null
        return resep.getOrPut(kunciResep(l, v)) { Resep.baca(simpanan.getString(kunciResep(l, v), null)) }
    }
    private val resep = HashMap<String, Resep?>()
    /** Tiap lensa punya kesanggupan sendiri, jadi hasil uji satu lensa tidak berlaku untuk lensa lain. */
    private fun kunciResep(l: Lensa, v: PilihanVideo) = "resep_${v.lebar}" + (if (v.fps > 30) "x${v.fps}" else "") + (if (l.peran == Peran.UTAMA) "" else "_${l.peran}")
    private fun lajuResep(l: Lensa, v: PilihanVideo, st: Stabil) = resepUntuk(l, v, st)?.fps?.let { v.copy(fps = it) } ?: v

    /** Laju yang benar-benar dipakai: menurut hasil uji, lalu 24 per detik bila gelap dan sakelarnya menyala. */
    private fun lajuPakai(l: Lensa, v: PilihanVideo, st: Stabil): PilihanVideo {
        val r = lajuResep(l, v, st)
        return if (bolehGelap && penilaiGelap.gelap && r.fps == 30 && l.bisa24 && lensaKini()?.bisa24 == true) r.copy(fps = 24) else r
    }
    private val penilaiGelap = PenilaiGelap()
    private val bolehGelap get() = fpsGelap && video && !sinema && ujian == null && setelan.iso == null && setelan.rana == null

    /** Dinilai hanya di luar rekaman: laju sebuah video tidak boleh berubah di tengah jalan. */
    private fun nilaiGelap(kini: Long) {
        if (merekam || rana.sibuk) return
        if (!bolehGelap) { if (penilaiGelap.gelap) { penilaiGelap.ulang(); terapkan() }; return }
        val p = kamera.pantauan
        if (mesin.pajananSiap && penilaiGelap.terima(kini, kegelapan(p.iso, p.rana))) terapkan()
    }

    private val penilaiTele = PenilaiTele()
    /** Mode video saat [penilaiTele] terakhir dimulai. */
    private var penilaiUntuk: Boolean? = null
    private var pajananDicatat = 0f
    /** Kegelapan terakhir menurut lensa utama sendiri. */
    private var gelapUtama = 0f

    /** Di tempat gelap 3× dipotong dari lensa utama. Berlaku juga selagi merekam: pergantiannya sehalus ganti lensa biasa. */
    private fun nilaiTele() {
        val l = lensaKini() ?: return
        if (l.depan || ujian != null || !mesin.pajananSiap || manualAktif() || (rana.sibuk && !merekam)) return
        val p = kamera.pantauan
        val gelap = kegelapan(p.isoPenuh, p.rana) - if (l.peran == Peran.TELE) PenilaiTele.EV_TELE else 0f
        if (merekam && kotlin.math.abs(gelap - pajananDicatat) > 0.4f) { pajananDicatat = gelap; mesin.buku.tulis("pajanan L${l.id}: ISO ${p.iso} x ${p.penguat}%, ${"%.1f".format(java.util.Locale.ROOT, p.rana / 1e6)} ms, gelap ${"%.1f".format(java.util.Locale.ROOT, gelap)}") }
        if (l.peran == Peran.ULTRA) return
        if (l.peran == Peran.UTAMA) gelapUtama = gelap
        if (penilaiTele.terima(SystemClock.elapsedRealtime(), gelap) && zoom >= 2.85f) terapkan()
    }

    private fun teleDitolak(lensa: String, kali: Float) {
        val tele = daftar?.ambil(Peran.TELE) ?: return
        if (lensa != tele.id || ujian != null || !tampil || peran != Peran.TELE || manualAktif()) return
        penilaiTele.tolak(gelapUtama)
        mesin.buku.tulis("3x dipotong dari lensa utama")
        terapkan()
        beriPesan("Terlalu gelap untuk lensa 3×. Memakai lensa utama.")
    }

    private var layarHemat = 0L
    /** Pratinjau yang lebih kecil dan layar 60 Hz meringankan GPU dan memori selama merekam. */
    private fun hematkanLayar(ya: Boolean) {
        val baru = if (ya) (batas[2].toLong() shl 32) or batas[3].toLong() else 0L
        if (baru == layarHemat) return
        layarHemat = baru
        if (ya) layar.holder.setFixedSize((batas[2] * 0.6f).roundToInt(), (batas[3] * 0.6f).roundToInt()) else layar.holder.setSizeFromLayout()
        window.attributes = window.attributes.apply { preferredRefreshRate = if (ya) 60f else 0f }
    }

    private fun kunciAliran(l: Lensa, v: PilihanVideo, st: Stabil) = "${l.id}/${v.lebar}x${v.dasar().fps}/${if (sinema) "s" else st.ordinal}"
    private fun tingkat(l: Lensa, v: PilihanVideo, st: Stabil): Int {
        val k = kunciAliran(l, v, st)
        // Telefoto V60 melewatkan sepertiga gambarnya pada aliran 4096 x 3072, jadi untuk 4K ia mulai dari aliran seukuran videonya
        return sederhana.getOrPut(k) { if (simpanan.getBoolean("berat_$k", false) || (l.peran == Peran.TELE && v.lebar >= 3840)) 2 else 0 } or (if (tanpaSalinMati) 1 else 0)
    }

    override fun aliranDitolak(lensa: Lensa) = diUi {
        ujian?.let { it.ditolak = "ditolak kamera"; return@diUi }
        val k = konfig
        val v = k?.video
        if (k != null && v != null && k.redam != CaraRedam.LAMA && redamDitolak.add(k.lensa.id)) { // sakelar tambahannya yang pertama dicurigai
            Log.w("KameraPro", "Lensa ${k.lensa.id} menolak cara redam ${k.redam}")
            konfig = null
            if (tampil) terapkan()
            return@diUi
        }
        if (v != null && resepUntuk(k.lensa, v, k.stabil) != null) { // hasil uji tidak berlaku lagi
            resep[kunciResep(k.lensa, v)] = null
            simpanan.edit().remove(kunciResep(k.lensa, v)).apply()
            konfig = null
            if (tampil) terapkan()
            return@diUi
        }
        if (k != null && v != null && k.lensa === lensa) {
            val lama = tingkat(lensa, v, k.stabil)
            val kunci = kunciAliran(lensa, v, k.stabil)
            val baru = if (k.guna > 0) lama or TANPA_TANDA else (lama and TANPA_TANDA) or (if (sinema) 2 else minOf(3, (lama and 3) + 1))
            Log.w("KameraPro", "Lensa ${lensa.id} menolak susunan video $lama, mencoba $baru")
            sederhana[kunci] = baru
        }
        konfig = null
        if (tampil) terapkan()
    }

    /** Pakai aliran ukuran biasa untuk lensa dan ukuran video ini. [ingat] = juga saat aplikasi dibuka lagi. */
    private fun ringankan(k: Konfig, ingat: Boolean) {
        val v = k.video ?: return
        val kunci = kunciAliran(k.lensa, v, k.stabil)
        sederhana[kunci] = tingkat(k.lensa, v, k.stabil) or 2
        if (ingat) simpanan.edit().putBoolean("berat_$kunci", true).apply()
        if (konfig === k) konfig = null
        if (tampil) terapkan()
    }

    /** Setelah merekam: bila banyak bingkai hilang, rekaman berikutnya memakai susunan yang lebih ringan. */
    private fun nilaiRekaman(k: Konfig?, h: MesinGambar.HasilRekam?) {
        // Kunci horizon tidak diringankan: tanpa aliran 4:3 gambarnya menjadi terlalu sempit
        if (k == null || h == null || sinema || k.stabil != Stabil.STABIL) return
        val d = daftar ?: return
        for (p in listOf(Peran.ULTRA, Peran.UTAMA, Peran.TELE, Peran.DEPAN)) {
            val l = d.ambil(p) ?: continue
            val (datang, hilang) = h.perLensa[l.id] ?: continue
            if (datang + hilang < 60 || hilang < 2 * BATAS_HILANG * (datang + hilang)) continue // yang lebih sedikit dari ini sudah terisi
            val v = cocokkanVideo(l.video, pilihanVideo) ?: continue
            Log.w("KameraPro", "Lensa ${l.id}: $hilang dari ${datang + hilang} gambar hilang")
            if (resepUntuk(l, v, k.stabil) == null && tingkat(l, v, k.stabil) and 2 == 0 && l.aliranStabil(v, k.stabil, false) != null) {
                val kunci = kunciAliran(l, v, k.stabil)
                sederhana[kunci] = tingkat(l, v, k.stabil) or 2
                simpanan.edit().putBoolean("berat_$kunci", true).apply()
                if (tampil) terapkan()
            }
            beriPesan("Sebagian gambar dari lensa ${p.label}× tadi hilang. Pindah ke lensa itu, lalu jalankan Uji kelancaran di Pengaturan.", 6000)
            return
        }
    }

    private fun gambarMasuk() {
        bertukar = false
        if (!tampil) return
        percobaan = 0
        tiraiKe++ // salinan yang belum jadi tidak dipakai lagi
        for (n in listOf("buka aplikasi", "ganti mode", "ganti kamera")) sahutan.sampai(n, "gambar pertama")
        tirai.animate().alpha(0f).setDuration(140).start()
        ui.removeCallbacks(contohBerkala)
        if (panel == Panel.FILTER && !tabGaya) ui.post(contohBerkala)
    }

    /**
     * Kamera bisa saja terbuka tanpa galat tetapi tidak pernah mengirim gambar, sehingga layar hitam terus.
     * Pengawas ini mendeteksinya, lalu mencoba lagi atau pindah ke lensa utama.
     */
    private val pengawas = object : Runnable {
        override fun run() {
            if (!tampil) return
            ui.postDelayed(this, 500)
            if (sinema) periksaSinematik()
            val l = konfig?.lensa ?: return
            val kini = SystemClock.elapsedRealtime()
            val jumlah = mesin.bingkaiMasuk
            nilaiGelap(kini)
            nilaiTele()
            if (periksaLaju(l, jumlah, kini)) return
            if (!mesin.menjawab() || jumlah != bingkaiLalu || rana.sibuk) { bingkaiLalu = jumlah; diamSejak = kini; return }
            if (kini - diamSejak < 4000) return
            Log.w("KameraPro", "Lensa ${l.id} diam")
            kamera.lepas()
            if (konfig?.let { it.aliran != null || it.tahan > 0 } == true) { aliranDitolak(l); diamSejak = kini; return }
            kameraGagal(l, "Kamera tidak mengirim gambar", l.peran == Peran.UTAMA || l.depan)
        }
    }

    private var lajuDari = 0
    private var lajuSejak = 0L
    private var lajuHangat = false
    private var lajuLambat = false

    /** Lensa yang mengirim aliran luas terlalu lambat dikembalikan ke ukuran biasa. True bila baru saja diganti. */
    private fun periksaLaju(l: Lensa, jumlah: Int, kini: Long): Boolean {
        val k = konfig
        val fps = k?.video?.fps
        if (k?.aliran == null || fps == null || resepUntuk(k.lensa, k.video, k.stabil) != null || merekam || rana.sibuk || jumlah < lajuDari || kamera.pantauan.rana > 1_100_000_000L / fps || mesin.gpuSibuk) {
            lajuDari = jumlah; lajuSejak = kini
            return false
        }
        // Dua detik pertama tidak dihitung karena kamera baru dibuka
        if (!lajuHangat) {
            if (kini - lajuSejak >= 2000) { lajuHangat = true; lajuDari = jumlah; lajuSejak = kini }
            return false
        }
        if (kini - lajuSejak < 3000) return false
        val laju = (jumlah - lajuDari) * 1000f / (kini - lajuSejak)
        lajuDari = jumlah
        lajuSejak = kini
        val lambat = laju >= 5f && laju < fps * (if (mesin.langsung) 0.92f else 0.75f) // di bawah 5 berarti lensanya diam, urusan pengawas
        if (!lambat || !lajuLambat) { lajuLambat = lambat; return false }
        Log.w("KameraPro", "Lensa ${l.id}: aliran ${k.aliran} hanya $laju bingkai/detik")
        ringankan(k, false)
        return true
    }

    private val ulangKamera = Runnable { if (tampil) terapkan() }

    override fun kameraGagal(lensa: Lensa, pesan: String, bisaDicobaLagi: Boolean) = diUi {
        ujian?.let { it.ditolak = pesan.lowercase(); return@diUi }
        if (!tampil) return@diUi
        konfig = null
        if (bisaDicobaLagi && percobaan < 4) {
            percobaan++
            ui.postDelayed(ulangKamera, 500L * percobaan)
            return@diUi
        }
        percobaan = 0
        when (lensa.peran) {
            Peran.ULTRA, Peran.TELE -> {
                daftar?.tandaiRusak(lensa)
                bangunKeping()
                beriPesan("Lensa ${lensa.peran.label}× tidak bisa dibuka. Memakai lensa utama.")
                terapkan()
            }
            else -> {
                if (merekam && lensa.depan) { // rekaman yang dimulai dari belakang tetap diselamatkan
                    beriPesan("Kamera depan tidak bisa dibuka. Rekaman dilanjutkan dengan kamera belakang.")
                    tukarKamera()
                    return@diUi
                }
                bertukar = false
                if (merekam) berhentiRekam()
                beriPesan("$pesan. Tutup aplikasi lain, lalu buka lagi kamera ini.", 5000)
            }
        }
    }

    private fun aturZoom(z: Float, ringan: Boolean = false) {
        zoom = z
        terapkan(ringan)
    }

    private fun pilihZoom(z: Float) {
        lepasFokus()
        aturZoom(z)
    }

    private val pendengarRoda = object : RodaZoom.Pendengar {
        override fun zoomKini() = zoom
        override fun skalaKini(): SkalaZoom {
            val d = daftar
            fun mm(p: Peran) = d?.ambil(p)?.setara
            return skalaZoom(batasZoom(depan, d?.tersedia().orEmpty(), video)) { z ->
                when (z) { ZOOM_MIN -> mm(Peran.ULTRA); 1f -> mm(Peran.UTAMA); 2f -> mm(Peran.UTAMA)?.times(2); 3f -> mm(Peran.TELE); else -> null }?.roundToInt()
            }
        }
        override fun putar(z: Float) = aturZoom(z, true)
        override fun tampak(ya: Boolean) {
            for (v in listOf(keping, tFilter, tManual, barPanel)) v.animate().alpha(if (ya) 0f else 1f).setDuration(if (ya) 90 else 180).start()
        }
    }

    // ---- Gerakan di pratinjau ----

    override fun cubit(kali: Float) {
        val d = daftar ?: return
        aturZoom((zoom * kali).coerceIn(batasZoom(depan, d.tersedia(), video)), true)
    }

    override fun cubitSelesai() = Unit

    override fun usap(maju: Boolean) {
        if (panel == Panel.TIDAK_ADA) Mode.entries.getOrNull(mode.ordinal + if (maju) 1 else -1)?.let(::gantiMode)
    }

    override fun sentuh(x: Float, y: Float, kunci: Boolean) {
        val l = lensaKini() ?: return
        val aliran = konfig?.aliran?.let { it.tinggi.toFloat() / it.lebar } ?: konfig?.video?.let { it.tinggi.toFloat() / it.lebar }
            ?: (l.pratinjau.height.toFloat() / l.pratinjau.width)
        // Bila distabilkan, gambar di layar sudah digeser dan diputar; cari dulu letak aslinya pada gambar lensa
        val asli = mesin.keLensa(x, y)
        val (sx, sy) = titikSensor(asli?.first ?: x, asli?.second ?: y, l.sudutSensor, l.depan, aliran,
            if (asli != null) aliran else batas[2].toFloat() / batas[3], l.sensor.height().toFloat() / l.sensor.width())
        if (evGeser) { evGeser = false; setelan = setelan.copy(ev = 0); terapkan() }
        kamera.fokusKe(sx, sy, kunci)
        ui.removeCallbacks(lepasOtomatis)
        if (!kunci) ui.postDelayed(lepasOtomatis, 5000)
        if (sinema) {
            // Ketuk apa saja: fokus berpindah ke sana dan mengikutinya. Ketuk objek yang sama lagi: kembali otomatis.
            val f = pengenal.keadaan
            val (fx, fy) = mesin.keLayar(f.x, f.y)
            val lagi = f.memilih && kotlin.math.hypot((x - fx) * batas[2], (y - fy) * batas[3]) < dp(40f)
            if (lagi) { pengenal.otomatis(); lepasFokus(); beriPesan("Fokus otomatis", 1200) }
            else { mesin.keAnalisis(x, y).let { (u, v) -> pengenal.pilih(u.coerceIn(0f, 1f), v.coerceIn(0f, 1f)) }; sentuhan.terang("Mengikuti"); ui.removeCallbacks(ikutiFokus); ui.postDelayed(ikutiFokus, 350) }
        }
    }

    private val lepasOtomatis = Runnable { lepasFokus() }

    /** Tanda fokus bergerak bersama objek yang diikuti. */
    private val ikutiFokus = object : Runnable {
        override fun run() {
            val f = pengenal.keadaan
            if (!sinema || !tampil || !f.memilih) { sentuhan.lacak(-1f, -1f); return }
            mesin.keLayar(f.x, f.y).let { (u, v) -> sentuhan.lacak(u.coerceIn(0f, 1f), v.coerceIn(0f, 1f)) }
            ui.postDelayed(this, 33)
        }
    }

    private fun lepasFokus() {
        ui.removeCallbacks(lepasOtomatis)
        sentuhan.hapusFokus()
        kamera.lepasFokus()
        if (evGeser) { evGeser = false; setelan = setelan.copy(ev = 0); terapkan() }
    }

    override fun geserTerang(langkah: Int) {
        val l = lensaKini() ?: return
        if (setelan.iso != null || setelan.rana != null) return
        evGeser = true
        val ev = (setelan.ev + langkah).coerceIn(l.rentangEv.lower, l.rentangEv.upper)
        setelan = setelan.copy(ev = ev)
        sentuhan.terang("EV " + labelEv(ev, l.langkahEv))
        ui.removeCallbacks(lepasOtomatis)
        ui.postDelayed(lepasOtomatis, 5000)
        terapkan(true)
    }

    override fun fokusSelesai(tepat: Boolean) = diUi { sentuhan.hasilFokus(tepat) }

    // ---- Foto ----

    /** Jepretan dan mode yang diminta selagi aplikasi masih sibuk. Dikerjakan begitu selesai, bukan diabaikan. */
    private var fotoNanti = false
    private var modeNanti: Mode? = null

    /** Pekerjaan sebelumnya selesai: tombolnya bisa dipakai lagi. */
    private fun luang() {
        rana.sibuk = false
        val m = modeNanti
        val f = fotoNanti
        modeNanti = null
        fotoNanti = false
        if (!tampil || merekam) return
        if (m != null) gantiMode(m) else if (f && !video) jepret()
    }

    private fun tekanRana() {
        rana.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        when {
            lembar.visibility == View.VISIBLE || layarIzin.visibility == View.VISIBLE -> Unit
            merekam -> berhentiRekam()
            video -> mulaiMerekam()
            hitungan != null -> batalHitungan()
            jeda > 0 -> hitungMundur(jeda)
            else -> jepret()
        }
    }

    private fun hitungMundur(sisa: Int) {
        angkaJeda.visibility = View.VISIBLE
        angkaJeda.text = sisa.toString()
        val r = Runnable {
            if (sisa > 1) hitungMundur(sisa - 1) else { batalHitungan(); jepret() }
        }
        hitungan = r
        ui.postDelayed(r, 1000)
    }

    private fun batalHitungan() {
        hitungan?.let(ui::removeCallbacks)
        hitungan = null
        angkaJeda.visibility = View.GONE
    }

    private fun jepret() {
        val l = konfig?.lensa ?: return
        if (rana.sibuk) { fotoNanti = true; return }
        rana.sibuk = true
        sahutan.mulai("jepret")
        opsiFoto = Galeri.OpsiFoto(filterPakai, kuatPakai, rasio.nilai.takeIf { rasio != Rasio.EMPAT_TIGA },
            l.depan && cermin, sudutHp % 180 != 0)
        kamera.ambilFoto(putarFoto(l.sudutSensor, sudutHp, l.depan), kilat)
    }

    override fun rana() = diUi {
        sahutan.sampai("jepret", "rana", false)
        if (bunyi) suara.play(MediaActionSound.SHUTTER_CLICK)
        tirai.animate().cancel()
        tirai.setImageDrawable(null)
        tirai.alpha = 0.85f
        tirai.animate().alpha(0f).setDuration(140).start()
    }

    override fun foto(jpeg: ByteArray) {
        val o = opsiFoto ?: return
        if (!kamera.fotoBerkilat) o.koreksi = mesin.koreksiKini
        diUi { sahutan.sampai("jepret", "foto jadi"); luang() }
        if (kerja.isShutdown) return
        kerja.execute {
            val u = galeri.simpanFoto(jpeg, o)
            val kecil = u?.let { galeri.gambarKecil(it) }
            diUi { if (u != null) { mediaTerakhir = u; pasangGambarKecil(kecil) } else beriPesan("Foto gagal disimpan. Periksa sisa penyimpanan.") }
        }
    }

    override fun fotoGagal() = diUi {
        sahutan.batal("jepret")
        fotoNanti = false
        if (rana.sibuk) { luang(); if (tampil) beriPesan("Foto gagal diambil. Coba lagi.") }
    }

    // ---- Video ----

    private fun mulaiMerekam() {
        val k = konfig ?: return
        val p = k.video?.let { videoHasil(k.lensa, it) } ?: return
        if (rana.sibuk) return
        rana.sibuk = true
        val adaSuara = punyaIzin(Manifest.permission.RECORD_AUDIO)
        val putar = putarVideo(sudutHp)
        val balikDepan = if (cermin) 0 else sumbuCermin(sudutHp)
        val h265 = hevc
        pemanas?.cukup = true
        sahutan.mulai("mulai merekam")
        if (bunyi) suara.play(MediaActionSound.START_VIDEO_RECORDING)
        lencanaRekam.text = labelDurasi(0)
        merekam = true
        rekaman = p
        segarkan()
        kerjaRekam.execute {
            try {
                val bentuk = BentukRekam(p, h265, adaSuara, putar)
                val disiapkan = siaga?.bentuk == bentuk
                samakanSiaga(bentuk)
                fun coba(r: Perekam): Perekam {
                    kamera.gagalTangkap = 0
                    kamera.gambarHilang = 0
                    // Gambarnya dialirkan dulu, baru perekamnya dimulai: yang terlalu dini dibuang Android. Kalau sebaliknya, suara sudah
                    // berjalan sebelum gambar pertama datang, dan awal videonya tampak membeku.
                    mesin.pasangPerekam(r.permukaan, p.lebar, p.tinggi, p.fps, balikDepan)
                    mesin.buku.tulis("${kamera.keadaanRedam}, ${kamera.keadaanSiaga}, 3x dari ${if (penilaiTele.redup) "lensa utama" else "telefoto"} (gelap ${"%.1f".format(java.util.Locale.ROOT, gelapUtama)}, batas ${"%.1f".format(java.util.Locale.ROOT, penilaiTele.batas)})")
                    try { r.mulai() } catch (e: Exception) { mesin.lepasPerekam(); throw e }
                    return r
                }
                val siap = siaga?.alat
                siaga = null
                perekam = try { siap?.let(::coba) } catch (e: Exception) { Log.w("KameraPro", "Perekam siaga ditolak", e); null }
                    ?: coba(Perekam(applicationContext, galeri, p, h265, adaSuara, putar) { diUi { if (merekam) berhentiRekam() } })
                mesin.buku.tulis(if (siap == null) "perekam mulai" else "perekam mulai, ${if (disiapkan) "sudah siaga" else "baru disiapkan"} ($catatanSiaga)")
                diUi {
                    sahutan.sampai("mulai merekam", "berjalan")
                    if (merekam) luang() // kalau sudah dihentikan lagi, tombolnya menunggu sampai videonya tersimpan
                    mulaiRekam = SystemClock.elapsedRealtime()
                    if (merekam) detak.run()
                    if (!adaSuara) beriPesan("Izin mikrofon belum diberikan, jadi video tanpa suara.")
                }
            } catch (e: Exception) {
                Log.e("KameraPro", "Mulai merekam", e)
                diUi {
                    merekam = false
                    rekaman = null
                    luang()
                    beriPesan("Perekaman gagal dimulai. Coba resolusi lain.")
                    segarkan()
                }
            }
        }
    }

    // ---- Perekam siaga ----

    private data class BentukRekam(val ukuran: PilihanVideo, val hevc: Boolean, val suara: Boolean, val putar: Int)
    private class Siaga(val bentuk: BentukRekam, val alat: Perekam)
    /**
     * Selama mode video terbuka, perekam berikutnya sudah disiapkan beserta bak gambarnya. Menyiapkannya saat tombol ditekan membuat
     * detik pertama video 4K tersendat. Hanya dipakai dari [kerjaRekam].
     */
    private var siaga: Siaga? = null
    private var siagaDitolak: BentukRekam? = null
    private var catatanSiaga = ""
    @Volatile private var pemanas: Egl.Pemanas? = null

    private val aturSiaga: Runnable = Runnable {
        if (merekam || ujian != null) return@Runnable // dijadwalkan lagi setelah selesai
        if (rana.sibuk) { jadwalkanSiaga(); return@Runnable }
        if (tampil) kamera.sediakan { tampil && !merekam && !rana.sibuk }
        val k = konfig
        val p = if (tampil && k != null) k.video?.let { videoHasil(k.lensa, it) } else null
        val ingin = p?.let { BentukRekam(it, hevc, punyaIzin(Manifest.permission.RECORD_AUDIO), putarVideo(sudutHp)) }
        kerjaRekam.execute { if (perekam == null) samakanSiaga(ingin) }
    }

    private fun jadwalkanSiaga() { ui.removeCallbacks(aturSiaga); ui.postDelayed(aturSiaga, 600) }

    private fun samakanSiaga(ingin: BentukRekam?) {
        if (siaga?.bentuk == ingin) return
        siaga?.let { siaga = null; mesin.lepasSiaga(); it.alat.batal() }
        if (ingin == null || ingin == siagaDitolak) return
        try {
            var ini: Perekam? = null
            val alat = Perekam(applicationContext, galeri, ingin.ukuran, ingin.hevc, ingin.suara, ingin.putar) {
                // Android boleh mengambil penyandinya selagi menunggu
                diUi { if (merekam) berhentiRekam() else if (!kerjaRekam.isShutdown) kerjaRekam.execute { if (ini != null && siaga?.alat === ini) samakanSiaga(null) } }
            }
            ini = alat
            if (!mesin.siagakan(alat.permukaan)) { alat.batal(); return }
            val mula = SystemClock.elapsedRealtime()
            IntiGambar.siapkanBak(alat.permukaan)
            val bak = SystemClock.elapsedRealtime()
            val panas = mesin.panaskan(alat.permukaan)
            pemanas = panas
            var ke = -1
            while (panas != null && panas.isAlive && panas.ke > ke) { ke = panas.ke; panas.join(2000) }
            pemanas = null
            if (panas != null && panas.isAlive) { // perekamnya tidak membuang gambar yang terlalu dini
                siagaDitolak = ingin
                alat.batal() // melepaskan utas yang tertahan
                panas.join(1000)
                mesin.lepasSiaga()
                Log.w("KameraPro", "Perekam siaga macet, tidak dipakai")
                return
            }
            siaga = Siaga(ingin, alat)
            catatanSiaga = "bak ${bak - mula} ms, ${panas?.ke} gambar ${SystemClock.elapsedRealtime() - bak} ms"
            Log.i("KameraPro", "Perekam siaga: $catatanSiaga")
        } catch (e: Exception) {
            Log.w("KameraPro", "Menyiagakan perekam", e)
            siagaDitolak = ingin // perekaman biasa masih akan dicoba saat tombolnya ditekan
        }
    }

    private val detak = object : Runnable {
        override fun run() {
            if (!merekam) return
            lencanaRekam.text = labelDurasi(SystemClock.elapsedRealtime() - mulaiRekam)
            ui.postDelayed(this, 250)
        }
    }

    private fun berhentiRekam() {
        if (!merekam) return
        val laju = rekaman?.fps ?: 30
        merekam = false
        rekaman = null
        ui.removeCallbacks(detak)
        rana.sibuk = true
        sahutan.mulai("berhenti merekam")
        val k = konfig
        kerjaRekam.execute {
            mesin.lepasPerekam()
            val hasil = mesin.hasilRekam
            // Semua gambarnya sudah diterima penyandi. Menutup berkasnya tidak lagi membutuhkan kamera, jadi tombolnya boleh dipakai;
            // rekaman berikutnya tetap menunggu gilirannya di utas ini.
            diUi {
                sahutan.sampai("berhenti merekam", "siap lagi", false)
                nilaiRekaman(k, hasil)
                jadwalkanSiaga()
                luang()
            }
            val u = perekam?.selesai()
            val ada = perekam != null
            perekam = null
            diUi {
                sahutan.sampai("berhenti merekam", "tersimpan")
                if (bunyi && tampil && !merekam) suara.play(MediaActionSound.STOP_VIDEO_RECORDING) // jangan ikut terekam di video berikutnya
                if (u != null) mediaTerakhir = u
                else if (ada && tampil) beriPesan("Video terlalu pendek, jadi tidak disimpan.")
            }
            // Gambar kecil dan pemeriksaannya makin lama untuk video yang panjang, jadi dikerjakan di utas lain
            if (u != null) try { kerja.execute {
                val kecil = galeri.gambarKecil(u)
                diUi { if (mediaTerakhir == u) pasangGambarKecil(kecil) }
                galeri.periksaVideo(u, laju)?.let { Log.i("KameraPro", it); mesin.buku.susulan(it) }
            } } catch (e: java.util.concurrent.RejectedExecutionException) { Log.w("KameraPro", "Aplikasi sudah ditutup") }
        }
        sesuaikanArah()
        if (tampil) terapkan() else segarkan()
    }

    // ---- Tombol ----

    private fun gantiMode(baru: Mode) {
        if (merekam) return
        if (rana.sibuk) { if (ujian == null) { modeNanti = baru; tandaiMode(baru) }; return }
        if (mode == baru) { tandaiMode(baru); return }
        roda.tutup()
        sahutan.mulai("ganti mode")
        barMode.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        batalHitungan()
        lepasFokus()
        mode = baru
        setelan = setelan.copy(senter = false)
        sentuhan.lacak(-1f, -1f)
        if (sinema) { pengenal.ulang(); pengenal.siapkan() }
        belumSiap = 0
        if (panel == Panel.BUKAAN || panel == Panel.STABIL) bukaPanel(Panel.TIDAK_ADA)
        terapkan()
    }

    private fun periksaSinematik() {
        belumSiap = if (pengenal.keadaan.siap) 0 else belumSiap + 1
        petunjuk.text = if (pengenal.gagal || mesin.sinemaGagal) "Sinematik tidak bisa dijalankan di HP ini" else "Menyiapkan Sinematik…"
        petunjuk.visibility = if (belumSiap >= 2) View.VISIBLE else View.GONE
    }

    private var senterTadi = false
    private var bertukar = false // kamera depan dan belakang sedang ditukar di tengah rekaman

    private fun balikKamera() {
        if (bertukar || (video && rana.sibuk)) return
        val tujuan = daftar?.ambil(if (depan) Peran.UTAMA else Peran.DEPAN)
        if (tujuan == null || (video && tujuan.video.isEmpty())) { beriPesan("Kamera ${if (depan) "belakang" else "depan"} tidak tersedia."); return }
        if (!merekam) { tukarKamera(); return }
        bertukar = true
        mesin.beralih { diUi { if (tampil) tukarKamera() else bertukar = false } }
    }

    private fun tukarKamera() {
        sahutan.mulai("ganti kamera")
        lepasFokus()
        depan = !depan
        sentuhan.lacak(-1f, -1f)
        if (sinema) pengenal.ulang()
        zoom = 1f
        peran = if (depan) Peran.DEPAN else Peran.UTAMA
        // Senter mati di kamera depan, lalu menyala lagi saat kembali dalam rekaman yang sama
        val senter = setelan.senter
        setelan = Setelan(senter = merekam && !depan && senterTadi)
        senterTadi = merekam && depan && senter
        terapkan()
        bangunKeping()
        if (panel == Panel.MANUAL) bangunManual()
    }

    private var tiraiKe = 0
    /**
     * Selagi kameranya disusun ulang, layar memperlihatkan gambar terakhir yang memburam, bukan hitam. Salinannya jadi dalam beberapa
     * milidetik; bila tidak jadi-jadi, tirainya tetap turun tanpa gambar.
     */
    private fun tutupTirai() {
        tirai.animate().cancel()
        if (tirai.alpha > 0.5f) { tirai.alpha = 1f; return } // belum sempat terbuka: gambarnya masih yang tadi
        val ke = ++tiraiKe
        val mula = SystemClock.elapsedRealtime()
        fun turunkan(b: Bitmap?) {
            if (ke != tiraiKe || isDestroyed) return // kamera yang baru sudah mengirim gambar
            tirai.setImageBitmap(b)
            tirai.alpha = 1f
        }
        mesin.salinBuram { b -> ui.post { ui.removeCallbacksAndMessages(TIRAI); Log.i("KameraPro", "Tirai ${if (b == null) "kosong" else "jadi"} ${SystemClock.elapsedRealtime() - mula} ms"); turunkan(b) } }
        ui.postDelayed({ turunkan(null) }, TIRAI, 250)
    }

    private fun gantiKilat() {
        if (video) {
            setelan = setelan.copy(senter = !setelan.senter)
            terapkan()
        } else {
            kilat = Kilat.entries[(kilat.ordinal + 1) % 3]
            simpanan.edit().putInt("kilat", kilat.ordinal).apply()
            beriPesan("Lampu kilat " + when (kilat) { Kilat.MATI -> "mati"; Kilat.OTOMATIS -> "otomatis"; Kilat.NYALA -> "nyala" }, 1200)
            segarkan()
        }
    }

    private fun gantiTimer() {
        jeda = when (jeda) { 0 -> 3; 3 -> 10; else -> 0 }
        beriPesan(if (jeda == 0) "Timer mati" else "Timer $jeda detik", 1200)
        segarkan()
    }

    private fun gantiRasio() {
        if (sinema) tukarPanel(Panel.BUKAAN)
        else if (video) {
            if (stabilPakai == Stabil.HORIZON) { beriPesan("Kunci horizon merekam 1080p, karena gambarnya butuh ruang untuk berputar."); return }
            val didukung = lensaKini()?.video.orEmpty()
            val pilihan = PILIHAN_VIDEO.filter { it in didukung }
            if (pilihan.size < 2) { beriPesan("Lensa ini hanya mendukung ${konfig?.video?.label}."); return }
            val i = pilihan.indexOf(konfig?.video?.dasar())
            pilihanVideo = pilihan[(i + 1) % pilihan.size]
            simpanan.edit().putInt("video", PILIHAN_VIDEO.indexOf(pilihanVideo)).apply()
            terapkan()
        } else {
            rasio = Rasio.entries[(rasio.ordinal + 1) % 3]
            simpanan.edit().putInt("rasio", rasio.ordinal).apply()
            segarkan()
        }
    }

    private fun bukaGaleri() {
        val u = mediaTerakhir ?: run { beriPesan("Belum ada foto atau video."); return }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, contentResolver.getType(u)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) {
            beriPesan("Aplikasi galeri tidak ditemukan.")
        }
    }

    override fun onKeyDown(kode: Int, e: KeyEvent): Boolean {
        if (kode == KeyEvent.KEYCODE_VOLUME_DOWN || kode == KeyEvent.KEYCODE_VOLUME_UP || kode == KeyEvent.KEYCODE_CAMERA) {
            if (e.repeatCount == 0) tekanRana()
            return true
        }
        return super.onKeyDown(kode, e)
    }

    override fun onKeyUp(kode: Int, e: KeyEvent): Boolean =
        kode == KeyEvent.KEYCODE_VOLUME_DOWN || kode == KeyEvent.KEYCODE_VOLUME_UP || super.onKeyUp(kode, e)

    @Deprecated("Tombol kembali menutup panel lebih dulu")
    override fun onBackPressed() {
        when {
            ujian != null -> ujian?.batal = true
            lembar.visibility == View.VISIBLE -> lembar.visibility = View.GONE
            merekam -> berhentiRekam()
            panel != Panel.TIDAK_ADA -> bukaPanel(Panel.TIDAK_ADA)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onWindowFocusChanged(fokus: Boolean) {
        super.onWindowFocusChanged(fokus)
        if (fokus) window.insetsController?.hide(WindowInsets.Type.statusBars())
    }

    // ---- Arah HP ----

    private val arahHp by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(derajat: Int) {
                derajatHp = derajat
                sesuaikanArah()
            }
        }
    }

    /** Selama merekam arah dikunci, karena arah video ditentukan saat mulai. */
    private fun sesuaikanArah() {
        if (merekam) return
        val baru = bulatkanSudut(derajatHp, sudutHp)
        if (baru == sudutHp) return
        sudutHp = baru
        mesin.sudut = baru
        jadwalkanSiaga()
        putarIkon()
    }

    private fun putarIkon() {
        val target = -sudutHp.toFloat()
        for (v in listOf(tKilat, tTimer, tStabil, tSetelan, tFilter, tManual, tBalik)) putarkan(v.putaran, target) { v.putaran = it }
        aturArahRasio()
        for (v in listOf(tGaleri, angkaJeda) + (0 until keping.childCount).map { keping.getChildAt(it) })
            putarkan(v.rotation, target) { v.rotation = it }
    }

    /** "1080p · 30" terlalu panjang untuk diputar di bar atas, jadi hanya rasio foto yang ikut berputar. */
    private fun aturArahRasio() { tRasio.rotation = if (video) 0f else -sudutHp.toFloat() }

    private fun putarkan(dari: Float, ke: Float, pasang: (Float) -> Unit) {
        val beda = ((ke - dari) % 360 + 540) % 360 - 180 // jalan terpendek
        android.animation.ValueAnimator.ofFloat(dari, dari + beda).apply {
            duration = 220
            addUpdateListener { pasang(it.animatedValue as Float) }
        }.start()
    }

    // ---- Layar pratinjau ----

    override fun surfaceCreated(p: SurfaceHolder) = Unit
    override fun surfaceChanged(p: SurfaceHolder, f: Int, l: Int, t: Int) = mesin.pasangLayar(p.surface, l, t)
    override fun surfaceDestroyed(p: SurfaceHolder) = mesin.lepasLayar()

    // ---- Menyusun tampilan ----

    private fun teks(sp: Float, warna: Int = Warna.PUTIH, tebal: Boolean = true) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, huruf(sp))
        setTextColor(warna)
        if (tebal) typeface = TEBAL
        includeFontPadding = false
    }

    private fun kotak(warna: Int, radius: Int) = GradientDrawable().apply { setColor(warna); cornerRadius = dp(radius).toFloat() }
    private fun lp(l: Int, t: Int, berat: Float = 0f) = LinearLayout.LayoutParams(l, t, berat)
    private fun flp(l: Int, t: Int, g: Int = Gravity.TOP or Gravity.START) = FrameLayout.LayoutParams(l, t, g)

    private fun bangun() {
        akar = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        layar = SurfaceView(this).apply { holder.addCallback(this@MainActivity) }
        tirai = ImageView(this).apply { setBackgroundColor(Color.BLACK); scaleType = ImageView.ScaleType.CENTER_CROP }
        sentuhan = LapisanSentuh(this, this).apply { garis = this@MainActivity.garis }
        akar.addView(layar)
        akar.addView(tirai)
        akar.addView(sentuhan)

        // Atas
        tKilat = TombolIkon(this, R.drawable.ic_kilat_mati, "Lampu kilat").apply { setOnClickListener { gantiKilat() } }
        tTimer = TombolIkon(this, R.drawable.ic_timer, "Timer").apply { setOnClickListener { gantiTimer() } }
        tRasio = teks(14f).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { gantiRasio() }
        }
        tStabil = TombolIkon(this, R.drawable.ic_stabil, "Penstabil").apply { setOnClickListener { tukarPanel(Panel.STABIL) } }
        tSetelan = TombolIkon(this, R.drawable.ic_setelan, "Pengaturan").apply { setOnClickListener { bukaLembar() } }
        barAtas = LinearLayout(this).apply {
            setPadding(dp(8), 0, dp(8), 0)
            for (v in listOf(tKilat, tTimer, tRasio, tStabil, tSetelan)) addView(v, lp(0, MATCH_PARENT, 1f))
        }
        akar.addView(barAtas)

        // Lensa, dengan filter dan manual di sisi ibu jari
        roda = RodaZoom(this, pendengarRoda)
        keping = BarisKeping(this, roda).apply {
            background = kotak(Warna.KEPING, 24)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        tFilter = TombolIkon(this, R.drawable.ic_filter, "Gaya dan filter warna", true).apply { setOnClickListener { tukarPanel(Panel.FILTER) } }
        tManual = TombolIkon(this, R.drawable.ic_manual, "Kontrol manual", true).apply { setOnClickListener { tukarPanel(Panel.MANUAL) } }
        barLensa = FrameLayout(this).apply {
            addView(tFilter, flp(dp(56), dp(48), Gravity.START or Gravity.CENTER_VERTICAL))
            addView(keping, flp(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            addView(tManual, flp(dp(56), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        }
        akar.addView(barLensa)

        barPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Warna.PANEL)
            isClickable = true
            visibility = View.GONE
        }
        akar.addView(barPanel)
        akar.addView(roda)

        // Bawah
        tMode = Mode.entries.map { m -> teks(14f).apply { text = m.label; gravity = Gravity.CENTER; setOnClickListener { gantiMode(m) } } }
        barMode = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            for (t in tMode) addView(t, lp(dp(92), MATCH_PARENT))
        }
        rana = TombolRana(this).apply { setOnClickListener { tekanRana() } }
        tGaleri = ImageView(this).apply {
            contentDescription = "Buka hasil terakhir"
            scaleType = ImageView.ScaleType.CENTER
            setBackgroundColor(0xFF262626.toInt())
            setImageResource(R.drawable.ic_galeri)
            imageTintList = ColorStateList.valueOf(Warna.REDUP)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(14f))
            }
            clipToOutline = true
            setOnClickListener { bukaGaleri() }
        }
        tBalik = TombolIkon(this, R.drawable.ic_balik, "Ganti kamera depan atau belakang", true).apply { setOnClickListener { balikKamera() } }
        val barRana = FrameLayout(this).apply {
            addView(tGaleri, flp(dp(52), dp(52), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(36) })
            addView(rana, flp(dp(76), dp(76), Gravity.CENTER))
            addView(tBalik, flp(dp(64), dp(64), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(30) })
        }
        barBawah = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(barMode, lp(MATCH_PARENT, dp(44)))
            addView(barRana, lp(MATCH_PARENT, dp(88)))
        }
        akar.addView(barBawah)

        lencanaRekam = teks(15f).apply {
            background = kotak(Warna.MERAH, 14)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            fontFeatureSettings = "tnum"
            visibility = View.GONE
        }
        akar.addView(lencanaRekam, flp(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        petunjuk = teks(13f).apply {
            background = kotak(Warna.KEPING, 14)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            visibility = View.GONE
        }
        akar.addView(petunjuk, flp(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        angkaJeda = teks(110f).apply { gravity = Gravity.CENTER; visibility = View.GONE; setShadowLayer(dp(12f), 0f, 0f, 0x80000000.toInt()) }
        akar.addView(angkaJeda)
        pesan = teks(14f).apply {
            background = kotak(0xE6202020.toInt(), 12)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.15f)
            alpha = 0f
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        akar.addView(pesan, flp(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        lembar = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            visibility = View.GONE
            setOnClickListener { if (ujian == null) visibility = View.GONE }
        }
        akar.addView(lembar, flp(MATCH_PARENT, MATCH_PARENT))

        layarIzin = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(dp(32), 0, dp(32), 0)
            isClickable = true
            visibility = View.GONE
            addView(teks(22f).apply { text = "Izinkan kamera"; gravity = Gravity.CENTER })
            addView(teks(15f, Warna.REDUP, false).apply {
                text = "Kamera dipakai untuk foto dan video, mikrofon untuk suara video. Semua hasil hanya disimpan di HP ini."
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.25f)
                setPadding(0, dp(10), 0, dp(24))
            })
            addView(teks(16f, Color.BLACK).apply {
                text = "Izinkan"
                gravity = Gravity.CENTER
                background = kotak(Warna.PUTIH, 14)
                setPadding(dp(32), dp(15), dp(32), dp(15))
                setOnClickListener {
                    if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
                    else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                }
            }, lp(WRAP_CONTENT, WRAP_CONTENT))
        }
        akar.addView(layarIzin, flp(MATCH_PARENT, MATCH_PARENT))

        akar.setOnApplyWindowInsetsListener { _, i ->
            // Lubang kamera V60 ada di tengah atas; status bar disembunyikan tetapi tingginya tetap dihindari.
            sisiAtas = maxOf(i.displayCutout?.safeInsetTop ?: 0, dp(8))
            sisiBawah = i.getInsets(WindowInsets.Type.navigationBars()).bottom
            aturTata()
            i
        }
        akar.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) akar.post { aturTata() } }
        setContentView(akar)
    }

    private fun taruh(v: View, x: Int, y: Int, l: Int, t: Int) {
        val p = v.layoutParams as FrameLayout.LayoutParams
        if (p.leftMargin == x && p.topMargin == y && p.width == l && p.height == t) return
        p.gravity = Gravity.TOP or Gravity.LEFT
        p.setMargins(x, y, 0, 0)
        p.width = l
        p.height = t
        v.layoutParams = p
    }

    /**
     * Semua posisi dihitung dari ukuran layar sebenarnya. Di V60 (1080 x 2392) foto 4:3 dan 1:1 berada
     * di antara bar atas dan bar bawah, sedangkan 16:9 mulai tepat di bawah lubang kamera.
     */
    private fun aturTata() {
        val w = akar.width
        val h = akar.height
        if (w == 0 || h == 0) return
        val barH = dp(48)
        val bawah = maxOf(sisiBawah, dp(10))
        val bawahH = dp(44) + dp(88) + dp(6) + bawah
        val r = if (video) 9f / 16 else rasio.nilai
        val atas = sisiAtas + barH
        val ruang = h - atas - bawahH
        var l = w
        var t = (w / r).roundToInt()
        val y: Int
        if (r > 0.6f || t <= ruang) {
            if (t > ruang) { t = ruang; l = (t * r).roundToInt() }
            y = atas + if (r > 0.9f) (ruang - t) / 2 else minOf((ruang - t) / 2, dp(24))
        } else {
            if (t > h - sisiAtas) { t = h - sisiAtas; l = (t * r).roundToInt() }
            y = sisiAtas
        }
        val x = (w - l) / 2
        batas[0] = x; batas[1] = y; batas[2] = l; batas[3] = t
        if (layarHemat != 0L) hematkanLayar(true) // ikut bentuk pratinjau yang baru
        for (v in listOf(layar, tirai, sentuhan, angkaJeda)) taruh(v, x, y, l, t)
        taruh(barAtas, 0, sisiAtas, w, barH)
        taruh(barBawah, 0, h - bawahH, w, bawahH)
        // Latar gelap tipis bila tombol berada di atas gambar, supaya tetap terbaca saat gambarnya terang.
        val menutup = y < atas
        if (menutup != (barAtas.background != null)) barAtas.background = if (!menutup) null else
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x99000000.toInt(), 0x59000000, 0))
        barBawah.setBackgroundColor(if (y + t > h - bawahH) 0x80000000.toInt() else 0)

        val lantai = minOf(y + t, h - bawahH)
        val panelH = if (panel == Panel.TIDAK_ADA) 0 else {
            barPanel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            barPanel.measuredHeight
        }
        val dasarPanel = h - bawahH
        if (panelH > 0) taruh(barPanel, 0, dasarPanel - panelH, w, panelH)
        val kepingY = (if (panelH > 0) dasarPanel - panelH else lantai) - dp(60)
        taruh(barLensa, 0, kepingY, w, dp(52))
        // Puncak rodanya cukup jauh di atas jari yang sedang memutarnya, dan badannya berada di belakang tombol-tombol bawah
        val puncak = kepingY + dp(26) - (w * 0.224f).roundToInt()
        val rodaY = maxOf(0, puncak - dp(44))
        taruh(roda, 0, rodaY, w, h - rodaY)
        roda.puncak = (puncak - rodaY).toFloat()
        (petunjuk.layoutParams as FrameLayout.LayoutParams).let { p ->
            if (p.topMargin != kepingY - dp(40)) petunjuk.layoutParams = p.apply { topMargin = kepingY - dp(40) }
        }
        (lencanaRekam.layoutParams as FrameLayout.LayoutParams).topMargin.let { lama ->
            val baru = sisiAtas + dp(9)
            if (lama != baru) lencanaRekam.layoutParams = (lencanaRekam.layoutParams as FrameLayout.LayoutParams).apply { topMargin = baru }
        }
        (pesan.layoutParams as FrameLayout.LayoutParams).let { p ->
            val baru = atas + dp(20)
            if (p.topMargin != baru) pesan.layoutParams = p.apply { topMargin = baru; marginStart = dp(24); marginEnd = dp(24) }
        }
    }

    /** Perbarui semua tulisan dan ikon sesuai keadaan. */
    private fun segarkan() {
        val l = lensaKini()
        val k = konfig?.video
        tKilat.visibility = if (merekam && l?.adaKilat != true) View.INVISIBLE else View.VISIBLE
        tKilat.isEnabled = l == null || l.adaKilat
        if (video) {
            tKilat.ikon(if (setelan.senter) R.drawable.ic_senter else R.drawable.ic_senter_mati)
            tKilat.contentDescription = "Senter"
            tKilat.menyala = setelan.senter
            tKilat.tanda = null
        } else {
            tKilat.ikon(if (kilat == Kilat.MATI) R.drawable.ic_kilat_mati else R.drawable.ic_kilat)
            tKilat.contentDescription = "Lampu kilat"
            tKilat.menyala = kilat != Kilat.MATI
            tKilat.tanda = if (kilat == Kilat.OTOMATIS) "A" else null
        }
        tTimer.visibility = if (video) View.GONE else View.VISIBLE
        tTimer.menyala = jeda > 0
        tTimer.tanda = if (jeda > 0) jeda.toString() else null
        tStabil.visibility = if (!video || !gerak.ada || merekam) View.GONE else View.VISIBLE
        tStabil.menyala = stabilPakai != Stabil.MATI
        tStabil.ikon(when (stabilPakai) { Stabil.MATI -> R.drawable.ic_stabil_mati; Stabil.STABIL -> R.drawable.ic_stabil; Stabil.HORIZON -> R.drawable.ic_horizon })
        tStabil.contentDescription = "Penstabil: ${stabilPakai.label}"
        tRasio.text = if (sinema) "ƒ ${desimal(bukaan)}" else if (video) (k ?: pilihanVideo).label else rasio.label
        val lambat = video && !sinema && k?.fps == 24 && penilaiGelap.gelap
        tRasio.setTextColor(if (sinema && panel == Panel.BUKAAN || lambat) Warna.AMBER else Warna.PUTIH)
        if (!sinema) petunjuk.visibility = View.GONE
        tRasio.contentDescription = if (sinema) "Bukaan ${tRasio.text}, atur kekuatan blur" else if (video) "Resolusi video ${tRasio.text}" else "Rasio foto ${tRasio.text}"
        aturArahRasio()
        tRasio.visibility = if (merekam && !sinema) View.INVISIBLE else View.VISIBLE
        // Saat merekam Sinematik, bukaan tetap bisa diatur; ia bergeser ke kanan supaya tidak tertutup lencana
        tSetelan.visibility = if (merekam) (if (sinema) View.GONE else View.INVISIBLE) else View.VISIBLE
        lencanaRekam.visibility = if (merekam) View.VISIBLE else View.GONE

        tFilter.menyala = panel == Panel.FILTER || filterPakai.id != "none"
        tManual.menyala = panel == Panel.MANUAL || manualAktif()
        rana.video = video
        rana.merekam = merekam
        barMode.visibility = if (merekam) View.INVISIBLE else View.VISIBLE
        tGaleri.visibility = if (merekam) View.INVISIBLE else View.VISIBLE
        tandaiMode(modeNanti ?: mode)
        segarkanKeping()
        aturTata()
    }

    private fun tandaiMode(m: Mode) {
        for ((i, t) in tMode.withIndex()) {
            val pilih = i == m.ordinal
            t.setTextColor(if (pilih) Warna.AMBER else Warna.PUTIH)
            t.isSelected = pilih
        }
    }

    // ---- Keping lensa ----

    private fun bangunKeping() {
        keping.removeAllViews()
        val d = daftar ?: return
        roda.tutup()
        // 2x tidak punya lensa sendiri; dipotong dari lensa utama
        val isi = if (depan) emptyList()
            else listOf(Peran.ULTRA to 0.6f, Peran.UTAMA to 1f, Peran.UTAMA to 2f, Peran.TELE to 3f).filter { it.first == Peran.UTAMA || it.first in d.tersedia() }
        keping.visibility = if (isi.isEmpty()) View.GONE else View.VISIBLE
        for ((p, z) in isi) {
            if (keping.childCount > 0) keping.addView(TitikAntara(this), lp(dp(15), dp(42)))
            keping.addView(teks(13f).apply {
                tag = z
                gravity = Gravity.CENTER
                fontFeatureSettings = "tnum"
                contentDescription = if (z == p.dasar) "Lensa ${p.nama}, ${p.label} kali" else "Zoom ${labelRoda(z).dropLast(1)} kali"
                rotation = -sudutHp.toFloat()
                setOnClickListener { pilihZoom(z) }
                setOnTouchListener { _, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) d.ambil(p)?.let { kamera.hampirDipilih(it.id) }; false }
            }, lp(dp(42), dp(42)))
        }
        segarkanKeping()
    }

    private fun segarkanKeping() {
        val angka = (0 until keping.childCount).mapNotNull { keping.getChildAt(it) as? TextView }
        val nyala = angkaMenyala(angka.map { it.tag as Float }, zoom)
        for ((i, t) in angka.withIndex()) {
            val ya = i == nyala
            val tulisan = if (ya) labelZoom(zoom) else labelRoda(t.tag as Float).dropLast(1)
            if (t.text.toString() != tulisan) t.text = tulisan
            t.setTextColor(if (ya) Warna.AMBER else Warna.PUTIH)
            if (ya != (t.background != null)) t.background = if (ya) kotak(0x8C000000.toInt(), 21) else null
            t.isSelected = ya
        }
    }

    // ---- Panel filter dan manual ----

    private fun tukarPanel(p: Panel) = bukaPanel(if (panel == p) Panel.TIDAK_ADA else p)

    private fun bukaPanel(p: Panel) {
        panel = p
        ui.removeCallbacks(contohBerkala)
        gambarContoh = emptyList()
        barPanel.removeAllViews()
        when (p) {
            Panel.TIDAK_ADA -> Unit
            Panel.FILTER -> bangunWarna()
            Panel.MANUAL -> bangunManual()
            Panel.BUKAAN -> bangunBukaan()
            Panel.STABIL -> bangunStabil()
        }
        barPanel.visibility = if (p == Panel.TIDAK_ADA) View.GONE else View.VISIBLE
        segarkan()
    }

    private val contohBerkala = object : Runnable {
        override fun run() {
            if (panel != Panel.FILTER || tabGaya || !tampil) return
            mesin.contohFilter { b -> ui.post { gambarContoh.forEachIndexed { i, v -> b.getOrNull(i)?.let(v::setImageBitmap) } } }
            ui.postDelayed(this, if (merekam) 4000 else 1500)
        }
    }

    private fun gayaTersimpan(id: String?) = bacaGaya(id, simpanan.getString("gaya_$id", null))

    private fun terapkanWarna() {
        mesin.filter = filterPakai
        mesin.kuat = kuatPakai
    }

    /** Panel warna: tab Gaya atau tab Filter. */
    private fun bangunWarna() {
        ui.removeCallbacks(contohBerkala)
        gambarContoh = emptyList()
        barPanel.removeAllViews()
        val tab = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0) }
        for ((nama, iniGaya) in listOf("Gaya" to true, "Filter" to false)) tab.addView(teks(14f, if (iniGaya == tabGaya) Warna.PUTIH else Warna.REDUP).apply {
            text = nama
            gravity = Gravity.CENTER
            isSelected = iniGaya == tabGaya
            background = if (iniGaya == tabGaya) kotak(0x33FFFFFF, 16) else null
            contentDescription = "Tab $nama"
            setPadding(dp(20), dp(8), dp(20), dp(8))
            setOnClickListener { if (tabGaya != iniGaya) { tabGaya = iniGaya; bangunWarna(); aturTata() } }
        }, lp(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(3); marginEnd = dp(3) })
        barPanel.addView(tab, lp(MATCH_PARENT, WRAP_CONTENT))
        if (tabGaya) bangunGaya() else { bangunFilter(); ui.post(contohBerkala) }
    }

    private fun bangunGaya() {
        val angka = List(3) { teks(12f, Warna.REDUP).apply { fontFeatureSettings = "tnum"; setPadding(dp(18), dp(6), 0, dp(6)) } }
        val baris = LinearLayout(this).apply { setPadding(dp(10), dp(10), dp(10), dp(10)) }
        val gulir = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(baris) }
        val kotakGaya = KotakGaya(this)
        val kekuatan = Penggaris(this).apply { contentDescription = "Palette" }
        val kembali = teks(13f, Warna.AMBER).apply { text = "Setel ulang"; gravity = Gravity.CENTER; setPadding(dp(10), dp(12), dp(10), dp(12)) }
        val nama = ArrayList<TextView>()

        fun tulis() {
            listOf("TONE" to gaya.tone, "COLOR" to gaya.color, "PALETTE" to gaya.palette).forEachIndexed { i, (n, v) ->
                val mati = n == "PALETTE" && gaya.standar
                angka[i].text = if (mati) n else "$n $v"
                angka[i].setTextColor(if (!mati && v != (if (i == 2) 100 else 0)) Warna.AMBER else Warna.REDUP)
            }
            kembali.visibility = if (gaya == SetelanGaya(gaya.id)) View.INVISIBLE else View.VISIBLE
            kekuatan.alpha = if (gaya.standar) 0.3f else 1f
            kekuatan.isEnabled = !gaya.standar
            DAFTAR_GAYA.forEachIndexed { i, g ->
                val pilih = filter.id == "none" && g.id == gaya.id
                nama[i].setTextColor(if (pilih) Color.BLACK else Warna.PUTIH)
                nama[i].background = kotak(if (pilih) Warna.PUTIH else Warna.KEPING, 18)
                nama[i].isSelected = pilih
            }
        }
        fun pasang(s: SetelanGaya) {
            gaya = s
            filter = DAFTAR_FILTER[0]
            simpanan.edit().putString("filter", filter.id).putString("gaya", s.id).putString("gaya_${s.id}", s.tulis()).apply()
            terapkanWarna()
            tFilter.menyala = true
            tulis()
        }
        fun aturKekuatan() = kekuatan.atur(21, gaya.palette / 5, 5, { "${it * 5}" }) { if (!gaya.standar) pasang(gaya.copy(palette = it * 5)) }
        fun keTengah(halus: Boolean) {
            val t = nama[DAFTAR_GAYA.indexOfFirst { it.id == gaya.id }.coerceAtLeast(0)]
            val x = maxOf(0, t.left - (gulir.width - t.width) / 2)
            if (halus) gulir.smoothScrollTo(x, 0) else gulir.scrollTo(x, 0)
        }
        fun muat(s: SetelanGaya) { pasang(s); kotakGaya.atur(s.tone, s.color); aturKekuatan(); keTengah(true) }

        for (g in DAFTAR_GAYA) {
            val t = teks(13f).apply {
                text = g.nama
                gravity = Gravity.CENTER
                contentDescription = "Gaya ${g.nama}"
                setPadding(dp(15), dp(9), dp(15), dp(9))
                setOnClickListener { muat(gayaTersimpan(g.id)) }
            }
            nama += t
            baris.addView(t, lp(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(3); marginEnd = dp(3) })
        }
        kotakGaya.atur(gaya.tone, gaya.color)
        kotakGaya.berubah = { t, c -> pasang(gaya.copy(tone = t, color = c)) }
        aturKekuatan()
        kembali.setOnClickListener { muat(SetelanGaya(gaya.id)) }

        barPanel.addView(gulir, lp(MATCH_PARENT, WRAP_CONTENT))
        barPanel.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                for (a in angka) addView(a, lp(MATCH_PARENT, WRAP_CONTENT))
            }, lp(0, WRAP_CONTENT, 1f))
            addView(kotakGaya, lp(dp(172), dp(104)))
            addView(kembali, lp(0, WRAP_CONTENT, 1f))
        }, lp(MATCH_PARENT, WRAP_CONTENT))
        barPanel.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), dp(2))
            addView(teks(13f, Warna.REDUP, false).apply { text = "Palette" }, lp(dp(64), WRAP_CONTENT))
            addView(kekuatan, lp(0, dp(42), 1f))
        }, lp(MATCH_PARENT, WRAP_CONTENT))
        tulis()
        gulir.post { keTengah(false) }
    }

    private fun bangunFilter() {
        val baris = LinearLayout(this).apply { setPadding(dp(10), dp(12), dp(10), dp(4)) }
        val gulir = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(baris) }
        val namaFilter = ArrayList<TextView>()
        val isi = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), dp(4)) }
        val angka = teks(13f).apply { fontFeatureSettings = "tnum"; gravity = Gravity.END }
        val geser = Penggaris(this).apply { contentDescription = "Kekuatan filter" }
        isi.addView(teks(13f, Warna.REDUP, false).apply { text = "Kekuatan" }, lp(dp(72), WRAP_CONTENT))
        isi.addView(geser, lp(0, dp(44), 1f))
        isi.addView(angka, lp(dp(48), WRAP_CONTENT))

        fun tandai() {
            DAFTAR_FILTER.forEachIndexed { i, f ->
                val pilih = f === filter
                namaFilter[i].setTextColor(if (pilih) Warna.AMBER else Warna.PUTIH)
                (namaFilter[i].parent as View).isSelected = pilih
                (gambarContoh[i].parent as FrameLayout).foreground =
                    if (pilih) GradientDrawable().apply { cornerRadius = dp(12f); setStroke(dp(2), Warna.AMBER) } else null
            }
            isi.visibility = if (filter.id == "none") View.INVISIBLE else View.VISIBLE
            angka.text = "${(kuat * 100).roundToInt()}%"
        }

        gambarContoh = DAFTAR_FILTER.map { f ->
            val kolom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val gambar = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF2A2A2A.toInt()) }
            val bingkai = FrameLayout(this).apply {
                background = kotak(0xFF2A2A2A.toInt(), 12)
                clipToOutline = true
                addView(gambar, flp(MATCH_PARENT, MATCH_PARENT))
            }
            kolom.addView(bingkai, lp(dp(66), dp(84)))
            val nama = teks(12f).apply {
                text = f.nama
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(7), 0, 0)
            }
            namaFilter += nama
            kolom.addView(nama, lp(dp(78), WRAP_CONTENT))
            kolom.addView(teks(11f, Warna.REDUP, false).apply {
                text = if (f.id == "none") "" else f.merek
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, dp(2))
            }, lp(dp(78), WRAP_CONTENT))
            kolom.contentDescription = "Filter ${f.merek} ${f.nama}"
            kolom.setOnClickListener {
                filter = f
                gaya = SetelanGaya()
                terapkanWarna()
                simpanan.edit().putString("filter", f.id).putString("gaya", gaya.id).apply()
                tandai()
                segarkan()
            }
            baris.addView(kolom, lp(dp(82), WRAP_CONTENT))
            gambar
        }
        geser.atur(21, (kuat * 20).roundToInt(), 5, { "${it * 5}%" }) {
            kuat = it / 20f
            terapkanWarna()
            simpanan.edit().putFloat("kuat", kuat).apply()
            angka.text = "${it * 5}%"
        }
        barPanel.addView(gulir)
        barPanel.addView(isi)
        tandai()
        val i = DAFTAR_FILTER.indexOf(filter)
        gulir.post { gulir.scrollTo(maxOf(0, dp(10) + i * dp(82) - (akar.width - dp(82)) / 2), 0) }
    }

    private fun bangunBukaan() {
        val nilai = teks(16f, Warna.AMBER).apply { gravity = Gravity.CENTER; fontFeatureSettings = "tnum"; setPadding(0, dp(12), 0, 0) }
        val ket = teks(12f, Warna.REDUP, false).apply { text = "Angka kecil membuat latar lebih blur"; gravity = Gravity.CENTER; setPadding(0, dp(5), 0, 0) }
        val geser = Penggaris(this).apply { contentDescription = "Bukaan" }
        fun tulis() { nilai.text = "ƒ ${desimal(bukaan)}"; tRasio.text = nilai.text }
        geser.atur(DAFTAR_BUKAAN.size, DAFTAR_BUKAAN.indexOf(bukaan).coerceAtLeast(0), 4, { "ƒ ${desimal(DAFTAR_BUKAAN[it])}" }) {
            bukaan = DAFTAR_BUKAAN[it]
            mesin.bukaan = bukaan
            simpanan.edit().putFloat("bukaan", bukaan).apply()
            tulis()
        }
        barPanel.addView(nilai, lp(MATCH_PARENT, WRAP_CONTENT))
        barPanel.addView(ket, lp(MATCH_PARENT, WRAP_CONTENT))
        barPanel.addView(geser, lp(MATCH_PARENT, dp(50)))
        tulis()
    }

    private fun bangunStabil() {
        barPanel.removeAllViews()
        val pilihan = if (sinema) listOf(Stabil.MATI, Stabil.STABIL) else Stabil.entries
        val baris = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(14), dp(12), dp(10)) }
        for (s in pilihan) baris.addView(teks(14f, if (s == stabilPakai) Color.BLACK else Warna.PUTIH).apply {
            text = s.label
            gravity = Gravity.CENTER
            isSelected = s == stabilPakai
            background = kotak(if (s == stabilPakai) Warna.PUTIH else Warna.KEPING, 20)
            setPadding(dp(18), dp(11), dp(18), dp(11))
            setOnClickListener {
                if (merekam) return@setOnClickListener
                stabil = s
                simpanan.edit().putInt("stabil", s.ordinal).apply()
                terapkan()
                bangunStabil()
            }
        }, lp(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(4); marginEnd = dp(4) })
        barPanel.addView(baris, lp(MATCH_PARENT, WRAP_CONTENT))
        barPanel.addView(teks(12f, Warna.REDUP, false).apply {
            text = when (stabilPakai) {
                Stabil.MATI -> "Gambar paling luas, tetapi goyangan tangan ikut terekam"
                Stabil.STABIL -> "Meredam goyangan tangan dan langkah kaki"
                Stabil.HORIZON -> "Selalu tegak walau HP diputar. Pakai 0,6× agar lebih luas"
            }
            gravity = Gravity.CENTER
            setPadding(dp(16), 0, dp(16), dp(14))
        }, lp(MATCH_PARENT, WRAP_CONTENT))
        aturTata()
    }

    private fun manualAktif() = setelan.iso != null || setelan.rana != null || setelan.fokus != null ||
        setelan.wb != CaptureRequest.CONTROL_AWB_MODE_AUTO || (setelan.ev != 0 && !evGeser)

    private val daftarWb = listOf(
        CaptureRequest.CONTROL_AWB_MODE_AUTO to "Otomatis",
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT to "Pijar",
        CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT to "Neon",
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT to "Cerah",
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "Mendung",
        CaptureRequest.CONTROL_AWB_MODE_SHADE to "Teduh",
    )

    private fun bangunManual() {
        val l = lensaKini() ?: return
        barPanel.removeAllViews()
        val nilai = HashMap<Param, TextView>()
        val nama = HashMap<Param, TextView>()
        val atas = LinearLayout(this).apply { setPadding(dp(8), dp(10), dp(8), 0) }
        val penggaris = Penggaris(this)
        val otomatis = teks(13f, Color.BLACK).apply {
            text = "Auto"
            contentDescription = "Kembalikan ke otomatis"
            gravity = Gravity.CENTER
            background = kotak(Warna.PUTIH, 16)
        }

        fun tulisan(p: Param): String = when (p) {
            Param.EV -> if (setelan.iso != null || setelan.rana != null) "–" else labelEv(setelan.ev, l.langkahEv)
            Param.ISO -> setelan.iso?.toString() ?: "Auto"
            Param.RANA -> setelan.rana?.let(::labelRana) ?: "Auto"
            Param.FOKUS -> setelan.fokus?.let(::labelFokus) ?: "Auto"
            Param.WB -> if (setelan.wb == CaptureRequest.CONTROL_AWB_MODE_AUTO) "Auto" else daftarWb.first { it.first == setelan.wb }.second
        }

        fun bisa(p: Param) = when (p) {
            Param.EV -> l.rentangEv.lower < l.rentangEv.upper
            Param.ISO, Param.RANA -> l.manual
            Param.FOKUS -> l.manual && l.dioptriMaks > 0f
            Param.WB -> l.modeWb.size > 1
        }

        fun tandai() {
            for (p in Param.entries) {
                val w = if (!bisa(p)) 0xFF6A6A6A.toInt() else if (p == param) Warna.AMBER else Warna.PUTIH
                nilai[p]!!.text = tulisan(p)
                nilai[p]!!.setTextColor(w)
                nama[p]!!.setTextColor(if (p == param) Warna.AMBER else Warna.REDUP)
            }
            val ubah = when (param) {
                Param.EV -> setelan.ev != 0
                Param.ISO -> setelan.iso != null
                Param.RANA -> setelan.rana != null
                Param.FOKUS -> setelan.fokus != null
                Param.WB -> setelan.wb != CaptureRequest.CONTROL_AWB_MODE_AUTO
            }
            otomatis.alpha = if (ubah) 1f else 0.3f
            otomatis.isEnabled = ubah
        }

        fun pakai(s: Setelan) { evGeser = false; setelan = s; terapkan(true); tandai() }

        fun pasangPenggaris() {
            val kini = kamera.pantauan
            when (param) {
                Param.EV -> {
                    val r = l.rentangEv
                    penggaris.atur(r.upper - r.lower + 1, setelan.ev - r.lower, maxOf(1, (1 / l.langkahEv.coerceAtLeast(0.01f)).roundToInt()),
                        { labelEv(it + r.lower, l.langkahEv) }) { pakai(setelan.copy(ev = it + r.lower, iso = null, rana = null)) }
                }
                Param.ISO -> {
                    val d = daftarIso(l.rentangIso.lower, l.rentangIso.upper)
                    val i = d.indices.minBy { kotlin.math.abs(d[it] - (setelan.iso ?: kini.iso)) }
                    penggaris.atur(d.size, i, 3, { "ISO ${d[it]}" }) { pakai(setelan.copy(iso = d[it], rana = setelan.rana ?: kamera.pantauan.rana, ev = 0)) }
                }
                Param.RANA -> {
                    val batasNs = if (video) 1_000_000_000L / (konfig?.video?.fps ?: 30) else l.rentangRana.upper
                    val d = daftarRana(l.rentangRana.lower, batasNs)
                    val i = d.indices.minBy { kotlin.math.abs(kotlin.math.ln(d[it].toDouble() / (setelan.rana ?: kini.rana).coerceAtLeast(1))) }
                    penggaris.atur(d.size, i, 3, { labelRana(d[it]) }) { pakai(setelan.copy(rana = d[it], iso = setelan.iso ?: kamera.pantauan.iso, ev = 0)) }
                }
                Param.FOKUS -> {
                    val i = setelan.fokus?.let { (kotlin.math.sqrt(it / l.dioptriMaks) * 60).roundToInt() } ?: 0
                    penggaris.atur(61, i, 10, { labelFokus(fokusDariGeser(it / 60f, l.dioptriMaks)) }) {
                        pakai(setelan.copy(fokus = fokusDariGeser(it / 60f, l.dioptriMaks)))
                    }
                }
                Param.WB -> {
                    val d = daftarWb.filter { it.first in l.modeWb }
                    penggaris.atur(d.size, d.indexOfFirst { it.first == setelan.wb }.coerceAtLeast(0), 1, { d[it].second }) { pakai(setelan.copy(wb = d[it].first)) }
                }
            }
            penggaris.contentDescription = param.nama
            penggaris.isEnabled = bisa(param)
        }

        for (p in Param.entries) {
            val kolom = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(0, dp(6), 0, dp(6))
            }
            nama[p] = teks(12f, Warna.REDUP, false).apply { text = p.nama; gravity = Gravity.CENTER }.also { kolom.addView(it) }
            nilai[p] = teks(15f).apply { gravity = Gravity.CENTER; maxLines = 1; fontFeatureSettings = "tnum"; setPadding(0, dp(5), 0, 0) }.also { kolom.addView(it) }
            kolom.setOnClickListener {
                if (!bisa(p)) { beriPesan("Lensa ini tidak mendukung ${p.nama}."); return@setOnClickListener }
                param = p
                pasangPenggaris()
                tandai()
            }
            atas.addView(kolom, lp(0, WRAP_CONTENT, 1f))
        }
        otomatis.setOnClickListener {
            pakai(when (param) {
                Param.EV -> setelan.copy(ev = 0)
                // ISO dan rana saling bergantung, jadi keduanya kembali otomatis bersama.
                Param.ISO, Param.RANA -> setelan.copy(iso = null, rana = null)
                Param.FOKUS -> setelan.copy(fokus = null)
                Param.WB -> setelan.copy(wb = CaptureRequest.CONTROL_AWB_MODE_AUTO)
            })
            pasangPenggaris()
        }
        if (!bisa(param)) param = Param.EV
        val bawah = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(2), dp(16), dp(8)) }
        bawah.addView(penggaris, lp(0, dp(48), 1f))
        bawah.addView(otomatis, lp(dp(54), dp(32)).apply { marginStart = dp(12) })
        barPanel.addView(atas, lp(MATCH_PARENT, WRAP_CONTENT))
        barPanel.addView(bawah, lp(MATCH_PARENT, WRAP_CONTENT))
        pasangPenggaris()
        tandai()
    }

    // ---- Lembar pengaturan ----

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private fun bukaLembar() {
        val isi = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(20) + sisiBawah) }

        fun saklar(nama: String, ket: String?, nyala: Boolean, ubah: (Boolean) -> Unit) {
            val s = Switch(this).apply {
                isChecked = nyala
                contentDescription = nama
                thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Warna.AMBER, Warna.PUTIH))
                trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Warna.AMBER, 0xFF8A8A8A.toInt()))
                setOnCheckedChangeListener { _, v -> ubah(v) }
            }
            val kolom = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(teks(16f, tebal = false).apply { text = nama })
                ket?.let { addView(teks(13f, Warna.REDUP, false).apply { text = it; setLineSpacing(0f, 1.2f); setPadding(0, dp(4), dp(12), 0) }) }
            }
            isi.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(0, dp(8), 0, dp(8))
                addView(kolom, lp(0, WRAP_CONTENT, 1f))
                addView(s, lp(WRAP_CONTENT, WRAP_CONTENT))
                setOnClickListener { s.toggle() }
            })
        }

        val kepala = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        kepala.addView(teks(20f).apply { text = "Pengaturan" }, lp(0, WRAP_CONTENT, 1f))
        kepala.addView(TombolIkon(this, R.drawable.ic_tutup, "Tutup pengaturan").apply { setOnClickListener { lembar.visibility = View.GONE } }, lp(dp(48), dp(48)))
        isi.addView(kepala)

        saklar("Garis bantu 3×3", null, garis) { garis = it; sentuhan.garis = it }
        saklar("Bunyi rana", null, bunyi) { bunyi = it }
        saklar("Selfie seperti cermin", "Kalau mati, tulisan di selfie tetap terbaca benar.", cermin) { cermin = it }
        saklar("Video H.265", "Berkas lebih kecil, tetapi sebagian aplikasi edit tidak bisa membukanya.", hevc) { hevc = it; jadwalkanSiaga() }
        val bisaLambat = daftar?.semua?.any { it.bisa24 } == true
        saklar("Fps cahaya rendah otomatis", if (bisaLambat) "Rekam video pada 24 fps di lingkungan gelap untuk mendapatkan kualitas terbaik. Gerakannya sedikit kurang halus daripada 30 fps." else "Lensa HP ini tidak menyediakan 24 fps.", fpsGelap && bisaLambat) { if (bisaLambat) { fpsGelap = it; nilaiGelap(SystemClock.elapsedRealtime()) } }
        if (video && !sinema) lensaUji()?.let { l -> cocokkanVideo(l.video, pilihanVideo)?.let { v ->
            isi.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(12), 0, dp(12))
                addView(teks(16f, Warna.AMBER, false).apply { text = "Uji kelancaran ${v.label}, lensa ${l.peran.label}×" })
                addView(teks(13f, Warna.REDUP, false).apply {
                    text = "Sekitar dua menit. Aplikasi mencoba beberapa cara merekam, lalu memakai yang paling lancar di HP ini." +
                        (simpanan.getString(kunciResep(l, v), null)?.let { Resep.baca(it) }?.let { " Yang dipakai sekarang: ${it.nama}." } ?: " Lensa ini belum pernah diuji.")
                    setLineSpacing(0f, 1.2f); setPadding(0, dp(4), 0, 0)
                })
                contentDescription = "Uji kelancaran"
                setOnClickListener { mulaiUji() }
            })
        } }
        if (video && gerak.ada) isi.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            addView(teks(16f, Warna.AMBER, false).apply { text = "Uji bayangan di tempat redup" })
            addView(teks(13f, Warna.REDUP, false).apply {
                text = "Sekitar satu menit. Aplikasi mencari cara supaya kamera tidak mencampur gambar lama, penyebab benda tampak ganda saat HP bergerak." +
                    (daftar?.ambil(Peran.UTAMA)?.takeIf { simpanan.contains("redam_${it.id}") }?.let { " Yang dipakai lensa 1× sekarang: ${redamUntuk(it).label}." } ?: " Belum pernah dijalankan.")
                setLineSpacing(0f, 1.2f); setPadding(0, dp(4), 0, 0)
            })
            contentDescription = "Uji bayangan"
            setOnClickListener { petunjukBayangan() }
        })
        isi.addView(teks(14f, Warna.REDUP).apply { text = "Lensa"; setPadding(0, dp(18), 0, dp(6)) })
        for (p in listOf(Peran.ULTRA, Peran.UTAMA, Peran.TELE, Peran.DEPAN)) {
            val l = daftar?.ambil(p)
            isi.addView(teks(14f, if (l == null) Warna.REDUP else Warna.PUTIH, false).apply {
                val judul = if (p == Peran.DEPAN) "Depan" else "${p.label}× ${p.nama}"
                text = if (l == null) "$judul: tidak tersedia" else
                    "$judul: ${l.setara?.roundToInt() ?: "?"} mm, foto ${(l.foto.width.toLong() * l.foto.height / 1e6).roundToInt()} MP, " +
                        "video ${l.video.firstOrNull()?.label ?: "tidak ada"}${if (l.adaOis) ", OIS" else ""}"
                setLineSpacing(0f, 1.2f)
                setPadding(0, dp(5), 0, dp(5))
            })
        }
        isi.addView(teks(13f, Warna.REDUP, false).apply {
            text = "Filter meniru karakter warna merek yang disebut, bukan profil resmi. Foto dan video disimpan di album Kamera V60 dan tidak dikirim ke mana pun.\n\nKamera V60 Pro ${packageManager.getPackageInfo(packageName, 0).versionName}" +
                (if (sinema) "\nSinematik: ${mesin.catatan}, ${pengenal.catatan}" else "") +
                (konfig?.let { k -> mesin.catatanStabil(k.lensa.id)?.let { "\n$it, aliran ${k.aliran?.let { a -> "${a.lebar} x ${a.tinggi}" } ?: "biasa"}" } } ?: "") +
                (if (video) mesin.hasilRekam?.let { "\nRekaman terakhir: ${it.bingkai} gambar, ${it.hilang} hilang, tertinggal ${(it.antre * 100).toInt()}%${if (it.langsung) ", langsung" else ""}, ${it.rinci}" } ?: "" else "") +
                (mesin.catatanGanti.takeIf { it.isNotEmpty() }?.let { "\nGanti lensa: ${it.joinToString("; ")}" } ?: "")
            setLineSpacing(0f, 1.25f)
            setPadding(0, dp(18), 0, 0)
        })
        if (video && mesin.buku.ada) {
            isi.addView(View(this), LinearLayout.LayoutParams(1, dp(14)))
            isi.addView(tombolLembar("Salin catatan rekaman") {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Catatan rekaman", catatanRekaman()))
                beriPesan("Catatan rekaman disalin.")
            })
        }

        isiLembar(isi)
    }

    /** Hanya angka-angka tentang kamera dan waktu; tidak ada gambar atau suara di dalamnya. */
    private fun catatanRekaman() = "Kamera V60 Pro ${packageManager.getPackageInfo(packageName, 0).versionName}, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${if (hevc) "H.265" else "H.264"}\n" +
        (daftar?.semua?.joinToString("") { "L${it.id} ${it.peran.label}×: ${it.catatanPajanan}, ${it.catatanDerau}, fps ${it.rentangFps.joinToString(" ") { r -> "${r.lower}-${r.upper}" }}\n" } ?: "") +
        kamera.bawaan.toSortedMap().map { (id, b) -> "L$id bawaan: $b; dilaporkan ${kamera.laporan[id]}\n" }.joinToString("") + "Sakelar dikenal: ${kamera.sakelarDikenal.joinToString(", ").ifEmpty { "tidak ada" }}\n" +
        (simpanan.getString("uji_bayangan", null)?.let { "$it\n" } ?: "Uji bayangan belum pernah dijalankan.\n") +
        (mesin.hasilRekam?.let { "${it.bingkai} gambar, ${it.hilang} hilang, ${it.rinci}, kamera gagal ${kamera.gagalTangkap}+${kamera.gambarHilang}\n" } ?: "") + mesin.buku.isi() + "\n\nKecepatan menyahut\n" + sahutan.isi()

    private fun isiLembar(isi: View) {
        lembar.removeAllViews()
        lembar.addView(ScrollView(this).apply {
            background = GradientDrawable().apply { setColor(Warna.LEMBAR); val r = dp(22f); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
            isClickable = true
            isVerticalScrollBarEnabled = false
            addView(isi)
        }, flp(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { topMargin = sisiAtas + dp(40) })
        lembar.visibility = View.VISIBLE
    }

    // ---- Uji kelancaran video ----

    /** Satu kali uji. Selama berjalan, [resep] menggantikan susunan yang biasa dan tombol lain tidak bekerja. */
    private class Ujian(val lensa: Lensa, val ukuran: PilihanVideo) {
        @Volatile var resep: Resep? = null
        @Volatile var permukaan: Surface? = null
        /** Hanya pada uji bayangan. */
        @Volatile var cara: CaraRedam? = null
        @Volatile var ditolak: String? = null
        @Volatile var batal = false
    }
    @Volatile private var ujian: Ujian? = null

    /** Uji berlaku untuk lensa belakang yang sedang dipakai. */
    private fun lensaUji(): Lensa? = lensaKini()?.takeIf { !it.depan } ?: daftar?.ambil(Peran.UTAMA)

    private fun mulaiUji() {
        val l = lensaUji()
        val v = l?.let { cocokkanVideo(it.video, pilihanVideo) }
        if (l == null || v == null || merekam || rana.sibuk || ujian != null) return
        if (!gerak.ada) { beriPesan("HP ini tidak punya giroskop, jadi penstabilnya tidak bisa diuji."); return }
        val semula = Triple(stabil, peran, zoom)
        val u = Ujian(l, v)
        lepasFokus()
        bukaPanel(Panel.TIDAK_ADA)
        rana.sibuk = true
        depan = false; peran = l.peran; zoom = l.peran.dasar
        ujian = u
        mesin.isiHilang = false
        val jumlah = RESEP_UJI.size + 2
        kemajuanUji(v, 0, jumlah)
        kerjaRekam.execute {
            samakanSiaga(null)
            val hasil = ArrayList<HasilUji>()
            fun satu(r: Resep) {
                if (u.batal) return
                diUi { kemajuanUji(v, hasil.size + 1, maxOf(jumlah, hasil.size + 1)) }
                val h = try { jalankanUji(u, r) } catch (e: Exception) { Log.w("KameraPro", "Uji ${r.nama}", e); HasilUji(r, 0f, 1f, gagal = "gagal, ${e.message}") }
                Log.i("KameraPro", "Uji ${h.baris()}")
                hasil += h
            }
            RESEP_UJI.forEach(::satu)
            resepTerbaik(hasil)?.let { resepLanjutan(it, hevc, l.bisa24).forEach(::satu) }
            val cahaya = kamera.pantauan
            diUi {
                ujian = null
                mesin.beban = Beban.REKAM
                mesin.isiHilang = true
                rana.sibuk = false
                stabil = semula.first; peran = semula.second; zoom = semula.third
                konfig = null
                if (u.batal) { lembar.visibility = View.GONE; if (tampil) { terapkan(); beriPesan("Uji dibatalkan.") } }
                else selesaiUji(l, v, hasil, cahaya)
            }
        }
    }

    private fun diUiTunggu(aksi: () -> Unit) {
        val selesai = CountDownLatch(1)
        ui.post { try { if (!isDestroyed) aksi() } finally { selesai.countDown() } }
        selesai.await(5, TimeUnit.SECONDS)
    }

    /** Tidur sebentar-sebentar supaya pembatalan segera terasa. False bila dibatalkan atau waktunya habis. */
    private fun tungguUji(u: Ujian, ms: Long, sampai: () -> Boolean = { false }): Boolean {
        val akhir = SystemClock.elapsedRealtime() + ms
        while (!u.batal && SystemClock.elapsedRealtime() < akhir) { if (sampai()) return true; Thread.sleep(40) }
        return false
    }

    /** Pasang susunan untuk [r] dan tunggu sampai gambarnya mengalir. Mengembalikan alasan bila gagal. */
    private fun pasangUji(u: Ujian, r: Resep, permukaan: Surface?): String? {
        u.ditolak = null
        var k: Konfig? = null
        diUiTunggu {
            u.resep = r
            u.permukaan = permukaan
            stabil = if (r.stabil && permukaan == null) Stabil.STABIL else Stabil.MATI
            mesin.beban = r.beban
            konfig = null
            terapkan()
            k = konfig
        }
        val minta = k ?: return "tidak bisa dipasang"
        var dari = -1
        val jalan = tungguUji(u, 7000) {
            if (u.ditolak != null) return@tungguUji true
            if (kamera.susunanAktif == minta) { if (dari < 0) dari = mesin.bingkaiMasuk else if (mesin.bingkaiMasuk > dari + 12) return@tungguUji true }
            false
        }
        u.ditolak?.let { return it }
        if (!jalan) return "kamera tidak mengirim gambar"
        tungguUji(u, 700) // pajanan dan fokus menetap dulu
        return null
    }

    private fun jalankanUji(u: Ujian, r: Resep): HasilUji {
        if (r.guna == 2 && !u.lensa.gunaRekam) return HasilUji(r, 0f, 1f, gagal = "tidak didukung lensa")
        val v = r.fps?.let { u.ukuran.copy(fps = it) } ?: u.ukuran
        fun rekam() = Perekam(applicationContext, galeri, v, r.hevc ?: hevc, false, 90) { }
        fun gagal(s: String) = HasilUji(r, 0f, 1f, gagal = s)
        fun susunan() = kamera.susunanAktif?.let { k -> (k.aliran ?: v.let { Ukuran(it.lebar, it.tinggi) }).let { "${it.lebar}x${it.tinggi}" } } ?: ""
        var p: Perekam? = null
        try {
            if (r.beban == Beban.LANGSUNG) {
                p = rekam()
                p.mulai()
                pasangUji(u, r, p.permukaan)?.let { return gagal(it) }
                tungguUji(u, 4000)
                // Kamera dilepas dari perekam dulu, baru perekamnya ditutup
                pasangUji(u, Resep(luas = false, beban = Beban.LAYAR), null)
                val w = p.selesaiUji(applicationContext)
                p = null
                val (laju, hilang) = w?.let { nilaiWaktu(it, v.fps) } ?: return gagal("tidak ada gambar yang terekam")
                return HasilUji(r, laju, hilang)
            }
            pasangUji(u, r, null)?.let { return gagal(it) }
            val aliran = susunan()
            kamera.gagalTangkap = 0
            kamera.gambarHilang = 0
            fun dariKamera() = ", kamera gagal ${kamera.gagalTangkap}+${kamera.gambarHilang}"
            if (r.beban != Beban.REKAM) {
                mesin.mulaiHitung(v.fps)
                tungguUji(u, 3500)
                val h = mesin.selesaiHitung() ?: return gagal("tidak ada gambar")
                val semua = h.bingkai + h.hilang
                return HasilUji(r, v.fps * h.bingkai.toFloat() / semua, h.hilang.toFloat() / semua, "$aliran, ${h.rinci}${dariKamera()}")
            }
            p = rekam()
            p.mulai()
            mesin.pasangPerekam(p.permukaan, v.lebar, v.tinggi, v.fps, 0)
            tungguUji(u, 5000)
            mesin.lepasPerekam()
            val h = mesin.hasilRekam
            val w = p.selesaiUji(applicationContext)
            p = null
            val (laju, hilang) = w?.let { nilaiWaktu(it, v.fps) } ?: return gagal("tidak ada gambar yang terekam")
            return HasilUji(r, laju, hilang, "$aliran, ${h?.rinci}${dariKamera()}")
        } finally {
            if (p != null) { mesin.lepasPerekam(); p.batal() }
        }
    }

    // ---- Uji bayangan ----

    private fun lembarUji(judul: String, isian: String, kecil: String?, vararg tombol: Pair<String, () -> Unit>) {
        val isi = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(20) + sisiBawah) }
        isi.addView(teks(20f).apply { text = judul })
        isi.addView(teks(15f, Warna.PUTIH, false).apply { text = isian; setLineSpacing(0f, 1.25f); setPadding(0, dp(12), 0, dp(16)) })
        tombol.forEach { (nama, aksi) -> isi.addView(tombolLembar(nama, aksi), lp(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }) }
        kecil?.let { k -> isi.addView(teks(12f, Warna.REDUP, false).apply { text = k; setLineSpacing(0f, 1.3f); setPadding(0, dp(6), 0, dp(6)) }) }
        isiLembar(isi)
    }

    private fun petunjukBayangan() = lembarUji("Uji bayangan di tempat redup",
        "1. Pilih ruangan yang redup, dan jangan arahkan ke lampu atau jendela.\n2. Tekan Mulai.\n3. Letakkan HP di meja dengan layar menghadap ke bawah, sehingga kamera belakang melihat langit-langit.\n4. Jangan disentuh sampai HP bergetar, sekitar satu menit.",
        null, "Mulai" to { mulaiBayangan() }, "Batal" to { lembar.visibility = View.GONE })

    /** Hasil satu cara pada satu lensa. */
    private class HasilBayangan(val lensa: Lensa, val cara: CaraRedam, val nilai: Campuran?, val iso: Int, val rana: Long, val catatan: String, /** Bukan calon; hanya untuk mengetahui kemampuan kameranya. */ val sampingan: Boolean = false)

    private fun mulaiBayangan() {
        val d = daftar ?: return
        val v = d.ambil(Peran.UTAMA)?.let { cocokkanVideo(it.video, pilihanVideo) }
        if (v == null || !video || merekam || rana.sibuk || ujian != null) return
        val semula = listOf(stabil, peran, zoom, depan)
        val evSemula = setelan.ev
        lepasFokus()
        bukaPanel(Panel.TIDAK_ADA)
        rana.sibuk = true
        var u = Ujian(d.ambil(Peran.UTAMA)!!, v)
        ujian = u
        mesin.isiHilang = false
        lembarUji("Uji bayangan", "Letakkan HP di meja sekarang, layar menghadap ke bawah.", "Layar akan berkedip setiap berganti cara. Tidak ada yang direkam.", "Batal" to { ujian?.batal = true })
        kerjaRekam.execute {
            samakanSiaga(null)
            val hasil = ArrayList<HasilBayangan>()
            var pesan: String? = null
            tungguUji(u, 5000)
            for (p in listOf(Peran.UTAMA, Peran.TELE, Peran.ULTRA)) {
                val l = d.ambil(p) ?: continue
                if (u.batal || pesan != null) break
                diUiTunggu { u = Ujian(l, v).also { it.batal = u.batal; ujian = it }; depan = false; peran = p; zoom = p.dasar }
                // Lensa utama juga dicoba dengan cara lama, supaya diketahui apa yang berubah. Telefoto selalu memakai cara lensa utama.
                val utama = hasil.filter { it.lensa.peran == Peran.UTAMA && !it.sampingan }.map { it.cara to it.nilai }
                val calon = if (p == Peran.UTAMA) CaraRedam.DIUJI else if (p == Peran.TELE) listOf(caraTerbaik(utama)) else listOf(CaraRedam.BAKU, caraTerbaik(utama)).distinct()
                for ((i, c) in calon.withIndex()) {
                    if (u.batal) break
                    if (p == Peran.UTAMA && c !in CaraRedam.WAJIB && hasil.any { it.cara != CaraRedam.LAMA && it.nilai?.bersih == true }) break
                    diUi { if (ujian != null) lembarUji("Uji bayangan", "Lensa ${p.label}×, cara ${i + 1}", "Jangan sentuh HP sampai bergetar.", "Batal" to { ujian?.batal = true }) }
                    val h = try { ujiBayangan(u, c) } catch (e: Exception) { Log.w("KameraPro", "Uji bayangan $c", e); HasilBayangan(l, c, null, 0, 0, "gagal, ${e.message}") }
                    Log.i("KameraPro", "Uji bayangan ${h.baris()}")
                    hasil += h
                    // Di tempat terang bintiknya terlalu sedikit, dan kameranya memang tidak mencampur
                    if (p == Peran.UTAMA && c == CaraRedam.LAMA && h.nilai?.bersih != false && h.iso in 1 until 1000 && "bergerak" !in h.catatan) pesan = "Ruangannya terlalu terang (ISO ${h.iso}). Redupkan dulu, lalu ulangi."
                    if (pesan != null) break
                    if ((c == CaraRedam.PRATINJAU || p == Peran.TELE) && p != Peran.ULTRA && h.nilai != null) hasil += try { ujiPajanan(u, h) } catch (e: Exception) { Log.w("KameraPro", "Uji pajanan", e); emptyList() }
                }
            }
            val batal = u.batal
            diUi {
                ujian = null
                mesin.beban = Beban.REKAM
                mesin.isiHilang = true
                rana.sibuk = false
                stabil = semula[0] as Stabil; peran = semula[1] as Peran; zoom = semula[2] as Float; depan = semula[3] as Boolean
                setelan = setelan.copy(fokus = null, iso = null, rana = null, adegan = null, ev = evSemula)
                konfig = null
                if (batal) { lembar.visibility = View.GONE; if (tampil) { terapkan(); beriPesan("Uji dibatalkan.") } }
                else selesaiBayangan(hasil, pesan)
            }
        }
    }

    private fun HasilBayangan.baris() = "${lensa.peran.label}× ${cara.label}: ${nilai ?: "tidak terukur"}, ISO $iso, ${rana / 1_000_000} ms$catatan"

    /**
     * Lensa utama: bisakah rananya dipersingkat supaya gambar tidak kabur saat HP digerakkan? Dicoba adegan olahraga, dan pajanan manual
     * sepertiganya dengan ISO tiga kali. Telefoto: seberapa terang gambarnya bila pajanannya dinaikkan. Yang dilihat terangnya.
     */
    private fun ujiPajanan(u: Ujian, h: HasilBayangan): List<HasilBayangan> {
        val l = u.lensa; val s = kamera.pantauan; val awal = setelan
        val langkah = l.langkahEv.takeIf { it > 0f }?.let { (1f / it).roundToInt() }
        val cara = if (l.peran == Peran.UTAMA) listOfNotNull(
            CaptureRequest.CONTROL_SCENE_MODE_SPORTS.takeIf { it in l.modeAdegan }?.let { "adegan olahraga" to awal.copy(adegan = it) },
            if (l.manual) "manual, diminta ISO ${s.isoPenuh * 3}" to awal.copy(iso = s.isoPenuh * 3, rana = s.rana / 3) else null)
        else langkah?.let { listOf("EV +1" to awal.copy(ev = it), "EV +2" to awal.copy(ev = it * 2)) }.orEmpty()
        return cara.mapNotNull { (nama, x) ->
            if (u.batal) return@mapNotNull null
            diUiTunggu { setelan = x; terapkan() }
            tungguUji(u, 1500)
            val p = mesin.potretkan(24, kamera.susunanAktif?.video?.fps ?: 30)
            val k = kamera.pantauan
            HasilBayangan(l, h.cara, p?.let(::nilaiCampuran), k.iso, k.rana, " x ${k.penguat}%, terang ${p?.let(::terangPotret)?.roundToInt()}, $nama", true)
        }.also { diUiTunggu { setelan = awal; terapkan() }; tungguUji(u, 300) }
    }

    private fun ujiBayangan(u: Ujian, c: CaraRedam): HasilBayangan {
        val l = u.lensa
        u.cara = c
        pasangUji(u, Resep(luas = !c.biasa, guna = 1, beban = Beban.LAYAR), null)?.let { return HasilBayangan(l, c, null, 0, 0, ", $it") }
        // Fokus sedekat mungkin: langit-langit menjadi polos, sehingga yang tersisa hanya bintiknya
        if (l.manual && l.dioptriMaks > 0f) diUiTunggu { setelan = setelan.copy(fokus = l.dioptriMaks); terapkan() }
        tungguUji(u, 900)
        val fps = kamera.susunanAktif?.video?.fps ?: 30
        var goyang = 0f
        repeat(3) {
            if (u.batal) return HasilBayangan(l, c, null, 0, 0, ", dibatalkan")
            val dari = SystemClock.elapsedRealtimeNanos()
            val p = mesin.potretkan(36, fps) ?: return HasilBayangan(l, c, null, 0, 0, ", gambarnya tidak datang")
            // Goyangan terbesar di antara dua gambar, dalam titik gambar
            val titik = (kamera.susunanAktif?.aliran?.lebar ?: 1920) / 2f / l.tanPanjang
            goyang = (0 until 30).maxOf { i -> gerak.geseran(dari + i * 33_000_000L, dari + (i + 1) * 33_000_000L).let { (x, y) -> maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) } } * titik
            val s = kamera.pantauan
            if (goyang < 1.5f) return HasilBayangan(l, c, nilaiCampuran(p), s.iso, s.rana, " x ${s.penguat}%, terang ${terangPotret(p).roundToInt()}, ${kamera.susunanAktif?.aliran?.let { "${it.lebar}x${it.tinggi}" } ?: "16:9"}, ${kamera.laporan[l.id]}")
            tungguUji(u, 1200)
        }
        return HasilBayangan(l, c, null, kamera.pantauan.iso, kamera.pantauan.rana, ", HP bergerak ${goyang.roundToInt()} titik")
    }

    private fun selesaiBayangan(hasil: List<HasilBayangan>, pesan: String?) {
        val catatan = ArrayList<String>()
        if (pesan != null) catatan += pesan
        else for ((l, h) in hasil.filter { !it.sampingan }.groupBy { it.lensa }) {
            val nama = "Lensa ${l.peran.label}×"
            val utama = daftar?.ambil(Peran.UTAMA)?.let { redamTersimpan[it.id] }
            if (h.none { it.nilai != null }) { catatan += "$nama tidak bisa dinilai${if (h.any { "bergerak" in it.catatan }) " karena HP bergerak" else ""}."; continue }
            val nilai = h.map { it.cara to it.nilai }
            val pilih = if (l.peran == Peran.UTAMA || utama == null) caraTerbaik(nilai) else if (l.peran == Peran.TELE) utama else caraSerasi(utama, nilai)
            redamTersimpan[l.id] = pilih
            redamDitolak -= l.id
            simpanan.edit().putString("redam_${l.id}", pilih.name).apply()
            val n = h.firstOrNull { it.cara == pilih }?.nilai
            catatan += if (l.peran != Peran.UTAMA) "$nama: ${pilih.label}${if (pilih == utama) ", sama dengan 1×" else ""}." else if (n?.bersih == true) "$nama bersih dari campuran (${pilih.label})." else "$nama masih mencampur gambar lama dengan semua cara; yang dipakai: ${pilih.label}."
        }
        daftar?.semua?.filter { it.depan && !simpanan.contains("redam_${it.id}") }?.forEach { redamTersimpan.remove(it.id) }
        val chip = daftar?.ambil(Peran.UTAMA)?.sakelarChip.orEmpty()
        val lain = daftar?.ambil(Peran.TELE)?.sakelarChip.orEmpty().toSet()
        val laporan = "Uji bayangan, ${packageManager.getPackageInfo(packageName, 0).versionName}: ${catatan.joinToString(" ")}\n" + hasil.joinToString("\n") { it.baris() } +
            "\nSakelar chip 1× (${chip.size}): ${chip.joinToString(" ")}" + (chip - lain).takeIf { it.isNotEmpty() && it.size < chip.size }?.let { "\nHanya di 1×: ${it.joinToString(" ")}" }.orEmpty()
        simpanan.edit().putString("uji_bayangan", laporan).apply()
        Log.i("KameraPro", laporan)
        terapkan()
        rana.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        getarkan()
        lembarUji("Uji selesai", catatan.joinToString("\n"), laporan, "Salin hasil" to {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Uji bayangan", laporan))
            beriPesan("Hasil uji disalin.")
        }, "Tutup" to { lembar.visibility = View.GONE })
    }

    /** Terasa di meja, walau layarnya tertutup. */
    private fun getarkan() {
        try { getSystemService(android.os.Vibrator::class.java)?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 350, 200, 350), -1)) }
        catch (e: SecurityException) { Log.w("KameraPro", "Getar", e) }
    }

    private fun kemajuanUji(v: PilihanVideo, ke: Int, dari: Int) {
        val isi = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(24) + sisiBawah) }
        isi.addView(teks(20f).apply { text = "Uji kelancaran ${v.label}" })
        isi.addView(teks(15f, Warna.PUTIH, false).apply { text = if (ke == 0) "Menyiapkan…" else "Cara $ke dari $dari"; setPadding(0, dp(16), 0, 0) })
        isi.addView(teks(13f, Warna.REDUP, false).apply {
            text = "Biarkan aplikasi terbuka dan arahkan kamera ke mana saja. Layar akan berkedip setiap berganti cara. Rekaman ujinya langsung dibuang."
            setLineSpacing(0f, 1.25f); setPadding(0, dp(10), 0, dp(18))
        })
        isi.addView(tombolLembar("Batal") { ujian?.batal = true })
        isiLembar(isi)
    }

    private fun tombolLembar(nama: String, aksi: () -> Unit) = teks(15f, Color.BLACK).apply {
        text = nama
        gravity = Gravity.CENTER
        background = kotak(Warna.PUTIH, 24)
        setPadding(dp(20), dp(13), dp(20), dp(13))
        setOnClickListener { aksi() }
    }

    private fun selesaiUji(l: Lensa, v: PilihanVideo, hasil: List<HasilUji>, cahaya: Pantauan) {
        val pilihan = resepTerbaik(hasil)
        val perekamnya = if (hevc) "H.265" else "H.264"
        val lain = hasil.firstOrNull { it.gagal == null && it.resep.hevc != null }
        val catatan = ArrayList<String>()
        if (pilihan != null) {
            resep[kunciResep(l, v)] = pilihan.resep
            simpanan.edit().putString(kunciResep(l, v), pilihan.resep.tulis()).apply()
            catatan += "Yang dipakai lensa ${l.peran.label}× mulai sekarang: ${pilihan.resep.nama}. " + (pilihan.hilang * 100).roundToInt().let { if (it == 0) "Tidak ada gambar yang hilang." else "Masih $it% gambar yang hilang." }
            // Perekam yang lain jauh lebih lancar: ganti sakelarnya, dan katakan
            if (lain != null && lain.hilang < pilihan.hilang - 0.02f) {
                hevc = lain.resep.hevc == true
                catatan += "Sakelar Video H.265 ${if (hevc) "dinyalakan" else "dimatikan"} karena rekamannya lebih lancar (${(lain.hilang * 100).roundToInt()}% hilang)."
            }
        } else catatan += "Tidak ada cara yang berhasil diuji. Susunannya tidak diubah."
        val laporan = "Uji kelancaran ${v.label}, lensa ${l.peran.label}×\nKamera V60 Pro ${packageManager.getPackageInfo(packageName, 0).versionName}, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, $perekamnya, ISO ${cahaya.iso}, ${cahaya.rana / 1_000_000} ms\n" +
            hasil.mapIndexed { i, h -> "${i + 1}. ${h.baris()}" }.joinToString("\n") + "\n" + catatan.joinToString(" ")
        Log.i("KameraPro", laporan)
        terapkan()
        val isi = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(20) + sisiBawah) }
        isi.addView(teks(20f).apply { text = "Uji selesai" })
        isi.addView(teks(15f, Warna.PUTIH, false).apply { text = catatan.joinToString(" "); setLineSpacing(0f, 1.25f); setPadding(0, dp(12), 0, dp(14)) })
        isi.addView(tombolLembar("Salin hasil") {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Uji kelancaran", laporan))
            beriPesan("Hasil uji disalin.")
        })
        isi.addView(teks(12f, Warna.REDUP, false).apply { text = laporan; setLineSpacing(0f, 1.3f); setPadding(0, dp(16), 0, dp(16)) })
        isi.addView(tombolLembar("Tutup") { lembar.visibility = View.GONE })
        isiLembar(isi)
    }

    // ---- Lain-lain ----

    private fun pasangGambarKecil(b: Bitmap?) {
        if (b == null) return
        tGaleri.imageTintList = null
        tGaleri.scaleType = ImageView.ScaleType.CENTER_CROP
        tGaleri.setImageBitmap(b)
        tGaleri.scaleX = 0.85f
        tGaleri.scaleY = 0.85f
        tGaleri.animate().scaleX(1f).scaleY(1f).setDuration(180).start()
    }

    private val hilangkanPesan = Runnable { pesan.animate().alpha(0f).setDuration(200).withEndAction { pesan.visibility = View.GONE }.start() }

    private fun beriPesan(t: String, lama: Long = 2600) {
        ui.removeCallbacks(hilangkanPesan)
        pesan.animate().cancel()
        pesan.text = t
        pesan.visibility = View.VISIBLE
        pesan.animate().alpha(1f).setDuration(120).withEndAction(null).start()
        ui.postDelayed(hilangkanPesan, lama)
    }

    private fun diUi(aksi: () -> Unit) { ui.post { if (!isDestroyed) aksi() } }
}
