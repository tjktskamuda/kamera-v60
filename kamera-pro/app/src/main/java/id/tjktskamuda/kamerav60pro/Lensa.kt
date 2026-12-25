package id.tjktskamuda.kamerav60pro

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import kotlin.math.abs

/** Satu lensa beserta kemampuan yang dilaporkan sistem. */
class Lensa(val id: String, val peran: Peran, c: CC) {
    val depan = peran == Peran.DEPAN
    val setara: Float? = setara(c)
    val sudutSensor: Int = c[CC.SENSOR_ORIENTATION] ?: 90
    val sensor: Rect = c[CC.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: Rect(0, 0, 4000, 3000)
    val rentangZoom: Range<Float> = c[CC.CONTROL_ZOOM_RATIO_RANGE] ?: Range(1f, 1f)

    private val peta = c[CC.SCALER_STREAM_CONFIGURATION_MAP]
    private val layar: List<Size> = peta?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()

    val foto: Size = peta?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty().let { s ->
        s.filter { empatTiga(it) }.maxByOrNull(::luas) ?: s.maxByOrNull(::luas) ?: Size(640, 480)
    }
    val pratinjau: Size = layar.filter { abs(it.height.toFloat() / it.width - foto.height.toFloat() / foto.width) < 0.02f }
        .let { s -> s.filter { it.width <= 1920 }.maxByOrNull(::luas) ?: s.minByOrNull(::luas) }
        ?: layar.filter { it.width <= 1920 }.maxByOrNull(::luas) ?: Size(640, 480)

    val rentangFps: List<Range<Int>> = c[CC.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.toList().orEmpty()

    /** Ukuran 16:9 yang bisa direkam. Selain daftar utama, 720p disertakan sebagai cadangan. */
    val video: List<PilihanVideo> = run {
        val rekam = peta?.getOutputSizes(MediaRecorder::class.java)?.toSet().orEmpty()
        (PILIHAN_VIDEO + PilihanVideo(1280, 720, 30)).filter { p ->
            val s = Size(p.lebar, p.tinggi)
            val durasi = if (s in layar) peta?.getOutputMinFrameDuration(SurfaceTexture::class.java, s) ?: 0L else 0L
            s in rekam && s in layar && durasi <= 1_000_000_000L / p.fps + 200_000L &&
                rentangFps.any { it.lower <= p.fps && it.upper == p.fps }
        }
    }

    /** Semua ukuran yang sanggup dikirim secepat [fps]. */
    private fun ukuranLancar(fps: Int) = layar.filter { s ->
        (peta?.getOutputMinFrameDuration(SurfaceTexture::class.java, s) ?: Long.MAX_VALUE) <= 1_000_000_000L / fps + 200_000L
    }.map { Ukuran(it.width, it.height) }

    /** Aliran kecil sebangun dengan [u], untuk menyiapkan lensa ini tanpa membebani pengolah gambar. */
    fun ukuranIntip(u: Size, fps: Int): Size? = pilihIntip(ukuranLancar(maxOf(fps, 30)), Ukuran(u.width, u.height))?.let { Size(it.lebar, it.tinggi) }

    fun aliranStabil(v: PilihanVideo, cara: Stabil, sinema: Boolean) = aliranStabil(ukuranLancar(v.dasar().fps), v, cara, sinema)

    /** Setengah luas pandang sensor (tangen) pada sisi panjang dan sisi pendek, tanpa zoom. */
    val tanPanjang: Float
    val tanPendek: Float
    init {
        val fisik = c[CC.SENSOR_INFO_PHYSICAL_SIZE]
        val penuh = c[CC.SENSOR_INFO_PIXEL_ARRAY_SIZE]
        val f = c[CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.minOrNull() ?: 0f
        val sah = fisik != null && f > 0f && fisik.width > 0f && fisik.height > 0f
        tanPanjang = if (sah) fisik!!.width * (if (penuh != null && penuh.width > 0) sensor.width().toFloat() / penuh.width else 1f) / 2 / f else 0.75f
        tanPendek = if (sah) fisik!!.height * (if (penuh != null && penuh.height > 0) sensor.height().toFloat() / penuh.height else 1f) / 2 / f else 0.56f
    }
    /** Jam kamera sama dengan jam sensor gerak. */
    val jamNyata = c[CC.SENSOR_INFO_TIMESTAMP_SOURCE] == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME

    /** Rentang yang tepat untuk [fps]; bila tidak ada, yang sedikit lebih cepat. */
    fun rentangUntuk(fps: Int): Range<Int> = rentangFps.filter { it.upper == fps }.maxByOrNull { it.lower }
        ?: rentangFps.filter { it.upper > fps }.minWithOrNull(compareBy({ it.upper }, { -it.lower })) ?: Range(fps, fps)

    val bisa24 = rentangFps.any { it.upper == 24 }

    /** Lensa mengenal kegunaan aliran "merekam video". */
    val gunaRekam = Build.VERSION.SDK_INT >= 33 && c[CC.SCALER_AVAILABLE_STREAM_USE_CASES]?.contains(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_VIDEO_RECORD.toLong()) == true

    val adaKilat = c[CC.FLASH_INFO_AVAILABLE] == true
    val adaOis = c[CC.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
    val modeFokus: Set<Int> = c[CC.CONTROL_AF_AVAILABLE_MODES]?.toSet().orEmpty()
    val bisaFokus = CameraMetadata.CONTROL_AF_MODE_AUTO in modeFokus
    val dioptriMaks: Float = c[CC.LENS_INFO_MINIMUM_FOCUS_DISTANCE] ?: 0f
    val titikFokus = c[CC.CONTROL_MAX_REGIONS_AF] ?: 0
    val titikPajanan = c[CC.CONTROL_MAX_REGIONS_AE] ?: 0
    val manual = c[CC.REQUEST_AVAILABLE_CAPABILITIES]?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
    val rentangIso: Range<Int> = c[CC.SENSOR_INFO_SENSITIVITY_RANGE] ?: Range(100, 100)
    /** Penguatan sesudah sensor, 100 = tidak ada. */
    val rentangPenguat: Range<Int>? = c[CC.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE]
    val modeAdegan: Set<Int> = c[CC.CONTROL_AVAILABLE_SCENE_MODES]?.toSet().orEmpty()
    val rentangRana: Range<Long> = c[CC.SENSOR_INFO_EXPOSURE_TIME_RANGE] ?: Range(1_000_000L, 1_000_000L)
    val rentangEv: Range<Int> = c[CC.CONTROL_AE_COMPENSATION_RANGE] ?: Range(0, 0)
    val langkahEv: Float = c[CC.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: 0f
    val modeWb: Set<Int> = c[CC.CONTROL_AWB_AVAILABLE_MODES]?.toSet().orEmpty()
    /** Nama sakelar khusus pembuat chip dan pembuat HP. */
    val sakelarChip: List<String> = c.availableCaptureRequestKeys.map { it.name }.filterNot { it.startsWith("android.") }
    val catatanDerau = "derau ${c[CC.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES]?.joinToString("/") ?: "-"}" + sakelarChip.filter { n -> listOf("denoise", "tnr", "mctf", "noise").any { it in n.lowercase() } }
        .joinToString("") { " $it" }
    /** Batas pajanan dan kemampuan yang berhubungan dengannya, untuk catatan. */
    val catatanPajanan = run {
        fun daftar(nama: String) = try { c.get(CC.Key(nama, IntArray::class.java))?.joinToString("/") } catch (_: RuntimeException) { null } ?: "-"
        "ISO ${rentangIso.lower}-${rentangIso.upper}, analog ${c[CC.SENSOR_MAX_ANALOG_SENSITIVITY] ?: "-"}, penguat ${c[CC.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE] ?: "-"}, rana ${rentangRana.lower / 1000}-${rentangRana.upper / 1000} us, " +
            "data OIS ${daftar("android.statistics.info.availableOisDataModes")}, prioritas pajanan ${daftar("android.control.aeAvailablePriorityModes")}, adegan ${daftar("android.control.availableSceneModes")}"
    }
    val modeDerau: Set<Int> = c[CC.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES]?.toSet().orEmpty()
    /** Mode tanpa peredam bintik, null bila lensa ini tidak menyediakannya. */
    val tanpaRedam = listOf(CaptureRequest.NOISE_REDUCTION_MODE_OFF, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL).firstOrNull { it in modeDerau }
    val modeTepi: Set<Int> = c[CC.EDGE_AVAILABLE_EDGE_MODES]?.toSet().orEmpty()

    companion object {
        private fun luas(s: Size) = s.width.toLong() * s.height
        private fun empatTiga(s: Size) = abs(s.width * 3 - s.height * 4) <= 16
        fun setara(c: CC): Float? = c[CC.SENSOR_INFO_PHYSICAL_SIZE].let {
            fokusSetara(c[CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.minOrNull(), it?.width, it?.height)
        }
    }
}

/**
 * Semua lensa yang bisa dipakai. Di V60 hanya ID 0 dan 1 yang didaftarkan sistem, sedangkan
 * ultra-wide (3) dan telefoto (4) harus dicari dengan membaca ID-nya langsung. ID 2 adalah kamera
 * gabungan dari ketiganya; ia tidak dipakai karena tidak mengirim gambar ke aplikasi lain.
 */
class DaftarLensa(manager: CameraManager) {
    private val rusak = HashSet<String>()
    val semua: List<Lensa>

    init {
        val terdaftar = manager.cameraIdList.toList()
        val hasil = ArrayList<Lensa>()
        for (id in (terdaftar + (0..9).map { it.toString() }).distinct()) {
            val c = try { manager.getCameraCharacteristics(id) } catch (_: Exception) { continue }
            if (c[CC.REQUEST_AVAILABLE_CAPABILITIES]?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) != true) continue
            when (c[CC.LENS_FACING]) {
                CameraMetadata.LENS_FACING_FRONT -> hasil += Lensa(id, Peran.DEPAN, c)
                CameraMetadata.LENS_FACING_BACK ->
                    if (id in terdaftar || c.physicalCameraIds.isEmpty()) hasil += Lensa(id, peranBelakang(Lensa.setara(c)), c)
            }
        }
        semua = hasil
    }

    @Synchronized fun ambil(p: Peran): Lensa? = semua.firstOrNull { it.peran == p && it.id !in rusak }
    @Synchronized fun tandaiRusak(l: Lensa) { rusak += l.id }
    @Synchronized fun pulihkan() { rusak.clear() }
    fun tersedia(): Set<Peran> = Peran.entries.filter { it != Peran.DEPAN && ambil(it) != null }.toSet()

    /** Perbandingan fokus lensa utama terhadap ultra-wide, supaya perpindahan di 1× pas. */
    val banding: Float = run {
        val u = semua.firstOrNull { it.peran == Peran.UTAMA }?.setara
        val w = semua.firstOrNull { it.peran == Peran.ULTRA }?.setara
        if (u != null && w != null) (u / w).coerceIn(1.2f, 2f) else 1.44f
    }

    private val bandingTele: Float = run {
        val u = semua.firstOrNull { it.peran == Peran.UTAMA }?.setara
        val t = semua.firstOrNull { it.peran == Peran.TELE }?.setara
        if (u != null && t != null) (t / u).coerceIn(2f, 6f) else 3.17f
    }

    /** Zoom sebenarnya terhadap lensa utama, dipakai untuk menyamakan luas gambar antar lensa. */
    fun zoomDasar(l: Lensa): Float = when (l.peran) {
        Peran.ULTRA -> 1f / banding
        Peran.TELE -> bandingTele
        else -> 1f
    }
}
