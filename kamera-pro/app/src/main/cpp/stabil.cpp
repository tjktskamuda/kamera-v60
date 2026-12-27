// Inti penstabil video.
//
// Arah HP dihitung dari giroskop, lalu kamera khayal mengikuti jalur yang jauh lebih halus. Tiap bingkai
// digambar ulang seolah diambil dari kamera khayal itu. Karena rekaman boleh terlambat setengah detik,
// jalurnya sudah tahu ke mana HP akan bergerak, sehingga awal dan akhir gerakan tidak menyentak.
//
// Sumbu mengikuti HP: x ke kanan layar, y ke atas layar, z keluar dari layar. Arah pada gambar memakai
// satuan tangen: titik (x, y) berarti arah (x, y, sisi), sisi = -1 kamera belakang, +1 kamera depan
// (gambar kamera depan sudah seperti cermin, jadi x-nya tetap searah layar).
//
// Bagian ini tidak bergantung pada Android supaya bisa diuji di komputer (lihat alat/uji_stabil.py).

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <vector>

namespace {

inline float jepit(float v, float a, float b) { return v < a ? a : v > b ? b : v; }
inline float halus(float a, float b, float x) { float t = jepit((x - a) / (b - a), 0.f, 1.f); return t * t * (3 - 2 * t); }

inline double jepitD(double v, double a) { return v < -a ? -a : v > a ? a : v; }

struct V3 { double x = 0, y = 0, z = 0; };
inline V3 operator*(const V3& a, double s) { return {a.x * s, a.y * s, a.z * s}; }
inline double titik(const V3& a, const V3& b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
inline V3 silang(const V3& a, const V3& b) { return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x}; }
inline double panjang(const V3& a) { return std::sqrt(titik(a, a)); }
inline V3 satuan(const V3& a) { double p = panjang(a); return p > 1e-12 ? a * (1 / p) : V3{0, 0, 1}; }

struct Q {
    double w = 1, x = 0, y = 0, z = 0;
    Q konj() const { return {w, -x, -y, -z}; }
    Q normal() const { double p = 1 / std::sqrt(w * w + x * x + y * y + z * z); return {w * p, x * p, y * p, z * p}; }
};
inline Q operator*(const Q& a, const Q& b) {
    return {a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z, a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
            a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x, a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w};
}
inline Q dariPutaran(const V3& v) { // vektor putaran (radian) menjadi kuaternion
    double t = panjang(v);
    double s = t < 1e-9 ? 0.5 : std::sin(t / 2) / t;
    return {std::cos(t / 2), v.x * s, v.y * s, v.z * s};
}
inline V3 keputaran(Q q) {
    if (q.w < 0) q = {-q.w, -q.x, -q.y, -q.z};
    double s = std::sqrt(q.x * q.x + q.y * q.y + q.z * q.z);
    double k = s < 1e-9 ? 2 : 2 * std::atan2(s, q.w) / s;
    return {q.x * k, q.y * k, q.z * k};
}
inline V3 putar(const Q& q, const V3& v) {
    V3 u{q.x, q.y, q.z}, t = silang(u, v) * 2;
    V3 c = silang(u, t);
    return {v.x + q.w * t.x + c.x, v.y + q.w * t.y + c.y, v.z + q.w * t.z + c.z};
}
inline Q antara(const Q& a, const Q& b, double t) { return (a * dariPutaran(keputaran(a.konj() * b) * t)).normal(); }

struct M3 { float m[9]; }; // baris demi baris
inline M3 matriks(const Q& q) {
    double x = q.x, y = q.y, z = q.z, w = q.w;
    return {{float(1 - 2 * (y * y + z * z)), float(2 * (x * y - w * z)), float(2 * (x * z + w * y)),
             float(2 * (x * y + w * z)), float(1 - 2 * (x * x + z * z)), float(2 * (y * z - w * x)),
             float(2 * (x * z - w * y)), float(2 * (y * z + w * x)), float(1 - 2 * (x * x + y * y))}};
}

constexpr int BARIS = 9;                   // banyaknya matriks per bingkai untuk rana bergulir
constexpr int CL = 120, CT = 160, CN = CL * CT; // gambar kecil untuk mengukur sisa goyangan
constexpr int NTAU = 11;
constexpr float BAGIAN_SISA = 0.35f;     // bagian tepi yang boleh dipakai sisa goyangan; selebihnya untuk putaran HP
constexpr float DUGAAN = 8;               // dugaan geseran terjauh, dalam titik gambar kecil
constexpr float RAGU = 8;                 // lihat [Stabil::geseran]
constexpr double LAJU_SURUT = 12;        // lihat [surutkan]
constexpr float BAGIAN_REKAM = 0.65f;     // sama dengan BAGIAN_SISA, tetapi untuk rekaman, yang sudah tahu gerakan berikutnya
constexpr double RATA_GESER = 0.55;       // lebar loncengnya dibanding jendelanya, lihat [JejakGeser::rata]
// Bila jalur yang sangat halus tidak muat, kamera khayalnya ditarik ke jalur yang hanya kehilangan getarannya:
constexpr double DEKAT = 5;               // geseran HP: setengah jendelanya, dalam 1/30 detik
constexpr double LEBAR_DEKAT = 0.1;       // putaran HP: lebar loncengnya (detik)
constexpr double LTAU = 0.004;
constexpr double LAMPAU = 0.30;           // tanpa gerakan berikutnya: seberapa jauh rata-rata melihat ke belakang (detik)
// Layar, lihat [Stabil::ikutiLayar]. Gambarnya baru tampil lebih dari 0,1 detik sesudah dipotret, jadi gerakan HP sesudah saat itu sudah diketahui
constexpr double DEPAN_LAYAR = 0.13;      // sejauh ini gerakan berikutnya ikut dirata-rata (detik)
constexpr double PENDEK_LAYAR = 0.10;     // sependek-pendeknya jendela ke belakang, bila gerakan berikutnya belum sampai
constexpr double LAJU_LAYAR = 4;          // HP dipegang diam: sisa selisihnya disusul dengan laju ini (per detik)
constexpr double IKUT_LAYAR = 40;         // HP diarahkan: tertinggal paling banyak 1/40 setengah lebar gambar, secepat apa pun gerakannya

/** Satu bingkai kamera. Semua ukuran dalam tangen, setengah lebar dan setengah tinggi. */
struct Bingkai {
    int64_t id = -1;
    double t = 0;          // tengah pajanan baris tengah sensor (detik)
    double tampil = 0;     // waktu tayangnya; berbeda dari t bila gambar ditahan saat lensa berganti
    float sapuan = 0;      // lama rana bergulir dari baris pertama sampai terakhir
    float hx = 1, hy = 1;  // luas penampung
    float lx = 1, ly = 1;  // luas yang benar-benar berisi gambar
    float sensor = 0.4f;   // setengah sisi pendek sensor, bertanda menurut arah baca
    float sensorAsli = 0.4f; // sebelum dikoreksi panjang fokusnya
    float fokus = 1;       // koreksi panjang fokus yang sudah dikalikan ke semua luas di atas
    float sisi = -1;
    float ox = 0, oy = 0;  // geseran yang dipakai untuk melawan gerak gambar yang tidak terbaca giroskop; diisi [hitung]
    float sisa = 1;        // bagian dari geseran itu yang dipakai; dikurangi hanya bila tepi gambarnya akan terlihat
    int lensa = 0;
    // Bingkai pengisi: gambar tetangga satunya, dipakai bila gambar utamanya tidak memuat bagian yang harus tampil
    bool adaGanti = false;
    double tGanti = 0;
    float luasGanti[4] = {1, 1, 1, 1}; // hx, hy, lx, ly
    // Selama lensa berganti isi gambarnya digeser sedikit demi sedikit. Pengisi harus berada di tengah-tengah geseran itu, bukan di letak
    // gambar yang dipinjamnya. Lihat [stabil_geser].
    float gx = 0, gy = 0, gxGanti = 0, gyGanti = 0;
    bool pengisi = false;
    int asal = 0;          // gambarnya milik bingkai sekian nomor sesudah ini, 0 = sebelumnya
    int asalGanti = 0;     // demikian juga gambar cadangannya
    float oxGanti = 0, oyGanti = 0; // geseran untuk gambar cadangannya
    // Gerak gambar yang tidak terbaca giroskop (HP digeser di depan benda dekat, penstabil lensa, langkah kaki), dijumlahkan sejak awal:
    // geseran yang melawannya sepenuhnya. (px, py) untuk gambarnya sendiri, (jx, jy) untuk bingkai asli pada saat tayangnya. Untuk
    // bingkai asli keduanya sama; pengisi berada di antara kedua tetangganya. Kamera khayal memakai (jx, jy), supaya jalurnya sama
    // dengan rekaman yang lengkap.
    double px = 0, py = 0, pxGanti = 0, pyGanti = 0, jx = 0, jy = 0;
    double mx = 0, my = 0; // jalur halusnya untuk layar, yang tidak bisa melihat ke depan
    bool terukur = false;  // semua di atas sudah pasti, bukan perkiraan dari bingkai sebelumnya
    float jalurX = 0, jalurY = 0; // geseran bingkai asli pada saat tayangnya, sesudah dibatasi; diisi [hitung] untuk rekaman
    float keluar = 0;      // setengah tinggi keluarannya, sebelum dikoreksi panjang fokusnya; 0 = sebanding dengan penampungnya
    // Letak kamera khayal terakhir untuk layar, lihat [zoomkan]
    Q layar;
    double miringLayar = 0;
    int caraLayar = 0;
};

constexpr int LAMPAUNYA = 48;              // cukup untuk 0,5 detik pada 60 bingkai/detik

struct Jalur {
    bool ada = false;
    int cara = 0;
    float ikut = 0;        // layar: seberapa banyak gerakan asli yang terpaksa diikutkan
    Q v;                   // arah kamera khayal; pada kunci horizon tanpa kemiringan acuan
    Q halus;               // arah HP yang sudah dihaluskan pada bingkai sebelumnya
    double miring = 0;     // kemiringan acuan yang sedang dipakai (radian)
    double t = 0;
    Q lampau[LAMPAUNYA];   // letak kamera khayal pada bingkai-bingkai sebelumnya
    double saat[LAMPAUNYA];
    int banyak = 0, akhir = 0;
    // Sama, untuk geseran HP: letak kamera khayal pada jalur (jx, jy), lihat [JejakGeser]
    double gx = 0, gy = 0, halusX = 0, halusY = 0, lampauX[LAMPAUNYA], lampauY[LAMPAUNYA];

    void simpan(double t, bool baru) {
        if (baru) banyak = 0;
        akhir = (akhir + 1) % LAMPAUNYA;
        lampau[akhir] = v;
        lampauX[akhir] = gx; lampauY[akhir] = gy;
        saat[akhir] = t;
        banyak = std::min(banyak + 1, LAMPAUNYA);
    }
    /** Letak kamera khayal di sekitar saat [t] yang sudah lewat. */
    bool pada(double t, Q& q, double& x, double& y) const {
        double dekat = 0.04;
        for (int n = 0, i = akhir; n < banyak; n++, i = (i + LAMPAUNYA - 1) % LAMPAUNYA) {
            const double e = std::fabs(saat[i] - t);
            if (e < dekat) { dekat = e; q = lampau[i]; x = lampauX[i]; y = lampauY[i]; }
            if (saat[i] < t) break;
        }
        return dekat < 0.04;
    }
    /** Sama, tetapi tepat pada saat [t]: di antara dua letak yang tersimpan. Sebelum yang terlama, letak terlama itu. */
    void sebelum(double t, Q& q, double& x, double& y) const {
        for (int n = 0, i = akhir, l = akhir; n < banyak; n++, l = i, i = (i + LAMPAUNYA - 1) % LAMPAUNYA) {
            q = lampau[i]; x = lampauX[i]; y = lampauY[i];
            if (saat[i] > t + 1e-4) continue;
            if (n && saat[l] - saat[i] > 1e-6) { const double f = std::min(1.0, std::max(0.0, (t - saat[i]) / (saat[l] - saat[i]))); q = antara(q, lampau[l], f); x += (lampauX[l] - x) * f; y += (lampauY[l] - y) * f; }
            return;
        }
    }
};

/** Gerak gambar yang tidak terbaca giroskop di sekitar satu bingkai, menurut waktu tayang. Lihat [Bingkai::jx]. */
struct JejakGeser {
    static constexpr int N = 64;
    double t[N], x[N], y[N], lajuX = 0, lajuY = 0;
    int n = 0;

    void tambah(double s, double a, double b) { if (n < N && (n == 0 || s > t[n - 1] + 1e-4)) { t[n] = s; x[n] = a; y[n] = b; n++; } }
    /** Yang belum terukur diperkirakan bergerak terus dengan laju terakhirnya. */
    void siap() {
        const int k = std::max(0, n - 4);
        if (n > 1 && t[n - 1] - t[k] < 0.3) { lajuX = (x[n - 1] - x[k]) / (t[n - 1] - t[k]); lajuY = (y[n - 1] - y[k]) / (t[n - 1] - t[k]); }
    }
    void pada(double s, double& a, double& b) const {
        if (!n) { a = b = 0; return; }
        if (s <= t[0]) { a = x[0]; b = y[0]; return; }
        if (s >= t[n - 1]) { const double e = std::min(s - t[n - 1], 0.4); a = x[n - 1] + lajuX * e; b = y[n - 1] + lajuY * e; return; }
        int i = n - 2;
        while (i > 0 && t[i] > s) i--;
        const double f = (s - t[i]) / (t[i + 1] - t[i]);
        a = x[i] + (x[i + 1] - x[i]) * f; b = y[i] + (y[i + 1] - y[i]) * f;
    }
    /** Rata-rata di sekitar [s], sama jauh ke depan dan ke belakang: HP yang digeser dengan laju tetap tidak dilawan sama sekali. */
    void rata(double s, double jauh, double& a, double& b) const {
        double n = 0;
        a = b = 0;
        const int K = (int) std::ceil(jauh) * 2;
        for (int k = -K; k <= K; k++) {
            const double e = k / double(K + 1), w = std::exp(-0.5 * e * e / (RATA_GESER * RATA_GESER));
            double u, v;
            pada(s + e * jauh / 30.0, u, v);
            a += u * w; b += v * w; n += w;
        }
        a /= n; b /= n;
    }
};

/**
 * Jalur termulus yang masih muat di ruang geraknya, sejauh yang sudah terlihat ke depan. Yang dibuat sekecil mungkin perubahan percepatannya
 * (J), lalu percepatannya (A), lalu lajunya (V), dengan batas |c - P| <= m di setiap saat. Tiap langkah hanya letak pertamanya yang dipakai,
 * lalu semuanya dihitung lagi dengan gerakan yang lebih baru. Dipecahkan dengan ADMM: matriksnya tetap, jadi tiap putaran hanya perkalian.
 */
struct Perencana {
    static constexpr int N = 34, PUTARAN = 160;
    static constexpr double RHO = 0.03, V = 0.002, A = 0.08, J = 1, C = 0.00002;
    int n = 0;
    double langkah = 0, K[N][N], G[N][3];

