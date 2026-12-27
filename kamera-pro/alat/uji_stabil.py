# Menguji inti penstabil (cpp/stabil.cpp) di komputer dengan gerakan HP buatan yang jawabannya diketahui.
# Butuh g++, numpy, dan scipy. Jalankan: python3 alat/uji_stabil.py
import ctypes as C, pathlib, subprocess, tempfile
import numpy as np
from scipy.spatial.transform import Rotation as Rot, Slerp

sumber = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/cpp/stabil.cpp"
so = pathlib.Path(tempfile.mkdtemp()) / "stabil.so"
subprocess.check_call(["g++", "-O3", "-ffast-math", "-Wall", "-shared", "-fPIC", "-std=c++17", "-o", so, sumber])
lib = C.CDLL(str(so))
lib.stabil_buat.restype = C.c_void_p
lib.stabil_hitung.restype = lib.stabil_zoomkan.restype = C.c_bool
P = lambda a: a.ctypes.data_as(C.c_void_p)
TEGAK = Rot.from_matrix(np.array([[1, 0, 0], [0, 0, -1], [0, 1, 0.]])) # HP tegak menghadap ke depan
SX, SY, SAPUAN = .564, .752, .020 # luas pandang lensa utama 4:3 dan lama rana bergulir

# Jeda antar bingkai (kelipatan 1/30 detik) dari rekaman 4K sungguhan saat HP kewalahan
JEDA = "11212211222322212321331325112122312113112321112121111231131121221121211111131311123211113112112131212112112112113112112121121121111121112111111121131"

def gerakan(nama, t):
    acak = np.random.default_rng(3)
    getar = lambda a, lo, hi: sum(a / 2.6 * np.sin(2 * np.pi * (f * t + acak.random())) for f in acak.uniform(lo, hi, 14))
    if nama == "sapu":
        s = np.clip((t - 2) / 3.5, 0, 1); q = np.clip((t - 7) / 3.5, 0, 1)
        halus = lambda a: a * a * (3 - 2 * a)
        y, p, r = 95 * (halus(s) - halus(q)) + getar(.3, .3, 6), getar(.35, .3, 7), getar(.3, .3, 6)
    elif nama == "toleh": # menoleh mendadak, seperti orang merekam seisi ruangan
        halus = lambda a: a * a * (3 - 2 * a)
        y = sum(b * halus(np.clip((t - m) / .9, 0, 1)) for m, b in ((1.5, 70), (3.6, -80), (5.8, 75), (8.2, -65))) + getar(.3, .3, 6)
        p, r = getar(.35, .3, 7), getar(.3, .3, 6)
    elif nama == "diam": y, p, r = getar(.4, .2, 9), getar(.35, .2, 9), getar(.4, .2, 8)
    else:
        y = 1.1 * np.sin(2 * np.pi * .95 * t) + getar(.35, 2, 7)
        p = 1.0 * np.sin(2 * np.pi * 1.9 * t + 1) + getar(.4, 2.5, 8)
        r = 1.3 * np.sin(2 * np.pi * .95 * t + 2) + getar(.3, 2, 6)
    if nama == "tele": # memegang HP di 3x: tangan bergetar, dan sesekali tersentak saat tombol ditekan atau arahnya dibetulkan
        y, p, r = getar(1.6, .3, 3), getar(1.6, .3, 3), getar(.6, .3, 3)
        for m, a in ((2.0, 1.3), (4.2, -1.5), (6.1, 1.2), (8.3, -1.3), (10.4, 1.4)):
            q = np.clip((t - m) / .16, 0, 1); y = y + a * q * q * (3 - 2 * q); p = p - a * .7 * q * q * (3 - 2 * q)
    if nama == "pegang": y, p, r = getar(.5, .2, 5), getar(.45, .2, 5), getar(.4, .2, 5)
    if nama == "tangan": y, p, r = getar(.6, .1, .7) + getar(.07, 2, 7), getar(.5, .1, .7) + getar(.07, 2, 7), getar(.4, .1, .7) + getar(.07, 2, 7)
    if nama == "terbalik": r = r + 180 * np.sin(np.pi * np.clip((t - 2) / 8, 0, 1)) ** 2
    v = lambda a, s: Rot.from_rotvec(np.outer(np.radians(a), s))
    return v(y, [0, 0, 1]) * TEGAK * v(p, [1, 0, 0]) * v(r, [0, 0, 1])

