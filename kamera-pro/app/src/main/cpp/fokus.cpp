// Inti mode Sinematik.
//
// Model kedalaman terlalu berat untuk dijalankan pada setiap bingkai. Karena itu hasilnya digeser
// mengikuti gerakan gambar dari bingkai ke bingkai, sehingga tepinya tetap menempel pada objek yang
// bergerak. Semua peta berukuran L x T dalam posisi HP tegak, baris pertama = atas, nilai besar = dekat.
//
// Bagian inti tidak bergantung pada Android supaya bisa diuji di komputer (lihat alat/uji_fokus.py).

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <vector>
#if defined(__aarch64__)
#include <arm_neon.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

namespace {

constexpr int L = 168, T = 308, N = L * T;
constexpr int GL = L / 2, GT = T / 2;           // gambar abu-abu untuk mencari gerakan
constexpr int KL = GL / 2, KT = GT / 2;         // versi kecilnya
constexpr int BLOK = 4, BL = GL / BLOK, BT = GT / BLOK;

inline float jepit(float v, float a, float b) { return v < a ? a : v > b ? b : v; }
inline int jepit(int v, int a, int b) { return v < a ? a : v > b ? b : v; }
inline float halus(float a, float b, float x) { float t = jepit((x - a) / (b - a), 0.f, 1.f); return t * t * (3 - 2 * t); }

inline float ambil(const float* s, float x, float y, int w = L, int h = T) {
    x = jepit(x, 0.f, w - 1.001f);
    y = jepit(y, 0.f, h - 1.001f);
    int x0 = (int) x, y0 = (int) y;
    float wx = x - x0, wy = y - y0;
    const float* p = s + y0 * w + x0;
    return (p[0] * (1 - wx) + p[1] * wx) * (1 - wy) + (p[w] * (1 - wx) + p[w + 1] * wx) * wy;
}

// Gambar abu-abu dengan tepi yang diperpanjang, supaya pencarian gerakan tidak perlu memeriksa batas.
constexpr int TEPI = 56;
struct Abu {
    int w = 0, h = 0, s = 0;
    std::vector<uint8_t> d;
    void ukur(int ww, int hh) { w = ww; h = hh; s = w + 2 * TEPI; d.assign(s * (h + 2 * TEPI), 0); }
    uint8_t* baris(int y) { return d.data() + (y + TEPI) * s + TEPI; }
    const uint8_t* titik(int x, int y) const { return d.data() + (y + TEPI) * s + TEPI + x; }
    void perpanjang() {
        for (int y = 0; y < h; y++) { uint8_t* b = baris(y); memset(b - TEPI, b[0], TEPI); memset(b + w, b[w - 1], TEPI); }
        for (int y = 1; y <= TEPI; y++) { memcpy(baris(-y) - TEPI, baris(0) - TEPI, s); memcpy(baris(h - 1 + y) - TEPI, baris(h - 1) - TEPI, s); }
    }
};

/** Jumlah selisih [n] baris selebar S titik, paling lebar 8. Ini bagian tersibuk seluruh analisis, jadi delapan titik dikerjakan sekaligus. */
template <int S> inline int selisihBaris(const uint8_t* p, const uint8_t* q, int sp, int sq, int n) {
    static_assert(S >= 1 && S <= 8);
    [[maybe_unused]] constexpr uint64_t topeng = ~0ull >> (64 - 8 * S);
#if defined(__aarch64__)
    const uint8x8_t pakai = vcreate_u8(topeng);
    uint16x8_t r = vdupq_n_u16(0);
    for (int j = 0; j < n; j++, p += sp, q += sq) r = vabal_u8(r, vand_u8(vld1_u8(p), pakai), vand_u8(vld1_u8(q), pakai));
    return vaddvq_u16(r);
#elif defined(__SSE2__)
    const __m128i pakai = _mm_set_epi64x(0, (long long) topeng);
    __m128i r = _mm_setzero_si128();
    for (int j = 0; j < n; j++, p += sp, q += sq)
        r = _mm_add_epi32(r, _mm_sad_epu8(_mm_and_si128(_mm_loadl_epi64((const __m128i*) p), pakai), _mm_and_si128(_mm_loadl_epi64((const __m128i*) q), pakai)));
    return _mm_cvtsi128_si32(r);
#else
    int r = 0;
    for (int j = 0; j < n; j++, p += sp, q += sq) for (int i = 0; i < S; i++) r += abs(int(p[i]) - int(q[i]));
    return r;
#endif
}

template <int S> inline int selisih(const Abu& a, const Abu& b, int x, int y, int dx, int dy) {
    return selisihBaris<S>(a.titik(x, y), b.titik(x + dx, y + dy), a.s, b.s, S);
}

/** Seperti [selisih], tetapi berhenti di tengah jalan begitu jelas tidak akan lebih kecil dari [batas]. */
template <int S> inline int selisih(const Abu& a, const Abu& b, int x, int y, int dx, int dy, int batas) {
    static_assert(S % 2 == 0);
    const int s = selisihBaris<S>(a.titik(x, y), b.titik(x + dx, y + dy), a.s, b.s, S / 2);
    return s >= batas ? s : s + selisihBaris<S>(a.titik(x, y + S / 2), b.titik(x + dx, y + dy + S / 2), a.s, b.s, S / 2);
}

struct Fokus {
    Abu kini, lalu, kiniK, laluK;
    bool adaLalu = false;
    float ax[BL * BT], ay[BL * BT];              // pergeseran per blok
    float jelasX[BL * BT], jelasY[BL * BT];      // seberapa pasti pergeseran itu; tembok polos tidak tahu apa-apa
    std::vector<float> px, py;                   // pergeseran per piksel: isi x berasal dari x + p di bingkai lalu
    std::vector<float> peta, sasaran, orang, sem; // kedalaman tampil, kedalaman tujuan, topeng orang, sementara
    std::vector<float> utuh;                     // permukaan yang menyambung dengan titik fokus
    std::vector<uint8_t> raguTitik;              // baru sekali terlihat lepas dari objeknya, lihat terimaKedalaman
    std::vector<float> asing;                    // lihat hitungAsing
    std::vector<float> lamaAsing = std::vector<float>(N);
    float bagianAsing = 0;
    std::vector<uint8_t> terbuka, sejakMinta, tampung; // latar yang baru terbuka: bingkai ini, dan sejak model diminta
    std::vector<float> gx, gy, hx, hy;           // gabungan pergeseran sejak gambar untuk model diambil
    bool adaPeta = false, adaOrang = false, menunggu = false;

    /**
     * Benda yang difokuskan tanpa dipilih: tempatnya, jari-jarinya, sudah berapa lama ia terpilih, dan sudah berapa lama benda lain yang
     * terpilih (detik). Peta jarak yang baru, terutama sesudah zoom keluar, kadang hampir tidak membedakan benda kecil itu dari tembok di
     * belakangnya, lalu fokusnya jatuh ke tempat lain: di video 7.3 kipasnya kabur 0,9 detik dan gorden di sebelahnya yang tajam.
     * Selama bendanya masih bisa diikuti di sekitar tengah gambar, pilihan lain baru dituruti bila bertahan [GANTI_BENDA] detik.
     */
    struct Pegangan { float x = 0, y = 0, r = 0, lama = 0, lain = 0; };
    static constexpr float PASTI_BENDA = 0.4f, GANTI_BENDA = 1.6f;
    int nomorObjek = 0;      // bertambah setiap kali benda lain yang difokuskan
    bool dipegangErat = false;
    /** Nomor benda yang sedang difokuskan, supaya lensanya tahu bahwa bendanya masih yang itu juga; 0 = belum pasti, atau orang. */
    int objekKini() const { return adaPeta && !orangDipilih && putus < 0.3f && (dipilih || dipegangErat) ? nomorObjek : 0; }
    Pegangan pegangan;
    float sela = 0.033f, membesar = 1;           // lama bingkai ini (detik), dan perbandingan zoomnya dengan bingkai sebelumnya

    float fx = L / 2.f, fy = T / 2.f, luas = 0;
    bool dipilih = false, orangDipilih = false;
    int hilang = 0, ditahan = 0;
    float lamaDitahan = 0;                       // sejak peta baru pertama kali ditahan, lihat [terimaKedalaman]
    static constexpr float TAHAN_PETA = 0.9f;
    float dalam = 0.7f, dalamHalus = 0.7f, bobotOrang = 0, kehadiran = 0, sendiriHalus = 1;
    float putus = 0, putusHalus = 0;             // 1 = gerakannya tidak bisa diikuti, jadi petanya tidak bisa dipercaya sampai ada yang baru
    bool putusSejakMinta = false;
    float percaya = 1;                           // seberapa cocok topeng orang dengan peta kedalaman
    float ragu = 1;                              // luas topeng yang tidak pasti dibanding yang pasti
    bool sungguhan = false;                      // topengnya memang orang, bukan benda yang mirip
    static constexpr float ORANG_PASTI = 1.2f;
    float lamaPasti = 0, sejakTopeng = 0;        // sudah berapa lama topengnya pasti, dan sejak topeng terakhir (detik)
    static constexpr float LATAR_JAUH = 0.4f;
    // Permukaan yang jauh lebih ke belakang daripada titik fokusnya bukan lagi bagian bendanya, walau menyambung. Dulu lemari di belakang
    // mikrofon ikut tajam karena menyambung lewat gagangnya, sedangkan tembok di sebelahnya kabur (video 7.6).
    static constexpr float JAUH_BENDA = 0.25f, JAUH_EKOR = 0.55f;
    static constexpr float LEPAS = 0.12f;        // bagian per bingkai
    static constexpr float ASING_DEKAT = 12, ASING_JAUH = 40;
    float latar = LATAR_JAUH;                    // jarak rata-rata latar dari bidang fokus

    Fokus() {
        kini.ukur(GL, GT); lalu.ukur(GL, GT); kiniK.ukur(KL, KT); laluK.ukur(KL, KT);
        for (auto* v : {&px, &py, &peta, &sasaran, &orang, &sem, &utuh, &asing, &gx, &gy, &hx, &hy}) v->assign(N, 0.f);
        for (auto* v : {&terbuka, &sejakMinta, &tampung}) v->assign(N, 0);
    }

    void ulang() {
        adaLalu = adaPeta = adaOrang = menunggu = dipilih = orangDipilih = false;
        bagianTajam = ekor = 1; kosongHalus = 0; gerakX = gerakY = 0; bendaJalan = dipegangErat = false; lamaDitahan = 0;
        gantiPeta = kehadiran = bobotOrang = luas = putus = putusHalus = 0; putusSejakMinta = false; hilang = ditahan = 0; percaya = ragu = 1; sungguhan = false; pegangan = Pegangan(); lamaPasti = sejakTopeng = 0; for (auto& g : ingatan) g.zoom = 0; pulih = -1; zoomPeta = zoomLalu = zoomTepi = zoom; latar = LATAR_JAUH; bidik = bidikTele = Bidik();
        std::fill(utuh.begin(), utuh.end(), 0.f);
    }

    void abuAbu(const uint8_t* rgba) {
        std::swap(kini, lalu);
        std::swap(kiniK, laluK);
        for (int y = 0; y < GT; y++) {
            uint8_t* o = kini.baris(y);
            const uint8_t* a = rgba + y * 2 * L * 4;
            const uint8_t* b = a + L * 4;
            for (int x = 0; x < GL; x++, a += 8, b += 8) {
                int r = a[0] + a[4] + b[0] + b[4], g = a[1] + a[5] + b[1] + b[5], bl = a[2] + a[6] + b[2] + b[6];
                o[x] = uint8_t((r * 77 + g * 150 + bl * 29) >> 10);
            }
        }
        for (int y = 0; y < KT; y++) {
            uint8_t* o = kiniK.baris(y);
            const uint8_t *a = kini.baris(y * 2), *b = kini.baris(y * 2 + 1);
            for (int x = 0; x < KL; x++) o[x] = uint8_t((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]) >> 2);
        }
        kini.perpanjang();
        kiniK.perpanjang();
    }

