package id.tjktskamuda.kamerav60pro

import android.annotation.SuppressLint
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executor
import kotlin.math.ln
import kotlin.math.roundToInt

enum class Kilat { MATI, OTOMATIS, NYALA }

/** Susunan aliran kamera. Berubah berarti sesi kamera dibuat ulang. */
data class Konfig(
    val lensa: Lensa, val video: PilihanVideo?, val zoomDasar: Float,
    /** Untuk video yang distabilkan, kamera mengirim gambar yang lebih luas daripada hasilnya. */
    val stabil: Stabil = Stabil.MATI, val aliran: Ukuran? = null,
    /** Banyaknya bingkai yang ditahan di buffer kamera; 0 = tidak ditahan tetapi disalin, 1 = hanya yang sedang tampil. */
    val tahan: Int = 0,
    /** Lihat [Resep.guna]. */
    val guna: Int = 0,
    /** Lihat [Resep.ringan]. */
    val ringan: Boolean = false,
    /** Hanya untuk uji: kamera mengirim videonya langsung ke perekam, dan [aliran] menjadi pratinjaunya. */
    val perekam: Surface? = null,
    /** Cara mematikan peredam bintik kamera; hanya untuk video. */
    val redam: CaraRedam = CaraRedam.BAKU,
) {
    /** Dari susunan ini ke [lain] gambarnya bisa menyatu halus (sama-sama belakang, sama-sama foto atau video). */
    fun menyatu(lain: Konfig?) = lain != null && !lensa.depan && !lain.lensa.depan && (video == null) == (lain.video == null)

    /** Sesi yang dibuat untuk susunan ini bisa dipakai untuk [lain]; laju gambarnya cukup diatur lewat permintaan. */
    fun setara(lain: Konfig) = copy(video = lain.video) == lain && video?.dasar() == lain.video?.dasar()
}

/** Pengaturan yang bisa berubah kapan saja tanpa membuat ulang sesi. */
data class Setelan(
    val zoom: Float = 1f,
    val ev: Int = 0,
    val iso: Int? = null,
    val rana: Long? = null,
    val fokus: Float? = null,
    val wb: Int = CaptureRequest.CONTROL_AWB_MODE_AUTO,
    val senter: Boolean = false,
)

data class Pantauan(val iso: Int, val rana: Long, val lensaAktif: String?, /** Penguatan setelah sensor, 100 = tidak ada. */ val penguat: Int = 100,
    /** Kegelapan adegan, disamakan ke jalur pratinjau dan tanpa pajanan yang ditambahkan aplikasi. */ val gelap: Float = 0f) {
    /** ISO termasuk penguatan setelah sensor. */
    val isoPenuh get() = iso * penguat / 100
}

interface PendengarKamera {
    fun kameraGagal(lensa: Lensa, pesan: String, bisaDicobaLagi: Boolean)
    fun rana()
    fun foto(jpeg: ByteArray)
    fun fotoGagal()
    fun fokusSelesai(tepat: Boolean)
    /** Lensa menolak susunan untuk penstabil ([Konfig.aliran] atau [Konfig.tahan]); coba lagi dengan yang lebih sederhana. */
    fun aliranDitolak(lensa: Lensa)
}

/** Ingatan koreksi warna tiap lensa, supaya sudah mendekati benar sebelum sempat diukur lagi. */
interface BukuWarna {
    fun baca(kunci: String): String?
    fun tulis(kunci: String, isi: String)
}