def uji(nama, cara, tunda=10, sisi=-1, hilang=False): # sisi: -1 kamera belakang, 1 kamera depan
    if hilang is True: # jalurnya harus sama dengan rekaman yang bingkainya lengkap
        penuh, sebagian = [uji(nama, cara, tunda, sisi, j) for j in (None, JEDA)]
        saat = sorted(penuh.keys() & sebagian.keys())[10:-10]
        beda = np.array([penuh[s] - sebagian[s] for s in saat])
        beda = np.linalg.norm(beda - beda.mean(0), axis=1)
        geser = np.linalg.norm(np.diff([penuh[s] for s in saat], axis=0), axis=1).max()
        print(f"{nama:9} cara {cara} {'depan' if sisi > 0 else 'belakang':8}: bingkai hilang menggeser gambar rata-rata {beda.mean():.2f}, paling jauh {beda.max():.2f} piksel (gerak {geser:.0f} piksel per bingkai)")
        assert beda.mean() < 1.5 and beda.max() < 6, "letak gambar bergantung pada bingkai yang hilang"
        return
    t = np.arange(0, 14, .001)
    arah = Slerp(t, gerakan(nama, t))
    acak = np.random.default_rng(5)
    a = lib.stabil_buat()
    a = C.c_void_p(a)
    if cara == 2: jari = .92 * SX; ay = jari * 16 / np.hypot(16, 9)
    else: ay = SY / 1.15
    ax = ay * 9 / 16
    g = np.arange(0, 13.9, 1 / 400)
    w = (arah(g[:-1]).inv() * arah(g[1:])).as_rotvec() * 400 + acak.normal(0, .0015, (len(g) - 1, 3)) + [.0015, -.001, .0012]
    tg = (g[:-1] + g[1:]) / 2
    berat = arah(tg).inv().apply([0, 0, 9.81]) + 1.5 * np.sin(np.outer(tg, [12, 24, 12]))
    bingkai = np.arange(.5, 12, 1 / 30)
    if hilang: bingkai = .5 + np.cumsum([0] + [int(c) for c in hilang * 3]) / 30; bingkai = bingkai[bingkai < 12]
    keluar, hasil, i = np.zeros(88, np.float32), [], 0
    def ambil(id, depan):
        assert lib.stabil_hitung(a, 1, C.c_int64(id), cara, C.c_float(0), C.c_float(depan), C.c_float(ax), C.c_float(ay), P(keluar))
        hasil.append(keluar.copy())
    for n, s in enumerate(bingkai):
        while tg[i] < s + .05:
            ns = C.c_int64(int(tg[i] * 1e9))
            lib.stabil_percepatan(a, ns, *map(C.c_float, berat[i]))
            lib.stabil_giroskop(a, ns, *map(C.c_float, w[i]))
            i += 1
        lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, SAPUAN])), P(np.array([SX, SY, SX, SY, -SX, sisi, 0], np.float32)), 0, None, C.c_float(0), C.c_float(0))
        if n >= tunda: ambil(n - tunda, tunda / 30 + .02)
    for k in range(tunda - 1, -1, -1): ambil(len(bingkai) - 1 - k, max(.21, k / 30 + .02))

    def tujuan(h, s, x, y): # arah dunia yang terlihat di titik keluaran, menurut gerakan yang sebenarnya
        m, d = h[:81].reshape(9, 3, 3), np.array([x, y, sisi])
        q = m[4] @ d
        for _ in range(3):
            b = np.clip(sisi * q[0] / q[2] * h[81] + .5, 0, 1) * 8
            k = min(int(b), 7)
            q = (m[k] * (1 - b + k) + m[k + 1] * (b - k)) @ d
        u, v = sisi * q[0] / q[2], sisi * q[1] / q[2]
        return arah(s + SAPUAN * np.clip(-u / (2 * SX), -.5, .5)).as_matrix() @ np.array([u, v, sisi]), max(abs(u) / SX, abs(v) / SY)
    def ukur(semua):
        px, jalur, tepi = 540 / ax, [], 0
        for x, y in ((0, 0), (ax, ay), (-ax, ay), (ax, -ay), (-ax, -ay)):
            d = [tujuan(h, s, x, y) for h, s in zip(semua, bingkai)]
            tepi = max(tepi, max(e for _, e in d))
            d = np.array([q / np.linalg.norm(q) for q, _ in d])
            jalur.append(np.stack([np.unwrap(np.arctan2(d[:, 0], -sisi * d[:, 1])), np.arcsin(d[:, 2])], 1) * px)
        jalur = np.array(jalur)
        beda = jalur[1] - jalur[2]
        return np.sqrt((np.diff(jalur, 2, axis=1)[:, 20:-3] ** 2).sum(-1).mean()), tepi, np.abs(np.degrees(np.arctan2(beda[:, 1], beda[:, 0]))).max()
    if hilang is not False:
        return {round(s * 30): np.array([np.arctan2(d[0], -sisi * d[1]), np.arcsin(d[2] / np.linalg.norm(d))]) * 540 / ax
                for h, s in zip(hasil, bingkai) for d in [tujuan(h, s, 0, 0)[0]]}
    # Aplikasi menghitung letak hanya di titik kisi 40 x 40 (VERTEX_STABIL); di antaranya GPU menarik garis lurus
    def letak(h, x, y):
        m, d = h[:81].reshape(9, 3, 3), np.stack([x, y, np.full_like(x, sisi)])
        q = m[4] @ d
        for _ in range(2):
            b = np.clip(sisi * q[0] / q[2] * h[81] + .5, 0, 1) * 8
            k = np.minimum(b.astype(int), 7)
            q = np.einsum("nij,jn->in", m[k], d) * (1 - b + k) + np.einsum("nij,jn->in", m[k + 1], d) * (b - k)
        return sisi * q[:2] / q[2]
    i, j = [a.ravel() for a in np.meshgrid(np.arange(40), np.arange(40))]
    titik = lambda a, b: ((a / 20 - 1) * ax, (b / 20 - 1) * ay)
    meleset = 0
    for h in hasil[::7]:
        for a, b, g in ((0, 0, 1), (1, 0, 0), (0, 1, 0)): # tengah sisi miring dan sisi-sisi tiap segitiga
            p, q = ((i, j + 1), (i + 1, j)) if g else ((i, j), (i + a, j + b))
            tengah = letak(h, *titik((p[0] + q[0]) / 2, (p[1] + q[1]) / 2))
            meleset = max(meleset, np.abs(tengah - (letak(h, *titik(*p)) + letak(h, *titik(*q))) / 2).max())
    meleset *= 1920 / ay
    diam = keluar.copy()
    diam[:81] = np.tile(np.eye(3).ravel(), 9)
    asli, (sentak, tepi, miring) = ukur([diam] * len(bingkai))[0], ukur(hasil)
    print(f"{nama:9} cara {cara} {'depan' if sisi > 0 else 'belakang':8}: sentakan {asli:5.1f} -> {sentak:4.2f} piksel, tepi terpakai {tepi:.3f}, kemiringan paling besar {miring:.1f} derajat, kisi meleset {meleset:.2f} piksel 4K")
    assert sentak < asli * .06, "masih goyang"
    assert tepi <= 1.001, "tepi gambar terlihat"
    assert meleset < .5, "kisi terlalu kasar"
    if cara == 2: assert miring < 2, "horizon miring"

def uji_layar_menyahut():
    """
    Layar harus mengikuti HP yang diarahkan. Sampai 7.9 penstabil menahannya seperti di tripod: di 3x, HP yang diarahkan 5 derajat per detik
    terlihat 0,18 detik terlambat, di luar umur gambarnya sendiri. Yang boleh dibuang hanya getarannya. Gambarnya di sini berumur 0,15 detik.
    """
    from scipy.signal import butter, sosfiltfilt
    def jalan(sudut, z):
        t = np.arange(0, 8, .001); y = sudut(t); arah = Slerp(t, Rot.from_rotvec(np.outer(np.radians(y), [0, 0, 1])) * TEGAK)
        ly = SY / z; lx = ly * 9 / 16; ax, ay = lx / 1.15, ly / 1.15; a = C.c_void_p(lib.stabil_buat()); g = np.arange(0, 7.9, 1 / 400); i = 0
        w = (arah(g[:-1]).inv() * arah(g[1:])).as_rotvec() * 400; tg = (g[:-1] + g[1:]) / 2; berat = arah(tg).inv().apply([0, 0, 9.81]); keluar, hasil = np.zeros(88, np.float32), []
        for n, s in enumerate(np.arange(.5, 7.4, 1 / 30)):
            while tg[i] < s + .13:
                ns = C.c_int64(int(tg[i] * 1e9)); lib.stabil_percepatan(a, ns, *map(C.c_float, berat[i])); lib.stabil_giroskop(a, ns, *map(C.c_float, w[i])); i += 1
            lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, SAPUAN])), P(np.array([lx, ly, lx, ly, -lx, -1, 0], np.float32)), 0, None, C.c_float(0), C.c_float(0))
            assert lib.stabil_hitung(a, 0, C.c_int64(n), 1, C.c_float(0), C.c_float(0), C.c_float(ax), C.c_float(ay), P(keluar))
            d = arah(s).as_matrix() @ keluar[36:45].reshape(3, 3) @ np.array([0, 0, -1.]); hasil.append((s, np.degrees(np.arctan2(-d[0], d[1])), np.interp(s, t, y)))
        return np.array(hasil).T, 2 * np.degrees(np.arctan(ax))
    for z in (1, 3):
        for laju, batas in ((2, .15), (5, .09), (20, .035)):
            (s, layar, hp), lebar = jalan(lambda t: laju * np.clip(t - 2, 0, 1.5), z)
            telat = (hp - layar)[(s > 2.6) & (s < 3.4)].mean(); lewat = (layar - hp)[s > 3.5].max()
            print(f"layar {z}x, HP diarahkan {laju:2} derajat/detik: tertinggal {telat / laju * 1000:3.0f} ms ({telat / lebar * 100:.1f}% lebar layar), lewat {lewat:.2f} derajat")
            assert telat / laju < batas and telat / lebar < .015 and lewat < .02, "layar tertinggal di belakang HP"
        acak = np.random.default_rng(3); f, p = acak.uniform(3, 8, 14), acak.random(14)
        (s, layar, hp), lebar = jalan(lambda t: 6 * np.sin(1.5 * t) + sum(.12 / 2.6 * np.sin(2 * np.pi * (a * t + b)) for a, b in zip(f, p)), z)
        pita = lambda x: np.sqrt((sosfiltfilt(butter(3, (3, 8), "band", fs=30, output="sos"), x)[10:-10] ** 2).mean()) * 1080 / lebar
        print(f"layar {z}x, tangan bergetar selagi HP diarahkan: getaran 3-8 Hz {pita(hp):.1f} -> {pita(layar):.1f} piksel")
        assert pita(layar) < pita(hp) * .3, "getarannya lolos ke layar"

