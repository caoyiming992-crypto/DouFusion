"""Rebuild the offline bundle with pinned weights, tokenizer and CPU text projection.
Usage: python tools/models240.py [--fetch] . Offline by default. No local media access.
"""
import hashlib, json, os, shutil, struct, sys, urllib.request
from pathlib import Path
import numpy as np
import onnxruntime as ort
import tokenizers

tools=Path(__file__).resolve().parent
root=tools.parent/'.models'
cache=root/'cache240'
dst=root/'assets/offline'
pins=json.loads((tools/'models240.json').read_text(encoding='utf8'))
cache.mkdir(parents=True,exist_ok=True)
dst.mkdir(parents=True,exist_ok=True)
def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()
def check(f, p):
    if f.stat().st_size!=p['size'] or sha(f)!=p['sha']:
        raise ValueError('size or SHA-256 mismatch: '+str(f))
def pinned(name):
    p=pins[name]
    f=cache/name
    if not f.exists() and '--fetch' in sys.argv:
        part=f.with_name(f.name+'.part')
        with urllib.request.urlopen(p['url'],timeout=150) as stream, part.open('wb') as out:
            shutil.copyfileobj(stream,out)
        check(part,p)
        part.replace(f)
    check(f,p)
    return f
def stage(src, name, folder=dst):
    dest=folder/name
    if dest.exists() and sha(dest)==sha(src):
        return
    nextfile=dest.with_suffix(dest.suffix+'.part')
    shutil.copyfile(src,nextfile)
    if sha(nextfile)!=sha(src):
        raise IOError(str(dest))
    nextfile.replace(dest)

if __name__=='__main__':
    files={name:pinned(name) for name in pins}
    words=tools/'outfit240.txt'
    tokenizer=tokenizers.Tokenizer.from_file(str(files['Marqo-tokenizer.json']))
    proc=ort.SessionOptions()
    proc.intra_op_num_threads=1
    proc.inter_op_num_threads=1
    def session(name):
        return ort.InferenceSession(str(files[name]),proc,providers=['CPUExecutionProvider'])
    for name,side,key,out in [('Marqo-vision_model_int8.onnx',224,'image_embeds',[512]),
                              ('Xenova-model_quantized.onnx',512,'logits',[18,128,128])]:
        m=session(name)
        x=m.get_inputs()[0]
        y=next(p for p in m.get_outputs() if p.name==key)
        result=m.run([key],{'pixel_values':np.zeros((1,3,side,side),dtype=np.float32)})[0]
        if x.type!='tensor(float)' or y.type!='tensor(float)' or list(result.shape)!=[1,*out] or not np.isfinite(result).all():
            raise ValueError((name,x.shape,result.shape))
        del m
    tower=session('Marqo-text_model_int8.onnx')
    from prototypes240 import paired_anchors
    def encode(word):
        tokens=tokenizer.encode('a photo of '+word).ids
        if len(tokens)>77 or tokens[0]!=49406 or tokens[-1]!=49407:
            raise ValueError(word)
        v=tower.run(['text_embeds'],{'input_ids':np.array([tokens+[0]*(77-len(tokens))],dtype=np.int64)})[0][0]
        if len(v)!=512 or not np.isfinite(v).all() or np.linalg.norm(v)==0:
            raise ValueError('invalid projection')
        return v/np.linalg.norm(v)
    ids=set()
    with (cache/'outfit.bin').open('wb') as f:
        f.write(b'DFMC\x01')
        for line in words.read_text('utf8').splitlines():
            tag,*variants=[t.strip() for t in line.split('|')]
            if not variants or tag in ids:
                raise ValueError(tag)
            ids.add(tag)
            f.write(tag.encode('utf8')+b'\n'+struct.pack('>B',len(variants)))
            for word in variants:
                f.write(encode(word).astype('>f4').tobytes())
        for key,vector in paired_anchors(encode): f.write(key+b'\x01'+vector)
    stage(files['onnxruntime-android-1.24.3.aar'],'ort.aar',root)
    stage(files['Marqo-vision_model_int8.onnx'],'marqo.onnx')
    stage(files['Xenova-model_quantized.onnx'],'clothes.onnx')
    stage(cache/'outfit.bin','outfit.bin')
    meta={'artifacts':pins,'prompts':sha(words),'ensemble':sha(tools/'pairs240.txt'),'scene':sha(tools/'context240.txt'),'embeddings':sha(cache/'outfit.bin'),
          'tokenizers':tokenizers.__version__,'ort_build':ort.__version__,
          'assets':{n:sha(dst/n) for n in ('marqo.onnx','clothes.onnx','outfit.bin','siglip2.onnx','concepts.bin','context.bin')}}
    (cache/'models240-manifest.json').write_text(json.dumps(meta,indent=2),encoding='utf8')
    stage(cache/'models240-manifest.json','models240-manifest.json')
    import runpy
    runpy.run_path(str(tools/'landmarks250.py'))
    print('Ready',len(ids),'contrast groups',meta['assets'])
