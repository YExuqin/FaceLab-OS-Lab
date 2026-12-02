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
import edu.swu.facelab.core.PadFeatures;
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
  /** Bounds the per-frame budget: detection stays cheap, the two per-face models cost more. */
  private static final int MAX_FACES = 4;

  private static final int EMBEDDING_DIM = 512;
  private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
  private OrtSession detector, recognizer, padV2, padV1Se;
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
        padV2 = open(context, "minifasnet_v2.onnx", options);
        // The reference implementation averages a 2.7x and a 4.0x context model. A missing second
        // asset degrades the check to the near model instead of taking the app down, and says so.
        try {
          padV1Se = open(context, "minifasnet_v1se.onnx", options);
        } catch (IOException | OrtException missing) {
          log.event("pad_degraded", 0, Map.of("reason", String.valueOf(missing.getMessage())));
        }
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

  public Bundle infer(byte[] jpeg, long id, long arrival, int rotation) throws OrtException {
    Trace.beginSection("FaceLab.infer");
    Bitmap bitmap = null;
    try {
      synchronized (cancellationLock) {
        activeRun = new OrtSession.RunOptions();
        activeRequestId = id;
      }
      long start = SystemClock.elapsedRealtimeNanos();
      log.event("infer_start", id, Map.of("arrival_ns", arrival, "config", config.label()));
      Bitmap decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
      if (decoded == null) throw new IllegalArgumentException("Invalid camera frame");
      // Uprighting happens here so the capture side can hand over the native YUV frame untouched.
      if (rotation % 360 == 0) {
        bitmap = decoded;
      } else {
        Matrix upright = new Matrix();
        upright.postRotate(rotation);
        bitmap =
            Bitmap.createBitmap(
                decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), upright, true);
        if (bitmap != decoded) decoded.recycle();
      }
      Bundle result = new Bundle();
      long t = SystemClock.elapsedRealtimeNanos();
      List<float[]> faces = detect(bitmap);
      long detEnd = SystemClock.elapsedRealtimeNanos();
      result.putDouble("detect_ms", (detEnd - t) / 1e6);
      // Nearest subjects first: when a frame holds several faces the large boxes are the ones a
      // reader expects to see identified, and the cap keeps one frame inside a bounded budget.
      faces.sort((a, b) -> Float.compare(area(b), area(a)));
      if (faces.size() > MAX_FACES) faces = new ArrayList<>(faces.subList(0, MAX_FACES));
      int count = faces.size();
      float[] flattened = new float[count * 15];
      for (int i = 0; i < count; i++)
        System.arraycopy(faces.get(i), 0, flattened, i * 15, 15);
      result.putFloatArray("faces", flattened);
      result.putInt("face_count", count);
      result.putInt("width", bitmap.getWidth());
      result.putInt("height", bitmap.getHeight());
      float[] liveScores = new float[count];
      int[] liveClasses = new int[count];
      float[] liveProbs = new float[count * 3];
      float[] perCrop = new float[count * 2];
      float[] quality = new float[count * 5];
      float[] embeddings = new float[count * EMBEDDING_DIM];
      double padMs = 0, recMs = 0;
      for (int i = 0; i < count; i++) {
        float[] face = faces.get(i);
        t = SystemClock.elapsedRealtimeNanos();
        float[] nearProbs, farProbs = null;
        Bitmap near = padCrop(bitmap, face, 2.7f);
        try {
          nearProbs = Geometry.softmax3(run(padV2, pixels(near, true, 0, 1), 80, 80));
        } finally {
          near.recycle();
        }
        if (padV1Se != null) {
          Bitmap far = padCrop(bitmap, face, 4f);
          try {
            farProbs = Geometry.softmax3(run(padV1Se, pixels(far, true, 0, 1), 80, 80));
          } finally {
            far.recycle();
          }
        }
        padMs += (SystemClock.elapsedRealtimeNanos() - t) / 1e6;
        // Both models score the same face at different context ratios; the mean is the ensemble.
        float[] probabilities = farProbs == null ? nearProbs : average(nearProbs, farProbs);
        liveScores[i] = probabilities[1];
        liveClasses[i] = Geometry.argmax(probabilities);
        System.arraycopy(probabilities, 0, liveProbs, i * 3, 3);
        perCrop[i * 2] = nearProbs[1];
        perCrop[i * 2 + 1] = farProbs == null ? nearProbs[1] : farProbs[1];
        System.arraycopy(quality(bitmap, face), 0, quality, i * 5, 5);
        // Always extract a feature per face so multi-face identity and the config comparisons use
        // the same workload; the UI still gates identity on the PAD verdict.
        t = SystemClock.elapsedRealtimeNanos();
        Bitmap aligned = align(bitmap, Arrays.copyOfRange(face, 5, 15));
        try {
          System.arraycopy(
              Geometry.normalize(
                  run(recognizer, pixels(aligned, false, 127.5f, 127.5f), 112, 112)),
              0,
              embeddings,
              i * EMBEDDING_DIM,
              EMBEDDING_DIM);
        } finally {
          aligned.recycle();
        }
        recMs += (SystemClock.elapsedRealtimeNanos() - t) / 1e6;
      }
      result.putFloatArray("live_scores", liveScores);
      result.putIntArray("live_classes", liveClasses);
      result.putFloatArray("live_probs", liveProbs);
      result.putFloatArray("pad_scores", perCrop);
      result.putFloatArray("live_feats", quality);
      result.putFloatArray("embeddings", embeddings);
      result.putInt("embedding_dim", EMBEDDING_DIM);
      result.putFloat("live_score", count > 0 ? liveScores[0] : -1);
      result.putDouble("pad_ms", padMs);
      result.putDouble("recognize_ms", recMs);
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

  /** Native-resolution context patch: the model contract is an original-image crop, not an
   * aligned face, and the quality gate must read pixels the resize has not invented detail in. */
  private static Bitmap cropNative(Bitmap image, float[] face, float scaleLimit) {
    int[] box = PadFeatures.cropBox(image.getWidth(), image.getHeight(), face, scaleLimit);
    return Bitmap.createBitmap(image, box[0], box[1], box[2] - box[0] + 1, box[3] - box[1] + 1);
  }

  private static Bitmap padCrop(Bitmap image, float[] face, float scaleLimit) {
    Bitmap crop = cropNative(image, face, scaleLimit);
    Bitmap out = Bitmap.createScaledBitmap(crop, PadFeatures.PAD_SIZE, PadFeatures.PAD_SIZE, true);
    if (out != crop) crop.recycle();
    return out;
  }

  private static float[] average(float[] a, float[] b) {
    float[] mean = new float[a.length];
    for (int i = 0; i < a.length; i++) mean[i] = (a[i] + b[i]) / 2f;
    return mean;
  }

  /** {face width px, focus, luma, contrast, far-crop ratio}: what the quality gate decides on. */
  private static float[] quality(Bitmap image, float[] face) {
    Bitmap patch = cropNative(image, face, 2.7f);
    try {
      int width = patch.getWidth(), height = patch.getHeight();
      int[] colors = new int[width * height];
      patch.getPixels(colors, 0, width, 0, 0, width, height);
      float[] measured = PadFeatures.quality(colors, width, height);
      // How much of the intended 4.0x window survives clamping. A face that fills the frame leaves
      // the far view with nearly the near view's picture, which is no evidence at all.
      float boxW = Math.max(1f, face[2] - face[0]), boxH = Math.max(1f, face[3] - face[1]);
      float farLimit =
          Math.min(4f, Math.min((image.getWidth() - 1) / boxW, (image.getHeight() - 1) / boxH));
      return new float[] {face[2] - face[0], measured[0], measured[1], measured[2], farLimit / 4f};
    } finally {
      patch.recycle();
    }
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

  private static float area(float[] face) {
    return Math.max(0, face[2] - face[0]) * Math.max(0, face[3] - face[1]);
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
    for (OrtSession session : new OrtSession[] {detector, recognizer, padV2, padV1Se})
      if (session != null)
        try {
          session.close();
        } catch (OrtException ignored) {
        }
  }
}