def uji_lensa():
    """Panjang fokus yang dipelajari berbeda di tiap lensa, tetapi ukuran gambar tidak boleh berubah saat lensa berganti."""
    a = C.c_void_p(lib.stabil_buat())
    lib.stabil_ingat(a, 0, C.c_float(0), C.c_float(1.07)); lib.stabil_ingat(a, 4, C.c_float(0), C.c_float(.98))
    ay = SY / 1.15; ax = ay * 9 / 16
    keluar, besar, i = np.zeros(88, np.float32), [], 0
    for n in range(60):
        s = .5 + n / 30
        while i / 400 < s + .05:
            ns = C.c_int64(int(i / 400 * 1e9)); i += 1
            lib.stabil_percepatan(a, ns, C.c_float(0), C.c_float(9.81), C.c_float(0)); lib.stabil_giroskop(a, ns, C.c_float(0), C.c_float(0), C.c_float(0))
        lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, SAPUAN])), P(np.array([SX, SY, SX, SY, -SX, -1, 0], np.float32)), 0 if n < 30 else 4, None, C.c_float(0), C.c_float(0))
        assert lib.stabil_hitung(a, 1, C.c_int64(n), 1, C.c_float(0), C.c_float(.3), C.c_float(ax), C.c_float(ay), P(keluar))
        besar.append((keluar[85] / keluar[82], keluar[86] / keluar[83])) # luas keluaran dibanding luas gambar
    besar = np.array(besar)
    print(f"ganti lensa: ukuran gambar berubah paling banyak {np.abs(besar / [ax / SX, ay / SY] - 1).max() * 100:.3f}%")
    assert np.abs(besar / [ax / SX, ay / SY] - 1).max() < 1e-4, "ukuran melompat saat lensa berganti"

def uji_sisa():
    """Sisa goyangan yang diukur dari gambar: nol saat HP diam walau polanya hanya di satu sisi, dan tidak dibuang mendadak saat lensa berganti."""
    acak = np.random.default_rng(2)
    pola = np.kron(acak.integers(40, 216, (60, 70)), np.ones((4, 4)))
    for _ in range(2): pola = (pola + np.roll(pola, 1, 0) + np.roll(pola, 1, 1) + np.roll(pola, -1, 0) + np.roll(pola, -1, 1)) / 5
    kx, ky, ax = SX * .98, SY * .98, SY / 1.15 * 9 / 16
    def jalan(timpang, geser, ganti=None, banyak=90):
        a, k, keluar, letak, i = C.c_void_p(lib.stabil_buat()), np.zeros(6, np.float32), np.zeros(88, np.float32), [], 0
        for n in range(banyak):
            s, tele = .5 + n / 30, ganti is not None and n >= ganti
            while i / 400 < s + .05:
                ns = C.c_int64(int(i / 400 * 1e9)); i += 1
                lib.stabil_percepatan(a, ns, C.c_float(0), C.c_float(9.81), C.c_float(0)); lib.stabil_giroskop(a, ns, C.c_float(0), C.c_float(0), C.c_float(0))
            g = geser(n) # titik gambar kecil, ke kiri
            b = pola[40:200, 60 + int(np.floor(g)):180 + int(np.floor(g))] * (1 - g % 1) + pola[40:200, 61 + int(np.floor(g)):181 + int(np.floor(g))] * (g % 1)
            if timpang: b = np.where(np.arange(120) < 70, 120, b)
            b = np.repeat(np.clip(b + acak.normal(0, 1, b.shape), 0, 255)[..., None], 4, 2).astype(np.uint8).copy()
            z = 3 if tele else 1
            lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, SAPUAN])), P((np.array([SX, SY, SX, SY, -SX, -1, 0]) / [z, z, z, z, z, 1, 1]).astype(np.float32)),
                               4 if tele else 0, P(b), C.c_float(kx / z), C.c_float(ky / z))
            lib.stabil_keadaan(a, 0, P(k))
            assert lib.stabil_hitung(a, 0, C.c_int64(n), 1, C.c_float(0), C.c_float(0), C.c_float(ax / 3), C.c_float(SY / 1.15 / 3), P(keluar))
            q = keluar[:81].reshape(9, 3, 3)[4] @ np.array([0, 0, -1.])
            letak.append((k[3], k[4], -q[0] / q[2] * 1620 / ax)) # titik pada zoom 3x
        return np.array(letak)
    diam = jalan(True, lambda n: 0.)
    print(f"HP diam, pola hanya di satu sisi: geseran semu paling besar {np.abs(diam[:, :2]).max():.4f} (tangen)")
    assert np.abs(diam[:, :2]).max() < .002, "gambar diam terbaca bergeser"
    langkah = jalan(False, lambda n: 2 * np.sin(2 * np.pi * 1.6 * n / 30), 50)
    biasa, ganti = np.abs(np.diff(langkah[20:50, 2])).max(), abs(langkah[50, 2] - langkah[49, 2])
    print(f"lensa berganti saat ada sisa goyangan {langkah[49, 0]:+.4f}: gambar bergeser {ganti:.0f} titik (biasanya paling besar {biasa:.0f})")
    assert abs(langkah[49, 0]) > .005 and ganti < biasa * 1.2 + 3, "gambar melompat saat lensa berganti"

