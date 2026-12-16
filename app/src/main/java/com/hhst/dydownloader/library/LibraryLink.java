package com.hhst.dydownloader.library;

import android.content.Context;
import android.os.SystemClock;
import com.hhst.dydownloader.AppPrefs;
import com.hhst.dydownloader.douyin.AwemeProfile;
import com.hhst.dydownloader.douyin.DouyinDownloader;
import com.hhst.dydownloader.douyin.MediaType;
import com.hhst.dydownloader.fusion.BridgeSettings;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import com.hhst.dydownloader.share.ResourceProbeRouter;
import com.hhst.dydownloader.share.ShareLinkResolver.LinkKind;
import com.hhst.dydownloader.tiktok.TikTokDownloader;
import java.io.IOException;
import java.util.List;
import okhttp3.OkHttpClient;

final class LibraryLink {
  private LibraryLink() {}

  record ParsedWork(ResourceItem item, AwemeProfile album, long parsedAt) {}

  static ParsedWork work(Context context, String text, OkHttpClient client) throws IOException {
    var plan = ResourceProbeRouter.plan(text);
    if (!plan.supported()) throw new IllegalArgumentException("Unsupported share link");
    if (plan.kind() != LinkKind.WORK) return null;
    String cookie = AppPrefs.getCookie(context, plan.platform());
    var profile = plan.platform() == Platform.TIKTOK
        ? new TikTokDownloader(client, cookie).collectWorkInfo(text)
        : new DouyinDownloader(client, cookie,
            BridgeSettings.prefs(context).getInt("quality", 0)).collectWorkInfo(text);
    if (profile.downloadUrls().isEmpty()) throw new IOException("No media URLs returned");
    boolean album = profile.mediaType() == MediaType.IMAGE;
    var type = album ? CardType.ALBUM : CardType.VIDEO;
    var item = new ResourceItem(profile.platform(), null, 0L, type.getIconResId(),
        profile.desc(), profile.authorNickname(), type, profile.createTime() * 1000L,
        album ? profile.downloadUrls().size() : 1, false, profile.thumbnailUrl(), null,
        profile.awemeId(), album ? List.of() : profile.downloadUrls(), album, "", "",
        profile.authorSecUserId());
    return new ParsedWork(item, album ? profile : null, SystemClock.elapsedRealtime());
  }
}
