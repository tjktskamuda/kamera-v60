package id.tjktskamuda.kamerav60pro

import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Menggambar layar mode Sinematik dari utas dan konteks GPU tersendiri, pada tiap detak layar selama zoom bergerak.
 *
 * Sebelumnya layarnya digambar utas gambar sesudah tiap bingkai selesai diberi efek. Rekamannya tetap mulus, tetapi saat lensa berganti
 * utas itu sibuk mengejar, sehingga di layar zoomnya tersendat (15 gambar per detik) dan terlambat sampai seperempat detik. Di sini gambar
 * terakhir yang sudah jadi digambar ulang dengan zoom untuk saat itu juga, jadi gerakannya rata dan langsung menyahut apa pun yang
 * sedang dikerjakan utas lain.
 *
 * @param jam detik menurut [GerakZoom] dari nanodetik jam HP
 */
class UtasLayar(private val induk: Egl, private val utama: Handler, private val inti: Long, private val gerak: GerakZoom, private val jam: (Long) -> Double, private val catatan: CatatanLayar, private val tulis: (String) -> Unit) {
    /**
     * Satu bingkai jadi. [h] = hasil [IntiStabil.hitung] untuk layar, [tampil] = zoomnya, [terlebar] = zoom terlebar yang masih tertutup
     * gambarnya, [waktu] = saat dipotret, [pagar] = tanda GPU selesai mengisinya, [tanda] = tanda objek yang diikuti fokus. [usai] dipanggil
     * di utas gambar.
     */
    class Bahan(
        val salinan: Penstabil.Salinan, val id: Long, val h: FloatArray, val tampil: Float, val terlebar: Float, val waktu: Long, val pagar: Long,
        val filter: Filter, val kuat: Float, val detik: Float, val tanda: Tanda?, val usai: () -> Unit,
    )

