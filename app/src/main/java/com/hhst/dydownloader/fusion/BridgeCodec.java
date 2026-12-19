package com.hhst.dydownloader.fusion;

import android.os.SharedMemory;
import android.os.Bundle;
import android.system.ErrnoException;
import android.system.OsConstants;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.io.StringWriter;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

public final class BridgeCodec {
  private static final int INLINE_CHARS = 32 * 1024;
  private static final JsonFactory JSON = new JsonFactory();
  private BridgeCodec() {}

  /** Keep album data off the Binder transaction buffer. The anonymous descriptor is the payload. */
  public static SharedMemory encode(BridgeRequest request) throws JsonProcessingException, ErrnoException {
    return encodeText(write(request));
  }

  public static SharedMemory putRequest(Bundle extras, BridgeRequest request)
      throws JsonProcessingException, ErrnoException {
    String json = write(request);
    if (json.length() <= INLINE_CHARS) {
      extras.putString("inlineRequest", json);
      return null;
    }
    var memory = encodeText(json);
    extras.putParcelable("request", memory);
    return memory;
  }

  public static BridgeRequest readRequest(Bundle extras) throws JsonProcessingException, ErrnoException {
    String json = extras.getString("inlineRequest");
    if (json == null) return decode(extras.getParcelable("request", SharedMemory.class));
    if (json.length() > INLINE_CHARS) throw new IllegalArgumentException("Oversized inline request");
    return read(json);
  }

