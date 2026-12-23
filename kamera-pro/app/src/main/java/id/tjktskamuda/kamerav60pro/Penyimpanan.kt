package id.tjktskamuda.kamerav60pro

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.Surface
import java.io.ByteArrayInputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Penyimpanan langsung ke galeri, di album "Kamera V60". */
class Galeri(private val ctx: Context) {
    private val folder = Environment.DIRECTORY_DCIM + "/Kamera V60"

    private fun nama(saat: Long = System.currentTimeMillis()) = "V60_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(Date(saat))

    fun baru(video: Boolean): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, nama() + if (video) ".mp4" else ".jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis())
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val koleksi = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return ctx.contentResolver.insert(koleksi, v)
    }

    fun terbitkan(u: Uri) {
        ctx.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    /** Berkas video disiapkan sebelum merekam; namanya mengikuti saat rekamannya dimulai. */
    fun namai(u: Uri, saat: Long) = try {
        ctx.contentResolver.update(u, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, nama(saat) + ".mp4")
            put(MediaStore.MediaColumns.DATE_TAKEN, saat)
        }, null, null)
    } catch (e: Exception) { Log.w("KameraPro", "Menamai video", e); 0 }

    /** Berkas kosong yang tertinggal bila aplikasi ditutup paksa selagi perekamnya siaga. Dipanggil sekali saat aplikasi dibuka. */
    fun buangSisa() = try {
        val syarat = android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'V60_%.mp4' AND (${MediaStore.MediaColumns.SIZE} IS NULL OR ${MediaStore.MediaColumns.SIZE} = 0)")
        }
        ctx.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID), syarat, null)?.use { c ->
            while (c.moveToNext()) buang(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0)))
        }
    } catch (e: Exception) { Log.w("KameraPro", "Membuang sisa", e) }

    fun buang(u: Uri) { try { ctx.contentResolver.delete(u, null, null) } catch (_: Exception) {} }

    fun terakhir(): Uri? = try {
        val kolom = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED)
        listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).mapNotNull { k ->
            ctx.contentResolver.query(k, kolom, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("$folder%"),
                "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
                if (c.moveToFirst()) c.getLong(1) to ContentUris.withAppendedId(k, c.getLong(0)) else null
            }
        }.maxByOrNull { it.first }?.second
    } catch (e: Exception) {
        null
    }

    /** Lihat [Mp4.periksa]. */
    fun periksaVideo(u: Uri, fps: Int): String? = try {
        ctx.contentResolver.openFileDescriptor(u, "r")?.use { f -> java.io.FileInputStream(f.fileDescriptor).use { Mp4.periksa(it.channel, fps) } }
    } catch (e: Exception) { Log.w("KameraPro", "Memeriksa video", e); null }

    fun gambarKecil(u: Uri): Bitmap? = try { ctx.contentResolver.loadThumbnail(u, Size(192, 192), null) } catch (_: Exception) { null }

    // ---- Foto ----

    /** @param rasio lebar/tinggi saat HP tegak; null berarti ukuran penuh 4:3. */
    class OpsiFoto(val filter: Filter, val kuat: Float, val rasio: Float?, val cermin: Boolean, val mendatar: Boolean) {
        /** Penyamaan warna antar lensa, sama dengan yang terlihat di layar. */
        var koreksi = Koreksi.NETRAL
    }

    fun simpanFoto(jpeg: ByteArray, o: OpsiFoto): Uri? {
        val perluOlah = (o.filter.id != "none" && o.kuat > 0f) || o.rasio != null || o.cermin || o.koreksi.berarti
        val isi = if (perluOlah) {
            try { olah(jpeg, o) } catch (e: Exception) {
                Log.w("KameraPro", "Foto disimpan tanpa filter", e); jpeg // lebih baik foto asli daripada hilang
            } catch (e: OutOfMemoryError) { jpeg }
        } else jpeg
        val u = baru(false) ?: return null
        return try {
            ctx.contentResolver.openOutputStream(u)!!.use { it.write(isi) }
            terbitkan(u)
            u
        } catch (e: Exception) {
            Log.w("KameraPro", "Menyimpan foto", e)
            buang(u)
            null
        }
    }

    private fun olah(jpeg: ByteArray, o: OpsiFoto): ByteArray {
        val asal = ExifInterface(ByteArrayInputStream(jpeg))
        val putar = when (asal.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 6 -> 90; 3 -> 180; 8 -> 270; else -> 0 }
        val mentah = checkNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
        val tegakL = if (putar % 180 == 0) mentah.width else mentah.height
        val tegakT = if (putar % 180 == 0) mentah.height else mentah.width
        val rasioAsal = tegakL.toFloat() / tegakT
        val rasio = o.rasio?.let { if (o.mendatar) 1f / it else it } ?: rasioAsal
        val potong = potongan(rasioAsal, rasio)
        val l = (tegakL * potong.first).toInt() / 2 * 2
        val t = (tegakT * potong.second).toInt() / 2 * 2

        // Titik pada gambar tegak (nol di kiri bawah) menjadi titik pada Bitmap (baris pertama = atas).
        val m = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        Matrix.translateM(m, 0, 0.5f, 0.5f, 0f)
        Matrix.scaleM(m, 0, 1f, -1f, 1f)
        Matrix.rotateM(m, 0, putar.toFloat(), 0f, 0f, 1f)
        Matrix.translateM(m, 0, -0.5f, -0.5f, 0f)

        val egl = Egl()
        val hasil = try {
            val tekstur = teksturBitmap(mentah)
            mentah.recycle()
            val pelukis = Pelukis(false)
            KanvasBitmap(l, t).let { k ->
                k.ambil { pelukis.gambar(tekstur, m, Arah.BITMAP, l, t, potong, if (o.cermin) 1 else 0, o.filter, o.kuat, 0f, koreksi = o.koreksi) }.also {
                    k.hapus()
                    GLES30.glDeleteTextures(1, intArrayOf(tekstur), 0)
                }
            }
        } finally {
            egl.tutup()
        }

        val berkas = File.createTempFile("foto", ".jpg", ctx.cacheDir)
        try {
            berkas.outputStream().use { hasil.compress(Bitmap.CompressFormat.JPEG, 96, it) }
            hasil.recycle()
            val e = ExifInterface(berkas)
            for (tag in TAG_EXIF) asal.getAttribute(tag)?.let { e.setAttribute(tag, it) }
            e.setAttribute(ExifInterface.TAG_ORIENTATION, "1")
            if (o.filter.id != "none") e.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, "${o.filter.merek} ${o.filter.nama}")
            e.saveAttributes()
            return berkas.readBytes()
        } finally {
            berkas.delete()
        }
    }

    private companion object {
        val TAG_EXIF = listOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME,
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_APERTURE_VALUE,
            ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_SHUTTER_SPEED_VALUE, ExifInterface.TAG_ISO_SPEED_RATINGS,
            ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            ExifInterface.TAG_FLASH, ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
        )
    }
}

