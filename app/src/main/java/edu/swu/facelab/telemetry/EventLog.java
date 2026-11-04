package edu.swu.facelab.telemetry;

import android.content.Context;
import android.os.Debug;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** Bounded asynchronous JSONL writer. Never saves images, names, or embeddings. */
public final class EventLog implements AutoCloseable {
  private final ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<>(2048);
  private final Thread writer;
  private volatile boolean running = true;
  public final AtomicLong lost = new AtomicLong();
  public final File file;
  private final String role;

  public EventLog(Context context, String role) {
    this.role = role;
    File dir = new File(context.getFilesDir(), "evidence");
    if (!dir.isDirectory() && !dir.mkdirs())
      throw new IllegalStateException("Cannot create evidence directory");
    file =
        new File(dir, role + "-" + System.currentTimeMillis() + "-" + Process.myPid() + ".jsonl");
    writer =
        new Thread(
            () -> {
              try (BufferedWriter out =
                  new BufferedWriter(
                      new OutputStreamWriter(
                          new FileOutputStream(file, true), StandardCharsets.UTF_8))) {
                while (running || !queue.isEmpty()) {
                  String line = queue.poll(500, TimeUnit.MILLISECONDS);
                  if (line != null) {
                    out.write(line);
                    out.newLine();
                    out.flush();
                  }
                }
              } catch (Exception e) {
                Log.e("FaceLab", "Evidence writer failed", e);
              }
            },
            "evidence-writer-" + role);
    writer.start();
  }

  public void event(String event, long request, Map<String, ?> fields) {
    try {
      JSONObject row = new JSONObject();
      row.put("schema", 1);
      row.put("event", event);
      row.put("request_id", request);
      row.put("elapsed_ns", SystemClock.elapsedRealtimeNanos());
      row.put("wall_ms", System.currentTimeMillis());
      row.put("pid", Process.myPid());
      row.put("tid", Process.myTid());
      row.put("thread", Thread.currentThread().getName());
      row.put("role", role);
      for (Map.Entry<String, ?> field : fields.entrySet())
        row.put(field.getKey(), field.getValue());
      String line = row.toString();
      if (!queue.offer(line)) lost.incrementAndGet();
      Log.i("FaceLab", line);
    } catch (Exception error) {
      Log.e("FaceLab", "Cannot encode event", error);
    }
  }

  public void resource(String config, String runId) {
    Debug.MemoryInfo info = new Debug.MemoryInfo();
    Debug.getMemoryInfo(info);
    event(
        "resource",
        0,
        Map.of(
            "config",
            config,
            "run_id",
            runId,
            "pss_kb",
            info.getTotalPss(),
            "cpu_time_ms",
            Process.getElapsedCpuTime(),
            "log_lost",
            lost.get()));
  }

  @Override
  public void close() {
    running = false;
  }
}
