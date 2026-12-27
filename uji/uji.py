import subprocess, time, re, sys, os, xml.etree.ElementTree as ET
A='id.tjktskamuda.kamerav60pro'; O=sys.argv[1]; os.makedirs(O,exist_ok=True); MODE=sys.argv[2]
print('CPU',[l.split(':')[1].strip() for l in open('/proc/cpuinfo') if l.startswith('model name')][:1])
def sh(*a,t=60): 
    try: return subprocess.run(['adb',*a],capture_output=True,timeout=t).stdout
    except Exception as e: print('ERR',a,e); return b''
def s(c,t=60): return sh('shell',c,t=t).decode(errors='replace')
def foto(n): open(f'{O}/{n}.png','wb').write(sh('exec-out','screencap','-p'))
def pohon():
    for _ in range(3):
        s('rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml'); x=sh('exec-out','cat','/sdcard/u.xml')
        try: return ET.fromstring(x)
        except Exception: time.sleep(1)
    return ET.Element('x')
def cari(t):
    for n in pohon().iter('node'):
        if t in (n.get('content-desc') or '') or t==(n.get('text') or ''):
            return list(map(int,re.findall(r'\d+',n.get('bounds'))))
def ketuk(t,tunggu=1.5):
    b=cari(t); print('ketuk',t,b)
    if b: s(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}')
    time.sleep(tunggu); return b
def geser(t,dx,rul=False):
    b=None
    for n in pohon().iter('node'):
        if t in (n.get('content-desc') or ''): b=list(map(int,re.findall(r'\d+',n.get('bounds'))))
    print('geser',t,b)
    if b: y=(b[1]+b[3])//2; x=(b[0]+b[2])//2; s(f'input swipe {x} {y} {max(20,min(1060,x+dx))} {y} 500')
    time.sleep(1.5)
def rana(w=3): s('input keyevent 25'); time.sleep(w)
def mulai(): s(f'am force-stop {A}'); s(f'am start -W -n {A}/.MainActivity'); time.sleep(6)
if 'tenanglayar' in ' '.join(sys.argv): sh('shell','cmd thermalservice override-status 3') # seperti HP yang panas
s('settings put global hide_error_dialogs 1'); s('wm size 540x1196' if MODE.startswith(('dunia','zoompotong')) else 'wm size 1080x2392'); s('wm density 240' if MODE.startswith(('dunia','zoompotong')) else 'wm density 480'); s('settings put system screen_off_timeout 1800000')
s('cmd overlay enable com.android.internal.display.cutout.emulation.hole'); time.sleep(6)
s('am force-stop com.google.android.apps.nexuslauncher')
sh('install','-r','kamera-pro/app/build/outputs/apk/release/app-release.apk',t=200); sh('logcat','-c')
if MODE=='a':
    s(f'am start -W -n {A}/.MainActivity'); time.sleep(4); foto('00-izin'); s(f'am force-stop {A}')
s(f'pm grant {A} android.permission.CAMERA'); s(f'pm grant {A} android.permission.RECORD_AUDIO')
mulai(); foto('01-foto')
def rekamlayar(n,aksi,dur=9,jeda=1.2):
    p=subprocess.Popen(['adb','shell',f'screenrecord --time-limit {dur} --size 540x1196 --bit-rate 8000000 /sdcard/{n}.mp4'])
    time.sleep(jeda); aksi(); p.wait(timeout=60); sh('pull',f'/sdcard/{n}.mp4',f'{O}/{n}.mp4')
import atexit
def simpanlog(): # juga saat uji terhenti di tengah jalan karena aplikasinya keluar sendiri
    if os.path.exists(f'{O}/crash.txt'): return
    log=sh('logcat','-d').decode(errors='replace'); open(f'{O}/log.txt','w').write('\n'.join(l for l in log.split('\n') if re.search(r'KameraPro|kamerav60pro|FATAL|ANR in',l))[-300000:])
    if 'ANR in id.tjkt' in log: sh('root'); time.sleep(3); open(f'{O}/anr.txt','w').write(s('cat $(ls -t /data/anr/* | head -4)')[:400000])
    i=log.find('FATAL EXCEPTION'); open(f'{O}/crash.txt','w').write(log[i:i+4000] if i>=0 else '')
