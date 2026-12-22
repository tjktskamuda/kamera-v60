package id.tjktskamuda.ceklensa

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity(), Layar {

    private val manager by lazy { getSystemService(CameraManager::class.java) }
    private val penguji by lazy { Penguji(manager, this) }
    private val pekerja = Executors.newSingleThreadExecutor()
    private var tanda = Pembatalan()

    private var peta: PetaKamera? = null
    private val hasil = ArrayList<Hasil>()
    private var selesai = false
    private var modeLangsung: Hasil? = null
    private var sedangMintaIzin = false

    override val bingkai = AtomicInteger()
    @Volatile private var teksturSiap: SurfaceTexture? = null

    private lateinit var akar: LinearLayout
    private lateinit var kepala: LinearLayout
    private lateinit var bingkaiPratinjau: FrameLayout
    private lateinit var tekstur: TextureView
    private lateinit var panelKanan: LinearLayout
    private lateinit var judul: TextView
    private lateinit var keterangan: TextView
    private lateinit var tombolUtama: TextView
    private lateinit var tombolBagikan: TextView
    private lateinit var gulir: ScrollView
    private lateinit var ringkasan: LinearLayout
    private lateinit var kesimpulan: TextView
    private lateinit var daftar: LinearLayout

    // ---- Siklus hidup ----

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bangunTampilan()
    }

    override fun onStart() {
        super.onStart()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            if (!selesai) mulaiUji()
        } else if (!sedangMintaIzin) {
            tampilkanButuhIzin()
            sedangMintaIzin = true
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
        }
    }

    override fun onStop() {
        super.onStop()
        tanda.batal = true
        if (modeLangsung != null) tutupLangsung()
    }

    override fun onDestroy() {
        super.onDestroy()
        tanda.batal = true
        val p = penguji
        pekerja.execute { p.tutup() }
        pekerja.shutdown()
    }

    override fun onRequestPermissionsResult(kode: Int, izin: Array<out String>, jawaban: IntArray) {
        sedangMintaIzin = false
        if (jawaban.firstOrNull() == PackageManager.PERMISSION_GRANTED) mulaiUji() else tampilkanButuhIzin()
    }

    @Deprecated("Dipakai agar tombol kembali menutup pratinjau besar")
    override fun onBackPressed() {
        if (modeLangsung != null) tutupLangsung() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ---- Alur uji ----

    private fun mulaiUji() {
        tanda.batal = true
        val t = Pembatalan().also { tanda = it }
        selesai = false
        hasil.clear()
        daftar.removeAllViews()
        gambarRingkasan()
        kesimpulan.text = "Arahkan HP ke benda terang yang jaraknya lebih dari 1 meter, dan jangan tutup lensanya."
        judul.text = "Mencari lensa"
        keterangan.text = "Membaca daftar kamera"
        aturTombol(tombolUtama, "Uji ulang", false) { mulaiUji() }
        aturTombol(tombolBagikan, "Bagikan laporan", false) { bagikan() }

        pekerja.execute {
            val p = try { PetaKamera(manager) } catch (e: Exception) {
                diLayar(t) {
                    judul.text = "Kamera tidak terbaca"
                    keterangan.text = "Tutup aplikasi kamera lain, lalu coba lagi."
                    aturTombol(tombolUtama, "Uji ulang", true) { mulaiUji() }
                }
                return@execute
            }
            diLayar(t) { peta = p }
            p.rute.forEachIndexed { i, r ->
                if (t.batal) return@execute
                diLayar(t) {
                    judul.text = "Menguji ${i + 1} dari ${p.rute.size}"
                    keterangan.text = r.penjelasan
                }
                val h = penguji.uji(r, p, t) ?: return@execute
                diLayar(t) {
                    hasil.add(h)
                    daftar.addView(kartu(h))
                    gambarRingkasan()
                }
            }
            diLayar(t) { ujiSelesai() }
        }
    }

    private fun ujiSelesai() {
        selesai = true
        val terbuka = Kelas.entries.count { terbaik(it) != null }
        judul.text = "$terbuka dari 3 lensa terbuka"
        keterangan.text = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"
        kesimpulan.text = simpulan()
        gambarRingkasan()
        aturTombol(tombolUtama, "Uji ulang", true) { mulaiUji() }
        aturTombol(tombolBagikan, "Bagikan laporan", true) { bagikan() }
    }

    private fun terbaik(k: Kelas): Hasil? = jalurTerbaik(hasil.filter { it.info?.hadapDepan != true }, k) { it.ringkas }

    private fun simpulan(): String {
        val tertutup = Kelas.entries.filter { terbaik(it) == null }
        return when {
            hasil.isEmpty() -> "Tidak ada kamera belakang yang bisa diuji."
            tertutup.isEmpty() -> "Ketiga lensa bisa dipakai aplikasi lain. Ketuk hasil di bawah untuk melihat gambarnya langsung."
            else -> "Belum terbuka: ${tertutup.joinToString(" dan ") { it.nama }}. Coba uji ulang di tempat terang sebelum menyimpulkan lensanya dikunci."
        }
    }

    private fun diLayar(t: Pembatalan, aksi: () -> Unit) = runOnUiThread { if (!t.batal && !isDestroyed) aksi() }

    // ---- Pratinjau besar ----

    private fun bukaLangsung(h: Hasil) {
        val p = peta ?: return
        if (!selesai) return
        modeLangsung = h
        tanda.batal = true
        val t = Pembatalan().also { tanda = it }
        aturKepala(besar = true)
        judul.text = judulHasil(h)
        keterangan.text = h.rute.penjelasan
        aturTombol(tombolUtama, "Tutup", true) { tutupLangsung() }
        pekerja.execute {
            val galat = penguji.langsung(h.rute, p, t)
            if (galat != null) diLayar(t) { keterangan.text = "Gagal: $galat" }
        }
    }

    private fun tutupLangsung() {
        tanda.batal = true
        modeLangsung = null
        aturKepala(besar = false)
        ujiSelesai()
    }

    // ---- Layar (dipanggil penguji) ----

    override fun siapkan(lebar: Int, tinggi: Int): SurfaceTexture? {
        val batas = SystemClock.elapsedRealtime() + 4000
        while (teksturSiap == null && SystemClock.elapsedRealtime() < batas) SystemClock.sleep(40)
        return teksturSiap?.also { it.setDefaultBufferSize(lebar, tinggi) }
    }

    override fun cuplik(): Bitmap? {
        var b: Bitmap? = null
        val tunggu = CountDownLatch(1)
        runOnUiThread {
            b = if (tekstur.isAvailable) tekstur.getBitmap(240, 320) else null
            tunggu.countDown()
        }
        tunggu.await(2, TimeUnit.SECONDS)
        return b
    }

    private val pendengar = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) { teksturSiap = s }
        override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = Unit
        override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { teksturSiap = null; return true }
        override fun onSurfaceTextureUpdated(s: SurfaceTexture) { bingkai.incrementAndGet() }
    }

    // ---- Laporan ----

    private fun laporan(): String = buildString {
        appendLine("Laporan Cek Lensa V60")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.DISPLAY})")
        appendLine()
        Kelas.entries.forEach { k ->
            val h = terbaik(k)
            appendLine("${k.zoom} ${k.nama}: ${h?.let { "terbuka, ${it.rute.penjelasan}" } ?: "tidak terbuka"}")
        }
        hasil.forEach { h ->
            appendLine()
            appendLine("[${judulHasil(h)}] ${h.rute.penjelasan}")
            appendLine(teksStatus(h))
            teks4K(h)?.let { appendLine(it) }
            h.info?.let {
                appendLine(it.lensa)
                appendLine(it.kemampuanSingkat)
                appendLine(it.teknis)
            }
            h.lensaAktif?.let { appendLine("Saat diuji: $it") }
        }
        peta?.let { p ->
            appendLine()
            appendLine("ID terdaftar: ${p.terdaftar.joinToString { it.id }}")
            appendLine("ID lain yang terbaca: ${p.tersembunyi.joinToString { it.id }.ifEmpty { "tidak ada" }}")
        }
    }

    private fun bagikan() {
        val teks = laporan()
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Laporan Cek Lensa", teks))
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, teks), "Bagikan laporan"))
    }

    private fun judulHasil(h: Hasil): String = when {
        h.info?.hadapDepan == true -> "Depan"
        h.rute.jalur == Jalur.ZOOM && (h.status == Status.GAGAL || zoomDigital(h)) -> "Zoom ${desimal(h.rute.zoom ?: 1f)}×"
        h.kelas != null -> h.kelas.nama
        else -> "Kamera ${h.rute.idFisik ?: h.rute.idBuka}"
    }

    private fun teksStatus(h: Hasil) =
        if (h.status == Status.GAGAL) "Tidak terbuka: ${h.alasan}" else h.alasan

    /** Gambarnya ada, tetapi bukan dari lensa lain. */
    private fun zoomDigital(h: Hasil) =
        h.rute.jalur == Jalur.ZOOM && (h.kelas == null || h.kelas == Kelas.UTAMA)

    private fun teks4K(h: Hasil): String? =
        h.fps4K?.let { "4K diuji: ${desimal(it)} fps" } ?: h.catatan4K

    // ---- Tampilan ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun teks(ukuran: Float, warna: Int, tebal: Boolean = false) = TextView(this).apply {
        textSize = ukuran
        setTextColor(warna)
        if (tebal) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setLineSpacing(0f, 1.12f)
    }

    private fun latar(warna: Int, radius: Int) = GradientDrawable().apply {
        setColor(warna)
        cornerRadius = dp(radius).toFloat()
    }

    private fun aturTombol(t: TextView, label: String, aktif: Boolean, aksi: () -> Unit) {
        t.text = label
        t.isEnabled = aktif
        t.alpha = if (aktif) 1f else 0.35f
        t.setOnClickListener { aksi() }
    }

    private fun tombol(utama: Boolean) = teks(15f, if (utama) Color.BLACK else Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = RippleDrawable(ColorStateList.valueOf(0x40808080), latar(if (utama) Color.WHITE else KARTU, 14), null)
        isClickable = true
        isFocusable = true
    }

    private fun lp(w: Int, h: Int, berat: Float = 0f, atas: Int = 0, kiri: Int = 0) =
        LinearLayout.LayoutParams(w, h, berat).apply { topMargin = dp(atas); marginStart = dp(kiri) }

    private fun bangunTampilan() {
        val penuh = ViewGroup.LayoutParams.MATCH_PARENT
        val isi = ViewGroup.LayoutParams.WRAP_CONTENT

        akar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            @Suppress("DEPRECATION")
            setOnApplyWindowInsetsListener { v, i ->
                v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
                i
            }
        }

        // Pratinjau tidak ikut digulir: TextureView di luar layar berhenti menerima gambar.
        kepala = LinearLayout(this)
        tekstur = TextureView(this).apply { surfaceTextureListener = pendengar }
        bingkaiPratinjau = FrameLayout(this).apply {
            background = latar(KARTU, 16)
            clipToOutline = true
            addView(tekstur, FrameLayout.LayoutParams(penuh, penuh))
        }
        panelKanan = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        judul = teks(20f, Color.WHITE, true)
        keterangan = teks(14f, REDUP)
        tombolUtama = tombol(true)
        tombolBagikan = tombol(false)
        panelKanan.addView(judul, lp(penuh, isi))
        panelKanan.addView(keterangan, lp(penuh, isi, atas = 4))
        panelKanan.addView(tombolUtama, lp(penuh, isi, atas = 16))
        panelKanan.addView(tombolBagikan, lp(penuh, isi, atas = 8))
        kepala.addView(bingkaiPratinjau)
        kepala.addView(panelKanan)
        akar.addView(kepala, lp(penuh, isi))

        val konten = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        ringkasan = LinearLayout(this)
        kesimpulan = teks(15f, Color.WHITE)
        daftar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        konten.addView(ringkasan, lp(penuh, isi))
        konten.addView(kesimpulan, lp(penuh, isi, atas = 14))
        konten.addView(daftar, lp(penuh, isi, atas = 6))
        gulir = ScrollView(this).apply { addView(konten) }
        akar.addView(gulir, lp(penuh, 0, 1f))

        aturKepala(besar = false)
        gambarRingkasan()
        setContentView(akar)
    }

    /** Kecil: pratinjau di samping status. Besar: pratinjau selebar layar. TextureView yang sama dipakai terus. */
    private fun aturKepala(besar: Boolean) {
        val penuh = ViewGroup.LayoutParams.MATCH_PARENT
        val isi = ViewGroup.LayoutParams.WRAP_CONTENT
        kepala.orientation = if (besar) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        kepala.setPadding(dp(16), dp(16), dp(16), dp(12))
        if (besar) {
            val lebar = resources.displayMetrics.widthPixels - dp(32)
            bingkaiPratinjau.layoutParams = LinearLayout.LayoutParams(lebar, lebar * 4 / 3)
            panelKanan.layoutParams = lp(penuh, isi, atas = 16)
        } else {
            bingkaiPratinjau.layoutParams = LinearLayout.LayoutParams(dp(156), dp(208))
            panelKanan.layoutParams = lp(0, isi, 1f, kiri = 16)
        }
        gulir.visibility = if (besar) View.GONE else View.VISIBLE
        tombolBagikan.visibility = if (besar) View.GONE else View.VISIBLE
    }

    private fun gambarRingkasan() {
        ringkasan.removeAllViews()
        Kelas.entries.forEachIndexed { i, k ->
            val h = terbaik(k)
            val kotak = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = latar(KARTU, 16)
                clipToOutline = true
            }
            kotak.addView(gambar(h?.gambar), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(104)))
            val bawah = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(12))
            }
            bawah.addView(teks(20f, Color.WHITE, true).apply { text = k.zoom })
            bawah.addView(teks(13f, REDUP).apply { text = k.nama })
            bawah.addView(teks(14f, when {
                h?.status == Status.MASUK -> HIJAU
                h != null -> KUNING
                selesai -> MERAH
                else -> REDUP
            }, true).apply {
                text = when {
                    h?.status == Status.MASUK -> "Terbuka"
                    h != null -> "Gelap"
                    selesai -> "Tidak terbuka"
                    else -> "Menunggu"
                }
            })
            kotak.addView(bawah)
            if (h != null) kotak.setOnClickListener { bukaLangsung(h) }
            ringkasan.addView(kotak, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, kiri = if (i == 0) 0 else 8))
        }
    }

    private fun gambar(b: Bitmap?) = ImageView(this).apply {
        setBackgroundColor(0xFF242424.toInt())
        scaleType = ImageView.ScaleType.CENTER_CROP
        if (b != null) setImageBitmap(b)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun kartu(h: Hasil): View {
        val isi = ViewGroup.LayoutParams.WRAP_CONTENT
        val kotak = LinearLayout(this).apply {
            setPadding(0, dp(14), 0, dp(14))
        }
        val bingkaiGambar = FrameLayout(this).apply {
            background = latar(KARTU, 10)
            clipToOutline = true
            addView(gambar(h.gambar), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        kotak.addView(bingkaiGambar, LinearLayout.LayoutParams(dp(66), dp(88)))
        val kolom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kolom.addView(teks(16f, Color.WHITE, true).apply { text = judulHasil(h) })
        kolom.addView(teks(13f, REDUP).apply { text = h.rute.penjelasan })
        kolom.addView(teks(14f, when (h.status) {
            Status.MASUK -> if (zoomDigital(h)) KUNING else HIJAU
            Status.GELAP -> KUNING
            Status.GAGAL -> MERAH
        }).apply { text = teksStatus(h); setPadding(0, dp(4), 0, dp(4)) })
        teks4K(h)?.let { t -> kolom.addView(teks(14f, Color.WHITE).apply { text = t }) }
        h.info?.let { i ->
            kolom.addView(teks(13f, REDUP).apply { text = listOf(i.lensa, i.kemampuanSingkat, i.teknis).filter { it.isNotEmpty() }.joinToString("\n") })
        }
        kotak.addView(kolom, lp(0, isi, 1f, kiri = 14))
        if (h.status != Status.GAGAL) kotak.setOnClickListener { bukaLangsung(h) }
        return kotak
    }

    private fun tampilkanButuhIzin() {
        judul.text = "Izin kamera"
        keterangan.text = "Aplikasi perlu izin kamera untuk menguji lensa."
        kesimpulan.text = "Tidak ada foto yang disimpan atau dikirim."
        aturTombol(tombolUtama, "Izinkan kamera", true) {
            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                sedangMintaIzin = true
                requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
            } else {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
        }
        aturTombol(tombolBagikan, "Bagikan laporan", false) { }
    }

    private companion object {
        const val KARTU = 0xFF181818.toInt()
        const val REDUP = 0xFFA6A6A6.toInt()
        const val HIJAU = 0xFF7BD88F.toInt()
        const val KUNING = 0xFFF2C14E.toInt()
        const val MERAH = 0xFFFF8A7A.toInt()
    }
}
