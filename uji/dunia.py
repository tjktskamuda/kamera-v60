# Dunia buatan yang dihitung di shader: kedua lensa melihat pola yang sama, dengan letak, skala, dan terang yang sedikit berbeda,
# sementara HP bergoyang. Dipakai untuk mengukur kehalusan pergantian lensa di video. Berlaku untuk versi lama (4.3) dan baru.
import sys
stabil='stabil' in sys.argv[1]; goyang=1 if 'goyang' in sys.argv[1] or (stabil and 'tenang' not in sys.argv[1]) else 0
J='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/'
def ed(p,ps):
    s=open(J+p).read()
    for a,b,n in ps:
        assert s.count(a)==n,(p,s.count(a),a[:110]); s=s.replace(a,b)
    open(J+p,'w').write(s)
baru='class GerakZoom' in open(J+'Logika.kt').read()
DUNIA='''uniform vec4 uDunia; uniform float uTerangi; uniform sampler2D uPola;
vec3 dunia(vec2 s){ vec2 w = (s - 0.5)*2.0*uDunia.xy + uDunia.zw; PARALAKS vec3 k = texture(uPola, w*0.6 + 0.5).rgb; vec3 l = k*k; float g = abs(uTerangi); vec3 z = sqrt(g*l/(1.0 + (g - 1.0)*l)); return uTerangi < 0.0 ? z*0.8588 + 0.0627 : z; }
'''
# paralaks: benda dekat di tengah, terlihat sedikit lebih ke atas oleh lensa tele daripada oleh lensa utama, sedangkan latarnya pas
DUNIA=DUNIA.replace('PARALAKS','vec2 v = w - (abs(uTerangi) > 1.2 ? vec2(0.003, 0.020) : vec2(0.0)); if (max(abs(v.x)*1.5, abs(v.y)) < 0.10) w = v + vec2(0.35, 0.21);' if 'paralaks' in sys.argv[1] else '')
POLA='''object Uji { var d = FloatArray(5); var pola = 0
    fun siap(): Int { if (pola != 0) return pola
        val b = Bitmap.createBitmap(2048, 2048, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b); val r = java.util.Random(7); val p = android.graphics.Paint(1); c.drawColor(0xFF8A8A8A.toInt())
        for (i in 0 until 5200) { val g = 45 + r.nextInt(160); p.color = android.graphics.Color.rgb((g + r.nextInt(40) - 20).coerceIn(0, 255), g, (g + r.nextInt(40) - 20).coerceIn(0, 255)); val j = if (i < 900) 40f + r.nextInt(70) else if (i < 2600) 14f + r.nextInt(22) else 5f + r.nextInt(8); c.drawCircle(r.nextFloat() * 2048, r.nextFloat() * 2048, j, p) }
        TIMPANG
        pola = teksturBitmap(b); return pola } }
'''.replace('        TIMPANG\n','        p.color = 0xFF8A8A8A.toInt(); c.drawRect(0f, 0f, 1000f, 2048f, p)\n' if 'timpang' in sys.argv[1] else '')
PETA='class PetaWarna' in open(J+'Gl.kt').read()
if PETA: ed('MesinGambar.kt',[('    private fun derauPada(lensa: String, waktu: Long): Float {\n','    private fun derauPada(lensa: String, waktu: Long): Float {\n        if (lensa != "tidak ada") return 0f\n',1)])
RED=' + (if (kamera) REDAM else "")' if PETA else ''
ed('Gl.kt',[(('  s = (uSumber*vec4(s, 0.0, 1.0)).xy;\n  vec3 c = texture(uGambar, s).rgb;\n' if PETA else '  vec3 c = texture(uGambar, (uSumber*vec4(s, 0.0, 1.0)).xy).rgb;\n'),'  vec3 c = """ + (if (kamera) "dunia(s)" else "texture(uGambar, (uSumber*vec4(s, 0.0, 1.0)).xy).rgb") + """;\n',1),
 ('\\n" + SAMAKAN + WARNA + KELUAR'+RED+' + """\nvoid main(){\n','\\n" + (if (kamera) DUNIA else "") + SAMAKAN + WARNA + KELUAR'+RED+' + """\nvoid main(){\n',1),
 ('private fun fragmen(kamera: Boolean)',POLA+'const val DUNIA = """'+DUNIA+'"""\nprivate fun fragmen(kamera: Boolean)',1),
 ('        GLES30.glUniform1f(u("uAlfa"), alfa)\n','        GLES30.glUniform1f(u("uAlfa"), alfa)\n        GLES30.glUniform4f(u("uDunia"), Uji.d[0], Uji.d[1], Uji.d[2], Uji.d[3]); GLES30.glUniform1f(u("uTerangi"), Uji.d[4])\n        if (kamera) { GLES30.glActiveTexture(GLES30.GL_TEXTURE7); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, Uji.siap()); GLES30.glUniform1i(u("uPola"), 7) }\n',1)])
