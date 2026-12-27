package id.tjktskamuda.kamerav60pro

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.abs

/** Hitungan penstabil dalam C++, lihat cpp/stabil.cpp. */
object IntiStabil {
    const val BARIS = 9
    const val HASIL = 9 * BARIS + 7
    /** Ukuran gambar kecil untuk mengukur sisa goyangan. */
    const val L = 120
    const val T = 160
    init { System.loadLibrary("fokus") }
    external fun buat(): Long
    external fun hapus(a: Long)
    external fun giroskop(a: Long, t: Long, x: Float, y: Float, z: Float)
    external fun percepatan(a: Long, t: Long, x: Float, y: Float, z: Float)
    external fun bingkai(a: Long, id: Long, waktu: DoubleArray, luas: FloatArray, lensa: Int, kecil: ByteBuffer?, cx: Float, cy: Float)
    external fun ukur(a: Long, id: Long, kecil: ByteBuffer, cx: Float, cy: Float)
    /** Sama, dengan [peta] fokus Sinematik bingkai itu ([l] x [t]), supaya benda yang difokuskan yang dibuat diam. */
    external fun ukurFokus(a: Long, id: Long, kecil: ByteBuffer, cx: Float, cy: Float, peta: ByteBuffer, l: Int, t: Int)
    external fun hitung(a: Long, jalur: Int, id: Long, cara: Int, miring: Float, depan: Float, ax: Float, ay: Float, o: FloatArray): Boolean
    /** Gambar cadangan untuk bingkai pengisi [id]. */
    external fun ganti(a: Long, id: Long, waktu: Double, hx: Float, hy: Float, lx: Float, ly: Float)
    /** Bingkai pengisi [id]: isinya digeser sejauh (x, y), gambar cadangannya (hx, hy), dan gambarnya milik [asal] bingkai sesudahnya. */
    external fun geser(a: Long, id: Long, x: Float, y: Float, hx: Float, hy: Float, asal: Int, asalCadangan: Int)
    /** Hasil [hitung] untuk layar, dilihat pada zoom [r] kali lebih besar. Boleh dari utas mana pun. */
    external fun zoomkan(a: Long, id: Long, r: Float, dari: FloatArray, o: FloatArray)
    external fun ulang(a: Long, jalur: Int)
    external fun petakan(a: Long, p: FloatArray, balik: Boolean)
    external fun ingat(a: Long, lensa: Int, jam: Float, skala: Float)
    external fun keadaan(a: Long, lensa: Int, k: FloatArray)
    /** Rangkuman rekaman sejak dipanggil terakhir kali, lihat stabil_rangkum. */
    external fun rangkum(a: Long, k: FloatArray)
}

/** Membaca giroskop dan akselerometer selama mode video, lalu meneruskannya ke [IntiStabil]. */
class Gerak(ctx: Context, val buku: BukuWarna) : SensorEventListener {
    private val pengelola = ctx.getSystemService(SensorManager::class.java)
    private val giroskop = pengelola?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val percepatan = pengelola?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val inti: Long = if (giroskop == null || percepatan == null) 0L else try { IntiStabil.buat() } catch (e: Throwable) {
        Log.e("KameraPro", "Inti penstabil", e); 0L
    }
    /** HP ini bisa menstabilkan video. */
    val ada get() = inti != 0L

    private val utas by lazy { HandlerThread("gerak", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() } }
    private var nyala = false
    private val dikenal = HashSet<Int>()

    fun nyalakan(ya: Boolean) {
        if (!ada || nyala == ya) return
        nyala = ya
        if (ya) {
            val h = Handler(utas.looper)
            for (s in listOf(giroskop, percepatan)) pengelola?.registerListener(this, s, if (s === giroskop) 2500 else 5000, 0, h)
        } else {
            pengelola?.unregisterListener(this)
            simpan()
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        // Jam sensor seharusnya sama dengan elapsedRealtime; sebagian HP memakai jam yang berhenti saat tidur
        val boot = SystemClock.elapsedRealtimeNanos()
        val beda = boot - System.nanoTime()
        val t = if (abs(boot - e.timestamp) <= abs(boot - (e.timestamp + beda))) e.timestamp else e.timestamp + beda
        val v = e.values
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) { catat(t, v[0], v[1]); IntiStabil.giroskop(inti, t, v[0], v[1], v[2]) }
        else IntiStabil.percepatan(inti, t, v[0], v[1], v[2])
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

    // Jumlah putaran sejak awal, untuk mengetahui seberapa jauh HP berputar di antara dua saat
    private val saat = LongArray(1024)
    private val putarX = DoubleArray(1024)
    private val putarY = DoubleArray(1024)
    private var ke = 0

    private fun catat(t: Long, x: Float, y: Float) = synchronized(saat) {
        val dt = (t - saat[ke]) / 1e9
        val i = (ke + 1) and 1023
        val sah = dt > 0 && dt < 0.1
        putarX[i] = putarX[ke] + if (sah) x * dt else 0.0
        putarY[i] = putarY[ke] + if (sah) y * dt else 0.0
        saat[i] = t
        ke = i
    }

    /**
     * Jumlah perpindahan isi gambar sejak awal, seperti [geseran]. Selisih dua hasilnya berlaku untuk belasan detik.
     */
    fun jumlahGeseran(): Pair<Float, Float> = synchronized(saat) { putarY[ke].toFloat() to -putarX[ke].toFloat() }

    /**
     * Perpindahan isi gambar (tangen; x ke kanan, y ke atas) karena HP berputar dari saat [dari] ke [sampai], menurut jam sensor.
     * Nol bila giroskop tidak ada atau waktunya sudah terlalu lama.
     */
    fun geseran(dari: Long, sampai: Long): Pair<Float, Float> = synchronized(saat) {
        fun cari(t: Long): Int {
            var i = ke
            repeat(1023) { if (saat[i] <= t || saat[i] == 0L) return i; i = (i - 1) and 1023 }
            return i
        }
        if (dari <= 0L || saat[ke] == 0L || abs(saat[ke] - sampai) > 1_500_000_000L || abs(sampai - dari) > 2_000_000_000L) return 0f to 0f
        val a = cari(dari)
        val b = cari(sampai)
        if (saat[a] == 0L || saat[b] == 0L) return 0f to 0f
        (putarY[b] - putarY[a]).toFloat() to -(putarX[b] - putarX[a]).toFloat()
    }

    /** Selisih jam dan panjang fokus sebenarnya dipelajari saat dipakai, lalu diingat untuk berikutnya. */
    fun kenali(lensa: Int) {
        if (!dikenal.add(lensa)) return
        val v = buku.baca("stabil_$lensa")?.split(';')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 2 && it.all(Float::isFinite) } ?: return
        IntiStabil.ingat(inti, lensa, v[0], v[1])
    }

