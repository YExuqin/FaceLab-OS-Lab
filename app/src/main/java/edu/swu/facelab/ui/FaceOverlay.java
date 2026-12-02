package edu.swu.facelab.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;
import java.util.Locale;

public final class FaceOverlay extends View {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private float[] rows = new float[0];
  private String[] labels = new String[0];
  private int imageWidth = 1, imageHeight = 1;
  private boolean details;
  private int accent = 0xFFF5A524, alert = 0xFFF2554D, ink = 0xFFECEDEF;
  private boolean fill = false;
  private boolean mirror = true;

  /** Match the preview scale type: fill crops the frame, fit letterboxes it. */
  public void setFill(boolean value) {
    fill = value;
  }

  /** Front previews are mirrored; back previews are not. */
  public void setMirror(boolean value) {
    mirror = value;
    invalidate();
  }

  public void setPalette(int accentColor, int alertColor, int textColor) {
    accent = accentColor;
    alert = alertColor;
    ink = textColor;
    invalidate();
  }

  public FaceOverlay(Context context) {
    super(context);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  public void update(float[] faces, int width, int height) {
    update(faces, width, height, null);
  }

  /** Labels run parallel to the 15-float face rows and are drawn beside each box. */
  public void update(float[] faces, int width, int height, String[] names) {
    rows = faces == null ? new float[0] : faces;
    labels = names == null ? new String[0] : names;
    imageWidth = Math.max(1, width);
    imageHeight = Math.max(1, height);
    invalidate();
  }

  public void clear() {
    rows = new float[0];
    invalidate();
  }

  public void setDetails(boolean visible) {
    details = visible;
    invalidate();
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    float scale =
        fill
            ? Math.max((float) getWidth() / imageWidth, (float) getHeight() / imageHeight)
            : Math.min((float) getWidth() / imageWidth, (float) getHeight() / imageHeight);
    float dx = (getWidth() - imageWidth * scale) / 2, dy = (getHeight() - imageHeight * scale) / 2;
    paint.setStrokeWidth(2 * getResources().getDisplayMetrics().density);
    paint.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);
    for (int i = 0; i + 14 < rows.length; i += 15) {
      boolean attack =
          labels.length > i / 15 && labels[i / 15] != null && labels[i / 15].startsWith("攻击");
      paint.setColor(attack ? alert : accent);
      paint.setStyle(Paint.Style.STROKE);
      float left = dx + (mirror ? imageWidth - rows[i + 2] : rows[i]) * scale,
          top = dy + rows[i + 1] * scale,
          right = dx + (mirror ? imageWidth - rows[i] : rows[i + 2]) * scale,
          bottom = dy + rows[i + 3] * scale;
      float d = getResources().getDisplayMetrics().density;
      float corner = Math.min(22 * d, Math.min(right - left, bottom - top) / 4);
      // Quiet corner brackets keep the face visible; diagnostic detail is opt-in.
      canvas.drawLine(left, top + corner, left, top, paint);
      canvas.drawLine(left, top, left + corner, top, paint);
      canvas.drawLine(right - corner, top, right, top, paint);
      canvas.drawLine(right, top, right, top + corner, paint);
      canvas.drawLine(left, bottom - corner, left, bottom, paint);
      canvas.drawLine(left, bottom, left + corner, bottom, paint);
      canvas.drawLine(right - corner, bottom, right, bottom, paint);
      canvas.drawLine(right, bottom, right, bottom - corner, paint);
      int faceIndex = i / 15;
      String label = faceIndex < labels.length ? labels[faceIndex] : null;
      if (label != null && !label.isEmpty()) {
        float density = getResources().getDisplayMetrics().density;
        float pad = 7 * density;
        float textHeight = 15 * density;
        float textWidth = paint.measureText(label);
        float boxLeft = Math.max(4 * density, left);
        float baseline = top - 9 * density;
        if (baseline < 18 * density) baseline = Math.min(bottom - 6 * density, top + textHeight * 2);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(attack ? alert : 0xFFFFFFFF);
        canvas.drawRoundRect(
            boxLeft,
            baseline - textHeight,
            boxLeft + textWidth + 2 * pad,
            baseline + 5 * density,
            9 * density,
            9 * density,
            paint);
        paint.setColor(attack ? 0xFFFFFFFF : 0xFF111315);
        canvas.drawText(label, boxLeft + pad, baseline, paint);
      }
      if (!details) continue;
      paint.setStyle(Paint.Style.FILL);
      float density = getResources().getDisplayMetrics().density;
      canvas.drawText(
          String.format(Locale.US, "%.2f", rows[i + 4]),
          Math.max(8 * density, left + 6 * density),
          Math.max(54 * density, top - 6 * density),
          paint);
      paint.setColor(Color.rgb(255, 202, 107));
      for (int k = 0; k < 5; k++)
        canvas.drawCircle(
            dx + (mirror ? imageWidth - rows[i + 5 + 2 * k] : rows[i + 5 + 2 * k]) * scale,
            dy + rows[i + 6 + 2 * k] * scale,
            3 * getResources().getDisplayMetrics().density,
            paint);
    }
  }
}
