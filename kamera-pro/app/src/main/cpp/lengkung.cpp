// Selisih letak isi dua lensa, bagian demi bagian.
//
// Dua lensa HP melihat dari tempat yang sedikit berbeda, jadi benda dekat dan latarnya tidak bisa pas bersamaan dengan satu geseran: di
// video 6.8 kursinya melompat 24 titik dari 540 setiap kali lensanya berganti, padahal monitor di belakangnya diam. Di sini geserannya diukur
// pada kisi 7 x 9 titik lalu diratakan. Lensa yang lebih lebar dilengkungkan mengikutinya sesaat selama berganti, sehingga tidak ada
// bagian yang melompat; lengkungannya kemudian menghilang perlahan.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace {
constexpr int KX = 7, KY = 9, K = KX * KY;
constexpr int W = 96, H = 128;                   // setengah dari gambar yang dibaca
constexpr int R = 12, LX = 6, LY = 12, NX = 2 * LX + 1, NY = 2 * LY + 1; // jari-jari petaknya, dan sejauh mana dicari

inline float jepit(float v, float a, float b) { return v < a ? a : v > b ? b : v; }

struct Lengkung {
    float a[W * H], b[W * H], geserA[W * H];
    float cocok[K][NY][NX];                      // kemiripan tiap geseran
    float h[K][3], m[K][2], d[K][2];             // kepastian (matriks 2 x 2), ukuran, dan hasil yang sudah diratakan
    float pola[K];                               // 0 = petaknya polos, 1 = berpola jelas

    // Untuk ketelitian di bawah satu titik: gambar seukuran aslinya
    static constexpr int W2 = 2 * W, H2 = 2 * H;
    float a2[W2 * H2], b2[W2 * H2], geserA2[W2 * H2], t2[W2 * H2];

