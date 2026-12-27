package id.tjktskamuda.kamerav60pro

import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer

private const val KEPALA = "#version 300 es\nprecision highp float;\nprecision highp int;\nin vec2 vP;\n"
private const val SATU = "out vec4 o;\n"
private const val DUA = "layout(location=0) out vec4 o0; layout(location=1) out vec4 o1;\n"

/** Gambar kecil + peta fokus (alfa), dan orang yang difokuskan. */
private const val MASUK = KEPALA + DUA + """
uniform sampler2D uGambar; uniform sampler2D uPeta;
void main(){
  vec2 k = texture(uPeta, vec2(vP.x, 1.0 - vP.y)).rg;
  o0 = vec4(textureLod(uGambar, vP, 2.0).rgb, k.r);
  o1 = vec4(k.g, 0.0, 0.0, 1.0);
}"""

/** Rentang peta di sekitar tiap titik: di mana tepinya, dan seberapa jauh pita rambut di luar kepala. */
private const val RENTANG_X = KEPALA + DUA + """
uniform sampler2D uA; uniform sampler2D uO;
void main(){
  ivec2 p = ivec2(gl_FragCoord.xy); int maks = textureSize(uA, 0).x - 1;
  vec4 r = vec4(1.0, 0.0, 1.0, 0.0); float od = 0.0;
  for (int i = -4; i <= 4; i++) { float k = texelFetch(uA, ivec2(clamp(p.x + i, 0, maks), p.y), 0).a; r.x = min(r.x, k); r.y = max(r.y, k); }
  r.zw = r.xy;
  for (int i = -14; i <= 14; i += 2) {
    ivec2 q = ivec2(clamp(p.x + i, 0, maks), p.y);
    if (abs(i) > 4) { float k = texelFetch(uA, q, 0).a; r.z = min(r.z, k); r.w = max(r.w, k); }
    if (abs(i) <= 12) od = max(od, texelFetch(uO, q, 0).r);
  }
  o0 = r; o1 = vec4(od, 0.0, 0.0, 1.0);
}"""
private const val RENTANG_Y = KEPALA + DUA + """
uniform sampler2D uA; uniform sampler2D uO; uniform sampler2D uOrang;
void main(){
  ivec2 p = ivec2(gl_FragCoord.xy); int maks = textureSize(uA, 0).y - 1;
  vec4 r = vec4(1.0, 0.0, 1.0, 0.0); float od = 0.0;
  for (int i = -4; i <= 4; i++) { vec4 k = texelFetch(uA, ivec2(p.x, clamp(p.y + i, 0, maks)), 0); r.xz = min(r.xz, k.xz); r.yw = max(r.yw, k.yw); }
  for (int i = -14; i <= 14; i += 2) {
    ivec2 q = ivec2(p.x, clamp(p.y + i, 0, maks));
    if (abs(i) > 4) { vec4 k = texelFetch(uA, q, 0); r.z = min(r.z, k.z); r.w = max(r.w, k.w); }
    if (abs(i) <= 12) od = max(od, texelFetch(uO, q, 0).r);
  }
  // Daerah yang belum pasti: tepi peta, dan pita di luar orang tempat helai rambut berada
  float pita = max(smoothstep(0.06, 0.175, r.y - r.x), smoothstep(0.3, 0.6, od) * (1.0 - smoothstep(0.4, 0.7, texelFetch(uOrang, p, 0).r)));
  o0 = vec4(pita, od > 0.3 ? r.z : r.x, od > 0.3 ? r.w : r.y, od);
  o1 = vec4(0.0);
}"""

/**
 * Di daerah yang belum pasti, tiap titik dinilai dari warnanya: lebih mirip objek yang sudah pasti tajam
 * atau latar yang sudah pasti blur. Ini penapis terpandu berbobot; daerah belum pasti hampir tidak ikut menentukan.
 */
