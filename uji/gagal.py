# Tiruan HP yang menolak dua kamera sekaligus: membuka yang kedua gagal selama yang pertama masih terbuka
p='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/Kamera.kt'; s=open(p).read()
a='            manager.openCamera(t.lensa.id, eksekutor'
assert s.count(a)==1
s=s.replace(a,'            if (lama != null) throw android.hardware.camera2.CameraAccessException(android.hardware.camera2.CameraAccessException.MAX_CAMERAS_IN_USE)\n'+a); open(p,'w').write(s)
