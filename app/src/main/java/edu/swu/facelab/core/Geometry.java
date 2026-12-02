package edu.swu.facelab.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class Geometry {
  private Geometry() {}

  public static final float[] ALIGN_POINTS = {
    38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f,
    92.2041f
  };

  public static float iou(float[] a, float[] b) {
    float intersection =
        Math.max(0, Math.min(a[2], b[2]) - Math.max(a[0], b[0]))
            * Math.max(0, Math.min(a[3], b[3]) - Math.max(a[1], b[1]));
    float areaA = Math.max(0, a[2] - a[0]) * Math.max(0, a[3] - a[1]);
    float areaB = Math.max(0, b[2] - b[0]) * Math.max(0, b[3] - b[1]);
    float union = areaA + areaB - intersection;
    return union > 0 ? intersection / union : 0;
  }

  /** Rows: x1,y1,x2,y2,score, five (x,y) points. */
  public static List<float[]> nms(List<float[]> input, float threshold) {
    List<float[]> ordered = new ArrayList<>(input), kept = new ArrayList<>();
    ordered.sort(Comparator.comparingDouble((float[] a) -> -a[4]));
    for (float[] row : ordered) {
      boolean overlap = false;
      for (float[] other : kept)
        if (iou(row, other) > threshold) {
          overlap = true;
          break;
        }
      if (!overlap) kept.add(row);
    }
    return kept;
  }

  /** Least-squares similarity x'=a*x-b*y+tx, y'=b*x+a*y+ty. */
  public static float[] similarity(float[] source, float[] target) {
    if (source.length != 10 || target.length != 10)
      throw new IllegalArgumentException("five landmarks required");
    double sx = 0, sy = 0, tx = 0, ty = 0;
    for (int i = 0; i < 5; i++) {
      sx += source[2 * i];
      sy += source[2 * i + 1];
      tx += target[2 * i];
      ty += target[2 * i + 1];
    }
    sx /= 5;
    sy /= 5;
    tx /= 5;
    ty /= 5;
    double denominator = 0, numeratorA = 0, numeratorB = 0;
    for (int i = 0; i < 5; i++) {
      double x = source[2 * i] - sx,
          y = source[2 * i + 1] - sy,
          u = target[2 * i] - tx,
          v = target[2 * i + 1] - ty;
      denominator += x * x + y * y;
      numeratorA += x * u + y * v;
      numeratorB += x * v - y * u;
    }
    if (denominator < 1e-8) throw new IllegalArgumentException("degenerate landmarks");
    float a = (float) (numeratorA / denominator), b = (float) (numeratorB / denominator);
    return new float[] {
      a, -b, (float) (tx - a * sx + b * sy), b, a, (float) (ty - b * sx - a * sy), 0, 0, 1
    };
  }

  public static float[] normalize(float[] vector) {
    double norm = 0;
    for (float v : vector) {
      if (!Float.isFinite(v)) throw new IllegalArgumentException("nonfinite feature");
      norm += v * v;
    }
    if (norm < 1e-12) throw new IllegalArgumentException("zero feature");
    float[] out = vector.clone();
    norm = Math.sqrt(norm);
    for (int i = 0; i < out.length; i++) out[i] /= norm;
    return out;
  }

  public static float cosine(float[] a, float[] b) {
    if (a.length != b.length || a.length == 0)
      throw new IllegalArgumentException("feature dimension");
    double dot = 0, aa = 0, bb = 0;
    for (int i = 0; i < a.length; i++) {
      dot += a[i] * b[i];
      aa += a[i] * a[i];
      bb += b[i] * b[i];
    }
    return aa > 0 && bb > 0 ? (float) Math.max(-1, Math.min(1, dot / Math.sqrt(aa * bb))) : -1;
  }

  public static float softmaxLive(float[] logits) {
    return softmax3(logits)[1];
  }

  /** Three-class PAD distribution; index 1 is the live class of MiniFASNetV2. */
  public static float[] softmax3(float[] logits) {
    if (logits.length != 3) throw new IllegalArgumentException("3 PAD classes");
    float max = Math.max(logits[0], Math.max(logits[1], logits[2]));
    double sum = 0;
    for (float x : logits) sum += Math.exp(x - max);
    float[] out = new float[3];
    for (int i = 0; i < 3; i++) out[i] = (float) (Math.exp(logits[i] - max) / sum);
    return out;
  }

  public static int argmax(float[] values) {
    int best = 0;
    for (int i = 1; i < values.length; i++) if (values[i] > values[best]) best = i;
    return best;
  }
}