atexit.register(simpanlog)
def tap(b): s(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}')
if MODE.startswith('hadang'):
    s(f'am force-stop {A}'); s(f'am start -W -n {A}/.UjiActivity'); time.sleep(50); print(s('logcat -d -s UjiHadang'))
elif MODE=='ikon':
    s('input keyevent 3'); time.sleep(3); s('input swipe 540 1900 540 300 300'); time.sleep(4); foto('02-daftar-aplikasi')
    s('input keyevent 4'); time.sleep(1); s('input keyevent 187'); time.sleep(4); foto('03-aplikasi-terakhir'); s('input keyevent 3')
    s(f'am force-stop {A}'); time.sleep(2); p=subprocess.Popen(['adb','shell','screenrecord --time-limit 6 /sdcard/buka.mp4']); time.sleep(1.5); s(f'am start -n {A}/.MainActivity'); p.wait(timeout=40); sh('pull','/sdcard/buka.mp4',f'{O}/04-buka.mp4')
    s(f'am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:{A}'); time.sleep(5); foto('05-info-aplikasi')
elif MODE.startswith('sahut'):
    def banyak(): return s("ls /sdcard/DCIM/'Kamera V60' /sdcard/Pictures/'Kamera V60' /sdcard/Movies/'Kamera V60' 2>/dev/null").split()
    for i in range(4): s(f'am force-stop {A}'); time.sleep(2); s(f'am start -W -n {A}/.MainActivity'); time.sleep(6)
    b={t:cari(t) for t in ('Foto','Video','Sinematik','Ganti kamera')}; print(b)
    awal=len([x for x in banyak() if x.endswith('.jpg')]); s('input keyevent 25 25'); time.sleep(8); print('foto dari dua ketukan cepat:',len([x for x in banyak() if x.endswith('.jpg')])-awal)
    def urut():
        tap(b['Video']); time.sleep(4); tap(b['Foto']); time.sleep(4)
    rekamlayar('01-ganti-mode',urut,14)
    x,y=(b['Foto'][0]+b['Foto'][2])//2,(b['Foto'][1]+b['Foto'][3])//2
    tap(b['Video']); time.sleep(8); rana(14); s(f'input keyevent 25 & sleep 0.5; input tap {x} {y}; wait'); time.sleep(1.5); foto('02-langsung-foto'); time.sleep(8); foto('03-foto')
    print('mode sesudah berhenti:',[n.get('text') for n in pohon().iter('node') if n.get('selected')=='true'])
    tap(b['Ganti kamera']); time.sleep(5); tap(b['Ganti kamera']); time.sleep(5)
    s('input keyevent 3'); time.sleep(3); s(f'am start -W -n {A}/.MainActivity'); time.sleep(5); foto('04-kembali'); tap(b['Video']); time.sleep(6); rana(5); rana(5); ketuk('Pengaturan',2); foto('05')
    print(s("logcat -d -s KameraPro | grep -E 'Sahutan|disiapkan|Salinan|Tirai'"))
elif MODE.startswith('redam') and 'bayangan' not in MODE: # video tanpa penstabil, Sinematik, dan lewat salinan: peredam satu gambar harus jalan di semuanya
    ketuk('Video',8); ketuk('Penstabil',2); ketuk('Mati',5); foto('01-mati'); rana(8); rana(6); ketuk('Penstabil',2); ketuk('Stabil',6); rana(8); rana(6); foto('02-stabil'); ketuk('Sinematik',14); rana(8); rana(8); foto('03-sinematik'); ketuk('Foto',5); foto('04-foto')
    print(s("logcat -d -s KameraPro | grep -E 'Rekaman:|peredam|Shader|gagal'"))
