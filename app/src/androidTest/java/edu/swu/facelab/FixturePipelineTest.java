package edu.swu.facelab;

import static org.junit.Assert.*;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import edu.swu.facelab.core.Geometry;
import edu.swu.facelab.core.RunConfig;
import edu.swu.facelab.model.FaceEngine;
import edu.swu.facelab.telemetry.EventLog;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class FixturePipelineTest {
  @Test
  public void publicSamplePipelineAndQuantizedFeatureComparison() throws Exception {
    Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
    Context tests = InstrumentationRegistry.getInstrumentation().getContext();
    JSONArray rows = new JSONArray();
    for (String file : new String[] {"image_T1.jpg", "image_F1.jpg"}) {
      byte[] input;
      try (InputStream stream = tests.getAssets().open("fixtures/" + file);
          ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
        byte[] block = new byte[8192];
        int n;
        while ((n = stream.read(block)) != -1) bytes.write(block, 0, n);
        input = bytes.toByteArray();
      }
      float[] reference = null;
      for (int side : new int[] {320, 640})
        for (boolean quantized : new boolean[] {false, true}) {
          RunConfig config = new RunConfig(false, 2, 1, side, quantized, .65f, .8f);
          try (EventLog log = new EventLog(target, "fixture-test");
              FaceEngine engine = new FaceEngine(target, config, log)) {
            Bundle result = engine.infer(input, 1, SystemClock.elapsedRealtimeNanos(), 0);
            assertEquals(1, result.getInt("face_count"));
            // Multi-face contract: one 512-D vector per detected face.
            float[] embeddings = result.getFloatArray("embeddings");
            assertNotNull(embeddings);
            assertEquals(512 * result.getInt("face_count"), embeddings.length);
            float[] embedding = Arrays.copyOfRange(embeddings, 0, 512);
            for (float value : embedding) assertTrue(Float.isFinite(value));
            assertTrue(result.getFloat("live_score") >= 0 && result.getFloat("live_score") <= 1);
            // Ensemble contract: one near and one far crop score per face, averaged into live_score.
            float[] crops = result.getFloatArray("pad_scores");
            assertNotNull(crops);
            assertEquals(2 * result.getInt("face_count"), crops.length);
            float mean = 0;
            for (float crop : crops) {
              assertTrue(crop >= 0 && crop <= 1);
              mean += crop / crops.length;
            }
            assertEquals(mean, result.getFloat("live_score"), .001f);
            // Quality descriptors the app gates on:
            // {face width px, focus, luma, contrast, far-crop ratio}.
            float[] feats = result.getFloatArray("live_feats");
            assertNotNull(feats);
            assertEquals(5 * result.getInt("face_count"), feats.length);
            assertTrue(
                feats[0] > 0 && feats[1] >= 0 && feats[2] > 0 && feats[3] >= 0 && feats[4] >= 0);
            if (!quantized) reference = embedding;
            JSONObject row = new JSONObject();
            row.put("sample", file);
            row.put("config", config.label());
            row.put("faces", result.getInt("face_count"));
            row.put("live_score", result.getFloat("live_score"));
            row.put("pad_near", crops[0]);
            row.put("pad_far", crops[1]);
            row.put("face_px", feats[0]);
            row.put("focus", feats[1]);
            row.put("luma", feats[2]);
            row.put("fp32_pair_cosine", Geometry.cosine(reference, embedding));
            row.put("detect_ms", result.getDouble("detect_ms"));
            row.put("pad_ms", result.getDouble("pad_ms"));
            row.put("recognize_ms", result.getDouble("recognize_ms"));
            rows.put(row);
          }
        }
    }
    try (PrintWriter out =
        new PrintWriter(new File(target.getFilesDir(), "fixture-results.json"))) {
      out.println(rows.toString(2));
    }
  }
}