    private val utas = HandlerThread("layar", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val h = Handler(utas.looper)
    private var egl: Egl? = null
    private lateinit var pelukis: PelukisStabil
    private lateinit var pelukisTanda: PelukisTanda
    private val zoom = ZoomLayar()
    private val hasil = FloatArray(IntiStabil.HASIL)

    // Dipakai bersama utas gambar
    private val kunci = Any()
    private var berikut: Bahan? = null
    private var ke: EGLSurface? = null
    private var lebar = 0
    private var tinggi = 0

    // Hanya di utas ini
    private var kini: Bahan? = null
    /** GPU sudah selesai membaca [kini] pada gambar terakhir. */
    private var pagarKini = 0L
    private var dipegang: EGLSurface? = null
    private var dijadwalkan = false
    private var lalu = 0L
    private var gagal = 0
    /** Rata-rata lamanya menggambar sekali (nanodetik), dan bagiannya yang hanya menunggu GPU melepas gambar lama. */
    private var lama = 0L
    private var menunggu = 0L
    private val pilihan = PilihanInti()
    private val intiLayar = CatatanInti()
    /** HP ini punya inti cepat dan inti kecil. */
    private var berbeda = false
    private var dilukis = 0
    private var antrean = LongArray(0)
    private var sejakAntrean = 0L

    /** False bila konteksnya ditolak; layar lalu digambar dari utas gambar seperti biasa. */
    @Volatile var bisa = true
        private set
    /** Program GPU-nya sudah disiapkan. */
    @Volatile private var hangat = false
    /** Permukaan layar sedang dipegang atau akan dipegang utas ini. */
    @Volatile private var aktif = false
    val sedangMenggambar get() = aktif && bisa

    init {
        h.post {
            try { egl = Egl(induk, true); pelukis = PelukisStabil(); pelukisTanda = PelukisTanda() } catch (e: RuntimeException) { Log.w("KameraPro", "Konteks GPU layar", e); bisa = false }
        }
    }

    /**
     * Serahkan bingkai terbaru untuk digambar di [permukaan]. Dari utas gambar; permukaannya tidak boleh sedang dipakai di sana.
     * Mengembalikan false bila utas ini belum siap: bingkainya hanya dipakai untuk pemanasan, dan layarnya harus digambar pemanggil.
     */
    fun kirim(b: Bahan, permukaan: EGLSurface, lebar: Int, tinggi: Int): Boolean {
        if (!hangat) { h.post { panaskan(b) }; return false }
        val buang = synchronized(kunci) {
            val lama = berikut
            berikut = b; ke = permukaan; this.lebar = lebar; this.tinggi = tinggi
            lama
        }
        buang?.usai?.invoke()
        if (!aktif) { aktif = true; h.post { tempatkan(); zoom.lupakan() } }
        h.post(::segera)
        return true
    }

    /**
     * Gambar yang baru jadi langsung dilukis. Dulu ia menunggu detak layar berikutnya dulu, dan baru tampil satu detak sesudah itu lagi: di layar
     * 60 Hz terlambat sampai 17 ms tanpa guna. Selama zoom bergerak detaknya tetap diikuti, supaya langkahnya rata.
     */
    private fun segera() {
        if (synchronized(kunci) { berikut } == null) return // sudah dilukis bersama kiriman sebelumnya
        if (dijadwalkan || !aktif || zoom.bergerak || !lukis(System.nanoTime())) jadwalkan()
    }

    /** Zoom baru saja diminta: mulai menggambar tanpa menunggu bingkai berikutnya. */
    fun bangun() { if (aktif) h.post(::jadwalkan) }

    /** Lepaskan permukaan layar dan bingkainya. Setelah ini permukaannya boleh dipakai utas pemanggil. */
    fun berhenti() {
        if (!aktif) return
        aktif = false
        val selesai = CountDownLatch(1)
        h.postAtFrontOfQueue { try { lepaskan() } finally { selesai.countDown() } }
        if (!selesai.await(2, TimeUnit.SECONDS)) Log.w("KameraPro", "Utas layar belum melepas layarnya")
    }

    fun tutup() {
        berhenti()
        h.post { if (egl != null) { buangPagar(); egl?.tutup() }; egl = null }
        utas.quitSafely()
    }

    private fun antre(): Long = try { Prosesor.antre() } catch (e: Throwable) { 0L }
    private fun tempatkan() { try { berbeda = Prosesor.tempatkan(null, pilihan.diCepat) != 0L } catch (e: Throwable) { Log.w("KameraPro", "Inti cepat", e) } }

    /** Sekitar sedetik sekali: berapa lama utas ini mengantre, dan apakah lebih baik pindah; lihat [PilihanInti]. */
    private fun timbangInti() {
        intiLayar.tandai()
        if (++dilukis < 30 || SystemClock.elapsedRealtime() - sejakAntrean < 1000) return
        val kini = try { File("/proc/self/task/${Process.myTid()}/schedstat").readText().trim().split(' ').map { it.toLong() }.toLongArray() } catch (e: Exception) { return }
        val n = dilukis; val lalu = antrean; val lamanya = SystemClock.elapsedRealtime() - sejakAntrean
        dilukis = 0; antrean = kini; sejakAntrean = SystemClock.elapsedRealtime()
        val di = intiLayar.pada("rata")
        if (lalu.size < 2 || lamanya > 4000) return
        val jalan = (kini[0] - lalu[0]) / 1e6f / n; val antre = (kini[1] - lalu[1]) / 1e6f / n
        if (berbeda && pilihan.lapor(sejakAntrean, antre, jalan)) tulis("layar mengantre %.1f ms dan berjalan %.1f ms tiap gambar%s, pindah ke %s".format(Locale.ROOT, antre, jalan, di.removePrefix("rata"), if (pilihan.diCepat) "inti cepat" else "semua inti"))
        tempatkan() // diulang juga bila tidak pindah: Android menghapusnya bila pembagian intinya berubah
    }

    private fun panaskan(b: Bahan) {
        try {
            val e = egl ?: return
            if (hangat) return
            e.pakaiKosong()
            tunggu(b)
            pelukis.gambar(b.salinan, b.h, Arah.LAYAR, 64, 64, 0, b.filter, b.kuat, b.detik, false)
            pelukisTanda.gambar(Tanda(0.5f, 0.5f, 0.1f), 1f, 64, 64)
            GLES30.glFinish()
            hangat = true
        } catch (e: RuntimeException) { Log.w("KameraPro", "Pemanasan layar", e); bisa = false } finally { utama.post(b.usai) }
    }

    private fun tunggu(b: Bahan) { if (b.pagar != 0L) GLES30.glWaitSync(b.pagar, 0, GLES30.GL_TIMEOUT_IGNORED) }

    private fun lepaskan() {
        val b = synchronized(kunci) { berikut.also { berikut = null; ke = null } }
        b?.let { utama.post(it.usai) }
        val e = egl
        if (e != null && dipegang != null) { GLES30.glFinish(); e.pakaiKosong() }
        dipegang = null
        buangPagar()
        kini?.let { utama.post(it.usai) }
        kini = null
        lalu = 0L
    }

    private fun buangPagar() { if (pagarKini != 0L) GLES30.glDeleteSync(pagarKini); pagarKini = 0L }

    private fun jadwalkan() {
        if (dijadwalkan || !aktif) return
        dijadwalkan = true
        Choreographer.getInstance().postFrameCallback(detak)
    }

    private val detak: Choreographer.FrameCallback = Choreographer.FrameCallback { saat ->
        dijadwalkan = false
        if (aktif && !lukis(saat)) jadwalkan()
    }

    /** False bila gambar sebelumnya baru saja dilukis: tunggu detak berikutnya. */
    private fun lukis(saat: Long): Boolean {
        // Layar 120 Hz cukup digambar 60 kali per detik. Bila GPU-nya sedang penuh, lebih jarang lagi, supaya rekamannya tidak ikut tertahan
        if (lalu != 0L && saat - lalu < maxOf(11_000_000L, lama * 3 / 2)) return false
        val mulai = System.nanoTime()
        val antreMula = antre()
        menunggu = 0L
        try { gambar(saat); gagal = 0 } catch (e: RuntimeException) {
            Log.w("KameraPro", "Menggambar layar", e)
            if (++gagal > 20) bisa = false
        }
        // Mengantre prosesor bukan tanda GPU-nya penuh. Dulu ikut dihitung: satu gambar yang terlambat membuat beberapa berikutnya sengaja dijarangkan
        lama += (minOf(System.nanoTime() - mulai - menunggu - (antre() - antreMula), 200_000_000L).coerceAtLeast(0L) - lama) / 4
        timbangInti()
        if (zoom.bergerak || synchronized(kunci) { berikut != null }) jadwalkan()
        return true
    }

    private fun gambar(saat: Long) {
        val e = egl ?: return
        val tujuan: EGLSurface; val l: Int; val t: Int; val baru: Bahan?
        synchronized(kunci) { tujuan = ke ?: return; l = lebar; t = tinggi; baru = berikut; berikut = null }
        val lama = if (baru != null) kini else null
        val pagarLama = if (lama != null) pagarKini.also { pagarKini = 0L } else 0L
        if (baru != null) kini = baru
        val b = kini ?: return
        if (dipegang !== tujuan) {
            if (!e.pakai(tujuan)) { Log.w("KameraPro", "Layar tidak bisa dipakai"); buang(lama, pagarLama); return }
            dipegang = tujuan
        }
        lalu = saat
        // Yang digambar sekarang baru terlihat satu atau dua detak lagi; ambil zoom untuk saat itu supaya jaraknya rata
        val s = jam(saat)
        val g = gerak.titik(s)
        val z = zoom.pada(s, g, b.terlebar)
        val r = z / b.tampil
        val m = if (abs(r - 1f) < 0.0005f) b.h else { IntiStabil.zoomkan(inti, b.id, r, b.h, hasil); hasil }
        if (baru != null) tunggu(b)
        pelukis.gambar(b.salinan, m, Arah.LAYAR, l, t, 0, b.filter, b.kuat, b.detik, false)
        b.tanda?.let { pelukisTanda.gambar(it, r, l, t) }
        if (pagarKini != 0L) GLES30.glDeleteSync(pagarKini)
        pagarKini = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        e.tampilkan(tujuan)
        catatan.catat(System.nanoTime(), zoom.bergerak, z, g.diminta, s, System.nanoTime() - b.waktu, antre())
        buang(lama, pagarLama)
    }

    /** Tempat bingkai lama baru boleh diisi lagi setelah GPU selesai membacanya. */
    private fun buang(b: Bahan?, pagar: Long) {
        if (pagar != 0L) {
            val mulai = System.nanoTime()
            GLES30.glClientWaitSync(pagar, GLES30.GL_SYNC_FLUSH_COMMANDS_BIT, 100_000_000L)
            menunggu += System.nanoTime() - mulai
            GLES30.glDeleteSync(pagar)
        }
        if (b != null) utama.post(b.usai)
    }
}

/** Tanda objek yang diikuti fokus Sinematik: letaknya di layar (0..1 dari kiri atas) dan setengah sisinya dibanding lebar layar. */
class Tanda(val x: Float, val y: Float, val sisi: Float)

/**
 * Empat siku di sekeliling objeknya. Dulu tanda ini View biasa: setiap kali objeknya bergeser seluruh tampilan aplikasi digambar ulang 30 kali
 * per detik, seperenam dari beban prosesornya (log 7.9), dan tandanya selalu tertinggal di belakang gambarnya. Di sini ia dilukis bersama
 * gambarnya sendiri. Dipakai dari satu konteks GPU saja.
 */
class PelukisTanda {
    private val program = Program(TANDA)