    // Zoomnya diketahui pasti, jadi bingkai sebelumnya dibesarkan dulu sebanyak itu. Pelacaknya tinggal mencari sisanya: goyangan tangan dan
    // benda yang bergerak. Tanpa ini isi yang berubah belasan persen dalam satu bingkai tidak lagi mirip, dan petanya dibuang.
    Abu lama;
    float tampak = 1;                            // bagian gambar ini yang juga ada di bingkai sebelumnya
    void samakanBesar(float q) {
        std::swap(lama, lalu);
        if (lalu.w != GL) lalu.ukur(GL, GT);
        for (int y = 0; y < GT; y++) {
            const float v = jepit((y - (GT - 1) / 2.f) / q + (GT - 1) / 2.f, 0.f, GT - 1.f); const int y0 = std::min(GT - 2, (int) v), b = int((v - y0) * 64 + 0.5f);
            const uint8_t *p = lama.baris(y0), *r = lama.baris(y0 + 1);
            uint8_t* o = lalu.baris(y);
            for (int x = 0; x < GL; x++) {
                const float u = jepit((x - (GL - 1) / 2.f) / q + (GL - 1) / 2.f, 0.f, GL - 1.f); const int x0 = std::min(GL - 2, (int) u), a = int((u - x0) * 64 + 0.5f);
                o[x] = uint8_t(((p[x0] * (64 - a) + p[x0 + 1] * a) * (64 - b) + (r[x0] * (64 - a) + r[x0 + 1] * a) * b + 2048) >> 12);
            }
        }
        for (int y = 0; y < KT; y++) {
            uint8_t* o = laluK.baris(y);
            const uint8_t *a = lalu.baris(y * 2), *b = lalu.baris(y * 2 + 1);
            for (int x = 0; x < KL; x++) o[x] = uint8_t((a[2 * x] + a[2 * x + 1] + b[2 * x] + b[2 * x + 1]) >> 2);
        }
        lalu.perpanjang();
        laluK.perpanjang();
        tampak = std::min(1.f, q);
    }
    void kembalikanBesar(float q) {
        for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) {
            px[i] = (x + px[i] - (L - 1) / 2.f) / q + (L - 1) / 2.f - x;
            py[i] = (y + py[i] - (T - 1) / 2.f) / q + (T - 1) / 2.f - y;
        }
        tampak = 1;
    }
    /** Blok ini baru terlihat karena zoomnya melebar, jadi tidak ada pembandingnya. */
    bool blokBaru(int bx, int by) const { return tampak < 0.99f && (fabsf(bx + 0.5f - BL / 2.f) + 0.5f > tampak * BL / 2.f || fabsf(by + 0.5f - BT / 2.f) + 0.5f > tampak * BT / 2.f); }

    void hitungAlir() {
        // Gerakan seluruh gambar (tangan bergoyang) sebagai dugaan awal
        int ux = 0, uy = 0;
        long terbaik = 1L << 40;
        for (int dy = -14; dy <= 14; dy++) for (int dx = -14; dx <= 14; dx++) { // sampai sepertiga lebar gambar, untuk goyangan yang keras
            long s = (abs(dx) + abs(dy)) * 12;
            for (int y = 6; y < KT - 6; y += 3) {
                const uint8_t *a = kiniK.titik(0, y), *b = laluK.titik(dx, y + dy);
                int r = 0;
                for (int x = 5; x < KL - 5; x += 2) r += abs(int(a[x]) - int(b[x]));
                s += r;
            }
            if (s < terbaik) { terbaik = s; ux = dx; uy = dy; }
        }
        static thread_local float dx0[BL * BT], dy0[BL * BT];
        for (int by = 0; by < BT; by++) for (int bx = 0; bx < BL; bx++) {
            // Kasar di gambar kecil
            int kx = bx * 2 - 2, ky = by * 2 - 2, mx = ux, my = uy;
            int m = selisih<6>(kiniK, laluK, kx, ky, ux, uy);
            for (int dy = uy - 6; dy <= uy + 6; dy++) for (int dx = ux - 6; dx <= ux + 6; dx++) {
                const int jauh = (abs(dx - ux) + abs(dy - uy)) * 7 + 10;
                if (jauh >= m) continue; // di tembok polos hampir semuanya gugur di sini
                int s = selisih<6>(kiniK, laluK, kx, ky, dx, dy, m - jauh) + jauh;
                if (s < m) { m = s; mx = dx; my = dy; }
            }
            // Halus di gambar sedang, sampai pecahan piksel
            int x0 = bx * BLOK - 2, y0 = by * BLOK - 2, nx = mx * 2, ny = my * 2;
            int n = selisih<8>(kini, lalu, x0, y0, nx, ny);
            for (int dy = my * 2 - 2; dy <= my * 2 + 2; dy++) for (int dx = mx * 2 - 2; dx <= mx * 2 + 2; dx++) {
                int s = selisih<8>(kini, lalu, x0, y0, dx, dy, n - 4) + 4;
                if (s < n) { n = s; nx = dx; ny = dy; }
            }
            int i = by * BL + bx;
            auto pecahan = [&](int a, int b, float& jelas) {
                int p = a + b - 2 * n;
                jelas = halus(120.f, 700.f, (float) p);
                return p <= 8 ? 0.f : jepit((a - b) * 0.5f / p, -0.5f, 0.5f);
            };
            dx0[i] = nx + pecahan(selisih<8>(kini, lalu, x0, y0, nx - 1, ny), selisih<8>(kini, lalu, x0, y0, nx + 1, ny), jelasX[i]);
            dy0[i] = ny + pecahan(selisih<8>(kini, lalu, x0, y0, nx, ny - 1), selisih<8>(kini, lalu, x0, y0, nx, ny + 1), jelasY[i]);
        }
        // Buang vektor yang menyimpang dari tetangganya
        for (int by = 0; by < BT; by++) for (int bx = 0; bx < BL; bx++) {
            float a[9], b[9];
            int n = 0;
            for (int j = std::max(0, by - 1); j <= std::min(BT - 1, by + 1); j++) for (int i = std::max(0, bx - 1); i <= std::min(BL - 1, bx + 1); i++) {
                a[n] = dx0[j * BL + i]; b[n++] = dy0[j * BL + i];
            }
            std::nth_element(a, a + n / 2, a + n);
            std::nth_element(b, b + n / 2, b + n);
            ax[by * BL + bx] = a[n / 2];
            ay[by * BL + bx] = b[n / 2];
        }
        ikutKamera();
        for (int i = 0; i < BL * BT; i++) { ax[i] *= 2; ay[i] *= 2; } // satuan piksel peta
        rapikanAlir();
    }

    // Pada pola berulang (jeruji, pagar, kisi) dan pada tembok polos, tetangga yang salah sama cocoknya dengan yang benar. Karena itu
    // gerakan kamera dicari dulu dari seluruh gambar: bergeser, membesar, dan berputar. Sebuah blok baru boleh bergerak sendiri bila
    // gambarnya jelas lebih cocok begitu dan beberapa tetangganya sependapat. Tanpa ini petanya sobek di tengah objek.
    void ikutKamera() {
        static thread_local int sendiri[BL * BT];
        static thread_local float mx[BL * BT], my[BL * BT];
        // Empat angka yang dicari: tx, ty, s, r. Untuk tiap blok, geser x = tx + s x - r y dan geser y = ty + s y + r x. Arah yang tidak
        // berpola tidak ikut menentukan, jadi garis lurus hanya bersaksi tentang gerakan yang tegak lurus dengannya.
        double tx = 0, ty = 0, s = 0, r = 0;
        for (int ulang = 0; ulang < 8; ulang++) {
            const double batas = ulang < 2 ? 6 : ulang < 4 ? 3 : 1.5;
            double A[4][5] = {}, jumlah = 0;
            auto tambah = [&](const double* k, double v, double w) { for (int a = 0; a < 4; a++) { for (int b = 0; b < 4; b++) A[a][b] += w * k[a] * k[b]; A[a][4] += w * k[a] * v; } jumlah += w; };
            for (int by = 0; by < BT; by++) for (int bx = 0; bx < BL; bx++) {
                const int i = by * BL + bx;
                if (jelasX[i] + jelasY[i] < 0.05f || blokBaru(bx, by)) continue;
                const double x = bx - BL / 2.0, y = by - BT / 2.0, eu = ax[i] - (tx + s * x - r * y), ev = ay[i] - (ty + s * y + r * x);
                auto bobot = [&](double e) { e /= batas; return ulang == 0 ? 1 / (1 + e * e) : fabs(e) < 1 ? (1 - e * e) * (1 - e * e) : 0.; };
                const double kx[4] = {1, 0, x, -y}, ky[4] = {0, 1, y, x};
                tambah(kx, ax[i], jelasX[i] * bobot(eu));
                tambah(ky, ay[i], jelasY[i] * bobot(ev));
            }
            if (jumlah < 8) break;
            // Gambar tanpa banyak pola tidak bisa membedakan putaran atau zoom dari derau; tahan keduanya mendekati nol
            A[0][0] += 0.5; A[1][1] += 0.5; A[2][2] += 60; A[3][3] += 60;
            for (int a = 0; a < 4; a++) for (int b = 0; b < 4; b++) if (b != a) { const double f = A[b][a] / A[a][a]; for (int c = a; c < 5; c++) A[b][c] -= f * A[a][c]; }
            tx = A[0][4] / A[0][0]; ty = A[1][4] / A[1][1]; s = A[2][4] / A[2][2]; r = A[3][4] / A[3][3];
        }
        for (int by = 0; by < BT; by++) for (int bx = 0; bx < BL; bx++) {
            const int i = by * BL + bx, x0 = bx * BLOK - 2, y0 = by * BLOK - 2;
            const double x = bx - BL / 2.0, y = by - BT / 2.0;
            mx[i] = jepit(float(tx + s * x - r * y), -44.f, 44.f);
            my[i] = jepit(float(ty + s * y + r * x), -44.f, 44.f);
            const int bersama = selisih<8>(kini, lalu, x0, y0, (int) lroundf(mx[i]), (int) lroundf(my[i]));
            const int milik = selisih<8>(kini, lalu, x0, y0, (int) lroundf(ax[i]), (int) lroundf(ay[i]));
            const bool beda = fabsf(ax[i] - mx[i]) + fabsf(ay[i] - my[i]) > 0.8f;
            sendiri[i] = !beda || blokBaru(bx, by) ? 0 : bersama > milik * 1.6f + 200 ? 2 : bersama > milik * 1.2f + 70 ? 1 : 0;
        }
        // Benih: blok yang jelas bergerak sendiri dan sependapat dengan sedikitnya lima tetangganya. Dari situ merambat ke blok di
        // sebelahnya yang gerakannya sama walau buktinya lebih lemah, misalnya bagian benda yang polos.
        static thread_local uint8_t terima[BL * BT], lagi[BL * BT];
        memset(terima, 0, sizeof terima);
        for (int putaran = 0; putaran < 5; putaran++) {
            for (int by = 0; by < BT; by++) for (int bx = 0; bx < BL; bx++) {
                const int i = by * BL + bx;
                lagi[i] = terima[i];
                if (terima[i] || !sendiri[i]) continue;
                int n = 0;
                for (int q = std::max(0, by - 1); q <= std::min(BT - 1, by + 1); q++) for (int w = std::max(0, bx - 1); w <= std::min(BL - 1, bx + 1); w++) {
                    const int j = q * BL + w;
                    n += j != i && (putaran ? terima[j] : sendiri[j] == 2) && fabsf(ax[j] - ax[i]) + fabsf(ay[j] - ay[i]) < 1.5f;
                }
                lagi[i] = putaran ? n >= 2 : sendiri[i] == 2 && n >= 5;
            }
            memcpy(terima, lagi, sizeof terima);
        }
        kam[0] = tx; kam[1] = ty; kam[2] = s; kam[3] = r;
        ikutBenda(tx, ty, s, r);
        for (int i = 0; i < BL * BT; i++) if (!terima[i]) { ax[i] = mx[i]; ay[i] = my[i]; }
        nilaiGerakan();
    }

    /**
     * Benda dekat yang dikitari diam di tengah gambar, sedangkan latarnya meluncur. Bedanya sering kurang dari satu titik tiap bingkai, dan
     * bagian bendanya yang polos, misalnya busa mikrofon, tidak menunjukkan ke mana ia bergerak. Dulu seluruh bendanya lalu dianggap ikut
     * latarnya, dan petanya terseret keluar dari bendanya: seperlima lebar gambar dalam 0,7 detik, sampai peta berikutnya datang. Karena
     * itu gerak bendanya dicari tersendiri dari semua titiknya sekaligus, sampai pecahan titik.
     */
    void ikutBenda(double tx, double ty, double s, double r) {
        bendaJalan = false;
        if (!adaPeta || orangDipilih || !(dipilih || dipegangErat)) { gerakX = gerakY = 0; return; }
        static thread_local std::vector<int> titik;
        titik.clear();
        // Tepinya tidak ikut: di sana latarnya sering jauh lebih berpola daripada bendanya
        for (int y = 5; y < GT - 5; y++) for (int x = 5; x < GL - 5; x++) if (milikBenda(x, y) && milikBenda(x - 4, y) && milikBenda(x + 4, y) && milikBenda(x, y - 4) && milikBenda(x, y + 4)) titik.push_back(y * GL + x);
        if (titik.size() < 150 || titik.size() > GL * GT * 0.6f) { gerakX = gerakY = 0; return; }
        if (const size_t jarang = titik.size() / 700; jarang > 1) { size_t n = 0; for (size_t i = 0; i < titik.size(); i += jarang) titik[n++] = titik[i]; titik.resize(n); }
        // Dihaluskan dulu. Tanpa itu geseran pecahan titik selalu tampak lebih cocok, karena ia sekaligus meratakan bintiknya.
        static thread_local std::vector<float> A(GL * GT), B(GL * GT);
        auto haluskan = [&](const Abu& g, std::vector<float>& ke) {
            for (int y = 0; y < GT; y++) {
                const uint8_t *a = g.titik(0, y - 1), *b = g.titik(0, y), *c = g.titik(0, y + 1);
                for (int x = 0; x < GL; x++) ke[y * GL + x] = (a[x - 1] + a[x + 1] + c[x - 1] + c[x + 1] + 2 * (a[x] + c[x] + b[x - 1] + b[x + 1]) + 4 * b[x]) / 16.f;
            }
        };
        haluskan(kini, A); haluskan(lalu, B);
        // Rata-rata bedanya bila bendanya bergerak (dx, dy), 0..1. [betul] = sekaligus betulkan. Yang bedanya jauh melebihi [toleran] tidak ikut menentukan.
        auto coba = [&](double& dx, double& dy, float toleran, bool betul) {
            double a = 0, b = 0, c = 0, p = 0, q = 0, e = 0, n = 0;
            const float t2 = toleran * toleran;
            for (int t : titik) {
                const int x = t % GL, y = t / GL;
                const double bx = (x + 0.5) / BLOK - 0.5 - BL / 2.0, by = (y + 0.5) / BLOK - 0.5 - BT / 2.0;
                const float u = float(x + tx + s * bx - r * by + dx), v = float(y + ty + s * by + r * bx + dy);
                if (u < 1 || v < 1 || u > GL - 3 || v > GT - 3) continue;
                const int x0 = (int) u, y0 = (int) v;
                const float fu = u - x0, fv = v - y0;
                const float *l = &B[y0 * GL + x0 - 1], *k = l - GL, *m = l + GL, *o = m + GL;
                const float isi = (l[1] * (1 - fu) + l[2] * fu) * (1 - fv) + (m[1] * (1 - fu) + m[2] * fu) * fv, d = A[t] - isi;
                n++; e += d * d / (d * d + t2);
                if (!betul) continue;
                const float gx = ((l[2] - l[0]) * (1 - fu) + (l[3] - l[1]) * fu) * 0.5f * (1 - fv) + ((m[2] - m[0]) * (1 - fu) + (m[3] - m[1]) * fu) * 0.5f * fv;
                const float gy = ((m[1] - k[1]) * (1 - fv) + (o[1] - l[1]) * fv) * 0.5f * (1 - fu) + ((m[2] - k[2]) * (1 - fv) + (o[2] - l[2]) * fv) * 0.5f * fu;
                const float w = t2 * t2 / ((t2 + d * d) * (t2 + d * d));
                a += w * gx * gx; b += w * gx * gy; c += w * gy * gy; p += w * gx * d; q += w * gy * d;
            }
            if (n < 120) return 1e9;
            if (betul) {
                a += n * 0.3; c += n * 0.3;
                const double h = a * c - b * b;
                dx += (c * p - b * q) / h; dy += (a * q - b * p) / h;
            }
            return e / n;
        };
        // Dicari dari dua permulaan: ikut kameranya, dan bergerak seperti di bingkai sebelumnya
        double terbaik = 1e9, nol = 0, x0 = 0, y0 = 0;
        const double diam = coba(nol, nol, KASAR_BENDA, false);
        for (int mula = 0; mula < 2; mula++) {
            double dx = mula ? gerakX : 0, dy = mula ? gerakY : 0;
            if (mula && std::fabs(dx) + std::fabs(dy) < 0.1) break;
            for (float toleran : {20.f, 10.f, 5.f, 5.f, 5.f}) if (coba(dx, dy, toleran, true) > 1e8 || std::fabs(dx) + std::fabs(dy) > 8) { dx = dy = 0; break; }
            const double e = coba(dx, dy, KASAR_BENDA, false);
            if (e < terbaik) { terbaik = e; x0 = dx; y0 = dy; }
        }
        // Bila gambarnya kurang jelas, bendanya dianggap masih bergerak seperti tadi selama itu tidak kalah cocok daripada ikut kameranya
        const double tadi = std::fabs(gerakX) + std::fabs(gerakY) < 0.1 ? 1e9 : coba(gerakX, gerakY, KASAR_BENDA, false);
        if (terbaik > diam * 0.98) { if (tadi > diam) { gerakX = gerakY = 0; return; } x0 = gerakX; y0 = gerakY; }
        gerakX = x0; gerakY = y0;
        if (std::fabs(x0) + std::fabs(y0) < 0.1) return;
        bendaJalan = true;
    }
    static constexpr float KASAR_BENDA = 4;
    double gerakX = 0, gerakY = 0;               // gerak bendanya dibanding gerak kameranya, titik gambar abu-abu tiap bingkai
    bool bendaJalan = false;
    double kam[4] = {0, 0, 0, 0};                // gerak kameranya pada bingkai ini: tx, ty, s, r
    /** Titik gambar abu-abu ini bagian dari benda yang difokuskan, menurut peta bingkai sebelumnya. */
    bool milikBenda(int x, int y) const { const int j = jepit(y, 0, GT - 1) * 2 * L + jepit(x, 0, GL - 1) * 2; return utuh[j] > 0.5f && fabsf(sasaran[j] - dalam) < 0.3f; }

    /**
     * Benda yang difokuskan selalu di depan latarnya: titik yang asalnya bendanya menurut gerak bendanya, pasti masih bendanya. Titik yang
     * sudah jelas bergerak sendiri dengan cara lain dibiarkan.
     */
    void pilihBenda(int x, int y, float& bx, float& by) const {
        const double p = (x + 0.5) / BLOK - 0.5 - BL / 2.0, q = (y + 0.5) / BLOK - 0.5 - BT / 2.0;
        const float kx = 2 * float(kam[0] + kam[2] * p - kam[3] * q), ky = 2 * float(kam[1] + kam[2] * q + kam[3] * p), gx = 2 * (float) gerakX, gy = 2 * (float) gerakY;
        const float a = jepit(((bx - kx) * gx + (by - ky) * gy) / (gx * gx + gy * gy), 0.f, 1.f);
        if (fabsf(bx - kx - a * gx) + fabsf(by - ky - a * gy) > 1) return;
        // Keempat titik petanya, dengan tetangga yang ikut menentukan nilainya: sedikit saja yang tercampur, bendanya melebar tiap bingkai
        auto kena = [&](float u, float v) {
            const int a = (int) floorf(x * 2 + u), c = (int) floorf(y * 2 + v);
            for (int j = 0; j < 3; j++) for (int i = 0; i < 3; i++) if (utuh[jepit(c + j, 0, T - 1) * L + jepit(a + i, 0, L - 1)] > 0.02f) return true;
            return false;
        };
        const bool depan = kena(kx, ky) || kena(kx + gx, ky + gy);
        bx = depan ? kx + gx : kx; by = depan ? ky + gy : ky;
    }

    // HP yang diayun keras membuat gambarnya kabur dan tidak lagi mirip dengan yang sebelumnya. Petanya lalu tergeser ke tempat yang
    // salah; lebih baik efeknya dikendurkan sebentar daripada mengaburkan potongan objek yang keliru.
    // Dinilai di gambar kecil dan sampai pecahan titik: jeruji yang bergeser setengah titik tampak berbeda walau gerakannya benar.
    void nilaiGerakan() {
        constexpr int S = 6;
        float beda = 0, isi = 0;
        for (int by = 1; by < BT - 1; by++) for (int bx = 1; bx < BL - 1; bx++) {
            if (blokBaru(bx, by)) continue;
            const int i = by * BL + bx, x0 = bx * 2 - 2, y0 = by * 2 - 2;
            int r = 0, e = 0;
            for (int y = 0; y < S; y++) { const uint8_t* p = kiniK.titik(x0, y0 + y); for (int x = 0; x < S; x++) r += p[x]; }
            r = (r + S * S / 2) / (S * S);
            for (int y = 0; y < S; y++) { const uint8_t* p = kiniK.titik(x0, y0 + y); for (int x = 0; x < S; x++) e += abs(int(p[x]) - r); }
            if (e < 280) continue;
            float cocok = (float) e;
            for (int q = -1; q <= 1; q++) for (int w = -1; w <= 1; w++) {
                const float u = x0 + (ax[i] + w) * 0.5f, v = y0 + (ay[i] + q) * 0.5f, x1 = floorf(u), y1 = floorf(v), fu = u - x1, fv = v - y1;
                const float k00 = (1 - fu) * (1 - fv), k01 = fu * (1 - fv), k10 = (1 - fu) * fv, k11 = fu * fv;
                float d = 0;
                for (int y = 0; y < S; y++) {
                    const uint8_t *p = kiniK.titik(x0, y0 + y), *a = laluK.titik((int) x1, (int) y1 + y), *c = laluK.titik((int) x1, (int) y1 + y + 1);
                    for (int x = 0; x < S; x++) d += fabsf(p[x] - (a[x] * k00 + a[x + 1] * k01 + c[x] * k10 + c[x + 1] * k11));
                }
                cocok = std::min(cocok, d);
            }
            isi += (float) e;
            beda += cocok;
        }
        const float n = isi < 12000 ? 0.f : halus(0.57f, 0.72f, beda / isi);
        putus = std::max(putus, n);
        if (n > 0.3f) putusSejakMinta = true;
    }

    // Di tepi objek yang bergerak, tiap titik memilih gerakan blok tetangga yang paling cocok dengan gambarnya,
    // supaya batas gerakan mengikuti tepi objek dan bukan kotak-kotak blok. Sekaligus dicari latar yang baru
    // terbuka: dua titik dengan gerakan berbeda mengaku berasal dari tempat yang sama, dan yang gambarnya
    // tidak cocok berarti baru terlihat.
    void rapikanAlir() {
        constexpr int M = GL * GT;
        static thread_local float vx[M], vy[M];
        static thread_local int beda[M], pemilik[M];
        static thread_local uint8_t buka[M];
        for (int y = 0, i = 0; y < GT; y++) for (int x = 0; x < GL; x++, i++) {
            float u = jepit((x + 0.5f) / BLOK - 0.5f, 0.f, BL - 1.001f), v = jepit((y + 0.5f) / BLOK - 0.5f, 0.f, BT - 1.001f);
            float bx = ambil(ax, u, v, BL, BT), by = ambil(ay, u, v, BL, BT);
            int bi = jepit(x / BLOK, 0, BL - 1), bj = jepit(y / BLOK, 0, BT - 1);
            float kiri = 1e9f, kanan = -1e9f, atas = 1e9f, bawah = -1e9f;
            for (int q = std::max(0, bj - 1); q <= std::min(BT - 1, bj + 1); q++) for (int w = std::max(0, bi - 1); w <= std::min(BL - 1, bi + 1); w++) {
                float a = ax[q * BL + w], b = ay[q * BL + w];
                kiri = std::min(kiri, a); kanan = std::max(kanan, a); atas = std::min(atas, b); bawah = std::max(bawah, b);
            }
            if (kanan - kiri > 2.2f || bawah - atas > 2.2f) {
                int t = 1 << 30;
                for (int q = std::max(0, bj - 1); q <= std::min(BT - 1, bj + 1); q++) for (int w = std::max(0, bi - 1); w <= std::min(BL - 1, bi + 1); w++) {
                    float a = ax[q * BL + w], b = ay[q * BL + w];
                    int jarak = abs(x - w * BLOK - BLOK / 2) + abs(y - q * BLOK - BLOK / 2);
                    int n = selisih<5>(kini, lalu, x - 2, y - 2, (int) lroundf(a / 2), (int) lroundf(b / 2)) + jarak * 4;
                    if (n < t) { t = n; bx = a; by = b; }
                }
            }
            if (bendaJalan) pilihBenda(x, y, bx, by);
            vx[i] = bx / 2; vy[i] = by / 2;
            beda[i] = selisih<3>(kini, lalu, x - 1, y - 1, (int) lroundf(vx[i]), (int) lroundf(vy[i]));
            for (int k : {(y * 2) * L + x * 2, (y * 2) * L + x * 2 + 1, (y * 2 + 1) * L + x * 2, (y * 2 + 1) * L + x * 2 + 1}) { px[k] = bx; py[k] = by; }
        }
        std::fill(pemilik, pemilik + M, -1);
        auto asal = [&](int i, int& sx, int& sy) { sx = i % GL + (int) lroundf(vx[i]); sy = i / GL + (int) lroundf(vy[i]); return sx >= 0 && sy >= 0 && sx < GL && sy < GT; };
        int sx, sy;
        for (int i = 0; i < M; i++) if (asal(i, sx, sy)) { int& o = pemilik[sy * GL + sx]; if (o < 0 || beda[i] < beda[o]) o = i; }
        memset(buka, 0, sizeof buka);
        for (int i = 0; i < M; i++) {
            if (beda[i] < 72 || !asal(i, sx, sy)) continue;
            for (int b = std::max(0, sy - 1); b <= std::min(GT - 1, sy + 1) && !buka[i]; b++) for (int a = std::max(0, sx - 1); a <= std::min(GL - 1, sx + 1); a++) {
                int o = pemilik[b * GL + a];
                if (o >= 0 && fabsf(vx[o] - vx[i]) + fabsf(vy[o] - vy[i]) > 1.2f && beda[i] > beda[o] + 54) { buka[i] = 1; break; }
            }
        }
        // Bintik sendirian diabaikan, lalu celahnya dirapatkan
        std::fill(terbuka.begin(), terbuka.end(), 0);
        for (int y = 1; y < GT - 1; y++) for (int x = 1; x < GL - 1; x++) {
            int n = 0;
            for (int b = -1; b <= 1; b++) for (int a = -1; a <= 1; a++) n += buka[(y + b) * GL + x + a];
            if (n >= 4) for (int b = 0; b < 2; b++) for (int a = 0; a < 2; a++) terbuka[(y * 2 + b) * L + x * 2 + a] = 1;
        }
    }

    // Latar hanya bisa terbuka di samping tepi objek. Di tengah permukaan yang menyambung, tandanya pasti keliru.
    void saringTerbuka() {
        constexpr int R = 5;
        for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) if (terbuka[i]) {
            float a = 1e9f, b = -1e9f;
            for (int q = std::max(0, y - R); q <= std::min(T - 1, y + R); q += R) for (int w = std::max(0, x - R); w <= std::min(L - 1, x + R); w += R) {
                const float d = sasaran[q * L + w];
                a = std::min(a, d); b = std::max(b, d);
            }
            if (b - a < 0.15f) terbuka[i] = 0;
        }
    }

    // Titik yang baru terbuka selalu milik lapisan yang lebih jauh: ambil dari tetangga terjauh di sekitarnya.
    struct Isian { int ke, dari; };
    std::vector<Isian> isian;
    void cariIsian(const std::vector<uint8_t>& t, const std::vector<float>& d) {
        isian.clear();
        for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) if (t[i]) {
            int dari = -1;
            const int gx_[8] = {1, -1, 0, 0, 1, 1, -1, -1}, gy_[8] = {0, 0, 1, -1, 1, -1, 1, -1};
            for (int k = 0; k < 8; k++) for (int n = 1; n < 40; n++) {
                int a = x + gx_[k] * n, b = y + gy_[k] * n;
                if (a < 0 || b < 0 || a >= L || b >= T) break;
                int j = b * L + a;
                if (t[j]) continue;
                if (dari < 0 || d[j] < d[dari]) dari = j;
                break;
            }
            if (dari >= 0) isian.push_back({i, dari});
        }
    }
    void isi(std::vector<float>& m) { for (auto& q : isian) m[q.ke] = m[q.dari]; }

    // Bagian gambar yang belum pernah dilihat model kedalaman, misalnya sesudah lensa 3x berganti ke 1x. Jaraknya baru tebakan dari
    // tepinya. [asing] = berapa titik jauhnya dari bagian yang pernah dilihat, 0 = pernah.
    void hitungAsing() {
        int n = 0;
        for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) {
            const float u = x + px[i], v = y + py[i];
            const float a = std::max({-0.5f - u, u - (L - 0.5f), 0.f}), b = std::max({-0.5f - v, v - (T - 0.5f), 0.f});
            const float dulu = asing[jepit((int) lroundf(v), 0, T - 1) * L + jepit((int) lroundf(u), 0, L - 1)];
            sem[i] = dulu + a + b;
            n += sem[i] > 0;
        }
        std::swap(asing, sem);
        bagianAsing = float(n) / N;
    }

    // ---- Peta yang diingat untuk tiap zoom ----
    //
    // Sesudah zoom keluar, sebagian besar gambarnya belum pernah dilihat model, dan hasil berikutnya baru datang satu detik kemudian.
    // Padahal pemandangan itu biasanya baru saja terlihat, sebelum zoom masuk. Petanya disimpan bersama gambar abu-abunya, lalu dipakai
    // lagi bila gambarnya memang masih sama.

    float terjauh = 0;                           // jarak latar yang terjauh pada peta terakhir
    void nilaiTerjauh() {
        static thread_local std::vector<float> c;
        c.clear();
        for (int i = 0; i < N; i += 13) if (asing[i] <= 0) c.push_back(sasaran[i]);
        if (c.size() < 100) return;
        std::nth_element(c.begin(), c.begin() + c.size() / 10, c.end());
        terjauh = c[c.size() / 10];
    }

    struct Ingatan { float zoom = 0; double saat = 0; std::vector<uint8_t> abu; std::vector<float> peta; };
    static constexpr int NINGAT = 4;
    static constexpr double LAMA_INGAT = 30;     // detik
    Ingatan ingatan[NINGAT];
    double jam = 0;
    float zoom = 1, zoomLalu = 1, zoomMinta = 1, zoomPeta = 1; // sekarang, bingkai sebelumnya, saat model diminta, dan saat petanya dibuat
    float zoomTepi = 1;                          // yang terbesar sejak petanya dibuat; yang di luar tepinya sudah terbuang
    int pulih = -1;                              // ingatan yang sedang dipakai
    float ix = 0, iy = 0;                        // letaknya, dalam titik gambar abu-abu
    int cobaKe = 0;
    float diam = 0;                              // sudah berapa lama zoomnya tidak berubah

    void ingatPeta() {
        nilaiTerjauh();
        if (bagianAsing > 0.15f || fabsf(logf(zoom / zoomMinta)) > 0.03f) return;
        int k = 0;
        for (int i = 0; i < NINGAT; i++) {
            if (ingatan[i].zoom > 0 && fabsf(logf(ingatan[i].zoom / zoom)) < 0.15f) { k = i; break; }
            if (ingatan[i].saat < ingatan[k].saat) k = i;
        }
        Ingatan& g = ingatan[k];
        g.zoom = zoom; g.saat = jam; g.peta = sasaran;
        g.abu.resize(GL * GT);
        for (int y = 0; y < GT; y++) memcpy(g.abu.data() + y * GL, kini.titik(0, y), GL);
    }

    // Sebuah titik pada ingatan yang lebih lebar menutupi beberapa titik gambar sekarang. Kalau tidak ikut dihaluskan, jeruji dan bintik
    // yang tidak mungkin terlihat di ingatannya membuat pemandangan yang sama tampak berbeda.
    uint8_t lunak[KL * KT];
    void lunakkan() {
        for (int y = 0; y < KT; y++) for (int x = 0; x < KL; x++) {
            const uint8_t *a = kiniK.titik(x - 1, y - 1), *b = a + kiniK.s, *c = b + kiniK.s;
            lunak[y * KL + x] = uint8_t((a[0] + a[1] + a[2] + b[0] + b[1] + b[2] + c[0] + c[1] + c[2] + 4) / 9);
        }
    }

    /** Kemiripan gambar sekarang dengan ingatan [g] yang digeser (x, y); 1 = sama persis walau terangnya berbeda. */
    float miripIngatan(const Ingatan& g, float x, float y) const {
        const float r = g.zoom / zoom;
        const bool halusi = r < 0.6f;
        float n = 0, a = 0, b = 0, aa = 0, bb = 0, ab = 0;
        for (int v = 1; v < KT; v += 2) for (int u = 1; u < KL; u += 2) {
            const float p = GL / 2.f + ((u + 0.5f) * 2 - GL / 2.f) * r + x - 0.5f, q = GT / 2.f + ((v + 0.5f) * 2 - GT / 2.f) * r + y - 0.5f;
            if (p < 0 || q < 0 || p > GL - 1.01f || q > GT - 1.01f) continue;
            const int i = (int) p, j = (int) q;
            const float c = p - i, d = q - j;
            const uint8_t* o = g.abu.data() + j * GL + i;
            const float s = (o[0] * (1 - c) + o[1] * c) * (1 - d) + (o[GL] * (1 - c) + o[GL + 1] * c) * d, t = halusi ? lunak[v * KL + u] : *kiniK.titik(u, v);
            n++; a += s; b += t; aa += s * s; bb += t * t; ab += s * t;
        }
        if (n < (KL / 2) * (KT / 2) * 0.7f) return -1;
        const float va = aa - a * a / n, vb = bb - b * b / n;
        return va < 40 * n || vb < 40 * n ? -1 : (ab - a * b / n) / sqrtf(va * vb); // tanpa pola tidak ada yang bisa dibandingkan
    }

    // Makin kecil potongan ingatannya, makin sedikit yang bisa dibandingkan, dan objek yang bergerak memenuhi gambarnya
    float batasMirip(const Ingatan& g) const { return 0.72f + 0.18f * halus(0.3f, 0.75f, g.zoom / zoom); }

    float cariIngatan(const Ingatan& g, float& x, float& y, float jauh, float langkah) const {
        float m = miripIngatan(g, x, y);
        for (float d = langkah; jauh > 0; ) {
            const float x0 = x, y0 = y;
            for (float b = -jauh; b <= jauh; b += d) for (float a = -jauh; a <= jauh; a += d) {
                const float n = miripIngatan(g, x0 + a, y0 + b);
                if (n > m) { m = n; x = x0 + a; y = y0 + b; }
            }
            if (d <= 0.5f) break;
            jauh = d; d *= 0.5f;
        }
        return m;
    }

    /**
     * Angka peta hanya berarti di dalam petanya sendiri: benda terdekat selalu 1. Kipas yang terdekat di 3x hanyalah sebagian tembok di 1x.
     * Jadi saat petanya berganti, bidang fokusnya dipindahkan ke angka objek yang sama di peta baru. Kalau tidak, objeknya sendiri ikut
     * kabur sampai fokusnya selesai mencari lagi. [dulu] = peta sebelum berganti.
     */
    void jangkar(const std::vector<float>& dulu, const std::vector<float>& duluAsing) {
        double a = 0, b = 0;
        int n = 0;
        const bool dipegang = !dipilih && !orangDipilih && pegangan.lama >= PASTI_BENDA;
        const float r = pegangan.r * 0.7f;
        for (int y = 0; y < T; y += 2) for (int x = 0; x < L; x += 2) {
            const int i = y * L + x;
            if (duluAsing[i] > 0 || (dipegang ? (x - pegangan.x) * (x - pegangan.x) + (y - pegangan.y) * (y - pegangan.y) > r * r : utuh[i] < 0.5f || fabsf(dulu[i] - dalam) > 0.2f)) continue;
            a += dulu[i]; b += sasaran[i]; n++;
        }
        const float geser = n < (dipegang ? 6 : 24) ? 0.f : float((b - a) / n);
        dalam += geser; dalamHalus += geser;
        // Yang tampil tidak berubah saat itu juga, lalu mendekati peta barunya perlahan. Tebakan yang sedang tampil ikut dibawa.
        for (int i = 0; i < N; i++) peta[i] += geser - tebakan(duluAsing[i]) * std::max(0.f, peta[i] - terjauh);
        gantiPeta = 0.45f;
    }

    /** Bagian yang belum pernah dilihat model dan jauh dari yang sudah hampir pasti latar, jadi dianggap sejauh yang terjauh. */
    static float tebakan(float jauhnya) { return jauhnya > ASING_DEKAT ? halus(ASING_DEKAT, ASING_JAUH, jauhnya) : 0.f; }
    float gantiPeta = 0;                         // sisa waktu (detik) peralihan ke peta yang skalanya berbeda

    /** Selama zoomnya bergerak menjauh dari tempat petanya dibuat, ambil dari ingatan. */
    void pakaiIngatan(float dt) {
        jam += dt;
        diam = fabsf(logf(zoom / zoomLalu)) < 0.002f ? diam + dt : 0;
        zoomLalu = zoom;
        zoomTepi = std::max(zoomTepi, zoom);
        if (!adaPeta) return;
        bool baruPulih = false;
        lunakkan();
        if (pulih < 0) {
            const float beda = logf(zoom / zoomPeta);
            const bool melebar = logf(zoom / zoomTepi) < -0.08f && bagianAsing > 0.05f, sampai = beda > 0.25f && diam > 0;
            if (!melebar && !sampai) { cobaKe = 0; return; }
            if (cobaKe++ % 2) return; // gagal: bukan pemandangan yang sama; cukup dicoba sesekali
            for (int i = 0; i < NINGAT; i++) { // yang paling lebar berlaku sampai zoomnya selesai
                const Ingatan& g = ingatan[i];
                const float r = g.zoom > 0 ? logf(g.zoom / zoom) : 9;
                if (jam - g.saat > LAMA_INGAT || r > 0.03f || (sampai && r < -0.05f) || (pulih >= 0 && g.zoom > ingatan[pulih].zoom)) continue;
                float x = 0, y = 0;
                if (cariIngatan(g, x, y, 14, 2) > batasMirip(g)) { pulih = i; ix = x; iy = y; }
            }
            if (pulih < 0) return;
            baruPulih = true;
        } else if (jam - ingatan[pulih].saat > LAMA_INGAT || logf(ingatan[pulih].zoom / zoom) > 0.03f || cariIngatan(ingatan[pulih], ix, iy, 1, 0.5f) < batasMirip(ingatan[pulih]) - 0.05f) { pulih = -1; return; }
        const Ingatan& g = ingatan[pulih];
        const float r = g.zoom / zoom;
        if (baruPulih) { sem = sasaran; lamaAsing = asing; }
        int n = 0;
        for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) {
            const float u = L / 2.f + (x + 0.5f - L / 2.f) * r + ix * 2 - 0.5f, v = T / 2.f + (y + 0.5f - T / 2.f) * r + iy * 2 - 0.5f;
            sasaran[i] = ambil(g.peta.data(), u, v);
            asing[i] = (std::max({-0.5f - u, u - (L - 0.5f), 0.f}) + std::max({-0.5f - v, v - (T - 0.5f), 0.f})) / r;
            n += asing[i] > 0;
        }
        if (baruPulih) jangkar(sem, lamaAsing);
        bagianAsing = float(n) / N;
        zoomPeta = g.zoom;
        zoomTepi = zoom;
        if (diam > 0.1f) pulih = -1; // sampai; selanjutnya digeser mengikuti gerakannya seperti biasa
    }

    void geser(std::vector<float>& m) {
        for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) sem[i] = ambil(m.data(), x + px[i], y + py[i]);
        std::swap(m, sem);
    }

    // Letak titik tegak-HP (x, y) pada gambar yang sudah diputar tegak untuk model, 0..1
    static void putar(float x, float y, int sudut, float& u, float& v) {
        switch (sudut) {
            case 90: u = 1 - y; v = x; break;
            case 180: u = 1 - x; v = 1 - y; break;
            case 270: u = y; v = 1 - x; break;
            default: u = x; v = y;
        }
    }

    void mulaiKedalaman() {
        std::fill(gx.begin(), gx.end(), 0.f);
        std::fill(gy.begin(), gy.end(), 0.f);
        std::fill(sejakMinta.begin(), sejakMinta.end(), 0);
        menunggu = true;
        putusSejakMinta = false;
        zoomMinta = zoom;
    }

    /**
     * Rentang peta mentah: yang terjauh dari seluruh gambar, yang terdekat hanya dari sekitar tengah. Model membagi rentangnya sampai
     * benda paling dekat. Kalau itu ujung meja di tepi bawah, objek yang difokuskan dan tembok di belakangnya berhimpitan, lalu seluruh
     * gambar dianggap satu benda dan blurnya hilang. Benda kecil tepat di tengah dicari dengan jendela yang lebih sempit.
     */
    static void rentang(const std::vector<float>& d, float& bawah, float& atas) {
        static thread_local std::vector<float> c;
        c.clear();
        for (int i = 0; i < N; i += 13) c.push_back(d[i]);
        const size_t a = c.size() * 2 / 100;
        std::nth_element(c.begin(), c.begin() + a, c.end()); bawah = c[a];
        atas = std::max(terdekat(d, 0.32f, 0.24f, 13, 0.05f), terdekat(d, 0.2f, 0.13f, 5, 0.04f));
    }

    /** Nilai yang hanya dilewati [bagian] isi jendela lonceng di sekitar tengah. */
    static float terdekat(const std::vector<float>& d, float lebar, float tinggi, int langkah, float bagian) {
        static thread_local std::vector<std::pair<float, float>> t;
        t.clear();
        float semua = 0, s = 0;
        for (int i = 0; i < N; i += langkah) {
            const float u = (i % L - L / 2.f) / (L * lebar), v = (i / L - T * 0.48f) / (T * tinggi), q = u * u + v * v;
            if (q < 4) { t.push_back({d[i], expf(-q)}); semua += t.back().second; }
        }
        std::sort(t.begin(), t.end());
        size_t k = t.size() - 1;
        while (k > 0 && (s += t[k].second) < semua * bagian) k--;
        return t[k].first;
    }

    // Sesekali model kedalaman tidak melihat benda yang sedang difokuskan, misalnya saat gambarnya goyang: bendanya tiba-tiba sejauh
    // tembok di belakangnya, lalu 0,6 detik kemudian kembali. Benda sungguhan tidak begitu, dan peta lama sudah mengikuti gerakannya.
    bool objekHilang(const std::vector<float>& baru) const {
        float dulu = 0, kini = 0, dulu0 = 0, kini0 = 0;
        int n = 0, n0 = 0;
        for (int y = 0; y < T; y += 2) for (int x = 0; x < L; x += 2) {
            const int i = y * L + x;
            const float u = (x - L / 2.f) / (L * 0.45f), v = (y - T * 0.48f) / (T * 0.3f);
            if (u * u + v * v > 1 || asing[i] > 0) continue; // yang hanya tebakan tidak bisa dibandingkan
            if (utuh[i] > 0.5f && fabsf(sasaran[i] - dalam) < 0.2f) { dulu += sasaran[i]; kini += baru[i]; n++; }
            else if (sasaran[i] < dalam - 0.2f) { dulu0 += sasaran[i]; kini0 += baru[i]; n0++; }
        }
        if (n < 24 || n0 < 60) return false;
        const float beda = dulu / n - dulu0 / n0;
        return beda > 0.25f && kini / n - kini0 / n0 < beda * 0.4f;
    }

    void terimaKedalaman(const float* d, int w, int h, int sudut) {
        if (!menunggu) return;
        menunggu = false;
        if (putusSejakMinta && adaPeta) return; // hasilnya untuk pemandangan yang sudah tidak bisa dilacak lagi
        if (adaPeta && zoom < zoomMinta * 0.8f && zoomPeta < zoomMinta * 0.8f) return; // hanya mengenal tengahnya, sedangkan ingatannya mengenal semuanya
        std::vector<float>& baru = sem;
        for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) {
            float u, v;
            putar((x + gx[i] + 0.5f) / L, (y + gy[i] + 0.5f) / T, sudut, u, v);
            baru[i] = ambil(d, u * w - 0.5f, v * h - 0.5f, w, h);
        }
        cariIsian(sejakMinta, baru);
        isi(baru);
        float bawah, atas;
        rentang(baru, bawah, atas);
        float lebar = std::max({atas - bawah, 0.6f * atas, 1e-3f});
        for (float& b : baru) { b = (b - atas) / lebar; b = jepit(1 + b * (b > 0 ? 0.4f : 1.f), -0.2f, 1.3f); } // yang lebih dekat lagi cukup diketahui urutannya
        if (adaPeta && putus < 0.3f && objekHilang(baru) && (ditahan == 0 || lamaDitahan < TAHAN_PETA)) { if (!ditahan++) lamaDitahan = 0; return; }
        ditahan = 0;
        const bool lamaTebakan = bagianAsing > 0.5f;
        std::swap(lamaAsing, asing);
        bagianAsing = 0;
        for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) {
            const float u = x + gx[i], v = y + gy[i];
            asing[i] = std::max({-0.5f - u, u - (L - 0.5f), 0.f}) + std::max({-0.5f - v, v - (T - 0.5f), 0.f});
            bagianAsing += (asing[i] > 0) / float(N);
        }
        if (!putusSejakMinta) putus = 0;
        zoomPeta = zoomMinta;
        zoomTepi = std::max(zoomMinta, zoom);
        pulih = -1;
        if (!adaPeta) { peta = baru; sasaran = baru; adaPeta = true; ingatPeta(); return; }

        // Samakan skala dengan peta sebelumnya supaya blur tidak berdenyut. Yang di sana hanya tebakan tidak ikut dibandingkan.
        if (lamaTebakan) { std::swap(sasaran, sem); jangkar(sem, lamaAsing); ingatPeta(); return; }
        double sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0;
        int n = 0;
        for (int i = 0; i < N; i += 7) if (lamaAsing[i] <= 0) { n++; double a = baru[i], b = sasaran[i]; sx += a; sy += b; sxx += a * a; sxy += a * b; syy += b * b; }
        double vx = sxx - sx * sx / n, vy = syy - sy * sy / n, c = sxy - sx * sy / n;
        double cocok = vx > 1e-6 && vy > 1e-6 && c > 0 ? c * c / (vx * vy) : 0;
        if (cocok < 0.5) { std::swap(sasaran, sem); jangkar(sem, lamaAsing); ingatPeta(); return; } // pemandangan berganti
        float s = (float) std::min(1.33, std::max(0.75, c / vx)), t = float((sy - s * sx) / n);
        // Sebagian kembali ke skala asli agar penyelarasan tidak hanyut dalam jangka panjang
        // Bagian objek yang tembus pandang atau licin kadang terlihat sejauh latarnya di satu peta, lalu kembali di peta berikutnya, dan
        // ujungnya kabur-tajam bergantian. Selama objeknya diam, bagian itu baru dilepas bila peta berikutnya berkata sama.
        raguTitik.resize(N, 0);
        const bool diam = putus < 0.3f && fabsf(logf(zoomMinta / zoom)) < 0.02f;
        for (int i = 0; i < N; i++) {
            const float b = (baru[i] * s + t) * 0.88f + baru[i] * 0.12f;
            const bool lepas = diam && utuh[i] > 0.5f && fabsf(sasaran[i] - dalam) < 0.25f && b < sasaran[i] - 0.18f && fabsf(gx[i]) + fabsf(gy[i]) < 4;
            if (lepas && !raguTitik[i]) raguTitik[i] = 1; else { raguTitik[i] = 0; sasaran[i] = b; }
        }
        ingatPeta();
    }

    // ---- Fokus ----

    void pilih(float x, float y) {
        fx = x * L; fy = y * T;
        dipilih = true;
        nomorObjek++;
        orangDipilih = adaOrang && sungguhan && percaya > 0.35f && ambil(orang.data(), fx, fy) > 0.45f;
        hilang = 0;
        float a[121];
        int n = 0;
        for (int j = -5; j <= 5; j++) for (int i = -5; i <= 5; i++) a[n++] = sasaran[jepit((int) fy + j, 0, T - 1) * L + jepit((int) fx + i, 0, L - 1)];
        std::nth_element(a, a + 60, a + 121);
        if (adaPeta) dalam = a[60];
    }

    void lacak() {
        int i = jepit((int) fy, 0, T - 1) * L + jepit((int) fx, 0, L - 1);
        fx = jepit(fx - px[i], 0.f, L - 1.f);
        fy = jepit(fy - py[i], 0.f, T - 1.f);
        // Rapatkan ke permukaan berkedalaman sama di sekitarnya, supaya titik tidak lepas dari objek
        float n = 0, sx = 0, sy = 0, sd = 0;
        const int r = 14;
        for (int y = std::max(0, (int) fy - r); y <= std::min(T - 1, (int) fy + r); y += 2)
            for (int x = std::max(0, (int) fx - r); x <= std::min(L - 1, (int) fx + r); x += 2) {
                float d = sasaran[y * L + x], w = 1 - fabsf(d - dalam) / 0.13f;
                if (w > 0) { n += w; sx += w * x; sy += w * y; sd += w * d; }
            }
        if (n > 12) {
            dalam += (sd / n - dalam) * 0.5f;
            fx += (sx / n - fx) * 0.08f;
            fy += (sy / n - fy) * 0.08f;
            hilang = 0;
        } else if (++hilang > 25) dipilih = false; // objeknya keluar dari gambar
    }

    // Tanpa pilihan: orang lebih dulu, lalu benda atau hewan terdekat di sekitar tengah gambar.
    void cariSendiri() {
        float h[128] = {0}, jumlah = 0, sx = 0, sy = 0;
        auto kotak = [](float d) { return jepit(int(d * 80 + 20), 0, 127); };
        orangDipilih = adaOrang && sungguhan && luas > (orangDipilih ? 0.008f : 0.016f) && percaya > (orangDipilih ? 0.3f : 0.42f);
        if (orangDipilih) {
            for (int y = 0; y < T; y += 3) for (int x = 0; x < L; x += 3) if (orang[y * L + x] > 0.6f) { h[kotak(sasaran[y * L + x])]++; jumlah++; sx += x; sy += y; }
            if (jumlah > 0) {
                float s = 0; int k = 0;
                while (k < 127 && s + h[k] < jumlah / 2) s += h[k++];
                dalam += ((k - 19.5f) / 80 - dalam) * 0.3f;
                fx = sx / jumlah; fy = sy / jumlah;
            }
            return;
        }
        if (bagianAsing > 0.7f) return; // fokusnya jangan berpindah karena tebakan; hasil yang baru segera datang
        // Benda kecil di depan tembok: jarak di sekitar titik tengah terbagi dua kelompok. Kalau yang dekat cukup luas dan jelas
        // terpisah, itulah bendanya.
        float t[128] = {0}, semua = 0, isi = 0;
        for (int y = 0; y < T; y += 3) for (int x = 0; x < L; x += 3) {
            float u = (x - L / 2.f) / (L * 0.32f), v = (y - T * 0.48f) / (T * 0.24f), w = expf(-(u * u + v * v));
            const int q = kotak(sasaran[y * L + x]);
            h[q] += w; jumlah += w;
            u *= 1.6f; v *= 1.85f; w = expf(-(u * u + v * v));
            t[q] += w; semua += w; isi += w * q;
        }
        float terbaik = 0, dekat = 0, jarak = 0;
        int batas = 0;
        for (int q = 127; q > 0; q--) {
            sx += t[q]; sy += t[q] * q;
            if (sx < 1e-3f || semua - sx < 1e-3f) continue;
            const float beda = sy / sx - (isi - sy) / (semua - sx), nilai = sx * (semua - sx) * beda * beda;
            if (nilai > terbaik) { terbaik = nilai; dekat = sx; jarak = beda / 80; batas = q; }
        }
        const bool terpisah = dekat > semua * 0.1f && jarak > 0.12f;
        const float* dari = terpisah ? t : h;
        const float sampai = terpisah ? dekat * 0.5f : jumlah * 0.3f;
        float s = 0; int k = 127;
        while (k > 0 && s + dari[k] < sampai) s += dari[k--];
        dalam += (pegang(terpisah, (batas - 20.f) / 80, (k - 19.5f) / 80) - dalam) * 0.12f;
        fx = L / 2.f; fy = T * 0.48f;
    }

    /**
     * Jarak yang difokuskan bila yang terpilih pada bingkai ini berjarak [baru], lihat [Pegangan]. [terpisah] = pilihannya sebuah benda
     * yang jelas lebih dekat daripada sekitarnya, yaitu yang jaraknya mulai dari [batas].
     */
    float pegang(bool terpisah, float batas, float baru) {
        Pegangan& p = pegangan;
        if (p.lama > 0) { // ikuti gerakan gambarnya
            const int i = jepit((int) p.y, 0, T - 1) * L + jepit((int) p.x, 0, L - 1);
            p.x -= px[i]; p.y -= py[i]; p.r = jepit(p.r * membesar, 4.f, 60.f);
        }
        float cx = 0, cy = 0, cr = 0;
        if (terpisah) {
            float n = 0, sx = 0, sy = 0, ss = 0;
            for (int y = 0; y < T; y += 3) for (int x = 0; x < L; x += 3) {
                const float a = (x - L / 2.f) / (L * 0.2f), b = (y - T * 0.48f) / (T * 0.13f), q = a * a + b * b;
                if (q > 4 || sasaran[y * L + x] < batas) continue;
                const float w = expf(-q); n += w; sx += w * x; sy += w * y; ss += w * (x * x + y * y);
            }
            if (n > 1) { cx = sx / n; cy = sy / n; cr = jepit(sqrtf(std::max(0.f, 2 * (ss / n - cx * cx - cy * cy))), 4.f, 60.f); } else terpisah = false;
        }
        const bool lama = p.lama >= PASTI_BENDA;
        float di = 0;
        const bool ada = lama && putus < 0.3f && jarakDi(p.x, p.y, p.r, di) && powf((p.x - L / 2.f) / (L * 0.3f), 2) + powf((p.y - T * 0.48f) / (T * 0.2f), 2) < 1;
        // Benda yang sama: tempatnya sama, dan tempat itu memang sejauh yang terpilih. Lantai dan gorden di kanan-kirinya juga berpusat di sana
        const bool sama = terpisah && (!lama || (hypotf(cx - p.x, cy - p.y) < std::max(10.f, p.r) && ada && fabsf(di - baru) < 0.15f));
        if (lama && !sama) {
            if (ada && (p.lain += sela) < GANTI_BENDA) return di;
            p = Pegangan();
            return baru;
        }
        float tengah = 0;
        if (!sama || !jarakDi(cx, cy, cr, tengah) || tengah < batas - 0.05f) { if (!lama) p.lama = 0; return baru; }
        if (p.lama <= 0) { p.x = cx; p.y = cy; p.r = cr; }
        else { p.x += (cx - p.x) * 0.1f; p.y += (cy - p.y) * 0.1f; p.r += (cr - p.r) * 0.1f; }
        p.lama = std::min(p.lama + sela, 2.f);
        p.lain = std::max(0.f, p.lain - 2 * sela);
        return baru;
    }

    /** Jarak benda berjari-jari [r] di (x, y) menurut peta sekarang; false bila tempat itu baru tebakan. */
    bool jarakDi(float x, float y, float r, float& d) const {
        static thread_local std::vector<float> c;
        c.clear();
        r *= 0.7f;
        for (int b = std::max(0, int(y - r)); b <= std::min(T - 1, int(y + r)); b += 2) for (int a = std::max(0, int(x - r)); a <= std::min(L - 1, int(x + r)); a += 2)
            if ((a - x) * (a - x) + (b - y) * (b - y) <= r * r && asing[b * L + a] <= 0) c.push_back(sasaran[b * L + a]);
        if (c.size() < 4) return false;
        std::nth_element(c.begin(), c.begin() + c.size() * 6 / 10, c.end());
        d = c[c.size() * 6 / 10];
        return true;
    }

    // Pengenal orang kadang mengira kipas atau motor sebagai orang. Topengnya lalu bolong-bolong dan berubah tiap saat, sehingga
    // sebagian bendanya ikut kabur dan fokusnya berpindah-pindah. Bedanya jelas: topeng orang sungguhan hampir seluruhnya pasti
    // (yang bimbang 2-38% luasnya), sedangkan pada benda 40-200%. Yang tidak lolos dinilai dari jaraknya saja, seperti benda lain.
    // Mikrofon berbusa yang diperbesar juga tampak seperti kepala dan bahu, tetapi hanya sebentar. Karena itu harus pasti selama
    // ORANG_PASTI detik dulu. Sementara itu fokusnya mengikuti jarak, dan pada orang hasilnya hampir sama.
    void nilaiKepastian(int pasti, int bimbang) {
        const float jeda = std::min(sejakTopeng, 0.5f);
        sejakTopeng = 0;
        if (pasti < N / 125) { ragu = 1; lamaPasti = 0; sungguhan = false; return; }
        const float r = std::min(2.f, float(bimbang) / pasti);
        ragu = ragu >= 1 ? r : ragu + (r - ragu) * (r > ragu ? 0.5f : 0.25f);
        if (sungguhan) { if (ragu < 0.6f) return; sungguhan = false; lamaPasti = 0; return; }
        lamaPasti = ragu < 0.4f && r < 0.6f ? lamaPasti + jeda : 0;
        sungguhan = lamaPasti >= ORANG_PASTI;
    }

    // Topeng orang kadang menempel pada wajah hewan atau boneka. Tepi orang sungguhan hampir selalu
    // bertepatan dengan loncatan kedalaman; kalau tidak, topengnya diabaikan.
    void nilaiTopeng() {
        int tepi = 0, cocok = 0;
        const int r = 7;
        for (int y = r; y < T - r; y += 2) for (int x = r; x < L - r; x += 2) {
            for (int a = 0; a < 2; a++) {
                int i = y * L + x, g = a ? r * L : r;
                float p = orang[i - g], q = orang[i + g];
                if ((p > 0.6f) == (q > 0.6f) || std::min(p, q) > 0.35f) continue;
                // hanya di tengah peralihan, supaya satu tepi tidak dihitung berkali-kali
                if ((orang[i - (a ? L : 1)] > 0.5f) == (orang[i + (a ? L : 1)] > 0.5f)) continue;
                tepi++;
                cocok += (p > q ? 1 : -1) * (sasaran[i - g] - sasaran[i + g]) > 0.07f;
            }
        }
        float n = tepi < 12 ? 1.f : float(cocok) / tepi;
        percaya += (n - percaya) * 0.12f;
    }

    // Satu objek harus tajam seutuhnya walau bagian-bagiannya tidak sama dekat, misalnya hidung dan
    // telinga kucing. Dari titik fokus, daerahnya diperluas selama kedalaman berubah perlahan.
    void cariUtuh() {
        static thread_local float d[GL * GT];
        static thread_local uint8_t masuk[GL * GT];
        static thread_local int antre[GL * GT];
        for (int y = 0; y < GT; y++) for (int x = 0; x < GL; x++) {
            const float* p = sasaran.data() + y * 2 * L + x * 2;
            d[y * GL + x] = (p[0] + p[1] + p[L] + p[L + 1]) * 0.25f;
        }
        memset(masuk, 0, sizeof masuk);
        int n = 0;
        float cx = fx / 2, cy = fy / 2, r = dipilih ? 6 : 18;
        for (int y = std::max(0, int(cy - r)); y <= std::min(GT - 1, int(cy + r)); y++) for (int x = std::max(0, int(cx - r)); x <= std::min(GL - 1, int(cx + r)); x++)
            if (fabsf(d[y * GL + x] - dalam) < 0.06f) { masuk[y * GL + x] = 1; antre[n++] = y * GL + x; }
        // Mula-mula sejauh JAUH_BENDA ke belakang, lalu diteruskan lebih jauh. Yang belakangan itu ekornya: ujung kaki yang menjulur
        // memang bagian bendanya, tetapi lemari yang tersambung lewat gagang mikrofon bukan. Bedanya, ekor jauh lebih kecil daripada bendanya.
        int inti = 0;
        for (int lapis = 1; lapis <= 2; lapis++) {
            const float jauh = lapis == 1 ? JAUH_BENDA : JAUH_EKOR;
            for (int k = 0; k < n; k++) {
                int i = antre[k], x = i % GL, y = i / GL;
                auto coba = [&](int j) {
                    if (masuk[j]) return;
                    float batas = utuh[(j / GL) * 2 * L + (j % GL) * 2] > 0.5f ? 0.034f : 0.022f;
                    if (fabsf(d[j] - d[i]) < batas && d[j] - dalam < 0.55f && dalam - d[j] < jauh) { masuk[j] = lapis; antre[n++] = j; }
                };
                if (x > 0) coba(i - 1);
                if (x < GL - 1) coba(i + 1);
                if (y > 0) coba(i - GL);
                if (y < GT - 1) coba(i + GL);
            }
            if (lapis == 1) inti = n;
        }
        ekor += (1 - halus(0.3f, 0.6f, float(n - inti) / std::max(1, inti)) - ekor) * std::min(1.f, sela / 0.3f);
        for (int y = 0; y < T; y++) for (int x = 0; x < L; x++) {
            float& u = utuh[y * L + x];
            const int m = masuk[(y / 2) * GL + x / 2];
            const float ke = m == 1 ? 1 : m ? ekor : 0;
            u += (ke - u) * (ke > u ? 0.3f : 0.07f); // satu hasil yang keliru tidak langsung mengaburkan sebagian objek
        }
    }
    float ekor = 1;                              // seberapa banyak ekor bendanya ikut dianggap bendanya
    void nilaiLatar(float laju) {
        float semua = 0, n = 0, s = 0;
        for (int y = 0; y < T; y += 3) for (int x = 0; x < L; x += 3) {
            const int i = y * L + x;
            const float u = (x - L / 2.f) / (L * 0.45f), v = (y - T * 0.48f) / (T * 0.4f), w = expf(-(u * u + v * v));
            semua += w;
            const float beda = dalam - sasaran[i];
            if (beda > 0.06f && utuh[i] < 0.5f && !(orangDipilih && orang[i] > 0.5f)) { n += w; s += w * beda; }
        }
        latar += ((n > semua * 0.15f ? std::min(LATAR_JAUH, s / n) : LATAR_JAUH) - latar) * laju;
    }

    // Fokus lensanya sendiri tidak tahu objek mana yang dipilih. Pada mikrofon hitam di depan lemari ia kadang memilih lemarinya, dan
    // buram seperti itu tidak bisa dibetulkan sesudahnya. Karena itu ia diberi satu petak milik objeknya yang polanya paling jelas.
    //
    // Telefoto punya petaknya sendiri, dan selalu dicari di dalam pandangan telefoto walau yang tampil masih 1x. Dulu petaknya sama dengan
    // milik lensa utama; yang paling jelas polanya di 1x sering berada di luar pandangan telefoto, sehingga telefoto berfokus ke pojok
    // gambarnya, lalu mencari lagi tiga kali sesudah tampil.
    struct Bidik { float x = 0.5f, y = 0.48f; int ganti = 0; }; // ganti = sudah berapa bingkai ada tempat yang jelas lebih baik
    Bidik bidik, bidikTele;
    float zoomTele = 0;                          // zoom terlebar telefoto; 0 = tidak ada telefoto
    std::vector<int> jPola = std::vector<int>((GL + 1) * (GT + 1)), jMilik = jPola; // jumlah dari sudut kiri atas

    void siapkanBidik() {
        for (int y = 0; y < GT; y++) {
            const int y1 = std::min(y + 1, GT - 1);
            const uint8_t *p = kini.titik(0, y), *q = kini.titik(0, y1);
            int e = 0, n = 0;
            int *a = &jPola[(y + 1) * (GL + 1) + 1], *b = &jMilik[(y + 1) * (GL + 1) + 1];
            for (int x = 0; x < GL; x++) {
                const int i = y * 2 * L + x * 2;
                if (orangDipilih ? orang[i] > 0.6f : utuh[i] > 0.5f && fabsf(sasaran[i] - dalam) < 0.15f) {
                    n++;
                    e += std::max(0, abs(int(p[std::min(x + 1, GL - 1)]) - int(p[x])) + abs(int(q[x]) - int(p[x])) - 5);
                }
                a[x] = a[x - GL - 1] + e;
                b[x] = b[x - GL - 1] + n;
            }
        }
    }
    static int petak(const std::vector<int>& j, int x, int y, int s) {
        const int *a = &j[y * (GL + 1) + x], *b = a + s * (GL + 1);
        return b[s] - b[0] - a[s] + a[0];
    }
    // [bagian] = bagian gambar ini yang masuk pandangan lensanya, di tengah. [pusat] = seberapa kuat tempat di dekat titik fokus diutamakan.
    void cariBidik(Bidik& t, float bagian, float pusat) {
        // Ikut objeknya dulu, juga selagi zoomnya bergerak
        const int s0 = jepit(int(t.y * T), 0, T - 1) * L + jepit(int(t.x * L), 0, L - 1);
        t.x = jepit(t.x - px[s0] / L, 0.05f, 0.95f);
        t.y = jepit(t.y - py[s0] / T, 0.05f, 0.95f);
        const int S = std::max(6, (int) lroundf(18 * bagian)), langkah = S / 3;
        const float lebar = GL * bagian, tinggi = GT * bagian;
        const int x0 = (int) ceilf((GL - lebar) / 2), y0 = (int) ceilf((GT - tinggi) / 2), x1 = GL - x0 - S, y1 = GT - y0 - S;
        float cx = fx / 2, cy = fy / 2;
        if (fabsf(cx - GL / 2.f) > lebar * 0.4f || fabsf(cy - GT / 2.f) > tinggi * 0.4f) { cx = GL / 2.f; cy = GT * (0.5f - 0.02f * bagian); }
        const float luas = S * S;
        auto nilai = [&](int x, int y) {
            const float m = petak(jMilik, x, y, S) / luas;
            if (m < 0.85f) return 0.f; // latar yang ikut masuk justru lebih berpola
            const float u = (x + S / 2.f - cx) / lebar, v = (y + S / 2.f - cy) / tinggi;
            return (petak(jPola, x, y, S) + 20 * luas / 324) * m * expf(-(u * u + v * v) * pusat);
        };
        const int ka = (int) lroundf(t.x * GL - S / 2.f), kb = (int) lroundf(t.y * GT - S / 2.f);
        const bool masuk = ka >= x0 - 1 && ka <= x1 + 1 && kb >= y0 - 1 && kb <= y1 + 1;
        const int a0 = jepit(ka, 0, GL - S), b0 = jepit(kb, 0, GT - S);
        float terbaik = masuk ? nilai(a0, b0) * 3 : 0; // yang lama dipertahankan kecuali yang baru jelas lebih baik, supaya lensanya tidak mencari terus
        const bool tetap = terbaik > 0;
        int pa = -1, pb = -1;
        for (int y = y0; y <= y1; y += langkah) for (int x = x0; x <= x1; x += langkah) { const float n = nilai(x, y); if (n > terbaik) { terbaik = n; pa = x; pb = y; } }
        // Lensanya mencari lagi setiap kali petaknya pindah, jadi jangan pindah karena satu dua bingkai yang meragukan
        if (tetap && pa < 0) { t.ganti = 0; return; }
        if (++t.ganti < 10) return;
        t.ganti = 0;
        t.x = pa >= 0 ? (pa + S / 2.f) / GL : cx / GL;
        t.y = pa >= 0 ? (pb + S / 2.f) / GT : cy / GT;
    }

    // ---- Satu bingkai ----

    // keluar: dua kanal per titik. [0] jarak dari bidang fokus: 128 tajam, 0 jauh di belakang, 255 jauh di depan.
    // [1] orang yang sedang difokuskan.
    void bingkai(const uint8_t* rgba, const float* topeng, int sisi, int sudut, float dt, uint8_t* keluar) {
        abuAbu(rgba);
        sejakTopeng += dt;
        sela = dt; membesar = 1;
        lamaDitahan += dt;
        if (adaLalu) {
            membesar = zoomLalu > 0 ? jepit(zoom / zoomLalu, 0.4f, 2.5f) : 1;
            const bool berzoom = fabsf(logf(membesar)) > 0.015f;
            tampak = 1;
            if (berzoom) samakanBesar(membesar);
            hitungAlir();
            if (berzoom) kembalikanBesar(membesar);
            if (adaPeta) { geser(sasaran); saringTerbuka(); }
            if (menunggu) {
                for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) {
                    hx[i] = px[i] + ambil(gx.data(), x + px[i], y + py[i]);
                    hy[i] = py[i] + ambil(gy.data(), x + px[i], y + py[i]);
                    int a = jepit((int) lroundf(x + px[i]), 0, L - 1), b = jepit((int) lroundf(y + py[i]), 0, T - 1);
                    tampung[i] = terbuka[i] | sejakMinta[b * L + a];
                }
                std::swap(sejakMinta, tampung);
                std::swap(gx, hx);
                std::swap(gy, hy);
            }
            if (adaPeta) {
                hitungAsing();
                geser(peta); geser(utuh);
                cariIsian(terbuka, sasaran);
                isi(peta); isi(sasaran); isi(utuh);
            }
            if (adaOrang) geser(orang);
        } else { std::fill(px.begin(), px.end(), 0.f); std::fill(py.begin(), py.end(), 0.f); }
        adaLalu = true;
        pakaiIngatan(dt);

        if (topeng) {
            float ada = 0;
            int pasti = 0, bimbang = 0;
            for (int y = 0, i = 0; y < T; y++) for (int x = 0; x < L; x++, i++) {
                float u, v;
                putar((x + 0.5f) / L, (y + 0.5f) / T, sudut, u, v);
                float m = jepit(ambil(topeng, u * sisi - 0.5f, v * sisi - 0.5f, sisi, sisi), 0.f, 1.f);
                orang[i] = adaOrang ? orang[i] * 0.4f + m * 0.6f : m; // meredam kedip tanpa meninggalkan bayangan
                ada += orang[i] > 0.5f;
                pasti += m > 0.5f;
                bimbang += m > 0.15f && m < 0.85f;
            }
            nilaiKepastian(pasti, bimbang);
            adaOrang = true;
            luas = ada / N;
        }
        if (!adaPeta) { for (int i = 0; i < N; i++) { keluar[2 * i] = 128; keluar[2 * i + 1] = 0; } return; }

        // Peta tampil mendekati hasil model secara bertahap; salah tepi dibetulkan lebih cepat
        // Sesudah petanya berganti skala, seluruhnya beralih dengan laju tetap, supaya blurnya memudar dan bukan berkedip.
        const float alih = gantiPeta > dt ? dt / gantiPeta : 1.f;
        gantiPeta = std::max(0.f, gantiPeta - dt);
        // Bagian yang baru saja masih milik objeknya dilepas pelan: kalau memang keliru, kaburnya tidak muncul mendadak. Di video 7.0 bagian
        // atas kipas yang sedang menoleh menjadi kabur dalam satu bingkai, lalu tajam lagi setengah detik kemudian.
        for (int i = 0; i < N; i++) { float d = sasaran[i] - peta[i]; peta[i] += d * std::min(alih, d < -0.2f && utuh[i] > 0.5f && !terbuka[i] ? LEPAS : terbuka[i] && fabsf(d) > 0.2f ? 0.6f : 0.25f); }

        if (adaOrang && topeng) nilaiTopeng();
        if (dipilih) lacak();
        if (!dipilih) cariSendiri();
        if (dipilih || orangDipilih) pegangan = Pegangan(); // yang lama sudah tidak diikuti lagi
        const bool erat = !dipilih && !orangDipilih && pegangan.lama >= PASTI_BENDA;
        if (erat && !dipegangErat) nomorObjek++;
        dipegangErat = erat;
        cariUtuh();
        siapkanBidik();
        cariBidik(bidik, 1, 9);
        if (zoomTele > 0) cariBidik(bidikTele, jepit(zoom / zoomTele, 0.15f, 1.f), 16); else bidikTele = bidik;
        auto e = [&](float tau) { return 1 - expf(-dt / tau); };
        dalamHalus += (dalam - dalamHalus) * e(0.14f);
        sendiriHalus += ((dipilih || orangDipilih ? 0.f : 1.f) - sendiriHalus) * e(0.14f);
        bobotOrang += ((orangDipilih && adaOrang && sungguhan && percaya > 0.3f ? 1.f : 0.f) - bobotOrang) * e(0.14f);
        kehadiran += (1 - kehadiran) * e(0.25f);
        putusHalus += (putus - putusHalus) * e(putus > putusHalus ? 0.03f : 0.2f);
        // Bendanya keluar dari gambar karena HP-nya diayun, dan yang tersisa semuanya latar. Dulu seluruh gambarnya lalu kabur sampai peta
        // berikutnya datang (akhir video 7.7). Tidak ada lagi yang ditonjolkan, jadi kaburnya dilepas.
        const float kosong = dipilih || orangDipilih ? 0.f : 1 - halus(0.003f, 0.012f, bagianTajam);
        kosongHalus += (kosong - kosongHalus) * e(kosong > kosongHalus ? 0.07f : 0.25f);
        const float kuat = kehadiran * (1 - putusHalus) * (1 - kosongHalus);

        // Orang punya topengnya sendiri. Benda lain hanya dikenali dari jaraknya, jadi batasnya dilonggarkan supaya badannya tetap utuh.
        // Selama fokusnya dipilih sendiri, benda yang sedikit lebih dekat hampir pasti masih benda yang sama.
        const float longgar = 0.09f + 0.06f * (1 - bobotOrang), depan = 0.25f * sendiriHalus;
        nilaiLatar(e(0.4f));
        const float longgarJauh = std::min(longgar, 0.4f * latar), kuatJauh = jepit(0.5f / std::max(0.01f, latar - longgarJauh), 2.2f, 4.f);
        int tajam = 0;
        for (int i = 0; i < N; i++) {
            const float tebak = tebakan(asing[i]);
            float s = peta[i] - dalamHalus - tebak * std::max(0.f, peta[i] - terjauh), a = (s > 0 ? longgar + depan : longgarJauh) + 0.17f * utuh[i] * (1 - tebak);
            float k = jepit(s > 0 ? std::max(0.f, s - a) * (2.2f - 1.1f * sendiriHalus) : std::min(0.f, s + a) * kuatJauh, -1.f, 1.f);
            tajam += fabsf(k) < 0.3f;
            k *= kuat;
            float m = adaOrang ? bobotOrang * halus(0.3f, 0.7f, orang[i]) : 0;
            keluar[2 * i] = (uint8_t) lroundf(128 + k * (1 - m) * 127);
            keluar[2 * i + 1] = (uint8_t) lroundf(m * 255);
        }
        bagianTajam = float(tajam) / N;
    }
    float bagianTajam = 1, kosongHalus = 0;      // berapa bagian gambarnya yang tajam, dan seberapa jauh kaburnya dilepas karena tidak ada
};

