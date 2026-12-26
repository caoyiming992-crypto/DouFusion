package com.hhst.dydownloader.library;

import java.io.*;
import java.util.*;
import io.flutter.plugin.common.MethodCall;
import com.hhst.dydownloader.db.ResourceEntity;
import android.graphics.*;
import static com.hhst.dydownloader.library.Region241.num;
import static com.hhst.dydownloader.library.Vision.json;

/** One ordinary vote per root. Additional positive and local negative boxes only refine its locus. */
final class Boxes241 {
  static final String MODEL=GarmentVision.PIPELINE+"/upright-crop2";
  static final String TODO="SELECT 1 FROM df_box WHERE state='等待' LIMIT 1";
  final AiLibrary ai;
  final AiIndex db;
  final Region241 media;
  Boxes241(AiLibrary ai){this.ai=ai;db=ai.index;media=new Region241(ai);}
  Map<String,Object> list(long id){
    var items=db.rows("""
        SELECT id,work,item,slot,track,us,endUs,tag,vote,x,y,r,b,point,actor,state,reason,stamp,orientation,mirror
        FROM df_box WHERE work=? ORDER BY stamp DESC,id""",id);
    return Map.of("items",items,"learn",ai.shared.getBoolean("learn",false));
  }
  String command(long work,MethodCall call)throws IOException{
    if(LibraryLock.blocked(ai.context))return "媒体库已锁定";
    if("undo".equals(call.argument("key")))return remove(work,num((Map<?,?>)call.arguments,"row"));
    if("again".equals(call.argument("key"))){
      db.write("UPDATE df_box SET state='等待',reason='' WHERE work=? AND id=? AND state='失败'",work,num((Map<?,?>)call.arguments,"row"));
      return db.value("SELECT changes()")>0?"已安排重试":"请确认框选记录";
    }
    if(!ai.shared.getBoolean("learn",false))return "请先开启本机学习，或仅在详情补标";
    Map<String,Object> data=call.argument("box");
    List<String> tags=call.argument("tags");
    List<Number> rect=(List<Number>)data.get("rect");
    long version=num(data,"media"),item=num(data,"item"),edit=num(data,"edit"),us=num(data,"us"),end=num(data,"endUs");
    int sign=((Number)call.argument("sign")).intValue();
    if(work!=num(data,"work")||media.revision(work)!=version||!Region241.TRANSFORM.equals(data.get("transform")))return "素材已变化，请重新选帧";
    if(tags.isEmpty()||sign!=1&&sign!=-1||edit>0&&tags.size()!=1)return "请指定框选标签与例别";
    var book=new Rule241(ai);
    var words=new LinkedHashSet<String>();
    for(String raw:tags){
      String tag=AiRules.canonical(raw,ai.vocab.path("别名"));
      String problem=book.problem(tag);
      if(!problem.isEmpty())return problem;
      if("sequence".equals(book.book.rules.path(tag).path("mode").asText())&&(us<0||end-us<600000))return "动作需要同一轨道至少 0.6 秒片段";
      words.add(tag);
    }
    var selected=media.sources(work).stream().filter(s->s.slot()==num(data,"slot")).findFirst();
    if(selected.isEmpty())return "子项已变化，请重新打开";
    var row=media.resource(selected.get(),us<0);
    if(row.id!=item)return "读取来源已变化，请重新选帧";
    try(var f=media.read(row,us<0,us,0,media::guard)){
      if(!f.point().equals(data.get("point"))||f.us()!=us)return "画面已变化，请重新微调";
      if(end!=0&&(us<0||end-us<600000||end-us>2800000||end>f.duration()))return "请选择同轨 0.6 至 2.8 秒片段";
      Region241.check(f.picture(),Region241.pixels(f.picture().getWidth(),f.picture().getHeight(),rect));
    }catch(AiLibrary.Halt h){return h.getMessage();}
    String token=call.argument("token");
    boolean person=Boolean.TRUE.equals(call.argument("person"));
    return db.db.runInTransaction(()->{
      if(LibraryLock.blocked(ai.context)||!ai.shared.getBoolean("learn",false))return "本机学习不可用";
      if(media.revision(work)!=version||db.value("SELECT 1 FROM library_works w WHERE w.id=? AND "+Device231.SAFE,work)==0)return "作品或授权已变化";
      if(db.value("""
          SELECT 1 FROM df_training WHERE work=? AND verify=1 UNION ALL
          SELECT 1 FROM ai_feedback f JOIN df_answer d ON f.id=d.feedback WHERE work=? LIMIT 1""",work,work)>0)
        return "此作品用于独立测试，转为学习后才能教学";
      if(db.value("SELECT 1 FROM df_box WHERE token=?",token)>0)return "已记录，不会重复学习";
      for(String tag:words){
        if(sign>0&&db.value("SELECT 1 FROM ai_hit WHERE work=? AND tag=? AND manual=-1",work,tag)>0)return "请先撤销整条排除";
        if(edit!=0&&db.value("SELECT 1 FROM df_box WHERE id=? AND work=? AND tag=? AND vote=? AND item=? AND stamp=?",edit,work,tag,sign,item,num(data,"editStamp"))==0)
          return "框选记录已变化，请重新选择同一标签和例别";
      }
      db.write("INSERT OR IGNORE INTO df_media VALUES(?,0)",work);
      for(String tag:words){
        Object feedback=null;
        if(sign>0){
          var review=new AiReview(ai);review.origin="框选";
          review.correct(List.of(work),tag,1,true,false,book.book.rules.path(tag).path("mode").asText());
          feedback=db.value("SELECT max(id) FROM ai_feedback WHERE work=? AND tag=?",work,tag);
        }else if(db.value("SELECT 1 FROM df_profile WHERE work=? AND partial=0",work)==0)
          db.write("INSERT OR IGNORE INTO df_need(work) VALUES(?)",work);
        Object[] args={token,work,item,num(data,"slot"),data.get("track"),us,end,data.get("point"),version,
            num(data,"orientation"),Boolean.TRUE.equals(data.get("mirror"))?1:0,num(data,"width"),num(data,"height"),Region241.TRANSFORM,
            rect.get(0),rect.get(1),rect.get(2),rect.get(3),tag,sign,person?token:"",feedback,MODEL,System.currentTimeMillis(),"等待"};
        String columns="token,work,item,slot,track,us,endUs,point,media,orientation,mirror,width,height,transform,x,y,r,b,tag,vote,actor,feedback,model,stamp,state";
        if(edit==0)db.write("INSERT INTO df_box("+columns+") VALUES("+AiIndex.marks(args.length)+")",args);
        else db.write("UPDATE df_box SET ("+columns+")=("+AiIndex.marks(args.length)+"),body=NULL,wear=NULL,moving=NULL,reason='' WHERE id="+edit,args);
      }
      new Local23(ai).reviewApplied();
      return sign>0?"已记录 "+words.size()+" 个框选标签 · 正在准备特征":"已记为局部反例，不排除整件作品";
    });
  }
  String remove(long work,long id){
    return db.db.runInTransaction(()->{
      var refs=db.rows("""
          SELECT f.* FROM df_box b JOIN ai_feedback f ON f.id=b.feedback JOIN df_intent i ON i.feedback=f.id
          WHERE b.id=? AND b.work=? AND i.origin='框选'
          AND NOT EXISTS(SELECT 1 FROM df_box WHERE feedback=f.id AND id<>b.id)
          AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)""",id,work);
      db.write("DELETE FROM df_box WHERE id=? AND work=?",id,work);
      if(db.value("SELECT changes()")==0)return "该框已移除";
      if(!refs.isEmpty())AiReview.restore(db,refs.get(0));
      new Local23(ai).reviewApplied();
      return "已撤销此框，其他手动决定保留";
    });
  }