private const val STAT_X = KEPALA + """
layout(location=0) out vec4 o0; layout(location=1) out vec4 o1; layout(location=2) out vec4 o2; layout(location=3) out vec4 o3;
uniform sampler2D uA; uniform sampler2D uPita;
void main(){
  ivec2 p = ivec2(gl_FragCoord.xy); int maks = textureSize(uA, 0).x - 1;
  vec4 a = vec4(0.0), b = vec4(0.0), c = vec4(0.0), d = vec4(0.0);
  for (int i = -14; i <= 14; i += 2) {
    ivec2 q = ivec2(clamp(p.x + i, 0, maks), p.y);
    vec4 s = texelFetch(uA, q, 0); float w = 1.0 - 0.97*texelFetch(uPita, q, 0).r; vec3 I = s.rgb - 0.5;
    a += w*vec4(I, s.a); b += w*vec4(I*s.a, 1.0); c += w*vec4(I.r*I, I.g*I.g); d += w*vec4(I.g*I.b, I.b*I.b, 0.0, 0.0);
  }
  o0 = a/15.0; o1 = b/15.0; o2 = c/15.0; o3 = d/15.0;
}"""
private const val STAT_Y = KEPALA + SATU + """
uniform sampler2D uS0; uniform sampler2D uS1; uniform sampler2D uS2; uniform sampler2D uS3; uniform sampler2D uPita;
void main(){
  ivec2 p = ivec2(gl_FragCoord.xy); int maks = textureSize(uS0, 0).y - 1;
  vec4 a = vec4(0.0), b = vec4(0.0), c = vec4(0.0), d = vec4(0.0);
  for (int i = -14; i <= 14; i += 2) {
    ivec2 q = ivec2(p.x, clamp(p.y + i, 0, maks));
    a += texelFetch(uS0, q, 0); b += texelFetch(uS1, q, 0); c += texelFetch(uS2, q, 0); d += texelFetch(uS3, q, 0);
  }
  float n = max(b.a, 1e-4); a /= n; b /= n; c /= n; d /= n;
  vec3 m = a.rgb; float mp = a.a; vec3 cov = b.rgb - m*mp;
  // Rambut boleh mengikuti warna lebih ketat daripada tepi benda
  float e = mix(2.0e-3, 6.0e-4, smoothstep(0.2, 0.5, texelFetch(uPita, p, 0).a));
  float rr = c.r - m.r*m.r + e, rg = c.g - m.r*m.g, rb = c.b - m.r*m.b, gg = c.a - m.g*m.g + e, gb = d.r - m.g*m.b, bb = d.g - m.b*m.b + e;
  float i00 = gg*bb - gb*gb, i01 = rb*gb - rg*bb, i02 = rg*gb - rb*gg, i11 = rr*bb - rb*rb, i12 = rb*rg - rr*gb, i22 = rr*gg - rg*rg;
  float det = max(rr*i00 + rg*i01 + rb*i02, 1e-12);
  vec3 k = vec3(dot(vec3(i00,i01,i02), cov), dot(vec3(i01,i11,i12), cov), dot(vec3(i02,i12,i22), cov))/det;
  o = vec4(k, mp - dot(k, m));
}"""
private const val LEMBUT = KEPALA + DUA + """
uniform sampler2D uAB; uniform sampler2D uPita;
void main(){
  vec2 px = 1.0/vec2(textureSize(uAB, 0)); vec4 a = vec4(0.0), b = vec4(0.0);
  for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) a += texture(uAB, vP + vec2(i, j)*1.5*px);
  for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) b += texture(uPita, vP + vec2(i, j)*1.5*px);
  o0 = a/9.0; b /= 25.0; o1 = vec4(clamp(b.r*2.0, 0.0, 1.0), b.gba);
}"""

/** Jarak dari bidang fokus untuk satu titik resolusi penuh: -1 jauh di belakang, 0 tajam, 1 jauh di depan. */
private const val NILAI = """
uniform sampler2D uA; uniform sampler2D uAB; uniform sampler2D uPita;
float nilai(vec2 s, vec3 c){
  vec4 ab = texture(uAB, s), t = texture(uPita, s);
  float q = dot(ab.rgb, c - 0.5) + ab.a, r = max(t.b - t.g, 1.0e-3);
  float k = mix(texture(uA, s).a, t.g + smoothstep(0.1, 0.9, (q - t.g)/r)*r, t.r);
  return clamp((k - 0.50196)*2.0, -1.0, 1.0);
}
"""
private const val KASAR = KEPALA + SATU + "uniform sampler2D uGambar;\n" + NILAI + """
void main(){
  // Titik di tepi objek memuat keduanya. Yang diambil warna bagian yang kabur saja, supaya objek yang tajam tidak menodai latarnya.
  vec2 px = 0.25/vec2(360.0, 640.0); float k = 0.0, n = 0.0; vec3 c = vec3(0.0);
  for (int j = -1; j <= 1; j += 2) for (int i = -1; i <= 1; i += 2) {
    vec2 s = vP + vec2(i, j)*px; vec3 x = textureLod(uGambar, s, 0.6).rgb; float q = nilai(s, x), w = q*q + 0.002; c += x*w; k += q*w; n += w; }
  o = vec4(c/n, k/n*0.5 + 0.5);
}"""

