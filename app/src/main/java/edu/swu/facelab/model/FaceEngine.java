package edu.swu.facelab.model;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.os.Trace;
import edu.swu.facelab.core.Geometry;
import edu.swu.facelab.core.RunConfig;
import edu.swu.facelab.telemetry.EventLog;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Three genuine ONNX sessions, confined to one AI executor. ORT uses N intra-op threads. */
public final class FaceEngine implements AutoCloseable {
  private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
  private OrtSession detector, recognizer, pad;
  private final RunConfig config;
  private final EventLog log;
  private final Object cancellationLock = new Object();
  private OrtSession.RunOptions activeRun;
  private long activeRequestId = -1;

  public FaceEngine(Context context, RunConfig config, EventLog log)
      throws IOException, OrtException {
    this.config = config;
    this.log = log;
    try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
      options.setIntraOpNumThreads(config.threads);
      options.setInterOpNumThreads(1);
      options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
      try {
        detector = open(context, "scrfd_500m.onnx", options);
        recognizer =
            open(context, config.int8 ? "edgeface_xxs_int8.onnx" : "edgeface_xxs.onnx", options);
        pad = open(context, "minifasnet_v2.onnx", options);
      } catch (IOException | OrtException e) {
        close();
        throw e;
      }
    }
    log.event(
        "models_ready",
        0,
        Map.of(
            "config",
            config.label(),
            "backend",
            "ORT CPU",
            "ort_version",
            environment.getVersion()));
  }

  private OrtSession open(Context context, String file, OrtSession.SessionOptions options)
      throws IOException, OrtException {
    try (InputStream stream = context.getAssets().open("models/" + file)) {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] block = new byte[32768];
      int n;
      while ((n = stream.read(block)) != -1) bytes.write(block, 0, n);
      return environment.createSession(bytes.toByteArray(), options);
    }
  }

  public Bundle infer(byte[] jpeg, long id, long arrival) throws OrtException {
    Trace.beginSection("FaceLab.infer");
    Bitmap bitmap = null;
    try {
      synchronized (cancellationLock) {
        activeRun = new OrtSession.RunOptions();
        activeRequestId = id;
      }
      long start = SystemClock.elapsedRealtimeNanos();
      log.event("infer_start", id, Map.of("arrival_ns", arrival, "config", config.label()));
      bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
      if (bitmap == null) throw new IllegalArgumentException("Invalid camera frame");
      Bundle result = new Bundle();
      long t = SystemClock.elapsedRealtimeNanos();
      List<float[]> faces = detect(bitmap);
      long detEnd = SystemClock.elapsedRealtimeNanos();
      result.putDouble("detect_ms", (detEnd - t) / 1e6);
      result.putInt("face_count", faces.size());
      float[] flattened = new float[faces.size() * 15];
      for (int i = 0; i < faces.size(); i++)
        System.arraycopy(faces.get(i), 0, flattened, i * 15, 15);
      result.putFloatArray("faces", flattened);
      result.putFloat("live_score", -1);
      result.putInt("width", bitmap.getWidth());
      result.putInt("height", bitmap.getHeight());
      if (faces.size() == 1) {
        float[] face = faces.get(0);
        t = SystemClock.elapsedRealtimeNanos();
        Bitmap context = padCrop(bitmap, face);
        float score;
        try {
          score = Geometry.softmaxLive(run(pad, pixels(context, true, 0, 1), 80, 80));
        } finally {
          context.recycle();
        }
        result.putDouble("pad_ms", (SystemClock.elapsedRealtimeNanos() - t) / 1e6);
        result.putFloat("live_score", score);
        // Always extract one feature for controlled accuracy/latency comparisons. UI gates identity
        // on PAD.
        t = SystemClock.elapsedRealtimeNanos();
        Bitmap aligned = align(bitmap, Arrays.copyOfRange(face, 5, 15));
        try {
          result.putFloatArray(
              "embedding",
              Geometry.normalize(
                  run(recognizer, pixels(aligned, false, 127.5f, 127.5f), 112, 112)));
        } finally {
          aligned.recycle();
        }
        result.putDouble("recognize_ms", (SystemClock.elapsedRealtimeNanos() - t) / 1e6);
      }
      result.putLong("infer_start_ns", start);
      result.putLong("infer_end_ns", SystemClock.elapsedRealtimeNanos());
      result.putLong("request_id", id);
      result.putInt("ai_pid", Process.myPid());
      result.putInt("ai_tid", Process.myTid());
      result.putString("ai_thread", Thread.currentThread().getName());
      log.event(
          "infer_end",
          id,
          Map.of(
              "config",
              config.label(),
              "faces",
              faces.size(),
              "detect_ms",
              result.getDouble("detect_ms"),
              "pad_ms",
              result.getDouble("pad_ms"),
              "recognize_ms",
              result.getDouble("recognize_ms")));
      return result;
    } finally {
      if (bitmap != null) bitmap.recycle();
      synchronized (cancellationLock) {
        if (activeRun != null) {
          activeRun.close();
          activeRun = null;
          activeRequestId = -1;
        }
      }
      Trace.endSection();
    }
  }

  private float[] run(OrtSession session, float[] values, int width, int height)
      throws OrtException {
    try (OnnxTensor input =
            OnnxTensor.createTensor(
                environment, FloatBuffer.wrap(values), new long[] {1, 3, height, width});
        OrtSession.Result output =
            session.run(Map.of(session.getInputNames().iterator().next(), input), activeRun)) {
      FloatBuffer buffer = ((OnnxTensor) output.get(0)).getFloatBuffer();
      float[] out = new float[buffer.remaining()];
      buffer.get(out);
      return out;
    }
  }

  private List<float[]> detect(Bitmap image) throws OrtException {
    int side = config.detectorSize;
    float scale = Math.min((float) side / image.getWidth(), (float) side / image.getHeight());
    int width = Math.max(1, (int) (image.getWidth() * scale)),
        height = Math.max(1, (int) (image.getHeight() * scale));
    // Actual integer resize dimensions, separately inverted for x/y coordinates.
    float sx = (float) width / image.getWidth(), sy = (float) height / image.getHeight();
    Bitmap resized = Bitmap.createScaledBitmap(image, width, height, true),
        letterbox = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(letterbox);
    canvas.drawColor(Color.BLACK);
    canvas.drawBitmap(resized, 0, 0, null);
    float[] data = pixels(letterbox, false, 127.5f, 128f);
    letterbox.recycle();
    if (resized != image) resized.recycle();
    List<float[]> candidates = new ArrayList<>();
    try (OnnxTensor input =
            OnnxTensor.createTensor(
                environment, FloatBuffer.wrap(data), new long[] {1, 3, side, side});
        OrtSession.Result output =
            detector.run(Map.of(detector.getInputNames().iterator().next(), input), activeRun)) {
      if (output.size() != 9) throw new IllegalStateException("SCRFD KPS requires 9 outputs");
      for (int level = 0; level < 3; level++) {
        int stride = 8 << level, grid = side / stride;
        FloatBuffer scores = ((OnnxTensor) output.get(level)).getFloatBuffer();
        FloatBuffer boxes = ((OnnxTensor) output.get(level + 3)).getFloatBuffer();
        FloatBuffer points = ((OnnxTensor) output.get(level + 6)).getFloatBuffer();
        int count = grid * grid * 2;
        if (scores.remaining() != count
            || boxes.remaining() != count * 4
            || points.remaining() != count * 10)
          throw new IllegalStateException("Unexpected SCRFD output shapes");
        for (int index = 0; index < count; index++) {
          float confidence = scores.get(index);
          if (confidence < .5f) continue;
          float x = (index / 2 % grid) * stride, y = (index / 2 / grid) * stride;
          if (x >= width || y >= height) continue;
          float[] row = new float[15];
          row[0] = clamp((x - boxes.get(index * 4) * stride) / sx, 0, image.getWidth());
          row[1] = clamp((y - boxes.get(index * 4 + 1) * stride) / sy, 0, image.getHeight());
          row[2] = clamp((x + boxes.get(index * 4 + 2) * stride) / sx, 0, image.getWidth());
          row[3] = clamp((y + boxes.get(index * 4 + 3) * stride) / sy, 0, image.getHeight());
          row[4] = confidence;
          for (int k = 0; k < 5; k++) {
            row[5 + 2 * k] = (x + points.get(index * 10 + 2 * k) * stride) / sx;
            row[6 + 2 * k] = (y + points.get(index * 10 + 2 * k + 1) * stride) / sy;
          }
          if (row[2] > row[0] && row[3] > row[1]) candidates.add(row);
        }
      }
    }
    List<float[]> kept = Geometry.nms(candidates, .4f);
    return kept.size() > 10 ? new ArrayList<>(kept.subList(0, 10)) : kept;
  }

  public static Bitmap align(Bitmap bitmap, float[] points) {
    Bitmap out = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(out);
    Matrix matrix = new Matrix();
    matrix.setValues(Geometry.similarity(points, Geometry.ALIGN_POINTS));
    canvas.drawBitmap(bitmap, matrix, new Paint(Paint.FILTER_BITMAP_FLAG));
    return out;
  }

  private static Bitmap padCrop(Bitmap image, float[] face) {
    // Official 2.7_80x80 model contract: context crop of original image, not aligned face.
    float boxW = face[2] - face[0] + 1, boxH = face[3] - face[1] + 1;
    float scale =
        Math.min(2.7f, Math.min((image.getWidth() - 1) / boxW, (image.getHeight() - 1) / boxH));
    float w = boxW * scale, h = boxH * scale, cx = face[0] + boxW / 2, cy = face[1] + boxH / 2;
    float left = cx - w / 2, top = cy - h / 2, right = cx + w / 2, bottom = cy + h / 2;
    if (left < 0) {
      right -= left;
      left = 0;
    }
    if (top < 0) {
      bottom -= top;
      top = 0;
    }
    if (right > image.getWidth() - 1) {
      left -= right - image.getWidth() + 1;
      right = image.getWidth() - 1;
    }
    if (bottom > image.getHeight() - 1) {
      top -= bottom - image.getHeight() + 1;
      bottom = image.getHeight() - 1;
    }
    int x = Math.max(0, (int) left), y = Math.max(0, (int) top);
    Bitmap crop =
        Bitmap.createBitmap(
            image,
            x,
            y,
            Math.max(1, Math.min(image.getWidth() - x, (int) right - x + 1)),
            Math.max(1, Math.min(image.getHeight() - y, (int) bottom - y + 1)));
    Bitmap out = Bitmap.createScaledBitmap(crop, 80, 80, true);
    if (crop != out && crop != image) crop.recycle();
    return out;
  }

  private static float[] pixels(Bitmap image, boolean bgr, float mean, float divisor) {
    int count = image.getWidth() * image.getHeight();
    int[] colors = new int[count];
    image.getPixels(colors, 0, image.getWidth(), 0, 0, image.getWidth(), image.getHeight());
    float[] data = new float[count * 3];
    for (int i = 0; i < count; i++) {
      int r = (colors[i] >> 16) & 255, g = (colors[i] >> 8) & 255, b = colors[i] & 255;
      data[i] = ((bgr ? b : r) - mean) / divisor;
      data[count + i] = (g - mean) / divisor;
      data[2 * count + i] = ((bgr ? r : b) - mean) / divisor;
    }
    return data;
  }

  private static float clamp(float value, float lo, float hi) {
    return Math.max(lo, Math.min(hi, value));
  }

  public void cancel() {
    synchronized (cancellationLock) {
      if (activeRun != null)
        try {
          activeRun.setTerminate(true);
        } catch (OrtException ignored) {
        }
    }
  }

  /** A late timeout must not terminate the next request already using this executor. */
  public void cancel(long requestId) {
    synchronized (cancellationLock) {
      if (activeRequestId == requestId) cancel();
    }
  }

  @Override
  public void close() {
    for (OrtSession session : new OrtSession[] {detector, recognizer, pad})
      if (session != null)
        try {
          session.close();
        } catch (OrtException ignored) {
        }
  }
}
