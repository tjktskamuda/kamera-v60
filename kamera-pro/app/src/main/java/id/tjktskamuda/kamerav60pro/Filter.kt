package id.tjktskamuda.kamerav60pro

/**
 * Filter warna, dipindahkan dari Kamera V60 (index.html) dengan nilai yang sama.
 * Ini tiruan karakter warna, bukan profil resmi dari merek yang disebut.
 */
class Filter(
    val id: String,
    val merek: String,
    val nama: String,
    val dasar: FloatArray,    // eksposur, kontras, saturasi, vibrance
    val nada: FloatArray,     // suhu, tint, angkat hitam, titik putih
    val bayangan: FloatArray, // r, g, b, kekuatan
    val sorotan: FloatArray,  // r, g, b, kekuatan
    val efek: FloatArray,     // hitam-putih, grain, vignette, -
    val campuran: FloatArray, // bobot r, g, b untuk hitam-putih
    val warna: FloatArray,    // 6 x (geser hue, saturasi, kecerahan)
    /** Tone, Color, hitam-putih, jenis (0 = filter biasa, 1 = gaya, 2 = gaya yang menjaga rona kulit). Lihat Gaya.kt. */
    val gaya: FloatArray = FloatArray(4),
)

val DAFTAR_FILTER: List<Filter> = listOf(
    Filter(
        "none", "Asli", "Tanpa filter",
        floatArrayOf(0f, 0f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "leica-authentic", "Leica", "Authentic",
        floatArrayOf(0f, 0.32f, 0.94f, 0.05f), floatArrayOf(0.08f, 0f, 0f, 0.985f),
        floatArrayOf(-0.01f, 0f, 0.012f, 0.5f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0.38f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0.005555556f, 0.06f, -0.03f, -0.008333334f, -0.06f, 0f, -0.01388889f, -0.18f, -0.05f,
            0f, -0.1f, -0.02f, 0f, -0.06f, -0.06f, 0f, -0.1f, 0f,
        ),
    ),
    Filter(
        "leica-vibrant", "Leica", "Vibrant",
        floatArrayOf(0.06f, 0.22f, 1.14f, 0.2f), floatArrayOf(0.05f, 0f, 0f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0.1f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, 0.1f, 0f, 0f, 0.06f, 0.02f, 0f, 0.08f, -0.02f,
            0f, 0f, 0f, -0.008333334f, 0.12f, -0.03f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "leica-bwhc", "Leica", "B&W High Contrast",
        floatArrayOf(0f, 0.6f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(1f, 0.03f, 0.22f, 0f), floatArrayOf(0.32f, 0.58f, 0.1f),
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "leica-bwnat", "Leica", "B&W Natural",
        floatArrayOf(0f, 0.18f, 1f, 0f), floatArrayOf(0f, 0f, 0.02f, 0.985f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(1f, 0.02f, 0.12f, 0f), floatArrayOf(0.28f, 0.6f, 0.12f),
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "fuji-cc", "Fujifilm", "Classic Chrome",
        floatArrayOf(0f, 0.3f, 0.78f, 0f), floatArrayOf(0.02f, 0f, 0.015f, 0.97f),
        floatArrayOf(-0.012f, 0f, 0.022f, 0.6f), floatArrayOf(0.02f, 0.012f, -0.012f, 0.4f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            -0.005555556f, -0.18f, -0.05f, -0.01111111f, -0.18f, 0f, -0.02222222f, -0.32f, -0.05f,
            0f, -0.12f, 0f, -0.02777778f, -0.08f, -0.08f, 0f, -0.28f, 0f,
        ),
    ),
    Filter(
        "fuji-cn", "Fujifilm", "Classic Neg",
        floatArrayOf(0f, 0.36f, 0.9f, 0f), floatArrayOf(-0.02f, 0f, 0.025f, 0.96f),
        floatArrayOf(-0.025f, 0.012f, 0.03f, 0.8f), floatArrayOf(0.03f, 0.022f, -0.02f, 0.5f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0.01666667f, 0f, -0.03f, -0.02222222f, -0.1f, 0f, 0.03333334f, -0.38f, 0.02f,
            0f, -0.1f, 0f, -0.01666667f, 0.04f, -0.05f, 0f, -0.2f, 0f,
        ),
    ),
    Filter(
        "fuji-nn", "Fujifilm", "Nostalgic Neg",
        floatArrayOf(0f, 0.14f, 0.92f, 0f), floatArrayOf(0.2f, 0f, 0.03f, 0.97f),
        floatArrayOf(0.01f, 0f, -0.01f, 0.4f), floatArrayOf(0.045f, 0.022f, -0.035f, 0.7f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0.01111111f, 0f, 0f, -0.01666667f, 0.1f, 0.02f, -0.02777778f, -0.18f, 0f,
            0f, 0f, 0f, 0f, -0.15f, -0.02f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "fuji-reala", "Fujifilm", "Reala Ace",
        floatArrayOf(0f, 0.26f, 1.04f, 0.06f), floatArrayOf(0f, 0f, 0f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, -0.06f, -0.02f,
            0f, 0f, 0f, 0f, 0.06f, -0.03f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "fuji-velvia", "Fujifilm", "Velvia",
        floatArrayOf(0f, 0.36f, 1.35f, 0.1f), floatArrayOf(0.02f, 0f, 0f, 0.99f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, 0.12f, -0.02f, 0f, 0.1f, 0f, 0.01111111f, 0.16f, -0.05f,
            0f, 0.1f, -0.02f, -0.01111111f, 0.18f, -0.07f, 0f, 0.1f, 0f,
        ),
    ),
    Filter(
        "fuji-eterna", "Fujifilm", "Eterna",
        floatArrayOf(0f, -0.22f, 0.72f, 0f), floatArrayOf(0f, 0f, 0.04f, 0.95f),
        floatArrayOf(-0.01f, 0.01f, 0.02f, 0.5f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, -0.1f, 0f, 0f, 0f, 0f, 0f, -0.25f, 0f,
            0f, 0f, 0f, 0f, -0.15f, 0f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "fuji-acros", "Fujifilm", "Acros",
        floatArrayOf(0f, 0.32f, 1f, 0f), floatArrayOf(0f, 0f, 0.01f, 0.98f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(1f, 0.045f, 0.1f, 0f), floatArrayOf(0.25f, 0.65f, 0.1f),
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "canon-std", "Canon", "Standard",
        floatArrayOf(0.03f, 0.16f, 1.1f, 0.1f), floatArrayOf(0.12f, 0.03f, 0f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0.008333334f, 0.08f, 0f, -0.008333334f, 0.05f, 0.02f, -0.008333334f, -0.05f, 0f,
            0f, 0f, 0f, 0f, 0.05f, 0f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "sony-fl", "Sony", "FL Film",
        floatArrayOf(0f, 0.3f, 0.84f, 0f), floatArrayOf(-0.04f, 0f, 0.015f, 0.98f),
        floatArrayOf(-0.01f, 0f, 0.02f, 0.4f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, -0.2f, -0.02f, 0f, -0.15f, 0f, -0.008333334f, 0.1f, -0.04f,
            0f, 0.15f, -0.02f, -0.01388889f, 0.15f, -0.05f, 0f, -0.15f, 0f,
        ),
    ),
    Filter(
        "sony-cine", "Sony", "S-Cinetone",
        floatArrayOf(0f, -0.05f, 0.95f, 0f), floatArrayOf(0.06f, 0f, 0.02f, 0.96f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.02f, 0.01f, -0.01f, 0.3f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0.008333334f, -0.05f, 0f, 0f, 0f, 0f, 0f, -0.15f, 0f,
            0f, 0f, 0f, 0f, -0.08f, 0f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "zeiss-nat", "Zeiss", "Natural",
        floatArrayOf(0f, 0.12f, 1f, 0.05f), floatArrayOf(-0.03f, 0f, 0f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0.12f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0.05f, -0.02f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "zeiss-vivid", "Zeiss", "Vivid",
        floatArrayOf(0f, 0.25f, 1.18f, 0.15f), floatArrayOf(-0.02f, 0f, 0f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0.15f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, 0.08f, 0f, 0f, 0f, 0f, 0f, 0.1f, -0.02f,
            0f, 0f, 0f, -0.008333334f, 0.15f, -0.05f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "iphone-std", "iPhone 17 Pro", "Standar",
        floatArrayOf(0.08f, 0.06f, 1.08f, 0.15f), floatArrayOf(0.05f, 0f, 0.012f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "iphone-amber", "iPhone 17 Pro", "Amber",
        floatArrayOf(0.06f, 0.08f, 1.05f, 0.1f), floatArrayOf(0.26f, 0f, 0.01f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.03f, 0.015f, -0.02f, 0.4f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
        ),
    ),
    Filter(
        "iphone-coolrose", "iPhone 17 Pro", "Cool Rose",
        floatArrayOf(0.05f, 0.06f, 1f, 0f), floatArrayOf(-0.12f, 0.12f, 0.01f, 1f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.012f, -0.008f, 0.02f, 0.3f),
        floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.2126f, 0.7152f, 0.0722f),
        floatArrayOf(
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
        ),
    ),
)
