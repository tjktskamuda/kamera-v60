package id.tjktskamuda.kamerav60pro

import android.content.Context
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Memisahkan orang dari latar di utas sendiri, supaya gambar kamera tidak pernah menunggu. */
class PengenalOrang(private val ctx: Context) {
    private val utas = HandlerThread("orang").apply { start() }
    private val h = Handler(utas.looper)
    private var alat: Interpreter? = null
    private val masuk = ByteBuffer.allocateDirect(SISI * SISI * 3 * 4).order(ByteOrder.nativeOrder())
    private val keluar = ByteBuffer.allocateDirect(SISI * SISI * 4).order(ByteOrder.nativeOrder())
    private var halus: FloatArray? = null

    /** Gambar RGBA [SISI] x [SISI] yang akan dikenali. Hanya boleh diisi saat [bebas]. */
    val gambar: ByteBuffer = ByteBuffer.allocateDirect(SISI * SISI * 4).order(ByteOrder.nativeOrder())

    /** Keyakinan ada orang per titik (0..255), baris pertama = atas. */
    class Topeng(val isi: ByteBuffer, val luas: Float)

    @Volatile private var sibuk = false
    @Volatile var gagal = false
        private set
    @Volatile var hasil: Topeng? = null
        private set

    fun siapkan() { h.post { buka() } }

    private fun buka(): Interpreter? {
        if (alat == null && !gagal) alat = try {
            val model = ctx.assets.openFd("orang.tflite").use { f ->
                f.createInputStream().channel.use { it.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.declaredLength) }
            }
            Interpreter(model, Interpreter.Options().setNumThreads(4))
        } catch (e: Throwable) { // termasuk pustaka native yang tidak bisa dimuat
            Log.e("KameraPro", "Pengenal orang", e)
            gagal = true
            null
        }
        return alat
    }

    val bebas get() = !sibuk && !gagal

    fun kenali() {
        sibuk = true
        h.post {
            try {
                buka()?.let { a ->
                    masuk.rewind()
                    val f = masuk.asFloatBuffer()
                    for (i in 0 until SISI * SISI) for (k in 0..2) f.put((gambar.get(i * 4 + k).toInt() and 255) / 255f)
                    keluar.rewind()
                    a.run(masuk, keluar)
                    hasil = olah()
                }
            } catch (e: RuntimeException) {
                Log.w("KameraPro", "Mengenali orang", e)
            } finally {
                sibuk = false
            }
        }
    }

    private fun olah(): Topeng {
        keluar.rewind()
        val f = keluar.asFloatBuffer()
        val n = SISI * SISI
        val lama = halus
        val baru = lama ?: FloatArray(n).also { halus = it }
        val isi = ByteBuffer.allocateDirect(n)
        var ada = 0
        for (i in 0 until n) {
            val v = f.get(i).coerceIn(0f, 1f)
            val x = if (lama == null) v else baru[i] * 0.35f + v * 0.65f // meredam kedip antar bingkai
            baru[i] = x
            isi.put(i, (x * 255).toInt().toByte())
            if (x > 0.5f) ada++
        }
        return Topeng(isi, ada.toFloat() / n)
    }

    /** Lupakan hasil lama, dipakai saat mode dibuka lagi. */
    fun ulang() { h.post { halus = null; hasil = null } }

    /** Seberapa yakin ada orang di titik layar (0..1 dari kiri atas). */
    fun diTitik(x: Float, y: Float): Float {
        val t = hasil ?: return 0f
        val px = (x * SISI).toInt().coerceIn(0, SISI - 1)
        val py = (y * SISI).toInt().coerceIn(0, SISI - 1)
        return (t.isi.get(py * SISI + px).toInt() and 255) / 255f
    }

    fun tutup() {
        h.post { alat?.close(); alat = null }
        utas.quitSafely()
    }

    companion object { const val SISI = 256 }
}

private const val KEPALA = "#version 300 es\nprecision highp float;\nprecision highp int;\nin vec2 vP; out vec4 o;\n"

/** Perkecil gambar dan simpan topeng orang di kanal alfa. */
private const val PERKECIL = KEPALA + """
uniform sampler2D uGambar; uniform sampler2D uTopeng; uniform vec2 uLangkah; uniform float uAda;
void main(){
  vec3 c = texture(uGambar, vP + vec2(-uLangkah.x,-uLangkah.y)).rgb + texture(uGambar, vP + vec2(uLangkah.x,-uLangkah.y)).rgb
         + texture(uGambar, vP + vec2(-uLangkah.x, uLangkah.y)).rgb + texture(uGambar, vP + uLangkah).rgb;
  o = vec4(c*0.25, uAda > 0.5 ? texture(uTopeng, vec2(vP.x, 1.0 - vP.y)).r : 0.0);
}"""

