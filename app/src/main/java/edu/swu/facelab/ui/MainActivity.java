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
import android.view.ViewGroup;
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
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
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
import edu.swu.facelab.core.LiveAggregator;
import edu.swu.facelab.core.RunConfig;
import edu.swu.facelab.ipc.InferenceClient;
import edu.swu.facelab.storage.TemplateStore;
import edu.swu.facelab.ui.widget.SegmentedControl;
import edu.swu.facelab.ui.widget.SwipePager;
import edu.swu.facelab.ui.widget.ThemePrefs;
import edu.swu.facelab.ui.widget.Tokens;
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
  // Assigned from Tokens in onCreate so the light/dark switch can repaint without a rebuild.
  private static int BACKGROUND, SURFACE, TEXT, MUTED, ACCENT, OUTLINE, LINE, ALERT, ON_ACCENT,
      PANEL_2, OK, ORANGE;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService analysis =
      Executors.newSingleThreadExecutor(r -> new Thread(r, "camera-analysis"));
  private final ExecutorService storage =
      Executors.newSingleThreadExecutor(r -> new Thread(r, "template-storage"));
  private final AtomicLong arrivals = new AtomicLong();
  // Faces are followed by overlap instead of array index, so a reordered frame cannot mix two
  // subjects' history, and one frame alone can no longer declare a live face.
  private final LiveAggregator aggregator = new LiveAggregator();
  private PreviewView preview;
  private FaceOverlay overlay;
  private TextView connectionText, identityText, liveText, metricsText, debugText, runText;
  private View previewPage;
  private LinearLayout systemPage;
  private SwipePager pager;
  private LinearLayout navRow;
  private View navIndicator;
  private TextView tickerText;
  private LinearLayout dock;
  private View dockHandle;
  private androidx.camera.core.CameraControl cameraControl;
  private boolean frontCamera = true;
  private TextView cameraTagView;
  private float zoomRatio = 1f;
  private final TextView[] zoomChips = new TextView[3];
  /**
   * Analysis stream size. The 4.0x PAD window needs about four times the face width to be a real
   * context view, so a face wider than a quarter of this frame loses that evidence.
   */
  private static final int ANALYSIS_WIDTH = 960, ANALYSIS_HEIGHT = 720;
  private static final float[] ZOOM_RATIOS = {1f, 2f, 3f};
  private static final String[] ZOOM_LABELS = {"1×", "2×", "3×"};
  private boolean dockExpanded;
  private int dockCollapsed, dockExpandedHeight, dockDragStart;
  private float dockRawDown;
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
  private Spinner scenarioOption;
  private SegmentedControl threadSeg, capacitySeg, sizeSeg, themeSeg;
  private TextView systemMetrics;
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
    if (!edu.swu.facelab.auth.Session.isAdmin(this)) {
      startActivity(new Intent(this, LoginActivity.class));
      finish();
      return;
    }
    Tokens.apply(this);
    applyPalette();
    WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
    getWindow().setStatusBarColor(Color.TRANSPARENT);
    getWindow().setNavigationBarColor(Color.TRANSPARENT);
    if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
        .setAppearanceLightStatusBars(!Tokens.dark);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
        .setAppearanceLightNavigationBars(!Tokens.dark);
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

  private void applyPalette() {
    BACKGROUND = Tokens.BG;
    SURFACE = Tokens.PANEL;
    PANEL_2 = Tokens.PANEL_2;
    TEXT = Tokens.TEXT;
    MUTED = Tokens.DIM;
    ACCENT = Tokens.ACCENT;
    OUTLINE = Tokens.LINE;
    LINE = Tokens.LINE;
    ALERT = Tokens.ALERT;
    ON_ACCENT = Tokens.ON_ACCENT;
    OK = Tokens.OK;
    ORANGE = Tokens.ORANGE;
  }

  private void buildUi() {
    boolean landscape =
        getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    FrameLayout root = new FrameLayout(this);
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

    pager = new SwipePager(this);
    pager.addView(buildCameraPage(landscape), new FrameLayout.LayoutParams(-1, -1));
    pager.addView(buildIdentityPage(), new FrameLayout.LayoutParams(-1, -1));
    pager.addView(buildExperimentPage(), new FrameLayout.LayoutParams(-1, -1));
    pager.setListener(this::onPageChanged);
    root.addView(pager, new FrameLayout.LayoutParams(-1, -1));
    // Wrap content: the pill is 66dp tall plus its 12dp bottom inset, so a fixed 62dp
    // container used to clip the pill's top edge (and its rounded corners).
    root.addView(buildNavigation(), new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
    pager.showPage(0, false);
    refreshIdentities();
  }

  private View buildCameraPage(boolean landscape) {
    LinearLayout page = column();
    previewPage = page;
    page.setBackgroundColor(BACKGROUND);
    page.setClickable(true);

    FrameLayout viewfinder = new FrameLayout(this);
    viewfinder.setBackgroundColor(0xFF0B0D10);
    viewfinder.setClipChildren(true);
    page.setPadding(0, 0, 0, dp(88));
    // Weight keeps the viewfinder inside the page and lets the info card keep its natural height.
    LinearLayout.LayoutParams finderLp = new LinearLayout.LayoutParams(-1, 0, 1f);
    page.addView(viewfinder, finderLp);

    preview = new PreviewView(this);
    preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
    preview.setScaleType(PreviewView.ScaleType.FIT_CENTER);
    viewfinder.addView(preview, new FrameLayout.LayoutParams(-1, -1));

    overlay = new FaceOverlay(this);
    overlay.setPalette(ACCENT, ALERT, TEXT);
    overlay.setFill(false);
    viewfinder.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

    LinearLayout top = row();
    top.setPadding(dp(16), dp(12), dp(16), 0);
    TextView cameraTag = mono("FRONT CAM ⇄", 10, 0xFF4A5058);
    cameraTag.setLetterSpacing(.12f);
    cameraTag.setPadding(dp(10), dp(5), dp(10), dp(5));
    cameraTag.setBackground(rounded(0xE6FFFFFF, 12, 0));
    cameraTag.setContentDescription("切换前后摄像头");
    cameraTag.setOnClickListener(v -> switchCamera());
    cameraTagView = cameraTag;
    top.addView(cameraTag);
    top.addView(new View(this), new LinearLayout.LayoutParams(0, -2, 1));
    tickerText = mono("E2E —  ·  — FPS", 10, 0xFF4A5058);
    tickerText.setGravity(Gravity.END);
    tickerText.setPadding(dp(10), dp(5), dp(10), dp(5));
    tickerText.setBackground(rounded(0xE6FFFFFF, 12, 0));
    top.addView(tickerText);
    viewfinder.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

    LinearLayout zoomBar = column();
    zoomBar.setGravity(Gravity.CENTER);
    for (int z = 0; z < ZOOM_RATIOS.length; z++) {
      final int zi = z;
      TextView chip = mono(ZOOM_LABELS[z], 11, 0xFF4A5058);
      chip.setGravity(Gravity.CENTER);
      chip.setBackground(rounded(0xE6FFFFFF, 12, 0));
      chip.setOnClickListener(v -> applyZoom(ZOOM_RATIOS[zi]));
      LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(dp(44), dp(32));
      chipLp.setMargins(0, 0, 0, dp(8));
      zoomBar.addView(chip, chipLp);
      zoomChips[z] = chip;
    }
    FrameLayout.LayoutParams zoomLp =
        new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
    zoomLp.setMargins(0, dp(62), dp(12), 0);
    viewfinder.addView(zoomBar, zoomLp);

    View landmarks = iconButton("scan", "显示关键点", TEXT, 0x33000000);
    FrameLayout.LayoutParams landmarkLayout =
        new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM | Gravity.END);
    landmarkLayout.setMargins(0, 0, dp(12), dp(12));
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
    viewfinder.addView(permissionButton, new FrameLayout.LayoutParams(-2, dp(46), Gravity.CENTER));
    permissionButton.setOnClickListener(
        v -> {
          if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            startCamera();
          else permission.launch(Manifest.permission.CAMERA);
        });

    dock = column();
    dock.setBackground(dockShape());
    dock.setElevation(dp(8));
    dock.setPadding(dp(18), dp(4), dp(18), dp(10));

    dockHandle = new View(this);
    dockHandle.setBackground(rounded(LINE, 2, 0));
    LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(36), dp(3));
    handleLp.gravity = Gravity.CENTER_HORIZONTAL;
    handleLp.bottomMargin = dp(6);
    dock.addView(dockHandle, handleLp);
    dockHandle.setOnTouchListener(this::dragDock);

    LinearLayout caption = row();
    caption.setGravity(Gravity.CENTER_VERTICAL);
    TextView frameLabel = mono("FRAME", 10, MUTED);
    frameLabel.setLetterSpacing(.12f);
    caption.addView(frameLabel, new LinearLayout.LayoutParams(0, -2, 1));
    statusChip = mono("IDLE", 10, MUTED);
    caption.addView(statusChip);
    dock.addView(caption);

    identityText = text("待机", 24, TEXT, true);
    identityText.setMaxLines(2);
    identityText.setEllipsize(android.text.TextUtils.TruncateAt.END);
    identityText.setPadding(0, dp(4), 0, 0);
    dock.addView(identityText);

    liveText = text("未检测到人脸", 12, MUTED, false);
    liveText.setPadding(0, dp(2), 0, 0);
    dock.addView(liveText);

    resultHint = mono("LIVE —  ·  COS —", 11, MUTED);
    resultHint.setPadding(0, dp(6), 0, 0);
    dock.addView(resultHint);

    LinearLayout actions = row();
    actions.setPadding(0, dp(8), 0, 0);
    enrollButton = button("注册当前人脸");
    styleButton(enrollButton, true);
    actions.addView(enrollButton, new LinearLayout.LayoutParams(0, dp(42), 1));
    enrollButton.setOnClickListener(v -> register());
    TextView expand = text("详细", 11, MUTED, false);
    expand.setGravity(Gravity.CENTER);
    expand.setPadding(dp(14), 0, dp(6), 0);
    actions.addView(expand, new LinearLayout.LayoutParams(-2, dp(42)));
    expand.setOnClickListener(v -> toggleDock());
    dock.addView(actions);

    metricsText = mono("DET —   PAD —   REC —", 10, MUTED);
    metricsText.setLineSpacing(dp(3), 1f);
    metricsText.setPadding(0, dp(10), 0, 0);
    metricsText.setVisibility(View.GONE);
    dock.addView(metricsText);

    LinearLayout.LayoutParams dockLp = new LinearLayout.LayoutParams(-1, -2);
    dockLp.setMargins(dp(14), dp(16), dp(14), 0);
    page.addView(dock, dockLp);
    dock.post(
        () -> {
          dockCollapsed = dock.getHeight();
          metricsText.measure(
              View.MeasureSpec.makeMeasureSpec(dock.getWidth(), View.MeasureSpec.AT_MOST),
              View.MeasureSpec.UNSPECIFIED);
          dockExpandedHeight = dockCollapsed + metricsText.getMeasuredHeight() + dp(6);
        });
    return page;
  }

  private View buildIdentityPage() {
    identityPage = new ScrollView(this);
    identityPage.setBackgroundColor(BACKGROUND);
    identityPage.setFillViewport(true);
    LinearLayout content = column();
    content.setPadding(dp(18), dp(14), dp(18), dp(112));
    identityPage.addView(content);
    TextView label = text("身份模板", 17, TEXT, true);
    content.addView(label);
    identityCount = text("0", 30, TEXT, true);
    identityCount.setPadding(0, dp(4), 0, dp(14));
    content.addView(identityCount);
    identityList = column();
    content.addView(identityList);
    LinearLayout privacyNote = row();
    privacyNote.setPadding(dp(14), dp(12), dp(14), dp(12));
    privacyNote.setBackground(panelShape());
    TextView note = text("特征以 AES-GCM 存于应用私有目录，不上传；可在此删除。", 11, MUTED, false);
    privacyNote.addView(note, new LinearLayout.LayoutParams(-1, -2));
    LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(-1, -2);
    noteLp.setMargins(0, dp(18), 0, 0);
    content.addView(privacyNote, noteLp);
    return identityPage;
  }

  private View buildExperimentPage() {
    systemScroll = new ScrollView(this);
    systemScroll.setBackgroundColor(BACKGROUND);
    systemPage = column();
    systemPage.setPadding(dp(18), dp(14), dp(18), dp(112));
    systemScroll.addView(systemPage);
    buildSystemPage();
    return systemScroll;
  }

  private View buildNavigation() {
    FrameLayout outer = new FrameLayout(this);
    outer.setPadding(dp(18), 0, dp(18), dp(12));
    navRow = row();
    navRow.setBackground(rounded(SURFACE, 30, 0));
    navRow.setElevation(dp(10));
    navRow.setPadding(dp(8), dp(8), dp(8), dp(8));
    String[] labels = {"识别", "身份", "实验"};
    String[] icons = {"scan", "people", "lab"};
    for (int i = 0; i < 3; i++) {
      final int index = i;
      LinearLayout item = column();
      item.setGravity(Gravity.CENTER);
      item.setClickable(true);
      item.setFocusable(true);
      navIcons[i] = new AppIcon(this, icons[i], MUTED);
      item.addView(navIcons[i], new LinearLayout.LayoutParams(dp(21), dp(21)));
      navLabels[i] = text(labels[i], 10, MUTED, false);
      navLabels[i].setGravity(Gravity.CENTER);
      item.addView(navLabels[i]);
      navItems[i] = item;
      item.setOnClickListener(v -> pager.showPage(index, true));
      navRow.addView(item, new LinearLayout.LayoutParams(0, dp(50), 1));
    }
    outer.addView(navRow, new FrameLayout.LayoutParams(-1, dp(66), Gravity.BOTTOM));
    // Keep the old indicator handle alive but invisible; the active capsule carries the state now.
    navIndicator = new View(this);
    navIndicator.setAlpha(0f);
    outer.addView(navIndicator, new FrameLayout.LayoutParams(1, 1));
    return outer;
  }

  private void onPageChanged(int index) {
    selectedPage = index;
    pageBack.setEnabled(index != 0);
    for (int i = 0; i < 3; i++) {
      boolean on = index == i;
      navIcons[i].setColor(on ? ACCENT : MUTED);
      navLabels[i].setTextColor(on ? ACCENT : MUTED);
      navLabels[i].setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
      navItems[i].setBackground(on ? rounded(0x1F2F7DFF, 22, 0) : null);
      navItems[i].setContentDescription(new String[] {"识别", "身份", "实验"}[i]);
    }
    updateIndicator(index, true);
    if (index == 1) refreshIdentities();
  }

  private void updateIndicator(int index, boolean animate) {
    if (navIndicator == null || navRow == null) return;
    if (navRow.getWidth() == 0) {
      navRow.post(() -> updateIndicator(index, false));
      return;
    }
    float item = navRow.getWidth() / 3f;
    float target = item * index + item / 2f - navIndicator.getWidth() / 2f;
    if (animate) navIndicator.animate().translationX(target).setDuration(220).start();
    else navIndicator.setTranslationX(target);
  }

  private boolean dragDock(View view, android.view.MotionEvent event) {
    switch (event.getActionMasked()) {
      case android.view.MotionEvent.ACTION_DOWN:
        dockDragStart = dock.getHeight() > 0 ? dock.getHeight() : dockCollapsed;
        dockRawDown = event.getRawY();
        return true;
      case android.view.MotionEvent.ACTION_MOVE:
        if (dockExpandedHeight <= 0) return true;
        int height =
            (int) Math.max(dockCollapsed, Math.min(dockExpandedHeight, dockDragStart - event.getRawY() + dockRawDown));
        setDockHeight(height);
        return true;
      case android.view.MotionEvent.ACTION_UP:
      case android.view.MotionEvent.ACTION_CANCEL:
        boolean expand = dock.getHeight() > (dockCollapsed + dockExpandedHeight) / 2;
        animateDock(expand);
        return true;
      default:
        return false;
    }
  }

  private void toggleDock() {
    animateDock(!dockExpanded);
  }

  private void animateDock(boolean expand) {
    if (dockCollapsed <= 0) return;
    dockExpanded = expand;
    metricsText.setVisibility(expand ? View.VISIBLE : View.GONE);
    // Measure the real content instead of trusting a cached height: the detail block can wrap.
    dock.measure(
        View.MeasureSpec.makeMeasureSpec(dock.getWidth(), View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    int target = expand ? dock.getMeasuredHeight() : dockCollapsed;
    dockExpandedHeight = Math.max(target, dockCollapsed);
    android.animation.ValueAnimator animator =
        android.animation.ValueAnimator.ofInt(dock.getHeight(), target);
    animator.setDuration(260);
    animator.addUpdateListener(a -> setDockHeight((int) a.getAnimatedValue()));
    animator.start();
  }

  private void setDockHeight(int height) {
    ViewGroup.LayoutParams params = dock.getLayoutParams();
    params.height = height;
    dock.setLayoutParams(params);
  }

  private android.graphics.drawable.Drawable dockShape() {
    android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
    shape.setColor(SURFACE);
    shape.setCornerRadius(dp(24));
    return shape;
  }

  private android.graphics.drawable.Drawable panelShape() {
    android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
    shape.setColor(SURFACE);
    shape.setCornerRadius(dp(22));
    return shape;
  }

  private TextView mono(String value, int size, int color) {
    TextView view = text(value, size, color, false);
    view.setTypeface(Tokens.mono());
    return view;
  }

  private TextView sectionLabel(String title) {
    TextView label = text(title, 17, TEXT, true);
    label.setPadding(0, dp(24), 0, dp(10));
    return label;
  }

  private LinearLayout panel() {
    LinearLayout layout = column();
    layout.setPadding(dp(18), dp(16), dp(18), dp(16));
    layout.setBackground(panelShape());
    layout.setElevation(dp(2));
    return layout;
  }

  private SegmentedControl segment(String label, String[] options, int selected) {
    configBody.addView(mono(label, 11, MUTED));
    SegmentedControl control = new SegmentedControl(this, options, selected);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(36));
    lp.setMargins(0, dp(6), 0, dp(10));
    configBody.addView(control, lp);
    return control;
  }

  private Button outlineButton(String label) {
    Button v = button(label);
    styleButton(v, false);
    return v;
  }

  private void buildSystemPage() {
    systemPage.addView(sectionLabel("运行状态"));
    LinearLayout runtime = panel();
    systemPage.addView(runtime);
    connectionText = mono("加载模型…", 11, ACCENT);
    runtime.addView(connectionText);
    systemMetrics = mono("DET —   PAD —   REC —", 10, MUTED);
    systemMetrics.setPadding(0, dp(6), 0, 0);
    runtime.addView(systemMetrics);

    Button details = outlineButton("查看线程与 IPC");
    LinearLayout.LayoutParams detailsLp = new LinearLayout.LayoutParams(-1, dp(42));
    detailsLp.setMargins(0, dp(10), 0, dp(8));
    systemPage.addView(details, detailsLp);
    debugText = mono("等待模型连接", 10, MUTED);
    debugText.setVisibility(View.GONE);
    debugText.setPadding(dp(12), dp(12), dp(12), dp(12));
    debugText.setBackground(panelShape());
    systemPage.addView(debugText);
    details.setOnClickListener(
        v -> {
          boolean open = debugText.getVisibility() != View.VISIBLE;
          debugText.setVisibility(open ? View.VISIBLE : View.GONE);
          details.setText(open ? "收起线程与 IPC" : "查看线程与 IPC");
        });

    systemPage.addView(sectionLabel("时延"));
    LinearLayout perf = panel();
    systemPage.addView(perf);
    TextView e2eLabel = mono("E2E", 10, MUTED);
    e2eLabel.setLetterSpacing(.14f);
    perf.addView(e2eLabel);
    e2eValue = text("— ms", 40, TEXT, true);
    perf.addView(e2eValue);
    LinearLayout stats = row();
    fpsValue = mono("— FPS", 11, MUTED);
    queueValue = mono("0/1", 11, MUTED);
    stats.addView(fpsValue, new LinearLayout.LayoutParams(0, -2, 1));
    stats.addView(queueValue);
    perf.addView(stats);
    chart = new LatencyChart(this);
    chart.setColors(ACCENT, LINE);
    perf.addView(chart, new LinearLayout.LayoutParams(-1, dp(62)));
    perf.addView(mono("60-FRAME WINDOW", 9, MUTED));

    systemPage.addView(sectionLabel("推理配置"));
    configBody = panel();
    systemPage.addView(configBody);
    dualOption = toggle("独立 AI 进程", "关闭后使用单进程", config.dualProcess);
    threadSeg = segment("每模型线程", new String[] {"1", "2", "4"}, config.threads == 1 ? 0 : config.threads == 2 ? 1 : 2);
    capacitySeg = segment("在途上限", new String[] {"1", "2", "8"}, config.capacity == 1 ? 0 : config.capacity == 2 ? 1 : 2);
    sizeSeg = segment("检测边长", new String[] {"320", "640"}, config.detectorSize == 320 ? 0 : 1);
    int8Option = toggle("INT8 量化", "EdgeFace 动态量化", config.int8);
    similarityOption = number("身份阈值", config.similarityThreshold);
    liveOption = number("活体阈值", config.liveThreshold);
    Button apply = button("应用配置");
    styleButton(apply, true);
    configBody.addView(apply);
    apply.setOnClickListener(v -> applyConfig());

    systemPage.addView(sectionLabel("外观"));
    LinearLayout look = panel();
    systemPage.addView(look);
    look.addView(mono("主题", 11, MUTED));
    themeSeg =
        new SegmentedControl(this, new String[] {"跟随系统", "浅色", "深色"}, ThemePrefs.mode(this));
    themeSeg.setOnSelect(
        index -> {
          ThemePrefs.set(this, index);
          recreate();
        });
    LinearLayout.LayoutParams themeLp = new LinearLayout.LayoutParams(-1, dp(36));
    themeLp.setMargins(0, dp(8), 0, 0);
    look.addView(themeSeg, themeLp);

    systemPage.addView(sectionLabel("实验记录"));
    configBody = panel();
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
    runText = mono("准备就绪后开始记录", 10, MUTED);
    configBody.addView(runText);
    recordButton = button("记录 30 秒");
    styleButton(recordButton, true);
    configBody.addView(recordButton);
    recordButton.setOnClickListener(
        v -> {
          if (recording) stopRecord();
          else startRecord();
        });

    Button logout = outlineButton("退出登录");
    LinearLayout.LayoutParams logoutLp = new LinearLayout.LayoutParams(-1, dp(42));
    logoutLp.setMargins(0, dp(20), 0, dp(8));
    systemPage.addView(logout, logoutLp);
    logout.setOnClickListener(
        v -> {
          edu.swu.facelab.auth.Session.logout(this);
          startActivity(new Intent(this, LoginActivity.class));
          finish();
        });

    Button crash = outlineButton("终止 AI 进程（调试）");
    systemPage.addView(crash, new LinearLayout.LayoutParams(-1, dp(42)));
    crash.setOnClickListener(
        v -> {
          InferenceClient current = client;
          if (current != null) current.crashService();
        });

    TextView footer = mono("FACELAB " + edu.swu.facelab.BuildConfig.VERSION_NAME + "  ·  OFFLINE", 9, MUTED);
    footer.setPadding(0, dp(20), 0, dp(4));
    systemPage.addView(footer);
  }

  private void selectPage(int index) {
    if (pager != null) pager.showPage(index, false);
  }

  private void refreshIdentities() {
    if (identityList == null) return;
    identityList.removeAllViews();
    List<String> names = templates.names();
    identityCount.setText(Integer.toString(names.size()));
    if (names.isEmpty()) {
      LinearLayout empty = column();
      empty.setGravity(Gravity.CENTER);
      empty.setPadding(dp(14), dp(30), dp(14), dp(30));
      empty.setBackground(panelShape());
      empty.addView(text("尚无模板", 15, TEXT, false));
      TextView hint = text("注册后写入本机模板库", 11, MUTED, false);
      hint.setPadding(0, dp(6), 0, dp(14));
      empty.addView(hint);
      Button add = outlineButton("去注册");
      empty.addView(add, new LinearLayout.LayoutParams(-2, dp(40)));
      add.setOnClickListener(v -> selectPage(0));
      identityList.addView(empty);
      return;
    }
    for (String name : names) {
      FrameLayout shell = new FrameLayout(this);
      TextView wipe = text("删除", 12, ON_ACCENT, true);
      wipe.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
      wipe.setPadding(0, 0, dp(20), 0);
      wipe.setBackground(rounded(ALERT, 8, 0));
      shell.addView(wipe, new FrameLayout.LayoutParams(-1, -1));

      LinearLayout item = row();
      item.setGravity(Gravity.CENTER_VERTICAL);
      item.setPadding(dp(12), dp(12), dp(12), dp(12));
      item.setBackground(rounded(SURFACE, 8, LINE));
      TextView avatar = mono(name.substring(0, name.offsetByCodePoints(0, 1)), 16, TEXT);
      avatar.setGravity(Gravity.CENTER);
      avatar.setBackground(rounded(PANEL_2, 6, LINE));
      item.addView(avatar, new LinearLayout.LayoutParams(dp(38), dp(38)));
      LinearLayout description = column();
      description.addView(text(name, 15, TEXT, false));
      description.addView(mono("512-D · AES-GCM", 9, MUTED));
      LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0, -2, 1);
      labelLp.setMargins(dp(12), 0, dp(6), 0);
      item.addView(description, labelLp);
      TextView hint = mono("‹", 16, MUTED);
      item.addView(hint);
      shell.addView(item, new FrameLayout.LayoutParams(-1, -1));
      attachSwipe(shell, item, name);
      LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(-1, -2);
      itemLp.setMargins(0, 0, 0, dp(8));
      identityList.addView(shell, itemLp);
    }
    TextView swipeHint = mono("左滑删除", 9, MUTED);
    swipeHint.setPadding(0, dp(4), 0, 0);
    identityList.addView(swipeHint);
  }

  private void attachSwipe(View shell, View item, String name) {
    final float[] down = new float[2];
    shell.setOnTouchListener(
        (v, event) -> {
          switch (event.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
              down[0] = event.getRawX();
              down[1] = event.getRawY();
              return true;
            case android.view.MotionEvent.ACTION_MOVE: {
              float dx = event.getRawX() - down[0], dy = event.getRawY() - down[1];
              if (Math.abs(dx) > Math.abs(dy))
                item.setTranslationX(Math.max(-dp(92), Math.min(0, dx)));
              return true;
            }
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL: {
              boolean remove = item.getTranslationX() < -dp(56);
              item.animate().translationX(0).setDuration(160).start();
              if (remove) confirmDelete(name);
              return true;
            }
            default:
              return false;
          }
        });
  }

  private View iconButton(String icon, String description, int color, int fill) {
    FrameLayout view = new FrameLayout(this);
    view.setContentDescription(description);
    view.setClickable(true);
    view.setFocusable(true);
    view.setBackground(
        new RippleDrawable(ColorStateList.valueOf(0x22315EDB), rounded(fill, 24, 0), null));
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
    toggle.setThumbTintList(ColorStateList.valueOf(ACCENT));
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
    identityText.setText(frontCamera ? "正在启动前置摄像头" : "正在启动后置摄像头");
    liveText.setText("保持单人脸、正视镜头");
    ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
    future.addListener(
        () -> {
          if (!started) return;
          try {
            camera = future.get();
            CameraSelector selector =
                frontCamera
                    ? CameraSelector.DEFAULT_FRONT_CAMERA
                    : CameraSelector.DEFAULT_BACK_CAMERA;
            if (!camera.hasCamera(selector))
              throw new IllegalStateException(frontCamera ? "此设备没有可用的前置摄像头" : "此设备没有可用的后置摄像头");
            if (overlay != null) overlay.setMirror(frontCamera);
            int rotation = preview.getDisplay().getRotation();
            Preview usePreview = new Preview.Builder().setTargetRotation(rotation).build();
            usePreview.setSurfaceProvider(preview.getSurfaceProvider());
            // The deprecated setTargetResolution was silently ignored on this device (frames came
            // back 640x640), which left the 4.0x view with no pixels to work with. An explicit
            // resolution strategy states the size and the fallback instead of hoping.
            imageAnalysis =
                new ImageAnalysis.Builder()
                    .setResolutionSelector(
                        new ResolutionSelector.Builder()
                            .setAspectRatioStrategy(
                                androidx.camera.core.resolutionselector.AspectRatioStrategy
                                    .RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                new ResolutionStrategy(
                                    new Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                            .build())
                    .setTargetRotation(rotation)
                    // YUV_420_888 is the native format: asking for RGBA made this camera advertise
                    // a reduced size list, and the 4.0x PAD view needs every pixel it can get.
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
                    current.submit(
                        ticket,
                        jpeg,
                        arrival,
                        image.getImageInfo().getTimestamp(),
                        image.getImageInfo().getRotationDegrees());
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
            androidx.camera.core.Camera bound =
                camera.bindToLifecycle(this, selector, group.build());
            cameraControl = bound.getCameraControl();
            applyZoom(zoomRatio);
            log.event("camera_bound", 0, Map.of("rotation", rotation, "zoom", zoomRatio));
          } catch (Exception e) {
            error("摄像头启动失败: " + e.getMessage());
            permissionButton.setVisibility(View.VISIBLE);
          }
        },
        ContextCompat.getMainExecutor(this));
  }

  private void switchCamera() {
    frontCamera = !frontCamera;
    if (cameraTagView != null)
      cameraTagView.setText(frontCamera ? "FRONT CAM ⇄" : "BACK CAM ⇄");
    if (overlay != null) overlay.setMirror(frontCamera);
    if (started) startCamera();
  }

  private void applyZoom(float ratio) {
    zoomRatio = ratio;
    if (cameraControl != null) {
      try {
        cameraControl.setZoomRatio(ratio);
      } catch (RuntimeException ignored) {
        // Some front cameras reject ratios outside their supported range.
      }
    }
    for (int i = 0; i < zoomChips.length; i++) {
      TextView chip = zoomChips[i];
      if (chip == null) continue;
      boolean selected = Math.abs(ZOOM_RATIOS[i] - ratio) < .01f;
      chip.setTextColor(selected ? 0xFFFFFFFF : 0xFF4A5058);
      chip.setBackground(rounded(selected ? ACCENT : 0xE6FFFFFF, 12, 0));
    }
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
    float[] liveScores = result.getFloatArray("live_scores");
    int[] liveClasses = result.getIntArray("live_classes");
    float[] liveFeats = result.getFloatArray("live_feats");
    float[] cropScores = result.getFloatArray("pad_scores");
    float[] embeddings = result.getFloatArray("embeddings");
    int dim = Math.max(1, result.getInt("embedding_dim", 512));
    String[] labels = new String[faces];
    String[] knownNames = new String[faces];
    float cosine = -1;
    int knownCount = 0, attackCount = 0, poorCount = 0;
    LiveAggregator.Verdict firstVerdict = null;
    if (faces == 0) {
      resetIdentity();
      overlay.update(rows, result.getInt("width"), result.getInt("height"), labels);
      identityText.setText("未检测到人脸");
      liveText.setText("把一张正脸放进画面");
      statusChip.setText("IDLE");
      statusChip.setTextColor(MUTED);
      statusChip.setBackground(rounded(0x00000000, 3, 0));
    } else {
      for (int i = 0; i < faces && rows != null && (i + 1) * 15 <= rows.length; i++) {
        float[] box = Arrays.copyOfRange(rows, i * 15, i * 15 + 15);
        float live = liveScores != null && i < liveScores.length ? liveScores[i] : -1f;
        int liveClass = liveClasses != null && i < liveClasses.length ? liveClasses[i] : 1;
        float[] feats =
            liveFeats != null && (i + 1) * 5 <= liveFeats.length
                ? Arrays.copyOfRange(liveFeats, i * 5, i * 5 + 5)
                : new float[] {0, 0, 0, 0, 1};
        boolean scored = cropScores != null && (i + 1) * 2 <= cropScores.length;
        float near = scored ? cropScores[i * 2] : live;
        float far = scored ? cropScores[i * 2 + 1] : live;
        LiveAggregator.Verdict verdict =
            aggregator.update(
                box,
                near,
                far,
                feats[4],
                liveClass,
                feats[0],
                feats[1],
                feats[2],
                result.getInt("width"),
                config.liveThreshold,
                lastResultMs);
        if (firstVerdict == null) firstVerdict = verdict;
        boolean stable = verdict.live();
        if (verdict.state == LiveAggregator.POOR) poorCount++;
        float[] feature = null;
        if (embeddings != null && (i + 1) * dim <= embeddings.length)
          feature = Arrays.copyOfRange(embeddings, i * dim, (i + 1) * dim);
        TemplateStore.Match match =
            feature == null ? null : templates.match(feature, config.similarityThreshold);
        boolean known = stable && match != null && match.score >= config.similarityThreshold;
        if (known) {
          knownCount++;
          knownNames[i] = match.name;
        }
        if (verdict.state == LiveAggregator.ATTACK) attackCount++;
        if (verdict.state == LiveAggregator.ATTACK)
          // The overlay used to print the live probability next to the word attack, so a
          // certain screen replay showed as attack 0.00. Show the attack confidence.
          labels[i] = String.format(Locale.US, "攻击 %.2f", Math.max(0f, 1f - live));
        else if (verdict.state == LiveAggregator.POOR) labels[i] = "样本不足";
        else if (!stable) labels[i] = "确认中 " + Math.min(verdict.samples, 5) + "/5";
        else if (known) labels[i] = match.name + String.format(Locale.US, " %.2f", match.score);
        else labels[i] = "未知身份";
        if (i == 0) {
          liveStable = stable;
          latestLiveScore = live;
          latestFeature = feature;
          cosine = match == null ? -1 : match.score;
        }
      }
      overlay.update(rows, result.getInt("width"), result.getInt("height"), labels);
      if (faces == 1) {
        boolean known = knownNames[0] != null;
        if (liveStable) {
          identityText.setText(known ? knownNames[0] : "未注册");
          liveText.setText(known ? "已匹配模板" : "可点注册写入本机模板");
        } else if (firstVerdict != null && firstVerdict.state == LiveAggregator.POOR) {
          identityText.setText("无法判定");
          liveText.setText(poorHint(firstVerdict));
        } else if (firstVerdict != null && firstVerdict.state == LiveAggregator.ATTACK) {
          identityText.setText("判定：攻击");
          liveText.setText("疑似打印照片或屏幕回放，请真人正对镜头");
        } else if (firstVerdict != null && firstVerdict.nearFarLimit()) {
          identityText.setText("活体确认中");
          liveText.setText("人物略远，靠近一点更稳");
        } else {
          identityText.setText("活体确认中");
          int warmed = firstVerdict == null ? 0 : Math.min(firstVerdict.samples, 5);
          liveText.setText("保持正面，多帧确认中 " + warmed + "/5");
        }
      } else {
        StringBuilder summary = new StringBuilder().append(faces).append(" 张人脸");
        boolean first = true;
        for (String name : knownNames)
          if (name != null) {
            summary.append(first ? "：" : "、").append(name);
            first = false;
          }
        identityText.setText(summary.toString());
        liveText.setText(
            attackCount > 0
                ? "攻击样本 " + attackCount + " 张，其余为真人"
                : "逐张判定活体与身份");
      }
      boolean anyLive = liveStable;
      statusChip.setText(
          anyLive
              ? (knownCount > 0 ? "LIVE " + knownCount : "LIVE")
              : attackCount > 0 ? "ATTACK" : poorCount > 0 ? "POOR" : "SAMPLING");
      statusChip.setTextColor(anyLive || attackCount > 0 ? ON_ACCENT : MUTED);
      statusChip.setBackground(
          rounded(anyLive ? OK : (attackCount > 0 ? ALERT : 0x00000000), 3, 0));
      statusChip.setPadding(dp(6), dp(2), dp(6), dp(2));
      String crops =
          firstVerdict == null || cropScores == null || cropScores.length < 2
              ? "—"
              : String.format(
                  Locale.US, "%.2f/%.2f", firstVerdict.near, firstVerdict.far);
      boolean attacking =
          firstVerdict != null && firstVerdict.state == LiveAggregator.ATTACK;
      resultHint.setText(
          String.format(
              Locale.US,
              attacking ? "攻击 %.3f · 裁剪 %s · %s · COS %s" : "LIVE %.3f · 裁剪 %s · %s · COS %s",
              attacking ? Math.max(0f, 1f - latestLiveScore) : latestLiveScore,
              crops,
              attackClassName(liveClasses == null || liveClasses.length == 0 ? 1 : liveClasses[0]),
              cosine < 0 ? "—" : String.format(Locale.US, "%.3f", cosine)));
    }
    metricsText.setText(
        String.format(
            Locale.US,
            "DET %.1f   PAD %.1f   REC %.1f ms  (%d)\nLIVE %.3f   CLASS %s   COS %s\n%s  样本 %d  清晰 %.0f  亮度 %.0f",
            result.getDouble("detect_ms"),
            result.getDouble("pad_ms"),
            result.getDouble("recognize_ms"),
            faces,
            latestLiveScore,
            attackClassName(liveClasses == null || liveClasses.length == 0 ? 1 : liveClasses[0]),
            cosine < 0 ? "—" : String.format(Locale.US, "%.3f", cosine),
            firstVerdict == null ? "—" : firstVerdict.stateName(),
            firstVerdict == null ? 0 : firstVerdict.samples,
            firstVerdict == null ? 0 : firstVerdict.focus,
            firstVerdict == null ? 0 : firstVerdict.luma));
    e2eValue.setText(String.format(Locale.US, "%.0f ms", lastE2e));
    if (tickerText != null)
      tickerText.setText(String.format(Locale.US, "E2E %.0f ms  ·  %.1f FPS", lastE2e, fps));
    if (systemMetrics != null)
      systemMetrics.setText(
          String.format(
              Locale.US,
              "DET %.1f   PAD %.1f   REC %.1f ms   ·   %d 张",
              result.getDouble("detect_ms"),
              result.getDouble("pad_ms"),
              result.getDouble("recognize_ms"),
              faces));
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
            faces,
            "known_count",
            knownCount));
    // Beyond Map.of's ten pairs, so the record is built key by key: the report needs the per-crop
    // scores and the quality numbers to explain a misjudged sample instead of guessing at it.
    Map<String, Object> prediction = new java.util.HashMap<>();
    prediction.put("run_id", measuredRun);
    prediction.put("live_score", latestLiveScore);
    prediction.put("live_stable", liveStable);
    prediction.put("live_class", liveClasses == null || liveClasses.length == 0 ? 1 : liveClasses[0]);
    prediction.put("live_state", firstVerdict == null ? "NONE" : firstVerdict.stateName());
    prediction.put("live_samples", firstVerdict == null ? 0 : firstVerdict.samples);
    prediction.put("live_median", firstVerdict == null ? -1f : firstVerdict.median);
    prediction.put("pad_near", cropScores == null || cropScores.length < 1 ? -1f : cropScores[0]);
    prediction.put("pad_far", cropScores == null || cropScores.length < 2 ? -1f : cropScores[1]);
    prediction.put("face_px", firstVerdict == null ? 0f : firstVerdict.facePx);
    prediction.put("focus", firstVerdict == null ? 0f : firstVerdict.focus);
    prediction.put("luma", firstVerdict == null ? 0f : firstVerdict.luma);
    prediction.put("far_ratio", firstVerdict == null ? 0f : firstVerdict.farRatio);
    prediction.put("poor_reason", firstVerdict == null ? 0 : firstVerdict.reason);
    prediction.put("views_overlap", firstVerdict != null && firstVerdict.viewsOverlap());
    prediction.put("templates", templates.names().size());
    prediction.put("config", config.label());
    prediction.put("cosine", cosine);
    prediction.put("recognition_accept", cosine >= config.similarityThreshold);
    prediction.put("frame_w", result.getInt("width"));
    prediction.put("frame_h", result.getInt("height"));
    prediction.put("face_count", faces);
    prediction.put("known_count", knownCount);
    log.event("prediction", id, prediction);
  }

  /** Says which quality gate closed, so the operator can fix the framing instead of guessing. */
  private static String poorHint(LiveAggregator.Verdict verdict) {
    switch (verdict.reason) {
      case LiveAggregator.REASON_SMALL:
        return "人物太远，请靠近一点";
      case LiveAggregator.REASON_BLUR:
        return "画面太糊，请稳住手机";
      case LiveAggregator.REASON_DARK:
        return "光线太暗，请面向光源";
      case LiveAggregator.REASON_BRIGHT:
        return "过曝了，请避开强光";
      default:
        return "请调整取景";
    }
  }

  /** MiniFASNet keeps three classes; only index 1 is the live class, in both ensemble models. */
  private static String attackClassName(int liveClass) {
    return liveClass == 1 ? "真人" : "攻击(类" + liveClass + ")";
  }

  private void resetIdentity() {
    aggregator.reset();
    latestFeature = null;
    liveStable = false;
    latestLiveScore = -1;
    if (overlay != null) overlay.clear();
    if (statusChip != null) {
      statusChip.setText("等待画面");
      statusChip.setTextColor(MUTED);
      statusChip.setBackground(rounded(0xFFE6EBF2, 16, 0));
    }
  }

  private Dialog sheet(String title, String subtitle, LinearLayout content) {
    Dialog dialog = new Dialog(this);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    LinearLayout body = column();
    body.setPadding(dp(24), dp(12), dp(24), dp(24));
    body.setBackground(rounded(SURFACE, 28, 0));
    View handle = new View(this);
    handle.setBackground(rounded(0xFFD5DDE9, 3, 0));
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
      int[] threadValues = {1, 2, 4}, capacityValues = {1, 2, 8}, sizeValues = {320, 640};
      RunConfig next =
          new RunConfig(
              dualOption.isChecked(),
              threadValues[threadSeg.getSelected()],
              capacityValues[capacitySeg.getSelected()],
              sizeValues[sizeSeg.getSelected()],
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
            fpsValue.setText(String.format(Locale.US, "%.1f FPS", fps));
            queueValue.setText("IN-FLIGHT " + current.gate.inFlight() + "/" + config.capacity);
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
            ColorStateList.valueOf(primary ? 0x55FFFFFF : 0x33F5A524),
            primary ? rounded(ACCENT, 8, 0) : rounded(PANEL_2, 8, LINE),
            null));
    button.setTextColor(primary ? ON_ACCENT : TEXT);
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
        new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, choices) {
          @Override
          public View getView(int position, View convertView, ViewGroup parent) {
            TextView row = (TextView) super.getView(position, convertView, parent);
            row.setTextColor(TEXT);
            row.setTextSize(13);
            row.setTypeface(Tokens.mono());
            return row;
          }

          @Override
          public View getDropDownView(int position, View convertView, ViewGroup parent) {
            TextView row = (TextView) super.getDropDownView(position, convertView, parent);
            row.setTextColor(TEXT);
            row.setBackgroundColor(SURFACE);
            return row;
          }
        };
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