// Gambar tegak-HP L x T menjadi masukan model w x h yang sudah diputar tegak.
template <class F> void masukan(const uint8_t* rgba, int w, int h, int sudut, F tulis) {
    for (int v = 0; v < h; v++) for (int u = 0; u < w; u++) {
        float a = (u + 0.5f) / w, b = (v + 0.5f) / h, x, y;
        switch (sudut) { // kebalikan dari putar()
            case 90: x = b; y = 1 - a; break;
            case 180: x = 1 - a; y = 1 - b; break;
            case 270: x = 1 - b; y = a; break;
            default: x = a; y = b;
        }
        x = jepit(x * L - 0.5f, 0.f, L - 1.001f);
        y = jepit(y * T - 0.5f, 0.f, T - 1.001f);
        int x0 = (int) x, y0 = (int) y;
        float wx = x - x0, wy = y - y0;
        const uint8_t* p = rgba + (y0 * L + x0) * 4;
        float c[3];
        for (int k = 0; k < 3; k++) c[k] = ((p[k] * (1 - wx) + p[k + 4] * wx) * (1 - wy) + (p[k + L * 4] * (1 - wx) + p[k + L * 4 + 4] * wx) * wy) / 255.f;
        tulis(u, v, c);
    }
}

} // namespace

extern "C" {
void* fokus_buat() { return new Fokus(); }
void fokus_hapus(void* f) { delete (Fokus*) f; }
void fokus_ulang(void* f) { ((Fokus*) f)->ulang(); }
/** Zoom yang tampil pada bingkai berikutnya. */
void fokus_zoom(void* f, float z) { if (z > 0.01f) ((Fokus*) f)->zoom = z; }
/** Zoom terlebar telefoto, supaya tempat fokusnya sudah siap sebelum ia tampil. 0 = tidak ada. */
void fokus_tele(void* f, float z) { ((Fokus*) f)->zoomTele = z; }
void fokus_mulai(void* f) { ((Fokus*) f)->mulaiKedalaman(); }
void fokus_terima(void* f, const float* d, int w, int h, int sudut) { ((Fokus*) f)->terimaKedalaman(d, w, h, sudut); }
void fokus_pilih(void* f, float x, float y) { ((Fokus*) f)->pilih(x, y); }
void fokus_otomatis(void* f) { ((Fokus*) f)->dipilih = false; }
void fokus_bingkai(void* f, const uint8_t* rgba, const float* topeng, int sisi, int sudut, float dt, uint8_t* keluar) { ((Fokus*) f)->bingkai(rgba, topeng, sisi, sudut, dt, keluar); }
// {ada peta, sedang memilih, orang, x, y, tempat lensanya sebaiknya berfokus: x, y; untuk telefoto: x, y}
float fokus_percaya(void* f) { return ((Fokus*) f)->percaya; }
int fokus_sungguhan(void* f) { return ((Fokus*) f)->sungguhan; }
void fokus_keadaan(void* f, float* k) { auto* p = (Fokus*) f; k[0] = p->adaPeta; k[1] = p->dipilih; k[2] = p->orangDipilih; k[3] = p->fx / L; k[4] = p->fy / T; k[5] = p->bidik.x; k[6] = p->bidik.y; k[7] = p->bidikTele.x; k[8] = p->bidikTele.y; k[9] = p->lamaPasti; k[10] = p->adaPeta ? p->bagianAsing : 1; k[11] = p->objekKini(); }
void masukan_orang(const uint8_t* rgba, int sisi, int sudut, float* o) {
    masukan(rgba, sisi, sisi, sudut, [&](int u, int v, const float* c) { float* p = o + (v * sisi + u) * 3; p[0] = c[0]; p[1] = c[1]; p[2] = c[2]; });
}
void masukan_kedalaman(const uint8_t* rgba, int w, int h, int sudut, float* o) {
    const float rata[3] = {0.485f, 0.456f, 0.406f}, sebar[3] = {0.229f, 0.224f, 0.225f};
    masukan(rgba, w, h, sudut, [&](int u, int v, const float* c) { for (int k = 0; k < 3; k++) o[(k * h + v) * w + u] = (c[k] - rata[k]) / sebar[k]; });
}
}