elif MODE=='gaya':
    F='Gaya dan filter warna'
    ketuk(F,3); foto('01-panel'); ketuk('Gaya Cozy',2); foto('02-cozy'); b=cari('Tone dan Color'); print('kotak',b)
    w,h=b[2]-b[0],b[3]-b[1]; s(f'input swipe {b[0]+w//2} {b[1]+h//2} {b[0]+int(w*.8)} {b[1]+int(h*.3)} 400'); time.sleep(2); foto('03-cozy-geser')
    geser('Palette',250); foto('04-palette'); rana(4); foto('05-foto-diambil')
    ketuk('Setel ulang',2); foto('06-ulang'); ketuk('Gaya Dramatic',2); ketuk('Tab Filter',4); foto('07-tab-filter'); ketuk('Filter Leica Vibrant',3); foto('08-leica'); ketuk('Tab Gaya',2); foto('09-gaya-saat-filter')
    ketuk('Gaya Quiet',2); s('input keyevent 4'); time.sleep(1); ketuk('Video',6); ketuk(F,2); foto('10-video'); rana(5); ketuk('Gaya Dramatic',3); foto('11-rekam-dramatic'); ketuk('Gaya Hitam Putih',3); foto('12-rekam-hp'); rana(5)
    s('input keyevent 4'); time.sleep(1); ketuk('Sinematik',12); ketuk(F,2); ketuk('Gaya Cozy',3); foto('13-sinematik'); s('input keyevent 4')
    s(f'am force-stop {A}'); s(f'am start -W -n {A}/.MainActivity'); time.sleep(6); ketuk(F,2); foto('14-buka-lagi')
elif MODE.startswith('dunia'):
    a=cari('Lensa Telefoto'); c=cari('Lensa Utama')
    def bolak(): tap(a); time.sleep(4); tap(c); time.sleep(4)
    rekamlayar('foto',bolak,11); foto('01'); ketuk('Sinematik' if 'sinema' in MODE else 'Video',20 if 'sinema' in MODE else 7)
    if 'stabil' not in MODE: ketuk('Penstabil',2); ketuk('Mati',4); s('input keyevent 4'); time.sleep(2)
    if 'sedia' in MODE: a=cari('Lensa Telefoto'); c=cari('Lensa Utama')
    for i in range(2): bolak()
    if 'sedia' in MODE:
        for r in range(2):
            s(f'am force-stop {A}'); s(f'am start -W -n {A}/.MainActivity'); time.sleep(8); ketuk('Video',18)
            if r==0: a=cari('Lensa Telefoto'); c=cari('Lensa Utama'); bolak()
        foto('09-dibuka-lagi')
    a=cari('Lensa Telefoto'); c=cari('Lensa Utama'); rana(4)
    if 'kalut' in MODE: time.sleep(260); foto('40-kalut'); time.sleep(15); foto('41-tenang')
    elif 'singgah' in MODE:
        u=cari('Lensa Ultra-wide'); print('ultra',u)
        for d in (1.5,5): tap(a); time.sleep(d); tap(u); time.sleep(20); tap(c); time.sleep(12)
        foto('30-berubah')
        for i in range(3): tap(a); time.sleep(16); tap(u); time.sleep(22); foto(f'3{i}-ultra'); tap(a); time.sleep(22); foto(f'3{i}-tele'); tap(c); time.sleep(12)
    if 'hangat' in MODE:
        for i in range(4): tap(a); time.sleep(12); foto(f'2{i}'); tap(c); time.sleep(8)
    for i in range(3): tap(a); time.sleep(5); foto(f'0{i+2}'); tap(c); time.sleep(5)
    if 'layar' in MODE: # layar direkam selagi zoomnya bergerak, untuk dibandingkan dengan rekamannya
        for i in range(3):
            rekamlayar(f'layar{i}a',lambda:(tap(a),time.sleep(3)),13,4); rekamlayar(f'layar{i}b',lambda:(tap(c),time.sleep(3)),13,4)
    if 'bolak' in MODE:
        for w in (1.2,.9,1.6,1.1): tap(a); time.sleep(w); tap(c); time.sleep(2.5)
    rana(20)
