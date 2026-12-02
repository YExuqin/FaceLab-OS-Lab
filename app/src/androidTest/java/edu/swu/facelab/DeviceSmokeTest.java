package edu.swu.facelab;

import static org.junit.Assert.*;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import edu.swu.facelab.core.RunConfig;
import edu.swu.facelab.ipc.InferenceService;
import edu.swu.facelab.ipc.Protocol;
import edu.swu.facelab.model.FaceEngine;
import edu.swu.facelab.telemetry.EventLog;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Run on a device/emulator separately; it does not replace front-camera/PAD acceptance. */
@RunWith(AndroidJUnit4.class)
public class DeviceSmokeTest {
  private byte[] black() {
    Bitmap image = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888);
    image.eraseColor(Color.BLACK);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    image.compress(Bitmap.CompressFormat.JPEG, 90, bytes);
    image.recycle();
    return bytes.toByteArray();
  }

  @Test
  public void allOnnxModelsLoadAndExecuteInAndroid() throws Exception {
    Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    for (String name :
        new String[] {"edgeface_xxs.onnx", "edgeface_xxs_int8.onnx", "minifasnet_v2.onnx"}) {
      int side = name.startsWith("edge") ? 112 : 80;
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (InputStream stream = context.getAssets().open("models/" + name)) {
        byte[] block = new byte[32768];
        int n;
        while ((n = stream.read(block)) != -1) bytes.write(block, 0, n);
      }
      OrtEnvironment environment = OrtEnvironment.getEnvironment();
      try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
        options.setIntraOpNumThreads(1);
        try (OrtSession session = environment.createSession(bytes.toByteArray(), options);
            OnnxTensor input =
                OnnxTensor.createTensor(
                    environment,
                    FloatBuffer.wrap(new float[3 * side * side]),
                    new long[] {1, 3, side, side});
            OrtSession.Result output =
                session.run(Map.of(session.getInputNames().iterator().next(), input))) {
          FloatBuffer values = ((OnnxTensor) output.get(0)).getFloatBuffer();
          assertEquals(side == 112 ? 512 : 3, values.remaining());
          while (values.hasRemaining()) assertTrue(Float.isFinite(values.get()));
        }
      }
    }
    try (EventLog log = new EventLog(context, "instrumentation");
        FaceEngine engine = new FaceEngine(context, RunConfig.defaults(), log)) {
      Bundle result = engine.infer(black(), 123, android.os.SystemClock.elapsedRealtimeNanos(), 0);
      assertEquals(0, result.getInt("face_count"));
      assertTrue(result.getDouble("detect_ms") > 0);
      assertEquals(android.os.Process.myPid(), result.getInt("ai_pid"));
    }
  }

  @Test
  public void messengerUsesDistinctServiceProcess() throws Exception {
    Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    ArrayBlockingQueue<Message> replies = new ArrayBlockingQueue<>(8);
    Messenger receiver =
        new Messenger(
            new Handler(
                Looper.getMainLooper(),
                message -> {
                  Message copy = Message.obtain();
                  copy.copyFrom(message);
                  replies.offer(copy);
                  return true;
                }));
    ArrayBlockingQueue<Messenger> connected = new ArrayBlockingQueue<>(1);
    ServiceConnection connection =
        new ServiceConnection() {
          @Override
          public void onServiceConnected(ComponentName n, IBinder binder) {
            connected.offer(new Messenger(binder));
          }

          @Override
          public void onServiceDisconnected(ComponentName n) {}
        };
    assertTrue(
        context.bindService(
            new Intent(context, InferenceService.class), connection, Context.BIND_AUTO_CREATE));
    try {
      Messenger service = connected.poll(10, TimeUnit.SECONDS);
      assertNotNull(service);
      Message hello = Message.obtain(null, Protocol.HELLO);
      hello.setData(Protocol.config(RunConfig.defaults()));
      hello.replyTo = receiver;
      service.send(hello);
      Message ready = replies.poll(30, TimeUnit.SECONDS);
      assertNotNull(ready);
      assertEquals(Protocol.READY, ready.what);
      assertNotEquals(android.os.Process.myPid(), ready.getData().getInt("ai_pid"));
      Bundle request = new Bundle();
      request.putLong("request_id", 456);
      request.putByteArray("jpeg", black());
      request.putLong("arrival_ns", android.os.SystemClock.elapsedRealtimeNanos());
      request.putLong("send_ns", android.os.SystemClock.elapsedRealtimeNanos());
      Message frame = Message.obtain(null, Protocol.INFER);
      frame.setData(request);
      frame.replyTo = receiver;
      service.send(frame);
      Message result = replies.poll(10, TimeUnit.SECONDS);
      assertNotNull(result);
      assertEquals(Protocol.RESULT, result.what);
      assertEquals(456, result.getData().getLong("request_id"));
    } finally {
      context.unbindService(connection);
    }
  }
}