def uji_geser_dekat(nama, laju, z=3., cara=1, batas=.3, pinjam=False, jalur=1, hilang=(), milik=1, tunda=0, rinci=False, tangan="pegang", jejak=None, lihat=10, latar=None, sendiri=None, fokus=True, pola=None):
    """
    Sinematik di 3x pada benda sejauh 70 cm: HP tidak hanya berputar tetapi juga bergeser. Giroskop tidak membacanya, jadi geserannya diukur
    dari gambar. Pada 7.4 geseran itu boleh lebih besar daripada tepi yang tersisa di 3x, sehingga tepi gambarnya tertarik menjadi garis.
    [laju] = cm/detik, bergantian ke kiri dan ke kanan. [pinjam] = zoom keluar sudah dimulai dan meminjam tepinya, lihat MENDAHULUI.
    [hilang] = nomor bingkai yang tidak dikirim kamera. Gantinya gambar bingkai sesudahnya ([milik] = 1) atau sebelumnya (0). [tunda] = gambar
    kecilnya baru diukur sekian bingkai kemudian, seperti saat merekam Sinematik. [jejak] = putaran dan geseran HP-nya sendiri. [lihat] = berapa
    bingkai rekamannya melihat ke depan. [latar] = di belakang bendanya ada latar yang geserannya sekian kali lebih kecil; [sendiri] = gerak
    bendanya sendiri (tangen), [fokus] = peta fokusnya ikut diberikan. [pola] = isi gambarnya. Hasil rincinya lalu juga memuat letak latarnya.
    """
    acak = np.random.default_rng(4)
    besar = np.kron(acak.integers(40, 216, (260, 420)), np.ones((4, 4))).astype(np.float32)
    for _ in range(3): besar = (besar + np.roll(besar, 1, 0) + np.roll(besar, 1, 1) + np.roll(besar, -1, 0) + np.roll(besar, -1, 1)) / 5
    if pola: besar = pola(*np.meshgrid(np.arange(1680.), np.arange(1040.))).astype(np.float32)
    titik = SX * .98 / z / 60 # tangen tiap titik gambar kecil
    t = np.arange(0, 14, .001); arah = Slerp(t, jejak[0] if jejak else gerakan(tangan, t))
    getar = lambda a: sum(a / 2.6 * np.sin(2 * np.pi * (f * t + acak.random())) for f in acak.uniform(.8, 5, 14))
    gerak = np.where((t > 2) & (t < 5), 1, 0) - np.where((t > 7) & (t < 10), 1, 0)
    geser = np.stack([np.cumsum(np.convolve(gerak, np.ones(300) / 300, "same")) * .001 * laju / 70 + getar(.1) / 70, getar(.1) / 70], 1)
    if jejak: geser = jejak[1]
    benda = geser if sendiri is None else geser + sendiri
    g = np.arange(0, 13.9, 1 / 400); w = (arah(g[:-1]).inv() * arah(g[1:])).as_rotvec() * 400; tg = (g[:-1] + g[1:]) / 2; berat = arah(tg).inv().apply([0, 0, 9.81])
    a, keluar, i = C.c_void_p(lib.stabil_buat()), np.zeros(88, np.float32), 0
    ay = SY / 1.15 / z; ax = ay * 9 / 16; luas = np.array([SY * 9 / 16 / z, SY / z]) if cara == 1 else np.array([SX, SX]) / z
    if cara == 2: ay = .92 * SX / z * 16 / np.hypot(16, 9); ax = ay * 9 / 16
    fx, fy = np.meshgrid((np.arange(120) + .5) / 60 - 1, 1 - (np.arange(160) + .5) / 80); fx, fy = fx * SX * .98 / z, fy * SY * .98 / z
    bingkai, pusat, polos, tepi, saatnya, antre = np.arange(.5, 11.5, 1 / 30), [], [], [], {}, []
    acuan = arah(0.)
    def dunia(s, x, y, belakang=False): # letak pada bidang bendanya, atau latarnya (tangen), yang terlihat di titik (x, y) gambar
        d = (acuan.inv() * arah(s)).as_matrix() @ np.stack([x, y, -np.ones_like(x)]).reshape(3, -1); p = geser[int(s * 1000)] * latar if belakang else benda[int(s * 1000)]
        return -d[0] / d[2] + p[0], -d[1] / d[2] + p[1]
    def lihatlah(s, belakang): # gambar kecilnya
        u, v = dunia(s, fx, fy, belakang); u, v = u / titik + (1140 if belakang else 840), 520 - v / titik
        x0, y0 = u.astype(int), v.astype(int); p, q = u - x0, v - y0
        return ((besar[y0, x0] * (1 - p) + besar[y0, x0 + 1] * p) * (1 - q) + (besar[y0 + 1, x0] * (1 - p) + besar[y0 + 1, x0 + 1] * p) * q).reshape(160, 120)
    def bendanya(s, x, y): u, v = dunia(s, x, y); return ((u / (SX / z * .55)) ** 2 + (v / (SY / z * .7)) ** 2 < 1).reshape(x.shape)
    px, py = np.meshgrid((np.arange(168) + .5) / 84 - 1, 1 - (np.arange(308) + .5) / 154)
    def ukur(n, b): # gambar kecilnya sampai, bersama peta fokusnya: bendanya tajam, latarnya kabur
        if latar is None or not fokus: lib.stabil_ukur(a, C.c_int64(n), P(b), *lebar); return
        peta = np.zeros((308, 168, 2), np.uint8); peta[..., 0] = np.where(bendanya(bingkai[n], px * luas[0], py * luas[1]), 128, 30)
        lib.stabil_ukur_fokus(a, C.c_int64(n), P(b), *lebar, P(peta), 168, 308)
    for n, s in enumerate(bingkai):
        while tg[i] < s + .05:
            ns = C.c_int64(int(tg[i] * 1e9)); lib.stabil_percepatan(a, ns, *map(C.c_float, berat[i])); lib.stabil_giroskop(a, ns, *map(C.c_float, w[i])); i += 1
        b = lihatlah(s, False)
        if latar is not None: b = np.where(bendanya(s, fx, fy), 90 + (b - 128) * .4, lihatlah(s, True)) # bendanya gelap dan polanya lemah
        b = np.repeat(np.clip(b + acak.normal(0, 2, (160, 120)), 0, 255)[..., None], 4, 2).astype(np.uint8).copy()
        f = P(np.array([*luas, *luas, -SX / z, -1, ay], np.float32)); lebar = C.c_float(SX * .98 / z), C.c_float(SY * .98 / z)
        saatnya[n] = s, s
        if n in hilang: continue # diganti begitu bingkai berikutnya datang
        if n - 1 in hilang: # lihat Penstabil.terima
            i_, k = bingkai[n - 1], bingkai[n if milik else n - 2]; c = bingkai[n - 2 if milik else n]
            lib.stabil_bingkai(a, C.c_int64(n - 1), P(np.array([k, i_, .0001])), f, 4, None, *lebar)
            lib.stabil_ganti(a, C.c_int64(n - 1), C.c_double(c), P(np.array([*luas, *luas], np.float32)))
            lib.stabil_geser(a, C.c_int64(n - 1), *[C.c_float(0)] * 4, milik, 1 - milik); saatnya[n - 1] = k, c
        lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, .0001])), f, 4, None if tunda else P(b), *lebar)
        if tunda:
            antre.append((n, b))
            while antre and antre[0][0] <= n - tunda: ukur(*antre.pop(0))
        for m in range(len(pusat) + (0 if jalur else 10), n - lihat + 1 if jalur else n + 1):
            if not jalur and m < 10: continue
            saat = bingkai[m]
            if pinjam: ay = SY / 1.15 / z / (.93 if 3.5 < saat < 4.5 or 8 < saat < 9.5 else 1); ax = ay * 9 / 16
            assert lib.stabil_hitung(a, jalur, C.c_int64(m), cara, C.c_float(0), C.c_float((lihat / 30 + .02) * jalur), C.c_float(ax), C.c_float(ay), P(keluar))
            k = keluar[:81].reshape(9, 3, 3)[4]
            e = [abs(k @ np.array([x * ax, y * ay, -1.])) / luas_ for x in (-1, 0, 1) for y in (-1, 0, 1) for luas_ in [np.array([*luas, 1])]]
            tepi.append(max(max(q[0], q[1]) / q[2] for q in e))
            q = k @ np.array([0, 0, -1.]); q = saatnya[m][int(keluar[87])], np.array(-q[0] / q[2]), np.array(-q[1] / q[2])
            pusat.append(np.ravel(dunia(*q)) if latar is None else np.ravel([dunia(*q), dunia(*q, True)])); polos.append(np.ravel(dunia(saat, np.array(0.), np.array(0.))))
    sentak = lambda j: np.sqrt((np.diff(np.array(j)[20:], 2, axis=0) ** 2).sum(-1).mean()) * 540 / ax
    if rinci: return np.array(pusat) * 540 / ax, tepi
    lewat = max(0, max(tepi) - 1) * luas[0] / ax * 540
    print(f"{nama:22}: sentakan {sentak(polos):5.2f} -> {sentak(pusat):4.2f} piksel, tepi terpakai {max(tepi):.3f} (garis sampai {lewat:.0f} piksel, {sum(np.array(tepi) > 1.002)} dari {len(tepi)} bingkai)")
    return max(tepi), sentak(pusat) / sentak(polos), batas