/** Objek blur di depan melebar ke luar siluetnya, seperti pada lensa sungguhan. */
private const val DEKAT = KEPALA + SATU + """
uniform sampler2D uA; uniform vec2 uArahGeser; uniform float uJari; uniform float uAwal;
void main(){
  vec2 px = uArahGeser/vec2(180.0, 320.0); float m = 0.0;
  for (int i = -12; i <= 12; i++) { float f = 1.0 - abs(float(i))/(uJari + 1.0); if (f <= 0.0) continue;
    vec4 t = texture(uA, vP + float(i)*px); m = max(m, (uAwal > 0.5 ? max(t.a - 0.505, 0.0)*2.0 : t.r)*f); }
  o = vec4(m, 0.0, 0.0, 1.0);
}"""

/** Bokeh: tiap titik mengumpulkan tetangga yang lingkaran blurnya mencapai titik ini. Objek tajam tidak pernah ikut meleber. */
private const val BOKEH = KEPALA + SATU + """
uniform sampler2D uA; uniform sampler2D uDekat; uniform float uJari; uniform float uSampel;
void main(){
  vec2 px = 1.0/vec2(360.0, 640.0); vec4 t = texture(uA, vP);
  if (abs(t.a - 0.5) < 0.015 && texture(uDekat, vP).r < 0.02) { o = vec4(t.rgb, 1.0); return; } // tetap tajam, tidak perlu dihitung
  float pusat = (0.5 - t.a)*2.0*uJari, lebar = abs(pusat), R = uJari + 1.0, langkah = R*R/(2.0*uSampel), n = 1.0;
  // Pola titik diputar berbeda pada tiap 2 x 2 piksel; RATA lalu meratakannya sehingga guratan hilang
  ivec2 g = ivec2(gl_FragCoord.xy) & 1; float putar = float(g.x + 2*g.y), r = 0.5 + 0.2*putar;
  vec2 arah = vec2(cos(putar*0.6), sin(putar*0.6)); const mat2 emas = mat2(-0.73736888, 0.67549029, -0.67549029, -0.73736888);
  vec3 j = t.rgb*t.rgb;
  for (int i = 0; i < 400; i++) {
    if (r >= R) break;
    vec4 s = texture(uA, vP + arah*r*px);
    float d = (0.5 - s.a)*2.0*uJari, l = abs(d);
    if (d > pusat) l = min(l, lebar*2.0);
    j += mix(j/n, s.rgb*s.rgb, smoothstep(r - 0.5, r + 0.5, l)); n += 1.0;
    r += langkah/r; arah = emas*arah;
  }
  o = vec4(sqrt(j/n), 1.0);
}"""
private const val RATA = KEPALA + SATU + """
uniform sampler2D uA;
void main(){
  vec2 px = 1.0/vec2(360.0, 640.0); vec3 c = texture(uA, vP).rgb*4.0;
  c += (texture(uA, vP + vec2(px.x, 0.0)).rgb + texture(uA, vP - vec2(px.x, 0.0)).rgb + texture(uA, vP + vec2(0.0, px.y)).rgb + texture(uA, vP - vec2(0.0, px.y)).rgb)*2.0;
  c += texture(uA, vP + px).rgb + texture(uA, vP - px).rgb + texture(uA, vP + vec2(px.x, -px.y)).rgb + texture(uA, vP + vec2(-px.x, px.y)).rgb;
  o = vec4(c/16.0, 1.0);
}"""
/**
 * Kaburnya membesar sedikit demi sedikit dari tepi bidang fokus, seperti pada lensa. Menumpuk gambar tajam dengan gambar yang sudah kabur
 * terlihat sebagai bayangan di sekeliling tiap garis. Selama lingkarannya masih kecil, kaburnya dihitung langsung dari gambar penuh; begitu
 * cukup besar untuk disimpan di gambar kecil tanpa terlihat bedanya, barulah hasil [BOKEH] yang dipakai.
 */
