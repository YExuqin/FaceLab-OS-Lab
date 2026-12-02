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
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private int lineColor = 0xFFF5A524, gridColor = 0xFF2B2F35;
  private int fillColor = 0x22F5A524;

  public LatencyChart(Context context) {
    super(context);
    setContentDescription("最近60帧端到端时延折线");
  }

  public void setColors(int line, int grid) {
    lineColor = line;
    gridColor = grid;
    fillColor = (line & 0x00FFFFFF) | 0x22000000;
    invalidate();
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
    for (int row = 0; row < 3; row++) {
      float y = getHeight() - 8 - row * (getHeight() - 18) / 3f;
      p.setColor(gridColor);
      p.setStrokeWidth(row == 0 ? 2 : 1);
      c.drawLine(0, y, getWidth(), y, p);
    }
    float max = 100;
    for (int i = 0; i < size; i++) max = Math.max(max, values[i]);
    if (size > 1) {
      fill.setColor(fillColor);
      android.graphics.Path area = new android.graphics.Path();
      area.moveTo(0, getHeight() - 8);
      for (int i = 0; i < size; i++) {
        int idx = (index - size + i + 60) % 60;
        area.lineTo(i * getWidth() / 59f, getHeight() - 8 - values[idx] / max * (getHeight() - 16));
      }
      area.lineTo((size - 1) * getWidth() / 59f, getHeight() - 8);
      area.close();
      c.drawPath(area, fill);
    }
    p.setColor(lineColor);
    p.setStrokeWidth(2);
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