    private fun simpan() {
        val k = FloatArray(6)
        for (l in dikenal) { IntiStabil.keadaan(inti, l, k); buku.tulis("stabil_$l", "${k[0]};${k[2]}") }
    }

    /** Koreksi panjang fokus yang sudah dipelajari untuk lensa ini. */
    fun fokus(lensa: Int): Float { if (!ada) return 1f; val k = FloatArray(6); IntiStabil.keadaan(inti, lensa, k); return k[2] }

    fun catatan(lensa: Int): String {
        val k = FloatArray(6)
        IntiStabil.keadaan(inti, lensa, k)
        return "giroskop ${k[5].toInt()}/detik, jam ${"%.1f".format(k[0])} ms, cocok ${"%.2f".format(k[1])}, fokus ${"%.3f".format(k[2])}"
    }

    fun tutup() {
        nyalakan(false)
        if (ada) utas.quitSafely()
        // Intinya sengaja tidak dihapus: utas gambar mungkin masih memakainya sampai proses berakhir.
    }
}

/** Bingkai yang sudah disalin (terang dan warna terpisah). Letaknya dihitung di [VERTEX_STABIL]. */
private const val STABIL = """#version 300 es
precision highp float; precision highp int; precision highp sampler2D;
in vec2 vP; in vec2 vT; out vec4 o;
uniform sampler2D uY; uniform sampler2D uUV; uniform vec2 uUkuran; uniform float uTajam;
""" + WARNA + """
// Catmull-Rom lima ketukan: gambar yang digeser pecahan piksel tetap tajam
float terang(vec2 s){
  if (uTajam < 0.5) return texture(uY, s).r;
  vec2 uk = vec2(textureSize(uY, 0)), p = s*uk, t = floor(p - 0.5) + 0.5, f = p - t;
  vec2 w0 = f*(-0.5 + f*(1.0 - 0.5*f)), w1 = 1.0 + f*f*(-2.5 + 1.5*f), w2 = f*(0.5 + f*(2.0 - 1.5*f)), w3 = f*f*(-0.5 + 0.5*f);
  vec2 w = w1 + w2, a = (t - 1.0)/uk, b = (t + w2/w)/uk, c = (t + 2.0)/uk;
  float j = texture(uY, vec2(b.x, a.y)).r*w.x*w0.y + texture(uY, vec2(a.x, b.y)).r*w0.x*w.y + texture(uY, b).r*w.x*w.y
          + texture(uY, vec2(c.x, b.y)).r*w3.x*w.y + texture(uY, vec2(b.x, c.y)).r*w.x*w3.y;
  return j/(w.x*w0.y + w0.x*w.y + w.x*w.y + w3.x*w.y + w.x*w3.y);
}
void main(){
  vec2 w = texture(uUV, vT).rg - 0.50196;
  float y = terang(vT);
  vec3 c = clamp(vec3(y + 1.5748*w.g, y - 0.18732*w.r - 0.46812*w.g, y + 1.8556*w.r), 0.0, 1.0);
  if (uLook > 0.001) c = mix(c, applyLook(c, vec2(vP.x, 1.0 - vP.y), uUkuran), uLook);
  o = vec4(c, 1.0);
}"""

/** Bingkai yang masih berada di buffer kamera. Rumus koreksi warnanya sama dengan [Pelukis]. */
private const val LANGSUNG = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float; precision highp int;
in vec2 vP; in vec2 vT; out vec4 o; uniform vec2 uNada;
uniform samplerExternalOES uGambar; uniform vec2 uUkuran; uniform float uTajam; uniform float uAlfa; uniform bool uSamakan;
""" + SAMAKAN + WARNA + REDAM + """
vec3 ambil(vec2 s){
  if (uTajam < 0.01) return texture(uGambar, s).rgb;
  vec2 uk = vec2(textureSize(uGambar, 0)), p = s*uk, t = floor(p - 0.5) + 0.5, f = p - t;
  vec2 w0 = f*(-0.5 + f*(1.0 - 0.5*f)), w1 = 1.0 + f*f*(-2.5 + 1.5*f), w2 = f*(0.5 + f*(2.0 - 1.5*f)), w3 = f*f*(-0.5 + 0.5*f);
  vec2 w = w1 + w2, a = (t - 1.0)/uk, b = (t + w2/w)/uk, c = (t + 2.0)/uk;
  vec3 j = texture(uGambar, vec2(b.x, a.y)).rgb*w.x*w0.y + texture(uGambar, vec2(a.x, b.y)).rgb*w0.x*w.y + texture(uGambar, b).rgb*w.x*w.y
         + texture(uGambar, vec2(c.x, b.y)).rgb*w3.x*w.y + texture(uGambar, vec2(b.x, c.y)).rgb*w.x*w3.y;
  j = clamp(j/(w.x*w0.y + w0.x*w.y + w.x*w.y + w3.x*w.y + w.x*w3.y), 0.0, 1.0);
  return uTajam > 0.99 ? j : mix(texture(uGambar, s).rgb, j, uTajam);
}
void main(){
  vec3 c = ambil(vT);
  if (uDerau > 0.0) c = bersih(vT, c);
  c = clamp((c - uNada.x)*uNada.y, 0.0, 1.0);
  if (uSamakan) c = samakan(c);
  if (uLook > 0.001) c = mix(c, applyLook(c, vec2(vP.x, 1.0 - vP.y), uUkuran), uLook);
  o = vec4(c, uAlfa);
}"""

/** Gambar kecil tanpa bintik: tiap titik merata-rata 6 x 6 contoh di petaknya. */
private const val KECIL = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vP; out vec4 o;
uniform samplerExternalOES uGambar; uniform mat4 uSumber; uniform vec2 uPotong;
void main(){
  vec3 c = vec3(0.0);
  for (int j = 0; j < 6; j++) for (int i = 0; i < 6; i++) {
    vec2 s = (vP + (vec2(i, j) - 2.5)/6.0/vec2(${IntiStabil.L}.0, ${IntiStabil.T}.0) - 0.5)*uPotong + 0.5;
    c += texture(uGambar, (uSumber*vec4(s, 0.0, 1.0)).xy).rgb;
  }
  o = vec4(c/36.0, 1.0);
}"""