private const val GABUNG = KEPALA + SATU + "uniform sampler2D uGambar; uniform sampler2D uBlur; uniform sampler2D uDekat; uniform sampler2D uKasar; uniform float uJari; uniform float uAda; uniform vec3 uJaga; uniform float uCermin; uniform vec2 uUkuran;\n" +
    NILAI + WARNA + KELUAR + """
void main(){
  vec2 s = vP;
  if (uCermin > 1.5) s.y = 1.0 - s.y; else if (uCermin > 0.5) s.x = 1.0 - s.x;
  vec3 c = textureLod(uGambar, s, 0.0).rgb;
  if (uAda > 0.001) {
    float k = nilai(s, c), r = max((abs(k) - 0.06)*1.06, texture(uDekat, s).r)*uJari*uAda, t = smoothstep(1.4, 2.6, r); // satuan titik gambar kecil
    if (r > 0.12 && t < 1.0) {
      vec2 px = r/vec2(360.0, 640.0); float n = 1.0, tingkat = log2(1.0 + 1.6*r); vec3 a = c;
      for (int i = 0; i < 12; i++) {
        float z = 2.39996*float(i); vec2 q = s + vec2(cos(z), sin(z))*sqrt((float(i) + 0.8)/12.0)*px;
        // Titik yang tajam bukan milik lapisan ini, jadi tidak ikut meleber
        float w = smoothstep(0.0, 0.5, abs(texture(uKasar, q).a - 0.5)*2.0*uJari/r); a += textureLod(uGambar, q, tingkat).rgb*w; n += w;
      }
      c = a/n;
    }
    if (t > 0.0) c = mix(c, texture(uBlur, s).rgb, t);
  }
  if (uJaga != vec3(1.0)) { vec3 l = c*c; c = sqrt(uJaga*l/(1.0 + (uJaga - 1.0)*l)); } // lihat PenjagaWarna; putih tetap putih
  if (uLook > 0.001) c = mix(c, applyLook(c, vec2(vP.x, 1.0 - vP.y), uUkuran), uLook);
  o = keluar(c, 1.0);
}"""

/** Lihat [Ketajaman]. Tiap petak diwakili 16 titik di tengahnya; jaraknya dalam titik video 1080 x 1920, tidak bergantung ukuran gambarnya. */
private const val TAJAM = KEPALA + SATU + "uniform sampler2D uGambar;\n" + """
float a(vec2 q, float t){ return dot(textureLod(uGambar, q, t).rgb, vec3(0.299, 0.587, 0.114)); }
void main(){
  vec2 px = 1.0/vec2(1080.0, 1920.0), x = vec2(px.x, 0.0), y = vec2(0.0, px.y); float dekat = 0.0, jauh = 0.0;
  for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) {
    vec2 q = vP + (vec2(float(i), float(j))*2.0 - 3.0)*px;
    dekat = max(dekat, max(abs(a(q + 1.5*x, 0.0) - a(q - 1.5*x, 0.0)), abs(a(q + 1.5*y, 0.0) - a(q - 1.5*y, 0.0))));
    jauh = max(jauh, max(abs(a(q + 5.0*x, 2.0) - a(q - 5.0*x, 2.0)), abs(a(q + 5.0*y, 2.0) - a(q - 5.0*y, 2.0))));
  }
  o = vec4(dekat*KUAT, jauh*KUAT, 0.0, 1.0);
}"""

private fun <T> malas(buat: () -> T) = lazy(LazyThreadSafetyMode.NONE, buat)

/**
 * Efek Sinematik di GPU. Bekerja pada gambar yang sudah jadi (setelah zoom dan pergantian lensa), jadi berlaku
 * sama untuk semua lensa. Tiap bingkai ditahan sampai peta fokusnya sendiri selesai dihitung, sehingga blur
 * tidak pernah tertinggal dari objek yang bergerak. Dipanggil dari utas GPU.
 */
