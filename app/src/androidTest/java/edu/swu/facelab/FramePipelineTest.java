package edu.swu.facelab;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import edu.swu.facelab.camera.FrameConverter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class FramePipelineTest {
  @Test
  public void rgbaHandlesChannelsPaddingPositionAndPixelStride() {
    for (int stride : new int[] {4, 8}) {
      ByteBuffer input = ByteBuffer.allocateDirect(80);
      int base = 3, row = 24;
      int[] colors = {Color.RED, Color.GREEN, Color.BLUE, Color.WHITE};
      for (int y = 0; y < 2; y++)
        for (int x = 0; x < 2; x++) {
          int color = colors[y * 2 + x], offset = base + y * row + x * stride;
          input.put(offset, (byte) Color.red(color));
          input.put(offset + 1, (byte) Color.green(color));
          input.put(offset + 2, (byte) Color.blue(color));
          input.put(offset + 3, (byte) 255);
        }
      input.position(base);
      input.limit(base + row + stride + 4);
      Bitmap image = FrameConverter.rgbaBitmap(input, 2, 2, stride, row);
      for (int y = 0; y < 2; y++)
        for (int x = 0; x < 2; x++) assertEquals(colors[y * 2 + x], image.getPixel(x, y));
      assertEquals(base, input.position());
      image.recycle();
    }
    ByteBuffer tight = ByteBuffer.allocateDirect(8);
    tight.put(new byte[] {(byte) 255, 0, 0, (byte) 255, 0, 0, (byte) 255, (byte) 255}).rewind();
    Bitmap image = FrameConverter.rgbaBitmap(tight, 2, 1, 4, 8);
    assertEquals(Color.RED, image.getPixel(0, 0));
    assertEquals(Color.BLUE, image.getPixel(1, 0));
    image.recycle();
  }

  @Test
  public void conversionStageBenchmark() throws Exception {
    ByteBuffer input = ByteBuffer.allocateDirect(640 * 480 * 4);
    for (int y = 0; y < 480; y++)
      for (int x = 0; x < 640; x++)
        input.put((byte) x).put((byte) y).put((byte) (x + y)).put((byte) 255);
    input.rewind();
    String label = InstrumentationRegistry.getArguments().getString("benchmark_label", "current");
    if (!label.matches("[a-zA-Z0-9_-]+"))
      throw new IllegalArgumentException("Unsafe benchmark label");
    File output =
        new File(
            InstrumentationRegistry.getInstrumentation().getTargetContext().getFilesDir(),
            "conversion-" + label + ".csv");
    try (PrintWriter csv = new PrintWriter(output)) {
      csv.println("repeat,iteration,rgba_ms,rotate_ms,jpeg_ms");
      for (int repeat = 0; repeat < 3; repeat++)
        for (int i = -5; i < 30; i++) {
          long a = System.nanoTime();
          Bitmap raw = FrameConverter.rgbaBitmap(input, 640, 480, 4, 2560);
          long b = System.nanoTime();
          Matrix rotation = new Matrix();
          rotation.postRotate(90);
          Bitmap upright = Bitmap.createBitmap(raw, 0, 0, 640, 480, rotation, true);
          long c = System.nanoTime();
          ByteArrayOutputStream bytes = new ByteArrayOutputStream();
          assertTrue(upright.compress(Bitmap.CompressFormat.JPEG, 90, bytes));
          long d = System.nanoTime();
          assertTrue(bytes.size() > 0);
          if (i >= 0)
            csv.printf(
                Locale.US,
                "%d,%d,%.6f,%.6f,%.6f%n",
                repeat + 1,
                i + 1,
                (b - a) / 1e6,
                (c - b) / 1e6,
                (d - c) / 1e6);
          if (raw != upright) raw.recycle();
          upright.recycle();
        }
    }
  }
}