elif MODE.startswith('lensaroda'):
    a=cari('Lensa Utama'); d=cari('Zoom 2 kali'); print('angka',a,d); x,y=(a[0]+a[2])//2,(a[1]+a[3])//2
    def pegang(n,dx,ms=900): # potret layar tepat sesudah jari diangkat, selagi rodanya masih tampak
        s(f'input swipe {x} {y} {x+dx} {y+30} {ms}'); foto(n); time.sleep(3)
    foto('01-diam'); tap(d); time.sleep(3); foto('02-dua'); tap(a); time.sleep(3); pegang('03-kecil',250); pegang('04-tele',-420); foto('05-hilang'); pegang('06-besar',-420); pegang('07-besar',-420); tap(a); time.sleep(3)
    ketuk('Video',7); a=cari('Lensa Utama'); x,y=(a[0]+a[2])//2,(a[1]+a[3])//2; pegang('08-video',-300); rekamlayar('09-putar',lambda:(s(f'input swipe {x} {y} {x-300} {y} 2500'),s(f'input swipe {x-300} {y+200} {x+400} {y+200} 2500')),10)
    rana(4); pegang('10-rekam',-300,2000); pegang('11-rekam',380,2000); rana(6); tap(cari('Lensa Utama')); time.sleep(2); ketuk('Kontrol manual',2); foto('12-panel'); b=cari('Lensa Utama'); x,y=(b[0]+b[2])//2,(b[1]+b[3])//2; pegang('13-panel-roda',-200); foto('14-panel-kembali'); s('input keyevent 4'); time.sleep(1); b=cari('Lensa Utama'); x,y=(b[0]+b[2])//2,(b[1]+b[3])//2
    s(f'input swipe {x} {y} {x} {y} 700'); foto('15-tahan'); s('input keyevent 3'); time.sleep(2); s(f'am start -W -n {A}/.MainActivity'); time.sleep(5); foto('16-kembali'); d=cari('Zoom 2 kali'); u,v=(d[0]+d[2])//2,(d[1]+d[3])//2; s(f'input swipe {u} {v} {u} {v} 380'); time.sleep(3); foto('17-ketuk-lama')
elif MODE.startswith('zoompotong'): # 3x dipotong dari lensa utama; bolak-balik dengan jeda berbeda-beda, termasuk tepat saat kamera baru diminta menyempit
    ketuk('Video',8); ketuk('Penstabil',2); ketuk('Mati',4); s('input keyevent 4'); time.sleep(2)
    for m in ('Video','Video lagi'):
        a=cari('Lensa Telefoto'); c=cari('Lensa Utama'); tap(a); time.sleep(3); tap(c); time.sleep(4); rana(4)
        for d in (.5,.6,.7,.8,.9,1.0,1.2,1.5,2.5): tap(a); time.sleep(d); tap(c); time.sleep(2)
        tap(a); time.sleep(3); foto('70-'+m); tap(c); time.sleep(2); rana(8); foto('71-'+m)
elif MODE.endswith('keluar'): # aplikasinya sengaja dibuat berhenti sendiri; catatannya harus ada saat dibuka lagi
    ketuk('Sinematik',14); a=cari('Lensa Telefoto'); c=cari('Lensa Utama')
    for i in range(4): tap(a); time.sleep(6); tap(c); time.sleep(6)
    foto('87-sesudah'); s(f'am force-stop {A}'); s(f'am start -W -n {A}/.MainActivity'); time.sleep(7); ketuk('Video',7); ketuk('Pengaturan',3); s('input swipe 500 1900 500 500 300'); time.sleep(1); s('input swipe 500 1900 500 500 300'); time.sleep(1); foto('88-setelan'); ketuk('Salin catatan rekaman',2); foto('89-salin')
elif MODE.startswith('lensalayar'): # layar Sinematik digambar utas sendiri: rebutan permukaannya dengan mode lain, layar mati, dan kamera depan
    ketuk('Sinematik',16); a=cari('Lensa Telefoto'); c=cari('Lensa Utama'); foto('80-sinematik'); print(a,c)
    for d in (.1,.3,.6): tap(a); time.sleep(d); ketuk('Video',7); foto(f'81-video-{d}'); tap(c); time.sleep(d); ketuk('Sinematik',9); foto(f'82-sinematik-{d}')
    for d in (.1,.5): tap(a); time.sleep(d); ketuk('Foto',6); foto(f'83-foto-{d}'); ketuk('Sinematik',9); tap(c); time.sleep(3)
    rana(4)
    for d in (.1,.4,1.): tap(a); time.sleep(d); s('input keyevent 3'); time.sleep(3); s(f'am start -W -n {A}/.MainActivity'); time.sleep(8); foto(f'84-kembali-{d}'); tap(c); time.sleep(4)
    ketuk('Sinematik',6); rana(5)
    for i in range(2): tap(a); time.sleep(.3); s('input keyevent 26'); time.sleep(3); s('input keyevent 26'); time.sleep(1); s('wm dismiss-keyguard'); time.sleep(8); foto(f'85-nyala-{i}'); tap(c); time.sleep(4)
    rana(6)
    for i in range(6): tap(a); time.sleep(.25); tap(c); time.sleep(.25)
    time.sleep(4); rana(6); foto('86-akhir')
