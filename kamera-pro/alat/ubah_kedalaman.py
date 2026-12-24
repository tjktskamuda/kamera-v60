# Mengecilkan Depth Anything V2 Small (Apache 2.0) dari 99 MB menjadi 35 MB untuk app/src/main/assets/kedalaman.onnx.
# Sumber: https://github.com/fabio-sim/Depth-Anything-ONNX/releases/download/v2.0.0/depth_anything_v2_vits_dynamic.onnx
# Butuh: pip install onnx onnxruntime
from onnxruntime.quantization import quantize_dynamic, QuantType
quantize_dynamic("depth_anything_v2_vits_dynamic.onnx", "kedalaman.onnx", weight_type=QuantType.QUInt8, op_types_to_quantize=["MatMul"])

# Peta posisi hanya bergantung pada ukuran gambar, tetapi aslinya diperbesar ulang setiap kali model dijalankan: 12% dari seluruh waktunya.
# Di sini ia dipisah menjadi model kecil (posisi.onnx) yang cukup dijalankan sekali untuk tiap ukuran, dan hasilnya menjadi masukan.
import numpy as np, onnx
from onnx import helper as h, numpy_helper as nh, TensorProto as tp

def pisah(asal, model, posisi, hasil="/Cast_5_output_0", petak="onnx::Reshape_1581", kelas="onnx::Concat_1587"):
    m = onnx.load(asal)
    g = m.graph
    awal = {i.name: nh.to_array(i) for i in g.initializer}
    for n in g.node:
        if n.op_type == "Constant": awal[n.output[0]] = nh.to_array(n.attribute[0].t)
    for n in g.node:
        if n.op_type == "Identity" and n.input[0] in awal: awal[n.output[0]] = awal[n.input[0]]
    sisi = int(round(awal[petak].shape[1] ** 0.5))
    petakan = awal[petak].reshape(1, sisi, sisi, -1).transpose(0, 3, 1, 2).copy()
    perbesar = next(n for n in g.node if n.op_type == "Resize" and n.name == "/Resize")
    p = h.make_graph([
        h.make_node("Resize", ["petak", "", "", "ukuran"], ["besar"], **{a.name: h.get_attribute_value(a) for a in perbesar.attribute}),
        h.make_node("Transpose", ["besar"], ["balik"], perm=[0, 2, 3, 1]),
        h.make_node("Reshape", ["balik", "bentuk"], ["deret"]),
        h.make_node("Concat", ["kelas", "deret"], ["posisi"], axis=1),
    ], "posisi", [h.make_tensor_value_info("ukuran", tp.INT64, [4])], [h.make_tensor_value_info("posisi", tp.FLOAT, [1, None, petakan.shape[1]])],
        [nh.from_array(petakan, "petak"), nh.from_array(awal[kelas], "kelas"), nh.from_array(np.array([1, -1, petakan.shape[1]], np.int64), "bentuk")])
    onnx.save(h.make_model(p, opset_imports=m.opset_import, ir_version=m.ir_version), posisi)

    simpul = [n for n in g.node if hasil not in n.output]
    for n in simpul: n.input[:] = ["posisi" if i == hasil else i for i in n.input]
    # Buang simpul dan bobot yang tidak lagi menuju keluaran
    pembuat, perlu, antre = {o: n for n in simpul for o in n.output}, set(), [o.name for o in g.output]
    while antre:
        n = pembuat.get(antre.pop())
        if n is not None and n.name not in perlu: perlu.add(n.name); antre += [i for i in n.input if i]
    simpul = [n for n in simpul if n.name in perlu]
    dipakai = {i for n in simpul for i in n.input}
    bobot = [i for i in g.initializer if i.name in dipakai]
    del g.node[:], g.initializer[:]
    g.node.extend(simpul); g.initializer.extend(bobot)
    g.input.append(h.make_tensor_value_info("posisi", tp.FLOAT, [1, None, petakan.shape[1]]))
    onnx.checker.check_model(m)
    onnx.save(m, model)

pisah("kedalaman.onnx", "kedalaman.onnx", "posisi.onnx")
