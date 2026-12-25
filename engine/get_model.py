"""Fetch only the four model data files and verify content before use."""

from pathlib import Path
import urllib.request, sys, hashlib

repo = "jncraton/m2m100_418M-ct2-int8"
host = "https://hf-mirror.com" if "--mirror" in sys.argv else "https://huggingface.co"
folder = Path("model")
folder.mkdir(exist_ok=True)
files = {
    "config.json": "4244772990e30069563e3ddfb4ad6dc95bdfd2ac3de667ea8858c9b0a8433fa8",
    "model.bin": "d6703dd9f920ff896e45c3d97b490761bed5944937b90bbe6a7245f5652542d4",
    "sentencepiece.bpe.model": "d8f7c76ed2a5e0822be39f0a4f95a55eb19c78f4593ce609e2edbc2aea4d380a",
    "shared_vocabulary.json": "7eb5d0ff184c6095c7c10f9911c0aea492250abd12854f9c3d787c64b1c6397e",
}


def checksum(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


for name, expected in files.items():
    file = folder / name
    if file.exists() and checksum(file) == expected:
        print(name, "OK")
        continue
    if "--check" in sys.argv:
        raise SystemExit(name + " missing or checksum mismatch")
    tmp = folder / (name + ".partial")
    print("Fetching", name)
    urllib.request.urlretrieve(f"{host}/{repo}/resolve/main/{name}", tmp)
    if checksum(tmp) != expected:
        raise SystemExit("Checksum mismatch: " + name)
    tmp.replace(file)
