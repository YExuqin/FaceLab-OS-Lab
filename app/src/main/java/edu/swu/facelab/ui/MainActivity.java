package edu.swu.facelab.ui;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Trace;
import android.provider.Settings;
import android.util.Size;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.Preview;
import androidx.camera.core.UseCaseGroup;
import androidx.camera.core.ViewPort;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import com.google.common.util.concurrent.ListenableFuture;
import edu.swu.facelab.camera.FrameConverter;
import edu.swu.facelab.core.LiveWindow;
import edu.swu.facelab.core.RunConfig;
import edu.swu.facelab.ipc.InferenceClient;
import edu.swu.facelab.storage.TemplateStore;
import edu.swu.facelab.telemetry.EventLog;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

// This course app intentionally has a Chinese UI and ASCII decimal configuration input.
@android.annotation.SuppressLint("SetTextI18n")
public final class MainActivity extends ComponentActivity {
  private static final int BACKGROUND = 0xFF0D1921;
  private static final int SURFACE = 0xFF172A34;
  private static final int TEXT = 0xFFF2F7F8;
  private static final int MUTED = 0xFF9CB5C0;
  private static final int ACCENT = 0xFF55DFC2;
  private static final int OUTLINE = 0xFF2C4652;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService analysis =
      Executors.newSingleThreadExecutor(r -> new Thread(r, "camera-analysis"));
  private final ExecutorService storage =
      Executors.newSingleThreadExecutor(r -> new Thread(r, "template-storage"));
  private final AtomicLong arrivals = new AtomicLong();
  private final LiveWindow liveWindow = new LiveWindow();
  private PreviewView preview;
  private FaceOverlay overlay;
  private TextView connectionText, identityText, liveText, metricsText, debugText, runText;
  private LinearLayout previewPage, systemPage;
  private Button permissionButton, recordButton;
  private LatencyChart chart;
  private CheckBox dualOption, int8Option;
  private Spinner threadOption, capacityOption, sizeOption, scenarioOption;
  private EditText similarityOption, liveOption;
  private volatile RunConfig config;
  private volatile InferenceClient client;
  private ProcessCameraProvider camera;
  private ImageAnalysis imageAnalysis;
  private TemplateStore templates;
  private EventLog log;
  private boolean started, recording, liveStable;
  private long lastResultMs,
      recordStart,
      lastDisplayId,
      frameTime,
      lastResource,
      processedAtLastTick,
      tickTime;
  private float[] latestFeature;
  private float latestLiveScore = -1;
  private long callbackCount, jankGaps;
  private double fps, lastE2e;
  private volatile String runId = "preview", scenario = "unlabelled";
  private ActivityResultLauncher<String> permission;

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    getWindow().setStatusBarColor(BACKGROUND);
    getWindow().setNavigationBarColor(BACKGROUND);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
        .setAppearanceLightStatusBars(false);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
        .setAppearanceLightNavigationBars(false);
    log = new EventLog(this, "main");
    config = loadConfig();
    templates = new TemplateStore(this);
    permission =
        registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            granted -> {
              if (granted) startCamera();
              else showPermissionDenied();
            });
    buildUi();
    storage.execute(
        () -> {
          try {
            templates.load();
          } catch (Exception e) {
            main.post(() -> error("模板读取失败，请在系统页清空应用数据后重新注册：" + e.getMessage()));
          }
        });
    log.event(
        "device",
        0,
        Map.of(
            "model",
            Build.MODEL,
            "manufacturer",
            Build.MANUFACTURER,
            "sdk",
            Build.VERSION.SDK_INT,
            "release",
            Build.VERSION.RELEASE,
            "abis",
            Arrays.toString(Build.SUPPORTED_ABIS),
            "app_version",
            edu.swu.facelab.BuildConfig.VERSION_NAME,
            "config",
            config.label()));
  }

  private void buildUi() {
    LinearLayout root = column();
    root.setBackgroundColor(BACKGROUND);
    root.setFitsSystemWindows(true);
    setContentView(root);
    LinearLayout header = column();
    header.setPadding(dp(20), dp(14), dp(20), dp(14));
    header.setBackgroundColor(BACKGROUND);
    TextView title = text("FaceLab", 25, Color.WHITE, true);
    LinearLayout brand = row();
    brand.setGravity(Gravity.CENTER_VERTICAL);
    brand.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    TextView offline = text("●  离线运行", 11, ACCENT, false);
    offline.setPadding(dp(12), dp(7), dp(12), dp(7));
    offline.setBackground(rounded(SURFACE, 20, OUTLINE));
    brand.addView(offline);
    header.addView(brand);
    TextView subtitle = text("端侧人脸分析  /  操作系统综合实验", 12, MUTED, false);
    header.addView(subtitle);
    root.addView(header);
    LinearLayout tabs = row();
    tabs.setPadding(dp(12), 0, dp(12), dp(8));
    Button previewTab = button("识别预览"), systemTab = button("系统与实验");
    styleButton(previewTab, true);
    tabs.addView(previewTab, weight());
    tabs.addView(systemTab, weight());
    root.addView(tabs);
    FrameLayout pages = new FrameLayout(this);
    root.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
    previewPage = column();
    boolean landscape =
        getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    if (landscape) previewPage.setOrientation(LinearLayout.HORIZONTAL);
    pages.addView(previewPage, new FrameLayout.LayoutParams(-1, -1));
    FrameLayout viewfinder = new FrameLayout(this);
    viewfinder.setBackground(rounded(0xFF071218, 20, OUTLINE));
    viewfinder.setClipToOutline(true);
    previewPage.addView(
        viewfinder,
        landscape
            ? new LinearLayout.LayoutParams(0, -1, 1)
            : new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout.LayoutParams cameraLayout =
        (LinearLayout.LayoutParams) viewfinder.getLayoutParams();
    cameraLayout.setMargins(dp(16), dp(4), dp(16), dp(12));
    preview = new PreviewView(this);
    preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
    preview.setScaleType(PreviewView.ScaleType.FIT_CENTER);
    viewfinder.addView(preview, new FrameLayout.LayoutParams(-1, -1));
    overlay = new FaceOverlay(this);
    viewfinder.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
    TextView cameraLabel = text("前置摄像头", 11, TEXT, false);
    cameraLabel.setPadding(dp(10), dp(4), dp(10), dp(4));
    cameraLabel.setBackground(rounded(0xCC172A34, 14, 0));
    FrameLayout.LayoutParams cameraLabelLayout =
        new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
    cameraLabelLayout.setMargins(dp(12), dp(12), 0, 0);
    viewfinder.addView(cameraLabel, cameraLabelLayout);
    permissionButton = button("允许使用前置摄像头");
    styleButton(permissionButton, true);
    FrameLayout.LayoutParams permissionLayout =
        new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
    viewfinder.addView(permissionButton, permissionLayout);
    permissionButton.setOnClickListener(
        v -> {
          if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            startCamera();
          else permission.launch(Manifest.permission.CAMERA);
        });
    LinearLayout information = column();
    ScrollView infoScroll = new ScrollView(this);
    infoScroll.setFillViewport(true);
    infoScroll.addView(information);
    previewPage.addView(
        infoScroll,
        landscape
            ? new LinearLayout.LayoutParams(0, -1, 1)
            : new LinearLayout.LayoutParams(-1, -2));
    LinearLayout results = column();
    results.setPadding(dp(16), dp(12), dp(16), dp(12));
    results.setBackground(rounded(SURFACE, 18, OUTLINE));
    identityText = text("等待前置摄像头", 21, TEXT, true);
    liveText = text("保持单人脸、正视镜头", 14, MUTED, false);
    metricsText = text("检测 —   活体 —   识别 —", 12, MUTED, false);
    connectionText = text("模型加载中", 11, MUTED, false);
    results.addView(identityText);
    results.addView(liveText);
    results.addView(metricsText);
    results.addView(connectionText);
    LinearLayout.LayoutParams resultLayout = new LinearLayout.LayoutParams(-1, -2);
    resultLayout.setMargins(dp(16), 0, dp(16), 0);
    information.addView(results, resultLayout);
    LinearLayout actions = row();
    actions.setPadding(dp(12), dp(8), dp(12), dp(12));
    Button register = button("注册身份"), delete = button("删除模板");
    styleButton(register, true);
    actions.addView(register, weight());
    actions.addView(delete, weight());
    information.addView(actions);
    register.setOnClickListener(v -> register());
    delete.setOnClickListener(v -> delete());
    ScrollView scroll = new ScrollView(this);
    scroll.setBackgroundColor(BACKGROUND);
    systemPage = column();
    systemPage.setPadding(dp(18), dp(12), dp(18), dp(18));
    scroll.addView(systemPage);
    scroll.setVisibility(View.GONE);
    pages.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
    previewTab.setOnClickListener(
        v -> {
          previewPage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
          styleButton(previewTab, true);
          styleButton(systemTab, false);
          scroll.setVisibility(View.GONE);
        });
    systemTab.setOnClickListener(
        v -> {
          // Keep the preview surface laid out while the opaque system page covers it.
          // GONE during camera startup can prevent SurfaceRequest completion.
          previewPage.setImportantForAccessibility(
              View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
          styleButton(previewTab, false);
          styleButton(systemTab, true);
          scroll.setVisibility(View.VISIBLE);
        });
    systemPage.addView(text("运行状态", 19, TEXT, true));
    debugText = text("等待模型连接", 13, MUTED, false);
    debugText.setTypeface(Typeface.MONOSPACE);
    debugText.setTextSize(12);
    debugText.setLineSpacing(dp(3), 1f);
    debugText.setPadding(dp(14), dp(14), dp(14), dp(14));
    debugText.setBackground(rounded(SURFACE, 16, OUTLINE));
    systemPage.addView(debugText);
    systemPage.addView(text("端到端时延 · 最近60帧", 12, MUTED, false));
    chart = new LatencyChart(this);
    chart.setBackground(rounded(SURFACE, 14, OUTLINE));
    systemPage.addView(chart, new LinearLayout.LayoutParams(-1, dp(74)));
    systemPage.addView(text("对照配置", 19, TEXT, true));
    dualOption = new CheckBox(this);
    dualOption.setText("独立 AI 进程（关闭即单进程）");
    dualOption.setChecked(config.dualProcess);
    systemPage.addView(dualOption);
    threadOption =
        spinner(
            "ORT 每模型推理线程",
            new String[] {"1", "2", "4"},
            config.threads == 1 ? 0 : config.threads == 2 ? 1 : 2);
    capacityOption =
        spinner(
            "在途任务上限（1=及时丢帧，8=排队对照）",
            new String[] {"1", "2", "8"},
            config.capacity == 1 ? 0 : config.capacity == 2 ? 1 : 2);
    sizeOption =
        spinner("SCRFD 输入边长", new String[] {"320", "640"}, config.detectorSize == 320 ? 0 : 1);
    int8Option = new CheckBox(this);
    int8Option.setText("EdgeFace 动态 INT8（MatMul/Gemm）");
    int8Option.setChecked(config.int8);
    systemPage.addView(int8Option);
    similarityOption = number("身份余弦阈值（需按教学数据校准）", config.similarityThreshold);
    liveOption = number("活体分数阈值（需按设备校准）", config.liveThreshold);
    Button apply = button("应用配置并重新加载模型");
    styleButton(apply, true);
    systemPage.addView(apply);
    apply.setOnClickListener(v -> applyConfig());
    systemPage.addView(text("实验记录", 19, TEXT, true));
    scenarioOption =
        spinner(
            "场景标签",
            new String[] {
              "unlabelled",
              "emulator_replay",
              "live_known",
              "live_unknown",
              "print",
              "screen_photo",
              "screen_video"
            },
            0);
    runText = text("未开始记录；原始事件始终保存在应用私有目录。", 12, MUTED, false);
    systemPage.addView(runText);
    recordButton = button("开始一次30秒记录");
    styleButton(recordButton, true);
    systemPage.addView(recordButton);
    recordButton.setOnClickListener(
        v -> {
          if (recording) stopRecord();
          else startRecord();
        });
    Button crash = button("模拟 AI 服务意外终止");
    systemPage.addView(crash);
    crash.setOnClickListener(
        v -> {
          InferenceClient current = client;
          if (current != null) current.crashService();
        });
    systemPage.addView(
        text("仅离线教学使用。模板在本机加密保存，可删除。应用没有网络权限。活体分数不是安全认证；阈值和误判须在真实场景记录。", 12, MUTED, false));
  }

  private void startClient() {
    resetIdentity();
    processedAtLastTick = 0;
    tickTime = SystemClock.elapsedRealtime();
    fps = 0;
    lastE2e = 0;
    if (client != null) client.close();
    client =
        new InferenceClient(
            this,
            config,
            log,
            new InferenceClient.Listener() {
              @Override
              public void onState(String state, int aiPid) {
                connectionText.setText(
                    state + "  ·  UI PID " + android.os.Process.myPid() + " / AI PID " + aiPid);
              }

              @Override
              public void onResult(Bundle result) {
                display(result);
              }

              @Override
              public void onError(String text) {
                resetIdentity();
                identityText.setText("暂未获得有效结果");
                liveText.setText(text);
              }
            });
  }

  @Override
  protected void onStart() {
    super.onStart();
    started = true;
    frameTime = 0;
    startClient();
    preview.post(this::startCamera);
    tickTime = SystemClock.elapsedRealtime();
    main.post(tick);
    Choreographer.getInstance().postFrameCallback(frameCallback);
  }

  @Override
  protected void onStop() {
    started = false;
    stopRecord();
    main.removeCallbacks(tick);
    Choreographer.getInstance().removeFrameCallback(frameCallback);
    if (imageAnalysis != null) imageAnalysis.clearAnalyzer();
    if (camera != null) camera.unbindAll();
    if (client != null) {
      client.close();
      client = null;
    }
    resetIdentity();
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    analysis.shutdown();
    storage.shutdown();
    log.close();
    super.onDestroy();
  }

  @SuppressWarnings("deprecation")
  private void startCamera() {
    if (!started) return;
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
      permissionButton.setVisibility(View.VISIBLE);
      identityText.setText("请允许摄像头权限");
      return;
    }
    permissionButton.setVisibility(View.GONE);
    identityText.setText("正在启动前置摄像头");
    liveText.setText("保持单人脸、正视镜头");
    ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
    future.addListener(
        () -> {
          if (!started) return;
          try {
            camera = future.get();
            if (!camera.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA))
              throw new IllegalStateException("此设备没有可用的前置摄像头");
            int rotation = preview.getDisplay().getRotation();
            Preview usePreview = new Preview.Builder().setTargetRotation(rotation).build();
            usePreview.setSurfaceProvider(preview.getSurfaceProvider());
            imageAnalysis =
                new ImageAnalysis.Builder()
                    .setTargetResolution(new Size(640, 480))
                    .setTargetRotation(rotation)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build();
            imageAnalysis.setAnalyzer(
                analysis,
                image -> {
                  long arrival = SystemClock.elapsedRealtimeNanos();
                  arrivals.incrementAndGet();
                  InferenceClient current = client;
                  InferenceClient.Ticket ticket = null;
                  try {
                    ticket = current == null ? null : current.reserve();
                    log.event(
                        "frame_callback",
                        ticket == null ? 0 : ticket.id,
                        Map.of(
                            "config",
                            config.label(),
                            "run_id",
                            runId,
                            "arrival_ns",
                            arrival,
                            "sensor_timestamp_ns",
                            image.getImageInfo().getTimestamp(),
                            "admitted",
                            ticket != null));
                    if (ticket == null) return;
                    Trace.beginSection("FaceLab.convert");
                    byte[] jpeg;
                    try {
                      jpeg = FrameConverter.jpeg(image);
                    } finally {
                      Trace.endSection();
                    }
                    log.event("frame_converted", ticket.id, Map.of("bytes", jpeg.length));
                    current.submit(ticket, jpeg, arrival, image.getImageInfo().getTimestamp());
                    ticket = null;
                  } catch (Exception error) {
                    log.event(
                        "camera_error",
                        ticket == null ? 0 : ticket.id,
                        Map.of("error", String.valueOf(error.getMessage())));
                  } finally {
                    if (ticket != null) ticket.close();
                    image.close();
                  }
                });
            camera.unbindAll();
            UseCaseGroup.Builder group =
                new UseCaseGroup.Builder().addUseCase(usePreview).addUseCase(imageAnalysis);
            ViewPort viewport = preview.getViewPort();
            if (viewport != null) group.setViewPort(viewport);
            camera.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, group.build());
            log.event("camera_bound", 0, Map.of("rotation", rotation));
          } catch (Exception e) {
            error("摄像头启动失败: " + e.getMessage());
            permissionButton.setVisibility(View.VISIBLE);
          }
        },
        ContextCompat.getMainExecutor(this));
  }

  private void showPermissionDenied() {
    identityText.setText("摄像头权限未授予");
    liveText.setText("点击按钮重试；若已永久拒绝，请在系统设置中允许。");
    permissionButton.setVisibility(View.VISIBLE);
    permissionButton.setOnLongClickListener(
        v -> {
          startActivity(
              new Intent(
                  Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                  Uri.parse("package:" + getPackageName())));
          return true;
        });
  }

  private void display(Bundle result) {
    if (!started) return;
    long id = result.getLong("request_id");
    if (id < lastDisplayId) return;
    lastDisplayId = id;
    long now = SystemClock.elapsedRealtimeNanos();
    lastResultMs = SystemClock.elapsedRealtime();
    lastE2e = (now - result.getLong("arrival_ns")) / 1e6;
    int faces = result.getInt("face_count");
    float[] rows = result.getFloatArray("faces");
    overlay.update(rows, result.getInt("width"), result.getInt("height"));
    latestLiveScore = result.getFloat("live_score", -1);
    float cosine = -1;
    if (faces == 1 && rows != null) {
      liveStable =
          liveWindow.update(
              Arrays.copyOf(rows, 4), latestLiveScore, config.liveThreshold, lastResultMs);
      latestFeature = result.getFloatArray("embedding");
      TemplateStore.Match match =
          latestFeature == null ? null : templates.match(latestFeature, config.similarityThreshold);
      cosine = match == null ? -1 : match.score;
      identityText.setText(liveStable && match != null ? match.name : "等待活体确认");
      liveText.setText(
          String.format(
              Locale.US,
              "%s  ·  活体 %.3f  ·  余弦 %s",
              liveStable ? "活体通过" : "活体未通过 / 稳定中 " + liveWindow.samples() + "/5",
              latestLiveScore,
              match == null || match.score < 0
                  ? "—"
                  : String.format(Locale.US, "%.3f", match.score)));
    } else {
      resetIdentity();
      identityText.setText(faces == 0 ? "未检测到人脸" : "检测到多张人脸");
      liveText.setText(faces == 0 ? "请正视前置摄像头" : "请仅保留一张人脸后再注册或识别");
    }
    metricsText.setText(
        String.format(
            Locale.US,
            "检测 %.1f / 活体 %.1f / 识别 %.1f ms\n端到端 %.1f ms  ·  有效 %.1f FPS",
            result.getDouble("detect_ms"),
            result.getDouble("pad_ms"),
            result.getDouble("recognize_ms"),
            lastE2e,
            fps));
    chart.push((float) lastE2e);
    String measuredRun = result.getString("run_id", "preview");
    log.event(
        "ui_display",
        id,
        Map.of(
            "config",
            config.label(),
            "run_id",
            measuredRun,
            "e2e_ms",
            lastE2e,
            "detect_ms",
            result.getDouble("detect_ms"),
            "pad_ms",
            result.getDouble("pad_ms"),
            "recognize_ms",
            result.getDouble("recognize_ms"),
            "ipc_transport_ms",
            result.getDouble("ipc_transport_ms"),
            "queue_ms",
            result.getDouble("queue_ms"),
            "face_count",
            faces));
    log.event(
        "prediction",
        id,
        Map.of(
            "run_id",
            measuredRun,
            "live_score",
            latestLiveScore,
            "live_stable",
            liveStable,
            "templates",
            templates.names().size(),
            "config",
            config.label(),
            "cosine",
            cosine,
            "recognition_accept",
            cosine >= config.similarityThreshold,
            "face_count",
            faces));
  }

  private void resetIdentity() {
    liveWindow.reset();
    latestFeature = null;
    liveStable = false;
    latestLiveScore = -1;
    if (overlay != null) overlay.clear();
  }

  private void register() {
    if (!liveStable
        || latestFeature == null
        || SystemClock.elapsedRealtime() - lastResultMs > 1500) {
      error("注册需要当前单人脸并通过连续帧活体确认");
      return;
    }
    float[] feature = latestFeature.clone();
    LinearLayout content = column();
    content.setPadding(dp(20), 0, dp(20), 0);
    EditText name = new EditText(this);
    name.setHint("本地身份名称（1至24字）");
    content.addView(name);
    CheckBox consent = new CheckBox(this);
    consent.setText("本人同意在本机保存人脸特征用于课程实验，可随时删除");
    content.addView(consent);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("注册本地身份")
            .setView(content)
            .setNegativeButton("取消", null)
            .setPositiveButton("注册", null)
            .create();
    dialog.setOnShowListener(
        v ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    button -> {
                      if (!consent.isChecked()) {
                        error("请先确认本人同意");
                        return;
                      }
                      String label = name.getText().toString().trim();
                      if (templates.names().contains(label)) {
                        new AlertDialog.Builder(this)
                            .setTitle("同名模板已存在")
                            .setMessage("是否用本次特征覆盖？")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("确认覆盖", (d, w) -> saveTemplate(label, feature, true))
                            .show();
                      } else saveTemplate(label, feature, false);
                      dialog.dismiss();
                    }));
    dialog.show();
  }

  private void saveTemplate(String name, float[] feature, boolean replace) {
    storage.execute(
        () -> {
          try {
            templates.register(name, feature, replace, config.similarityThreshold);
            main.post(() -> error("本地模板已保存"));
            log.event(
                "template_saved", 0, Map.of("count", templates.names().size(), "consent", true));
          } catch (Exception e) {
            main.post(() -> error(e.getMessage()));
          }
        });
  }

  private void delete() {
    List<String> names = templates.names();
    if (names.isEmpty()) {
      error("暂无本地模板");
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle("删除本地模板")
        .setItems(
            names.toArray(new String[0]),
            (dialog, index) ->
                new AlertDialog.Builder(this)
                    .setTitle("确认删除")
                    .setMessage(names.get(index))
                    .setNegativeButton("取消", null)
                    .setPositiveButton(
                        "删除",
                        (d, w) ->
                            storage.execute(
                                () -> {
                                  try {
                                    templates.delete(names.get(index));
                                    main.post(
                                        () -> {
                                          resetIdentity();
                                          error("模板已删除");
                                        });
                                  } catch (Exception e) {
                                    main.post(() -> error(e.getMessage()));
                                  }
                                }))
                    .show())
        .show();
  }

  private void applyConfig() {
    try {
      RunConfig next =
          new RunConfig(
              dualOption.isChecked(),
              Integer.parseInt(threadOption.getSelectedItem().toString()),
              Integer.parseInt(capacityOption.getSelectedItem().toString()),
              Integer.parseInt(sizeOption.getSelectedItem().toString()),
              int8Option.isChecked(),
              Float.parseFloat(similarityOption.getText().toString()),
              Float.parseFloat(liveOption.getText().toString()));
      stopRecord();
      config = next;
      saveConfig();
      lastDisplayId = 0;
      startClient();
      log.event("configuration", 0, Map.of("config", config.label()));
    } catch (IllegalArgumentException e) {
      error("请检查阈值和配置；阈值应在0至1之间");
    }
  }

  private RunConfig loadConfig() {
    SharedPreferences p = getPreferences(MODE_PRIVATE);
    try {
      return new RunConfig(
          p.getBoolean("dual", true),
          p.getInt("threads", 2),
          p.getInt("capacity", 1),
          p.getInt("size", 320),
          p.getBoolean("int8", false),
          p.getFloat("similarity", .65f),
          p.getFloat("live", .8f));
    } catch (IllegalArgumentException e) {
      return RunConfig.defaults();
    }
  }

  private void saveConfig() {
    getPreferences(MODE_PRIVATE)
        .edit()
        .putBoolean("dual", config.dualProcess)
        .putInt("threads", config.threads)
        .putInt("capacity", config.capacity)
        .putInt("size", config.detectorSize)
        .putBoolean("int8", config.int8)
        .putFloat("similarity", config.similarityThreshold)
        .putFloat("live", config.liveThreshold)
        .apply();
  }

  private void startRecord() {
    InferenceClient current = client;
    if (current == null || !current.isReady()) {
      error("请等待模型就绪");
      return;
    }
    recording = true;
    scenario = scenarioOption.getSelectedItem().toString();
    runId = "run-" + System.currentTimeMillis();
    current.runId = runId;
    recordStart = SystemClock.elapsedRealtime();
    recordButton.setText("结束本次记录");
    log.event(
        "run_start",
        0,
        Map.of(
            "run_id",
            runId,
            "scenario",
            scenario,
            "config",
            config.label(),
            "similarity_threshold",
            config.similarityThreshold,
            "live_threshold",
            config.liveThreshold));
  }

  private void stopRecord() {
    if (!recording) return;
    log.event(
        "run_end",
        0,
        Map.of(
            "run_id",
            runId,
            "config",
            config.label(),
            "duration_ms",
            SystemClock.elapsedRealtime() - recordStart));
    recording = false;
    runText.setText("记录已保存：" + runId);
    runId = "preview";
    scenario = "unlabelled";
    if (client != null) client.runId = runId;
    recordButton.setText("开始一次30秒记录");
  }

  private final Runnable tick =
      new Runnable() {
        @Override
        public void run() {
          if (!started) return;
          long now = SystemClock.elapsedRealtime();
          InferenceClient current = client;
          if (current != null) {
            fps =
                (current.processed.get() - processedAtLastTick)
                    * 1000.0
                    / Math.max(1, now - tickTime);
            processedAtLastTick = current.processed.get();
            tickTime = now;
            debugText.setText(
                String.format(
                    Locale.US,
                    "UI PID %d  /  AI PID %d\n"
                        + "%s\n"
                        + "%s\n"
                        + "UI: main · 分析: camera-analysis\n"
                        + "AI: %s · ORT intra=%d\n"
                        + "许可 %d/%d · 在途 %d\n"
                        + "已处理 %d · 已丢弃 %d · 错误 %d\n"
                        + "IPC 请求 %d · 传输估计 %.2f ms\n"
                        + "有效 FPS %.1f · E2E %.1f ms\n"
                        + "UI 回调间隔>32ms: %d/%d",
                    android.os.Process.myPid(),
                    current.aiPid,
                    current.state,
                    config.label(),
                    config.dualProcess ? "ai-service" : "ai-local",
                    config.threads,
                    current.gate.available(),
                    config.capacity,
                    current.gate.inFlight(),
                    current.processed.get(),
                    current.gate.dropped.get(),
                    current.errors.get(),
                    current.ipcCalls.get(),
                    current.ipcRoundTripMs,
                    fps,
                    lastE2e,
                    jankGaps,
                    callbackCount));
          }
          if (now - lastResource > 1000) {
            lastResource = now;
            log.resource(config.label(), runId);
            if (current != null)
              log.event(
                  "runtime_state",
                  0,
                  Map.of(
                      "config",
                      config.label(),
                      "run_id",
                      runId,
                      "available",
                      current.gate.available(),
                      "in_flight",
                      current.gate.inFlight(),
                      "processed",
                      current.processed.get(),
                      "dropped",
                      current.gate.dropped.get(),
                      "ui_frames",
                      callbackCount,
                      "ui_gap_count",
                      jankGaps,
                      "camera_callbacks",
                      arrivals.get()));
          }
          if (lastResultMs > 0 && now - lastResultMs > 1500) {
            resetIdentity();
            identityText.setText("结果已过期，等待新画面");
          }
          if (recording) {
            long elapsed = now - recordStart;
            runText.setText(runId + "  ·  " + scenario + "  ·  " + elapsed / 1000 + "/30 秒");
            if (elapsed >= 30000) stopRecord();
          }
          main.postDelayed(this, 500);
        }
      };
  private final Choreographer.FrameCallback frameCallback =
      new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long time) {
          if (!started) return;
          callbackCount++;
          if (frameTime != 0 && time - frameTime > 32_000_000) {
            jankGaps++;
            log.event(
                "ui_frame_gap",
                0,
                Map.of(
                    "run_id", runId, "config", config.label(), "gap_ms", (time - frameTime) / 1e6));
          }
          frameTime = time;
          Choreographer.getInstance().postFrameCallback(this);
        }
      };

  private void error(String text) {
    Toast.makeText(this, text == null ? "操作失败" : text, Toast.LENGTH_LONG).show();
  }

  private int dp(int value) {
    return (int) (value * getResources().getDisplayMetrics().density + .5f);
  }

  private LinearLayout column() {
    LinearLayout layout = new LinearLayout(this);
    layout.setOrientation(LinearLayout.VERTICAL);
    return layout;
  }

  private LinearLayout row() {
    LinearLayout layout = new LinearLayout(this);
    layout.setOrientation(LinearLayout.HORIZONTAL);
    return layout;
  }

  private LinearLayout.LayoutParams weight() {
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1);
    params.setMargins(dp(4), dp(2), dp(4), dp(2));
    return params;
  }

  private TextView text(String content, int size, int color, boolean bold) {
    TextView v = new TextView(this);
    v.setText(content);
    v.setTextSize(size);
    v.setTextColor(color);
    v.setPadding(0, dp(3), 0, dp(3));
    if (bold) v.setTypeface(null, Typeface.BOLD);
    return v;
  }

  private GradientDrawable rounded(int fill, int radius, int stroke) {
    GradientDrawable background = new GradientDrawable();
    background.setColor(fill);
    background.setCornerRadius(dp(radius));
    if (stroke != 0) background.setStroke(dp(1), stroke);
    return background;
  }

  private void styleButton(Button button, boolean primary) {
    button.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(0x3355DFC2),
            rounded(primary ? ACCENT : SURFACE, 14, primary ? 0 : OUTLINE),
            null));
    button.setTextColor(primary ? BACKGROUND : TEXT);
  }

  private Button button(String label) {
    Button v = new Button(this);
    v.setText(label);
    v.setTextSize(14);
    v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    v.setAllCaps(false);
    v.setStateListAnimator(null);
    v.setElevation(0);
    v.setMinHeight(dp(48));
    v.setPadding(dp(12), dp(8), dp(12), dp(8));
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(48));
    params.setMargins(0, dp(7), 0, dp(7));
    v.setLayoutParams(params);
    styleButton(v, false);
    return v;
  }

  private Spinner spinner(String label, String[] choices, int selected) {
    systemPage.addView(text(label, 12, MUTED, false));
    Spinner v = new Spinner(this);
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, choices);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    v.setBackground(rounded(SURFACE, 12, OUTLINE));
    v.setPadding(dp(12), 0, dp(8), 0);
    v.setAdapter(adapter);
    v.setSelection(selected);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(46));
    params.setMargins(0, dp(3), 0, dp(10));
    systemPage.addView(v, params);
    return v;
  }

  private EditText number(String label, float value) {
    systemPage.addView(text(label, 12, MUTED, false));
    EditText v = new EditText(this);
    v.setInputType(
        android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
    v.setText(Float.toString(value));
    v.setTextSize(14);
    v.setTextColor(TEXT);
    v.setBackground(rounded(SURFACE, 12, OUTLINE));
    v.setPadding(dp(14), dp(8), dp(14), dp(8));
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(48));
    params.setMargins(0, dp(3), 0, dp(10));
    systemPage.addView(v, params);
    return v;
  }
}
