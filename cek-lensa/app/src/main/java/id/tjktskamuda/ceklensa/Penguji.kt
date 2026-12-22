package id.tjktskamuda.ceklensa

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.HardwareBuffer
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class Hasil(
    val rute: Rute,
    val info: InfoKamera?,
    val kelas: Kelas?,
    val status: Status,
    val alasan: String,
    val gambar: Bitmap? = null,
    val fps4K: Float? = null,
    val catatan4K: String? = null,
    val lensaAktif: String? = null,
) {
    val ringkas get() = RingkasanRute(rute, kelas, status)
}

/** Layar tempat pratinjau ditampilkan. Semua fungsi dipanggil dari luar utas utama. */
interface Layar {
    val bingkai: AtomicInteger
    fun siapkan(lebar: Int, tinggi: Int): SurfaceTexture?
    fun cuplik(): Bitmap?
}

class Pembatalan { @Volatile var batal = false }

private class Gagal(pesan: String) : Exception(pesan)
private class Dibatalkan : Exception()

class Penguji(private val manager: CameraManager, private val layar: Layar) {
    private val utas = HandlerThread("kamera").apply { start() }
    private val handler = Handler(utas.looper)
    private val eksekutor = Executor { handler.post(it) }

    fun tutup() { utas.quitSafely() }

    // ---- Uji satu jalur ----

    fun uji(rute: Rute, peta: PetaKamera, tanda: Pembatalan): Hasil? {
        val info = peta.infoRute(rute)
        var kelas = info?.kelas.takeIf { rute.jalur != Jalur.ZOOM }
        try {
            return pakai(rute, info, tanda) { cam, surface ->
                val pantau = Pantau()
                val sesi = mulaiSesi(cam, rute, listOf(surface), pantau, CameraDevice.TEMPLATE_PREVIEW, info)
                tungguGambar(cam, pantau, tanda)
                tidur(900, cam, tanda) // beri waktu pencahayaan dan perpindahan lensa

                val fisikAktif = pantau.idFisikAktif
                val fokusSaatIni = pantau.fokus
                if (rute.jalur == Jalur.ZOOM) {
                    val kamera = peta.info(rute.idBuka)
                    val aktif = fisikAktif?.takeIf { kamera != null && it in kamera.idFisik }?.let { peta.info(it)?.kelas }
                    kelas = kelasDariZoom(rute.zoom ?: 1f, aktif, fokusSaatIni, kamera?.fokus)
                }
                val gambar = layar.cuplik()
                val gelap = gambar != null && kecerahan(gambar) < 6
                sesi.tutup()

                val (fps, catatan) = uji4K(cam, rute, info, surface, tanda)
                Hasil(
                    rute, info, kelas,
                    if (gelap) Status.GELAP else Status.MASUK,
                    when {
                        gelap -> "Terbuka, tetapi gambarnya gelap. Pastikan lensa tidak tertutup, lalu uji ulang."
                        rute.jalur == Jalur.ZOOM && kelas == null -> "Gambar masuk, tetapi tidak ada tanda lensa berganti (kemungkinan zoom digital)."
                        rute.jalur == Jalur.ZOOM && kelas == Kelas.UTAMA -> "Gambar masuk, tetapi masih dari lensa utama (zoom digital)."
                        else -> "Gambar masuk."
                    },
                    gambar, fps, catatan,
                    listOfNotNull(
                        fisikAktif?.let { "lensa aktif $it" },
                        fokusSaatIni?.let { "fokus ${desimal(it, 2)} mm" },
                    ).joinToString(", ").ifEmpty { null },
                )
            }
        } catch (_: Dibatalkan) {
            return null
        } catch (e: Exception) {
            if (tanda.batal) return null
            return Hasil(rute, info, kelas, Status.GAGAL, jelaskan(e))
        }
    }

    /** Pratinjau langsung sampai [tanda] dibatalkan. Mengembalikan pesan bila gagal. */
    fun langsung(rute: Rute, peta: PetaKamera, tanda: Pembatalan): String? = try {
        val info = peta.infoRute(rute)
        pakai(rute, info, tanda) { cam, surface ->
            val pantau = Pantau()
            mulaiSesi(cam, rute, listOf(surface), pantau, CameraDevice.TEMPLATE_PREVIEW, info)
            tungguGambar(cam, pantau, tanda)
            while (true) tidur(1000, cam, tanda)
            @Suppress("UNREACHABLE_CODE") null
        }
    } catch (_: Dibatalkan) {
        null
    } catch (e: Exception) {
        if (tanda.batal) null else jelaskan(e)
    }