hit='''
    /** Goyangan tangan buatan: sudut (tangen) ke kiri dan ke atas pada saat t. */
    private fun ujiSudut(ns: Long): Pair<Float, Float> { val t = ns / 1e9 % 1000.0; return (AMPX * kotlin.math.sin(2 * Math.PI * 0.55 * t)).toFloat() to (AMPY * kotlin.math.sin(2 * Math.PI * 0.8 * t + 1)).toFloat() }
    private fun ujiDunia(m: Masukan) { val tele = m.lensa == "1"; val (y, x) = ujiSudut(m.waktu); val p = (if (tele) 0.376f * 1.02f else 0.752f / 1.07f) / m.zoom
        Uji.d = floatArrayOf(p * m.rasio, p, -y + (if (tele) 0.012f else 0f), x + (if (tele) -0.009f else 0f), (if (tele) 1.35f else 1f) * PUCAT) }
'''
BESAR='besar' if 'besar: Float = tampil) {' in open(J+'MesinGambar.kt').read() else 'tampil'
CUPLIK=('        kanvas.bacaNanti(ke.pbo) { pelukis.gambar(','        ujiDunia(m); kanvas.bacaNanti(ke.pbo) { pelukis.gambar(',1) if 'bacaNanti(ke.pbo)' in open(J+'MesinGambar.kt').read() else ('        return k.kirim(ke, { ada -> h.post { selesai(ada) } }) {\n','        return k.kirim(ke, { ada -> h.post { selesai(ada) } }) {\n            ujiDunia(m)\n',1)
ed('MesinGambar.kt',[('    // ---- Zoom ----\n',hit+'\n    // ---- Zoom ----\n',1),
 CUPLIK,
 ('            val z = bagianTampil(m.besar, '+BESAR+', if (bolehMendahului) 1 / MENDAHULUI else 1f)\n            val (pl, pt) = potongan(m.rasio, rasio)\n','            val z = bagianTampil(m.besar, '+BESAR+', if (bolehMendahului) 1 / MENDAHULUI else 1f)\n            ujiDunia(m)\n            val (pl, pt) = potongan(m.rasio, rasio)\n',1)])
ed('Kamera.kt',[('Pandangan(t.lensa.tanPanjang, t.lensa.tanPendek,','Pandangan(if (t.lensa.id == "1") 0.376f else 0.752f, if (t.lensa.id == "1") 0.282f else 0.564f,',1)])
if baru:
    ed('Penstabil.kt',[('    override fun onAccuracyChanged(','''    init { kotlin.concurrent.thread(isDaemon = true, priority = 10) { var n = SystemClock.elapsedRealtimeNanos(); while (true) { val kini = SystemClock.elapsedRealtimeNanos(); while (n < kini) { n += 2_500_000L; val t = n / 1e9 % 1000.0
        catat(n, (AMPY * 2 * Math.PI * 0.8 * kotlin.math.cos(2 * Math.PI * 0.8 * t + 1)).toFloat(), (AMPX * 2 * Math.PI * 0.55 * kotlin.math.cos(2 * Math.PI * 0.55 * t)).toFloat()) }; Thread.sleep(3) } } }
    override fun onAccuracyChanged(''',1),
     (('{ catat(t, v[0], v[1]); rasakan(t, sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])); IntiStabil.giroskop' if 'rasakan(t, sqrt' in open(J+'Penstabil.kt').read() else '{ catat(t, v[0], v[1]); IntiStabil.giroskop'),'{ IntiStabil.giroskop',1),
     ('    // Jumlah putaran sejak awal,','    // (dipindah) Jumlah putaran sejak awal,',1)])
    # larik giroskop harus sudah ada sebelum utasnya dimulai
    s=open(J+'Penstabil.kt').read(); i=s.index('    private val saat = LongArray(1024)'); j=s.index('    private var ke = 0\n',i)+len('    private var ke = 0\n')
    blok=s[i:j]; s=s[:i]+s[j:]; k=s.index('    init { kotlin.concurrent.thread'); s=s[:k]+blok+s[k:]; open(J+'Penstabil.kt','w').write(s)

