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
            Bundle result = engine.infer(input, 1, SystemClock.elapsedRealtimeNanos());
            assertEquals(1, result.getInt("face_count"));
            float[] embedding = result.getFloatArray("embedding");
            assertNotNull(embedding);
            assertEquals(512, embedding.length);
            for (float value : embedding) assertTrue(Float.isFinite(value));
            assertTrue(result.getFloat("live_score") >= 0 && result.getFloat("live_score") <= 1);
            if (!quantized) reference = embedding;
            JSONObject row = new JSONObject();
            row.put("sample", file);
            row.put("config", config.label());
            row.put("faces", result.getInt("face_count"));
            row.put("live_score", result.getFloat("live_score"));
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