    private fun uji4K(cam: Perangkat, rute: Rute, info: InfoKamera?, pratinjau: Surface, tanda: Pembatalan): Pair<Float?, String?> {
        if (info?.ada4K != true) return null to null
        var pembaca: ImageReader? = null
        try {
            val waktu = ArrayList<Long>()
            // PRIVATE + VIDEO_ENCODE: aliran yang sama dengan yang dipakai perekam video.
            pembaca = ImageReader.newInstance(
                InfoKamera.UKURAN_4K.width, InfoKamera.UKURAN_4K.height,
                ImageFormat.PRIVATE, 4, HardwareBuffer.USAGE_VIDEO_ENCODE,
            )
            pembaca.setOnImageAvailableListener({ r ->
                try {
                    while (true) {
                        val g = r.acquireNextImage() ?: break
                        synchronized(waktu) { waktu.add(g.timestamp) }
                        g.close()
                    }
                } catch (_: IllegalStateException) {
                }
            }, handler)
            val sesi = mulaiSesi(cam, rute, listOf(pratinjau, pembaca.surface), Pantau(), CameraDevice.TEMPLATE_RECORD, info)
            tidur(2800, cam, tanda)
            sesi.tutup()
            val akhir = synchronized(waktu) { waktu.toList() }.drop(10) // buang bingkai pemanasan
            val hasil = if (akhir.size < 2) 0f else fps(akhir.size, akhir.last() - akhir.first())
            return if (hasil > 0f) hasil to null else null to "4K diminta, tetapi gambarnya tidak masuk"
        } catch (e: Dibatalkan) {
            throw e
        } catch (e: Exception) {
            return null to "4K gagal: ${jelaskan(e)}"
        } finally {
            pembaca?.close()
        }
    }

    // ---- Kamera ----

    private class Perangkat {
        @Volatile var cam: CameraDevice? = null
        @Volatile var galat: String? = null
        @Volatile var ditinggal = false
        val siap = CountDownLatch(1)
        val selesai = CountDownLatch(1)
    }

    private class Sesi(val sesi: CameraCaptureSession, private val selesai: CountDownLatch) {
        fun tutup() {
            try { sesi.stopRepeating() } catch (_: Exception) {}
            try { sesi.close() } catch (_: Exception) {}
            selesai.await(1500, TimeUnit.MILLISECONDS)
        }
    }

