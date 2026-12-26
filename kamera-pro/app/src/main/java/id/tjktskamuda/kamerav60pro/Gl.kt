package id.tjktskamuda.kamerav60pro

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue

private const val VERTEX = """#version 300 es
in vec2 aPos; uniform int uArah; out vec2 vP;
void main(){
  vec2 b = aPos*0.5 + 0.5;
  // vP: posisi pada gambar tegak, titik nol di kiri bawah
  vP = uArah == 1 ? vec2(b.y, 1.0 - b.x)   // perekam: gambar tegak diputar 90 derajat ke kiri
     : uArah == 2 ? vec2(b.x, 1.0 - b.y)   // dibaca ke Bitmap: baris pertama = atas
     : b;
  gl_Position = vec4(aPos, 0.0, 1.0);
}"""

/**
 * Geseran tiap bagian gambar selama lensa berganti, lihat [Lengkung]. c = titik keluaran dari tengahnya, y ke atas. uLkLuas = luas keluaran
 * dibanding cuplikannya, uLkKuat = besar cuplikan itu pada gambar lensa ini, dikalikan kuatnya. Di luar cuplikan geserannya menghilang.
 */
const val LENGKUNG = """
uniform vec2 uLengkung[${KISI_X * KISI_Y}]; uniform vec2 uLkLuas; uniform vec2 uLkKuat;
vec2 lengkung(vec2 c){
  if (uLkKuat.x == 0.0) return vec2(0.0);
  vec2 q = c*uLkLuas, g = clamp(vec2(q.x + 0.5, 0.5 - q.y)*vec2(${KISI_X}.0, ${KISI_Y}.0) - 0.5, vec2(0.0), vec2(${KISI_X - 1}.0, ${KISI_Y - 1}.0) - 0.001);
  ivec2 i = ivec2(g); vec2 f = g - vec2(i); int k = i.y*${KISI_X} + i.x;
  vec2 d = mix(mix(uLengkung[k], uLengkung[k + 1], f.x), mix(uLengkung[k + ${KISI_X}], uLengkung[k + ${KISI_X + 1}], f.x), f.y);
  return d*vec2(uLkKuat.x, -uLkKuat.y)*(1.0 - smoothstep(0.5, 0.85, max(abs(q.x), abs(q.y))));
}
"""

/** Lengkungan yang sedang berlaku untuk satu gambar: isinya seperti [Lentur.kini], ukurannya seperti [Lengkung]. */
class Lengkungan(val isi: FloatArray, val luasX: Float, val luasY: Float, val kuat: Float) {
    fun salin() = Lengkungan(isi.copyOf(), luasX, luasY, kuat)
}

/** [bagianX], [bagianY] = bagian gambar lensa yang ditempati keluarannya. */
fun Program.lengkung(l: Lengkungan?, bagianX: Float, bagianY: Float) {
    GLES30.glUniform2f(u("uLkKuat"), (l?.luasX ?: 0f) * (l?.kuat ?: 0f), (l?.luasY ?: 0f) * (l?.kuat ?: 0f))
    if (l == null) return
    GLES30.glUniform2f(u("uLkLuas"), bagianX / l.luasX, bagianY / l.luasY)
    GLES30.glUniform2fv(u("uLengkung[0]"), KISI_X * KISI_Y, l.isi, 0)
}

/** Seperti [VERTEX], ditambah [lengkung] untuk [fragmen]. */
private const val VERTEX_LENGKUNG = """#version 300 es
in vec2 aPos; uniform int uArah; out vec2 vP; out vec2 vG;
""" + LENGKUNG + """
void main(){
  vec2 b = aPos*0.5 + 0.5;
  vP = uArah == 1 ? vec2(b.y, 1.0 - b.x) : uArah == 2 ? vec2(b.x, 1.0 - b.y) : b;
  vG = lengkung(vP - 0.5);
  gl_Position = vec4(aPos, 0.0, 1.0);
}"""

/**
 * Letak tiap titik kisi pada gambar kamera, dilihat dari arah kamera khayal penstabil (lihat cpp/stabil.cpp).
 * Dihitung per titik kisi, bukan per piksel, supaya video 4K tetap ringan; selisihnya jauh di bawah satu piksel.
 */
const val VERTEX_STABIL = """#version 300 es
precision highp float; precision highp int;
in vec2 aPos; uniform int uArah; out vec2 vP; out vec2 vT;
uniform mat3 uM[9]; uniform vec2 uLuas; uniform vec2 uKeluar; uniform float uSapu; uniform float uSisi; uniform float uCermin;
uniform vec2 uPotong; uniform vec2 uGeser; uniform mat4 uSumber;
""" + LENGKUNG + """
vec2 proyeksi(vec3 d){ return d.xy/max(d.z*uSisi, 0.05); }
void main(){
  vec2 b = aPos*0.5 + 0.5;
  vP = uArah == 1 ? vec2(b.y, 1.0 - b.x) : uArah == 2 ? vec2(b.x, 1.0 - b.y) : b;
  vec2 s = vP;
  if (uCermin > 1.5) s.y = 1.0 - s.y; else if (uCermin > 0.5) s.x = 1.0 - s.x;
  vec3 d = vec3((s*2.0 - 1.0)*uKeluar, uSisi);
  vec2 p = proyeksi(uM[4]*d);
  // Baris gambar dibaca pada saat yang berbeda, jadi tiap baris memakai arah HP pada saatnya sendiri
  for (int i = 0; i < 2; i++) { float r = clamp(p.x*uSapu + 0.5, 0.0, 1.0)*8.0; int k = int(min(r, 7.0)); p = proyeksi(mix(uM[k]*d, uM[k + 1]*d, r - float(k))); }
  p = p/uLuas*0.5;
  vT = (uSumber*vec4(p*uPotong + 0.5 - uGeser + lengkung(p), 0.0, 1.0)).xy;
  gl_Position = vec4(aPos, 0.0, 1.0);
}"""

