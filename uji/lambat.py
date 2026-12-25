# Uji bayangan dengan kamera emulator yang asli: hanya waktu tunggunya yang dilonggarkan.
J='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/'
for p,ps in (('MesinGambar.kt',[('siap.await(banyak * 1000L / fps + 3000,','siap.await(90_000L,'),('Potret(Math.round((m.stempel - p.mula) * p.fps / 1e9).toInt(),','Potret(p.isi.size,')]),('MainActivity.kt',[('tungguUji(u, 7000)','tungguUji(u, 60_000)')])):
    s=open(J+p).read()
    for a,b in ps: assert s.count(a)==1,a; s=s.replace(a,b)
    open(J+p,'w').write(s)
