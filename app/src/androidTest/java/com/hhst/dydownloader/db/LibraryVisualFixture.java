package com.hhst.dydownloader.db;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.provider.MediaStore;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.util.ArrayList;
import static org.junit.Assume.assumeTrue;
import static org.junit.Assert.assertEquals;

public final class LibraryVisualFixture {
  @Test public void seedSyntheticWorks() throws Exception {
    var runner = InstrumentationRegistry.getInstrumentation();
    var mode = InstrumentationRegistry.getArguments().getString("library_fixture");
    assumeTrue("Recording fixtures are opt-in", "seed".equals(mode) || "large".equals(mode) || "varied".equals(mode) || "verify".equals(mode));
    var target = runner.getTargetContext();
    try(var db=SQLiteDatabase.openDatabase(target.getDatabasePath("dydownloader_db").getPath(),
        null, "verify".equals(mode) ? SQLiteDatabase.OPEN_READONLY : SQLiteDatabase.OPEN_READWRITE)) {
      if ("verify".equals(mode)) {
        assertEquals(12, count(db,"dfp007-ui-%"));
        try(var row=db.rawQuery("SELECT downloadPath FROM resources WHERE sourceKey='dfp007-ui-0'",null)){
          if (!row.moveToFirst()) throw new AssertionError("Missing previous image reference");
          var uri=android.net.Uri.parse(row.getString(0));
          try(var image=target.getContentResolver().openInputStream(uri)) {
            assertEquals(255,image.read());
            assertEquals(216,image.read());
          }
        }
        return;
      }
      if ("large".equals(mode) || "varied".equals(mode)) {
        db.beginTransaction();
        try {
          db.delete("resources","sourceKey LIKE 'dfp007-large-%'",null);
          var paths=new ArrayList<String>();
          String selector="varied".equals(mode) ? "sourceKey LIKE 'dfp007-ui-%'" : "sourceKey='dfp007-ui-0'";
          try(var cursor=db.rawQuery("SELECT downloadPath FROM resources WHERE "+selector+" ORDER BY id",null)){
            while (cursor.moveToNext()) paths.add(cursor.getString(0));
          }
          assertEquals("Seed the visual fixture before the large fixture", "varied".equals(mode) ? 12 : 1,
              paths.size());
          for (int i=0;i<2500;i++) insert(db,i,paths.get(i%paths.size()),34021,"dfp007-large-");
          db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        assertEquals(2500,count(db,"dfp007-large-%"));
        return;
      }
      if (count(db,"dfp007-ui-%")==12) return;
      for(int i=0;i<12;i++) {
        var values=new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME,"DFP007 synthetic landscape "+i+".jpg");
        values.put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/DFP007-fixtures");
        values.put(MediaStore.Images.Media.IS_PENDING,1);
        var resolver=target.getContentResolver();
        var uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);
        var image=paintFixture(i);
        var bytes=new java.io.ByteArrayOutputStream();
        if(!image.compress(Bitmap.CompressFormat.JPEG,90,bytes)) throw new AssertionError("JPEG encode failed");
        image.recycle();
        try(var fd=resolver.openFileDescriptor(uri,"w"); var output=new java.io.FileOutputStream(fd.getFileDescriptor())) {
          bytes.writeTo(output);
          output.getFD().sync();
        }
        var published=new ContentValues();
        published.put(MediaStore.Images.Media.IS_PENDING,0);
        resolver.update(uri,published,null,null);
        try(var check=resolver.openInputStream(uri)){assertEquals(255,check.read());}
        insert(db,i,uri.toString(),bytes.size(),"dfp007-ui-");
      }
      assertEquals(12,count(db,"dfp007-ui-%"));
    }
  }

  private static int count(SQLiteDatabase db,String pattern){
    try(var cursor=db.rawQuery("SELECT count(*) FROM resources WHERE sourceKey LIKE ?",new String[]{pattern})){
      cursor.moveToFirst();
      return cursor.getInt(0);
    }
  }

  private static void insert(SQLiteDatabase db,int i,String uri,long bytes,String prefix){
    long saved=1764520000000L + i*360000L;
    String[] name={"沿岸拾光","北线步道","晚潮手记","周末观察"};
    String[] title={"潮汐构图｜湖岸的一天","清晨路线记录","山谷色阶练习",
        "回到天色转暗前","河岸小径","远处的光","紫色时刻","水面的反射",
        "冬天的海风","午后的山坡","仍有微光","沿路风景"};
    db.execSQL("""
        INSERT INTO resources(parentId,platform,imageResId,text,type,createTime,childrenNum,isLeaf,downloadPath,
          sourceKey,progress,status,authorNickname,authorSecUserId,mediaKind,publishedAt,firstDownloadedAt,sizeBytes,width,height)
        VALUES(0,'DOUYIN',0,?,'PHOTO',?,1,1,?,?,100,'completed',?,?,?, ?,?,?,540,680)
        """,new Object[]{title[i%12],saved,uri,prefix+i,name[i%4],"fixture-"+(i%4),
        "image",saved-3600000L,saved,bytes});
  }

  private static Bitmap paintFixture(int index){
    Bitmap bitmap=Bitmap.createBitmap(540,680,Bitmap.Config.ARGB_8888);
    Canvas canvas=new Canvas(bitmap);
    Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    float hue=(index*38+178)%360;
    int sky=Color.HSVToColor(new float[]{hue,.62f,.52f});
    int glow=Color.HSVToColor(new float[]{(hue+45)%360,.36f,.93f});
    paint.setShader(new LinearGradient(0,0,0,680,sky,glow,Shader.TileMode.CLAMP));
    canvas.drawRect(0,0,540,680,paint);
    paint.setShader(null);
    paint.setColor(0xffffdab0);
    canvas.drawCircle(100+index%3*155,148+index%4*22,42,paint);
    for(int layer=0;layer<4;layer++){
      paint.setColor(Color.HSVToColor(new float[]{(hue+layer*12)%360,.70f,.44f-layer*.08f}));
      Path path=new Path();
      path.moveTo(0,390+layer*47);
      for(int x=0;x<=540;x+=30){
        float y=(float)(365+layer*54+49*Math.sin(x*.013+layer*1.8+index*.6));
        path.lineTo(x,y);
      }
      path.lineTo(540,680);path.lineTo(0,680);path.close();
      canvas.drawPath(path,paint);
    }
    return bitmap;
  }
}


