package edu.swu.facelab.ui.widget;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Equal-weight segmented selector; used for thread count, detector size and theme mode. */
public final class SegmentedControl extends LinearLayout {
  public interface OnSelect {
    void onSelect(int index);
  }

  private final String[] labels;
  private int selected;
  private OnSelect callback;

  public SegmentedControl(Context context, String[] labels, int selected) {
    super(context);
    this.labels = labels.clone();
    this.selected = Math.max(0, Math.min(selected, labels.length - 1));
    setOrientation(HORIZONTAL);
    setPadding(dp(3), dp(3), dp(3), dp(3));
    setBackground(shape(Tokens.PANEL_2, Tokens.RADIUS_S, 0));
    for (int i = 0; i < labels.length; i++) {
      final int index = i;
      TextView cell = new TextView(context);
      cell.setText(labels[i]);
      cell.setGravity(Gravity.CENTER);
      cell.setTextSize(12);
      cell.setTypeface(Tokens.mono(), Typeface.NORMAL);
      cell.setPadding(0, dp(7), 0, dp(7));
      cell.setOnClickListener(
          v -> {
            if (index == this.selected) return;
            this.selected = index;
            paint();
            if (callback != null) callback.onSelect(index);
          });
      addView(cell, new LayoutParams(0, -2, 1));
    }
    paint();
  }

  public void setOnSelect(OnSelect value) {
    callback = value;
  }

  public int getSelected() {
    return selected;
  }

  public void setSelected(int index) {
    selected = Math.max(0, Math.min(index, labels.length - 1));
    paint();
  }

  private void paint() {
    for (int i = 0; i < getChildCount(); i++) {
      TextView cell = (TextView) getChildAt(i);
      boolean on = i == selected;
      cell.setTextColor(on ? Tokens.ON_ACCENT : Tokens.DIM);
      cell.setBackground(on ? shape(Tokens.ACCENT, Tokens.RADIUS_S - 1, 0) : null);
      cell.setTypeface(Tokens.mono(), on ? Typeface.BOLD : Typeface.NORMAL);
    }
  }

  private android.graphics.drawable.Drawable shape(int color, int radius, int stroke) {
    android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    if (stroke != 0) d.setStroke(dp(1), stroke);
    return d;
  }

  private int dp(int value) {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }
}