  boolean step(AiFrames.Guard guard,Device231 driver)throws IOException{
    var items=db.rows("SELECT * FROM df_box WHERE state='等待' ORDER BY id LIMIT 1");
    if(items.isEmpty())return false;
    var s=items.get(0);
    long work=num(s,"work"),item=num(s,"item"),us=num(s,"us"),end=num(s,"endUs");
    String token=(String)s.get("token");
    try{
      Device231.beforeStep(guard);
      var row=db.db.resourceDao().getById(item);
      if(row==null||media.revision(work)!=num(s,"media")||db.value("SELECT 1 FROM library_works w WHERE w.id=? AND "+Device231.SAFE,work)==0)
        throw new IOException("原件或授权已变化");
      try(var f=media.read(row,us<0,us,0,guard)){
        if(!f.point().equals(s.get("point")))throw new IOException("原画面已变化");
        Bitmap img=f.picture();
        var box=Region241.pixels(img.getWidth(),img.getHeight(),List.of((Number)s.get("x"),(Number)s.get("y"),(Number)s.get("r"),(Number)s.get("b")));
        Region241.check(img,box);
        if(driver.encoder==null)driver.encoder=new Encoder231(ai.context);
        var engine=driver.encoder.engine(ImageTower.Model.GENERAL);
        Bitmap input=new FramePair.Source(f.point(),img,null,null,null).generalInput();
        byte[] body;
        try{
          synchronized(engine){body=Encoder231.quantize(engine.vector(input,box));}
        }finally{input.recycle();}
        guard.check();
        var tower=driver.encoder.engine(ImageTower.Model.OUTFIT);
        byte[] wear;
        synchronized(tower){wear=Encoder231.quantize(tower.vector(img,box));}
        byte[] moving=end>0?clip(row,us,end,s,guard):null;
        guard.check();
        if(ai.shared.getBoolean("learn",false))
          db.write("UPDATE df_box SET state='完成',reason='',body=?,wear=?,moving=? WHERE token=? AND state='等待' AND model=?",body,wear,moving,token,MODEL);
      }
    }catch(AiLibrary.Halt h){
      if("已暂停".equals(h.getMessage()))throw h;
      db.write("UPDATE df_box SET state='失败',reason=? WHERE token=? AND state='等待'",h.getMessage(),token);
    }catch(IOException|IllegalArgumentException|IllegalStateException|SecurityException failure){
      db.write("UPDATE df_box SET state='失败',reason=? WHERE token=? AND state='等待'",end>0?"片段无连续动作或动态轨不可读，请重选":"画面或模型不可读，请检查原文件并重试",token);
    }
    return true;
  }
  private byte[] clip(ResourceEntity row,long start,long end,Map<String,Object> bounds,AiFrames.Guard guard)throws IOException{
    return AdaptiveFrames.readVideo(ai.context,row,(ex,format,rotation,duration)->{
      var motion=new Movement240();
      motion.window(rotation,(double)bounds.get("x"),(double)bounds.get("y"),(double)bounds.get("r"),(double)bounds.get("b"));
      long[] targets=new long[1+(int)((end-start)/190000)];
      for(int i=0;i<targets.length;i++)targets[i]=start+i*190000;
      AdaptiveFrames.pass(ex,format,targets,false,guard,null,(pts,img)->{
        if(pts>=start&&pts<=end)motion.add(pts/1000,AdaptiveFrames.tones(img));
        return null;
      },start);
      var out=json.createObjectNode();
      motion.describe((start+end)/2000,out);
      if(out.path("changes").asInt()<2)throw new IOException("未见连续动作");
      return json.writeValueAsBytes(out);
    });
  }
}
