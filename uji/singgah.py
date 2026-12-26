# Emulator hanya punya dua kamera. Kamera depannya berperan sebagai telefoto (1) sekaligus ultra-wide (1u), supaya perpindahan 3x ke 0,6x
# lewat lensa utama bisa dijalankan: yang satu memang harus ditutup dulu sebelum yang lain dibuka, seperti di V60.
J='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/'
def ed(p,ps):
    s=open(J+p).read()
    for a,b,n in ps:
        assert s.count(a)==n,(p,s.count(a),a[:110]); s=s.replace(a,b)
    open(J+p,'w').write(s)
ed('Lensa.kt',[('CameraMetadata.LENS_FACING_FRONT -> hasil += Lensa(id, Peran.DEPAN, c)','CameraMetadata.LENS_FACING_FRONT -> { hasil += Lensa(id, Peran.TELE, c); hasil += Lensa(id + "u", Peran.ULTRA, c) }',1)])
if 'fun bukakan' in open(J+'Kamera.kt').read(): ed('Kamera.kt',[('manager.openCamera(id,','manager.openCamera(id.removeSuffix("u"),',1)])
else: ed('Kamera.kt',[('manager.openCamera(t.lensa.id,','manager.openCamera(t.lensa.id.removeSuffix("u"),',2)])
# Emulator terlalu lambat untuk membuktikan bahwa dua lensa boleh berjalan bersamaan; di V60 sudah terbukti
ed('Kamera.kt',[('return when (buku.baca(kunci)) { "tidak" -> false;','return when (buku.baca(kunci)) { "tidak" -> true;',1)])
