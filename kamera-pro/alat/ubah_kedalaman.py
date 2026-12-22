# Mengecilkan Depth Anything V2 Small (Apache 2.0) dari 99 MB menjadi 35 MB untuk app/src/main/assets/kedalaman.onnx.
# Sumber: https://github.com/fabio-sim/Depth-Anything-ONNX/releases/download/v2.0.0/depth_anything_v2_vits_dynamic.onnx
# Butuh: pip install onnx onnxruntime
from onnxruntime.quantization import quantize_dynamic, QuantType
quantize_dynamic("depth_anything_v2_vits_dynamic.onnx", "kedalaman.onnx", weight_type=QuantType.QUInt8, op_types_to_quantize=["MatMul"])
