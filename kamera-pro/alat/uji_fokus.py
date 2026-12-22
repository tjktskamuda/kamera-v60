# Menguji inti Sinematik (cpp/fokus.cpp) di komputer: benda bergerak di depan latar yang ikut bergoyang.
# Butuh g++ dan numpy. Jalankan: python3 alat/uji_fokus.py
import ctypes as C, pathlib, subprocess, tempfile
import numpy as np

L, T = 168, 308
sumber = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/cpp/fokus.cpp"
so = pathlib.Path(tempfile.mkdtemp()) / "fokus.so"
subprocess.check_call(["g++", "-O3", "-ffast-math", "-Wall", "-shared", "-fPIC", "-std=c++17", "-o", so, sumber])
lib = C.CDLL(str(so))
lib.fokus_buat.restype = C.c_void_p
P = lambda a: a.ctypes.data_as(C.c_void_p)
f = C.c_void_p(lib.fokus_buat())

acak = np.random.default_rng(1)
def tekstur(w, h, warna):
    t = np.kron(acak.uniform(-1, 1, (h // 6 + 1, w // 6 + 1)), np.ones((6, 6)))[:h, :w]
    return (np.array(warna) + 60 * t[..., None]).clip(0, 255)
latar, benda = tekstur(400, 500, (90, 120, 150)), tekstur(200, 200, (190, 90, 60))
yy, xx = np.mgrid[0:T, 0:L]

def adegan(j):
    cx, cy = 84 + 40 * np.sin(j / 7), 150 + 25 * np.sin(j / 5)
    gx, gy = int(100 + 9 * np.sin(j / 4)), int(90 + 6 * np.cos(j / 6))
    g = latar[yy + gy, xx + gx].copy()
    m = ((xx - cx) / 38) ** 2 + ((yy - cy) / 62) ** 2 < 1
    g[m] = benda[(yy - int(cy) + 100)[m], (xx - int(cx) + 100)[m]]
    d = np.where(m, 6 + (yy - cy) / 62 * 0.9, 1 + yy / T * 0.8) # permukaan benda miring, tidak rata
    return np.dstack([g, np.full((T, L), 255)]).astype(np.uint8), m, d.astype(np.float32), (cx / L, cy / T)

minta, salah, meleset = None, [], []
for j in range(90):
    rgba, m, d, pusat = adegan(j)
    keluar = np.zeros((T, L, 2), np.uint8)
    lib.fokus_bingkai(f, P(np.ascontiguousarray(rgba)), None, 256, 0, C.c_float(0.033), P(keluar))
    if j == 12: lib.fokus_pilih(f, C.c_float(pusat[0]), C.c_float(pusat[1]))
    if minta and j - minta[0] >= 4: # hasil model selalu terlambat beberapa bingkai
        lib.fokus_terima(f, P(np.ascontiguousarray(minta[1])), L, T, 0)
        minta = None
    if not minta:
        lib.fokus_mulai(f)
        minta = (j, d)
    if j > 25:
        tajam = np.abs(keluar[..., 0].astype(int) - 128) < 30
        salah.append(np.mean(tajam != m) * 100)
        k = np.zeros(5, np.float32)
        lib.fokus_keadaan(f, P(k))
        meleset.append(np.hypot((k[3] - pusat[0]) * L, (k[4] - pusat[1]) * T))
print(f"salah tajam/blur: rata-rata {np.mean(salah):.1f}%, terburuk {np.max(salah):.1f}% | titik fokus meleset paling jauh {np.max(meleset):.0f} dari lebar {L}")
assert np.mean(salah) < 4 and np.max(salah) < 8, "blur tidak mengikuti benda"
assert np.max(meleset) < 30 and k[1] == 1, "titik fokus lepas dari benda"
print("lulus")
