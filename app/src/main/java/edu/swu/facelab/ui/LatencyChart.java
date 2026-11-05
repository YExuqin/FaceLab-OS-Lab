package edu.swu.facelab.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

public final class LatencyChart extends View {
  private final float[] values = new float[60];
  private int size, index;
  private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

  public LatencyChart(Context context) {
    super(context);
    setContentDescription("最近60帧端到端时延折线");
  }

  public void push(float milliseconds) {
    values[index] = milliseconds;
    index = (index + 1) % 60;
    size = Math.min(60, size + 1);
    invalidate();
  }

  @Override
  protected void onDraw(Canvas c) {
    super.onDraw(c);
    p.setColor(Color.rgb(50, 70, 105));
    p.setStrokeWidth(1);
    c.drawLine(0, getHeight() - 8, getWidth(), getHeight() - 8, p);
    float max = 100;
    for (int i = 0; i < size; i++) max = Math.max(max, values[i]);
    p.setColor(Color.rgb(132, 183, 255));
    p.setStrokeWidth(3);
    for (int i = 1; i < size; i++) {
      int a = (index - size + i - 1 + 60) % 60, b = (a + 1) % 60;
      c.drawLine(
          (i - 1) * getWidth() / 59f,
          getHeight() - 8 - values[a] / max * (getHeight() - 16),
          i * getWidth() / 59f,
          getHeight() - 8 - values[b] / max * (getHeight() - 16),
          p);
    }
  }
}