/** Rumus warna sama dengan LOOK_GLSL di Kamera V60 (index.html), ditambah Photographic Styles. */
const val WARNA = """
uniform float uLook; uniform vec4 uL0; uniform vec4 uL1; uniform vec4 uL2; uniform vec4 uL3; uniform vec4 uL4;
uniform vec3 uMix; uniform vec3 uHue[6]; uniform float uTime; uniform vec4 uGaya;
vec3 rgb2hsv(vec3 c){ vec4 K = vec4(0.0, -1.0/3.0, 2.0/3.0, -1.0); vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
  vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r)); float d = q.x - min(q.w, q.y); float e = 1.0e-10;
  return vec3(abs(q.z + (q.w - q.y)/(6.0*d + e)), d/(q.x + e), q.x); }
vec3 hsv2rgb(vec3 c){ vec3 p = abs(fract(c.xxx + vec3(1.0, 2.0/3.0, 1.0/3.0))*6.0 - 3.0); return c.z*mix(vec3(1.0), clamp(p - 1.0, 0.0, 1.0), c.y); }
float hash12(vec2 p){ vec3 p3 = fract(vec3(p.xyx)*0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y)*p3.z); }
// Seberapa mungkin warna ini kulit manusia, dari yang terang sampai gelap: ronanya selalu di sekitar jingga
float kulit(vec3 c){
  vec3 h = rgb2hsv(clamp(c, 0.0, 1.0)); float d = abs(fract(h.x - 0.055 + 0.5) - 0.5);
  return (1.0 - smoothstep(0.035, 0.065, d))*smoothstep(0.12, 0.22, h.y)*(1.0 - smoothstep(0.66, 0.82, h.y))*smoothstep(0.12, 0.25, h.z);
}
// Tone dan Color dari Photographic Styles, lihat Gaya.kt. [asal] = warna sebelum gaya
vec3 aturGaya(vec3 c, vec3 asal){
  const vec3 W = vec3(0.2126, 0.7152, 0.0722);
  float k = uGaya.w > 1.5 ? kulit(asal) : 0.0, L = dot(c, W);
  // Kulit mengikuti terangnya gaya, tetapi rona dan kejenuhannya tetap milik kulit itu
  c = mix(c, clamp(asal*(L/max(dot(asal, W), 0.02)), 0.0, 1.0), 0.8*k);
  float s = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
  float j = uGaya.y > 0.0 ? 0.65*uGaya.y*(1.0 - 0.55*s)*(1.0 - 0.6*k) : 0.8*uGaya.y*(1.0 - 0.25*k);
  c = max(mix(vec3(dot(c, W)), c, 1.0 + j), 0.0);
  c = mix(c, vec3(dot(c, uMix)), uGaya.z);
  L = clamp(dot(c, W), 0.0001, 1.0);
  float n = min(pow(L, exp2(-0.6*uGaya.x)), L*2.0), g = n/L;
  c = mix(vec3(n), c*g, 1.0/(1.0 + 0.6*max(g - 1.0, 0.0))); // bayangan yang diangkat tidak ikut menjadi berwarna
  float m = max(c.r, max(c.g, c.b));
  return m > 1.0 ? n + (c - n)*(1.0 - n)/(m - n) : c;
}
vec3 applyLook(vec3 c, vec2 uv, vec2 px){
  vec3 asal = c, lin = c*c;
  lin *= vec3(1.0 + uL1.x*0.12 + uL1.y*0.03, 1.0 - uL1.y*0.07, 1.0 - uL1.x*0.12 + uL1.y*0.03);
  lin *= exp2(uL0.x);
  vec3 o = sqrt(max(lin, vec3(0.0)));
  vec3 hsv = rgb2hsv(clamp(o, 0.0, 1.0));
  float h6 = hsv.x*6.0;
  vec3 adj = vec3(0.0);
  for (int i = 0; i < 6; i++) { float d = abs(h6 - float(i)); d = min(d, 6.0 - d); adj += uHue[i]*max(0.0, 1.0 - d); }
  float cw = smoothstep(0.04, 0.3, hsv.y);
  hsv.x = fract(hsv.x + adj.x*cw + 1.0);
  hsv.y = clamp(hsv.y*(1.0 + adj.y*cw), 0.0, 1.0);
  hsv.z = clamp(hsv.z + adj.z*cw*hsv.y, 0.0, 1.0);
  o = hsv2rgb(hsv);
  float L = dot(o, vec3(0.2126, 0.7152, 0.0722));
  float s = max(o.r, max(o.g, o.b)) - min(o.r, min(o.g, o.b));
  o = mix(vec3(L), o, uL0.z*(1.0 + uL0.w*(1.0 - s)));
  vec3 x = clamp(o, 0.0, 1.0);
  o = uL0.y >= 0.0 ? mix(x, x*x*(3.0 - 2.0*x), uL0.y) : 0.5 + (x - 0.5)*(1.0 + uL0.y);
  if (uL4.x > 0.5) o = vec3(dot(clamp(o, 0.0, 1.0), uMix));
  o = uL1.z + o*(uL1.w - uL1.z);
  L = dot(o, vec3(0.2126, 0.7152, 0.0722));
  o += uL2.rgb*uL2.a*(1.0 - L)*(1.0 - L) + uL3.rgb*uL3.a*L*L;
  if (uGaya.w > 0.5) return aturGaya(clamp(o, 0.0, 1.0), asal);
  o *= 1.0 - uL4.z*smoothstep(0.3, 1.05, length(uv - 0.5)*1.4142);
  o += (hash12(uv*px + uTime) - 0.5)*uL4.y*(1.0 - abs(L - 0.5)*1.2);
  return clamp(o, 0.0, 1.0);
}"""