    /** [r] = berapa kali lebih besar zoomnya sekarang dibanding saat letak tandanya dihitung. */
    fun gambar(t: Tanda, r: Float, lebar: Int, tinggi: Int) {
        val x = (0.5f + (t.x - 0.5f) * r).coerceIn(0f, 1f) * lebar
        val y = (1f - (0.5f + (t.y - 0.5f) * r).coerceIn(0f, 1f)) * tinggi
        val s = t.sisi * lebar
        val luar = (s * 1.2f + 2f).toInt()
        program.mulai(lebar, tinggi, Arah.LAYAR)
        GLES30.glUniform4f(program.u("uTanda"), x, y, s, lebar.toFloat())
        GLES30.glUniform1f(program.u("uTinggi"), tinggi.toFloat())
        // Hanya petak di sekeliling tandanya yang disentuh
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(x.toInt() - luar, y.toInt() - luar, 2 * luar, 2 * luar)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        program.lukis()
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private companion object {
        /** uTanda = titik tengah (piksel, dari kiri bawah), setengah sisi, lebar layar. Garis tepinya gelap supaya terlihat di gambar yang terang. */
        const val TANDA = """#version 300 es
precision highp float; in vec2 vP; out vec4 o; uniform vec4 uTanda; uniform float uTinggi;
void main(){
  vec2 p = abs(vP*vec2(uTanda.w, uTinggi) - uTanda.xy);
  float s = uTanda.z, k = s*0.65, tebal = max(s*0.035, 0.7);
  float d = min(length(vec2(p.x - clamp(p.x, k, s), p.y - s)), length(vec2(p.x - s, p.y - clamp(p.y, k, s))));
  float terang = 1.0 - smoothstep(tebal - 0.5, tebal + 0.5, d), gelap = 0.4*(1.0 - smoothstep(tebal*1.9 - 0.5, tebal*1.9 + 0.5, d));
  o = vec4(vec3(1.0, 0.784, 0.29)*terang, terang + gelap*(1.0 - terang));
}"""
    }
}