/** Satu rekaman video. Gambar datang dari [MesinGambar] lewat [permukaan]. */
class Perekam(ctx: Context, private val galeri: Galeri, p: PilihanVideo, hevc: Boolean, suara: Boolean, putaran: Int, gagal: () -> Unit) {
    private val uri: Uri = checkNotNull(galeri.baru(true)) { "Galeri tidak bisa ditulis" }
    private val berkas: ParcelFileDescriptor
    private val alat: MediaRecorder
    val permukaan: Surface
    private var mula = 0L

    init {
        var fd: ParcelFileDescriptor? = null
        var jadi: MediaRecorder? = null
        try {
            fd = checkNotNull(ctx.contentResolver.openFileDescriptor(uri, "rw"))
            // Profil High memberi gambar lebih baik; bila ditolak, pakai bawaan perangkat.
            for (tinggi in listOf(true, false)) {
                @Suppress("DEPRECATION")
                val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
                try {
                    if (suara) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                    r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
                    r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    r.setOutputFile(fd.fileDescriptor)
                    r.setVideoEncoder(if (hevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
                    r.setVideoSize(p.lebar, p.tinggi)
                    r.setVideoFrameRate(p.fps)
                    r.setVideoEncodingBitRate(lajuBit(p, hevc))
                    if (tinggi && !hevc) r.setVideoEncodingProfileLevel(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                        if (p.lebar >= 3840) MediaCodecInfo.CodecProfileLevel.AVCLevel51 else MediaCodecInfo.CodecProfileLevel.AVCLevel42)
                    if (suara) {
                        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                        r.setAudioChannels(2)
                        r.setAudioSamplingRate(48_000)
                        r.setAudioEncodingBitRate(192_000)
                    }
                    r.setOrientationHint(putaran)
                    r.setOnErrorListener { _, _, _ -> gagal() }
                    r.prepare()
                    jadi = r
                    break
                } catch (e: Exception) {
                    Log.w("KameraPro", "Perekam (profil High: $tinggi)", e)
                    r.release()
                }
            }
            alat = checkNotNull(jadi) { "Perekam ditolak perangkat" }
            berkas = fd
            permukaan = alat.surface
        } catch (e: Exception) {
            jadi?.release()
            fd?.close()
            galeri.buang(uri)
            throw e
        }
    }

    fun mulai() {
        try { alat.start() } catch (e: Exception) { batal(); throw e }
        mula = System.currentTimeMillis()
    }

    /** @return alamat video, atau null bila rekaman terlalu pendek. */
    fun selesai(): Uri? = try {
        alat.stop()
        alat.release()
        berkas.close()
        galeri.namai(uri, mula)
        galeri.terbitkan(uri)
        uri
    } catch (e: RuntimeException) {
        batal()
        null
    }

    /** Akhiri rekaman uji: kembalikan stempel waktu (mikrodetik) semua gambarnya, lalu buang berkasnya. */
    fun selesaiUji(ctx: Context): LongArray? = try {
        alat.stop()
        val waktu = ArrayList<Long>()
        val baca = MediaExtractor()
        try {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { baca.setDataSource(it.fileDescriptor) }
            (0 until baca.trackCount).firstOrNull { baca.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }?.let(baca::selectTrack)
            while (baca.sampleTime >= 0) { waktu += baca.sampleTime; if (!baca.advance()) break }
        } finally { baca.release() }
        waktu.toLongArray()
    } catch (e: Exception) {
        Log.w("KameraPro", "Rekaman uji", e)
        null
    } finally { batal() }

    fun batal() {
        alat.release()
        try { berkas.close() } catch (_: Exception) {}
        galeri.buang(uri)
    }
}
