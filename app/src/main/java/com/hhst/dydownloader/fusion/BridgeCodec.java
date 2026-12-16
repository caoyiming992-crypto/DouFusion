package com.hhst.dydownloader.fusion;

import android.os.SharedMemory;
import android.os.Bundle;
import android.system.ErrnoException;
import android.system.OsConstants;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

public final class BridgeCodec {
  private static final int INLINE_CHARS = 32 * 1024;
  private static final ObjectMapper MAPPER = new ObjectMapper();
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

  public static String write(BridgeRequest request) throws JsonProcessingException {
    var root = MAPPER.createObjectNode().put("work", request.workId())
        .put("comment", request.commentId()).put("author", request.authorId())
        .put("nickname", request.nickname()).put("avatar", request.avatar())
        .put("description", request.description()).put("published", request.publishedAt())
        .put("commentAsset", request.commentAssetIndex());
    if (!request.publicId().isEmpty()) root.put("publicId", request.publicId());
    var assets = root.putArray("assets");
    for (var asset : request.assets()) {
      var row = assets.addObject().put("kind", asset.kind()).put("url", asset.url()).put("still", asset.still());
      if (!asset.motionMirrors().isEmpty()) {
        var mirrors = row.putArray("motionMirrors");
        asset.motionMirrors().forEach(mirrors::add);
      }
      if (!asset.stillMirrors().isEmpty()) {
        var mirrors = row.putArray("stillMirrors");
        asset.stillMirrors().forEach(mirrors::add);
      }
    }
    return MAPPER.writeValueAsString(root);
  }

  public static BridgeRequest read(String json) throws JsonProcessingException {
    JsonNode root = MAPPER.readTree(json);
    if (root == null || !root.isObject()) throw new IllegalArgumentException("Invalid stored request");
    var assets = new ArrayList<BridgeRequest.Asset>();
    for (JsonNode asset : root.path("assets")) {
      var mirrors = new ArrayList<String>();
      asset.path("motionMirrors").forEach(value -> mirrors.add(value.asText()));
      var stillMirrors = new ArrayList<String>();
      asset.path("stillMirrors").forEach(value -> stillMirrors.add(value.asText()));
      assets.add(new BridgeRequest.Asset(asset.path("kind").asText(), asset.path("url").asText(),
          asset.path("still").asText(), mirrors, stillMirrors));
    }
    return new BridgeRequest(root.path("work").asText(), root.path("comment").asText(),
        root.path("author").asText(), root.path("nickname").asText(), root.path("avatar").asText(),
        root.path("description").asText(), root.path("published").asLong(),
        root.path("commentAsset").asInt(), assets, root.path("publicId").asText());
  }
}