if stabil:
    BASI=[x for x in ('jam - waktu < 700_000_000L','jam - waktu < 1_500_000_000L') if x in open(J+'MesinGambar.kt').read()][0]
    UKURNANTI=[x for x in ('if (dari != null && dari === m) rincian.ukur("ukur") { p.ukurNanti(','if (dari != null && dari === m) p.ukurNanti(') if x in open(J+'MesinGambar.kt').read()][0]
    DERAU='' if PETA else [x for x in ('uniform float uDerau; uniform float uJauh; uniform int uKetuk;','uniform float uDerau; uniform float uJauh;','uniform float uDerau;') if x in open(J+'Penstabil.kt').read()][0]
    ed('Tangkapan.kt',[('    var pemakai = 1\n','    var pemakai = 1\n    var d = FloatArray(5)\n',1)])
    ed('MesinGambar.kt',[('        m.waktu = waktuSensor(m)\n','        m.waktu = waktuSensor(m)\n        ujiDunia(m); m.gambar?.d = Uji.d.copyOf()\n',1),
     ('        m.pandang.matriks.copyInto(m.matriks)\n','        for (i in 0..15) m.matriks[i] = if (i % 5 == 0) 1f else 0f\n',1),
     (UKURNANTI,'if (dari != null && dari === m) Uji.d = m.gambar!!.d\n            if (false) '+UKURNANTI[len('if (dari != null && dari === m) '):],1),
     ('it.pajanan = pajananNs; it.sapuan = sapuanNs.coerceIn(0L, 50_000_000L)','it.pajanan = 0L; it.sapuan = 0L',1)])
    ed('Penstabil.kt',[(('uniform bool uSamakan;' if PETA else 'uniform bool uSamakan; '+DERAU)+'\n""" + SAMAKAN + WARNA',('uniform bool uSamakan;' if PETA else 'uniform bool uSamakan; '+DERAU)+'\n""" + DUNIA + SAMAKAN + WARNA',1),('\nvec3 ambil(vec2 s){\n','\nvec3 ambil(vec2 s){\n  if (uTajam > -5.0) return dunia(s);\n',1),
     ('uniform samplerExternalOES uGambar; uniform mat4 uSumber; uniform vec2 uPotong;\nvoid main(){\n','uniform samplerExternalOES uGambar; uniform mat4 uSumber; uniform vec2 uPotong;\n""" + DUNIA + """\nvoid main(){\n',1),
     ('    c += texture(uGambar, (uSumber*vec4(s, 0.0, 1.0)).xy).rgb;\n','    c += dunia(s);\n',1),
     ('            GLES30.glUniform1f(p.u("uAlfa"), l.alfa)\n','            GLES30.glUniform1f(p.u("uAlfa"), l.alfa)\n            ujiPasang(p, l.gambar.d)\n',1),
     ('        GLES30.glUniform2f(pengecil.u("uPotong"), potongX, potongY)\n','        GLES30.glUniform2f(pengecil.u("uPotong"), potongX, potongY)\n        ujiPasang(pengecil, Uji.d)\n',1),
     (*(('/** Menggambar bingkai yang masih di buffer kameranya','XX/** Menggambar bingkai yang masih di buffer kameranya') if 'class PelukisStabil' in open(J+'Penstabil.kt').read() else ('    private fun lukisKecil(','XX    private fun lukisKecil(')),1),
     ('XX','private fun ujiPasang(p: Program, d: FloatArray) { GLES30.glUniform4f(p.u("uDunia"), d[0], d[1], d[2], d[3]); GLES30.glUniform1f(p.u("uTerangi"), d[4]); GLES30.glActiveTexture(GLES30.GL_TEXTURE7); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, Uji.siap()); GLES30.glUniform1i(p.u("uPola"), 7) }\n',1),
     ('        // Jam sensor seharusnya','        if (true) return\n        // Jam sensor seharusnya',1),
     (' }; Thread.sleep(3)','; if (nyala) { IntiStabil.giroskop(inti, n, (AMPY * 2 * Math.PI * 0.8 * kotlin.math.cos(2 * Math.PI * 0.8 * t + 1)).toFloat(), (AMPX * 2 * Math.PI * 0.55 * kotlin.math.cos(2 * Math.PI * 0.55 * t)).toFloat(), 0f); IntiStabil.percepatan(inti, n, 0f, 9.81f, 0f) } }; Thread.sleep(3)',1)])
    ed('Logika.kt',[('if (v.lebar >= 3840) 3600 else 1900','1200',1)])
    ed('Penstabil.kt',[('        val v = buku.baca("stabil_$lensa")','        IntiStabil.ingat(inti, lensa, 0f, if (lensa == 0) 1.07f else 1f / 1.02f); if (lensa < 99) return\n        val v = buku.baca("stabil_$lensa")',1)])
    # Emulator hanya 5-10 gambar per detik; batas tunggunya ikut diperpanjang supaya pengukurannya sempat berjalan seperti di HP
    if 'cepat' not in sys.argv[1]: ed('MesinGambar.kt',[('perekam != null) 700 else','perekam != null) 4000 else',1),(('b.lewatKecil) 900','b.lewatKecil) 5000',1) if 'b.lewatKecil) 900' in open(J+'MesinGambar.kt').read() else ('b.intip != null) 900','b.intip != null) 5000',1))]+([('b.dimintaPenuh > 700','b.dimintaPenuh > 4000',1)] if 'b.dimintaPenuh > 700' in open(J+'MesinGambar.kt').read() else []))
    if 'isi' in sys.argv[1]:
        ed('MesinGambar.kt',[('Keluaran(it, lebar, tinggi, cerminDepan, fps)','Keluaran(it, lebar, tinggi, cerminDepan, 10)',1),('Irama(fps)','Irama(10)',1),(BASI,'jam - waktu < 2_000_000_000L',1)])
        if ' && !penimbang.kewalahan)' in open(J+'MesinGambar.kt').read(): ed('MesinGambar.kt',[(' && !penimbang.kewalahan)',')',1)])
        if 'get() = stabilMs > 900f' in open(J+'MesinGambar.kt').read(): ed('MesinGambar.kt',[('get() = stabilMs > 900f / (perekam?.fps ?: 30)','get() = false',1)])
    if 'hadang' in sys.argv[1]: # utas gambar tertahan 0,45 detik berulang kali selama merekam
        ed('MesinGambar.kt',[('        egl.pakaiKosong()\n        beku?.let { if (it.tahap == 1) { ','        if (perekam != null && dari != null && ++ujiHadang % 25 == 0) Thread.sleep(HADANG)\n        egl.pakaiKosong()\n        beku?.let { if (it.tahap == 1) { ',1),('    private var susulan = false\n' if 'private var susulan' in open(J+'MesinGambar.kt').read() else '    private var stabilMs = 0f\n','    private var ujiHadang = 0\n'+('    private var susulan = false\n' if 'private var susulan' in open(J+'MesinGambar.kt').read() else '    private var stabilMs = 0f\n'),1)])
