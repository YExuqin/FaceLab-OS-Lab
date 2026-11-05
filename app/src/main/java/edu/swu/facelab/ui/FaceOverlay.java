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
  private int imageWidth = 1, imageHeight = 1;
  private boolean details;

  public FaceOverlay(Context context) {
    super(context);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  public void update(float[] faces, int width, int height) {
    rows = faces == null ? new float[0] : faces;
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
    float scale = Math.min((float) getWidth() / imageWidth, (float) getHeight() / imageHeight);
    float dx = (getWidth() - imageWidth * scale) / 2, dy = (getHeight() - imageHeight * scale) / 2;
    paint.setStrokeWidth(2 * getResources().getDisplayMetrics().density);
    paint.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);
    for (int i = 0; i + 14 < rows.length; i += 15) {
      paint.setColor(Color.rgb(168, 201, 255));
      paint.setStyle(Paint.Style.STROKE);
      float left = dx + (imageWidth - rows[i + 2]) * scale,
          top = dy + rows[i + 1] * scale,
          right = dx + (imageWidth - rows[i]) * scale,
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
            dx + (imageWidth - rows[i + 5 + 2 * k]) * scale,
            dy + rows[i + 6 + 2 * k] * scale,
            3 * getResources().getDisplayMetrics().density,
            paint);
    }
  }
}