/** Keluaran shader: 0 = gambar biasa, 1 = terang saja, 2 = warna saja, untuk disimpan hemat oleh [Penstabil]. */
const val KELUAR = """
uniform int uYuv;
vec4 keluar(vec3 c, float alfa){
  if (uYuv == 0) return vec4(c, alfa);
  float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
  return uYuv == 1 ? vec4(y, 0.0, 0.0, alfa) : vec4((c.b - y)/1.8556 + 0.50196, (c.r - y)/1.5748 + 0.50196, 0.0, alfa);
}"""

/**
 * Menghaluskan bintik memakai gambar itu sendiri saja. Peredam bintik kamera mencampur gambar-gambar sebelumnya; pada orang yang bergerak
 * sisanya tertinggal sebagai bayangan, dan saat HP didiamkan isinya memudar seperti berkabut. Jadi untuk video peredam itu dimatikan.
 *
 * Terangnya dihaluskan dengan titik di dekatnya yang mirip, supaya tulisan dan tepinya tetap tegas. Bintik warnanya menggumpal lebih besar,
 * jadi warnanya diambil dari [PetaWarna], dari petak yang terang dan warnanya mirip.
 * uDerau = besar bintik di gambar ini. Pada gambar yang diperbesar gumpalannya ikut membesar, jadi jangkauannya (uJauh) dilebarkan.
 * uBayang = seberapa banyak bagian yang gelap boleh mengambil terangnya dari peta itu juga, lihat [Koreksi.bayang].
 */
const val REDAM = """
uniform sampler2D uPeta; uniform float uDerau; uniform float uJauh; uniform int uKetuk; uniform float uBayang;
const vec3 TERANG = vec3(0.2126, 0.7152, 0.0722);
vec3 bersih(vec2 s, vec3 c){
  vec2 d = uJauh/vec2(textureSize(uGambar, 0)); float y0 = dot(c, TERANG), ny = y0, wy = 1.0, wk = 1.0; vec3 nk = c - y0;
  for (int i = 0; i < uKetuk; i++) {
    vec2 o = i < 4 ? vec2(i % 2 == 0 ? 1.3 : -1.3, i < 2 ? 1.3 : -1.3) : i < 6 ? vec2(i == 4 ? 3.0 : -3.0, 0.0) : vec2(0.0, i == 6 ? 3.0 : -3.0);
    vec3 q = texture(uGambar, s + o*d).rgb; float y = dot(q, TERANG), b = (y - y0)/uDerau; b *= b;
    float w = exp(-0.16*b), v = exp(-0.04*b);
    ny += y*w; wy += w; nk += (q - y)*v; wk += v;
  }
  float y = ny/wy; vec3 k = nk/wk, n = k*0.3; float w = 0.3, r = y*0.3; vec2 p = 0.8/vec2(textureSize(uPeta, 0));
  for (int i = 0; i < 9; i += 2) { // tengah dan keempat sudutnya
    vec3 m = texture(uPeta, s + vec2(float(i % 3 - 1), float(i/3 - 1))*p).rgb; vec2 q = m.gb - 0.50049;
    vec3 v = vec3(q.x, -(0.2126*q.x + 0.0722*q.y)/0.7152, q.y), e = (v - k)/uDerau;
    float a = (m.r - y)/uDerau, b = exp(-0.3*a*a - 0.1*dot(e, e)); n += v*b; r += m.r*b; w += b;
  }
  y = mix(y, r/w, uBayang*(1.0 - smoothstep(0.1, 0.3, y)));
  return clamp(y + n/w, 0.0, 1.0);
}
"""

