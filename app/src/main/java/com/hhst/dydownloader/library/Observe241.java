package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.Pattern;
import static com.hhst.dydownloader.library.Vision.*;

/** Objective observations are not vocabulary IDs. A cloud observation never defines a new term. */
final class Observe241 {
  static final String UNCERTAIN="age_uncertain";
  static final String STOP="已跳过 · 年龄不确定";
  static final String REV="观察 2.4.1";
  static final Pattern REF=Pattern.compile("F(\\d+)");
  static final Set<String> PRIVATE_NAMES=Set.of("御姐","御姐风");
  // Process the safety signal before ordinary validation or retention, even
  // if a reply mixes it with fields which are not allowed in a skip result.
  static boolean reportedSkip(JsonNode message){
    if(message==null)return false;
    var v=message.has("result")?message.get("result"):message;
    return v.path("skip").asBoolean()&&UNCERTAIN.equals(v.path("reason").asText())
        ||UNCERTAIN.equals(v.path("summary").asText().strip());
  }
  static ObjectNode stopped(){
    return json.createObjectNode().put("skip",true).put("reason",UNCERTAIN);
  }
  static boolean skip(JsonNode v){
    if(v==null||!v.has("skip"))return false;
    require(v.size()==2&&BooleanNode.TRUE.equals(v.get("skip"))&&UNCERTAIN.equals(v.path("reason").textValue()));
    return true;
  }
  static JsonNode unpack(JsonNode packet,JsonNode schema,int n){
    require(packet.isObject()&&packet.size()==1&&packet.has("result"));
    var data=packet.get("result");
    if(skip(data))return data;
    var fields=data.path("features");
    var defs=schema.at("/properties/result/anyOf/0/properties/features/properties");
    require(data.size()==2&&data.path("evidence").isTextual()&&fields.isObject()&&fields.size()==25&&defs.size()==25);
    String basis=data.get("evidence").asText().strip();
    var m=REF.matcher(basis);
    require(!basis.contains("\n")&&!basis.contains("\r")&&m.find());
    do{
      int f=Integer.parseInt(m.group(1));require(f>0&&f<=n);
    }while(m.find());
    defs.fields().forEachRemaining(e->{
      var row=fields.path(e.getKey());var value=row.path("value");var p=row.path("confidence");
      var spec=e.getValue().at("/properties/value");
      require(row.size()==2&&p.isNumber()&&p.asDouble()>=0&&p.asDouble()<=1);
      if(spec.has("items")){
        require(value.isArray()&&value.size()>=1&&value.size()<=spec.get("maxItems").asInt());
        var unique=new HashSet<String>();
        for(var part:value){
          require(member(spec.get("items"),part)&&unique.add(part.asText()));
          if(value.size()>1)require(!Set.of("无","看不清").contains(part.asText()));
        }
      }else if(spec.has("anyOf")){
        require(member(spec.at("/anyOf/0"),value)||member(spec.at("/anyOf/1"),value));
      }else require(member(spec,value));
      if("看不清".equals((value.isArray()?value.get(0):value).asText()))require(p.asDouble()==0);
    });
    var count=fields.at("/画面中人数/value");
    String role=fields.at("/主体一致性/value").asText();
    require((count.asInt(-1)==0)==role.equals("无人"));
    require(!role.equals("单一主体")||count.asInt(-1)==1);
    require(!role.startsWith("多人")||count.asInt(-1)>1||count.asText().equals("5人及以上")||count.asText().equals("看不清"));
    return data;
  }
  static ObjectNode request(String model,String instructions,JsonNode schema,ArrayNode frames,List<String> images){
    require(singleItem(frames));
    return imageRequest(model,instructions,schema,"doufusion_visual_v241",
        "逐帧检查，只观察实际提供的 "+frames.size()+" 张图，禁止补齐不存在的帧。",frames,images);
  }
  static ToDoubleFunction<String> floors(AiLibrary ai){
    var levels=new Tune241(ai.index).fixed;
    return name->switch(levels.getOrDefault(AiRules.canonical(name,ai.vocab.path("别名")),0)){
      case -2,-1 -> .60;
      case 2 -> .90;
      default -> .75;
    };
  }
  static boolean singleItem(ArrayNode frames){
    if(frames.isEmpty()||frames.size()>4)return false;
    var first=frames.get(0);
    if(AiRules.weak(first.path("track").asText()))return false;
    if(frames.size()==1)return true;
    long prior=-1;
    for(var f:frames){
      if(!"frame".equals(f.path("track").asText())||!f.has("item")||!first.path("item").equals(f.path("item"))
          ||f.path("timeMs").asLong(-1)<=prior)return false;
      prior=f.get("timeMs").asLong();
    }
    return true;
  }

