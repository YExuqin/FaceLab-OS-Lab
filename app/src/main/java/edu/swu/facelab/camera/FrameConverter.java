package edu.swu.facelab.camera;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import androidx.camera.core.ImageProxy;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

public final class FrameConverter {
  /** Long side of the frame handed to the AI process; larger frames are scaled down first. */
  private static final int MAX_SIDE = 1280;
  /** One Binder payload stays well under the transaction limit. */
  private static final int MAX_BYTES = 380_000;

  private FrameConverter() {}

  /**
   * Encodes one camera frame as JPEG. The analysis stream is YUV_420_888: requesting RGBA made the
   * camera stack advertise only a reduced size list on the test device (frames arrived 480x640),
   * which silently cost the 4.0x PAD view the pixels it needs. YUV is also the native format, so the
   * extra conversion disappears.
   */
  public static byte[] jpeg(ImageProxy image) {
    Rect crop = image.getCropRect();
    int width = crop.width() & ~1, height = crop.height() & ~1;
    if (width <= 0 || height <= 0) throw new IllegalArgumentException("Invalid crop");
    byte[] nv21 = nv21(image, crop, width, height);
    ByteArrayOutputStream raw = new ByteArrayOutputStream();
    YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, width, height, null);
    if (!yuv.compressToJpeg(new Rect(0, 0, width, height), 88, raw))
      throw new IllegalArgumentException("YUV encode failed");
    byte[] encoded = raw.toByteArray();
    // Rotation happens in the AI process: doing it here meant decode, rotate, re-encode, which cost
    // roughly a hundred milliseconds per frame on the test device.
    if (Math.max(width, height) <= MAX_SIDE && encoded.length <= MAX_BYTES) return encoded;
    return fit(encoded);
  }

  /** The IPC byte budget, applied only when a frame is bigger than the budget allows. */
  private static byte[] fit(byte[] encoded) {
    Bitmap bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.length);
    if (bitmap == null) throw new IllegalArgumentException("Invalid camera frame");
    Bitmap upright = bitmap;
    try {
      int longest = Math.max(upright.getWidth(), upright.getHeight());
      Bitmap scaled = upright;
      if (longest > MAX_SIDE)
        scaled =
            Bitmap.createScaledBitmap(
                upright,
                Math.max(1, upright.getWidth() * MAX_SIDE / longest),
                Math.max(1, upright.getHeight() * MAX_SIDE / longest),
                true);
      try {
        for (int quality = 88; ; quality -= 8) {
          ByteArrayOutputStream out = new ByteArrayOutputStream();
          scaled.compress(Bitmap.CompressFormat.JPEG, Math.max(60, quality), out);
          byte[] data = out.toByteArray();
          if (data.length <= MAX_BYTES) return data;
          if (quality <= 60) throw new IllegalArgumentException("Frame exceeds IPC budget");
        }
      } finally {
        if (scaled != upright) scaled.recycle();
      }
    } finally {
      if (upright != bitmap) upright.recycle();
      bitmap.recycle();
    }
  }

  /** Packs the three planes into NV21 (Y then interleaved V/U), honouring crop and strides. */
  static byte[] nv21(ImageProxy image, Rect crop, int width, int height) {
    ImageProxy.PlaneProxy[] planes = image.getPlanes();
    if (planes.length < 3) throw new IllegalArgumentException("Expected YUV_420_888 planes");
    // Copy each plane once. Indexing a direct ByteBuffer per pixel dominated the frame time
    // (315 ms of a 444 ms budget on the test device); plain arrays are an order of magnitude cheaper.
    byte[] luma = planeBytes(planes[0]);
    byte[] chromaV = planeBytes(planes[2]);
    byte[] chromaU = planeBytes(planes[1]);
    int lumaRow = planes[0].getRowStride(), lumaPixel = planes[0].getPixelStride();
    int vRow = planes[2].getRowStride(), vPixel = planes[2].getPixelStride();
    int uRow = planes[1].getRowStride(), uPixel = planes[1].getPixelStride();
    byte[] out = new byte[width * height + 2 * ((width / 2) * (height / 2))];
    int base = crop.top * lumaRow + crop.left * lumaPixel;
    if (lumaRow < width * lumaPixel) throw new IllegalArgumentException("Invalid luma stride");
    int position = 0;
    for (int y = 0; y < height; y++) {
      int row = base + y * lumaRow;
      if (row + width > luma.length) throw new IllegalArgumentException("Incomplete luma plane");
      if (lumaPixel == 1) System.arraycopy(luma, row, out, position, width);
      else
        for (int x = 0; x < width; x++) out[position + x] = luma[row + x * lumaPixel];
      position += width;
    }
    int vBase = (crop.top / 2) * vRow + (crop.left / 2) * vPixel;
    int uBase = (crop.top / 2) * uRow + (crop.left / 2) * uPixel;
    for (int y = 0; y < height / 2; y++) {
      int vLine = vBase + y * vRow, uLine = uBase + y * uRow;
      for (int x = 0; x < width / 2; x++) {
        out[position++] = chromaV[vLine + x * vPixel];
        out[position++] = chromaU[uLine + x * uPixel];
      }
    }
    return out;
  }

  /** One bulk read of a camera plane; the buffer position is honoured. */
  private static byte[] planeBytes(ImageProxy.PlaneProxy plane) {
    ByteBuffer buffer = plane.getBuffer().duplicate();
    byte[] out = new byte[buffer.remaining()];
    buffer.get(out);
    return out;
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