/** Blur berbentuk cakram seperti bokeh lensa, berbobot topeng supaya tepi orang tidak meleber. */
private const val BLUR = KEPALA + """
uniform sampler2D uKecil; uniform vec2 uUkuranKecil; uniform float uJari; uniform float uDepan; uniform vec2 uTitik[64];
void main(){
  // Lantai di dekat kamera dibuat sedikit lebih tajam daripada latar yang jauh
  vec2 px = uJari * mix(1.0, 0.65, smoothstep(0.62, 1.0, 1.0 - vP.y)) / uUkuranKecil;
  vec4 acc = vec4(0.0);
  for (int i = 0; i < 64; i++) {
    vec4 s = texture(uKecil, vP + uTitik[i]*px);
    float w = mix(1.0 - s.a, s.a, uDepan);
    w *= w;
    vec3 lin = s.rgb*s.rgb;
    w *= 1.0 + 5.0*smoothstep(0.45, 0.95, dot(lin, vec3(0.2126,0.7152,0.0722)));
    acc += vec4(lin*w, w);
  }
  o = vec4(acc.w > 1e-3 ? sqrt(acc.rgb/acc.w) : texture(uKecil, vP).rgb, 1.0);
}"""

/** Gabungkan bagian tajam dan blur; topeng dihaluskan mengikuti warna agar tepi rambut rapi. */
private const val GABUNG = KEPALA + """
uniform sampler2D uGambar; uniform sampler2D uKecil; uniform sampler2D uLatar; uniform sampler2D uOrang;
uniform vec2 uUkuranKecil; uniform float uBlurLatar; uniform float uBlurOrang; uniform float uCermin; uniform vec2 uUkuran;
""" + WARNA + """
float topeng(vec2 s, vec3 c){
  vec2 px = 1.0 / uUkuranKecil;
  float ws = 0.0, ms = 0.0;
  for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
    vec4 n = texture(uKecil, s + vec2(float(i), float(j))*px);
    vec3 d = n.rgb - c;
    float w = exp(-dot(d,d)*28.0) * ((i == 0 && j == 0) ? 1.6 : 1.0);
    ws += w; ms += w*n.a;
  }
  return ms / max(ws, 1e-4);
}
// Blur dihitung pada gambar kecil; rata-rata ini menghilangkan pola garis saat diperbesar
vec3 lembut(sampler2D t, vec2 s){
  vec2 px = 1.2 / uUkuranKecil;
  return (texture(t, s).rgb*2.0 + texture(t, s + px).rgb + texture(t, s - px).rgb
        + texture(t, s + vec2(px.x,-px.y)).rgb + texture(t, s + vec2(-px.x,px.y)).rgb) / 6.0;
}
void main(){
  vec2 s = vP;
  if (uCermin > 0.5) s.x = 1.0 - s.x;
  vec3 tajam = texture(uGambar, s).rgb;
  vec3 c = tajam;
  if (uBlurLatar > 0.001 || uBlurOrang > 0.001) {
    vec3 latar = mix(tajam, lembut(uLatar, s), uBlurLatar);
    vec3 orang = mix(tajam, lembut(uOrang, s), uBlurOrang);
    c = mix(latar, orang, smoothstep(0.3, 0.7, topeng(s, tajam)));
  }
  if (uLook > 0.001) c = mix(c, applyLook(c, vec2(vP.x, 1.0 - vP.y), uUkuran), uLook);
  o = vec4(c, 1.0);
}"""

/**
 * Efek Sinematik. Bekerja pada gambar yang sudah jadi (setelah zoom dan pergantian lensa),
 * jadi berlaku sama untuk semua lensa dan tidak terputus saat lensa berganti. Dipanggil dari utas GPU.
 */
class Sinematik(private val pengenal: PengenalOrang) {
    val utama = Kanvas(1080, 1920)
    private val kecil = Kanvas(270, 480)
    private val latar = Kanvas(270, 480)
    private val orang = Kanvas(270, 480)
    private val perkecil = Program(PERKECIL)
    private val blur = Program(BLUR)
    private val gabung = Program(GABUNG)
    private val penyalin = Pelukis(false)
    private val baca = KanvasBitmap(PengenalOrang.SISI, PengenalOrang.SISI)
    private val identitas = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    private val teksturTopeng = IntArray(1)
    private var topengTerpasang: PengenalOrang.Topeng? = null
    private var geserFokus = 0f // 0 = orang tajam, 1 = latar tajam
    private var kehadiran = 0f
    private var jari = 0f
    private var blurLatar = 0f
    private var blurOrang = 0f