/**
 * Gambar satu lensa pada sebuah bingkai, masih di buffer kameranya. [bagianX], [bagianY] = bagian gambar yang ditempati penampung,
 * [geserX], [geserY] = pergeseran isinya, lihat [Sejajar].
 */
class Lapisan(val gambar: GambarKamera, val matriks: FloatArray, val bagianX: Float, val bagianY: Float, val geserX: Float, val geserY: Float, val alfa: Float, val koreksi: Koreksi, val nada: Nada, val lengkung: Lengkungan? = null) {
    /** Gambar yang sama pada zoom [r] kali lebih besar. */
    fun untuk(r: Float) = Lapisan(gambar, matriks, bagianX / r, bagianY / r, geserX, geserY, alfa, koreksi, nada, lengkung)
    fun pudar(a: Float) = Lapisan(gambar, matriks, bagianX, bagianY, geserX, geserY, a, koreksi, nada, lengkung)
}

/** Menggambar bingkai yang masih di buffer kameranya, atau salinannya. Tiap utas GPU memakai miliknya sendiri. */
class PelukisStabil {
    private val program = Program(LANGSUNG, VERTEX_STABIL)
    private val programSalinan by lazy(LazyThreadSafetyMode.NONE) { Program(STABIL, VERTEX_STABIL) }
    private val peta = PetaWarna()

    /**
     * Hitung petanya sebelum permukaan tujuannya dipakai. Berganti sasaran di tengah menggambar membuat GPU HP menyimpan dan membaca
     * ulang seluruh gambarnya.
     */
    fun siapkan(lapisan: List<Lapisan>, derau: (GambarKamera) -> Float) = lapisan.forEach { peta(it.gambar, derau(it.gambar)) }
    private fun peta(g: GambarKamera, besar: Float) = if (besar > 0f) peta.untuk(g, g.waktu, g.tekstur, besar) else 0

    fun gambar(k: Penstabil.Salinan, h: FloatArray, arah: Arah, lebar: Int, tinggi: Int, cermin: Int, filter: Filter, kuat: Float, waktu: Float, tajam: Boolean) {
        val p = programSalinan
        p.mulai(lebar, tinggi, arah)
        p.tekstur(0, k.y.tekstur, "uY")
        p.tekstur(1, k.uv.tekstur, "uUV")
        GLES30.glUniformMatrix4fv(p.u("uSumber"), 1, false, SATUAN, 0)
        GLES30.glUniform2f(p.u("uPotong"), 1f, 1f)
        p.lukisStabil(h, arah, lebar, tinggi, cermin, filter, kuat, waktu, if (tajam) 1f else 0f)
    }

    /** @param h hasil hitungan [IntiStabil.hitung]. @param derau besar bintik tiap gambar, 0 = sudah bersih */
    fun gambar(lapisan: List<Lapisan>, h: FloatArray, arah: Arah, lebar: Int, tinggi: Int, cermin: Int, filter: Filter, kuat: Float, waktu: Float, tajam: Boolean, derau: (GambarKamera) -> Float) {
        val p = program
        val n = 9 * IntiStabil.BARIS
        siapkan(lapisan, derau)
        for (l in lapisan) {
            val besar = derau(l.gambar)
            val perbesaran = maxOf(lebar, tinggi) / (l.gambar.asal.lebar * l.bagianY * h[n + 5] / h[n + 2])
            val r = if (besar > 0f) Redaman(besar, peta(l.gambar, besar), jangkauan(arah, perbesaran), ketukan(arah), l.koreksi.bayang) else null
            p.mulai(lebar, tinggi, arah)
            p.redam(r)
            p.tekstur(0, l.gambar.tekstur, "uGambar", android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
            GLES30.glUniformMatrix4fv(p.u("uSumber"), 1, false, l.matriks, 0)
            GLES30.glUniform2f(p.u("uPotong"), l.bagianX, l.bagianY)
            GLES30.glUniform2f(p.u("uGeser"), l.geserX, l.geserY)
            p.lengkung(l.lengkung, l.bagianX, l.bagianY)
            GLES30.glUniform1f(p.u("uAlfa"), l.alfa)
            GLES30.glUniform2f(p.u("uNada"), l.nada.geser, l.nada.kali)
            p.samakan(l.koreksi)
            GLES30.glUniform1i(p.u("uSamakan"), if (l.koreksi == Koreksi.NETRAL) 0 else 1)
            if (l.alfa < 1f) { GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE) }
            p.lukisStabil(h, arah, lebar, tinggi, cermin, filter, kuat, waktu, if (tajam) penajaman(besar) else 0f)
            if (l.alfa < 1f) GLES30.glDisable(GLES30.GL_BLEND)
        }
    }
}

