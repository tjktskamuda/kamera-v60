# Emulator hanya sanggup satu sampai dua gambar per detik, jadi pengatur fokusnya tidak pernah punya cukup ukuran. Jendela waktunya diperlebar supaya
# perintah kunci, cari, dan lepas benar-benar dikirim ke kamera tiruannya. Sekalian diperiksa apakah petak ketajamannya tidak terbalik.
import sys
m=sys.argv[1]; J='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/'
def ed(p,ps):
    s=open(J+p).read()
    for a,b in ps: assert s.count(a)==1,(p,s.count(a),a); s=s.replace(a,b)
    open(J+p,'w').write(s)
cari='hanyut' in m or m=='baliksinema'
ed('PengaturFokus.kt',[('t - waktu[i] <= 1000','t - waktu[i] <= 30000'),('if (n < 8) return -1f','if (n < 2) return -1f'),('CUKUP = 0.62f','CUKUP = '+('9f' if cari else '0f')),('t - sejak < 700','t - sejak < 5000')])
P=open(J+'PengaturFokus.kt').read(); import re; P,n=re.subn(r'const val KABUR = [0-9.]+f','const val KABUR = '+('2f' if cari else '-1f'),P); assert n==1; P=P.replace('AGAK_KABUR = 0.6f','AGAK_KABUR = -1f'); open(J+'PengaturFokus.kt','w').write(P)
ed('Kamera.kt',[('fokusSinema.lapor(kini, af, o.objek,','fokusSinema.lapor(kini, af, (kini / 60000).toInt() + 1,'),('kini - zoomSejak > 600, o.asing)','kini - zoomSejak > 600, 0f)')])
ed('Pengenal.kt',[('                if (ada && b.adaPetak) {','''                if (ada && b.adaPetak && bingkaiKe % 6 == 0) {
                    val a = Array(4) { FloatArray(Ketajaman.L * Ketajaman.T) }; val c = FloatArray(Ketajaman.L * Ketajaman.T)
                    fun y(p: Int, q: Int) = b.rgba.get((q.coerceIn(0, Inti.T - 1) * Inti.L + p.coerceIn(0, Inti.L - 1)) * 4 + 1).toInt() and 255
                    for (j in 0 until Ketajaman.T) for (i in 0 until Ketajaman.L) { val u = ((i + 0.5f) / Ketajaman.L * Inti.L).toInt(); val v = ((j + 0.5f) / Ketajaman.T * Inti.T).toInt()
                        val n = maxOf(kotlin.math.abs(y(u + 1, v) - y(u - 1, v)), kotlin.math.abs(y(u, v + 1) - y(u, v - 1))).toFloat(); c[j * Ketajaman.L + i] = (b.petak.get((j * Ketajaman.L + i) * 4 + 1).toInt() and 255).toFloat()
                        a[0][j * Ketajaman.L + i] = n; a[1][(Ketajaman.T - 1 - j) * Ketajaman.L + i] = n; a[2][j * Ketajaman.L + Ketajaman.L - 1 - i] = n; a[3][minOf(Ketajaman.T - 1, j + 3) * Ketajaman.L + i] = n }
                    fun mirip(p: FloatArray): Float { val r = p.average(); val s = c.average(); var x = 0.0; var z = 0.0; var w = 0.0; for (i in p.indices) { x += (p[i] - r) * (c[i] - s); z += (p[i] - r) * (p[i] - r); w += (c[i] - s) * (c[i] - s) }; return (x / Math.sqrt(z * w + 1e-9)).toFloat() }
                    Log.i(TAG, "UJI petak: lurus %.2f terbalik %.2f cermin %.2f geser3 %.2f, rata %.1f, objek %.2f latar %.2f".format(java.util.Locale.ROOT, mirip(a[0]), mirip(a[1]), mirip(a[2]), mirip(a[3]), c.average(), tajam.objek, tajam.latar))
                }
                if (ada && b.adaPetak) {''')])