    init {
        GLES30.glGenTextures(1, teksturTopeng, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, teksturTopeng[0])
        aturTekstur(GLES30.GL_TEXTURE_2D)
        val titik = FloatArray(128)
        for (i in 0 until 64) {
            val r = sqrt((i + 0.5f) / 64f)
            val a = i * 2.3999632f
            titik[2 * i] = cos(a) * r
            titik[2 * i + 1] = sin(a) * r
        }
        blur.mulai(kecil.lebar, kecil.tinggi, Arah.LAYAR)
        GLES30.glUniform2fv(blur.u("uTitik"), 64, titik, 0)
    }

    fun proses(dt: Float, bukaan: Float, fokusLatar: Boolean, bingkaiBaru: Boolean) {
        if (bingkaiBaru && pengenal.bebas) {
            baca.baca(pengenal.gambar) {
                penyalin.gambar(utama.tekstur, identitas, Arah.BITMAP, PengenalOrang.SISI, PengenalOrang.SISI, 1f to 1f, false, DAFTAR_FILTER[0], 0f, 0f)
            }
            pengenal.kenali()
        }
        val t = pengenal.hasil
        if (t != null && t !== topengTerpasang) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, teksturTopeng[0])
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            t.isi.position(0)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, PengenalOrang.SISI, PengenalOrang.SISI, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, t.isi)
            topengTerpasang = t
        }
        fun e(tau: Float) = 1f - exp(-dt / tau)
        geserFokus += ((if (fokusLatar) 1f else 0f) - geserFokus) * e(0.16f)
        kehadiran += ((if ((t?.luas ?: 0f) > 0.012f) 1f else 0f) - kehadiran) * e(0.3f)
        jari += (jariBlur(bukaan) - jari) * e(0.12f)
        val jLatar = jari * (1 - geserFokus) * kehadiran
        val jOrang = jari * geserFokus * kehadiran
        blurLatar = ((jLatar - 0.35f) / 1.65f).coerceIn(0f, 1f)
        blurOrang = ((jOrang - 0.35f) / 1.65f).coerceIn(0f, 1f)

        kecil.gambari {
            perkecil.mulai(kecil.lebar, kecil.tinggi, Arah.LAYAR)
            perkecil.tekstur(0, utama.tekstur, "uGambar")
            perkecil.tekstur(1, teksturTopeng[0], "uTopeng")
            GLES30.glUniform2f(perkecil.u("uLangkah"), 0.3f / kecil.lebar, 0.3f / kecil.tinggi)
            GLES30.glUniform1f(perkecil.u("uAda"), if (topengTerpasang != null) 1f else 0f)
            perkecil.lukis()
        }
        if (blurLatar > 0f) blurkan(latar, jLatar, 0f)
        if (blurOrang > 0f) blurkan(orang, jOrang, 1f)
    }

    private fun blurkan(k: Kanvas, j: Float, depan: Float) = k.gambari {
        blur.mulai(k.lebar, k.tinggi, Arah.LAYAR)
        blur.tekstur(0, kecil.tekstur, "uKecil")
        GLES30.glUniform2f(blur.u("uUkuranKecil"), kecil.lebar.toFloat(), kecil.tinggi.toFloat())
        GLES30.glUniform1f(blur.u("uJari"), j)
        GLES30.glUniform1f(blur.u("uDepan"), depan)
        blur.lukis()
    }

    fun gambar(arah: Arah, lebar: Int, tinggi: Int, cermin: Boolean, filter: Filter, kuat: Float, waktu: Float) {
        gabung.mulai(lebar, tinggi, arah)
        gabung.tekstur(0, utama.tekstur, "uGambar")
        gabung.tekstur(1, kecil.tekstur, "uKecil")
        gabung.tekstur(2, latar.tekstur, "uLatar")
        gabung.tekstur(3, orang.tekstur, "uOrang")
        GLES30.glUniform2f(gabung.u("uUkuranKecil"), kecil.lebar.toFloat(), kecil.tinggi.toFloat())
        GLES30.glUniform1f(gabung.u("uBlurLatar"), blurLatar)
        GLES30.glUniform1f(gabung.u("uBlurOrang"), blurOrang)
        GLES30.glUniform1f(gabung.u("uCermin"), if (cermin) 1f else 0f)
        gabung.ukuran(lebar, tinggi, arah)
        gabung.filter(filter, kuat, waktu)
        gabung.lukis()
    }
}
