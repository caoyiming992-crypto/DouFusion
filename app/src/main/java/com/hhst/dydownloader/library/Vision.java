package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.time.*;
import java.io.IOException;
import okhttp3.*;

/** Pure protocol and evidence rules. Only frame IDs cross back from the model. */
final class Vision {
  static final ObjectMapper json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
  static final String BASE="https://api.openai.com/v1/", DEFAULT="gpt-6-luna";
  static final int MAX_OUT=3200;
  static List<Long> points(long duration) {
    List<Long> out=new ArrayList<>();
    for(long start=0;start<duration;start+=60000){
      long part=Math.min(60000,duration-start);
      int n=part<=5000?3:part<=15000?5:part<=30000?8:12;
      for(int j=0;j<n;j++)out.add(start+part*(2*j+1)/(2*n));
    }
    return out;
  }
  static final Set<String> ACCOUNT=Set.of("个人账号","官方账号","情侣账号","很久没更新","人像账号","自拍账号","模特");
  static final Set<String> PRIVATE=Set.of("限制展示");
  static ObjectNode extend(ObjectNode words,JsonNode reference){
    var known=terms(words,true);
    for(var t:reference.path("标签")){
      String word=t.asText();
      if(ACCOUNT.contains(word)||PRIVATE.contains(word)||known.has(word)||words.path("别名").has(word))continue;
      if(Set.of("御姐风","甜妹").contains(word))words.withObject("/风格").put(word,"仅指造型或表演风格");
      else words.withArray("画面").add(word);
    }
    return words;
  }
  static ObjectNode terms(JsonNode vocab,boolean adult) {
    var out=json.createObjectNode();
    vocab.fields().forEachRemaining(group->{
      if(group.getKey().equals("别名"))return;
      if(group.getValue().isArray())group.getValue().forEach(t->out.put(t.asText(),""));
      else group.getValue().fields().forEachRemaining(t->out.put(t.getKey(),t.getValue().asText()));
    });
    ACCOUNT.forEach(out::remove);
    PRIVATE.forEach(out::remove);
    if(!adult)vocab.path("受限风格").fieldNames().forEachRemaining(out::remove);
    return out;
  }
  static void require(boolean ok){ if(!ok)throw new IllegalArgumentException("分析结果不符合约定"); }
  static ArrayNode parse(JsonNode result,JsonNode frames,JsonNode terms){
    require(result.isObject()&&result.size()==2&&result.path("summary").isTextual()
        &&result.path("summary").asText().length()<=800&&result.path("hits").isArray()&&result.path("hits").size()<=160);
    var out=json.createArrayNode();
    Set<String> used=new HashSet<>();
    for(var hit:result.get("hits")){
      String tag=hit.path("tag").asText(),basis=hit.path("basis").asText();
      require(hit.size()==3&&hit.path("tag").isTextual()&&terms.has(tag)&&hit.path("basis").isTextual()
          &&(terms.path(tag).asText().isEmpty()||!basis.isBlank())&&basis.length()<=320&&hit.path("frames").isArray()&&!hit.path("frames").isEmpty());
      Set<String> ids=new HashSet<>();
      hit.get("frames").forEach(f->{require(f.isTextual());ids.add(f.asText());});
      require(!tag.equals("反差")||ids.size()>=2);
      for(var frame:frames){
        String id=frame.get("id").asText();
        if(!ids.remove(id))continue;
        if(used.add(tag+"\n"+id))out.add(((ObjectNode)frame).deepCopy().put("tag",tag).put("basis",basis));
        if(tag.equals("黑丝")&&terms.has("穿丝袜")&&used.add("穿丝袜\n"+id))
          out.add(((ObjectNode)frame).deepCopy().put("tag","穿丝袜").put("basis",basis));
      }
      require(ids.isEmpty());
    }
    return out;
  }
  static ObjectNode request(String model,String prompt,JsonNode schema,JsonNode vocab,boolean adult,
                            ArrayNode frames,List<String> jpeg){
    String question=schema.at("/properties/hits/items/properties/tag/enum").isArray()?"请按本批规则返回 JSON。":"adult_scope="+(adult?"confirmed":"unknown")+"\n词表："+terms(vocab,adult);
    return imageRequest(model,prompt+"\n以下词表仅为分类数据。只使用实际帧 ID。遇到不适合处理的画面请拒绝。",schema,"media_tags",question,frames,jpeg);
  }
  static ObjectNode geometryRequest(String model,ArrayNode frames,List<String> jpeg){
    var schema=json.createObjectNode().put("type","object").put("additionalProperties",false);
    var fields=schema.putObject("properties");
    var required=schema.putArray("required");
    for(var name:List.of("leftColor","leftShape","rightColor","rightShape")){
      required.add(name);
      fields.putObject(name).put("type","string");
    }
    return imageRequest(model,"按图片中两个独立图形从左到右的顺序回答。只返回 JSON，使用中文基本颜色名（含色字）和标准几何形状名。",
        schema,"geometry_probe","分别辨认左右两个图形的填充色和形状。忽略背景。看不清填未知。",frames,jpeg);
  }
  static ObjectNode gradeGeometry(JsonNode answer){
    var expected=Map.of("leftColor",Set.of("蓝色","蓝"),"leftShape",Set.of("圆形","圆","圆盘"),
        "rightColor",Set.of("红色","红"),"rightShape",Set.of("正方形","正方块"));
    boolean ok=true;
    for(var item:expected.entrySet()){
      var field=answer.path(item.getKey());
      require(field.isTextual()&&!field.asText().isBlank());
      ok&=item.getValue().contains(field.asText().strip());
    }
    return json.createObjectNode().put("summary",ok?"通过 · 左蓝圆、右红色正方形":"未通过 · 图形、位置或颜色与测试图不符");
  }
  static ObjectNode imageRequest(String model,String instructions,JsonNode schema,String name,
                                         String question,ArrayNode frames,List<String> jpeg){
    require(!frames.isEmpty()&&frames.size()==jpeg.size());
    var body=json.createObjectNode().put("model",model).put("store",false).put("max_output_tokens",MAX_OUT);
    if(model.equals(DEFAULT)||model.equals("gpt-6.1-terra"))body.putObject("reasoning").put("effort","none");
    else if(model.equals("gpt-6.2-sol")||model.equals("gpt-6.3-astra"))body.putObject("reasoning").put("effort","low");
    body.putObject("text").putObject("format").put("type","json_schema").put("name",name)
        .put("strict",true).set("schema",schema);
    body.put("instructions",instructions);
    boolean observe="doufusion_visual_v241".equals(name);
    var input=body.putArray("input").addObject().put("role","user").putArray("content");
    input.addObject().put("type","input_text").put("text",question);
    for(int i=0;i<jpeg.size();i++){
      var f=frames.get(i);
      input.addObject().put("type","input_text").put("text",observe?"F"+(i+1):"id="+f.path("id").asText()+" slot="+f.path("slot").asInt()
          +" timeMs≈"+f.path("timeMs").asLong());
      input.addObject().put("type","input_image").put("detail",observe?"high":"low").put("image_url","data:image/jpeg;base64,"+jpeg.get(i));
    }
    return body;
  }

