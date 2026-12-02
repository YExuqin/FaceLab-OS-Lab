package edu.swu.facelab.ui.widget;

import android.content.Context;
import android.graphics.Typeface;

/**
 * Design tokens borrowed from the campus shell the client asked us to follow: light grey canvas,
 * white cards with generous radii, one blue primary, one orange highlight.
 */
public final class Tokens {
  public static final int RADIUS_S = 8, RADIUS_M = 16, RADIUS_L = 22, RADIUS_PILL = 30;

  public static boolean dark = false;

  public static int BG, PANEL, PANEL_2, LINE, TEXT, DIM, ACCENT, ORANGE, OK, ALERT, ON_ACCENT;

  private Tokens() {}

  public static void apply(Context context) {
    dark = ThemePrefs.isDark(context);
    if (dark) {
      BG = 0xFF121316;
      PANEL = 0xFF1C1E22;
      PANEL_2 = 0xFF26282D;
      LINE = 0xFF303338;
      TEXT = 0xFFF2F3F5;
      DIM = 0xFF9AA0A8;
      ACCENT = 0xFF4C8DFF;
      ORANGE = 0xFFFFA733;
      OK = 0xFF3DD68C;
      ALERT = 0xFFFF6B6B;
      ON_ACCENT = 0xFF0E1116;
    } else {
      BG = 0xFFF1F2F4;
      PANEL = 0xFFFFFFFF;
      PANEL_2 = 0xFFF3F4F6;
      LINE = 0xFFE9EAEC;
      TEXT = 0xFF111315;
      DIM = 0xFF8E939B;
      ACCENT = 0xFF2F7DFF;
      ORANGE = 0xFFFF9F1C;
      OK = 0xFF12B76A;
      ALERT = 0xFFF2555A;
      ON_ACCENT = 0xFFFFFFFF;
    }
  }

  /** Small technical labels keep a mono face; everything else uses the system sans. */
  public static Typeface mono() {
    return Typeface.MONOSPACE;
  }
}
