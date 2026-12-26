package com.hhst.dydownloader.library;

import static org.junit.Assert.*;
import org.junit.Test;
import java.util.*;

public class Tolerance241Test {
  @Test public void constrained(){
    for(int step=-20;step<=40;step++){
      double margin=step*.001;
      for(boolean ok:new boolean[]{false,true}){
        int strict=Tune241.rank(ok,margin,2),normal=Tune241.rank(ok,margin,0);
        int liberal=Tune241.rank(ok,margin,-1),freest=Tune241.rank(ok,margin,-2);
        assertTrue(strict<=normal&&normal<=liberal&&liberal<=freest);
        if(!ok)assertTrue(freest<2);
      }
    }
  }
  @Test public void aboveDetectorFloor(){
    var group=new ArrayList<Tune241.Labeled>();
    for(int i=0;i<3;i++){
      group.add(new Tune241.Labeled(true,.032+i*.001));
      group.add(new Tune241.Labeled(false,.015+i*.002));
    }
    var safe=Tune241.fit(group);
    assertEquals(2,safe.step());
    assertEquals(0,safe.after());
    group.add(new Tune241.Labeled(true,.019));
    assertEquals(0,Tune241.fit(group).step());
  }
  @Test public void independent(){
    var samples=new ArrayList<Tune241.Labeled>();
    for(int k=1;k<=4;k++){
      samples.add(new Tune241.Labeled(true,.027+k*.001));
      samples.add(new Tune241.Labeled(false,.003+k*.001));
    }
    assertEquals(0,Tune241.fit(samples.subList(0,4)).step());
    var newScale=Tune241.fit(samples);
    assertEquals(1,newScale.step());
    assertEquals(4,newScale.before());assertEquals(0,newScale.after());
    samples.add(new Tune241.Labeled(true,.002));
    assertEquals(0,Tune241.fit(samples).step());
    assertEquals(0,Tune241.fit(List.of()).step());
  }
}
