# Menguji selisih letak bagian demi bagian (cpp/lengkung.cpp): benda dekat dan latarnya bergeser berbeda di antara dua lensa.
# Butuh g++ dan numpy. Jalankan: python3 alat/uji_lengkung.py
import ctypes as C, pathlib, subprocess, tempfile
import numpy as np

W, H, KX, KY = 192, 256, 7, 9
sumber = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/cpp/lengkung.cpp"
so = pathlib.Path(tempfile.mkdtemp()) / "lengkung.so"
subprocess.check_call(["g++", "-O3", "-ffast-math", "-Wall", "-shared", "-fPIC", "-std=c++17", "-o", so, sumber])
lib = C.CDLL(str(so))
P = lambda a: a.ctypes.data_as(C.c_void_p)
F = C.c_float
acak = np.random.default_rng(4)

def halus(a, n):
    for _ in range(n): a = (np.roll(a, 1, 0) + np.roll(a, -1, 0) + np.roll(a, 1, 1) + np.roll(a, -1, 1) + 2 * a) / 6
    return a
def pola(n, rata, sebar):
    a = halus(acak.normal(0, 1, (600, 600)), n)
    return np.clip(rata + a / a.std() * sebar, 0, 255)
latar, benda = pola(12, 120, 40), pola(8, 60, 22)
yy, xx = np.mgrid[0:H, 0:W].astype(float)

def potret(gx, gy, bx, by, skala=1., bintik=3., terang=1.):
    """Isi titik p: latar digeser (gx, gy), benda di tengah digeser (bx, by); satuannya titik gambar 192 x 256."""
    u, v = (xx - (W - 1) / 2) * skala + (W - 1) / 2, (yy - (H - 1) / 2) * skala + (H - 1) / 2
    m = (np.abs(u - bx - 96) < 34) & (np.abs(v - by - 130) < 70)
    ambil = lambda t, x, y: t[np.clip(y + 150, 0, 599).astype(int), np.clip(x + 150, 0, 599).astype(int)]
    g = np.where(m, ambil(benda, u - bx, v - by), ambil(latar, u - gx, v - gy)) * terang
    g = np.clip(g[..., None] + acak.normal(0, bintik, (H, W, 3)), 0, 255).astype(np.uint8)
    return np.ascontiguousarray(np.dstack([g, np.full((H, W), 255, np.uint8)])), m

def hitung(lebar, sempit, x=0., y=0., skala=1.):
    o, h = np.zeros(2 * KX * KY, np.float32), np.zeros(2, np.float32)
    lib.lengkung_hitung(P(lebar), P(sempit), F(x), F(y), F(skala), P(o), P(h))
    return o.reshape(KY, KX, 2) * (W, H), h
cy, cx = np.mgrid[0:KY, 0:KX]
px, py = (cx + .5) * W / KX, (cy + .5) * H / KY
tengah = (np.abs(px - 96) < 20) & (np.abs(py - 130) < 45)
tepi = (np.abs(px - 96) > 66)

for nama, geser, kw in (("benda dekat ke bawah", (2, 14), {}), ("ke atas", (-3, -13), {}), ("menyamping", (9, 3), {}), ("lensa gelap berbintik", (1, 12), dict(bintik=7., terang=.45))):
    lebar, _ = potret(0, 0, *geser)
    sempit, _ = potret(0, 0, 0, 0, **kw)
    d, h = hitung(lebar, sempit)
    e = np.hypot(d[tengah][:, 0] - geser[0], d[tengah][:, 1] - geser[1]).max(); l = np.hypot(*d[tepi].T).max()
    print(f"{nama}: di bendanya meleset paling jauh {e:.1f} titik, di latarnya {l:.1f}; kemiripan {h[0]:.2f} menjadi {h[1]:.2f}")
    assert e < 3 and l < 3 and h[1] > h[0] + 0.02, "geserannya tidak terbaca"
