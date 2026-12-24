# Versi lama belum mencatat kecepatannya sendiri; tambahkan pencatat waktu yang sama supaya bisa dibandingkan.
J='kamera-pro/app/src/main/java/id/tjktskamuda/kamerav60pro/MainActivity.kt'; s=open(J).read()
if 'Sahutan' not in s:
    def g(a,b):
        global s
        assert s.count(a)==1,(s.count(a),a[:80]); s=s.replace(a,b)
    g('        super.onCreate(savedInstanceState)\n','        super.onCreate(savedInstanceState)\n        ujiMula = SystemClock.elapsedRealtime()\n')
    g('    private fun gambarMasuk() {\n','    private var ujiMula = 0L\n    private var ujiMode = 0L\n    private var ujiHenti = 0L\n    private fun gambarMasuk() {\n        if (ujiMula != 0L) { Log.i("KameraPro", "Sahutan buka aplikasi: gambar pertama ${SystemClock.elapsedRealtime() - ujiMula} ms"); ujiMula = 0L }\n        if (ujiMode != 0L) { Log.i("KameraPro", "Sahutan ganti mode: gambar pertama ${SystemClock.elapsedRealtime() - ujiMode} ms"); ujiMode = 0L }\n')
    g('        batalHitungan()\n        lepasFokus()\n        mode = baru\n','        ujiMode = SystemClock.elapsedRealtime()\n        batalHitungan()\n        lepasFokus()\n        mode = baru\n')
    g('        rana.sibuk = true\n        val k = konfig\n        kerjaRekam.execute {\n','        rana.sibuk = true\n        ujiHenti = SystemClock.elapsedRealtime()\n        val k = konfig\n        kerjaRekam.execute {\n')
    g('                if (bunyi && tampil) suara.play(MediaActionSound.STOP_VIDEO_RECORDING)\n','                Log.i("KameraPro", "Sahutan berhenti merekam: siap lagi ${SystemClock.elapsedRealtime() - ujiHenti} ms")\n                if (bunyi && tampil) suara.play(MediaActionSound.STOP_VIDEO_RECORDING)\n')
    open(J,'w').write(s)