elif MODE.startswith('lensasinggah'): # 3x ke 0,6x dan sebaliknya lewat lensa utama, juga saat berubah pikiran di tengah jalan
    for m in ('Sinematik','Video'):
        ketuk(m,14 if m=='Sinematik' else 7); a=cari('Lensa Telefoto'); c=cari('Lensa Utama'); u=cari('Lensa Ultra-wide'); print(m,a,c,u)
        for i in range(2): tap(a); time.sleep(5); tap(c); time.sleep(4)
        rana(4); tap(a); time.sleep(6); tap(u); time.sleep(.6); foto(f'80-{m}-berangkat'); time.sleep(8); foto(f'81-{m}-ultra'); tap(a); time.sleep(9); foto(f'82-{m}-tele'); tap(c); time.sleep(5)
        rana(6); rana(4) # berubah pikiran
        for d in (.5,1.5): tap(a); time.sleep(d); tap(u); time.sleep(7); tap(c); time.sleep(5)
        for d in (.15,.4,.8,1.3): tap(a); time.sleep(5); tap(u); time.sleep(d); tap(a); time.sleep(6); tap(u); time.sleep(d); tap(c); time.sleep(5)
        foto(f'83-{m}-berubah'); rana(6)
    ketuk('Foto',6); a=cari('Lensa Telefoto'); c=cari('Lensa Utama'); u=cari('Lensa Ultra-wide'); tap(a); time.sleep(5); tap(c); time.sleep(4); tap(a); time.sleep(4); tap(u); time.sleep(8); foto('84-foto-ultra'); rana(4)
    tap(a); time.sleep(4); tap(u); s('input keyevent 3'); time.sleep(4); s(f'am start -W -n {A}/.MainActivity'); time.sleep(7); foto('85-kembali'); tap(cari('Lensa Utama')); time.sleep(4); foto('86')
elif MODE.startswith('lensa'):
    a=cari('Lensa Telefoto'); c=cari('Lensa Utama')
    def bolak(): tap(a); time.sleep(3); tap(c); time.sleep(3)
    rekamlayar('90-foto',bolak); foto('71-foto')
    tap(a); time.sleep(.15); s('input keyevent 25'); time.sleep(5); foto('72-foto-saat-ganti')
    tap(c); time.sleep(2); ketuk('Video',4); a=cari('Lensa Telefoto'); c=cari('Lensa Utama')
    s('input keyevent 25'); time.sleep(4); tap(a); time.sleep(4); foto('73-rekam-tele'); tap(c); time.sleep(4); s('input keyevent 25'); time.sleep(4); foto('74')
    ketuk('Sinematik',5); foto('75-sinematik'); a=cari('Lensa Telefoto'); c=cari('Lensa Utama')
    s('input keyevent 25'); time.sleep(3); tap(a); time.sleep(4); tap(c); time.sleep(3); s('input keyevent 25'); time.sleep(4)
    for i in range(5): tap(a); time.sleep(.25); tap(c); time.sleep(.25)
    time.sleep(3); foto('76-cepat'); ketuk('Foto',4); foto('77-foto')
    a=cari('Lensa Telefoto'); c=cari('Lensa Utama')
    for i in range(4): tap(a); time.sleep(.9); tap(c); time.sleep(1.1)
    tap(a); s('input keyevent 3'); time.sleep(4); s(f'am start -W -n {A}/.MainActivity'); time.sleep(7); foto('78-kembali'); tap(cari('Lensa Utama')); time.sleep(3); foto('79')
    print(s(f'run-as {A} cat shared_prefs/setelan.xml')[-300:]); print(s('dumpsys media.camera | grep -iE "Device [0-9]+ is (open|closed)|Active Camera Clients" -A3')[:600])