    void siapkan(int banyak, double g) {
        if (banyak == n && std::fabs(g - langkah) < 1e-4) return;
        n = banyak; langkah = g;
        static thread_local double Q[N + 3][N + 3], M[N][2 * N];
        for (auto& b : Q) std::fill(b, b + N + 3, 0.0);
        const double r = 1 / (30 * g); // turunannya menurut waktu, supaya jalurnya sama pada 24, 30, dan 60 gambar per detik
        const struct { int d; double k[4], w; } suku[3] = {{1, {-1, 1}, V * r * r}, {2, {1, -2, 1}, A * r * r * r * r}, {3, {-1, 3, -3, 1}, J * r * r * r * r * r * r}};
        for (const auto& t : suku) for (int i = 3 - t.d; i + t.d < n + 3; i++)
            for (int a = 0; a <= t.d; a++) for (int b = 0; b <= t.d; b++) Q[i + a][i + b] += t.w * t.k[a] * t.k[b];
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < 3; k++) G[i][k] = Q[i + 3][k];
            for (int k = 0; k < n; k++) { M[i][k] = Q[i + 3][k + 3] + (i == k ? RHO + C : 0); M[i][n + k] = i == k; }
        }
        for (int i = 0; i < n; i++) { // matriksnya simetris dan pasti positif, jadi tidak perlu menukar baris
            const double d = 1 / M[i][i];
            for (int k = i; k < 2 * n; k++) M[i][k] *= d;
            for (int o = 0; o < n; o++) if (o != i) { const double f = M[o][i]; for (int k = i; k < 2 * n; k++) M[o][k] -= f * M[i][k]; }
        }
        for (int i = 0; i < n; i++) for (int k = 0; k < n; k++) K[i][k] = M[i][n + k];
    }

    /** [h] = tiga letak sebelumnya, terlama dulu; [p] dan [m] = tengah dan setengah lebar ruangnya di tiap langkah. Hasilnya di [c], selalu muat. */
    void cari(const double* h, const double* p, const double* m, double* c) const {
        double q[N], y[N] = {}, b[N];
        for (int i = 0; i < n; i++) { q[i] = C * p[i] - G[i][0] * h[0] - G[i][1] * h[1] - G[i][2] * h[2]; c[i] = std::min(std::max(h[2], p[i] - m[i]), p[i] + m[i]); }
        for (int u = 0; u < PUTARAN; u++) {
            for (int i = 0; i < n; i++) b[i] = RHO * (c[i] - y[i]) + q[i];
            for (int i = 0; i < n; i++) {
                double x = 0;
                for (int k = 0; k < n; k++) x += K[i][k] * b[k];
                x = 1.6 * x - 0.6 * c[i];
                const double z = std::min(std::max(x + y[i], p[i] - m[i]), p[i] + m[i]);
                y[i] += x - z; c[i] = z;
            }
        }
    }
};

struct Hasil { M3 m[BARIS]; float sapu = 0, hx = 1, hy = 1, sisi = -1, ax = 1, ay = 1; bool ada = false, ganti = false; };

struct Stabil {
    std::mutex kunci;

    // ---- Arah HP ----
    static constexpr int NQ = 8192;
    std::vector<double> qt = std::vector<double>(NQ);
    std::vector<Q> qq = std::vector<Q>(NQ);
    int64_t jumlah = 0;
    V3 gyroLalu, bias, turun; // turun = rata-rata percepatan menurut dunia; saat diam menunjuk lurus ke atas
    bool adaAksel = false;
    double umur = 0;
    double waktuAksel = 0;

    void giroskop(double t, V3 w) {
        std::lock_guard<std::mutex> k(kunci);
        if (jumlah == 0) {
            Q q;
            if (adaAksel) { q = tegakkan(turun); turun = putar(q, turun); }
            simpan(t, q);
            gyroLalu = w;
            return;
        }
        double dt = t - qt[(jumlah - 1) % NQ];
        if (dt <= 0) return;
        Q q = qq[(jumlah - 1) % NQ];
        if (dt < 0.2) {
            V3 r{((w.x + gyroLalu.x) / 2 + bias.x) * dt, ((w.y + gyroLalu.y) / 2 + bias.y) * dt, ((w.z + gyroLalu.z) / 2 + bias.z) * dt};
            q = (q * dariPutaran(r)).normal();
        }
        gyroLalu = w;
        if (adaAksel) {
            // Tegakkan perlahan terhadap gravitasi. Hanya saat HP tidak dipercepat, dan sangat pelan,
            // supaya koreksinya sendiri tidak pernah terlihat.
            double besar = panjang(turun);
            if (std::fabs(besar - 9.81) < 1.5) {
                V3 e = silang(satuan(turun), {0, 0, 1});
                double d = std::min(dt, 0.05), kuat = umur < 1 ? 3.0 : 0.15;
                q = (dariPutaran(e * (kuat * d)) * q).normal();
                // Selisih yang menetap berarti giroskopnya menyimpang; pelajari simpangannya
                V3 b = putar(q.konj(), e) * (umur < 6 ? 0.03 : 0.008);
                bias = {jepitD(bias.x + b.x * d, 0.02), jepitD(bias.y + b.y * d, 0.02), jepitD(bias.z + b.z * d, 0.02)};
                umur += d;
            }
        }
        simpan(t, q);
    }

    void percepatan(double t, V3 a) {
        std::lock_guard<std::mutex> k(kunci);
        if (jumlah == 0) { turun = a; adaAksel = true; waktuAksel = t; return; }
        // Dirata-rata setelah diputar ke arah dunia, supaya tetap benar walau HP sedang diputar cepat
        a = putar(qq[(jumlah - 1) % NQ], a);
        if (!adaAksel) turun = a;
        else {
            double f = 1 - std::exp(-(t - waktuAksel) / 0.4);
            turun = {turun.x + (a.x - turun.x) * f, turun.y + (a.y - turun.y) * f, turun.z + (a.z - turun.z) * f};
        }
        adaAksel = true;
        waktuAksel = t;
    }

    static Q tegakkan(const V3& aksel) { // putaran terpendek yang membawa arah atas HP ke sumbu z dunia
        V3 u = satuan(aksel), s = silang(u, {0, 0, 1});
        double c = u.z;
        if (c < -0.9999) return {0, 1, 0, 0};
        return Q{1 + c, s.x, s.y, s.z}.normal();
    }

    void simpan(double t, const Q& q) { qt[jumlah % NQ] = t; qq[jumlah % NQ] = q; jumlah++; }

    double terbaru() const { return jumlah ? qt[(jumlah - 1) % NQ] : 0; }

    Q arah(double t) const {
        if (!jumlah) return {};
        int64_t b = jumlah - 1, a = std::max<int64_t>(0, jumlah - NQ + 1);
        if (t >= qt[b % NQ]) return qq[b % NQ];
        if (t <= qt[a % NQ]) return qq[a % NQ];
        while (b - a > 1) { int64_t m = (a + b) / 2; if (qt[m % NQ] <= t) a = m; else b = m; }
        double x = qt[a % NQ], y = qt[b % NQ];
        return antara(qq[a % NQ], qq[b % NQ], y > x ? (t - x) / (y - x) : 0);
    }

    // ---- Bingkai ----
    static constexpr int NB = 64;
    Bingkai cincin[NB];
    int64_t akhirId = -1;

    double geserWaktu = 0;          // selisih jam kamera dan giroskop, dipelajari dari gambar
    float skala[16];                // koreksi panjang fokus tiap lensa, dipelajari dari gambar
    /** Untuk catatan rekaman, lihat [stabil_rangkum]. */
    struct Rangkum { float n = 0, ruang = 0, ruangMaks = 0, laju = 0, lajuMaks = 0, gagal = 0, kunci = 0, nisbah = 0, serupa = 0; } rangkum;
    int caraKini = 1;               // cara terakhir pada [hitung], untuk [batasSisa]

    Stabil() { std::fill(skala, skala + 16, 1.f); kosongkanUkur(); }

    void tambah(Bingkai b) {
        std::lock_guard<std::mutex> k(kunci);
        float s = 1 / skala[b.lensa & 15];
        b.sensorAsli = b.sensor;
        b.fokus = s;
        b.hx *= s; b.hy *= s; b.lx *= s; b.ly *= s; b.sensor *= s;
        perkirakan(b);
        cincin[b.id % NB] = b;
        akhirId = b.id;
    }

    /** Bingkai yang belum diukur: gambarnya dianggap diam sejak yang terakhir terukur. */
    void perkirakan(Bingkai& b) const {
        b.px = b.pxGanti = b.jx = letakX; b.py = b.pyGanti = b.jy = letakY;
        b.mx = letakX - sisaX; b.my = letakY - sisaY;
    }

    /**
     * Bingkai [id] baru saja diukur; bagikan ke bingkai di depannya yang belum pasti letaknya. Selama HP digeser, isi gambarnya bergerak
     * dari bingkai terukur sebelumnya ke bingkai ini. Pengisi harus berada di antaranya menurut waktunya, bukan di tempat gambar yang
     * dipinjamnya: di video 7.5 ia meleset 7 sampai 13 piksel, dan tiap gambar yang tidak dikirim telefoto terlihat sebagai sentakan.
     */
    void bagikan(int64_t id) {
        Bingkai* q = const_cast<Bingkai*>(cari(id));
        if (!q || q->pengisi) return;
        perkirakan(*q);
        q->terukur = true;
        int64_t i = id - 1;
        while (cari(i) && !cari(i)->terukur && id - i < NB / 2) i--;
        const Bingkai* p = cari(i);
        if (!p || !p->terukur || p->sisi != q->sisi || q->tampil - p->tampil < 1e-3) return;
        for (i++; i < id; i++) {
            Bingkai& b = cincin[i % NB];
            const double f = std::min(1.0, std::max(0.0, (b.tampil - p->tampil) / (q->tampil - p->tampil)));
            b.jx = p->jx + (q->jx - p->jx) * f; b.jy = p->jy + (q->jy - p->jy) * f;
            b.mx = p->mx + (q->mx - p->mx) * f; b.my = p->my + (q->my - p->my) * f;
            // Yang sengaja tidak dilawan pun ikut dihitung: gambar pinjamannya memang belum, atau sudah, bergerak sejauh itu
            const double lamaX = p->px + lepasX * f, lamaY = p->py + lepasY * f, baruX = q->px - lepasX * (1 - f), baruY = q->py - lepasY * (1 - f);
            if (b.pengisi) {
                b.px = b.asal > 0 ? baruX : lamaX; b.py = b.asal > 0 ? baruY : lamaY;
                b.pxGanti = b.asalGanti > 0 ? baruX : lamaX; b.pyGanti = b.asalGanti > 0 ? baruY : lamaY;
            } else { b.px = b.pxGanti = b.jx; b.py = b.pyGanti = b.jy; }
            b.terukur = true;
        }
    }

    const Bingkai* cari(int64_t id) const { return id >= 0 && cincin[id % NB].id == id ? &cincin[id % NB] : nullptr; }

    // ---- Kamera khayal ----