/** Jarak dan banyaknya ketukan peredam bintik. Titik di layar mewakili beberapa titik gambar, jadi ketukannya cukup empat. */
fun jangkauan(arah: Arah, perbesaran: Float) = if (arah == Arah.LAYAR) jangkauanLayar(perbesaran) else jangkauanRedam(perbesaran)
fun ketukan(arah: Arah) = if (arah == Arah.LAYAR) 4 else 8

private val SATUAN = FloatArray(16) { if (it % 5 == 0) 1f else 0f }

/** Bagian yang sama untuk bingkai langsung dan salinan. */
private fun Program.lukisStabil(h: FloatArray, arah: Arah, lebar: Int, tinggi: Int, cermin: Int, filter: Filter, kuat: Float, waktu: Float, tajam: Float) {
    GLES30.glUniformMatrix3fv(u("uM[0]"), IntiStabil.BARIS, true, h, 0)
    val n = 9 * IntiStabil.BARIS
    GLES30.glUniform1f(u("uSapu"), h[n])
    GLES30.glUniform2f(u("uLuas"), h[n + 1], h[n + 2])
    GLES30.glUniform1f(u("uSisi"), h[n + 3])
    GLES30.glUniform2f(u("uKeluar"), h[n + 4], h[n + 5])
    GLES30.glUniform1f(u("uCermin"), cermin.toFloat())
    GLES30.glUniform1f(u("uTajam"), tajam)
    ukuran(lebar, tinggi, arah)
    filter(filter, kuat, waktu)
    lukisKisi()
}

/** Zoom terlebar di layar sedikit lebih sempit daripada isi gambarnya, supaya penstabil masih punya ruang untuk membetulkan arahnya. */
private const val SELA_TEPI = 1.1f

/**
 * Menyimpan beberapa bingkai terakhir di GPU, lalu menggambarnya ulang dari arah kamera khayal yang halus.
 * Layar memakai bingkai terbaru supaya tidak terasa lambat, sedangkan rekaman tertunda beberapa bingkai supaya
 * jalurnya tahu gerakan yang akan datang. Dipanggil dari utas GPU.
 */
class Penstabil(private val gerak: Gerak, private val pengembalian: Pengembalian, private val egl: Egl, private val pembaca: Handler) {
    /** Salinan: terang ukuran penuh dan warna setengah ukuran, seperti video, supaya hemat memori. */
    class Salinan(l: Int, t: Int) {
        val y = Kanvas(l, t, listOf(GLES30.GL_R8))
        val uv = Kanvas(l / 2, t / 2, listOf(GLES30.GL_RG8))
        /** Banyaknya bingkai yang masih dibaca [UtasRekam] dari sini. Satu salinan bisa dipakai beberapa bingkai, lihat [ulangi]. */
        var dikirim = 0
        fun hapus() { y.hapus(); uv.hapus() }
    }

    /** Satu bingkai: buffer kamera yang ditahan ([lapisan]), atau salinannya bila sumbernya tidak bisa ditahan. */
    class Slot(val salinan: Salinan?, var lapisan: List<Lapisan>? = null) {
        /** Untuk bingkai pengisi: gambar tetangga satunya, dipakai bila yang utama tidak memuat bagian yang harus tampil. */
        var cadangan: List<Lapisan>? = null
        /** Sama, untuk bingkai yang berupa salinan. */
        var salinanCadangan: Salinan? = null
        fun salinanDari(h: FloatArray) = if (h[IntiStabil.HASIL - 1] > 0.5f) salinanCadangan ?: salinan else salinan
        /** Sedang digambar oleh [UtasRekam]. */
        var dikirim = false
        var id = -1L
        var waktu = 0L
    }

    /** Letak dan waktu satu bingkai. Luas dalam tangen, setengah lebar dan setengah tinggi. */
    class Letak(
        val waktu: Double, val tampil: Double, val sapuan: Double, val hx: Float, val hy: Float, val lx: Float, val ly: Float,
        val sensor: Float, val sisi: Float, val lensa: Int, val kecil: ByteBuffer?, val cx: Float, val cy: Float, val ax: Float, val ay: Float,
        /** Bagian gambar lensa yang ditempati penampung, untuk memetakan ketukan. */
        val bagianX: Float, val bagianY: Float,
        /** Luas yang berisi gambar, terlepas dari ukuran penampungnya. */
        val batasX: Float, val batasY: Float,
        /** Sejauh mana isinya sedang digeser supaya sejajar dengan lensa lain, lihat [Sejajar]. */
        val isiX: Float = 0f, val isiY: Float = 0f,
    ) {
        /** Gambar yang sama, ditayangkan pada saat [tampil] dengan zoom [r] kali lebih besar. */
        fun untuk(r: Float, tampil: Double) = Letak(waktu, tampil, sapuan, hx / r, hy / r, minOf(hx / r, batasX), minOf(hy / r, batasY),
            sensor, sisi, lensa, null, cx, cy, ax / r, ay / r, bagianX / r, bagianY / r, batasX, batasY, isiX, isiY)

        /** Zoom terkecil yang masih tertutup seluruhnya oleh isi salinannya. */
        val ruang get() = maxOf(ax / lx, ay / ly)

        /** Seperti [untuk], tetapi untuk salinan: gambarnya tidak dipotong ulang, jadi pandangannya tidak boleh lebih lebar dari isinya. */
        fun lihat(r: Float, tampil: Double): Letak {
            val q = maxOf(r, ruang)
            return Letak(waktu, tampil, sapuan, hx, hy, lx, ly, sensor, sisi, lensa, null, cx, cy, ax / q, ay / q, bagianX, bagianY, batasX, batasY, isiX, isiY)
        }
    }