#ifdef __ANDROID__
#include <jni.h>
#define FN(nama) Java_id_tjktskamuda_kamerav60pro_Inti_##nama
#define ALAMAT(tipe, b) ((tipe*) (b ? env->GetDirectBufferAddress(b) : nullptr))
extern "C" {
JNIEXPORT jlong JNICALL FN(buat)(JNIEnv*, jobject) { return (jlong) fokus_buat(); }
JNIEXPORT void JNICALL FN(hapus)(JNIEnv*, jobject, jlong f) { fokus_hapus((void*) f); }
JNIEXPORT void JNICALL FN(ulang)(JNIEnv*, jobject, jlong f) { fokus_ulang((void*) f); }
JNIEXPORT void JNICALL FN(zoom)(JNIEnv*, jobject, jlong f, jfloat z) { fokus_zoom((void*) f, z); }
JNIEXPORT void JNICALL FN(tele)(JNIEnv*, jobject, jlong f, jfloat z) { fokus_tele((void*) f, z); }
JNIEXPORT void JNICALL FN(mulaiKedalaman)(JNIEnv*, jobject, jlong f) { fokus_mulai((void*) f); }
JNIEXPORT void JNICALL FN(terimaKedalaman)(JNIEnv* env, jobject, jlong f, jobject d, jint w, jint h, jint s) { fokus_terima((void*) f, ALAMAT(float, d), w, h, s); }
JNIEXPORT void JNICALL FN(pilih)(JNIEnv*, jobject, jlong f, jfloat x, jfloat y) { fokus_pilih((void*) f, x, y); }
JNIEXPORT void JNICALL FN(otomatis)(JNIEnv*, jobject, jlong f) { fokus_otomatis((void*) f); }
JNIEXPORT void JNICALL FN(bingkai)(JNIEnv* env, jobject, jlong f, jobject rgba, jobject topeng, jint sisi, jint s, jfloat dt, jobject keluar) {
    fokus_bingkai((void*) f, ALAMAT(uint8_t, rgba), ALAMAT(float, topeng), sisi, s, dt, ALAMAT(uint8_t, keluar));
}
JNIEXPORT void JNICALL FN(keadaan)(JNIEnv* env, jobject, jlong f, jfloatArray k) { float a[12]; fokus_keadaan((void*) f, a); env->SetFloatArrayRegion(k, 0, 12, a); }
JNIEXPORT jboolean JNICALL FN(adaOrang)(JNIEnv*, jobject, jlong f) { return fokus_sungguhan((void*) f) != 0; }
JNIEXPORT void JNICALL FN(masukanOrang)(JNIEnv* env, jobject, jobject rgba, jint sisi, jint s, jobject o) { masukan_orang(ALAMAT(uint8_t, rgba), sisi, s, ALAMAT(float, o)); }
JNIEXPORT void JNICALL FN(masukanKedalaman)(JNIEnv* env, jobject, jobject rgba, jint w, jint h, jint s, jobject o) { masukan_kedalaman(ALAMAT(uint8_t, rgba), w, h, s, ALAMAT(float, o)); }
}
#endif
