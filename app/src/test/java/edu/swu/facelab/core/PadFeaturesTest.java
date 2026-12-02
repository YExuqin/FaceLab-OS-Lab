package edu.swu.facelab.core;

import static org.junit.Assert.*;

import org.junit.Test;

public class PadFeaturesTest {
  @Test
  public void cropIsCentredAndScaledByModelRatio() {
    float[] face = {100, 100, 199, 199};
    int[] box = PadFeatures.cropBox(1000, 1000, face, 2.7f);
    assertEquals(2.7f, (box[2] - box[0] + 1) / 100f, .02f);
    assertEquals(0, (box[0] + box[2]) / 2 - 150, 1);
    assertEquals(0, (box[1] + box[3]) / 2 - 150, 1);
  }

  @Test
  public void cropIsClampedIntoTheFrame() {
    float[] face = {0, 0, 99, 99};
    int[] box = PadFeatures.cropBox(640, 480, face, 4f);
    assertTrue(box[0] >= 0 && box[1] >= 0);
    assertTrue(box[2] <= 639 && box[3] <= 479);
    assertTrue(box[2] > box[0] && box[3] > box[1]);
  }

  @Test
  public void cropNeverExceedsTheRequestedRatioAtFrameEdge() {
    // A face in the corner cannot grow to 4x, so the ratio is bounded by the frame instead.
    float[] face = {0, 0, 40, 40};
    int[] box = PadFeatures.cropBox(200, 200, face, 4f);
    assertTrue(box[2] - box[0] + 1 <= 200);
    assertTrue(box[3] - box[1] + 1 <= 200);
  }

  @Test(expected = IllegalArgumentException.class)
  public void degenerateFaceRejected() {
    PadFeatures.cropBox(640, 480, new float[] {10, 10, 9, 9}, 2.7f);
  }

  @Test
  public void flatPatchHasNoFocusEnergy() {
    int size = 12;
    int[] pixels = new int[size * size];
    java.util.Arrays.fill(pixels, 0xFF808080);
    float[] measured = PadFeatures.quality(pixels, size, size);
    assertEquals(0f, measured[0], 1e-3f);
    assertEquals(128f, measured[1], .5f);
    assertEquals(0f, measured[2], 1e-3f);
  }

  @Test
  public void detailedPatchScoresHigherThanABlurredOne() {
    int size = 16;
    int[] sharp = new int[size * size], soft = new int[size * size];
    for (int y = 0; y < size; y++)
      for (int x = 0; x < size; x++) {
        int value = (x / 2 + y / 2) % 2 == 0 ? 20 : 235;
        sharp[y * size + x] = 0xFF000000 | (value << 16) | (value << 8) | value;
        soft[y * size + x] = 0xFF000000 | (128 << 16) | (128 << 8) | 128;
      }
    assertTrue(PadFeatures.quality(sharp, size, size)[0] > 1000f);
    assertTrue(PadFeatures.quality(soft, size, size)[0] < 1f);
  }

  @Test
  public void contrastSeparatesAFlatWallFromAFacePatch() {
    int size = 12;
    int[] flat = new int[size * size], varied = new int[size * size];
    java.util.Arrays.fill(flat, 0xFF909090);
    for (int i = 0; i < varied.length; i++) {
      int value = i % 3 == 0 ? 40 : 210;
      varied[i] = 0xFF000000 | (value << 16) | (value << 8) | value;
    }
    assertTrue(PadFeatures.quality(varied, size, size)[2] > PadFeatures.quality(flat, size, size)[2]);
  }
}
