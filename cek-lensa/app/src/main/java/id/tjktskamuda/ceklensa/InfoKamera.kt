package id.tjktskamuda.ceklensa

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import kotlin.math.abs
import kotlin.math.roundToInt

/** Data satu kamera sebagaimana dilaporkan sistem. */
class InfoKamera(val id: String, c: CameraCharacteristics) {
    val hadapDepan = c[CameraCharacteristics.LENS_FACING] == CameraMetadata.LENS_FACING_FRONT
    val hadapBelakang = c[CameraCharacteristics.LENS_FACING] == CameraMetadata.LENS_FACING_BACK

    private val kemampuan = c[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.toSet() ?: emptySet()
    val kameraBiasa = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE in kemampuan
    val idFisik: List<String> = c.physicalCameraIds.sorted()

    val fokus: Float? = c[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.minOrNull()
    val setara: Float? = c[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE].let { fokusSetara(fokus, it?.width, it?.height) }
    val kelas: Kelas? = kelasDariSetara(setara)
    private val bukaan: Float? = c[CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES]?.minOrNull()

    val zoom: Range<Float>? = if (Build.VERSION.SDK_INT >= 30) c[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE] else null

    private val peta = c[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
    private val foto: Size? = peta?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { luas(it) }
    private val fotoPenuh: Size? = if (Build.VERSION.SDK_INT >= 31) {
        c[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION]
            ?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { luas(it) }
    } else null

    /** Ukuran pratinjau 4:3 yang ringan. */
    val pratinjau: Size = peta?.getOutputSizes(SurfaceTexture::class.java).orEmpty().toList().let { semua ->
        val empatTiga = semua.filter { abs(it.width * 3 - it.height * 4) <= 16 && it.width <= 1440 }
        empatTiga.maxByOrNull { luas(it) }
            ?: semua.filter { it.width <= 1920 }.maxByOrNull { luas(it) }
            ?: Size(640, 480)
    }

    val ada4K = peta?.getOutputSizes(MediaRecorder::class.java).orEmpty().any { it == UKURAN_4K }
    private val maks4K: Int = if (!ada4K) 0 else
        (peta?.getOutputMinFrameDuration(MediaRecorder::class.java, UKURAN_4K) ?: 0L)
            .let { if (it <= 0L) 30 else (1_000_000_000.0 / it).roundToInt() }
    val rentang30: Range<Int>? = c[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]
        ?.firstOrNull { it.lower == 30 && it.upper == 30 }

    private val ois = c[CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]
        ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
    private val eis = c[CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES]
        ?.any { it != CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF } == true
    private val raw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in kemampuan
    private val manual = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in kemampuan
    private val tingkat = when (c[CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL]) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "?"
    }

    val lensa: String = listOfNotNull(
        setara?.let { "${it.roundToInt()} mm" },
        bukaan?.let { "f/${desimal(it)}" },
        setara?.let { "sudut ${sudutPandang(it)}°" },
    ).joinToString(" · ")

    val kemampuanSingkat: String = listOfNotNull(
        foto?.let { "Foto ${megapiksel(it.width, it.height)}" + (fotoPenuh?.let { p -> " (penuh ${megapiksel(p.width, p.height)})" } ?: "") },
        if (ada4K) "4K sampai $maks4K fps" else "4K tidak ditawarkan",
        "OIS ${ada(ois)}",
        "EIS ${ada(eis)}",
        "RAW ${ada(raw)}",
        "Manual ${ada(manual)}",
    ).joinToString(" · ")

    val teknis: String = listOfNotNull(
        "level $tingkat",
        fokus?.let { "fokus ${desimal(it, 2)} mm" },
        zoom?.let { "zoom ${desimal(it.lower)}–${desimal(it.upper)}×" },
        idFisik.takeIf { it.isNotEmpty() }?.let { "lensa fisik ${it.joinToString(", ")}" },
    ).joinToString(" · ")

    companion object {
        val UKURAN_4K = Size(3840, 2160)
        private fun luas(s: Size) = s.width.toLong() * s.height
        private fun ada(b: Boolean) = if (b) "ada" else "tidak"

        fun baca(manager: CameraManager, id: String): InfoKamera? = try {
            InfoKamera(id, manager.getCameraCharacteristics(id))
        } catch (_: Exception) {
            null // ID tidak ada atau disembunyikan sistem
        }
    }
}

/** Seluruh kamera yang bisa dibaca beserta daftar jalur yang akan diuji. */
class PetaKamera(manager: CameraManager) {
    val terdaftar: List<InfoKamera> = manager.cameraIdList.mapNotNull { InfoKamera.baca(manager, it) }
    private val fisik: Map<String, InfoKamera> = terdaftar.flatMap { it.idFisik }.distinct()
        .mapNotNull { InfoKamera.baca(manager, it) }.associateBy { it.id }
    val tersembunyi: List<InfoKamera> = (0..199).map { it.toString() }
        .filter { id -> terdaftar.none { it.id == id } }
        .mapNotNull { fisik[it] ?: InfoKamera.baca(manager, it) }

    private val semua: Map<String, InfoKamera> =
        (tersembunyi + fisik.values + terdaftar).associateBy { it.id }

    fun info(id: String): InfoKamera? = semua[id]

    /** Info lensa yang paling menggambarkan sebuah rute. */
    fun infoRute(r: Rute): InfoKamera? = r.idFisik?.let { info(it) } ?: info(r.idBuka)

    val rute: List<Rute> = buildList {
        val belakang = terdaftar.filter { it.hadapBelakang && it.kameraBiasa }
        belakang.forEach { add(Rute(Jalur.LANGSUNG, it.id)) }
        belakang.forEach { k -> k.idFisik.forEach { add(Rute(Jalur.FISIK, k.id, idFisik = it)) } }
        belakang.forEach { k ->
            val z = k.zoom ?: return@forEach
            if (z.lower < 0.95f) add(Rute(Jalur.ZOOM, k.id, zoom = z.lower))
            if (k.kelas != Kelas.TELE && z.upper >= ZOOM_TELE) add(Rute(Jalur.ZOOM, k.id, zoom = ZOOM_TELE))
        }
        tersembunyi.filter { !it.hadapDepan && it.kameraBiasa }.forEach { add(Rute(Jalur.TERSEMBUNYI, it.id)) }
        terdaftar.filter { it.hadapDepan && it.kameraBiasa }.forEach { add(Rute(Jalur.LANGSUNG, it.id)) }
    }

    companion object {
        /** Sedikit di atas titik pindah lensa V60 (73 mm / 23 mm = 3,2×). */
        const val ZOOM_TELE = 3.5f
    }
}