def uji_mengitari():
    """
    Mengitari benda dekat di 3x, seperti di video 7.6: HP digeser terus dan diputar balik supaya bendanya tetap di tengah. Di sana geserannya
    hanya dilawan menurut yang sudah lewat, sehingga selama HP bergeser seluruh ruangnya habis dan getarannya lolos (simulasi ini: 4,2 piksel
    pada 1,5-3 Hz dan 1,4 pada 3-6 Hz; videonya 2-12 dan 1-6).
    """
    from scipy.signal import butter, sosfiltfilt
    titik = 540 / (SY / 1.15 / 3 * 9 / 16); t = np.arange(0, 14, .001) # piksel tiap tangen
    def jalan(benih, cepat):
        r = np.random.default_rng(benih); getar = lambda a, lo, hi: sum(a * np.sqrt(1 / 8) * np.sin(2 * np.pi * (f * t + r.random())) for f in r.uniform(lo, hi, 16)) / titik
        k = {0: (20, 8, 2, .7), 1: (60, 30, 5, 1.2), 2: (150, 90, 16, 5)}[cepat]; tangan = lambda s: getar(k[0], .05, .35) + getar(k[1] * s, .4, 1.4) + getar(k[2] * s, 1.5, 3) + getar(k[3] * s, 3, 7)
        x, y = tangan(1), tangan(.5); u, v = tangan(.6) - .8 * x, tangan(.4) - .8 * y; w = lambda a, s: Rot.from_rotvec(np.outer(a, s))
        sendiri = np.stack([getar(30, .2, .9) + getar(12, .9, 2.2) + getar(3, 2.2, 5), getar(12, .2, .9) + getar(6, .9, 2.2) + getar(2, 2.2, 5)], 1)
        return (w(-u, [0, 0, 1]) * TEGAK * w(v, [1, 0, 0]) * w(getar(.4, .2, 3) * titik * np.pi / 180, [0, 0, 1]), np.stack([x, y], 1)), sendiri
    def nilai(p):
        p = p[20:]; pita = lambda lo, hi: np.sqrt((sosfiltfilt(butter(3, (lo, hi), "band", fs=30, output="sos"), p, axis=0) ** 2).sum(1).mean())
        return np.percentile(np.linalg.norm(np.diff(p, 2, axis=0), axis=1), 97), pita(1.5, 3), pita(3, 6)
    def rata(cepat, orang=False, **lain):
        h, tepi = [], 0
        for benih in range(3):
            jejak, sendiri = jalan(benih, cepat); p, e = uji_geser_dekat("", 0, jejak=jejak, tunda=1, rinci=True, sendiri=sendiri if orang else None, **lain)
            h.append([nilai(p[:, i:i + 2]) for i in range(0, p.shape[1], 2)]); tepi = max(tepi, max(e))
        assert tepi <= 1.002, "tepi gambar terlihat"
        return np.mean(h, 0)
    for cepat, lihat, batas in ((1, 10, (2.6, 3.2, 1.0)), (1, 16, (1.5, 2.1, .45)), (2, 10, (9, 9.5, 3)), (2, 16, (7.5, 8.8, 2.1))):
        h = rata(cepat, lihat=lihat)[0]
        print(f"mengitari benda dekat {('', 'pelan', 'cepat')[cepat]}, melihat {lihat} bingkai ke depan: perubahan laju {h[0]:.2f}, goyangan 1,5-3 Hz {h[1]:.2f}, 3-6 Hz {h[2]:.2f} piksel")
        assert all(a < b for a, b in zip(h, batas)), "masih bergoyang"
    hilang = [n for n in range(30, 310, 11)]
    for cepat in (0, 1):
        for h, n in ((hilang, "dan 26 gambar hilang"), ((), "")):
            biasa, ikut = rata(cepat, latar=.35, lihat=16, hilang=h, fokus=False), rata(cepat, latar=.35, lihat=16, hilang=h)
            print(f"benda dekat di depan latar jauh, HP {('diam', 'mengitarinya')[cepat]} {n}: perubahan laju bendanya {biasa[0][0]:.2f} -> {ikut[0][0]:.2f}, latarnya {biasa[1][0]:.2f} -> {ikut[1][0]:.2f} piksel")
            assert ikut[0][0] < biasa[0][0] * .75, "benda yang difokuskan masih bergoyang"
    biasa, ikut = rata(0, True, latar=.35, lihat=16, fokus=False), rata(0, True, latar=.35, lihat=16)
    print(f"orang yang bergerak sendiri, HP diam: goyangan latarnya {biasa[1][1]:.2f} -> {ikut[1][1]:.2f}, {biasa[1][2]:.2f} -> {ikut[1][2]:.2f} piksel")
    assert ikut[1][1] < biasa[1][1] * 1.5 + .3, "latarnya ikut bergoyang bersama orangnya"

def uji_menyambar():
    """
    Keluhan pada 8.0: "seperti ketarik". Di 3x HP digerakkan mendadak di depan benda dekat (video 1000250217: 35 sampai 60 piksel per bingkai,
    lalu berbalik dalam dua bingkai). Pelacak geserannya hanya mencari di sekitar laju sebelumnya, jadi ia kehilangan jejak dan gambarnya
    ditarik ke tempat yang salah (sampai 129 piksel); jalurnya sendiri ditahan dulu lalu ditarik. [bagi] = bagian gerakan yang berupa geseran.
    Pencarian yang lebih luas juga tidak boleh salah kunci: ubin, kisi, dan garis cocok di beberapa tempat sekaligus.
    """
    gelombang = lambda x, s: np.tanh(4 * np.sin(2 * np.pi * x / s))
    titik = 540 / (SY / 1.15 / 3 * 9 / 16); t = np.arange(0, 14, .001); w = lambda a, s: Rot.from_rotvec(np.outer(a, s))
    laju = np.zeros((len(t), 2)) # piksel tiap bingkai: pelan, menyambar, berbalik, berhenti
    for dari, sampai, x, y in ((1.5, 1.8, 45, 6), (1.8, 2.05, -50, -10), (3, 3.35, -38, 20), (4.2, 4.6, 36, -30), (4.6, 4.8, -8, 40), (6, 6.3, -55, 0), (6.9, 7.3, 42, 8), (8.2, 8.5, 30, -35), (8.5, 8.8, -40, 30), (9.6, 9.9, 50, 0)):
        laju[(t >= dari) & (t < sampai)] = x, y
    halus = np.hanning(100); halus /= halus.sum(); p = np.cumsum(np.stack([np.convolve(laju[:, i], halus, "same") for i in (0, 1)], 1), 0) * .03
    r = np.random.default_rng(3); getar = lambda a, lo, hi: sum(a * np.sqrt(1 / 8) * np.sin(2 * np.pi * (f * t + r.random())) for f in r.uniform(lo, hi, 16))
    p += np.stack([getar(9, .3, 1.5) + getar(3, 1.5, 6) for _ in (0, 1)], 1); p /= titik; parah = []
    pola = {"ubin 6 titik": lambda x, y: 128 + 45 * gelombang(x, 6) * gelombang(y, 6), "ubin 14 titik": lambda x, y: 128 + 45 * gelombang(x, 14) * gelombang(y, 14),
            "kisi 22 titik": lambda x, y: 110 + 40 * ((x % 22 < 3) | (y % 22 < 3)) + 10 * np.sin(x / 70) * np.sin(y / 90), "garis tegak": lambda x, y: 128 + 25 * gelombang(x, 200) + 25 * gelombang(x, 77)}
    for bagi, latar, isi in [(b, l, None) for b in (0, .5, 1) for l in (None, .4)] + [(1.6, None, None)] + [(0, None, n) for n in pola] + [(.5, None, "kisi 22 titik")]:
        u, v = (p * (1 - bagi)).T
        j, tepi = uji_geser_dekat("", 0, jejak=(w(-u, [0, 0, 1]) * TEGAK * w(v, [1, 0, 0]), p * bagi), tunda=1, rinci=True, lihat=16, latar=latar, pola=pola.get(isi))
        laju_ = np.diff(j[20:, :2], axis=0); cepat, sentak = [np.linalg.norm(np.diff(laju_, k, axis=0), axis=1) for k in (1, 2)]
        print(f"menyambar benda dekat, {bagi * 100:3.0f}% geseran{', latar jauh' if latar else ', ' + isi if isi else '':15}: perubahan laju rata-rata {cepat.mean():.2f}, 97% {np.percentile(cepat, 97):.1f}, terbesar {cepat.max():.1f}; tarikan terbesar {sentak.max():.1f} piksel; tepi {max(tepi):.3f}")
        parah.append((cepat.max(), sentak.max(), max(tepi)))
    assert max(q[2] for q in parah) <= 1.002, "tepi gambar terlihat"
    assert max(q[0] for q in parah) < 16 and max(q[1] for q in parah) < 5.5, "gambar masih tertarik"

