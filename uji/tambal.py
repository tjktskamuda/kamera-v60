# Mengganti kamera dan giroskop dengan klip buatan. Hanya untuk uji di emulator.
import sys, re
J='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/'; mode=sys.argv[1]; salin='salin' in mode; klip='putar' if mode=='stabilputar' else 'orang' if mode=='orang' else 'jalan'
def ed(p,ps):
    s=open(J+p).read()
    for a,b in ps:
        assert s.count(a)==1,(p,s.count(a),a[:90]); s=s.replace(a,b)
    open(J+p,'w').write(s)
def semua(p,ps):
    s=open(J+p).read()
    for a,b,n in ps:
        assert s.count(a)==n,(p,s.count(a),a[:90]); s=s.replace(a,b)
    open(J+p,'w').write(s)
if 'class PetaWarna' in open(J+'Gl.kt').read():
    s=open(J+'Gl.kt').read(); i=s.index('private const val PETA = '); j=s.index('private const val VERTEX_PETA',i); b=s[i:j]; assert b.count('samplerExternalOES')==1
    s=s[:i]+b.replace('#extension GL_OES_EGL_image_external_essl3 : require\n','').replace('samplerExternalOES','sampler2D')+s[j:]; a='program.tekstur(0, tekstur, "uGambar", GLES11Ext.GL_TEXTURE_EXTERNAL_OES)'; assert s.count(a) in (1,2); open(J+'Gl.kt','w').write(s.replace(a,'program.tekstur(0, tekstur, "uGambar")'))
