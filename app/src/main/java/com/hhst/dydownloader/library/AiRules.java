package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.*;

/** Local rule names never serve as the model's output vocabulary. */
final class AiRules {
  static final String REV="AI23.3";
  static final Map<String,String> BUILTIN=Map.of("跳舞","舞蹈","跳舞舞蹈","舞蹈","穿丝袜","丝袜");
  static final Map<String,String> PARENT=Map.ofEntries(
      Map.entry("黑丝","丝袜"),
      Map.entry("白丝","丝袜"),
      Map.entry("灰丝","丝袜"),
      Map.entry("肤色丝袜","丝袜"),
      Map.entry("渐变丝袜","丝袜"),
      Map.entry("双人造型反差","反差"),
      Map.entry("双人舞","舞蹈"),
      Map.entry("黑框眼镜","眼镜"),
      Map.entry("无框眼镜","眼镜"),
      Map.entry("白衬衫","衬衫"),
      Map.entry("手势舞","舞蹈"),
      Map.entry("长靴","靴子"),
      Map.entry("短靴","靴子"));
  static String canonical(String raw,JsonNode aliases){
    String text=java.text.Normalizer.normalize(raw,java.text.Normalizer.Form.NFKC).strip().replaceAll("\\s+"," ");
    if(aliases.has(text)&&aliases.get(text).asText().equals(text))return text;
    if(!aliases.has(text)&&text.chars().anyMatch(c->c<128&&Character.isLetter(c))){
      for(var it=aliases.fieldNames();it.hasNext();){
        String key=it.next();if(key.equalsIgnoreCase(text)){text=key;break;}
      }
    }
    text=aliases.path(text).asText(text);
    if("OL".equalsIgnoreCase(text))return "OL";
    if("cosplay".equalsIgnoreCase(text))return "cosplay";
    return BUILTIN.getOrDefault(text,text);
  }
  static Set<String> visible(Collection<String> ids){
    var result=new LinkedHashSet<>(ids);
    ids.forEach(id->result.remove(PARENT.get(id)));
    return result;
  }
  static void aliases(ObjectNode vocab,JsonNode delta){
    var a=vocab.withObject("/别名");
    BUILTIN.forEach((k,v)->{
      if(vocab.path("自定义").has(k))a.put(k,k);
      else if(!a.has(k))a.put(k,v);
    });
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
      // The legacy spelling 跳舞舞蹈 canonicalizes before the supplemental
      // rules are installed. It must still use ordered evidence.
      if(id.equals("舞蹈")&&r.path("mode").asText().equals("visual")&&!r.path("custom").asBoolean())
        r.put("mode","sequence").put("minEvidence",Math.max(2,r.path("minEvidence").asInt()));
      rules.set(id,r);
    }
    for(String tag:List.of("双人舞","豹纹","双人造型反差","舞蹈")){
      if(rules.has(tag)||vocab.path("自定义").has(tag))continue;
      boolean dance=tag.endsWith("舞")||tag.equals("舞蹈");
      rules.putObject(tag).put("tag",tag).put("mode",dance?"sequence":"visual").put("category",dance?"动作":"穿搭")
        .put("source","2.3").put("minEvidence",dance?2:1).put("include",switch(tag){
          case "舞蹈"->"连续画面中的舞蹈编排";case "双人舞"->"两位主体连续舞蹈编排";case "豹纹"->"服装可见不规则豹斑纹样";
          default->"同一画面两人同时穿着明显有反差的造型";}).put("exclude","模糊、只有标题、不同画面的人物");
    }
    if(!aliases.has("手势舞")&&!vocab.path("自定义").has("手势舞"))
      rules.putObject("手势舞").put("tag","手势舞").put("category","动作").put("source","2.3.1").put("mode","sequence")
        .put("minEvidence",2).put("include","同一视频中连续编排的多段手形或手臂动作，signal=dance 或 duet，proof=choreography")
        .put("exclude","静态摆拍、单次招手、普通手势、对口型或仅标题提及");
    if(!aliases.has("靴子")&&!vocab.path("自定义").has("靴子"))
      rules.putObject("靴子").put("tag","靴子").put("category","穿搭").put("source","2.3.1").put("mode","visual")
        .put("minEvidence",1).put("include","明确可见靴子，长度不确定").put("exclude","长靴或短靴已有更具体的依据，或鞋筒不可见");
    terms(vocab,true).fields().forEachRemaining(e->{
      String id=canonical(e.getKey(),aliases);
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
  private static final Set<String> SINGLE=Set.of("left","right","center");
  static boolean supports(String label,JsonNode hit,boolean sequence){
    String signal=hit.path("signal").asText(),who=hit.path("subject").asText();
    boolean pair=who.equals("pair"),same=sequence&&hit.path("continuity").asText().equals("same")
        &&Set.of("left","right","center").contains(who);
    if(signal.equals("unclear"))return false;
    boolean motion=sequence&&hit.path("continuity").asText().equals("same")&&(same||pair||who.equals("group"));
    if(label.equals("连裤袜"))return signal.equals("fabric")&&hit.path("basis").asText().matches(".*(?:商品标识|包装|商品标签|一体裤腰|腰袜一体).*");
    if(PARENT.getOrDefault(label,label).equals("丝袜")||label.equals("网袜")||label.equals("短丝袜"))return signal.equals("fabric");
    return switch(label){
      case "变装"->same&&Set.of("wardrobe","wardrobeContrast").contains(signal);
      case "变装反差","清纯反差","职业装反差","甜酷反差"->same&&signal.equals("wardrobeContrast");
      case "双人造型反差"->!sequence&&pair&&signal.equals("outfitContrast")&&hit.path("continuity").asText().equals("simultaneous");
      case "双人舞"->motion&&pair&&signal.equals("duet");
      case "手势舞","舞蹈"->motion&&Set.of("duet","dance").contains(signal);
      case "唱歌"->motion&&signal.equals("vocal");
      case "豹纹"->signal.equals("pattern");
      default->true;
    };
  }
  static boolean contradiction(String tag,String basis){
    if(!contradiction(basis))return false;
    // A separate negative clause about the background doesn't negate the
    // observed object. An unqualified denial still rejects the whole claim.
    String subject=switch(tag){
      case "美食" -> "食物|主菜|正餐|美食|餐点|菜品|成品菜|食材";
      case "黑丝","丝袜","白丝","灰丝","肤色丝袜","连裤袜" -> "丝袜|袜面|织物|透感|袜缘|包覆|"+tag;
      case "手势舞","舞蹈","双人舞" -> "编排|舞|节奏|动作";
      default -> java.util.regex.Pattern.quote(tag);
    };
    var about=java.util.regex.Pattern.compile(subject);
    boolean supported=false;
    for(String part:basis.split("[，。；,;]")){
      if(!contradiction(part)){
        if(about.matcher(part).find())supported=true;
      }else if(about.matcher(part).find()||!part.matches(".*(?:餐巾|背景|水印|文字|字幕|路人|镜头移动|装饰|招牌|配饰|餐具|菜单).*"))return true;
    }
    return !supported;
  }
  static boolean contradiction(String basis){
    // A specific exclusion of trousers / shadows is evidence about confounders, not denial of hosiery.
    return NEGATIVE.matcher(basis.replace("没有裤缝","").replace("并非长裤","").replace("并非阴影","")).find();
  }
  private static final java.util.regex.Pattern NEGATIVE=java.util.regex.Pattern.compile(
    "(?:不是|未穿|不穿|没穿|无|并无)(?:任何|明显|可见|黑色|白色)?(?:黑丝|白丝|灰丝|丝袜|袜面|网袜|连裤袜|舞蹈|手势舞|演唱|变装)|未见|未能|看不出|不支持|未发现|未观察|并非|没有|缺[乏少]|不确定|无法|不足|不明显|不成立|不能确认|仅有?摆姿|只是摆姿|仅对口型|无.{0,12}(变化|对照|反转|演唱|换装|依据|证据)|(?i)\\b(no|not|unclear|without|insufficient)\\b");
  static boolean proved(String tag,JsonNode h,boolean seq){
    if(!"present".equals(h.path("verdict").asText())||contradiction(tag,h.path("basis").asText())||!supports(tag,h,seq))return false;
    String proof=h.path("proof").asText();
    return switch(tag){
      case "变装" -> Set.of("clothes_changed","style_reversal").contains(proof);
      case "反差","清纯反差","变装反差","职业装反差","甜酷反差" -> proof.equals("style_reversal")&&supports("变装反差",h,seq);
      case "双人造型反差" -> proof.equals("pair_contrast");
      case "唱歌" -> proof.equals("singing_context");
      case "手势舞","舞蹈","双人舞" -> proof.equals("choreography");
      default -> proof.equals("visible");
    };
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
          +" 每条数组依次为命中条件、排除条件、最少证据数和模式。对照和动作需 sequence，人物不一致、证据数不足或冲突请跳过。adult 只描述合规的受限作品风格，年龄有疑问、混龄或幼态情境一律跳过。不得用外貌或服装判断年龄。先检查全部输入，任一帧年龄存疑时跳过整件，summary 只填 age_uncertain，hits 为空数组，不附其他信息。";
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
    ObjectNode validate(JsonNode data){return decode(data,true);}
    ObjectNode decode(JsonNode data,boolean strict){
      require(data!=null&&data.isObject());
      if(Observe241.skip(data))return (ObjectNode)data;
      if(Observe241.reportedSkip(data))return Observe241.stopped();
      String caption=data.path("summary").asText("").strip();
      boolean malformed=!data.path("hits").isArray();
      require(!malformed||(!strict&&!caption.isBlank()&&!weak));
      var result=json.createObjectNode().put("summary",weak?"":caption.substring(0,Math.min(caption.length(),800)));
      var rows=result.putArray("hits");
      var decisions=result.putArray("decisions");
      var raw=result.putArray("raw");
      int skipped=malformed?1:0;
      var seen=new HashSet<String>();
      var denied=new HashMap<String,Map<String,Set<String>>>();
      var negative=result.putArray("negative");
      for(var h:data.path("hits")){
        String k=h.path("tag").asText();
        if(!keys.containsKey(k)||!h.path("frames").isArray())continue;
        if(Set.of("absent","uncertain","not_observable").contains(h.path("verdict").asText())||contradiction(keys.get(k),h.path("basis").asText())){
          for(var ref:h.path("frames"))if(lookup.containsKey(ref.asText()))
            if(denied.computeIfAbsent(keys.get(k),x->new HashMap<>()).computeIfAbsent(ref.asText(),x->new HashSet<>()).add(h.path("subject").asText()))
              negative.addObject().put("tag",keys.get(k)).put("id",ref.asText()).put("subject",h.path("subject").asText());
        }
      }
      for(var hit:data.path("hits")){
        String key=hit.path("tag").asText(),label=keys.get(key);
        var decision=decisions.addObject().put("tag",label==null?"未授权词":label);
        var cited=decision.putArray("frames");
        for(var e:hit.path("frames"))if(lookup.containsKey(e.asText()))cited.add(e.asText());
        var blocked=new HashSet<String>();
        String actor=hit.path("subject").asText();
        // A denial of the parent on the same actor rules out a more specific claim, not the other way round.
        for(String term=label;term!=null;term=PARENT.get(term)){
          var refs=denied.get(term);
          if(refs==null)continue;
          for(var e:cited)for(String other:refs.getOrDefault(e.asText(),Set.of()))
            if(actor.equals(other)||!SINGLE.contains(actor)||!SINGLE.contains(other))blocked.add(e.asText());
        }
        boolean conflict=!blocked.isEmpty();
        if(label!=null&&Set.of("present","absent","uncertain","not_observable").contains(hit.path("verdict").asText())
            &&(!hit.path("verdict").asText().equals("present")||contradiction(label,hit.path("basis").asText())||
               conflict&&(hit.path("evidenceKind").asText().equals("sequence")||cited.size()==1))){
          decision.put("reason",contradiction(label,hit.path("basis").asText())?"依据否定或不确定":"判定非肯定或同画面存在冲突");
          result.withArray("excluded").add(label);continue;
        }
        var rule=label==null?null:rules.get(label);
        if(rule!=null)raw.add(label);
        var ids=hit.path("frames");
        String reason=hit.path("basis").asText("").trim(),kind=hit.path("evidenceKind").asText("single");
        boolean seq="sequence".equals(kind);
        if(rule==null||!hit.path("tag").isTextual()||!hit.path("basis").isTextual()||reason.isEmpty()||reason.length()>320
            ||!ids.isArray()||ids.isEmpty()||(!proved(label,hit,seq)||!hit.hasNonNull("subject")||!hit.hasNonNull("continuity")||!hit.hasNonNull("signal")||!hit.hasNonNull("evidenceKind"))||(!seq&&!kind.equals("single"))
            ){
          decision.put("reason",rule==null?"不在本批允许词表":!ids.isArray()||ids.isEmpty()?"无画面引用":reason.isBlank()?"无可核实依据":!proved(label,hit,seq)?"证据类型或观察信号不符":"结构缺失或不规范");
          skipped++;continue;
        }
        var list=new ArrayList<JsonNode>();
        for(var ref:ids){
          var frame=lookup.get(ref.asText());
          if(ref.isTextual()&&frame!=null&&!list.contains(frame))list.add(frame);
        }
        String mode=rule.path("mode").asText();
        if(Set.of("手势舞","舞蹈","双人舞","唱歌").contains(label)&&list.stream().anyMatch(f->!"frame".equals(f.path("track").asText()))){decision.put("reason","动作需要同一视频连续画面");skipped++;continue;}
        if(list.size()!=ids.size()||list.size()<rule.path("minEvidence").asInt()||
            (seq?(weak||!ordered(list)):(mode.equals("sequence")||rule.path("minEvidence").asInt()>1))){
          decision.put("reason",list.size()!=ids.size()?"画面编号重复或不属于本批":list.size()<rule.path("minEvidence").asInt()?"有效画面不足":"轨道、主体或顺序不符");
          skipped++;continue;
        }
        if(conflict){
          list.removeIf(frame->blocked.contains(frame.path("id").asText()));
          if(list.size()<rule.path("minEvidence").asInt()){
            decision.put("reason","排除冲突画面后缺少证据");
            skipped++;continue;
          }
          decision.put("conflictsRemoved",true);
        }
        decision.put("reason",weak||mode.equals("adult")||mode.equals("style")?"仅建议，待人工确认":"证据通过");
        for(var frame:list){
          if(!seen.add(label+"|"+frame.get("id").asText()))continue;
          var row=((ObjectNode)frame).deepCopy().put("tag",label).put("basis",reason)
              .put("sequence",seq).put("candidate",weak||mode.equals("adult")||mode.equals("style"));
          row.put("verdict","present").put("proof",hit.path("proof").asText());
          row.put("subject",hit.path("subject").asText()).put("signal",hit.path("signal").asText())
              .put("continuity",hit.path("continuity").asText());
          if(seq)row.set("anchors",ids);
          rows.add(row);
        }
      }
      if(skipped>0)result.put("partial",skipped);
      if(rows.isEmpty()&&skipped>0&&strict)throw new IllegalArgumentException("证据不足");
      return result;
    }
  }
}
