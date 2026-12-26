package com.hhst.dydownloader.library;

import android.graphics.Bitmap;
import android.graphics.Rect;
import java.util.Arrays;

/**
 * RGB bicubic resampling for the CLIP image tower. Preserve feet, hems and edge objects
 * by fitting the entire selected field inside the square input. The two separable
 * passes use edge-renormalized, widened taps when shrinking. No extra full bitmap.
 */
final class OutfitPixels {
  private static final int SIDE=224,UNIT=1<<16;
  private int[] row=new int[0],scaled=new int[0];
  private final Axis x=new Axis(),y=new Axis();

  void fit(Bitmap src,Rect roi,int[] dest){
    int w=roi.width(),h=roi.height();
    double scale=(double)SIDE/Math.max(w,h);
    int dw=Math.max(1,(int)Math.rint(w*scale)),dh=Math.max(1,(int)Math.rint(h*scale));
    int dx=(int)Math.rint((SIDE-dw)*.5),dy=(int)Math.rint((SIDE-dh)*.5);
    if(dw<SIDE||dh<SIDE)Arrays.fill(dest,0xff7b7568);
    int rows=Math.min(h,Math.max(1,16384/w));
    if(row.length<w*rows)row=new int[w*rows];
    if(scaled.length<dw*h)scaled=new int[dw*h];
    x.set(w,dw);
    y.set(h,dh);
    // Read in bounded blocks to avoid crossing JNI once per source row.
    for(int j=0;j<h;j+=rows){
      int count=Math.min(h-j,rows);
      src.getPixels(row,0,w,roi.left,roi.top+j,w,count);
      for(int line=0;line<count;line++){
        int at=(j+line)*dw;
        for(int i=0;i<dw;i++)scaled[at+i]=x.sample(row,i,line*w,1);
      }
    }
    for(int j=0;j<dh;j++){
      int at=(dy+j)*SIDE+dx;
      for(int i=0;i<dw;i++)dest[at+i]=y.sample(scaled,j,i,dw);
    }
  }
  private static final class Axis {
    final int[] first=new int[SIDE],end=new int[SIDE];
    int[] weights=new int[0];
    int from,to,step;
    void set(int n,int m){
      if(n==from&&m==to)return;
      from=n;to=m;
      double ratio=(double)n/m, support=Math.max(1,ratio);
      step=2*(int)Math.ceil(2*support)+1;
      if(weights.length<m*step)weights=new int[m*step];
      double[] taps=new double[step];
      for(int i=0;i<m;i++){
        double center=(i+.5)*ratio;
        int start=first[i]=Math.max(0,(int)(center-2*support+.5));
        int count=Math.min(n,(int)(center+2*support+.5))-start;
        double sum=0;
        for(int k=0;k<count;k++){
          double z=Math.abs((start+k+.5-center)/support);
          double tap=z<1?(1.5*z-2.5)*z*z+1:z<2?((-.5*z+2.5)*z-4)*z+2:0;
          sum+=tap;taps[k]=tap;
        }
        for(int k=0;k<count;k++)weights[i*step+k]=(int)Math.round(taps[k]*UNIT/sum);
        end[i]=i*step+count;
      }
    }
    int sample(int[] src,int idx,int at,int stride){
      int r=UNIT/2,g=r,b=r;
      at+=stride*first[idx];
      for(int k=idx*step;k<end[idx];k++,at+=stride){
        int c=src[at],f=weights[k];
        r+=f*((c>>16)&255);g+=f*((c>>8)&255);b+=f*(c&255);
      }
      return 0xff000000|(clamp(r)<<16)|(clamp(g)<<8)|clamp(b);
    }
    private static int clamp(int v){return Math.min(255,Math.max(0,v>>16));}
  }
}
