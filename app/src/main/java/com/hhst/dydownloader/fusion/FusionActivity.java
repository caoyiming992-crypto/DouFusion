package com.hhst.dydownloader.fusion;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.hhst.dydownloader.R;
import com.hhst.dydownloader.ResourceActivity;
import com.hhst.dydownloader.SettingsActivity;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.home.CreatorLibrary;
import com.hhst.dydownloader.home.HomeMedia;
import com.hhst.dydownloader.share.AuthorLinks;
import com.hhst.dydownloader.util.StoragePathUtils;
import com.squareup.picasso.Picasso;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class FusionActivity extends AppCompatActivity {
  public static final String AUTHORS = "authors";
  public static final String SETTINGS = "settings";
  private static final ExecutorService QUERIES = Executors.newSingleThreadExecutor();
  private LinearLayout body;
  private MaterialToolbar toolbar;
  private ScrollView scroll;
  private CreatorLibrary archive = CreatorLibrary.group(List.of());
  private boolean showingAuthor;

  @Override protected void onCreate(Bundle state) {
    super.onCreate(state);
    androidx.activity.EdgeToEdge.enable(this);
    var root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    toolbar = new MaterialToolbar(this);
    toolbar.setNavigationIcon(R.drawable.ic_back);
    toolbar.setNavigationContentDescription("返回");
    toolbar.setNavigationOnClickListener(v -> goBack());
    root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));
    scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    body = new LinearLayout(this);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(dp(20), dp(8), dp(20), dp(24));
    scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
    ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
      var edges = insets.getInsets(WindowInsetsCompat.Type.systemBars());
      v.setPadding(edges.left, edges.top, edges.right, edges.bottom);
      return insets;
    });
    setContentView(root);
    getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
      @Override public void handleOnBackPressed() { goBack(); }
    });
  }

  @Override protected void onResume() {
    super.onResume();
    if (AUTHORS.equals(getIntent().getStringExtra("page"))) {
      QUERIES.execute(() -> {
        CreatorLibrary saved = CreatorLibrary.group(AppDatabase.getDatabase(this).resourceDao().getByParentId(0));
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed()) return;
          archive = saved;
          if (!showingAuthor) showAuthors();
        });
      });
    } else {
      showSettings();
    }
  }

  private void goBack() {
    if (showingAuthor) showAuthors(); else finish();
  }

  public static String status(android.content.Context context) {
    try {
      PackageInfo installed = BridgeSettings.host(context);
      String version = installed.versionName + " (" + BridgeSettings.version(installed) + ")";
      if (!BridgeSettings.compatible(installed)) return "抖音 " + version + " · 当前版本或架构未启用";
      if (!BridgeSettings.enrolled(context, installed)) return "抖音 " + version + " · 接入未启用";
      var prefs = BridgeSettings.prefs(context);
      boolean observed = prefs.getLong("seen_code", -1) == BridgeSettings.version(installed)
          && prefs.getLong("seen_at", 0) > 0;
      return "抖音 " + version + (observed ? " · 曾收到模块响应" : " · 等待模块响应");
    } catch (PackageManager.NameNotFoundException missing) {
      return "未检测到抖音 · 模块接入未启用";
    }
  }

  private void showSettings() {
    reset("设置与兼容诊断");
    heading("抖音接入");
    paragraph(status(this));
    var prefs = BridgeSettings.prefs(this);
    if (prefs.getLong("seen_at", 0) > 0) {
      int probes = prefs.getInt("seen_hooks", 0);
      paragraph("最近响应 " + date(prefs.getLong("seen_at", 0))
          + "\n分享入口探测 " + ((probes & 1) != 0 ? "已注册" : "未注册")
          + " · 评论长按探测 " + ((probes & 2) != 0 ? "已注册" : "未注册"));
    }
    paragraph("固定适配目标为抖音 40.6.0（400601）及 41.6.0（410601，试验适配）ARM64。小米 14 Ultra 真机验收待完成。");
    button("授权当前安装的抖音", this::authorize);
    if (prefs.getLong("seen_at", 0) > 0 || enrolled()) {
      button("关闭抖音接入", () -> { BridgeSettings.disable(this); showSettings(); });
    }
    toggle("分享面板保存", "share", true);
    toggle("评论媒体长按保存", "comments", true);

    heading("下载");
    String timing = prefs.getString("last_download_timing", "");
    if (!timing.isEmpty()) paragraph("最近一项下载耗时\n" + timing);
    String lastError = prefs.getString("last_download_error", "");
    if (!lastError.isEmpty()) button(getString(R.string.dfp_failure_details), () ->
        new MaterialAlertDialogBuilder(this).setTitle(R.string.dfp_failure_details)
            .setMessage(lastError).setPositiveButton(android.R.string.ok, null).show());
    long serviceDenied = prefs.getLong("last_foreground_denied_at", 0);
    if (serviceDenied > 0) paragraph("上次系统限制即时后台启动 " + date(serviceDenied)
        + "。已交给系统下载任务继续调度。");
    int quality = Math.max(0, Math.min(2, prefs.getInt("quality", 0)));
    String[] qualities = {"最高可用画质", "中等画质", "省流量"};
    button("抖音视频画质  ·  " + qualities[quality],
        () -> choose("抖音视频画质", qualities, quality, index -> prefs.edit().putInt("quality", index).apply()));
    button("保存位置  ·  " + (BridgeSettings.gallery(this) ? "系统相册" : "下载目录"),
        () -> choose("保存位置", new String[]{"系统相册", "下载目录"},
            BridgeSettings.gallery(this) ? 0 : 1,
            index -> prefs.edit().putBoolean("gallery", index == 0).apply()));
    button("保存子目录  ·  " + BridgeSettings.folder(this), this::setFolder);
    String[] connections = {"1", "2", "3", "4", "5", "6"};
    button("图集并发数  ·  " + BridgeSettings.concurrency(this),
        () -> choose("图集并发数", connections, BridgeSettings.concurrency(this) - 1,
            index -> prefs.edit().putInt("concurrency", index + 1).apply()));
    button("实况照片  ·  " + (BridgeSettings.motionPhoto(this) ? "Motion Photo＋原始资源" : "原始资源"),
        () -> choose("实况照片格式", new String[]{"Motion Photo＋原始资源", "仅原始静态图和动态片段"},
            BridgeSettings.motionPhoto(this) ? 0 : 1,
            index -> prefs.edit().putBoolean("motion_photo", index == 0).apply()));
    paragraph("小米相册实况播放状态待真机验证。");
    toggle("下载进度和完成通知", "notifications", true);
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      button("授予系统通知权限", () -> requestPermissions(
          new String[]{Manifest.permission.POST_NOTIFICATIONS}, 410));
    }
    button("链接解析设置", () -> startActivity(new Intent(this, SettingsActivity.class)));
  }

  private boolean enrolled() {
    try {
      return BridgeSettings.enrolled(this, BridgeSettings.host(this));
    } catch (PackageManager.NameNotFoundException missing) {
      return false;
    }
  }

  private void authorize() {
    try {
      PackageInfo info = BridgeSettings.host(this);
      if (!BridgeSettings.compatible(info)) {
        Toast.makeText(this, "此模块仅对 ARM64 抖音 40.6.0（400601）及 41.6.0（410601，试验适配）启用", Toast.LENGTH_LONG).show();
        return;
      }
      String signer = BridgeSettings.signer(info);
      new MaterialAlertDialogBuilder(this).setTitle("授权抖音进程提交下载")
          .setMessage("请确认当前安装的是可信来源的抖音。\n版本 " + info.versionName
              + " (" + BridgeSettings.version(info) + ")\n签名 SHA-256\n" + signer)
          .setNegativeButton("取消", null)
          .setPositiveButton("授权", (dialog, which) -> {
            boolean ok = BridgeSettings.enable(this, signer);
            Toast.makeText(this, ok ? "已授权，请在 LSPosed 启用作用域后重新打开抖音"
                : "授权失败，版本或签名已改变", Toast.LENGTH_LONG).show();
            showSettings();
          }).show();
    } catch (PackageManager.NameNotFoundException missing) {
      Toast.makeText(this, "当前用户下未安装抖音", Toast.LENGTH_LONG).show();
    }
  }

  private void setFolder() {
    EditText input = new EditText(this);
    input.setSingleLine(true);
    input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
    input.setText(BridgeSettings.folder(this));
    new MaterialAlertDialogBuilder(this).setTitle("保存子目录")
        .setView(input).setNegativeButton("取消", null)
        .setPositiveButton("保存", (d, w) -> {
          String name = StoragePathUtils.sanitizeSegment(input.getText().toString().trim(), "DouFusion");
          if (name.isBlank() || name.equals(".") || name.equals("..")) name = "DouFusion";
          BridgeSettings.prefs(this).edit().putString("folder", name).apply();
          showSettings();
        }).show();
  }

  private void showAuthors() {
    showingAuthor = false;
    reset("博主管理");
    if (archive.creators().isEmpty() && archive.unknown().isEmpty()) paragraph("暂无已下载作品。");
    appendRows(archive.creators(), 0, creator -> {
      List<ResourceEntity> authorWorks = creator.works();
      ResourceEntity latest = authorWorks.get(0);
      String name = creator.nickname().isBlank() ? "昵称缺失" : creator.nickname();
      String details = authorWorks.size() + " 件已下载 · 最近 " + date(latest.createTime);
      authorRow(name, details, creator.avatar(), () -> showAuthor(name, authorWorks, true, 0));
    });
    if (!archive.unknown().isEmpty()) button("作者标识缺失  ·  " + archive.unknown().size() + " 件作品",
        () -> showAuthor("作者标识缺失", archive.unknown(), false, 0));
  }

  private void showAuthor(String name, List<ResourceEntity> list, boolean known, int filter) {
    showAuthor(name, list, known, filter, 0);
  }

  private void showAuthor(String name, List<ResourceEntity> list, boolean known, int filter, int sort) {
    showingAuthor = true;
    reset(name);
    ResourceEntity latest = list.get(0);
    long first = list.stream().mapToLong(item -> item.firstDownloadedAt).filter(t -> t > 0)
        .min().orElse(0L);
    paragraph(list.size() + " 件已下载\n首次下载 " + date(first) + "\n最近下载 " + date(latest.createTime));
    if (known) {
      String url = AuthorLinks.buildAuthorUrl(latest.platform, latest.authorSecUserId);
      if (!url.isBlank()) button("打开博主主页", () -> {
        try {
          startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException unavailable) {
          Toast.makeText(this, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        }
      });
    }
    String[] labels = {"全部媒体", "视频", "照片", "图集", "实况", "评论媒体"};
    String[] kinds = {"", "video", "image", "album", "live", "comment"};
    String[] orders = {"最近下载", "最早下载", "最近发布", "文件最大"};
    button(orders[sort], () -> new MaterialAlertDialogBuilder(this).setTitle("作品排序")
        .setSingleChoiceItems(orders, sort, (dialog, next) -> {
          dialog.dismiss();
          showAuthor(name, list, known, filter, next);
        }).setNegativeButton("取消", null).show());
    button(labels[filter], () -> new MaterialAlertDialogBuilder(this).setTitle("媒体分类")
        .setSingleChoiceItems(labels, filter, (dialog, next) -> {
          dialog.dismiss();
          showAuthor(name, list, known, next, sort);
        }).setNegativeButton("取消", null).show());
    var visible = new java.util.ArrayList<ResourceEntity>();
    for (ResourceEntity item : list) {
      if (filter == 0 || (filter == 5 ? item.toResourceItem().sourceKey().contains(":comment:")
          : HomeMedia.resolve(item.mediaKind, item.toResourceItem()).matches(kinds[filter]))) visible.add(item);
    }
    switch (sort) {
      case 1 -> visible.sort(java.util.Comparator.comparingLong(item -> item.createTime));
      case 2 -> visible.sort(java.util.Comparator.comparingLong((ResourceEntity item) -> item.publishedAt).reversed());
      case 3 -> visible.sort(java.util.Comparator.comparingLong((ResourceEntity item) -> item.sizeBytes).reversed());
    }
    if (visible.isEmpty()) paragraph("此分类暂无已下载作品。");
    appendRows(visible, 0, item -> {
      String title = item.text == null || item.text.isBlank() ? item.sourceKey : item.text;
      String extra = date(item.createTime)
          + (item.sizeBytes > 0 ? " · " + Formatter.formatFileSize(this, item.sizeBytes) : "")
          + (item.width > 0 && item.height > 0 ? " · " + item.width + "×" + item.height : "");
      if ("live".equals(item.mediaKind)) extra += " · 实况资源";
      String detail = extra;
      authorRow(title, detail, null, item.downloadPath, () -> startActivity(new Intent(this, ResourceActivity.class)
          .putExtra("source_url", title).putExtra(ResourceActivity.EXTRA_RESOURCE_ID, item.id)
          .putExtra(ResourceActivity.EXTRA_REFERRER, ResourceActivity.REFERRER_HOME)));
    });
  }

  private <T> void appendRows(List<T> items, int start, java.util.function.Consumer<T> row) {
    int end = Math.min(start + 40, items.size());
    for (int index = start; index < end; index++) row.accept(items.get(index));
    if (end < items.size()) {
      MaterialButton more = button("显示更多", () -> {});
      more.setOnClickListener(view -> {
        body.removeView(more);
        appendRows(items, end, row);
      });
    }
  }

  private void authorRow(String title, String subtitle, String avatar, Runnable action) {
    authorRow(title, subtitle, avatar, null, action);
  }

  private void authorRow(String title, String subtitle, String avatar, String local, Runnable action) {
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, dp(7), 0, dp(7));
    if (local != null || (avatar != null && BridgeRequest.isMediaUrl(avatar))) {
      ImageView picture = new ImageView(this);
      picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
      var photoParams = new LinearLayout.LayoutParams(dp(38), dp(38));
      photoParams.setMarginEnd(dp(12));
      row.addView(picture, photoParams);
      if (local != null) {
        com.hhst.dydownloader.util.MediaThumbnails.bind(picture, local, null, null);
      } else {
        Picasso.get().load(avatar).fit().centerCrop().into(picture);
      }
    }
    var labels = new LinearLayout(this);
    labels.setOrientation(LinearLayout.VERTICAL);
    row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
    labels.addView(text(title == null ? "作品信息缺失" : title, 16));
    labels.addView(text(subtitle, 13));
    var view = new MaterialButton(this, null,
        com.google.android.material.R.attr.materialButtonOutlinedStyle);
    view.setText("打开");
    view.setOnClickListener(v -> action.run());
    row.addView(view, new LinearLayout.LayoutParams(-2, -2));
    body.addView(row, new LinearLayout.LayoutParams(-1, -2));
  }

  private void choose(String title, String[] values, int current, java.util.function.IntConsumer save) {
    new MaterialAlertDialogBuilder(this).setTitle(title).setSingleChoiceItems(values, current, (d, w) -> {
      save.accept(w);
      d.dismiss();
      showSettings();
    }).setNegativeButton("取消", null).show();
  }

  private void toggle(String label, String key, boolean fallback) {
    MaterialSwitch control = new MaterialSwitch(this);
    control.setText(label);
    var prefs = BridgeSettings.prefs(this);
    control.setChecked(prefs.getBoolean(key, fallback));
    control.setMinHeight(dp(48));
    control.setOnCheckedChangeListener((b, value) -> prefs.edit().putBoolean(key, value).apply());
    body.addView(control, new LinearLayout.LayoutParams(-1, -2));
  }

  private void reset(String title) {
    body.removeAllViews();
    toolbar.setTitle(title);
    scroll.scrollTo(0, 0);
  }

  private void heading(String label) {
    TextView view = text(label, 20);
    view.setPadding(0, dp(12), 0, dp(8));
    body.addView(view);
  }

  private void paragraph(String value) {
    TextView view = text(value, 14);
    view.setPadding(0, dp(2), 0, dp(8));
    body.addView(view);
  }

  private TextView text(String value, float size) {
    TextView view = new TextView(this);
    view.setText(value);
    view.setTextSize(size);
    return view;
  }

  private MaterialButton button(String label, Runnable action) {
    MaterialButton button = new MaterialButton(this, null,
        com.google.android.material.R.attr.materialButtonOutlinedStyle);
    button.setText(label);
    button.setOnClickListener(v -> action.run());
    body.addView(button, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, -2));
    return button;
  }

  private int dp(int value) {
    return Math.round(getResources().getDisplayMetrics().density * value);
  }

  private static String date(long millis) {
    return millis <= 0 ? "未知" : DateFormat.getDateTimeInstance(
        DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(millis));
  }
}