# Letak bersamanya sudah termasuk: yang diukur hanya sisanya
lebar, _ = potret(5, -4, 7, 8, skala=1 / 1.03); sempit, _ = potret(0, 0, 0, 0)
d, h = hitung(lebar, sempit, 5 * 1.03 / W, -4 * 1.03 / H, 1.03)
e = np.hypot(d[tengah][:, 0] - 2 * 1.03, d[tengah][:, 1] - 12 * 1.03).max(); l = np.hypot(*d[tepi].T).max()
print(f"dengan letak bersama dan skala: di bendanya meleset {e:.1f}, di latarnya {l:.1f}")
assert e < 3.5 and l < 3.5, "letak bersama atau skalanya salah dipakai"
# Tidak boleh mengarang
sama, _ = potret(0, 0, 0, 0); lagi, _ = potret(0, 0, 0, 0)
d, h = hitung(sama, lagi); print(f"tanpa pergeseran: terjauh {np.abs(d).max():.2f} titik"); assert np.abs(d).max() < 1
polos = lambda t: np.ascontiguousarray(np.dstack([np.clip(t + acak.normal(0, 4, (H, W, 3)), 0, 255), np.full((H, W), 255)]).astype(np.uint8))
d, h = hitung(polos(120), polos(90)); print(f"tembok polos: kemiripan {h[1]:.2f}"); assert h[1] < 0.5
d, h = hitung(sama, np.ascontiguousarray(sama[::-1, ::-1])); print(f"gambar yang tidak berhubungan: kemiripan {h[1]:.2f}"); assert h[1] < 0.5
# Benda berpola di depan tembok polos: temboknya tidak boleh membuat ukurannya ditolak
simpan = latar.copy(); latar[:] = 130
lebar, _ = potret(0, 0, 2, 13); sempit, _ = potret(0, 0, 0, 0); d, h = hitung(lebar, sempit); latar[:] = simpan
e = np.hypot(d[tengah][:, 0] - 2, d[tengah][:, 1] - 13).max(); print(f"di depan tembok polos: meleset {e:.1f}, kemiripan {h[1]:.2f}"); assert e < 3 and h[1] > 0.5
# Benda dekat yang sempit di antara benda jauh yang berpola, dan di atasnya hanya tembok yang terlalu terang (video 6.9)
def potret2(naik, bintik=3.):
    g = np.where(yy < 100, 250., latar[(yy + 150).astype(int), (xx + 150).astype(int)])
    m = (np.abs(xx - 92) < 15) & (yy > 80 + naik) & (yy < 215 + naik * .3); t = (yy - 80 - naik) / (135 - naik * .7)
    g = np.where(m, benda[np.clip(t * 135 + 200, 0, 599).astype(int), (xx + 150).astype(int)], g)
    return np.ascontiguousarray(np.dstack([np.clip(g[..., None] + acak.normal(0, bintik, (H, W, 3)), 0, 255), np.full((H, W), 255)]).astype(np.uint8))
d, h = hitung(potret2(8), potret2(0)); kolom = d[:, 3, 1]; pucuk = np.interp(82, py[:, 0], kolom)
print(f"pucuk benda di depan tembok terang: seharusnya 8, terbaca {pucuk:.1f}; tetangganya {np.abs(d[5:8, [0, 1, 5, 6]]).max():.1f}")
assert abs(pucuk - 8) < 2 and np.abs(d[5:8, [0, 1, 5, 6]]).max() < 3, "pucuk bendanya melompat"
# Selisih yang kecil pun harus terbaca: satu titik di sini tujuh titik di layar 1080 (tepi plafon di video 7.0)
def potret3(gx, gy, bintik=3.):
    u, v = xx - gx + 150, yy - gy + 150; i, j = u.astype(int), v.astype(int); a, b = u - i, v - j
    g = (latar[j, i] * (1 - a) + latar[j, i + 1] * a) * (1 - b) + (latar[j + 1, i] * (1 - a) + latar[j + 1, i + 1] * a) * b
    return np.ascontiguousarray(np.dstack([np.clip(g[..., None] + acak.normal(0, bintik, (H, W, 3)), 0, 255), np.full((H, W), 255)]).astype(np.uint8))
miring = lambda x, y: (-1.4 + 2 * x / W, 0.9 - 1.5 * y / H)
d, h = hitung(potret3(*miring(xx, yy)), potret3(0, 0)); mx, my = miring(px, py)
e = np.hypot(d[..., 0] - mx, d[..., 1] - my); print(f"selisih kecil: meleset rata-rata {e.mean():.2f}, terjauh {e.max():.2f} titik; tanpa lengkungan {np.hypot(mx, my).mean():.2f}; kemiripan {h[0]:.3f} menjadi {h[1]:.3f}")
assert e.mean() < 0.15 and e.max() < 0.5 and h[1] >= h[0], "selisih kecilnya tidak terbaca"
# Isi yang berubah di pinggir (baling-baling, daun) tidak boleh menyeret bagian lain: di 7.1 terbaca geseran sampai 8% yang tidak ada
def berubah(x0, y0):
    g = latar[150:150 + H, 150:150 + W].copy(); g[y0:y0 + 60, x0:x0 + 40] = pola(6, 90, 45)[y0:y0 + 60, x0:x0 + 40]
    return np.ascontiguousarray(np.dstack([np.clip(g[..., None] + acak.normal(0, 3, (H, W, 3)), 0, 255), np.full((H, W), 255)]).astype(np.uint8))
m = max(np.hypot(*hitung(berubah(x0, y0), berubah(x0, y0))[0].reshape(-1, 2).T).max() for x0 in (0, 76, 152) for y0 in (0, 60, 98, 150, 196))
print(f"isi yang berubah: terseret paling jauh {m:.1f} titik"); assert m < 3, "isi yang berubah menyeret kisinya"
print("lulus")
