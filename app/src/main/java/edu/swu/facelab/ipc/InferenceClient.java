package edu.swu.facelab.ipc;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import edu.swu.facelab.core.AdmissionGate;
import edu.swu.facelab.core.RunConfig;
import edu.swu.facelab.model.FaceEngine;
import edu.swu.facelab.telemetry.EventLog;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class InferenceClient implements AutoCloseable {
  public interface Listener {
    void onState(String state, int aiPid);

    void onResult(Bundle result);

    void onError(String text);
  }

  public static final class Ticket implements AutoCloseable {
    public final long id;
    private final AdmissionGate.Lease lease;

    Ticket(long id, AdmissionGate.Lease lease) {
      this.id = id;
      this.lease = lease;
    }

    @Override
    public void close() {
      lease.close();
    }
  }

  private final Context context;
  public final RunConfig config;
  public final AdmissionGate gate;
  private final EventLog log;
  private final Listener listener;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final AtomicLong ids = new AtomicLong(SystemClock.elapsedRealtime() * 1000);
  private final ConcurrentHashMap<Long, Pending> pending = new ConcurrentHashMap<>();
  private final ThreadPoolExecutor local =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(8),
          r -> new Thread(r, "ai-local"),
          new ThreadPoolExecutor.AbortPolicy());
  private volatile FaceEngine engine;
  private volatile Messenger remote;
  private volatile boolean ready, closed;
  private boolean bound;
  private int reconnects;
  public volatile String state = "正在加载";
  public volatile int aiPid;
  public final AtomicLong processed = new AtomicLong(),
      errors = new AtomicLong(),
      timeouts = new AtomicLong(),
      ipcCalls = new AtomicLong();
  public volatile double ipcRoundTripMs;
  public volatile String runId = "preview";
  private final Messenger replies =
      new Messenger(new Handler(Looper.getMainLooper(), this::receive));

  private final ServiceConnection connection =
      new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
          if (closed) return;
          remote = new Messenger(binder);
          try {
            send(Protocol.HELLO, Protocol.config(config));
            state("正在加载三模型", 0);
            main.postDelayed(helloTimeout, 20000);
          } catch (RemoteException e) {
            disconnect("服务握手失败");
          }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
          disconnect("推理服务已断开，正在重连");
        }

        @Override
        public void onBindingDied(ComponentName name) {
          disconnect("推理服务绑定失效，正在重连");
        }

        @Override
        public void onNullBinding(ComponentName name) {
          disconnect("推理服务拒绝连接");
        }
      };
  private final Runnable reconnect =
      () -> {
        if (!closed) {
          unbind();
          bind();
        }
      };
  private final Runnable helloTimeout =
      () -> {
        if (!closed && !ready) disconnect("模型加载/握手超时");
      };

  public InferenceClient(Context context, RunConfig config, EventLog log, Listener listener) {
    this.context = context.getApplicationContext();
    this.config = config;
    this.log = log;
    this.listener = listener;
    gate = new AdmissionGate(config.capacity);
    if (config.dualProcess) bind();
    else
      local.execute(
          () -> {
            try {
              engine = new FaceEngine(this.context, config, log);
              main.post(
                  () -> {
                    if (!closed) {
                      ready = true;
                      state("单进程就绪", android.os.Process.myPid());
                    }
                  });
            } catch (Exception e) {
              main.post(
                  () -> {
                    if (!closed) {
                      state("模型加载失败", 0);
                      listener.onError(e.getMessage());
                    }
                  });
            }
          });
  }

  private void bind() {
    if (closed) return;
    try {
      bound =
          context.bindService(
              new Intent(context, InferenceService.class), connection, Context.BIND_AUTO_CREATE);
      if (!bound) disconnect("无法绑定推理服务");
    } catch (RuntimeException e) {
      disconnect("服务连接异常: " + e.getMessage());
    }
  }

  private void unbind() {
    if (bound) {
      try {
        context.unbindService(connection);
      } catch (IllegalArgumentException ignored) {
      }
      bound = false;
    }
    remote = null;
  }

  private void state(String value, int pid) {
    state = value;
    aiPid = pid;
    if (!closed) listener.onState(value, pid);
  }

  private void disconnect(String text) {
    if (closed) return;
    ready = false;
    remote = null;
    main.removeCallbacks(helloTimeout);
    for (Pending item : pending.values()) finishError(item, text);
    state(text, 0);
    log.event("service_disconnect", 0, Map.of("reason", text));
    main.removeCallbacks(reconnect);
    main.postDelayed(reconnect, Math.min(5000, 500L * (1 + reconnects++)));
  }

  public Ticket reserve() {
    if (!ready || closed) {
      gate.dropped.incrementAndGet();
      return null;
    }
    AdmissionGate.Lease lease = gate.tryAcquire();
    return lease == null ? null : new Ticket(ids.incrementAndGet(), lease);
  }

  public void submit(Ticket ticket, byte[] jpeg, long arrival, long sensorNs, int rotation) {
    if (closed || !ready) {
      ticket.close();
      return;
    }
    Pending item = new Pending(ticket, jpeg, arrival, rotation);
    pending.put(ticket.id, item);
    main.postDelayed(item.timeout, 5000);
    log.event(
        "task_submit",
        ticket.id,
        Map.of(
            "config",
            config.label(),
            "run_id",
            item.captureRun,
            "arrival_ns",
            arrival,
            "sensor_timestamp_ns",
            sensorNs,
            "bytes",
            jpeg.length,
            "available",
            gate.available(),
            "in_flight",
            gate.inFlight()));
    if (config.dualProcess) {
      Bundle b = new Bundle();
      b.putLong("request_id", ticket.id);
      b.putByteArray("jpeg", jpeg);
      b.putInt("rotation", rotation);
      b.putLong("arrival_ns", arrival);
      b.putLong("send_ns", item.sent);
      b.putString("config", config.label());
      b.putString("run_id", item.captureRun);
      try {
        send(Protocol.INFER, b);
        ipcCalls.incrementAndGet();
      } catch (RemoteException | RuntimeException e) {
        main.post(
            () -> {
              finishError(item, "IPC发送失败");
              disconnect("IPC发送失败，正在重连");
            });
      }
    } else {
      try {
        local.execute(item.work);
      } catch (RejectedExecutionException e) {
        main.post(() -> finishError(item, "本地推理队列已满"));
      }
    }
  }

  private void send(int what, Bundle data) throws RemoteException {
    Messenger target = remote;
    if (target == null) throw new RemoteException("service not connected");
    Message message = Message.obtain(null, what);
    message.setData(data);
    message.replyTo = replies;
    target.send(message);
  }

  private boolean receive(Message message) {
    if (closed) return true;
    Bundle data = message.getData();
    if (message.what == Protocol.READY) {
      main.removeCallbacks(helloTimeout);
      ready = true;
      reconnects = 0;
      state("双进程已连接", data.getInt("ai_pid"));
      log.event(
          "service_ready",
          0,
          Map.of("ai_pid", aiPid, "ai_tid", data.getInt("ai_tid"), "config", config.label()));
      return true;
    }
    Pending item = pending.get(data.getLong("request_id"));
    if (message.what == Protocol.ERROR) {
      if (item != null) finishError(item, data.getString("error", "推理失败"));
      else {
        ready = false;
        state("模型加载失败", 0);
        listener.onError(data.getString("error", "模型加载失败"));
      }
      return true;
    }
    if (message.what == Protocol.RESULT && item != null) finishResult(item, data);
    return true;
  }

  private void finishResult(Pending item, Bundle result) {
    if (!pending.remove(item.ticket.id, item)) return;
    main.removeCallbacks(item.timeout);
    item.ticket.close();
    processed.incrementAndGet();
    long received = SystemClock.elapsedRealtimeNanos();
    double serviceMs =
        (result.getLong("infer_end_ns")
                - result.getLong("service_receive_ns", result.getLong("infer_start_ns")))
            / 1e6;
    ipcRoundTripMs = config.dualProcess ? Math.max(0, (received - item.sent) / 1e6 - serviceMs) : 0;
    result.putLong("arrival_ns", item.arrival);
    result.putLong("client_receive_ns", received);
    result.putDouble("ipc_transport_ms", ipcRoundTripMs);
    result.putDouble("queue_ms", Math.max(0, (result.getLong("infer_start_ns") - item.sent) / 1e6));
    result.putString("run_id", item.captureRun);
    result.putString("config", config.label());
    log.event(
        "result_receive",
        item.ticket.id,
        Map.of(
            "config",
            config.label(),
            "run_id",
            item.captureRun,
            "ipc_transport_ms",
            ipcRoundTripMs,
            "queue_ms",
            result.getDouble("queue_ms")));
    if (!closed) listener.onResult(result);
  }

  private void finishError(Pending item, String text) {
    if (!pending.remove(item.ticket.id, item)) return;
    main.removeCallbacks(item.timeout);
    item.ticket.close();
    errors.incrementAndGet();
    log.event(
        "request_error",
        item.ticket.id,
        Map.of("error", text, "config", config.label(), "run_id", item.captureRun));
    if (!closed) listener.onError(text);
  }

  public void crashService() {
    if (!config.dualProcess) {
      listener.onError("故障隔离实验需要切换到双进程");
      return;
    }
    try {
      send(Protocol.CRASH, new Bundle());
    } catch (RemoteException e) {
      disconnect("故障实验后服务已断开");
    }
  }

  public boolean isReady() {
    return ready && !closed;
  }

  private final class Pending {
    final Ticket ticket;
    final byte[] jpeg;
    final int rotation;
    final long arrival, sent = SystemClock.elapsedRealtimeNanos();
    final String captureRun = runId;
    volatile boolean started;
    final Runnable work = this::execute;
    final Runnable timeout = this::expire;

    private void execute() {
      started = true;
      if (!pending.containsKey(ticket.id)) return;
      try {
        Bundle result = engine.infer(jpeg, ticket.id, arrival, rotation);
        main.post(() -> finishResult(this, result));
      } catch (Exception e) {
        main.post(() -> finishError(this, "推理失败: " + e.getMessage()));
      }
    }

    private void expire() {
      if (!pending.containsKey(ticket.id)) return;
      timeouts.incrementAndGet();
      if (config.dualProcess) {
        try {
          send(Protocol.CANCEL_ALL, new Bundle());
        } catch (RemoteException ignored) {
        }
        disconnect("推理超时，重启独立服务");
      } else {
        if (started && engine != null) engine.cancel(ticket.id);
        else local.remove(work);
        finishError(this, "推理超时，已请求取消");
      }
    }

    Pending(Ticket ticket, byte[] jpeg, long arrival, int rotation) {
      this.ticket = ticket;
      this.jpeg = jpeg;
      this.arrival = arrival;
      this.rotation = rotation;
    }
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    ready = false;
    main.removeCallbacks(reconnect);
    main.removeCallbacks(helloTimeout);
    unbind();
    for (Pending item : pending.values()) {
      local.remove(item.work);
      finishError(item, "会话结束");
    }
    FaceEngine current = engine;
    if (current != null) current.cancel();
    local.execute(
        () -> {
          if (engine != null) {
            engine.close();
            engine = null;
          }
        });
    local.shutdown();
  }
}