# pelan: kamera 6 gambar per detik, supaya beban emulator terhadap jarak antar gambar kira-kira seperti 4K di V60
if 'pelan' in sys.argv[1]:
    ed('Kamera.kt',[('        isi(b, konfig, foto)\n        return b\n','        isi(b, konfig, foto)\n        if (!foto) { b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF); b.set(CaptureRequest.SENSOR_FRAME_DURATION, 166_666_667L); b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, 10_000_000L); b.set(CaptureRequest.SENSOR_SENSITIVITY, 400) }\n        return b\n',1)])
    ed('MesinGambar.kt',[('Keluaran(it, lebar, tinggi, cerminDepan, 10)','Keluaran(it, lebar, tinggi, cerminDepan, 6)',1),('Irama(10)','Irama(6)',1),('aturHitungan(fps)\n        buku','aturHitungan(6)\n        buku',1)])
    ed('MesinGambar.kt',[('jam - waktu < 2_000_000_000L','jam - waktu < 5_000_000_000L',1)])
    for x,y in (('umur < 700_000_000L','umur < 3_500_000_000L'),('umur >= 700_000_000L','umur >= 3_500_000_000L')):
        if x in open(J+'Logika.kt').read(): ed('Logika.kt',[(x,y,1)])
# bintik: tiap gambar kamera diberi bintik acak, dan besarnya dilaporkan seperti ISO tinggi. tanpacampur = pembanding tanpa gambar tetangga
if 'uTetangga' in open(J+'Penstabil.kt').read():
    BTK='bintik' in sys.argv[1]; DT='dunia(s)'
    ed('Penstabil.kt',[('texture(uGambar, s + o*d).rgb','titik(s + o*d, uDunia, uTerangi)',1),
     ('  if (uTajam > -5.0) return dunia(s);\n','  if (uTajam > -5.0) return titik(s, uDunia, uTerangi);\n',1),
     ('in vec2 vN[$CAMPUR]; uniform int uBanyak;','in vec2 vN[$CAMPUR]; uniform int uBanyak; uniform vec4 uDuniaN[$CAMPUR]; uniform float uTerangiN[$CAMPUR];',1),
     ('campurkan(texture(uTetangga$n, vN[$n] + $dekat).rgb, texture(uTetangga$n, vN[$n] - $dekat).rgb, texture(uTetangga$n, vN[$n] + ${arah(n * 2.4 + 0.6, 10.0)}).rgb)',
      'campurkan(titik(vN[$n] + $dekat, uDuniaN[$n], uTerangiN[$n]), titik(vN[$n] - $dekat, uDuniaN[$n], uTerangiN[$n]), titik(vN[$n] + ${arah(n * 2.4 + 0.6, 10.0)}, uDuniaN[$n], uTerangiN[$n]))',1),
     ('            if (t == null) continue\n','            GLES30.glUniform4f(p.u("uDuniaN[$i]"), (t?.lapisan ?: utama).gambar.d[0], (t?.lapisan ?: utama).gambar.d[1], (t?.lapisan ?: utama).gambar.d[2], (t?.lapisan ?: utama).gambar.d[3]); GLES30.glUniform1f(p.u("uTerangiN[$i]"), (t?.lapisan ?: utama).gambar.d[4])\n            if (t == null) continue\n',1),
     (DERAU+'\n""" + DUNIA + WARNA',DERAU+'\n""" + DUNIA + TITIK + WARNA',1),
     ('class Lapisan(','const val TITIK = """float acak(vec2 p){ vec3 q = fract(vec3(p.xyx)*0.1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y)*q.z); }\nvec3 titik(vec2 s, vec4 d, float g){ vec2 w = (s - 0.5)*2.0*d.xy + d.zw; vec3 l = texture(uPola, w*0.6 + 0.5).rgb; l *= l; float a = abs(g); vec3 z = sqrt(a*l/(1.0 + (a - 1.0)*l)); if (g < 0.0) z = z*0.8588 + 0.0627;\n'+('  vec2 p = floor(s*vec2(textureSize(uGambar, 0))/3.0) + floor(fract(d.zw*977.0)*5000.0); z += vec3(acak(p) + acak(p + 7.3), acak(p + 19.1) + acak(p + 31.7), acak(p + 47.9) + acak(p + 71.3))*0.12 - 0.12;' if BTK else '')+' return z; }\n"""\nclass Lapisan(',1)])
    if BTK: ed('MesinGambar.kt',[('    private fun derau(g: GambarKamera): Float {\n','    private fun derau(g: GambarKamera): Float {\n        if (g.waktu != -7L) return 0.04f\n',1)])
    if 'tanpacampur' in sys.argv[1]: ed('Logika.kt',[('    if (kini > 0 && (if (gpu','    if (kini > -9) 0 else if (kini > 0 && (if (gpu',1)])
    elif BTK: ed('Logika.kt',[('    if (kini > 0 && (if (gpu','    if (kini > -9) kini else if (kini > 0 && (if (gpu',1)])
