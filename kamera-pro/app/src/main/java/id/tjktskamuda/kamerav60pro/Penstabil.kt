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
import kotlin.math.abs

/** Hitungan penstabil dalam C++, lihat cpp/stabil.cpp. */
object IntiStabil {
    const val BARIS = 9
    const val HASIL = 9 * BARIS + 6
    /** Ukuran gambar kecil untuk mengukur sisa goyangan. */
    const val L = 120
    const val T = 160
    init { System.loadLibrary("fokus") }
    external fun buat(): Long
    external fun hapus(a: Long)
    external fun giroskop(a: Long, t: Long, x: Float, y: Float, z: Float)
    external fun percepatan(a: Long, t: Long, x: Float, y: Float, z: Float)
    external fun bingkai(a: Long, id: Long, waktu: DoubleArray, luas: FloatArray, lensa: Int, kecil: ByteBuffer?, cx: Float, cy: Float)
    external fun hitung(a: Long, jalur: Int, id: Long, cara: Int, miring: Float, depan: Float, ax: Float, ay: Float, o: FloatArray): Boolean
    external fun ulang(a: Long, jalur: Int)
    external fun petakan(a: Long, p: FloatArray, balik: Boolean)
    external fun ingat(a: Long, lensa: Int, jam: Float, skala: Float)
    external fun keadaan(a: Long, lensa: Int, k: FloatArray)
}

/** Membaca giroskop dan akselerometer selama mode video, lalu meneruskannya ke [IntiStabil]. */
class Gerak(ctx: Context, private val buku: BukuWarna) : SensorEventListener {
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
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) IntiStabil.giroskop(inti, t, v[0], v[1], v[2])
        else IntiStabil.percepatan(inti, t, v[0], v[1], v[2])
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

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

private const val STABIL = """#version 300 es
precision highp float; precision highp int; precision highp sampler2D;
in vec2 vP; out vec4 o;
uniform sampler2D uY; uniform sampler2D uUV;
uniform mat3 uM[9]; uniform vec2 uLuas; uniform vec2 uKeluar; uniform float uSapu; uniform float uSisi;
uniform float uCermin; uniform vec2 uUkuran; uniform float uTajam;
""" + WARNA + """
vec2 proyeksi(vec3 d){ return d.xy/max(d.z*uSisi, 0.05); }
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
  vec2 s = vP;
  if (uCermin > 0.5) s.x = 1.0 - s.x;
  vec3 d = vec3((s*2.0 - 1.0)*uKeluar, uSisi);
  vec2 p = proyeksi(uM[4]*d);
  // Baris gambar dibaca pada saat yang berbeda, jadi tiap baris memakai arah HP pada saatnya sendiri
  for (int i = 0; i < 2; i++) { float b = clamp(p.x*uSapu + 0.5, 0.0, 1.0)*8.0; int k = int(min(b, 7.0)); p = proyeksi(mix(uM[k]*d, uM[k + 1]*d, b - float(k))); }
  vec2 t = p/uLuas*0.5 + 0.5, w = texture(uUV, t).rg - 0.50196;
  float y = terang(t);
  vec3 c = clamp(vec3(y + 1.5748*w.g, y - 0.18732*w.r - 0.46812*w.g, y + 1.8556*w.r), 0.0, 1.0);
  if (uLook > 0.001) c = mix(c, applyLook(c, vec2(vP.x, 1.0 - vP.y), uUkuran), uLook);
  o = vec4(c, 1.0);
}"""

