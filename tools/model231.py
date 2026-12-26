"""From the project root, python tools/model231.py [local artifact cache]. CPU build only.
Requires numpy, tokenizers 0.22.2 and onnxruntime. Text tower never goes onto the phone."""
import hashlib, json, sys, shutil, urllib.request
from pathlib import Path
import numpy as np, onnxruntime as ort
from tokenizers import Tokenizer
cfg=Path(".models")
cache=Path(sys.argv[1]) if len(sys.argv)>1 else cfg/"cache"
cache.mkdir(exist_ok=True,parents=True)
dst=cfg/"assets/offline"
dst.mkdir(exist_ok=True,parents=True)
for name,row in json.loads(Path(__file__).with_suffix(".json").read_text(encoding='utf8')).items():
 f=cache/name
 if not f.exists():
  with urllib.request.urlopen(row['url'],timeout=120) as response,f.with_suffix('.part').open('wb') as out:
   shutil.copyfileobj(response,out)
  f.with_suffix('.part').replace(f)
 with f.open('rb') as stream:
  if hashlib.file_digest(stream,'sha256').hexdigest()!=row['sha']:raise ValueError(name)
 if name.startswith('vision'):shutil.copyfile(f,dst/'siglip2.onnx')
# Contrast against mundane alternatives. Only existing visual IDs, no account/personality or restricted predictions.
terms="""宠物|a pet cat|a pet dog
汽车|a car on the road|a parked vehicle|a passenger car with two wheels visible from the side|an illustration of an automobile
美食|a plate of delicious food|a meal|a table served with food|a plate of pasta|a bowl of cooked food
足球|a soccer ball on the field
海边|a beach and the sea
健身房|exercise machines in a gym
咖啡厅|the interior of a coffee shop
夜景|a city at night
舞台|a concert stage with spotlights
动漫|an anime cartoon illustration
数码|a laptop computer and phone
街拍|street fashion photography
逆光|backlit portrait at sunset
对镜拍|taking a mirror selfie
全身构图|a full length portrait from head to toe
近景|a close up portrait of a face
长发|a person with long flowing hair
短发|a person with short hair
马尾|a person with a ponytail
眼镜|a person wearing eyeglasses
黑框眼镜|a person wearing black framed glasses
耳饰|a person wearing earrings
西装|a person wearing a business suit
礼服|a person wearing a formal evening gown
连衣裙|a woman wearing a dress
牛仔裤|blue denim jeans
百褶裙|a pleated skirt
衬衫|a person wearing a button down shirt
白衬衫|a white button down shirt
旗袍|a traditional chinese qipao dress
汉服|traditional chinese hanfu robes
运动装|a person in athletic clothes
运动鞋|a pair of sneakers
高跟鞋|a pair of high heels
长靴|a pair of tall boots
豹纹|leopard print clothing
短裙|a short skirt
无框眼镜|a person wearing rimless eyeglasses
瑜伽|a person in a yoga pose
台球|a pool table with billiard balls
纹身|a visible tattoo
_|an ordinary indoor room|a forest landscape|an everyday object|a person|a plain background|abstract geometric shapes|a building|a blank screen|colors|a group of people|trees in a park|a street|a sofa|a bird|a human face|a bicycle|a solid color square|a simple drawing|a house|a piece of furniture"""
tok=Tokenizer.from_file(str(cache/'tokenizer.json'))
opt=ort.SessionOptions();opt.intra_op_num_threads=1
session=ort.InferenceSession(str(cache/'text_model_quantized.onnx'),opt,providers=['CPUExecutionProvider'])
from prototypes240 import paired_anchors
def encode(word):
 ids=tok.encode("this is a photo of "+word).ids
 v=session.run(['pooler_output'],{'input_ids':np.array([ids],dtype=np.int64)})[0][0]
 return v/np.linalg.norm(v)
def project(name,phrases):
 part=cfg/(name+'.part')
 with part.open('wb') as f:
  for line in phrases.splitlines():
   key,*words=line.split('|')
   vectors=[encode(word) for word in words]
   # A broad competing scene should not win on one accidental phrase.
   if key.startswith('*'):
    key=key[1:]
    avg=np.mean(vectors,axis=0)
    vectors=[avg/np.linalg.norm(avg)]
   for vector in vectors:
    f.write(key.encode()+b'\n'+vector.astype('>f4').tobytes())
  if name=='context':
   for key,vector in paired_anchors(encode): f.write(key+vector)
 part.replace(dst/(name+'.bin'))
project('concepts',terms)
project('context',Path(__file__).with_name('context240.txt').read_text('utf8'))
print('ready',dst)
