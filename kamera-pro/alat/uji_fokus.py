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
        k = np.zeros(12, np.float32)
        lib.fokus_keadaan(f, P(k))
        meleset.append(np.hypot((k[3] - pusat[0]) * L, (k[4] - pusat[1]) * T))
print(f"salah tajam/blur: rata-rata {np.mean(salah):.1f}%, terburuk {np.max(salah):.1f}% | titik fokus meleset paling jauh {np.max(meleset):.0f} dari lebar {L}")
assert np.mean(salah) < 4 and np.max(salah) < 8, "blur tidak mengikuti benda"
assert np.max(meleset) < 30 and k[1] == 1, "titik fokus lepas dari benda"

# Jeruji kipas: pola berulang yang tembus pandang, kamera goyang, dan hasil model datang jauh terlambat. Petanya tidak boleh sobek.
def jeruji(j, besar=1.):
    gx, gy = 7 * np.sin(j / 2.3), 5 * np.sin(j / 3.1 + 1)
    cx, cy = 84 + gx, 150 + gy
    u, v = xx - cx, yy - cy
    r, a = np.hypot(u / 60 / besar, v / 74 / besar), np.arctan2(v, u)
    m = r < 1
    garis = np.clip(1.6 - np.minimum(np.abs((a * 60 / (2 * np.pi)) % 1 - .5) * r * 16, np.abs((r * 7) % 1 - .5) * 9), 0, 1) * m
    tembok = np.array([190, 165, 60.]) + 6 * np.sin((xx - gx) / 31)[..., None]
    g = tembok * (1 - garis[..., None]) + np.array([35, 38, 45.]) * garis[..., None]
    g[r < .22] = (45, 80, 85)
    g = np.clip(g + acak.normal(0, 4, g.shape), 0, 255)
    return np.dstack([g, np.full((T, L), 255)]).astype(np.uint8), m, np.where(m, 5., 1.5).astype(np.float32)
