package edu.swu.facelab.core;

/**
 * Pure helpers behind the passive live check: upstream-compatible crop boxes and cheap
 * picture-quality descriptors. No Android types here, so the JVM suite covers them directly.
 */
public final class PadFeatures {
  /** Input side both MiniFASNet variants expect. */
  public static final int PAD_SIZE = 80;

  private PadFeatures() {}

  /**
   * Port of upstream {@code CropImage._get_new_box}: a context window centred on the face box,
   * scaled by the model's own ratio and clamped into the frame.
   *
   * @return inclusive {left, top, right, bottom} in source-image pixels
   */
  public static int[] cropBox(int width, int height, float[] face, float scaleLimit) {
    if (face == null || face.length < 4) throw new IllegalArgumentException("face row");
    float boxW = face[2] - face[0] + 1, boxH = face[3] - face[1] + 1;
    if (!(boxW > 0) || !(boxH > 0) || width < 2 || height < 2)
      throw new IllegalArgumentException("degenerate crop");
    float scale = Math.min(scaleLimit, Math.min((width - 1) / boxW, (height - 1) / boxH));
    float w = boxW * scale, h = boxH * scale;
    float cx = face[0] + boxW / 2f, cy = face[1] + boxH / 2f;
    float left = cx - w / 2f, top = cy - h / 2f;
    float right = cx + w / 2f, bottom = cy + h / 2f;
    if (left < 0) {
      right -= left;
      left = 0;
    }
    if (top < 0) {
      bottom -= top;
      top = 0;
    }
    if (right > width - 1) {
      left -= right - width + 1;
      right = width - 1;
    }
    if (bottom > height - 1) {
      top -= bottom - height + 1;
      bottom = height - 1;
    }
    int l = (int) left, t = (int) top, r = (int) right, b = (int) bottom;
    if (l < 0) l = 0;
    if (t < 0) t = 0;
    if (r > width - 1) r = width - 1;
    if (b > height - 1) b = height - 1;
    if (r <= l) r = Math.min(width - 1, l + 1);
    if (b <= t) b = Math.min(height - 1, t + 1);
    return new int[] {l, t, r, b};
  }

  /**
   * Descriptors of one native-resolution patch, as the AI process reports them per face:
   * {Laplacian variance (focus), mean luma, luma standard deviation (contrast)}.
   *
   * <p>The variance is computed before any resize: rescaling to 80x80 would manufacture detail
   * that a blurred capture does not have, which is exactly what this number is meant to detect.
   */
  public static float[] quality(int[] pixels, int width, int height) {
    if (pixels == null || width < 3 || height < 3 || pixels.length < width * height)
      throw new IllegalArgumentException("patch too small");
    int count = width * height;
    float[] gray = new float[count];
    double sum = 0;
    for (int i = 0; i < count; i++) {
      int color = pixels[i];
      float luma =
          .299f * ((color >> 16) & 255) + .587f * ((color >> 8) & 255) + .114f * (color & 255);
      gray[i] = luma;
      sum += luma;
    }
    double mean = sum / count, spread = 0;
    for (float value : gray) spread += (value - mean) * (value - mean);
    double variance = spread / count;
    double laplacianSum = 0, laplacianSquare = 0;
    int interior = 0;
    for (int y = 1; y < height - 1; y++)
      for (int x = 1; x < width - 1; x++) {
        int i = y * width + x;
        float laplacian = gray[i - 1] + gray[i + 1] + gray[i - width] + gray[i + width] - 4 * gray[i];
        laplacianSum += laplacian;
        laplacianSquare += laplacian * laplacian;
        interior++;
      }
    double laplacianMean = interior == 0 ? 0 : laplacianSum / interior;
    double focus = interior == 0 ? 0 : laplacianSquare / interior - laplacianMean * laplacianMean;
    return new float[] {(float) Math.max(0, focus), (float) mean, (float) Math.sqrt(variance)};
  }
}