    /** Arah tanpa kemiringan: sumbu pandang sama, sisi atas HP menghadap ke atas. */
    static Q datar(const Q& q, double& yakin) {
        V3 z = putar(q, {0, 0, 1});
        double d = std::sqrt(z.x * z.x + z.y * z.y);
        yakin = halus(0.17f, 0.42f, (float) d); // menghadap lurus ke lantai atau langit: tidak ada "atas"
        if (d < 1e-6) return q;
        V3 x = satuan(silang({0, 0, 1}, z)), y = silang(z, x);
        // matriks dengan kolom x, y, z menjadi kuaternion
        double m00 = x.x, m10 = x.y, m20 = x.z, m01 = y.x, m11 = y.y, m21 = y.z, m02 = z.x, m12 = z.y, m22 = z.z, tr = m00 + m11 + m22;
        Q r;
        if (tr > 0) { double s = std::sqrt(tr + 1) * 2; r = {s / 4, (m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s}; }
        else if (m00 > m11 && m00 > m22) { double s = std::sqrt(1 + m00 - m11 - m22) * 2; r = {(m21 - m12) / s, s / 4, (m01 + m10) / s, (m02 + m20) / s}; }
        else if (m11 > m22) { double s = std::sqrt(1 + m11 - m00 - m22) * 2; r = {(m02 - m20) / s, (m01 + m10) / s, s / 4, (m12 + m21) / s}; }
        else { double s = std::sqrt(1 + m22 - m00 - m11) * 2; r = {(m10 - m01) / s, (m02 + m20) / s, (m12 + m21) / s, s / 4}; }
        return r.normal();
    }

    /** Arah HP pada waktu t sebagaimana dilihat jalur: apa adanya, atau sudah ditegakkan. */
    Q arahJalur(double t, bool horizon, double miring) const {
        Q q = arah(t);
        if (!horizon) return q;
        double yakin;
        Q d = datar(q, yakin), bebas = (q * dariPutaran({0, 0, -miring})).normal();
        return yakin >= 1 ? d : antara(bebas, d, yakin);
    }

    /** Rata-rata arah di sekitar t, berbobot lonceng. [depan] = seberapa jauh boleh melihat ke depan (detik). [layar] = lihat [PENDEK_LAYAR]. */
    Q rata(double t, double depan, double lebar, bool horizon, double miring, bool layar = false) const {
        double ujung = std::min(t + depan, terbaru()), jauh = lebar * 2.2, langkah = 1 / 60.0;
        Q acuan = arahJalur(std::min(t, terbaru()), horizon, miring);
        V3 s;
        double n = 0;
        // Bila masa depan terpotong, sisi lampau dipotong sama panjang supaya rata-ratanya tidak tertinggal
        double kanan = std::min(jauh, std::max(0.0, ujung - t)), kiri = layar ? std::max(kanan, PENDEK_LAYAR) : std::min(jauh, kanan + (depan > 0.2 ? 0 : LAMPAU));
        for (double d = -kiri; d <= kanan + 1e-9; d += langkah) {
            double w = std::exp(-0.5 * d * d / (lebar * lebar));
            V3 r = keputaran(acuan.konj() * arahJalur(t + d, horizon, miring));
            s = {s.x + r.x * w, s.y + r.y * w, s.z + r.z * w};
            n += w;
        }
        return (acuan * dariPutaran(s * (1 / n))).normal();
    }

    static void proyeksi(const M3& a, float x, float y, float s, float& u, float& v) {
        float px = a.m[0] * x + a.m[1] * y + a.m[2] * s, py = a.m[3] * x + a.m[4] * y + a.m[5] * s, pz = a.m[6] * x + a.m[7] * y + a.m[8] * s;
        float d = std::max(pz * s, 0.05f);
        u = px / d;
        v = py / d;
    }

    /** Titik keluaran (tangen) menjadi titik pada gambar kamera (tangen). */
    static void petakan(const Hasil& h, float x, float y, float& u, float& v) {
        proyeksi(h.m[BARIS / 2], x, y, h.sisi, u, v);
        for (int i = 0; i < 2; i++) {
            float b = jepit(u * h.sapu + 0.5f, 0.f, 1.f) * (BARIS - 1);
            int k = std::min((int) b, BARIS - 2);
            float f = b - k;
            M3 a;
            for (int j = 0; j < 9; j++) a.m[j] = h.m[k].m[j] * (1 - f) + h.m[k + 1].m[j] * f;
            proyeksi(a, x, y, h.sisi, u, v);
        }
    }

    /** Geseran gambar pada saat [e] detik dari tengah bingkai. */
    void geseran(const Bingkai& b, double e, float& x, float& y) const {
        const Bingkai *p = cari(b.id - 1), *q = cari(b.id + 1);
        if (p && (p->lensa != b.lensa || b.t - p->t > 0.1)) p = nullptr;
        if (q && (q->lensa != b.lensa || q->t - b.t > 0.1)) q = nullptr;
        // Gerakannya diikuti sampai ke tiap baris
        const Bingkai* c = e < 0 ? p : q;
        const float f = c && std::fabs(c->t - b.t) > 0.005 ? float(e / (c->t - b.t)) : 0;
        x = b.ox + (c ? float(c->jx - b.jx) * f : 0);
        y = b.oy + (c ? float(c->jy - b.jy) * f : 0);
        // Bila gerakannya sekecil derau ukurnya, rata-rata beberapa bingkai membuang derau itu. Kalau tidak, rata-ratanya malah membuang
        // sebagian getaran yang harus dilawan.
        const float ragu = penstabilLensa > 0.5f ? 0.f : jepit(RAGU * derau / std::max(ragam, 1e-6f), 0.f, 1.f);
        if (ragu > 0) {
            float n = 2, u = 2 * b.ox, v = 2 * b.oy;
            for (const Bingkai* a : {p, q}) if (a) { u += b.ox + float(a->jx - b.jx); v += b.oy + float(a->jy - b.jy); n++; }
            x += (u / n - x) * ragu; y += (v / n - y) * ragu;
        }
        x = x * b.sisa + b.gx; y = y * b.sisa + b.gy;
    }

    void isi(const Bingkai& b, const Q& v, float ax, float ay, Hasil& h) const {
        for (int k = 0; k < BARIS; k++) {
            double e = b.sapuan * (k / double(BARIS - 1) - 0.5);
            M3& m = h.m[k];
            m = matriks(arah(b.t + geserWaktu + e).konj() * v);
            // Geseran yang diukur dari gambar ikut dimasukkan ke matriks, menurut saat baris itu dibaca
            float x, y;
            geseran(b, e, x, y);
            for (int c = 0; c < 3; c++) { m.m[c] += x * b.sisi * m.m[6 + c]; m.m[3 + c] += y * b.sisi * m.m[6 + c]; }
        }
        h.sapu = 0.5f / b.sensor;
        h.hx = b.hx; h.hy = b.hy; h.sisi = b.sisi; h.ax = ax; h.ay = ay;
        h.ada = true;
    }

    /** Seberapa dekat tepi keluaran dengan tepi gambar: 1 = tepat menyentuh. */
    static float pakai(const Hasil& h, const Bingkai& b) {
        float m = 0, wx = std::min(b.hx, b.lx), wy = std::min(b.hy, b.ly);
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (i || j) {
            float u, v;
            petakan(h, i * h.ax, j * h.ay, u, v);
            m = std::max(m, std::max(std::fabs(u) / wx, std::fabs(v) / wy));
        }
        return m;
    }

    /**
     * Matriks untuk satu bingkai. [cara]: 0 tanpa penstabil, 1 stabil, 2 kunci horizon.
     * [depan] = sejauh mana jalur boleh melihat ke depan. (ax, ay) = setengah luas keluaran.
     */
    bool hitung(int64_t id, Jalur& j, int cara, double sasaranMiring, double depan, float ax, float ay, Hasil& h) {
        std::lock_guard<std::mutex> kk(kunci);
        const Bingkai* pb = cari(id);
        if (!pb || !jumlah) return false;
        Bingkai b = *pb;
        caraKini = cara;
        const bool rekam = depan > 0.2;
        // Luas keluaran ikut koreksi fokus lensanya. Kalau tidak, ukuran gambar melompat setiap kali lensa berganti.
        const float axAsli = ax, ayAsli = ay;
        ax *= b.fokus; ay *= b.fokus;
        double t = b.t + geserWaktu, tj = t + (b.tampil - b.t);
        Q r = arah(t);
        if (cara == 0) { j.ada = false; isi(b, r, ax, ay, h); for (auto& m : h.m) m = matriks(Q{}); return true; }
        bool horizon = cara == 2;
        double dt = jepit(float(tj - j.t), 0.004f, 0.5f);
        bool baru = !j.ada || j.cara != cara || std::fabs(tj - j.t) > 0.5;
        if (baru) j.miring = sasaranMiring;
        else {
            double e = std::remainder(sasaranMiring - j.miring, 2 * M_PI);
            j.miring += e * (1 - std::exp(-dt / 0.13));
        }

        if (rekam && cara == 1) return rekamHalus(id, b, j, tj, dt, baru, depan, axAsli, ayAsli, h);
        const double lebar = rekam ? 0.24 : 0.12;
        // Layar: yang dilihat ke depan hanya sampai gerakan HP yang sudah terbaca
        auto rataan = [&](double s) { return rekam ? rata(s, depan, lebar, horizon, j.miring) : rata(s, DEPAN_LAYAR, lebar, horizon, j.miring, true); };
        Q s = rataan(tj);
        // Geseran HP dihaluskan dengan cara yang sama. Dulu ia hanya dilawan menurut yang sudah lewat, sehingga selama HP digeser terus
        // seluruh ruangnya habis untuk melawan geserannya sendiri, dan getarannya lolos (video 7.6: 2 sampai 12 piksel pada 1,5-3 Hz).
        JejakGeser jejak;
        const int jauh = jepit((float) std::lround((depan - 0.1) * 30), 3.f, 14.f);
        float batasX = 0, batasY = 0;
        double sX = 0, sY = 0;
        if (rekam) {
            for (int64_t i = std::max<int64_t>(0, id - NB / 2); i <= akhirId && i < id + NB / 2; i++) {
                const Bingkai* c = cari(i);
                if (!c || !c->terukur) continue;
                if (c->sisi != b.sisi) { if (i > id) break; jejak.n = 0; continue; } // kamera depan dan belakang bertukar
                jejak.tambah(c->tampil, c->jx, c->jy);
            }
            jejak.siap();
            batasSisa(b, b.fokus, BAGIAN_REKAM, batasX, batasY);
            jejak.rata(b.tampil, jauh, sX, sY);
        }
        Q putarMiring = dariPutaran({0, 0, j.miring});
        auto khayal = [&](const Q& q) { return horizon ? (q * putarMiring).normal() : q; };
        if (baru) { j.v = j.halus = s; j.gx = j.halusX = sX; j.gy = j.halusY = sY; }
        // Jalurnya ditempuh dengan langkah kecil, bukan sekali per bingkai. Kalau sekali saja, saat HP menoleh cepat kamera
        // khayal bergantian diam lalu melompat, dan videonya patah-patah walau semua bingkainya ada. Dengan begitu pula
        // bingkai yang hilang tidak mengubah jalurnya.
        else {
            const int banyak = std::max(1, (int) std::lround(dt * 30));
            for (int i = 1; i <= banyak; i++) {
                const Q dari = j.halus, ke = i == banyak ? s : rataan(tj - (banyak - i) * dt / banyak);
                if (!rekam) ikutiLayar(j, dari, ke, dt / banyak, horizon, ax);
                else for (int n = 1; n <= PECAH; n++) ikuti(b, j, antara(dari, ke, n / double(PECAH)), dt / banyak / PECAH, horizon, putarMiring, ax, ay);
                j.halus = ke;
                if (!rekam) continue;
                double x = sX, y = sY;
                if (i < banyak) jejak.rata(b.tampil - (banyak - i) * dt / banyak, jauh, x, y);
                ikutiGeser(j, x, y, dt / banyak, batasX, batasY);
            }
        }
        if (baru && horizon) { double y; Q d = datar(j.v, y); j.v = antara(j.v, d, y); }

        // Goyangan yang lebih besar daripada ruang geraknya: ikutkan sebagian gerakan asli secara merata, bukan
        // dipotong di puncaknya. Untuk rekaman, kebutuhannya sudah terlihat sebelum terjadi.
        float ikut;
        if (rekam) {
            // Kamera khayal dijalankan dulu sampai ujung yang sudah terlihat, supaya kebutuhan tiap saat diukur dari letaknya yang
            // sebenarnya nanti. Jendelanya setengah dari yang terlihat, jadi kebutuhan baru selalu masuk sedikit demi sedikit.
            // Langkahnya 1/30 detik, bukan bingkai, supaya bingkai yang hilang tidak menggeser jendelanya.
            const int W = jepit(int(depan * 15), 2, WMAKS);
            float perlu[4 * WMAKS + 1];
            auto ratakan = [&] {
                float r = 0;
                for (int k = -W; k <= W; k++) r += *std::max_element(perlu + k + W, perlu + k + 3 * W + 1);
                return r / (2 * W + 1);
            };
            Jalur maju = j;
            // Geseran HP lebih dulu, karena ruang yang tersisa untuk putarannya bergantung padanya
            double gX[4 * WMAKS + 1], gY[4 * WMAKS + 1], hX[4 * WMAKS + 1], hY[4 * WMAKS + 1];
            auto geserKe = [&](double jauhnya, double dekatnya, float z, float batas) { return jepit(float(z < 1 ? jauhnya + (dekatnya - jauhnya) * z : dekatnya * (2 - z)), -batas, batas); };
            for (int k = 0; k <= 4 * W; k++) {
                const int n = k - 2 * W;
                double x = j.gx, y = j.gy, u, v;
                Q q;
                if (n > 0) { jejak.rata(b.tampil + n / 30.0, jauh, u, v); ikutiGeser(maju, u, v, 1 / 30.0, batasX, batasY); x = maju.gx; y = maju.gy; }
                perlu[k] = gX[k] = gY[k] = hX[k] = hY[k] = 0;
                if (n < 0 && !j.pada(tj + n / 30.0, q, x, y)) continue;
                double p, l;
                jejak.pada(b.tampil + n / 30.0, p, l);
                jejak.rata(b.tampil + n / 30.0, DEKAT, u, v);
                gX[k] = p - x; gY[k] = l - y; hX[k] = p - u; hY[k] = l - v;
                auto lewat = [&](float z) { return std::fabs(geserKe(gX[k], hX[k], z, 1e9f)) > batasX || std::fabs(geserKe(gY[k], hY[k], z, 1e9f)) > batasY; };
                if (!lewat(0)) continue;
                float lo = 0, hi = 2;
                for (int i = 0; i < 8; i++) { const float z = (lo + hi) / 2; if (lewat(z)) lo = z; else hi = z; }
                perlu[k] = hi;
            }
            // [muat] mengecilkan jalurnya, bukan letak gambar pinjaman: selisih pengisi dengan bingkai asli di saat itu harus tetap utuh
            const float muat = ratakan(), jX = geserKe(gX[2 * W], hX[2 * W], muat, batasX), jY = geserKe(gY[2 * W], hY[2 * W], muat, batasY);
            b.ox = jX + float(b.px - b.jx); b.oy = jY + float(b.py - b.jy);
            b.oxGanti = jX + float(b.pxGanti - b.jx); b.oyGanti = jY + float(b.pyGanti - b.jy);
            b.jalurX = jX; b.jalurY = jY;
            for (int k = 0; k <= 4 * W; k++) {
                const int n = k - 2 * W;
                const double x = b.tampil + n / 30.0;
                perlu[k] = 0;
                const Bingkai* c = nullptr;
                for (int64_t i = std::max<int64_t>(0, id - NB / 2); i <= akhirId && i < id + NB / 2; i++) {
                    const Bingkai* p = cari(i);
                    if (p && (!c || std::fabs(p->tampil - x) < std::fabs(c->tampil - x))) c = p;
                }
                if (!c || std::fabs(c->tampil - x) > 0.12) continue;
                Bingkai d = *c; // luas gambar bingkai terdekat, pada saat yang diminta
                d.id = -9; // tanpa tetangga
                d.ox = geserKe(gX[k], hX[k], muat, batasX); d.oy = geserKe(gY[k], hY[k], muat, batasY); d.gx = d.gy = 0;
                // Bingkai pengisi pun dianggap dipotret pada saat tayangnya, supaya jalurnya sama dengan rekaman yang lengkap
                d.t = d.tampil = x;
                // Selama zoom berjalan, luas keluaran bingkai itu berbeda dari bingkai ini. Kalau luas bingkai ini yang dipakai, tetangganya
                // tampak kehabisan ruang dan penstabilnya lepas mendadak di awal dan akhir setiap zoom.
                const float zoom = d.keluar > 0 && b.keluar > 0 ? d.keluar / b.keluar : (d.hx / d.fokus) / (b.hx / b.fokus), kx = axAsli * zoom * d.fokus, ky = ayAsli * zoom * d.fokus;
                const double tx = d.t + geserWaktu;
                Q v = j.v;
                double x0, y0;
                if (n < 0) { if (!j.pada(tj + n / 30.0, v, x0, y0)) continue; }
                else if (n > 0) {
                    const Q ke = rata(tj + n / 30.0, std::max(0.0, depan - n / 30.0), lebar, horizon, j.miring), dari = maju.halus;
                    for (int q = 1; q <= PECAH; q++) ikuti(d, maju, antara(dari, ke, q / double(PECAH)), 1 / 30.0 / PECAH, horizon, putarMiring, kx, ky);
                    maju.halus = ke;
                    v = maju.v;
                }
                Hasil u;
                isi(d, khayal(v), kx, ky, u);
                if (pakai(u, d) <= 0.97f) continue;
                const Q dekat = rata(tx, LEBAR_DEKAT * 2.2, LEBAR_DEKAT, horizon, j.miring);
                isi(d, khayal(dekat), kx, ky, u);
                if (pakai(u, d) <= 0.985f) perlu[k] = cariIkut(d, v, dekat, putarMiring, horizon, kx, ky, u);
                else perlu[k] = 1 + cariIkut(d, dekat, arahJalur(std::min(tx, terbaru()), horizon, j.miring), putarMiring, horizon, kx, ky, u);
            }
            ikut = ratakan();
            const float terpakai = std::max(std::fabs(jX) / std::max(batasX, 1e-5f), std::fabs(jY) / std::max(batasY, 1e-5f));
            rangkum.n++; rangkum.ruang += terpakai; rangkum.ruangMaks = std::max(rangkum.ruangMaks, terpakai);
            rangkum.gagal += !b.terukur;
        } else {
            b.ox = float(b.px - b.mx); b.oy = float(b.py - b.my); b.oxGanti = float(b.pxGanti - b.mx); b.oyGanti = float(b.pyGanti - b.my);
            float p = 0;
            isi(b, khayal(j.v), ax, ay, h);
            if (pakai(h, b) > 0.985f) p = cariIkut(b, j.v, arahJalur(t, horizon, j.miring), putarMiring, horizon, ax, ay, h);
            j.ikut = baru ? p : std::max(p, j.ikut * std::exp(float(-dt / 0.6)));
            ikut = j.ikut;
        }
        // Yang diikuti adalah arah HP pada saat bingkai ini tayang. Bagi bingkai pengisi itu berbeda dari saat gambarnya
        // dipotret; kalau yang dipakai saat potretnya, pengisi nyaris diam ketika HP menoleh cepat.
        // Rekaman lebih dulu ditarik ke arah yang getarannya sudah dibuang; baru bila itu pun tidak muat, ke arah HP yang sebenarnya.
        const Q asliKini = arahJalur(std::min(tj, terbaru()), horizon, j.miring);
        Q akhir;
        if (!rekam) akhir = antara(j.v, asliKini, ikut);
        else if (ikut <= 0) akhir = j.v;
        else { const Q dekat = rata(tj, LEBAR_DEKAT * 2.2, LEBAR_DEKAT, horizon, j.miring); akhir = ikut < 1 ? antara(j.v, dekat, ikut) : antara(dekat, asliKini, ikut - 1); }
        if (rekam && b.tampil != b.t) {
            // Bingkai pengisi ditahan di tepi yang sama dengan bingkai asli yang seharusnya ada pada saat itu. Kalau tidak,
            // letaknya berbeda dari tetangganya setiap kali HP berhenti menoleh dan kamera khayal menyentuh tepi.
            Bingkai d = b;
            d.id = -9;
            d.ox = d.jalurX; d.oy = d.jalurY; d.gx = d.gy = 0;
            d.t = std::min(b.tampil, terbaru() - geserWaktu);
            const Q asli = arahJalur(d.t + geserWaktu, horizon, j.miring);
            Hasil x;
            isi(d, khayal(akhir), ax, ay, x);
            if (pakai(x, d) > 0.999f) akhir = antara(akhir, asli, cariIkut(d, akhir, asli, putarMiring, horizon, ax, ay, x));
        }
        isi(b, khayal(akhir), ax, ay, h);
        Bingkai g = b;
        if (b.adaGanti && pakai(h, b) > 0.985f) {
            g.t = b.tGanti;
            g.gx = b.gxGanti; g.gy = b.gyGanti;
            g.ox = b.oxGanti; g.oy = b.oyGanti;
            g.hx = b.luasGanti[0]; g.hy = b.luasGanti[1]; g.lx = b.luasGanti[2]; g.ly = b.luasGanti[3];
            Hasil lain;
            isi(g, khayal(akhir), ax, ay, lain);
            if (pakai(lain, g) < pakai(h, b)) { h = lain; h.ganti = true; } else g = b;
        }
        // Pengaman terakhir: tepi gambar tidak boleh terlihat
        if (pakai(h, g) > 0.999f) {
            const Q aman = arahJalur(g.t + geserWaktu, horizon, j.miring);
            akhir = antara(akhir, aman, cariIkut(g, akhir, aman, putarMiring, horizon, ax, ay, h));
            kurangiSisa(g, khayal(aman), ax, ay, h);
        }
        j.ada = true;
        j.cara = cara;
        j.t = tj;
        j.simpan(tj, baru);
        if (!rekam) { Bingkai& c = cincin[id % NB]; c.layar = akhir; c.miringLayar = j.miring; c.caraLayar = cara; c.ox = b.ox; c.oy = b.oy; }
        return true;
    }

    /**
     * Jalur rekaman lewat [Perencana]. Putaran HP dan geserannya direncanakan sebagai satu gerakan, yaitu gerak gambarnya: saat orang mengitari
     * benda dekat keduanya saling meniadakan. Sampai 8.0 masing-masing dihaluskan sendiri dengan jatah ruangnya sendiri, sehingga jatahnya cepat
     * habis dan getarannya lolos, dan kamera khayalnya ditahan sampai ruangnya habis lalu ditarik mendadak (video 8.0: lajunya berubah 60 piksel
     * per gambar dalam dua gambar). Kemiringannya direncanakan tersendiri lebih dulu, karena mengurangi ruang yang tersisa.
     */
    bool rekamHalus(int64_t id, Bingkai b, Jalur& j, double tj, double dt, bool baru, double depan, float axAsli, float ayAsli, Hasil& h) {
        const float ax = axAsli * b.fokus, ay = ayAsli * b.fokus;
        const double s = b.sisi;
        JejakGeser jejak;
        for (int64_t i = std::max<int64_t>(0, id - NB / 2); i <= akhirId && i < id + NB / 2; i++) {
            const Bingkai* c = cari(i);
            if (!c || !c->terukur) continue;
            if (c->sisi != b.sisi) { if (i > id) break; jejak.n = 0; continue; } // kamera depan dan belakang bertukar
            jejak.tambah(c->tampil, c->jx, c->jy);
        }
        jejak.siap();
        auto geser = [&](double t, double& x, double& y) { jejak.pada(b.tampil + (t - tj), x, y); };
        if (baru) { j.v = j.halus = arah(std::min(tj, terbaru())); geser(tj, j.gx, j.gy); }
        // Langkahnya tetap sekitar 1/30 detik walau ada bingkai yang hilang, supaya jalurnya sama dengan rekaman yang lengkap
        const int banyak = baru ? 1 : std::max(1, (int) std::lround(dt * 30));
        const double g = baru ? 1 / 30.0 : dt / banyak;
        const int n = std::min(Perencana::N, 1 + std::max(1, (int) (depan / g + 0.05)));
        rencana.siapkan(n, g);
        double e[3] = {}, ruangX = 1, ruangY = 1;
        for (int i = 1; i <= banyak; i++) {
            const double kini = tj - (banyak - i) * g;
            const Q q0 = arah(std::min(kini, terbaru()));
            double lalu[3][3], p[3][Perencana::N], m[3][Perencana::N], c[3][Perencana::N];
            // Letak kamera khayal pada tiga langkah sebelumnya, dilihat dari arah HP sekarang
            auto letak = [&](const Q& v, double gx, double gy, double* o) { const V3 r = keputaran(q0.konj() * v); o[0] = s * r.y - gx; o[1] = -s * r.x - gy; o[2] = r.z; };
            for (int k = 0; k < 3; k++) {
                Q v = j.v; double gx = j.gx, gy = j.gy;
                if (!baru) j.sebelum(kini - (3 - k) * g, v, gx, gy);
                double o[3]; letak(v, gx, gy, o);
                for (int d = 0; d < 3; d++) lalu[d][k] = o[d];
            }
            const Bingkai* dekat = &b;
            for (int k = 0; k < n; k++) {
                const double t = kini + k * g, x = b.tampil + (t - tj);
                double gx, gy, o[3];
                geser(t, gx, gy);
                letak(arah(std::min(t, terbaru())), gx, gy, o);
                for (int d = 0; d < 3; d++) p[d][k] = o[d];
                // Selama zoom berjalan, ruangnya berbeda di tiap bingkai
                for (int64_t u = std::max<int64_t>(0, id - NB / 2); u <= akhirId && u < id + NB / 2; u++) { const Bingkai* f = cari(u); if (f && std::fabs(f->tampil - x) < std::fabs(dekat->tampil - x)) dekat = f; }
                const Bingkai& f = *dekat;
                const double zoom = f.keluar > 0 && b.keluar > 0 ? f.keluar / b.keluar : (f.hx / f.fokus) / (b.hx / b.fokus), kx = axAsli * zoom * f.fokus, ky = ayAsli * zoom * f.fokus;
                m[0][k] = std::max(0.0, MUAT * std::min(f.hx, f.lx) - kx); m[1][k] = std::max(0.0, MUAT * std::min(f.hy, f.ly) - ky);
                m[2][k] = std::min(MIRING_MAKS, BAGIAN_MIRING * std::min(m[0][k] / ky, m[1][k] / kx));
                lx_[k] = kx; ly_[k] = ky; sapu_[k] = f.sapuan;
            }
            rencana.cari(lalu[2], p[2], m[2], c[2]);
            for (int k = 0; k < n; k++) {
                const double z = std::fabs(c[2][k] - p[2][k]), kx = lx_[k], ky = ly_[k];
                const int a = std::max(0, k - 1), o = std::min(n - 1, k + 1);
                // Yang dimakan kemiringan dan rana bergulir, lalu perspektifnya: di 1x sudut keluarannya bergeser lebih jauh daripada tengahnya
                double mx = m[0][k] - z * ky - std::fabs(p[0][o] - p[0][a]) / ((o - a) * g) * sapu_[k] * CADANG_RANA, my = m[1][k] - z * kx - std::fabs(p[1][o] - p[1][a]) / ((o - a) * g) * sapu_[k] * CADANG_RANA;
                mx = std::max(mx, m[0][k] * 0.15); my = std::max(my, m[1][k] * 0.15);
                const double r = std::min(mx / std::max(1e-9, (1 + kx * kx) * mx + kx * ky * my), my / std::max(1e-9, kx * ky * mx + (1 + ky * ky) * my));
                m[0][k] = mx * r; m[1][k] = my * r;
            }
            rencana.cari(lalu[0], p[0], m[0], c[0]);
            rencana.cari(lalu[1], p[1], m[1], c[1]);
            for (int d = 0; d < 3; d++) e[d] = c[d][0] - p[d][0];
            ruangX = m[0][0]; ruangY = m[1][0];
            if (i == banyak) { const double a = std::hypot(c[0][0] - 2 * lalu[0][2] + lalu[0][1], c[1][0] - 2 * lalu[1][2] + lalu[1][1]) / ax * 540; rangkum.laju += a; rangkum.lajuMaks = std::max(rangkum.lajuMaks, (float) a); }
            // Seluruh selisihnya dilakukan dengan memutar kamera khayalnya; geserannya sendiri diikuti sepenuhnya
            j.v = (q0 * dariPutaran({-s * e[1], s * e[0], e[2]})).normal();
            geser(kini, j.gx, j.gy);
            if (i < banyak) j.simpan(kini, false);
        }
        b.ox = float(b.px - b.jx); b.oy = float(b.py - b.jy);
        b.oxGanti = float(b.pxGanti - b.jx); b.oyGanti = float(b.pyGanti - b.jy);
        b.jalurX = b.jalurY = 0;
        const float terpakai = (float) std::max(std::fabs(e[0]) / std::max(ruangX, 1e-6), std::fabs(e[1]) / std::max(ruangY, 1e-6));
        rangkum.n++; rangkum.ruang += terpakai; rangkum.ruangMaks = std::max(rangkum.ruangMaks, terpakai); rangkum.gagal += !b.terukur;
        Q akhir = j.v;
        if (b.tampil != b.t) {
            // Bingkai pengisi ditahan di tepi yang sama dengan bingkai asli yang seharusnya ada pada saat itu
            Bingkai d = b;
            d.id = -9;
            d.ox = d.oy = d.gx = d.gy = 0;
            d.t = std::min(b.tampil, terbaru() - geserWaktu);
            const Q asli = arah(d.t + geserWaktu);
            Hasil x;
            isi(d, akhir, ax, ay, x);
            if (pakai(x, d) > 0.999f) akhir = antara(akhir, asli, cariIkut(d, akhir, asli, Q{}, false, ax, ay, x));
        }
        isi(b, akhir, ax, ay, h);
        Bingkai a = b;
        if (b.adaGanti && pakai(h, b) > 0.985f) {
            a.t = b.tGanti;
            a.gx = b.gxGanti; a.gy = b.gyGanti;
            a.ox = b.oxGanti; a.oy = b.oyGanti;
            a.hx = b.luasGanti[0]; a.hy = b.luasGanti[1]; a.lx = b.luasGanti[2]; a.ly = b.luasGanti[3];
            Hasil lain;
            isi(a, akhir, ax, ay, lain);
            if (pakai(lain, a) < pakai(h, b)) { h = lain; h.ganti = true; } else a = b;
        }
        // Pengaman terakhir: tepi gambar tidak boleh terlihat
        if (pakai(h, a) > 0.999f) {
            const Q aman = arah(std::min(a.t + geserWaktu, terbaru()));
            cariIkut(a, akhir, aman, Q{}, false, ax, ay, h);
            kurangiSisa(a, aman, ax, ay, h);
        }
        j.ada = true; j.cara = 1; j.t = tj;
        j.halus = j.v;
        j.simpan(tj, baru);
        return true;
    }
    static constexpr double MUAT = 0.985, MIRING_MAKS = 0.05, BAGIAN_MIRING = 0.3, CADANG_RANA = 0.1;
    Perencana rencana;
    double lx_[Perencana::N], ly_[Perencana::N], sapu_[Perencana::N];

    /**
     * Bingkai yang sudah dihitung untuk layar, dilihat pada zoom [r] kali lebih besar. Letaknya tetap sama persis selama gambarnya cukup.
     * Hanya bila zoomnya melebar sampai tepi gambar akan terlihat, kamera khayalnya ditarik ke tengah secukupnya.
     */
    bool zoomkan(int64_t id, float r, Hasil& h) {
        h.ax /= r; h.ay /= r;
        if (r >= 1) return true;
        std::lock_guard<std::mutex> kk(kunci);
        const Bingkai* p = cari(id);
        if (!p || !jumlah || p->caraLayar == 0) return p != nullptr;
        if (pakai(h, *p) <= 0.985f) return true;
        const bool horizon = p->caraLayar == 2;
        const Q aman = arahJalur(p->t + geserWaktu, horizon, p->miringLayar), miring = dariPutaran({0, 0, p->miringLayar});
        cariIkut(*p, p->layar, aman, miring, horizon, h.ax, h.ay, h);
        kurangiSisa(*p, horizon ? (aman * miring).normal() : aman, h.ax, h.ay, h);
        return true;
    }

    static constexpr int PECAH = 8;
    static constexpr int WMAKS = 7;

    /**
     * Gerakkan kamera khayal selama [dt] detik menuju arah halus [s]. Selama masih jauh dari batas, ia nyaris diam seperti di
     * atas tripod. Makin dekat ke batas, makin ia mengikuti. Ukurannya memakai arah yang sudah halus supaya tidak ikut bergetar.
     */
    void ikuti(const Bingkai& b, Jalur& j, const Q& s, double dt, bool horizon, const Q& putarMiring, float ax, float ay) const {
        auto khayal = [&](const Q& q) { return horizon ? (q * putarMiring).normal() : q; };
        Hasil a;
        a.sapu = 0; a.sisi = b.sisi; a.ax = ax; a.ay = ay;
        float kini, dasar = 0;
        if (horizon) kini = pakaiHorizon(b, khayal(s), khayal(j.v), ax, ay);
        else {
            M3 m = matriks(khayal(s).konj() * khayal(j.v)), pusat = matriks(Q{});
            for (auto& x : a.m) x = m;
            kini = pakai(a, b);
            for (auto& x : a.m) x = pusat;
            dasar = pakai(a, b);
        }
        float n = jepit((kini - dasar) / std::max(0.02f, 1 - dasar), 0.f, 1.f);
        double k = std::min(0.9995, 0.012 + 0.988 * std::pow(halus(0.02f, 0.85f, n), 1.6));
        j.v = antara(j.v, s, 1 - std::pow(1 - k, dt * 30));
        if (horizon) { double y; Q d = datar(j.v, y); j.v = antara(j.v, d, y); }
    }

    /**
     * Untuk layar: gambar yang ditahan seperti di tripod terasa macet di tangan. Selama HP diarahkan pelan pada 3x, dulu ia tertinggal 0,1 sampai
     * 0,26 detik di belakang gambarnya sendiri, ditambah umur gambarnya. Sekarang hanya getarannya yang dibuang: selagi HP dipegang diam
     * selisihnya disusul pelan, dan makin cepat HP-nya diarahkan makin rapat ia diikuti. [dari], [ke] = arah halusnya pada langkah ini.
     */
    static void ikutiLayar(Jalur& j, const Q& dari, const Q& ke, double dt, bool horizon, float ax) {
        const double laju = panjang(keputaran(dari.konj() * ke)) / dt / std::max(ax, 0.01f), a = 1 - std::exp(-(LAJU_LAYAR + IKUT_LAYAR * laju) * dt / PECAH);
        for (int n = 1; n <= PECAH; n++) j.v = antara(j.v, antara(dari, ke, n / double(PECAH)), a);
        if (horizon) { double y; Q d = datar(j.v, y); j.v = antara(j.v, d, y); }
    }

    /** Sama dengan [ikuti], untuk geseran HP: kamera khayalnya nyaris diam, dan makin mengikuti makin jauh ia tertinggal. */
    static void ikutiGeser(Jalur& j, double x, double y, double dt, float batasX, float batasY) {
        const double dariX = j.halusX, dariY = j.halusY;
        for (int n = 1; n <= PECAH; n++) {
            const double f = n / double(PECAH), u = dariX + (x - dariX) * f - j.gx, v = dariY + (y - dariY) * f - j.gy;
            const float jauh = (float) std::hypot(u / std::max(batasX, 1e-5f), v / std::max(batasY, 1e-5f));
            const double k = std::min(0.9995, 0.012 + 0.988 * std::pow(halus(0.02f, 0.85f, jauh), 1.6)), a = 1 - std::pow(1 - k, dt * 30 / PECAH);
            j.gx += u * a; j.gy += v * a;
        }
        j.halusX = x; j.halusY = y;
    }

    /** Mengikuti HP sepenuhnya pun tepinya masih terlihat: yang berlebihan sisa goyangannya. Pakai sebanyak yang muat saja. */
    void kurangiSisa(Bingkai b, const Q& aman, float ax, float ay, Hasil& h) const {
        if (pakai(h, b) <= 0.999f) return;
        float lo = 0, hi = 1;
        for (int i = 0; i < 8; i++) {
            b.sisa = (lo + hi) / 2;
            isi(b, aman, ax, ay, h);
            if (pakai(h, b) > 0.985f) hi = b.sisa; else lo = b.sisa;
        }
        b.sisa = lo;
        isi(b, aman, ax, ay, h);
    }

    /** Bagian terkecil dari gerakan asli yang harus ikut supaya tepi gambar tidak terlihat; [h] diisi hasilnya. */
    float cariIkut(const Bingkai& b, const Q& v, const Q& aman, const Q& putarMiring, bool horizon, float ax, float ay, Hasil& h) const {
        float lo = 0, hi = 1;
        for (int i = 0; i < 8; i++) {
            float x = (lo + hi) / 2;
            Q q = antara(v, aman, x);
            isi(b, horizon ? q * putarMiring : q, ax, ay, h);
            if (pakai(h, b) > 0.985f) lo = x; else hi = x;
        }
        Q q = antara(v, aman, hi);
        isi(b, horizon ? q * putarMiring : q, ax, ay, h);
        return hi;
    }

    /** Pada kunci horizon ruang geraknya bergantung pada kemiringan HP; ukur sebagai sudut terhadap ruang yang tersisa. */
    static float pakaiHorizon(const Bingkai& b, const Q& s, const Q& v, float ax, float ay) {
        V3 r = keputaran(s.konj() * v);
        float jari = std::sqrt(ax * ax + ay * ay), pendek = std::min({b.hx, b.lx, b.hy, b.ly});
        float ruang = std::max(0.03f, pendek - jari * 0.8f);
        return std::sqrt(r.x * r.x + r.y * r.y) / ruang;
    }

    // ---- Sisa goyangan dari gambar ----
    //
    // Giroskop tidak tahu gerakan penstabil lensa (OIS) dan gerakan maju-mundur saat berjalan. Sisa itu
    // diukur dengan membandingkan dua gambar kecil berurutan yang sudah dikoreksi putarannya.

    std::mutex kunciUkur; // hanya untuk pengukuran, supaya giroskop dan GPU tidak ikut menunggu
    std::vector<float> kini = std::vector<float>(CN), lalu = std::vector<float>(CN), kerja = std::vector<float>(CN);
    double tLalu = 0;
    float cxLalu = 0, cyLalu = 0;
    float lajuX = 0, lajuY = 0;     // laju geseran yang terakhir terukur (tangen per detik)
    double letakX = 0, letakY = 0;  // jumlah semua geserannya sejak awal, lihat [Bingkai::px]
    double lepasX = 0, lepasY = 0;  // bagian dari geseran terakhir yang tidak cukup pasti untuk dilawan
    float sisaX = 0, sisaY = 0;     // yang sedang dilawan di layar
    float ragam = 0, derau = 0.001f;
    int lensaLalu = -1;
    float sisiLalu = 0;
    /** Hubungan antara gerak bagian yang tajam dan gerak gambar pada umumnya, lihat [ikutObjek]. */
    struct Objek { double ss = 0, sb = 0, bb = 0; float rx = 0, ry = 0, ux = 0, uy = 0; } objek; // (rx, ry) dan (ux, uy) = rata-rata geraknya
    float kunciObjek = 0;           // 1 = yang dibuat diam benda yang difokuskan, 0 = gambar pada umumnya
    double sxx[NTAU], sxy[NTAU], syy = 0;
    float cocok = 0;
    float penstabilLensa = 0; // 1 = gambar jelas bergerak berbeda dari giroskop, jadi OIS masih bekerja

    void kosongkanUkur() { std::fill(sxx, sxx + NTAU, 0); std::fill(sxy, sxy + NTAU, 0); syy = 0; cocok = 0; }

    /** Buang terang rata-rata di sekitar tiap titik, supaya perubahan pajanan tidak terbaca sebagai gerakan. */
    void tajamkan(const uint8_t* rgba, std::vector<float>& o) {
        static thread_local std::vector<float> a(CN), b(CN);
        for (int i = 0; i < CN; i++) a[i] = rgba[4 * i] * 0.30f + rgba[4 * i + 1] * 0.59f + rgba[4 * i + 2] * 0.11f;
        constexpr int R = 4;
        for (int y = 0; y < CT; y++) {
            float s = 0;
            for (int x = -R; x <= R; x++) s += a[y * CL + std::min(std::max(x, 0), CL - 1)];
            for (int x = 0; x < CL; x++) { b[y * CL + x] = s; s += a[y * CL + std::min(x + R + 1, CL - 1)] - a[y * CL + std::max(x - R, 0)]; }
        }
        for (int x = 0; x < CL; x++) {
            float s = 0;
            for (int y = -R; y <= R; y++) s += b[std::min(std::max(y, 0), CT - 1) * CL + x];
            for (int y = 0; y < CT; y++) { o[y * CL + x] = a[y * CL + x] - s / ((2 * R + 1) * (2 * R + 1)); s += b[std::min(y + R + 1, CT - 1) * CL + x] - b[std::max(y - R, 0) * CL + x]; }
        }
    }

    /**
     * Ukur bingkai yang sudah masuk lewat [tambah]. Boleh terlambat dan dari utas lain: rekaman baru
     * memakainya beberapa bingkai kemudian.
     */
    void ukurNanti(int64_t id, const uint8_t* rgba, float cx, float cy, const uint8_t* peta = nullptr, int pl = 0, int pt = 0) {
        Bingkai b;
        {
            std::lock_guard<std::mutex> k(kunci);
            const Bingkai* p = cari(id);
            if (!p) return;
            b = *p;
            b.sensor = p->sensorAsli;
        }
        float bobot[CN];
        const bool ada = peta && bobotFokus(peta, pl, pt, cx * b.fokus / b.hx, cy * b.fokus / b.hy, bobot);
        ukur(rgba, b, cx, cy, ada ? bobot : nullptr);
        std::lock_guard<std::mutex> k(kunci);
        bagikan(id);
        for (int64_t i = std::max(id + 1, akhirId - NB + 1); i <= akhirId; i++) {
            Bingkai& p = cincin[i % NB];
            if (p.id == i && p.lensa == b.lensa) perkirakan(p); // yang lebih baru memakai ini sampai diukur sendiri
        }
    }

    /**
     * Bagian yang tajam menurut peta fokus Sinematik ([pl] x [pt], dua bita tiap titik, 128 = tajam). [rx], [ry] = luas gambar kecil
     * dibanding penampungnya, yang ditempati peta itu. Mengembalikan false bila yang tajam terlalu sedikit, atau hampir semuanya.
     */
    static bool bobotFokus(const uint8_t* peta, int pl, int pt, float rx, float ry, float* o) {
        float jumlah = 0;
        for (int y = 0; y < CT; y++) for (int x = 0; x < CL; x++) {
            const float u = (((x + 0.5f) * 2 / CL - 1) * rx + 1) * 0.5f * pl, v = (((y + 0.5f) * 2 / CT - 1) * ry + 1) * 0.5f * pt;
            const bool dalam = u >= 0 && v >= 0 && u < pl && v < pt;
            const float w = dalam ? jepit(1.5f - std::fabs(float(peta[2 * (int(v) * pl + int(u))]) - 128) / 24, 0.f, 1.f) : 0;
            o[y * CL + x] = w;
            jumlah += w;
        }
        return jumlah > CN * 0.04f && jumlah < CN * 0.8f;
    }

    /**
     * Gambar kecil CL x CT (baris pertama = atas) seluas (cx, cy) tangen. Dipanggil sebelum [tambah] untuk
     * bingkai yang sama; [b] berisi waktu dan arah bacanya. [fokus] = bobot bagian yang tajam, atau null.
     */
    void ukur(const uint8_t* rgba, const Bingkai& asal, float cx, float cy, const float* fokus = nullptr) {
        std::lock_guard<std::mutex> ku(kunciUkur);
        std::swap(kini, lalu);
        tajamkan(rgba, kini);
        std::unique_lock<std::mutex> kk(kunci);
        Bingkai b = asal;
        float s = 1 / skala[b.lensa & 15];
        cx *= s; cy *= s; b.sensor *= s;
        double t = b.t + geserWaktu, dt = b.t - tLalu;
        lepasX = lepasY = 0;
        bool bisa = lensaLalu == b.lensa && dt > 0.005 && dt < 0.15 && std::fabs(cx / cxLalu - 1) < 0.1f && jumlah > 8;
        if (bisa) {
            // Ke mana tiap titik seharusnya berada pada gambar sebelumnya menurut giroskop, dihitung pada kisi jarang (GX x GY titik)
            float gu[GY][GX], gv[GY][GX];
            for (int i = 0; i < GX; i++) {
                float x = (i / float(GX - 1) * 2 - 1) * cx;
                Q rc = arah(t + b.sapuan * jepit(x * 0.5f / b.sensor, -0.5f, 0.5f));
                for (int j = 0; j < GY; j++) {
                    float y = (1 - j / float(GY - 1) * 2) * cy;
                    V3 d = putar(rc, {x, y, b.sisi});
                    float u = x, v = y;
                    for (int k = 0; k < 2; k++) {
                        V3 p = putar(arah(tLalu + geserWaktu + b.sapuan * jepit(u * 0.5f / b.sensor, -0.5f, 0.5f)).konj(), d);
                        double z = std::max(p.z * b.sisi, 0.05);
                        u = float(p.x / z); v = float(p.y / z);
                    }
                    gu[j][i] = (u / cxLalu + 1) * 0.5f * CL - 0.5f;
                    gv[j][i] = (1 - v / cyLalu) * 0.5f * CT - 0.5f;
                }
            }
            const float dugaX = jepit(float(lajuX * dt) * CL / (2 * cxLalu), -DUGAAN, DUGAAN), dugaY = jepit(float(-lajuY * dt) * CT / (2 * cyLalu), -DUGAAN, DUGAAN);
            float dx = dugaX, dy = dugaY, yakin = 0, bintik = 0, setuju = 0;
            kk.unlock(); // bagian terlama
            kecilkan(kini, kiniKecil); kecilkan(lalu, laluKecil);
            cariSemua(gu, gv, dx, dy, yakin, bintik, setuju);
            if (yakin <= 0 && std::hypot(dugaX, dugaY) > 0.3f) { dx = dy = 0; cariGeseran(gu, gv, GX, GY, dx, dy, yakin, bintik, setuju); } // berhenti mendadak
            const float ox = dx, oy = dy, yakinSemua = yakin;
            if (fokus) ikutObjek(gu, gv, GX, GY, fokus, float(dt), dx, dy, yakin, bintik);
            else kunciObjek *= std::exp(float(-dt / 0.5));
            kk.lock();
            rangkum.kunci = kunciObjek;
            rangkum.nisbah = objek.bb > 1e-6 ? float(objek.sb / objek.bb) : 0;
            rangkum.serupa = objek.ss * objek.bb > 1e-12 ? float(objek.sb / std::sqrt(objek.ss * objek.bb)) : 0;
            // Pakai hasilnya hanya sejauh ia lebih besar daripada kesalahan ukurnya sendiri. Bila giroskop
            // sudah menjelaskan semuanya, yang tersisa hanyalah derau dan sebaiknya diabaikan.
            float f = 1 - std::exp(-dt / 0.6f);
            ragam += (dx * dx + dy * dy - ragam) * f * yakin;
            derau += (2 * bintik + 0.0006f - derau) * f * yakin;
            float pakai = yakin * jepit(1 - 1.6f * derau / std::max(ragam, 1e-6f), 0.f, 1.f);
            float tx = dx * 2 * cxLalu / CL, ty = -dy * 2 * cyLalu / CT;
            lajuX = yakinSemua > 0.5f ? float(ox * 2 * cxLalu / CL / dt) : lajuX * 0.5f;
            lajuY = yakinSemua > 0.5f ? float(-oy * 2 * cyLalu / CT / dt) : lajuY * 0.5f;
            // Gambar lama ditemukan bergeser (tx, ty): geseran baru = geseran lama - itu, dan perlahan kembali ke nol
            float bx, by;
            batasSisa(asal, s, BAGIAN_SISA, bx, by);
            letakX -= tx * pakai; letakY -= ty * pakai;
            lepasX = tx * (yakin - pakai); lepasY = ty * (yakin - pakai);
            sisaX = surutkan(sisaX, bx, dt, tx * pakai);
            sisaY = surutkan(sisaY, by, dt, ty * pakai);
            belajar(b, t, dt, (gu[GY / 2][GX / 2] + ox + 0.5f) / CL * 2 * cxLalu - cxLalu, cyLalu - (gv[GY / 2][GX / 2] + oy + 0.5f) / CT * 2 * cyLalu, setuju > 0.7f ? yakinSemua : 0);
        } else if (lensaLalu != b.lensa) {
            // Gambarnya sedang digeser sebanyak ini. Kalau dibuang sekaligus, seluruh gambar melompat tepat saat lensa berganti.
            const float tersisa = sisiLalu == b.sisi && std::fabs(dt) < 0.5 ? (float) std::exp(-std::fabs(dt) / 0.7) : 0.f;
            sisaX *= tersisa; sisaY *= tersisa;
            kosongkanUkur();
            lajuX = lajuY = 0;
            objek = Objek();
        }
        else { sisaX *= 0.5f; sisaY *= 0.5f; lajuX = lajuY = 0; }
        tLalu = b.t; cxLalu = cx; cyLalu = cy; lensaLalu = b.lensa; sisiLalu = b.sisi;
    }

    /**
     * Sejauh mana sisa goyangan boleh menggeser gambar: sebagian dari tepi yang tidak tampil. Dulu sama untuk semua lensa (0,03), padahal di
     * 3x Sinematik tepinya hanya 0,018. Selama HP digeser di depan benda yang dekat, tepi gambarnya lalu tertarik menjadi garis, dan
     * penstabilnya lepas karena tidak ada arah yang memuat seluruh keluarannya (video 7.4). [s] = 1 / koreksi panjang fokusnya.
     */
    void batasSisa(const Bingkai& b, float s, float bagian, float& x, float& y) const {
        x = y = 0.03f;
        if (b.keluar <= 0) return;
        const float wx = std::min(b.hx, b.lx) / b.fokus, wy = std::min(b.hy, b.ly) / b.fokus, ay = b.keluar, ax = ay * 9 / 16;
        // Kunci horizon memutar keluarannya di dalam lingkaran, jadi yang tersisa hanya di luar lingkaran itu
        const float jari = std::sqrt(ax * ax + ay * ay), rx = caraKini == 2 ? wx - jari : wx - ax, ry = caraKini == 2 ? wy - jari : wy - ay;
        x = jepit(rx * s * bagian, 0.f, 0.03f);
        y = jepit(ry * s * bagian, 0.f, 0.03f);
    }

    /**
     * Sisa goyangan [x] ditambah geseran yang baru terukur, lalu perlahan kembali ke nol. Makin dekat ke [batas] makin cepat kembalinya,
     * sehingga gambarnya mulai mengikuti HP yang terus digeser, tetapi getarannya tetap diredam.
     */
    static float surutkan(float x, float batas, double dt, float geseran) {
        if (batas < 1e-5f) return 0;
        const float n = std::min(1.f, std::fabs(x) / batas);
        return jepit(x * (float) std::exp(-dt * (1 / 0.7 + LAJU_SURUT * n * n * n * n)) - geseran, -batas, batas);
    }

    static float contoh(const std::vector<float>& s, float x, float y) {
        int x0 = (int) x, y0 = (int) y;
        float a = x - x0, b = y - y0;
        const float* p = s.data() + y0 * CL + x0;
        return (p[0] * (1 - a) + p[1] * a) * (1 - b) + (p[CL] * (1 - a) + p[CL + 1] * a) * b;
    }

    /**
     * Cari geseran (dx, dy) titik yang belum dijelaskan giroskop, mulai dari dugaan (dx, dy) dan tidak lebih dari 3 titik darinya. Dugaannya
     * laju geseran sebelumnya: selama HP digeser di depan benda dekat pada 3x, satu gambar yang hilang sudah menggandakan geserannya, dan
     * tanpa dugaan pengukurnya menyerah.
     */
    void cariGeseran(const float gu[][7], const float gv[][7], int gx, int gy, float& dx, float& dy, float& yakin, float& bintik, float& setuju, const float* bobot = nullptr, float* meleset = nullptr) {
        const float dugaX = dx, dugaY = dy;
        constexpr double KORELASI = 12; // titik yang bertetangga tidak saling bebas
        constexpr int PX = 6, PY = 8, P = PX * PY;
        for (int putaran = 0; putaran < 8; putaran++) {
            double hxx[P] = {}, hxy[P] = {}, hyy[P] = {}, bx[P] = {}, by[P] = {}, galat[P] = {}, beda[P] = {}, tenaga[P] = {};
            int n[P] = {};
            for (int y = 3; y < CT - 3; y++) {
                float fy = (y + 0.5f) / CT * (gy - 1); // kisinya membentang dari tepi ke tepi, bukan dari tengah titik pertama
                int j = std::min((int) fy, gy - 2);
                fy -= j;
                for (int x = 3; x < CL - 3; x++) {
                    if (bobot && bobot[y * CL + x] < 0.5f) continue;
                    float fx = (x + 0.5f) / CL * (gx - 1);
                    int i = std::min((int) fx, gx - 2);
                    fx -= i;
                    float u = (gu[j][i] * (1 - fx) + gu[j][i + 1] * fx) * (1 - fy) + (gu[j + 1][i] * (1 - fx) + gu[j + 1][i + 1] * fx) * fy + dx;
                    float v = (gv[j][i] * (1 - fx) + gv[j][i + 1] * fx) * (1 - fy) + (gv[j + 1][i] * (1 - fx) + gv[j + 1][i + 1] * fx) * fy + dy;
                    if (u < 1.5f || v < 1.5f || u > CL - 3.5f || v > CT - 3.5f) continue;
                    float ix = (contoh(lalu, u + 1, v) - contoh(lalu, u - 1, v)) * 0.5f, iy = (contoh(lalu, u, v + 1) - contoh(lalu, u, v - 1)) * 0.5f;
                    float e = kini[y * CL + x] - contoh(lalu, u, v), w = 1 / (1 + e * e * 0.004f);
                    if (bobot) w *= bobot[y * CL + x];
                    int q = y * PY / CT * PX + x * PX / CL;
                    hxx[q] += w * ix * ix; hxy[q] += w * ix * iy; hyy[q] += w * iy * iy;
                    bx[q] += w * ix * e; by[q] += w * iy * e; galat[q] += w * e * e; n[q]++;
                    beda[q] += e * e; tenaga[q] += kini[y * CL + x] * kini[y * CL + x];
                }
            }
            // Tiap petak memberi suara. Petak yang isinya bergerak sendiri (orang, kendaraan) akan menyimpang
            // dari yang lain lalu diabaikan. Tepi gambar lebih sering berisi latar, jadi suaranya lebih besar.
            double X = 0, Y = 0;
            for (int ulang = 0; ulang < 5; ulang++) {
                double a = 0, b = 0, c = 0, p = 0, q = 0, sisa = 0, banyak = 0, semua = 0, cocokPetak = 0, salah = 0, isinya = 1e-3;
                if (meleset && !ulang) { double u = 0, v = 1e-3; for (int k = 0; k < P; k++) { u += beda[k]; v += tenaga[k]; } *meleset = float(u / v); }
                for (int k = 0; k < P; k++) if (n[k] > 40) {
                    double redam = 30 * n[k], det = (hxx[k] + redam) * (hyy[k] + redam) - hxy[k] * hxy[k];
                    double ux = ((hyy[k] + redam) * bx[k] - hxy[k] * by[k]) / det, uy = ((hxx[k] + redam) * by[k] - hxy[k] * bx[k]) / det;
                    // Mula-mula terhadap letaknya yang sekarang. Sampai 8.0 terhadap dugaan awalnya: begitu hitungannya berjalan 1,8 titik ke
                    // letak yang benar, semua petaknya dibuang, dan geseran yang sudah ditemukan malah dianggap tidak terukur
                    double jauh = ulang ? std::hypot(ux - X, uy - Y) : std::hypot(ux, uy) * 0.5;
                    double w = jauh > 0.9 ? 0 : (1 - jauh * jauh / 0.81) * (1 - jauh * jauh / 0.81);
                    int kx = k % PX, ky = k / PX;
                    if (!bobot && (kx == 0 || kx == PX - 1 || ky == 0 || ky == PY - 1)) w *= 1.6;
                    a += w * hxx[k]; b += w * hxy[k]; c += w * hyy[k]; p += w * bx[k]; q += w * by[k];
                    sisa += w * galat[k]; banyak += w * n[k]; semua += n[k]; salah += w * beda[k]; isinya += w * tenaga[k];
                    cocokPetak += jauh < 0.35 ? n[k] : 0;
                }
                if (banyak < 400) { yakin = 0; return; }
                double redam = 6 * banyak, det = (a + redam) * (c + redam) - b * b;
                X = ((c + redam) * p - b * q) / det;
                Y = ((a + redam) * q - b * p) / det;
                // Makin banyak pola dibanding bintik, makin dipercaya
                double kecil = (a + c) / 2 - std::sqrt((a - c) * (a - c) / 4 + b * b);
                yakin = jepit(float(kecil / (kecil + 0.12 * sisa + 2 * banyak)), 0.f, 1.f);
                // Dua gambar yang tidak sejajar berbeda sebesar kira-kira dua kali isinya sendiri: polanya jelas, tetapi letaknya keliru
                yakin *= 1 - halus(0.9f, 1.5f, float(salah / isinya));
                setuju = float(cocokPetak / semua);
                bintik = float(KORELASI * sisa / banyak / std::max(kecil, 1e-3));
            }
            dx = jepit(dx + (float) X, dugaX - 3, dugaX + 3);
            dy = jepit(dy + (float) Y, dugaY - 3, dugaY + 3);
            if (X * X + Y * Y < 1e-6) break;
        }
        if (std::fabs(dx - dugaX) > 2.8f || std::fabs(dy - dugaY) > 2.8f) yakin = 0;
        yakin = halus(0.15f, 0.5f, yakin);
    }

    /**
     * [cariGeseran] dari dugaan (dx, dy), dan bila [cariKasar] mengusulkan tempat lain, dari sana juga. Usulannya baru dipakai kalau pada gambar
     * yang rinci ia jelas lebih cocok: pada pola yang rapat, garis lurus, dan tembok polos yang tersisa di gambar kecilnya hanya bintik.
     */
    void cariSemua(const float gu[][7], const float gv[][7], float& dx, float& dy, float& yakin, float& bintik, float& setuju, const float* bobot = nullptr) {
        float x = dx, y = dy, beda = 9, lain = 9, k = 0, d = bintik, s = setuju;
        const bool usul = cariKasar(gu, gv, x, y, bobot) && std::hypot(x - dx, y - dy) > 1.5f;
        cariGeseran(gu, gv, GX, GY, dx, dy, yakin, bintik, setuju, bobot, &beda);
        if (!usul) return;
        cariGeseran(gu, gv, GX, GY, x, y, k, d, s, bobot, &lain);
        if (k <= 0 || lain > beda * (yakin > 0 ? 0.7f : 1.2f)) return; // tebakan yang mentok di batas pencariannya bisa saja sudah cocok
        dx = x; dy = y; yakin = k; bintik = d; setuju = s;
    }

    /**
     * Di Sinematik yang dilihat orang adalah benda yang difokuskan. Pada 3x, benda dekat bergerak beberapa kali lebih jauh daripada latarnya
     * setiap kali HP bergeser, sedangkan suara terbanyak di [cariGeseran] biasanya milik latar: latarnya diam dan bendanya bergoyang. Jadi
     * bila bendanya memang diam di tempatnya, yang dilawan geraknya sendiri. Tandanya, getarannya selalu sebanding dengan getaran latarnya.
     * Orang yang bergerak sendiri tidak begitu; mengikutinya akan membuat latarnya yang bergoyang.
     */
    void ikutObjek(const float gu[][7], const float gv[][7], int gx, int gy, const float* fokus, float dt, float& dx, float& dy, float& yakin, float& bintik) {
        const float nisbah = objek.bb > 1e-6 ? jepit(float(objek.sb / objek.bb), 0.2f, 8.f) : 1.f;
        const float kali = 1 + (nisbah - 1) * kunciObjek, langkah = dt * 30; // geraknya dibandingkan sebagai laju, supaya bingkai yang hilang tidak mengacaukannya
        float ox = dx * kali, oy = dy * kali, y = 0, d = bintik, setuju = 0;
        cariSemua(gu, gv, ox, oy, y, d, setuju, fokus);
        if (y <= 0) { ox = objek.ux * langkah; oy = objek.uy * langkah; cariGeseran(gu, gv, gx, gy, ox, oy, y, d, setuju, fokus); }
        const float lupa = std::exp(-dt / 1.2f), f = 1 - std::exp(-dt / 0.3f);
        objek.ss *= lupa; objek.sb *= lupa; objek.bb *= lupa;
        if (y > 0.5f && yakin > 0.5f) {
            // Hanya getarannya yang dibandingkan: HP yang digeser terus membuat keduanya tampak sejalan walau bendanya bergerak sendiri
            const float ax = ox / langkah, ay = oy / langkah, cx = dx / langkah, cy = dy / langkah;
            objek.ux += (ax - objek.ux) * f; objek.uy += (ay - objek.uy) * f;
            objek.rx += (cx - objek.rx) * f; objek.ry += (cy - objek.ry) * f;
            const double sx = ax - objek.ux, sy = ay - objek.uy, bx = cx - objek.rx, by = cy - objek.ry;
            objek.ss += sx * sx + sy * sy; objek.sb += sx * bx + sy * by; objek.bb += bx * bx + by * by;
        }
        if (objek.ss + objek.bb > 0.05) { // di bawah itu tidak ada yang bisa dibandingkan
            const float serupa = objek.sb > 0 ? float(objek.sb / std::sqrt(objek.ss * objek.bb + 1e-9)) : 0;
            kunciObjek += (halus(0.86f, 0.95f, serupa) - kunciObjek) * (1 - std::exp(-dt / 0.5f));
        }
        if (kunciObjek < 0.01f) return;
        if (y <= 0.5f) { ox = dx * nisbah; oy = dy * nisbah; y = yakin; d = bintik * nisbah * nisbah; } // sekali ini tidak terukur sendiri
        else if (yakin <= 0) { dx = ox; dy = oy; }
        dx += (ox - dx) * kunciObjek; dy += (oy - dy) * kunciObjek; yakin += (y - yakin) * kunciObjek; bintik += (d - bintik) * kunciObjek;
    }

    static constexpr int GX = 7, GY = 9;
    static constexpr int KECIL = 4, KL = CL / KECIL, KT = CT / KECIL, KR = 8;
    std::vector<float> kiniKecil = std::vector<float>(KL * KT), laluKecil = std::vector<float>(KL * KT);
    static void kecilkan(const std::vector<float>& s, std::vector<float>& o) {
        for (int y = 0; y < KT; y++) for (int x = 0; x < KL; x++) {
            float j = 0;
            for (int v = 0; v < KECIL; v++) for (int u = 0; u < KECIL; u++) j += s[(y * KECIL + v) * CL + x * KECIL + u];
            o[y * KL + x] = j / (KECIL * KECIL);
        }
        // Diratakan sekali lagi, supaya puncak yang jatuh di antara dua titik tidak kalah tinggi daripada pengulangan polanya
        for (int y = 0; y < KT; y++) { float a = o[y * KL]; for (int x = 0; x < KL; x++) { const float b = o[y * KL + x], c = o[y * KL + std::min(x + 1, KL - 1)]; o[y * KL + x] = (a + 2 * b + c) / 4; a = b; } }
        for (int x = 0; x < KL; x++) { float a = o[x]; for (int y = 0; y < KT; y++) { const float b = o[y * KL + x], c = o[std::min(y + 1, KT - 1) * KL + x]; o[y * KL + x] = (a + 2 * b + c) / 4; a = b; } }
    }

    /**
     * Usulan geseran selain dugaan (dx, dy), dengan mencoba semuanya sampai 32 titik pada gambar seperempat ukuran. [cariGeseran] hanya sanggup
     * membetulkan 3 titik. Dugaannya laju sebelumnya, dan sampai 8.0 pencarian ini baru dilakukan sesudah ia menyerah. HP yang digerakkan
     * mendadak di depan benda dekat pada 3x berubah laju 4 sampai 7 titik dalam satu gambar, dan pencarian di dekat tebakan yang keliru
     * sering tetap "menemukan" sesuatu: ukurannya lalu meleset sampai 130 piksel, tepat pada saat gambarnya paling perlu dibuat halus
     * (video 8.0). [bobot] = hanya bagian yang difokuskan.
     *
     * Ubin, keyboard, dan kerai cocok di beberapa tempat sekaligus. Selama tebakannya sendiri masih cocok, tebakannya yang dipakai. Kalau
     * tidak, yang dipilih hanya tempat yang jauh lebih dekat daripada semua tempat lain yang sama cocoknya.
     */
    bool cariKasar(const float gu[][7], const float gv[][7], float& dx, float& dy, const float* bobot = nullptr) const {
        constexpr int PL = KL + 2 * KR, PT = KT + 2 * KR, D = 2 * KR + 1;
        // Gambar sebelumnya sekali diputar menurut giroskop, dengan tepi selebar pencariannya; sesudah itu tiap geseran cukup perkalian
        float putar[PL * PT], ada[PL * PT], w[KL * KT];
        for (int y = 0; y < PT; y++) for (int x = 0; x < PL; x++) {
            const float fx = (x - KR + 0.5f) / KL * 6, fy = (y - KR + 0.5f) / KT * 8;
            const int p = std::min(std::max((int) std::floor(fx), 0), 5), q = std::min(std::max((int) std::floor(fy), 0), 7);
            const float s = fx - p, t = fy - q;
            const float u = ((gu[q][p] * (1 - s) + gu[q][p + 1] * s) * (1 - t) + (gu[q + 1][p] * (1 - s) + gu[q + 1][p + 1] * s) * t + 0.5f) / KECIL - 0.5f;
            const float v = ((gv[q][p] * (1 - s) + gv[q][p + 1] * s) * (1 - t) + (gv[q + 1][p] * (1 - s) + gv[q + 1][p + 1] * s) * t + 0.5f) / KECIL - 0.5f;
            const bool dalam = u >= 0 && v >= 0 && u < KL - 1 && v < KT - 1;
            ada[y * PL + x] = dalam; putar[y * PL + x] = 0;
            if (!dalam) continue;
            const int x0 = (int) u, y0 = (int) v;
            const float c = u - x0, d = v - y0, *a = laluKecil.data() + y0 * KL + x0;
            putar[y * PL + x] = (a[0] * (1 - c) + a[1] * c) * (1 - d) + (a[KL] * (1 - c) + a[KL + 1] * c) * d;
        }
        float semua = 0;
        for (int y = 0; y < KT; y++) for (int x = 0; x < KL; x++) {
            float j = 1;
            if (bobot) { j = 0; for (int v = 0; v < KECIL; v++) for (int u = 0; u < KECIL; u++) j += bobot[(y * KECIL + v) * CL + x * KECIL + u]; j /= KECIL * KECIL; if (j < 0.4f) j = 0; }
            w[y * KL + x] = j; semua += j;
        }
        if (semua < 25) return false;
        float nilai[D][D], tinggi = -1;
        for (int j = 0; j < D; j++) for (int i = 0; i < D; i++) {
            float ab = 0, aa = 1e-3f, bb = 1e-3f, n = 0;
            for (int y = 0; y < KT; y++) {
                const float *k = kiniKecil.data() + y * KL, *m = putar + (y + j) * PL + i, *o = ada + (y + j) * PL + i, *b = w + y * KL;
                for (int x = 0; x < KL; x++) { const float c = b[x] * o[x]; ab += c * k[x] * m[x]; aa += c * k[x] * k[x]; bb += c * m[x] * m[x]; n += c; }
            }
            nilai[j][i] = n < semua * 0.35f ? -1.f : ab / std::sqrt(aa * bb);
            tinggi = std::max(tinggi, nilai[j][i]);
        }
        if (tinggi < 0.35f) return false;
        const float tx = dx / KECIL + KR, ty = dy / KECIL + KR;
        auto jauh = [&](int i, int j) { return std::hypot(i - tx, j - ty); };
        // Titik terdekat yang cocok, di tebakannya sendiri dengan syarat yang lebih ringan
        int bx = -1, by = -1;
        for (int j = 0; j < D; j++) for (int i = 0; i < D; i++)
            if (nilai[j][i] >= tinggi * (jauh(i, j) < 1.5f ? COCOK_TEBAKAN : COCOK_LAIN) && (bx < 0 || (jauh(i, j) < 1.5f && jauh(bx, by) < 1.5f ? nilai[j][i] > nilai[by][bx] : jauh(i, j) < jauh(bx, by)))) { bx = i; by = j; }
        if (bx < 0) return false;
        // Semua yang tersambung dengannya adalah puncak yang sama
        bool sama[D][D] = {};
        int antre[D * D], isi = 0;
        sama[by][bx] = true; antre[isi++] = by * D + bx;
        for (int k = 0; k < isi; k++) {
            const int y = antre[k] / D, x = antre[k] % D;
            for (int j = std::max(0, y - 1); j <= std::min(D - 1, y + 1); j++) for (int i = std::max(0, x - 1); i <= std::min(D - 1, x + 1); i++)
                if (!sama[j][i] && nilai[j][i] >= tinggi * COCOK_LAIN) { sama[j][i] = true; antre[isi++] = j * D + i; }
        }
        if (jauh(bx, by) >= 1.5f) for (int j = 0; j < D; j++) for (int i = 0; i < D; i++)
            if (!sama[j][i] && nilai[j][i] >= tinggi * COCOK_LAIN && jauh(i, j) < 2 * jauh(bx, by) + 1) return false; // polanya berulang
        // Garis lurus cocok di sepanjang arahnya sendiri: di sana tidak ada yang bisa diketahui
        int kiri = D, kanan = 0, atas = D, bawah = 0;
        for (int k = 0; k < isi; k++) { const int y = antre[k] / D, x = antre[k] % D; kiri = std::min(kiri, x); kanan = std::max(kanan, x); atas = std::min(atas, y); bawah = std::max(bawah, y); }
        if (std::max(kanan - kiri, bawah - atas) > D / 2) return false;
        // Naik ke puncaknya
        for (int k = 0; k < D; k++) {
            int nx = bx, ny = by;
            for (int j = std::max(0, by - 1); j <= std::min(D - 1, by + 1); j++) for (int i = std::max(0, bx - 1); i <= std::min(D - 1, bx + 1); i++)
                if (nilai[j][i] > nilai[ny][nx]) { nx = i; ny = j; }
            if (nilai[ny][nx] < nilai[by][bx] + tinggi * 0.02f) break;
            bx = nx; by = ny;
        }
        if (bx == 0 || by == 0 || bx == D - 1 || by == D - 1) return false;
        auto puncak = [](float p, float q, float r) { const float m = p + r - 2 * q; return m < -1e-6f ? jepit((p - r) / (2 * m), -0.5f, 0.5f) : 0.f; };
        const float x = KECIL * (bx - KR + puncak(nilai[by][bx - 1], nilai[by][bx], nilai[by][bx + 1])), y = KECIL * (by - KR + puncak(nilai[by - 1][bx], nilai[by][bx], nilai[by + 1][bx]));
        dx = x; dy = y;
        return true;
    }
    static constexpr float COCOK_TEBAKAN = 0.7f, COCOK_LAIN = 0.8f;

    /** Bandingkan gerakan gambar dengan giroskop untuk mengetahui selisih jam dan panjang fokus sebenarnya. */
    void belajar(const Bingkai& b, double t, double dt, float px, float py, float yakin) {
        if (yakin < 0.5f) return;
        const double lupa = std::exp(-dt / 8);
        syy = syy * lupa + px * px + py * py;
        int baik = 0;
        double nilai = -1;
        for (int k = 0; k < NTAU; k++) {
            double g = (k - NTAU / 2) * LTAU - geserWaktu; // selisih mutlak yang dicoba
            V3 p = putar(arah(t - dt + g).konj(), putar(arah(t + g), {0, 0, b.sisi}));
            double z = std::max(p.z * b.sisi, 0.05), x = p.x / z, y = p.y / z;
            sxx[k] = sxx[k] * lupa + x * x + y * y;
            sxy[k] = sxy[k] * lupa + x * px + y * py;
            double c = sxx[k] > 1e-9 && syy > 1e-9 ? sxy[k] / std::sqrt(sxx[k] * syy) : 0;
            if (c > nilai) { nilai = c; baik = k; }
        }
        cocok = (float) nilai;
        if (syy < 0.002) return;
        penstabilLensa += ((nilai < 0.88 ? 1 : 0) - penstabilLensa) * (float) std::min(1.0, dt / 0.8);
        if (nilai < 0.85) return; // belum cukup gerakan, atau penstabil lensa masih bekerja
        double tau = (baik - NTAU / 2) * LTAU;
        if (baik > 0 && baik < NTAU - 1) {
            auto c = [&](int k) { return sxy[k] / std::sqrt(sxx[k] * syy); };
            double p = c(baik - 1), q = c(baik + 1), m = p + q - 2 * nilai;
            if (m < -1e-9) tau += LTAU * jepit(float((p - q) / (2 * m)), -0.5f, 0.5f);
        }
        geserWaktu += (tau - geserWaktu) * std::min(1.0, dt / 1.5);
        if (syy < 0.01 || nilai < 0.95) return;
        // Selisih yang lebih besar daripada ini bukan panjang fokusnya: HP yang digeser sambil diputar di depan benda dekat juga membuat
        // gambarnya bergerak lebih cepat atau lebih lambat daripada giroskop, dan hasil belajarnya diingat untuk rekaman berikutnya
        if (std::fabs(sxy[baik] / sxx[baik] - 1) > 0.06) return;
        float& s = skala[b.lensa & 15];
        s = jepit(s * (1 + float((sxy[baik] / sxx[baik] - 1) * std::min(1.0, dt / 3))), 0.96f, 1.04f);
    }
};

struct Alat { Stabil s; Jalur jalur[2]; Hasil hasil[2]; };

} // namespace

