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
constexpr double LAJU_SURUT = 12;        // lihat [surutkan]
constexpr double LTAU = 0.004;
constexpr double LAMPAU = 0.30;           // layar: seberapa jauh rata-rata melihat ke belakang (detik)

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
    float ox = 0, oy = 0;  // geseran gambar yang tidak terbaca giroskop (penstabil lensa, langkah kaki)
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
    float oxGanti = 0, oyGanti = 0; // geseran gambar cadangan yang tidak terbaca giroskop
    // Geseran yang akan dimiliki bingkai asli pada saat tayangnya. Untuk bingkai asli sama dengan (ox, oy); pengisi berada di antara
    // kedua tetangganya. Kamera khayal memakai ini, supaya jalurnya sama dengan rekaman yang lengkap.
    float jx = 0, jy = 0;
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

    void simpan(double t, bool baru) {
        if (baru) banyak = 0;
        akhir = (akhir + 1) % LAMPAUNYA;
        lampau[akhir] = v;
        saat[akhir] = t;
        banyak = std::min(banyak + 1, LAMPAUNYA);
    }
    /** Letak kamera khayal di sekitar saat [t] yang sudah lewat. */
    bool pada(double t, Q& q) const {
        double dekat = 0.04;
        for (int n = 0, i = akhir; n < banyak; n++, i = (i + LAMPAUNYA - 1) % LAMPAUNYA) {
            const double e = std::fabs(saat[i] - t);
            if (e < dekat) { dekat = e; q = lampau[i]; }
            if (saat[i] < t) break;
        }
        return dekat < 0.04;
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
    int caraKini = 1;               // cara terakhir pada [hitung], untuk [batasSisa]

    Stabil() { std::fill(skala, skala + 16, 1.f); kosongkanUkur(); }

    void tambah(Bingkai b) {
        std::lock_guard<std::mutex> k(kunci);
        float s = 1 / skala[b.lensa & 15];
        b.sensorAsli = b.sensor;
        b.fokus = s;
        b.hx *= s; b.hy *= s; b.lx *= s; b.ly *= s; b.sensor *= s;
        b.ox = b.oxGanti = b.jx = sisaX; b.oy = b.oyGanti = b.jy = sisaY;
        cincin[b.id % NB] = b;
        akhirId = b.id;
    }

    /**
     * Geseran bingkai [id] baru saja diukur; bagikan ke pengisi di depannya. Selama HP digeser, gambarnya bergerak sejauh (surutX, surutY)
     * dari bingkai asli sebelumnya ke bingkai ini. Pengisi harus berada di antaranya menurut waktunya, bukan di tempat gambar yang
     * dipinjamnya: di video 7.5 ia meleset 7 sampai 13 piksel, dan tiap gambar yang tidak dikirim telefoto terlihat sebagai sentakan.
     */
    void bagikan(int64_t id) {
        Bingkai* q = const_cast<Bingkai*>(cari(id));
        if (!q || q->pengisi) return;
        q->ox = q->oxGanti = q->jx = sisaX; q->oy = q->oyGanti = q->jy = sisaY;
        int64_t i = id - 1;
        while (cari(i) && cari(i)->pengisi && id - i < NB / 2) i--;
        const Bingkai* p = cari(i);
        if (!p || p->pengisi || p->lensa != q->lensa || q->tampil - p->tampil < 1e-3) return;
        for (i++; i < id; i++) {
            Bingkai& b = cincin[i % NB];
            if (b.lensa != q->lensa) continue;
            const float f = jepit(float((b.tampil - p->tampil) / (q->tampil - p->tampil)), 0.f, 1.f);
            const float lamaX = p->ox + surutX * f, lamaY = p->oy + surutY * f, baruX = q->ox - surutX * (1 - f), baruY = q->oy - surutY * (1 - f);
            b.ox = b.asal > 0 ? baruX : lamaX; b.oy = b.asal > 0 ? baruY : lamaY;
            b.oxGanti = b.asalGanti > 0 ? baruX : lamaX; b.oyGanti = b.asalGanti > 0 ? baruY : lamaY;
            b.jx = p->ox + (q->ox - p->ox) * f; b.jy = p->oy + (q->oy - p->oy) * f;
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

    /** Rata-rata arah di sekitar t, berbobot lonceng. [depan] = seberapa jauh boleh melihat ke depan (detik). */
    Q rata(double t, double depan, double lebar, bool horizon, double miring) const {
        double ujung = std::min(t + depan, terbaru()), jauh = lebar * 2.2, langkah = 1 / 60.0;
        Q acuan = arahJalur(std::min(t, terbaru()), horizon, miring);
        V3 s;
        double n = 0;
        // Bila masa depan terpotong, sisi lampau dipotong sama panjang supaya rata-ratanya tidak tertinggal
        double kanan = std::min(jauh, std::max(0.0, ujung - t)), kiri = std::min(jauh, kanan + (depan > 0.2 ? 0 : LAMPAU));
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
        if (penstabilLensa > 0.5f) { // OIS bergerak cepat: ikuti sampai ke tiap baris
            const Bingkai* c = e < 0 ? p : q;
            float f = c && std::fabs(c->t - b.t) > 0.005 ? float(e / (c->t - b.t)) : 0;
            x = (b.ox + (c ? (c->jx - b.jx) * f : 0)) * b.sisa + b.gx;
            y = (b.oy + (c ? (c->jy - b.jy) * f : 0)) * b.sisa + b.gy;
            return;
        }
        // Tanpa OIS sisanya berubah pelan, jadi rata-rata beberapa bingkai membuang derau ukurnya
        float n = 2;
        x = 2 * b.ox; y = 2 * b.oy;
        for (const Bingkai* c : {p, q}) if (c) { x += b.ox + c->jx - b.jx; y += b.oy + c->jy - b.jy; n++; }
        x = x / n * b.sisa + b.gx; y = y / n * b.sisa + b.gy;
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
        const Bingkai& b = *pb;
        caraKini = cara;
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

        double lebar = depan > 0.2 ? 0.24 : 0.12;
        Q s = rata(tj, depan, lebar, horizon, j.miring);
        Q putarMiring = dariPutaran({0, 0, j.miring});
        auto khayal = [&](const Q& q) { return horizon ? (q * putarMiring).normal() : q; };
        if (baru) j.v = j.halus = s;
        // Jalurnya ditempuh dengan langkah kecil, bukan sekali per bingkai. Kalau sekali saja, saat HP menoleh cepat kamera
        // khayal bergantian diam lalu melompat, dan videonya patah-patah walau semua bingkainya ada. Dengan begitu pula
        // bingkai yang hilang tidak mengubah jalurnya.
        else {
            const int banyak = std::max(1, (int) std::lround(dt * 30));
            for (int i = 1; i <= banyak; i++) {
                const Q dari = j.halus, ke = i == banyak ? s : rata(tj - (banyak - i) * dt / banyak, depan, lebar, horizon, j.miring);
                for (int n = 1; n <= PECAH; n++) ikuti(b, j, antara(dari, ke, n / double(PECAH)), dt / banyak / PECAH, horizon, putarMiring, ax, ay);
                j.halus = ke;
            }
        }
        if (baru && horizon) { double y; Q d = datar(j.v, y); j.v = antara(j.v, d, y); }

        // Goyangan yang lebih besar daripada ruang geraknya: ikutkan sebagian gerakan asli secara merata, bukan
        // dipotong di puncaknya. Untuk rekaman, kebutuhannya sudah terlihat sebelum terjadi.
        float ikut;
        if (depan > 0.2) {
            // Kamera khayal dijalankan dulu sampai ujung yang sudah terlihat, supaya kebutuhan tiap saat diukur dari letaknya yang
            // sebenarnya nanti. Jendelanya setengah dari yang terlihat, jadi kebutuhan baru selalu masuk sedikit demi sedikit.
            // Langkahnya 1/30 detik, bukan bingkai, supaya bingkai yang hilang tidak menggeser jendelanya.
            const int W = jepit(int(depan * 15), 2, WMAKS);
            float perlu[4 * WMAKS + 1];
            Jalur maju = j;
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
                d.ox = d.jx; d.oy = d.jy; d.gx = d.gy = 0;
                // Bingkai pengisi pun dianggap dipotret pada saat tayangnya, supaya jalurnya sama dengan rekaman yang lengkap
                d.t = d.tampil = x;
                // Selama zoom berjalan, luas keluaran bingkai itu berbeda dari bingkai ini. Kalau luas bingkai ini yang dipakai, tetangganya
                // tampak kehabisan ruang dan penstabilnya lepas mendadak di awal dan akhir setiap zoom.
                const float zoom = d.keluar > 0 && b.keluar > 0 ? d.keluar / b.keluar : (d.hx / d.fokus) / (b.hx / b.fokus), kx = axAsli * zoom * d.fokus, ky = ayAsli * zoom * d.fokus;
                const double tx = d.t + geserWaktu;
                Q v = j.v;
                if (n < 0) { if (!j.pada(tj + n / 30.0, v)) continue; }
                else if (n > 0) {
                    const Q ke = rata(tj + n / 30.0, std::max(0.0, depan - n / 30.0), lebar, horizon, j.miring), dari = maju.halus;
                    for (int q = 1; q <= PECAH; q++) ikuti(d, maju, antara(dari, ke, q / double(PECAH)), 1 / 30.0 / PECAH, horizon, putarMiring, kx, ky);
                    maju.halus = ke;
                    v = maju.v;
                }
                Hasil u;
                isi(d, khayal(v), kx, ky, u);
                if (pakai(u, d) > 0.97f) perlu[k] = cariIkut(d, v, arahJalur(std::min(tx, terbaru()), horizon, j.miring), putarMiring, horizon, kx, ky, u);
            }
            ikut = 0;
            for (int k = -W; k <= W; k++) ikut += *std::max_element(perlu + k + W, perlu + k + 3 * W + 1);
            ikut /= 2 * W + 1;
        } else {
            float p = 0;
            isi(b, khayal(j.v), ax, ay, h);
            if (pakai(h, b) > 0.985f) p = cariIkut(b, j.v, arahJalur(t, horizon, j.miring), putarMiring, horizon, ax, ay, h);
            j.ikut = baru ? p : std::max(p, j.ikut * std::exp(float(-dt / 0.6)));
            ikut = j.ikut;
        }
        // Yang diikuti adalah arah HP pada saat bingkai ini tayang. Bagi bingkai pengisi itu berbeda dari saat gambarnya
        // dipotret; kalau yang dipakai saat potretnya, pengisi nyaris diam ketika HP menoleh cepat.
        Q akhir = antara(j.v, arahJalur(std::min(tj, terbaru()), horizon, j.miring), ikut);
        if (depan > 0.2 && b.tampil != b.t) {
            // Bingkai pengisi ditahan di tepi yang sama dengan bingkai asli yang seharusnya ada pada saat itu. Kalau tidak,
            // letaknya berbeda dari tetangganya setiap kali HP berhenti menoleh dan kamera khayal menyentuh tepi.
            Bingkai d = b;
            d.id = -9;
            d.ox = d.jx; d.oy = d.jy; d.gx = d.gy = 0;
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
        if (depan <= 0.2) { Bingkai& c = cincin[id % NB]; c.layar = akhir; c.miringLayar = j.miring; c.caraLayar = cara; }
        return true;
    }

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
    float surutX = 0, surutY = 0;   // gerak gambar di antara dua bingkai terakhir yang diukur, karena [surutkan]
    float sisaX = 0, sisaY = 0;
    float ragam = 0, derau = 0.001f;
    int lensaLalu = -1;
    float sisiLalu = 0;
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
    void ukurNanti(int64_t id, const uint8_t* rgba, float cx, float cy) {
        Bingkai b;
        {
            std::lock_guard<std::mutex> k(kunci);
            const Bingkai* p = cari(id);
            if (!p) return;
            b = *p;
            b.sensor = p->sensorAsli;
        }
        ukur(rgba, b, cx, cy);
        std::lock_guard<std::mutex> k(kunci);
        bagikan(id);
        for (int64_t i = std::max(id + 1, akhirId - NB + 1); i <= akhirId; i++) {
            Bingkai& p = cincin[i % NB];
            if (p.id == i && p.lensa == b.lensa) { p.ox = p.oxGanti = p.jx = sisaX; p.oy = p.oyGanti = p.jy = sisaY; } // yang lebih baru memakai ini sampai diukur sendiri
        }
    }

    /**
     * Gambar kecil CL x CT (baris pertama = atas) seluas (cx, cy) tangen. Dipanggil sebelum [tambah] untuk
     * bingkai yang sama; [b] berisi waktu dan arah bacanya.
     */
    void ukur(const uint8_t* rgba, const Bingkai& asal, float cx, float cy) {
        std::lock_guard<std::mutex> ku(kunciUkur);
        std::swap(kini, lalu);
        tajamkan(rgba, kini);
        std::unique_lock<std::mutex> kk(kunci);
        Bingkai b = asal;
        float s = 1 / skala[b.lensa & 15];
        cx *= s; cy *= s; b.sensor *= s;
        double t = b.t + geserWaktu, dt = b.t - tLalu;
        const float laluX = sisaX, laluY = sisaY;
        float geserX = 0, geserY = 0;
        bool bisa = lensaLalu == b.lensa && dt > 0.005 && dt < 0.15 && std::fabs(cx / cxLalu - 1) < 0.1f && jumlah > 8;
        if (bisa) {
            // Ke mana tiap titik seharusnya berada pada gambar sebelumnya menurut giroskop, dihitung pada kisi jarang
            constexpr int GX = 7, GY = 9;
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
            cariGeseran(gu, gv, GX, GY, dx, dy, yakin, bintik, setuju);
            if (yakin <= 0 && std::hypot(dugaX, dugaY) > 0.3f) { dx = dy = 0; cariGeseran(gu, gv, GX, GY, dx, dy, yakin, bintik, setuju); } // berhenti mendadak
            kk.lock();
            // Pakai hasilnya hanya sejauh ia lebih besar daripada kesalahan ukurnya sendiri. Bila giroskop
            // sudah menjelaskan semuanya, yang tersisa hanyalah derau dan sebaiknya diabaikan.
            float f = 1 - std::exp(-dt / 0.6f);
            ragam += (dx * dx + dy * dy - ragam) * f * yakin;
            derau += (2 * bintik + 0.0006f - derau) * f * yakin;
            float pakai = yakin * jepit(1 - 1.6f * derau / std::max(ragam, 1e-6f), 0.f, 1.f);
            float tx = dx * 2 * cxLalu / CL, ty = -dy * 2 * cyLalu / CT;
            lajuX = yakin > 0.5f ? float(tx / dt) : lajuX * 0.5f;
            lajuY = yakin > 0.5f ? float(ty / dt) : lajuY * 0.5f;
            // Gambar lama ditemukan bergeser (tx, ty): geseran baru = geseran lama - itu, dan perlahan kembali ke nol
            float bx, by;
            batasSisa(asal, s, bx, by);
            geserX = tx * yakin; geserY = ty * yakin;
            sisaX = surutkan(sisaX, bx, dt, tx * pakai);
            sisaY = surutkan(sisaY, by, dt, ty * pakai);
            belajar(b, t, dt, (gu[GY / 2][GX / 2] + dx + 0.5f) / CL * 2 * cxLalu - cxLalu, cyLalu - (gv[GY / 2][GX / 2] + dy + 0.5f) / CT * 2 * cyLalu, setuju > 0.7f ? yakin : 0);
        } else if (lensaLalu != b.lensa) {
            // Gambarnya sedang digeser sebanyak ini. Kalau dibuang sekaligus, seluruh gambar melompat tepat saat lensa berganti.
            const float tersisa = sisiLalu == b.sisi && std::fabs(dt) < 0.5 ? (float) std::exp(-std::fabs(dt) / 0.7) : 0.f;
            sisaX *= tersisa; sisaY *= tersisa;
            kosongkanUkur();
            lajuX = lajuY = 0;
        }
        else { sisaX *= 0.5f; sisaY *= 0.5f; lajuX = lajuY = 0; }
        surutX = sisaX - laluX + geserX; surutY = sisaY - laluY + geserY;
        tLalu = b.t; cxLalu = cx; cyLalu = cy; lensaLalu = b.lensa; sisiLalu = b.sisi;
    }

    /**
     * Sejauh mana sisa goyangan boleh menggeser gambar: sebagian dari tepi yang tidak tampil. Dulu sama untuk semua lensa (0,03), padahal di
     * 3x Sinematik tepinya hanya 0,018. Selama HP digeser di depan benda yang dekat, tepi gambarnya lalu tertarik menjadi garis, dan
     * penstabilnya lepas karena tidak ada arah yang memuat seluruh keluarannya (video 7.4). [s] = 1 / koreksi panjang fokusnya.
     */
    void batasSisa(const Bingkai& b, float s, float& x, float& y) const {
        x = y = 0.03f;
        if (b.keluar <= 0) return;
        const float wx = std::min(b.hx, b.lx) / b.fokus, wy = std::min(b.hy, b.ly) / b.fokus, ay = b.keluar, ax = ay * 9 / 16;
        // Kunci horizon memutar keluarannya di dalam lingkaran, jadi yang tersisa hanya di luar lingkaran itu
        const float jari = std::sqrt(ax * ax + ay * ay), rx = caraKini == 2 ? wx - jari : wx - ax, ry = caraKini == 2 ? wy - jari : wy - ay;
        x = jepit(rx * s * BAGIAN_SISA, 0.f, 0.03f);
        y = jepit(ry * s * BAGIAN_SISA, 0.f, 0.03f);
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
    void cariGeseran(const float gu[][7], const float gv[][7], int gx, int gy, float& dx, float& dy, float& yakin, float& bintik, float& setuju) {
        const float dugaX = dx, dugaY = dy;
        constexpr double KORELASI = 12; // titik yang bertetangga tidak saling bebas
        constexpr int PX = 6, PY = 8, P = PX * PY;
        for (int putaran = 0; putaran < 4; putaran++) {
            double hxx[P] = {}, hxy[P] = {}, hyy[P] = {}, bx[P] = {}, by[P] = {}, galat[P] = {};
            int n[P] = {};
            for (int y = 3; y < CT - 3; y++) {
                float fy = (y + 0.5f) / CT * (gy - 1); // kisinya membentang dari tepi ke tepi, bukan dari tengah titik pertama
                int j = std::min((int) fy, gy - 2);
                fy -= j;
                for (int x = 3; x < CL - 3; x++) {
                    float fx = (x + 0.5f) / CL * (gx - 1);
                    int i = std::min((int) fx, gx - 2);
                    fx -= i;
                    float u = (gu[j][i] * (1 - fx) + gu[j][i + 1] * fx) * (1 - fy) + (gu[j + 1][i] * (1 - fx) + gu[j + 1][i + 1] * fx) * fy + dx;
                    float v = (gv[j][i] * (1 - fx) + gv[j][i + 1] * fx) * (1 - fy) + (gv[j + 1][i] * (1 - fx) + gv[j + 1][i + 1] * fx) * fy + dy;
                    if (u < 1.5f || v < 1.5f || u > CL - 3.5f || v > CT - 3.5f) continue;
                    float ix = (contoh(lalu, u + 1, v) - contoh(lalu, u - 1, v)) * 0.5f, iy = (contoh(lalu, u, v + 1) - contoh(lalu, u, v - 1)) * 0.5f;
                    float e = kini[y * CL + x] - contoh(lalu, u, v), w = 1 / (1 + e * e * 0.004f);
                    int q = y * PY / CT * PX + x * PX / CL;
                    hxx[q] += w * ix * ix; hxy[q] += w * ix * iy; hyy[q] += w * iy * iy;
                    bx[q] += w * ix * e; by[q] += w * iy * e; galat[q] += w * e * e; n[q]++;
                }
            }
            // Tiap petak memberi suara. Petak yang isinya bergerak sendiri (orang, kendaraan) akan menyimpang
            // dari yang lain lalu diabaikan. Tepi gambar lebih sering berisi latar, jadi suaranya lebih besar.
            double X = 0, Y = 0;
            for (int ulang = 0; ulang < 5; ulang++) {
                double a = 0, b = 0, c = 0, p = 0, q = 0, sisa = 0, banyak = 0, semua = 0, cocokPetak = 0;
                for (int k = 0; k < P; k++) if (n[k] > 40) {
                    double redam = 30 * n[k], det = (hxx[k] + redam) * (hyy[k] + redam) - hxy[k] * hxy[k];
                    double ux = ((hyy[k] + redam) * bx[k] - hxy[k] * by[k]) / det, uy = ((hxx[k] + redam) * by[k] - hxy[k] * bx[k]) / det;
                    double jauh = ulang ? std::hypot(ux - X, uy - Y) : std::hypot(ux + dx - dugaX, uy + dy - dugaY) * 0.5;
                    double w = jauh > 0.9 ? 0 : (1 - jauh * jauh / 0.81) * (1 - jauh * jauh / 0.81);
                    int kx = k % PX, ky = k / PX;
                    if (kx == 0 || kx == PX - 1 || ky == 0 || ky == PY - 1) w *= 1.6;
                    a += w * hxx[k]; b += w * hxy[k]; c += w * hyy[k]; p += w * bx[k]; q += w * by[k];
                    sisa += w * galat[k]; banyak += w * n[k]; semua += n[k];
                    cocokPetak += jauh < 0.35 ? n[k] : 0;
                }
                if (banyak < 400) { yakin = 0; return; }
                double redam = 6 * banyak, det = (a + redam) * (c + redam) - b * b;
                X = ((c + redam) * p - b * q) / det;
                Y = ((a + redam) * q - b * p) / det;
                // Makin banyak pola dibanding bintik, makin dipercaya
                double kecil = (a + c) / 2 - std::sqrt((a - c) * (a - c) / 4 + b * b);
                yakin = jepit(float(kecil / (kecil + 0.12 * sisa + 2 * banyak)), 0.f, 1.f);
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
JNIEXPORT void JNICALL FN(keadaan)(JNIEnv* env, jobject, jlong a, jint lensa, jfloatArray k) { float t[6]; stabil_keadaan((void*) a, lensa, t); env->SetFloatArrayRegion(k, 0, 6, t); }
}
#endif
