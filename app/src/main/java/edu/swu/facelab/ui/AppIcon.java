package edu.swu.facelab.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Small, consistent line icons drawn at a 24-unit optical size. */
public final class AppIcon extends View {
  private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path path = new Path();
  private final String kind;
  private int color;

  public AppIcon(Context context) {
    this(context, "scan", 0xFF167A68);
  }

  public AppIcon(Context context, String kind, int color) {
    super(context);
    this.kind = kind;
    this.color = color;
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  public void setColor(int value) {
    color = value;
    invalidate();
  }

  @Override
  protected void onDraw(Canvas c) {
    super.onDraw(c);
    float size = Math.min(getWidth(), getHeight());
    c.save();
    c.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
    c.scale(size / 24, size / 24);
    p.setColor(color);
    p.setStyle(Paint.Style.STROKE);
    p.setStrokeWidth(1.65f);
    p.setStrokeCap(Paint.Cap.ROUND);
    p.setStrokeJoin(Paint.Join.ROUND);
    switch (kind) {
      case "scan":
        line(c, 8, 3, 4, 3, 4, 7);
        line(c, 16, 3, 20, 3, 20, 7);
        line(c, 4, 17, 4, 21, 8, 21);
        line(c, 20, 17, 20, 21, 16, 21);
        c.drawLine(8, 9, 8, 10, p);
        c.drawLine(16, 9, 16, 10, p);
        c.drawArc(8, 11, 16, 16, 20, 140, false, p);
        break;
      case "people":
        c.drawCircle(10, 8, 3, p);
        c.drawArc(4, 13, 16, 24, 180, 180, false, p);
        c.drawArc(15, 5, 21, 11, 270, 180, false, p);
        c.drawArc(15, 13, 23, 23, 270, 90, false, p);
        break;
      case "lab":
        c.drawLine(8, 3, 16, 3, p);
        line(c, 10, 3, 10, 10, 4, 19);
        line(c, 14, 3, 14, 10, 20, 19);
        line(c, 4, 19, 5, 21, 19, 21, 20, 19);
        c.drawLine(8, 15, 16, 15, p);
        c.drawCircle(12, 18, .55f, p);
        break;
      case "shield":
        line(c, 12, 3, 20, 6, 19, 14, 16, 18, 12, 21, 8, 18, 5, 14, 4, 6, 12, 3);
        line(c, 8, 11, 11, 14, 16, 9);
        break;
      case "plus":
        c.drawLine(12, 5, 12, 19, p);
        c.drawLine(5, 12, 19, 12, p);
        break;
      case "trash":
        c.drawLine(4, 6, 20, 6, p);
        line(c, 9, 6, 9, 3, 15, 3, 15, 6);
        line(c, 6, 6, 7, 21, 17, 21, 18, 6);
        c.drawLine(10, 10, 10, 17, p);
        c.drawLine(14, 10, 14, 17, p);
        break;
      case "close":
        c.drawLine(6, 6, 18, 18, p);
        c.drawLine(18, 6, 6, 18, p);
        break;
      case "check":
        c.drawCircle(12, 12, 9, p);
        line(c, 7, 12, 10.5f, 15.5f, 17, 9);
        break;
      case "arrow":
        line(c, 9, 5, 16, 12, 9, 19);
        break;
      case "details":
        c.drawCircle(12, 12, 9, p);
        c.drawLine(12, 11, 12, 17, p);
        c.drawCircle(12, 7.5f, .45f, p);
        break;
      default:
        c.drawCircle(12, 12, 8, p);
    }
    c.restore();
  }

  private void line(Canvas c, float... points) {
    path.reset();
    path.moveTo(points[0], points[1]);
    for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
    c.drawPath(path, p);
  }
}