def uji_pengganti_dekat(batas=(.6, 1.5)):
    """
    Telefoto V60 sesekali tidak mengirim satu gambar. Selama HP digeser di depan benda dekat, gambar penggantinya harus berada di tempat
    yang sama dengan gambar yang seharusnya ada; di video 7.5 ia meleset 7 sampai 13 piksel (di sini 9 sampai
    20), dan itu terlihat sebagai sentakan.
    """
    hilang = list(range(40, 310, 9))
    for laju in (3, 9):
        for milik in (1, 0):
            for tunda in (0, 2):
                (penuh, _), (isi, tepi) = [uji_geser_dekat("", laju, hilang=h, milik=milik, tunda=tunda, rinci=True, tangan="tangan") for h in ((), hilang)]
                h = np.array(hilang); geser = penuh - isi; beda = np.linalg.norm(geser, axis=1)
                d = np.linalg.norm(geser[h] - (geser[h - 1] + geser[h + 1]) / 2, axis=1) # terhadap tetangganya: jalurnya sendiri boleh sedikit lain, asal halus
                s0, s1 = [np.linalg.norm(np.diff(j, 2, axis=0), axis=1) for j in (penuh, isi)]
                print(f"HP digeser {laju} cm/detik, {len(hilang)} gambar hilang, ganti dari yang {'baru' if milik else 'lama'}, diukur {tunda} bingkai kemudian: pengganti meleset rata-rata {d.mean():.2f}, paling jauh {d.max():.2f} piksel; "
                      f"semua bingkai {beda[20:].mean():.2f}, {beda[20:].max():.2f}; tepi {max(tepi):.3f}; sentakan {np.sqrt((s0[20:]**2).mean()):.2f} (lengkap) {np.sqrt((s1[20:]**2).mean()):.2f}, terbesar {s0[20:].max():.1f} {s1[20:].max():.1f}")
                hasil.append((d.mean(), d.max(), max(tepi)))
    assert max(h[2] for h in hasil) <= 1.002, "tepi gambar terlihat"
    assert max(h[0] for h in hasil) < batas[0] and max(h[1] for h in hasil) < batas[1], "gambar pengganti meleset"

hasil = []

# Kehilangan yang tersisa saat dua lensa berjalan: satu gambar di antara dua yang datang
JARANG = "1" * 30 + "21" * 8 + "1" * 20 + "221" * 6 + "1" * 30 + "2" * 10 + "1" * 60 + "212" * 8 + "1" * 60

def uji_isian(nama, jeda=JEDA, batas=(1, 5), geser=False, luas=(SX, SY)):
    """Bingkai yang hilang diganti gambar tetangganya yang diputar menurut giroskop: arah pandangnya harus sama dengan rekaman lengkap.
    [geser] = isi gambarnya sedang disejajarkan dengan lensa lain, bolak-balik sejauh sepersepuluh tinggi gambar dalam 0,6 detik. [luas] = luas pandang gambarnya."""
    SX, SY = luas
    S = np.zeros((400, 2), np.float32)
    if geser: S[:, 1] = SY * .1 * (1 - np.cos(np.arange(400) * np.pi / 18)); S[:, 0] = S[:, 1] * -.3
    def jalan(hilang):
        t = np.arange(0, 14, .001); arah = Slerp(t, gerakan(nama, t)); a = C.c_void_p(lib.stabil_buat()); g = np.arange(0, 13.9, 1 / 400)
        w = (arah(g[:-1]).inv() * arah(g[1:])).as_rotvec() * 400; tg = (g[:-1] + g[1:]) / 2; berat = arah(tg).inv().apply([0, 0, 9.81])
        ada = set(range(400)); k = 0
        if hilang: ada = set(np.cumsum([0] + [int(c) for c in hilang * 3])) & ada
        ay = SY / 1.15; ax = ay * 9 / 16; keluar = np.zeros(88, np.float32); hasil = {}; i = 0; asal = []
        for n in range(330):
            dekat = min(ada, key=lambda j: abs(j - n)); s = .5 + dekat / 30; tampil = .5 + n / 30; asal.append(s)
            while tg[i] < tampil + .1:
                ns = C.c_int64(int(tg[i] * 1e9)); lib.stabil_percepatan(a, ns, *map(C.c_float, berat[i])); lib.stabil_giroskop(a, ns, *map(C.c_float, w[i])); i += 1
            lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, tampil, SAPUAN])), P(np.array([SX, SY, SX, SY, -SX, -1, 0], np.float32)), 0, None, C.c_float(0), C.c_float(0))
            if n not in ada: # tetangga di sisi satunya menjadi cadangan
                lain = [j for j in ada if (j > n) != (dekat > n)]
                jauh = min(lain, key=lambda j: abs(j - n)) if lain else dekat
                if lain: lib.stabil_ganti(a, C.c_int64(n), C.c_double(.5 + jauh / 30), P(np.array([SX, SY, SX, SY], np.float32)))
                if geser: lib.stabil_geser(a, C.c_int64(n), *map(C.c_float, (*(S[dekat] - S[n]), *(S[jauh] - S[n]))), max(0, dekat - n), max(0, jauh - n))
            asal[-1] = (s, .5 + min(lain, key=lambda j: abs(j - n)) / 30) if n not in ada and lain else (s, s)
            if n >= 8:
                assert lib.stabil_hitung(a, 1, C.c_int64(n - 8), 1, C.c_float(0), C.c_float(8 / 30 + .02), C.c_float(ax), C.c_float(ay), P(keluar))
                q = keluar[:81].reshape(9, 3, 3)[4] @ np.array([0, 0, -1.]); q = q / -q[2]; saat = asal[n - 8][int(keluar[87])]
                q[:2] -= S[round((saat - .5) * 30)]; d = arah(saat).as_matrix() @ (q / np.linalg.norm(q))
                hasil[n - 8] = np.array([np.arctan2(d[0], d[1]), np.arcsin(d[2])]) * 540 / ax
        return np.array([hasil[k] for k in sorted(hasil)])[12:-12], len([n for n in range(330) if n not in ada])
    (penuh, _), (isi, banyak) = jalan(None), jalan(jeda)
    beda = np.linalg.norm(penuh - isi, axis=1)
    print(f"{nama:9} {banyak} dari 330 bingkai diisi{' sambil disejajarkan' if geser else ''}: selisih letak rata-rata {beda.mean():.2f}, paling jauh {beda.max():.2f} piksel")
    langkah = np.linalg.norm(np.diff(penuh, axis=0), axis=1).max()
    print(f"{'':9} gerakan tercepat {langkah:.0f} piksel per bingkai")
    assert beda.mean() < batas[0] and beda.max() < batas[1], "gambar pengisi meleset"

def uji_menoleh(derajat, cara=1, tunda=8):
    """Saat HP menoleh, gambarnya harus meluncur rata. Laju keluaran tidak boleh naik-turun lebih kasar daripada gerakan HP-nya."""
    t = np.arange(0, 9, .001); halus = lambda a: a * a * (3 - 2 * a); acak = np.random.default_rng(4)
    getar = lambda a: sum(a / 2.6 * np.sin(2 * np.pi * (f * t + acak.random())) for f in acak.uniform(.3, 6, 14))
    y = derajat * (halus(np.clip((t - 1.5) / 1.2, 0, 1)) - halus(np.clip((t - 4.5) / 1.2, 0, 1))) + getar(.25)
    v = lambda a, s: Rot.from_rotvec(np.outer(np.radians(a), s))
    arah = Slerp(t, v(y, [0, 0, 1]) * TEGAK * v(getar(.3), [1, 0, 0]) * v(getar(.25), [0, 0, 1]))
    a = C.c_void_p(lib.stabil_buat()); g = np.arange(0, 8.9, 1 / 400); i = 0
    w = (arah(g[:-1]).inv() * arah(g[1:])).as_rotvec() * 400; tg = (g[:-1] + g[1:]) / 2; berat = arah(tg).inv().apply([0, 0, 9.81])
    ay = SY / 1.15 if cara == 1 else .92 * SX * 16 / np.hypot(16, 9); ax = ay * 9 / 16
    keluar, jalur, asli = np.zeros(88, np.float32), [], []
    for n in range(230):
        s = .5 + n / 30
        while tg[i] < s + .1:
            ns = C.c_int64(int(tg[i] * 1e9)); lib.stabil_percepatan(a, ns, *map(C.c_float, berat[i])); lib.stabil_giroskop(a, ns, *map(C.c_float, w[i])); i += 1
        lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, SAPUAN])), P(np.array([SX, SY, SX, SY, -SX, -1, 0], np.float32)), 0, None, C.c_float(0), C.c_float(0))
        if n < tunda: continue
        assert lib.stabil_hitung(a, 1, C.c_int64(n - tunda), cara, C.c_float(0), C.c_float(tunda / 30 + .02), C.c_float(ax), C.c_float(ay), P(keluar))
        R = arah(s - tunda / 30).as_matrix()
        for d, o in ((keluar[:81].reshape(9, 3, 3)[4] @ np.array([0, 0, -1.]), jalur), (np.array([0, 0, -1.]), asli)):
            d = R @ (d / np.linalg.norm(d)); o.append(np.arctan2(d[0], d[1]) * 540 / ax)
    laju, gerak = np.diff(np.unwrap(jalur, period=2 * np.pi * 540 / ax))[5:], np.diff(np.unwrap(asli, period=2 * np.pi * 540 / ax))[5:]
    kasar, wajar = np.abs(np.diff(laju)).max(), np.abs(np.diff(gerak)).max()
    print(f"menoleh {derajat:3} derajat, cara {cara}: tercepat {np.abs(gerak).max():.0f} piksel per bingkai, perubahan laju paling kasar {kasar:.1f} (HP-nya {wajar:.1f})")
    assert kasar < max(8, wajar * 1.6), "gambar tersendat saat HP menoleh"