for f in ('MesinGambar.kt','Penstabil.kt'):
    t=open(J+f).read().replace('AMPX',str(0.020*goyang)).replace('AMPY',str(0.014*goyang)).replace('HADANG','900' if 'pelan' in sys.argv[1] else '450').replace('PUCAT','(if (m.intip != null && m.gambar?.asal === m.intip) -1f else 1f)' if 'pucat' in sys.argv[1] else '1f'); open(J+f,'w').write(t)

if 'intip' in sys.argv[1]:
    LEBARINTIP='1440' if 'it.lebar - 1440' in open(J+'Logika.kt').read() else '1280'
    ed('Kamera.kt',[('const val BERAT = 3000','const val BERAT = 600',1)])
    ed('Logika.kt',[('it.lebar in 960..1920','it.lebar in 300..1000',1),('- 1f) < 0.01f }','- 1f) < 0.6f }',1),('abs(it.lebar - '+LEBARINTIP+') }','abs(it.lebar - 640) }',1)])
if 'tolakintip' in sys.argv[1]:
    ed('Kamera.kt',[('            c.createCaptureSession(susunan)','            if (intip != null) error("ditolak untuk uji")\n            c.createCaptureSession(susunan)',1)])

if 'catat' in sys.argv[1]:
    ed('Penstabil.kt',[('            kirim(s.waktu) { lebar, tinggi,','            android.util.Log.i("UjiGerak", "${s.waktu} ${l.waktu} ${l.tampil} ${s.lapisan!!.last().gambar.d.joinToString(",")} ${hasil[36]},${hasil[37]},${hasil[38]},${hasil[39]},${hasil[40]},${hasil[41]},${hasil[42]},${hasil[43]},${hasil[44]} ${l.ax} ${s.lapisan!!.size} ${s.lapisan!!.last().geserX},${s.lapisan!!.last().geserY} ${l.hx} ${s.lapisan!!.last().bagianX}")\n            kirim(s.waktu) { lebar, tinggi,',1)])

