package id.tjktskamuda.kamerav60pro

/**
 * Jalur kamera untuk video. Di V60 lensa utama tetap mencampur gambar sebelumnya di tempat redup, walau NOISE_REDUCTION_MODE_OFF sudah
 * diminta dan dilaporkan aktif. Yang menentukan hanya jalurnya:
 *
 * - Jalur rekam membatasi rana di 1/100 detik dan mencampur tanpa memandang gerakan. Benda yang bergerak meninggalkan beberapa salinan
 *   tipis (video 5.8 dan 6.1). Pajanannya bisa dinaikkan sampai campurannya hilang, tetapi baru pada +3 EV, dan di sana bintiknya
 *   sebesar 40 dari 255 (video 6.2).
 * - Jalur pratinjau membuka rana sampai 1/30 detik. Tanpa salinan, tetapi gambar yang bergerak lebih kabur (video 5.9).
 *
 * Sakelar pembuat chip, peredam minimal, permintaan manual, aliran YUV, dan aliran 16:9 sudah dicoba dan tidak berpengaruh.
 */
enum class CaraRedam(val label: String, val pratinjau: Boolean = false) {
    /** Tanpa sakelar tambahan, untuk HP yang menolaknya. */
    LAMA("susunan sederhana"),
    BAKU("jalur rekam"),
    PRATINJAU("jalur pratinjau", pratinjau = true),
}
