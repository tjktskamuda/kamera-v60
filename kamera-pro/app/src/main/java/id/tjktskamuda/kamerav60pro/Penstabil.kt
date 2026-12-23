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
import kotlin.math.abs
import kotlin.math.sqrt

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
    external fun hitung(a: Long, jalur: Int, id: Long, cara: Int, miring: Float, depan: Float, ax: Float, ay: Float, o: FloatArray): Boolean
    /** Gambar cadangan untuk bingkai pengisi [id]. */
    external fun ganti(a: Long, id: Long, waktu: Double, hx: Float, hy: Float, lx: Float, ly: Float)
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
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) { catat(t, v[0], v[1]); rasakan(t, sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])); IntiStabil.giroskop(inti, t, v[0], v[1], v[2]) }
        else IntiStabil.percepatan(inti, t, v[0], v[1], v[2])
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

    /** Dipanggil saat HP mulai atau berhenti digerakkan, lihat [Guncangan]. */
    @Volatile var saatGoyang: ((Boolean) -> Unit)? = null
    private val guncangan = Guncangan()
    private fun rasakan(t: Long, laju: Float) { if (guncangan.terima(t / 1e9, laju)) saatGoyang?.invoke(guncangan.goyang) }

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
     * Perpindahan isi gambar (tangen; x ke kanan, y ke atas) karena HP berputar dari saat [dari] ke [sampai], menurut jam sensor.
     * Nol bila giroskop tidak ada atau waktunya sudah terlalu lama.
     */
    fun geseran(dari: Long, sampai: Long): Pair<Float, Float> = synchronized(saat) {
        fun cari(t: Long): Int {
            var i = ke
            repeat(1023) { if (saat[i] <= t || saat[i] == 0L) return i; i = (i - 1) and 1023 }
            return i
        }
        if (dari <= 0L || saat[ke] == 0L || abs(saat[ke] - sampai) > 500_000_000L || abs(sampai - dari) > 2_000_000_000L) return 0f to 0f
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
in vec2 vP; in vec2 vT; out vec4 o;
uniform samplerExternalOES uGambar; uniform vec2 uUkuran; uniform float uTajam; uniform float uAlfa; uniform vec3 uKoreksi; uniform bool uSamakan; uniform float uDerau; uniform float uJauh;
""" + WARNA + """
/**
 * Haluskan bintik dengan tetangga yang terangnya mirip; warnanya dihaluskan lebih kuat. uDerau = besar bintik di gambar ini.
 * Pada gambar yang diperbesar, gumpalan bintiknya ikut membesar dan terlihat, jadi jangkauannya (uJauh) dilebarkan.
 */
vec3 redam(vec2 s){
  vec2 d = uJauh/vec2(textureSize(uGambar, 0)); const vec3 Y = vec3(0.2126, 0.7152, 0.0722);
  vec3 c = texture(uGambar, s).rgb; float y = dot(c, Y), ny = y, wy = 1.0, wk = 1.0; vec3 nk = c - y;
  for (int i = 0; i < 8; i++) {
    vec2 o = i < 4 ? vec2(i % 2 == 0 ? 1.3 : -1.3, i < 2 ? 1.3 : -1.3) : i < 6 ? vec2(i == 4 ? 3.0 : -3.0, 0.0) : vec2(0.0, i == 6 ? 3.0 : -3.0);
    vec3 q = texture(uGambar, s + o*d).rgb; float yq = dot(q, Y), b = (yq - y)/uDerau; b *= b;
    float w = exp(-0.16*b), v = exp(-0.04*b);
    ny += yq*w; wy += w; nk += (q - yq)*v; wk += v;
  }
  return clamp(ny/wy + nk/wk, 0.0, 1.0);
}
vec3 ambil(vec2 s){
  if (uTajam < 0.5) return texture(uGambar, s).rgb;
  vec2 uk = vec2(textureSize(uGambar, 0)), p = s*uk, t = floor(p - 0.5) + 0.5, f = p - t;
  vec2 w0 = f*(-0.5 + f*(1.0 - 0.5*f)), w1 = 1.0 + f*f*(-2.5 + 1.5*f), w2 = f*(0.5 + f*(2.0 - 1.5*f)), w3 = f*f*(-0.5 + 0.5*f);
  vec2 w = w1 + w2, a = (t - 1.0)/uk, b = (t + w2/w)/uk, c = (t + 2.0)/uk;
  vec3 j = texture(uGambar, vec2(b.x, a.y)).rgb*w.x*w0.y + texture(uGambar, vec2(a.x, b.y)).rgb*w0.x*w.y + texture(uGambar, b).rgb*w.x*w.y
         + texture(uGambar, vec2(c.x, b.y)).rgb*w3.x*w.y + texture(uGambar, vec2(b.x, c.y)).rgb*w.x*w3.y;
  return clamp(j/(w.x*w0.y + w0.x*w.y + w.x*w.y + w3.x*w.y + w.x*w3.y), 0.0, 1.0);
}
void main(){
  vec3 c = uDerau > 0.0 ? redam(vT) : ambil(vT);
  if (uSamakan) { vec3 l = c*c; c = sqrt(uKoreksi*l/(1.0 + (uKoreksi - 1.0)*l)); }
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
class Lapisan(val gambar: GambarKamera, val matriks: FloatArray, val bagianX: Float, val bagianY: Float, val geserX: Float, val geserY: Float, val alfa: Float, val koreksi: Koreksi) {
    /** Gambar yang sama pada zoom [r] kali lebih besar. */
    fun untuk(r: Float) = Lapisan(gambar, matriks, bagianX / r, bagianY / r, geserX, geserY, alfa, koreksi)
}

/**
 * Menyimpan beberapa bingkai terakhir di GPU, lalu menggambarnya ulang dari arah kamera khayal yang halus.
 * Layar memakai bingkai terbaru supaya tidak terasa lambat, sedangkan rekaman tertunda beberapa bingkai supaya
 * jalurnya tahu gerakan yang akan datang. Dipanggil dari utas GPU.
 */
class Penstabil(private val gerak: Gerak, private val pengembalian: Pengembalian) {
    /** Salinan: terang ukuran penuh dan warna setengah ukuran, seperti video, supaya hemat memori. */
    private class Salinan(l: Int, t: Int) {
        val y = Kanvas(l, t, listOf(GLES30.GL_R8))
        val uv = Kanvas(l / 2, t / 2, listOf(GLES30.GL_RG8))
        fun hapus() { y.hapus(); uv.hapus() }
    }

    /** Satu bingkai: buffer kamera yang ditahan ([lapisan]), atau salinannya bila sumbernya tidak bisa ditahan. */
    private class Slot(val salinan: Salinan?, var lapisan: List<Lapisan>? = null) {
        /** Untuk bingkai pengisi: gambar tetangga satunya, dipakai bila yang utama tidak memuat bagian yang harus tampil. */
        var cadangan: List<Lapisan>? = null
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
    ) {
        /** Gambar yang sama, ditayangkan pada saat [tampil] dengan zoom [r] kali lebih besar. */
        fun untuk(r: Float, tampil: Double) = Letak(waktu, tampil, sapuan, hx / r, hy / r, minOf(hx / r, batasX), minOf(hy / r, batasY),
            sensor, sisi, lensa, null, cx, cy, ax / r, ay / r, bagianX / r, bagianY / r, batasX, batasY)
    }

    private companion object { val SATUAN = FloatArray(16) { if (it % 5 == 0) 1f else 0f } }

    private var susunan: SusunanStabil? = null
    private val slot = ArrayList<Slot>()
    private var batas = Int.MAX_VALUE
    private var idKe = 0L
    private var terakhir: Slot? = null
    private var letakAkhir: Letak? = null
    private val antre = ArrayDeque<Pair<Slot, Letak>>()
    private var merekam = false
    private val program by lazy(LazyThreadSafetyMode.NONE) { Program(STABIL, VERTEX_STABIL) }
    private val programLangsung by lazy(LazyThreadSafetyMode.NONE) { Program(LANGSUNG, VERTEX_STABIL) }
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

    /** Kembalikan buffer kameranya bila bingkai ini tidak lagi menunggu rekaman dan tidak sedang tampil. */
    private fun lepas(s: Slot?) {
        val l = s?.lapisan ?: return
        if (s === terakhir || antre.any { it.first === s }) return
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

    private fun hapusSlot() {
        kosongkanAntre()
        val t = terakhir
        terakhir = null
        lepas(t)
        slot.forEach { it.salinan?.hapus() }
        slot.clear()
        letakAkhir = null
        batas = Int.MAX_VALUE
    }

    private fun kosong(): Slot? {
        slot.firstOrNull { s -> s !== terakhir && antre.none { it.first === s } }?.let { return it }
        val u = susunan ?: return null
        if (slot.size >= minOf(batas, u.tunda + 2)) return null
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

    /** Gambar kecil dari kamera untuk mengukur sisa goyangan. */
    fun perkecil(tekstur: Int, matriks: FloatArray, potongX: Float, potongY: Float, ke: ByteBuffer) = kanvasKecil.baca(ke) { lukisKecil(tekstur, matriks, potongX, potongY) }

    private fun lukisKecil(tekstur: Int, matriks: FloatArray, potongX: Float, potongY: Float) {
        pengecil.mulai(IntiStabil.L, IntiStabil.T, Arah.BITMAP)
        pengecil.tekstur(0, tekstur, "uGambar", android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        GLES30.glUniformMatrix4fv(pengecil.u("uSumber"), 1, false, matriks, 0)
        GLES30.glUniform2f(pengecil.u("uPotong"), potongX, potongY)
        pengecil.lukis()
    }

    private class Bacaan {
        val pbo = IntArray(1).also {
            GLES30.glGenBuffers(1, it, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, it[0])
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, UKURAN, null, GLES30.GL_STREAM_READ)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        }[0]
        val isi: ByteBuffer = ByteBuffer.allocateDirect(UKURAN)
        var pagar = 0L
        var id = 0L
        var cx = 0f
        var cy = 0f
        @Volatile var bebas = true
        companion object { const val UKURAN = IntiStabil.L * IntiStabil.T * 4 }
    }
    private val bacaan by lazy(LazyThreadSafetyMode.NONE) { List(4) { Bacaan() } }
    private val pengukur = Executors.newSingleThreadExecutor()

    /**
     * Ukur sisa goyangan bingkai terakhir tanpa menunggu GPU maupun hitungannya. Hasilnya datang satu atau dua
     * bingkai kemudian, masih jauh sebelum bingkai itu direkam.
     */
    fun ukurNanti(tekstur: Int, matriks: FloatArray, potongX: Float, potongY: Float, cx: Float, cy: Float) {
        val s = terakhir ?: return
        val b = bacaan.firstOrNull { it.bebas } ?: return
        b.bebas = false
        kanvasKecil.bacaNanti(b.pbo) { lukisKecil(tekstur, matriks, potongX, potongY) }
        b.pagar = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        b.id = s.id; b.cx = cx; b.cy = cy
    }

    /** Serahkan gambar kecil yang sudah selesai dibaca GPU untuk dihitung. */
    fun periksaUkuran() {
        for (b in bacaan.filter { it.pagar != 0L }.sortedBy { it.id }) {
            if (GLES30.glClientWaitSync(b.pagar, 0, 0) == GLES30.GL_TIMEOUT_EXPIRED) return
            GLES30.glDeleteSync(b.pagar)
            b.pagar = 0L
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, b.pbo)
            val p = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, Bacaan.UKURAN, GLES30.GL_MAP_READ_BIT) as? ByteBuffer
            if (p != null) { b.isi.position(0); b.isi.put(p); GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER) }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            if (p == null || pengukur.isShutdown) { b.bebas = true; continue }
            pengukur.execute { try { IntiStabil.ukur(gerak.inti, b.id, b.isi, b.cx, b.cy) } finally { b.bebas = true } }
        }
    }

    fun tutup() { pengukur.shutdown() }

    /** Terima satu bingkai yang tetap berada di buffer kameranya. */
    fun tahan(l: Letak, waktuRekam: Long, lapisan: List<Lapisan>, letakCadangan: Letak? = null, cadangan: List<Lapisan>? = null) {
        lapisan.forEach { it.gambar.pemakai++ }
        // Salinan dari susunan sebelumnya tidak dibutuhkan lagi
        if (slot.isNotEmpty()) slot.removeAll { s -> (s !== terakhir && antre.none { it.first === s }).also { if (it) s.salinan?.hapus() } }
        val s = Slot(null, lapisan)
        val c = letakCadangan?.takeIf { cadangan != null && it.lensa == l.lensa && it.sisi == l.sisi }
        if (c != null) { s.cadangan = cadangan; cadangan?.forEach { it.gambar.pemakai++ } }
        masukkan(s, l, waktuRekam, c)
    }

    /**
     * Terima satu bingkai. [lukis] dipanggil dua kali: untuk terang (yuv = 1) lalu warna (yuv = 2).
     * Mengembalikan false bila tidak ada tempat, artinya bingkai ini dilewati.
     */
    fun terima(l: Letak, waktuRekam: Long, lukis: (yuv: Int, lebar: Int, tinggi: Int) -> Unit): Boolean {
        val u = susunan ?: return false
        val s = kosong() ?: return false
        val k = checkNotNull(s.salinan)
        k.y.gambari { lukis(1, u.lebar, u.tinggi) }
        k.uv.gambari { lukis(2, u.lebar / 2, u.tinggi / 2) }
        masukkan(s, l, waktuRekam)
        return true
    }

    private fun masukkan(s: Slot, l: Letak, waktuRekam: Long, cadangan: Letak? = null) {
        val u = susunan ?: return
        s.id = idKe++
        s.waktu = waktuRekam
        waktu[0] = l.waktu; waktu[1] = l.tampil; waktu[2] = l.sapuan
        luas[0] = l.hx; luas[1] = l.hy; luas[2] = l.lx; luas[3] = l.ly; luas[4] = l.sensor; luas[5] = l.sisi
        gerak.kenali(l.lensa)
        IntiStabil.bingkai(gerak.inti, s.id, waktu, luas, l.lensa, l.kecil, l.cx, l.cy)
        if (cadangan != null) IntiStabil.ganti(gerak.inti, s.id, cadangan.waktu, cadangan.hx, cadangan.hy, cadangan.lx, cadangan.ly)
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
    var derau: ((GambarKamera) -> Float)? = null

    fun gambarLayar(lebar: Int, tinggi: Int, filter: Filter, kuat: Float, waktu: Float) {
        gambar(terakhir ?: return, hasilLayar, Arah.LAYAR, lebar, tinggi, 0, filter, kuat, waktu)
    }

    private fun gambar(s: Slot, h: FloatArray, arah: Arah, lebar: Int, tinggi: Int, cermin: Int, filter: Filter, kuat: Float, waktu: Float) {
        val tajam = arah == Arah.PEREKAM && maxOf(lebar, tinggi) <= 2560 && (susunan?.fps ?: 30) <= 30
        val k = s.salinan
        if (k != null) {
            val p = program
            p.mulai(lebar, tinggi, arah)
            p.tekstur(0, k.y.tekstur, "uY")
            p.tekstur(1, k.uv.tekstur, "uUV")
            GLES30.glUniformMatrix4fv(p.u("uSumber"), 1, false, SATUAN, 0)
            GLES30.glUniform2f(p.u("uPotong"), 1f, 1f)
            selesaikan(p, h, arah, lebar, tinggi, cermin, filter, kuat, waktu, tajam)
            return
        }
        val p = programLangsung
        for (l in (if (h[IntiStabil.HASIL - 1] > 0.5f) s.cadangan else null) ?: s.lapisan ?: return) {
            p.mulai(lebar, tinggi, arah)
            // Layar kecil tidak memperlihatkan bintiknya, jadi hanya rekaman yang dihaluskan
            GLES30.glUniform1f(p.u("uDerau"), if (arah == Arah.PEREKAM) derau?.invoke(l.gambar) ?: 0f else 0f)
            val n = 9 * IntiStabil.BARIS
            GLES30.glUniform1f(p.u("uJauh"), jangkauanRedam(maxOf(lebar, tinggi) / (l.gambar.asal.lebar * l.bagianY * h[n + 5] / h[n + 2])))
            p.tekstur(0, l.gambar.tekstur, "uGambar", android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
            GLES30.glUniformMatrix4fv(p.u("uSumber"), 1, false, l.matriks, 0)
            GLES30.glUniform2f(p.u("uPotong"), l.bagianX, l.bagianY)
            GLES30.glUniform2f(p.u("uGeser"), l.geserX, l.geserY)
            GLES30.glUniform1f(p.u("uAlfa"), l.alfa)
            GLES30.glUniform3f(p.u("uKoreksi"), l.koreksi.r, l.koreksi.g, l.koreksi.b)
            GLES30.glUniform1i(p.u("uSamakan"), if (l.koreksi == Koreksi.NETRAL) 0 else 1)
            if (l.alfa < 1f) { GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE) }
            selesaikan(p, h, arah, lebar, tinggi, cermin, filter, kuat, waktu, tajam)
            if (l.alfa < 1f) GLES30.glDisable(GLES30.GL_BLEND)
        }
    }

    private fun selesaikan(p: Program, h: FloatArray, arah: Arah, lebar: Int, tinggi: Int, cermin: Int, filter: Filter, kuat: Float, waktu: Float, tajam: Boolean) {
        GLES30.glUniformMatrix3fv(p.u("uM[0]"), IntiStabil.BARIS, true, h, 0)
        val n = 9 * IntiStabil.BARIS
        GLES30.glUniform1f(p.u("uSapu"), h[n])
        GLES30.glUniform2f(p.u("uLuas"), h[n + 1], h[n + 2])
        GLES30.glUniform1f(p.u("uSisi"), h[n + 3])
        GLES30.glUniform2f(p.u("uKeluar"), h[n + 4], h[n + 5])
        GLES30.glUniform1f(p.u("uCermin"), cermin.toFloat())
        GLES30.glUniform1f(p.u("uTajam"), if (tajam) 1f else 0f)
        p.ukuran(lebar, tinggi, arah)
        p.filter(filter, kuat, waktu)
        p.lukisKisi()
    }

    // ---- Rekaman ----

    fun mulaiRekam() { merekam = true; kosongkanAntre(); if (gerak.ada) IntiStabil.ulang(gerak.inti, 1) }

    /**
     * Bingkai berikutnya untuk rekaman bila sudah waktunya. [kirim] menyiapkan perekam, memanggil [gambar], lalu
     * mengirimnya dengan stempel waktu yang diberikan. Cermin hanya berlaku untuk bingkai dari kamera depan. [habiskan] = rekaman berakhir, kirim semua yang tersisa.
     */
    fun keluarkan(habiskan: Boolean, kirim: (waktu: Long, gambar: (lebar: Int, tinggi: Int, cerminDepan: Int, filter: Filter, kuat: Float, detik: Float) -> Unit) -> Unit) {
        val u = susunan ?: return
        val tunda = minOf(u.tunda, batas - 2).coerceAtLeast(0)
        while (antre.isNotEmpty() && (habiskan || antre.size > tunda)) {
            val (s, l) = antre.first()
            if (!IntiStabil.hitung(gerak.inti, 1, s.id, u.cara, miring(), maxOf(0.21f, (antre.size - 1).toFloat() / u.fps + 0.02f), l.ax, l.ay, hasil)) netral(l)
            kirim(s.waktu) { lebar, tinggi, cermin, f, k, w -> gambar(s, hasil, Arah.PEREKAM, lebar, tinggi, if (l.sisi > 0f) cermin else 0, f, k, w) }
            antre.removeFirst()
            lepas(s)
        }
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

    /** Titik di layar menjadi titik pada gambar utuh dari lensa (0..1 dari kiri atas). */
    fun keLensa(x: Float, y: Float): Pair<Float, Float>? {
        val l = letakAkhir ?: return null
        val (u, v) = petakan(x, y)
        return ((u - 0.5f) * l.bagianX + 0.5f).coerceIn(0f, 1f) to ((v - 0.5f) * l.bagianY + 0.5f).coerceIn(0f, 1f)
    }
}
