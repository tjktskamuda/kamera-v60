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
    override fun onCreate(b: Bundle?) { super.onCreate(b)
        val m = getSystemService(CameraManager::class.java); val e = Executors.newSingleThreadExecutor()
        val h = Handler(HandlerThread("gambar", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper)
        val dipotret = java.util.Collections.synchronizedList(ArrayList<Long>()); val sampai = java.util.Collections.synchronizedList(ArrayList<Long>())
        h.post {
            val egl = Egl(); val kembali = Pengembalian(); val tahan = ArrayList<GambarKamera>(); var n = 0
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
t=open(J+'UjiActivity.kt').read(); open(J+'UjiActivity.kt','w').write(t.replace('UTAS','Pompa(h)' if 'class Pompa' in open(J+'Tangkapan.kt').read() else 'h'))
p='kamera-pro/app/src/main/AndroidManifest.xml'; s=open(p).read(); assert s.count('</application>')==1
open(p,'w').write(s.replace('</application>','    <activity android:name=".UjiActivity" android:exported="true" />\n    </application>'))