semua('Penstabil.kt',[
('#extension GL_OES_EGL_image_external_essl3 : require\n','',2),('uniform samplerExternalOES uGambar;','uniform sampler2D uGambar;',2),
('"uGambar", android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES)','"uGambar")',2),
('class Gerak(ctx: Context,','class Gerak(val ctx: Context,',1),
*([('uniform samplerExternalOES uTetangga$it;','uniform sampler2D uTetangga$it;',1),('"uTetangga$i", android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES)','"uTetangga$i")',1)] if 'uTetangga' in open('kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/Penstabil.kt').read() else []),
('        // Jam sensor seharusnya','        if (true) return\n        // Jam sensor seharusnya',1),
])
ed('Tangkapan.kt',[
('class GambarKamera(','object Uji { lateinit var tekstur: () -> Int }\nclass GambarKamera('),
('        val t = teksturKamera()\n        val egl = i.hardwareBuffer?.use { IntiGambar.pasang(it, t) } ?: 0L\n','        val t = Uji.tekstur()\n        val egl = 1L\n'),
('        IntiGambar.lepas(egl)\n',''),
])
ed('MesinGambar.kt',[
('    private var stabilMs = 0f\n','''    private var stabilMs = 0f
    // ---- uji ----
    private val ujiPelukis by lazy { Pelukis(false) }
    private val ujiGerak by lazy { gerak.ctx.assets.open("uji/gerak.csv").bufferedReader().readLines().map { l -> l.split(',').map { it.toDouble() } } }
    private var ujiT = 0.0; private var ujiMilikSlot = false
    init { Uji.tekstur = { ujiMilikSlot = true; ujiMaju(); ujiTeks } }
    private var ujiN = 0; private var ujiR = 0; private var ujiTeks = 0
    private val ujiMatriks = floatArrayOf(1f,0f,0f,0f, 0f,-1f,0f,0f, 0f,0f,1f,0f, 0f,1f,0f,1f)
    private fun ujiMaju(): Double {
        val lama = ujiR
        ujiN++
        if (perekam != null && ujiR < 119) ujiR++
        if (ujiTeks != 0 && !ujiMilikSlot) GLES30.glDeleteTextures(1, intArrayOf(ujiTeks), 0)
        ujiTeks = teksturBitmap(android.graphics.BitmapFactory.decodeStream(gerak.ctx.assets.open("uji/$ujiR.jpg")))
        val t = 1000 + ujiN / 30.0
        ujiT = t
        val f = 0.2 + ujiR / 30.0
        val g = ujiGerak
        if (ujiN == 1) for (i in 0..200) { val n = ((t - 0.6 + i * 0.0025) * 1e9).toLong(); IntiStabil.percepatan(gerak.inti, n, g[0][4].toFloat(), g[0][5].toFloat(), g[0][6].toFloat()); IntiStabil.giroskop(gerak.inti, n, 0f, 0f, 0f) }
        if (ujiR == lama) for (i in 1..13) { val n = ((t + 0.05 - 1 / 30.0 + i / 390.0) * 1e9).toLong(); val r = g.minByOrNull { abs(it[0] - f) }!!; IntiStabil.percepatan(gerak.inti, n, r[4].toFloat(), r[5].toFloat(), r[6].toFloat()); IntiStabil.giroskop(gerak.inti, n, 0f, 0f, 0f) }
        else for (r in g) if (r[0] > f + 0.05 - 1 / 30.0 && r[0] <= f + 0.05) { val n = ((r[0] - f + t) * 1e9).toLong(); IntiStabil.percepatan(gerak.inti, n, r[4].toFloat(), r[5].toFloat(), r[6].toFloat()); IntiStabil.giroskop(gerak.inti, n, r[1].toFloat(), r[2].toFloat(), r[3].toFloat()) }
        return t
    }
'''),
('                pelukis.gambar(x.tekstur, x.matriks, Arah.LAYAR, lebar, tinggi, l.bagianX','                ujiPelukis.gambar(ujiTeks, ujiMatriks, Arah.LAYAR, lebar, tinggi, l.bagianX'),
('        val tengah = (m.waktu + tengahBaca(m)) * 1e-9\n','        val tengah = if (m.gambar != null) ujiT else ujiMaju()\n'),
('(dari.waktu + tengahBaca(dari) + geser) * 1e-9 else','tengah else'),
('p.perkecil(m.tekstur, m.matriks,','p.perkecil(ujiTeks, ujiMatriks,'),
('        m.pandang.matriks.copyInto(m.matriks)\n','        ujiMatriks.copyInto(m.matriks)\n'),
('tampilSensor, catatan(m.lensa).sapuan * 1e-9,','tampilSensor, 0.02,'),
*([
('        ukurEfek(2) { slot.gambar.gambari { sumber(a, b, Arah.LAYAR, slot.gambar.lebar, slot.gambar.tinggi, 0, DAFTAR_FILTER[0], 0f, 0f'+(', besar' if 'SAMPAI_LAYAR' in open(J+'MesinGambar.kt').read() else '')+') } }\n',''),
('p.lukisKecil(m.tekstur, m.matriks,','p.lukisKecil(ujiTeks, ujiMatriks,'),
('        } else null\n        if (pengisi != null) diisi++\n','        } else { ujiMaju(); null }\n        if (pengisi != null) diisi++\n'),
('        val jeda = if (antreJam','        slot.gambar.gambari { ujiPelukis.gambar(ujiTeks, ujiMatriks, Arah.LAYAR, slot.gambar.lebar, slot.gambar.tinggi, 0.75f to 1f, 0, DAFTAR_FILTER[0], 0f, 0f) }\n        val jeda = if (antreJam'),
] if 'antreSinema += slot' in open(J+'MesinGambar.kt').read() else [
('        slot.gambar.gambari { sumber(a, b, Arah.LAYAR, slot.gambar.lebar, slot.gambar.tinggi, 0, DAFTAR_FILTER[0], 0f, 0f) }\n',''),
('        slot.letak = if (penstabilJalan) siapkanPenstabil()?.let { letakkan(it, a, b, dari, jam, slot.kecil) } else null\n','        slot.letak = if (penstabilJalan) siapkanPenstabil()?.let { letakkan(it, a, b, dari, jam, slot.kecil) } else { ujiMaju(); null }\n'),
('        s.siapkan(slot)\n',''),
('        val jeda = if (antreJam','        slot.gambar.gambari { ujiPelukis.gambar(ujiTeks, ujiMatriks, Arah.LAYAR, slot.gambar.lebar, slot.gambar.tinggi, 0.75f to 1f, 0, DAFTAR_FILTER[0], 0f, 0f) }\n        s.siapkan(slot)\n        val jeda = if (antreJam'),
]),
])
ed('Kamera.kt',[('Pandangan(t.lensa.tanPanjang, t.lensa.tanPendek,','Pandangan(0.752f, 0.564f,')])
if salin: ed('MainActivity.kt',[('tanpaSalinMati = false','tanpaSalinMati = true')])
ed('Logika.kt',[('if (v.lebar >= 3840) 3600 else 1900','1200')])
import shutil,os; A='kamera-pro/app/src/main/assets/uji'; os.makedirs(A,exist_ok=True)
for f in os.listdir(f'uji/klip/{klip}'): shutil.copy(f'uji/klip/{klip}/{f}',A)

