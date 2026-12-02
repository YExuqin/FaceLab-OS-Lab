package edu.swu.facelab.ui.widget;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

/** Light/dark choice: 0 follows the system, 1 forces light, 2 forces dark. */
public final class ThemePrefs {
  public static final int SYSTEM = 0, LIGHT = 1, DARK = 2;

  private static final String FILE = "facelab.ui";
  private static final String KEY = "theme_mode";

  private ThemePrefs() {}

  public static int mode(Context context) {
    return context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY, LIGHT);
  }

  public static void set(Context context, int value) {
    SharedPreferences store = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    store.edit().putInt(KEY, value).apply();
  }

  public static boolean isDark(Context context) {
    int mode = mode(context);
    if (mode == DARK) return true;
    if (mode == LIGHT) return false;
    int ui = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
    return ui == Configuration.UI_MODE_NIGHT_YES;
  }
}