extern "C" {
void* stabil_buat() { return new Alat(); }
void stabil_hapus(void* a) { delete (Alat*) a; }
void stabil_giroskop(void* a, int64_t t, float x, float y, float z) { ((Alat*) a)->s.giroskop(t * 1e-9, {x, y, z}); }
void stabil_percepatan(void* a, int64_t t, float x, float y, float z) { ((Alat*) a)->s.percepatan(t * 1e-9, {x, y, z}); }

// d: {t, tampil, sapuan} detik; f: {hx, hy, lx, ly, sensor, sisi, setengah tinggi keluaran atau 0}; gambar kecil boleh kosong
void stabil_bingkai(void* a, int64_t id, const double* d, const float* f, int lensa, const uint8_t* kecil, float cx, float cy) {
    Bingkai b;
    b.id = id; b.t = d[0]; b.tampil = d[1]; b.sapuan = (float) d[2];
    b.hx = f[0]; b.hy = f[1]; b.lx = f[2]; b.ly = f[3]; b.sensor = f[4]; b.sisi = f[5]; b.keluar = f[6]; b.lensa = lensa;
    Stabil& s = ((Alat*) a)->s;
    if (kecil) s.ukur(kecil, b, cx, cy);
    s.tambah(b);
    if (kecil) { std::lock_guard<std::mutex> k(s.kunci); s.bagikan(id); }
}

void stabil_ukur(void* a, int64_t id, const uint8_t* kecil, float cx, float cy) { ((Alat*) a)->s.ukurNanti(id, kecil, cx, cy); }
/** [peta] = peta fokus Sinematik bingkai itu ([l] x [t], baris pertama = atas), lihat [Stabil::ikutObjek]. */
void stabil_ukur_fokus(void* a, int64_t id, const uint8_t* kecil, float cx, float cy, const uint8_t* peta, int l, int t) { ((Alat*) a)->s.ukurNanti(id, kecil, cx, cy, peta, l, t); }

/** Gambar cadangan untuk bingkai pengisi: waktu potretnya dan {hx, hy, lx, ly}. */
void stabil_ganti(void* a, int64_t id, double waktu, const float* f) {
    Stabil& s = ((Alat*) a)->s;
    std::lock_guard<std::mutex> k(s.kunci);
    Bingkai* b = const_cast<Bingkai*>(s.cari(id));
    if (!b) return;
    b->adaGanti = true;
    b->tGanti = waktu;
    for (int i = 0; i < 4; i++) b->luasGanti[i] = f[i] * b->fokus;
}

/**
 * Bingkai pengisi: isi gambar yang dipinjamnya digeser (x, y) tangen, dan gambar cadangannya (hx, hy). [asal] = gambarnya milik bingkai
 * sekian nomor sesudah ini, supaya sisa goyangannya ikut yang itu; 0 = dari bingkai sebelumnya. [asalGanti] sama, untuk cadangannya.
 */
void stabil_geser(void* a, int64_t id, float x, float y, float hx, float hy, int asal, int asalGanti) {
    Stabil& s = ((Alat*) a)->s;
    std::lock_guard<std::mutex> k(s.kunci);
    Bingkai* b = const_cast<Bingkai*>(s.cari(id));
    if (!b) return;
    b->gx = x * b->fokus; b->gy = y * b->fokus; b->gxGanti = hx * b->fokus; b->gyGanti = hy * b->fokus; b->pengisi = true; b->asal = asal; b->asalGanti = asalGanti;
}

// jalur 0 = layar, 1 = rekaman. o: 9 matriks 3x3 (baris demi baris), lalu {sapu, hx, hy, sisi, ax, ay, memakai gambar cadangan}
bool stabil_hitung(void* a, int jalur, int64_t id, int cara, float miring, float depan, float ax, float ay, float* o) {
    Alat& t = *(Alat*) a;
    Hasil h;
    if (!t.s.hitung(id, t.jalur[jalur], cara, miring, depan, ax, ay, h)) return false;
    { std::lock_guard<std::mutex> k(t.s.kunci); t.hasil[jalur] = h; }
    for (int k = 0; k < BARIS; k++) memcpy(o + 9 * k, h.m[k].m, sizeof h.m[k].m);
    const float r[7] = {h.sapu, h.hx, h.hy, h.sisi, h.ax, h.ay, h.ganti ? 1.f : 0.f};
    memcpy(o + 9 * BARIS, r, sizeof r);
    return true;
}
// Hasil hitungan jalur layar [dari] untuk bingkai [id], pada zoom [r] kali lebih besar. Boleh dipanggil dari utas lain.
bool stabil_zoomkan(void* a, int64_t id, float r, const float* dari, float* o) {
    Hasil h;
    for (int k = 0; k < BARIS; k++) memcpy(h.m[k].m, dari + 9 * k, sizeof h.m[k].m);
    const float* e = dari + 9 * BARIS;
    h.sapu = e[0]; h.hx = e[1]; h.hy = e[2]; h.sisi = e[3]; h.ax = e[4]; h.ay = e[5]; h.ganti = e[6] > 0.5f;
    const bool ada = ((Alat*) a)->s.zoomkan(id, r, h);
    for (int k = 0; k < BARIS; k++) memcpy(o + 9 * k, h.m[k].m, sizeof h.m[k].m);
    const float x[7] = {h.sapu, h.hx, h.hy, h.sisi, h.ax, h.ay, e[6]};
    memcpy(o + 9 * BARIS, x, sizeof x);
    return ada;
}
/**
 * Keadaan jalur rekaman sejak dipanggil terakhir kali: {bingkai, ruang geser yang terpakai rata-rata dan paling banyak, perubahan laju gambarnya
 * rata-rata dan paling besar (piksel tiap bingkai pada lebar 1080), seberapa kuat benda yang difokuskan yang diikuti, geraknya dibanding latarnya,
 * keserupaannya, bingkai yang geserannya belum terukur}.
 */
void stabil_rangkum(void* a, float* k) {
    Stabil& s = ((Alat*) a)->s;
    std::lock_guard<std::mutex> kk(s.kunci);
    const auto r = s.rangkum;
    const float n = std::max(1.f, r.n);
    const float h[9] = {r.n, r.ruang / n, r.ruangMaks, r.laju / n, r.lajuMaks, r.kunci, r.nisbah, r.serupa, r.gagal};
    memcpy(k, h, sizeof h);
    s.rangkum = Stabil::Rangkum();
    s.rangkum.kunci = r.kunci; s.rangkum.nisbah = r.nisbah; s.rangkum.serupa = r.serupa;
}
void stabil_ulang(void* a, int jalur) { ((Alat*) a)->jalur[jalur].ada = false; }

// Titik pada keluaran (0..1 dari kiri atas) menjadi titik pada penampung (0..1 dari kiri atas), dan sebaliknya
void stabil_petakan(void* a, float* p) {
    std::lock_guard<std::mutex> k(((Alat*) a)->s.kunci);
    const Hasil& h = ((Alat*) a)->hasil[0];
    if (!h.ada) return;
    float u, v;
    Stabil::petakan(h, (p[0] * 2 - 1) * h.ax, (1 - p[1] * 2) * h.ay, u, v);
    p[0] = (u / h.hx + 1) / 2;
    p[1] = (1 - v / h.hy) / 2;
}
void stabil_balikkan(void* a, float* p) {
    std::lock_guard<std::mutex> k(((Alat*) a)->s.kunci);
    const Hasil& h = ((Alat*) a)->hasil[0];
    if (!h.ada) return;
    float x = (p[0] * 2 - 1) * h.hx, y = (1 - p[1] * 2) * h.hy, gx = x, gy = y;
    for (int i = 0; i < 12; i++) { float u, v; Stabil::petakan(h, gx, gy, u, v); gx += (x - u) * 0.8f; gy += (y - v) * 0.8f; }
    p[0] = (gx / h.ax + 1) / 2;
    p[1] = (1 - gy / h.ay) / 2;
}
void stabil_ingat(void* a, int lensa, float jam, float skala) { Stabil& s = ((Alat*) a)->s; std::lock_guard<std::mutex> k(s.kunci); s.geserWaktu = jepit(jam, -20.f, 20.f) / 1000; s.skala[lensa & 15] = jepit(skala, 0.96f, 1.04f); }
// {selisih jam (ms), kecocokan, skala fokus, geseran x, geseran y, sampel giroskop per detik}
void stabil_keadaan(void* a, int lensa, float* k) {
    Stabil& s = ((Alat*) a)->s;
    std::lock_guard<std::mutex> kk(s.kunci);
    k[0] = float(s.geserWaktu * 1000); k[1] = s.cocok; k[2] = s.skala[lensa & 15]; k[3] = s.sisaX; k[4] = s.sisaY;
    int64_t n = std::min<int64_t>(s.jumlah - 1, 400);
    k[5] = n > 0 ? float(n / (s.qt[(s.jumlah - 1) % s.NQ] - s.qt[(s.jumlah - 1 - n) % s.NQ])) : 0;
}
}

