package edu.swu.facelab.ui;

import android.Manifest;
import android.app.AlertDialog;
import android.app.Dialog;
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
import android.view.Window;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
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
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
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
  private static final int BACKGROUND = 0xFFF5F7F6;
  private static final int SURFACE = 0xFFFFFFFF;
  private static final int TEXT = 0xFF182D2A;
  private static final int MUTED = 0xFF73817D;
  private static final int ACCENT = 0xFF167A68;
  private static final int OUTLINE = 0xFFE3E9E6;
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
  private LinearLayout identityList, configBody;
  private ScrollView identityPage, systemScroll;
  private TextView pageTitle, statusChip, resultHint, identityCount, e2eValue, fpsValue, queueValue;
  private Button enrollButton;
  private final LinearLayout[] navItems = new LinearLayout[3];
  private final AppIcon[] navIcons = new AppIcon[3];
  private final TextView[] navLabels = new TextView[3];
  private int selectedPage;
  private boolean showLandmarks;
  private final androidx.activity.OnBackPressedCallback pageBack =
      new androidx.activity.OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
          selectPage(0);
        }
      };
  private Switch dualOption, int8Option;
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
    WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
    getWindow().setStatusBarColor(Color.TRANSPARENT);
    getWindow().setNavigationBarColor(Color.TRANSPARENT);
    if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
        .setAppearanceLightStatusBars(true);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
        .setAppearanceLightNavigationBars(true);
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
    getOnBackPressedDispatcher().addCallback(this, pageBack);
    if (saved != null) selectPage(saved.getInt("page", 0));
    storage.execute(
        () -> {
          try {
            templates.load();
            main.post(this::refreshIdentities);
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
    setContentView(root);
    ViewCompat.setOnApplyWindowInsetsListener(
        root,
        (view, insets) -> {
          Insets safe =
              insets.getInsets(
                  WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
          view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
          return insets;
        });
    ViewCompat.requestApplyInsets(root);
    boolean landscape =
        getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    LinearLayout header = row();
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(dp(24), 0, dp(20), 0);
    pageTitle = text("FaceLab", 24, TEXT, true);
    pageTitle.setLetterSpacing(-.025f);
    header.addView(pageTitle, new LinearLayout.LayoutParams(0, -2, 1));
    LinearLayout privacy = row();
    privacy.setGravity(Gravity.CENTER_VERTICAL);
    privacy.setPadding(dp(10), dp(6), dp(10), dp(6));
    privacy.setBackground(rounded(0xFFE7F1ED, 20, 0));
    privacy.addView(
        new AppIcon(this, "shield", ACCENT), new LinearLayout.LayoutParams(dp(15), dp(15)));
    TextView privacyLabel = text(" 本机处理", 11, ACCENT, true);
    privacy.addView(privacyLabel);
    header.addView(privacy);
    root.addView(header, new LinearLayout.LayoutParams(-1, dp(landscape ? 44 : 58)));

    FrameLayout pages = new FrameLayout(this);
    root.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
    previewPage = column();
    previewPage.setPadding(dp(20), dp(4), dp(20), dp(8));
    if (landscape) previewPage.setOrientation(LinearLayout.HORIZONTAL);
    pages.addView(previewPage, new FrameLayout.LayoutParams(-1, -1));
    LinearLayout cameraColumn = column();
    TextView guide = text("面向镜头，识别自动开始", 13, MUTED, false);
    guide.setPadding(dp(4), 0, 0, dp(12));
    cameraColumn.addView(guide);
    FrameLayout viewfinder = new FrameLayout(this);
    viewfinder.setBackground(rounded(0xFF102A25, 28, 0));
    viewfinder.setClipToOutline(true);
    cameraColumn.addView(viewfinder, new LinearLayout.LayoutParams(-1, 0, 1));
    previewPage.addView(
        cameraColumn,
        landscape
            ? new LinearLayout.LayoutParams(0, -1, 1.15f)
            : new LinearLayout.LayoutParams(-1, 0, 1));
    preview = new PreviewView(this);
    preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
    preview.setScaleType(PreviewView.ScaleType.FIT_CENTER);
    viewfinder.addView(preview, new FrameLayout.LayoutParams(-1, -1));
    overlay = new FaceOverlay(this);
    viewfinder.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
    TextView cameraLabel = text("●  前置相机", 11, Color.WHITE, false);
    cameraLabel.setPadding(dp(12), dp(7), dp(12), dp(7));
    cameraLabel.setBackground(rounded(0x99202D29, 20, 0));
    FrameLayout.LayoutParams cameraLabelLayout =
        new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
    cameraLabelLayout.setMargins(dp(14), dp(14), 0, 0);
    viewfinder.addView(cameraLabel, cameraLabelLayout);
    View landmarks = iconButton("scan", "显示关键点", Color.WHITE, 0x99202D29);
    FrameLayout.LayoutParams landmarkLayout =
        new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.END);
    landmarkLayout.setMargins(0, dp(8), dp(8), 0);
    viewfinder.addView(landmarks, landmarkLayout);
    landmarks.setOnClickListener(
        v -> {
          showLandmarks = !showLandmarks;
          overlay.setDetails(showLandmarks);
          landmarks.setContentDescription(showLandmarks ? "隐藏关键点" : "显示关键点");
          landmarks.setSelected(showLandmarks);
        });
    permissionButton = button("开启前置摄像头");
    styleButton(permissionButton, true);
    viewfinder.addView(permissionButton, new FrameLayout.LayoutParams(-2, dp(50), Gravity.CENTER));
    permissionButton.setOnClickListener(
        v -> {
          if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            startCamera();
          else permission.launch(Manifest.permission.CAMERA);
        });

    LinearLayout result = column();
    result.setGravity(Gravity.CENTER_VERTICAL);
    result.setPadding(dp(4), dp(18), dp(4), dp(4));
    LinearLayout caption = row();
    caption.setGravity(Gravity.CENTER_VERTICAL);
    caption.addView(text("识别结果", 12, MUTED, false), new LinearLayout.LayoutParams(0, -2, 1));
    statusChip = text("等待画面", 11, MUTED, true);
    statusChip.setPadding(dp(10), dp(5), dp(10), dp(5));
    statusChip.setBackground(rounded(0xFFE6ECE9, 16, 0));
    caption.addView(statusChip);
    result.addView(caption);
    identityText = text("准备识别", 27, TEXT, true);
    identityText.setMaxLines(2);
    identityText.setEllipsize(android.text.TextUtils.TruncateAt.END);
    result.addView(identityText);
    liveText = text("请将一张人脸置于画面中", 13, MUTED, false);
    result.addView(liveText);
    resultHint = text("", 11, MUTED, false);
    resultHint.setVisibility(View.GONE);
    result.addView(resultHint);
    enrollButton = button("录入当前人脸");
    styleButton(enrollButton, true);
    result.addView(enrollButton);
    enrollButton.setOnClickListener(v -> register());
    if (landscape) {
      ScrollView resultScroll = new ScrollView(this);
      resultScroll.setFillViewport(true);
      resultScroll.addView(result);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
      lp.setMargins(dp(24), 0, 0, 0);
      previewPage.addView(resultScroll, lp);
    } else previewPage.addView(result, new LinearLayout.LayoutParams(-1, -2));

    identityPage = new ScrollView(this);
    identityPage.setFillViewport(true);
    identityPage.setBackgroundColor(BACKGROUND);
    LinearLayout identityContent = column();
    identityContent.setPadding(dp(24), dp(10), dp(24), dp(24));
    identityPage.addView(identityContent);
    identityCount = text("你的本地身份库", 14, MUTED, false);
    identityContent.addView(identityCount);
    identityList = column();
    identityContent.addView(identityList, new LinearLayout.LayoutParams(-1, 0, 1));
    LinearLayout privacyNote = row();
    privacyNote.setPadding(dp(16), dp(16), dp(16), dp(16));
    privacyNote.setBackground(rounded(0xFFE8F0EC, 18, 0));
    privacyNote.addView(
        new AppIcon(this, "shield", ACCENT), new LinearLayout.LayoutParams(dp(24), dp(24)));
    TextView note = text("只保存加密特征，不保存照片。\n身份仅在本机使用，可随时删除。", 12, 0xFF49675E, false);
    LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(0, -2, 1);
    noteLp.setMargins(dp(12), 0, 0, 0);
    privacyNote.addView(note, noteLp);
    identityContent.addView(privacyNote);
    pages.addView(identityPage, new FrameLayout.LayoutParams(-1, -1));

    systemScroll = new ScrollView(this);
    systemScroll.setBackgroundColor(BACKGROUND);
    systemPage = column();
    systemPage.setPadding(dp(24), dp(8), dp(24), dp(24));
    systemScroll.addView(systemPage);
    pages.addView(systemScroll, new FrameLayout.LayoutParams(-1, -1));
    buildSystemPage();

    LinearLayout navigation = row();
    navigation.setBackgroundColor(SURFACE);
    navigation.setPadding(dp(16), dp(5), dp(16), dp(3));
    String[] labels = {"识别", "身份", "实验"};
    String[] icons = {"scan", "people", "lab"};
    for (int i = 0; i < 3; i++) {
      final int index = i;
      LinearLayout item = column();
      item.setGravity(Gravity.CENTER);
      item.setClickable(true);
      item.setFocusable(true);
      item.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(0x19167A68), rounded(Color.TRANSPARENT, 16, 0), null));
      navIcons[i] = new AppIcon(this, icons[i], MUTED);
      item.addView(navIcons[i], new LinearLayout.LayoutParams(dp(24), dp(24)));
      navLabels[i] = text(labels[i], 11, MUTED, false);
      navLabels[i].setGravity(Gravity.CENTER);
      item.addView(navLabels[i]);
      navItems[i] = item;
      item.setOnClickListener(v -> selectPage(index));
      navigation.addView(item, new LinearLayout.LayoutParams(0, dp(landscape ? 49 : 61), 1));
    }
    root.addView(navigation);
    refreshIdentities();
    selectPage(0);
  }

  private void buildSystemPage() {
    systemPage.addView(text("观察运行状态，比较不同配置", 13, MUTED, false));
    LinearLayout performance = column();
    performance.setPadding(dp(20), dp(18), dp(20), dp(16));
    performance.setBackground(rounded(0xFF153C33, 24, 0));
    performance.addView(text("端到端时延", 12, 0xFFBED1CA, false));
    e2eValue = text("— ms", 36, Color.WHITE, true);
    performance.addView(e2eValue);
    LinearLayout stats = row();
    fpsValue = text("有效帧率  — FPS", 12, 0xFFD2E3DB, false);
    queueValue = text("在途任务  0 / 1", 12, 0xFFD2E3DB, false);
    stats.addView(fpsValue, new LinearLayout.LayoutParams(0, -2, 1));
    stats.addView(queueValue);
    performance.addView(stats);
    chart = new LatencyChart(this);
    performance.addView(chart, new LinearLayout.LayoutParams(-1, dp(66)));
    performance.addView(text("最近 60 帧", 10, 0xFF9AB7AC, false));
    LinearLayout.LayoutParams panelLp = new LinearLayout.LayoutParams(-1, -2);
    panelLp.setMargins(0, dp(16), 0, dp(16));
    systemPage.addView(performance, panelLp);
    connectionText = text("模型加载中", 12, ACCENT, true);
    systemPage.addView(connectionText);
    metricsText = text("检测 —   活体 —   识别 —", 12, MUTED, false);
    systemPage.addView(metricsText);
    debugText = text("等待模型连接", 12, MUTED, false);
    debugText.setTypeface(Typeface.MONOSPACE);
    debugText.setLineSpacing(dp(3), 1);
    debugText.setPadding(dp(14), dp(14), dp(14), dp(14));
    debugText.setBackground(rounded(SURFACE, 16, 0));
    debugText.setVisibility(View.GONE);
    Button details = button("查看线程与 IPC");
    systemPage.addView(details);
    systemPage.addView(debugText);
    details.setOnClickListener(
        v -> {
          boolean open = debugText.getVisibility() != View.VISIBLE;
          debugText.setVisibility(open ? View.VISIBLE : View.GONE);
          details.setText(open ? "收起线程与 IPC" : "查看线程与 IPC");
        });
    sectionTitle("推理配置", "调整后点击应用，重新加载模型");
    configBody = column();
    configBody.setPadding(dp(16), dp(6), dp(16), dp(10));
    configBody.setBackground(rounded(SURFACE, 20, 0));
    systemPage.addView(configBody);
    dualOption = toggle("独立 AI 进程", "关闭后使用单进程", config.dualProcess);
    threadOption =
        spinner(
            "每模型线程",
            new String[] {"1", "2", "4"},
            config.threads == 1 ? 0 : config.threads == 2 ? 1 : 2);
    capacityOption =
        spinner(
            "在途任务上限",
            new String[] {"1", "2", "8"},
            config.capacity == 1 ? 0 : config.capacity == 2 ? 1 : 2);
    sizeOption = spinner("检测输入边长", new String[] {"320", "640"}, config.detectorSize == 320 ? 0 : 1);
    int8Option = toggle("INT8 量化", "EdgeFace · 动态量化", config.int8);
    similarityOption = number("身份匹配阈值", config.similarityThreshold);
    liveOption = number("活体分数阈值", config.liveThreshold);
    Button apply = button("应用配置");
    styleButton(apply, true);
    configBody.addView(apply);
    apply.setOnClickListener(v -> applyConfig());
    sectionTitle("实验记录", "为这次运行选择场景，保存 30 秒数据");
    configBody = column();
    configBody.setPadding(dp(16), dp(6), dp(16), dp(10));
    configBody.setBackground(rounded(SURFACE, 20, 0));
    systemPage.addView(configBody);
    scenarioOption =
        spinner(
            "场景",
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
    runText = text("准备就绪后开始记录", 12, MUTED, false);
    configBody.addView(runText);
    recordButton = button("开始一次30秒记录");
    styleButton(recordButton, true);
    configBody.addView(recordButton);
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
        text(
            "FaceLab  "
                + edu.swu.facelab.BuildConfig.VERSION_NAME
                + "  ·  操作系统综合实验\n仅用于离线教学，活体结果不作为安全认证。",
            11,
            MUTED,
            false));
  }

  private void selectPage(int index) {
    selectedPage = index;
    pageBack.setEnabled(index != 0);
    // Keep the CameraX surface laid out beneath the opaque secondary pages.
    previewPage.setImportantForAccessibility(
        index == 0
            ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    identityPage.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
    systemScroll.setVisibility(index == 2 ? View.VISIBLE : View.GONE);
    pageTitle.setText(index == 0 ? "FaceLab" : index == 1 ? "身份" : "实验");
    for (int i = 0; i < 3; i++) {
      navIcons[i].setColor(index == i ? ACCENT : MUTED);
      navLabels[i].setTextColor(index == i ? ACCENT : MUTED);
      navLabels[i].setTypeface(null, index == i ? Typeface.BOLD : Typeface.NORMAL);
      navItems[i].setSelected(index == i);
      navItems[i].setContentDescription(new String[] {"识别", "身份", "实验"}[i]);
    }
    if (index == 1) refreshIdentities();
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    out.putInt("page", selectedPage);
    super.onSaveInstanceState(out);
  }

  private void refreshIdentities() {
    if (identityList == null) return;
    identityList.removeAllViews();
    List<String> names = templates.names();
    identityList.setGravity(names.isEmpty() ? Gravity.CENTER : Gravity.TOP);
    identityCount.setText(names.isEmpty() ? "你的本地身份库" : names.size() + " 个身份 · 仅在本机可用");
    if (names.isEmpty()) {
      LinearLayout empty = column();
      empty.setGravity(Gravity.CENTER);
      empty.setPadding(dp(18), dp(48), dp(18), dp(48));
      FrameLayout illustration = new FrameLayout(this);
      illustration.setBackground(rounded(0xFFE2EDE7, 56, 0));
      illustration.addView(
          new AppIcon(this, "people", ACCENT),
          new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));
      empty.addView(illustration, new LinearLayout.LayoutParams(dp(104), dp(104)));
      TextView title = text("还没有录入身份", 21, TEXT, true);
      title.setGravity(Gravity.CENTER);
      title.setPadding(0, dp(24), 0, dp(8));
      empty.addView(title);
      TextView explanation = text("录入后，镜头前即可识别熟悉的面孔。", 13, MUTED, false);
      explanation.setGravity(Gravity.CENTER);
      empty.addView(explanation);
      Button add = button("去录入人脸");
      styleButton(add, true);
      empty.addView(add);
      add.setOnClickListener(v -> selectPage(0));
      identityList.addView(empty, new LinearLayout.LayoutParams(-1, -2));
    } else {
      for (String name : names) {
        LinearLayout item = row();
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(14), dp(12), dp(10), dp(12));
        item.setBackground(rounded(SURFACE, 18, 0));
        TextView avatar =
            text(
                name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT),
                21,
                ACCENT,
                true);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(rounded(0xFFE4F0EA, 16, 0));
        item.addView(avatar, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout description = column();
        description.addView(text(name, 16, TEXT, true));
        description.addView(text("本机加密保存", 11, MUTED, false));
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0, -2, 1);
        labelLp.setMargins(dp(14), 0, dp(6), 0);
        item.addView(description, labelLp);
        View remove = iconButton("trash", "删除 " + name, MUTED, Color.TRANSPARENT);
        item.addView(remove, new LinearLayout.LayoutParams(dp(48), dp(48)));
        remove.setOnClickListener(v -> confirmDelete(name));
        LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(-1, -2);
        itemLp.setMargins(0, dp(12), 0, 0);
        identityList.addView(item, itemLp);
      }
      Button add = button("添加新身份");
      identityList.addView(add);
      add.setOnClickListener(v -> selectPage(0));
    }
  }

  private View iconButton(String icon, String description, int color, int fill) {
    FrameLayout view = new FrameLayout(this);
    view.setContentDescription(description);
    view.setClickable(true);
    view.setFocusable(true);
    view.setBackground(
        new RippleDrawable(ColorStateList.valueOf(0x22167A68), rounded(fill, 24, 0), null));
    view.addView(
        new AppIcon(this, icon, color),
        new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
    return view;
  }

  private void sectionTitle(String title, String subtitle) {
    TextView heading = text(title, 18, TEXT, true);
    heading.setPadding(0, dp(18), 0, dp(4));
    systemPage.addView(heading);
    TextView sub = text(subtitle, 12, MUTED, false);
    sub.setPadding(0, 0, 0, dp(12));
    systemPage.addView(sub);
  }

  private Switch toggle(String title, String subtitle, boolean checked) {
    LinearLayout line = row();
    line.setGravity(Gravity.CENTER_VERTICAL);
    line.setPadding(0, dp(10), 0, dp(10));
    LinearLayout label = column();
    label.addView(text(title, 14, TEXT, false));
    label.addView(text(subtitle, 11, MUTED, false));
    line.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
    Switch toggle = new Switch(this);
    toggle.setContentDescription(title);
    toggle.setChecked(checked);
    toggle.setButtonTintList(ColorStateList.valueOf(ACCENT));
    line.addView(toggle, new LinearLayout.LayoutParams(dp(52), dp(48)));
    configBody.addView(line);
    return toggle;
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
      boolean known = liveStable && match != null && match.score >= config.similarityThreshold;
      identityText.setText(liveStable ? (known ? match.name : "尚未录入的面孔") : "正在确认活体");
      liveText.setText(liveStable ? (known ? "已匹配本机身份" : "录入身份，下次见面即可认出你") : "请保持正面，等待检测完成");
      statusChip.setText(liveStable ? "✓ 活体通过" : "检测中");
      statusChip.setTextColor(liveStable ? ACCENT : MUTED);
      statusChip.setBackground(rounded(liveStable ? 0xFFE0EFE7 : 0xFFE6ECE9, 16, 0));
      resultHint.setText(
          String.format(
              Locale.US,
              "活体 %.3f · 余弦 %s",
              latestLiveScore,
              match == null || match.score < 0
                  ? "—"
                  : String.format(Locale.US, "%.3f", match.score)));
    } else {
      resetIdentity();
      identityText.setText(faces == 0 ? "未检测到人脸" : "检测到多张人脸");
      liveText.setText(faces == 0 ? "请正视前置摄像头" : "请仅保留一张人脸后再录入或识别");
      statusChip.setText(faces == 0 ? "等待画面" : "多人入镜");
      statusChip.setTextColor(MUTED);
      statusChip.setBackground(rounded(0xFFE6ECE9, 16, 0));
    }
    metricsText.setText(
        String.format(
            Locale.US,
            "检测 %.1f / 活体 %.1f / 识别 %.1f ms\n活体分数 %.3f  ·  身份余弦 %s",
            result.getDouble("detect_ms"),
            result.getDouble("pad_ms"),
            result.getDouble("recognize_ms"),
            latestLiveScore,
            cosine < 0 ? "—" : String.format(Locale.US, "%.3f", cosine)));
    e2eValue.setText(String.format(Locale.US, "%.0f ms", lastE2e));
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
    if (statusChip != null) {
      statusChip.setText("等待画面");
      statusChip.setTextColor(MUTED);
      statusChip.setBackground(rounded(0xFFE6ECE9, 16, 0));
    }
  }

  private Dialog sheet(String title, String subtitle, LinearLayout content) {
    Dialog dialog = new Dialog(this);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    LinearLayout body = column();
    body.setPadding(dp(24), dp(12), dp(24), dp(24));
    body.setBackground(rounded(SURFACE, 28, 0));
    View handle = new View(this);
    handle.setBackground(rounded(0xFFD5DED9, 3, 0));
    LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(32), dp(4));
    handleLp.gravity = Gravity.CENTER_HORIZONTAL;
    handleLp.bottomMargin = dp(12);
    body.addView(handle, handleLp);
    LinearLayout heading = row();
    heading.setGravity(Gravity.CENTER_VERTICAL);
    heading.addView(text(title, 23, TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
    View close = iconButton("close", "关闭", MUTED, BACKGROUND);
    heading.addView(close, new LinearLayout.LayoutParams(dp(44), dp(44)));
    close.setOnClickListener(v -> dialog.dismiss());
    body.addView(heading);
    TextView description = text(subtitle, 13, MUTED, false);
    description.setPadding(0, dp(6), 0, dp(20));
    body.addView(description);
    body.addView(content);
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.addView(body);
    dialog.setContentView(scroll);
    Window window = dialog.getWindow();
    if (window != null) {
      window.setBackgroundDrawableResource(android.R.color.transparent);
      window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
      window.setDimAmount(.35f);
      window.setGravity(Gravity.BOTTOM);
      window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    dialog.setOnShowListener(
        v -> {
          Window shown = dialog.getWindow();
          if (shown != null) {
            int available = getResources().getDisplayMetrics().widthPixels;
            shown.setLayout(Math.min(available, dp(520)), -2);
          }
        });
    return dialog;
  }

  private void register() {
    if (!liveStable
        || latestFeature == null
        || SystemClock.elapsedRealtime() - lastResultMs > 1500) {
      error("请先让单张人脸通过活体检测");
      return;
    }
    float[] feature = latestFeature.clone();
    LinearLayout content = column();
    content.addView(text("身份名称", 12, MUTED, true));
    EditText name = new EditText(this);
    name.setHint("为这个面孔起个名字");
    name.setSingleLine(true);
    name.setTextSize(16);
    name.setTextColor(TEXT);
    name.setHintTextColor(MUTED);
    name.setPadding(dp(16), 0, dp(16), 0);
    name.setBackground(rounded(BACKGROUND, 14, OUTLINE));
    content.addView(name, new LinearLayout.LayoutParams(-1, dp(54)));
    CheckBox consent = new CheckBox(this);
    consent.setText("本人同意在本机保存人脸特征，可随时删除");
    consent.setTextSize(13);
    consent.setTextColor(MUTED);
    consent.setButtonTintList(ColorStateList.valueOf(ACCENT));
    consent.setPadding(0, dp(12), 0, dp(12));
    content.addView(consent);
    TextView validation = text("", 12, 0xFFB4483E, false);
    validation.setVisibility(View.GONE);
    content.addView(validation);
    consent.setOnCheckedChangeListener(
        (view, checked) -> {
          if (checked) validation.setVisibility(View.GONE);
        });
    Button save = button("确认录入");
    styleButton(save, true);
    content.addView(save);
    Dialog dialog = sheet("录入身份", "保存当前人脸特征，用于这台设备上的身份识别。", content);
    save.setOnClickListener(
        v -> {
          String label = name.getText().toString().trim();
          if (!consent.isChecked()) {
            validation.setText("请先勾选同意保存人脸特征");
            validation.setVisibility(View.VISIBLE);
            return;
          }
          if (label.isEmpty() || label.length() > 24) {
            name.setError("请输入 1 至 24 字的名称");
            return;
          }
          if (templates.names().contains(label)) {
            new AlertDialog.Builder(this)
                .setTitle("替换已有身份？")
                .setMessage("“" + label + "”已存在，将用当前人脸特征更新它。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认替换", (d, w) -> saveTemplate(label, feature, true))
                .show();
          } else saveTemplate(label, feature, false);
          dialog.dismiss();
        });
    dialog.show();
  }

  private void saveTemplate(String name, float[] feature, boolean replace) {
    storage.execute(
        () -> {
          try {
            templates.register(name, feature, replace, config.similarityThreshold);
            main.post(
                () -> {
                  refreshIdentities();
                  error("身份已保存");
                });
            log.event(
                "template_saved", 0, Map.of("count", templates.names().size(), "consent", true));
          } catch (Exception e) {
            main.post(() -> error(e.getMessage()));
          }
        });
  }

  private void confirmDelete(String name) {
    LinearLayout content = column();
    Button remove = button("删除身份");
    remove.setTextColor(Color.WHITE);
    remove.setBackground(
        new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), rounded(0xFFB95046, 16, 0), null));
    content.addView(remove);
    Button cancel = button("保留身份");
    content.addView(cancel);
    Dialog dialog = sheet("删除这个身份？", "“" + name + "”的人脸特征将从本机移除。之后可以重新录入。", content);
    cancel.setOnClickListener(v -> dialog.dismiss());
    remove.setOnClickListener(
        v -> {
          dialog.dismiss();
          storage.execute(
              () -> {
                try {
                  templates.delete(name);
                  main.post(
                      () -> {
                        resetIdentity();
                        refreshIdentities();
                        error("身份已删除");
                      });
                } catch (Exception e) {
                  main.post(() -> error(e.getMessage()));
                }
              });
        });
    dialog.show();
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
            fpsValue.setText(String.format(Locale.US, "有效帧率  %.1f FPS", fps));
            queueValue.setText("在途任务  " + current.gate.inFlight() + " / " + config.capacity);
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
            ColorStateList.valueOf(0x3355DFC2), rounded(primary ? ACCENT : SURFACE, 16, 0), null));
    button.setTextColor(primary ? Color.WHITE : TEXT);
  }

  private Button button(String label) {
    Button v = new Button(this);
    v.setText(label);
    v.setTextSize(15);
    v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    v.setAllCaps(false);
    v.setStateListAnimator(null);
    v.setElevation(0);
    v.setMinHeight(dp(48));
    v.setPadding(dp(12), dp(8), dp(12), dp(8));
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(52));
    params.setMargins(0, dp(14), 0, dp(4));
    v.setLayoutParams(params);
    styleButton(v, false);
    return v;
  }

  private LinearLayout formRow(String label) {
    LinearLayout line = row();
    line.setGravity(Gravity.CENTER_VERTICAL);
    line.setPadding(0, dp(4), 0, dp(4));
    line.addView(text(label, 14, TEXT, false), new LinearLayout.LayoutParams(0, -2, 1));
    configBody.addView(line);
    return line;
  }

  private Spinner spinner(String label, String[] choices, int selected) {
    LinearLayout line = formRow(label);
    Spinner v = new Spinner(this);
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, choices);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    v.setAdapter(adapter);
    v.setSelection(selected);
    v.setBackground(rounded(BACKGROUND, 10, 0));
    v.setPadding(dp(10), 0, dp(24), 0);
    v.setContentDescription(label);
    FrameLayout box = new FrameLayout(this);
    box.addView(v, new FrameLayout.LayoutParams(-1, -1));
    AppIcon arrow = new AppIcon(this, "arrow", MUTED);
    arrow.setRotation(90);
    FrameLayout.LayoutParams arrowLp =
        new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.END | Gravity.CENTER_VERTICAL);
    arrowLp.rightMargin = dp(8);
    box.addView(arrow, arrowLp);
    line.addView(box, new LinearLayout.LayoutParams(dp(label.equals("场景") ? 195 : 100), dp(48)));
    return v;
  }

  private EditText number(String label, float value) {
    LinearLayout line = formRow(label);
    EditText v = new EditText(this);
    v.setInputType(
        android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
    v.setText(Float.toString(value));
    v.setTextSize(14);
    v.setTextColor(TEXT);
    v.setGravity(Gravity.CENTER);
    v.setSelectAllOnFocus(true);
    v.setContentDescription(label);
    v.setBackground(rounded(BACKGROUND, 10, 0));
    line.addView(v, new LinearLayout.LayoutParams(dp(100), dp(48)));
    return v;
  }
}