elif 'bayangan' in MODE:
    ketuk('Sinematik' if 'sinema' in MODE else 'Video',10); ketuk('Pengaturan',2); s('input swipe 500 1800 500 900 300'); time.sleep(1); foto('70-setelan'); ketuk('Uji bayangan',2); foto('71-petunjuk'); ketuk('Mulai',3); foto('72-berjalan')
    for i in range(110):
        time.sleep(5)
        if i==5: foto('73-tengah')
        if cari('Salin hasil'): break
    foto('74-hasil'); ketuk('Salin hasil',2); s('input swipe 500 1800 500 700 300'); time.sleep(1); foto('75-bawah'); s('input swipe 500 700 500 1800 300'); time.sleep(1); ketuk('Tutup',5); foto('76-tutup'); rana(8); foto('77-merekam'); rana(6)
    ketuk('Pengaturan',2); s('input swipe 500 1800 500 900 300'); time.sleep(1); foto('78-setelan'); ketuk('Uji bayangan',2); ketuk('Mulai',14); s('input keyevent 4'); time.sleep(8); foto('79-batal'); rana(6); rana(5)
    print(s(f'run-as {A} cat shared_prefs/setelan.xml')[-1800:]); print(s("logcat -d -s KameraPro | grep -iE 'bayangan|menolak|gagal'")[-6000:])
elif MODE in ('uji','ujibatal'):
    ketuk('Video',6); ketuk('Pengaturan',2); foto('70-setelan'); ketuk('Uji kelancaran',12); foto('71-berjalan')
    if MODE=='ujibatal':
        time.sleep(25); s('input keyevent 4'); time.sleep(8); foto('72-batal'); rana(6); rana(6); foto('73-rekam'); ketuk('Pengaturan',2); ketuk('Uji kelancaran',20); s('input keyevent 3'); time.sleep(5); s(f'am start -W -n {A}/.MainActivity'); time.sleep(8); foto('74-kembali')
    else:
        for i in range(60):
            time.sleep(5)
            if cari('Salin hasil'): break
        foto('72-hasil'); ketuk('Salin hasil',2); foto('73-salin'); s('input swipe 500 1800 500 700 300'); time.sleep(1); foto('74-bawah'); ketuk('Tutup',4); foto('75-tutup'); rana(8); rana(6); ketuk('Pengaturan',2); foto('76-setelan')
elif MODE.startswith('balik'):
    ketuk('Sinematik' if MODE=='baliksinema' else 'Video',6)
    if MODE=='baliksinema': time.sleep(15)
    if MODE in ('balikhorizon','balikmati'): ketuk('Penstabil',2); ketuk('Kunci horizon' if MODE=='balikhorizon' else 'Mati',4); s('input keyevent 4'); time.sleep(1)
    b=cari('Ganti kamera'); print('tombol',b)
    if MODE=='balikdatar':
        print(sh('emu','sensor','set','acceleration','9.81:0:0')); time.sleep(3); foto('90-datar'); rana(8); rekamlayar('pertukaran',lambda: tap(b),7); time.sleep(3); foto('91-depan'); tap(b); time.sleep(8); rana(8); foto('92-selesai')
        sh('emu','sensor','set','acceleration','0:9.81:0'); time.sleep(3); rana(8); rekamlayar('pertukaran-tegak',lambda: tap(b),7); time.sleep(2); rana(8)
        sh('emu','sensor','set','acceleration','-9.81:0:0'); time.sleep(3); ketuk('Penstabil',2); ketuk('Mati',4); s('input keyevent 4'); time.sleep(1); rana(8); tap(b); time.sleep(8); foto('93-datar-mati'); rana(8)
    if MODE=='balikdepan': tap(b); time.sleep(6)
    if MODE=='balikdatar': L=0
    foto('90-awal'); L=40 if MODE=='baliksinema' else 8
    def rekam():
        rana(L); foto('91-merekam'); tap(b); time.sleep(.5); foto('92-beku'); time.sleep(L); foto('93-berpindah'); tap(b); time.sleep(L); foto('94-kembali')
    if MODE!='balikdatar': rekam(); rana(10); foto('95-selesai')
    if MODE=='balik':
        # pindah lalu langsung berhenti, ketukan beruntun, dan keluar aplikasi di tengah pertukaran
        rana(5); tap(b); time.sleep(.2); rana(8); foto('96-berhenti-cepat'); rana(4)
        for i in range(6): tap(b); time.sleep(.3)
        time.sleep(6); foto('97-beruntun'); rana(6); rana(4); tap(b); s('input keyevent 3'); time.sleep(5); s(f'am start -W -n {A}/.MainActivity'); time.sleep(8); foto('98-kembali'); ketuk('Foto',4); tap(b); time.sleep(4); foto('99-foto')