# sempit: seperti V60, aliran lensa tele 16:9 sedangkan lensa utama 4:3
if 'sempit' in sys.argv[1]:
    ed('MainActivity.kt',[('    private fun aliranUntuk(l: Lensa, v: PilihanVideo, st: Stabil): Ukuran? {\n','    private fun aliranUntuk(l: Lensa, v: PilihanVideo, st: Stabil): Ukuran? {\n        if (ujian == null) return if (l.id == "1") Ukuran(1280, 720) else Ukuran(1280, 960)\n',1)])

if stabil and 'm === calon && !m.terukur) 2500' in open(J+'MesinGambar.kt').read(): ed('MesinGambar.kt',[('m === calon && !m.terukur) 2500','m === calon && !m.terukur) 9000',1)])

# macetpanjang: perekam berhenti sekali, sekitar 25 gambar lamanya (di emulator Sinematik hanya sekitar satu gambar per detik)
if 'macetpanjang' in sys.argv[1]:
    ed('Rekam.kt',[('        rincian.ukur("tunggu perekam") { ','        rincian.ukur("tunggu perekam") { if (++ujiMacet == 14) { Log.i("KameraPro", "uji: perekam berhenti"); Thread.sleep(25_000); Log.i("KameraPro", "uji: perekam jalan lagi") }; ',1),('    private var sedang: Tugas? = null\n','    private var ujiMacet = 0\n    private var sedang: Tugas? = null\n',1)])
    ed('Logika.kt',[('if (sejak == 0L || jam - sejak < 2_000_000_000L) return 0','if (sejak == 0L || jam - sejak < 200_000_000_000L) return 0',1)])
    ed('Penstabil.kt',[('        slot += s\n        return s\n','        slot += s\n        Log.i("KameraPro", "uji: tempat ke-${slot.size}, merekam $merekam")\n        return s\n',1)])
    if 'private fun pangkas()' in open(J+'Penstabil.kt').read(): ed('Penstabil.kt',[('        var lebih = slot.size - banyakSlot(u)\n','        var lebih = slot.size - banyakSlot(u)\n        if (lebih > 0) Log.i("KameraPro", "uji: pangkas $lebih")\n',1)])
elif 'macet' in sys.argv[1]:
    # perekam tertahan 350 ms berulang kali, seperti di V60 saat lensa lain dibuka
    if 'lama' in sys.argv[1]: ed('MesinGambar.kt',[('            rincian.ukur("tunggu perekam") { ','            rincian.ukur("tunggu perekam") { if (++ujiMacet % 12 == 0) Thread.sleep(700); ',1),('    private var stabilMs = 0f\n','    private var ujiMacet = 0\n    private var stabilMs = 0f\n',1)])
    else: ed('Rekam.kt',[('        rincian.ukur("tunggu perekam") { ','        rincian.ukur("tunggu perekam") { if (++ujiMacet % 12 == 0) Thread.sleep(700); ',1),('    private var sedang: Tugas? = null\n','    private var ujiMacet = 0\n    private var sedang: Tugas? = null\n',1)])

# versi lama belum mencatat lamanya sejak lensa diminta
if 'ms sejak diminta' not in open(J+'MesinGambar.kt').read() and '", tanpa lebur"}"); tergantikan' in open(J+'MesinGambar.kt').read():
    ed('MesinGambar.kt',[('", tanpa lebur"}"); tergantikan','", tanpa lebur"}, ${SystemClock.elapsedRealtime() - b.diminta} ms sejak diminta"); tergantikan',1)])

