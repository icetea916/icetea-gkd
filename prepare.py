"""Fetch pinned macOS build tools when missing. No part of this script is shipped in the app."""
import hashlib
import json
from pathlib import Path
import subprocess
import zipfile

target = Path('.local/tools')
target.mkdir(parents=True, exist_ok=True)
dependencies = json.loads(Path("build-tools.json").read_text())

def digest(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()

def fetch(record):
    name, data = record
    output = target / name
    if output.exists() and digest(output) == data['sha256']:
        return
    url = data['url']
    cache = target / url.rsplit('/', 1)[1]
    if not data['entry'] or not cache.exists():
        subprocess.run(['curl','-fsSL','--retry','3',url,'-o',str(cache)],check=True)
    payload = zipfile.ZipFile(cache).read(data['entry']) if data['entry'] else cache.read_bytes()
    if hashlib.sha256(payload).hexdigest() != data['sha256']:
        raise RuntimeError('Build dependency checksum mismatch: '+name)
    output.write_bytes(payload)
    if name in ['zipalign', 'aapt2']:
        output.chmod(0o755)

for item in dependencies.items():
    fetch(item)
model = Path('app/src/main/assets/ppocrv4.onnx')
if digest(model) != '48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b':
    raise RuntimeError('Unexpected OCR model')
if model.read_bytes().split(b'character\x12\x89\xcd\x01')[-1] != model.with_name('alphabet.txt').read_bytes():
    raise RuntimeError('Unexpected OCR alphabet')
with zipfile.ZipFile(target/'onnxruntime-android.aar') as ort:
    (target/'ort-classes.jar').write_bytes(ort.read('classes.jar'))
    for abi in ('arm64-v8a','armeabi-v7a'):
        directory = Path('build/native/lib') / abi
        directory.mkdir(parents=True, exist_ok=True)
        for lib in ('libonnxruntime.so','libonnxruntime4j_jni.so'):
            (directory/lib).write_bytes(ort.read('jni/'+abi+'/'+lib))