class Sinematik {
    class Slot {
        val gambar by malas { Kanvas(1216, 2160, tingkat = 5) }
        val analisis = Pengenal.Bingkai()
        var waktu = 0L
        var bebas = true
        /** Letak bingkai ini untuk [Penstabil], atau null bila penstabil mati. */
        var letak: Penstabil.Letak? = null
        /** Dari kamera depan. */
        var depan = false
        /** Peta fokusnya sudah selesai, tinggal menunggu giliran tampil. */
        var siap = false
        /** Zoom di layar saat bingkai ini diterima. */
        var tampil = 1f
        /** Zoom gambarnya sendiri dibanding [tampil]; di bawah 1 selama zoom keluar, lihat [lebarPenampung]. */
        var lebar = 1f
        /** Lensanya baru saja berganti, jadi warnanya dijaga; dan gambar kecilnya sudah terbaca. */
        var jaga = false
        @Volatile var terbaca = false
        /** Gambar kecil untuk penstabil: sudah terisi, dan masih dibaca utas lain. */
        @Volatile var kecilAda = false
        @Volatile var kecilSibuk = false
        val kecil: ByteBuffer = ByteBuffer.allocateDirect(IntiStabil.L * IntiStabil.T * 4)
        /** Kedua gambar kecil dibaca sekaligus: untuk penstabil di atas, untuk analisis di bawahnya. Di kanan gambar penstabil ada petak [Ketajaman]. */
        val bacaan: ByteBuffer = ByteBuffer.allocateDirect(Inti.L * (Inti.T + IntiStabil.T) * 4)

        fun pisahkan(adaKecil: Boolean) {
            val baris = Inti.L * 4
            fun salin(dari: Int, banyak: Int, ke: ByteBuffer) { bacaan.limit(dari + banyak); bacaan.position(dari); ke.put(bacaan) }
            analisis.rgba.clear()
            salin(IntiStabil.T * baris, Inti.T * baris, analisis.rgba)
            analisis.rgba.clear()
            if (adaKecil) { kecil.clear(); for (y in 0 until IntiStabil.T) salin(y * baris, IntiStabil.L * 4, kecil); kecil.clear() }
            analisis.petak.clear()
            for (y in 0 until Ketajaman.T) salin((IntiStabil.T - Ketajaman.T + y) * baris + IntiStabil.L * 4, Ketajaman.L * 4, analisis.petak)
            analisis.petak.clear()
            bacaan.clear()
            kecilAda = adaKecil
            analisis.adaPetak = true
        }
    }

    // Satu sedang tampil, sisanya menampung gambar selama analisisnya sesekali lebih lama dari jarak antar gambar
    private val slot = List(6) { Slot() }
    var terakhir: Slot? = null
        private set

    private val penyalin by malas { Pelukis(false) }
    private val identitas = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    private val peta = IntArray(1)
    private val presisi = if (GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty().contains("GL_EXT_color_buffer_float")) GLES30.GL_RGBA32F else GLES30.GL_RGBA16F

    private val kMasuk by malas { Kanvas(270, 480, 2) }
    private val kRentangX by malas { Kanvas(270, 480, 2) }
    private val kRentang by malas { Kanvas(270, 480, 2) }
    private val kStat by malas { Kanvas(270, 480, 4, presisi) }
    private val kAB by malas { Kanvas(270, 480, 1, GLES30.GL_RGBA16F) }
    private val kLembut by malas { Kanvas(270, 480, listOf(GLES30.GL_RGBA16F, GLES30.GL_RGBA8)) }
    private val kKasar by malas { Kanvas(360, 640) }
    private val kDekatX by malas { Kanvas(180, 320) }
    private val kDekat by malas { Kanvas(180, 320) }
    private val kBokeh by malas { Kanvas(360, 640) }
    private val kRata by malas { Kanvas(360, 640) }

    private val pMasuk by malas { Program(MASUK) }
    private val pRentangX by malas { Program(RENTANG_X) }
    private val pRentangY by malas { Program(RENTANG_Y) }
    private val pStatX by malas { Program(STAT_X) }
    private val pStatY by malas { Program(STAT_Y) }
    private val pLembut by malas { Program(LEMBUT) }
    private val pKasar by malas { Program(KASAR) }
    private val pDekat by malas { Program(DEKAT) }
    private val pBokeh by malas { Program(BOKEH) }
    private val pRata by malas { Program(RATA) }
    private val pGabung by malas { Program(GABUNG) }
    private val pTajam by malas { Program(TAJAM.replace("KUAT", Ketajaman.KUAT.toString())) }
    /** Pengali terang linear tiap warna, lihat [PenjagaWarna]. */
    var jaga = floatArrayOf(1f, 1f, 1f)
    private var jari = 0f
    /** [jari] pada gambar yang sedang diolah: gambar yang lebih lebar isinya lebih kecil, jadi blurnya juga. */
    private var jariKini = 0f