/** Lihat [PetaWarna]. Isinya terang, lalu selisih merah dan birunya terhadap terang. */
private const val PETA = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float; precision highp int;
in vec2 vP; out vec4 o; uniform samplerExternalOES uGambar; uniform float uDerau;
const vec3 TERANG = vec3(0.2126, 0.7152, 0.0722);
void main(){
  vec2 d = 0.125/vec2(${PetaWarna.L}.0, ${PetaWarna.T}.0); vec3 t = vec3(0.0);
  for (int i = 0; i < 4; i++) t += texture(uGambar, vP + vec2(i % 2 == 0 ? 1.0 : -1.0, i < 2 ? 1.0 : -1.0)*d).rgb;
  t *= 0.25; float y0 = dot(t, TERANG), w = 2.0; vec3 k0 = t - y0, n = t*2.0;
  for (int i = 0; i < 25; i++) {
    if (i == 12) continue;
    vec3 q = texture(uGambar, vP + (vec2(float(i % 5), float(i/5)) - 2.0)*3.2*d).rgb; float y = dot(q, TERANG), a = (y - y0)/uDerau;
    vec3 e = (q - y - k0)/uDerau; float b = exp(-0.2*a*a - 0.1*dot(e, e)); n += q*b; w += b;
  }
  n /= w; float y = dot(n, TERANG); o = vec4(y, n.r - y + 0.50049, n.b - y + 0.50049, 1.0);
}"""

private const val VERTEX_PETA = """#version 300 es
in vec2 aPos; out vec2 vP; void main(){ vP = aPos*0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }"""

/** Gambar kamera yang sangat kecil dan bersih dari bintik: tiap titiknya merata-rata 25 contoh yang mirip di petaknya. */
class PetaWarna {
    private val program by lazy(LazyThreadSafetyMode.NONE) { Program(PETA, VERTEX_PETA) }
    private val kanvas = arrayOfNulls<Kanvas>(TEMPAT)
    private val isi = arrayOfNulls<Any>(TEMPAT)
    private val waktu = LongArray(TEMPAT)
    private val lama = IntArray(1)
    private var giliran = 0

    /** Peta untuk gambar [dari] yang dipotret pada saat [saat]. Gambar yang sama tidak dihitung dua kali. Panggil sebelum [Program.mulai]. */
    fun untuk(dari: Any, saat: Long, tekstur: Int, derau: Float): Int {
        for (i in 0 until TEMPAT) if (isi[i] === dari && waktu[i] == saat) kanvas[i]?.let { return it.tekstur }
        val i = giliran
        giliran = (i + 1) % TEMPAT
        isi[i] = null
        // Yang sedang digambari bisa saja kanvas lain, jadi dipasang kembali sesudahnya
        GLES30.glGetIntegerv(GLES30.GL_DRAW_FRAMEBUFFER_BINDING, lama, 0)
        val k = kanvas[i] ?: Kanvas(L, T, listOf(GLES30.GL_RGB10_A2)).also { kanvas[i] = it }
        k.pasang()
        program.mulai(L, T, Arah.LAYAR)
        program.tekstur(0, tekstur, "uGambar", GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        GLES30.glUniform1f(program.u("uDerau"), derau)
        program.lukis()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, lama[0])
        isi[i] = dari
        waktu[i] = saat
        return k.tekstur
    }

    companion object {
        const val L = 256
        const val T = 192
        /** Dua lensa bisa tampil bersamaan. */
        private const val TEMPAT = 2
        const val UNIT = 6
    }
}

/** Bintik pada satu gambar: besarnya, [PetaWarna]-nya, dan cara menghaluskannya. */
class Redaman(val derau: Float, val peta: Int, val jauh: Float, val ketuk: Int, val bayang: Float)

/** [r] null = gambarnya sudah bersih. Petanya selalu dipasang karena satu unit tidak boleh dipakai dua jenis tekstur. */
fun Program.redam(r: Redaman?) {
    tekstur(PetaWarna.UNIT, r?.peta ?: 0, "uPeta")
    GLES30.glUniform1f(u("uDerau"), r?.derau ?: 0f)
    GLES30.glUniform1f(u("uJauh"), r?.jauh ?: 1f)
    GLES30.glUniform1i(u("uKetuk"), r?.ketuk ?: 0)
    GLES30.glUniform1f(u("uBayang"), r?.bayang ?: 0f)
}

/** Samakan warna satu lensa dengan lensa utama; hitungannya sama dengan [Koreksi.pada]. */
const val SAMAKAN = """
uniform vec3 uKoreksi; uniform mat3 uCampur; uniform vec3 uHitam; uniform float uKontras;
vec3 samakan(vec3 c){
  vec3 d = (c*c - uHitam)/(1.0 - uHitam), l = min((d + sqrt(d*d + ${Koreksi.LUNAK * Koreksi.LUNAK}*uHitam))*0.5, 1.0);
  if (uKontras == 1.0) l = uKoreksi*l/(1.0 + (uKoreksi - 1.0)*l);
  else { vec3 p = uKoreksi*l*pow(l + ${Koreksi.KAKI}, vec3(uKontras - 1.0)); l = p/(p + pow(1.0 - l, vec3(uKontras))); }
  return sqrt(clamp(uCampur*l, 0.0, 1.0));
}
"""
fun Program.samakan(k: Koreksi) {
    GLES30.glUniform3f(u("uKoreksi"), k.r, k.g, k.b)
    GLES30.glUniformMatrix3fv(u("uCampur"), 1, false, k.campur, 0)
    GLES30.glUniform3f(u("uHitam"), k.hr, k.hg, k.hb)
    GLES30.glUniform1f(u("uKontras"), k.kontras)
}

private fun fragmen(kamera: Boolean) = "#version 300 es\n" +
    (if (kamera) "#extension GL_OES_EGL_image_external_essl3 : require\n" else "") +
    "precision highp float;\nprecision highp int;\nin vec2 vP; in vec2 vG; out vec4 o;\n" +
    "uniform ${if (kamera) "samplerExternalOES" else "sampler2D"} uGambar;\n" +
    "uniform mat4 uSumber; uniform vec2 uPotong; uniform vec2 uGeser; uniform float uCermin; uniform vec2 uUkuran; uniform float uAlfa; uniform vec2 uNada;\n" + SAMAKAN + WARNA + KELUAR + (if (kamera) REDAM else "") + """