# Gambar penuh pertama di emulator bisa butuh lebih dari 2,5 detik; di V60 0,3 detik
if 'cepat' not in sys.argv[1]: ed('Kamera.kt',[('            aktif = null\n            proses()\n        }, 2500)','            aktif = null\n            proses()\n        }, 8000)',1)])

# Sinematik dengan dua lensa: ukurannya dikecilkan supaya emulator sanggup beberapa gambar per detik
if 'sinema' in sys.argv[1]:
    ed('Sinematik.kt',[('Kanvas(1216, 2160, tingkat = 5)','Kanvas(304, 540, tingkat = 5)',1)])
    ed('Logika.kt',[('    val t = if (sinema) 2160f else','    val t = if (sinema) 540f else',1)])
    P=open(J+'Pengenal.kt').read(); A='if (rinci && sedangRinci) jedaRinci(rataRinci, panas) else jedaKedalaman(rataDalam, panas, kini - sejakTenang, k[10])'; assert P.count(A)==1; P=P.replace(A,'maxOf(6000f, rataDalam * 1.35f + panas)'); open(J+'Pengenal.kt','w').write(P)
    if 'hanyut' in sys.argv[1]: # peta rinci tetap dipakai walau lambat, dan fokusnya selalu dianggap meleset
        P=open(J+'Pengenal.kt').read(); assert P.count('LAMBAT_RINCI = 1100f')==1; open(J+'Pengenal.kt','w').write(P.replace('LAMBAT_RINCI = 1100f','LAMBAT_RINCI = 60000f'))
        P=open(J+'PengaturFokus.kt').read(); assert P.count('const val KABUR = 0.5f')==1; open(J+'PengaturFokus.kt','w').write(P.replace('const val KABUR = 0.5f','const val KABUR = 2f'))
    # Inti emulator setara semua; anggap inti 2 dan 3 yang cepat supaya pemindahannya ikut teruji
    C='kamera-pro/app/src/main/cpp/prosesor.cpp'
    if __import__("os").path.exists(C):
        c=open(C).read(); a='prosesor_cepat("/sys/devices/system/cpu", nullptr)' if 'prosesor_berat' in c else 'prosesor_cepat("/sys/devices/system/cpu")'; assert c.count(a)==1; c=c.replace(a,'0xCull')
        if 'prosesor_berat' in c: a='prosesor_berat("/sys/devices/system/cpu")'; assert c.count(a)==1; c=c.replace(a,'0x4ull')
        open(C,'w').write(c)
# Emulator terlalu lambat untuk dua gambar yang hampir bersamaan, jadi untuk paralaks batasnya dilonggarkan; goyangannya tetap dihitung
if 'paralaks' in sys.argv[1]:
    s=open(J+'MesinGambar.kt').read(); i=s.index('        val serempak = '); k=s.index('\n',i); s=s[:i]+'        val serempak = true || a.sibuk'+s[k:]
    s=s.replace('gerak.buku.baca("skala_$p")?.toFloatOrNull() }','gerak.buku.baca("skala_$p")?.toFloatOrNull() ?: if (p.length > 0) 0.915f else null }'); assert '?: if (p.length > 0) 0.915f' in s; open(J+'MesinGambar.kt','w').write(s)
    s=open(J+'Logika.kt').read(); a='abs(skala - 1f) < 0.1f'; assert a in s; open(J+'Logika.kt','w').write(s)

# telat: seperti ultra-wide V60, gambar lensa kedua sampai jauh lebih lambat daripada gambar lensa utama
if 'telat' in sys.argv[1]:
    ed('Tangkapan.kt',[('pembaca.setOnImageAvailableListener({ isiUlang() }, PENGAMBIL)','pembaca.setOnImageAvailableListener({ if (lebar == 1280 && pembaca.height == 720) PENGAMBIL.postDelayed({ if (!ditutup) isiUlang() }, 700) else isiUlang() }, PENGAMBIL)',1)])
# Campuran tiap bingkai selama lensa berganti dicatat, supaya lamanya bisa dihitung
if 'langkahLebur' in open(J+'MesinGambar.kt').read():
    ed('MesinGambar.kt',[('        if (b != null) satu(b, halus(pudar))\n','        if (b != null) { satu(b, halus(pudar)); if (arah == Arah.LAYAR) Log.i("KameraPro", "uji lebur ${a.lensa}>${b.lensa} %.2f, ${b.stempel}".format(halus(pudar))) }\n',1)])