    void terangkan(const uint8_t* rgba, float* o) {
        for (int i = 0; i < W2 * H2; i++) { const uint8_t* p = rgba + 4 * i; o[i] = sqrtf(0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2] + 4) * 16; }
        for (int k = 0; k < 2; k++) {
            for (int y = 0; y < H2; y++) for (int x = 0; x < W2; x++) t2[y * W2 + x] = (o[y * W2 + std::max(0, x - 1)] + 2 * o[y * W2 + x] + o[y * W2 + std::min(W2 - 1, x + 1)]) / 4;
            for (int y = 0; y < H2; y++) for (int x = 0; x < W2; x++) o[y * W2 + x] = (t2[std::max(0, y - 1) * W2 + x] + 2 * t2[y * W2 + x] + t2[std::min(H2 - 1, y + 1) * W2 + x]) / 4;
        }
    }

    static void kecilkan(const uint8_t* rgba, float* o) { // terang seperti di layar, dua kali lebih kecil
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            float s = 0;
            for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) { const uint8_t* p = rgba + ((2 * y + j) * 2 * W + 2 * x + i) * 4; s += 0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2]; }
            // Bagian yang gelap dibuka: di sana selisih yang kecil pun berarti
            o[y * W + x] = sqrtf(s / 4 + 4) * 16;
        }
        static thread_local float t[W * H];
        for (int k = 0; k < 2; k++) {             // haluskan sedikit, bintiknya berbeda di tiap lensa
            for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) t[y * W + x] = (o[y * W + std::max(0, x - 1)] + 2 * o[y * W + x] + o[y * W + std::min(W - 1, x + 1)]) / 4;
            for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) o[y * W + x] = (t[std::max(0, y - 1) * W + x] + 2 * t[y * W + x] + t[std::min(H - 1, y + 1) * W + x]) / 4;
        }
    }
    static float ambil(const float* s, float x, float y, int l = W, int t = H) {
        x = jepit(x, 0, l - 1.001f); y = jepit(y, 0, t - 1.001f);
        const int i = (int) x, j = (int) y; const float u = x - i, v = y - j; const float* p = s + j * l + i;
        return (p[0] * (1 - u) + p[1] * u) * (1 - v) + (p[l] * (1 - u) + p[l + 1] * u) * v;
    }
    static float titikX(int i) { return (i + 0.5f) * W / KX; }
    static float titikY(int j) { return (j + 0.5f) * H / KY; }

    // Kemiripan petak di sekitar titik kisi pada gambar b dengan gambar a yang sudah digeser menurut letak bersamanya
    void bandingkan(int k) {
        const int cx = (int) titikX(k % KX), cy = (int) titikY(k / KX);
        float q[(R + 1) * (R + 1)], w[(R + 1) * (R + 1)]; int px[(R + 1) * (R + 1)], py[(R + 1) * (R + 1)], n = 0;
        float jw = 0, sq = 0, sqq = 0;
        for (int j = -R; j <= R; j += 2) for (int i = -R; i <= R; i += 2) {
            const int x = cx + i, y = cy + j;
            if (x < 0 || y < 0 || x >= W || y >= H) continue;
            const float f = expf(-(i * i + j * j) / (2 * 6.5f * 6.5f));
            px[n] = x; py[n] = y; w[n] = f; q[n] = b[y * W + x]; jw += f; sq += f * q[n]; sqq += f * q[n] * q[n]; n++;
        }
        const float vq = sqq - sq * sq / jw;
        pola[k] = vq / (vq + 3 * jw * DERAU);
        for (int dy = -LY; dy <= LY; dy++) for (int dx = -LX; dx <= LX; dx++) {
            float sp = 0, spp = 0, spq = 0;
            for (int i = 0; i < n; i++) {
                const int x = std::min(W - 1, std::max(0, px[i] + dx)), y = std::min(H - 1, std::max(0, py[i] + dy));
                const float p = geserA[y * W + x], f = w[i] * p; sp += f; spp += f * p; spq += f * q[i];
            }
            const float vp = spp - sp * sp / jw;
            cocok[k][dy + LY][dx + LX] = (spq - sp * sq / jw) / sqrtf((vp + jw * DERAU) * (vq + jw * DERAU));
        }
    }
    static constexpr float DERAU = 30;           // ragam yang masih bisa berasal dari bintik; petak polos jadi tidak mirip apa pun

    // Puncak di dekat [dx0], [dy0], diperhalus dengan parabola, beserta kelengkungannya: tepi lurus hanya pasti ke satu arah
    void puncak(int k, float dx0, float dy0, float tarik) {
        int bx = 0, by = 0; float t = -1e9f;
        for (int y = 1; y < NY - 1; y++) for (int x = 1; x < NX - 1; x++) {
            const float u = x - LX - dx0, v = y - LY - dy0, n = cocok[k][y][x] - tarik * (u * u + v * v);
            if (n > t) { t = n; bx = x; by = y; }
        }
        const float (*c)[NX] = cocok[k]; const float p = c[by][bx];
        const float xx = std::max(0.f, 2 * p - c[by][bx - 1] - c[by][bx + 1]), yy = std::max(0.f, 2 * p - c[by - 1][bx] - c[by + 1][bx]);
        float xy = -(c[by + 1][bx + 1] + c[by - 1][bx - 1] - c[by + 1][bx - 1] - c[by - 1][bx + 1]) / 4;
        const float batas = 0.95f * sqrtf(xx * yy); xy = jepit(xy, -batas, batas);
        m[k][0] = bx - LX + (xx > 1e-4f ? jepit((c[by][bx + 1] - c[by][bx - 1]) / (2 * xx), -0.5f, 0.5f) : 0);
        m[k][1] = by - LY + (yy > 1e-4f ? jepit((c[by + 1][bx] - c[by - 1][bx]) / (2 * yy), -0.5f, 0.5f) : 0);
        const float yakin = jepit((p - 0.35f) / 0.4f, 0, 1);
        h[k][0] = xx * yakin; h[k][1] = xy * yakin; h[k][2] = yy * yakin;
    }

    // Ratakan: tiap titik mengikuti ukurannya sendiri sejauh ukuran itu pasti, selebihnya mengikuti tetangganya
    void ratakan(float lentur, float tahan, float batas) {
        for (int p = 0; p < 60; p++) for (int k = 0; k < K; k++) {
            const int i = k % KX, j = k / KX; float n = 0, sx = 0, sy = 0;
            auto t = [&](int l) { n++; sx += d[l][0]; sy += d[l][1]; };
            if (i > 0) t(k - 1);
            if (i < KX - 1) t(k + 1);
            if (j > 0) t(k - KX);
            if (j < KY - 1) t(k + KX);
            const float u = d[k][0] - m[k][0], v = d[k][1] - m[k][1], f = 1 / (1 + (u * u + v * v) / (batas * batas));
            const float a = h[k][0] * f + lentur * n + tahan, b = h[k][1] * f, c = h[k][2] * f + lentur * n + tahan;
            const float x = f * (h[k][0] * m[k][0] + h[k][1] * m[k][1]) + lentur * sx, y = f * (h[k][1] * m[k][0] + h[k][2] * m[k][1]) + lentur * sy;
            const float det = a * c - b * b;
            d[k][0] = (c * x - b * y) / det; d[k][1] = (a * y - b * x) / det;
        }
    }

    /**
     * Perbaiki memakai seluruh permukaan kemiripannya, bukan hanya puncaknya. Benda dekat yang sempit di depan tembok polos punya puncak yang
     * landai dan semua tetangganya diam, sehingga dengan [ratakan] saja ia dianggap salah ukur: pucuknya tetap melompat 40 titik dari 1080.
     * Di sini tiap titik memilih geseran yang paling mirip dikurangi selisihnya dengan tetangga, dan selisih yang besar tidak dihukum makin berat.
     */
    void pilih(float lentur, float batas) {
        const float b2 = batas * batas;
        for (int p = 0; p < 8; p++) for (int kk = 0; kk < K; kk++) {
            const int k = p & 1 ? K - 1 - kk : kk, i = k % KX, j = k / KX;
            int t[4], n = 0;
            if (i > 0) t[n++] = k - 1;
            if (i < KX - 1) t[n++] = k + 1;
            if (j > 0) t[n++] = k - KX;
            if (j < KY - 1) t[n++] = k + KX;
            float c[NY][NX], terbaik = 1e9f; int bx = 1, by = 1;
            for (int y = 0; y < NY; y++) for (int x = 0; x < NX; x++) {
                float e = -pola[k] * cocok[k][y][x] + 0.0002f * ((x - LX) * (x - LX) + (y - LY) * (y - LY));
                for (int l = 0; l < n; l++) { const float u = x - LX - d[t[l]][0], v = y - LY - d[t[l]][1], q = u * u + v * v; e += lentur * q * b2 / (q + b2); }
                c[y][x] = e;
                if (y > 0 && y < NY - 1 && x > 0 && x < NX - 1 && e < terbaik) { terbaik = e; bx = x; by = y; }
            }
            const float xx = c[by][bx - 1] + c[by][bx + 1] - 2 * terbaik, yy = c[by - 1][bx] + c[by + 1][bx] - 2 * terbaik;
            d[k][0] = bx - LX + (xx > 1e-5f ? jepit((c[by][bx - 1] - c[by][bx + 1]) / (2 * xx), -0.5f, 0.5f) : 0);
            d[k][1] = by - LY + (yy > 1e-5f ? jepit((c[by - 1][bx] - c[by + 1][bx]) / (2 * yy), -0.5f, 0.5f) : 0);
        }
    }

    static constexpr int R2 = 22, N2 = R2 + 1;   // petaknya di gambar seukuran asli, tiap dua titik
    static constexpr float DERAU2 = 12;

    /**
     * Kemiripan petak [k] bila digeser ([dx], [dy]) titik gambar seukuran asli. [g] = bila diminta, matriks 2 x 2 kepastiannya dan arah
     * perbaikannya: seberapa jauh dan ke mana geserannya masih harus ditambah menurut kemiringan gambarnya.
     */
    float periksa(int k, float dx, float dy, float* g) const {
        const int cx = (int) (2 * titikX(k % KX)), cy = (int) (2 * titikY(k / KX));
        float p[N2 * N2], q[N2 * N2], w[N2 * N2], gx[N2 * N2], gy[N2 * N2]; int n = 0;
        float jw = 0, sp = 0, sq = 0, sx = 0, sy = 0;
        for (int j = -R2; j <= R2; j += 2) for (int i = -R2; i <= R2; i += 2) {
            const int x = cx + i, y = cy + j; const float u = x + dx, v = y + dy;
            if (x < 1 || y < 1 || x > W2 - 2 || y > H2 - 2 || u < 1 || v < 1 || u > W2 - 3 || v > H2 - 3) continue;
            const float f = expf(-(i * i + j * j) / (2 * 12.f * 12.f));
            w[n] = f; q[n] = b2[y * W2 + x]; p[n] = ambil(geserA2, u, v, W2, H2);
            if (g) { gx[n] = (ambil(geserA2, u + 1, v, W2, H2) - ambil(geserA2, u - 1, v, W2, H2)) / 2; gy[n] = (ambil(geserA2, u, v + 1, W2, H2) - ambil(geserA2, u, v - 1, W2, H2)) / 2; sx += f * gx[n]; sy += f * gy[n]; }
            jw += f; sp += f * p[n]; sq += f * q[n]; n++;
        }
        if (n < N2 * N2 / 4) { if (g) for (int i = 0; i < 5; i++) g[i] = 0; return 0; }
        sp /= jw; sq /= jw; sx /= jw; sy /= jw;
        float spp = 0, sqq = 0, spq = 0;
        for (int i = 0; i < n; i++) { const float a = p[i] - sp, b = q[i] - sq; spp += w[i] * a * a; sqq += w[i] * b * b; spq += w[i] * a * b; }
        const float c = spq / sqrtf((spp + jw * DERAU2) * (sqq + jw * DERAU2));
        if (!g) return c;
        // Terang dan kontras kedua lensa berbeda, jadi gambarnya disamakan dulu per petak
        const float kali = spq > 0 ? spq / (spp + 1e-3f) : 0, bagi = 1 / (sqq + 3 * jw * DERAU2);
        for (int i = 0; i < 5; i++) g[i] = 0;
        for (int i = 0; i < n; i++) {
            const float u = kali * (gx[i] - sx), v = kali * (gy[i] - sy), e = q[i] - sq - kali * (p[i] - sp);
            g[0] += w[i] * u * u; g[1] += w[i] * u * v; g[2] += w[i] * v * v; g[3] += w[i] * u * e; g[4] += w[i] * v * e;
        }
        const float yakin = jepit((c - 0.35f) / 0.4f, 0, 1) * bagi;
        for (int i = 0; i < 5; i++) g[i] *= yakin;
        return c;
    }

    /**
     * Perhalus [d] (titik setengah ukuran) memakai kemiringan gambar seukuran aslinya. Yang diratakan dengan tetangganya hanya
     * perbaikannya, supaya batas benda dekat yang sudah ditemukan [pilih] tidak ikut memudar.
     */
    void perhalus(int kali, float lentur, float tahan, float batas) {
        float awal[K][2]; memcpy(awal, d, sizeof awal);
        for (int p = 0; p < kali; p++) {
            for (int k = 0; k < K; k++) {
                float g[5]; periksa(k, 2 * d[k][0], 2 * d[k][1], g);
                h[k][0] = g[0]; h[k][1] = g[1]; h[k][2] = g[2];
                // Sasarannya: letak sekarang ditambah perbaikannya, paling jauh satu titik sekali jalan. Tepi lurus hanya menentukan satu arah.
                const float s = 0.02f * (g[0] + g[2]) + 1e-6f, a = g[0] + s, c = g[2] + s, det = a * c - g[1] * g[1];
                m[k][0] = d[k][0] + jepit((c * g[3] - g[1] * g[4]) / det, -1.5f, 1.5f) / 2;
                m[k][1] = d[k][1] + jepit((a * g[4] - g[1] * g[3]) / det, -1.5f, 1.5f) / 2;
            }
            for (int k = 0; k < K; k++) for (int c = 0; c < 2; c++) { m[k][c] -= awal[k][c]; d[k][c] -= awal[k][c]; }
            ratakan(lentur, tahan, batas);
            for (int k = 0; k < K; k++) for (int c = 0; c < 2; c++) d[k][c] += awal[k][c];
        }
    }

    static float tengah(float* a, int n) { // paling banyak delapan angka
        for (int i = 1; i < n; i++) { const float v = a[i]; int j = i; for (; j > 0 && a[j - 1] > v; j--) a[j] = a[j - 1]; a[j] = v; }
        return (a[(n - 1) / 2] + a[n / 2]) / 2;
    }

    static constexpr float MIRIP = 0.65f;

    /**
     * Isi sebuah petak bisa benar-benar berubah di antara kedua gambar: baling-baling yang berputar, daun, layar. Yang paling mirip di sana
     * hanya kebetulan, dan letaknya bisa sepuluh persen jauhnya. Petak seperti itu mengikuti tetangganya yang jelas. Yang sendirian bergeser
     * jauh juga hanya dipercaya bila gambarnya memang jelas lebih mirip begitu.
     */
    void saring() {
        bool jelas[K]; int kurang = 0;
        for (int k = 0; k < K; k++) { jelas[k] = pola[k] < 0.3f || periksa(k, 2 * d[k][0], 2 * d[k][1], nullptr) >= MIRIP; kurang += !jelas[k]; }
        for (int p = 0; p < KY && kurang > 0 && kurang < K * 2 / 3; p++) {
            bool lagi[K]; memcpy(lagi, jelas, sizeof lagi);
            for (int k = 0; k < K; k++) if (!jelas[k]) {
                float u, v; if (sekitar(k, jelas, u, v) < 2) continue;
                d[k][0] = u; d[k][1] = v; lagi[k] = true; kurang--;
            }
            memcpy(jelas, lagi, sizeof jelas);
        }
        std::fill(jelas, jelas + K, true);
        for (int p = 0; p < 3; p++) {
            float baru[K][2]; memcpy(baru, d, sizeof baru);
            for (int k = 0; k < K; k++) {
                float u, v; sekitar(k, jelas, u, v);
                const float jauh = hypotf(d[k][0] - u, d[k][1] - v);
                if (jauh < 2) continue;
                const float untung = pola[k] * (periksa(k, 2 * d[k][0], 2 * d[k][1], nullptr) - periksa(k, 2 * u, 2 * v, nullptr));
                if (untung < 0.05f + 0.01f * jauh) { baru[k][0] = u; baru[k][1] = v; }
            }
            memcpy(d, baru, sizeof d);
        }
    }
    /** Nilai tengah geseran tetangga [k] yang [jelas]; mengembalikan banyaknya. */
    int sekitar(int k, const bool* jelas, float& u, float& v) const {
        const int i = k % KX, j = k / KX; float x[8], y[8]; int n = 0;
        for (int b = std::max(0, j - 1); b <= std::min(KY - 1, j + 1); b++) for (int a = std::max(0, i - 1); a <= std::min(KX - 1, i + 1); a++)
            if ((a != i || b != j) && jelas[b * KX + a]) { x[n] = d[b * KX + a][0]; y[n++] = d[b * KX + a][1]; }
        if (n) { u = tengah(x, n); v = tengah(y, n); } else u = v = 0;
        return n;
    }

    /** Kemiripan rata-rata petak yang berpola pada gambar seukuran asli, tanpa dan dengan lengkungannya. */
    void nilai(float* hasil) const {
        float s0 = 0, s1 = 0, n = 0;
        for (int k = 0; k < K; k++) { s0 += pola[k] * periksa(k, 0, 0, nullptr); s1 += pola[k] * periksa(k, 2 * d[k][0], 2 * d[k][1], nullptr); n += pola[k]; }
        hasil[0] = n < 5 ? 0 : s0 / n; hasil[1] = n < 5 ? 0 : s1 / n;
    }
};
} // namespace