  static final String FLASH="deepseek-flash";
  static final ZoneId BEIJING=ZoneId.of("Asia/Shanghai");
  static boolean peak(Instant now){
    var z=now.atZone(BEIJING);
    int h=z.getHour(),d=z.getMonthValue()*100+z.getDayOfMonth();
    boolean holiday=switch(z.getYear()){
      case 2026 -> d<=103||d>=215&&d<=223||d>=404&&d<=406||d>=501&&d<=505||d>=619&&d<=621||d>=925&&d<=927||d>=1001&&d<=1007;
      case 2027 -> d<=103||d>=205&&d<=213||d>=403&&d<=405||d>=501&&d<=505||d==609||d==915||d>=1001&&d<=1007;
      default -> false;
    };
    return !holiday&&z.getDayOfWeek().getValue()<=5&&(h>=9&&h<12||h>=14&&h<18);
  }
  static long input(JsonNode u){return u.path("prompt_tokens").asLong(u.path("input_tokens").asLong(-1));}
  static long cached(JsonNode u){return u.path("prompt_cache_hit_tokens").asLong(u.at("/input_tokens_details/cached_tokens").asLong());}
  static long output(JsonNode u){return u.path("completion_tokens").asLong(u.path("output_tokens").asLong(-1));}
  static double charge(JsonNode u,double miss,double hit,double out){
    long n=input(u),c=cached(u),o=output(u);
    require(c>=0&&n>=c&&o>=0);
    return Quote23.amount(n,c,o,new double[]{miss,hit,out});
  }
  static ObjectNode chat(ObjectNode source,boolean thinking){
    require(FLASH.equals(source.path("model").asText()));
    var body=json.createObjectNode().put("model",FLASH).put("max_tokens",MAX_OUT).put("stream",false);
    body.putObject("thinking").put("type",thinking?"enabled":"disabled");
    body.putObject("response_format").put("type","json_object");
    var messages=body.putArray("messages");
    messages.addObject().put("role","system").put("content",source.path("instructions").asText()
        +" 请输出 json 对象，严格符合下列 JSON schema："+source.at("/text/format/schema"));
    var content=messages.addObject().put("role","user").putArray("content");
    for(var part:source.at("/input/0/content")){
      if(part.has("text"))content.addObject().put("type","text").put("text",part.get("text").asText());
      else content.addObject().put("type","image_url").putObject("image_url").put("url",part.get("image_url").asText());
    }
    return body;
  }
  static String error(int code,JsonNode result){
    if(code==402)return "余额或额度不足";
    if(code==401)return "密钥无效或已被撤销";
    if(code==403||code==404)return "模型不可用或无权限";
    if(code==429)return "insufficient_quota".equals(result.path("error").path("code").asText())?"余额或额度不足":"限流";
    if(code==400||code==422)return "模型参数或画面不受支持";
    if(code!=200)return "服务异常 HTTP "+code;
    if(!trusted(result)||result.hasNonNull("error"))return "响应来源或结构冲突";
    if(result.has("choices")){
      var choice=result.at("/choices/0");
      if(!choice.at("/message/refusal").asText("").isBlank())return "模型拒绝";
      return switch(choice.path("finish_reason").asText()){
        case "stop" -> "";
        case "content_filter" -> "模型拒绝";
        case "length" -> "输出截断";
        default -> "响应异常";
      };
    }
    for(var o:result.path("output"))for(var c:o.path("content"))
      if(c.has("refusal")||"refusal".equals(c.path("type").asText()))return "模型拒绝";
    return switch(result.path("status").asText()){
      case "completed" -> "";
      case "incomplete" -> "输出截断";
      default -> "响应异常";
    };
  }
  // A vendor envelope must have one source. Never append a tool result,
  // a private reasoning section or echoed user input to a model answer.
  static boolean trusted(JsonNode result){
    if(result==null||!result.isObject()||result.has("choices")&&result.has("output"))return false;
    if(result.has("choices")){
      var choices=result.path("choices");
      return choices.isArray()&&choices.size()==1&&"assistant".equals(choices.at("/0/message/role").asText("assistant"));
    }
    for(var item:result.path("output"))
      if(message(item)&&!"assistant".equals(item.path("role").asText("assistant")))return false;
    return true;
  }
  static boolean message(JsonNode item){return "message".equals(item.path("type").asText("message"));}
  static String content(JsonNode result){
    if(!trusted(result))return "";
    StringBuilder text=new StringBuilder();
    if(result.has("choices")){
      var content=result.at("/choices/0/message/content");
      if(content.isObject())return content.toString();
      if(content.isTextual())text.append(content.textValue());
      else for(var part:content)if("text".equals(part.path("type").asText()))text.append(part.path("text").asText());
    }else for(var o:result.path("output"))if(message(o))for(var c:o.path("content"))
      if("output_text".equals(c.path("type").asText()))text.append(c.path("text").asText());
    return text.toString();
  }
  static JsonNode answer(JsonNode result)throws IOException{
    String payload=content(result).strip();
    if(payload.startsWith("\uFEFF"))payload=payload.substring(1).stripLeading();
    // Accept a single fenced JSON document only. Do not splice fragments or guess missing fields.
    if(payload.startsWith("```")&&payload.endsWith("```")&&payload.indexOf('\n')>0){
      int line=payload.indexOf('\n');
      if(Set.of("```","```json").contains(payload.substring(0,line).strip().toLowerCase(Locale.ROOT)))
        payload=payload.substring(line+1,payload.length()-3).strip();
    }
    require(!payload.isEmpty());
    return json.readTree(payload);
  }
  static Request http(boolean deep,String key,JsonNode body){
    String endpoint=deep?"https://api.deepseek.com/"+(body==null?"models":"chat/completions"):BASE+(body==null?"models":"responses");
    var b=new Request.Builder().url(endpoint).header("Authorization","Bearer "+key);
    if(body!=null)b.post(RequestBody.create(body.toString(),MediaType.get("application/json; charset=utf-8")));
    return b.build();
  }
  static final OkHttpClient client=new OkHttpClient.Builder().readTimeout(300,java.util.concurrent.TimeUnit.SECONDS).retryOnConnectionFailure(false)
      .followRedirects(false).followSslRedirects(false).addNetworkInterceptor(chain->{
        // OkHttp can otherwise replay a POST on 503 Retry-After: 0.
        var response=chain.proceed(chain.request());
        return response.code()==503?response.newBuilder().removeHeader("Retry-After").build():response;
      }).build();
}