#ifdef __ANDROID__
#include <jni.h>
#define FN(nama) Java_id_tjktskamuda_kamerav60pro_IntiStabil_##nama
extern "C" {
JNIEXPORT jlong JNICALL FN(buat)(JNIEnv*, jobject) { return (jlong) stabil_buat(); }
JNIEXPORT void JNICALL FN(hapus)(JNIEnv*, jobject, jlong a) { stabil_hapus((void*) a); }
JNIEXPORT void JNICALL FN(giroskop)(JNIEnv*, jobject, jlong a, jlong t, jfloat x, jfloat y, jfloat z) { stabil_giroskop((void*) a, t, x, y, z); }
JNIEXPORT void JNICALL FN(percepatan)(JNIEnv*, jobject, jlong a, jlong t, jfloat x, jfloat y, jfloat z) { stabil_percepatan((void*) a, t, x, y, z); }
JNIEXPORT void JNICALL FN(bingkai)(JNIEnv* env, jobject, jlong a, jlong id, jdoubleArray d, jfloatArray f, jint lensa, jobject kecil, jfloat cx, jfloat cy) {
    double dd[3];
    float ff[7];
    env->GetDoubleArrayRegion(d, 0, 3, dd);
    env->GetFloatArrayRegion(f, 0, 7, ff);
    stabil_bingkai((void*) a, id, dd, ff, lensa, kecil ? (const uint8_t*) env->GetDirectBufferAddress(kecil) : nullptr, cx, cy);
}
JNIEXPORT void JNICALL FN(ukur)(JNIEnv* env, jobject, jlong a, jlong id, jobject kecil, jfloat cx, jfloat cy) { stabil_ukur((void*) a, id, (const uint8_t*) env->GetDirectBufferAddress(kecil), cx, cy); }
JNIEXPORT void JNICALL FN(ukurFokus)(JNIEnv* env, jobject, jlong a, jlong id, jobject kecil, jfloat cx, jfloat cy, jobject peta, jint l, jint t) {
    const auto* p = (const uint8_t*) env->GetDirectBufferAddress(peta);
    stabil_ukur_fokus((void*) a, id, (const uint8_t*) env->GetDirectBufferAddress(kecil), cx, cy, env->GetDirectBufferCapacity(peta) >= 2LL * l * t ? p : nullptr, l, t);
}
JNIEXPORT jboolean JNICALL FN(hitung)(JNIEnv* env, jobject, jlong a, jint jalur, jlong id, jint cara, jfloat miring, jfloat depan, jfloat ax, jfloat ay, jfloatArray o) {
    float r[9 * BARIS + 7];
    if (!stabil_hitung((void*) a, jalur, id, cara, miring, depan, ax, ay, r)) return false;
    env->SetFloatArrayRegion(o, 0, 9 * BARIS + 7, r);
    return true;
}
JNIEXPORT void JNICALL FN(zoomkan)(JNIEnv* env, jobject, jlong a, jlong id, jfloat r, jfloatArray dari, jfloatArray o) {
    float d[9 * BARIS + 7], h[9 * BARIS + 7];
    env->GetFloatArrayRegion(dari, 0, 9 * BARIS + 7, d);
    stabil_zoomkan((void*) a, id, r, d, h);
    env->SetFloatArrayRegion(o, 0, 9 * BARIS + 7, h);
}
JNIEXPORT void JNICALL FN(ganti)(JNIEnv* env, jobject, jlong a, jlong id, jdouble waktu, jfloat hx, jfloat hy, jfloat lx, jfloat ly) {
    const float f[4] = {hx, hy, lx, ly};
    stabil_ganti((void*) a, id, waktu, f);
}
JNIEXPORT void JNICALL FN(geser)(JNIEnv*, jobject, jlong a, jlong id, jfloat x, jfloat y, jfloat hx, jfloat hy, jint asal, jint asalGanti) { stabil_geser((void*) a, id, x, y, hx, hy, asal, asalGanti); }
JNIEXPORT void JNICALL FN(ulang)(JNIEnv*, jobject, jlong a, jint jalur) { stabil_ulang((void*) a, jalur); }
JNIEXPORT void JNICALL FN(petakan)(JNIEnv* env, jobject, jlong a, jfloatArray p, jboolean balik) {
    float t[2];
    env->GetFloatArrayRegion(p, 0, 2, t);
    if (balik) stabil_balikkan((void*) a, t); else stabil_petakan((void*) a, t);
    env->SetFloatArrayRegion(p, 0, 2, t);
}
JNIEXPORT void JNICALL FN(ingat)(JNIEnv*, jobject, jlong a, jint lensa, jfloat jam, jfloat skala) { stabil_ingat((void*) a, lensa, jam, skala); }
JNIEXPORT void JNICALL FN(rangkum)(JNIEnv* env, jobject, jlong a, jfloatArray k) { float t[9]; stabil_rangkum((void*) a, t); env->SetFloatArrayRegion(k, 0, 9, t); }
JNIEXPORT void JNICALL FN(keadaan)(JNIEnv* env, jobject, jlong a, jint lensa, jfloatArray k) { float t[6]; stabil_keadaan((void*) a, lensa, t); env->SetFloatArrayRegion(k, 0, 6, t); }
}
#endif
