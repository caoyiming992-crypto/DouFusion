package com.hhst.dydownloader.home;

import com.hhst.dydownloader.db.ResourceEntity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

public record CreatorLibrary(List<Creator> creators, List<ResourceEntity> unknown) {
  public record Creator(String accountKey, String nickname, String avatar, List<ResourceEntity> works) {}

  public static String key(ResourceEntity work) {
    return work.platform == null || work.authorSecUserId == null || work.authorSecUserId.isBlank() ? ""
        : work.platform.name() + ":" + work.authorSecUserId.trim();
  }

  /** Given the library in most-recent-first order, keep that order for each creator. */
  public static CreatorLibrary group(List<ResourceEntity> saved) {
    var groups = new LinkedHashMap<String, List<ResourceEntity>>();
    var unknown = new ArrayList<ResourceEntity>();
    for (ResourceEntity work : saved) {
      if (work.downloadPath == null || work.downloadPath.isBlank()) continue;
      String key = key(work);
      if (key.isEmpty()) unknown.add(work);
      else groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(work);
    }
    List<Creator> creators = groups.entrySet().stream().map(entry -> {
      List<ResourceEntity> works = entry.getValue();
      String nickname = works.stream().map(work -> work.authorNickname).filter(CreatorLibrary::present)
          .findFirst().orElse("");
      String avatar = works.stream().map(work -> work.avatar).filter(CreatorLibrary::present)
          .findFirst().orElse("");
      return new Creator(entry.getKey(), nickname, avatar, List.copyOf(works));
    }).toList();
    return new CreatorLibrary(creators, List.copyOf(unknown));
  }

  private static boolean present(String value) { return value != null && !value.isBlank(); }
}