/** Gambar kecil tanpa bintik: tiap titik merata-rata 8 x 8 contoh di petaknya. */
private const val KECIL = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vP; out vec4 o;
uniform samplerExternalOES uGambar; uniform mat4 uSumber; uniform vec2 uPotong;
void main(){
  vec3 c = vec3(0.0);
  for (int j = 0; j < 8; j++) for (int i = 0; i < 8; i++) {
    vec2 s = (vP + (vec2(i, j) - 3.5)/8.0/vec2(${IntiStabil.L}.0, ${IntiStabil.T}.0) - 0.5)*uPotong + 0.5;
    c += texture(uGambar, (uSumber*vec4(s, 0.0, 1.0)).xy).rgb;
  }
  o = vec4(c/64.0, 1.0);
}"""

/**
 * Menyimpan beberapa bingkai terakhir di GPU, lalu menggambarnya ulang dari arah kamera khayal yang halus.
 * Layar memakai bingkai terbaru supaya tidak terasa lambat, sedangkan rekaman tertunda beberapa bingkai supaya
 * jalurnya tahu gerakan yang akan datang. Dipanggil dari utas GPU.
 */
class Penstabil(private val gerak: Gerak) {
    /** Disimpan sebagai terang ukuran penuh dan warna setengah ukuran, seperti video, supaya hemat memori. */
    private class Slot(l: Int, t: Int) {
        val y = Kanvas(l, t, listOf(GLES30.GL_R8))
        val uv = Kanvas(l / 2, t / 2, listOf(GLES30.GL_RG8))
        var id = -1L
        var waktu = 0L
        fun hapus() { y.hapus(); uv.hapus() }
    }

    /** Letak dan waktu satu bingkai. Luas dalam tangen, setengah lebar dan setengah tinggi. */
    class Letak(
        val waktu: Double, val tampil: Double, val sapuan: Double, val hx: Float, val hy: Float, val lx: Float, val ly: Float,
        val sensor: Float, val sisi: Float, val lensa: Int, val kecil: ByteBuffer?, val cx: Float, val cy: Float, val ax: Float, val ay: Float,
        /** Bagian gambar lensa yang ditempati penampung, untuk memetakan ketukan. */
        val bagianX: Float, val bagianY: Float,
    )

    private var susunan: SusunanStabil? = null
    private val slot = ArrayList<Slot>()
    private var batas = Int.MAX_VALUE
    private var idKe = 0L
    private var terakhir: Slot? = null
    private var letakAkhir: Letak? = null
    private val antre = ArrayDeque<Pair<Slot, Letak>>()
    private var merekam = false
    private val program by lazy(LazyThreadSafetyMode.NONE) { Program(STABIL) }
    private val pengecil by lazy(LazyThreadSafetyMode.NONE) { Program(KECIL) }
    private val kanvasKecil by lazy(LazyThreadSafetyMode.NONE) { KanvasBitmap(IntiStabil.L, IntiStabil.T) }
    private val waktu = DoubleArray(3)
    private val luas = FloatArray(6)
    private val hasil = FloatArray(IntiStabil.HASIL)

    /** Kemiringan acuan kunci horizon (derajat, searah jarum jam seperti sudut HP). */
    var sudut = 0

    val siap get() = terakhir != null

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

    private fun hapusSlot() {
        slot.forEach(Slot::hapus)
        slot.clear()
        antre.clear()
        terakhir = null
        letakAkhir = null
        batas = Int.MAX_VALUE
    }

    private fun kosong(): Slot? {
        slot.firstOrNull { s -> s !== terakhir && antre.none { it.first === s } }?.let { return it }
        val u = susunan ?: return null
        if (slot.size >= minOf(batas, u.tunda + 2)) return null
        while (GLES30.glGetError() != 0) Unit
        val s = try { Slot(u.lebar, u.tinggi) } catch (e: IllegalStateException) { null }
        if (s == null || GLES30.glGetError() == GLES30.GL_OUT_OF_MEMORY) {
            Log.w("KameraPro", "Memori GPU habis setelah ${slot.size} bingkai")
            s?.hapus()
            batas = maxOf(2, slot.size)
            return null
        }
        slot += s
        return s
    }

    /** Gambar kecil dari kamera untuk mengukur sisa goyangan. */
    fun perkecil(tekstur: Int, matriks: FloatArray, potongX: Float, potongY: Float, ke: ByteBuffer) = kanvasKecil.baca(ke) {
        pengecil.mulai(IntiStabil.L, IntiStabil.T, Arah.BITMAP)
        pengecil.tekstur(0, tekstur, "uGambar", android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        GLES30.glUniformMatrix4fv(pengecil.u("uSumber"), 1, false, matriks, 0)
        GLES30.glUniform2f(pengecil.u("uPotong"), potongX, potongY)
        pengecil.lukis()
    }

    /**
     * Terima satu bingkai. [lukis] dipanggil dua kali: untuk terang (yuv = 1) lalu warna (yuv = 2).
     * Mengembalikan false bila tidak ada tempat, artinya bingkai ini dilewati.
     */
    fun terima(l: Letak, waktuRekam: Long, lukis: (yuv: Int, lebar: Int, tinggi: Int) -> Unit): Boolean {
        val u = susunan ?: return false
        val s = kosong() ?: return false
        s.y.gambari { lukis(1, u.lebar, u.tinggi) }
        s.uv.gambari { lukis(2, u.lebar / 2, u.tinggi / 2) }
        s.id = idKe++
        s.waktu = waktuRekam
        waktu[0] = l.waktu; waktu[1] = l.tampil; waktu[2] = l.sapuan
        luas[0] = l.hx; luas[1] = l.hy; luas[2] = l.lx; luas[3] = l.ly; luas[4] = l.sensor; luas[5] = l.sisi
        gerak.kenali(l.lensa)
        IntiStabil.bingkai(gerak.inti, s.id, waktu, luas, l.lensa, l.kecil, l.cx, l.cy)
        terakhir = s
        letakAkhir = l
        if (merekam) antre += s to l
        if (!IntiStabil.hitung(gerak.inti, 0, s.id, u.cara, miring(), 0f, l.ax, l.ay, hasil)) netral(l)
        hasil.copyInto(hasilLayar)
        return true
    }

    private val hasilLayar = FloatArray(IntiStabil.HASIL)
    private fun miring() = -Math.toRadians(sudut.toDouble()).toFloat()

    /** Giroskop belum memberi data: tampilkan apa adanya. */
    private fun netral(l: Letak) {
        for (k in 0 until IntiStabil.BARIS) for (i in 0..8) hasil[k * 9 + i] = if (i % 4 == 0) 1f else 0f
        floatArrayOf(0f, l.hx, l.hy, l.sisi, l.ax, l.ay).copyInto(hasil, 9 * IntiStabil.BARIS)
    }

    fun gambarLayar(lebar: Int, tinggi: Int, filter: Filter, kuat: Float, waktu: Float) {
        gambar(terakhir ?: return, hasilLayar, Arah.LAYAR, lebar, tinggi, false, filter, kuat, waktu)
    }

    private fun gambar(s: Slot, h: FloatArray, arah: Arah, lebar: Int, tinggi: Int, cermin: Boolean, filter: Filter, kuat: Float, waktu: Float) {
        val p = program
        p.mulai(lebar, tinggi, arah)
        p.tekstur(0, s.y.tekstur, "uY")
        p.tekstur(1, s.uv.tekstur, "uUV")
        GLES30.glUniformMatrix3fv(p.u("uM[0]"), IntiStabil.BARIS, true, h, 0)
        val n = 9 * IntiStabil.BARIS
        GLES30.glUniform1f(p.u("uSapu"), h[n])
        GLES30.glUniform2f(p.u("uLuas"), h[n + 1], h[n + 2])
        GLES30.glUniform1f(p.u("uSisi"), h[n + 3])
        GLES30.glUniform2f(p.u("uKeluar"), h[n + 4], h[n + 5])
        GLES30.glUniform1f(p.u("uCermin"), if (cermin) 1f else 0f)
        GLES30.glUniform1f(p.u("uTajam"), if (maxOf(lebar, tinggi) <= 2560) 1f else 0f)
        p.ukuran(lebar, tinggi, arah)
        p.filter(filter, kuat, waktu)
        p.lukis()
    }

    // ---- Rekaman ----

    fun mulaiRekam() { merekam = true; antre.clear(); if (gerak.ada) IntiStabil.ulang(gerak.inti, 1) }

    /**
     * Bingkai berikutnya untuk rekaman bila sudah waktunya. [kirim] menyiapkan perekam, memanggil [gambar], lalu
     * mengirimnya dengan stempel waktu yang diberikan. [habiskan] = rekaman berakhir, kirim semua yang tersisa.
     */
    fun keluarkan(habiskan: Boolean, kirim: (waktu: Long, gambar: (lebar: Int, tinggi: Int, cermin: Boolean, filter: Filter, kuat: Float, detik: Float) -> Unit) -> Unit) {
        val u = susunan ?: return
        val tunda = minOf(u.tunda, batas - 2).coerceAtLeast(0)
        while (antre.isNotEmpty() && (habiskan || antre.size > tunda)) {
            val (s, l) = antre.first()
            if (!IntiStabil.hitung(gerak.inti, 1, s.id, u.cara, miring(), maxOf(0.21f, (antre.size - 1).toFloat() / u.fps + 0.02f), l.ax, l.ay, hasil)) netral(l)
            kirim(s.waktu) { lebar, tinggi, cermin, f, k, w -> gambar(s, hasil, Arah.PEREKAM, lebar, tinggi, cermin, f, k, w) }
            antre.removeFirst()
        }
    }

    fun selesaiRekam() { merekam = false; antre.clear() }

    // ---- Ketukan ----

    /** Titik di layar (0..1 dari kiri atas) menjadi titik pada penampung, atau sebaliknya. */
    fun petakan(x: Float, y: Float, balik: Boolean = false): Pair<Float, Float> {
        val p = floatArrayOf(x, y)
        IntiStabil.petakan(gerak.inti, p, balik)
        return p[0] to p[1]
    }

    /** Titik di layar menjadi titik pada gambar utuh dari lensa (0..1 dari kiri atas). */
    fun keLensa(x: Float, y: Float): Pair<Float, Float>? {
        val l = letakAkhir ?: return null
        val (u, v) = petakan(x, y)
        return ((u - 0.5f) * l.bagianX + 0.5f).coerceIn(0f, 1f) to ((v - 0.5f) * l.bagianY + 0.5f).coerceIn(0f, 1f)
    }
}
