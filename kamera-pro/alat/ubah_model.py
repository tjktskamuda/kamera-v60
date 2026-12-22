# Mengubah selfie_segmentation.tflite dari MediaPipe (Apache 2.0) agar hanya memakai operasi standar
# TensorFlow Lite: Convolution2DTransposeBias diganti TRANSPOSE_CONV. Hasilnya app/src/main/assets/orang.tflite.
# Sumber: paket PyPI mediapipe 0.10.21, mediapipe/modules/selfie_segmentation/. Butuh: pip install ai-edge-litert flatbuffers
import struct, numpy as np, flatbuffers
from ai_edge_litert import schema_py_generated as sc
f='mediapipe/modules/selfie_segmentation/selfie_segmentation.tflite'
b=open(f,'rb').read(); m=sc.ModelT.InitFromObj(sc.Model.GetRootAsModel(b,0)); g=m.subgraphs[0]
for i,o in enumerate(g.operators):
    c=m.operatorCodes[o.opcodeIndex]
    if c.customCode: 
        print(i,len(g.operators),c.customCode,'in',[(g.tensors[t].name,list(g.tensors[t].shape),g.tensors[t].type) for t in o.inputs],'out',[(g.tensors[t].name,list(g.tensors[t].shape)) for t in o.outputs],bytes(bytearray(o.customOptions)))
        opt=bytes(bytearray(o.customOptions)); pad,sw,sh=struct.unpack('<iii',opt[:12]); print('padding,stride',pad,sw,sh)
        out=list(g.tensors[o.outputs[0]].shape)
        buf=sc.BufferT(); buf.data=np.frombuffer(np.array(out,np.int32).tobytes(),np.uint8); m.buffers.append(buf)
        t=sc.TensorT(); t.name=b'ukuran_keluaran'; t.shape=np.array([4],np.int32); t.type=sc.TensorType.INT32; t.buffer=len(m.buffers)-1; g.tensors.append(t)
        oc=sc.OperatorCodeT(); oc.builtinCode=sc.BuiltinOperator.TRANSPOSE_CONV; oc.deprecatedBuiltinCode=sc.BuiltinOperator.TRANSPOSE_CONV; oc.version=3; m.operatorCodes.append(oc)
        x,w,bi=o.inputs
        o.opcodeIndex=len(m.operatorCodes)-1; o.inputs=np.array([len(g.tensors)-1,w,x,bi],np.int32); o.customOptions=None
        p=sc.TransposeConvOptionsT(); p.padding={1:sc.Padding.SAME,2:sc.Padding.VALID}[pad]; p.strideW=sw; p.strideH=sh; p.fusedActivationFunction=0
        o.builtinOptionsType=sc.BuiltinOptions.TransposeConvOptions; o.builtinOptions=p
bd=flatbuffers.Builder(1024); bd.Finish(m.Pack(bd),b'TFL3'); open('orang.tflite','wb').write(bytes(bd.Output()))
