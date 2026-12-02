package edu.swu.facelab.ui;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import edu.swu.facelab.BuildConfig;
import edu.swu.facelab.auth.Session;
import edu.swu.facelab.ui.widget.ThemePrefs;
import edu.swu.facelab.ui.widget.Tokens;

/** Administrator entry point. Configuration and experiment pages stay behind this gate. */
public final class LoginActivity extends ComponentActivity {
  private EditText accountField, passwordField;
  private TextView errorText;
  private Button submit;

  @Override
  protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    Tokens.apply(this);
    WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
    getWindow().setStatusBarColor(Color.TRANSPARENT);
    getWindow().setNavigationBarColor(Color.TRANSPARENT);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
        .setAppearanceLightStatusBars(!Tokens.dark);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
        .setAppearanceLightNavigationBars(!Tokens.dark);

    Session.clearLegacySession(this);
    boolean force = getIntent().getBooleanExtra("force_login", false);
    // Automated demos may skip the keyboard, but only in a debug build and only for this process:
    // the next cold start still lands on the login page.
    if (!force
        && getIntent().getBooleanExtra("admin_auto", false)
        && BuildConfig.DEBUG) {
      Session.grantTransientAdmin();
      goMain();
      return;
    }
    buildUi();
  }

  private void goMain() {
    startActivity(new Intent(this, MainActivity.class));
    finish();
  }

  private void buildUi() {
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Tokens.BG);
    setContentView(root);
    ViewCompat.setOnApplyWindowInsetsListener(
        root,
        (view, insets) -> {
          androidx.core.graphics.Insets safe =
              insets.getInsets(
                  WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
          view.setPadding(dp(22) + safe.left, dp(16) + safe.top, dp(22) + safe.right, dp(16) + safe.bottom);
          return insets;
        });
    ViewCompat.requestApplyInsets(root);

    TextView brand = text("FACELAB", 13, Tokens.TEXT, true);
    brand.setLetterSpacing(.28f);
    root.addView(brand);
    TextView rule = new TextView(this);
    rule.setBackgroundColor(Tokens.ACCENT);
    LinearLayout.LayoutParams ruleLp = new LinearLayout.LayoutParams(dp(26), dp(2));
    ruleLp.setMargins(0, dp(8), 0, 0);
    root.addView(rule, ruleLp);

    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(dp(20), dp(20), dp(20), dp(20));
    GradientDrawable cardBg = new GradientDrawable();
    cardBg.setColor(Tokens.PANEL);
    cardBg.setCornerRadius(dp(22));
    card.setBackground(cardBg);
    card.setElevation(dp(2));
    LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
    cardLp.setMargins(0, dp(26), 0, 0);
    root.addView(card, cardLp);

    TextView heading = text("管理员登录", 22, Tokens.TEXT, true);
    card.addView(heading);
    card.addView(text("配置与实验数据仅对管理员开放", 12, Tokens.DIM, false));

    card.addView(monoLabel("账号"));
    accountField = field();
    accountField.setText(Session.DEFAULT_USER);
    card.addView(accountField);

    card.addView(monoLabel("密码"));
    passwordField = field();
    passwordField.setInputType(
        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    passwordField.setHint("请输入管理员密码");
    passwordField.setOnEditorActionListener(
        (view, actionId, event) -> {
          if (actionId == EditorInfo.IME_ACTION_DONE) {
            attempt();
            return true;
          }
          return false;
        });
    card.addView(passwordField);

    errorText = text("", 12, Tokens.ALERT, false);
    errorText.setPadding(0, dp(10), 0, 0);
    card.addView(errorText);

    submit = new Button(this);
    submit.setText("登录");
    submit.setAllCaps(false);
    submit.setTextSize(15);
    submit.setTextColor(Tokens.ON_ACCENT);
    submit.setTypeface(Typeface.DEFAULT_BOLD);
    submit.setStateListAnimator(null);
    submit.setBackground(rounded(Tokens.ACCENT, 12));
    LinearLayout.LayoutParams submitLp = new LinearLayout.LayoutParams(-1, dp(50));
    submitLp.setMargins(0, dp(18), 0, 0);
    card.addView(submit, submitLp);
    submit.setOnClickListener(v -> attempt());

    TextView hint = text("admin / facelab2026  ·  PBKDF2 本机校验", 10, Tokens.DIM, false);
    hint.setTypeface(Tokens.mono());
    hint.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2);
    hintLp.setMargins(0, dp(14), 0, 0);
    card.addView(hint, hintLp);

    root.addView(new android.view.View(this), new LinearLayout.LayoutParams(-1, 0, 1));

    TextView theme = text("当前主题：" + (Tokens.dark ? "深色" : "浅色") + "（可在实验页切换）", 10, Tokens.DIM, false);
    theme.setTypeface(Tokens.mono());
    root.addView(theme);
  }

  private void attempt() {
    submit.setEnabled(false);
    errorText.setText("");
    String user = accountField.getText().toString();
    String password = passwordField.getText().toString();
    if (password.isEmpty()) {
      errorText.setText("请输入密码");
      submit.setEnabled(true);
      return;
    }
    // PBKDF2 with 120k iterations takes a moment; keep it off the UI thread.
    new Thread(
            () -> {
              boolean granted = Session.login(this, user, password);
              runOnUiThread(
                  () -> {
                    if (granted) {
                      goMain();
                    } else {
                      submit.setEnabled(true);
                      errorText.setText("账号或密码不正确");
                      passwordField.setText("");
                    }
                  });
            },
            "login-check")
        .start();
  }

  private TextView monoLabel(String value) {
    TextView view = text(value, 10, Tokens.DIM, false);
    view.setTypeface(Tokens.mono());
    view.setLetterSpacing(.12f);
    view.setPadding(0, dp(22), 0, dp(6));
    return view;
  }

  private EditText field() {
    EditText input = new EditText(this);
    input.setTextColor(Tokens.TEXT);
    input.setHintTextColor(Tokens.DIM);
    input.setTextSize(16);
    input.setSingleLine(true);
    input.setTypeface(Tokens.mono());
    input.setPadding(0, dp(10), 0, dp(10));
    input.setBackground(rounded(Tokens.PANEL_2, 12));
    input.setPadding(dp(14), dp(10), dp(14), dp(10));
    return input;
  }

  private GradientDrawable underline() {
    GradientDrawable shape = new GradientDrawable();
    shape.setColor(Color.TRANSPARENT);
    shape.setStroke(dp(1), Tokens.LINE);
    return shape;
  }

  private GradientDrawable rounded(int color, int radius) {
    GradientDrawable shape = new GradientDrawable();
    shape.setColor(color);
    shape.setCornerRadius(dp(radius));
    return shape;
  }

  private TextView text(String value, int size, int color, boolean bold) {
    TextView view = new TextView(this);
    view.setText(value);
    view.setTextSize(size);
    view.setTextColor(color);
    if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
    return view;
  }

  private int dp(int value) {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }
}
