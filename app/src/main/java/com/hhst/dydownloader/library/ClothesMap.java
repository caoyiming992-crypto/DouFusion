package com.hhst.dydownloader.library;

import android.graphics.Rect;
import java.util.*;

/** Project B0 Clothes logits back to upright source coordinates. There is no hosiery class. */
final class ClothesMap {
  private static final int SIDE=128, AREA=SIDE*SIDE;
  final int[] count=new int[18];
  private final byte[] labels=new byte[AREA];
  final List<Part> regions=new ArrayList<>(2);
  boolean lowerOnly;
  int neckline;
  private Foot separatedShoe;
  int faces,faceX,faceY,handsX,handsY,upperX,upperY,armSpan;
  boolean ambiguous,hairBelow;
  int lockX,lockY,lockSize;
  record Part(String name,Rect box,boolean vivid,int shoes){
    Part(String name,Rect box){this(name,box,false,0);}
  }
  Part isolated(String name){
    if(faces==2&&!ambiguous)for(var region:regions)if(region.name.equals(name))return region;
    return null;
  }
  final boolean vivid,unshaded,warmReflection;
  ClothesMap(float[] scores,int[] pixels,int width,int height){
    this(java.nio.FloatBuffer.wrap(scores),new float[2*AREA],pixels,width,height);
  }
  // Reduce contiguous NCHW planes in the input scratch space. A strict
  // comparison preserves the first class on ties, just like the scalar path.
  static void winners(java.nio.FloatBuffer source,float[] scratch,byte[] labels){
    var planes=source.duplicate();
    if(planes.remaining()!=18*AREA)throw new IllegalArgumentException("服饰掩码尺寸不符");
    planes.get(scratch,0,AREA);
    for(byte k=1;k<18;k++){
      planes.get(scratch,AREA,AREA);
      for(int i=0;i<AREA;i++){
        float value=scratch[AREA+i];
        if(value>scratch[i]){scratch[i]=value;labels[i]=k;}
      }
    }
  }
  ClothesMap(java.nio.FloatBuffer scores,float[] scratch,int[] pixels,int width,int height){
    winners(scores,scratch,labels);
    int fx=0,fy=0,hx=0,hy=0,lx=0,ly=0,chroma=0;
    int[] coloured=new int[SIDE];
    int light=0,reference=0,tint=0,referenceTint=0;
    for(int i=0;i<AREA;i++){
      int label=labels[i];
      int x=i%SIDE,y=i/SIDE;
      // Use the same 512px input as the mask. Ignore the skirt, shoes,
      // small colour accents, shadows and ordinary skin / warm light.
      if(label==6||label==12||label==13){
        int rgb=pixels[(4*y+2)*512+4*x+2];
        int r=(rgb>>>16)&255,g=(rgb>>>8)&255,b=rgb&255;
        int high=Math.max(r,Math.max(g,b)),low=Math.min(r,Math.min(g,b));
        tint+=r-b;
        boolean violet=high>=65&&high-low>=30&&Math.min(r,b)>g+16;
        boolean warm=r>g&&g>b&&g-b>=12&&r-g<2*(g-b);
        if(violet||high-low>44&&(high-low)*2>high&&!warm){chroma++;coloured[x]++;}
      }
      if(label>=11&&label<=15){
        int rgb=pixels[(4*y+2)*512+4*x+2];
        int level=(3*((rgb>>16)&255)+6*((rgb>>8)&255)+(rgb&255))/10;
        if(label==12||label==13)light+=level;
        else {reference+=level;referenceTint+=((rgb>>16)&255)-(rgb&255);}
      }
      if(label==11){fx+=x;fy+=y;}
      else if(label==14||label==15){hx+=x;hy+=y;if(label==14){lx+=x;ly+=y;}}
      if(label==4||label==7){upperX+=x;upperY+=y;}
      count[label]++;
    }
    int area=count[6]+count[12]+count[13];
    // Similar exposure on visible legs and other uncovered areas weakens a
    // black colour vote. Never infer material from a dark patch or shadow.
    int limbs=count[12]+count[13],ref=count[11]+arms();
    unshaded=limbs>=150&&ref>=40&&limbs*2>=count[6]&&reference>=60*ref
        &&light*(long)ref*10>=9L*reference*limbs;
    // Skin under amber stage light can be segmented as trousers. Compare
    // chroma to the reference on the same subject, independently of luminance.
    // This only challenges a dark colour claim. It never identifies skin.
    warmReflection=area>=160&&ref>=100&&referenceTint>30*ref&&
        Math.abs((long)tint*ref-(long)referenceTint*area)<10L*area*ref;
    vivid=area>=85&&chroma*3>area*2;
    if(tops()>0){upperX/=tops();upperY/=tops();}
    if(count[11]>0){faceX=fx/count[11];faceY=fy/count[11];}
    if(arms()>0){handsX=hx/arms();handsY=hy/arms();}
    if(count[14]>=18&&count[15]>=18)
      armSpan=Math.abs(lx/count[14]-(hx-lx)/count[15])+Math.abs(ly/count[14]-(hy-ly)/count[15]);
    if(AREA-count[0]<300)return;
    // The three class ranges are disjoint. Share one visited mask and flood buffer.
    byte[] remaining=labels.clone();
    int[] queue=new int[AREA];
    faces=components(11,11,14,remaining,queue);
    // Distinct people, or two isolated torsos with faces outside the image.
    ambiguous=faces>1||components(4,7,Math.max(105,(tops()+bottoms())/6),remaining,queue)>1;
    if((ambiguous||faces>1)&&shoes()>=60)
      separatedShoe=isolatedShoe(width,height,remaining,queue);
    if(ambiguous){
      if(faces==2){
        if(separate(width,height,coloured))ambiguous=false;
        else if(count[6]>=80){
          regions.addAll(lowerPatches(width,height,coloured));
          lowerOnly=!regions.isEmpty();
          ambiguous=!lowerOnly;
        }
      }
      return;
    }
    collect(width,height,true);
    collect(width,height,false);
    if(faces==1&&tops()>=150)neckline=collar(pixels);
  }
  // With touching shoulders, review only isolated columns of the
  // trouser/leg mask. Never associate the patches with either face or
  // combine two lower regions for one material decision.
  // Trace the opening between two garment edges, not the darkest
  // pixel on a lapel. Store only the shape and a local contrast flag.
  int collar(int[] pixels){
    int run=0,peak=0,shaded=0,result=0;
    for(int y=faceY;y<SIDE;y++){
      int pos=y*SIDE;
      int a=SIDE,b=-1;
      for(int x=0;x<SIDE;x++)if(labels[pos+x]==11){a=Math.min(a,x);b=x;}
      if(b<a)continue;
      int mid=(a+b)/2;
      int left=mid,right=mid;
      while(left>=0&&!cloth(labels[pos+left]))left--;
      while(right<SIDE&&!cloth(labels[pos+right]))right++;
      int w=right-left;
      if(left<0||right==SIDE||w<4||w>72||Math.abs(mid-upperX)>26){
        run=peak=shaded=0;
        continue;
      }
      run++;peak=Math.max(peak,w);
      // Sample strictly inside the gap, away from both edges.
      if(w>=8&&w<=40){
        int stride=Math.max(3,w/5),row=(4*y+2)*512;
        for(int x=left+w/3;x<=right-w/3;x++){
          int at=row+4*x+2;
          int c=level(pixels[at]),l=level(pixels[at-4*stride]),r=level(pixels[at+4*stride]);
          if(Math.min(l,r)>c+6&&Math.max(l,r)<c+75){shaded++;break;}
        }
      }
      if(run>=8&&peak>=12&&w*2<=peak)result=Math.max(result,1);
      if(run>=12&&peak>=18&&w*3<=peak*2&&shaded>=3)result=2;
    }
    return result;
  }
  private static boolean cloth(int k){return k==4||k==7;}
  private static int level(int rgb){return (3*((rgb>>16)&255)+6*((rgb>>8)&255)+(rgb&255))/10;}
  static boolean lowerFabric(int pants,int skirt,int shoes,int leg){
    // Review a separate skirt-to-foot region even if the model called
    // the material a leg. Its colour and textile are still undecided.
    return pants>=80||skirt>=80&&shoes>=60&&leg>=120;
  }
  private List<Part> lowerPatches(int width,int height,int[] coloured){
    int[] weight=new int[SIDE];
    for(int i=0;i<AREA;i++){
      int k=labels[i];
      if(k==6||k==12||k==13)weight[i%SIDE]++;
    }
    var parts=new ArrayList<Part>(2);
    for(int x=0;x<SIDE;){
      if(weight[x]==0){x++;continue;}
      int l=x,area=0,chroma=0;
      while(x<SIDE&&weight[x]!=0){chroma+=coloured[x];area+=weight[x++];}
      int span=x-l;
      if(area<120||span<8||span>SIDE*2/5)continue;
      int top=SIDE,end=0,sole=0,shoes=0,pants=0,skirt=0;
      for(int y=0;y<SIDE;y++)for(int col=l;col<x;col++){
        int k=labels[y*SIDE+col];
        if(k==6)pants++;
        if(k==5||k==7)skirt++;
        if(k==6||k==12||k==13){top=Math.min(top,y);end=y+1;}
        else if(k==9||k==10){shoes++;sole=y+1;}
      }
      // A separate garment mask must be visible here. Two uncovered legs
      // alone do not establish two garments on a crowded picture.
      if(!lowerFabric(pants,skirt,shoes,area-pants)||top<30||end-top<14||area*4<span*(end-top))continue;
      if(parts.size()==2)return List.of();
      int dx=Math.max(2,span/6);
      int left=l,right=x;
      while(left>0&&weight[left-1]==0)left--;
      while(right<SIDE&&weight[right]==0)right++;
      left=Math.max(l-dx,(l+left+1)/2);
      right=Math.min(x+dx,(x+right)/2);
      int bottom=sole>end+32?end:Math.max(end,sole);
      Rect patch=new Rect(width*left/SIDE,height*(top-5)/SIDE,width*right/SIDE,
          height*Math.min(SIDE,bottom+4)/SIDE);
      if(patch.width()>=40&&patch.height()>=40)
        parts.add(new Part("独立下装 "+(parts.size()+1),patch,chroma*3>area*2,sole>bottom?0:shoes));
    }
    return parts;
  }
  // Two bodies may be scored separately only across a full-height empty
  // seam. Never unite the upper rectangle of one person with another's legs.
  private boolean separate(int w,int h,int[] coloured){
    int[] columns=new int[SIDE];
    int sum=0;
    for(int i=0;i<AREA;i++){
      int k=labels[i];if(k==0||k>15||k==8)continue;
      columns[i%SIDE]++;sum++;
    }
    int left=0;
    for(int x=0;x<SIDE-1;x++){
      left+=columns[x];
      if(left<280||sum-left<280||columns[x]!=0)continue;
      // At 128 mask columns even one fully empty column separates the bodies.
      // Exclude the separator itself from both source rectangles.
      var first=isolated("独立穿搭 1",0,x,w,h,coloured);
      var second=isolated("独立穿搭 2",x+1,SIDE,w,h,coloured);
      if(first!=null&&second!=null){
        regions.add(first);
        regions.add(second);
        return true;
      }
      while(x<SIDE-1&&columns[x+1]==0)x++;
    }
    return false;
  }
  private Part isolated(String name,int start,int end,int w,int h,int[] coloured){
    int chroma=0,area=0,shoes=0;
    for(int x=start;x<end;x++)chroma+=coloured[x];
    int left=SIDE,top=SIDE,right=0,bottom=0,face=0,upper=0,leg=0;
    for(int y=0;y<SIDE;y++)for(int x=start;x<end;x++){
      int k=labels[y*SIDE+x];
      if(k==11){face++;continue;}
      if(k==6||k==12||k==13)area++;
      if(k==9||k==10)shoes++;
      if(k==4||k==7)upper++;
      else if(k==5||k==6||k==12||k==13)leg++;
      else if(k!=9&&k!=10)continue;
      left=Math.min(left,x);right=Math.max(right,x+1);top=Math.min(top,y);bottom=y+1;
    }
    if(face<14||upper<100||leg<85||right-left<9||bottom-top<24)return null;
    int margin=Math.max(2,(right-left)/5);
    return new Part(name,new Rect(w*Math.max(start,left-margin)/SIDE,h*Math.max(0,top-6)/SIDE,
        w*Math.min(end,right+margin)/SIDE,h*Math.min(SIDE,bottom+6)/SIDE),area>=85&&chroma*3>area*2,shoes);
  }
  // An isolated outfit can occupy one side of a photo while a meal occupies the
  // other. Do not use two local clothing crops in that case. Estimate occupancy
  // from the mask (not colour), leaving the other half for independent context.
  int occupiedSide(){
    if(clothing()<350)return 0;
    int left=0,right=0;
    for(int i=0;i<AREA;i++){
      int k=labels[i];
      if(k<4||k>15||k==8)continue;
      if(i%SIDE<SIDE/2)left++;else right++;
    }
    if(left>9*right)return -1;
    if(right>9*left)return 1;
    return 0;
  }
  int arms(){return count[14]+count[15];}
  int tops(){return count[4]+count[7];}
  int bottoms(){return count[5]+count[6]+count[12]+count[13];}
  int shoes(){return count[9]+count[10];}
  int clothing(){return bottoms()+tops()+shoes();}
  // Measure just the clearer foot, not the union of two shoes at unequal heights.
  record Foot(float height,float coverage,float aspect){}
  Foot foot(int width,int height){
    if(ambiguous||faces>1)return separatedShoe;
    if(shoes()<60)return null;
    int label=count[9]>=count[10]?9:10;
    int top=SIDE,bottom=0,left=SIDE,right=0,leg=SIDE,head=SIDE,tail=0;
    for(int i=0;i<AREA;i++){
      int k=labels[i];
      if(k==0)continue;
      int y=i/SIDE;
      head=Math.min(head,y);tail=y;
      if(k==6||k==label+3||k==label)leg=Math.min(leg,y);
      if(k!=label)continue;
      top=Math.min(top,y);bottom=y;
      left=Math.min(left,i%SIDE);right=Math.max(right,i%SIDE);
    }
    float h=bottom-top+1;
    return new Foot(h/(tail-head+1),h/(bottom-leg+1),h*height/((right-left+1)*width));
  }
  private static int flood(int i,int lo,int hi,byte[] remaining,int[] queue){
    queue[0]=i;remaining[i]=0;
    int end=1;
    for(int j=0;j<end;j++){
      int pos=queue[j];
      for(int k=0;k<4;k++){
        int p=pos+switch(k){case 0->-SIDE;case 1->SIDE;case 2->-1;default->1;};
        if(p<0||p>=AREA||remaining[p]<lo||remaining[p]>hi||k>=2&&p/SIDE!=pos/SIDE)continue;
        queue[end++]=p;remaining[p]=0;
      }
    }
    return end;
  }
  // Several people can share a photo without sharing a shoe. Use only one
  // connected component. Its extent is relative to the frame, never the gap
  // between shoes or a leg assigned to another person.
  private Foot isolatedShoe(int width,int height,byte[] remaining,int[] queue){
    int largest=0;
    Foot best=null;
    for(int i=0;i<AREA;i++){
      int k=remaining[i];
      if(k!=9&&k!=10)continue;
      int n=flood(i,k,k,remaining,queue);
      if(n<28)continue;
      int left=SIDE,right=0,top=i/SIDE,bottom=top;
      for(int j=0;j<n;j++){
        int x=queue[j]%SIDE;
        left=Math.min(left,x);right=Math.max(right,x);
        bottom=Math.max(bottom,queue[j]/SIDE);
      }
      int leg=top;
      while(leg>0){
        int x=left;
        for(;x<=right;x++){
          int label=labels[(leg-1)*SIDE+x];
          if(label==k+3||label==6)break;
        }
        if(x>right)break;
        leg--;
      }
      float length=bottom-top+1;
      // Prefer the clearest shaft over a wide, unrelated shoe.
      int signal=n*(bottom-top+1);
      if(signal<=largest)continue;
      largest=signal;
      best=new Foot(length/SIDE,length/(bottom-leg+1),length*height/((right-left+1)*width));
    }
    return best;
  }
  // Require a continuous hair mask from the side of one face down past
  // its lower edge. A separate patch (e.g. a neighbour) is not evidence.
  private boolean connectedHair(int left,int top,int right,int bottom){
    int h=bottom-top+1,w=right-left+1;
    int tail=bottom+Math.max(5,h*2/3);
    if(tail>=SIDE||h<5||w<4)return false;
    int start=top+h/2;
    for(int side:new int[]{left,right}){
      int lo=Math.max(0,side-w*2/3),hi=Math.min(SIDE,side+w*2/3+1);
      int active=0;
      for(int y=start;y<=tail;y++){
        int n=0;
        for(int x=lo;x<hi;x++)if(labels[y*SIDE+x]==2)n++;
        if(n>=Math.max(2,w/8))active++;
        else if(y==start||y==tail){active=0;break;}
      }
      if(active>=.88*(tail-start+1))return true;
    }
    return false;
  }
  private int components(int lo,int hi,int threshold,byte[] remaining,int[] queue){
    int found=0;
    int left=0,right=0,top=0,bottom=0;
    for(int i=0;i<AREA;i++){
      if(remaining[i]<lo||remaining[i]>hi)continue;
      int end=flood(i,lo,hi,remaining,queue);
      if(end<threshold)continue;
      int l=SIDE,r=0,t=SIDE,b=0;
      for(int k=0;k<end;k++){
        int x=queue[k]%SIDE,y=queue[k]/SIDE;
        l=Math.min(l,x);r=Math.max(r,x);t=Math.min(t,y);b=Math.max(b,y);
      }
      if(lo==11&&end>=45&&count[2]>=70&&b-t+1>lockSize&&connectedHair(l,t,r,b)){
        hairBelow=true;lockX=(l+r)/2;lockY=(t+b)/2;lockSize=b-t+1;
      }
      // A waist seam, bare midriff or belt separates two regions of the same outfit.
      if(found==1&&lo!=11){
        int overlap=Math.min(right,r)-Math.max(left,l),span=Math.min(r-l,right-left);
        if(overlap>.24*span && Math.min(bottom,b)-Math.max(top,t)<.3*Math.min(b-t,bottom-top))continue;
        // A sleeve or arm can split one profile-view dress down the centre.
        if(faces==1&&overlap>.48*span&&arms()>threshold&&faceX>=Math.min(left,l)
            &&faceX<=Math.max(right,r)&&Math.max(right,r)-Math.min(left,l)<SIDE/2)continue;
      }
      if(++found>=2&&lo!=11)break;
      left=l;right=r;top=t;bottom=b;
    }
    return found;
  }
  private void collect(int width,int height,boolean lower){
    if(lower?bottoms()+shoes()<95:tops()<150)return;
    int left=SIDE,top=SIDE,right=0,bottom=0,n=0;
    for(int i=0;i<AREA;i++){
      int c=labels[i];
      if(lower?!(c==5||c==6||c==9||c==10||c==12||c==13):!(c==4||c==7||c==8))continue;
      int x=i%SIDE,y=i/SIDE;
      left=Math.min(left,x);right=Math.max(right,x+1);top=Math.min(top,y);bottom=Math.max(bottom,y+1);n++;
    }
    int w=right-left,h=bottom-top;
    if(w<5||h<5||6*n<w*h)return;
    int dx=Math.round(.15f*w),dy=Math.round(.10f*h);
    var box=new Rect(Math.max(0,left-dx)*width/SIDE,Math.max(0,top-(lower?Math.round(.22f*h):dy))*height/SIDE,
        Math.min(SIDE,right+dx)*width/SIDE,Math.min(SIDE,bottom+dy)*height/SIDE);
    if(box.width()<40||box.height()<40||box.width()*box.height()>=.88f*width*height)return;
    if(!regions.isEmpty()){
      var overlap=new Rect(regions.get(0).box());
      float area=overlap.width()*overlap.height()+box.width()*box.height();
      if(overlap.intersect(box)&&overlap.width()*overlap.height()>.40f*area)return;
    }
    regions.add(new Part(lower?"下装":"上装",box));
  }
}
