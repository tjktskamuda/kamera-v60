# Dunia buatan yang dihitung di shader: kedua lensa melihat pola yang sama, dengan letak, skala, dan terang yang sedikit berbeda,
# sementara HP bergoyang. Dipakai untuk mengukur kehalusan pergantian lensa di video. Berlaku untuk versi lama (4.3) dan baru.
import sys
J='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/'
def ed(p,ps):
    s=open(J+p).read()
    for a,b,n in ps:
        assert s.count(a)==n,(p,s.count(a),a[:110]); s=s.replace(a,b)
    open(J+p,'w').write(s)
baru='class GerakZoom' in open(J+'Logika.kt').read()
DUNIA='''uniform vec4 uDunia; uniform float uTerangi;
float dh(vec2 p){ vec3 q = fract(vec3(p.xyx)*0.1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y)*q.z); }
float dn(vec2 p){ vec2 i = floor(p), f = fract(p); f = f*f*(3.0 - 2.0*f); return mix(mix(dh(i), dh(i + vec2(1.0,0.0)), f.x), mix(dh(i + vec2(0.0,1.0)), dh(i + vec2(1.0)), f.x), f.y); }
vec3 dunia(vec2 s){ vec2 w = (s - 0.5)*2.0*uDunia.xy + uDunia.zw + 7.0;
  float a = dn(w*11.0), b = dn(w*29.0 + 5.0), c = dn(w*71.0 + 9.0); vec3 k = 0.18 + 0.5*(0.45*a + 0.33*b + 0.22*c) + 0.12*vec3(dn(w*7.0 + 3.0), dn(w*9.0 + 13.0), dn(w*8.0 + 23.0));
  vec3 l = k*k; return sqrt(uTerangi*l/(1.0 + (uTerangi - 1.0)*l)); }
'''
ed('Gl.kt',[('  vec3 c = texture(uGambar, (uSumber*vec4(s, 0.0, 1.0)).xy).rgb;\n','  vec3 c = " + (if (kamera) "dunia(s)" else "texture(uGambar, (uSumber*vec4(s, 0.0, 1.0)).xy).rgb") + ";\\n" + """',1),
 ('uniform vec3 uKoreksi;\\n" + WARNA + KELUAR + """\nvoid main(){\n','uniform vec3 uKoreksi;\\n" + (if (kamera) DUNIA else "") + WARNA + KELUAR + """\nvoid main(){\n',1),
 ('private fun fragmen(kamera: Boolean)','object Uji { var d = FloatArray(5) }\nconst val DUNIA = """'+DUNIA+'"""\nprivate fun fragmen(kamera: Boolean)',1),
 ('        GLES30.glUniform1f(u("uAlfa"), alfa)\n','        GLES30.glUniform1f(u("uAlfa"), alfa)\n        GLES30.glUniform4f(u("uDunia"), Uji.d[0], Uji.d[1], Uji.d[2], Uji.d[3]); GLES30.glUniform1f(u("uTerangi"), Uji.d[4])\n',1)])
s=open(J+'Gl.kt').read(); s=s.replace('+ ";\\n" + """  // Samakan','+ ";\\n" + """\n  // Samakan'); open(J+'Gl.kt','w').write(s)
hit='''
    /** Goyangan tangan buatan: sudut (tangen) ke kiri dan ke atas pada saat t. */
    private fun ujiSudut(ns: Long): Pair<Float, Float> { val t = ns / 1e9 % 1000.0; return (0.020 * kotlin.math.sin(2 * Math.PI * 0.55 * t)).toFloat() to (0.014 * kotlin.math.sin(2 * Math.PI * 0.8 * t + 1)).toFloat() }
    private fun ujiDunia(m: Masukan) { val tele = m.lensa == "1"; val (y, x) = ujiSudut(m.waktu); val p = (if (tele) 0.2372f * 1.02f else 0.752f) / m.zoom
        Uji.d = floatArrayOf(p * m.rasio, p, -y + (if (tele) 0.012f else 0f), x + (if (tele) -0.009f else 0f), if (tele) 1.35f else 1f) }
'''
ed('MesinGambar.kt',[('    // ---- Zoom ----\n',hit+'\n    // ---- Zoom ----\n',1),
 ('        kanvas.baca(isi) { pelukis.gambar(','        ujiDunia(m); kanvas.baca(isi) { pelukis.gambar(',1),
 ('            val z = bagianTampil(m.besar, tampil)\n            val (pl, pt) = potongan(m.rasio, rasio)\n','            val z = bagianTampil(m.besar, tampil)\n            ujiDunia(m)\n            val (pl, pt) = potongan(m.rasio, rasio)\n',1)])
ed('Kamera.kt',[('Pandangan(t.lensa.tanPanjang, t.lensa.tanPendek,','Pandangan(if (t.lensa.id == "1") 0.2372f else 0.752f, if (t.lensa.id == "1") 0.1779f else 0.564f,',1)])
if baru:
    ed('Penstabil.kt',[('    override fun onAccuracyChanged(','''    init { kotlin.concurrent.thread(isDaemon = true) { while (true) { val n = SystemClock.elapsedRealtimeNanos(); val t = n / 1e9 % 1000.0
        catat(n, (0.014 * 2 * Math.PI * 0.8 * kotlin.math.cos(2 * Math.PI * 0.8 * t + 1)).toFloat(), (0.020 * 2 * Math.PI * 0.55 * kotlin.math.cos(2 * Math.PI * 0.55 * t)).toFloat()); Thread.sleep(3) } } }
    override fun onAccuracyChanged(''',1),
     ('{ catat(t, v[0], v[1]); IntiStabil.giroskop','{ IntiStabil.giroskop',1),
     ('    // Jumlah putaran sejak awal,','    // (dipindah) Jumlah putaran sejak awal,',1)])
    # larik giroskop harus sudah ada sebelum utasnya dimulai
    s=open(J+'Penstabil.kt').read(); i=s.index('    private val saat = LongArray(1024)'); j=s.index('    private var ke = 0\n',i)+len('    private var ke = 0\n')
    blok=s[i:j]; s=s[:i]+s[j:]; k=s.index('    init { kotlin.concurrent.thread'); s=s[:k]+blok+s[k:]; open(J+'Penstabil.kt','w').write(s)