void main(){
  vec2 s = (vP - 0.5)*uPotong + 0.5 - uGeser + vG;
  if (uCermin > 1.5) s.y = 1.0 - s.y; else if (uCermin > 0.5) s.x = 1.0 - s.x;
  s = (uSumber*vec4(s, 0.0, 1.0)).xy;
  vec3 c = texture(uGambar, s).rgb;
""" + (if (kamera) "  if (uDerau > 0.0) c = bersih(s, c);\n" else "") + """  c = clamp((c - uNada.x)*uNada.y, 0.0, 1.0); // lihat Nada di Warna.kt
  c = samakan(c);
  if (uLook > 0.001) c = mix(c, applyLook(c, vec2(vP.x, 1.0 - vP.y), uUkuran), uLook);
  o = keluar(c, uAlfa);
}"""

/** Konteks EGL sederhana untuk satu utas. Dengan [induk], tekstur kedua konteks menjadi milik bersama. */
/** @param didahulukan GPU mendahulukan pekerjaan konteks ini, bila HP-nya mengizinkan. Hanya untuk pekerjaan kecil seperti menggambar layar. */
class Egl(induk: Egl? = null, didahulukan: Boolean = false) {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val config: EGLConfig
    private val konteks: EGLContext
    private val kosong: EGLSurface

    init {
        val versi = IntArray(2)
        check(EGL14.eglInitialize(display, versi, 0, versi, 1)) { "EGL tidak bisa dimulai" }
        val pilihan = arrayOfNulls<EGLConfig>(1)
        val jumlah = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        ), 0, pilihan, 0, 1, jumlah, 0)
        config = induk?.config ?: checkNotNull(pilihan[0]) { "Konfigurasi EGL tidak ada" }
        fun buat(vararg tambahan: Int): EGLContext? = EGL14.eglCreateContext(display, config, induk?.konteks ?: EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, *tambahan, EGL14.EGL_NONE), 0)?.takeIf { it != EGL14.EGL_NO_CONTEXT }
        val utama = if (didahulukan && "EGL_IMG_context_priority" in EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty()) buat(PRIORITAS, PRIORITAS_TINGGI) else null
        konteks = checkNotNull(utama ?: buat()) { "Konteks EGL ditolak" }
        kosong = EGL14.eglCreatePbufferSurface(display, config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        pakai(kosong)
    }

    fun permukaan(s: Surface): EGLSurface? =
        EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0)
            .takeIf { it != null && it != EGL14.EGL_NO_SURFACE }

    fun pakai(s: EGLSurface): Boolean = EGL14.eglMakeCurrent(display, s, s, konteks)
    fun pakaiKosong() = pakai(kosong)
    fun tampilkan(s: EGLSurface): Boolean = EGL14.eglSwapBuffers(display, s)
    fun waktu(s: EGLSurface, ns: Long) { EGLExt.eglPresentationTimeANDROID(display, s, ns) }
    fun hapus(s: EGLSurface) { pakaiKosong(); EGL14.eglDestroySurface(display, s) }

    /**
     * Mengisi permukaan [s] dengan [banyak] gambar hitam dari utas dan konteks sendiri, supaya utas gambar tidak ikut tertahan.
     * Permukaannya bebas dipakai lagi setelah utas ini selesai.
     */
    inner class Pemanas(private val s: EGLSurface, private val banyak: Int) : Thread("pemanas") {
        /** Gambar yang sudah lewat; bila tidak bertambah lagi, permukaannya macet. */
        @Volatile var ke = 0
            private set
        /** Berhenti setelah gambar yang sedang dikerjakan. */
        @Volatile var cukup = false

        override fun run() {
            val k = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            if (k != null && k != EGL14.EGL_NO_CONTEXT) {
                if (EGL14.eglMakeCurrent(display, s, s, k)) while (ke < banyak && !cukup) {
                    GLES30.glClearColor(0f, 0f, 0f, 1f)
                    GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                    waktu(s, System.nanoTime())
                    if (!tampilkan(s)) break
                    ke++
                    sleep(16)
                }
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroyContext(display, k)
            }
            EGL14.eglReleaseThread()
        }
    }

    fun tutup() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, kosong)
        EGL14.eglDestroyContext(display, konteks)
        EGL14.eglReleaseThread()
    }

    private companion object { const val PRIORITAS = 0x3100; const val PRIORITAS_TINGGI = 0x3101 } // EGL_IMG_context_priority
}

enum class Arah { LAYAR, PEREKAM, BITMAP }

/** Program GPU yang menggambar satu kotak penuh. */
open class Program(fragmen: String, verteks: String = VERTEX) {
    private val program = GLES30.glCreateProgram()
    private val lokasi = HashMap<String, Int>()

    init {
        for ((jenis, sumber) in listOf(GLES30.GL_VERTEX_SHADER to verteks, GLES30.GL_FRAGMENT_SHADER to fragmen)) {
            val s = GLES30.glCreateShader(jenis)
            GLES30.glShaderSource(s, sumber)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == 1) { "Shader gagal: ${GLES30.glGetShaderInfoLog(s)}" }
            GLES30.glAttachShader(program, s)
        }
        GLES30.glBindAttribLocation(program, 0, "aPos")
        GLES30.glLinkProgram(program)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] == 1) { "Program gagal: ${GLES30.glGetProgramInfoLog(program)}" }
    }

    fun u(nama: String) = lokasi.getOrPut(nama) { GLES30.glGetUniformLocation(program, nama) }

    fun mulai(lebar: Int, tinggi: Int, arah: Arah) {
        GLES30.glViewport(0, 0, lebar, tinggi)
        GLES30.glUseProgram(program)
        GLES30.glUniform1i(u("uArah"), arah.ordinal)
    }

    fun tekstur(unit: Int, id: Int, nama: String, target: Int = GLES30.GL_TEXTURE_2D) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(target, id)
        GLES30.glUniform1i(u(nama), unit)
    }

    fun filter(f: Filter, kuat: Float, waktu: Float) {
        val k = if (f.id == "none") 0f else kuat
        GLES30.glUniform1f(u("uLook"), k)
        if (k <= 0f) return
        GLES30.glUniform4fv(u("uL0"), 1, f.dasar, 0)
        GLES30.glUniform4fv(u("uL1"), 1, f.nada, 0)
        GLES30.glUniform4fv(u("uL2"), 1, f.bayangan, 0)
        GLES30.glUniform4fv(u("uL3"), 1, f.sorotan, 0)
        GLES30.glUniform4fv(u("uL4"), 1, f.efek, 0)
        GLES30.glUniform3fv(u("uMix"), 1, f.campuran, 0)
        GLES30.glUniform3fv(u("uHue"), 6, f.warna, 0)
        GLES30.glUniform1f(u("uTime"), waktu)
        GLES30.glUniform4fv(u("uGaya"), 1, f.gaya, 0)
    }

    fun ukuran(lebar: Int, tinggi: Int, arah: Arah) {
        if (arah == Arah.PEREKAM) GLES30.glUniform2f(u("uUkuran"), tinggi.toFloat(), lebar.toFloat())
        else GLES30.glUniform2f(u("uUkuran"), lebar.toFloat(), tinggi.toFloat())
    }

    fun lukis() {
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, KOTAK)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private var kisi: IntArray? = null

    /** Sama seperti [lukis], tetapi dibagi menjadi [KISI] x [KISI] petak supaya verteksnya bisa melengkungkan gambar. */
    fun lukisKisi() {
        val b = kisi ?: IntArray(2).also { b ->
            GLES30.glGenBuffers(2, b, 0)
            val n = KISI + 1
            val titik = ByteBuffer.allocateDirect(n * n * 8).order(ByteOrder.nativeOrder()).asFloatBuffer()
            for (y in 0..KISI) for (x in 0..KISI) titik.put(x * 2f / KISI - 1f).put(y * 2f / KISI - 1f)
            val urut = ByteBuffer.allocateDirect(KISI * KISI * 12).order(ByteOrder.nativeOrder()).asShortBuffer()
            for (y in 0 until KISI) for (x in 0 until KISI) {
                val i = y * n + x
                for (k in intArrayOf(i, i + 1, i + n, i + 1, i + n + 1, i + n)) urut.put(k.toShort())
            }
            titik.position(0); urut.position(0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, n * n * 8, titik, GLES30.GL_STATIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, b[1])
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, KISI * KISI * 12, urut, GLES30.GL_STATIC_DRAW)
            kisi = b
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, b[1])
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, KISI * KISI * 6, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private companion object {
        const val KISI = 40
        val KOTAK: java.nio.FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    }
}

/** Menggambar sumber dengan filter warna. [kamera] = langsung dari kamera, selain itu tekstur biasa. */
class Pelukis(private val kamera: Boolean) : Program(fragmen(kamera), VERTEX_LENGKUNG) {
    val peta = PetaWarna()
    fun gambar(
        tekstur: Int, sumber: FloatArray, arah: Arah, lebar: Int, tinggi: Int, potong: Pair<Float, Float>,
        cermin: Int, filter: Filter, kuat: Float, waktu: Float, alfa: Float = 1f, koreksi: Koreksi = Koreksi.NETRAL, yuv: Int = 0, geser: Pair<Float, Float>? = null, nada: Nada = Nada.SAMA, redaman: Redaman? = null, lengkungan: Lengkungan? = null,
    ) {
        mulai(lebar, tinggi, arah)
        tekstur(0, tekstur, "uGambar", if (kamera) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D)
        if (kamera) redam(redaman)
        GLES30.glUniformMatrix4fv(u("uSumber"), 1, false, sumber, 0)
        GLES30.glUniform2f(u("uPotong"), potong.first, potong.second)
        GLES30.glUniform2f(u("uGeser"), geser?.first ?: 0f, geser?.second ?: 0f)
        lengkung(lengkungan, potong.first, potong.second)
        GLES30.glUniform1f(u("uCermin"), cermin.toFloat())
        GLES30.glUniform1f(u("uAlfa"), alfa)
        GLES30.glUniform2f(u("uNada"), nada.geser, nada.kali)
        samakan(koreksi)
        GLES30.glUniform1i(u("uYuv"), yuv)
        ukuran(lebar, tinggi, arah)
        filter(filter, kuat, waktu)
        if (alfa < 1f) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE)
        }
        if (lengkungan == null) lukis() else lukisKisi()
        if (alfa < 1f) GLES30.glDisable(GLES30.GL_BLEND)
    }
}

/** Satu atau beberapa tekstur yang bisa digambari sekaligus. Titik nolnya di kiri bawah gambar tegak. */
class Kanvas(val lebar: Int, val tinggi: Int, format: List<Int>, private val tingkat: Int = 1) {
    constructor(lebar: Int, tinggi: Int, jumlah: Int = 1, format: Int = GLES30.GL_RGBA8, tingkat: Int = 1) : this(lebar, tinggi, List(jumlah) { format }, tingkat)

    private val fbo = IntArray(1)
    private val id = IntArray(format.size)
    val tekstur get() = id[0]
    operator fun get(i: Int) = id[i]

    init {
        GLES30.glGenTextures(id.size, id, 0)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        format.forEachIndexed { i, f ->
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[i])
            aturTekstur(GLES30.GL_TEXTURE_2D)
            if (tingkat > 1) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            if (f == GLES30.GL_RGBA32F) { // tidak bisa dihaluskan; hanya dibaca per titik
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            }
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, tingkat, f, lebar, tinggi)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0 + i, GLES30.GL_TEXTURE_2D, id[i], 0)
        }
        GLES30.glDrawBuffers(id.size, IntArray(id.size) { GLES30.GL_COLOR_ATTACHMENT0 + it }, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Kanvas ${lebar}x$tinggi $format ditolak GPU ($status)" }
    }

    inline fun gambari(aksi: () -> Unit) {
        pasang()
        aksi()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    fun pasang() = GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])

    fun hapus() {
        GLES30.glDeleteFramebuffers(1, fbo, 0)
        GLES30.glDeleteTextures(id.size, id, 0)
    }

    /** Siapkan versi-versi kecil setelah selesai digambari. */
    fun mip() {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    }
}

/**
 * Gambar kecil yang hasilnya dibaca prosesor di utas lain. glReadPixels tidak dipakai karena di GPU Adreno perintah itu menahan
 * pemanggilnya sampai GPU selesai, juga bila tujuannya buffer GPU: di V60 14 sampai 21 ms untuk tiap bingkai 4K. Di sini gambarnya
 * dikirim seperti ke layar, dan yang menunggu GPU adalah utas [baca].
 *
 * Android membuang kiriman yang belum sempat diambil saat kiriman berikutnya datang. Jadi dua gambar yang sama-sama dibutuhkan
 * tidak boleh dikirim beruntun lewat kanvas yang sama.
 */
class KanvasKirim(private val egl: Egl, val lebar: Int, val tinggi: Int, baca: Handler) {
    private class Pesanan(val nomor: Long, val ke: ByteBuffer, val saat: Long, val selesai: (Boolean) -> Unit)
    @SuppressLint("WrongConstant")
    private val pembaca = ImageReader.newInstance(lebar, tinggi, PixelFormat.RGBA_8888, MAKS + 1)
    private val permukaan: EGLSurface? = egl.permukaan(pembaca.surface)
    private val pesanan = ConcurrentLinkedQueue<Pesanan>()
    private var nomor = 0L

    init { pembaca.setOnImageAvailableListener({ terima() }, baca) }

    /**
     * [lukis] menggambar tegak (Arah.LAYAR). Isinya disalin ke [ke] sebagai RGBA rapat, baris pertama = atas, lalu [selesai] dipanggil
     * dengan true, urut menurut pesanannya, dari utas pembaca. Pesanan yang gambarnya tidak pernah sampai diberi tahu dengan false.
     * Mengembalikan false bila masih terlalu banyak yang antre. Permukaan yang sedang dipakai ikut berganti.
     */
    fun kirim(ke: ByteBuffer, selesai: (Boolean) -> Unit, lukis: () -> Unit): Boolean {
        if (permukaan == null) return false
        val kini = System.nanoTime()
        if (pesanan.size >= MAKS) while (true) { val p = pesanan.peek() ?: break; if (kini - p.saat < 1_000_000_000L) break; if (pesanan.remove(p)) p.selesai(false) }
        if (pesanan.size >= MAKS || !egl.pakai(permukaan)) return false
        lukis()
        val p = Pesanan(++nomor, ke, kini, selesai)
        pesanan += p
        egl.waktu(permukaan, p.nomor)
        return egl.tampilkan(permukaan).also { if (!it) pesanan.remove(p) }
    }

    private fun terima() {
        while (true) {
            val i = try { pembaca.acquireNextImage() } catch (e: IllegalStateException) { null } ?: return
            val nomor = i.timestamp
            var cocok: Pesanan? = null
            var utuh = false
            try {
                while (true) {
                    val p = pesanan.peek() ?: break
                    if (p.nomor > nomor) break
                    if (!pesanan.remove(p)) continue
                    if (p.nomor == nomor) { cocok = p; break }
                    p.selesai(false)
                }
                cocok?.let { salin(i.planes[0], it.ke); utuh = true }
            } catch (e: RuntimeException) {
                Log.w("KameraPro", "Membaca gambar kecil", e)
            } finally { i.close() }
            cocok?.selesai?.invoke(utuh)
        }
    }

    private fun salin(p: Image.Plane, ke: ByteBuffer) {
        val dari = p.buffer
        val baris = lebar * 4
        ke.position(0)
        for (y in 0 until tinggi) {
            dari.limit(y * p.rowStride + baris)
            dari.position(y * p.rowStride)
            ke.put(dari)
        }
        ke.position(0)
    }

    fun tutup() {
        pembaca.setOnImageAvailableListener(null, null)
        permukaan?.let(egl::hapus)
        pembaca.close()
    }

    private companion object { const val MAKS = 3 }
}

/** Kanvas di luar layar yang hasilnya dibaca menjadi Bitmap. */
class KanvasBitmap(private val lebar: Int, private val tinggi: Int) {
    private val fbo = IntArray(1)
    private val tekstur = IntArray(1)

    init {
        GLES30.glGenTextures(1, tekstur, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tekstur[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, lebar, tinggi)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tekstur[0], 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Kanvas ${lebar}x$tinggi ditolak GPU" }
    }

    /** Isi mentah RGBA, baris pertama = atas. [isi] dipakai ulang supaya tidak membebani memori. */
    fun baca(isi: ByteBuffer, lukis: () -> Unit) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        lukis()
        isi.position(0)
        GLES30.glReadPixels(0, 0, lebar, tinggi, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, isi)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    fun ambil(lukis: () -> Unit): Bitmap {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        lukis()
        val isi = ByteBuffer.allocateDirect(lebar * tinggi * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, lebar, tinggi, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, isi)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        isi.position(0)
        return Bitmap.createBitmap(lebar, tinggi, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(isi) }
    }

    fun hapus() {
        GLES30.glDeleteFramebuffers(1, fbo, 0)
        GLES30.glDeleteTextures(1, tekstur, 0)
    }
}

/** Mengukur lama kerja GPU. Diam saja bila GPU tidak mendukungnya. */
class PengukurGpu {
    private val bisa = GLES30.glGetString(GLES30.GL_EXTENSIONS)?.contains("GL_EXT_disjoint_timer_query") == true
    private val id = IntArray(20).also { if (bisa) GLES30.glGenQueries(it.size, it, 0) }
    private val jenis = IntArray(id.size) { -1 }
    private val jumlah = FloatArray(4)
    private val banyak = IntArray(4)

    /** Rata-rata milidetik, null bila belum terukur. */
    fun rata(j: Int): Float? = if (banyak[j] == 0) null else jumlah[j] / banyak[j]

    fun ulang() { jumlah.fill(0f); banyak.fill(0) }

    inline fun ukur(j: Int, aksi: () -> Unit) { val i = mulai(j); aksi(); selesai(i) }

    fun mulai(j: Int): Int {
        if (!bisa) return -1
        val v = IntArray(1)
        for (i in id.indices) if (jenis[i] >= 0) {
            GLES30.glGetQueryObjectuiv(id[i], GLES30.GL_QUERY_RESULT_AVAILABLE, v, 0)
            if (v[0] == 0) continue
            GLES30.glGetQueryObjectuiv(id[i], GLES30.GL_QUERY_RESULT, v, 0)
            val ms = (v[0].toLong() and 0xFFFFFFFFL) / 1e6f
            if (ms < 500f) { jumlah[jenis[i]] += ms; banyak[jenis[i]]++ }
            jenis[i] = -1
        }
        val i = jenis.indexOf(-1)
        if (i < 0) return -1
        jenis[i] = j
        GLES30.glBeginQuery(LAMA, id[i])
        return i
    }

    fun selesai(i: Int) { if (i >= 0) GLES30.glEndQuery(LAMA) }

    private companion object { const val LAMA = 0x88BF } // GL_TIME_ELAPSED_EXT
}

fun teksturKamera(): Int {
    val t = IntArray(1)
    GLES30.glGenTextures(1, t, 0)
    GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t[0])
    aturTekstur(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
    return t[0]
}

fun teksturBitmap(b: Bitmap): Int {
    val t = IntArray(1)
    GLES30.glGenTextures(1, t, 0)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
    aturTekstur(GLES30.GL_TEXTURE_2D)
    GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
    return t[0]
}

fun aturTekstur(target: Int) {
    GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
    GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
    GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
    GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
}