  private static SharedMemory encodeText(String json) throws ErrnoException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    SharedMemory memory = SharedMemory.create("doufusion-submit", bytes.length);
    try {
      var buffer = memory.mapReadWrite();
      try { buffer.put(bytes); }
      finally { SharedMemory.unmap(buffer); }
      if (!memory.setProtect(OsConstants.PROT_READ)) throw new IllegalStateException("Cannot seal payload");
      return memory;
    } catch (ErrnoException | RuntimeException error) {
      memory.close();
      throw error;
    }
  }

  public static BridgeRequest decode(SharedMemory memory) throws JsonProcessingException, ErrnoException {
    if (memory == null) throw new IllegalArgumentException("Missing album payload");
    try (memory) {
      var buffer = memory.mapReadOnly();
      try { return read(StandardCharsets.UTF_8.decode(buffer).toString()); }
      finally { SharedMemory.unmap(buffer); }
    }
  }

  // The wire schema is fixed. Avoid initializing databind in either process on first save.
  private interface Encoder { void encode(JsonGenerator out) throws IOException; }

  private static String encodeJson(Encoder encoder) throws JsonProcessingException {
    var buffer = new StringWriter();
    try (var out = JSON.createGenerator(buffer)) {
      encoder.encode(out);
    } catch (JsonProcessingException invalid) {
      throw invalid;
    } catch (IOException failure) {
      throw new IllegalStateException("Cannot encode in-memory JSON", failure);
    }
    return buffer.toString();
  }

  private static void strings(JsonGenerator out, List<String> values) throws IOException {
    out.writeStartArray();
    for (String value : values) out.writeString(value);
    out.writeEndArray();
  }

  public static String writeUrls(List<String> urls) throws JsonProcessingException {
    return encodeJson(out -> strings(out, urls));
  }

  // Persisted queue lists used Jackson's scalar-to-String conversion, including null entries.
  public static List<String> readUrls(String json) throws IOException {
    try (var in = JSON.createParser(json)) {
      require(in.nextToken(), JsonToken.START_ARRAY);
      var urls = new ArrayList<String>();
      while (in.nextToken() != JsonToken.END_ARRAY) {
        if (in.currentToken() == null || !in.currentToken().isScalarValue())
          throw new IllegalArgumentException("Invalid stored URL list");
        urls.add(in.getValueAsString());
      }
      return urls;
    }
  }

  public static String write(BridgeRequest request) throws JsonProcessingException {
    return encodeJson(out -> {
      out.writeStartObject();
      out.writeStringField("work", request.workId());
      out.writeStringField("comment", request.commentId());
      out.writeStringField("author", request.authorId());
      out.writeStringField("nickname", request.nickname());
      out.writeStringField("avatar", request.avatar());
      out.writeStringField("description", request.description());
      out.writeNumberField("published", request.publishedAt());
      out.writeNumberField("commentAsset", request.commentAssetIndex());
      if (!request.publicId().isEmpty()) out.writeStringField("publicId", request.publicId());
      out.writeArrayFieldStart("assets");
      for (var a : request.assets()) {
        out.writeStartObject();
        out.writeStringField("kind", a.kind());
        out.writeStringField("url", a.url());
        out.writeStringField("still", a.still());
        if (!a.motionMirrors().isEmpty()) {
          out.writeFieldName("motionMirrors");
          strings(out, a.motionMirrors());
        }
        if (!a.stillMirrors().isEmpty()) {
          out.writeFieldName("stillMirrors");
          strings(out, a.stillMirrors());
        }
        out.writeEndObject();
      }
      out.writeEndArray();
      out.writeEndObject();
    });
  }

  private static void require(JsonToken token, JsonToken expected) {
    if (token != expected) throw new IllegalArgumentException("Invalid request structure");
  }

  private static String text(JsonParser in) throws IOException {
    require(in.currentToken(), JsonToken.VALUE_STRING);
    return in.getText();
  }

  private static List<String> mirrors(JsonParser in) throws IOException {
    require(in.currentToken(), JsonToken.START_ARRAY);
    var urls = new ArrayList<String>();
    while (in.nextToken() != JsonToken.END_ARRAY) {
      if (urls.size() >= BridgeRequest.MAX_VIDEO_CANDIDATES - 1)
        throw new IllegalArgumentException("Too many mirrors");
      urls.add(text(in));
    }
    return urls;
  }

  private static BridgeRequest.Asset asset(JsonParser in) throws IOException {
    require(in.currentToken(), JsonToken.START_OBJECT);
    String kind = "", url = "", still = "";
    List<String> motion = List.of(), pictures = List.of();
    while (in.nextToken() != JsonToken.END_OBJECT) {
      require(in.currentToken(), JsonToken.FIELD_NAME);
      String key = in.currentName();
      in.nextToken();
      switch (key) {
        case "kind" -> kind = text(in);
        case "url" -> url = text(in);
        case "still" -> still = text(in);
        case "motionMirrors" -> motion = mirrors(in);
        case "stillMirrors" -> pictures = mirrors(in);
        default -> in.skipChildren();
      }
    }
    return new BridgeRequest.Asset(kind, url, still, motion, pictures);
  }

  public static BridgeRequest read(String json) throws JsonProcessingException {
    try (var in = JSON.createParser(json)) {
      require(in.nextToken(), JsonToken.START_OBJECT);
      String work = "", comment = "", author = "", nickname = "", avatar = "", desc = "", publicId = "";
      int index = 0;
      long published = 0;
      var assets = new ArrayList<BridgeRequest.Asset>();
      while (in.nextToken() != JsonToken.END_OBJECT) {
        require(in.currentToken(), JsonToken.FIELD_NAME);
        String key = in.currentName();
        in.nextToken();
        switch (key) {
          case "work" -> work = text(in);
          case "comment" -> comment = text(in);
          case "author" -> author = text(in);
          case "nickname" -> nickname = text(in);
          case "avatar" -> avatar = text(in);
          case "description" -> desc = text(in);
          case "publicId" -> publicId = text(in);
          case "published" -> published = in.hasToken(JsonToken.VALUE_NUMBER_INT) ? in.getLongValue() : Long.parseLong(text(in));
          case "commentAsset" -> index = in.hasToken(JsonToken.VALUE_NUMBER_INT) ? in.getIntValue() : Integer.parseInt(text(in));
          case "assets" -> {
            require(in.currentToken(), JsonToken.START_ARRAY);
            assets.clear();
            while (in.nextToken() != JsonToken.END_ARRAY) assets.add(asset(in));
          }
          default -> in.skipChildren();
        }
      }
      if (in.nextToken() != null) throw new IllegalArgumentException("Trailing request data");
      return new BridgeRequest(work, comment, author, nickname, avatar, desc, published, index, assets, publicId);
    } catch (JsonProcessingException invalid) {
      throw invalid;
    } catch (IOException failure) {
      throw new IllegalArgumentException("Invalid stored request", failure);
    }
  }
}