    // Menyiapkan semuanya sekaligus membuat gambar kamera berhenti sesaat, jadi dicicil satu per bingkai.
    private val persiapan = ArrayDeque<() -> Any>().apply {
        slot.forEach { s -> add { s.gambar } }
        addAll(listOf({ penyalin }, { listOf(kMasuk, kRentangX, kRentang) }, { listOf(kStat, kAB, kLembut) }, { listOf(kKasar, kDekatX, kDekat, kBokeh, kRata) }))
        addAll(listOf({ pMasuk }, { pRentangX }, { pRentangY }, { pStatX }, { pStatY }, { pLembut }, { pKasar }, { pDekat }, { pBokeh }, { pRata }, { pGabung }, { pTajam }))
    }

    /** Kerjakan satu bagian persiapan; true bila sudah siap dipakai. */
    fun selangkah(): Boolean {
        val t = persiapan.removeFirstOrNull() ?: return true
        t()
        return false
    }

    init {
        GLES30.glGenTextures(1, peta, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, peta[0])
        aturTekstur(GLES30.GL_TEXTURE_2D)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RG8, Inti.L, Inti.T)
        val galat = GLES30.glGetError()
        if (galat != 0) Log.w("KameraPro", "Menyiapkan Sinematik: GL $galat")
    }

    /** 0 = terbaik. Dinaikkan bila GPU tidak sanggup mengejar 30 bingkai per detik. */
    var mutu = 0
    private var berat = 0

    /** [ms] = lama GPU mengerjakan bingkai terakhir. */
    fun sesuaikan(ms: Float) {
        berat = if (ms > 27f) berat + 1 else maxOf(0, berat - 2)
        if (berat > 40 && mutu < SAMPEL.lastIndex) { mutu++; berat = 0; Log.i("KameraPro", "Mutu blur diturunkan ke $mutu") }
    }

    /** Dipanggil di luar mode Sinematik, supaya bingkai lama tidak muncul lagi nanti. */
    fun lupakan() { terakhir = null; mutu = 0; berat = 0; jari = 0f }

    /** Tempat untuk bingkai baru, atau null bila semua masih dianalisis. */
    fun kosong(): Slot? = slot.firstOrNull { it.bebas && !it.kecilSibuk && it !== terakhir }

    /**
     * Kirim gambar kecilnya untuk dianalisis tanpa menunggu GPU. [kecil] melukis gambar kecil untuk penstabil mulai baris [Inti.T] dari
     * bawah. [selesai] dipanggil dari utas pembaca, urut menurut kirimannya.
     */
    fun siapkan(s: Slot, kirim: KanvasKirim, kecil: (() -> Unit)?, selesai: (Boolean) -> Unit): Boolean {
        s.gambar.mip()
        s.kecilAda = false
        s.analisis.adaPetak = false
        return kirim.kirim(s.bacaan, { ada -> if (ada) s.pisahkan(kecil != null); selesai(ada) }) {
            penyalin.gambar(s.gambar.tekstur, identitas, Arah.LAYAR, Inti.L, Inti.T, 1f to 1f, 0, DAFTAR_FILTER[0], 0f, 0f)
            kecil?.invoke()
            pTajam.mulai(Ketajaman.L, Ketajaman.T, Arah.LAYAR)
            GLES30.glViewport(IntiStabil.L, Inti.T, Ketajaman.L, Ketajaman.T)
            pTajam.tekstur(0, s.gambar.tekstur, "uGambar")
            pTajam.lukis()
        }
    }

    private inline fun lewat(p: Program, k: Kanvas, atur: Program.() -> Unit) {
        k.gambari {
            p.mulai(k.lebar, k.tinggi, Arah.LAYAR)
            p.atur()
            p.lukis()
        }
    }

    fun proses(s: Slot, dt: Float, bukaan: Float) {
        terakhir = s
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, peta[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        s.analisis.peta.rewind()
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, Inti.L, Inti.T, GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, s.analisis.peta)
        jari += (jariBlur(bukaan) - jari) * (1f - kotlin.math.exp(-dt / 0.12f))
        jariKini = jari * s.lebar

        lewat(pMasuk, kMasuk) { tekstur(0, s.gambar.tekstur, "uGambar"); tekstur(1, peta[0], "uPeta") }
        lewat(pRentangX, kRentangX) { tekstur(0, kMasuk.tekstur, "uA"); tekstur(1, kMasuk[1], "uO") }
        lewat(pRentangY, kRentang) { tekstur(0, kRentangX.tekstur, "uA"); tekstur(1, kRentangX[1], "uO"); tekstur(2, kMasuk[1], "uOrang") }
        lewat(pStatX, kStat) { tekstur(0, kMasuk.tekstur, "uA"); tekstur(1, kRentang.tekstur, "uPita") }
        lewat(pStatY, kAB) { for (i in 0..3) tekstur(i, kStat[i], "uS$i"); tekstur(4, kRentang.tekstur, "uPita") }
        lewat(pLembut, kLembut) { tekstur(0, kAB.tekstur, "uAB"); tekstur(1, kRentang.tekstur, "uPita") }
        lewat(pKasar, kKasar) { tekstur(0, s.gambar.tekstur, "uGambar"); nilai(this) }
        lewat(pDekat, kDekatX) { dekat(this, kKasar.tekstur, 1f, 0f, 1f) }
        lewat(pDekat, kDekat) { dekat(this, kDekatX.tekstur, 0f, 1f, 0f) }
        lewat(pBokeh, kBokeh) {
            tekstur(0, kKasar.tekstur, "uA")
            tekstur(1, kDekat.tekstur, "uDekat")
            GLES30.glUniform1f(u("uJari"), jariKini)
            GLES30.glUniform1f(u("uSampel"), SAMPEL[mutu])
        }
        lewat(pRata, kRata) { tekstur(0, kBokeh.tekstur, "uA") }
    }

    private fun nilai(p: Program) {
        p.tekstur(1, kMasuk.tekstur, "uA")
        p.tekstur(2, kLembut.tekstur, "uAB")
        p.tekstur(3, kLembut[1], "uPita")
    }

    private fun dekat(p: Program, dari: Int, x: Float, y: Float, awal: Float) {
        p.tekstur(0, dari, "uA")
        GLES30.glUniform2f(p.u("uArahGeser"), x, y)
        GLES30.glUniform1f(p.u("uJari"), jariKini / 2)
        GLES30.glUniform1f(p.u("uAwal"), awal)
    }

    /** Gambar bingkai yang terakhir di-[proses]. */
    fun gambar(arah: Arah, lebar: Int, tinggi: Int, cermin: Int, filter: Filter, kuat: Float, waktu: Float, yuv: Int = 0) {
        val s = terakhir ?: return
        pGabung.mulai(lebar, tinggi, arah)
        pGabung.tekstur(0, s.gambar.tekstur, "uGambar")
        nilai(pGabung)
        pGabung.tekstur(4, kRata.tekstur, "uBlur")
        pGabung.tekstur(5, kDekat.tekstur, "uDekat")
        pGabung.tekstur(6, kKasar.tekstur, "uKasar")
        GLES30.glUniform1f(pGabung.u("uJari"), jariKini)
        GLES30.glUniform3f(pGabung.u("uJaga"), jaga[0], jaga[1], jaga[2])
        val t = ((jariKini - 0.4f) / 1.2f).coerceIn(0f, 1f)
        GLES30.glUniform1f(pGabung.u("uAda"), t * t * (3 - 2 * t))
        GLES30.glUniform1f(pGabung.u("uCermin"), cermin.toFloat())
        GLES30.glUniform1i(pGabung.u("uYuv"), yuv)
        pGabung.ukuran(lebar, tinggi, arah)
        pGabung.filter(filter, kuat, waktu)
        pGabung.lukis()
    }

    private companion object {
        /** Banyaknya titik yang dikumpulkan bokeh untuk tiap tingkat mutu. */
        val SAMPEL = floatArrayOf(140f, 100f, 72f)
    }
}
