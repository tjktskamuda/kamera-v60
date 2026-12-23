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
) {
    /** Dari susunan ini ke [lain] gambarnya bisa menyatu halus (sama-sama belakang, sama-sama foto atau video). */
    fun menyatu(lain: Konfig?) = lain != null && !lensa.depan && !lain.lensa.depan && (video == null) == (lain.video == null)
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

data class Pantauan(val iso: Int, val rana: Long, val lensaAktif: String?)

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
    private var terlambat = 0
    private var setelan = Setelan()
    private var setelanBaru: Setelan? = null
    private var titik: MeteringRectangle? = null
    private var kunci = false
    private var menungguFokus = false
    private var terjadwal = false
    private var sedangFoto = false
    private var tahapKilat = 0
    @Volatile private var goyang = false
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

    /** Kamera sebelumnya, tetap berjalan sampai gambar lensa berikutnya tampil. */
    private class Lama(val perangkat: CameraDevice, val konfig: Konfig, val sesi: CameraCaptureSession, val permukaan: Surface?, val pembaca: ImageReader?, val pantau: Pantau)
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
        mesin.zoomTenang = { h.post { if (setelan.zoom != zoomKirim) ulangi() } }
        mesin.tergantikan = { h.post { selesaiTumpuk() } }
    }

    private fun kunciWarna(lensa: String, gelap: Float, geser: Int = 0) = "warna2_${lensa}_${kotakCahaya(gelap) + geser}"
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
        val kini = floatArrayOf(kegelapan(pantauan.iso, pantauan.rana),
            ln((putih?.red ?: hijau).coerceAtLeast(0.01f) / hijau), ln((putih?.blue ?: hijau).coerceAtLeast(0.01f) / hijau))
        val awal = saatCocok ?: kini.also { saatCocok = it }
        val beda = if (pajananOtomatis()) kini[0] - awal[0] else 0f
        bedaCahaya = beda
        mesin.bobotTerang = bobotTerang(beda)
        mesin.bobotRona = bobotRona(kini[1] - awal[1], kini[2] - awal[2])
    }

    // ---- Dipanggil dari luar ----

    fun lepas() = h.post { tujuan = null; sebelumnya = null; tutupTertunda(); proses() }

    /**
     * Terapkan susunan dan pengaturan. Bila lensanya berganti, pengaturan baru ditahan sampai lensa
     * itu siap, supaya zoom lensa lama tidak ikut melompat. Pembaruan beruntun (cubit zoom, geser
     * penggaris) digabung supaya kamera tidak kewalahan.
     */
    fun atur(k: Konfig, s: Setelan) {
        h.post {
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

    fun fokusKe(x: Float, y: Float, kunciPajanan: Boolean) = h.post {
        val l = aktif?.lensa ?: return@post
        val s = sesi ?: return@post
        val sisi = (minOf(l.sensor.width(), l.sensor.height()) * 0.16f).roundToInt()
        val kiri = (x * l.sensor.width() - sisi / 2f).roundToInt().coerceIn(0, l.sensor.width() - sisi)
        val atas = (y * l.sensor.height() - sisi / 2f).roundToInt().coerceIn(0, l.sensor.height() - sisi)
        mesin.berhentiSamakan()
        titik = MeteringRectangle(kiri, atas, sisi, sisi, MeteringRectangle.METERING_WEIGHT_MAX - 1)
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
        if ((k == null || sesi == null || !mesin.pajananSiap) && tujuan != null && menunggu < 15) {
            // Lensa sedang berganti: tunggu sebentar, jangan gagalkan fotonya.
            h.postDelayed({ cobaFoto(putaran, kilat, menunggu + 1) }, 100)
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
        h.postDelayed({ utas.quitSafely() }, 1500)
    }

    // ---- Mesin keadaan: buka, ganti, dan tutup kamera secara berurutan ----

    private fun proses() {
        if (sibuk) return
        val t = tujuan
        val p = perangkat
        when {
            t == null -> { tutupLama(); if (p != null) tutupPerangkat(p) }
            p != null && idPerangkat != t.lensa.id -> if (!kembaliKeLama(p, t)) { if (bolehTumpuk(t)) tumpuk(p, t) else { mesin.mulaiGanti = SystemClock.elapsedRealtime(); tutupLama(); tutupPerangkat(p) } }
            p == null -> buka(t)
            aktif != t -> if (!gantiLaju(t)) susun(p, t)
        }
    }

    /** Hanya laju gambarnya yang berubah (30 ke 24 atau sebaliknya): cukup permintaannya, sesinya tidak perlu disusun ulang. */
    private fun gantiLaju(t: Konfig): Boolean {
        val k = aktif ?: return false
        if (sesi == null || k.video == null || t.video == null || k.copy(video = t.video) != t || k.video.dasar() != t.video.dasar()) return false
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
        "tumpuk_${minOf(a.lensa.id, b.lensa.id)}_${maxOf(a.lensa.id, b.lensa.id)}_${maxOf(a.video?.lebar ?: 0, b.video?.lebar ?: 0)}"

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
        val l = Lama(p, k, checkNotNull(sesi), permukaan, pembaca, pantau)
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

    /** Lensa baru sudah tampil. */
    private fun selesaiTumpuk() {
        catatTumpuk("ya")
        if (lama == null) mesin.buangPensiun() else if (penuh) tutupLama() else hentikanLama()
    }

    /**
     * Lensa baru sudah tampil dari aliran kecilnya: hentikan lensa lama, baru minta gambar penuh, supaya dua aliran 4K tidak pernah
     * berjalan bersamaan. Menutup kameranya juga membebani HP, jadi ditunda sampai gambar penuhnya sudah mengalir.
     */
    private fun hentikanLama() {
        val l = lama ?: return
        lama = null
        coba { l.sesi.stopRepeating() }
        mesin.buku.tulis("L${l.konfig.lensa.id} dihentikan")
        penuhkan()
        ditutup += l.perangkat
        menungguTutup = l
        h.postDelayed({ if (menungguTutup === l) tutupTertunda() }, 1500)
    }

    /** Kamera yang sudah dihentikan tetapi belum ditutup. Harus ditutup sebelum kamera lain dibuka. */
    private var menungguTutup: Lama? = null
    private fun tutupTertunda() {
        val l = menungguTutup ?: return
        menungguTutup = null
        mesin.buku.tulis("L${l.konfig.lensa.id} ditutup")
        l.perangkat.close()
        l.pembaca?.close()
        h.postDelayed({ mesin.buangPensiun() }, 700) // jaga-jaga bila onClosed tidak datang
    }

    private fun catatTumpuk(hasil: String) {
        mencoba?.let { if (buku.baca(it) != "ya" || hasil == "tidak") buku.tulis(it, hasil) }
        mencoba = null
    }

    /** Ganti aliran kecil ke aliran yang sebenarnya, tanpa menyusun ulang sesinya. */
    private fun penuhkan() {
        if (penuh) return
        penuh = true
        ulangi()
        val t = aktif ?: return
        h.postDelayed({
            if (aktif !== t || mesin.sudahPenuh) return@postDelayed
            Log.w(TAG, "Lensa ${t.lensa.id} tidak mengirim gambar penuh setelah aliran kecil, disusun ulang")
            buku.tulis(kunciIntip(t.lensa), "tidak")
            aktif = null
            proses()
        }, 2500)
    }

    private fun kunciIntip(l: Lensa) = "intip_${l.id}"
    private val pernahIntip = Collections.synchronizedSet(HashSet<String>())

    /** Lensa ini tetap kehilangan gambar padahal bekerja sendirian. Bila sesinya memuat aliran kecil, jangan memakainya lagi. */
    fun hindariIntip(l: Lensa) = h.post { if (pernahIntip.remove(l.id)) { Log.w(TAG, "Aliran kecil lensa ${l.id} dihindari"); buku.tulis(kunciIntip(l), "tidak") } }

    private fun tutupLama() {
        val l = lama ?: return
        penuhkan()
        lama = null
        catatTumpuk("belum") // ditinggalkan sebelum jelas berhasil atau tidak
        ditutup += l.perangkat
        coba { l.sesi.stopRepeating() }
        mesin.buku.tulis("L${l.konfig.lensa.id} ditutup")
        l.perangkat.close()
        l.pembaca?.close()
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
    private fun kembaliKeLama(p: CameraDevice, t: Konfig): Boolean {
        val l = lama ?: return false
        if (t != l.konfig || !mesin.batalkanBaru(l.konfig.lensa.id)) return false
        lama = null
        catatTumpuk("belum")
        bersihkan()
        ditutup += p
        p.close()
        h.postDelayed({ mesin.buangPensiun() }, 700)
        perangkat = l.perangkat
        idPerangkat = l.konfig.lensa.id
        sesi = l.sesi
        permukaan = l.permukaan
        permukaanIntip = null
        penuh = true
        pembaca = l.pembaca
        pantau = l.pantau
        aktif = t
        susunanAktif = t
        sebelumnya = t
        menungguCocok = false
        setelanBaru?.let { setelan = it }
        setelanBaru = null
        ulangi()
        return true
    }

    @SuppressLint("MissingPermission")
    private fun buka(t: Konfig) {
        tutupTertunda()
        sibuk = true
        try {
            manager.openCamera(t.lensa.id, eksekutor, object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) {
                    mesin.buku.tulis("L${t.lensa.id} terbuka")
                    perangkat = c
                    idPerangkat = t.lensa.id
                    sibuk = false
                    proses()
                }
                override fun onDisconnected(c: CameraDevice) = putus(c, "Kamera dipakai aplikasi lain", true)
                override fun onError(c: CameraDevice, kode: Int) = putus(c,
                    if (kode == ERROR_CAMERA_IN_USE || kode == ERROR_MAX_CAMERAS_IN_USE) "Kamera dipakai aplikasi lain" else "Lensa tidak merespons",
                    kode != ERROR_CAMERA_DISABLED)
                private fun putus(c: CameraDevice, pesan: String, ulang: Boolean) {
                    if (c in ditutup) { c.close(); return }
                    val l = lama
                    if (l != null && l.perangkat === c) {
                        // Sistem menutup lensa lama karena yang baru dibuka; yang baru tetap diteruskan
                        Log.w(TAG, "Lensa ${l.konfig.lensa.id} ditutup sistem saat lensa lain dibuka")
                        catatTumpuk("tidak")
                        tutupLama()
                        return
                    }
                    if (l != null) { perangkat = null; idPerangkat = null; bersihkan(); c.close(); gagalTumpuk(pesan); return }
                    if (perangkat != null && perangkat !== c) { c.close(); return } // sudah tidak dipakai
                    bersihkan()
                    perangkat = null
                    idPerangkat = null
                    sibuk = false
                    c.close()
                    tujuan = null
                    dengar.kameraGagal(t.lensa, pesan, ulang)
                }
                override fun onClosed(c: CameraDevice) {
                    mesin.buku.tulis("L${t.lensa.id} selesai ditutup")
                    if (perangkat === c) lupakan() else mesin.buangPensiun()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Membuka ${t.lensa.id}", e)
            sibuk = false
            if (lama != null) { gagalTumpuk(e.message ?: "ditolak"); return }
            tujuan = null
            dengar.kameraGagal(t.lensa, "Lensa ditolak sistem", false)
        }
    }

    private fun tutupPerangkat(c: CameraDevice) {
        sibuk = true // selesai di onClosed
        bersihkan()
        c.close()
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
        kunci = false
        menungguFokus = false
        sesudahKilat = null
        tahapKilat = 0
        pembaca?.close()
        pembaca = null
        if (sedangFoto) { sedangFoto = false; dengar.fotoGagal() }
    }

    private fun susun(c: CameraDevice, t: Konfig) {
        sibuk = true
        bersihkan()
        setelanBaru?.let { setelan = it }
        setelanBaru = null
        try {
            val ukuran = t.aliran?.let { Size(it.lebar, it.tinggi) } ?: t.video?.let { Size(it.lebar, it.tinggi) } ?: t.lensa.pratinjau
            val menyatu = t.menyatu(sebelumnya)
            val patokan = t.lensa.peran == Peran.UTAMA
            // Pajanan lensa lama menunjukkan seberapa gelap adegannya, dihitung menurut lensa utama
            val asal = sebelumnya?.lensa
            if (asal?.peran == Peran.UTAMA) { if (pajananOtomatis()) gelapMasuk = kegelapan(pantauan.iso, pantauan.rana) }
            else if (asal?.depan == false) gelapMasuk += bedaCahaya
            bedaCahaya = 0f
            dariUtama = menyatu && asal?.peran == Peran.UTAMA
            val ingat = if (patokan || t.lensa.depan) null else catatan(t.lensa.id, gelapMasuk)
            menungguCocok = menyatu
            saatCocok = null
            // Dua aliran 4K sekaligus terlalu berat: kamera melewatkan sebagian besar gambarnya. Jadi selama lensa lama masih
            // berjalan, lensa ini menyesuaikan terang dan letaknya dulu lewat aliran kecil, baru pindah ke 4K saat akan tampil.
            val kecil = if (lama != null && t.video != null && t.perekam == null && t.tahan > 1 && ukuran.width >= BERAT && buku.baca(kunciIntip(t.lensa)) != "tidak")
                t.lensa.ukuranIntip(ukuran, t.video.fps) else null
            val (s, intip) = mesin.masukan(ukuran.width, ukuran.height, t.zoomDasar, menyatu, t.lensa.id, patokan, ingat ?: Koreksi.NETRAL,
                Pandangan(t.lensa.tanPanjang, t.lensa.tanPendek, arahBaca(t.lensa.sudutSensor, t.lensa.depan), t.lensa.depan, t.lensa.jamNyata,
                    matriksSensor(t.lensa.sudutSensor, t.lensa.depan)), t.tahan, t.guna > 0, lama != null, kecil)
            if (menyatu) h.postDelayed({ if (aktif === t) menungguCocok = false }, 5000)
            sebelumnya = t
            permukaan = s
            permukaanIntip = intip
            penuh = intip == null
            if (intip != null) pernahIntip += t.lensa.id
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
            t.perekam?.let { keluaran += OutputConfiguration(it) }
            if (t.video == null) {
                val r = ImageReader.newInstance(t.lensa.foto.width, t.lensa.foto.height, ImageFormat.JPEG, 2)
                r.setOnImageAvailableListener({ terimaFoto(it) }, h)
                pembaca = r
                keluaran += OutputConfiguration(r.surface)
            }
            pantau = Pantau(t.lensa.id)
            val awal = pembangun(if (t.video != null) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW, t, c)
            val susunan = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, keluaran, eksekutor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(x: CameraCaptureSession) {
                        sibuk = false
                        terlambat = 0
                        if (perangkat !== c) return
                        mesin.buku.tulis("L${t.lensa.id} tersusun")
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

    /** Bila susunan yang ditolak memakai aliran kecil, jangan memakainya lagi untuk lensa ini. */
    private fun tanpaIntip(t: Konfig): Boolean {
        if (permukaanIntip == null) return false
        Log.w(TAG, "Lensa ${t.lensa.id} menolak aliran kecil")
        buku.tulis(kunciIntip(t.lensa), "tidak")
        return true
    }

    // ---- Permintaan ----

    private fun ulangi() {
        val s = sesi ?: return
        val k = aktif ?: return
        coba {
            val b = pembangun(if (k.video != null) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW) ?: return@coba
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

    private fun isi(b: CaptureRequest.Builder, k: Konfig, foto: Boolean) {
        val l = k.lensa
        val s = setelan
        val daerah = titik?.let { arrayOf(it) }
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        // Kamera tidak boleh lebih sempit daripada yang sedang tampil; sisanya dipotong di GPU sampai gerakan zoomnya selesai
        val boleh = mesin.tampilKini / k.zoomDasar
        val z = if (foto || boleh >= s.zoom * 0.998f) s.zoom else maxOf(1f, boleh)
        if (!foto) zoomKirim = z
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
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, s.ev.coerceIn(l.rentangEv.lower, l.rentangEv.upper))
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
            if (terus in l.modeFokus) b.set(CaptureRequest.CONTROL_AF_MODE, terus)
        }

        if (!foto && k.video != null && k.stabil != Stabil.MATI) l.kunciTemporal?.let { kunci -> try { b.set(kunci, 0) } catch (e: IllegalArgumentException) { Log.w(TAG, "Kunci derau", e) } }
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
                if (redam == CaptureResult.NOISE_REDUCTION_MODE_OFF || redam == CaptureResult.NOISE_REDUCTION_MODE_MINIMAL)
                    mesin.catatDerau(lensa, t, besarBintik((hasil.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100) * (hasil.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100))
            }
            mesin.catatBaca(lensa, hasil.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L, hasil.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: 0L)
            if (sesi != null && x !== sesi) return // lensa lama yang masih berjalan sampai yang baru tampil
            statusAe = hasil.get(CaptureResult.CONTROL_AE_STATE) ?: 0
            if (x === sesi && (statusAe == CaptureResult.CONTROL_AE_STATE_CONVERGED || statusAe == CaptureResult.CONTROL_AE_STATE_LOCKED ||
                    statusAe == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || hasil.get(CaptureResult.CONTROL_AE_MODE) == CaptureResult.CONTROL_AE_MODE_OFF)) mesin.pajananSiap = true
            pantauan = Pantauan(
                hasil.get(CaptureResult.SENSOR_SENSITIVITY) ?: pantauan.iso,
                hasil.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: pantauan.rana,
                hasil.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID),
            )
            if (x === sesi) ikutiCahaya(hasil)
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
     * Peredam bintik kamera mencampur gambar sebelumnya. Selama HP bergerak, sisa gambar lama itu tertinggal sebagai bayangan,
     * jadi peredamnya dimatikan dan bintiknya dihaluskan oleh [Penstabil].
     */
    fun saatGoyang(ya: Boolean) = h.post { terasaGoyang = ya; aturRedam() }

    /**
     * Menekan tombol rekam hampir selalu menggoyang HP. Peredamnya dimatikan lebih dulu, supaya kameranya tidak berganti cara kerja
     * tepat di detik pertama rekaman.
     */
    fun siapMerekam() = h.post {
        anggapGoyang = SystemClock.elapsedRealtime() + 3000
        aturRedam()
        h.postDelayed(::aturRedam, 3050)
    }

    private var terasaGoyang = false
    private var anggapGoyang = 0L
    private fun aturRedam() {
        val ya = terasaGoyang || SystemClock.elapsedRealtime() < anggapGoyang
        if (goyang == ya) return
        goyang = ya
        aktif?.let { if (tanpaRedam(it) || !ya) { mesin.buku.tulis(if (ya) "HP digerakkan" else "HP tenang"); ulangi() } }
    }

    val keadaanGerak get() = if (goyang) "HP sudah digerakkan" else "HP tenang"
    private fun tanpaRedam(k: Konfig) = goyang && k.video != null && k.stabil != Stabil.MATI && k.tahan > 1 && k.lensa.tanpaRedam != null

    private companion object {
        const val TAG = "KameraPro"
        /** Aliran selebar ini atau lebih tidak dijalankan pada dua lensa sekaligus. */
        const val BERAT = 3000
    }
}