# hanyut: penstabil optik kedua lensa bergeser sendiri-sendiri, jadi letak yang diingat dari beberapa detik lalu sudah meleset
if 'hanyut' in sys.argv[1]:
    ed('Logika.kt',[('                o[(j * KISI_X + i) * 2 + c] = (n(a, b)','                o[(j * KISI_X + i) * 2 + c] = (if (c == 0) 0.03f else -0.025f) + (n(a, b)',1)])
# kalut: selagi merekam, tombol lensanya ditekan cepat dan acak, sementara membuka dan menutup kamera menahan pemanggilnya seperti di V60
if 'kalut' in sys.argv[1]:
    K=open(J+'Kamera.kt').read()
    if 'fun bukakan' in K: ed('Kamera.kt',[('try { manager.openCamera(id','try { Thread.sleep(600); manager.openCamera(id',1),('try { c.close(); sekalian','try { Thread.sleep(400); c.close(); sekalian',1)])
    else: ed('Kamera.kt',[('            manager.openCamera(t.lensa.id','            Thread.sleep(600); manager.openCamera(t.lensa.id',2),('        l.perangkat.close()\n','        Thread.sleep(400); l.perangkat.close()\n',2)])
    ed('Kamera.kt',[('        val l = lama ?: return\n        penuhkan()\n','        val l = lama ?: return\n        if (mesin.ujiTampil == l.konfig.lensa.id) Log.i(TAG, "uji menutup yang tampil L${l.konfig.lensa.id}", Exception("jejak"))\n        penuhkan()\n',1)])
    ed('MesinGambar.kt',[('    val adaCalon get() =','    val ujiTampil get() = if (pudar == 0f) kini?.lensa else null\n    val adaCalon get() =',1),
        # Tepat saat lensa baru mulai tampil, sebelum kamera diberi tahu, pengguna sudah menekan tombol lain (detik 26,6 dan 41,2 di log 7.2)
        ('tergantikan?.invoke(','if (perekam != null && ++ujiSela % 2 == 0) { (listOf("0", "1", "1u") - a.lensa - b.lensa).firstOrNull()?.let { x -> ujiKetuk?.invoke(x) }; Thread.sleep(200) }; tergantikan?.invoke(',1),
        ('    @Volatile var tergantikan:','    @Volatile var ujiKetuk: ((String) -> Unit)? = null; private var ujiSela = 0\n    @Volatile var tergantikan:',1),
        ('        if (memandu) { kameraLalu =','        if (memandu && perekam != null && SystemClock.elapsedRealtime() - kameraLalu > 1200) Log.i("KameraPro", "uji beku ${SystemClock.elapsedRealtime() - kameraLalu} ms, L${m.lensa}")\n        if (memandu) { kameraLalu =',1)])
    ed('MainActivity.kt',[('        keluar.pasang { mesin.buku.ekor(25) }\n','''        keluar.pasang { mesin.buku.ekor(25) }
        val acak = java.util.Random(11); var ke = 0
        mesin.ujiKetuk = { x -> val t = java.util.concurrent.CountDownLatch(1); runOnUiThread {
            val nama = mapOf("0" to "Lensa Utama", "1" to "Lensa Telefoto", "1u" to "Lensa Ultra-wide")[x]
            val ada = ArrayList<android.view.View>(); window.decorView.findViewsWithText(ada, nama, android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            Log.i("KameraPro", "uji sela $nama"); ada.firstOrNull()?.performClick(); t.countDown() }; t.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
        window.decorView.postDelayed(object : Runnable { override fun run() {
            if (!merekam) { window.decorView.postDelayed(this, 3000); return }
            if (ke >= 90) { if (ke++ == 90) Log.i("KameraPro", "uji kalut selesai"); return }
            val nama = listOf("Lensa Telefoto", "Lensa Ultra-wide", "Lensa Utama").let { it[acak.nextInt(it.size)] }
            val ada = ArrayList<android.view.View>(); window.decorView.findViewsWithText(ada, nama, android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            Log.i("KameraPro", "uji kalut ${ke++} $nama ${ada.size}"); ada.firstOrNull()?.performClick()
            window.decorView.postDelayed(this, acak.nextInt(10).let { if (it < 5) 150L + acak.nextInt(500) else if (it < 8) 700L + acak.nextInt(1500) else 3000L + acak.nextInt(6000) })
        } }, 3000)
''',1)])