  // No field-specific frame IDs are supplied by this protocol. A sequence
  // belongs to a work and must not satisfy a same-frame search by accident.
  static ObjectNode map(JsonNode data,ArrayNode frames,AiRules book,JsonNode aliases,
                        boolean verified,boolean enabled,ToDoubleFunction<String> threshold){
    if(skip(data))return (ObjectNode)data;
    require(singleItem(frames));
    var fields=data.path("features");
    boolean same=Set.of("单一主体","多人主角明确").contains(fields.at("/主体一致性/value").asText());
    boolean continuous=frames.size()>=3;
    int variation=0;
    var first=frames.get(0);
    for(var f:frames){
      if(frames.size()>1&&(f.path("shot").asLong(-1)<0||!f.path("shot").equals(first.path("shot"))))same=false;
      if(f.path("moving").asBoolean(false))variation++;
    }
    continuous&=same&&variation>=2;
    var observed=new Observe241(fields,same,continuous,verified,enabled,threshold);
    var result=json.createObjectNode().put("summary",data.get("evidence").asText());
    result.set("observations",fields);
    var hits=result.putArray("hits");
    var decisions=result.putArray("decisions");
    var raw=result.putArray("raw");
    var ids=new LinkedHashSet<String>();
    observed.labels.forEach((name,p)->{
      String tag=AiRules.canonical(name,aliases);
      if(!ids.add(tag))return;
      var rule=book.rules.path(tag);
      boolean restricted=PRIVATE_NAMES.contains(tag)||rule.path("mode").asText().equals("adult");
      var decision=decisions.addObject().put("tag",tag).put("confidence",p).put("threshold",threshold.applyAsDouble(tag))
          .put("source",REV).put("frame",frames.size()==1?"F1":"整段 F1–F"+frames.size());
      if(rule.isMissingNode()||ACCOUNT.contains(tag)||rule.path("custom").asBoolean()){
        decision.put("reason","未注册为系统词，未写入");return;
      }
      if(book.disabled.contains(tag)){decision.put("reason","已停用");return;}
      if(restricted&&!(verified&&enabled)){decision.put("reason","不在授权范围");return;}
      boolean suggest=restricted||rule.path("mode").asText().equals("style");
      decision.put("reason",suggest?"仅建议，待人工确认":"客观画面证据通过");
      String desc=REV+" · "+(frames.size()==1?"F1":"F1–F"+frames.size()+" 整段")+" · "+data.path("evidence").asText();
      if(restricted)desc=REV+" · 仅私人检索条件，不推断个人属性或真实尺寸";
      var hit=first.deepCopy();
      ((ObjectNode)hit).put("tag",tag).put("basis",desc).put("verdict","present").put("proof","visible")
          .put("sequence",frames.size()>1).put("candidate",suggest);
      hits.add(hit);raw.add(tag);
    });
    for(var name:observed.below){
      var tag=AiRules.canonical(name,aliases);
      if(ids.add(tag))decisions.addObject().put("tag",tag).put("threshold",threshold.applyAsDouble(tag)).put("reason","置信度低于本词阈值");
    }
    if(!same||!continuous)decisions.addObject().put("tag","时序").put("reason",!same?"多人或主体连续性不明确，只收录全局证据":"未确认连续动作");
    return result;
  }
  private static boolean member(JsonNode def,JsonNode v){
    for(var option:def.path("enum"))if(option.equals(v))return true;
    return false;
  }

