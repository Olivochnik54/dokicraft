#!/usr/bin/env python3
"""Генерирует ТЕСТОВЫЕ RPA-архивы (с собственными данными, без файлов оригинальной игры)
реальным pickle/zlib Python — чтобы проверить Java-читалку на независимой реализации формата."""
import pickle, zlib, sys, os

def build(path, version, key, files, prefix_kind):
    body = b""
    index = {}
    header_len = 34  # "RPA-3.0 " + 16 hex + " " + 8 hex + "\n"
    pos = header_len
    for name, data in files.items():
        prefix = {"none": None, "str": "", "bytes": b""}[prefix_kind]
        index[name] = [(pos ^ key, len(data) ^ key) + ((prefix,) if prefix is not None else ())]
        body += data
        pos += len(data)
    idx = zlib.compress(pickle.dumps(index, protocol=2))
    with open(path, "wb") as f:
        f.write(("RPA-3.0 %016x %08x\n" % (pos, key)).encode())
        f.write(body)
        f.write(idx)

out = sys.argv[1] if len(sys.argv) > 1 else "."
files = {"images/test sprite.png": b"\x89PNG-fake-1", "audio/test_tone.ogg": b"OggS-fake-2", "scripts/Hello.txt": "привет".encode("utf-8")}
build(os.path.join(out, "test-bytes.rpa"), 3, 0xDEADBEEF, files, "bytes")
build(os.path.join(out, "test-str.rpa"), 3, 0x1234, files, "str")
build(os.path.join(out, "test-noprefix.rpa"), 3, 0x42, files, "none")
print("ok")
