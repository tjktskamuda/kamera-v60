# Menguji pemilihan inti cepat (cpp/prosesor.cpp) dengan susunan prosesor tiruan, lalu memindahkan satu utas sungguhan.
# Butuh g++ dan Linux. Jalankan: python3 alat/uji_prosesor.py
import ctypes as C, os, pathlib, subprocess, tempfile, threading

sumber = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/cpp/prosesor.cpp"
tmp = pathlib.Path(tempfile.mkdtemp())
subprocess.check_call(["g++", "-O2", "-Wall", "-shared", "-fPIC", "-std=c++17", "-o", tmp / "p.so", sumber])
lib = C.CDLL(str(tmp / "p.so"))
lib.prosesor_cepat.restype = lib.prosesor_berat.restype = C.c_ulonglong
lib.prosesor_cepat.argtypes = [C.c_char_p, C.c_void_p]
berat = lambda nama: lib.prosesor_berat(str(tmp / nama).encode())
lib.prosesor_batasi.argtypes = [C.c_int, C.c_ulonglong]

def cepat(nama, laju):
    akar = tmp / nama
    for i, l in enumerate(laju):
        d = akar / f"cpu{i}/cpufreq"
        d.mkdir(parents=True)
        (d / "cpuinfo_max_freq").write_text(f"{l}\n")
    return lib.prosesor_cepat(str(akar).encode(), None)

assert cepat("v60", [1843200] * 3 + [2400000] * 4 + [2803200]) == 0b11111000
assert cepat("empat_empat", [1800000] * 4 + [2400000] * 4) == 0b11110000
assert cepat("terbalik", [2800000, 2400000, 1800000, 1800000]) == 0b0011
assert cepat("setara", [2400000] * 8) == 0
assert cepat("satu_cepat", [1800000] * 7 + [2800000]) == 0, "satu inti saja akan diperebutkan"
assert cepat("kosong", []) == 0
assert cepat("rusak", [1800000, 0, 2400000, 2400000]) == 0
# Hitungan panjang menyisakan inti yang tercepat untuk pekerjaan tiap bingkai
assert berat("v60") == 0b00111000
assert berat("empat_empat") == 0b01110000
assert berat("terbalik") == 0b0011
assert berat("setara") == 0

# Hanya utas yang diminta yang pindah, dan bisa dibebaskan lagi
semua = os.sched_getaffinity(0)
if len(semua) > 1:
    tujuan, hasil = max(semua), {}
    def kerja():
        t = threading.get_native_id()
        hasil["ok"] = lib.prosesor_batasi(0, 1 << tujuan), os.sched_getaffinity(t)
        hasil["bebas"] = lib.prosesor_batasi(t, 2 ** 64 - 1), os.sched_getaffinity(t)
    u = threading.Thread(target=kerja); u.start(); u.join()
    assert hasil == {"ok": (1, {tujuan}), "bebas": (1, semua)}, hasil
    assert os.sched_getaffinity(0) == semua
print("lulus")
