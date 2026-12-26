package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.Encoder231.N;
import static com.hhst.dydownloader.library.Vision.json;

/** Per-work search projection. Per-frame embedding and evidence never enter a similarity scan.
 * V17 profiles stay readable; a page can be indexed without touching any original or contacting AI. */
final class VisualIndex {
  private static final int RGB=N, MOTION=N+48, LENGTH=MOTION+16;
  static final String FIELDS="p.work,p.fingerprint,p.source,w.accountKey,p.stamp,e.body,e.model,e.preset,CASE WHEN e.body IS NULL THEN p.features END features";
  static final String FROM=" FROM df_profile p JOIN library_works w ON w.id=p.work LEFT JOIN df_vector e ON e.work=p.work AND e.stamp=p.stamp ";
  // Keep the primary-key range outermost. SQLite otherwise starts with the
  // parentId index on resources and sorts the entire remaining library for every page.
  static final String SCAN="SELECT "+FIELDS
      +" FROM df_profile p CROSS JOIN library_works w ON w.id=p.work LEFT JOIN df_vector e ON e.work=p.work AND e.stamp=p.stamp "
      +"WHERE p.work>? AND "+Device231.SAFE+" ORDER BY p.work LIMIT 256";
  private static final int OUTFIT=512;
  static byte[] compact(JsonNode v){
    if(!v.has("embedding")||!Encoder231.MODEL.equals(v.path("encoder").asText()))return null;
    var raw=Base64.getDecoder().decode(v.get("embedding").asText());
    if(raw.length!=N)return null;
    byte[] body=Arrays.copyOf(raw,LENGTH);
    for(int k=0;k<48;k++)body[RGB+k]=(byte)v.path("rgb").path(k).asInt();
    // Temporal energy is never estimated across unrelated photos/album slots.
    var positions=v.path("positions");var colors=v.path("palette");
    int count=0;int[] change=new int[16];
    for(int i=1;i<colors.size();i++){
      var x=positions.path(i-1);var y=positions.path(i);
      if(x.path("ms").asLong(-1)<0||x.path("item").asLong()!=y.path("item").asLong()||y.path("ms").asLong()<=x.path("ms").asLong())continue;
      for(int k=0;k<48;k++)change[k/3]+=Math.abs(colors.path(i).path(k).asInt()-colors.path(i-1).path(k).asInt());
      count++;
    }
    if(count>0)for(int i=0;i<16;i++)body[MOTION+i]=(byte)Math.min(255,change[i]/(3*count));
    // Keep legacy palette deltas for comparisons to v17. Additional motion
    // comes from camera-compensated adjacent frames in the decoding pass.
    int intervals=0;
    Arrays.fill(change,0);
    for(var frame:v.path("vectors")){
      var map=frame.path("motion").path("regions");
      if(map.size()!=16)continue;
      for(int i=0;i<16;i++)change[i]+=map.get(i).asInt();
      intervals++;
    }
    if(intervals>0){
      body=Arrays.copyOf(body,LENGTH+16);
      for(int i=0;i<16;i++)body[LENGTH+i]=(byte)(change[i]/intervals);
    }
    return body;
  }
  static void store(AiIndex db,long id,long stamp,JsonNode v){
    byte[] body=compact(v);
    if(body==null)return;
    String space=v.path("encoder").asText();
    if(v.path("vectors").size()>0){
      float[] sum=null;
      var anchors=new HashSet<String>();
      for(var f:v.path("vectors"))if(!AiRules.weak(f.path("track").asText()))
        anchors.add(f.path("item").asLong()+":"+f.path("anchor").asText());
      for(var row:db.rows("SELECT item,anchor,place,body FROM df_outfit WHERE work=? AND space=?",id,GarmentVision.SPACE)){
        if(!anchors.contains(row.get("item")+":"+row.get("anchor")))continue;
        if(sum==null)sum=new float[OUTFIT];
        var raw=(byte[])row.get("body");
        accumulate(sum,raw,"全图".equals(row.get("place"))?1f:.55f);
      }
      if(sum!=null){
        int at=body.length;
        body=Arrays.copyOf(body,at+OUTFIT);
        System.arraycopy(Encoder231.quantize(sum),0,body,at,OUTFIT);
        space+="|"+GarmentVision.SPACE;
      }
    }
    db.write("INSERT OR REPLACE INTO df_vector SELECT work,?,?,stamp,? FROM df_profile WHERE work=? AND stamp=?",space,body,v.path("precision").asText(),id,stamp);
  }
  private static void accumulate(float[] sum,byte[] raw,float weight){
    int square=0;
    for(byte x:raw)square+=x*x;
    if(square==0)return;
    float scale=weight/(float)Math.sqrt(square);
    for(int i=0;i<OUTFIT;i++)sum[i]+=scale*raw[i];
  }
  // The shared mapper rejects trailing tokens for whole documents. Here
  // each field is followed by a sibling. Verify the document boundary below.
  private static final com.fasterxml.jackson.databind.ObjectReader FIELD=json.reader()
      .without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
  static Sample project(String source)throws IOException{
    // A profile may contain hundreds of clothing decisions and diagnostic
    // fields. The old-vector backfill needs only palette and motion evidence.
    var view=json.createObjectNode();
    try(var p=json.getFactory().createParser(source)){
      if(p.nextToken()==com.fasterxml.jackson.core.JsonToken.START_OBJECT){
        while(p.nextToken()==com.fasterxml.jackson.core.JsonToken.FIELD_NAME){
          String name=p.currentName();p.nextToken();
          switch(name){
            case "encoder","precision","embedding","rgb","palette","positions" -> view.set(name,FIELD.readTree(p));
            case "vectors" -> {
              if(!p.isExpectedStartArrayToken()){p.skipChildren();break;}
              while(p.nextToken()!=com.fasterxml.jackson.core.JsonToken.END_ARRAY){
                if(!p.isExpectedStartObjectToken()){p.skipChildren();continue;}
                while(p.nextToken()==com.fasterxml.jackson.core.JsonToken.FIELD_NAME){
                  String field=p.currentName();p.nextToken();
                  if("motion".equals(field))view.withArray("vectors").addObject().set("motion",FIELD.readTree(p));
                  else p.skipChildren();
                }
              }
            }
            default -> p.skipChildren();
          }
        }
      }
      if(p.nextToken()!=null)throw new IOException("视觉特征后有多余内容");
    }
    var projected=new Sample(view);
    return projected.body!=null?projected:new Sample(json.readTree(source));
  }
  static final class Sample {
    final JsonNode legacy;
    final String model,preset;
    final byte[] body;
    final int magnitude,clothing;
    final boolean regions;
    Sample(JsonNode node){this(node,node.path("encoder").asText(),compact(node));}
    Sample(JsonNode node,String space,byte[] body){this(node,space,body,node.path("precision").asText());}
    Sample(JsonNode node,String space,byte[] body,String preset){
      this.preset=preset;
      int cut=space.indexOf('|');
      model=cut<0?space:space.substring(0,cut);
      this.body=body;legacy=body==null?node:null;
      magnitude=body==null?0:dot(body,body,0,N);
      regions=body!=null&&(body.length==LENGTH+16||body.length==LENGTH+16+OUTFIT);
      clothing=body!=null&&body.length>=LENGTH+OUTFIT&&cut>=0&&space.substring(cut+1).equals(GarmentVision.SPACE)
          ?dot(body,body,body.length-OUTFIT,body.length):0;
    }
    static Sample from(Map<String,Object> row)throws IOException{
      if(row.get("body") instanceof byte[] blob)return new Sample(null,(String)row.get("model"),blob,(String)row.get("preset"));
      return project((String)row.get("features"));
    }
    private static int dot(byte[] x,byte[] y,int start,int end){
      int sum=0;
      for(int i=start;i<end;i++)sum+=x[i]*y[i];
      return sum;
    }
    boolean usable(){
      return body!=null ? Encoder231.MODEL.equals(model)&&magnitude>0
          : !legacy.has("embedding")&&(model.equals("grid4-v2")||model.isEmpty())&&(legacy.has("rgb")||!legacy.path("terms").isEmpty());
    }
    double cosine(Sample b){
      return magnitude>0&&b.magnitude>0&&model.equals(b.model)
          ?dot(body,b.body,0,N)/Math.sqrt((double)magnitude*b.magnitude):Double.NaN;
    }
    // Float rounding at the gate (and at a tie) is part of a user's previous
    // calibration. Keep the packed integer fast path for distant examples.
    private float[] unit;
    double learnedCosine(Sample b){
      double fast=cosine(b);
      if(!(fast>.885))return fast;
      if(unit==null){
        unit=new float[N];
        for(int i=0;i<N;i++)unit[i]=body[i];
        Encoder231.norm(unit);
      }
      float scale=(float)Math.sqrt(b.magnitude),sum=0;
      for(int i=0;i<N;i++)sum+=unit[i]*(b.body[i]/scale);
      return sum;
    }
    boolean duplicate(Sample b,double cos){
      if(body==null||b.body==null)return body==b.body&&model.equals(b.model)&&!legacy.has("embedding")&&!b.legacy.has("embedding")&&Local23.duplicate(legacy,b.legacy);
      if(!model.equals(b.model))return false;
      if(cos>.997f)return true;
      for(int mirror=0;mirror<2;mirror++){
        int diff=0;
        for(int i=0;i<48&&diff<=240;i++){
          int k=mirror==0?i:i/12*12+9-i%12/3*3+i%3;
          diff+=Math.abs((body[RGB+i]&255)-(b.body[RGB+k]&255));
        }
        if(diff<=240)return true;
      }
      return false;
    }
    double compare(Sample b,double cos,String tag,String focus){
      if(body==null||b.body==null)return body==b.body&&model.equals(b.model)&&!legacy.has("embedding")&&!b.legacy.has("embedding")
          ?Local23.similarity(legacy,b.legacy,tag,focus):Double.NaN;
      if(!Double.isFinite(cos))return Double.NaN;
      double base=Math.max(0,Math.min(1,(cos-.69)/.31));
      if(focus.equals("穿搭")){
        if(clothing>0&&b.clothing>0){
          int sum=0;
          for(int i=1;i<=OUTFIT;i++)sum+=body[body.length-i]*b.body[b.body.length-i];
          double fabric=sum/Math.sqrt((double)clothing*b.clothing);
          return .30*base+.70*Math.max(0,Math.min(1,(fabric-.35)/.65));
        }
        int distance=0;for(int i=RGB;i<MOTION;i++)distance+=Math.abs((body[i]&255)-(b.body[i]&255));
        return .77*base+.23*Math.max(0,1-distance/4800d);
      }
      if(focus.equals("动作")){
        long mag=0,other=0,cross=0;
        int start=regions&&b.regions?LENGTH:MOTION;
        for(int i=start;i<start+16;i++){
          int x=body[i]&255,y=b.body[i]&255;
          mag+=x*x;other+=y*y;cross+=x*y;
        }
        // Without temporal evidence the image cannot qualify as a motion match.
        return mag==0||other==0?Double.NaN:.45*base+.55*(2d*cross/(mag+other));
      }
      return base;
    }
  }
}
