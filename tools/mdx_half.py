"""Run from the repo root: python tools/mdx_half.py build/inst5.onnx (onnx, numpy).
Export only the graph and offsets, never a second set of model weights.
"""
from pathlib import Path
import sys
import hashlib
import struct
import numpy as np
import onnx as ox

raw = Path(sys.argv[1]).read_bytes()
assert hashlib.sha256(raw).hexdigest() == "811cb24095d865763752310848b7ec86aeede0626cb05749ab35350e46897000"
model = ox.load_model_from_string(raw)
g = model.graph
assert not g.value_info
for v in [g.input[0], g.output[0]]:
    v.type.tensor_type.shape.dim[0].dim_value = 1
for n in g.node:
    for arg in (n.input, n.output):
        for i, name in enumerate(arg):
            if name in ("input", "output"):
                arg[i] = name + "_half"
g.node.insert(0, ox.helper.make_node("Cast", ["input"], ["input_half"], to=10))
g.node.append(ox.helper.make_node("Cast", ["output_half"], ["output"], to=1))
weights = []
start = 0
for t in g.initializer:
    assert t.data_type == 1 and t.raw_data
    before = t.SerializeToString()
    pos = raw.index(before, start)
    offset = pos + before.index(t.raw_data)
    start = pos + len(before)
    t.raw_data = np.frombuffer(t.raw_data, dtype="<f4").astype("<f2").tobytes()
    t.data_type = 10
    weights.append((offset, t))
ox.checker.check_model(model, full_check=True)
converted = model.SerializeToString()
out = bytearray(hashlib.sha256(converted).digest())
cursor = 0
for offset, t in weights:
    tensor = t.SerializeToString()
    pos = converted.index(tensor, cursor) + tensor.index(t.raw_data)
    out.extend(struct.pack(">iii", pos - cursor, offset, len(t.raw_data)//2))
    out.extend(converted[cursor:pos])
    cursor = pos + len(t.raw_data)
out.extend(struct.pack(">iii", len(converted)-cursor, 0, 0))
out.extend(converted[cursor:])
Path("app/src/main/assets/mdx-hq5.half").write_bytes(out)
Path("build/inst5-half.onnx").write_bytes(converted)
print(len(out), len(converted), out[:32].hex())