ky, kx = np.mgrid[0:256, 0:256]
def topeng(m, kabur):
    """Topeng 256 x 256 dari model orang: orang sungguhan bertepi jelas, sedangkan benda yang dikira orang hanya berupa noda yang bimbang."""
    if kabur: return np.exp(-((kx - 128) ** 2 + (ky - 250) ** 2) / 2 / 55 ** 2).astype(np.float32)
    return np.ascontiguousarray(m[ky * T // 256, kx * L // 256] * 0.98, np.float32)

for nama, orang, besar, luput in (("tanpa topeng", None, 1, ()), ("dikira orang", True, 1, ()), ("orang sungguhan", False, 1, ()), ("kecil", None, 0.4, ()),
                                  ("model luput", None, 1, (4, 6, 7))): # hasil nomor 4, 6, dan 7 tidak melihat kipasnya sama sekali
    lib.fokus_ulang(f)
    minta, ke, sobek, latar, diakui = None, 0, [], [], []
    for j in range(80):
        rgba, m, d = jeruji(j, besar)
        keluar = np.zeros((T, L, 2), np.uint8)
        t = None if orang is None else topeng(m, orang)
        lib.fokus_bingkai(f, P(np.ascontiguousarray(rgba)), None if t is None else P(t), 256, 0, C.c_float(0.033), P(keluar))
        diakui.append(lib.fokus_sungguhan(f))
        if minta and j - minta[0] >= 9:
            lib.fokus_terima(f, P(np.ascontiguousarray(minta[1])), L, T, 0)
            minta = None
        if not minta:
            lib.fokus_mulai(f)
            ke += 1
            minta = (j, np.where(m, 1.6, d + yy / T).astype(np.float32) if ke in luput else d)
        if j > 25:
            k = np.abs(keluar[..., 0].astype(int) - 128)
            dalam = m # tepi benda sekecil itu selalu meleset beberapa titik, jadi yang dinilai bagian dalamnya
            for _ in range(4 if besar < 1 else 0): dalam = dalam & np.roll(dalam, 1, 0) & np.roll(dalam, -1, 0) & np.roll(dalam, 1, 1) & np.roll(dalam, -1, 1)
            sobek.append(np.mean(k[dalam] > 40) * 100)
            latar.append(np.median(k[~m]))
    print(f"jeruji, {nama}: ikut dikaburkan rata-rata {np.mean(sobek):.1f}%, terburuk {np.max(sobek):.1f}%, kabur temboknya {np.mean(latar):.0f} (terlemah {np.min(latar):.0f}) dari 127")
    assert np.mean(latar) > 60 and np.min(latar) > 40, "efeknya padam, bukan petanya yang benar"
    assert np.mean(sobek) < 2 and np.max(sobek) < 6, "peta sobek pada pola berulang"
    # Orang baru diakui setelah topengnya pasti selama 1,2 detik; benda yang mirip hanya pasti sebentar
    assert all(diakui[45:]) and not any(diakui[:30]) if orang is False else not any(diakui), "salah membedakan orang dari benda"

# Lensa 3x berganti ke 1x: sebagian besar gambarnya belum pernah dilihat model. Lemari di bawah gambar 3x bergeser ke tengah, tetapi
# fokusnya tidak boleh ikut berpindah ke sana sebelum hasil model yang baru datang; kalau tidak, seluruh temboknya mendadak kabur.
acak = np.random.default_rng(5)
def halusi(a, n):
    for _ in range(n): a = (np.roll(a, 1, 0) + np.roll(a, -1, 0) + np.roll(a, 1, 1) + np.roll(a, -1, 1) + 2 * a) / 6
    return a
BT, BL = 3 * T, 3 * L
dunia = halusi(acak.normal(0, 1, (BT, BL)), 4); dunia = np.clip(120 + dunia / dunia.std() * 38, 0, 255)
def lihat(z):
    v = np.clip(((yy + .5 - T / 2) / z + T / 2) * 3, 0, BT - 1).astype(int); u = np.clip(((xx + .5 - L / 2) / z + L / 2) * 3, 0, BL - 1).astype(int)
    lemari = (v > BT * 0.56) & (v < BT * 0.8) & (abs(u - BL * 0.45) < BL * 0.2)
    g = np.where(lemari, 255 - dunia[v, u] * 0.8, dunia[v, u]).astype(np.uint8)
    return np.dstack([g, g, g, np.full_like(g, 255)]), lemari, np.where(lemari, 3.0, 1.0).astype(np.float32)
lib.fokus_ulang(f)
minta, tembok = None, []
for j in range(90):
    z = 3 ** (1 - np.clip((j - 45) / 20, 0, 1))
    rgba, lemari, d = lihat(z)
    keluar = np.zeros((T, L, 2), np.uint8)
    lib.fokus_bingkai(f, P(np.ascontiguousarray(rgba)), None, 256, 0, C.c_float(0.033), P(keluar))
    if minta and j - minta[0] >= 9:
        lib.fokus_terima(f, P(np.ascontiguousarray(minta[1])), L, T, 0)
        minta = None
    if not minta and j < 36:
        lib.fokus_mulai(f)
        minta = (j, d)
    if j > 40: tembok.append(np.median(np.abs(keluar[..., 0].astype(int) - 128)[~lemari & (yy < T * 0.5)]))
print(f"ganti lensa 3x ke 1x: kabur tembok yang difokuskan sebelum {np.mean(tembok[:5]):.0f}, sesudahnya terburuk {np.max(tembok[25:]):.0f} dari 127")
assert np.mean(tembok[:5]) < 20 and np.max(tembok) < 40, "fokus berpindah karena jarak yang baru tebakan"

# Benda dekat di depan tembok, dengan ujung meja yang jauh lebih dekat lagi di tepi bawah. Meja itu menghabiskan rentang petanya; blur
# temboknya tidak boleh hilang karenanya. Lalu zoom masuk ke 3x dan kembali: petanya harus langsung pas lagi tanpa hasil model yang baru.
lib.fokus_zoom.argtypes = [C.c_void_p, C.c_float]
def ruangan(z):
    v = np.clip(((yy + .5 - T / 2) / z + T / 2) * 3, 0, BT - 1).astype(int); u = np.clip(((xx + .5 - L / 2) / z + L / 2) * 3, 0, BL - 1).astype(int)
    m = ((u - BL * 0.47) / (BL * 0.13)) ** 2 + ((v - BT * 0.45) / (BT * 0.14)) ** 2 < 1
    meja = v > BT * 0.93
    g = np.where(m, dunia[v, u] * 0.35, dunia[v, u]).astype(np.uint8)
    d = 1.2 - 0.4 * (v < BT * 0.4) + 0.6 * v / BT
    return np.dstack([g, g, g, np.full_like(g, 255)]), m, np.where(meja, 9.0, np.where(m, 3.0, d)).astype(np.float32)
lib.fokus_ulang(f)
minta, H = None, {}
for j in range(190):
    z = 3 ** (np.clip((j - 60) / 20, 0, 1) - np.clip((j - 140) / 20, 0, 1))
    rgba, m, d = ruangan(z)
    keluar = np.zeros((T, L, 2), np.uint8)
    lib.fokus_zoom(f, z)
    lib.fokus_bingkai(f, P(np.ascontiguousarray(rgba)), None, 256, 0, C.c_float(0.033), P(keluar))
    if minta and j - minta[0] >= 9:
        lib.fokus_terima(f, P(np.ascontiguousarray(minta[1])), L, T, 0)
        minta = None
    if not minta and j < 128: # sesudah itu model tidak sempat lagi
        lib.fokus_mulai(f)
        minta = (j, d)
    k = np.abs(keluar[..., 0].astype(int) - 128); luar = ~m & (yy < T * 0.8)
    for _ in range(5): luar = luar & np.roll(luar, 1, 0) & np.roll(luar, -1, 0) & np.roll(luar, 1, 1) & np.roll(luar, -1, 1)
    H[j] = np.median(k[luar]), np.percentile(k[luar], 10), np.mean(k[m] > 40) * 100
for nama, a, b in (("1x", 40, 60), ("3x", 110, 128), ("zoom keluar", 141, 160), ("kembali di 1x", 160, 190)):
    v = np.array([H[j] for j in range(a, b)])
    print(f"meja di depan, {nama}: kabur tembok {v[:, 0].min():.0f} (bagian terlemah {v[:, 1].min():.0f}) dari 127, benda yang ikut kabur {v[:, 2].max():.1f}%")
    assert v[:, 0].min() > 70 and v[:, 1].min() > 25 and v[:, 2].max() < 8, "blurnya hilang, atau bendanya ikut kabur"

# Kipas kecil di tembok jauh. Di 1x model menghabiskan rentangnya untuk gorden dan plafon yang lebih dekat, jadi kipasnya nyaris serata temboknya; di 3x
# kipasnya yang paling dekat. Saat zoom keluar petanya berganti ke yang diingat, dan kipasnya tidak boleh ikut kabur karena angkanya beda.
def kamar(z):
    v = np.clip(((yy + .5 - T / 2) / z + T / 2) * 3, 0, BT - 1).astype(int); u = np.clip(((xx + .5 - L / 2) / z + L / 2) * 3, 0, BL - 1).astype(int)
    m = ((u - BL * 0.47) / (BL * 0.09)) ** 2 + ((v - BT * 0.48) / (BT * 0.06)) ** 2 < 1
    gorden = u > BL * 0.75
    g = np.where(m, 255 - dunia[v, u] * 0.8, dunia[v, u]).astype(np.uint8)
    d = np.where(m, 3.0, 1.0) if z > 1.8 else np.where(gorden, 9.0, np.where(m, 1.4, 1.0 + 14.0 * np.clip(0.42 - v / BT, 0, 1) + 5.0 * np.clip(v / BT - 0.6, 0, 1)))
    return np.dstack([g, g, g, np.full_like(g, 255)]), m, d.astype(np.float32)
lib.fokus_ulang(f)
minta, kabur, latar = None, [], []
for j in range(200):
    z = 3 ** (np.clip((j - 50) / 20, 0, 1) - np.clip((j - 130) / 20, 0, 1))
    rgba, m, d = kamar(z)
    keluar = np.zeros((T, L, 2), np.uint8)
    lib.fokus_zoom(f, z)
    lib.fokus_bingkai(f, P(np.ascontiguousarray(rgba)), None, 256, 0, C.c_float(0.033), P(keluar))
    if minta and j - minta[0] >= 24: # di V60 bisa 0,9 detik selagi dua lensa menyala
        lib.fokus_terima(f, P(np.ascontiguousarray(minta[1])), L, T, 0)
        minta = None
    if not minta:
        lib.fokus_mulai(f)
        minta = (j, d)
    k = np.abs(keluar[..., 0].astype(int) - 128)
    if j >= 126: kabur.append(np.mean(k[m])); latar.append(np.mean(k[~m]))
print(f"kipas jauh, zoom keluar: kipasnya kabur paling banyak {max(kabur):.0f} dari 127, latarnya dari {latar[0]:.0f} memudar paling cepat {max(-np.diff(latar)):.0f} per gambar")
assert latar[0] > 60, "di 3x latarnya seharusnya kabur"
assert max(kabur) < 10, "objeknya ikut kabur saat petanya berganti"
assert max(-np.diff(latar)) < 45, "blurnya berkedip"

# Kursi hitam di tengah, laci berpola jelas di kanan bawahnya, jaraknya hampir sama. Tempat fokus telefoto harus sudah di kursinya selagi yang
# tampil masih 1x, dan tetap di titik yang sama setelah 3x tampil; kalau tidak, lensanya mencari fokus di depan penonton.
def kursi(z):
    v = np.clip(((yy + .5 - T / 2) / z + T / 2) * 3, 0, BT - 1).astype(int); u = np.clip(((xx + .5 - L / 2) / z + L / 2) * 3, 0, BL - 1).astype(int)
    m = (abs(u - BL * 0.5) < BL * 0.09) & (abs(v - BT * 0.48) < BT * 0.2)
    laci = (u > BL * 0.6) & (v > BT * 0.56) & (v < BT * 0.95)
    g = np.where(m, 40 + dunia[v, u] * 0.12, np.where(laci, 255 - dunia[v, u], dunia[v, u] * 0.5)).astype(np.uint8)
    return np.dstack([g, g, g, np.full_like(g, 255)]), m, np.where(m, 3.0, np.where(laci, 2.9, 1.0)).astype(np.float32)
lib.fokus_tele.argtypes = [C.c_void_p, C.c_float]
lib.fokus_tele(f, 2.9)
lib.fokus_ulang(f)
minta, H = None, {}
for j in range(150):
    z = 3 ** np.clip((j - 60) / 20, 0, 1)
    rgba, m, d = kursi(z)
    keluar = np.zeros((T, L, 2), np.uint8)
    lib.fokus_zoom(f, z)
    lib.fokus_bingkai(f, P(np.ascontiguousarray(rgba)), None, 256, 0, C.c_float(0.033), P(keluar))
    if minta and j - minta[0] >= 12:
        lib.fokus_terima(f, P(np.ascontiguousarray(minta[1])), L, T, 0)
        minta = None
    if not minta:
        lib.fokus_mulai(f)
        minta = (j, d)
    k = np.zeros(12, np.float32)
    lib.fokus_keadaan(f, P(k))
    H[j] = [(q - 0.5) * 2.9 / z + 0.5 for q in k[7:9]] + [m[int(k[8] * T), int(k[7] * L)]] # dalam gambar telefoto
v = np.array([H[j] for j in range(50, 150)])
pindah = np.abs(v[:, :2] - v[0, :2]).max()
print(f"fokus telefoto: sebelum tampil di {v[0, 0] * 100:.0f} {v[0, 1] * 100:.0f}, sesudahnya bergeser paling jauh {pindah * 100:.0f} dari 100, di bendanya {v[:, 2].mean() * 100:.0f}% waktu")
assert v[:, 2].all() and v[:, :2].min() > 0.15 and v[:, :2].max() < 0.85, "telefoto diarahkan ke luar objeknya"
assert pindah < 0.1, "tempat fokusnya berpindah sesudah telefoto tampil"

# Pucuk benda yang tembus pandang: model kadang melihatnya, kadang melihat tembok di belakangnya. Di video 6.9 pucuknya kabur lalu tajam lagi.
pola1, pola2 = tekstur(400, 500, (90, 120, 150)), tekstur(400, 400, (190, 90, 60))
def botol(tampak):
    m = (abs(xx - 84) < 16) & (yy > 100) & (yy < 215); pucuk = m & (yy < 128)
    g = np.where(m[..., None], pola2[yy, xx], pola1[yy + 60, xx + 60])
    return np.dstack([g, np.full((T, L), 255)]).astype(np.uint8), m, pucuk, np.where(m & (tampak | ~pucuk), 3.0, 1 + yy / T * 0.3).astype(np.float32)
lib.fokus_tele(f, 0.)
lib.fokus_zoom(f, 1.)
lib.fokus_ulang(f)
minta, ke, H = None, 0, []
for j in range(330):
    tampak = ke < 4 or (ke % 2 == 0 and j < 240) # berselang-seling, lalu benar-benar hilang
    rgba, m, pucuk, d = botol(tampak)
    keluar = np.zeros((T, L, 2), np.uint8)
    lib.fokus_bingkai(f, P(np.ascontiguousarray(rgba)), None, 256, 0, C.c_float(0.033), P(keluar))
    if minta and j - minta[0] >= 12:
        lib.fokus_terima(f, P(np.ascontiguousarray(minta[1])), L, T, 0); minta = None; ke += 1
    if not minta: lib.fokus_mulai(f); minta = (j, d)
    b = np.abs(keluar[..., 0].astype(int) - 128); inti = pucuk & (abs(xx - 84) < 11) & (yy > 106) & (yy < 122)
    H.append((b[inti].mean(), b[(abs(xx - 84) < 11) & (yy > 140) & (yy < 200)].mean(), b[(abs(xx - 84) > 40)].mean()))
H = np.array(H)
print(f"pucuk tembus pandang: selagi berselang kaburnya paling banyak {H[60:240, 0].max():.0f}, bendanya {H[60:, 1].max():.0f}, latarnya {H[60:, 2].min():.0f} dari 127; sesudah benar-benar hilang {H[300:, 0].min():.0f}")
assert H[60:240, 0].max() < 30 and H[60:, 1].max() < 20, "pucuknya kabur lalu tajam lagi"
assert H[300:, 0].min() > 40 and H[60:, 2].min() > 60, "bagian yang benar-benar jauh harus tetap kabur"

# Zoom 7.0 lebih cepat, dan selama zoom keluar gambarnya disusun lebih lebar daripada yang tampil (lebarPenampung), jadi isinya bisa mengecil 30%
# dalam satu bingkai. Pelacaknya harus tetap mengenali gerakannya; kalau tidak, petanya dibuang dan blurnya hilang sampai model selesai menghitung lagi.
def cepat(j):
    g = lambda x: (lambda c: 5 * c ** 2 - 5 * c ** 3 + c ** 5)(np.clip(x, 0, 1))
    z = lambda n: 3.1 ** (g((n - 50) / 20) - g((n - 130) / 17))
    return z(j) * np.clip(z(j + 4.5) / z(j), 0.6, 1), z(j)
for nama, adegan3, lompat in (("kipas", kamar, 1), ("kursi", kursi, 1), ("kursi, separuh bingkainya hilang", kursi, 2), ("kursi, HP tersendat", kursi, 4)):
    lib.fokus_ulang(f)
    minta, kabur, latar, langkah, lalu = None, [], [], 0, 1
    for j in range(200):
        if (50 <= j < 75 or 128 <= j < 150) and j % lompat: continue
        z, _ = cepat(j)
        langkah = max(langkah, abs(np.log(z / lalu))); lalu = z
        rgba, m, d = adegan3(z)
        keluar = np.zeros((T, L, 2), np.uint8)
        lib.fokus_zoom(f, z)
        lib.fokus_bingkai(f, P(np.ascontiguousarray(rgba)), None, 256, 0, C.c_float(0.033), P(keluar))
        if minta and j - minta[0] >= 20:
            lib.fokus_terima(f, P(np.ascontiguousarray(minta[1])), L, T, 0)
            minta = None
        if not minta:
            lib.fokus_mulai(f)
            minta = (j, d)
        k = np.abs(keluar[..., 0].astype(int) - 128)
        if 50 <= j < 175: kabur.append((j, np.mean(k[m]))); latar.append((j, np.mean(k[~m & (yy < T * 0.5)])))
    kabur = max(b for _, b in kabur); masuk, keluarnya = min(b for n, b in latar if n < 125), min(b for n, b in latar if n >= 125)
    print(f"zoom cepat, {nama}: isinya berubah sampai {langkah * 100:.0f}% per bingkai; objeknya kabur paling banyak {kabur:.0f}, latar terlemah {masuk:.0f} saat masuk, {keluarnya:.0f} saat keluar, dari 127")
    if adegan3 is kursi: assert kabur < 12 and min(masuk, keluarnya) > 90, "petanya lepas selagi zoom"

# Kipas yang sama, tetapi sesudah zoom keluar gordennya ikut masuk ke jendela pemilihan fokus dan jauh lebih jelas terpisah daripada kipasnya
# (detik 63 di video 7.3). Selama satu setengah detik fokusnya tetap di kipas. Bila kemudian ada benda lain tepat di tempatnya, fokusnya ikut.
def samping(z, tangan=False):
    v = np.clip(((yy + .5 - T / 2) / z + T / 2) * 3, 0, BT - 1).astype(int); u = np.clip(((xx + .5 - L / 2) / z + L / 2) * 3, 0, BL - 1).astype(int)
    m = ((u - BL * 0.47) / (BL * 0.09)) ** 2 + ((v - BT * 0.48) / (BT * 0.06)) ** 2 < 1
    dekat = (abs(u - BL * 0.5) < BL * 0.22) & (v > BT * 0.38) if tangan else np.zeros_like(m)
    g = np.where(dekat, dunia[v, u] * 0.5 + 100, np.where(m, 255 - dunia[v, u] * 0.8, dunia[v, u])).clip(0, 255).astype(np.uint8)
    d = np.where(m, 3.0, 1.0) if z > 1.8 else np.where(u > BL * 0.6, 4.0, np.where(m, 1.5, 1.0 + 5.0 * np.clip(v / BT - 0.55, 0, 1)))
    return np.dstack([g, g, g, np.full_like(g, 255)]), dekat if tangan else m, np.where(dekat, 9.0, d).astype(np.float32)
lib.fokus_ulang(f)
minta, kabur, tangan = None, [], []
for j in range(180):
    z = 3 ** (1 - np.clip((j - 60) / 20, 0, 1))
    rgba, m, d = samping(z, j >= 135)
    keluar = np.zeros((T, L, 2), np.uint8)
    lib.fokus_zoom(f, z)
    lib.fokus_bingkai(f, P(np.ascontiguousarray(rgba)), None, 256, 0, C.c_float(0.033), P(keluar))
    if minta and j - minta[0] >= 12:
        lib.fokus_terima(f, P(np.ascontiguousarray(minta[1])), L, T, 0)
        minta = None
    if not minta:
        lib.fokus_mulai(f)
        minta = (j, d)
    k = np.abs(keluar[..., 0].astype(int) - 128)
    if 60 <= j < 128: kabur.append(np.mean(k[m]))
    if j >= 170: tangan.append(np.mean(k[m]))
print(f"gorden di sebelah kipas: kipasnya kabur paling banyak {max(kabur):.0f} dari 127; benda yang datang di depannya kabur {max(tangan):.0f}")
assert max(kabur) < 14, "fokusnya pindah ke gorden"
assert max(tangan) < 14, "fokusnya tidak mau pindah ke benda yang baru"

# HP mengitari mikrofon berbusa: mikrofonnya diam di tengah gambar dan hampir polos, latarnya meluncur kurang dari satu titik tiap bingkai.
# Sampai peta berikutnya datang topengnya harus tetap di mikrofonnya. Di video 7.7 (detik 35) topengnya terseret latarnya keluar dari bendanya.
acak = np.random.default_rng(5)
def ratakan(a, s):
    k = np.exp(-np.arange(-int(4 * s), int(4 * s) + 1) ** 2 / (2 * s * s)); k /= k.sum()
    for sumbu in (0, 1): a = np.apply_along_axis(np.convolve, sumbu, a, k, "same")
    return a
def ambil(a, x, y):
    u, v = x.astype(int), y.astype(int); p, q = x - u, y - v
    return (a[v, u] * (1 - p) + a[v, u + 1] * p) * (1 - q) + (a[v + 1, u] * (1 - p) + a[v + 1, u + 1] * p) * q
def lonjong(besar): return ((xx - L * 0.5) / (L * 0.2)) ** 2 + ((yy - T * 0.52) / (T * 0.19)) ** 2 < besar ** 2
lapang = ratakan(acak.normal(0, 1, (T + 160, 520)), 5); lapang = 120 + lapang / lapang.std() * 45
for nama, laju in (("pelan", 0.9), ("sedang", 1.7), ("cepat", 3.0)):
    m = lonjong(1)
    busa = 48 + 26 * np.clip(1 - np.hypot((xx - L * 0.42) / (L * 0.3), (yy - T * 0.42) / (T * 0.3)), 0, 1) + ratakan(acak.normal(0, 1, (T, L)), 1.5) * 4
    halus = ratakan(m.astype(float), 1)
    lib.fokus_ulang(f); lib.fokus_zoom(f, 3.)
    minta, kabur, terlewat = None, [], []
    for j in range(150):
        geser = max(0, j - 60) * laju
        latar = ambil(lapang, xx + 20 + geser, yy + 20 + 0.15 * geser)
        g = np.clip(latar * (1 - halus) + busa * halus + acak.normal(0, 2, (T, L)), 0, 255).astype(np.uint8)
        keluar = np.zeros((T, L, 2), np.uint8)
        lib.fokus_bingkai(f, P(np.ascontiguousarray(np.dstack([g, g, g, np.full_like(g, 255)]))), None, 256, 0, C.c_float(0.033), P(keluar))
        if minta and j - minta >= 8: lib.fokus_terima(f, P(np.where(m, 6., 1.).astype(np.float32)), L, T, 0); minta = None
        if j in (0, 12, 24, 36, 48): lib.fokus_mulai(f); minta = j
        k = np.abs(keluar[..., 0].astype(int) - 128)
        if 60 < j <= 96: kabur.append((k[lonjong(0.88)] > 45).mean() * 100); terlewat.append((k[~lonjong(1.4)] < 45).mean() * 100)
    print(f"mengitari benda polos, {nama}: 1,2 detik tanpa peta baru, bendanya ikut kabur paling banyak {max(kabur):.0f}%, latarnya ikut tajam {max(terlewat):.0f}%")
    assert max(kabur) < 8 and max(terlewat) < 8, "topengnya terseret latarnya"

# HP diayun menjauh dari bendanya. Begitu bendanya keluar dari gambar, sisanya semua latar; gambarnya tidak boleh kabur seluruhnya sampai peta
# berikutnya datang (detik 68 di video 7.7: satu detik penuh).
lib.fokus_ulang(f); lib.fokus_zoom(f, 3.)
minta, kabur, sebelum = None, [], []
for j in range(110):
    geser = max(0, j - 60) * 9.
    latar = ambil(lapang, np.clip(xx + 20 + geser * 0.6, 0, 510), yy + 20.)
    busa = 90 + 50 * ambil(np.clip((lapang - 120) / 45, -2, 2), np.clip(xx + 200 + geser, 0, 510), yy + 90.)
    m = ((xx - L * 0.5 + geser) / (L * 0.2)) ** 2 + ((yy - T * 0.52) / (T * 0.19)) ** 2 < 1
    g = np.where(m, busa, latar).clip(0, 255).astype(np.uint8)
    keluar = np.zeros((T, L, 2), np.uint8)
    lib.fokus_bingkai(f, P(np.ascontiguousarray(np.dstack([g, g, g, np.full_like(g, 255)]))), None, 256, 0, C.c_float(0.033), P(keluar))
    if minta and j - minta >= 8: lib.fokus_terima(f, P(np.where(m, 6., 1.).astype(np.float32)), L, T, 0); minta = None
    if j in (0, 12, 24, 36, 48): lib.fokus_mulai(f); minta = j
    k = np.abs(keluar[..., 0].astype(int) - 128)
    if j == 58: sebelum = k[~lonjong(1.3)].mean()
    if not m.any(): kabur.append(k.mean())
print(f"benda keluar dari gambar: kabur latarnya {sebelum:.0f} selagi bendanya ada; sesudahnya memudar menjadi {kabur[4]:.0f} dalam 5 bingkai, lalu {kabur[-1]:.0f} dari 127")
assert sebelum > 100 and kabur[4] < 40 and kabur[-1] < 10, "gambarnya kabur seluruhnya"
print("lulus")
