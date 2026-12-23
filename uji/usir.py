# Tiruan HP yang menutup paksa lensa lama begitu lensa baru dibuka
p='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/Kamera.kt'; s=open(p).read()
a='                    idPerangkat = t.lensa.id\n                    sibuk = false\n'
assert s.count(a)==1
s=s.replace(a,a+'                    lama?.perangkat?.let { l -> l.close(); h.postDelayed({ putus(l, "diusir", true) }, 60) }\n'); open(p,'w').write(s)