    /** Lihat [GeserIsian]. Dua lensa yang berbeda sudah sejajar satu sama lain tepat ketika berganti, jadi di antaranya tidak ada geseran. */
    fun geser(a: Letak, b: Letak, x: Float, dariBaru: Boolean, sesudah: Int) =
        if (a.lensa == b.lensa && a.sisi == b.sisi) GeserIsian(a.isiX, a.isiY, b.isiX, b.isiY, x, dariBaru, sesudah) else GeserIsian(0f, 0f, 0f, 0f, x, dariBaru, sesudah)

    private var susunan: SusunanStabil? = null
    private val slot = ArrayList<Slot>()
    private var batas = Int.MAX_VALUE
    private var idKe = 0L
    private var terakhir: Slot? = null
    private var letakAkhir: Letak? = null
    private val antre = ArrayDeque<Pair<Slot, Letak>>()
    private var merekam = false
    private val pelukis by lazy(LazyThreadSafetyMode.NONE) { PelukisStabil() }
    private val pengecil by lazy(LazyThreadSafetyMode.NONE) { Program(KECIL) }
    private val kanvasKecil by lazy(LazyThreadSafetyMode.NONE) { KanvasBitmap(IntiStabil.L, IntiStabil.T) }
    private val waktu = DoubleArray(3)
    private val luas = FloatArray(7)
    private val hasil = FloatArray(IntiStabil.HASIL)

    /** Kemiringan acuan kunci horizon (derajat, searah jarum jam seperti sudut HP). */
    var sudut = 0

    val siap get() = terakhir != null
    /** Bingkainya berupa salinan, bukan gambar kamera yang ditahan. */
    val menyalin get() = terakhir?.salinan != null

    /** Pasang ukuran baru; bingkai lama dibuang bila ukurannya berbeda. */
    fun susun(s: SusunanStabil) {
        val lama = susunan
        if (s == lama || merekam) return
        if (lama == null || lama.lebar != s.lebar || lama.tinggi != s.tinggi) hapusSlot()
        if (lama?.cara != s.cara) IntiStabil.ulang(gerak.inti, 0)
        susunan = s
    }

    /** Penstabil dimatikan: bebaskan memorinya. */
    fun kosongkan() {
        if (susunan == null) return
        hapusSlot()
        susunan = null
    }

    /** Kembalikan buffer kameranya bila bingkai ini tidak lagi menunggu rekaman dan tidak sedang tampil. */
    private fun lepas(s: Slot?) {
        val l = s?.lapisan ?: return
        if (s === terakhir || s.dikirim || antre.any { it.first === s }) return
        s.lapisan = null
        l.forEach { pengembalian.lepas(it.gambar) }
        s.cadangan?.forEach { pengembalian.lepas(it.gambar) }
        s.cadangan = null
    }

    private fun kosongkanAntre() {
        val s = antre.map { it.first }
        antre.clear()
        s.forEach(::lepas)
    }

    /** Mode berikutnya tidak menahan gambar kamera: kembalikan yang masih tampil supaya buffernya bisa dibebaskan. */
    fun lepasTahanan() {
        if (merekam || terakhir?.lapisan == null) return
        val t = terakhir
        terakhir = null
        letakAkhir = null
        lepas(t)
    }

    /** Dipanggil sebelum salinan-salinannya dihapus: yang memakainya di utas lain harus melepasnya dulu. */
    var sebelumHapus: () -> Unit = {}

    private fun hapusSlot() {
        if (slot.isNotEmpty()) sebelumHapus()
        kosongkanAntre()
        val t = terakhir
        terakhir = null
        lepas(t)
        slot.forEach { it.salinan?.hapus() }
        slot.clear()
        letakAkhir = null
        batas = Int.MAX_VALUE
    }

    private fun bebas(s: Slot): Boolean {
        val k = s.salinan ?: return false
        fun pakai(p: Slot?) = p != null && (p.salinan === k || p.salinanCadangan === k)
        return k.dikirim == 0 && !pakai(terakhir) && antre.none { pakai(it.first) }
    }

    private fun kosong(): Slot? {
        slot.firstOrNull(::bebas)?.let { return it }
        val u = susunan ?: return null
        if (slot.size >= palingBanyak(u)) return null
        return tambahSlot(u)
    }

    /** Selain yang ditunda dan yang tampil, ada tempat untuk yang sedang digambar utas perekam. Perekam kadang menahannya sepertiga detik. */
    private fun banyakSlot(u: SusunanStabil) = minOf(batas, u.tunda + 2 + if (besar(u)) 3 else 9)
    /**
     * Sekali-sekali, sekitar satu detik sesudah mulai, perekam V60 berhenti menerima gambar sampai satu detik penuh. Gambar yang datang
     * selama itu disimpan di tempat tambahan, yang baru dibuat saat dibutuhkan dan dibuang lagi sesudah merekam.
     */
    private fun palingBanyak(u: SusunanStabil) = if (merekam && !besar(u)) minOf(batas, banyakSlot(u) + u.fps * 5 / 4) else banyakSlot(u)
    private fun besar(u: SusunanStabil) = maxOf(u.lebar, u.tinggi) > 2600

    /** Buang tempat tambahannya. */
    private fun pangkas() {
        val u = susunan ?: return
        var lebih = slot.size - banyakSlot(u)
        if (lebih > 0) slot.removeAll { s -> (lebih > 0 && bebas(s)).also { if (it) { s.salinan?.hapus(); lebih-- } } }
    }