elif MODE.startswith('laju'):
    ketuk('Video',8); foto('80-video'); ketuk('Pengaturan',2); foto('81-setelan'); s('input keyevent 4'); time.sleep(1); rana(12); foto('82-rekam'); rana(6); foto('83-selesai'); ketuk('Pengaturan',2); foto('84-setelan'); s('input keyevent 4'); time.sleep(1); print('memori video', re.findall(r'(?:TOTAL PSS|Graphics|GL mtrack|EGL mtrack|Native Heap).*', s(f'dumpsys meminfo {A}'))[:8]); ketuk('Foto',5); foto('85-foto'); print('memori foto', re.findall(r'(?:TOTAL PSS|Graphics|GL mtrack|EGL mtrack).*', s(f'dumpsys meminfo {A}'))[:8]); s('input keyevent 3'); time.sleep(4); mulai2=s(f'am start -W -n {A}/.MainActivity'); time.sleep(6); foto('86-kembali'); ketuk('Video',6); foto('87-video'); ketuk('Sinematik',12); foto('88-sinematik'); ketuk('Video',6); foto('89-video')
elif MODE=='derau':
    ketuk('Video',6); foto('01'); rana(5); print('goyang',sh('emu','sensor','set','gyroscope','0.8:0.5:0.1')); time.sleep(6); foto('02-goyang'); sh('emu','sensor','set','gyroscope','0:0:0'); time.sleep(5)
    a=cari('Lensa Telefoto')
    if a: tap(a); time.sleep(6)
    rana(5); ketuk('Pengaturan',2); s('input swipe 500 1900 500 500 300'); time.sleep(1); s('input swipe 500 1900 500 500 300'); time.sleep(1); foto('03-bawah'); ketuk('Salin catatan rekaman',2); foto('04-salin')
elif MODE=='gelap':
    def teks(): return [n.get('text') for n in pohon().iter('node') if n.get('text')]
    ketuk('Video',6); print('awal',teks()[:6]); foto('01'); ketuk('Pengaturan',2); s('input swipe 500 1900 500 900 300'); time.sleep(1); foto('02-sakelar'); ketuk('Fps cahaya rendah otomatis',3); foto('03-nyala'); s('input keyevent 4'); time.sleep(4); print('nyala',teks()[:6]); foto('04-24')
    rana(8); foto('05-rekam'); rana(6); ketuk('Resolusi video',3); print('ganti resolusi',teks()[:6]); ketuk('Resolusi video',3); print('ganti lagi',teks()[:6]); ketuk('Foto',4); ketuk('Video',5); print('kembali ke video',teks()[:6]); ketuk('Sinematik',12); print('sinematik',teks()[:6]); ketuk('Video',6)
    ketuk('Pengaturan',2); s('input swipe 500 1900 500 900 300'); time.sleep(1); ketuk('Fps cahaya rendah otomatis',3); s('input keyevent 4'); time.sleep(3); print('mati',teks()[:6]); foto('06-mati'); rana(6); rana(6)
elif MODE=='depan':
    ketuk('Video',5); ketuk('Pengaturan',2); foto('50-setelan'); s('input keyevent 4'); time.sleep(1); ketuk('Ganti kamera',5); foto('51-depan'); ketuk('Penstabil',2); ketuk('Kunci horizon',5); foto('52-horizon')
    s('input keyevent 4'); time.sleep(1); rana(8); s('input tap 500 900'); time.sleep(3); foto('53-rekam'); rana(5); ketuk('Penstabil',2); ketuk('Mati',5); foto('54-mati'); s('input keyevent 4'); time.sleep(1); rana(5); rana(5); ketuk('Foto',4); foto('55-foto'); ketuk('Video',4); foto('56-video')
