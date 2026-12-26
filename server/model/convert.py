"""Makes the server's detection model from Google's.

    pip install tensorflow tf2onnx
    python -m tf2onnx.convert --tflite efficientdet_lite2_float16.tflite --output raw.onnx --opset 17
    python convert.py raw.onnx ../src/main/resources/efficientdet_lite2.onnx

The sound model needs no changes after the conversion:

    python -m tf2onnx.convert --tflite ../../app/src/main/assets/yamnet.tflite --output ../src/main/resources/yamnet.onnx --opset 17
"""
import sys

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

source, target = sys.argv[1:]
model = onnx.load(source)
graph = model.graph
weights = {w.name: w for w in graph.initializer}

# tf2onnx rounds uneven scales down, which would make a picture one cell too small.
for node in graph.node:
    if node.op_type == "Resize" and len(node.input) > 2 and node.input[2] in weights:
        weight = weights[node.input[2]]
        scales = numpy_helper.to_array(weight)
        fixed = np.where(scales == np.round(scales), scales, np.nextafter(scales, np.float32(9)))
        weight.CopyFrom(numpy_helper.from_array(fixed, weight.name))

# Google's file has the weights in half precision too. They are converted back when the model is loaded.
casts = []
for weight in graph.initializer:
    values = numpy_helper.to_array(weight)
    half = values.astype(np.float16) if values.dtype == np.float32 else None
    if half is None or values.size < 64 or not np.array_equal(half.astype(np.float32), values):
        continue
    name = weight.name
    weight.CopyFrom(numpy_helper.from_array(half, name + "_half"))
    casts.append(helper.make_node("Cast", [name + "_half"], [name], to=TensorProto.FLOAT))
for cast in reversed(casts):
    graph.node.insert(0, cast)

onnx.checker.check_model(model)
onnx.save(model, target)
print(f"{len(casts)} weights in half precision")
