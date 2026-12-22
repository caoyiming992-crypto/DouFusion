package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.*;

/** Local rule names never serve as the model's output vocabulary. */
final class AiRules {
  static final String REV="AI03.1+04.1";
  static String canonical(String raw,JsonNode aliases){
    String text=raw.trim();
    if(aliases.has(text))return aliases.get(text).asText();
    if("OL".equalsIgnoreCase(text))return "OL";
    if("cosplay".equalsIgnoreCase(text))return "cosplay";
    return text;
  }
  static void aliases(ObjectNode vocab,JsonNode delta){
    var a=vocab.withObject("/别名");
    if(!a.has("肉色丝袜")&&!vocab.path("自定义").has("肉色丝袜"))a.put("肉色丝袜","肤色丝袜");
    delta.path("aliases").fields().forEachRemaining(e->{
      String target=e.getValue().asText();
      if(!a.has(e.getKey())&&!vocab.path("自定义").has(e.getKey()))a.put(e.getKey(),target.equals("肉色丝袜")?"肤色丝袜":target);
    });
  }
  final ObjectNode rules=json.createObjectNode();
  final Set<String> disabled;
  final JsonNode profile;
  AiRules(JsonNode source,JsonNode profile,ObjectNode vocab,Set<String> disabled){
    this.disabled=disabled;this.profile=profile;
    var aliases=vocab.withObject("/别名");
    for(var raw:source){
      String word=raw.get("tag").asText(), id=canonical(word,aliases);
      ObjectNode r=raw.deepCopy();
      if(vocab.path("自定义").has(id))r.put("include",vocab.path("自定义").path(id).asText()).put("custom",true);
      if(vocab.path("受限风格").has(id)&&!r.path("mode").asText().equals("adult"))r.put("mode","adult");
      rules.set(id,r);
    }
    terms(vocab,true).fields().forEachRemaining(e->{
      String id=e.getKey();
      if(rules.has(id))return;
      boolean mature=vocab.path("受限风格").has(id);
      rules.putObject(id).put("tag",id).put("mode",mature?"adult":vocab.path("风格").has(id)?"style":"visual")
          .put("category","已有词库").put("source","local").put("minEvidence",mature?2:1)
          .put("include",e.getValue().asText().isBlank()?"可清楚辨认"+id:e.getValue().asText()).put("exclude","模糊或缺少画面依据");
    });
  }
  static boolean weak(String track){return track.equals("preview")||track.equals("cover");}
  static boolean eligible(JsonNode r,boolean adult,boolean weak,int size){
    return size>=r.path("minEvidence").asInt(1)&&switch(r.path("mode").asText()){
      case "visual","style" -> true;
      case "sequence" -> !weak;
      case "adult" -> adult&&!weak;
      default -> false;
    };
  }
  int cap(long ms,String precision){
    int i=0;
    for(var edge:profile.path("secondsUpperInclusive")){
      if(edge.isNull()||ms<=1000L*edge.asInt())break;
      i++;
    }
    return profile.path("profiles").path(precision).get(i).asInt();
  }
  final class Batch {
    final ObjectNode allowed=json.createObjectNode();
    final Map<String,String> keys=new LinkedHashMap<>();
    final Map<String,JsonNode> lookup=new LinkedHashMap<>();
    final ArrayNode manifest=json.createArrayNode();
    final boolean weak;
    Batch(ArrayNode frames,boolean adult){
      weak=frames.elements().hasNext()&&weak(frames.get(0).path("track").asText());
      for(var f:frames){
        String track=f.path("track").asText(f.path("timeMs").asLong()<0?"still":"frame");
        require(weak==weak(track));
        lookup.put(f.get("id").asText(),f);
        manifest.addObject().put("id",f.get("id").asText()).put("slot",f.path("slot").asInt())
            .put("track",track).put("ms",f.path("timeMs").asLong(-1));
      }
      int n=0;
      for(var it=rules.fields();it.hasNext();){
        var e=it.next();String label=e.getKey();var r=e.getValue();
        String key="r"+(++n);
        if(disabled.contains(label)||!eligible(r,adult,weak,frames.size())||ACCOUNT.contains(label))continue;
        keys.put(key,label);
        String yes=r.get("include").asText();
        allowed.putArray(key).add(yes).add(r.get("exclude").asText()).add(r.get("minEvidence").asInt()).add(r.path("mode").asText());
      }
    }
    ObjectNode requestBody(String model,String prompt,ObjectNode schema,ArrayNode frames,List<String> images){
      require(!keys.isEmpty()&&images.size()<=profile.path("maxImagesPerBatch").asInt());
      ((ObjectNode)schema.at("/properties/hits/items/properties/tag")).set("enum",json.valueToTree(keys.keySet()));
      ((ObjectNode)schema.at("/properties/hits/items/properties/frames/items")).set("enum",json.valueToTree(lookup.keySet()));
      var instructions=prompt.replace("{{FRAME_MANIFEST}}",manifest.toString()).replace("{{ALLOWED_RULES}}",allowed.toString())
          .replace("{{OUTPUT_SCHEMA}}","随请求提供的结构")
          +" 每条数组依次为命中条件、排除条件、最少证据数和模式。对照和动作需 sequence，人物不一致、证据数不足或冲突请跳过。adult 只描述合规的受限作品风格，年龄有疑问、混龄或幼态情境一律跳过。不得用外貌或服装判断年龄。";
      return Vision.request(model,instructions,schema,allowed,false,frames,images);
    }
    boolean ordered(List<JsonNode> list){
      if(list.size()<2)return false;
      var first=list.get(0);
      boolean album="still".equals(first.path("track").asText());
      long last=-1;
      for(var f:list){
        if(album?!"still".equals(f.path("track").asText()):
            !"frame".equals(f.path("track").asText())||!first.path("item").equals(f.path("item")))return false;
        long point=f.path(album?"slot":"timeMs").asLong(-1);
        if(point<=last)return false;
        last=point;
      }
      return true;
    }
    ObjectNode validate(JsonNode data){
      require(data!=null&&data.isObject()&&data.size()==2&&data.path("summary").isTextual()
          &&data.get("summary").asText().length()<=800&&data.path("hits").isArray());
      var result=json.createObjectNode().put("summary",weak?"":data.path("summary").asText());
      var rows=result.putArray("hits");
      var raw=result.putArray("raw");
      int skipped=0;
      var seen=new HashSet<String>();
      for(var hit:data.get("hits")){
        String key=hit.path("tag").asText(),label=keys.get(key);
        boolean legacy=!hit.has("evidenceKind")&&!keys.containsKey(key);
        if(legacy&&label==null&&keys.containsValue(key))label=key;
        var rule=label==null?null:rules.get(label);
        if(rule!=null)raw.add(label);
        var ids=hit.path("frames");
        String reason=hit.path("basis").asText("").trim(),kind=hit.path("evidenceKind").asText("single");
        boolean seq="sequence".equals(kind);
        if(rule==null||!hit.path("tag").isTextual()||!hit.path("basis").isTextual()||reason.isEmpty()||reason.length()>320
            ||!ids.isArray()||ids.isEmpty()||hit.size()!=(legacy?3:4)||(!seq&&!kind.equals("single"))
            ||!legacy&&(label.equals(key)||!keys.containsKey(key))){skipped++;continue;}
        var list=new ArrayList<JsonNode>();
        for(var ref:ids){
          var frame=lookup.get(ref.asText());
          if(ref.isTextual()&&frame!=null&&!list.contains(frame))list.add(frame);
        }
        String mode=rule.path("mode").asText();
        if(list.size()!=ids.size()||list.size()<rule.path("minEvidence").asInt()||
            (seq?(weak||!ordered(list)):(list.size()!=1||mode.equals("sequence")||rule.path("minEvidence").asInt()>1))){
          skipped++;continue;
        }
        for(var frame:list){
          if(!seen.add(label+"|"+frame.get("id").asText()))continue;
          var row=((ObjectNode)frame).deepCopy().put("tag",label).put("basis",reason)
              .put("sequence",seq).put("candidate",weak||mode.equals("adult")||mode.equals("style"));
          if(seq)row.set("anchors",ids);
          rows.add(row);
          if(label.equals("黑丝")&&keys.containsValue("穿丝袜")&&seen.add("穿丝袜|"+frame.get("id").asText()))
            rows.add(row.deepCopy().put("tag","穿丝袜"));
        }
      }
      if(skipped>0)result.put("partial",skipped);
      if(rows.isEmpty()&&skipped>0)throw new IllegalArgumentException("证据不足");
      return result;
    }
  }
}