def gerak_zoom(x): # GerakZoom dari keadaan diam
    c = np.clip(x, 0, 1); return 5 * c ** 2 - 5 * c ** 3 + c ** 5

def uji_zoom(cara=1, lensa=False, batas=8, lebar=False):
    """
    Selama zoom 1x -> 3x -> 1x gambarnya harus tetap meluncur rata, juga saat pindah ke lensa yang ruang geraknya lebih sempit. [lebar] =
    Sinematik: selama zoom keluar penampungnya lebih lebar daripada yang tampil, lihat lebarPenampung di Logika.kt.
    """
    jerk = lambda x: (lambda c: c ** 3 * (10 - 15 * c + 6 * c * c))(np.clip(x, 0, 1))
    besar = lambda s: np.exp(np.log(3.17) * (gerak_zoom((s - 3) / .66) - gerak_zoom((s - 4.7) / .66)))
    kasar = []
    for benih in range(6):
        acak = np.random.default_rng(benih); t = np.arange(0, 9, .001)
        getar = lambda a, lo, hi: sum(a / 2.6 * np.sin(2 * np.pi * (f * t + acak.random())) for f in acak.uniform(lo, hi, 14))
        v = lambda a, s: Rot.from_rotvec(np.outer(np.radians(a), s))
        arah = Slerp(t, v(getar(.6, .15, 1.2) + getar(.12, 1.5, 7) + 2.5 * (benih % 2) * t, [0, 0, 1]) * TEGAK * v(getar(.5, .15, 1.2) + getar(.12, 1.5, 7), [1, 0, 0]) * v(getar(.4, .15, 3), [0, 0, 1]))
        a = C.c_void_p(lib.stabil_buat()); g = np.arange(0, 8.9, 1 / 400); i = 0
        w = (arah(g[:-1]).inv() * arah(g[1:])).as_rotvec() * 400; tg = (g[:-1] + g[1:]) / 2; berat = arah(tg).inv().apply([0, 0, 9.81])
        ay = SY / 1.15 if cara == 1 else .92 * SX * 16 / np.hypot(16, 9); ax = ay * 9 / 16
        keluar, jalur, zoom = np.zeros(88, np.float32), [], []
        for n in range(200):
            s = .5 + n / 30; z = besar(s); zoom.append(z); c = z * np.clip(besar(s + .15) / z, .6, 1) if lebar else z; lx = SX / c
            while tg[i] < s + .05:
                ns = C.c_int64(int(tg[i] * 1e9)); lib.stabil_percepatan(a, ns, *map(C.c_float, berat[i])); lib.stabil_giroskop(a, ns, *map(C.c_float, w[i])); i += 1
            if lensa: # ruangnya disempitkan perlahan oleh MesinGambar sebelum lensa 16:9 tampil, dan lega lagi sesudahnya
                x = np.clip((s - 3.4) / .45, 0, 1); lx *= 1 - .25 * x * x * (3 - 2 * x) * (s < 4.7)
            tele = lensa and 3.9 <= s < 4.7
            lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, SAPUAN])), P(np.array([SX / c, SY / c, lx, SY / c, -SX, -1, ay / z], np.float32)), 4 if tele else 0, None, C.c_float(0), C.c_float(0))
            if n < 8: continue
            m = n - 8
            assert lib.stabil_hitung(a, 1, C.c_int64(m), cara, C.c_float(0), C.c_float(8 / 30 + .02), C.c_float(ax / zoom[m]), C.c_float(ay / zoom[m]), P(keluar))
            d = arah(.5 + m / 30).as_matrix() @ (keluar[:81].reshape(9, 3, 3)[4] @ np.array([0, 0, -1.])); d /= np.linalg.norm(d)
            jalur.append((np.arctan2(d[0], d[1]), np.arcsin(d[2])))
        laju = np.diff(np.unwrap(np.array(jalur), axis=0), axis=0) * 270 / ax * np.array(zoom[1:len(jalur)])[:, None]
        kasar.append(np.linalg.norm(np.diff(laju, axis=0), axis=1)[20:].max())
    print(f"zoom 1x-3x-1x cara {cara}{', pindah lensa' if lensa else ''}{', penampung lebar' if lebar else ''}: perubahan laju paling kasar {np.median(kasar):.1f}, terparah {max(kasar):.1f} piksel per bingkai")
    assert max(kasar) < batas, "gambar melompat saat zoom"

def uji_mendahului(tunggu, batas=16, kali=1.):
    """Kembali dari 3x ke 1x: zoomnya sudah melebar sampai 0,93 kali sebelum lensa 1x siap. Tepi gambar lensa 3x (16:9) tidak boleh terlihat."""
    jerk = lambda x: (lambda c: c ** 3 * (10 - 15 * c + 6 * c * c))(np.clip(x, 0, 1))
    kasar, tepi = [], 0
    for benih in range(6):
        acak = np.random.default_rng(benih); t = np.arange(0, 6, .001)
        getar = lambda a, lo, hi: kali * sum(a / 2.6 * np.sin(2 * np.pi * (f * t + acak.random())) for f in acak.uniform(lo, hi, 14))
        v = lambda a, s: Rot.from_rotvec(np.outer(np.radians(a), s))
        arah = Slerp(t, v(getar(.6, .15, 1.2) + getar(.12, 1.5, 7) + 2.5 * (benih % 2) * t, [0, 0, 1]) * TEGAK * v(getar(.5, .15, 1.2) + getar(.12, 1.5, 7), [1, 0, 0]) * v(getar(.4, .15, 3), [0, 0, 1]))
        a = C.c_void_p(lib.stabil_buat()); g = np.arange(0, 5.9, 1 / 400); i = 0
        w = (arah(g[:-1]).inv() * arah(g[1:])).as_rotvec() * 400; tg = (g[:-1] + g[1:]) / 2; berat = arah(tg).inv().apply([0, 0, 9.81])
        ay = SY / 1.15; ax = ay * 9 / 16
        keluar, jalur, zoom, luas = np.zeros(88, np.float32), [], [], []
        for n in range(130):
            s = .5 + n / 30; x = s - 2.5
            z = 3.17 * np.exp(np.log(.93) * gerak_zoom(x / .3))
            tele = x < tunggu
            if not tele: z = np.exp(np.log(z) * (1 - gerak_zoom((x - tunggu) / .55)))
            zoom.append(z); gx, gy = (SX / 3.17 * .75, SY / 3.17) if tele else (SX, SY); luas.append((gx, gy))
            while tg[i] < s + .05:
                ns = C.c_int64(int(tg[i] * 1e9)); lib.stabil_percepatan(a, ns, *map(C.c_float, berat[i])); lib.stabil_giroskop(a, ns, *map(C.c_float, w[i])); i += 1
            lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, SAPUAN])), P(np.array([SX / z, SY / z, min(SX / z, gx), min(SY / z, gy), -SX, -1, ay / z], np.float32)), 4 if tele else 0, None, C.c_float(0), C.c_float(0))
            if n < 8: continue
            m = n - 8
            assert lib.stabil_hitung(a, 1, C.c_int64(m), 1, C.c_float(0), C.c_float(8 / 30 + .02), C.c_float(ax / zoom[m]), C.c_float(ay / zoom[m]), P(keluar))
            k = keluar[:81].reshape(9, 3, 3)
            for u in (-1, 0, 1):
                for w2 in (-1, 0, 1):
                    q = k @ np.array([u * ax / zoom[m], w2 * ay / zoom[m], -1.])
                    b = np.clip(-q[4][0] / q[4][2] * keluar[81] + .5, 0, 1) * 8; j = min(int(b), 7); q = q[j] * (1 - b + j) + q[j + 1] * (b - j)
                    if m > 20: tepi = max(tepi, abs(q[0] / q[2]) / luas[m][0], abs(q[1] / q[2]) / luas[m][1])
            d = arah(.5 + m / 30).as_matrix() @ (k[4] @ np.array([0, 0, -1.])); d /= np.linalg.norm(d)
            jalur.append((np.arctan2(d[0], d[1]), np.arcsin(d[2])))
        laju = np.diff(np.unwrap(np.array(jalur), axis=0), axis=0) * 270 / ax * np.array(zoom[1:len(jalur)])[:, None]
        kasar.append(np.linalg.norm(np.diff(laju, axis=0), axis=1)[20:].max())
    print(f"zoom mendahului lensa {tunggu:.2f} detik, goyangan {kali}x: tepi terpakai {tepi:.3f}, perubahan laju paling kasar {max(kasar):.1f} piksel per bingkai")
    assert tepi <= 1.001, "tepi gambar terlihat"
    assert max(kasar) < batas, "gambar melompat"

