import numpy as np,onnxruntime as ort,cv2 as cv, json,time,os
from pathlib import Path
from PIL import Image, ImageDraw
P=Path('app/build/offline231/test')
P.mkdir(exist_ok=True)
M=Path("app/build/offline231/assets/offline")
opt=ort.SessionOptions();opt.intra_op_num_threads=1
ss=ort.InferenceSession(str(M/'siglip2.onnx'),opt,providers=['CPUExecutionProvider'])
words=[];text=[]
with (M/'concepts.bin').open('rb') as f:
 while key:=f.readline():words.append(key.strip().decode());text.append(np.frombuffer(f.read(3072),'>f4'))
def draw(i,car):
 bg=['#cedeee','#acd8b1','#e3c79a','#ebeeee','#d5d0d5','#9fbf85'][i]
 out=Image.new('RGB',(336,252),bg);d=ImageDraw.Draw(out)
 d.rectangle([0,157+i*4,335,251],fill='#6a6763')
 for k in range(4):d.rectangle([k*95-12,216,k*95+45,221],fill='white')
 color=['#e84937','#f98338','#e99f37','#d63520','#c5371d','#b94327'][i]
 if car:
  d.polygon([(79,133),(106+i*4,86-i*3),(203+i*6,86-i*3),(246,133)],color)
  d.polygon([(89,129),(112+i*4,92-i*3),(159,92-i*3),(159,129)],'#21262a')
  d.polygon([(165,129),(165,92-i*3),(197+i*6,92-i*3),(235,129)],'#21262a')
  d.rounded_rectangle([32,130,301,181],radius=10+i,fill=color);d.rounded_rectangle([280,138,301,150],5,'#ffee99')
  for x in [88-i*3,242+i]:d.ellipse([x-24,149,x+24,197],'#121212');d.ellipse([x-13,160,x+13,186],'#999999')
 else:
  d.rectangle([32,141,301,182],color);d.rectangle([45,185,288,195],'#573225')
  for x in [55,280]:d.rectangle([x,192,x+10,220],'#573225')
 return out
outs=[];vectors=[]
for i in range(7):
 img=draw(min(i,5),i<6)
 if i in [0,2,4]:
  img=img.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
  if i==0:img=img.crop((29,8,333,243)).resize((336,252))
  if i==2:img=img.rotate(-6,fillcolor='#7d695c')
  if i==4:img=img.crop((10,0,326,236)).resize((336,252))
 if i==5:img=img.rotate(5,fillcolor='#89cdab')
 file=P/f'test{i}.jpg';img.save(file,quality=96)
 a=cv.resize(cv.imread(str(file)),(224,224))[:,:,::-1].transpose(2,0,1).astype('f')/127.5-1
 start=time.monotonic();v=ss.run(['pooler_output'],{'pixel_values':a[None]})[0][0];v/=np.linalg.norm(v)
 score=np.array(text)@v
 vectors.append(v)
 results=[(words[z],round(float(score[z]),4)) for z in np.argsort(-score)[:4]]
 outs.append(dict(index=i,ms=round((time.monotonic()-start)*1000,2),top=results,bg=round(float(max(s for w,s in zip(words,score) if w=='_')),4)))
print(outs);print(np.round(np.array(vectors)@vectors[3],3))
(P/'vision.json').write_text(json.dumps(dict(cases=outs,to_unseen=(np.array(vectors)@vectors[3]).tolist()),ensure_ascii=False,indent=2),'utf8')
