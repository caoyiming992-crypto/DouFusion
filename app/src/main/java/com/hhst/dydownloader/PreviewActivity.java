package com.hhst.dydownloader;

import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.GestureDetector;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.AppCompatImageButton;
import androidx.appcompat.widget.AppCompatSeekBar;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;
import com.google.android.material.color.MaterialColors;
import com.hhst.dydownloader.manager.SourceKeyUtils;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.ResourceItem;
import com.hhst.dydownloader.util.MediaSourceUtils;
import com.hhst.dydownloader.util.MotionPhotoWriter;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import com.hhst.dydownloader.widget.AspectRatioVideoView;
import com.squareup.picasso.Picasso;
import com.squareup.picasso.RequestCreator;
import io.getstream.photoview.PhotoView;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PreviewActivity extends AppCompatActivity {
  public static final String EXTRA_TITLE = "title";
  public static final String EXTRA_TYPE = "type";
  public static final String EXTRA_SOURCE = "source";
  public static final String EXTRA_IMAGE_SOURCES = "image_sources";
  public static final String EXTRA_LIVE_SOURCES = "live_sources";
  public static final String EXTRA_INITIAL_INDEX = "initial_index";
  private static final int MAX_IMAGE_PREVIEW_DIMENSION = 2048;

  public static boolean canPreview(ResourceItem item) {
    if (item == null) {
      return false;
    }
    if (item.type() != CardType.PHOTO && item.type() != CardType.VIDEO) {
      return false;
    }
    if (!item.isLeaf() && item.children() != null && !item.children().isEmpty()) {
      return false;
    }
    return !resolvePreviewSource(item).isBlank();
  }

  public static boolean launch(Context context, ResourceItem item, List<ResourceItem> siblings) {
    return launch(context,item,siblings,-2);
  }

  public static boolean launch(Context context, ResourceItem item, List<ResourceItem> siblings,int seekMs) {
    return launch(context,item,siblings,seekMs,0);
  }
  private long watchStart;
  private int watchPos,watchElapsed;
  private boolean watchSent;
  public static boolean launch(Context context, ResourceItem item,List<ResourceItem> siblings,int seekMs,long work) {
    return launch(context,item,siblings,seekMs,work,false,false);
  }

  public static boolean launch(Context context,ResourceItem item,List<ResourceItem> siblings,int seekMs,long work,boolean paused,boolean training) {
    return launch(context,item,siblings,seekMs,work,paused,training,0);
  }
  public static boolean launch(Context context,ResourceItem item,List<ResourceItem> siblings,int seekMs,long work,boolean paused,boolean training,int loopEnd) {
    if (context == null || item == null) {
      return false;
    }
    String source = resolvePreviewSource(item);
    if (source.isBlank()) {
      return false;
    }
    boolean isLiveItem = SourceKeyUtils.liveIndex(item.sourceKey()) >= 0;
    boolean previewAsVideo =
        item.type() == CardType.VIDEO
            || (!isLiveItem
                && item.type() != CardType.PHOTO
                && MediaSourceUtils.isLikelyVideoSource(source));
    String type = previewAsVideo ? "video" : "image";
    Intent intent =
        new Intent(context, PreviewActivity.class)
            .putExtra(EXTRA_TITLE, item.text())
            .putExtra(EXTRA_TYPE, type)
            .putExtra(EXTRA_SOURCE, source);
    intent.putExtra("tasteWork",work);
    intent.putExtra("training",training||seekMs==-23);
    intent.putExtra("frozen",paused);
    if(item.id()!=null)intent.putExtra("child",item.id().longValue());
    if(seekMs>=-1)intent.putExtra("matchMs",seekMs);
    if(seekMs>=0&&loopEnd>seekMs)intent.putExtra("clipStart",seekMs).putExtra("clipEnd",loopEnd);
    if ("image".equals(type) && siblings != null && !siblings.isEmpty()) {
      ArrayList<String> imageSources = new ArrayList<>();
      ArrayList<Long> imageIds=new ArrayList<>();
      ArrayList<String> liveSources = new ArrayList<>();
      int initialIndex = 0;
      for (ResourceItem candidate : siblings) {
        if (candidate == null || candidate.type() != CardType.PHOTO) {
          continue;
        }
        String candidateSource = resolveStillPreviewSource(candidate);
        if (candidateSource.isBlank()) {
          continue;
        }
        if (candidate.key().equals(item.key())) {
          initialIndex = imageSources.size();
        }
        imageIds.add(candidate.id()==null?0L:candidate.id());
        imageSources.add(candidateSource);
        liveSources.add(resolveLivePreviewSource(candidate));
      }
      if (!imageSources.isEmpty()) {
        intent.putExtra(EXTRA_SOURCE, imageSources.get(initialIndex));
        intent.putExtra("imageIds",imageIds.stream().mapToLong(Long::longValue).toArray());
        intent.putStringArrayListExtra(EXTRA_IMAGE_SOURCES, imageSources);
        intent.putStringArrayListExtra(EXTRA_LIVE_SOURCES, liveSources);
        intent.putExtra(EXTRA_INITIAL_INDEX, initialIndex);
      }
    }
    if(work>0&&context instanceof com.hhst.dydownloader.library.MediaLibraryActivity library)
      library.startActivityForResult(intent,3219);
    else context.startActivity(intent);
    return true;
  }

  public static String resolveStillPreviewSource(ResourceItem item) {
    if (item == null) {
      return "";
    }
    if (item.downloadPath() != null && !item.downloadPath().isBlank()) {
      return item.downloadPath();
    }
    if (SourceKeyUtils.liveIndex(item.sourceKey()) >= 0
        && item.thumbnailUrl() != null
        && !item.thumbnailUrl().isBlank()) {
      return item.thumbnailUrl();
    }
    String source = resolvePreviewSource(item);
    if (!MediaSourceUtils.isLikelyVideoSource(source)) {
      return source;
    }
    return item.thumbnailUrl() != null ? item.thumbnailUrl() : "";
  }

  public static String resolveLivePreviewSource(ResourceItem item) {
    if (item == null) {
      return "";
    }
    if (item.downloadPath() != null && !item.downloadPath().isBlank()) {
      return item.downloadPath();
    }
    if (SourceKeyUtils.liveIndex(item.sourceKey()) >= 0
        && item.downloadUrls() != null
        && !item.downloadUrls().isEmpty()) {
      String candidate = item.downloadUrls().get(0);
      return candidate == null ? "" : candidate.trim();
    }
    return "";
  }

  public static String resolvePreviewSource(ResourceItem item) {
    if (item == null) {
      return "";
    }
    if (item.downloadPath() != null && !item.downloadPath().isBlank()) {
      return item.downloadPath();
    }
    if (item.downloadUrls() != null && !item.downloadUrls().isEmpty()) {
      String candidate = item.downloadUrls().get(0);
      if (candidate != null && !candidate.isBlank()) {
        return candidate;
      }
    }
    return item.thumbnailUrl() == null ? "" : item.thumbnailUrl();
  }
  private static final long CONTROLS_AUTO_HIDE_DELAY_MS = 2400L;
  private static final int SEEK_INTERVAL_MS = 5_000;
  private final Handler progressHandler = new Handler(Looper.getMainLooper());
  private final ExecutorService probeExecutor = Executors.newSingleThreadExecutor();
  private final Map<Integer, MotionPhotoWriter.Mp4Range> localRangeCache = new HashMap<>();
  private Runnable progressRunnable;
  private Runnable hideControlsRunnable;
  private AspectRatioVideoView videoView;
  private ViewPager2 imagePager;
  private AppCompatImageButton closeButton;
  private AppCompatImageButton playPauseButton;
  private View controls;
  private View topPills;
  private TextView pageCounterView;
  private View liveBadge;
  private ImageView liveBadgeIcon;
  private TextView liveBadgeText;
  private AppCompatSeekBar progressBar;
  private TextView currentTimeView;
  private int videoDuration;
  private int bufferedPosition;
  private boolean isScrubbing;
  private boolean videoPrepared;
  private boolean resumePlaybackOnResume,initialSeek;
  private int lastPlaybackPosition;

  private List<String> imageSourcesList = List.of();
  private List<String> liveSourcesList = List.of();
  private TextView lesson;
  private MediaPlayer motionPlayer;
  private Surface motionSurface;
  private int activeMotionPosition = -1;
  private int currentPageIndex = 0;
  private MediaPlayer previewPlayer;
  private boolean previewIsVideo;
  private String previewPositionKey;
  private boolean repeatVideo;
  private float previewSpeed;
  private boolean motionPlaying = false;
  private int motionProbeGeneration = 0;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    androidx.activity.EdgeToEdge.enable(this);
    setContentView(R.layout.activity_preview);
    applyImmersiveMode();

    String type = getIntent().getStringExtra(EXTRA_TYPE);
    String source = getIntent().getStringExtra(EXTRA_SOURCE);
    previewIsVideo = "video".equals(type);
    if (source != null && !source.isBlank() && !looksLikeRemote(source)) {
      previewPositionKey = type + ":" + source;
      if (previewIsVideo) lastPlaybackPosition = getIntent().getIntExtra("matchMs",previewPrefs().getInt(previewPositionKey, 0));
    }
    repeatVideo = previewPrefs().getBoolean("repeat", true);
    previewSpeed = previewPrefs().getFloat("speed", 1f);

    View root = findViewById(R.id.previewRoot);
    imagePager = findViewById(R.id.previewImagePager);
    videoView = findViewById(R.id.previewVideo);
    closeButton = findViewById(R.id.previewClose);
    playPauseButton = findViewById(R.id.previewPlayPause);
    AppCompatImageButton rewindButton = findViewById(R.id.previewRewind);
    AppCompatImageButton forwardButton = findViewById(R.id.previewForward);
    controls = findViewById(R.id.previewControls);
    topPills = findViewById(R.id.previewTopPills);
    pageCounterView = findViewById(R.id.previewPageCounter);
    liveBadge = findViewById(R.id.previewLiveBadge);
    liveBadgeIcon = findViewById(R.id.previewLiveBadgeIcon);
    liveBadgeText = findViewById(R.id.previewLiveBadgeText);
    progressBar = findViewById(R.id.previewProgressBar);
    currentTimeView = findViewById(R.id.previewCurrentTime);
    TextView durationTime = findViewById(R.id.previewDuration);

    setupInsets(root, closeButton, topPills, controls);
    closeButton.setOnClickListener(v -> finish());
    long editing=getIntent().getLongExtra("tasteWork",0);
    if(editing>0){
      TextView edit=findViewById(R.id.previewEdit);
      edit.setVisibility(View.VISIBLE);
      lesson=findViewById(R.id.previewTeach);
      if(!previewIsVideo)lesson.setVisibility(View.VISIBLE);
      lesson.setOnClickListener(v->{
        if(previewIsVideo&&(!videoPrepared||isScrubbing))return;
        long[] ids=getIntent().getLongArrayExtra("imageIds");
        long item=ids==null?getIntent().getLongExtra("child",0):ids[currentPageIndex];
        boolean motion=motionPlaying&&motionPlayer!=null;
        int ms=previewIsVideo?videoView.getCurrentPosition():motion?motionPlayer.getCurrentPosition():-1;
        setResult(RESULT_OK,new Intent().putExtra("lesson",editing).putExtra("item",item)
          .putExtra("seek",ms).putExtra("video",previewIsVideo)
          .putExtra("training",getIntent().getBooleanExtra("training",false)));
        finish();
      });
      edit.setOnClickListener(v->{setResult(RESULT_OK,new Intent().putExtra("editWork",editing));finish();});
    }

    if (previewIsVideo) {
      TextView status = findViewById(R.id.previewStatus);
      imagePager.setVisibility(View.GONE);
      topPills.setVisibility(View.GONE);
      videoView.setVisibility(View.VISIBLE);
      controls.setVisibility(View.VISIBLE);
      closeButton.setVisibility(View.VISIBLE);
      status.setVisibility(View.VISIBLE);
      status.setText(R.string.library_preview_loading);
      if (source != null && !source.isBlank()) {
        videoView.setOnInfoListener((mp, what, extra) -> {
          if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) status.setVisibility(View.GONE);
          return false;
        });
        videoView.setOnErrorListener((mp, what, extra) -> {
          resumePlaybackOnResume = false;
          videoPrepared = false;
          status.setText(!looksLikeRemote(source) && !StorageReferenceUtils.exists(this, source)
              ? R.string.library_preview_missing : R.string.library_preview_decode_error);
          status.setVisibility(View.VISIBLE);
          controls.setVisibility(View.GONE);
          return true;
        });
        videoView.setOnPreparedListener(
            mp -> {
              videoPrepared = true;
              previewPlayer = mp;
              initialSeek = false;
              mp.setLooping(repeatVideo&&!clipLoop()&&!getIntent().getBooleanExtra("training",false));
              if (previewSpeed != 1f) applyPreviewSpeed();

              mp.setOnBufferingUpdateListener(
                  (mediaPlayer, percent) -> {
                    bufferedPosition = videoDuration > 0 ? (videoDuration * percent / 100) : 0;
                    updateProgressViews(progressBar, videoView.getCurrentPosition());
                  });
              videoView.setVideoSize(mp.getVideoWidth(), mp.getVideoHeight());
              videoDuration = videoView.getDuration();
              if (!looksLikeRemote(source)) {
                bufferedPosition = videoDuration;
              }
              progressBar.setMax(Math.max(videoDuration, 1));
              progressBar.setProgress(0);
              progressBar.setSecondaryProgress(Math.max(bufferedPosition, 0));
              currentTimeView.setText(formatTime(0));
              durationTime.setText(formatTime(videoDuration));
              updateProgressViews(progressBar, 0);
              if (lastPlaybackPosition > 0) {
                currentTimeView.setText(formatTime(lastPlaybackPosition));
              }
              resumePlaybackOnResume = !getIntent().getBooleanExtra("frozen",false);
              if(!resumePlaybackOnResume){
                // Seek to an output frame even at zero. Rendering while paused must not start playback.
                mp.setOnSeekCompleteListener(player->{
                  player.setOnSeekCompleteListener(null);
                  status.setVisibility(View.GONE);
                  updateProgressViews(progressBar,player.getCurrentPosition());
                });
                mp.seekTo(Math.max(0,lastPlaybackPosition),MediaPlayer.SEEK_CLOSEST);
                lastPlaybackPosition=0;
                updatePlaybackUi(videoView,playPauseButton,controls,closeButton);
              }else startVideoPlaybackIfNeeded();
            });
        videoView.setVideoURI(resolveUri(source));
        videoView.setOnCompletionListener(mp -> {
          if(clipLoop()&&!isFinishing()&&!isDestroyed()){
            lastPlaybackPosition=getIntent().getIntExtra("clipStart",0);
            videoView.seekTo(lastPlaybackPosition);
            if(hasWindowFocus()&&resumePlaybackOnResume)videoView.start();
            return;
          }
          if(getIntent().getBooleanExtra("training",false)){setResult(RESULT_OK,new Intent().putExtra("trainingNext",true));finish();return;}
          lastPlaybackPosition = 0;
          resumePlaybackOnResume = false;
          updatePlaybackUi(videoView, playPauseButton, controls, closeButton);
        });
        findViewById(R.id.previewPlaybackOptions).setOnClickListener(v -> showPlaybackOptions());
        View.OnClickListener togglePlayback =
            v -> {
              if(initialSeek)return;
              if (videoView.isPlaying()) {
                lastPlaybackPosition = Math.max(0, videoView.getCurrentPosition());
                resumePlaybackOnResume = false;
                watchStart=0;
                videoView.pause();
              } else {
                resumePlaybackOnResume = true;
                if(!watchSent&&getIntent().getLongExtra("tasteWork",0)>0){
                  watchStart=com.hhst.dydownloader.library.TasteStore.session(this);
                  watchPos=videoView.getCurrentPosition();
                  watchElapsed=0;
                }
                videoView.start();
                lastPlaybackPosition = 0;
              }
              updatePlaybackUi(videoView, playPauseButton, controls, closeButton);
            };
        GestureDetector gestureDetector =
            new GestureDetector(
                this,
                new GestureDetector.SimpleOnGestureListener() {
                  @Override
                  public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                    toggleControlsVisibility(controls, closeButton, videoView);
                    return true;
                  }

                  @Override
                  public boolean onDoubleTap(@NonNull MotionEvent e) {
                    togglePlayback.onClick(videoView);
                    return true;
                  }
                });
        videoView.setOnTouchListener(
            (v, event) -> {
              gestureDetector.onTouchEvent(event);
              if (event.getAction() == MotionEvent.ACTION_UP) {
                v.performClick();
              }
              return true;
            });
        playPauseButton.setOnClickListener(
            v -> {
              togglePlayback.onClick(v);
              showControlsTemporarily(controls, closeButton, videoView);
            });
        rewindButton.setOnClickListener(
            v -> {
              videoView.seekTo(Math.max(0, videoView.getCurrentPosition() - SEEK_INTERVAL_MS));
              showControlsTemporarily(controls, closeButton, videoView);
            });
        forwardButton.setOnClickListener(
            v -> {
              videoView.seekTo(
                  Math.min(
                      videoView.getDuration(), videoView.getCurrentPosition() + SEEK_INTERVAL_MS));
              showControlsTemporarily(controls, closeButton, videoView);
            });
        progressBar.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
              @Override
              public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || videoDuration <= 0) {
                  return;
                }
                int position = Math.max(0, Math.min(videoDuration, progress));
                videoView.seekTo(position);
                currentTimeView.setText(formatTime(position));
              }

              @Override
              public void onStartTrackingTouch(SeekBar seekBar) {
                if (videoDuration <= 0) {
                  return;
                }
                isScrubbing = true;
                cancelControlsAutoHide();
              }

              @Override
              public void onStopTrackingTouch(SeekBar seekBar) {
                if (videoDuration <= 0) {
                  return;
                }
                int position = Math.max(0, Math.min(videoDuration, seekBar.getProgress()));
                videoView.seekTo(position);
                currentTimeView.setText(formatTime(position));
                isScrubbing = false;
                showControlsTemporarily(controls, closeButton, videoView);
              }
            });
      }
    } else {
      videoView.setVisibility(View.GONE);
      imagePager.setVisibility(View.VISIBLE);
      controls.setVisibility(View.GONE);
      closeButton.setVisibility(View.VISIBLE);
      ArrayList<String> imageSources = getIntent().getStringArrayListExtra(EXTRA_IMAGE_SOURCES);
      ArrayList<String> liveSources = getIntent().getStringArrayListExtra(EXTRA_LIVE_SOURCES);
      List<String> sources = new ArrayList<>();
      List<String> lives = new ArrayList<>();
      if (imageSources != null) {
        for (int i = 0; i < imageSources.size(); i++) {
          String candidate = imageSources.get(i);
          if (candidate != null && !candidate.isBlank()) {
            sources.add(candidate);
            String live =
                liveSources != null && i < liveSources.size() && liveSources.get(i) != null
                    ? liveSources.get(i).trim()
                    : "";
            lives.add(live);
          }
        }
      }
      if (sources.isEmpty() && source != null && !source.isBlank()) {
        sources.add(source);
        lives.add("");
      }
      if (sources.isEmpty()) {
        sources.add("");
        lives.add("");
      }
      imageSourcesList = List.copyOf(sources);
      liveSourcesList = List.copyOf(lives);

      imagePager.setAdapter(new ImagePagerAdapter(imageSourcesList));
      imagePager.setOffscreenPageLimit(1);
      int initialIndex = getIntent().getIntExtra(EXTRA_INITIAL_INDEX, 0);
      if (previewPositionKey != null && !getIntent().hasExtra("matchMs")) {
        initialIndex = previewPrefs().getInt(previewPositionKey, initialIndex);
      }
      initialIndex = Math.max(0, Math.min(initialIndex, sources.size() - 1));
      currentPageIndex = initialIndex;
      imagePager.setCurrentItem(initialIndex, false);
      imagePager.registerOnPageChangeCallback(
          new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
              if (position != activeMotionPosition) {
                stopMotionPlayback();
              }
              if(position!=currentPageIndex)getIntent().removeExtra("matchMs");
              currentPageIndex = position;
              updateGalleryOverlayForPage(position);
            }
          });
      liveBadge.setOnClickListener(v -> toggleMotionPlayback(currentPageIndex));
      updateGalleryOverlayForPage(initialIndex);
    }
  }

  private RequestCreator buildImageRequest(String itemSource) {
    if (itemSource == null || itemSource.isBlank()) {
      return null;
    }
    if (!looksLikeRemote(itemSource)) {
      return com.hhst.dydownloader.util.MediaThumbnails.localPreview(itemSource, MAX_IMAGE_PREVIEW_DIMENSION);
    }
    return Picasso.get().load(itemSource)
        .resize(MAX_IMAGE_PREVIEW_DIMENSION, MAX_IMAGE_PREVIEW_DIMENSION)
        .onlyScaleDown().centerInside();
  }

  private void updateGalleryOverlayForPage(int position) {
    if (topPills == null || pageCounterView == null || liveBadge == null) {
      return;
    }
    int total = imageSourcesList.size();
    boolean showCounter = total > 1;
    if (showCounter) {
      pageCounterView.setText(String.format(Locale.ROOT, "%d / %d", position + 1, total));
      pageCounterView.setVisibility(View.VISIBLE);
    } else {
      pageCounterView.setVisibility(View.GONE);
    }

    if (liveBadge.getLayoutParams() instanceof ViewGroup.MarginLayoutParams badgeLp) {
      badgeLp.leftMargin = showCounter ? dpToPx(8) : 0;
      liveBadge.setLayoutParams(badgeLp);
    }

    liveBadge.setVisibility(View.GONE);
    updateLiveBadgeStyle(false);

    final int probeGen = ++motionProbeGeneration;
    String liveCandidate = position >= 0 && position < liveSourcesList.size() ? liveSourcesList.get(position) : "";
    String imageCandidate = position >= 0 && position < imageSourcesList.size() ? imageSourcesList.get(position) : "";

    if (looksLikeRemote(liveCandidate)) {
      liveBadge.setVisibility(View.VISIBLE);
      topPills.setVisibility(View.VISIBLE);
      return;
    }

    String localPath = !liveCandidate.isBlank() ? liveCandidate : (!looksLikeRemote(imageCandidate) ? imageCandidate : "");
    if (localPath.isBlank()) {
      topPills.setVisibility(showCounter ? View.VISIBLE : View.GONE);
      return;
    }

    if (localRangeCache.containsKey(position)) {
      boolean hasMotion = localRangeCache.get(position) != null;
      liveBadge.setVisibility(hasMotion ? View.VISIBLE : View.GONE);
      topPills.setVisibility(showCounter || hasMotion ? View.VISIBLE : View.GONE);
      return;
    }

    topPills.setVisibility(showCounter ? View.VISIBLE : View.GONE);
    probeExecutor.execute(
        () -> {
          MotionPhotoWriter.Mp4Range range = resolveLocalMp4Range(localPath);
          progressHandler.post(
              () -> {
                if (isDestroyed() || isFinishing()) {
                  return;
                }
                localRangeCache.put(position, range);
                if (probeGen != motionProbeGeneration || currentPageIndex != position) {
                  return;
                }
                boolean hasMotion = range != null;
                if(hasMotion&&getIntent().getIntExtra("matchMs",-1)>=0&&position==getIntent().getIntExtra(EXTRA_INITIAL_INDEX,0))
                  imagePager.post(()->{if(currentPageIndex==position&&!isDestroyed()&&!motionPlaying)startMotionPlayback(position);});
                liveBadge.setVisibility(hasMotion ? View.VISIBLE : View.GONE);
                topPills.setVisibility(showCounter || hasMotion ? View.VISIBLE : View.GONE);
              });
        });
  }

  private MotionPhotoWriter.Mp4Range resolveLocalMp4Range(String reference) {
    if (reference == null || reference.isBlank() || looksLikeRemote(reference)) {
      return null;
    }
    if (StorageReferenceUtils.isContentReference(reference)) {
      try (ParcelFileDescriptor pfd =
          getContentResolver().openFileDescriptor(Uri.parse(reference), "r")) {
        if (pfd == null) {
          return null;
        }
        return MotionPhotoWriter.findEmbeddedMp4Range(pfd.getFileDescriptor(), pfd.getStatSize());
      } catch (Exception ignored) {
        return null;
      }
    }
    return MotionPhotoWriter.findEmbeddedMp4Range(new File(reference));
  }

  private void toggleMotionPlayback(int position) {
    if (motionPlaying && activeMotionPosition == position) {
      stopMotionPlayback();
      return;
    }
    startMotionPlayback(position);
  }

  private void startMotionPlayback(int position) {
    if (position < 0 || position >= imageSourcesList.size()) {
      return;
    }
    String liveCandidate = position < liveSourcesList.size() ? liveSourcesList.get(position) : "";
    String imageCandidate = imageSourcesList.get(position);
    boolean isRemote = looksLikeRemote(liveCandidate);
    MotionPhotoWriter.Mp4Range range = isRemote ? null : localRangeCache.get(position);
    if (!isRemote && range == null) {
      String localPath = !liveCandidate.isBlank() ? liveCandidate : imageCandidate;
      range = resolveLocalMp4Range(localPath);
      if (range != null) {
        localRangeCache.put(position, range);
      }
    }
    if (!isRemote && range == null) {
      return;
    }

    ImagePagerAdapter.ImagePageViewHolder holder = findPageViewHolder(position);
    if (holder == null) {
      return;
    }

    stopMotionPlayback();
    activeMotionPosition = position;
    motionPlaying = true;
    updateLiveBadgeStyle(true);

    TextureView textureView = holder.motionView;
    textureView.setAlpha(0f);
    textureView.setVisibility(View.VISIBLE);

    final String sourceRef = isRemote ? liveCandidate : (!liveCandidate.isBlank() ? liveCandidate : imageCandidate);
    final MotionPhotoWriter.Mp4Range finalRange = range;

    if (textureView.isAvailable()) {
      prepareMotionMediaPlayer(holder, textureView.getSurfaceTexture(), isRemote, sourceRef, finalRange);
    } else {
      textureView.setSurfaceTextureListener(
          new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(
                @NonNull SurfaceTexture surface, int width, int height) {
              if (motionPlaying && activeMotionPosition == position) {
                prepareMotionMediaPlayer(holder, surface, isRemote, sourceRef, finalRange);
              }
            }

            @Override
            public void onSurfaceTextureSizeChanged(
                @NonNull SurfaceTexture surface, int width, int height) {}

            @Override
            public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surface) {
              if (activeMotionPosition == position) {
                stopMotionPlayback();
              }
              return true;
            }

            @Override
            public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surface) {}
          });
    }
  }

  private void prepareMotionMediaPlayer(
      ImagePagerAdapter.ImagePageViewHolder holder,
      SurfaceTexture surfaceTexture,
      boolean isRemote,
      String sourceRef,
      MotionPhotoWriter.Mp4Range range) {
    releaseMotionPlayer();
    try {
      MediaPlayer player = new MediaPlayer();
      motionPlayer = player;
      motionSurface = new Surface(surfaceTexture);
      player.setSurface(motionSurface);
      player.setLooping(true);
      if (isRemote) {
        player.setDataSource(this, Uri.parse(sourceRef));
      } else if (StorageReferenceUtils.isContentReference(sourceRef)) {
        try (ParcelFileDescriptor pfd =
            getContentResolver().openFileDescriptor(Uri.parse(sourceRef), "r")) {
          if (pfd == null) {
            stopMotionPlayback();
            return;
          }
          player.setDataSource(pfd.getFileDescriptor(), range.offset(), range.length());
        }
      } else {
        try (FileInputStream fis = new FileInputStream(sourceRef)) {
          player.setDataSource(fis.getFD(), range.offset(), range.length());
        }
      }
      player.setOnVideoSizeChangedListener(
          (mp, width, height) -> fitTextureViewToContainer(holder.motionView, holder.itemView, width, height));
      player.setOnPreparedListener(
          mp -> {
            if (!motionPlaying || motionPlayer != mp) {
              return;
            }
            fitTextureViewToContainer(
                holder.motionView, holder.itemView, mp.getVideoWidth(), mp.getVideoHeight());
            int target=activeMotionPosition==getIntent().getIntExtra(EXTRA_INITIAL_INDEX,0)
                ?getIntent().getIntExtra("matchMs",-1):-1;
            if(target>=0){mp.seekTo(target,MediaPlayer.SEEK_CLOSEST);getIntent().removeExtra("matchMs");}
            mp.start();
            holder.motionView.animate().alpha(1f).setDuration(150L).start();
          });
      player.setOnErrorListener(
          (mp, what, extra) -> {
            stopMotionPlayback();
            return true;
          });
      player.prepareAsync();
    } catch (Exception ignored) {
      stopMotionPlayback();
    }
  }

  private void fitTextureViewToContainer(
      TextureView textureView, View container, int videoWidth, int videoHeight) {
    if (textureView == null || container == null || videoWidth <= 0 || videoHeight <= 0) {
      return;
    }
    int containerWidth = container.getWidth();
    int containerHeight = container.getHeight();
    if (containerWidth <= 0 || containerHeight <= 0) {
      return;
    }
    float scale =
        Math.min((float) containerWidth / videoWidth, (float) containerHeight / videoHeight);
    int targetWidth = Math.max(1, Math.round(videoWidth * scale));
    int targetHeight = Math.max(1, Math.round(videoHeight * scale));
    ViewGroup.LayoutParams lp = textureView.getLayoutParams();
    if (lp.width != targetWidth || lp.height != targetHeight) {
      lp.width = targetWidth;
      lp.height = targetHeight;
      textureView.setLayoutParams(lp);
    }
  }

  private void stopMotionPlayback() {
    int prevPos = activeMotionPosition;
    motionPlaying = false;
    activeMotionPosition = -1;
    releaseMotionPlayer();
    if (prevPos >= 0) {
      ImagePagerAdapter.ImagePageViewHolder holder = findPageViewHolder(prevPos);
      if (holder != null) {
        holder.motionView.animate().cancel();
        holder.motionView.setVisibility(View.GONE);
        holder.motionView.setAlpha(1f);
      }
    }
    updateLiveBadgeStyle(false);
  }

  private void releaseMotionPlayer() {
    if (motionPlayer != null) {
      try {
        motionPlayer.reset();
        motionPlayer.release();
      } catch (Exception ignored) {
      }
      motionPlayer = null;
    }
    if (motionSurface != null) {
      motionSurface.release();
      motionSurface = null;
    }
  }

  private ImagePagerAdapter.ImagePageViewHolder findPageViewHolder(int position) {
    if (imagePager == null || imagePager.getChildCount() == 0) {
      return null;
    }
    View child = imagePager.getChildAt(0);
    if (child instanceof RecyclerView rv) {
      RecyclerView.ViewHolder holder = rv.findViewHolderForAdapterPosition(position);
      if (holder instanceof ImagePagerAdapter.ImagePageViewHolder pageHolder) {
        return pageHolder;
      }
    }
    return null;
  }

  private void updateLiveBadgeStyle(boolean playing) {
    if (liveBadgeIcon == null || liveBadgeText == null) {
      return;
    }
    int activeColor =
        playing
            ? MaterialColors.getColor(
                liveBadgeIcon, androidx.appcompat.R.attr.colorPrimary, 0xFF80CBC4)
            : android.graphics.Color.WHITE;
    liveBadgeIcon.setColorFilter(activeColor);
    liveBadgeText.setTextColor(activeColor);
  }

  private void applyImmersiveMode() {
    WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
    hideSystemBars();
  }

  private void hideSystemBars() {
    WindowInsetsControllerCompat controller =
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
    controller.setSystemBarsBehavior(
        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    controller.hide(WindowInsetsCompat.Type.systemBars());
  }

  private void setupInsets(View root, View closeButton, View topPills, View controls) {
    if (root == null) {
      return;
    }
    ViewCompat.setOnApplyWindowInsetsListener(
        root,
        (v, insets) -> {
          var safeInsets =
              insets.getInsetsIgnoringVisibility(
                  WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());

          if (closeButton != null
              && closeButton.getLayoutParams() instanceof ViewGroup.MarginLayoutParams closeLp) {
            closeLp.topMargin = safeInsets.top + dpToPx(12);
            closeLp.rightMargin = safeInsets.right + dpToPx(12);
            closeButton.setLayoutParams(closeLp);
          }

          if (topPills != null
              && topPills.getLayoutParams() instanceof ViewGroup.MarginLayoutParams pillsLp) {
            pillsLp.topMargin = safeInsets.top + dpToPx(18);
            pillsLp.leftMargin = safeInsets.left + dpToPx(12);
            topPills.setLayoutParams(pillsLp);
          }

          if (controls != null
              && controls.getLayoutParams() instanceof ViewGroup.MarginLayoutParams controlsLp) {
            controlsLp.leftMargin = 0;
            controlsLp.rightMargin = 0;
            controlsLp.bottomMargin = 0;
            controls.setLayoutParams(controlsLp);
            controls.setPadding(safeInsets.left, 0, safeInsets.right, safeInsets.bottom);
          }
          return insets;
        });
  }

  private int dpToPx(int dp) {
    return Math.round(dp * getResources().getDisplayMetrics().density);
  }

  private void updatePlaybackUi(
      AspectRatioVideoView videoView,
      AppCompatImageButton playPauseButton,
      View controls,
      View closeButton) {
    if (videoView.isPlaying()) {
      playPauseButton.setImageResource(R.drawable.ic_pause);
      showControlsTemporarily(controls, closeButton, videoView);
    } else {
      playPauseButton.setImageResource(R.drawable.ic_play);
      cancelControlsAutoHide();
      setChromeVisibility(controls, closeButton, true);
    }
  }

  private void toggleControlsVisibility(
      View controls, View closeButton, AspectRatioVideoView videoView) {
    if (controls.getVisibility() == View.VISIBLE) {
      cancelControlsAutoHide();
      setChromeVisibility(controls, closeButton, false);
      return;
    }
    showControlsTemporarily(controls, closeButton, videoView);
  }

  private void showControlsTemporarily(
      View controls, View closeButton, AspectRatioVideoView videoView) {
    setChromeVisibility(controls, closeButton, true);
    if (videoView.isPlaying()) {
      scheduleControlsAutoHide(controls, closeButton);
    } else {
      cancelControlsAutoHide();
    }
  }

  private void setChromeVisibility(View controls, View closeButton, boolean visible) {
    animateVisibility(controls, visible);
    animateVisibility(closeButton, visible);
    if(lesson!=null)animateVisibility(lesson,visible&&!videoView.isPlaying());
  }

  private void animateVisibility(View view, boolean visible) {
    if (view == null) {
      return;
    }
    view.animate().cancel();
    if (visible) {
      if (view.getVisibility() != View.VISIBLE) {
        view.setAlpha(0f);
        view.setVisibility(View.VISIBLE);
      }
      view.animate().alpha(1f).setDuration(180L).start();
      return;
    }
    if (view.getVisibility() != View.VISIBLE) {
      return;
    }
    view.animate()
        .alpha(0f)
        .setDuration(150L)
        .withEndAction(
            () -> {
              view.setVisibility(View.GONE);
              view.setAlpha(1f);
            })
        .start();
  }

  private void scheduleControlsAutoHide(View controls, View closeButton) {
    cancelControlsAutoHide();
    hideControlsRunnable = () -> setChromeVisibility(controls, closeButton, false);
    progressHandler.postDelayed(hideControlsRunnable, CONTROLS_AUTO_HIDE_DELAY_MS);
  }

  private void cancelControlsAutoHide() {
    if (hideControlsRunnable != null) {
      progressHandler.removeCallbacks(hideControlsRunnable);
      hideControlsRunnable = null;
    }
  }

  private Uri resolveUri(String source) {
    if (looksLikeRemote(source)) {
      return Uri.parse(source);
    }
    return StorageReferenceUtils.parseReference(source);
  }

  private boolean looksLikeRemote(String source) {
    return source != null && (source.startsWith("http://") || source.startsWith("https://"));
  }

  private void startVideoPlaybackIfNeeded() {
    if (videoView == null || !videoPrepared || initialSeek || !resumePlaybackOnResume || !hasWindowFocus() || !getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
      return;
    }
    if (lastPlaybackPosition > 0) {
      initialSeek=true;
      previewPlayer.setOnSeekCompleteListener(player->{
        player.setOnSeekCompleteListener(null);
        if(player!=previewPlayer||isFinishing()||isDestroyed())return;
        initialSeek=false;
        lastPlaybackPosition=0;
        startVideoPlaybackIfNeeded();
      });
      previewPlayer.seekTo(lastPlaybackPosition,MediaPlayer.SEEK_CLOSEST);
      currentTimeView.setText(formatTime(lastPlaybackPosition));
      return;
    }
    videoView.start();
    updatePlaybackUi(videoView, playPauseButton, controls, closeButton);
    startProgressUpdates(videoView, progressBar, currentTimeView);
  }

  private void pauseVideoPlaybackForLifecycle() {
    if (videoView == null || !videoPrepared) {
      return;
    }
    if(initialSeek)return;
    resumePlaybackOnResume = videoView.isPlaying();
    lastPlaybackPosition = Math.max(0, videoView.getCurrentPosition());
    if (videoView.isPlaying()) {
      videoView.pause();
    }
    cancelControlsAutoHide();
    stopProgressUpdates();
  }

  private void stopProgressUpdates() {
    if (progressRunnable != null) {
      progressHandler.removeCallbacks(progressRunnable);
      progressRunnable = null;
    }
  }

  private void startProgressUpdates(
      AspectRatioVideoView videoView, AppCompatSeekBar progressBar, TextView currentTime) {
    if (progressRunnable != null) {
      progressHandler.removeCallbacks(progressRunnable);
    }
    progressRunnable =
        new Runnable() {
          @Override
          public void run() {
            if (videoView.isShown()) {
              int position = videoView.getCurrentPosition();
              if(watchStart>0){
                int delta=position-watchPos;
                watchPos=position;
                if(isScrubbing||delta<0||delta>1200||!hasWindowFocus())watchStart=0;
                else if(videoDuration>0&&videoView.isPlaying()&&(watchElapsed+=delta)>=Math.min(10000,videoDuration/2)){
                  com.hhst.dydownloader.library.TasteStore.watched(PreviewActivity.this,getIntent().getLongExtra("tasteWork",0),watchStart);
                  watchSent=true;watchStart=0;
                }
              }
              updateProgressViews(progressBar, position);
              currentTime.setText(formatTime(position));
              progressHandler.postDelayed(this, 400);
            }
          }
        };
    progressHandler.post(progressRunnable);
  }

  private void updateProgressViews(AppCompatSeekBar progressBar, int position) {
    if (progressBar == null || isScrubbing) {
      return;
    }
    int end=getIntent().getIntExtra("clipEnd",0);
    if(end>0&&position>=end&&videoView.isPlaying()){
      videoView.seekTo(getIntent().getIntExtra("clipStart",0));
      return;
    }
    progressBar.setMax(Math.max(videoDuration, 1));
    progressBar.setProgress(Math.max(0, Math.min(videoDuration, position)));
    progressBar.setSecondaryProgress(Math.max(0, Math.min(videoDuration, bufferedPosition)));
  }

  private boolean clipLoop(){
    return getIntent().getIntExtra("clipEnd",0)>getIntent().getIntExtra("clipStart",0);
  }

  private String formatTime(int millis) {
    int totalSeconds = Math.max(0, millis / 1000);
    int minutes = totalSeconds / 60;
    int seconds = totalSeconds % 60;
    return String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds);
  }

  @Override
  protected void onResume() {
    super.onResume();
    hideSystemBars();
    if(videoView!=null)videoView.post(this::startVideoPlaybackIfNeeded);
  }

  @Override
  protected void onPause() {
    watchStart=0;
    if (previewPositionKey != null && (!previewIsVideo || videoPrepared)) {
      int position = previewIsVideo ? Math.max(0, videoView.getCurrentPosition()) : currentPageIndex;
      previewPrefs().edit().putInt(previewPositionKey, position).apply();
    }
    pauseVideoPlaybackForLifecycle();
    stopMotionPlayback();
    super.onPause();
  }

  @Override
  protected void onStop() {
    stopProgressUpdates();
    super.onStop();
  }

  @Override
  public void onWindowFocusChanged(boolean hasFocus) {
    super.onWindowFocusChanged(hasFocus);
    if (hasFocus) {
      hideSystemBars();
      startVideoPlaybackIfNeeded();
    }
  }

  @Override
  protected void onDestroy() {
    cancelControlsAutoHide();
    stopProgressUpdates();
    stopMotionPlayback();
    probeExecutor.shutdownNow();
    if (videoView != null) {
      videoView.stopPlayback();
    }
    super.onDestroy();
  }

  private android.content.SharedPreferences previewPrefs() {
    return getSharedPreferences("library_preview", MODE_PRIVATE);
  }

  private void showPlaybackOptions() {
    String[] labels = {"0.5×", "1×", "1.25×", "1.5×", "2×",
        repeatVideo ? "关闭循环播放" : "开启循环播放"};
    float[] speeds = {0.5f, 1f, 1.25f, 1.5f, 2f};
    new androidx.appcompat.app.AlertDialog.Builder(this).setTitle(R.string.library_playback_options)
        .setItems(labels, (dialog, selected) -> {
          if (selected < speeds.length) {
            previewSpeed = speeds[selected];
            previewPrefs().edit().putFloat("speed", previewSpeed).apply();
            applyPreviewSpeed();
          } else {
            repeatVideo = !repeatVideo;
            previewPrefs().edit().putBoolean("repeat", repeatVideo).apply();
            if (previewPlayer != null && videoPrepared) previewPlayer.setLooping(repeatVideo&&!clipLoop()&&!getIntent().getBooleanExtra("training",false));
          }
        }).setNegativeButton(android.R.string.cancel, null).show();
  }

  private void applyPreviewSpeed() {
    if (previewPlayer == null || !videoPrepared) return;
    try {
      boolean wasPlaying = previewPlayer.isPlaying();
      previewPlayer.setPlaybackParams(previewPlayer.getPlaybackParams().setSpeed(previewSpeed));
      if (!wasPlaying && previewPlayer.isPlaying()) previewPlayer.pause();
    } catch (IllegalStateException | IllegalArgumentException unsupported) {
      android.widget.Toast.makeText(this, "当前视频不支持该播放速度", android.widget.Toast.LENGTH_SHORT).show();
    }
  }

  private final class ImagePagerAdapter
      extends RecyclerView.Adapter<ImagePagerAdapter.ImagePageViewHolder> {
    private final List<String> sources;

    private ImagePagerAdapter(List<String> sources) {
      this.sources = sources == null ? List.of() : List.copyOf(sources);
    }

    @NonNull
    @Override
    public ImagePageViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      View view =
          LayoutInflater.from(parent.getContext())
              .inflate(R.layout.item_preview_image_page, parent, false);
      return new ImagePageViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ImagePageViewHolder holder, int position) {
      holder.motionView.setVisibility(View.GONE);
      holder.message.setText(R.string.dfp_preview_loading);
      holder.message.setVisibility(View.VISIBLE);
      RequestCreator request = buildImageRequest(sources.get(position));
      if (request == null) {
        Picasso.get().cancelRequest(holder.imageView);
        holder.imageView.setImageDrawable(null);
        holder.message.setText(R.string.dfp_preview_missing);
        return;
      }
      request.into(holder.imageView, new com.squareup.picasso.Callback() {
        @Override public void onSuccess() { holder.message.setVisibility(View.GONE); }
        @Override public void onError(Exception failure) {
          holder.message.setText(com.hhst.dydownloader.util.MediaThumbnails.errorMessage(failure));
          holder.message.setVisibility(View.VISIBLE);
        }
      });
    }

    @Override public void onViewRecycled(@NonNull ImagePageViewHolder holder) {
      Picasso.get().cancelRequest(holder.imageView);
      super.onViewRecycled(holder);
    }

    @Override
    public int getItemCount() {
      return sources.size();
    }

    final class ImagePageViewHolder extends RecyclerView.ViewHolder {
      final PhotoView imageView;
      final TextureView motionView;
      final TextView message;

      private ImagePageViewHolder(@NonNull View itemView) {
        super(itemView);
        imageView = itemView.findViewById(R.id.previewPageImage);
        motionView = itemView.findViewById(R.id.previewPageMotion);
        message = itemView.findViewById(R.id.previewPageImageError);
        imageView.setOnViewTapListener((view, x, y) -> finish());
        imageView.setOnLongClickListener(
            v -> {
              int pos = getBindingAdapterPosition();
              if (pos != RecyclerView.NO_POSITION) {
                toggleMotionPlayback(pos);
                return true;
              }
              return false;
            });
        motionView.setOnClickListener(v -> stopMotionPlayback());
      }
    }
  }
}