class Kamera(private val manager: CameraManager, private val mesin: MesinGambar, private val buku: BukuWarna, private val dengar: PendengarKamera) {
    private val utas = HandlerThread("kamera", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val h = Handler(utas.looper)
    private val eksekutor = Executor { h.post(it) }

    // Semua di bawah ini hanya disentuh dari utas kamera.
    private var tujuan: Konfig? = null
    private var aktif: Konfig? = null
    private var sebelumnya: Konfig? = null
    private var perangkat: CameraDevice? = null
    private var idPerangkat: String? = null
    private var sesi: CameraCaptureSession? = null
    private var sibuk = false
    private var permukaan: Surface? = null
    /** Aliran kecil yang dipakai sampai lensa ini siap tampil, lihat [susun]. */
    private var permukaanIntip: Surface? = null
    private var penuh = true
    private var pembaca: ImageReader? = null
    private var templat: CaptureRequest.Builder? = null

    private var zoomKirim = 1f
    private var longgar = LONGGAR

    private val evKirim = HashMap<String, Float>()
    private var evNanti = 0L
    @Volatile var tambahanEv = 0f
        private set
    /** Kegelapan adegan menurut lensa utama, juga selagi lensa lain yang tampil. */
    private var gelapAdegan = 0f

    /** Pajanan yang ditambahkan aplikasi untuk lensa ini, lihat [evTele]. */
    private fun evTuju(k: Konfig): Float = if (k.video == null || k.lensa.peran != Peran.TELE || !pajananOtomatis()) 0f else evTele(gelapAdegan)

    /** Ikuti cahaya sedikit demi sedikit, supaya terangnya tidak terlihat melompat. */
    private fun ikutiEv(k: Konfig) {
        val kini = SystemClock.elapsedRealtime()
        // Selama terangnya diukur dari titik yang diketuk, pajanannya tidak lagi menunjukkan gelapnya tempat itu
        if (kini < evNanti || kunci || titik != null || !mesin.pajananSiap) return
        val lalu = evKirim[k.lensa.id] ?: return
        val beda = evTuju(k) - lalu
        if (kotlin.math.abs(beda) < 0.25f && !(evTuju(k) == 0f && lalu != 0f)) return
        evNanti = kini + 700
        evKirim[k.lensa.id] = lalu + beda.coerceIn(-0.34f, 0.34f)
        ulangi()
    }
    /** Zoom dan lensa yang [longgar]-nya sudah dipilih. Tidak berubah selama zoomnya tetap, supaya gambarnya tidak berganti rupa sendiri. */
    private var longgarUntuk: Pair<String, Float>? = null
    private var terlambat = 0
    private var setelan = Setelan()
    private var setelanBaru: Setelan? = null
    private var titik: MeteringRectangle? = null
    private var kunci = false
    private var menungguFokus = false
    private var terjadwal = false
    private var sedangFoto = false
    private var tahapKilat = 0
    private var bingkaiKilat = 0
    private var sesudahKilat: (() -> Unit)? = null
    private var statusAe = 0

    @Volatile var pantauan = Pantauan(100, 10_000_000L, null)
        private set

    /** Susunan yang sesinya sudah siap. */
    @Volatile var susunanAktif: Konfig? = null
        private set
    /** Permintaan yang gagal dan gambar yang hilang menurut kamera sendiri, untuk uji kelancaran. */
    @Volatile var gagalTangkap = 0
    @Volatile var gambarHilang = 0

    /** Kamera yang tersusun lengkap tetapi bukan yang sedang diatur. [kecil] = permukaan aliran kecilnya. */
    private class Lama(val perangkat: CameraDevice, val konfig: Konfig, val sesi: CameraCaptureSession, val permukaan: Surface?, val kecil: Surface?, val pembaca: ImageReader?, val pantau: Pantau)
    /** Kamera sebelumnya, tetap berjalan sampai gambar lensa berikutnya tampil. */
    private var lama: Lama? = null
    /** Pasangan lensa yang sedang dicoba berjalan bersamaan, lihat [bolehTumpuk]. */
    private var mencoba: String? = null
    private val dicoba = HashSet<String>()
    /** Kamera yang sengaja ditutup; kabar terlambat darinya tidak boleh dianggap kegagalan. */
    private val ditutup: MutableSet<CameraDevice> = Collections.newSetFromMap(WeakHashMap())

    // Menyamakan warna antar lensa
    private var gelapMasuk = 0f          // kegelapan adegan menurut lensa sebelumnya, menentukan catatan mana yang dipakai
    private var dariUtama = false        // lensa ini dibandingkan langsung dengan lensa utama
    private var bedaCahaya = 0f
    private var menungguCocok = false
    private var saatCocok: FloatArray? = null // {kegelapan, putih merah, putih biru} ketika koreksi diukur

    /** Foto terakhir memakai lampu kilat, sehingga koreksi terang tidak berlaku. */
    @Volatile var fotoBerkilat = false
        private set

    init {
        mesin.selesaiCocok = { lensa, hasil -> h.post { catatWarna(lensa, hasil) } }
        mesin.zoomTenang = { h.post { aktif?.let { if (kotlin.math.abs(zoomUntuk(it, setelan) - zoomKirim) > 0.002f) ulangi() } } }
        mesin.tergantikan = { s -> h.post { selesaiTumpuk(s) } }
        mesin.selesaiLebur = { h.post { if (menungguLebur > 0L) proses() } }
        mesin.siagaHilang = { s -> h.post { if (siaga?.permukaan === s) { mesin.buku.tulis("lensa siaga kehilangan permukaannya"); tutupSiaga() } } }
    }

    private fun kunciWarna(lensa: String, gelap: Float, geser: Int = 0) = "warna5_${lensa}_${kotakCahaya(gelap) + geser}"
    private fun catatan(lensa: String, gelap: Float): Koreksi? =
        listOf(0, 1, -1).firstNotNullOfOrNull { Koreksi.baca(buku.baca(kunciWarna(lensa, gelap, it))) }

    private fun pajananOtomatis() = setelan.iso == null && setelan.rana == null

    private fun catatWarna(lensa: String, hasil: Koreksi) {
        menungguCocok = false
        saatCocok = null // diukur ulang pada bingkai berikutnya
        if (!dariUtama || aktif?.lensa?.id != lensa || !pajananOtomatis() || kunci || titik != null || setelan.senter || setelan.ev != 0 ||
            setelan.wb != CaptureRequest.CONTROL_AWB_MODE_AUTO) return // pengaturan khusus, jangan diingat
        val kunci = kunciWarna(lensa, gelapMasuk)
        buku.tulis(kunci, (Koreksi.baca(buku.baca(kunci))?.menuju(hasil, 0.6f) ?: hasil).tulis())
    }

    /** Koreksi yang diukur di dalam ruangan tidak cocok lagi di luar, jadi pengaruhnya dikurangi sesuai perubahan cahaya. */
    private fun ikutiCahaya(hasil: TotalCaptureResult) {
        val k = aktif ?: return
        if (menungguCocok || k.lensa.depan || k.lensa.peran == Peran.UTAMA || !mesin.pajananSiap) return
        val putih = hasil.get(CaptureResult.COLOR_CORRECTION_GAINS)
        val hijau = putih?.let { (it.greenEven + it.greenOdd) / 2 }?.takeIf { it > 0f } ?: 1f
        val kini = floatArrayOf(pantauan.gelap,
            ln((putih?.red ?: hijau).coerceAtLeast(0.01f) / hijau), ln((putih?.blue ?: hijau).coerceAtLeast(0.01f) / hijau))
        val awal = saatCocok ?: kini.also { saatCocok = it }
        val beda = if (pajananOtomatis()) kini[0] - awal[0] else 0f
        bedaCahaya = beda
        mesin.bobotTerang = bobotTerang(beda)
        mesin.bobotRona = bobotRona(kini[1] - awal[1], kini[2] - awal[2])
    }

    // ---- Dipanggil dari luar ----

    fun lepas() = h.post { tujuan = null; sebelumnya = null; tetangga = emptyList(); tutupSiaga(); proses() }

    /**
     * Terapkan susunan dan pengaturan. Bila lensanya berganti, pengaturan baru ditahan sampai lensa
     * itu siap, supaya zoom lensa lama tidak ikut melompat. Pembaruan beruntun (cubit zoom, geser
     * penggaris) digabung supaya kamera tidak kewalahan.
     */
    fun atur(k: Konfig, s: Setelan, sekitar: List<Konfig>? = null) {
        h.post {
            if (sekitar != null) { tetangga = sekitar; rapikanSiaga(k) }
            if (k != aktif || k != tujuan) {
                tujuan = k
                setelanBaru = s
                proses()
                if (aktif != k) return@post
            }
            if (s.copy(zoom = setelan.zoom, fokus = setelan.fokus) != setelan) mesin.berhentiSamakan()
            setelan = s
            if (!terjadwal) {
                terjadwal = true
                h.postDelayed({ terjadwal = false; ulangi() }, 12)
            }
        }
    }

    /**
     * [hanyaFokus]: terangnya tidak ikut dihitung dari titik itu, dan sesudahnya fokusnya mengikuti bendanya. Dipakai Sinematik; di video 7.8
     * ketukan pada kotak yang gelap membuat seluruh gambar mendadak seperempat lebih terang, lalu mendadak kembali lima detik kemudian.
     */
    fun fokusKe(x: Float, y: Float, kunciPajanan: Boolean, hanyaFokus: Boolean = false) = h.post {
        val l = aktif?.lensa ?: return@post
        val s = sesi ?: return@post
        val sisi = (minOf(l.sensor.width(), l.sensor.height()) * 0.16f).roundToInt()
        val kiri = (x * l.sensor.width() - sisi / 2f).roundToInt().coerceIn(0, l.sensor.width() - sisi)
        val atas = (y * l.sensor.height() - sisi / 2f).roundToInt().coerceIn(0, l.sensor.height() - sisi)
        val daerah = MeteringRectangle(kiri, atas, sisi, sisi, MeteringRectangle.METERING_WEIGHT_MAX - 1)
        val k = aktif
        if (hanyaFokus && !kunciPajanan && k?.video != null && setelan.fokus == null) {
            titik = null
            kunci = false
            if (l.bisaFokus && l.titikFokus > 0) {
                sesiFokus = s
                fokusSinema.diketuk(SystemClock.elapsedRealtime())
                bidikKirim[l.id] = daerah
                ulangi()
                menungguFokus = true
                mulaiCari(k)
            } else dengar.fokusSelesai(true)
            return@post
        }
        mesin.berhentiSamakan()
        titik = daerah
        kunci = false
        ulangi()
        if (l.bisaFokus && l.titikFokus > 0 && setelan.fokus == null) {
            menungguFokus = true
            coba {
                val b = pembangun(CameraDevice.TEMPLATE_PREVIEW) ?: return@coba
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                s.capture(b.build(), pantau, h)
            }
        } else dengar.fokusSelesai(true)
        if (kunciPajanan) h.postDelayed({ if (titik != null) { kunci = true; ulangi() } }, 900)
    }

    fun lepasFokus() = h.post {
        if (titik == null) return@post
        titik = null
        kunci = false
        menungguFokus = false
        ulangi()
    }

    fun ambilFoto(putaran: Int, kilat: Kilat): Unit = ambilFoto(putaran, kilat, 0)

    private fun ambilFoto(putaran: Int, kilat: Kilat, menunggu: Int) {
        h.post { cobaFoto(putaran, kilat, menunggu) }
    }

    private fun cobaFoto(putaran: Int, kilat: Kilat, menunggu: Int) {
        val k = aktif
        if ((k == null || sesi == null || !mesin.pajananSiap) && tujuan != null && menunggu < 50) {
            // Lensa sedang berganti: tunggu sebentar, jangan gagalkan fotonya.
            h.postDelayed({ cobaFoto(putaran, kilat, menunggu + 1) }, 30)
            return
        }
        if (k == null || sesi == null || pembaca == null || sedangFoto) { dengar.fotoGagal(); return }
        sedangFoto = true
        val otomatis = setelan.iso == null && setelan.rana == null
        val pakaiKilat = k.lensa.adaKilat && otomatis && (kilat == Kilat.NYALA ||
            kilat == Kilat.OTOMATIS && statusAe == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED)
        fotoBerkilat = pakaiKilat
        if (pakaiKilat) ukurKilat { jepret(putaran, true) } else jepret(putaran, false)
    }

    fun tutup() {
        lepas()
        h.postDelayed({ utas.quitSafely(); pintu.shutdown() }, 1500)
    }

    /**
     * Membuka dan menutup kamera menahan pemanggilnya sampai sedetik. Di utas sendiri, urut, supaya utas kamera tetap bisa membaca hasil
     * tiap bingkai dan membangunkan lensa yang siaga begitu tombolnya ditekan.
     */
    private val pintu = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "pintu") }
    private fun diPintu(aksi: () -> Unit) { try { pintu.execute(aksi) } catch (e: java.util.concurrent.RejectedExecutionException) { aksi() } } // aplikasinya sedang ditutup
    private fun tutupkan(c: CameraDevice, sekalian: ImageReader? = null) = diPintu {
        try { c.close(); sekalian?.close() } catch (e: RuntimeException) { Log.w(TAG, "Menutup kamera", e) }
    }
    @SuppressLint("MissingPermission")
    private fun bukakan(id: String, kabar: CameraDevice.StateCallback, gagal: (Exception) -> Unit) = diPintu {
        try { manager.openCamera(id, eksekutor, kabar) } catch (e: Exception) { h.post { gagal(e) } }
    }

    // ---- Mesin keadaan: buka, ganti, dan tutup kamera secara berurutan ----

    /** Batas waktu menunggu peleburan yang sedang berjalan, 0 = tidak menunggu. */
    private var menungguLebur = 0L
    /** [proses] yang sedang berjalan tidak boleh menunggu peleburan (lagi). */
    private var tanpaTunggu = false

    /**
     * Dua lensa sedang dilebur: berbalik sekarang membuat gambarnya terpotong di tengah campuran. Peleburannya hanya beberapa bingkai, jadi
     * ditunggu; [proses] dipanggil lagi sesudahnya. Diperiksa lagi sesudah [MesinGambar.batalkanBaru] menolak, karena peleburannya bisa mulai
     * tepat di antara kedua pemeriksaan (detik 54 di log 7.3).
     */
    private fun tungguLebur(t: Konfig?): Boolean {
        if (tanpaTunggu || t == null || perangkat == null || idPerangkat == t.lensa.id || !mesin.melebur) return false
        val kini = SystemClock.elapsedRealtime()
        if (menungguLebur == 0L) { menungguLebur = kini + SABAR_LEBUR; h.postDelayed({ if (menungguLebur > 0L) proses() }, SABAR_LEBUR) }
        if (kini < menungguLebur) return true
        tanpaTunggu = true
        return false
    }

    /**
     * Lensa barunya sudah menggantikan [lama], tetapi kabarnya ([selesaiTumpuk]) masih mengantre di belakang pilihan pengguna ini. Dibaca dulu:
     * selama [lama] masih tercatat, lensa berikutnya tidak boleh ditumpuk, dan yang sedang tampil akan ditutup.
     */
    private fun tungguKabar(): Boolean {
        if (lama == null || !mesin.sedangTampil(permukaan)) return false
        mesin.buku.tulis("L$idPerangkat sudah tampil, kabarnya ditunggu")
        h.postDelayed({ proses() }, 5)
        return true
    }

    /** @param segera jangan menunggu peleburan yang sedang berjalan */
    private fun proses(segera: Boolean = false) {
        if (sibuk) return
        val t = tujuan
        val p = perangkat
        tanpaTunggu = segera
        if (tungguLebur(t)) return
        menungguLebur = 0L
        // Lensa yang sedang disiapkan ditunggu dulu, juga bila yang diminta lensa lain: dua pembukaan sekaligus saling menahan
        if (menyediakan != null && t != null && idPerangkat != t.lensa.id) return
        when {
            t == null -> { tutupLama(); if (p != null) tutupPerangkat(p) }
            p != null && idPerangkat != t.lensa.id -> if (!kembaliKeLama(p, t) && !tungguLebur(t) && !tungguKabar() && !(singgahDulu && lama != null) && !bangunkan(p, t) && !singgah(p, t) && !batalkanDulu(p, t) && !tungguLebur(t) && !tungguKabar()) { if (bolehTumpuk(t)) tumpuk(p, t) else { mesin.mulaiGanti = SystemClock.elapsedRealtime(); tutupLama(); tutupPerangkat(p) } }
            p == null -> buka(t)
            aktif != t -> if (!gantiLaju(t)) susun(p, t)
        }
    }

    /** Hanya laju gambarnya yang berubah (30 ke 24 atau sebaliknya): cukup permintaannya, sesinya tidak perlu disusun ulang. */
    private fun gantiLaju(t: Konfig): Boolean {
        val k = aktif ?: return false
        if (sesi == null || k.video == null || t.video == null || !k.setara(t)) return false
        aktif = t
        susunanAktif = t
        sebelumnya = t
        ulangi()
        return true
    }

    // ---- Dua lensa berjalan bersamaan sebentar ----

    /*
     * Tidak semua HP mengizinkannya, dan tidak ada cara resmi untuk menanyakannya bagi lensa yang tidak didaftarkan sistem.
     * Jadi aplikasi mencoba, lalu mengingat hasilnya per pasangan lensa: "ya", "tidak", "belum", atau "coba" selama berjalan.
     * Bila aplikasi sampai mati di tengah percobaan, "coba" tertinggal, dan yang kedua kali dianggap "tidak".
     */
    private fun kunciTumpuk(a: Konfig, b: Konfig) =
        "tumpuk_" + pasangan(a, b)
    private fun pasangan(a: Konfig, b: Konfig) = "${minOf(a.lensa.id, b.lensa.id)}_${maxOf(a.lensa.id, b.lensa.id)}_${maxOf(a.video?.lebar ?: 0, b.video?.lebar ?: 0)}"

    private fun bolehTumpuk(t: Konfig): Boolean {
        val k = aktif ?: return false
        if (lama != null || sesi == null || sedangFoto || tahapKilat > 0 || !t.menyatu(k) || t.perekam != null || k.perekam != null) return false
        val kunci = kunciTumpuk(k, t)
        return when (buku.baca(kunci)) { "tidak" -> false; "coba2" -> kunci in dicoba; else -> true }
    }

    private fun tumpuk(p: CameraDevice, t: Konfig) {
        val k = checkNotNull(aktif)
        val kunci = kunciTumpuk(k, t)
        when (val c = buku.baca(kunci)) {
            "ya", "coba2" -> Unit
            "coba" -> if (kunci !in dicoba) buku.tulis(kunci, "coba2")
            else -> buku.tulis(kunci, "coba").also { Log.i(TAG, "Mencoba dua lensa bersamaan: $kunci ($c)") }
        }
        dicoba += kunci
        mencoba = kunci
        mesin.mulaiGanti = SystemClock.elapsedRealtime()
        val l = Lama(p, k, checkNotNull(sesi), permukaan, permukaanIntip, pembaca, pantau)
        lama = l
        pembaca = null
        permukaan = null
        perangkat = null
        idPerangkat = null
        bersihkan()
        buka(t)
        h.postDelayed({
            if (lama !== l) return@postDelayed
            // Gambar lensa baru sudah datang: HP-nya sanggup, hanya peralihannya yang tertunda
            if (mesin.adaCalon) tutupLama() else gagalTumpuk("terlalu lama", perangkat == null)
        }, 4000)
    }

    /**
     * Lensa baru sudah tampil. Kabarnya bisa terlambat dibaca, sesudah pengguna memilih lensa lain lagi. Di 7.2 kabar seperti itu menutup
     * kamera yang sedang tampil, dan videonya diam sampai 0,8 detik.
     */
    private fun selesaiTumpuk(tampil: Surface) {
        if (tampil !== permukaan) { mesin.buku.tulis("kabar lensa yang sudah ditinggalkan diabaikan"); return }
        catatTumpuk("ya")
        val l = lama
        if (l == null) mesin.buangPensiun() else if (penuh && !bolehSiaga(l.konfig)) tutupLama() else hentikanLama(l)
        lanjutkan()
    }

    /** Lensa persinggahan sudah tampil: sekarang buka tujuannya. */
    private fun lanjutkan() {
        if (!singgahDulu) return
        singgahDulu = false
        proses(segera = true)
    }

    /**
     * Lensa baru sudah tampil dari aliran kecilnya: hentikan lensa lama, baru minta gambar penuh, supaya dua aliran 4K tidak pernah
     * berjalan bersamaan.
     */
    private fun hentikanLama(l: Lama) {
        lama = null
        istirahatkan(l)
        penuhkan()
    }

    /** Satu kegagalan bisa hanya karena HP sedang sibuk. Caranya baru ditinggalkan bila dua kali berturut-turut gagal. */
    private fun gagalSekali(kunci: String) = buku.tulis(kunci, if (buku.baca(kunci) == "ragu") "tidak" else "ragu")
    private fun berhasil(kunci: String) { if (buku.baca(kunci) == "ragu") buku.tulis(kunci, "ya") }

    // ---- Lensa siaga ----

    /*
     * Membuka dan menutup kamera adalah bagian terlama dari pergantian lensa, dan selama itu lensa yang sedang merekam kehilangan
     * tujuh sampai delapan gambar per detik. Kamera yang terbuka tetapi diam hampir tidak membebani. Jadi lensa yang baru ditinggalkan
     * tidak ditutup: kembali kepadanya cukup dengan memintanya mengirim gambar lagi. Paling banyak satu lensa yang siaga.
     */
    @Volatile private var siaga: Lama? = null
    val keadaanSiaga get() = siaga?.let { "L${it.konfig.lensa.id} siaga" } ?: "tanpa lensa siaga"
    /** Susunan lensa belakang lainnya dengan pengaturan saat ini. Siaga hanya berguna bila cocok dengan salah satunya. */
    private var tetangga: List<Konfig> = emptyList()
    /** Lensa yang sedang dibuka untuk siaga. */
    private var menyediakan: Konfig? = null

    private fun kunciSiaga(a: Konfig, b: Konfig) = "siaga_" + pasangan(a, b)
    private fun bolehSiaga(k: Konfig): Boolean {
        val t = aktif ?: return false
        return tujuan != null && k.perekam == null && k.menyatu(t) && k.lensa.id != t.lensa.id && buku.baca(kunciSiaga(k, t)) != "tidak"
    }

    /**
     * Antara telefoto dan ultra-wide, lensa utama yang sedang siaga ditampilkan dulu. Membuka lensa tujuannya berarti menutup yang siaga
     * lebih dulu, dan di V60 itu dua detik lebih; selama itu zoomnya diam. Lewat lensa utama ia bergerak dalam sepertiga detik.
     */
    private fun singgah(p: CameraDevice, t: Konfig): Boolean {
        val k = aktif ?: return false
        val s = siaga?.konfig ?: return false
        if (!perluSinggah(k.lensa.peran, t.lensa.peran, s.lensa.peran)) return false
        if (!bangunkan(p, s, pengaturanSementara(setelanBaru ?: setelan, t, s))) return false
        mesin.buku.tulis("singgah di L${s.lensa.id} sebelum L${t.lensa.id}")
        singgahDulu = true
        return true
    }
    /**
     * Pengguna sudah memilih lensa ketiga sebelum yang kedua sempat tampil. Lensa pertama masih mengirim gambar, jadi yang kedua dibatalkan
     * dan tujuannya dibuka dari lensa pertama. Tanpa ini kedua kameranya ditutup dulu dan gambarnya diam satu detik lebih.
     */
    private fun batalkanDulu(p: CameraDevice, t: Konfig): Boolean {
        val l = lama?.konfig ?: return false
        if (!t.menyatu(l)) return false
        val lanjut = setelanBaru ?: setelan
        setelanBaru = pengaturanSementara(lanjut, t, l)
        if (!kembaliKeLama(p, l)) { setelanBaru = lanjut; return false }
        setelanBaru = lanjut
        mesin.buku.tulis("belum tampil, kembali ke L${l.lensa.id} sebelum L${t.lensa.id}")
        proses()
        return true
    }
    /** Pengaturan untuk lensa [k] selama tujuannya yang sebenarnya, [t], belum siap. */
    private fun pengaturanSementara(s: Setelan, t: Konfig, k: Konfig) = s.copy(zoom = maxOf(1f, s.zoom * t.zoomDasar / k.zoomDasar), fokus = null)

    /** Lensa yang sedang dibangunkan hanya persinggahan; tujuannya baru diurus setelah ia tampil. */
    private var singgahDulu = false

    /** Hentikan aliran gambar [l] tanpa menutup kameranya. */
    private fun istirahatkan(l: Lama) {
        tutupSiaga()
        siaga = l
        coba { l.sesi.stopRepeating() }
        mesin.buku.tulis("L${l.konfig.lensa.id} dihentikan")
        l.permukaan?.let(mesin::istirahatkan)
        // Di mode foto tidak ada rekaman yang perlu dijaga, jadi baterainya yang didahulukan
        val tahan = if (!bolehSiaga(l.konfig)) 1500L else if (l.konfig.video == null) 20_000L else return
        h.postDelayed({ if (siaga === l) tutupSiaga() }, tahan)
    }

    private fun tutupSiaga() {
        val l = siaga ?: return
        siaga = null
        mesin.lepasLensaSiaga()
        ditutup += l.perangkat
        mesin.buku.tulis("L${l.konfig.lensa.id} ditutup")
        tutupkan(l.perangkat, l.pembaca)
        h.postDelayed({ mesin.buangPensiun() }, 700) // jaga-jaga bila onClosed tidak datang
    }

    /** Pengaturannya sudah berubah (mode, ukuran video, penstabil): lensa siaganya tidak bisa dipakai lagi. */
    private fun rapikanSiaga(diminta: Konfig?) { siaga?.let { l -> if ((tetangga + listOfNotNull(diminta)).none { it.setara(l.konfig) }) { mesin.buku.tulis("susunan berubah, L${l.konfig.lensa.id} tidak bisa siaga"); tutupSiaga() } } }

    /**
     * Pakai lagi lensa yang siaga. Lensa yang sedang tampil tetap berjalan sampai gambarnya datang, seperti pada [tumpuk].
     * [sementara] = pengaturan bila lensa ini hanya persinggahan, lihat [singgah].
     */
    private fun bangunkan(p: CameraDevice, t: Konfig, sementara: Setelan? = null): Boolean {
        val s = siaga ?: return false
        if (!s.konfig.setara(t) || !bolehTumpuk(t)) return false
        val k = checkNotNull(aktif)
        siaga = null
        mesin.mulaiGanti = SystemClock.elapsedRealtime()
        if (s.permukaan == null || !mesin.bangunkan(s.permukaan, t.tahan)) {
            Log.w(TAG, "Lensa siaga ${t.lensa.id} tidak bisa dibangunkan")
            siaga = s
            tutupSiaga()
            return false
        }
        mencoba = kunciTumpuk(k, t).also { dicoba += it }
        val l = Lama(p, k, checkNotNull(sesi), permukaan, permukaanIntip, pembaca, pantau)
        lama = l
        pembaca = null
        bersihkan()
        pakai(s)
        mulaiCocok(t)
        aktif = t
        susunanAktif = t
        if (sementara != null) setelan = sementara else { setelanBaru?.let { setelan = it }; setelanBaru = null }
        ulangi()
        h.postDelayed({
            if (lama !== l || mesin.adaCalon) { berhasil(kunciSiaga(k, t)); return@postDelayed }
            Log.w(TAG, "Lensa siaga ${t.lensa.id} tidak mengirim gambar, dibuka ulang")
            mesin.buku.tulis("L${t.lensa.id} siaga tidak menyahut")
            gagalSekali(kunciSiaga(k, t))
            if (kembaliKeLama(s.perangkat, l.konfig, false)) proses()
        }, 1500)
        h.postDelayed({ if (lama === l) { tutupLama(); lanjutkan() } }, 4000)
        return true
    }

    private fun pakai(l: Lama) {
        perangkat = l.perangkat
        idPerangkat = l.konfig.lensa.id
        sesi = l.sesi
        permukaan = l.permukaan
        permukaanIntip = l.kecil
        penuh = l.kecil == null
        pembaca = l.pembaca
        pantau = l.pantau
    }

    /** Jalankan aliran kecil lensa siaga sebentar, supaya sensor dan pajanannya sudah siap. Gambarnya dibuang. */
    private fun hangatkan(l: Lama, lamanya: Long) {
        coba {
            val b = l.perangkat.createCaptureRequest(acuan(l.konfig))
            b.addTarget(l.kecil ?: l.permukaan ?: return@coba)
            isi(b, l.konfig, false)
            l.sesi.setRepeatingRequest(b.build(), l.pantau, h)
        }
        h.postDelayed({ if (siaga === l) coba { l.sesi.stopRepeating() } }, lamanya)
    }

    /** Jari menyentuh tombol lensa [l]; tombolnya sendiri baru bekerja saat jari diangkat, dan sementara itu lensanya sudah boleh menyala. */
    fun hampirDipilih(l: Lensa) = h.post {
        val s = siaga ?: return@post
        val k = aktif ?: return@post
        if (lama == null && (s.konfig.lensa.id == l.id || perluSinggah(k.lensa.peran, l.peran, s.konfig.lensa.peran))) hangatkan(s, 600)
    }

    /**
     * Buka lensa berikutnya sebelum dibutuhkan. Pembukaan pertama adalah yang terberat: di V60 perekamnya ikut tertahan 0,8 detik,
     * jadi ini hanya dipanggil di luar rekaman.
     */
    fun sediakan(boleh: () -> Boolean) = h.post { h.removeCallbacksAndMessages(SEDIAKAN); sediakanKini(boleh, 10) }

    private fun sediakanKini(boleh: () -> Boolean, sisa: Int) {
        val k = aktif
        if (tujuan == null || menyediakan != null || siaga != null || !boleh()) return
        if (k == null || sibuk || lama != null || sesi == null || k != tujuan || !mesin.pajananSiap || !mesin.sudahPenuh) { // kameranya belum mapan
            if (sisa > 0) h.postDelayed({ sediakanKini(boleh, sisa - 1) }, SEDIAKAN, 400)
            return
        }
        if (k.video == null || k.lensa.depan || k.perekam != null) return
        val peran = if (k.lensa.peran == Peran.UTAMA) Peran.TELE else Peran.UTAMA
        val t = tetangga.firstOrNull { it.lensa.peran == peran } ?: return
        // Hanya pasangan yang sudah terbukti bisa terbuka bersamaan
        if (buku.baca(kunciTumpuk(k, t)) != "ya" || !bolehSiaga(t)) return
        menyediakan = t
        fun gagal(c: CameraDevice?, alasan: String) {
            if (menyediakan !== t) return
            Log.w(TAG, "Lensa ${t.lensa.id} tidak bisa disiagakan: $alasan")
            gagalSekali(kunciSiaga(k, t))
            menyediakan = null
            c?.let { ditutup += it; tutupkan(it) }
            mesin.lepasLensaSiaga()
            h.postDelayed({ mesin.buangPensiun() }, 700)
            proses()
        }
        bukakan(t.lensa.id, object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) {
                    if (menyediakan !== t || tujuan == null) { if (menyediakan === t) menyediakan = null; ditutup += c; tutupkan(c); return }
                    try { susunSiaga(c, t, k) { gagal(c, it) } } catch (e: Exception) { gagal(c, e.message ?: "ditolak") }
                }
                override fun onDisconnected(c: CameraDevice) { if (menyediakan === t) gagal(c, "diputus sistem") else putus(c, t, null) }
                override fun onError(c: CameraDevice, kode: Int) { if (menyediakan === t) gagal(c, "galat $kode") else putus(c, t, kode) }
                override fun onClosed(c: CameraDevice) = tertutup(c, t)
        }) { e -> gagal(null, e.message ?: "ditolak") }
        h.postDelayed({ if (menyediakan === t) { menyediakan = null; proses() } }, 4000)
    }

    private fun susunSiaga(c: CameraDevice, t: Konfig, k: Konfig, gagal: (String) -> Unit) {
        val ukuran = ukuranAliran(t)
        val (s, intip) = mesin.masukanSiaga(ukuran.width, ukuran.height, t.zoomDasar, t.lensa.id, t.lensa.peran == Peran.UTAMA,
            (if (t.lensa.peran == Peran.UTAMA) null else catatan(t.lensa.id, gelapMasuk)) ?: Koreksi.NETRAL, pandangan(t), t.tahan, jenisAliran(t), ukuranKecil(t, ukuran))
        val p = Pantau(t.lensa.id)
        val awal = c.createCaptureRequest(acuan(t)).also { it.addTarget(intip ?: s); isi(it, t, false) }
        c.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, keluaran(t, s, intip), eksekutor, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(x: CameraCaptureSession) {
                if (menyediakan !== t || tujuan == null) { if (menyediakan === t) menyediakan = null; ditutup += c; mesin.lepasLensaSiaga(); tutupkan(c); return }
                menyediakan = null
                val l = Lama(c, t, x, s, intip, null, p)
                siaga = l
                Log.i(TAG, "Lensa ${t.lensa.id} siaga di samping ${k.lensa.id}")
                rapikanSiaga(tujuan)
                if (siaga === l) hangatkan(l, 600)
                proses()
            }
            override fun onConfigureFailed(x: CameraCaptureSession) = gagal("susunan ditolak")
        }).apply { sessionParameters = awal.build() })
    }

    /** Sistem mengambil lensa yang siaga; lensa yang sedang tampil tidak terganggu. */
    private fun putusSiaga(c: CameraDevice): Boolean {
        val l = siaga?.takeIf { it.perangkat === c } ?: return false
        Log.w(TAG, "Lensa siaga ${l.konfig.lensa.id} ditutup sistem")
        tutupSiaga()
        return true
    }

    private fun catatTumpuk(hasil: String) {
        mencoba?.let { if (buku.baca(it) != "ya" || hasil == "tidak") buku.tulis(it, hasil) }
        mencoba = null
    }

    /** Ganti aliran kecil ke aliran yang sebenarnya, tanpa menyusun ulang sesinya. */
    private fun penuhkan() {
        if (penuh) return
        penuh = true
        mesin.mintaPenuh()
        ulangi()
        val t = aktif ?: return
        val s = sesi
        h.postDelayed({
            if (aktif !== t || sesi !== s) return@postDelayed
            if (mesin.sudahPenuh) { berhasil(kunciIntip(t.lensa)); return@postDelayed }
            Log.w(TAG, "Lensa ${t.lensa.id} tidak mengirim gambar penuh setelah aliran kecil, disusun ulang")
            mesin.buku.tulis("L${t.lensa.id} gambar penuhnya tidak datang, disusun ulang")
            gagalSekali(kunciIntip(t.lensa))
            aktif = null
            proses()
        }, 2500)
    }

    // Dulu aliran kecil dimatikan bila lensanya kehilangan banyak gambar. Catatan dari V60 menunjukkan yang hilang sama saja
    // tanpanya, sedangkan pergantian lensanya jadi jauh lebih berat. Kuncinya diganti supaya keputusan lama itu terlupakan.
    private fun kunciIntip(l: Lensa) = "intip2_${l.id}"

    private fun tutupLama() {
        val l = lama ?: return
        penuhkan()
        lama = null
        catatTumpuk("belum") // ditinggalkan sebelum jelas berhasil atau tidak
        ditutup += l.perangkat
        coba { l.sesi.stopRepeating() }
        mesin.buku.tulis("L${l.konfig.lensa.id} ditutup")
        tutupkan(l.perangkat, l.pembaca)
        h.postDelayed({ mesin.buangPensiun() }, 700) // jaga-jaga bila onClosed tidak datang
    }

    /** HP menolak dua lensa sekaligus: tutup yang lama, lalu buka yang baru seperti biasa. Gambar terakhirnya tetap tampil. */
    private fun gagalTumpuk(alasan: String, masihMembuka: Boolean = false) {
        Log.w(TAG, "Dua lensa bersamaan gagal ($alasan), kembali berurutan")
        catatTumpuk("tidak")
        tutupLama()
        if (masihMembuka) return // lensa barunya menunggu yang lama ditutup
        val p = perangkat
        aktif = null
        susunanAktif = null
        if (p != null) tutupPerangkat(p) else { sibuk = false; proses() }
    }

    /** Pengguna berbalik ke lensa lama sebelum yang baru tampil: kameranya masih berjalan, jadi langsung dipakai lagi. */
    private fun kembaliKeLama(p: CameraDevice, t: Konfig, simpan: Boolean = true): Boolean {
        val l = lama ?: return false
        if (!l.konfig.setara(t) || !mesin.batalkanBaru(l.konfig.lensa.id, tanpaTunggu)) return false
        lama = null
        singgahDulu = false
        catatTumpuk("belum")
        // Lensa yang batal dipakai ikut disiagakan bila sudah tersusun
        val batal = if (simpan) aktif?.let { k -> sesi?.let { Lama(p, k, it, permukaan, permukaanIntip, pembaca, pantau) } } else null
        if (batal != null) pembaca = null
        bersihkan()
        if (batal == null) {
            ditutup += p
            tutupkan(p)
            h.postDelayed({ mesin.buangPensiun() }, 700)
        }
        pakai(l)
        penuh = true
        aktif = t
        susunanAktif = t
        sebelumnya = t
        menungguCocok = false
        setelanBaru?.let { setelan = it }
        setelanBaru = null
        ulangi()
        batal?.let(::istirahatkan)
        return true
    }

    @SuppressLint("MissingPermission")
    private fun buka(t: Konfig) {
        tutupSiaga()
        sibuk = true
        bukakan(t.lensa.id, object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) {
                    mesin.buku.tulis("L${t.lensa.id} terbuka")
                    perangkat = c
                    idPerangkat = t.lensa.id
                    sibuk = false
                    proses()
                }
                override fun onDisconnected(c: CameraDevice) = putus(c, t, null)
                override fun onError(c: CameraDevice, kode: Int) = putus(c, t, kode)
                override fun onClosed(c: CameraDevice) = tertutup(c, t)
        }) { e ->
            Log.w(TAG, "Membuka ${t.lensa.id}", e)
            sibuk = false
            if (lama != null) { gagalTumpuk(e.message ?: "ditolak"); return@bukakan }
            tujuan = null
            dengar.kameraGagal(t.lensa, "Lensa ditolak sistem", false)
        }
    }

    /** Kamera terputus di luar kehendak aplikasi. [kode] null = dipakai aplikasi lain. */
    private fun putus(c: CameraDevice, t: Konfig, kode: Int?) {
        if (c in ditutup) { tutupkan(c); return }
        if (putusSiaga(c)) return
        val pesan = if (kode == null || kode == CameraDevice.StateCallback.ERROR_CAMERA_IN_USE || kode == CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE) "Kamera dipakai aplikasi lain" else "Lensa tidak merespons"
        val l = lama
        if (l != null && l.perangkat === c) {
            // Sistem menutup lensa lama karena yang baru dibuka; yang baru tetap diteruskan
            Log.w(TAG, "Lensa ${l.konfig.lensa.id} ditutup sistem saat lensa lain dibuka")
            catatTumpuk("tidak")
            tutupLama()
            return
        }
        if (l != null) { perangkat = null; idPerangkat = null; bersihkan(); tutupkan(c); gagalTumpuk(pesan); return }
        if (perangkat != null && perangkat !== c) { tutupkan(c); return } // sudah tidak dipakai
        bersihkan()
        perangkat = null
        idPerangkat = null
        sibuk = false
        tutupkan(c)
        tujuan = null
        tutupSiaga()
        dengar.kameraGagal(t.lensa, pesan, kode != CameraDevice.StateCallback.ERROR_CAMERA_DISABLED)
    }

    private fun tertutup(c: CameraDevice, t: Konfig) {
        mesin.buku.tulis("L${t.lensa.id} selesai ditutup")
        if (perangkat === c) lupakan() else mesin.buangPensiun()
    }

    private fun tutupPerangkat(c: CameraDevice) {
        sibuk = true // selesai di onClosed
        bersihkan()
        tutupkan(c)
        h.postDelayed({ if (perangkat === c) lupakan() }, 4000) // jaga-jaga bila onClosed tidak datang
    }

    private fun lupakan() {
        perangkat = null
        idPerangkat = null
        sibuk = false
        proses()
    }

    private fun bersihkan() {
        sesi = null
        aktif = null
        susunanAktif = null
        templat = null
        permukaanIntip = null
        penuh = true
        titik = null
        singgahDulu = false
        kunci = false
        menungguFokus = false
        sesudahKilat = null
        tahapKilat = 0
        pembaca?.close()
        pembaca = null
        if (sedangFoto) { sedangFoto = false; dengar.fotoGagal() }
    }

    private fun ukuranAliran(t: Konfig) = t.aliran?.let { Size(it.lebar, it.tinggi) } ?: t.video?.let { Size(it.lebar, it.tinggi) } ?: t.lensa.pratinjau
    private fun pandangan(t: Konfig) = Pandangan(t.lensa.tanPanjang, t.lensa.tanPendek, arahBaca(t.lensa.sudutSensor, t.lensa.depan), t.lensa.depan, t.lensa.jamNyata,
        matriksSensor(t.lensa.sudutSensor, t.lensa.depan))

    /**
     * Dua aliran 4K sekaligus terlalu berat: kamera melewatkan sebagian besar gambarnya. Jadi selama lensa lama masih berjalan, lensa
     * berikutnya menyesuaikan terang dan letaknya dulu lewat aliran kecil, baru pindah ke 4K saat akan tampil. Lensa pertama juga
     * mendapatkannya, karena ia akan dibangunkan dengan cara yang sama setelah siaga.
     */
    private fun ukuranKecil(t: Konfig, ukuran: Size): Size? =
        if (t.video != null && !t.lensa.depan && t.perekam == null && t.tahan > 1 && ukuran.width >= BERAT && curigaIntip != t && buku.baca(kunciIntip(t.lensa)) != "tidak") t.lensa.ukuranIntip(ukuran, t.video.fps) else null

    private fun keluaran(t: Konfig, s: Surface, intip: Surface?): ArrayList<OutputConfiguration> {
        val keluaran = arrayListOf(OutputConfiguration(s).apply {
            // Penstabil butuh saat pajanan yang sebenarnya, bukan waktu tayang yang sudah dirapikan sistem
            if (Build.VERSION.SDK_INT >= 33) timestampBase = OutputConfiguration.TIMESTAMP_BASE_SENSOR
            if (Build.VERSION.SDK_INT >= 34) isReadoutTimestampEnabled = false
            if (Build.VERSION.SDK_INT >= 33 && t.guna == 2 && t.lensa.gunaRekam) streamUseCase = CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_VIDEO_RECORD.toLong()
        })
        intip?.let { keluaran += OutputConfiguration(it).apply {
            if (Build.VERSION.SDK_INT >= 33) timestampBase = OutputConfiguration.TIMESTAMP_BASE_SENSOR
            if (Build.VERSION.SDK_INT >= 34) isReadoutTimestampEnabled = false
        } }
        return keluaran
    }

    /** Lensa berganti ke [t]: siapkan penyamaan warnanya. Mengembalikan koreksi yang diingat untuk cahaya ini. */
    private fun mulaiCocok(t: Konfig): Koreksi? {
        val menyatu = t.menyatu(sebelumnya)
        // Pajanan lensa lama menunjukkan seberapa gelap adegannya, dihitung menurut lensa utama
        val asal = sebelumnya?.lensa
        if (asal?.peran == Peran.UTAMA) { if (pajananOtomatis()) gelapMasuk = pantauan.gelap }
        else if (asal?.depan == false) gelapMasuk += bedaCahaya
        bedaCahaya = 0f
        evKirim.remove(t.lensa.id) // langsung sesuai cahaya sekarang, tidak menyusul perlahan
        dariUtama = menyatu && asal?.peran == Peran.UTAMA
        menungguCocok = menyatu
        saatCocok = null
        if (menyatu) h.postDelayed({ if (aktif === t) menungguCocok = false }, 5000)
        sebelumnya = t
        return if (t.lensa.peran == Peran.UTAMA || t.lensa.depan) null else catatan(t.lensa.id, gelapMasuk)
    }

    private fun susun(c: CameraDevice, t: Konfig) {
        sibuk = true
        bersihkan()
        setelanBaru?.let { setelan = it }
        setelanBaru = null
        try {
            val ukuran = ukuranAliran(t)
            val menyatu = t.menyatu(sebelumnya)
            val ingat = mulaiCocok(t)
            val (s, intip) = mesin.masukan(ukuran.width, ukuran.height, t.zoomDasar, menyatu, t.lensa.id, t.lensa.peran == Peran.UTAMA, ingat ?: Koreksi.NETRAL,
                pandangan(t), t.tahan, jenisAliran(t), lama != null, ukuranKecil(t, ukuran))
            permukaan = s
            permukaanIntip = intip
            penuh = intip == null || lama == null
            val keluaran = keluaran(t, s, intip)
            t.perekam?.let { keluaran += OutputConfiguration(it) }
            if (t.video == null) {
                val r = ImageReader.newInstance(t.lensa.foto.width, t.lensa.foto.height, ImageFormat.JPEG, 2)
                r.setOnImageAvailableListener({ terimaFoto(it) }, h)
                pembaca = r
                keluaran += OutputConfiguration(r.surface)
            }
            pantau = Pantau(t.lensa.id)
            val awal = pembangun(acuan(t), t, c)
            val susunan = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, keluaran, eksekutor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(x: CameraCaptureSession) {
                        sibuk = false
                        terlambat = 0
                        if (perangkat !== c) return
                        mesin.buku.tulis("L${t.lensa.id} tersusun")
                        if (curigaIntip == t) { Log.w(TAG, "Lensa ${t.lensa.id} menolak aliran kecil"); buku.tulis(kunciIntip(t.lensa), "tidak") }
                        curigaIntip = null
                        sesi = x
                        aktif = t
                        susunanAktif = t
                        ulangi()
                        proses()
                    }
                    override fun onConfigureFailed(x: CameraCaptureSession) {
                        sibuk = false
                        if (perangkat !== c) return
                        if (tanpaIntip(t)) { susun(c, t); return }
                        if (lama != null) { gagalTumpuk("susunan ditolak"); return }
                        tujuan = null
                        if (t.aliran != null || t.tahan > 0) dengar.aliranDitolak(t.lensa) else dengar.kameraGagal(t.lensa, "Lensa menolak pengaturan ini", false)
                    }
                })
            awal?.let { susunan.sessionParameters = it.build() }
            c.createCaptureSession(susunan)
        } catch (e: MesinGambar.Terlambat) {
            // Bukan lensanya yang menolak; utas GPU sedang sibuk. Coba lagi sebentar lagi dengan susunan yang sama.
            Log.w(TAG, "GPU belum siap, menyusun lagi")
            sibuk = false
            if (++terlambat > 3) { terlambat = 0; tujuan = null; dengar.kameraGagal(t.lensa, "HP sedang sibuk", true) }
            else h.postDelayed({ proses() }, 150)
        } catch (e: Exception) {
            Log.w(TAG, "Menyusun sesi ${t.lensa.id}", e)
            sibuk = false
            if (perangkat === c && tanpaIntip(t)) { susun(c, t); return }
            if (lama != null) { gagalTumpuk(e.message ?: "susunan ditolak"); return }
            tujuan = null
            if (t.aliran != null || t.tahan > 0) dengar.aliranDitolak(t.lensa) else dengar.kameraGagal(t.lensa, "Lensa menolak pengaturan ini", false)
        }
    }

    /** Susunan yang ditolak dicoba lagi tanpa aliran kecil. Baru bila itu berhasil, terbukti aliran kecilnya yang tidak disukai lensa ini. */
    private var curigaIntip: Konfig? = null
    private fun tanpaIntip(t: Konfig): Boolean {
        if (permukaanIntip == null) { curigaIntip = null; return false }
        curigaIntip = t
        return true
    }

    // ---- Permintaan ----

    /** Susunan permintaan bawaan HP yang menjadi titik awal; sebagian HP memilih jalur pengolahannya dari sini. */
    private fun acuan(k: Konfig) = if (k.video == null || k.redam.pratinjau) CameraDevice.TEMPLATE_PREVIEW else CameraDevice.TEMPLATE_RECORD

    private fun jenisAliran(k: Konfig) = when {
        k.guna > 0 && !k.redam.pratinjau -> JenisAliran.VIDEO
        else -> JenisAliran.LAYAR
    }

    /**
     * Penstabil bawaan dimatikan karena goyangannya sudah dilawan aplikasi, dan di chip Snapdragon ia memakai campuran gambar sebelumnya.
     * Permintaan video bisa menyalakannya sendiri bila tidak disebut. Sakelar chip yang tidak dikenal HP dilewati.
     */
    private fun matikanPengolah(b: CaptureRequest.Builder, k: Konfig) {
        val l = k.lensa
        bawaan.getOrPut(l.id) {
            fun angka(nama: String) = try { b.get(CaptureRequest.Key(nama, Int::class.javaObjectType)) } catch (_: RuntimeException) { null }
            "penstabil ${b.get(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE)}, peredam ${b.get(CaptureRequest.NOISE_REDUCTION_MODE)}, " + SAKELAR_CAMPUR.joinToString(", ") { "${it.substringAfterLast('.')} ${angka(it) ?: "-"}" }
        }
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        SAKELAR_CAMPUR.forEach { nolkan(b, it) }
    }
    /** Nilai bawaan tiap lensa sebelum diubah, untuk catatan. */
    val bawaan = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Matikan sakelar chip [nama]. Jenis nilainya tidak disebut sistem, jadi dicoba; hasilnya diingat. False bila HP tidak mengenalnya. */
    private fun nolkan(b: CaptureRequest.Builder, nama: String): Boolean {
        val tahu = jenisSakelar[nama]
        if (tahu == -1) return false
        for (j in tahu?.let { it..it } ?: 0..3) try {
            when (j) {
                0 -> b.set(CaptureRequest.Key(nama, Int::class.javaObjectType), 0)
                1 -> b.set(CaptureRequest.Key(nama, Byte::class.javaObjectType), 0.toByte())
                2 -> b.set(CaptureRequest.Key(nama, Float::class.javaObjectType), 0f)
                else -> b.set(CaptureRequest.Key(nama, Long::class.javaObjectType), 0L)
            }
            jenisSakelar[nama] = j
            return true
        } catch (_: RuntimeException) { }
        jenisSakelar[nama] = -1
        return false
    }
    private val jenisSakelar = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** Sakelar yang dikenal HP ini, untuk catatan. */
    val sakelarDikenal get() = jenisSakelar.filterValues { it >= 0 }.keys.map { it.substringAfterLast('.') }.sorted()

    private fun ulangi() {
        val s = sesi ?: return
        val k = aktif ?: return
        coba {
            val b = pembangun(acuan(k)) ?: return@coba
            s.setRepeatingRequest(b.build(), pantau, h)
        }
    }

    private fun pembangun(jenis: Int, k: Konfig? = aktif, c: CameraDevice? = perangkat): CaptureRequest.Builder? {
        val konfig = k ?: return null
        val b = c?.createCaptureRequest(jenis) ?: return null
        val foto = jenis == CameraDevice.TEMPLATE_STILL_CAPTURE
        if (foto) pembaca?.let { b.addTarget(it.surface) } else { (if (penuh) permukaan else permukaanIntip)?.let { b.addTarget(it) }; konfig.perekam?.let { b.addTarget(it) } }
        isi(b, konfig, foto)
        return b
    }

    /** Zoom yang diminta dari kamera, lihat [zoomKamera]. Potongan yang tajam di tempat redup hanya berbintik, dan bintiknya muncul mendadak. */
    private fun zoomUntuk(k: Konfig, s: Setelan): Float {
        val untuk = k.lensa.id to s.zoom
        if (untuk != longgarUntuk) {
            longgarUntuk = untuk
            // Ultrawide hanya dipakai di bawah 1x atau sebagai persinggahan; zoom persinggahannya milik lensa lain dan tidak perlu dikejar kameranya
            longgar = if (k.video == null) LONGGAR else if (k.lensa.peran == Peran.ULTRA) LONGGAR_ULTRA else LONGGAR_VIDEO
        }
        return zoomKamera(s.zoom, mesin.tampilKini / k.zoomDasar, longgar)
    }

    private fun isi(b: CaptureRequest.Builder, k: Konfig, foto: Boolean) {
        val l = k.lensa
        val s = setelan
        val daerah = titik?.takeIf { k === aktif }?.let { arrayOf(it) }
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        val z = if (k !== aktif) 1f else if (foto) s.zoom else zoomUntuk(k, s)
        if (!foto && k === aktif) {
            if (kotlin.math.abs(z / zoomKirim - 1f) > 0.1f) mesin.buku.tulis("kamera diminta memotong ${"%.1f".format(java.util.Locale.ROOT, z)}x")
            zoomKirim = z
            val akhir = zoomKameraAkhir(s.zoom, longgar)
            mesin.zoomTunggu = if (z < akhir * 0.998f) akhir * SELA_ZOOM * k.zoomDasar else Float.MAX_VALUE
        }
        b.set(CaptureRequest.CONTROL_ZOOM_RATIO, z.coerceIn(l.rentangZoom.lower, l.rentangZoom.upper))
        // OIS menggeser lensa tanpa memberi tahu, sehingga goyangan yang sudah dilawannya akan dilawan dua kali
        if (l.adaOis) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            if (k.stabil == Stabil.MATI) CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        if (s.wb in l.modeWb) b.set(CaptureRequest.CONTROL_AWB_MODE, s.wb)

        k.video?.let { v ->
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, l.rentangUntuk(v.fps))
        }

        // Pajanan
        if (l.manual && (s.iso != null || s.rana != null)) {
            val iso = (s.iso ?: pantauan.iso).coerceIn(l.rentangIso.lower, l.rentangIso.upper)
            var rana = (s.rana ?: pantauan.rana).coerceIn(l.rentangRana.lower, l.rentangRana.upper)
            var isoPakai = iso
            if (k.video != null) rana = minOf(rana, 1_000_000_000L / k.video.fps)
            else if (!foto) pajananPratinjau(rana, iso, l.rentangIso.upper).let { rana = it.first; isoPakai = it.second }
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, isoPakai)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, rana)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(rana, 1_000_000_000L / (k.video?.fps ?: 30)))
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            // Yang sedang tampil hanya diubah perlahan oleh ikutiEv; yang lain langsung disiapkan sesuai cahayanya
            val tambah = if (k === aktif && !foto) evKirim.getOrPut(l.id) { evTuju(k) } else evTuju(k).also { if (!foto) evKirim[l.id] = it }
            if (k === aktif && !foto) tambahanEv = tambah
            val langkah = if (l.langkahEv > 0f) (tambah / l.langkahEv).roundToInt() else 0
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, (s.ev + langkah).coerceIn(l.rentangEv.lower, l.rentangEv.upper))
            b.set(CaptureRequest.CONTROL_AE_LOCK, kunci)
            if (daerah != null && l.titikPajanan > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, daerah)
        }
        b.set(CaptureRequest.FLASH_MODE, if (s.senter && l.adaKilat) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)

        // Fokus
        val f = s.fokus
        if (f != null && l.dioptriMaks > 0f && l.manual) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, f.coerceIn(0f, l.dioptriMaks))
        } else if (daerah != null && l.bisaFokus && l.titikFokus > 0) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AF_REGIONS, daerah)
        } else {
            val terus = if (k.video != null) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            if (k.video != null && diatur(k) && fokusSinema.sekaliJalan && l.bisaFokus) b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            else if (terus in l.modeFokus) b.set(CaptureRequest.CONTROL_AF_MODE, terus)
            // Tanpa petunjuk, lensanya kadang memilih lemari di belakang objeknya, dan buram seperti itu tidak bisa dibetulkan lagi
            val objek = if (k.video != null && !foto) daerahTetap(k) else null
            if (objek != null) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(objek))
            if (k.video != null && !foto) bidikKirim[l.id] = objek
        }

        if (k.video != null && k.redam != CaraRedam.LAMA) matikanPengolah(b, k)
        if (!foto && tanpaRedam(k)) {
            l.tanpaRedam?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
            if (CaptureRequest.EDGE_MODE_OFF in l.modeTepi) b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
        }
        if (k.ringan && !foto) {
            listOf(CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL, CaptureRequest.NOISE_REDUCTION_MODE_OFF).firstOrNull { it in l.modeDerau }?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
            if (CaptureRequest.EDGE_MODE_OFF in l.modeTepi) b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
        }
        if (foto) {
            if (CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY in l.modeDerau) b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
            if (CaptureRequest.EDGE_MODE_HIGH_QUALITY in l.modeTepi) b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
        }
    }

    // ---- Fokus lensa mengikuti objek Sinematik ----

    /** Daerah fokus yang terakhir diminta tiap lensa. */
    private val bidikKirim = HashMap<String, MeteringRectangle?>()
    private var bidikNanti = 0L

    /** Petak objek Sinematik pada sensor lensa [k], null bila objeknya belum dikenal atau lensanya tidak bisa diberi petunjuk. */
    private fun daerahObjek(k: Konfig): MeteringRectangle? {
        val l = k.lensa
        if (!l.bisaFokus || l.titikFokus <= 0) return null
        val (x, y) = mesin.arahObjek(l.id, l.peran == Peran.TELE) ?: return null
        val ukuran = ukuranAliran(k)
        val rasio = ukuran.height.toFloat() / ukuran.width
        val z = if (k === aktif) zoomKirim else 1f
        val luasY = (if (l.tanPanjang * rasio > l.tanPendek * 1.01f) l.tanPendek / rasio else l.tanPanjang) / z
        val (u, v) = titikArah(x, y, luasY * rasio, luasY)
        val (sx, sy) = titikSensor(u, v, l.sudutSensor, l.depan, rasio, rasio, l.sensor.height().toFloat() / l.sensor.width())
        val sisi = (minOf(l.sensor.width(), l.sensor.height()) * 0.2f * (if (diatur(k)) fokusSinema.sempit else 1f)).roundToInt()
        return MeteringRectangle((sx * l.sensor.width() - sisi / 2f).roundToInt().coerceIn(0, l.sensor.width() - sisi),
            (sy * l.sensor.height() - sisi / 2f).roundToInt().coerceIn(0, l.sensor.height() - sisi), sisi, sisi, MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    private fun jauh(a: MeteringRectangle, b: MeteringRectangle) = a.width != b.width || maxOf(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y)) >= a.width * 0.5f

    /**
     * [daerahObjek], tetapi yang terakhir dipakai lagi selama bedanya kecil. Permintaan ke kamera diperbarui karena banyak hal lain, misalnya
     * terangnya, dan setiap daerah yang berubah bisa membuat lensanya mencari fokus lagi.
     */
    private fun daerahTetap(k: Konfig): MeteringRectangle? {
        val lalu = bidikKirim[k.lensa.id]
        if (lalu != null && diatur(k) && fokusSinema.sekaliJalan) return lalu
        val baru = daerahObjek(k) ?: return null
        return if (lalu != null && !jauh(baru, lalu)) lalu else baru
    }

    private val fokusSinema = PengaturFokus { mesin.buku.tulis(it) }
    private fun diatur(k: Konfig) = k === aktif && sesi === sesiFokus
    /** Sesi yang sedang diatur [fokusSinema]; lensa lain mulai dari awal. */
    private var sesiFokus: CameraCaptureSession? = null
    private var zoomLalu = 0f
    private var zoomSejak = 0L
    private var tajamCatat = 0L

    /** Tahan, cari, atau jalankan lagi fokusnya menurut [PengaturFokus]. */
    private fun aturFokus(k: Konfig, af: Int, kini: Long) {
        if (sesi !== sesiFokus) {
            val sekali = fokusSinema.sekaliJalan
            sesiFokus = sesi
            fokusSinema.ulang()
            if (sekali) ulangi()
            return
        }
        val z = mesin.tampilKini
        if (kotlin.math.abs(z / zoomLalu - 1f) > 0.01f) { zoomLalu = z; zoomSejak = kini }
        val p = mesin.pengenalSinema?.takeIf { k.lensa.bisaFokus && k.lensa.titikFokus > 0 }
        if (p == null) { if (fokusSinema.sekaliJalan) { fokusSinema.ulang(); ulangi() }; return }
        val o = p.keadaan
        val t = p.tajam
        when (fokusSinema.lapor(kini, af, o.objek, t.objek, t.latar, t.nomor, kini - zoomSejak > 600, o.asing, kini - lensaSejak)) {
            PengaturFokus.Perintah.TIDAK -> {}
            PengaturFokus.Perintah.TAHAN -> ulangi()
            PengaturFokus.Perintah.CARI -> { bidikKirim.remove(k.lensa.id); ulangi(); mulaiCari(k) }
            PengaturFokus.Perintah.TERUS -> { bidikKirim.remove(k.lensa.id); ulangi() }
        }
        if (kini - tajamCatat > 4000) { tajamCatat = kini; mesin.buku.tulis(fokusSinema.ringkas(kini)) }
    }

    private fun mulaiCari(k: Konfig) {
        val s = sesi ?: return
        coba {
            val b = pembangun(acuan(k)) ?: return@coba
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            s.capture(b.build(), pantau, h)
        }
    }

    private var fokusLalu = ""
    private var dioptriLalu = 0f
    private var dioptriCatat = 0L
    private var dioptriLensa = ""
    /** Letak lensanya saat terakhir bergeser (dpt), dan kapan. */
    private var lensaDiam = 0f
    private var lensaSejak = 0L
    private var fokusCatat = 0L

    /** Perbarui petunjuk fokusnya bila objeknya sudah berpindah, dan catat apa yang dilakukan lensanya. */
    private fun pantauFokus(lensa: String, hasil: TotalCaptureResult) {
        val k = aktif ?: return
        if (k.video == null || k.lensa.id != lensa) return
        val kini = SystemClock.elapsedRealtime()
        val af = hasil.get(CaptureResult.CONTROL_AF_STATE) ?: 0
        val keadaan = when (af) {
            CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN, CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> "mencari"
            CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED, CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> "tajam"
            CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> "tidak menemukan"
            else -> "diam"
        }
        if ("$lensa $keadaan" != fokusLalu && kini - fokusCatat > 150) {
            fokusLalu = "$lensa $keadaan"
            fokusCatat = kini
            mesin.buku.tulis("fokus L$lensa $keadaan, ${"%.2f".format(java.util.Locale.ROOT, hasil.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f)} dpt" +
                (bidikKirim[lensa]?.let { ", bidik ${(it.x + it.width / 2) * 100 / k.lensa.sensor.width()} ${(it.y + it.height / 2) * 100 / k.lensa.sensor.height()}" } ?: ""))
        }
        // Lensa yang berpindah sendiri hanya terlihat di sini: keadaan yang dilaporkan kameranya bisa tetap "terkunci"
        hasil.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { d ->
            if (kotlin.math.abs(d - lensaDiam) > 0.03f) { lensaDiam = d; lensaSejak = kini }
            if (kotlin.math.abs(d - dioptriLalu) > 0.08f && kini - dioptriCatat > 100) {
                if (dioptriLensa == lensa) mesin.buku.tulis("lensa L$lensa bergeser ${"%.2f > %.2f".format(java.util.Locale.ROOT, dioptriLalu, d)} dpt, keadaan $af cara ${hasil.get(CaptureResult.CONTROL_AF_MODE)}")
                dioptriLalu = d; dioptriCatat = kini; dioptriLensa = lensa
            }
        }
        // Pengguna memilih titiknya sendiri, atau mengatur jaraknya; itu menggantikan yang diatur otomatis
        if (titik != null || setelan.fokus != null) { if (fokusSinema.sekaliJalan) fokusSinema.ulang(); return }
        aturFokus(k, af, kini)
        if (kini < bidikNanti || fokusSinema.sekaliJalan) return
        bidikNanti = kini + 250
        val baru = daerahObjek(k)
        val lalu = bidikKirim[lensa]
        if (baru == null && lalu == null) return
        // Setiap perubahan bisa membuat lensanya mencari lagi, jadi yang kecil diabaikan
        if (baru != null && lalu != null && !jauh(baru, lalu)) return
        bidikNanti = kini + 700
        ulangi()
    }

    // ---- Foto ----

    /** Kilat pengukur menyala dulu supaya pencahayaan foto pas. */
    private fun ukurKilat(lanjut: () -> Unit) {
        val s = sesi ?: return
        tahapKilat = 1
        bingkaiKilat = 0
        sesudahKilat = lanjut
        coba {
            val b = pembangun(CameraDevice.TEMPLATE_PREVIEW) ?: return@coba
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
            s.setRepeatingRequest(b.build(), pantau, h)
            b.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
            s.capture(b.build(), pantau, h)
        }
        h.postDelayed({ if (sesudahKilat === lanjut) selesaiKilat() }, 2500)
    }

    private fun selesaiKilat() {
        val lanjut = sesudahKilat ?: return
        sesudahKilat = null
        tahapKilat = 0
        lanjut()
    }

    private fun jepret(putaran: Int, kilat: Boolean) {
        val s = sesi
        if (s == null) { sedangFoto = false; dengar.fotoGagal(); return }
        val berhasil = coba {
            val b = checkNotNull(pembangun(CameraDevice.TEMPLATE_STILL_CAPTURE))
            if (kilat) {
                b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE)
            }
            b.set(CaptureRequest.JPEG_ORIENTATION, putaran)
            b.set(CaptureRequest.JPEG_QUALITY, 97.toByte())
            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(x: CameraCaptureSession, r: CaptureRequest, t: Long, n: Long) = dengar.rana()
                override fun onCaptureCompleted(x: CameraCaptureSession, r: CaptureRequest, hasil: TotalCaptureResult) {
                    if (kilat) ulangi()
                }
                override fun onCaptureFailed(x: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                    if (kilat) ulangi()
                    if (sedangFoto) { sedangFoto = false; dengar.fotoGagal() }
                }
            }, h)
        }
        if (!berhasil) { sedangFoto = false; dengar.fotoGagal() }
    }

    private fun terimaFoto(r: ImageReader) {
        val g = try { r.acquireNextImage() } catch (_: IllegalStateException) { null } ?: return
        val isi = g.planes[0].buffer.let { b -> ByteArray(b.remaining()).also { b.get(it) } }
        g.close()
        sedangFoto = false
        dengar.foto(isi)
    }

    // ---- Pemantauan ----

    private var pantau = Pantau("")
    /** Yang dilaporkan kamera sedang dipakainya, per lensa. Belum tentu benar. */
    val laporan = java.util.concurrent.ConcurrentHashMap<String, String>()

    private inner class Pantau(private val lensa: String) : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureStarted(x: CameraCaptureSession, r: CaptureRequest, waktu: Long, nomor: Long) {
            mesin.catatZoom(lensa, waktu, r.get(CaptureRequest.CONTROL_ZOOM_RATIO) ?: 1f)
        }

        override fun onCaptureFailed(x: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) { gagalTangkap++ }
        override fun onCaptureBufferLost(x: CameraCaptureSession, r: CaptureRequest, s: Surface, nomor: Long) { gambarHilang++ }

        override fun onCaptureCompleted(x: CameraCaptureSession, r: CaptureRequest, hasil: TotalCaptureResult) {
            hasil.get(CaptureResult.SENSOR_TIMESTAMP)?.let { t ->
                hasil.get(CaptureResult.CONTROL_ZOOM_RATIO)?.let { z -> mesin.catatZoom(lensa, t, z) }
                val redam = hasil.get(CaptureResult.NOISE_REDUCTION_MODE)
                laporan[lensa] = "peredam $redam, penstabil ${hasil.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)}"
                val mentah = redam == CaptureResult.NOISE_REDUCTION_MODE_OFF || redam == CaptureResult.NOISE_REDUCTION_MODE_MINIMAL
                mesin.catatDerau(lensa, t, if (!mentah) 0f else besarBintik((hasil.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100) * (hasil.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100))
            }
            hasil.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { mesin.jarakFokus[lensa] = it }
            if (x === sesi) pantauFokus(lensa, hasil)
            mesin.catatBaca(lensa, hasil.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L, hasil.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: 0L)
            if (sesi != null && x !== sesi) return // lensa lama yang masih berjalan sampai yang baru tampil
            statusAe = hasil.get(CaptureResult.CONTROL_AE_STATE) ?: 0
            if (x === sesi && (statusAe == CaptureResult.CONTROL_AE_STATE_CONVERGED || statusAe == CaptureResult.CONTROL_AE_STATE_LOCKED ||
                    statusAe == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || hasil.get(CaptureResult.CONTROL_AE_MODE) == CaptureResult.CONTROL_AE_MODE_OFF)) mesin.pajananSiap = true
            pantauan = Pantauan(
                hasil.get(CaptureResult.SENSOR_SENSITIVITY) ?: pantauan.iso,
                hasil.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: pantauan.rana,
                hasil.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID),
                hasil.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100,
            ).let { p ->
                val k = aktif
                val ev = if (k == null) 0f else ((hasil.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION) ?: setelan.ev) - setelan.ev) * k.lensa.langkahEv
                p.copy(gelap = kegelapan(p.isoPenuh, p.rana) - ev + if (k?.video != null && !k.redam.pratinjau && k.lensa.peran != Peran.ULTRA) EV_JALUR else 0f)
            }
            if (x === sesi) {
                ikutiCahaya(hasil)
                aktif?.let { k ->
                    val g = if (k.lensa.peran == Peran.UTAMA || gelapMasuk == 0f) pantauan.gelap else gelapMasuk + bedaCahaya
                    gelapAdegan = if (gelapAdegan == 0f) g else gelapAdegan + (g - gelapAdegan) * 0.06f
                    ikutiEv(k)
                }
            }
            if (menungguFokus) when (hasil.get(CaptureResult.CONTROL_AF_STATE)) {
                CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> { menungguFokus = false; dengar.fokusSelesai(true) }
                CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> { menungguFokus = false; dengar.fokusSelesai(false) }
            }
            if (tahapKilat > 0) {
                bingkaiKilat++
                val mengukur = statusAe == CaptureResult.CONTROL_AE_STATE_PRECAPTURE
                if (tahapKilat == 1 && (mengukur || bingkaiKilat > 6)) tahapKilat = 2
                else if (tahapKilat == 2 && !mengukur) selesaiKilat()
            }
        }
    }

    private inline fun coba(aksi: () -> Unit): Boolean = try {
        aksi()
        true
    } catch (e: Exception) {
        // Sesi bisa tertutup tepat saat permintaan dikirim, misalnya ketika lensa berganti.
        Log.w(TAG, "Permintaan kamera", e)
        false
    }

    /**
     * Peredam bintik kamera mencampur gambar-gambar sebelumnya tanpa mengetahui persis letaknya. Pada orang yang bergerak sisanya
     * terlihat sebagai bayangan, dan saat HP didiamkan isinya memudar seperti berkabut, karena tangan tidak pernah benar-benar diam.
     * Jadi di semua mode video peredam itu mati, dan bintiknya dihaluskan aplikasi, lihat [REDAM]. Pengecualiannya uji kelancaran yang
     * mengirim gambar langsung dari kamera ke perekam.
     */
    private fun tanpaRedam(k: Konfig) = k.video != null && k.perekam == null && k.lensa.tanpaRedam != null
    val keadaanRedam get() = (if (susunanAktif?.let(::tanpaRedam) == true) "peredam aplikasi" else "peredam kamera") + (susunanAktif?.let { ", ${it.redam.label}" } ?: "")

    private companion object {
        const val TAG = "KameraPro"
        /** Penanda jadwal [sediakan], supaya yang lama bisa dibatalkan. */
        val SEDIAKAN = Any()
        /** Aliran selebar ini atau lebih tidak dijalankan pada dua lensa sekaligus. */
        const val BERAT = 3000
        /** Paling lama menunggu peleburan dua lensa sebelum menuruti pilihan berikutnya (milidetik). */
        const val SABAR_LEBUR = 400L
        /** Sakelar chip Snapdragon yang membuat gambar sebelumnya ikut dicampur. */
        val SAKELAR_CAMPUR = listOf("org.codeaurora.qcamera3.sessionParameters.enableMCTFwithReferenceFrame",
            "org.codeaurora.qcamera3.temporal_denoise.enable", "org.quic.camera.CustomNoiseReduction.CustomNoiseReduction")
    }
}
