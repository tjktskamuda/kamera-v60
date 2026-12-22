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
lib.stabil_hitung.restype = C.c_bool
P = lambda a: a.ctypes.data_as(C.c_void_p)
TEGAK = Rot.from_matrix(np.array([[1, 0, 0], [0, 0, -1], [0, 1, 0.]])) # HP tegak menghadap ke depan
SX, SY, SAPUAN = .564, .752, .020 # luas pandang lensa utama 4:3 dan lama rana bergulir

def gerakan(nama, t):
    acak = np.random.default_rng(3)
    getar = lambda a, lo, hi: sum(a / 2.6 * np.sin(2 * np.pi * (f * t + acak.random())) for f in acak.uniform(lo, hi, 14))
    if nama == "diam": y, p, r = getar(.4, .2, 9), getar(.35, .2, 9), getar(.4, .2, 8)
    else:
        y = 1.1 * np.sin(2 * np.pi * .95 * t) + getar(.35, 2, 7)
        p = 1.0 * np.sin(2 * np.pi * 1.9 * t + 1) + getar(.4, 2.5, 8)
        r = 1.3 * np.sin(2 * np.pi * .95 * t + 2) + getar(.3, 2, 6)
    if nama == "terbalik": r = r + 180 * np.sin(np.pi * np.clip((t - 2) / 8, 0, 1)) ** 2
    v = lambda a, s: Rot.from_rotvec(np.outer(np.radians(a), s))
    return v(y, [0, 0, 1]) * TEGAK * v(p, [1, 0, 0]) * v(r, [0, 0, 1])

def uji(nama, cara, tunda=10, sisi=-1): # sisi: -1 kamera belakang, 1 kamera depan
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
    keluar, hasil, i = np.zeros(87, np.float32), [], 0
    def ambil(id, depan):
        assert lib.stabil_hitung(a, 1, C.c_int64(id), cara, C.c_float(0), C.c_float(depan), C.c_float(ax), C.c_float(ay), P(keluar))
        hasil.append(keluar.copy())
    for n, s in enumerate(bingkai):
        while tg[i] < s + .05:
            ns = C.c_int64(int(tg[i] * 1e9))
            lib.stabil_percepatan(a, ns, *map(C.c_float, berat[i]))
            lib.stabil_giroskop(a, ns, *map(C.c_float, w[i]))
            i += 1
        lib.stabil_bingkai(a, C.c_int64(n), P(np.array([s, s, SAPUAN])), P(np.array([SX, SY, SX, SY, -SX, sisi], np.float32)), 0, None, C.c_float(0), C.c_float(0))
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
    diam = keluar.copy()
    diam[:81] = np.tile(np.eye(3).ravel(), 9)
    asli, (sentak, tepi, miring) = ukur([diam] * len(bingkai))[0], ukur(hasil)
    print(f"{nama:9} cara {cara} {'depan' if sisi > 0 else 'belakang':8}: sentakan {asli:5.1f} -> {sentak:4.2f} piksel, tepi terpakai {tepi:.3f}, kemiringan paling besar {miring:.1f} derajat")
    assert sentak < asli * .06, "masih goyang"
    assert tepi <= 1.001, "tepi gambar terlihat"
    if cara == 2: assert miring < 2, "horizon miring"

uji("diam", 1)
uji("jalan", 1)
uji("jalan", 1, tunda=8)
uji("jalan", 2)
uji("terbalik", 2)
uji("jalan", 1, sisi=1)
uji("jalan", 2, sisi=1)
uji("terbalik", 2, sisi=1)
print("lulus")