if 'const val POTRET = ' in open(J+'Gl.kt').read():
    s=open(J+'Gl.kt').read(); i=s.index('private const val POTRET = '); j=s.index('/** Membaca empat petak kecil',i); b=s[i:j]; assert b.count('samplerExternalOES')==1
    s=s[:i]+b.replace('#extension GL_OES_EGL_image_external_essl3 : require\n','').replace('samplerExternalOES','sampler2D')+s[j:]
    s=s.replace('"uGambar", GLES11Ext.GL_TEXTURE_EXTERNAL_OES)','"uGambar")')
    if mode.startswith('bayangan'): # bintik buatan; lensa utama mencampur gambar lama kecuali lewat jalur manual
        a='        return ByteArray(n * n * Campuran.BANYAK) { i ->'; assert s.count(a)==1; s=s.replace(a,'        return UjiBintik.bubuhi(n * n * Campuran.BANYAK) { i ->')
        s+='''
object UjiBintik {
    @Volatile var campur = 0f
    private var lama: FloatArray? = null
    private val r = java.util.Random(3)
    fun bubuhi(n: Int, isi: (Int) -> Byte): ByteArray {
        val l = lama; val c = if (l == null) 0f else campur
        val b = FloatArray(n) { i -> val x = (isi(i).toInt() and 255) * 0.7f + 30f + 5f * r.nextGaussian().toFloat(); if (l == null) x else c * l[i] + (1 - c) * x }
        lama = b
        return ByteArray(n) { b[it].toInt().coerceIn(0, 255).toByte() }
    }
}
'''
    open(J+'Gl.kt','w').write(s)
    if mode.startswith('bayangan'): # emulator hanya sanggup beberapa gambar per detik: tunggu lebih lama, dan hitung urutannya, bukan jamnya
        ed('MesinGambar.kt',[('siap.await(banyak * 1000L / fps + 3000,','siap.await(90_000L,'),('Potret(Math.round((m.stempel - p.mula) * p.fps / 1e9).toInt(),','Potret(p.isi.size,')])
        ed('MainActivity.kt',[('tungguUji(u, 7000)','tungguUji(u, 60_000)')])
    if mode.startswith('bayangan'): ed('Kamera.kt',[('        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)\n','        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)\n        if (k === aktif) UjiBintik.campur = if (k.lensa.peran == Peran.UTAMA && '+('k.redam != CaraRedam.PRATINJAU_SATU' if 'pratinjau' in mode else '(k.redam.pratinjau || s.ev == 0)')+') 0.7f else 0f\n')])
    if mode.startswith('bayangan'): ed('MainActivity.kt',[('acuan.iso < 1000','acuan.iso < 0')]) # kamera emulator selalu ISO 100