def uji_layar():
    """Layar menggambar satu bingkai beberapa kali dengan zoom yang terus melebar: tepinya tidak pernah terlihat dan letaknya tidak melompat."""
    tepi, lompat = 0, 0
    for nama in ("jalan", "tele", "sapu"):
        t = np.arange(0, 12, .001); arah = Slerp(t, gerakan(nama, t)); a = C.c_void_p(lib.stabil_buat()); g = np.arange(0, 11.9, 1 / 400); i = 0
        w = (arah(g[:-1]).inv() * arah(g[1:])).as_rotvec() * 400; tg = (g[:-1] + g[1:]) / 2; berat = arah(tg).inv().apply([0, 0, 9.81])
        z = 3 if nama == "tele" else 1; ay = SY / 1.15 / z; ax = ay * 9 / 16; h, o = np.zeros(88, np.float32), np.zeros(88, np.float32)
        for n in range(320):
            s = .5 + n / 30; c = .7 if n % 3 == 0 else 1 # penampung yang lebih lebar daripada biasanya
            while tg[i] < s + .05:
                ns = C.c_int64(int(tg[i] * 1e9)); lib.stabil_percepatan(a, ns, *map(C.c_float, berat[i])); lib.stabil_giroskop(a, ns, *map(C.c_float, w[i])); i += 1
            luas = SY * 9 / 16 / z / c, SY / z / c
            lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, SAPUAN])), P(np.array([*luas, *luas, -SX, -1, ay], np.float32)), 0, None, C.c_float(0), C.c_float(0))
            assert lib.stabil_hitung(a, 0, C.c_int64(n), 1, C.c_float(0), C.c_float(0), C.c_float(ax), C.c_float(ay), P(h))
            if n < 20: continue
            lalu = None
            for r in np.concatenate([[1.6, 1.2], np.linspace(1, 1.1 * c / 1.15, 25)]):
                lib.stabil_zoomkan(a, C.c_int64(n), C.c_float(r), P(h), P(o)); k = o[:81].reshape(9, 3, 3)
                assert abs(o[85] * r / h[85] - 1) < 1e-4 and abs(o[86] * r / h[86] - 1) < 1e-4 and np.allclose(o[81:85], h[81:85])
                if r >= 1: assert np.array_equal(o[:81], h[:81]), "zoom masuk tidak boleh menggeser gambarnya"
                for u in (-1, 0, 1):
                    for v in (-1, 0, 1):
                        q = k @ np.array([u * o[85], v * o[86], -1.]); b = np.clip(-q[4][0] / q[4][2] * o[81] + .5, 0, 1) * 8; j = min(int(b), 7); q = q[j] * (1 - b + j) + q[j + 1] * (b - j)
                        tepi = max(tepi, abs(q[0] / q[2]) / luas[0], abs(q[1] / q[2]) / luas[1])
                q = k[4] @ np.array([0, 0, -1.]); pusat = np.array([q[0] / q[2] / ax, q[1] / q[2] / ay]) * 270
                if lalu is not None and r < 1: lompat = max(lompat, np.abs(pusat - lalu).max() / (270 * (rl - r) / r))
                lalu, rl = pusat, r
    print(f"zoom di layar: tepi terpakai {tepi:.3f}, isinya bergeser paling cepat {lompat:.1f} kali laju zoomnya")
    assert tepi <= 1.002, "tepi gambar terlihat"
    assert lompat < 4, "gambar melompat"

uji_lensa()
uji_sisa()
dekat = [uji_geser_dekat("HP diam, 3x", 0), uji_geser_dekat("HP digeser pelan, 3x", 3), uji_geser_dekat("HP digeser cepat, 3x", 9, batas=.35), uji_geser_dekat("HP digeser, 3x horizon", 5, cara=2),
         uji_geser_dekat("HP digeser, 1x", 9, 1.), uji_geser_dekat("HP digeser, 6x", 3, 6., batas=.55), uji_geser_dekat("zoom keluar dari 3x", 9, batas=2., pinjam=True),
         uji_geser_dekat("di layar, 3x", 5, batas=.6, jalur=0)]
assert max(d[0] for d in dekat) <= 1.002, "tepi gambar terlihat"
assert all(d[1] < d[2] for d in dekat), "masih goyang"
uji_pengganti_dekat()
uji_mengitari()
uji_menyambar()
uji_layar()
uji_layar_menyahut()
uji_zoom()
uji_zoom(lebar=True)
uji_zoom(lensa=True, batas=16)
uji_zoom(cara=2)
for tunggu in (.15, .3, .5, 1.): uji_mendahului(tunggu)
uji_mendahului(.3, batas=60, kali=4.)
for derajat in (10, 30, 60, 90): uji_menoleh(derajat)
for derajat in (10, 30, 60): uji_menoleh(derajat, 2)
uji_menoleh(60, tunda=16)
uji_isian("diam")
uji_isian("jalan")
uji_isian("diam", geser=True)
uji_isian("jalan", geser=True)
uji_isian("sapu")
uji_isian("toleh", batas=(3, 80)) # HP menoleh 90 piksel per bingkai: kadang gambar terdekat tidak memuat bagian yang harus tampil
uji_isian("toleh", JARANG, (1, 12))
uji_isian("tele", JARANG, (1, 12), luas=(.25 * 9 / 16, .25)) # Sinematik di 3x: ruang geraknya sempit, jadi pengisi butuh cadangan
uji("diam", 1)
uji("jalan", 1)
uji("jalan", 1, tunda=8)
uji("jalan", 2)
uji("terbalik", 2)
uji("jalan", 1, sisi=1)
uji("jalan", 2, sisi=1)
uji("terbalik", 2, sisi=1)
uji("sapu", 1, tunda=8, hilang=True)
uji("jalan", 1, tunda=8, hilang=True)
uji("terbalik", 2, hilang=True)
print("lulus")