#ifndef PUTARAN
#define PUTARAN 4
#define LENTUR2 0.002f
#define TAHAN2 0.0002f
#define BATAS2 2.f
#endif
extern "C" {
/**
 * [lebar], [sempit] = gambar RGBA 192 x 256 dari bagian pandangan yang sama, baris pertama = atas. Titik p di gambar sempit berada di
 * tengah + (p - tengah)·skala + (x, y) + lengkung(p) pada gambar lebar; x, y dalam bagian lebar dan tinggi gambar.
 * keluar = 7 x 9 geseran tambahan (x, y; satuan yang sama, y ke bawah). hasil = {kemiripan tanpa, dengan lengkungan}.
 */
void lengkung_hitung(const uint8_t* lebar, const uint8_t* sempit, float x, float y, float skala, float* keluar, float* hasil) {
    static thread_local Lengkung* q = nullptr; if (!q) q = new Lengkung();
    Lengkung& s = *q;
    Lengkung::kecilkan(lebar, s.a); Lengkung::kecilkan(sempit, s.b);
    for (int j = 0; j < H; j++) for (int i = 0; i < W; i++)
        s.geserA[j * W + i] = Lengkung::ambil(s.a, (i - (W - 1) / 2.f) * skala + (W - 1) / 2.f + x * W, (j - (H - 1) / 2.f) * skala + (H - 1) / 2.f + y * H);
    memset(s.d, 0, sizeof s.d);
    for (int k = 0; k < K; k++) { s.bandingkan(k); s.puncak(k, 0, 0, 0.0005f); }
    s.ratakan(0.02f, 0.0005f, 3);
    for (int p = 0; p < 3; p++) { for (int k = 0; k < K; k++) s.puncak(k, s.d[k][0], s.d[k][1], 0.004f); s.ratakan(0.012f, 0.0003f, 2); }
    s.pilih(0.002f, 5);
    s.terangkan(lebar, s.a2); s.terangkan(sempit, s.b2);
    for (int j = 0; j < Lengkung::H2; j++) for (int i = 0; i < Lengkung::W2; i++)
        s.geserA2[j * Lengkung::W2 + i] = Lengkung::ambil(s.a2, (i - (Lengkung::W2 - 1) / 2.f) * skala + (Lengkung::W2 - 1) / 2.f + x * Lengkung::W2, (j - (Lengkung::H2 - 1) / 2.f) * skala + (Lengkung::H2 - 1) / 2.f + y * Lengkung::H2, Lengkung::W2, Lengkung::H2);
    s.perhalus(PUTARAN - 1, LENTUR2, TAHAN2, BATAS2);
    s.saring();
    s.perhalus(1, LENTUR2, TAHAN2, BATAS2);
    s.nilai(hasil);
    // s.geserA dibaca pada p + d, jadi di gambar lebar geserannya d·skala
    for (int k = 0; k < K; k++) { keluar[2 * k] = s.d[k][0] * skala / W; keluar[2 * k + 1] = s.d[k][1] * skala / H; }
}
}

#ifdef __ANDROID__
#include <jni.h>
extern "C" JNIEXPORT void JNICALL Java_id_tjktskamuda_kamerav60pro_IntiLengkung_hitung(JNIEnv* env, jobject, jobject lebar, jobject sempit, jfloat x, jfloat y, jfloat skala, jfloatArray keluar, jfloatArray mirip) {
    auto *a = (const uint8_t*) env->GetDirectBufferAddress(lebar), *b = (const uint8_t*) env->GetDirectBufferAddress(sempit);
    float o[2 * K], m[2];
    if (!a || !b || env->GetDirectBufferCapacity(lebar) < 16 * W * H || env->GetDirectBufferCapacity(sempit) < 16 * W * H) return;
    lengkung_hitung(a, b, x, y, skala, o, m);
    env->SetFloatArrayRegion(keluar, 0, 2 * K, o); env->SetFloatArrayRegion(mirip, 0, 2, m);
}
#endif