    private class Pantau : CameraCaptureSession.CaptureCallback() {
        val jumlah = AtomicInteger()
        @Volatile var fokus: Float? = null
        @Volatile var idFisikAktif: String? = null

        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, h: TotalCaptureResult) {
            fokus = h.get(CaptureResult.LENS_FOCAL_LENGTH)
            idFisikAktif = h.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            jumlah.incrementAndGet()
        }
    }

    private fun <T> pakai(rute: Rute, info: InfoKamera?, tanda: Pembatalan, isi: (Perangkat, Surface) -> T): T {
        if (tanda.batal) throw Dibatalkan()
        val ukuran = info?.pratinjau ?: android.util.Size(640, 480)
        val tekstur = layar.siapkan(ukuran.width, ukuran.height)
            ?: if (tanda.batal) throw Dibatalkan() else throw Gagal("layar pratinjau belum siap")
        val surface = Surface(tekstur)
        val p = Perangkat()
        try {
            buka(rute.idBuka, p)
            return isi(p, surface)
        } finally {
            p.ditinggal = true
            p.cam?.let {
                try { it.close() } catch (_: Exception) {}
                p.selesai.await(3, TimeUnit.SECONDS) // kamera berikutnya baru boleh dibuka setelah ini
            }
            surface.release()
        }
    }

    @SuppressLint("MissingPermission")
    private fun buka(id: String, p: Perangkat) {
        manager.openCamera(id, eksekutor, object : CameraDevice.StateCallback() {
            override fun onOpened(c: CameraDevice) {
                if (p.ditinggal) c.close() else { p.cam = c; p.siap.countDown() }
            }
            override fun onDisconnected(c: CameraDevice) {
                p.galat = "diputus oleh sistem"
                p.siap.countDown(); c.close()
            }
            override fun onError(c: CameraDevice, kode: Int) {
                p.galat = when (kode) {
                    ERROR_CAMERA_IN_USE -> "sedang dipakai aplikasi lain"
                    ERROR_MAX_CAMERAS_IN_USE -> "terlalu banyak kamera terbuka"
                    ERROR_CAMERA_DISABLED -> "dinonaktifkan oleh sistem"
                    ERROR_CAMERA_DEVICE -> "galat perangkat kamera"
                    else -> "galat layanan kamera"
                }
                p.siap.countDown(); c.close()
            }
            override fun onClosed(c: CameraDevice) { p.selesai.countDown() }
        })
        if (!p.siap.await(6, TimeUnit.SECONDS)) throw Gagal("kamera tidak merespons")
        p.galat?.let { throw Gagal(it) }
    }

    private fun mulaiSesi(p: Perangkat, rute: Rute, tujuan: List<Surface>, pantau: Pantau, templat: Int, info: InfoKamera?): Sesi {
        val cam = p.cam ?: throw Gagal(p.galat ?: "kamera tertutup")
        val keluaran = tujuan.map { s -> OutputConfiguration(s).apply { rute.idFisik?.let { setPhysicalCameraId(it) } } }
        val siap = CountDownLatch(1)
        val selesai = CountDownLatch(1)
        val wadah = arrayOfNulls<CameraCaptureSession>(1)
        cam.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, keluaran, eksekutor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { wadah[0] = s; siap.countDown() }
                override fun onConfigureFailed(s: CameraCaptureSession) { siap.countDown() }
                override fun onClosed(s: CameraCaptureSession) { selesai.countDown() }
            }))
        if (!siap.await(6, TimeUnit.SECONDS)) throw Gagal(p.galat ?: "sesi kamera tidak merespons")
        val sesi = wadah[0] ?: throw Gagal(p.galat ?: "kombinasi ini ditolak kamera")

        val permintaan = cam.createCaptureRequest(templat).apply {
            tujuan.forEach { addTarget(it) }
            if (templat == CameraDevice.TEMPLATE_RECORD) info?.rentang30?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            if (Build.VERSION.SDK_INT >= 30) rute.zoom?.let { set(CaptureRequest.CONTROL_ZOOM_RATIO, it) }
        }.build()
        layar.bingkai.set(0)
        sesi.setRepeatingRequest(permintaan, pantau, handler)
        return Sesi(sesi, selesai)
    }

    private fun tungguGambar(p: Perangkat, pantau: Pantau, tanda: Pembatalan) {
        val batas = SystemClock.elapsedRealtime() + 6000
        while (layar.bingkai.get() < 8 || pantau.jumlah.get() < 8) {
            if (SystemClock.elapsedRealtime() > batas) throw Gagal("terbuka, tetapi gambarnya tidak masuk")
            tidur(50, p, tanda)
        }
    }

    private fun tidur(ms: Long, p: Perangkat, tanda: Pembatalan) {
        val batas = SystemClock.elapsedRealtime() + ms
        do {
            if (tanda.batal) throw Dibatalkan()
            p.galat?.let { throw Gagal(it) }
            SystemClock.sleep(minOf(50L, ms))
        } while (SystemClock.elapsedRealtime() < batas)
    }

    private fun kecerahan(b: Bitmap): Int {
        var jumlah = 0L
        var n = 0
        for (y in 0 until b.height step 8) for (x in 0 until b.width step 8) {
            val w = b.getPixel(x, y)
            jumlah += ((w shr 16 and 255) * 3 + (w shr 8 and 255) * 6 + (w and 255)) / 10
            n++
        }
        return if (n == 0) 0 else (jumlah / n).toInt()
    }

    private fun jelaskan(e: Exception): String = when (e) {
        is Gagal -> e.message.orEmpty()
        is SecurityException -> "ditolak sistem (tidak diizinkan)"
        is IllegalArgumentException -> "ditolak sistem (${e.message?.take(90) ?: "ID tidak dikenal"})"
        is CameraAccessException -> "tidak bisa diakses (kode ${e.reason})"
        else -> "${e.javaClass.simpleName}: ${e.message?.take(90)}"
    }
}
