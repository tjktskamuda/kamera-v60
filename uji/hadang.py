# Kamera emulator -> Penampung, dengan utas gambar yang berulang kali tertahan. Menghitung gambar yang dipotret tetapi tidak sampai.
J='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/'
open(J+'UjiActivity.kt','w').write("""package id.tjktskamuda.kamerav60pro
import android.app.Activity
import android.hardware.camera2.*
import android.hardware.camera2.params.*
import android.os.*
import android.util.Log
import java.util.concurrent.Executors

class UjiActivity : Activity() {
    /** Isi yang dibaca lewat KanvasKirim harus sama dengan glReadPixels, urut, dan lengkap. */
    private fun ujiKirim(egl: Egl) { UJIKIRIM }
    override fun onCreate(b: Bundle?) { super.onCreate(b)
        val m = getSystemService(CameraManager::class.java); val e = Executors.newSingleThreadExecutor()
        val h = Handler(HandlerThread("gambar", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper)
        val dipotret = java.util.Collections.synchronizedList(ArrayList<Long>()); val sampai = java.util.Collections.synchronizedList(ArrayList<Long>())
        h.post {
            val egl = Egl(); ujiKirim(egl); val kembali = Pengembalian(); val tahan = ArrayList<GambarKamera>(); var n = 0
            lateinit var p: Penampung
            p = Penampung(640, 480, 15, true, UTAS) { egl.pakaiKosong(); kembali.kembalikan()
                p.ambil()?.let { g -> sampai += g.waktu; tahan += g; if (tahan.size > 8) kembali.lepas(tahan.removeAt(0)); kembali.tandai(); kembali.kembalikan(20_000_000L); n++; Thread.sleep(if (n % 40 == 0) 230 else 12) } }
            m.openCamera("0", e, object : CameraDevice.StateCallback() {
                override fun onDisconnected(c: CameraDevice) {}
                override fun onError(c: CameraDevice, x: Int) { Log.e("UjiHadang", "galat $x") }
                override fun onOpened(c: CameraDevice) { c.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(p.surface)), e, object : CameraCaptureSession.StateCallback() {
                    override fun onConfigureFailed(s: CameraCaptureSession) { Log.e("UjiHadang", "ditolak") }
                    override fun onConfigured(s: CameraCaptureSession) { val r = c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(p.surface) }.build()
                        s.setSingleRepeatingRequest(r, e, object : CameraCaptureSession.CaptureCallback() { override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, t: TotalCaptureResult) { t.get(CaptureResult.SENSOR_TIMESTAMP)?.let { dipotret += it } } }) } })) } })
        }
        Handler(Looper.getMainLooper()).postDelayed({
            val a = sampai.toList(); val d = dipotret.toList().filter { it >= a.first() && it <= a.last() }; val s = d.count { x -> a.none { kotlin.math.abs(it - x) < 2_000_000L } }
            Log.i("UjiHadang", "dipotret ${d.size} (%.1f/detik), sampai ${a.size}, tidak sampai $s, urut ${a == a.sorted()}".format((d.size - 1) * 1e9 / (d.last() - d.first())))
        }, 40_000)
    }
}
""")
t=open(J+'UjiActivity.kt').read()
KIRIM='''
        val l = 120; val t = 160
        val b = android.graphics.Bitmap.createBitmap(l, t, android.graphics.Bitmap.Config.ARGB_8888); val r = java.util.Random(3)
        for (y in 0 until t) for (x in 0 until l) b.setPixel(x, y, android.graphics.Color.rgb((x * 2 + r.nextInt(8)).coerceAtMost(255), (y + r.nextInt(8)).coerceAtMost(255), r.nextInt(256)))
        val tekstur = teksturBitmap(b); val satuan = FloatArray(16) { if (it % 5 == 0) 1f else 0f }; val p = Pelukis(false)
        fun gambar(a: Arah, k: Float) = p.gambar(tekstur, satuan, a, l, t, k to k, 0, DAFTAR_FILTER[0], 0f, 0f)
        val acuan = java.nio.ByteBuffer.allocateDirect(l * t * 4); val kanvas = KanvasBitmap(l, t)
        val baca = Handler(HandlerThread("baca").apply { start() }.looper); val kirim = KanvasKirim(egl, l, t, baca)
        val hasil = java.util.Collections.synchronizedList(ArrayList<Int>()); val isi = List(3) { java.nio.ByteBuffer.allocateDirect(l * t * 4) }
        val bebas = java.util.concurrent.ConcurrentLinkedQueue(isi); var dikirim = 0; var ditolak = 0; var beda = 0; var tidak = 0; var terlama = 0L
        for (i in 0 until 60) { val k = 0.4f + 0.01f * i
            egl.pakaiKosong(); kanvas.baca(acuan) { gambar(Arah.BITMAP, k) }; val harap = ByteArray(l * t * 4); acuan.position(0); acuan.get(harap)
            val ke = bebas.poll() ?: run { Thread.sleep(40); bebas.poll() }; if (ke == null) { ditolak++; continue }
            val w = System.nanoTime()
            val ya = kirim.kirim(ke, { ada -> if (!ada) tidak++; var n = 0; for (j in harap.indices) if (kotlin.math.abs((ke.get(j).toInt() and 255) - (harap[j].toInt() and 255)) > 2) n++; if (ada && n > 20) synchronized(hasil) { beda++ }; if (ada) hasil += i; bebas += ke }) { gambar(Arah.LAYAR, k) }
            terlama = maxOf(terlama, System.nanoTime() - w); if (ya) dikirim++ else { ditolak++; bebas += ke } }
        egl.pakaiKosong(); Thread.sleep(6000)
        Log.i("UjiHadang", "KanvasKirim: dikirim $dikirim ditolak $ditolak kembali ${hasil.size} hilang $tidak urut ${hasil == hasil.sorted()} isi berbeda $beda terlama ${terlama / 1000000} ms")
        kirim.tutup(); kanvas.hapus()'''
t=t.replace('UJIKIRIM',KIRIM if 'class KanvasKirim' in open(J+'Gl.kt').read() else '')
open(J+'UjiActivity.kt','w').write(t.replace('UTAS','Pompa(h)' if 'class Pompa' in open(J+'Tangkapan.kt').read() else 'h'))
p='kamera-pro/app/src/main/AndroidManifest.xml'; s=open(p).read(); assert s.count('</application>')==1
open(p,'w').write(s.replace('</application>','    <activity android:name=".UjiActivity" android:exported="true" />\n    </application>'))
