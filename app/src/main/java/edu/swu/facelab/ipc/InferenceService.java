package edu.swu.facelab.ipc;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import edu.swu.facelab.BuildConfig;
import edu.swu.facelab.core.RunConfig;
import edu.swu.facelab.model.FaceEngine;
import edu.swu.facelab.telemetry.EventLog;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Bound-only private service. The manifest, not this Java class, creates :ai. */
public final class InferenceService extends Service {
  private EventLog log;
  private volatile FaceEngine engine;
  private final ThreadPoolExecutor worker =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(8),
          r -> new Thread(r, "ai-service"),
          new ThreadPoolExecutor.AbortPolicy());
  private final Messenger incoming =
      new Messenger(new Handler(Looper.getMainLooper(), this::receive));
  private long lastResource;

  @Override
  public void onCreate() {
    super.onCreate();
    log = new EventLog(this, "ai");
    log.event("service_create", 0, Map.of());
  }

  @Override
  public IBinder onBind(Intent intent) {
    return incoming.getBinder();
  }

  private boolean receive(Message message) {
    Messenger reply = message.replyTo;
    Bundle data = message.getData();
    long id = data.getLong("request_id");
    if (message.what == Protocol.CRASH && BuildConfig.DEBUG) {
      log.event("fault_injected", id, Map.of());
      Process.killProcess(Process.myPid());
      return true;
    }
    if (message.what == Protocol.CANCEL_ALL) {
      log.event("timeout_terminate_service", id, Map.of());
      Process.killProcess(Process.myPid());
      return true;
    }
    long received = SystemClock.elapsedRealtimeNanos();
    try {
      if (message.what == Protocol.HELLO) {
        worker.execute(
            () -> {
              try {
                if (engine != null) engine.close();
                RunConfig config = Protocol.readConfig(data);
                engine = new FaceEngine(this, config, log);
                Bundle ready = new Bundle();
                ready.putInt("ai_pid", Process.myPid());
                ready.putInt("ai_tid", Process.myTid());
                ready.putString("ai_thread", Thread.currentThread().getName());
                send(reply, Protocol.READY, ready);
              } catch (Exception e) {
                failure(reply, id, "模型加载失败: " + e.getMessage());
              }
            });
        return true;
      }
      if (message.what == Protocol.INFER) {
        log.event(
            "ipc_receive",
            id,
            Map.of(
                "send_ns",
                data.getLong("send_ns"),
                "receive_ns",
                received,
                "bytes",
                data.getByteArray("jpeg") == null ? 0 : data.getByteArray("jpeg").length));
        worker.execute(
            () -> {
              try {
                byte[] jpeg = data.getByteArray("jpeg");
                if (engine == null || jpeg == null || jpeg.length > 400_000)
                  throw new IllegalStateException("Invalid frame or models not ready");
                Bundle result =
                    engine.infer(
                        jpeg, id, data.getLong("arrival_ns"), data.getInt("rotation", 0));
                result.putLong("service_receive_ns", received);
                result.putLong("send_ns", data.getLong("send_ns"));
                send(reply, Protocol.RESULT, result);
                if (SystemClock.elapsedRealtime() - lastResource > 1000) {
                  lastResource = SystemClock.elapsedRealtime();
                  log.resource(data.getString("config", "unknown"), data.getString("run_id", ""));
                }
              } catch (Exception e) {
                failure(reply, id, "推理失败: " + e.getMessage());
              }
            });
        return true;
      }
    } catch (RejectedExecutionException e) {
      failure(reply, id, "推理服务队列已满");
    }
    return true;
  }

  private void failure(Messenger reply, long id, String text) {
    Bundle b = new Bundle();
    b.putLong("request_id", id);
    b.putString("error", text);
    send(reply, Protocol.ERROR, b);
    if (log != null) log.event("service_error", id, Map.of("error", text));
  }

  private void send(Messenger reply, int type, Bundle data) {
    if (reply == null) return;
    Message result = Message.obtain(null, type);
    result.setData(data);
    try {
      reply.send(result);
    } catch (RemoteException e) {
      if (log != null) log.event("reply_disconnected", data.getLong("request_id"), Map.of());
    }
  }

  @Override
  public void onDestroy() {
    FaceEngine current = engine;
    if (current != null) current.cancel();
    worker.getQueue().clear();
    worker.execute(
        () -> {
          if (engine != null) {
            engine.close();
            engine = null;
          }
          log.close();
        });
    worker.shutdown();
    super.onDestroy();
  }
}
