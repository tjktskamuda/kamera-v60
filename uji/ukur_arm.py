# Mengukur fokus.cpp dan model kedalaman di prosesor ARM sungguhan (mesin GitHub). Hanya untuk uji.
import subprocess,ctypes as C,numpy as np,cv2,time,hashlib,json,collections,os,sys,glob
J='kamera-pro/app/src/main/'; L,T=168,308; P=lambda a:a.ctypes.data_as(C.c_void_p)
print(subprocess.run("lscpu | grep -E 'Model name|CPU\\(s\\)|MHz|Flags'",shell=True,capture_output=True,text=True).stdout)
A=[]
for j in range(120):
    g=cv2.cvtColor(cv2.imread(f'uji/klip/jalan/{j}.jpg'),4); w=g.shape[0]*9//16; x=(g.shape[1]-w)//2; g=np.ascontiguousarray(g[:,x:x+w]); A.append(np.ascontiguousarray(np.dstack([cv2.resize(g,(L,T),interpolation=cv2.INTER_AREA),np.full((T,L),255,np.uint8)])))
def inti(src,nama,cc='clang++'):
    so=f'/tmp/{nama}.so'; subprocess.check_call([cc,'-O3','-ffast-math','-shared','-fPIC','-std=c++17','-o',so,src]); l=C.CDLL(so); l.fokus_buat.restype=C.c_void_p; f=C.c_void_p(l.fokus_buat())
    d=np.fromfunction(lambda y,x:2+np.sin(x/40)+y/200,(T,L)).astype(np.float32); d=np.ascontiguousarray(d); k=np.zeros((T,L,2),np.uint8); t=[]; h=hashlib.md5()
    for r in range(3):
        for i,a in enumerate(A):
            z=time.perf_counter(); l.fokus_bingkai(f,P(a),None,256,0,C.c_float(.033),P(k)); t.append((time.perf_counter()-z)*1e3); h.update(k.tobytes())
            if i%8==0: l.fokus_mulai(f)
            if i%8==5: l.fokus_terima(f,P(d),L,T,0)
    print(f'inti {nama:8} rata {np.mean(t):.2f} ms, 95% {np.percentile(t,95):.2f}, sidik {h.hexdigest()[:10]}',flush=True)
for f in sorted(glob.glob('uji/fokus_*.cpp')): inti(f,os.path.basename(f)[6:-4])
inti(J+'cpp/fokus.cpp','kini')
import onnxruntime as ort; print('ort',ort.__version__)
def ses(m,n,sp='1',prof=False):
    o=ort.SessionOptions(); o.intra_op_num_threads=n; o.add_session_config_entry('session.intra_op.allow_spinning',sp); o.enable_profiling=prof; o.profile_file_prefix='/tmp/pr'; return ort.InferenceSession(m,o)
Q=ses(J+'assets/posisi.onnx',1); M=J+'assets/kedalaman.onnx'
def masukan(w,h): return {'image':np.random.default_rng(1).random((1,3,h,w)).astype(np.float32),'posisi':Q.run(None,{'ukuran':np.array([1,384,h//14,w//14],np.int64)})[0]}
R_='uji/k2.onnx'
for M_,w,h in ((M,168,308),(R_,168,308),(M,140,252),(R_,140,252),(R_,196,350)):
    x=masukan(w,h)
    for n,sp in ((1,'0'),(2,'0'),(3,'0')):
        s=ses(M_,n,sp); [s.run(None,x) for _ in range(2)]; t=[];c=[]
        for _ in range(8): a=time.time();b=time.process_time(); s.run(None,x); t.append(time.time()-a); c.append(time.process_time()-b)
        print(f'{os.path.basename(M_)} {w}x{h} utas {n} putar {sp}: {np.median(t)*1e3:.0f} ms, CPU {np.median(c)*1e3:.0f} ms',flush=True)
s=ses(R_,1,prof=True); x=masukan(140,252); [s.run(None,x) for _ in range(5)]; f=s.end_profiling(); D=collections.Counter(); N=collections.Counter()
for e in json.load(open(f)):
    if e.get('cat')=='Node' and e['name'].endswith('kernel_time'): D[e['args']['op_name']]+=e['dur']; N[e['args']['op_name']]+=1
T_=sum(D.values()); print([(k,f'{v/5000:.0f} ms',N[k]//5) for k,v in D.most_common(12)])
try:
    from ai_edge_litert.interpreter import Interpreter
    for n in (1,2):
        i=Interpreter(model_path=J+'assets/orang.tflite',num_threads=n); i.allocate_tensors(); t=[]
        for _ in range(30): a=time.time(); i.invoke(); t.append(time.time()-a)
        print(f'orang utas {n}: {np.median(t)*1e3:.1f} ms')
except Exception as e: print('tflite',e)
