package id.tjktskamuda.kamerav60pro

/**
 * Mencatat berapa lama aplikasi menyahut, dari sentuhan sampai hasilnya terlihat. Ikut disalin bersama catatan rekaman, supaya bagian
 * yang lambat di HP sungguhan bisa dibaca, bukan ditebak.
 */
class Sahutan(private val jam: () -> Long, private val lapor: (String) -> Unit = {}) {
    private val sejak = HashMap<String, Long>()
    private val baris = ArrayDeque<String>()

    @Synchronized fun mulai(nama: String) { sejak[nama] = jam() }

    /** [nama] sudah sampai di [tahap]. Tidak dicatat bila tidak pernah dimulai. [selesai] = tahap terakhirnya. */
    @Synchronized fun sampai(nama: String, tahap: String, selesai: Boolean = true) {
        val awal = (if (selesai) sejak.remove(nama) else sejak[nama]) ?: return
        val isi = "$nama: $tahap ${jam() - awal} ms"
        lapor(isi)
        if (baris.size >= BATAS) baris.removeFirst()
        baris += isi
    }

    @Synchronized fun batal(nama: String) { sejak.remove(nama) }
    @Synchronized fun isi() = baris.joinToString("\n")

    private companion object { const val BATAS = 60 }
}
