package edu.swu.facelab.camera;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import androidx.camera.core.ImageProxy;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

public final class FrameConverter {
  private FrameConverter() {}

  public static byte[] jpeg(ImageProxy image) {
    ImageProxy.PlaneProxy plane = image.getPlanes()[0];
    Bitmap raw =
        rgbaBitmap(
            plane.getBuffer(),
            image.getWidth(),
            image.getHeight(),
            plane.getPixelStride(),
            plane.getRowStride());
    Rect crop = image.getCropRect();
    Matrix rotation = new Matrix();
    rotation.postRotate(image.getImageInfo().getRotationDegrees());
    Bitmap upright =
        Bitmap.createBitmap(raw, crop.left, crop.top, crop.width(), crop.height(), rotation, true);
    if (raw != upright) raw.recycle();
    int longest = Math.max(upright.getWidth(), upright.getHeight());
    Bitmap small =
        longest > 640
            ? Bitmap.createScaledBitmap(
                upright,
                Math.max(1, upright.getWidth() * 640 / longest),
                Math.max(1, upright.getHeight() * 640 / longest),
                true)
            : upright;
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    small.compress(Bitmap.CompressFormat.JPEG, 90, output);
    if (small != upright) small.recycle();
    upright.recycle();
    byte[] data = output.toByteArray();
    if (data.length > 400_000) throw new IllegalArgumentException("Frame exceeds IPC budget");
    return data;
  }

  /** Decode CameraX RGBA bytes while respecting row padding and buffer position. */
  public static Bitmap rgbaBitmap(
      ByteBuffer source, int width, int height, int pixelStride, int rowStride) {
    if (width <= 0 || height <= 0 || pixelStride < 4 || rowStride < (long) width * pixelStride)
      throw new IllegalArgumentException("Invalid RGBA layout");
    ByteBuffer bytes = source.duplicate();
    int base = bytes.position();
    long required = (long) (height - 1) * rowStride + (long) (width - 1) * pixelStride + 4;
    if (required > bytes.remaining()) throw new IllegalArgumentException("Incomplete RGBA plane");
    if (pixelStride == 4) {
      Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
      bitmap.setHasAlpha(false);
      if (rowStride == width * 4) {
        bytes.limit(base + Math.multiplyExact(Math.multiplyExact(width, height), 4));
        bitmap.copyPixelsFromBuffer(bytes);
      } else {
        byte[] packed = new byte[Math.multiplyExact(Math.multiplyExact(width, height), 4)];
        for (int y = 0; y < height; y++) {
          bytes.position(base + y * rowStride);
          bytes.get(packed, y * width * 4, width * 4);
        }
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(packed));
      }
      return bitmap;
    }
    int[] colors = new int[width * height];
    for (int y = 0; y < height; y++)
      for (int x = 0; x < width; x++) {
        int offset = base + y * rowStride + x * pixelStride;
        int r = bytes.get(offset) & 255,
            g = bytes.get(offset + 1) & 255,
            b = bytes.get(offset + 2) & 255;
        colors[y * width + x] = 0xff000000 | (r << 16) | (g << 8) | b;
      }
    return Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888);
  }
}
