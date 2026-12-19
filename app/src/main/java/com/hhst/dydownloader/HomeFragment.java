package com.hhst.dydownloader;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.view.WindowCompat;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.hhst.dydownloader.adapter.CardAdapter;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.fusion.FusionActivity;
import android.text.format.Formatter;
import com.hhst.dydownloader.db.ResourceDao;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.home.HomeCard;
import com.hhst.dydownloader.home.HomeCardList;
import com.hhst.dydownloader.manager.DownloadPermission;
import com.hhst.dydownloader.manager.DownloadQueue;
import com.hhst.dydownloader.manager.DownloadTask;
import com.hhst.dydownloader.manager.SourceKeyUtils;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import com.hhst.dydownloader.share.AuthorLinks;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class HomeFragment extends Fragment
    implements CardAdapter.OnCardClickListener, DownloadQueue.Listener {
  private static final String STATE_SEARCH_TEXT = "state_search_text";
  private static final String STATE_SEARCH_MODE = "state_search_mode";
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private final DownloadPermission downloadPermission = new DownloadPermission(this);
  private final AtomicBoolean destroyed = new AtomicBoolean(false);
  private final List<ResourceItem> fullList = new ArrayList<>();
  private final Map<String, HomeCard> queueCards = new HashMap<>();
  private CardAdapter adapter;
  private MaterialToolbar toolbar;
  private View searchContainer;
  private TextInputEditText searchInput;
  private View searchCloseButton;
  private View homeEmptyView;
  private TextView fusionStatus;
  private TextView fusionTotals;
  private final Map<String, String> savedKinds = new HashMap<>();
  private final Map<String, Long> publishedTimes = new HashMap<>();
  private final Map<String, Long> storedBytes = new HashMap<>();
  private int downloadedDays;
  private int publishedDays;
  private long minimumBytes;
  private List<HomeCard> preparedHistory = List.of();
  private String preparedQuery = "";
  private CardType preparedFilter;
  private int preparedSort = -1;
  private String mediaFilter = "";
  private String stateFilter = "";
  private TextView homeEmptyTitle;
  private TextView homeEmptySubtitle;
  private String searchText = "";
  private CardType filterType = null;
  private int sortType = 0;
  private boolean searchMode;
  private AppDatabase database;
  private ResourceDao resourceDao;
  private ExecutorService dbExecutor;
  private int dataLoadGeneration = 0;
  private boolean consolidated;

  @Nullable
  @Override
  public View onCreateView(
      @NonNull LayoutInflater inflater,
      @Nullable ViewGroup container,
      @Nullable Bundle savedInstanceState) {
    return inflater.inflate(R.layout.fragment_home, container, false);
  }

  @Override
  public void onCreate(@Nullable Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    dbExecutor =
        Executors.newSingleThreadExecutor(
            r -> {
              Thread t = new Thread(r, "dy-home-db");
              t.setDaemon(true);
              return t;
            });
    if (savedInstanceState != null) {
      searchText = savedInstanceState.getString(STATE_SEARCH_TEXT, "");
      searchMode = savedInstanceState.getBoolean(STATE_SEARCH_MODE, false);
    }
  }

  @Override
  public void onSaveInstanceState(@NonNull Bundle outState) {
    super.onSaveInstanceState(outState);
    outState.putString(STATE_SEARCH_TEXT, searchText);
    outState.putBoolean(STATE_SEARCH_MODE, searchMode);
  }

  @Override
  public void onDestroyView() {
    dataLoadGeneration++;
    adapter = null;
    toolbar = null;
    searchContainer = null;
    searchInput = null;
    searchCloseButton = null;
    homeEmptyView = null;
    fusionStatus = null;
    fusionTotals = null;
    homeEmptyTitle = null;
    homeEmptySubtitle = null;
    super.onDestroyView();
  }

  @Override
  public void onDestroy() {
    destroyed.set(true);
    if (dbExecutor != null) {
      dbExecutor.shutdownNow();
      dbExecutor = null;
    }
    super.onDestroy();
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
    super.onViewCreated(view, savedInstanceState);

    database = AppDatabase.getDatabase(requireContext());
    resourceDao = database.resourceDao();
    sortType = AppPrefs.getHomeSort(requireContext());
    filterType = AppPrefs.getHomeFilter(requireContext());

    toolbar = view.findViewById(R.id.toolbar);
    searchContainer = view.findViewById(R.id.searchContainer);
    searchInput = view.findViewById(R.id.searchInput);
    searchCloseButton = view.findViewById(R.id.searchCloseButton);
    homeEmptyView = view.findViewById(R.id.homeEmptyView);
    fusionStatus = view.findViewById(R.id.fusionStatus);
    fusionTotals = view.findViewById(R.id.fusionTotals);
    view.findViewById(R.id.fusionAuthors).setOnClickListener(v ->
        startActivity(new Intent(requireContext(), FusionActivity.class).putExtra("page", FusionActivity.AUTHORS)));
    homeEmptyTitle = view.findViewById(R.id.homeEmptyTitle);
    homeEmptySubtitle = view.findViewById(R.id.homeEmptySubtitle);

    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
        toolbar,
        (v, insets) -> {
          var systemBars =
              insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars());
          int searchBottomSafe = searchMode ? dpToPx(8) : 0;
          v.setPadding(v.getPaddingLeft(), systemBars.top, v.getPaddingRight(), searchBottomSafe);
          if (searchContainer != null
              && searchContainer.getLayoutParams() instanceof ViewGroup.MarginLayoutParams params) {
            params.topMargin = systemBars.top + dpToPx(8);
            searchContainer.setLayoutParams(params);
          }
          return insets;
        });

    setupToolbar();
    setupSearchUi();

    RecyclerView recyclerView = view.findViewById(R.id.recyclerView);
    recyclerView.setLayoutManager(new GridLayoutManager(getContext(), 2));
    adapter = new CardAdapter(this);
    adapter.setProgressColor(
        MaterialColors.getColor(toolbar, androidx.appcompat.R.attr.colorPrimary));
    recyclerView.setAdapter(adapter);

    OnBackPressedCallback backPressedCallback =
        new OnBackPressedCallback(true) {
          @Override
          public void handleOnBackPressed() {
            if (searchMode) {
              exitSearchMode();
              return;
            }
            if (adapter != null && adapter.isSelectionMode()) {
              exitSelectionMode();
              return;
            }
            if (getActivity() instanceof MainActivity mainActivity) {
              mainActivity.handleRootBackPressed();
            }
          }
        };
    requireActivity()
        .getOnBackPressedDispatcher()
        .addCallback(getViewLifecycleOwner(), backPressedCallback);

    updateDisplayList();
  }

  @Override
  public void onResume() {
    super.onResume();
    if (fusionStatus != null) fusionStatus.setText(FusionActivity.status(requireContext()));
    loadFromDbAsync(true);
  }

  @Override
  public void onStart() {
    super.onStart();
    DownloadQueue.addListener(this);
  }

  @Override
  public void onStop() {
    DownloadQueue.removeListener(this);
    super.onStop();
  }

  @Override
  public void onQueueChanged(List<DownloadTask> tasks) {
    Map<String, HomeCard> nextQueueCards = new HashMap<>();
    boolean completedNow = false;
    for (DownloadTask task : tasks) {
      if (task.getStatus() == DownloadTask.Status.COMPLETED) {
        HomeCard previous = queueCards.get(task.getResourceKey());
        if (previous != null) {
          // Keep the card visible until the saved resource has been loaded from the database.
          nextQueueCards.put(task.getResourceKey(), HomeCard.fromTask(task));
          completedNow |= previous.state() != HomeCard.State.DONE;
        }
        continue;
      }
      HomeCard card = HomeCard.fromTask(task);
      nextQueueCards.put(card.key(), card);
    }
    queueCards.clear();
    queueCards.putAll(nextQueueCards);
    if (!destroyed.get()) {
      updateDisplayList();
      if (completedNow) {
        loadFromDbAsync(false);
      }
    }
  }

  private void loadFromDbAsync(boolean refreshOnly) {
    ExecutorService exec = dbExecutor;
    if (resourceDao == null || exec == null) {
      return;
    }
    int generation = ++dataLoadGeneration;
    exec.execute(
        () -> {
          if (!consolidated) {
            database.runInTransaction(() -> ResourceActions.consolidateTopLevelResources(resourceDao));
            consolidated = true;
          }
          List<ResourceEntity> roots = resourceDao.getByParentId(0);
          restoreMissingAuthors(roots);
          List<ResourceItem> items =
              roots.stream()
                  .map(ResourceEntity::toResourceItem)
                  .collect(Collectors.toList());
          mainHandler.post(
              () -> {
                if (destroyed.get() || generation != dataLoadGeneration || !isAdded()) {
                  return;
                }
                savedKinds.clear();
                publishedTimes.clear();
                storedBytes.clear();
                java.util.Set<String> authors = new java.util.HashSet<>();
                int downloads = 0;
                long bytes = 0L;
                for (int i = 0; i < roots.size(); i++) {
                  ResourceEntity root = roots.get(i);
                  String key = items.get(i).key();
                  if (root.mediaKind != null) savedKinds.put(key, root.mediaKind);
                  if (root.publishedAt > 0) publishedTimes.put(key, root.publishedAt);
                  if (root.sizeBytes > 0) storedBytes.put(key, root.sizeBytes);
                  if (root.downloadPath == null || root.downloadPath.isBlank()) continue;
                  downloads++;
                  bytes += root.sizeBytes;
                  String creatorKey = com.hhst.dydownloader.home.CreatorLibrary.key(root);
                  if (!creatorKey.isEmpty()) authors.add(creatorKey);
                }
                if (fusionTotals != null) fusionTotals.setText(getString(R.string.fusion_totals,
                    downloads, authors.size(), Formatter.formatFileSize(requireContext(), bytes)));
                fullList.clear();
                fullList.addAll(items);
                preparedSort = -1;
                // The database copy now replaces any temporary completed queue cards.
                queueCards.values().removeIf(card -> card.state() == HomeCard.State.DONE);
                updateDisplayList();
                if (refreshOnly && adapter != null && adapter.isSelectionMode()) {
                  exitSelectionMode();
                }
              });
        });
  }

  private void restoreMissingAuthors(List<ResourceEntity> roots) {
    Map<String, String> authorsByResource = new HashMap<>();
    for (DownloadTask task : DownloadQueue.getTasks()) {
      if (task.getStatus() != DownloadTask.Status.COMPLETED) continue;
      ResourceItem item = task.getResourceItem();
      if (item == null || item.authorNickname().isBlank()) continue;
      String baseKey = SourceKeyUtils.baseOf(task.getResourceKey());
      if (!baseKey.isBlank()) authorsByResource.putIfAbsent(baseKey, item.authorNickname());
    }
    for (ResourceEntity root : roots) {
      if (root == null || (root.authorNickname != null && !root.authorNickname.isBlank())) continue;
      String rawBase = SourceKeyUtils.rawSourceKey(SourceKeyUtils.baseOf(root.sourceKey));
      if (rawBase.isBlank()) continue;
      String author = authorsByResource.get(root.platform.name() + ":" + rawBase);
      if (author == null || author.isBlank()) continue;
      root.authorNickname = author;
      resourceDao.update(root);
    }
  }

  private void setupToolbar() {
    toolbar.setNavigationIcon(R.drawable.ic_settings);
    toolbar.setNavigationOnClickListener(
        v -> startActivity(new Intent(requireContext(), FusionActivity.class).putExtra("page", FusionActivity.SETTINGS)));
    toolbar.setTitle(R.string.fusion_downloads);
    toolbar.getMenu().clear();
    toolbar.inflateMenu(R.menu.toolbar_menu);
    toolbar.setOnMenuItemClickListener(
        item -> {
          int id = item.getItemId();
          if (id == R.id.action_search) {
            enterSearchMode();
            return true;
          }
          if (id == R.id.action_filter) {
            showFilterMenu();
            return true;
          }
          if (id == R.id.action_sort) {
            showSortMenu();
            return true;
          }
          if (id == R.id.action_delete) {
            enterSelectionMode();
            return true;
          }
          return false;
        });
    tintMenuIcons();
  }

  private void setupSearchUi() {
    if (searchInput != null) {
      searchInput.setText(searchText);
      searchInput.addTextChangedListener(
          new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
              searchText = s == null ? "" : s.toString().trim();
              updateDisplayList();
            }

            @Override
            public void afterTextChanged(Editable s) {}
          });
    }
    if (searchCloseButton != null) {
      searchCloseButton.setOnClickListener(
          v -> {
            if (getCurrentSearchQuery().isEmpty()) {
              exitSearchMode();
              return;
            }
            if (searchInput != null) {
              searchInput.setText("");
            } else {
              searchText = "";
              updateDisplayList();
            }
          });
    }
    if (searchMode) {
      enterSearchMode();
    } else {
      exitSearchMode();
    }
  }

  private void enterSelectionMode() {
    adapter.setSelectionMode(true);
    toolbar.setNavigationIcon(R.drawable.ic_close);
    toolbar.setNavigationOnClickListener(v -> exitSelectionMode());
    toolbar.setTitle(getString(R.string.home_selected_count, 0));
    toolbar.getMenu().clear();
    toolbar.getMenu().add(0, R.id.action_share, 0, R.string.action_share)
        .setOnMenuItemClickListener(item -> { shareSelection(); return true; });
    if (getActivity() instanceof MainActivity main) {
      main.setFabConfig(R.drawable.ic_delete, v -> confirmDelete());
    }
    tintMenuIcons();
  }

  private void exitSelectionMode() {
    adapter.setSelectionMode(false);
    setupToolbar();
    if (getActivity() instanceof MainActivity main) {
      main.setFabConfig(R.drawable.ic_download, null);
    }
  }

  private void enterSearchMode() {
    searchMode = true;
    toolbar.setVisibility(View.INVISIBLE);
    androidx.core.view.ViewCompat.requestApplyInsets(toolbar);
    if (searchContainer != null) {
      searchContainer.setVisibility(View.VISIBLE);
    }
    if (searchInput != null) {
      searchInput.setText(searchText);
      requestSearchInputFocus();
    }
  }

  private void exitSearchMode() {
    searchMode = false;
    updateDisplayList();
    clearSearchInputFocus();
    toolbar.setVisibility(View.VISIBLE);
    androidx.core.view.ViewCompat.requestApplyInsets(toolbar);
    if (searchContainer != null) {
      searchContainer.setVisibility(View.GONE);
    }
  }

  @Override
  public void onSelectionChanged(int count) {
    if (adapter != null && adapter.isSelectionMode() && toolbar != null) {
      toolbar.setTitle(getString(R.string.home_selected_count, count));
    }
  }

  private void confirmDelete() {
    var selected = new ArrayList<>(adapter.getSelectedCards());
    if (selected.isEmpty()) {
      exitSelectionMode();
      return;
    }
    confirmDeleteCards(selected, true);
  }

  private void shareSelection() {
    List<HomeCard> selected = adapter.getSelectedCards();
    dbExecutor.execute(() -> {
      var references = new java.util.LinkedHashSet<String>();
      for (HomeCard card : selected) {
        references.addAll(ResourceActions.resolveLocalMedia(resourceDao, card.item()).references());
      }
      mainHandler.post(() -> {
        if (!destroyed.get() && isAdded()) ResourceActions.share(requireContext(),
            new ResourceActions.LocalMedia(getString(R.string.fusion_downloads), null, List.copyOf(references)));
      });
    });
  }

  private void confirmDeleteCards(List<HomeCard> selected, boolean batch) {
    ExecutorService exec = dbExecutor;
    if (exec == null) {
      return;
    }
    exec.execute(
        () -> {
          boolean hasLocalFiles =
              selected.stream()
                  .filter(card -> card.taskKey() == null)
                  .map(card -> ResourceActions.resolveLocalMedia(resourceDao, card.item()))
                  .anyMatch(ResourceActions.LocalMedia::canShare);
          mainHandler.post(
              () -> {
                if (destroyed.get() || !isAdded()) {
                  return;
                }
                showDeleteDialog(
                    batch
                        ? R.string.dialog_batch_delete_title
                        : R.string.dialog_delete_single_message,
                    batch
                        ? getResources()
                            .getQuantityString(
                                R.plurals.dialog_batch_delete_message,
                                selected.size(),
                                selected.size())
                        : null,
                    hasLocalFiles,
                    deleteLocalFiles -> deleteItemsAsync(selected, deleteLocalFiles, batch));
              });
        });
  }

  private void deleteItemsAsync(
      List<HomeCard> cards, boolean deleteLocalFiles, boolean exitSelection) {
    ExecutorService exec = dbExecutor;
    if (exec == null) {
      return;
    }
    List<HomeCard> snapshot = new ArrayList<>(cards);
    exec.execute(
        () -> {
          var saved = snapshot.stream().filter(card -> card.taskKey() == null).toList();
          var targets = ResourceActions.deletionTargets(resourceDao,
              saved.stream().map(card -> card.item().id()).toList(),
              saved.stream().map(card -> ResourceActions.deletionRevision(
                  card.item().createTime(), card.item().downloadPath())).toList());
          boolean success = targets.size() == saved.size();
          for (int i = 0; success && i < saved.size(); i++) {
            success = saved.get(i).sameSelectionAs(HomeCard.done(targets.get(i).toResourceItem()));
          }
          // A queue card only authorizes an action on that exact attempt, never on saved files.
          for (HomeCard card : snapshot) {
            if (success && card.taskKey() != null) success = changeTask(card, false);
          }
          if (success) {
            for (var target : targets) {
              success &= ResourceActions.deleteResourceEntity(resourceDao, target, deleteLocalFiles);
            }
          }
          if (!success) mainHandler.post(() -> {
            if (isAdded()) android.widget.Toast.makeText(requireContext(), "记录已变更或文件删除失败，请刷新后检查相册权限和保留原件。", android.widget.Toast.LENGTH_LONG).show();
          });
          mainHandler.post(
              () -> {
                if (destroyed.get() || !isAdded()) {
                  return;
                }
                loadFromDbAsync(true);
                if (exitSelection) {
                  exitSelectionMode();
                }
              });
        });
  }

  private static boolean changeTask(HomeCard card, boolean retry) {
    return card.taskKey() != null && card.state() != HomeCard.State.DONE
        && DownloadQueue.applyLibraryAction(card.taskKey(), card.queuedAt(),
            card.state().name(), card.retries(), retry);
  }

  private void submitTaskAction(HomeCard card, boolean retry) {
    var executor = dbExecutor;
    if (executor == null) return;
    executor.execute(() -> {
      try {
        if (!changeTask(card, retry)) mainHandler.post(() -> {
          if (isAdded()) Toast.makeText(requireContext(), "下载记录已变更，请刷新。", Toast.LENGTH_SHORT).show();
        });
      } catch (DownloadQueue.ScheduleUnavailable denied) {
        mainHandler.post(() -> {
          if (isAdded()) Toast.makeText(requireContext(), "系统拒绝调度，请检查后台权限。", Toast.LENGTH_LONG).show();
        });
      }
    });
  }

  @Override
  public void onCardRetryClick(HomeCard card) {
    downloadPermission.runWhenGranted(() -> submitTaskAction(card, true));
  }

  @Override
  public void onCardDeleteClick(HomeCard card) {
    confirmDeleteCards(List.of(card), false);
  }

  private void updateDisplayList() {
    String activeQuery =
        searchMode
            ? getCurrentSearchQuery()
            : (searchText == null ? "" : searchText.trim());
    if (preparedSort != sortType || preparedFilter != filterType || !preparedQuery.equals(activeQuery)) {
      Comparator<ResourceItem> comparator = switch (sortType) {
        case 1 -> Comparator.comparing(ResourceItem::createTime);
        case 2 -> Comparator.comparing(ResourceItem::text);
        case 3 -> Comparator.comparing(ResourceItem::text).reversed();
        case 4 -> Comparator.comparingLong((ResourceItem entry) ->
            publishedTimes.getOrDefault(entry.key(), 0L)).reversed();
        case 5 -> Comparator.comparingLong((ResourceItem entry) ->
            storedBytes.getOrDefault(entry.key(), 0L)).reversed();
        case 6 -> Comparator.comparing(ResourceItem::authorNickname, String.CASE_INSENSITIVE_ORDER);
        default -> Comparator.comparing(ResourceItem::createTime).reversed();
      };
      preparedHistory = HomeCardList.prepare(fullList, savedKinds, activeQuery, filterType, comparator);
      preparedQuery = activeQuery;
      preparedFilter = filterType;
      preparedSort = sortType;
    }
    List<HomeCard> display = HomeCardList.merge(preparedHistory, queueCards.values(), activeQuery, filterType);
    boolean filteredByMetadata = downloadedDays > 0 || publishedDays > 0 || minimumBytes > 0;
    if (!mediaFilter.isEmpty() || !stateFilter.isEmpty() || filteredByMetadata) {
      long now = System.currentTimeMillis();
      display.removeIf(card -> !matchesFusionFilter(card, now));
    }
    if (adapter != null) {
      adapter.submitList(display);
    }
    if (homeEmptyView != null && homeEmptyTitle != null && homeEmptySubtitle != null) {
      boolean empty = display.isEmpty();
      homeEmptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
      if (empty) {
        boolean filtered = !activeQuery.isEmpty() || filterType != null
            || !mediaFilter.isEmpty() || !stateFilter.isEmpty() || filteredByMetadata;
        homeEmptyTitle.setText(
            filtered ? R.string.home_empty_filter_title : R.string.home_empty_title);
        homeEmptySubtitle.setVisibility(filtered ? View.GONE : View.VISIBLE);
      }
    }
  }

  private void showSortMenu() {
    View anchor = toolbar.findViewById(R.id.action_sort);
    PopupMenu popupMenu = new PopupMenu(requireContext(), anchor != null ? anchor : toolbar);
    popupMenu.getMenu().add(0, 100, 0, R.string.sort_newest);
    popupMenu.getMenu().add(0, 101, 1, R.string.sort_oldest);
    popupMenu.getMenu().add(0, 102, 2, R.string.sort_name_asc);
    popupMenu.getMenu().add(0, 103, 3, R.string.sort_name_desc);
    popupMenu.getMenu().add(0, 104, 4, R.string.dfp_sort_published);
    popupMenu.getMenu().add(0, 105, 5, R.string.dfp_sort_size);
    popupMenu.getMenu().add(0, 106, 6, R.string.dfp_sort_creator);
    popupMenu.setOnMenuItemClickListener(
        item -> {
          sortType = item.getItemId() - 100;
          AppPrefs.setHomeSort(requireContext(), sortType);
          updateDisplayList();
          return true;
        });
    popupMenu.show();
  }

  private boolean matchesFusionFilter(HomeCard card, long now) {
    boolean statusMatches = switch (stateFilter) {
      case "working" -> card.state() == HomeCard.State.QUEUED
          || card.state() == HomeCard.State.DOWNLOADING;
      case "done" -> card.state() == HomeCard.State.DONE;
      case "failed" -> card.state() == HomeCard.State.FAILED;
      default -> true;
    };
    ResourceItem item = card.item();
    boolean mediaMatches = "comment".equals(mediaFilter)
        ? item.sourceKey().contains(":comment:") : card.media().matches(mediaFilter);
    return statusMatches && mediaMatches
        && (downloadedDays == 0 || (card.state() == HomeCard.State.DONE
            && item.createTime() >= now - downloadedDays * 86_400_000L))
        && (publishedDays == 0 || publishedTimes.getOrDefault(item.key(), 0L)
            >= now - publishedDays * 86_400_000L)
        && (minimumBytes == 0 || storedBytes.getOrDefault(item.key(), 0L) >= minimumBytes);
  }

  private void showFilterMenu() {
    View anchor = toolbar.findViewById(R.id.action_filter);
    PopupMenu popup = new PopupMenu(requireContext(), anchor != null ? anchor : toolbar);
    var states = popup.getMenu().addSubMenu(R.string.fusion_status);
    states.add(1, 0, 0, R.string.filter_all);
    states.add(1, 1, 1, R.string.fusion_running);
    states.add(1, 2, 2, R.string.fusion_done);
    states.add(1, 3, 3, R.string.fusion_failed);
    var media = popup.getMenu().addSubMenu(R.string.fusion_media);
    media.add(2, 10, 0, R.string.filter_all);
    media.add(2, 11, 1, R.string.fusion_video);
    media.add(2, 12, 2, R.string.fusion_image);
    media.add(2, 13, 3, R.string.filter_album);
    media.add(2, 14, 4, R.string.fusion_live);
    media.add(2, 15, 5, R.string.filter_collection);
    media.add(2, 16, 6, R.string.dfp_filter_comments);
    var downloaded = popup.getMenu().addSubMenu(R.string.dfp_filter_downloaded_time);
    var published = popup.getMenu().addSubMenu(R.string.dfp_filter_published_time);
    var size = popup.getMenu().addSubMenu(R.string.dfp_filter_size);
    downloaded.add(3, 20, 0, R.string.filter_all);
    downloaded.add(3, 21, 1, R.string.dfp_last_week);
    downloaded.add(3, 22, 2, R.string.dfp_last_month);
    published.add(4, 30, 0, R.string.filter_all);
    published.add(4, 31, 1, R.string.dfp_last_week);
    published.add(4, 32, 2, R.string.dfp_last_month);
    size.add(5, 40, 0, R.string.filter_all);
    size.add(5, 41, 1, R.string.dfp_at_least_10mb);
    size.add(5, 42, 2, R.string.dfp_at_least_100mb);
    popup.setOnMenuItemClickListener(item -> {
      if (item.getGroupId() == 1) {
        stateFilter = new String[]{"", "working", "done", "failed"}[item.getItemId()];
      } else if (item.getGroupId() == 2) {
        mediaFilter = new String[]{"", "video", "image", "album", "live", "collection", "comment"}[item.getItemId() - 10];
        filterType = null;
        AppPrefs.setHomeFilter(requireContext(), null);
      } else if (item.getGroupId() == 3) {
        downloadedDays = new int[]{0, 7, 30}[item.getItemId() - 20];
      } else if (item.getGroupId() == 4) {
        publishedDays = new int[]{0, 7, 30}[item.getItemId() - 30];
      } else if (item.getGroupId() == 5) {
        minimumBytes = new long[]{0, 10_485_760L, 104_857_600L}[item.getItemId() - 40];
      }
      updateDisplayList();
      return true;
    });
    popup.show();
  }

  private void tintMenuIcons() {
    int color = MaterialColors.getColor(toolbar, com.google.android.material.R.attr.colorOnSurface);
    for (int i = 0; i < toolbar.getMenu().size(); i++) {
      MenuItem menuItem = toolbar.getMenu().getItem(i);
      if (menuItem.getIcon() != null) {
        menuItem.getIcon().setTint(color);
      }
    }
  }

  private int dpToPx(int dp) {
    return (int)
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics());
  }

  private String getCurrentSearchQuery() {
    if (searchInput == null || searchInput.getText() == null) {
      return searchText == null ? "" : searchText.trim();
    }
    return searchInput.getText().toString().trim();
  }

  private void requestSearchInputFocus() {
    if (searchInput == null) {
      return;
    }
    searchInput.requestFocus();
    searchInput.post(
        () -> {
          var controller =
              WindowCompat.getInsetsController(requireActivity().getWindow(), searchInput);
          controller.show(androidx.core.view.WindowInsetsCompat.Type.ime());
        });
  }

  private void clearSearchInputFocus() {
    if (searchInput == null) {
      return;
    }
    searchInput.clearFocus();
    var controller = WindowCompat.getInsetsController(requireActivity().getWindow(), searchInput);
    controller.hide(androidx.core.view.WindowInsetsCompat.Type.ime());
  }

  @Override
  public void onCardClick(HomeCard card) {
    if (searchMode) {
      exitSearchMode();
    }
    if (card.state() == HomeCard.State.FAILED) {
      showDownloadError(card);
      return;
    }
    if (card.state() == HomeCard.State.QUEUED
        || card.state() == HomeCard.State.DOWNLOADING) {
      return;
    }
    if (queueCards.containsKey(card.key())) {
      return;
    }
    ResourceItem item = card.item();
    if (item.id() == null || item.id() <= 0) {
      Toast.makeText(getContext(), R.string.contents_nonexistent, Toast.LENGTH_SHORT).show();
      return;
    }
    ExecutorService exec = dbExecutor;
    if (exec == null) {
      return;
    }
    long parentId = item.id();
    exec.execute(
        () -> {
          List<ResourceItem> children =
              resourceDao.getByParentId(parentId).stream()
                  .map(ResourceEntity::toResourceItem)
                  .collect(Collectors.toList());
          mainHandler.post(
              () -> {
                if (destroyed.get() || !isAdded()) {
                  return;
                }
                if (children.isEmpty()) {
                  if (PreviewActivity.canPreview(item)) {
                    PreviewActivity.launch(requireContext(), item, List.of(item));
                    return;
                  }
                  Toast.makeText(getContext(), R.string.contents_nonexistent, Toast.LENGTH_SHORT)
                      .show();
                  return;
                }
                if (item.type() != CardType.COLLECTION
                    && children.size() == 1
                    && PreviewActivity.canPreview(children.get(0))) {
                  PreviewActivity.launch(requireContext(), children.get(0), children);
                  return;
                }
                startActivity(
                    new Intent(requireContext(), ResourceActivity.class)
                        .putExtra("source_url", item.text())
                        .putExtra(ResourceActivity.EXTRA_RESOURCE_ID, item.id())
                        .putExtra(ResourceActivity.EXTRA_REFERRER, ResourceActivity.REFERRER_HOME));
              });
        });
  }

  private void showDownloadError(HomeCard card) {
    String detail = card.error() == null || card.error().isBlank()
        ? getString(R.string.download_status_failed_short) : card.error();
    var dialog = new MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.dfp_failure_details)
        .setMessage(detail)
        .setNeutralButton(R.string.dfp_copy_error, (d, which) -> {
          var clipboard = requireContext().getSystemService(android.content.ClipboardManager.class);
          clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
              getString(R.string.dfp_failure_details), detail));
        })
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.dfp_retry_download, (d, which) -> onCardRetryClick(card))
        .show();
    android.widget.TextView message = dialog.findViewById(android.R.id.message);
    if (message != null) message.setTextIsSelectable(true);
  }

  @Override
  public void onCardMoreClick(HomeCard card, View anchorView) {
    ExecutorService exec = dbExecutor;
    if (exec == null) {
      return;
    }
    exec.execute(
        () -> {
          ResourceActions.LocalMedia media =
              ResourceActions.resolveLocalMedia(resourceDao, card.item());
          mainHandler.post(
              () -> {
                if (destroyed.get() || !isAdded()) {
                  return;
                }
                PopupMenu popupMenu = new PopupMenu(requireContext(), anchorView);
                popupMenu.inflate(R.menu.item_more_actions);
                if (card.state() == HomeCard.State.FAILED) {
                  popupMenu.getMenu().add(R.string.dfp_failure_details).setOnMenuItemClickListener(item -> {
                    showDownloadError(card);
                    return true;
                  });
                }
                if (card.state() == HomeCard.State.DONE && media.target() != null) {
                  popupMenu.getMenu().add("媒体详情").setOnMenuItemClickListener(item -> {
                    showMediaDetails(media);
                    return true;
                  });
                }
                if (card.state() != HomeCard.State.DONE) {
                  popupMenu.getMenu().findItem(R.id.action_open_with).setEnabled(false);
                  popupMenu.getMenu().findItem(R.id.action_share).setEnabled(false);
                  if (card.state() == HomeCard.State.QUEUED || card.state() == HomeCard.State.DOWNLOADING) {
                    popupMenu.getMenu().add("取消下载").setOnMenuItemClickListener(item -> {
                      submitTaskAction(card, false);
                      return true;
                    });
                  }
                } else {
                  boolean canOpenDirectory = ResourceActions.hasDownloadDirectory(card.item());
                  popupMenu
                      .getMenu()
                      .findItem(R.id.action_open_with)
                      .setEnabled(media.canOpenWith() || canOpenDirectory);
                  popupMenu.getMenu().findItem(R.id.action_share).setEnabled(media.canShare());
                }
                boolean hasAuthorEntry =
                    !AuthorLinks.buildAuthorUrl(
                            card.item().platform(), card.item().authorSecUserId())
                        .isBlank();
                MenuItem authorMenuItem = popupMenu.getMenu().findItem(R.id.action_view_author);
                if (authorMenuItem != null) {
                  authorMenuItem.setVisible(hasAuthorEntry);
                  authorMenuItem.setEnabled(hasAuthorEntry);
                }
                popupMenu.setOnMenuItemClickListener(
                    menuItem -> {
                      int id = menuItem.getItemId();
                      if (id == R.id.action_open_with) {
                        return media.canOpenWith()
                            ? ResourceActions.openWith(requireContext(), media)
                            : ResourceActions.openDownloadDirectory(requireContext(), card.item());
                      }
                      if (id == R.id.action_share) {
                        return ResourceActions.share(requireContext(), media);
                      }
                      if (id == R.id.action_view_author) {
                        openAuthorHomepage(card.item());
                        return true;
                      }
                      if (id == R.id.action_delete_item) {
                        onCardDeleteClick(card);
                        return true;
                      }
                      return false;
                    });
                popupMenu.show();
              });
        });
  }

  private void showMediaDetails(ResourceActions.LocalMedia media) {
    ResourceEntity entry = media.target();
    var context = requireContext();
    dbExecutor.execute(() -> {
      var formats = new java.util.LinkedHashSet<String>();
      for (String reference : media.references()) {
        formats.add(com.hhst.dydownloader.util.StorageReferenceUtils.resolveMimeType(context, reference));
      }
      var dates = java.text.DateFormat.getDateTimeInstance();
      String details = "作品发布  " + (entry.publishedAt > 0
          ? dates.format(new java.util.Date(entry.publishedAt)) : "时间缺失")
          + "\n最近下载  " + dates.format(new java.util.Date(entry.createTime))
          + "\n文件大小  " + (entry.sizeBytes > 0 ? Formatter.formatFileSize(context, entry.sizeBytes) : "未知")
          + "\n分辨率  " + (entry.width > 0 && entry.height > 0 ? entry.width + " × " + entry.height : "未知")
          + "\n格式  " + (formats.isEmpty() ? "未知" : String.join("、", formats));
      if ("live".equals(entry.mediaKind) || "mixed".equals(entry.mediaKind)) {
        var children = resourceDao.getByParentId(entry.id);
        long packaged = children.stream().filter(child -> SourceKeyUtils.liveIndex(child.sourceKey) >= 0).count();
        long clips = children.stream().filter(child ->
            SourceKeyUtils.markerIndex(child.sourceKey, "#motion-original:") >= 0).count();
        details += packaged == 0 ? "\n实况  已保留原件，未生成相册封装"
            : "\n实况  " + packaged + " 份封装 / " + clips + " 组原件 · 系统相册兼容性待验证";
      }
      String message = details;
      mainHandler.post(() -> {
        if (!destroyed.get() && isAdded()) new MaterialAlertDialogBuilder(requireContext())
            .setTitle("媒体详情").setMessage(message).setPositiveButton(android.R.string.ok, null).show();
      });
    });
  }

  private String resolveAuthorDisplayName(ResourceItem item) {
    if (item != null && item.authorNickname() != null && !item.authorNickname().isBlank()) {
      return item.authorNickname().trim();
    }
    return getString(
        item != null && item.platform() == Platform.TIKTOK
            ? R.string.cookies_platform_tiktok
            : R.string.cookies_platform_douyin);
  }

  private void openAuthorHomepage(ResourceItem item) {
    if (item == null) {
      return;
    }
    String authorUrl = AuthorLinks.buildAuthorUrl(item.platform(), item.authorSecUserId());
    if (authorUrl.isBlank()) {
      return;
    }
    startActivity(
        new Intent(requireContext(), ResourceActivity.class)
            .putExtra("share_link", authorUrl)
            .putExtra("source_url", resolveAuthorDisplayName(item))
            .putExtra(ResourceActivity.EXTRA_REFERRER, ResourceActivity.REFERRER_RESOURCE));
  }

  private void showDeleteDialog(
      int titleResId,
      CharSequence message,
      boolean showDeleteLocalFiles,
      Consumer<Boolean> onConfirm) {
    View dialogView =
        LayoutInflater.from(requireContext()).inflate(R.layout.dialog_delete_confirmation, null);
    TextView messageView = dialogView.findViewById(R.id.deleteDialogMessage);
    MaterialCheckBox deleteLocalFilesCheck = dialogView.findViewById(R.id.deleteLocalFilesCheck);
    if (message == null || message.length() == 0) {
      messageView.setVisibility(View.GONE);
    } else {
      messageView.setText(message);
      messageView.setVisibility(View.VISIBLE);
    }
    deleteLocalFilesCheck.setVisibility(showDeleteLocalFiles ? View.VISIBLE : View.GONE);
    deleteLocalFilesCheck.setChecked(false);

    MaterialAlertDialogBuilder builder =
        new MaterialAlertDialogBuilder(requireContext()).setTitle(titleResId);
    if ((message != null && message.length() > 0) || showDeleteLocalFiles) {
      builder.setView(dialogView);
    }
    builder
        .setPositiveButton(
            R.string.action_delete,
            (dialog, which) -> onConfirm.accept(deleteLocalFilesCheck.isChecked()))
        .setNegativeButton(R.string.dialog_cancel, null)
        .show();
  }
}