elif MODE.startswith('stabil') or MODE.startswith('salin'):
    ketuk('Sinematik' if MODE=='stabilsinema' else 'Video',5); foto('60-awal')
    if MODE=='stabilsinema': time.sleep(15)
    ketuk('Penstabil',2); foto('61-panel')
    if MODE=='stabilputar': ketuk('Kunci horizon',5); foto('62-horizon')
    if MODE=='stabilmati': ketuk('Mati',4); foto('62-mati')
    s('input keyevent 4'); time.sleep(2); rana(45 if MODE!='stabilsinema' else 40)
    if MODE=='stabilsinema':
        for x,y,ms,tunggu in ((540,1000,60,15),(300,1200,60,15),(540,1000,1200,12),(700,900,60,30)): print('ketuk layar',x,y,ms); s(f'input swipe {x} {y} {x} {y} {ms}'); time.sleep(tunggu); foto(f'62-ketuk-{x}-{ms}')
    foto('63-merekam'); rana(8); foto('64-selesai')
    ketuk('Pengaturan',2); foto('65-setelan'); s('input keyevent 4')
elif MODE in ('orang','benda','anjing','kucing'):
    ketuk('Sinematik',3); foto('80-awal'); time.sleep(20); foto('81-otomatis')
    s('input tap 200 420'); time.sleep(6); foto('82-latar')
    s(f"input tap 540 {900 if MODE!='orang' else 700}"); time.sleep(6); foto('83-objek')
    ketuk('Bukaan',2); geser('Bukaan',250); geser('Bukaan',250); foto('84-f14'); s('input keyevent 4'); time.sleep(1)
    rana(14); foto('85-merekam'); s('input tap 200 420'); time.sleep(8); rana(7); foto('86')
    ketuk('Pengaturan',3); foto('87-kinerja'); s('input keyevent 4'); time.sleep(1)
    if MODE=='orang': ketuk('Gaya dan filter warna',3); foto('88-filter'); ketuk('Gaya dan filter warna'); ketuk('Foto',4); foto('89-foto'); ketuk('Sinematik',6); foto('90-lagi')
elif MODE.startswith('mulai'):
    sh('root'); time.sleep(3)
    import zlib,struct
    def hitam():
        d=sh('exec-out','screencap'); w,h=struct.unpack('<II',d[:8]); o=16; t=0;n=0
        for y in range(140,h-100,40):
            for x in range(20,w,60): i=o+(y*w+x)*4; t+=max(d[i],d[i+1],d[i+2]); n+=1
        return t/n<4
    for k in range(14):
        s(f'am force-stop {A}'); sh('logcat','-c'); s(f'am start -W -n {A}/.MainActivity'); time.sleep(5)
        g=hitam(); print('mulai',k,'HITAM' if g else 'baik')
        if g:
            time.sleep(4); g2=hitam(); print('   9 detik','HITAM' if g2 else 'baik'); foto(f'hitam{k}')
            pid=s(f'pidof {A}').strip(); open(f'{O}/utas{k}.txt','w').write(s(f'debuggerd -b {pid}',t=60)); open(f'{O}/sf{k}.txt','w').write(s('debuggerd -b $(pidof surfaceflinger)',t=60)); open(f'{O}/logcat{k}.txt','wb').write(sh('logcat','-d'))
        ketuk('Video',3); g=hitam(); print('   video','HITAM' if g else 'baik')
else: # macet: lensa telefoto terbuka tetapi tidak mengirim gambar
    ketuk('Lensa Telefoto',2); foto('95-macet'); time.sleep(4); foto('96-pulih'); time.sleep(3); foto('97-pulih'); print([n.get('text') for n in pohon().iter('node') if n.get('text')][:12])
time.sleep(20) # berkas terakhir mungkin masih ditulis
L=s('ls "/sdcard/DCIM/Kamera V60"').split('\n')
os.makedirs(f'{O}/media',exist_ok=True); sh('pull','/sdcard/DCIM/Kamera V60/.',f'{O}/media',t=200); print(L)
log=sh('logcat','-d').decode(errors='replace'); open(f'{O}/log.txt','w').write('\n'.join(l for l in log.split('\n') if re.search(r'KameraPro|UjiGerak|hilang |diminta|HP |utas gambar|L[0-9] |kamerav60pro|FATAL|ANR in|MediaRecorder|MPEG4Writer',l))[-300000:])
i=log.find('FATAL EXCEPTION'); open(f'{O}/crash.txt','w').write(log[i:i+4000] if i>=0 else '')