  final JsonNode fields;
  final ToDoubleFunction<String> minimum;
  final Map<String,Double> labels=new LinkedHashMap<>();
  final Set<String> below=new LinkedHashSet<>();
  private double floor,score;
  private boolean confidenceBlocked;
  private String v(String key){
    var item=fields.path(key);var val=item.path("value");
    String text=val.isArray()?val.toString():val.asText("");
    if(text.isEmpty()||text.contains("看不清"))return "";
    double p=item.path("confidence").asDouble();
    if(p<floor){confidenceBlocked=true;return "";}
    score=Math.min(score,p);
    return text;
  }
  private boolean in(String key,String... allowed){
    String value=v(key);
    for(String opt:allowed)if(opt.equals(value))return true;
    return false;
  }
  private boolean heels(){return in("鞋类","高跟鞋")||in("鞋类","靴子")&&in("鞋跟","高跟");}
  private boolean fit(){return in("贴合程度","修身","紧身");}
  private void put(String names,BooleanSupplier supported){
    for(String tag:names.split("/")){
      floor=minimum.applyAsDouble(tag);
      require(floor>=.60&&floor<=1);
      score=1;confidenceBlocked=false;
      if(supported.getAsBoolean())labels.put(tag,score);
      else if(confidenceBlocked)below.add(tag);
    }
  }
  private void match(String key,String... options){for(String tag:options)put(tag,()->in(key,tag));}
  private boolean food(){return in("食物画面","正餐","甜点","水果","其他食物");}
  private String hair(){String s=v("可见发长");return s.isEmpty()?v("发型"):s;}

  Observe241(JsonNode fields,boolean coherent,boolean temporal,boolean verified,boolean enabled,ToDoubleFunction<String> minimum){
    this.fields=fields;this.minimum=minimum;
    put("美食/食物",this::food);
    match("食物画面","正餐","甜点","水果");
    match("场景","室内","户外","舞台","健身房");
    put("多人",()->in("画面中人数","2","3","4","5人及以上"));
    put("单人",()->in("画面中人数","1"));
    floor=minimum.applyAsDouble("主体一致性");
    if(!coherent||!in("主体一致性","单一主体","多人主角明确"))return;
    floor=minimum.applyAsDouble("画面中人数");
    if(!in("画面中人数","1","2","3","4","5人及以上"))return;
    put("丝袜/穿丝袜",()->in("腿部覆盖","黑丝","肉色丝袜","其他颜色丝袜"));
    match("腿部覆盖","黑丝","肉色丝袜","其他颜色丝袜","光腿");
    match("下装类型","短裙","长裙","短裤","长裤","紧身裤");
    match("鞋类","靴子","运动鞋","平底鞋");
    match("发型","马尾","盘发");
    put("眼镜/眼镜娘",()->in("是否戴眼镜","是"));
    for(String tag:List.of("长发","短发"))put(tag,()->hair().equals(tag));
    put("高跟鞋",this::heels);
    put("穿搭展示",()->in("穿搭展示线索","转身展示","展示服饰细节","多角度展示")&&
        List.of("上衣类型","下装类型","鞋类").stream().anyMatch(k->!Set.of("","其他").contains(v(k))));
    put("进食",()->in("进食动作","入口可见")&&food());
    if(temporal){
      put("舞蹈/跳舞舞蹈",()->in("动作序列","舞蹈","手势舞"));
      put("手势舞",()->in("动作序列","手势舞"));
      put("健身",()->in("动作序列","运动训练"));
    }
    if(!enabled||!verified)return;
    put("御姐/御姐风",()->hair().equals("长发")&&fit()&&heels()&&in("表情","平静","微笑"));
  }
}