    private fun tambahSlot(u: SusunanStabil): Slot? {
        while (GLES30.glGetError() != 0) Unit
        val s = try { Slot(Salinan(u.lebar, u.tinggi)) } catch (e: IllegalStateException) { null }
        if (s == null || GLES30.glGetError() == GLES30.GL_OUT_OF_MEMORY) {
            Log.w("KameraPro", "Memori GPU habis setelah ${slot.size} bingkai")
            s?.salinan?.hapus()
            batas = maxOf(2, slot.size)
            return null
        }
        slot += s
        return s
    }

    /** Siapkan satu penampung lagi sebelum merekam. Membuatnya di awal rekaman menahan gambarnya. */
    fun cicil() { val u = susunan ?: return; if (merekam) return; if (slot.size < banyakSlot(u)) tambahSlot(u) else pangkas() }

    /** Gambar kecil dari kamera untuk mengukur sisa goyangan. */
    fun perkecil(tekstur: Int, matriks: FloatArray, potongX: Float, potongY: Float, ke: ByteBuffer) = kanvasKecil.baca(ke) { lukisKecil(tekstur, matriks, potongX, potongY, Arah.BITMAP) }

    private fun lukisKecil(tekstur: Int, matriks: FloatArray, potongX: Float, potongY: Float, arah: Arah, bawah: Int = 0) {
        pengecil.mulai(IntiStabil.L, IntiStabil.T, arah)
        if (bawah > 0) GLES30.glViewport(0, bawah, IntiStabil.L, IntiStabil.T)
        pengecil.tekstur(0, tekstur, "uGambar", android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        GLES30.glUniformMatrix4fv(pengecil.u("uSumber"), 1, false, matriks, 0)
        GLES30.glUniform2f(pengecil.u("uPotong"), potongX, potongY)
        pengecil.lukis()
    }

    private class Bacaan {
        val isi: ByteBuffer = ByteBuffer.allocateDirect(IntiStabil.L * IntiStabil.T * 4)
        @Volatile var bebas = true
    }
    private val bacaan by lazy(LazyThreadSafetyMode.NONE) { List(4) { Bacaan() } }
    private val kirimKecil = lazy(LazyThreadSafetyMode.NONE) { KanvasKirim(egl, IntiStabil.L, IntiStabil.T, pembaca) }
    private val pengukur = Executors.newSingleThreadExecutor()

    /**
     * Ukur sisa goyangan bingkai terakhir tanpa menunggu GPU maupun hitungannya. Hasilnya datang satu atau dua
     * bingkai kemudian, masih jauh sebelum bingkai itu direkam.
     */
    fun ukurNanti(tekstur: Int, matriks: FloatArray, potongX: Float, potongY: Float, cx: Float, cy: Float) {
        val id = (terakhir ?: return).id
        val b = bacaan.firstOrNull { it.bebas } ?: return
        b.bebas = false
        val terkirim = kirimKecil.value.kirim(b.isi, { ada ->
            if (!ada) b.bebas = true
            else try { pengukur.execute { try { IntiStabil.ukur(gerak.inti, id, b.isi, cx, cy) } finally { b.bebas = true } } }
            catch (e: RejectedExecutionException) { b.bebas = true } // penstabil sudah ditutup
        }) { lukisKecil(tekstur, matriks, potongX, potongY, Arah.LAYAR) }
        if (!terkirim) b.bebas = true
    }

    /**
     * Untuk bingkai yang baru direkam belakangan: gambar kecilnya dilukis sekarang ke permukaan yang sedang dipakai, [bawah] titik
     * dari tepi bawahnya, lalu diukur lewat [ukurBacaan].
     */
    fun lukisKecil(tekstur: Int, matriks: FloatArray, potongX: Float, potongY: Float, bawah: Int) = lukisKecil(tekstur, matriks, potongX, potongY, Arah.LAYAR, bawah)

    /** Ukur sisa goyangan bingkai yang terakhir diterima dari gambar kecilnya sendiri. */
    fun ukurBacaan(isi: ByteBuffer, cx: Float, cy: Float, peta: ByteBuffer, selesai: () -> Unit) {
        val id = terakhir?.id ?: return selesai()
        try { pengukur.execute { try { IntiStabil.ukurFokus(gerak.inti, id, isi, cx, cy, peta, Inti.L, Inti.T) } finally { selesai() } } } catch (e: RejectedExecutionException) { selesai() }
    }

    fun tutup() { pengukur.shutdown(); if (kirimKecil.isInitialized()) kirimKecil.value.tutup() }

    /** Terima satu bingkai yang tetap berada di buffer kameranya. */
    fun tahan(l: Letak, waktuRekam: Long, lapisan: List<Lapisan>, letakCadangan: Letak? = null, cadangan: List<Lapisan>? = null, geser: GeserIsian? = null) {
        lapisan.forEach { it.gambar.pemakai++ }
        // Salinan dari susunan sebelumnya tidak dibutuhkan lagi
        if (slot.isNotEmpty()) slot.removeAll { s -> bebas(s).also { if (it) s.salinan?.hapus() } }
        val s = Slot(null, lapisan)
        val c = letakCadangan?.takeIf { cadangan != null && it.lensa == l.lensa && it.sisi == l.sisi }
        if (c != null) { s.cadangan = cadangan; cadangan?.forEach { it.gambar.pemakai++ } }
        masukkan(s, l, waktuRekam, c, geser)
    }

    /**
     * Terima satu bingkai. [lukis] dipanggil dua kali: untuk terang (yuv = 1) lalu warna (yuv = 2).
     * Mengembalikan false bila tidak ada tempat, artinya bingkai ini dilewati.
     * @param sebelum tempat di antara bingkai terakhir dan yang ini, menurut urutannya: letak, zoom terhadap letak itu, saat tayang,
     * waktu rekam, dan apakah memakai gambar yang baru ini. Gambarnya dipakai bersama, tidak disalin lagi.
     */
    fun terima(l: Letak, waktuRekam: Long, sebelum: List<Pengisi> = emptyList(), lukis: (yuv: Int, lebar: Int, tinggi: Int) -> Unit): Boolean {
        val u = susunan ?: return false
        val s = kosong() ?: return false
        val k = checkNotNull(s.salinan)
        k.y.gambari { lukis(1, u.lebar, u.tinggi) }
        k.uv.gambari { lukis(2, u.lebar / 2, u.tinggi / 2) }
        val lama = terakhir?.salinan
        for (p in sebelum) {
            val isi = Slot((if (p.dariBaru) k else lama) ?: continue)
            val c = p.letakCadangan?.takeIf { it.lensa == p.letak.lensa && it.sisi == p.letak.sisi }
            if (c != null) isi.salinanCadangan = if (p.dariBaru) lama else k
            masukkan(isi, p.letak.lihat(p.besar, p.tampil), p.waktu, c.takeIf { isi.salinanCadangan != null }, p.geser)
        }
        masukkan(s, l, waktuRekam)
        return true
    }

    /** @param letakCadangan letak gambar di sisi satunya, atau null bila gambar itu tidak bisa dipakai */
    class Pengisi(val dariBaru: Boolean, val letak: Letak, val besar: Float, val tampil: Double, val waktu: Long, val geser: GeserIsian, val letakCadangan: Letak?)

    private fun masukkan(s: Slot, l: Letak, waktuRekam: Long, cadangan: Letak? = null, geser: GeserIsian? = null) {
        val u = susunan ?: return
        s.id = idKe++
        s.waktu = waktuRekam
        waktu[0] = l.waktu; waktu[1] = l.tampil; waktu[2] = l.sapuan
        luas[0] = l.hx; luas[1] = l.hy; luas[2] = l.lx; luas[3] = l.ly; luas[4] = l.sensor; luas[5] = l.sisi; luas[6] = l.ay
        gerak.kenali(l.lensa)
        IntiStabil.bingkai(gerak.inti, s.id, waktu, luas, l.lensa, l.kecil, l.cx, l.cy)
        if (cadangan != null) IntiStabil.ganti(gerak.inti, s.id, cadangan.waktu, cadangan.hx, cadangan.hy, cadangan.lx, cadangan.ly)
        if (geser != null) IntiStabil.geser(gerak.inti, s.id, geser.x1, geser.y1, geser.x2, geser.y2, geser.asal, geser.asalCadangan)
        val lama = terakhir
        terakhir = s
        letakAkhir = l
        if (merekam) antre += s to l
        lepas(lama)
        if (!IntiStabil.hitung(gerak.inti, 0, s.id, u.cara, miring(), 0f, l.ax, l.ay, hasil)) netral(l)
        hasil.copyInto(hasilLayar)
    }

    private val hasilLayar = FloatArray(IntiStabil.HASIL)
    private fun miring() = -Math.toRadians(sudut.toDouble()).toFloat()

    /** Giroskop belum memberi data: tampilkan apa adanya. */
    private fun netral(l: Letak) {
        for (k in 0 until IntiStabil.BARIS) for (i in 0..8) hasil[k * 9 + i] = if (i % 4 == 0) 1f else 0f
        floatArrayOf(0f, l.hx, l.hy, l.sisi, l.ax, l.ay, 0f).copyInto(hasil, 9 * IntiStabil.BARIS)
    }

    /** Besar bintik pada satu gambar kamera, 0 = sudah diredam oleh kameranya. */
    var derau: (GambarKamera) -> Float = { 0f }
    /** Gambar bingkai terakhir ke layar. [r] = berapa kali lebih besar zoomnya sekarang dibanding saat bingkai itu diterima. */
    fun gambarLayar(lebar: Int, tinggi: Int, filter: Filter, kuat: Float, waktu: Float, r: Float = 1f) {
        val s = terakhir ?: return
        if (r == 1f) { gambar(s, s.lapisan, hasilLayar, Arah.LAYAR, lebar, tinggi, 0, filter, kuat, waktu); return }
        hasilLayar.copyInto(hasilZoom)
        val n = 9 * IntiStabil.BARIS
        for (i in intArrayOf(n + 1, n + 2, n + 4, n + 5)) hasilZoom[i] /= r
        if (s.salinan != null) { hasilZoom[n + 1] = hasilLayar[n + 1]; hasilZoom[n + 2] = hasilLayar[n + 2] } // salinannya tidak ikut dipotong ulang
        gambar(s, s.lapisan?.map { it.untuk(r) }, hasilZoom, Arah.LAYAR, lebar, tinggi, 0, filter, kuat, waktu)
    }
    private val hasilZoom = FloatArray(IntiStabil.HASIL)

    /** Bingkai terakhir untuk [UtasLayar]; null bila bukan salinan. [terima] = (salinan, nomor, letak, zoom terlebar terhadap zoomnya, usai). */
    fun <T> tayang(terima: (Salinan, Long, FloatArray, Float, () -> Unit) -> T): T? {
        val s = terakhir ?: return null
        val k = s.salinanDari(hasilLayar) ?: return null
        k.dikirim++
        return terima(k, s.id, hasilLayar.copyOf(), minOf(1f, (letakAkhir?.ruang ?: 1f) * SELA_TEPI)) { k.dikirim-- }
    }

    private fun tajam(lebar: Int, tinggi: Int) = maxOf(lebar, tinggi) <= 2560 && (susunan?.fps ?: 30) <= 30

    private fun gambar(s: Slot, lapisan: List<Lapisan>?, h: FloatArray, arah: Arah, lebar: Int, tinggi: Int, cermin: Int, filter: Filter, kuat: Float, waktu: Float) {
        val tajam = arah == Arah.PEREKAM && tajam(lebar, tinggi)
        s.salinanDari(h)?.let { pelukis.gambar(it, h, arah, lebar, tinggi, cermin, filter, kuat, waktu, tajam); return }
        pelukis.gambar(lapisan ?: return, h, arah, lebar, tinggi, cermin, filter, kuat, waktu, tajam, derau)
    }

    // ---- Rekaman ----

    fun mulaiRekam() { merekam = true; kosongkanAntre(); if (gerak.ada) IntiStabil.ulang(gerak.inti, 1) }

    /** Satu bingkai yang siap direkam: [lapisan] gambar kamera, atau [salinan]. */
    inner class Siap(private val slot: Slot, val waktu: Long, val h: FloatArray, /** Dari kamera depan, jadi cerminnya berlaku. */ val depan: Boolean) {
        val lapisan = if (h[IntiStabil.HASIL - 1] > 0.5f) slot.cadangan ?: slot.lapisan else slot.lapisan
        val salinan = slot.salinanDari(h)
        fun tajam(lebar: Int, tinggi: Int) = this@Penstabil.tajam(lebar, tinggi)
        fun gambar(lebar: Int, tinggi: Int, cermin: Int, f: Filter, k: Float, w: Float) = gambar(slot, lapisan, h, Arah.PEREKAM, lebar, tinggi, if (depan) cermin else 0, f, k, w)
        /** Bingkai yang digambar utas lain sudah selesai dibaca. */
        fun selesai() { slot.dikirim = false; slot.salinan?.let { it.dikirim-- }; slot.salinanCadangan?.let { it.dikirim-- }; lepas(slot) }
    }

    /** Bingkai yang sedang tampil, untuk memanaskan utas perekam sebelum merekam. Harus diakhiri dengan [Siap.selesai]. */
    fun contoh(): Siap? = terakhir?.takeIf { !it.dikirim && !merekam }?.let { dikirim(it); Siap(it, 0L, hasilLayar.copyOf(), false) }
    private fun dikirim(s: Slot) { s.dikirim = true; s.salinan?.let { it.dikirim++ }; s.salinanCadangan?.let { it.dikirim++ } }

    /**
     * Bingkai berikutnya untuk rekaman bila sudah waktunya. [kirim] mengembalikan true bila bingkainya digambar utas lain; gambarnya
     * lalu tetap ditahan sampai [Siap.selesai]. [habiskan] = rekaman berakhir, kirim semua yang tersisa.
     */
    fun keluarkan(habiskan: Boolean, kirim: (Siap) -> Boolean) {
        val u = susunan ?: return
        val tunda = minOf(u.tunda, batas - 2).coerceAtLeast(0)
        while (antre.isNotEmpty() && (habiskan || antre.size > tunda)) {
            val (s, l) = antre.first()
            if (!IntiStabil.hitung(gerak.inti, 1, s.id, u.cara, miring(), maxOf(0.21f, (antre.size - 1).toFloat() / u.fps + 0.02f), l.ax, l.ay, hasil)) netral(l)
            if (kirim(Siap(s, s.waktu, hasil.copyOf(), l.sisi > 0f))) dikirim(s)
            antre.removeFirst()
            lepas(s)
        }
    }

    private var rangkumKe = 0
    /** Seberapa banyak ruang penstabilnya terpakai selama lima detik terakhir, untuk catatan rekaman; null bila belum waktunya. */
    fun rangkuman(): String? {
        if (!gerak.ada || ++rangkumKe % 150 != 0) return null
        val k = FloatArray(9); IntiStabil.rangkum(gerak.inti, k)
        return if (k[0] < 1f) null else "penstabil: ruang geser terpakai %.0f%% (paling banyak %.0f%%), perubahan laju gambar rata-rata %.1f dan paling besar %.0f piksel, objek diikuti %.2f (%.1f kali latar, serupa %.2f), tidak terukur %.0f dari %.0f"
            .format(java.util.Locale.ROOT, k[1] * 100, k[2] * 100, k[3], k[4], k[5], k[6], k[7], k[8], k[0])
    }

    /** Kamera berganti arah: jalur lama tidak dilanjutkan. */
    fun mulaiLagi() { if (gerak.ada) { IntiStabil.ulang(gerak.inti, 0); IntiStabil.ulang(gerak.inti, 1) } }

    fun selesaiRekam() { merekam = false; kosongkanAntre() }

    // ---- Ketukan ----

    /** Titik di layar (0..1 dari kiri atas) menjadi titik pada penampung, atau sebaliknya. */
    fun petakan(x: Float, y: Float, balik: Boolean = false): Pair<Float, Float> {
        val p = floatArrayOf(x, y)
        IntiStabil.petakan(gerak.inti, p, balik)
        return p[0] to p[1]
    }

    /**
     * Arah (tangen; x ke kanan, y ke atas) yang dilihat titik ([x], [y]) pada penampung. Untuk lensa
     * lain yang sebentar lagi tampil, gambarnya sudah disejajarkan dengannya; untuk [lensa] yang mengisinya, geseran itu dikurangkan lagi.
     */
    fun arah(x: Float, y: Float, lensa: Int): Pair<Float, Float>? {
        val l = letakAkhir ?: return null
        val sama = l.lensa == lensa
        return (x - 0.5f) * 2 * l.hx - (if (sama) l.isiX else 0f) to (0.5f - y) * 2 * l.hy - (if (sama) l.isiY else 0f)
    }

    /** Titik di layar menjadi titik pada gambar utuh dari lensa (0..1 dari kiri atas). */
    fun keLensa(x: Float, y: Float): Pair<Float, Float>? {
        val l = letakAkhir ?: return null
        val (u, v) = petakan(x, y)
        return ((u - 0.5f) * l.bagianX + 0.5f).coerceIn(0f, 1f) to ((v - 0.5f) * l.bagianY + 0.5f).coerceIn(0f, 1f)
    }
}
